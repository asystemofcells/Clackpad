import Foundation

/// Per-cap geometry quirks. Port of CapGeometry.kt.
public enum CapGeometry {
    public struct JellySkew: Equatable, Sendable { public let skewDeg: Double; public let offsetY: Double }
    static let jellySkewTable: [Int: JellySkew] = [
        0: JellySkew(skewDeg: 10.5, offsetY: 0), 1: JellySkew(skewDeg: 8.2, offsetY: 15), 2: JellySkew(skewDeg: 5.8, offsetY: 27),
        3: JellySkew(skewDeg: 3.5, offsetY: 35), 4: JellySkew(skewDeg: 1.2, offsetY: 39), 5: JellySkew(skewDeg: -1.2, offsetY: 39),
        6: JellySkew(skewDeg: -3.5, offsetY: 35), 7: JellySkew(skewDeg: -5.8, offsetY: 27), 8: JellySkew(skewDeg: -8.2, offsetY: 15),
        9: JellySkew(skewDeg: -10.5, offsetY: 0),
    ]
    public static func jellySkew(_ col: Int?) -> JellySkew {
        guard let col else { return jellySkewTable[9]! }
        return jellySkewTable[col] ?? jellySkewTable[9]!
    }
    public static let stonePips = [
        "#8a3f3f", "#7a7a42", "#8a7d40", "#3f7a68", "#40507a", "#8a4040", "#8a6540",
        "#6f7a40", "#7a8a42", "#3f7a75", "#8a7040", "#8a8245", "#6f8a45", "#3f7a7a", "#7a7540",
        "#3f7a5f", "#3f7570", "#8a8040", "#3f7580",
    ]
    /// The stone style's per-letter LED pip (19-colour hash on the lowercase UTF-16 code).
    public static func stonePip(_ ch: Character) -> String {
        let code = Int(String(ch).lowercased().utf16.first ?? 0)
        let n = stonePips.count
        return stonePips[((code * 7) % n + n) % n]
    }
    /// Key popup bubble size per style.
    public static func popupSize(_ st: String, _ w: Double, _ h: Double) -> (Double, Double) {
        switch st {
        case "candy": return (Double(kround(w * 1.12)), Double(kround(h * 1.26)))
        case "jelly": return (Double(kround(w * 1.26)), Double(kround(h * 1.18)))
        default: return (Double(kround(w * 1.3)), Double(kround(h * 1.1)))
        }
    }
    public static func cssInset(_ w: Double, _ h: Double, _ topPct: Double, _ rightPct: Double, _ bottomPct: Double, _ leftPct: Double) -> [Double] {
        [w * leftPct, h * topPct, w * (1 - rightPct), h * (1 - bottomPct)]
    }
    public static func jellySpaceMapPoint(_ vx: Double, _ vy: Double, _ w: Double, _ h: Double) -> (Double, Double) {
        (vx * (w / 702.0), (vy + 8.0) * (h / 452.0))
    }
    public static func jellySpaceStrokeWidth(_ w: Double, _ h: Double) -> Double { 16.0 * (w / 702.0 + h / 452.0) / 2.0 }
}

/// Trackpad caret maths. Port of TrackpadMath.kt.
public enum TrackpadMath {
    public static let stepBaseX = 20.0
    public static let stepBaseY = 30.0
    public static let granWordPx = 60.0
    public static let granLinePx = 160.0
    static let granStepMult: [String: Double] = ["char": 1, "word": 4, "line": 10]

