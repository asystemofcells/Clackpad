#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The strip search band (query mode). Port of NativeKeyboardView.drawSearchStrip / drawSearchResults /
/// onSearchStripDown / onSearchResultsDown / onSearchMove / onSearchUp and the landscape twins. While
/// `BoardState.queryMode` names a kind, the query readout replaces the suggestion strip and the
/// results row takes the function row's place. The controller owns the query text and the results
/// (`queryText`, `queryResults`); the board draws them and sends `.token("search:close")` for the
/// close box and `.token("search:pick:<index>")` for a result.
extension ClackpadBoardView {
    var searchKind: KeyboardSearchKind? { SearchBandMath.kind(forMode: state.queryMode) }
    var searching: Bool { searchKind != nil }

    /// Design units per dp (the Jot buttons are sized in dp).
    var duPerDp: Double { scale > 0 ? 1 / Double(scale) : 1 }

    /// Where the query readout goes: the suggestion band (landscape: the whole strip column).
    var searchStripRect: LRect {
        if let g = land { return g.stripFullRect }
        return LRect(Double(geo.keyAreaL), 0, Double(geo.keyAreaL + geo.keyAreaW), Double(geo.suggH))
    }

    /// Where the results go: the function row's band (landscape: the console's token band).
    var searchResultsRect: LRect {
        if let g = land {
            let rs = [g.modeTogRect, g.shiftRect, g.ctrlRect, g.altRect, g.clickboxRect]
            return LRect(rs.map { $0.left }.min() ?? 0, rs.map { $0.top }.min() ?? 0, rs.map { $0.right }.max() ?? 0, rs.map { $0.bottom }.max() ?? 0)
        }
        return LRect(Double(geo.keyAreaL), Double(geo.funcY), Double(geo.keyAreaL + geo.keyAreaW), Double(geo.funcY + geo.funcH))
    }

    var searchQueryFont: Double { SearchBandMath.queryFontPx * (landscape ? 1 : cfg.suggSize) }

    func searchTextWidth(_ s: String, size: CGFloat, bold: Bool = false) -> Double {
        Double((s as NSString).size(withAttributes: [.font: UIFont.systemFont(ofSize: size, weight: bold ? .bold : .medium)]).width)
    }

    func rebuildSearch() {
        guard let kind = searchKind else {
            searchLayout = SearchBandMath.ResultLayout(); searchScroll = 0
            pressedSearchResult = -1; pressedSearchClose = false; searchKey = ""
            return
        }
        let band = searchResultsRect
        if searchKey != state.queryMode { searchScroll = 0; pressedSearchResult = -1 }
        searchKey = state.queryMode
        let jotPx = CGFloat(Double(JotStripMath.fontDp) * duPerDp)
        let pill = CGFloat(SearchBandMath.pillFont)
        searchLayout = SearchBandMath.layoutResults(kind: kind, results: state.queryResults, band: band, duPerDp: duPerDp,
                                                    maxCellH: landscape ? SearchBandMath.landCellMaxH : .infinity) { [unowned self] in
            self.searchTextWidth($0, size: kind == .jot ? jotPx : pill, bold: kind == .jot)
        }
        searchScroll = SearchModeMath.clampScroll(searchScroll, total: searchLayout.totalWidth, viewport: band.width)
    }

    // MARK: drawing

