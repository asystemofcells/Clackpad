import Foundation

/// Spacebar slide-aside and animation maths. Port of SpaceBarFxMath.kt.
public enum SpaceBarFxMath {
    public static let pullH = 28.0
    public static let pullV = 34.0
    public static let deadZone = 10.0
    public static let settleDu = 1.0
    public static let burstCount = 8
    public static let burstDX = 64.0
    public static let burstDY = 26.0

    public static func capOffset(_ dx: Double, _ dy: Double, capW: Double, capH: Double) -> (Double, Double) {
        if hypot(dx, dy) < deadZone { return (0, 0) }
        let horiz = abs(dx) > abs(dy)
        return horiz ? (kclamp(dx, -capW * 0.45, capW * 0.45), 0) : (0, kclamp(dy, -capH * 1.05, capH * 1.05))
    }
    public static func settleWeight(_ offsetDu: Double) -> Double {
        let s = kclamp(offsetDu / settleDu, 0, 1)
        return s * s * (3 - 2 * s)
    }
    public static func isArmed(_ dx: Double, _ dy: Double) -> Bool {
        abs(dx) > abs(dy) ? abs(dx) >= pullH : abs(dy) >= pullV
    }
    /// The glyph the revealed well shows for a pull (NativeKeyboardView `spaceWellGlyph`).
    public static func wellGlyph(_ dx: Double, _ dy: Double) -> String? {
        if hypot(dx, dy) < deadZone { return nil }
        return abs(dx) > abs(dy) ? (dx > 0 ? "," : ".") : (dy > 0 ? "EN" : "✱")
    }
    public static func cubicBezier(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double, _ x: Double) -> Double {
        let target = kclamp(x, 0, 1)
        func at(_ t: Double, _ p1: Double, _ p2: Double) -> Double {
            let mt = 1 - t
            return 3 * mt * mt * t * p1 + 3 * mt * t * t * p2 + t * t * t
        }
        var t = target
        for _ in 0..<10 {
            let xt = at(t, x1, x2) - target
            let d = 3 * (1 - t) * (1 - t) * x1 + 6 * (1 - t) * t * (x2 - x1) + 3 * t * t * (1 - x2)
            if d == 0 { continue }
            t = kclamp(t - xt / d, 0, 1)
        }
        return at(t, y1, y2)
    }
    public static func snapBackProgress(_ elapsedMs: Double) -> Double { cubicBezier(0.2, 0.9, 0.3, 1.0, kclamp(elapsedMs / 160, 0, 1)) }

    public static func pulseColor(_ elapsedMs: Double, _ c0: UInt32, _ c33: UInt32, _ c66: UInt32) -> UInt32 {
        let period = 2000.0
        var t = elapsedMs.truncatingRemainder(dividingBy: period)
        if t < 0 { t += period }
        let marks = [0, period * 0.33, period * 0.66, period]
        let colors = [c0, c33, c66, c0]
        var seg = marks.count - 2
        for i in 0..<(marks.count - 1) where t <= marks[i + 1] { seg = i; break }
        let frac = marks[seg + 1] > marks[seg] ? kclamp((t - marks[seg]) / (marks[seg + 1] - marks[seg]), 0, 1) : 0
        let eased = (1 - cos(Double.pi * frac)) / 2
        return lerpColor(colors[seg], colors[seg + 1], eased)
    }
    static func lerpColor(_ from: UInt32, _ to: UInt32, _ f: Double) -> UInt32 {
        func ch(_ c: UInt32, _ s: UInt32) -> Int { Int((c >> s) & 0xFF) }
        func mix(_ a: Int, _ b: Int) -> Int { kclamp(Int((Double(a) + Double(b - a) * f).rounded(.toNearestOrAwayFromZero)), 0, 255) }
        return BoardColor.argb(mix(ch(from, 24), ch(to, 24)), mix(ch(from, 16), ch(to, 16)), mix(ch(from, 8), ch(to, 8)), mix(ch(from, 0), ch(to, 0)))
    }
    public static func burstOffsets() -> [(Double, Double)] {
        (0..<burstCount).map { i in
            let ang = Double(i) / Double(burstCount) * 2 * .pi
            return (cos(ang) * burstDX, sin(ang) * burstDY)
        }
    }
    public static func burstDelayMs(_ i: Int) -> Double { Double(i) * 8 }
    static func easeOutQuad(_ p: Double) -> Double { 1 - (1 - p) * (1 - p) }
    public static func burstScale(_ ms: Double) -> Double { 1 - 0.8 * easeOutQuad(kclamp(ms / 500, 0, 1)) }
    public static func burstOpacity(_ ms: Double) -> Double { 1 - easeOutQuad(kclamp(ms / 500, 0, 1)) }
}

