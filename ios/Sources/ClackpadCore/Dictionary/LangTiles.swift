import Foundation

/// Path command parsed from the glyph tables (drawn by the board/app with CGPath).
public enum DataPathOp: Equatable {
    case move(Float, Float), line(Float, Float), quad(Float, Float, Float, Float)
    case cubic(Float, Float, Float, Float, Float, Float), close
}

/// Language tiles (code, short label, glyph) and their row layout maths.
/// Kotlin source: LangTiles.kt (model + layout; drawing stays in Kit).
public enum LangTiles {
    public struct Glyph: Equatable { public let text: String; public let path: [DataPathOp]; public let bounds: DataRect }
    public struct Tile: Equatable { public let code: String, label: String, english: String; public let glyph: Glyph? }

    private static func tile(_ code: String, _ label: String, _ english: String) -> Tile {
        Tile(code: code, label: label, english: english, glyph: glyphFor(code))
    }
    public static let tiles: [Tile] = [
        tile("en", "En", "English"), tile("de", "De", "German"), tile("fr", "Fr", "French"),
        tile("it", "It", "Italian"), tile("es", "Es", "Spanish"), tile("ja", "Jp", "Japanese"),
        tile("ko", "Kr", "Korean"), tile("zh", "Cn", "Chinese"), tile("ar", "Ar", "Arabic"),
        tile("hi", "Hi", "Hindi"), tile("pt", "Pt", "Portuguese"), tile("nl", "Nl", "Dutch"),
        tile("pl", "Pl", "Polish"), tile("tr", "Tr", "Turkish"), tile("id", "Id", "Indonesian"),
        tile("ro", "Ro", "Romanian"), tile("tl", "Tl", "Tagalog"), tile("ta", "Ta", "Tamil"),
        tile("ml", "Ml", "Malayalam"),
    ]

    public static func of(_ code: String) -> Tile {
        tiles.first { $0.code == code } ?? Tile(code: code, label: String(code.prefix(2)).prefix(1).uppercased() + code.prefix(2).dropFirst(), english: code, glyph: nil)
    }

    static func glyphFor(_ code: String) -> Glyph? {
        guard let raw = LangGlyphData.raw[code] else { return nil }
        return Glyph(text: raw.text, path: parsePath(raw.path), bounds: DataRect(Double(raw.l), Double(raw.t), Double(raw.r), Double(raw.b)))
    }

    private static let pathToken = DataText.regex("[MLQCZ]|-?\\d+")
    public static func parsePath(_ d: String) -> [DataPathOp] {
        let toks = DataText.all(pathToken, d).map { (d as NSString).substring(with: $0.range) }
        var i = 0
        func num() -> Float { defer { i += 1 }; return i < toks.count ? Float(toks[i]) ?? 0 : 0 }
        var out: [DataPathOp] = []
        while i < toks.count {
            let t = toks[i]; i += 1
            switch t {
            case "M": out.append(.move(num(), num()))
            case "L": out.append(.line(num(), num()))
            case "Q": let a = num(), b = num(), c = num(), e = num(); out.append(.quad(a, b, c, e))
            case "C": let a = num(), b = num(), c = num(), e = num(), f = num(), g = num(); out.append(.cubic(a, b, c, e, f, g))
            case "Z": out.append(.close)
            default: return out
            }
        }
        return out
    }

    public static let tileHDp: Float = 48, minTileHDp: Float = 44, minTileWDp: Float = 36, oneRowFloorDp: Float = 22
    public static let wrapMinRowHDp: Float = 40, settingsMinTileWDp: Float = 48, gapDp: Float = 4, minPitchDp: Float = 44
    public static let scrollTileWDp: Float = 44, squeezeToleranceDp: Float = 2, fadeDp: Float = 22