    public static func sensitivity(_ padSens: Double?) -> Double { kclamp(padSens ?? 1.0, 0.4, 2.2) }
    public static func stepX(_ padSens: Double?) -> Double { stepBaseX / sensitivity(padSens) }
    public static func stepY(_ padSens: Double?) -> Double { stepBaseY / sensitivity(padSens) }
    public static func accelGain(_ delta: Double, _ padAccel: Double?) -> Double {
        let a = kclamp(padAccel ?? 0.5, 0, 1)
        if a <= 0 { return 1 }
        return 1 + a * 2.2 * min(1, abs(delta) / 28.0)
    }
    public static func granularityFor(_ dist: Double) -> String { dist >= granLinePx ? "line" : (dist >= granWordPx ? "word" : "char") }
    public static func selectStep(_ padSens: Double?, _ granularity: String) -> Double { stepX(padSens) * (granStepMult[granularity] ?? 1) }
    public static func accumulateAndDrain(_ acc: Double, _ rawDelta: Double, _ padAccel: Double?, _ stepPx: Double) -> (Double, Int) {
        var a = acc + rawDelta * accelGain(rawDelta, padAccel)
        if stepPx <= 0 { return (a, 0) }
        var steps = 0
        while abs(a) >= stepPx {
            let dir = a > 0 ? 1 : -1
            steps += dir
            a -= Double(dir) * stepPx
        }
        return (a, steps)
    }
    public static func normalizePadBloomMode(_ raw: String?) -> String {
        switch raw { case "pad": return "pad"; case "off": return "off"; default: return "keyboard" }
    }
    public static let bloomScaleKeyboard = 2.4
    public static let bloomScalePad = 3.2
    public static let bloomSizeMin = 1.5
    public static let bloomSizeMax = 4.0
    public static let bloomSlopDp = 6.0
    public static let bloomGrowMs = 120
    public static let bloomShrinkMs = 160
    public static func engagedPadScale(_ mode: String, sizeOverride: Double = 0) -> Double {
        if mode == "off" { return 1 }
        if sizeOverride >= bloomSizeMin { return min(sizeOverride, bloomSizeMax) }
        return mode == "pad" ? bloomScalePad : bloomScaleKeyboard
    }
    public static func padCornerRadius(_ pct: Int, shortSide: Double, autoBase: Double, autoCapFrac: Double) -> Double {
        let half = max(shortSide / 2, 0)
        if !(0...100).contains(pct) { return kclamp(min(autoBase, shortSide * autoCapFrac), 0, half) }
        return kclamp(half * Double(pct) / 100.0, 0, half)
    }
    public static func bloomSlopReached(_ dx: Double, _ dy: Double, _ slop: Double) -> Bool { dx * dx + dy * dy > slop * slop }
    public static func bloomShiftX(_ centreX: Double, _ halfExtent: Double, _ rootWidth: Double) -> Double {
        if rootWidth <= 0 || halfExtent * 2 >= rootWidth { return 0 }
        let left = centreX - halfExtent
        if left < 0 { return -left }
        let over = centreX + halfExtent - rootWidth
        return over > 0 ? -over : 0
    }
}

/// Hold-and-pull-down on a function-row icon. Port of QuickPullMath.kt.
public enum QuickPullMath {
    public static let idxCancel = -1
    public static let idxEmpty = -2
    public static func engagePx(_ kbh: Double) -> Double { max(30, kbh * 0.11) }
    public static func stepPx(_ kbh: Double, wide: Bool) -> Double { max(wide ? 18 : 44, kbh * (wide ? 0.08 : 0.20)) }
    public static func shouldEngage(_ dy: Double, _ dx: Double, _ engagePx: Double) -> Bool { dy > engagePx && dy > abs(dx) * 0.8 }
    public static func stepIndex(_ dy: Double, _ engagePx: Double, _ stepPx: Double, _ itemCount: Int) -> Int {
        if dy <= engagePx * 0.55 { return idxCancel }
        if itemCount <= 0 { return idxEmpty }
        let raw = Int(((dy - engagePx) / stepPx).rounded(.down))
        return kclamp(raw, 0, itemCount - 1)
    }
    public static func canCommit(engagedAtMs: Int64, nowMs: Int64, minMs: Int64 = 140) -> Bool { nowMs - engagedAtMs >= minMs }
}

/// Recent items per quick-pull token (`quick_recent_<token>` pref, U+001F separated). Port of QuickRecents.kt.
public enum QuickRecents {
    public static let max = 5
    static let sep: Character = "\u{1F}"
    static func key(_ token: String) -> String { "quick_recent_\(token)" }
    public static func push(_ list: [String], _ item: String, max: Int = QuickRecents.max) -> [String] {
        if item.isEmpty { return list }
        return Array(([item] + list.filter { $0 != item }).prefix(max))
    }
    public static func list(_ p: Prefs, _ token: String) -> [String] {
        Array(p.string(key(token), "").split(separator: sep).map(String.init).filter { !$0.isEmpty }.prefix(max))
    }
    public static func record(_ p: Prefs, _ token: String, _ item: String, isPrivate: Bool = false) {
        if isPrivate || item.isEmpty || item.contains(sep) { return }
        p.set(key(token), push(list(p, token), item).joined(separator: String(sep)))
    }
    public static func clear(_ p: Prefs, _ token: String) { p.remove(key(token)) }
}

