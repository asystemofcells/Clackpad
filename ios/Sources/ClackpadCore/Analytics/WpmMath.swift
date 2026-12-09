import Foundation

/// Typing-speed arithmetic: `wpm = (chars / 5) / minutes`, idle gaps over 2 s are not typing, a backspace takes one
/// character back off the burst's net total. Kotlin source: WpmMath.kt.
public enum WpmMath {
    public static let IDLE_CAP_MS: Int64 = 2_000
    public static let MIN_BURST_CHARS: Int64 = 15
    public static let MIN_BURST_MS: Int64 = 3_000
    public static let MIN_DAY_CHARS: Int64 = 20
    public static let MIN_DAY_MS: Int64 = 15_000

    /// Java `Math.round(double)`.
    static func jround(_ v: Double) -> Int64 { Int64((v + 0.5).rounded(.down)) }

    public static func wpm(_ chars: Int64, _ activeMs: Int64, minChars: Int64 = MIN_DAY_CHARS, minMs: Int64 = MIN_DAY_MS) -> Double? {
        if chars < minChars || activeMs < minMs || activeMs <= 0 { return nil }
        return (Double(chars) / 5.0) / (Double(activeMs) / 60_000.0)
    }

    /// What a [Meter] hands over when drained. Kotlin source: WpmMath.kt (`Sample`).
    public struct Sample: Equatable {
        public let chars: Int64, activeMs: Int64, bestWpm10: Int64
        public var isEmpty: Bool { chars == 0 && activeMs == 0 && bestWpm10 == 0 }
    }

    /// The key-path accumulator (one thread only, no allocation). Kotlin source: WpmMath.kt (`Meter`).
    public final class Meter {
        private let idleCapMs: Int64
        private var last: Int64 = -1
        private var burstChars: Int64 = 0
        private var burstMs: Int64 = 0
        private var chars: Int64 = 0
        private var ms: Int64 = 0
        private var best10: Int64 = 0
        public init(idleCapMs: Int64 = WpmMath.IDLE_CAP_MS) { self.idleCapMs = idleCapMs }

        public func key(_ now: Int64, _ n: Int = 1) {
            if !advance(now) { return }
            burstChars += Int64(n); chars += Int64(n)
        }
        public func backspace(_ now: Int64) {
            if !advance(now) { return }
            if burstChars > 0 { burstChars -= 1; chars -= 1 }
        }
        private func advance(_ now: Int64) -> Bool {
            let gap = last < 0 ? -1 : now - last
            last = now
            if gap < 0 || gap > idleCapMs { closeBurst(); return false }
            ms += gap; burstMs += gap
            return true
        }
        private func closeBurst() { scoreBurst(); burstChars = 0; burstMs = 0 }
        private func scoreBurst() {
            if burstChars >= WpmMath.MIN_BURST_CHARS && burstMs >= WpmMath.MIN_BURST_MS {
                let w10 = WpmMath.jround((Double(burstChars) / 5.0) / (Double(burstMs) / 60_000.0) * 10.0)
                if w10 > best10 { best10 = w10 }
            }
        }
        public func finish() { closeBurst(); last = -1 }
        public func drain() -> Sample {
            scoreBurst()
            let s = Sample(chars: chars, activeMs: ms, bestWpm10: best10)
            chars = 0; ms = 0; best10 = 0
            return s
        }
    }

    public enum Trend: String { case UP, DOWN, FLAT, UNKNOWN }

    /// [values] oldest first, nil = no data that day.
    public static func trend(_ values: [Double?], window: Int = 7, flatPct: Double = 3.0) -> Trend {
        let w = max(1, window)
        let recent = values.suffix(w).compactMap { $0 }
        let before = values.dropLast(w).suffix(w).compactMap { $0 }
        if recent.count < 2 || before.count < 2 { return .UNKNOWN }
        let a = recent.reduce(0, +) / Double(recent.count)
        let b = before.reduce(0, +) / Double(before.count)
        if b <= 0 { return .UNKNOWN }
        let pct = (a - b) / b * 100.0
        if pct > flatPct { return .UP }
        if pct < -flatPct { return .DOWN }
        return .FLAT
    }
}
