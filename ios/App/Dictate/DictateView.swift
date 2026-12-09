import SwiftUI
import Speech
import AVFoundation
import ClackpadCore

/// Dictate: iOS keyboards cannot use the microphone, so the keyboard's Voice button opens
/// this screen (`clackpad://dictate`). Kotlin source: ToolsTabVoice.kt / VoicePermissionActivity.kt
/// (Android records inside the keyboard). Recognition runs on the device; the text is copied
/// to the clipboard for pasting back, and/or saved as a note.
struct DictateView: View {
    let saveAsNoteDefault: Bool
    @StateObject private var rec = Dictation()
    @State private var copied = false
    @State private var saved = false

    var body: some View {
        VStack(spacing: 16) {
            ScrollView {
                Text(rec.text.isEmpty ? placeholder : rec.text)
                    .font(.title3)
                    .foregroundStyle(rec.text.isEmpty ? Theme.sub : Theme.fg)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
                    .textSelection(.enabled)
            }
            .frame(maxHeight: .infinity)
            .background(RoundedRectangle(cornerRadius: 16).fill(Theme.card))
            .accessibilityLabel(rec.text.isEmpty ? "No text yet" : rec.text)

            if let e = rec.error { Text(e).font(.footnote).foregroundStyle(Theme.amber).multilineTextAlignment(.center) }
            if rec.onDeviceOnly == false {
                Text("On-device recognition isn't available for this language on this iPhone, so dictation is off.")
                    .font(.caption).foregroundStyle(Theme.sub).multilineTextAlignment(.center)
            }

            Button {
                rec.isRecording ? rec.stop() : rec.start()
                copied = false; saved = false
            } label: {
                Image(systemName: rec.isRecording ? "stop.circle.fill" : "mic.circle.fill")
                    .font(.system(size: 72))
                    .foregroundStyle(rec.isRecording ? Theme.red : Theme.accent)
            }
            .accessibilityLabel(rec.isRecording ? "Stop dictation" : "Start dictation")
            .disabled(rec.onDeviceOnly == false)

            HStack {
                Button(copied ? "Copied" : "Copy") {
                    UIPasteboard.general.string = rec.text; copied = true
                }
                Button(saved ? "Saved" : "Save as note") { saved = Adapters.saveNote(rec.text) }
                Button("Clear", role: .destructive) { rec.text = ""; copied = false; saved = false }
            }
            .buttonStyle(.bordered)
            .disabled(rec.text.isEmpty || rec.isRecording)

            Text("Copied text is ready to paste when you switch back. Speech is recognised on this iPhone and never sent anywhere.")
                .font(.caption).foregroundStyle(Theme.sub).multilineTextAlignment(.center)
        }
        .padding()
        .background(Theme.bg)
        .navigationTitle("Dictate")
        .onChange(of: rec.isRecording) { recording in
            // Finished: hand the text back the way it was asked for.
            guard !recording, !rec.text.isEmpty else { return }
            UIPasteboard.general.string = rec.text; copied = true
            if saveAsNoteDefault { saved = Adapters.saveNote(rec.text) }
        }
        .onDisappear { rec.stop() }
    }

    private var placeholder: String { rec.isRecording ? "Listening…" : "Tap the microphone and speak." }
}

@MainActor
final class Dictation: ObservableObject {
    @Published var text = ""
    @Published var isRecording = false
    @Published var error: String?
    /// nil until checked; false when on-device recognition is unavailable (we never fall back to the server).
    @Published var onDeviceOnly: Bool?

    private let engine = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private let recognizer = SFSpeechRecognizer(locale: Locale.current) ?? SFSpeechRecognizer(locale: Locale(identifier: "en-US"))

    func start() {
        error = nil
        SFSpeechRecognizer.requestAuthorization { status in
            Task { @MainActor in
                guard status == .authorized else { self.error = "Allow Speech Recognition for Clackpad in Settings to dictate."; return }
                self.requestMic()
            }
        }
    }

    private func requestMic() {
        AVAudioSession.sharedInstance().requestRecordPermission { ok in
            Task { @MainActor in
                guard ok else { self.error = "Allow the Microphone for Clackpad in Settings to dictate."; return }
                self.begin()
            }
        }
    }

    private func begin() {
        guard let recognizer, recognizer.isAvailable else { error = "Speech recognition isn't available right now."; return }
        guard recognizer.supportsOnDeviceRecognition else { onDeviceOnly = false; return }
        onDeviceOnly = true
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement, options: .duckOthers)
            try session.setActive(true, options: .notifyOthersOnDeactivation)
            let req = SFSpeechAudioBufferRecognitionRequest()
            req.shouldReportPartialResults = true
            req.requiresOnDeviceRecognition = true
            if #available(iOS 16, *) { req.addsPunctuation = true }
            request = req
            let prefix = text.isEmpty ? "" : text + " "
            task = recognizer.recognitionTask(with: req) { [weak self] result, err in
                Task { @MainActor in
                    guard let self else { return }
                    if let result { self.text = prefix + result.bestTranscription.formattedString }
                    if err != nil || result?.isFinal == true { self.finish() }
                }
            }
            let input = engine.inputNode
            let format = input.outputFormat(forBus: 0)
            input.removeTap(onBus: 0)
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { [weak req] buf, _ in req?.append(buf) }
            engine.prepare()
            try engine.start()
            isRecording = true
        } catch {
            self.error = "Couldn't start the microphone."
            finish()
        }
    }

    func stop() {
        guard isRecording else { return }
        // Stop listening; the recogniser then delivers its final result, which calls finish().
        if engine.isRunning { engine.stop() }
        engine.inputNode.removeTap(onBus: 0)
        request?.endAudio()
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in
            if self?.isRecording == true { self?.finish() }   // no final result came: don't hang
        }
    }

    private func finish() {
        if engine.isRunning { engine.stop() }
        engine.inputNode.removeTap(onBus: 0)
        request = nil
        task?.finish(); task = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        isRecording = false
    }
}