/// Function-row quick gestures. Port of RowGestureMath.kt.
public enum RowGestureMath {
    public static let flickMaxMs: Int64 = 320
    public static let flickMinDp = 28.0
    public static func isFlickUp(_ dx: Double, _ dy: Double, elapsedMs: Int64, flickPx: Double) -> Bool {
        dy <= -flickPx && abs(dx) <= abs(dy) * 0.6 && elapsedMs >= 0 && elapsedMs <= flickMaxMs
    }
    public static func moveTarget(_ centres: [Double], _ x: Double, fixed: Set<Int> = []) -> Int {
        var best = -1
        var bestD = Double.greatestFiniteMagnitude
        for (i, c) in centres.enumerated() where !fixed.contains(i) {
            let d = abs(c - x)
            if d < bestD { bestD = d; best = i }
        }
        return best
    }
    public static func move(_ tokens: [String], from: Int, to: Int) -> [String] {
        guard from >= 0, from < tokens.count else { return tokens }
        let t = kclamp(to, 0, tokens.count - 1)
        if t == from { return tokens }
        var out = tokens
        let x = out.remove(at: from)
        out.insert(x, at: t)
        return out
    }
    public static func flickItem(_ recents: [String]) -> String? { recents.first }
}

/// Suggestion-strip chip geometry. Port of StripChipMath.kt (colours in `StripChipStyle`).
public enum StripChipMath {
    public static let insetY = 12.0
    public static let padXDu = 30.0
    public static let minPadDp = 14.0
    public static let gap = 20.0
    public static let edge = 16.0
    public static let minW = 130.0
    public static let radiusMax = 26.0
    public static let proofreadLabel = "Fix typos"
    public static let actionIconH = 78.0 * 0.9
    public static let landFont = 48.0
    public static let landChipH = 76.0
    public static let landChipMinH = 60.0
    public static let rowGap = 14.0
    public static let pressedShade = 0.78
    public static let pressRingW = 2.0
    public static let pressRingAlpha = 0xC8

    public static func chipHeight(_ bandH: Double) -> Double { max(bandH - 2 * insetY, 1) }
    public static func padX(_ duPerDp: Double) -> Double { max(padXDu, minPadDp * duPerDp) }
    public static func radius(_ chipH: Double) -> Double { min(radiusMax, chipH / 2) }

    public static func pressedFill(_ accent: UInt32, _ ink: UInt32) -> UInt32 {
        var k = pressedShade
        while k < 1 && BoardColor.contrast(ink, BoardColor.shade(accent, k)) < BoardColor.smallTextContrast { k += 0.01 }
        return BoardColor.shade(accent, min(k, 1))
    }