    func drawSearchStrip(_ ctx: CGContext) {
        guard let kind = searchKind else { return }
        let band = searchStripRect
        guard band.height > 0 else { return }
        let close = SearchBandMath.closeRect(band: band)
        let fontPx = CGFloat(searchQueryFont)
        drawText(ctx, kind == .jot ? "✎" : "🔍", size: fontPx, bold: false, color: 0xFFFFFFFF, alpha: 1,
                 center: CGPoint(x: SearchBandMath.iconCenterX(band: band), y: band.centerY))
        let typed = !state.queryText.isEmpty
        let label = typed ? state.queryText : (state.queryPlaceholder.isEmpty ? SearchModeMath.placeholder(kind) : state.queryPlaceholder)
        let left = SearchBandMath.textLeft(band: band)
        let right = SearchBandMath.textRight(band: band)
        let shown = SearchBandMath.tailEllipsize(label, maxWidth: max(right - left, 1)) { searchTextWidth($0, size: fontPx) }
        let w = searchTextWidth(shown, size: fontPx)
        drawText(ctx, shown, size: fontPx, bold: false, color: typed ? SkinTokens.hex("#F2F2F4") : SkinTokens.hex("#7A7A82"), alpha: 1,
                 center: CGPoint(x: left + w / 2, y: band.centerY))
        let cx = SearchBandMath.caretX(textLeft: left, textRight: right, shownWidth: w)
        ctx.setFillColor(C.cg(accent))
        ctx.fill(CGRect(x: cx, y: band.top + SearchBandMath.caretInset, width: SearchBandMath.caretW,
                        height: max(band.height - 2 * SearchBandMath.caretInset, 1)))
        if pressedSearchClose {
            ctx.setFillColor(C.cg(SkinTokens.rgba(255, 255, 255, 0.12)))
            ctx.addPath(C.roundRect(cgRect(close), 16, 16)); ctx.fillPath()
        }
        drawText(ctx, "✕", size: CGFloat(SearchBandMath.closeFont), bold: false, color: 0xFFFFFFFF, alpha: pressedSearchClose ? 1 : 0.85,
                 center: CGPoint(x: close.centerX, y: close.centerY))
    }

    func drawSearchResults(_ ctx: CGContext) {
        guard let kind = searchKind else { return }
        if !landscape && geo.funcH <= 0 { return }
        let band = searchResultsRect
        let bandRect = cgRect(band)
        if landscape {
            ctx.setFillColor(C.cg(caseTokens.toolBg))
            ctx.addPath(C.roundRect(bandRect, 16, 16)); ctx.fillPath()
        }
        if searchLayout.rects.isEmpty {
            drawText(ctx, SearchModeMath.emptyHint(kind, state.queryText), size: CGFloat(SearchBandMath.hintFont), bold: false,
                     color: SkinTokens.hex("#7E7A8C"), alpha: 1, center: CGPoint(x: band.centerX, y: band.centerY))
            return
        }
        ctx.saveGState()
        ctx.clip(to: bandRect)
        ctx.translateBy(x: CGFloat(searchScroll), y: 0)
        let style = SearchBandMath.cellStyle(kind)
        for (i, lr) in searchLayout.rects.enumerated() where i < state.queryResults.count {
            let box = cgRect(lr)
            let value = state.queryResults[i]
            let pressed = i == pressedSearchResult
            let rad = CGFloat(SearchBandMath.pillRadius)
            switch style {
            case .glyph:
                if pressed {
                    ctx.setFillColor(C.cg(SkinTokens.rgba(255, 255, 255, 0.12)))
                    ctx.addPath(C.roundRect(box, rad, rad)); ctx.fillPath()
                }
                drawText(ctx, value, size: box.height * CGFloat(SearchBandMath.emojiFontFrac), bold: false, color: 0xFFFFFFFF, alpha: 1,
                         center: CGPoint(x: box.midX, y: box.midY))
            case .pill, .image:
                ctx.setFillColor(C.cg(SkinTokens.rgba(255, 255, 255, pressed ? 0.16 : 0.06)))
                ctx.addPath(C.roundRect(box, rad, rad)); ctx.fillPath()
                let size = style == .image ? CGFloat(SearchBandMath.hintFont) : CGFloat(SearchBandMath.pillFont)
                drawText(ctx, value, size: size, bold: false, color: SkinTokens.hex("#E4E4EC"), alpha: 1,
                         center: CGPoint(x: box.midX, y: box.midY), maxWidth: box.width - CGFloat(SearchBandMath.cellInset) * 2)
            case .jotButton:
                let (fill, ink, ring) = chipColors(JotStripMath.isPrimary(value) ? .primary : .neutral)
                var f = fill
                if pressed, let ff = fill { f = StripChipMath.pressedFill(ff, ink) }
                let jr = CGFloat(StripChipMath.radius(Double(box.height)))
                if let ff = f { ctx.setFillColor(C.cg(ff)); ctx.addPath(C.roundRect(box, jr, jr)); ctx.fillPath() }
                if let rg = ring { ctx.addPath(C.roundRect(box, jr, jr)); ctx.setStrokeColor(C.cg(rg)); ctx.setLineWidth(3); ctx.strokePath() }
                let fontDu = searchLayout.jotFontDu > 0 ? searchLayout.jotFontDu : Double(JotStripMath.fontDp) * duPerDp
                let pad = searchLayout.jotPadDu > 0 ? searchLayout.jotPadDu : Double(JotStripMath.padDp) * duPerDp
                drawText(ctx, value, size: CGFloat(fontDu), bold: true, color: ink, alpha: 1, center: CGPoint(x: box.midX, y: box.midY),
                         maxWidth: box.width - CGFloat(pad) * 2 + 2)
            }
        }
        ctx.restoreGState()
    }

