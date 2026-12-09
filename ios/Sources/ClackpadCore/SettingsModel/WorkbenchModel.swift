import Foundation

// Audio Effects & Haptics Workbench (Pro), UIKit-free half. Android's Workbench is an
// external designer whose export the Feedback section imports
// ({"name","timings":[ms],"amplitudes":[0-255]} into `custom_haptic`, a sound file into
// `key_sound_custom`). On iOS the designer lives in the app: these types synthesise a key
// click to 16-bit PCM WAV and describe a haptic curve that converts both to Android's
// waveform JSON and to Core Haptics events. See docs/port/app-settings-api.md.

/// Parameters of a synthesised key click. All fields are plain numbers so a design can be
/// stored as JSON next to its WAV and re-opened.
public struct ClickSoundDesign: Codable, Equatable, Sendable {
    public var name: String
    /// Body tone frequency (Hz) and how far it falls during the click (0...1 of itself).
    public var toneHz: Double
    public var pitchDrop: Double
    /// 0 = pure tone, 1 = pure noise.
    public var noiseMix: Double
    /// Noise brightness: one-pole low-pass amount (0 dark ... 1 bright).
    public var brightness: Double
    public var attackMs: Double
    public var decayMs: Double
    /// A second, delayed transient (switch bottom-out / spring) and its level.
    public var echoMs: Double
    public var echoLevel: Double
    /// Output gain 0...1.
    public var gain: Double

    public init(name: String, toneHz: Double, pitchDrop: Double, noiseMix: Double, brightness: Double,
                attackMs: Double, decayMs: Double, echoMs: Double, echoLevel: Double, gain: Double) {
        self.name = name; self.toneHz = toneHz; self.pitchDrop = pitchDrop; self.noiseMix = noiseMix
        self.brightness = brightness; self.attackMs = attackMs; self.decayMs = decayMs
        self.echoMs = echoMs; self.echoLevel = echoLevel; self.gain = gain
    }

    public static let presets: [ClickSoundDesign] = [
        .init(name: "Thock", toneHz: 180, pitchDrop: 0.35, noiseMix: 0.35, brightness: 0.25, attackMs: 1, decayMs: 55, echoMs: 0, echoLevel: 0, gain: 0.9),
        .init(name: "Clack", toneHz: 900, pitchDrop: 0.2, noiseMix: 0.6, brightness: 0.7, attackMs: 0.5, decayMs: 35, echoMs: 14, echoLevel: 0.45, gain: 0.85),
        .init(name: "Tick", toneHz: 3200, pitchDrop: 0.05, noiseMix: 0.3, brightness: 0.9, attackMs: 0.2, decayMs: 12, echoMs: 0, echoLevel: 0, gain: 0.7),
        .init(name: "Typewriter", toneHz: 1400, pitchDrop: 0.3, noiseMix: 0.75, brightness: 0.8, attackMs: 0.3, decayMs: 45, echoMs: 22, echoLevel: 0.6, gain: 0.9),
        .init(name: "Bubble", toneHz: 420, pitchDrop: -0.6, noiseMix: 0.05, brightness: 0.2, attackMs: 3, decayMs: 70, echoMs: 0, echoLevel: 0, gain: 0.8),
    ]

    public static let sampleRate = 44_100

    /// Clamp every field to a sane range (imported JSON is untrusted).
    public func clamped() -> ClickSoundDesign {
        func c(_ v: Double, _ lo: Double, _ hi: Double) -> Double { v.isFinite ? min(hi, max(lo, v)) : lo }
        return .init(name: String(name.prefix(40)), toneHz: c(toneHz, 40, 8000), pitchDrop: c(pitchDrop, -1, 0.95),
                     noiseMix: c(noiseMix, 0, 1), brightness: c(brightness, 0, 1), attackMs: c(attackMs, 0, 20),
                     decayMs: c(decayMs, 3, 400), echoMs: c(echoMs, 0, 120), echoLevel: c(echoLevel, 0, 1), gain: c(gain, 0, 1))
    }

