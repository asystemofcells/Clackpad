import Foundation

/// Geometry of the strip search band: the query readout that replaces the suggestion strip and the
/// results row that takes the function row's place. Port of the query-mode maths in
/// NativeKeyboardView.kt (`searchStripBand`, `searchCloseRect`, `updateSearchLayout`,
/// `searchResultAt`, `tailEllipsize`) on top of `SearchModeMath`. All design units; the board view
/// only measures text and draws.
public enum SearchBandMath {
    public static let iconW = 56.0
    public static let padX = 22.0
    public static let queryFontPx = 40.0
    public static let caretW = 3.0
    public static let caretInset = 22.0
    public static let closeBox = 72.0
    public static let closeFont = 38.0
    public static let cellInset = 14.0
    public static let pillPadX = 26.0
    public static let pillRadius = 18.0
    public static let pillFont = 34.0
    public static let emojiFontFrac = 0.62
    public static let hintFont = 30.0
    /// `STRIP_DRAG_SLOP`: a horizontal drag past this scrolls the results instead of tapping.
    public static let dragSlop = 16.0
    /// Landscape's cap on a result cell's height.
    public static let landCellMaxH = 220.0

    /// How a result is drawn.
    public enum CellStyle: Equatable, Sendable {
        /// A glyph on a bare square (emoji).
        case glyph
        /// A text pill (dictionary, clips, text, app names).
        case pill
        /// A square thumbnail cell (stickers, GIFs); the board draws a text pill when no thumbnail is known.
        case image
        /// A Jot button (Save / Undo / Done), laid out by `JotStripMath`.
        case jotButton
    }

    public static func cellStyle(_ kind: KeyboardSearchKind) -> CellStyle {
        switch kind {
        case .emoji: return .glyph
        case .stickers, .gif: return .image
        case .jot: return .jotButton
        case .dict, .clip, .text, .smartActionApps: return .pill
        }
    }

    /// The kind a `BoardState.queryMode` string names, or nil when the strip is not in query mode.
    public static func kind(forMode mode: String) -> KeyboardSearchKind? {
        mode.isEmpty ? nil : KeyboardSearchKind(rawValue: mode)
    }

    // MARK: query strip

    /// The ✕ box at the trailing end of the query strip.
    public static func closeRect(band: LRect) -> LRect {
        let cy = band.centerY
        let half = min(closeBox, band.height) / 2
        return LRect(band.right - padX - closeBox, cy - half, band.right - padX, cy + half)
    }

    /// Where the query text starts (after the lead icon).
    public static func textLeft(band: LRect) -> Double { band.left + padX + iconW + padX }

    /// Where the query text must end: before the ✕ and the caret's own sliver.
    public static func textRight(band: LRect) -> Double { closeRect(band: band).left - padX - caretW * 3 }

    /// The query's centre-line icon x.
    public static func iconCenterX(band: LRect) -> Double { band.left + padX + iconW / 2 }

    /// `tailEllipsize`: a long query keeps its end (where the caret and the next key are).
    public static func tailEllipsize(_ s: String, maxWidth: Double, width: (String) -> Double) -> String {
        if width(s) <= maxWidth { return s }
        var out = Array(s)
        while out.count > 1 && width("…" + String(out)) > maxWidth { out.removeFirst() }
        return "…" + String(out)
    }

    /// The caret's x after the drawn text, held inside the text run.
    public static func caretX(textLeft: Double, textRight: Double, shownWidth: Double) -> Double {
        min(textLeft + shownWidth + caretW * 2, textRight)
    }

    // MARK: results row

    public struct ResultLayout: Equatable, Sendable {
        /// One rect per result, absolute design units, unscrolled.
        public var rects: [LRect] = []
        public var totalWidth = 0.0
        /// Jot only: the font size and label padding the layout settled on (0 = not Jot).
        public var jotFontDu = 0.0
        public var jotPadDu = 0.0
        public init() {}
    }

    /// `updateSearchLayout`. `band` is the function row's rect (minus the one-handed rail),
    /// `duPerDp` converts the Jot button sizes, `textWidth` measures a label at `pillFont` (or the
    /// Jot font for `.jot`).
    /// `maxCellH` caps the cell height (landscape's `SEARCH_CELL_MAX_H`); the cells are centred in the band.
    public static func layoutResults(kind: KeyboardSearchKind, results: [String], band: LRect, duPerDp: Double,
                                     maxCellH: Double = .infinity, textWidth: (String) -> Double) -> ResultLayout {
        var out = ResultLayout()
        if band.height <= 0 || results.isEmpty { return out }
        if kind == .jot {
            let lay = JotStripMath.layout(results, band: DataRect(band.left, band.top, band.right, band.bottom),
                                          duPerDp: Float(duPerDp)) { Float(textWidth($0)) }
            out.rects = lay.rects.map { LRect($0.left, $0.top, $0.right, $0.bottom) }
            out.jotFontDu = Double(lay.fontDu)
            out.jotPadDu = Double(lay.padDu)
            out.totalWidth = Double(lay.totalWidth)
            return out
        }
        let cellH = min(max(band.height - 2 * cellInset, 1), maxCellH)
        let style = cellStyle(kind)
        let widths: [Double] = results.map { r in
            switch style {
            case .glyph, .image: return cellH
            default: return textWidth(r) + 2 * pillPadX
            }
        }
        let lefts = SearchModeMath.lefts(widths)
        let top = band.top + (band.height - cellH) / 2
        for i in widths.indices {
            let x = band.left + lefts[i]
            out.rects.append(LRect(x, top, x + widths[i], top + cellH))
        }
        out.totalWidth = SearchModeMath.totalWidth(widths)
        return out
    }

    /// `searchResultAt`: the result whose box holds (x, y) with `scroll` (<= 0) applied, or -1.
    /// Jot buttons use their taller `hitBox`.
    public static func resultAt(_ layout: ResultLayout, kind: KeyboardSearchKind, scroll: Double, x: Double, y: Double,
                                duPerDp: Double) -> Int {
        for (i, r0) in layout.rects.enumerated() {
            var r = r0
            if kind == .jot {
                let hb = JotStripMath.hitBox(DataRect(r.left, r.top, r.right, r.bottom), Float(duPerDp))
                r = LRect(hb.left, hb.top, hb.right, hb.bottom)
            }
            if y >= r.top && y <= r.bottom && x >= r.left + scroll && x <= r.right + scroll { return i }
        }
        return -1
    }

    /// Scroll after dragging `dx` from `startScroll`, clamped to the results.
    public static func dragScroll(startScroll: Double, dx: Double, total: Double, viewport: Double) -> Double {
        SearchModeMath.clampScroll(startScroll + dx, total: total, viewport: viewport)
    }
}