    public static func shared(_ n: Int, _ left: Double, _ right: Double, _ bandH: Double) -> [LRect] {
        if n <= 0 { return [] }
        let usable = max(right - left - 2 * edge - Double(n - 1) * gap, Double(n))
        let w = usable / Double(n)
        let h = chipHeight(bandH)
        return (0..<n).map { i in
            let x = left + edge + Double(i) * (w + gap)
            return LRect(x, insetY, x + w, insetY + h)
        }
    }
    public static func trailing(_ natural: Double, _ right: Double, _ bandH: Double) -> LRect {
        let w = max(minW, natural)
        return LRect(right - edge - w, insetY, right - edge, insetY + chipHeight(bandH))
    }
    public static func full(_ left: Double, _ right: Double, _ bandH: Double) -> LRect {
        LRect(left + edge, insetY, right - edge, insetY + chipHeight(bandH))
    }
    public static func flexRow(_ natural: [Double], _ flexible: [Bool], _ left: Double, _ right: Double, _ bandH: Double, _ minFlex: Double) -> [LRect] {
        let n = natural.count
        if n == 0 { return [] }
        let avail = max(right - left - 2 * edge - Double(n - 1) * gap, Double(n))
        var widths = natural
        let total = widths.reduce(0, +)
        func flex(_ i: Int) -> Bool { i < flexible.count ? flexible[i] : false }
        if total > avail {
            let flexTotal = widths.indices.filter(flex).map { widths[$0] }.reduce(0, +)
            let fixedTotal = total - flexTotal
            let flexBudget = max(avail - fixedTotal, 0)
            if flexTotal > 0 {
                let k = flexBudget / flexTotal
                for i in widths.indices where flex(i) { widths[i] = max(minFlex, widths[i] * k) }
            }
        }
        var used = widths.reduce(0, +)
        if used > avail {
            let k = avail / used
            for i in widths.indices { widths[i] *= k }
            used = avail
        }
        let spare = max(avail - used, 0)
        let g = gap + spare / Double(n + 1)
        let h = chipHeight(bandH)
        var x = left + edge + (spare > 0 ? spare / Double(n + 1) : 0)
        return widths.map { w in
            let r = LRect(x, insetY, x + w, insetY + h)
            x += w + g
            return r
        }
    }
    public static func fitsRows(_ h: Double, _ minRowH: Double) -> Int {
        let avail = h - 2 * insetY
        return max(1, Int((avail + rowGap) / (minRowH + rowGap)))
    }
    static func rowMetrics(_ rows: Int, _ top: Double, _ h: Double, _ rowH: Double, _ minRowH: Double) -> (Double, Double, Double) {
        let avail = max(h - 2 * insetY, 1)
        var hh = rowH
        var g = rowGap
        if Double(rows) * hh + Double(rows - 1) * g > avail {
            hh = max(minRowH, (avail - Double(rows - 1) * g) / Double(rows))
            if Double(rows) * hh + Double(rows - 1) * g > avail && rows > 1 { g = max(4, (avail - Double(rows) * hh) / Double(rows - 1)) }
        }
        let total = Double(rows) * hh + Double(rows - 1) * g
        return (hh, g, top + max(insetY, (h - total) / 2))
    }
    public static func stacked(_ naturals: [Double], _ left: Double, _ top: Double, _ w: Double, _ h: Double, _ rowH: Double, _ minRowH: Double) -> [LRect] {
        let n = naturals.count
        if n == 0 { return [] }
        let usable = max(w - 2 * edge, 1)
        let widest = naturals.map { max(minW, $0) }.max()!
        var cols = 1
        if n >= 2 { for c in 2...n where Double(c) * widest + Double(c - 1) * gap <= usable { cols = c } }
        let colW = max((usable - Double(cols - 1) * gap) / Double(cols), 1)
        let lines = stride(from: 0, to: n, by: cols).map { Array($0..<min($0 + cols, n)) }
        var rects = [LRect](repeating: .zero, count: n)
        let (hh, g, y0) = rowMetrics(lines.count, top, h, rowH, minRowH)
        for (li, idx) in lines.enumerated() {
            let lineW = Double(idx.count) * colW + Double(idx.count - 1) * gap
            var x = left + (w - lineW) / 2
            let y = y0 + Double(li) * (hh + g)
            for i in idx { rects[i] = LRect(x, y, x + colW, y + hh); x += colW + gap }
        }
        return rects
    }
    public static func flow(_ natural: [Double], _ left: Double, _ top: Double, _ w: Double, _ h: Double, _ rowH: Double, _ minRowH: Double) -> [LRect] {
        let n = natural.count
        if n == 0 { return [] }
        let usable = max(w - 2 * edge, 1)
        let widths = natural.map { min($0, usable) }
        var lines: [[Int]] = []
        var line: [Int] = []
        var lineW = 0.0
        for i in 0..<n {
            if !line.isEmpty && lineW + gap + widths[i] > usable { lines.append(line); line = []; lineW = 0 }
            lineW += (line.isEmpty ? 0 : gap) + widths[i]
            line.append(i)
        }
        if !line.isEmpty { lines.append(line) }
        var rects = [LRect](repeating: .zero, count: n)
        let (hh, g, y0) = rowMetrics(lines.count, top, h, rowH, minRowH)
        for (li, idx) in lines.enumerated() {
            let total = idx.map { widths[$0] }.reduce(0, +) + Double(idx.count - 1) * gap
            var x = left + (w - total) / 2
            let y = y0 + Double(li) * (hh + g)
            for i in idx { rects[i] = LRect(x, y, x + widths[i], y + hh); x += widths[i] + gap }
        }
        return rects
    }
    public static func bottomChip(_ natural: Double, _ left: Double, _ top: Double, _ w: Double, _ h: Double, _ chipH: Double) -> LRect {
        let cw = min(max(minW, natural), max(w - 2 * edge, 1))
        let x = left + (w - cw) / 2
        let b = top + h - insetY
        return LRect(x, b - chipH, x + cw, b)
    }
    /// `(fill, ink)` for a chip style.
    public static func colors(_ style: StripChipStyle, accent: UInt32, light: Bool, pressed: Bool) -> (UInt32, UInt32) {
        switch style {
        case .primary:
            let ink = BoardColor.onAccentSmallText(accent)
            return (pressed ? pressedFill(accent, ink) : accent, ink)
        case .soft:
            return (BoardColor.argb(pressed ? 0x66 : 0x3A, BoardColor.red(accent), BoardColor.green(accent), BoardColor.blue(accent)),
                    light ? BoardColor.rgb(38, 36, 52) : BoardColor.rgb(236, 234, 246))
        case .noted:
            return (BoardColor.argb(pressed ? 0x40 : 0x38, 84, 224, 176), light ? BoardColor.rgb(8, 110, 76) : BoardColor.rgb(84, 224, 176))
        case .neutral:
            return (light ? BoardColor.argb(pressed ? 0x30 : 0x1C, 0, 0, 0) : BoardColor.argb(pressed ? 0x40 : 0x22, 255, 255, 255),
                    light ? BoardColor.rgb(46, 44, 58) : BoardColor.rgb(228, 226, 236))
        }
    }
    public static func pressRing(_ style: StripChipStyle, pressed: Bool, ink: UInt32) -> UInt32 {
        (pressed && style == .noted) ? BoardColor.withAlpha(ink, pressRingAlpha) : 0
    }
    public static func hitBox(_ chip: LRect, _ bandH: Double) -> LRect { LRect(chip.left - gap / 2, 0, chip.right + gap / 2, bandH) }
}

