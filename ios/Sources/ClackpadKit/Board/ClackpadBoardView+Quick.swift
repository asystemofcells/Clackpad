#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The landscape quick-access strip: the user's function row on the landscape console. Port of
/// NativeLandscapeKeyboardView.drawQuickRow / drawQuickTile / drawQuickChevron and onQuickDown /
/// onQuickMove / onQuickUp, on top of `LandportQuickRow` (which tokens, where, how it scrolls).
extension ClackpadBoardView {
    /// The strip's rect in design units; nil in portrait, with no strip, or while a search owns the column.
    var quickRowRectDU: LRect? {
        guard landscape, !searching else { return nil }
        return land?.quickRowRect
    }

    func rebuildQuickRow() {
        guard landscape, let r = land?.quickRowRect else {
            quickTokens = []; quickLayout = nil; quickScroll = 0; quickPressed = -1
            return
        }
        quickTokens = LandportQuickRow.forConsole(cfg.rowItems)
        let lay = LandportQuickRow.Layout(tokenCount: quickTokens.count, rowW: r.width, rowH: r.height)
        quickLayout = lay
        quickScroll = lay.clamp(quickScroll)
    }

    // MARK: drawing

    func drawQuickRow(_ ctx: CGContext) {
        guard let r = quickRowRectDU, let lay = quickLayout, !quickTokens.isEmpty else { return }
        let tray = cgRect(r)
        // The tray: the same family as the click box and the centre panel.
        ctx.setFillColor(C.cg(caseTokens.toolBg))
        ctx.addPath(C.roundRect(tray, 16, 16)); ctx.fillPath()
        ctx.addPath(C.roundRect(tray.insetBy(dx: 1, dy: 1), 16, 16))
        ctx.setStrokeColor(C.cg(lightDeck ? SkinTokens.rgba(0, 0, 0, 0.14) : SkinTokens.rgba(255, 255, 255, 0.08)))
        ctx.setLineWidth(2); ctx.strokePath()
        let accentColor = accent
        ctx.saveGState()
        ctx.clip(to: tray)
        ctx.translateBy(x: tray.minX, y: tray.minY)
        // A hairline between two neighbouring buttons, under them; none beside one that is not on show.
        let sepH = CGFloat(r.height * LandportQuickRow.sepHFrac)
        ctx.setFillColor(C.cg(separatorColor))
        for i in 1..<max(quickTokens.count, 1) where lay.shown(i - 1, scroll: quickScroll) && lay.shown(i, scroll: quickScroll) {
            let x = CGFloat(lay.tileRect(i, scroll: quickScroll).left)
            ctx.fill(CGRect(x: x - CGFloat(LandportQuickRow.sepW) / 2, y: (tray.height - sepH) / 2, width: CGFloat(LandportQuickRow.sepW), height: sepH))
        }
        for (i, token) in quickTokens.enumerated() where lay.shown(i, scroll: quickScroll) {
            drawQuickTile(ctx, token, cgRect(lay.tileRect(i, scroll: quickScroll)), pressed: i == quickPressed, accent: accentColor)
        }
        ctx.restoreGState()
        if lay.moreLeft(quickScroll) { drawQuickChevron(ctx, x: tray.minX + CGFloat(LandportQuickRow.chevronInset), y: tray.midY, dir: -1, color: accentColor) }
        if lay.moreRight(quickScroll) { drawQuickChevron(ctx, x: tray.maxX - CGFloat(LandportQuickRow.chevronInset), y: tray.midY, dir: 1, color: accentColor) }
    }

