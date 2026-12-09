#if canImport(UIKit)
import AVFoundation
import ClackpadCore

/// Spoken key / word echo (`speech_echo`: off / char / word) and ToolsHost.speak. Port of
/// HorizKeebService.ensureTts + speak (TextToSpeech QUEUE_ADD): AVSpeechSynthesizer queues
/// utterances the same way. Created lazily on first use. UNVERIFIED on device: audio
/// output from a keyboard extension may need Full Access.
public final class SpeechEcho {
    private var synth: AVSpeechSynthesizer?
    public init() {}

    public func speak(_ text: String) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        let s = synth ?? AVSpeechSynthesizer()
        synth = s
        let u = AVSpeechUtterance(string: t)
        u.rate = AVSpeechUtteranceDefaultSpeechRate
        s.speak(u)
    }

    public func stop() {
        synth?.stopSpeaking(at: .immediate)
        synth = nil
    }
}
#endif
