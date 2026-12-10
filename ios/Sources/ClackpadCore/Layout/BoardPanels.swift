import Foundation

/// The numeric keypad's size rules. Port of NumpadGeometry.kt (dp → points).
public enum NumpadGeometry {
    public static let panelU = 600.0
    public static let maxSideDp = 600.0
    public static let sideMarginDp = 16.0
    public static let vertMarginDp = 6.0
    public static let holoAspect = 1.2
    public static let minHeightDp = 220.0
    public static let maxScreenFraction = 0.40
    public static let classicKeys = ["1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "Backspace"]
    public static func keysFor(_ style: String) -> [String] { classicKeys }
    /// Height for a width (points; density 1).
    public static func heightFor(width: Double, screenHeight: Double, style: String) -> Double {
        let cap = max((screenHeight * maxScreenFraction).rounded(.down), minHeightDp)
        let side = min(width - 2 * sideMarginDp, maxSideDp)
        let wanted = style == "holo" ? side / holoAspect + 2 * vertMarginDp : width
        return max(min(wanted.rounded(.down), cap), 1)
    }
    public static func classicSide(width: Double, height: Double) -> Double {
        max(min(width - 2 * sideMarginDp, height - 2 * vertMarginDp, maxSideDp), 1)
    }
    public static func holoCard(width: Double, height: Double) -> (Double, Double) {
        let w = max(min(width - 2 * sideMarginDp, maxSideDp), 1)
        let h = max(min(height - 2 * vertMarginDp, w / holoAspect), 1)
        return (w, h)
    }
    /// The 3x4 grid cells (row-major) inside a square/card of the given size, with gaps.
    public static func cells(_ panel: LRect, gap: Double) -> [LRect] {
        let cw = (panel.width - 2 * gap) / 3, ch = (panel.height - 3 * gap) / 4
        return (0..<12).map { i in
            let r = i / 3, c = i % 3
            let x = panel.left + Double(c) * (cw + gap), y = panel.top + Double(r) * (ch + gap)
            return LRect(x, y, x + cw, y + ch)
        }
    }
}

/// When the payment/PIN keypad replaces the board. Port of NumpadPolicy.kt.
/// iOS: keyboards cannot learn the host app's bundle id, so the payment-app list never
/// matches; the hint-word and PIN rules still apply through `FieldInfo`.
public enum NumpadPolicy {
    static let hintWords = ["amount", "pin", "upi pin", "otp", "one-time", "one time", "passcode", "card", "cvv", "cvc",
                            "expiry", "expiration", "security code", "verification code", "payment", "pay", "balance", "iban"]
    public static func hintLooksPayment(_ texts: String?...) -> Bool {
        texts.contains { t in
            guard let t, t.count <= 200 else { return false }
            let lower = t.lowercased()
            return hintWords.contains { w in
                var searchRange = lower.startIndex..<lower.endIndex
                while let r = lower.range(of: w, range: searchRange) {
                    let beforeOk = r.lowerBound == lower.startIndex || !isWordChar(lower[lower.index(before: r.lowerBound)])
                    let afterOk = r.upperBound == lower.endIndex || !isWordChar(lower[r.upperBound])
                    if beforeOk && afterOk { return true }
                    searchRange = r.upperBound..<lower.endIndex
                }
                return false
            }
        }
    }
    static func isWordChar(_ c: Character) -> Bool { c.isLetter || c.isNumber || c == "_" }
    /// `numpad_scope`: "off" | "all" | (default) "payments".
    public static func wantsPaymentKeypad(scope: String?, field: FieldInfo, landscape: Bool) -> Bool {
        if landscape || !field.wantsNumeric { return false }
        switch scope ?? "payments" {
        case "off": return false
        case "all": return true
        default: return field.contentType == "oneTimeCode" || field.secure || field.keyboard == .numberPad
        }
    }
}

/// Strip search band (emoji/dictionary/clips/GIF/jot). Port of SearchModeMath.kt.
public enum KeyboardSearchKind: String, Sendable { case emoji, dict, clip, stickers, gif, text, smartActionApps, jot }

public enum SearchModeMath {
    public static let maxQuery = 48
    public static let maxJot = 2000
    public static let resultGap = 10.0
    public static let rowPad = 20.0
    public static func maxFor(_ k: KeyboardSearchKind) -> Int { k == .jot ? maxJot : maxQuery }
    public static func placeholder(_ k: KeyboardSearchKind) -> String {
        switch k {
        case .emoji: return "Search emoji"
        case .dict: return "Look up a word"
        case .clip: return "Search clips"
        case .stickers: return "Search stickers"
        case .gif: return "Search GIFs"
        case .text: return "Type"
        case .smartActionApps: return "Choose an app"
        case .jot: return "Jot an idea…"
        }
    }
    public static func emptyHint(_ k: KeyboardSearchKind, _ query: String) -> String {
        if query.trimmingCharacters(in: .whitespaces).isEmpty {
            switch k {
            case .emoji: return "Type to search emoji"
            case .dict: return "Type a word to look it up"
            case .clip: return "Type to search your clips"
            case .stickers: return "Type to search stickers"
            case .gif: return "Type to search GIFs"
            default: return ""
            }
        }
        switch k {
        case .emoji: return "No matching emoji"
        case .dict: return "No matching words"
        case .clip: return "No clips match \"\(query)\""
        case .stickers: return "No matching stickers"
        case .gif: return "No matching GIFs"
        case .smartActionApps: return "No apps match \"\(query)\""
        default: return ""
        }
    }
    public static func append(_ query: String, _ text: String, max: Int = maxQuery) -> String {
        if text.isEmpty { return query }
        let cleaned = String(text.map { $0.isWhitespace ? " " : $0 })
        let joined = query + cleaned
        let trimmed = String(joined.drop { $0 == " " })
        return trimmed.count <= max ? trimmed : String(trimmed.prefix(max))
    }
    public static func backspace(_ q: String) -> String { q.isEmpty ? q : String(q.dropLast()) }
    public static func lefts(_ widths: [Double], gap: Double = resultGap, padStart: Double = rowPad) -> [Double] {
        var pen = padStart
        return widths.map { w in defer { pen += w + gap }; return pen }
    }
    public static func totalWidth(_ widths: [Double], gap: Double = resultGap, pad: Double = rowPad) -> Double {
        if widths.isEmpty { return 0 }
        return 2 * pad + widths.reduce(0, +) + gap * Double(widths.count - 1)
    }
    public static func clampScroll(_ scroll: Double, total: Double, viewport: Double) -> Double {
        if total <= viewport { return 0 }
        return kclamp(scroll, viewport - total, 0)
    }
}

/// Suggestions drawn on the fret bars, near the next letter. Port of FretSuggestionModel.kt.
public enum FretSuggestionModel {
    public static let maxCandidates = 5
    public static let ellipsis = "…"