    /// Mono samples in -1...1. Deterministic (seeded noise) so the same design always
    /// renders the same file.
    public func render() -> [Float] {
        let d = clamped()
        let sr = Double(Self.sampleRate)
        let mainLen = (d.attackMs + d.decayMs * 5) / 1000
        let total = Int(((d.echoLevel > 0 ? d.echoMs / 1000 : 0) + mainLen) * sr) + 1
        var out = [Float](repeating: 0, count: max(total, 1))
        var seed: UInt32 = 0x9E3779B9
        func noise() -> Double { seed = seed &* 1664525 &+ 1013904223; return Double(seed) / Double(UInt32.max) * 2 - 1 }
        func strike(offset: Int, level: Double) {
            var phase = 0.0, lp = 0.0
            let alpha = 0.05 + 0.95 * d.brightness
            let n = Int(mainLen * sr)
            for i in 0..<n where offset + i < out.count {
                let t = Double(i) / sr
                let env: Double
                if t * 1000 < d.attackMs { env = d.attackMs > 0 ? t * 1000 / d.attackMs : 1 }
                else { env = exp(-(t * 1000 - d.attackMs) / d.decayMs) }
                let f = d.toneHz * (1 - d.pitchDrop * min(1, t * 1000 / max(d.decayMs, 1)))
                phase += 2 * .pi * f / sr
                lp += alpha * (noise() - lp)
                let s = (1 - d.noiseMix) * sin(phase) + d.noiseMix * lp
                out[offset + i] += Float(s * env * level)
            }
        }
        strike(offset: 0, level: 1)
        if d.echoLevel > 0 { strike(offset: Int(d.echoMs / 1000 * sr), level: d.echoLevel) }
        let peak = out.map { abs($0) }.max() ?? 0
        let norm = peak > 0 ? Float(d.gain) / peak : 0
        return out.map { $0 * norm }
    }

    /// The design as a WAV file (RIFF, 16-bit PCM, mono, 44.1 kHz).
    public func wavData() -> Data { WavEncoder.encode(render(), sampleRate: Self.sampleRate) }
}

public enum WavEncoder {
    public static func encode(_ samples: [Float], sampleRate: Int) -> Data {
        var d = Data()
        func u32(_ v: UInt32) { var x = v.littleEndian; withUnsafeBytes(of: &x) { d.append(contentsOf: $0) } }
        func u16(_ v: UInt16) { var x = v.littleEndian; withUnsafeBytes(of: &x) { d.append(contentsOf: $0) } }
        let dataBytes = UInt32(samples.count * 2)
        d.append(contentsOf: Array("RIFF".utf8)); u32(36 + dataBytes); d.append(contentsOf: Array("WAVE".utf8))
        d.append(contentsOf: Array("fmt ".utf8)); u32(16); u16(1); u16(1); u32(UInt32(sampleRate)); u32(UInt32(sampleRate * 2)); u16(2); u16(16)
        d.append(contentsOf: Array("data".utf8)); u32(dataBytes)
        for s in samples {
            let v = Int16(max(-1, min(1, s)) * Float(Int16.max))
            u16(UInt16(bitPattern: v))
        }
        return d
    }
}

/// A designed haptic: a curve of (time, intensity, sharpness) points, linearly interpolated.
public struct HapticCurve: Equatable, Sendable {
    public struct Point: Equatable, Sendable {
        public var ms: Double, intensity: Double, sharpness: Double
        public init(ms: Double, intensity: Double, sharpness: Double) { self.ms = ms; self.intensity = intensity; self.sharpness = sharpness }
    }
    public var name: String
    public var points: [Point]
    public init(name: String, points: [Point]) { self.name = name; self.points = points }

    public static let presets: [HapticCurve] = [
        .init(name: "Crisp", points: [.init(ms: 0, intensity: 1, sharpness: 0.9), .init(ms: 12, intensity: 0, sharpness: 0.9)]),
        .init(name: "Thud", points: [.init(ms: 0, intensity: 0.9, sharpness: 0.1), .init(ms: 30, intensity: 0.5, sharpness: 0.1), .init(ms: 60, intensity: 0, sharpness: 0.1)]),
        .init(name: "Double tap", points: [.init(ms: 0, intensity: 1, sharpness: 0.7), .init(ms: 10, intensity: 0, sharpness: 0.7),
                                           .init(ms: 60, intensity: 0, sharpness: 0.7), .init(ms: 61, intensity: 0.8, sharpness: 0.7), .init(ms: 72, intensity: 0, sharpness: 0.7)]),
        .init(name: "Swell", points: [.init(ms: 0, intensity: 0.1, sharpness: 0.3), .init(ms: 60, intensity: 0.9, sharpness: 0.5), .init(ms: 90, intensity: 0, sharpness: 0.5)]),
    ]