    public struct Layout {
        public let cols: Int, rows: Int
        public let tiles: [DataRect], hits: [DataRect]
        public let height: Float
        public var contentWidth: Float = 0, scrollX: Float = 0, maxScrollX: Float = 0, viewportWidth: Float = 0
        public var scrolls: Bool { maxScrollX > 0 }
        public func hitIndex(_ x: Float, _ y: Float) -> Int { hits.firstIndex { $0.contains(Double(x), Double(y)) } ?? -1 }
    }

    private static func r(_ l: Float, _ t: Float, _ rr: Float, _ b: Float) -> DataRect { DataRect(Double(l), Double(t), Double(rr), Double(b)) }

    public static func layout(width: Float, count: Int, unit: Float, padX: Float = 0, minTileDp: Float = minTileWDp,
                              tileHeightDp: Float = tileHDp, gapDp: Float = gapDp, hitPadTop: Float = 0, hitPadBottom: Float = 0,
                              maxHeight: Float = .infinity, minTileHeightDp: Float = minTileHDp,
                              scrollable: Bool = false, scrollX: Float = 0) -> Layout {
        let n = max(count, 0)
        if n == 0 { return Layout(cols: 0, rows: 0, tiles: [], hits: [], height: 0, contentWidth: width, scrollX: 0, maxScrollX: 0, viewportWidth: width) }
        let gap = gapDp * unit
        let pitchMin = minPitchDp * unit
        let budgeted = maxHeight < .infinity
        func tileHeight(_ rows: Int) -> Float {
            var h = tileHeightDp * unit
            if budgeted {
                let fitH = (maxHeight - Float(rows - 1) * gap) / Float(rows)
                h = min(h, max(fitH, min(minTileHeightDp, tileHeightDp) * unit))
            }
            return h
        }
        let spare = (width + gap - Float(n) * pitchMin) / 2
        let fitsFloor = spare >= gap / 2
        let squeezes = scrollable && !fitsFloor && width / Float(n) >= (minPitchDp - squeezeToleranceDp) * unit
        if scrollable && !fitsFloor && !squeezes {
            let tileW = scrollTileWDp * unit
            let pitch = tileW + gap
            let contentW = 2 * padX + Float(n) * pitch - gap
            let maxScroll = max(0, contentW - width)
            let sx = min(max(scrollX, 0), maxScroll)
            let tileH = tileHeight(1)
            var tiles: [DataRect] = [], hits: [DataRect] = []
            for i in 0..<n {
                let left = padX + Float(i) * pitch - sx
                tiles.append(r(left, 0, left + tileW, tileH))
                hits.append(r(i == 0 ? left - padX : left - gap / 2, -hitPadTop,
                              i == n - 1 ? left + tileW + padX : left + tileW + gap / 2, tileH + hitPadBottom))
            }
            return Layout(cols: n, rows: 1, tiles: tiles, hits: hits, height: tileH, contentWidth: contentW, scrollX: sx, maxScrollX: maxScroll, viewportWidth: width)
        }
        var pad = padX
        let avail0 = max(width - 2 * pad, 1)
        let fit = scrollable ? n : min(max(Int(((avail0 + gap) / (minTileDp * unit + gap)).rounded(.down)), 1), n)
        var rows = Int((Float(n) / Float(fit)).rounded(.up))
        if budgeted && rows > 1 {
            let rowH = (maxHeight - Float(rows - 1) * gap) / Float(rows)
            let oneRowW = (avail0 - gap * Float(n - 1)) / Float(n)
            if rowH < wrapMinRowHDp * unit && oneRowW >= oneRowFloorDp * unit { rows = 1 }
        }
        if rows == 1 && fitsFloor && spare < pad { pad = spare } else if rows == 1 && squeezes { pad = min(pad, gap / 2) }
        let avail = max(width - 2 * pad, 1)
        let cols = Int((Float(n) / Float(rows)).rounded(.up))
        let tileW = (avail - gap * Float(cols - 1)) / Float(cols)
        let tileH = tileHeight(rows)
        var tiles: [DataRect] = [], hits: [DataRect] = []
        for i in 0..<n {
            let row = i / cols, c = i % cols
            let inRow = min(cols, n - row * cols)
            let rowW = Float(inRow) * tileW + Float(inRow - 1) * gap
            let x0 = pad + (avail - rowW) / 2
            let left = x0 + Float(c) * (tileW + gap)
            let top = Float(row) * (tileH + gap)
            tiles.append(r(left, top, left + tileW, top + tileH))
            hits.append(r(c == 0 ? 0 : left - gap / 2, row == 0 ? top - hitPadTop : top - gap / 2,
                          c == inRow - 1 ? width : left + tileW + gap / 2,
                          row == rows - 1 ? top + tileH + hitPadBottom : top + tileH + gap / 2))
        }
        return Layout(cols: cols, rows: rows, tiles: tiles, hits: hits, height: Float(rows) * tileH + Float(rows - 1) * gap,
                      contentWidth: width, scrollX: 0, maxScrollX: 0, viewportWidth: width)
    }

