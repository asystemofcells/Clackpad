#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Suggestions drawn on the fret bars. Port of FretSurface.kt (config, drawing, hit testing) and the
/// NativeKeyboardView hooks (`fretFeed`, `buildFretLayout`, `fretShown`, `fretAccept`, flick-up).
/// Off unless an enabled extension contributes a `frets` suggestion surface, as on Android. Portrait
/// only: the landscape board has no fret bars to hang words on in this port.
extension ClackpadBoardView {
    /// Re-reads the extension registry (one stat); sets `fretCfg`.
    func reloadFrets() {
        ExtensionRegistry.attach()
        ExtensionRegistry.refreshIfChanged()
        var next: FretSuggestionModel.FretConfig?
        if let entry = ExtensionRegistry.surfaceFor("frets") {
            let spec = entry.spec.resolved(ExtensionRegistry.live(entry.extId)?.config ?? [:])
            next = FretSuggestionModel.FretConfig(spec: spec)
        }
        if next == fretCfg { return }
        fretCfg = next
        fretLayoutStale = true
        if next == nil { fretSegs = []; fretCands = []; fretPressed = -1 } else { fretFeed() }
    }

    /// True while the frets have words to show and nothing else owns the suggestion band.
    var fretShown: Bool {
        guard fretCfg != nil, !landscape, !searching, state.flash == nil, !onSymbols, !showNumpad,
              state.pendingChoice == nil, state.glideAlternatives == nil, state.actionChips.isEmpty,
              cfg.keyStyle != "katli" else { return false }
        fretEnsure()
        return !fretSegs.isEmpty
    }

    /// `replaceStrip`: the strip's word chips give way while the frets show the same words.
    var fretReplacesStrip: Bool { fretCfg?.replaceStrip == true && fretShown }

    /// Hands the strip's real candidates (the typed word excluded) to the frets.
    func fretFeed() {
        guard fretCfg != nil, !landscape else { fretSegs = []; return }
        fretCands = FretBoard.candidates(state.suggestions, typed: state.wordPrefix + state.wordTail)
        fretPrefixLen = state.wordPrefix.count
        if fretLayoutStale { buildFretLayout() }
        fretPlace()
    }

    func fretEnsure() {
        guard fretCfg != nil, !landscape, fretLayoutStale else { return }
        buildFretLayout()
        fretPlace()
    }

    func buildFretLayout() {
        let letters: [FretBoard.LetterKey] = onSymbols ? [] : keys.compactMap { k in
            guard k.role == .letter, k.capKind == .letter, let c = k.output.first, k.output.count == 1 else { return nil }
            return FretBoard.LetterKey(letter: c, row: k.row, centerX: Double(k.rect.midX))
        }
        fretLayout = FretBoard.layout(geo, keyStyle: cfg.keyStyle, letters: letters, scale: Double(scale))
        fretLayoutStale = !(scale > 0)
    }

    func fretPlace() {
        guard let c = fretCfg, !fretLayoutStale, !fretLayout.bands.isEmpty, !fretCands.isEmpty, scale > 0 else {
            fretSegs = []; fretPressed = -1
            return
        }
        let sc = Double(scale)
        let font = UIFont.systemFont(ofSize: CGFloat(FretBoard.textPt(c, bandH: fretLayout.bands[0].h, scale: sc)), weight: .medium)
        fretSegs = FretSuggestionModel.assign(fretCands, prefixLen: fretPrefixLen, layout: fretLayout, cfg: c) {
            Double(($0 as NSString).size(withAttributes: [.font: font]).width) / sc
        }
        if fretPressed >= fretSegs.count { fretPressed = -1 }
    }

    // MARK: hit testing (design units)

    func fretTapHit(_ x: Double, _ y: Double, anyGesture: Bool = false) -> Int {
        guard let c = fretCfg, fretShown else { return -1 }
        return FretBoard.tapHit(fretSegs, fretLayout, c, scale: Double(scale), x: x, y: y, anyGesture: anyGesture)
    }

    func fretFlickStart(_ x: Double, _ y: Double) -> Int {
        guard let c = fretCfg, fretShown else { return -1 }
        return FretBoard.flickStart(fretSegs, fretLayout, c, x: x, y: y)
    }

    func fretAccept(_ i: Int) {
        guard fretSegs.indices.contains(i) else { return }
        emit(.feedback("suggest"))
        emit(.suggestionPicked(word: fretSegs[i].word, replacing: state.wordPrefix))
    }

    /// Release of a touch that began on the key row under a fret word: true (and the word sent) when it flicked up.
    func fretFlickFired(_ ptr: Pointer, _ x: Double, _ y: Double) -> Bool {
        let seg = ptr.flickSeg
        ptr.flickSeg = -1
        guard seg >= 0, let c = fretCfg, fretShown, !ptr.gliding,
              FretBoard.isFlick(c, dx: x - ptr.downDU.0, dy: y - ptr.downDU.1, scale: Double(scale)) else { return false }
        fretAccept(seg)
        return true
    }

    // MARK: drawing

    private func fretStop(_ f: SkinFill, _ pos: Double) -> UInt32 {
        switch f {
        case .solid(let c): return c
        case .linear(_, let stops), .radial(_, _, _, _, let stops):
            return stops.min { abs($0.pos - pos) < abs($1.pos - pos) }?.color ?? 0xFF808080
        }
    }