/// Board lighting maths (breathing/splash/gradient/swirl). Port of KeyLightFxMath.kt.
public enum KeyLightFxMath {
    static func breathe(_ ms: Double, _ period: Double, _ a: Double, _ b: Double) -> Double {
        let half = period / 2
        var t = ms.truncatingRemainder(dividingBy: period)
        if t < 0 { t += period }
        let (from, to, frac) = t < half ? (a, b, t / half) : (b, a, (t - half) / half)
        return from + (to - from) * (1 - cos(.pi * frac)) / 2
    }
    public static func deckBrightness(_ ms: Double) -> Double { breathe(ms, 3400, 1.0, 1.16) }
    public static func capsPulseBrightness(_ ms: Double) -> Double { breathe(ms, 2200, 0.7, 1.35) }
    static func ease(_ ms: Double) -> Double { SpaceBarFxMath.easeOutQuad(kclamp(ms / 550, 0, 1)) }
    public static func splashRadiusPx(_ ms: Double) -> Double { 16 * ease(ms) }
    public static func splashOpacity(_ ms: Double) -> Double { 0.85 * (1 - ease(ms)) }
    public static func swirlHueDeg(_ ms: Double) -> Double {
        var t = ms.truncatingRemainder(dividingBy: 5000)
        if t < 0 { t += 5000 }
        return t / 5000 * 360
    }
}