    public static func scrollToReveal(_ layout: Layout, _ index: Int, contextTiles: Float = 0.5) -> Float {
        if !layout.scrolls || index < 0 || index >= layout.tiles.count { return 0 }
        let t = layout.tiles[index]
        let cl = Float(t.left) + layout.scrollX, cr = Float(t.right) + layout.scrollX
        let margin = Float(t.width) * contextTiles
        let vw = layout.viewportWidth
        let want0 = cl - margin, want1 = cr + margin
        let target: Float
        if want1 - want0 >= vw { target = want0 }
        else if want0 < layout.scrollX { target = want0 }
        else if want1 > layout.scrollX + vw { target = want1 - vw }
        else { target = layout.scrollX }
        return min(max(target, 0), layout.maxScrollX)
    }
}

/// Define-sheet language picker labels. Kotlin source: DictLangTiles.kt (model parts).
public enum DictLangTiles {
    public static let minWDp: Float = 72
    public static let hDp: Float = 48
    public static func codeLabel(_ code: String) -> String { code.prefix(1).uppercased() + code.dropFirst() }
    /// English language name (Android used localized string resources `lang_xx`).
    public static func nameOf(_ lang: MultiLangDict.Lang) -> String { lang.english }
}

/// Floating word-cloud motion constants. Kotlin source: DriftModel.kt (`DriftModel`).
public enum DriftModel {
    public static let pool = 11
    public static let szMin: Float = 25, szMax: Float = 66, spdMin: Float = 16, spdMax: Float = 42
    public static let opMin: Float = 0.20, opMax: Float = 0.72
    public static let dotEvery = 5
    public static let headingWander = 0.30
    public static let fadeXMin: Float = 70, fadeXFrac: Float = 0.10, fadeYMin: Float = 40, fadeYFrac: Float = 0.12
    public static let dotRMin: Float = 3, dotRFrac: Float = 0.085
    public static let wordWEm: Float = 0.55, wordHEm: Float = 1.25
    public static let dtMax: Float = 0.05
    public static let entryMargin: Float = 8
    public static let copyHFrac: Float = 0.55, copyHMax: Float = 130
    public static let pickTries = 10
    public static let appUnitDp: Float = 0.5

    public static func size(_ d: Float) -> Float { szMin + (szMax - szMin) * d }
    public static func speed(_ d: Float) -> Float { spdMin + (spdMax - spdMin) * d }
    public static func opacity(_ d: Float) -> Float { opMin + (opMax - opMin) * d }
    public static func heading(_ r01: Float) -> Double { Double.pi + Double(r01 - 0.5) * headingWander }
    public static func vx(_ d: Float, _ r01: Float) -> Float { Float(cos(heading(r01)) * Double(speed(d))) }
    public static func vy(_ d: Float, _ r01: Float) -> Float { Float(sin(heading(r01)) * Double(speed(d))) }
    public static func edgeAlpha(_ x: Float, _ y: Float, _ w: Float, _ h: Float, _ fw: Float, _ fh: Float, _ fadeX: Float, _ fadeY: Float) -> Float {
        let ax = min(min(x / fadeX, (fw - x - w) / fadeX), 1)
        let ay = min(min(y / fadeY, (fh - y - h) / fadeY), 1)
        return max(0, min(ax, ay))
    }
    public static func offscreen(_ x: Float, _ y: Float, _ w: Float, _ h: Float, _ fh: Float, unit: Float = 1) -> Bool {
        x < -w - entryMargin * unit || y < -h * 2 || y > fh + h * 2
    }
}

