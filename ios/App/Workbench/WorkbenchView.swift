import SwiftUI
import AVFoundation
import CoreHaptics
import UniformTypeIdentifiers
import ClackpadCore

/// Audio Effects & Haptics Workbench (Pro). On Android this is a separate designer app whose
/// exports the Feedback section imports (FEATURES.md §15, flagged "coming soon"); on iOS it
/// lives here. Sounds are synthesised by ClickSoundDesign (ClackpadCore) and saved as WAV +
/// JSON into AppGroup/sounds; haptics are HapticCurve points saved as Android's waveform
/// JSON in `custom_haptic`, which the keyboard's HapticsService plays as style "custom".
struct WorkbenchView: View {
    @EnvironmentObject var model: AppModel
    @State private var tab = 0

    var body: some View {
        Group {
            if model.isPro {
                VStack(spacing: 0) {
                    Picker("", selection: $tab) { Text("Key sound").tag(0); Text("Haptic").tag(1) }
                        .pickerStyle(.segmented).padding()
                    if tab == 0 { SoundDesigner() } else { HapticDesigner() }
                }
            } else {
                ProView(highlight: "The Audio Effects & Haptics Workbench")
            }
        }
        .background(Theme.bg)
        .navigationTitle("Workbench")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Sound

struct SoundDesigner: View {
    @EnvironmentObject var model: AppModel
    @StateObject private var player = ClickPlayer()
    @State private var d = ClickSoundDesign.presets[0]
    @State private var message: String?

    var body: some View {
        List {
            Section("Start from") {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach(ClickSoundDesign.presets, id: \.name) { p in
                            Button(p.name) { d = p; player.play(d) }.buttonStyle(.bordered)
                        }
                    }
                }
            }
            Section("Shape") {
                slider("Tone", $d.toneHz, 40...8000, "%.0f Hz")
                slider("Pitch drop", $d.pitchDrop, -1...0.95, "%.2f")
                slider("Noise", $d.noiseMix, 0...1, "%.2f")
                slider("Brightness", $d.brightness, 0...1, "%.2f")
                slider("Attack", $d.attackMs, 0...20, "%.1f ms")
                slider("Decay", $d.decayMs, 3...400, "%.0f ms")
                slider("Echo delay", $d.echoMs, 0...120, "%.0f ms")
                slider("Echo level", $d.echoLevel, 0...1, "%.2f")
                slider("Volume", $d.gain, 0...1, "%.2f")
            }
            Section {
                TextField("Name", text: $d.name)
                Button { player.play(d) } label: { Label("Play", systemImage: "play.fill") }
                Button { save() } label: { Label("Use as my key sound", systemImage: "checkmark.circle") }
                if let message { Text(message).font(.caption).foregroundStyle(Theme.accent) }
            } footer: {
                Text("Saved on this iPhone. The keyboard plays custom sounds with Full Access when the ringer is on.")
            }
        }
    }

    private func slider(_ title: String, _ v: Binding<Double>, _ r: ClosedRange<Double>, _ fmt: String) -> some View {
        VStack(alignment: .leading) {
            HStack { Text(title); Spacer(); Text(String(format: fmt, v.wrappedValue)).monospacedDigit().foregroundStyle(Theme.sub) }
            Slider(value: v, in: r, onEditingChanged: { editing in if !editing { player.play(d) } })
        }
    }

    private func save() {
        let c = d.clamped()
        let safe = c.name.filter { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }
        let base = "workbench_" + (safe.isEmpty ? "sound" : safe)
        let dir = AppGroup.directory(.sounds)
        do {
            try c.wavData().write(to: dir.appendingPathComponent(base + ".wav"), options: .atomic)
            try JSONEncoder().encode(c).write(to: dir.appendingPathComponent(base + ".json"), options: .atomic)
            model.write("key_sound_custom", base + ".wav")
            model.write("key_sound", "custom")
            message = "Saved. Clackpad now plays “\(c.name)”."
        } catch {
            message = "Couldn't save the sound."
        }
    }
}

@MainActor
final class ClickPlayer: ObservableObject {
    private let engine = AVAudioEngine()
    private let node = AVAudioPlayerNode()
    private lazy var format = AVAudioFormat(standardFormatWithSampleRate: Double(ClickSoundDesign.sampleRate), channels: 1)!

    init() {
        engine.attach(node)
        engine.connect(node, to: engine.mainMixerNode, format: format)
    }

    func play(_ d: ClickSoundDesign) {
        let samples = d.render()
        guard let buf = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count)) else { return }
        buf.frameLength = AVAudioFrameCount(samples.count)
        samples.withUnsafeBufferPointer { src in buf.floatChannelData![0].update(from: src.baseAddress!, count: samples.count) }
        do {
            try AVAudioSession.sharedInstance().setCategory(.ambient)
            if !engine.isRunning { try engine.start() }
            node.stop()
            node.scheduleBuffer(buf, completionHandler: nil)
            node.play()
        } catch {}
    }
}