    public static let stepMs = 10.0
    public static let maxMs = 1000.0

    var sorted: [Point] {
        points.filter { $0.ms.isFinite && $0.ms >= 0 && $0.ms <= Self.maxMs }
            .map { Point(ms: $0.ms, intensity: min(1, max(0, $0.intensity)), sharpness: min(1, max(0, $0.sharpness))) }
            .sorted { $0.ms < $1.ms }
    }

    public var durationMs: Double { sorted.last?.ms ?? 0 }

    /// Interpolated (intensity, sharpness) at `ms`.
    public func value(at ms: Double) -> (Double, Double) {
        let p = sorted
        guard let first = p.first else { return (0, 0) }
        if ms <= first.ms { return (first.intensity, first.sharpness) }
        for i in 1..<p.count where ms <= p[i].ms {
            let a = p[i - 1], b = p[i]
            let f = b.ms > a.ms ? (ms - a.ms) / (b.ms - a.ms) : 1
            return (a.intensity + (b.intensity - a.intensity) * f, a.sharpness + (b.sharpness - a.sharpness) * f)
        }
        return (p[p.count - 1].intensity, p[p.count - 1].sharpness)
    }

    /// Segments of `stepMs` (merged when equal), as Android's Vibrator waveform wants them.
    public func segments() -> [(ms: Int, amplitude: Int, sharpness: Double)] {
        let total = durationMs
        guard total > 0 else {
            if let p = sorted.first, p.intensity > 0 { return [(10, Int((p.intensity * 255).rounded()), p.sharpness)] }
            return []
        }
        var out: [(ms: Int, amplitude: Int, sharpness: Double)] = []
        var t = 0.0
        while t < total {
            let (i, s) = value(at: t + Self.stepMs / 2)
            let amp = Int((i * 255).rounded())
            if let last = out.last, last.amplitude == amp { out[out.count - 1].ms += Int(Self.stepMs) }
            else { out.append((Int(Self.stepMs), amp, s)) }
            t += Self.stepMs
        }
        return out
    }

    /// Android Workbench JSON (`custom_haptic`), plus an iOS-only "sharpness" array.
    public func androidJSON() -> String {
        let seg = segments()
        let obj: [String: Any] = ["name": name, "timings": seg.map { $0.ms }, "amplitudes": seg.map { $0.amplitude },
                                  "sharpness": seg.map { ($0.sharpness * 100).rounded() / 100 }]
        guard let d = try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys]) else { return "{}" }
        return String(data: d, encoding: .utf8) ?? "{}"
    }

    /// Read `custom_haptic` (Android export or ours) back into a curve.
    public static func fromAndroidJSON(_ raw: String) -> HapticCurve? {
        guard let o = SettingsJSON.parseObject(raw),
              let timings = (o["timings"] as? [Any])?.compactMap({ ($0 as? NSNumber)?.doubleValue }),
              let amps = (o["amplitudes"] as? [Any])?.compactMap({ ($0 as? NSNumber)?.doubleValue }),
              !timings.isEmpty, timings.count == amps.count else { return nil }
        let sharp = (o["sharpness"] as? [Any])?.compactMap { ($0 as? NSNumber)?.doubleValue }
        var pts: [Point] = []
        var t = 0.0
        for (i, dur) in timings.enumerated() {
            let a = min(1, max(0, amps[i] / 255))
            let s = (sharp != nil && i < sharp!.count) ? sharp![i] : 0.5
            pts.append(Point(ms: t, intensity: a, sharpness: s))
            t += max(0, dur)
            pts.append(Point(ms: max(t - 0.001, 0), intensity: a, sharpness: s))
            if t > maxMs { break }
        }
        return HapticCurve(name: o["name"] as? String ?? "Imported", points: pts)
    }

    /// Core Haptics-ready events: continuous events per non-zero segment (seconds).
    public func events() -> [(time: Double, duration: Double, intensity: Double, sharpness: Double)] {
        var t = 0.0
        var out: [(time: Double, duration: Double, intensity: Double, sharpness: Double)] = []
        for s in segments() {
            if s.amplitude > 0 { out.append((t / 1000, Double(s.ms) / 1000, Double(s.amplitude) / 255, s.sharpness)) }
            t += Double(s.ms)
        }
        return out
    }
}