    func drawQuickTile(_ ctx: CGContext, _ token: String, _ rect: CGRect, pressed: Bool, accent a: UInt32) {
        if pressed {
            ctx.setFillColor(C.cg(BoardColor.withAlpha(a, 70)))
            ctx.addPath(C.roundRect(rect.insetBy(dx: 6, dy: 8), 14, 14)); ctx.fillPath()
        }
        // `.fi:active{filter:brightness(.6)}`
        let alpha = pressed ? 0.6 : 1.0
        let size = rect.height * CGFloat(LandportQuickRow.iconFrac) * 0.62
        if let sym = FunctionRowModel.sfSymbol[token] {
            drawSymbol(ctx, sym, in: rect, size: size, color: iconColor, alpha: alpha)
        } else {
            let text = FunctionRowModel.glyph[token] ?? String(token.prefix(4)).uppercased()
            drawText(ctx, text, size: text.count > 2 ? rect.height * 0.26 : rect.height * 0.33, bold: true, color: iconColor, alpha: alpha,
                     center: CGPoint(x: rect.midX, y: rect.midY), maxWidth: rect.width - 20)
        }
    }

    func drawQuickChevron(_ ctx: CGContext, x: CGFloat, y: CGFloat, dir: CGFloat, color: UInt32) {
        let tipX = x + dir * 8, backX = x - dir * 8
        ctx.saveGState()
        ctx.setStrokeColor(C.cg(BoardColor.withAlpha(color, 215)))
        ctx.setLineWidth(6); ctx.setLineCap(.round); ctx.setLineJoin(.round)
        ctx.move(to: CGPoint(x: backX, y: y - 18))
        ctx.addLine(to: CGPoint(x: tipX, y: y))
        ctx.addLine(to: CGPoint(x: backX, y: y + 18))
        ctx.strokePath()
        ctx.restoreGState()
    }

    // MARK: touch

    func quickDown(_ ptr: Pointer, _ x: Double) {
        guard let lay = quickLayout, let r = quickRowRectDU else { return }
        ptr.scrollStart = quickScroll
        ptr.dragging = false
        let idx = lay.tileAt(x - r.left, scroll: quickScroll)
        ptr.tapIndex = idx
        quickPressed = idx
        if idx >= 0, idx < quickTokens.count, LandportQuickRow.longPressTokens.contains(quickTokens[idx]) {
            let token = quickTokens[idx]
            schedule(ptr, ms: cfg.longPressMs) { [weak self, weak ptr] in
                guard let self, let ptr, !ptr.dragging else { return }
                ptr.longFired = true
                self.quickPressed = -1
                self.emit(.tokenHeld(token))
                self.setNeedsDisplay()
            }
        }
        setNeedsDisplay()
    }

    func quickMove(_ ptr: Pointer, _ x: Double, _ y: Double) {
        guard let lay = quickLayout, let r = quickRowRectDU else { return }
        let dx = x - ptr.downDU.0, dy = y - ptr.downDU.1
        if !ptr.dragging && lay.scrolls && abs(dx) > LandportQuickRow.dragSlop && abs(dx) > abs(dy) {
            // Past the slop and mostly sideways: a scroll, not a tap.
            ptr.dragging = true
            ptr.longWork?.cancel()
            quickPressed = -1
        }
        if ptr.dragging {
            quickScroll = lay.clamp(ptr.scrollStart - dx)
        } else if quickPressed >= 0 {
            let still = r.contains(x, y) && lay.tileAt(x - r.left, scroll: quickScroll) == ptr.tapIndex
            if !still { quickPressed = -1; ptr.longWork?.cancel() }
        }
        setNeedsDisplay()
    }

    func quickUp(_ ptr: Pointer, _ x: Double, _ y: Double) {
        let idx = ptr.tapIndex
        let tapped = quickPressed == idx && idx >= 0 && !ptr.dragging && !ptr.longFired
        if ptr.dragging { a11yCache = nil }
        quickPressed = -1
        setNeedsDisplay()
        guard tapped, idx < quickTokens.count, let lay = quickLayout, let r = quickRowRectDU,
              r.contains(x, y), lay.tileAt(x - r.left, scroll: quickScroll) == idx else { return }
        fireQuickToken(quickTokens[idx])
    }

    func quickCancel() {
        quickPressed = -1
        setNeedsDisplay()
    }

    /// What a tap on a button does: what the same token does on the portrait row. `collapse` hides the keyboard.
    func fireQuickToken(_ token: String) {
        emit(.token(token))
    }
}
#endif