    public struct Band: Sendable { public let fret: Int, x0: Double, x1: Double, y: Double, h: Double, belowH: Double
        public init(fret: Int, x0: Double, x1: Double, y: Double, h: Double, belowH: Double) {
            self.fret = fret; self.x0 = x0; self.x1 = x1; self.y = y; self.h = h; self.belowH = belowH
        }
    }
    public struct FretLayout: Sendable {
        public let bands: [Band]
        public let letterBand: [Int]
        public let letterCx: [Double]
        public let minSegW: Double, padX: Double, gap: Double
        public init(bands: [Band], letterBand: [Int], letterCx: [Double], minSegW: Double, padX: Double, gap: Double) {
            self.bands = bands; self.letterBand = letterBand; self.letterCx = letterCx; self.minSegW = minSegW; self.padX = padX; self.gap = gap
        }
        public static func empty() -> FretLayout { FretLayout(bands: [], letterBand: Array(repeating: -1, count: 26), letterCx: Array(repeating: 0, count: 26), minSegW: 0, padX: 0, gap: 0) }
    }
    public struct FretConfig: Equatable, Sendable {
        public var fontSize = 12
        public var colorRole = "text"
        public var maxCandidates = 3
        public var placement = [0, 1, 2]
        public var gesture = "tap"
        public var showOnLandscape = true
        public var replaceStrip = false
        public var layout = "above-next-letter"
        public var look = "plate"
        public init() {}
        public var textLook: Bool { look == "text" }
        public var tapEnabled: Bool { gesture == "tap" || gesture == "both" }
        public var flickEnabled: Bool { gesture == "flick-up" || gesture == "both" }
    }
    public struct Seg: Equatable, Sendable {
        public let cand: Int, word: String, text: String, band: Int, x: Double, w: Double
        public var right: Double { x + w }
    }

    public static func nextLetter(_ cand: String, _ prefixLen: Int) -> Character? {
        let chars = Array(cand)
        let i = max(prefixLen, 0)
        guard i < chars.count else { return nil }
        let l = Character(chars[i].lowercased())
        return (l.isASCII && l >= "a" && l <= "z") ? l : nil
    }
    static func letterIndex(_ c: Character) -> Int { Int(c.asciiValue! - 97) }