    // MARK: touch

    func searchDown(_ ptr: Pointer, _ x: Double, _ y: Double) {
        pressedSearchClose = false; pressedSearchResult = -1
        ptr.dragging = false
        ptr.scrollStart = searchScroll
        let strip = searchStripRect
        if strip.contains(x, y) {
            pressedSearchClose = SearchBandMath.closeRect(band: strip).contains(x, y)
            ptr.tapIndex = -1
        } else {
            ptr.tapIndex = 0   // marks "down in results"
            pressedSearchResult = SearchBandMath.resultAt(searchLayout, kind: searchKind ?? .text, scroll: searchScroll, x: x, y: y, duPerDp: duPerDp)
            if pressedSearchResult >= 0 { emit(.feedback("key")) }
        }
        setNeedsDisplay()
    }

    func searchMove(_ ptr: Pointer, _ x: Double, _ y: Double) {
        guard let kind = searchKind else { return }
        if ptr.tapIndex < 0 {
            let on = SearchBandMath.closeRect(band: searchStripRect).contains(x, y)
            if pressedSearchClose != on { pressedSearchClose = on; setNeedsDisplay() }
            return
        }
        let dx = x - ptr.downDU.0
        if !ptr.dragging && abs(dx) > SearchBandMath.dragSlop { ptr.dragging = true; pressedSearchResult = -1 }
        if ptr.dragging {
            let next = SearchBandMath.dragScroll(startScroll: ptr.scrollStart, dx: dx, total: searchLayout.totalWidth, viewport: searchResultsRect.width)
            if next != searchScroll { searchScroll = next; a11yCache = nil; setNeedsDisplay() }
        } else if pressedSearchResult >= 0,
                  SearchBandMath.resultAt(searchLayout, kind: kind, scroll: searchScroll, x: x, y: y, duPerDp: duPerDp) != pressedSearchResult {
            pressedSearchResult = -1; setNeedsDisplay()
        }
    }

    func searchUp(_ ptr: Pointer, _ x: Double, _ y: Double) {
        let closePressed = pressedSearchClose
        let resultPressed = pressedSearchResult
        let dragged = ptr.dragging
        pressedSearchClose = false; pressedSearchResult = -1
        defer { setNeedsDisplay() }
        guard let kind = searchKind else { return }
        if ptr.tapIndex < 0 {
            if closePressed && SearchBandMath.closeRect(band: searchStripRect).contains(x, y) {
                emit(.feedback("action"))
                emit(.token("search:close"))
            }
        } else if !dragged, resultPressed >= 0,
                  SearchBandMath.resultAt(searchLayout, kind: kind, scroll: searchScroll, x: x, y: y, duPerDp: duPerDp) == resultPressed {
            emit(.feedback("suggest"))
            emit(.token("search:pick:\(resultPressed)"))
        }
    }

    func searchCancel() {
        pressedSearchClose = false; pressedSearchResult = -1
        setNeedsDisplay()
    }
}
#endif