    /// `readable`: `fg` (alpha folded in) pushed toward black or white until it reads at 4.5:1 on `bg`.
    private func fretReadable(_ fg: UInt32, _ bg: UInt32) -> UInt32 {
        var c = BoardColor.mix(bg, fg | 0xFF00_0000, Double(BoardColor.alpha(fg)) / 255)
        if BoardColor.contrast(c, bg) >= BoardColor.smallTextContrast { return c }
        let toward: UInt32 = BoardColor.luminance(bg) > 0.4 ? 0xFF00_0000 : 0xFFFF_FFFF
        for _ in 1...10 {
            c = BoardColor.mix(c, toward, 0.18)
            if BoardColor.contrast(c, bg) >= BoardColor.smallTextContrast { return c }
        }
        return BoardColor.onAccentSmallText(bg)
    }

    func drawFrets(_ ctx: CGContext) {
        guard let c = fretCfg, fretShown, let b0 = fretLayout.bands.first else { return }
        let sc = Double(scale)
        let fontDu = CGFloat(FretBoard.textPt(c, bandH: b0.h, scale: sc) / sc)
        let ink0 = BoardColor.hex("#ECEAF6")
        if c.textLook {
            let keyFace: UInt32 = lightDeck ? 0xFFE9E5D9 : 0xFF22212A
            let ink: UInt32 = lightDeck ? 0xFF1A1A1C : ink0
            let color: UInt32
            switch c.colorRole {
            case "accent": color = fretReadable(accent, keyFace)
            case "dim": color = fretReadable(BoardColor.withAlpha(ink, 0xB4), keyFace)
            default: color = fretReadable(ink, keyFace)
            }
            let halo: UInt32 = BoardColor.luminance(color) > 0.4 ? 0xB300_0000 : 0xB3FF_FFFF
            for (i, s) in fretSegs.enumerated() {
                let b = fretLayout.bands[s.band]
                // The baseline sits on the bar's top line, kept on screen under the view's top edge.
                let baseline = max(CGFloat(b.y), fontDu)
                drawText(ctx, s.text, size: fontDu, bold: false, color: color, alpha: i == fretPressed ? 0.6 : 1,
                         center: CGPoint(x: CGFloat(s.x + s.w / 2), y: baseline - fontDu * 0.36), shadow: halo, shadowBlur: 1.2 / CGFloat(sc))
            }
            return
        }
        let phDu = CGFloat(FretBoard.plateHeightPt(c, bandH: b0.h, scale: sc) / sc)
        let ft = SkinTokens.fret(cfg.fretColorway)
        let hasBars = !geo.fretRects.isEmpty
        let top: UInt32, mid: UInt32, bot: UInt32, ink: UInt32
        if c.colorRole == "accent" {
            // The accent glows best on a dark inset plate, whatever the bar or board is made of.
            top = 0xFF2C2B35; mid = 0xFF1F1E27; bot = 0xFF16151B; ink = ink0
        } else if hasBars {
            top = BoardColor.mix(fretStop(ft.fretBg, 0.44), 0xFFFFFFFF, 0.22)
            mid = BoardColor.mix(fretStop(ft.fretBg, 0.50), 0xFFFFFFFF, 0.22)
            bot = BoardColor.mix(fretStop(ft.fretBg, 0.60), 0xFFFFFFFF, 0.12)
            ink = ft.fretTxt
        } else if lightDeck {
            top = 0xFFF4F1E9; mid = 0xFFE9E5D9; bot = 0xFFD9D4C5; ink = 0xFF1A1A1C
        } else {
            top = 0xFF2A2933; mid = 0xFF22212A; bot = 0xFF1A1920; ink = ink0
        }
        let avg = BoardColor.mix(mid, bot, 0.5)
        let textColor: UInt32
        switch c.colorRole {
        case "accent": textColor = fretReadable(accent, avg)
        case "dim": textColor = fretReadable(BoardColor.withAlpha(ink, 0xB4), avg)
        default: textColor = fretReadable(ink, avg)
        }
        let px = 1 / CGFloat(sc)   // one point in design units
        for (i, s) in fretSegs.enumerated() {
            let b = fretLayout.bands[s.band]
            let cy = CGFloat(b.y + b.h / 2)
            let pTop = max(0, cy - phDu / 2)
            let r = CGRect(x: CGFloat(s.x), y: pTop, width: CGFloat(s.w), height: phDu)
            let rad = phDu / 2
            // Soft shadow under the plate: the label stands off the bar.
            ctx.setFillColor(C.cg(0x6600_0000))
            ctx.addPath(C.roundRect(r.offsetBy(dx: 0, dy: px * 1.3), rad, rad)); ctx.fillPath()
            C.fill(C.roundRect(r, rad, rad), .linear(angle: 180, stops: [GradientStop(0, top), GradientStop(0.5, mid), GradientStop(1, bot)]), in: ctx)
            if i == fretPressed {
                ctx.setFillColor(C.cg(0x3A00_0000))
                ctx.addPath(C.roundRect(r, rad, rad)); ctx.fillPath()
            }
            // Rim: a dark hairline all round, a bright edge along the top.
            let lw = max(px, px * 0.6)
            ctx.setLineWidth(lw)
            ctx.setStrokeColor(C.cg(0x8800_0000))
            ctx.addPath(C.roundRect(r, rad, rad)); ctx.strokePath()
            ctx.setStrokeColor(C.cg(0x66FF_FFFF))
            ctx.move(to: CGPoint(x: r.minX + rad * 0.7, y: r.minY + lw))
            ctx.addLine(to: CGPoint(x: r.maxX - rad * 0.7, y: r.minY + lw))
            ctx.strokePath()
            drawText(ctx, s.text, size: fontDu, bold: false, color: textColor, alpha: 1, center: CGPoint(x: r.midX, y: r.midY))
        }
    }
}
#endif