/// The chin's dot-matrix display. Port of ChinDotMatrixMath.kt.
public enum ChinDotMatrixMath {
    public static let fontW = 5
    public static let fontH = 7
    public static let pitch = 7.0
    public static let radius = 2.1
    public static let dotFont: [Character: [String]] = [
        " ": [".....", ".....", ".....", ".....", ".....", ".....", "....."],
        "A": [".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
        "B": ["####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."],
        "C": [".####", "#....", "#....", "#....", "#....", "#....", ".####"],
        "D": ["###..", "#..#.", "#...#", "#...#", "#...#", "#..#.", "###.."],
        "E": ["#####", "#....", "#....", "####.", "#....", "#....", "#####"],
        "F": ["#####", "#....", "#....", "####.", "#....", "#....", "#...."],
        "G": [".####", "#....", "#....", "#.###", "#...#", "#...#", ".####"],
        "H": ["#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
        "I": ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "#####"],
        "J": ["..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##.."],
        "K": ["#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"],
        "L": ["#....", "#....", "#....", "#....", "#....", "#....", "#####"],
        "M": ["#...#", "##.##", "#.#.#", "#...#", "#...#", "#...#", "#...#"],
        "N": ["#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#", "#...#"],
        "O": [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
        "P": ["####.", "#...#", "#...#", "####.", "#....", "#....", "#...."],
        "Q": [".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#"],
        "R": ["####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"],
        "S": [".####", "#....", "#....", ".###.", "....#", "....#", "####."],
        "T": ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."],
        "U": ["#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
        "V": ["#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."],
        "W": ["#...#", "#...#", "#...#", "#.#.#", "#.#.#", "##.##", "#...#"],
        "X": ["#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"],
        "Y": ["#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."],
        "Z": ["#####", "....#", "...#.", "..#..", ".#...", "#....", "#####"],
        "0": [".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."],
        "1": ["..#..", ".##..", "..#..", "..#..", "..#..", "..#..", "#####"],
        "2": [".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"],
        "3": [".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###."],
        "4": ["...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."],
        "5": ["#####", "#....", "####.", "....#", "....#", "#...#", ".###."],
        "6": ["..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."],
        "7": ["#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."],
        "8": [".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."],
        "9": [".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."],
        ".": [".....", ".....", ".....", ".....", ".....", ".....", "..#.."],
        ",": [".....", ".....", ".....", ".....", ".....", "..#..", ".#..."],
        "!": ["..#..", "..#..", "..#..", "..#..", "..#..", ".....", "..#.."],
        "?": [".###.", "#...#", "....#", "..##.", "..#..", ".....", "..#.."],
        ":": [".....", "..#..", ".....", ".....", "..#..", ".....", "....."],
        "'": ["..#..", "..#..", ".....", ".....", ".....", ".....", "....."],
        "-": [".....", ".....", ".....", "#####", ".....", ".....", "....."],
    ]
    public static func glyphOf(_ ch: Character) -> [String] { dotFont[ch] ?? dotFont[" "]! }
    public static func textDotsGrid(_ text: String) -> [[Int]] {
        let chars = Array((text.isEmpty ? " " : text).uppercased())
        var rows = [[Int]](repeating: [], count: fontH)
        for (i, ch) in chars.enumerated() {
            let g = glyphOf(ch).map { Array($0) }
            for r in 0..<fontH { for c in 0..<fontW { rows[r].append(g[r][c] == "#" ? 1 : 0) } }
            if i < chars.count - 1 { for r in 0..<fontH { rows[r].append(0) } }
        }
        return rows
    }
    public static func gridDims(_ w: Double, _ h: Double) -> (Int, Int) { (Int((w / pitch).rounded(.down)), Int((h / pitch).rounded(.down))) }
    public static func gridOffset(_ w: Double, _ h: Double, _ cols: Int, _ rows: Int) -> (Double, Double) {
        ((w - Double(cols) * pitch) / 2 + pitch / 2, (h - Double(rows) * pitch) / 2 + pitch / 2)
    }
    public static func dotAlpha(_ raw: Double) -> Double { let b = kclamp(raw, 0, 1); return b <= 0.03 ? 0.08 : b }
    public static func textBreathBrightness(_ ms: Double) -> Double { 0.72 + 0.28 * sin(ms * 0.0016) }
    public static func marqueeAdvance(_ prev: Double, _ deltaMs: Double, _ gw: Int) -> Double {
        if gw <= 0 { return prev }
        var x = (prev + deltaMs * (0.28 / 16.6667)).truncatingRemainder(dividingBy: Double(gw))
        if x < 0 { x += Double(gw) }
        return x
    }
    public static func clockString(_ hour: Int, _ minute: Int, _ second: Int) -> String {
        let hh = String(format: "%02d", kclamp(hour, 0, 99)), mm = String(format: "%02d", kclamp(minute, 0, 99))
        return hh + (second % 2 == 0 ? ":" : " ") + mm
    }
    public static func meterPing(_ cols: inout [Double], center: Int, randomSample: (Int) -> Double) {
        let n = cols.count
        if n == 0 { return }
        let spread = max(2, Int(Double(n) * 0.12))
        for i in -spread...spread {
            let idx = center + i
            if idx < 0 || idx >= n { continue }
            let amt = (1 - Double(abs(i)) / Double(spread)) * (0.6 + randomSample(idx) * 0.4)
            cols[idx] = min(1, cols[idx] + amt)
        }
    }
    public static func meterDecay(_ cols: [Double]) -> [Double] { cols.map { $0 * 0.9 } }
    public static func meterBarRows(_ level: Double, _ rows: Int) -> Int { Int((level * Double(rows)).rounded(.toNearestOrAwayFromZero)) }
    public static func eqLevel(_ ms: Double, _ col: Int) -> Double {
        let phase = Double(col) * 0.55
        let v = (sin(ms * 0.0022 + phase) + sin(ms * 0.0037 + phase * 1.7) * 0.6 + 1.3) / 2.9
        return kclamp(v, 0, 1)
    }
}

/// Rotating hint text on the chin. Port of ChinTipTicker.kt.
public enum ChinTipMath {
    public static let tips = [
        "Swipe the spacebar ▸ comma   ◂ period",
        "Glide across letters to type whole words",
        "Tap .,? to keep punctuation in the strip",
        "?123 turns the strip into a number row",
        "Tap the clip icon for your clipboard history",
        "Long-press a key for its alt symbol",
        "Drag the centre pad to move the cursor",
        "Tap the side rail to go one-handed",
        "Double-tap space for a period & capital",
        "Open the Clackpad app for settings",
    ]
    public static let cycleMs: Int64 = 17000
    public static let visibleMs: Int64 = 4500
    public static func tipAt(_ elapsedMs: Int64) -> String? {
        if elapsedMs < cycleMs { return nil }
        let slot = elapsedMs / cycleMs
        if elapsedMs % cycleMs >= visibleMs { return nil }
        return tips[Int((slot - 1) % Int64(tips.count))]
    }
}

public final class ChinTipTicker {
    private var enabled = false, reducedMotion = false, wasEligible = false
    private var startMs: Int64 = 0
    public init() {}
    public func configure(enabled: Bool, reducedMotion: Bool) { self.enabled = enabled; self.reducedMotion = reducedMotion }
    public var animating: Bool { enabled && !reducedMotion }
    public func currentTip(_ nowMs: Int64) -> String? {
        guard enabled && !reducedMotion else { wasEligible = false; return nil }
        if !wasEligible { startMs = nowMs; wasEligible = true }
        return ChinTipMath.tipAt(nowMs - startMs)
    }
}
