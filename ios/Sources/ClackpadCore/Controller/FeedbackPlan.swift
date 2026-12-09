import Foundation

/// What one feedback event ("key", "del", "enter", "action", "suggest", "autocorrect",
/// "trackpad", "trackball", "swipe", "space") should do. Port of
/// HorizKeebService.doVibrate + playKeySound, with Haptics.kt's style vocabulary
/// ("auto", "click", "tick", "soft", "heavy", "double", "custom").
public struct FeedbackPlan: Equatable, Sendable {
    /// nil = no vibration.
    public var haptic: Haptic?
    /// nil = no key sound; else "system" | "clack" | "thock" | "tick" | "click" | "type" | "soft" | "custom".
    public var sound: String?

    public struct Haptic: Equatable, Sendable {
        public var style: String        // auto | click | tick | soft | heavy | double | custom
        public var intensity: Double    // 0...1
        public var baseMs: Int          // Haptics.playAuto base duration
    }

    public static func make(type: String, prefs p: Prefs, pro: Bool) -> FeedbackPlan {
        FeedbackPlan(haptic: haptic(type: type, prefs: p), sound: sound(type: type, prefs: p, pro: pro))
    }

    /// playKeySound: only real key presses click; "custom" needs Pro.
    public static func sound(type: String, prefs p: Prefs, pro: Bool) -> String? {
        guard ["key", "del", "enter", "space"].contains(type) else { return nil }
        let choice = p.string("key_sound", "off")
        if choice == "off" { return nil }
        if choice == "custom" && !pro { return nil }
        return choice
    }

    public static func haptic(type: String, prefs p: Prefs) -> Haptic? {
        guard p.bool("vibrate_on", true) else { return nil }
        if type == "autocorrect" && !p.bool("vibrate_autocorrect", false) { return nil }
        let master = p.int("haptics_intensity_int", 7)
        guard master > 0 else { return nil }
        let actKey: String
        switch type {
        case "del": actKey = "hap_del"
        case "enter", "action": actKey = "hap_enter"
        case "suggest", "autocorrect": actKey = "hap_suggest"
        case "trackpad": actKey = "hap_trackpad"
        case "trackball": actKey = "hap_trackball"
        default: actKey = "hap_key"
        }
        let actDef: Int
        switch type { case "trackpad": actDef = 2; case "trackball": actDef = 5; default: actDef = 10 }
        let act = p.int(actKey, actDef)
        guard act > 0 else { return nil }
        let intensity = (Double(min(master, 10)) / 10) * (Double(min(act, 10)) / 10)
        let base: Int
        switch type {
        case "del": base = 9
        case "action", "enter": base = 20
        case "suggest", "autocorrect": base = 16
        case "swipe": base = 26
        case "trackpad": base = 8
        case "trackball": base = 12
        default: base = 13
        }
        let perStyle = p.string(actKey.replacingOccurrences(of: "hap_", with: "hap_style_"), "")
        let style = perStyle.isEmpty ? p.string("haptic_effect", "auto") : perStyle
        return Haptic(style: style, intensity: intensity, baseMs: base)
    }

    /// The custom waveform (`custom_haptic`, Haptics.playCustom JSON) as (seconds, 0...1) on/off pairs.
    public static func customWaveform(_ json: String?, intensity: Double) -> [(duration: Double, amplitude: Double)]? {
        guard let json, let d = json.data(using: .utf8),
              let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
              let t = o["timings"] as? [Any], !t.isEmpty else { return nil }
        let timings = t.prefix(64).map { min(max(($0 as? NSNumber)?.doubleValue ?? 0, 0), 2000) / 1000 }
        let amps = (o["amplitudes"] as? [Any])?.map { min(max(($0 as? NSNumber)?.doubleValue ?? 0, 0), 255) / 255 }
        let scale = min(max(intensity, 0.05), 1)
        return timings.enumerated().map { i, dur in
            // createWaveform without amplitudes alternates off/on starting with off.
            let a = amps.flatMap { i < $0.count ? $0[i] : nil } ?? (i % 2 == 1 ? 1 : 0)
            return (dur, a * scale)
        }
    }
}

/// Short synthetic key-click sounds as 16-bit mono WAV data, used when the Android
/// `res/raw/snd_*.wav` files are not bundled. Pure maths so it is testable on Linux.
public enum KeySoundSynth {
    public static let styles = ["clack", "thock", "tick", "click", "type", "soft"]

    public static func wav(style: String, sampleRate: Int = 44_100) -> Data {
        // (duration s, base frequency Hz, noise mix, decay rate)
        let p: (Double, Double, Double, Double)
        switch style {
        case "thock": p = (0.060, 180, 0.25, 70)
        case "tick": p = (0.018, 3200, 0.35, 260)
        case "click": p = (0.025, 2000, 0.45, 200)
        case "type": p = (0.040, 900, 0.65, 110)
        case "soft": p = (0.035, 600, 0.20, 120)
        default: p = (0.045, 1200, 0.55, 120)        // clack
        }
        let n = Int(p.0 * Double(sampleRate))
        var seed: UInt32 = 0x9E3779B9
        var samples = [Int16](repeating: 0, count: n)
        for i in 0..<n {
            let t = Double(i) / Double(sampleRate)
            seed = seed &* 1_664_525 &+ 1_013_904_223
            let noise = Double(Int32(bitPattern: seed)) / Double(Int32.max)
            let tone = sin(2 * Double.pi * p.1 * t)
            let env = exp(-p.3 * t)
            let v = ((1 - p.2) * tone + p.2 * noise) * env * 0.8
            samples[i] = Int16(max(-1, min(1, v)) * Double(Int16.max))
        }
        var d = Data()
        func u32(_ v: UInt32) { var x = v.littleEndian; d.append(Data(bytes: &x, count: 4)) }
        func u16(_ v: UInt16) { var x = v.littleEndian; d.append(Data(bytes: &x, count: 2)) }
        d.append(contentsOf: Array("RIFF".utf8)); u32(UInt32(36 + n * 2))
        d.append(contentsOf: Array("WAVE".utf8))
        d.append(contentsOf: Array("fmt ".utf8)); u32(16); u16(1); u16(1)
        u32(UInt32(sampleRate)); u32(UInt32(sampleRate * 2)); u16(2); u16(16)
        d.append(contentsOf: Array("data".utf8)); u32(UInt32(n * 2))
        for s in samples { u16(UInt16(bitPattern: s)) }
        return d
    }
}