/// Touch "engagement" envelope that speeds the drift up and lets it rest.
/// Kotlin source: DriftModel.kt (`DriftEngagement`).
public final class DriftEngagement {
    public static let holdMs: Int64 = 9_000, restMs: Int64 = 1_500, boostTauMs: Int64 = 1_000
    public static let maxMult: Float = 6
    public let holdMs: Int64, restMs: Int64, boostTauMs: Int64
    private var engagedAt = Int64.min
    private var boostAt: Int64 = 0
    private var boost: Float = 0

    public init(holdMs: Int64 = DriftEngagement.holdMs, restMs: Int64 = DriftEngagement.restMs, boostTauMs: Int64 = DriftEngagement.boostTauMs) {
        self.holdMs = holdMs; self.restMs = restMs; self.boostTauMs = boostTauMs
    }
    public func everEngaged() -> Bool { engagedAt != Int64.min }
    public func engage(_ nowMs: Int64, _ mult: Float) {
        let m = min(max(mult, 1), DriftEngagement.maxMult)
        boost = max(boostNow(nowMs), m - 1)
        boostAt = nowMs
        engagedAt = nowMs
    }
    private func boostNow(_ nowMs: Int64) -> Float {
        boost <= 0 ? 0 : boost * Float(exp(-Double(max(nowMs - boostAt, 0)) / Double(boostTauMs)))
    }
    public func scale(_ nowMs: Int64) -> Float {
        if engagedAt == Int64.min { return 0 }
        let since = nowMs - engagedAt
        if since < 0 { return 1 + boostNow(nowMs) }
        let env: Float
        if since <= holdMs { env = 1 }
        else if since >= holdMs + restMs { env = 0 }
        else { let t = Float(since - holdMs) / Float(restMs); env = 1 - t * t * (3 - 2 * t) }
        return env * (1 + boostNow(nowMs))
    }
    public func isResting(_ nowMs: Int64) -> Bool { scale(nowMs) <= 0 }
    public func multFor(_ speedDpPerS: Float) -> Float { min(max(1 + speedDpPerS / 250, 1), DriftEngagement.maxMult) }
}

/// Word-rain (matrix-style) maths. Kotlin source: WordRainMath.kt.
public enum WordRainMath {
    public static let speedMultMin: Float = 0.25
    public static let speedMultMax: Float = 3
    public static func columnCount(_ width: Float, _ colW: Float) -> Int {
        if colW <= 0 || width <= 0 { return 3 }
        return max(3, Int(width / colW))
    }
    public static func trailAlpha(_ index: Int, _ trailLen: Int) -> Float {
        if trailLen <= 0 || index < 0 || index >= trailLen { return 0 }
        return min(max(1 - Float(index) / Float(trailLen), 0), 1)
    }
    public static func wrapped(_ headY: Float, _ trailLen: Int, _ glyphH: Float, _ height: Float) -> Bool {
        headY - Float(trailLen) * glyphH > height
    }
    public static func clampSpeedMultiplier(_ current: Float, _ deltaPx: Float, _ unitPx: Float,
                                            min lo: Float = speedMultMin, max hi: Float = speedMultMax) -> Float {
        if unitPx <= 0 { return Swift.min(Swift.max(current, lo), hi) }
        return Swift.min(Swift.max(current + deltaPx / unitPx, lo), hi)
    }
}