public enum StripChipStyle: Sendable { case primary, soft, noted, neutral }

/// Minimum hit targets for strip action icons. Port of StripActionHit.kt.
public enum StripActionHit {
    /// Android uses 48 dp; iOS HIG's minimum is 44 pt, but we keep Android's number for parity.
    public static let minTargetDp = 48.0
    public static func minWidthDu(density: Double, scale: Double) -> Double { scale > 0 ? minTargetDp * density / scale : 0 }
    public static func hitBoxes(_ drawn: [LRect], minWidth: Double, bandLeft: Double, bandRight: Double) -> [LRect] {
        drawn.map { d in
            let w = min(max(d.width, minWidth), max(bandRight - bandLeft, d.width))
            var l = d.centerX - w / 2
            var r = l + w
            if l < bandLeft { r += bandLeft - l; l = bandLeft }
            if r > bandRight { l = max(bandLeft, l - (r - bandRight)); r = bandRight }
            return LRect(l, d.top, r, d.bottom)
        }
    }
    public static func effectiveBoxes(_ hits: [LRect]) -> [LRect] {
        var out = hits
        if out.count >= 2 {
            for i in 0..<(out.count - 1) where out[i].right > out[i + 1].left {
                let mid = kclamp((out[i].right + out[i + 1].left) / 2, out[i].left, out[i + 1].right)
                out[i].right = mid
                out[i + 1].left = mid
            }
        }
        return out
    }
    public static func actionAt(_ hits: [LRect], _ x: Double, _ y: Double) -> Int {
        let eff = effectiveBoxes(hits)
        for (i, r) in eff.enumerated() where r.contains(x, y) { return i }
        return -1
    }
}

/// Spacebar pull. Port of SpacebarPullDetector.kt.
public enum SpacePullAction: String, Sendable { case comma, period, toggleSecondLanguage, pauseVernacular }
public enum PullOutcome: Equatable, Sendable { case pull(SpacePullAction), tap, cancelled }

public final class SpacebarPullDetector {
    static let pullH = 28.0, pullV = 34.0, tapDist = 20.0
    private var startX = 0.0, startY = 0.0
    private var active = false
    public init() {}
    public func onDown(_ x: Double, _ y: Double) { startX = x; startY = y; active = true }
    public func onMove(_ x: Double, _ y: Double) {}
    public func onUp(_ x: Double, _ y: Double) -> PullOutcome {
        if !active { return .cancelled }
        active = false
        let dx = x - startX, dy = y - startY
        let adx = abs(dx), ady = abs(dy)
        if adx >= Self.pullH && adx > ady { return .pull(dx > 0 ? .comma : .period) }
        if ady >= Self.pullV && ady > adx { return .pull(dy > 0 ? .toggleSecondLanguage : .pauseVernacular) }
        return hypot(dx, dy) < Self.tapDist ? .tap : .cancelled
    }
    public func onCancel() { active = false }
    /// The `BoardEvent.spacePull` direction name for an action.
    public static func direction(_ a: SpacePullAction) -> String {
        switch a { case .comma: return "right"; case .period: return "left"; case .toggleSecondLanguage: return "down"; case .pauseVernacular: return "up" }
    }
}