// MARK: - Haptics

struct HapticDesigner: View {
    @EnvironmentObject var model: AppModel
    @State private var curve = HapticCurve.presets[0]
    @State private var importing = false
    @State private var message: String?
    @State private var engine: CHHapticEngine?
    private let supported = CHHapticEngine.capabilitiesForHardware().supportsHaptics

    var body: some View {
        List {
            if !supported {
                Section { Text("This device has no Taptic Engine, so previews are silent. You can still design and save.").font(.caption).foregroundStyle(Theme.sub) }
            }
            Section("Start from") {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach(HapticCurve.presets, id: \.name) { p in
                            Button(p.name) { curve = p; play() }.buttonStyle(.bordered)
                        }
                    }
                }
            }
            Section("Curve") {
                CurveSketch(curve: curve).frame(height: 80)
                ForEach(curve.points.indices, id: \.self) { i in
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Point \(i + 1) · \(Int(curve.points[i].ms)) ms").font(.caption.bold())
                        labeled("Time", $curve.points[i].ms, 0...HapticCurve.maxMs)
                        labeled("Strength", $curve.points[i].intensity, 0...1)
                        labeled("Sharpness", $curve.points[i].sharpness, 0...1)
                    }
                }
                .onDelete { curve.points.remove(atOffsets: $0) }
                Button("Add point") {
                    let last = curve.points.map(\.ms).max() ?? 0
                    curve.points.append(.init(ms: min(HapticCurve.maxMs, last + 20), intensity: 0, sharpness: 0.5))
                }
                .disabled(curve.points.count >= 16)
            }
            Section {
                TextField("Name", text: $curve.name)
                Button { play() } label: { Label("Feel it", systemImage: "hand.tap") }
                Button { save() } label: { Label("Use as my custom haptic", systemImage: "checkmark.circle") }
                Button { importing = true } label: { Label("Import a waveform (.json)", systemImage: "square.and.arrow.down") }
                if let message { Text(message).font(.caption).foregroundStyle(Theme.accent) }
            } footer: {
                Text("Pick “Custom” as a haptic style in Feedback to use it. iOS plays keyboard haptics only with Full Access; the keyboard approximates curves with taps.")
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json, .plainText]) { r in
            guard case let .success(url) = r else { return }
            let s = url.startAccessingSecurityScopedResource()
            defer { if s { url.stopAccessingSecurityScopedResource() } }
            if let t = try? String(contentsOf: url), let c = HapticCurve.fromAndroidJSON(t) { curve = c; message = "Imported “\(c.name)”." }
            else { message = "That file isn't a haptic waveform." }
        }
        .onAppear { curve = HapticCurve.fromAndroidJSON(model.prefs.string("custom_haptic", "")) ?? curve }
    }

    private func labeled(_ t: String, _ v: Binding<Double>, _ r: ClosedRange<Double>) -> some View {
        HStack { Text(t).font(.caption).frame(width: 70, alignment: .leading); Slider(value: v, in: r) }
    }

    private func save() {
        model.write("custom_haptic", curve.androidJSON())
        message = "Saved as your custom haptic."
    }

    private func play() {
        guard supported else { return }
        do {
            if engine == nil { engine = try CHHapticEngine(); engine?.isAutoShutdownEnabled = true }
            try engine?.start()
            let events = curve.events().map { e in
                CHHapticEvent(eventType: .hapticContinuous, parameters: [
                    CHHapticEventParameter(parameterID: .hapticIntensity, value: Float(e.intensity)),
                    CHHapticEventParameter(parameterID: .hapticSharpness, value: Float(e.sharpness)),
                ], relativeTime: e.time, duration: max(0.01, e.duration))
            }
            guard !events.isEmpty else { return }
            let player = try engine?.makePlayer(with: CHHapticPattern(events: events, parameters: []))
            try player?.start(atTime: CHHapticTimeImmediate)
        } catch {
            message = "Couldn't play that haptic."
        }
    }
}

struct CurveSketch: View {
    let curve: HapticCurve
    var body: some View {
        Canvas { ctx, size in
            let pts = curve.points.sorted { $0.ms < $1.ms }
            let maxMs = max(curve.durationMs, 1)
            var path = Path()
            for (i, p) in pts.enumerated() {
                let pt = CGPoint(x: size.width * p.ms / maxMs, y: size.height * (1 - p.intensity))
                if i == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
            }
            ctx.stroke(path, with: .color(Theme.accent), lineWidth: 2)
        }
        .background(RoundedRectangle(cornerRadius: 10).fill(Theme.card))
        .accessibilityLabel("Haptic curve, \(Int(curve.durationMs)) milliseconds")
    }
}