    public static func assign(_ cands: [String], prefixLen: Int, layout: FretLayout, cfg: FretConfig, width: (String) -> Double) -> [Seg] {
        if cands.isEmpty || layout.bands.isEmpty { return [] }
        let want = min(kclamp(cfg.maxCandidates, 1, maxCandidates), cands.count)
        let allowed = layout.bands.map { cfg.placement.contains($0.fret) }
        if !allowed.contains(true) { return [] }
        var placed: [Seg] = []
        var deferred: [Int] = []
        var taken = 0
        var i = 0
        while i < cands.count && taken < want {
            let word = cands[i]
            if word.isEmpty { i += 1; continue }
            taken += 1
            let letter = nextLetter(word, prefixLen)
            let b = (cfg.layout != "even" && letter != nil) ? layout.letterBand[letterIndex(letter!)] : -1
            var seg: Seg?
            if b >= 0 && allowed[b] { seg = fitNear(i, word, b, layout.letterCx[letterIndex(letter!)], placed, layout, width) }
            if let seg { placed.append(seg) } else { deferred.append(i) }
            i += 1
        }
        for ci in deferred {
            if let seg = fitWidest(ci, cands[ci], allowed, placed, layout, width) { placed.append(seg) }
        }
        return placed.sorted { $0.cand < $1.cand }
    }
    static func freeStretches(_ b: Int, _ placed: [Seg], _ layout: FretLayout) -> [(Double, Double)] {
        let band = layout.bands[b]
        var out: [(Double, Double)] = []
        var cursor = band.x0
        while true {
            var nextStart = Double.greatestFiniteMagnitude, nextEnd = 0.0
            for s in placed where s.band == b && s.x >= cursor - 0.001 && s.x < nextStart { nextStart = s.x; nextEnd = s.right }
            let limit = nextStart == .greatestFiniteMagnitude ? band.x1 : nextStart - layout.gap
            if limit > cursor && out.count < 6 { out.append((cursor, limit)) }
            if nextStart == .greatestFiniteMagnitude { break }
            cursor = nextEnd + layout.gap
        }
        return out
    }
    static func natural(_ word: String, _ width: (String) -> Double, _ layout: FretLayout) -> Double { width(word) + 2 * layout.padX }
    public static func fitText(_ word: String, _ maxW: Double, _ layout: FretLayout, _ width: (String) -> Double) -> (String, Double)? {
        let nat = natural(word, width, layout)
        if nat <= maxW { return (word, max(nat, min(layout.minSegW, maxW))) }
        if maxW < layout.minSegW - 0.001 { return nil }
        let chars = Array(word)
        var n = chars.count - 1
        while n >= 2 {
            let t = String(chars[0..<n]) + ellipsis
            let tw = natural(t, width, layout)
            if tw <= maxW { return (t, max(tw, min(layout.minSegW, maxW))) }
            n -= 1
        }
        return nil
    }
    static func fitNear(_ cand: Int, _ word: String, _ b: Int, _ cx: Double, _ placed: [Seg], _ layout: FretLayout, _ width: (String) -> Double) -> Seg? {
        let stretches = freeStretches(b, placed, layout)
        let nat = natural(word, width, layout)
        var best = -1
        var bestDist = Double.greatestFiniteMagnitude
        for (k, s) in stretches.enumerated() {
            let d = cx < s.0 ? s.0 - cx : (cx > s.1 ? cx - s.1 : 0)
            if d < bestDist && s.1 - s.0 >= layout.minSegW - 0.001 { bestDist = d; best = k }
        }
        if best < 0 { return nil }
        let (a, e) = stretches[best]
        guard let (text, w) = fitText(word, e - a, layout, width) else { return nil }
        let x = kclamp(cx - w / 2, a, e - w)
        if abs((x + w / 2) - cx) > max(w, nat) * 1.6 && bestDist > 0 { return nil }
        return Seg(cand: cand, word: word, text: text, band: b, x: x, w: w)
    }
    static func fitWidest(_ cand: Int, _ word: String, _ allowed: [Bool], _ placed: [Seg], _ layout: FretLayout, _ width: (String) -> Double) -> Seg? {
        var bb = -1, ba = 0.0, bw = -1.0
        for b in layout.bands.indices where allowed[b] {
            for s in freeStretches(b, placed, layout) where s.1 - s.0 > bw { bw = s.1 - s.0; bb = b; ba = s.0 }
        }
        if bb < 0 || bw < layout.minSegW - 0.001 { return nil }
        guard let (text, w) = fitText(word, bw, layout, width) else { return nil }
        return Seg(cand: cand, word: word, text: text, band: bb, x: ba + (bw - w) / 2, w: w)
    }
    /// `up` is how far the tap zone reaches above the bar (default: half of `extraTotal`).
    public static func tapHit(_ segs: [Seg], _ layout: FretLayout, _ x: Double, _ y: Double, extraTotal: Double, up: Double? = nil) -> Int {
        let above = up ?? extraTotal / 2
        for (i, s) in segs.enumerated() where x >= s.x && x <= s.right {
            let b = layout.bands[s.band]
            if y >= b.y - above && y <= b.y + b.h + extraTotal / 2 { return i }
        }
        return -1
    }
    public static func flickStartHit(_ segs: [Seg], _ layout: FretLayout, _ x: Double, _ y: Double) -> Int {
        for (i, s) in segs.enumerated() where x >= s.x && x <= s.right {
            let b = layout.bands[s.band]
            if y >= b.y + b.h && y <= b.y + b.h + b.belowH { return i }
        }
        return -1
    }
    public static func isFlickUp(_ dx: Double, _ dy: Double, minUp: Double) -> Bool { -dy >= minUp && abs(dx) <= -dy * 0.8 }
}
