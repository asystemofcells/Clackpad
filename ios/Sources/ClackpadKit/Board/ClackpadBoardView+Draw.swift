#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Drawing. Port of NativeKeyboardView.onDraw / drawKey / drawSuggestionStrip,
/// NativeFunctionRow.onDraw, NativeTrackpad.onDraw and CasePainter.drawBoard / drawBezelAndChin.
/// Everything is drawn in design units under one `scale` transform; the static deck
/// (case, rails, frets, bezel, chin background) is cached as one image.
extension ClackpadBoardView {
    typealias C = BoardSkinRenderer
    static let oneBoardStyles: Set<String> = ["candy", "jelly", "holo", "stone"]

    var caseTokens: CaseTokens { SkinTokens.caseForStyle(cfg.keyStyle, cfg.colorway) }
    var lightDeck: Bool { CaseRecipe.isLightDeck(keyStyle: cfg.keyStyle, colorway: cfg.colorway) }
    var iconColor: UInt32 {
        switch cfg.keyStyle {
        case "candy": return SkinTokens.hex(cfg.colorway == "black" ? "#d6d8dc" : "#33383f")
        case "jelly": return SkinTokens.hex(cfg.colorway == "black" ? "#d6d8dc" : "#4a4a4c")
        default: return caseTokens.toolIc
        }
    }
    var separatorColor: UInt32 {
        switch cfg.keyStyle {
        case "candy": return cfg.colorway == "black" ? SkinTokens.rgba(255, 255, 255, 0.22) : SkinTokens.rgba(0, 0, 0, 0.16)
        case "jelly": return cfg.colorway == "black" ? SkinTokens.rgba(255, 255, 255, 0.22) : SkinTokens.rgba(0, 0, 0, 0.14)
        case "chalk", "katli": return SkinTokens.rgba(0, 0, 0, 0.14)
        default: return SkinTokens.rgba(255, 255, 255, 0.16)
        }
    }
    var accent: UInt32 { BoardColor.withAlpha(cfg.glowColor, 255) }
    var nowMs: Double { (CACurrentMediaTime() - fxStart) * 1000 }

    func drawBoard(_ rect: CGRect) {
        guard let ctx = UIGraphicsGetCurrentContext(), scale > 0 else { return }
        ctx.saveGState()
        ctx.translateBy(x: xOffset, y: 0)
        ctx.scaleBy(x: scale, y: scale)
        drawDeck(ctx)
        if !landscape { drawOneHandRail(ctx) }
        let pressed = pressedKeyIndices()
        let light = keyLightBrightness()
        for (i, k) in keys.enumerated() { drawKey(ctx, k, pressed: pressed.contains(i), lightK: light) }
        for (i, k) in numpadCells.enumerated() { drawKey(ctx, k, pressed: pressed.contains(10_000 + i), lightK: light) }
        if !landscape && !searching { drawFunctionRow(ctx) }
        drawPad(ctx)
        drawQuickRow(ctx)
        if !landscape { drawFrets(ctx) }
        if searching { drawSearchStrip(ctx); drawSearchResults(ctx) } else { drawStrip(ctx) }
        if !landscape { drawCapsTab(ctx); drawChin(ctx) }
        drawSplashes(ctx)
        drawPopup(ctx)
        drawQuickPull(ctx)
        ctx.restoreGState()
    }

    // MARK: deck

    func drawDeck(_ ctx: CGContext) {
        let key = "\(landscape)|\(designW)x\(designH)|\(scale)|\(cfg.keyStyle)|\(cfg.colorway)|\(cfg.fretColorway)|\(cfg.rails)|\(cfg.railShape)|\(geo.kbh)|\(cfg.oneHandMult)\(cfg.oneHandSide)|\(cfg.chinBg.count)-\(cfg.chinBg.hashValue)"
        if deckImage == nil || deckKey != key {
            let size = CGSize(width: CGFloat(designW) * scale, height: CGFloat(designH) * scale)
            guard size.width >= 1, size.height >= 1 else { return }
            let s = scale
            deckImage = UIGraphicsImageRenderer(size: size).image { rc in
                rc.cgContext.scaleBy(x: s, y: s)
                if self.landscape { self.renderLandDeck(rc.cgContext) } else { self.renderPortraitDeck(rc.cgContext) }
            }
            deckKey = key
        }
        deckImage?.draw(in: CGRect(x: 0, y: 0, width: designW, height: designH))
    }

    func renderPortraitDeck(_ ctx: CGContext) {
        let g = geo
        let W = Double(g.kbw)
        // Ribbon (suggestion band).
        if g.suggH > 0 {
            let r = CGRect(x: 0, y: 0, width: W, height: Double(g.suggH))
            let tone: (Int, Int, Int) = lightDeck ? (245, 243, 237) : (7, 7, 7)
            C.fill(CGPath(rect: r, transform: nil), .linear(angle: 180, stops: [GradientStop(0, SkinTokens.rgba(tone.0, tone.1, tone.2, lightDeck ? 0.6 : 0.85)),
                                                                                GradientStop(1, SkinTokens.rgba(tone.0, tone.1, tone.2, 0.95))]), in: ctx)
        }
        // Case.
        let caseRect = CGRect(x: 0, y: Double(g.suggH), width: W, height: Double(g.kbh - g.suggH))
        C.drawCase(CaseRecipe.ops(keyStyle: cfg.keyStyle, colorway: cfg.colorway, rails: cfg.rails, railShape: cfg.railShape), rect: caseRect, in: ctx)
        if cfg.rails {
            let top = Double(g.caseTop), bottom = Double(g.bezelY + g.bezel)
            let rw = Double(PortraitLayout.RAIL)
            for r in [CGRect(x: 0, y: top, width: rw, height: bottom - top), CGRect(x: W - rw, y: top, width: rw, height: bottom - top)] {
                C.fill(CGPath(rect: r, transform: nil), caseTokens.railBg, in: ctx)
            }
            if cfg.railShape != "flat" && !["candy", "jelly"].contains(cfg.keyStyle) {
                let cw = 46.0
                C.fill(CGPath(rect: CGRect(x: 0, y: top, width: cw, height: Double(g.kbh) - top), transform: nil),
                       .linear(angle: 90, stops: [GradientStop(0, SkinTokens.rgba(0, 0, 0, 0.75)), GradientStop(1, 0)]), in: ctx)
                C.fill(CGPath(rect: CGRect(x: W - cw, y: top, width: cw, height: Double(g.kbh) - top), transform: nil),
                       .linear(angle: 270, stops: [GradientStop(0, SkinTokens.rgba(0, 0, 0, 0.75)), GradientStop(1, 0)]), in: ctx)
            }
        }
        // Function strip band.
        if !Self.oneBoardStyles.contains(cfg.keyStyle) {
            let fill: SkinFill = lightDeck
                ? .linear(angle: 180, stops: [GradientStop(0, SkinTokens.rgba(245, 243, 237, 0.95)), GradientStop(1, SkinTokens.rgba(233, 231, 224, 0.98))])
                : .linear(angle: 180, stops: [GradientStop(0, SkinTokens.rgba(8, 8, 11, 0.9)), GradientStop(1, SkinTokens.rgba(7, 7, 9, 0.98))])
            let line = lightDeck ? SkinTokens.rgba(0, 0, 0, 0.08) : SkinTokens.rgba(255, 255, 255, 0.05)
            var bands: [(Int, Int)] = [(g.funcY, g.funcH)]
            if g.funcY > g.suggH { bands.insert((g.suggH, g.funcY - g.suggH), at: 0) }
            for (t, h) in bands where h > 0 {
                let r = CGRect(x: 0, y: Double(t), width: W, height: Double(h))
                C.fill(CGPath(rect: r, transform: nil), fill, in: ctx)
                ctx.setFillColor(C.cg(line)); ctx.fill(CGRect(x: 0, y: Double(t), width: W, height: 1))
            }
        }
        // Frets.
        let ft = SkinTokens.fret(cfg.fretColorway)
        for fr in g.fretRects where fr.count == 4 {
            let r = CGRect(x: fr[0], y: fr[1], width: fr[2], height: fr[3])
            C.fill(CGPath(rect: r, transform: nil), ft.fretBg, in: ctx)
            ctx.setFillColor(C.cg(SkinTokens.rgba(255, 255, 255, 0.28))); ctx.fill(CGRect(x: r.minX, y: r.minY, width: r.width, height: 1))
            ctx.setFillColor(C.cg(SkinTokens.rgba(0, 0, 0, 0.42))); ctx.fill(CGRect(x: r.minX, y: r.maxY - 1, width: r.width, height: 1))
        }
        // Bezel and chin.
        if !Self.oneBoardStyles.contains(cfg.keyStyle) {
            C.fill(CGPath(rect: CGRect(x: 0, y: Double(g.bezelY), width: W, height: Double(g.bezel)), transform: nil), caseTokens.bezel, in: ctx)
        }
        let chinTop = g.bezelY + g.bezel
        if g.kbh > chinTop {
            let r = CGRect(x: 0, y: Double(chinTop), width: W, height: Double(g.kbh - chinTop))
            // A chin skin (`chin_bg`) beats every per-style chin, as the inline style does on Android.
            if drawChinSkinBackground(ctx, rect: r) { return }
            switch cfg.keyStyle {
            case "candy" where cfg.colorway != "black", "jelly" where cfg.colorway != "black":
                C.drawCase(Array(CaseRecipe.ops(keyStyle: cfg.keyStyle, colorway: cfg.colorway, rails: false, railShape: "flat").prefix(3)), rect: r, in: ctx)
            case "candy", "jelly":
                ctx.setFillColor(UIColor.black.cgColor); ctx.fill(r)
            default:
                ctx.setFillColor(C.cg(caseTokens.chinBg)); ctx.fill(r)
                ctx.setFillColor(C.cg(SkinTokens.rgba(0, 0, 0, lightDeck ? 0.12 : 0.6))); ctx.fill(CGRect(x: 0, y: r.minY, width: W, height: 1))
            }
        }
    }

    func renderLandDeck(_ ctx: CGContext) {
        guard let g = land else { return }
        let full = CGRect(x: 0, y: 0, width: Double(g.kbw), height: Double(g.kbh))
        C.drawCase(CaseRecipe.ops(keyStyle: cfg.keyStyle, colorway: cfg.colorway, rails: false, railShape: "flat"), rect: full, in: ctx)
        for r in g.lipRects { C.fill(CGPath(rect: cgRect(r), transform: nil), caseTokens.lip, in: ctx) }
        for r in g.bezelRects { C.fill(CGPath(rect: cgRect(r), transform: nil), caseTokens.bezel, in: ctx) }
        let ft = SkinTokens.fret(cfg.fretColorway)
        if PortraitLayout.fretsOn(cfg.keyStyle) {
            for r in g.fretRects { C.fill(CGPath(rect: cgRect(r), transform: nil), ft.fretBg, in: ctx) }
        }
        ctx.setFillColor(C.cg(SkinTokens.rgba(0, 0, 0, 0.5)))
        for r in g.dividerRects { ctx.fill(cgRect(r)) }
        if let p = g.centerPanelRect {
            ctx.setFillColor(C.cg(caseTokens.toolBg))
            ctx.addPath(C.roundRect(cgRect(p), 18, 18)); ctx.fillPath()
        }
    }

    // MARK: keys

    func pressedKeyIndices() -> Set<Int> {
        var s = Set<Int>()
        for p in pointers.values where !p.cancelled && !p.gliding {
            switch p.target {
            case .key(let i): s.insert(i)
            case .numpad(let i): s.insert(10_000 + i)
            default: break
            }
        }
        return s
    }

    /// KeyLightFxMath "breathing": the deck/keys brightness multiplier.
    func keyLightBrightness() -> Double {
        guard !reduceMotion else { return 1 }
        switch cfg.keyLightEffect {
        case "breathing": return KeyLightFxMath.deckBrightness(nowMs)
        default: return 1
        }
    }

    var legendColor: UInt32 {
        var c = cfg.primaryColor
        if !reduceMotion {
            switch cfg.keyLightEffect {
            case "gradient", "swirl": c = BoardColor.mix(c, BoardColor.rotateHue(accent, degrees: KeyLightFxMath.swirlHueDeg(nowMs)), 0.55)
            default: break
            }
            if cfg.primaryEffect == "shimmer" || cfg.primaryEffect == "shift" {
                c = BoardColor.rotateHue(c == 0xFFF2F2F2 ? accent : c, degrees: (nowMs / 20).truncatingRemainder(dividingBy: 360))
            }
        }
        if cfg.primaryEffect == "gradient" { c = BoardColor.mix(c, accent, 0.45) }
        return c
    }

    func drawKey(_ ctx: CGContext, _ k: BKey, pressed: Bool, lightK: Double) {
        var r = k.rect
        let style = KeycapRecipe.effectiveStyle(cfg.keyStyle, k.capKind)
        // Spacebar pull: the cap follows the finger a little (SpaceBarFxMath.capOffset).
        if k.role == .space, let d = spaceDrag {
            let off = SpaceBarFxMath.capOffset(d.dx, d.dy, capW: Double(r.width), capH: Double(r.height))
            r = r.offsetBy(dx: off.0, dy: off.1)
        }
        if style == "holo" {
            let rr = C.roundRect(r.insetBy(dx: 6, dy: 6), 14, 14)
            ctx.addPath(rr)
            ctx.setStrokeColor(C.cg(BoardColor.withAlpha(accent, pressed ? 150 : 55))); ctx.setLineWidth(2); ctx.strokePath()
            if pressed { ctx.addPath(rr); ctx.setFillColor(C.cg(BoardColor.withAlpha(accent, 40))); ctx.fillPath() }
        } else if let img = caps.image(style: style, kind: k.capKind, col: k.col, right: k.right, pressed: pressed,
                                       w: Double(r.width), h: Double(r.height), colorway: cfg.colorway, capSize: cfg.capSize,
                                       keyStyle: cfg.keyStyle, boardScale: scale, screenScale: window?.screen.scale ?? traitCollection.displayScale) {
            let p = CGFloat(KeycapImageCache.pad)
            img.draw(in: r.insetBy(dx: -p, dy: -p))
        }
        if lightK != 1 {
            ctx.setFillColor(lightK > 1 ? UIColor(white: 1, alpha: CGFloat(min(lightK - 1, 0.3))).cgColor : UIColor(white: 0, alpha: CGFloat(1 - lightK)).cgColor)
            ctx.addPath(C.roundRect(r, 10, 10)); ctx.fillPath()
        }
        ctx.saveGState()
        if pressed { ctx.translateBy(x: 0, y: CGFloat(KeycapRecipe.pressDrop(style))) }
        drawLegend(ctx, k, rect: r, style: style, pressed: pressed)
        ctx.restoreGState()
        if k.role == .space { drawSpaceExtras(ctx, r, pressed: pressed) }
    }

    func iconName(_ k: BKey) -> String? {
        switch k.role {
        case .bksp: return "delete.left"
        case .shift: return state.shift == .locked ? "capslock.fill" : (state.shift == .once ? "shift.fill" : "shift")
        case .globe: return "globe"
        case .tools: return "command"
        case .cursorLeft: return "arrow.left"
        case .wordLeft: return "arrow.left.to.line"
        case .enter:
            switch state.returnKey {
            case .go, .route: return "arrow.right"
            case .search, .google, .yahoo: return "magnifyingglass"
            case .send: return "paperplane.fill"
            case .next, .continue: return "arrow.right.to.line"
            case .done, .join: return "checkmark"
            default: return "return"
            }
        default: return nil
        }
    }

    func drawLegend(_ ctx: CGContext, _ k: BKey, rect r: CGRect, style: String, pressed: Bool) {
        let braille = cfg.legendStyle == "braille"
        let stealth = cfg.legendStyle == "stealth"
        let spec = KeycapRecipe.legendSpec(style: style, kind: k.capKind, colorway: cfg.colorway, stealth: stealth, braille: braille,
                                           primary: legendColor, alt: cfg.altColor ?? accent)
        var alpha = cfg.glyphBright
        if pressed {
            let d = KeycapRecipe.elementDim(style, k.capKind)
            alpha = d > 1 ? min(1, alpha * d) : alpha * d
        }
        let ctrlLit = mods.ctrlOn || state.ctrlHeld
        if ctrlLit && k.role == .letter && k.capKind == .letter {
            alpha *= cfg.ctrlCombos[k.output.lowercased()] != nil ? 1.22 : 0.45
        }
        var color = spec.color
        if style == "holo" { color = BoardColor.mix(color, accent, 0.35) }
        // Icons for function keys.
        if let name = iconName(k) {
            let tint = (k.role == .shift && state.shift == .locked) ? accent : color
            drawSymbol(ctx, name, in: r, size: min(r.width, r.height) * 0.36, color: tint, alpha: alpha)
            return
        }
        if cfg.legendStyle == "blank" && (k.role == .letter) { return }
        if style == "katli" {
            let altRow = k.row % 2 == 1
            drawText(ctx, k.label, size: r.width * 0.208, bold: altRow, mono: true, color: SkinTokens.hex(altRow ? "#e53655" : "#666b67"),
                     alpha: 1, center: CGPoint(x: r.midX, y: r.midY))
            return
        }
        var text = k.label
        if braille && k.role == .letter && k.capKind == .letter { text = KeycapRecipe.braille(text) }
        if k.role == .action, k.label.count > 3 { text = String(k.label.prefix(4)) }
        let size = CGFloat(spec.size > 0 ? spec.size : 63) * (k.label.count > 2 ? 0.6 : 1)
        let glow = cfg.primaryEffect == "glow" || style == "holo"
        let font = UIFont.systemFont(ofSize: size, weight: spec.bold ? .bold : .medium)
        let tw = (text as NSString).size(withAttributes: [.font: font]).width
        var cx = r.midX, cy = r.midY
        switch spec.placement {
        case 1: cy = r.maxY - 16 - size * 0.45
        case 2:
            let off: CGFloat = style == "sharp" ? 0 : (style == "angled" ? -0.12 : -0.09)
            cx += (k.right ? -off : off) * tw
        default: break
        }
        drawText(ctx, text, size: size, bold: spec.bold, color: color, alpha: alpha, center: CGPoint(x: cx, y: cy),
                 shadow: spec.shadow ? (glow ? accent : SkinTokens.rgba(0, 0, 0, 0.92)) : nil, shadowBlur: glow ? 14 : 3)
        // Alt glyph in the top corner (13 du in; left corner on right-hand keys).
        if cfg.showAltGlyphs, let alt = k.alt, !alt.isEmpty, k.role == .letter || k.role == .sym || k.role == .adaptive {
            let asz = CGFloat(spec.altSize)
            let aw = (alt as NSString).size(withAttributes: [.font: UIFont.systemFont(ofSize: asz, weight: .semibold)]).width
            let ax = k.right ? r.minX + 13 + aw / 2 : r.maxX - 13 - aw / 2
            let altColor = cfg.altEffect == "glow" ? accent : spec.altColor
            drawText(ctx, alt, size: asz, bold: true, color: altColor, alpha: 0.82 * alpha, center: CGPoint(x: ax, y: r.minY + 13 + asz / 2))
        }
    }

    func drawSpaceExtras(_ ctx: CGContext, _ r: CGRect, pressed: Bool) {
        if let d = spaceDrag, let g = SpaceBarFxMath.wellGlyph(d.dx, d.dy) {
            drawText(ctx, g, size: 54, bold: true, color: accent, alpha: 0.9, center: CGPoint(x: r.midX, y: r.midY))
        } else if state.secondLanguage != "off" || state.vernacularPaused {
            let t = state.vernacularPaused ? "⏸" : state.secondLanguage.uppercased()
            drawText(ctx, t, size: 30, bold: true, color: legendColor, alpha: 0.5, center: CGPoint(x: r.maxX - 50, y: r.midY))
        }
        guard !reduceMotion else { return }
        switch cfg.spaceAnim {
        case "glow", "fire", "scene":
            if pressed {
                ctx.saveGState()
                ctx.setShadow(offset: .zero, blur: 24 * scale, color: C.cg(accent))
                ctx.addPath(C.roundRect(r.insetBy(dx: 4, dy: 4), 18, 18)); ctx.setStrokeColor(C.cg(BoardColor.withAlpha(accent, 200))); ctx.setLineWidth(3); ctx.strokePath()
                ctx.restoreGState()
            }
        case "pulse":
            let c = SpaceBarFxMath.pulseColor(nowMs, accent, BoardColor.rotateHue(accent, degrees: 120), BoardColor.rotateHue(accent, degrees: 240))
            ctx.addPath(C.roundRect(r.insetBy(dx: 8, dy: r.height / 2 - 3), 3, 3)); ctx.setFillColor(C.cg(BoardColor.withAlpha(c, 140))); ctx.fillPath()
        case "burst":
            if let t0 = spaceBurstAt {
                let ms = (CACurrentMediaTime() - t0) * 1000
                for (i, o) in SpaceBarFxMath.burstOffsets().enumerated() {
                    let m = ms - SpaceBarFxMath.burstDelayMs(i)
                    guard m >= 0, m <= 500 else { continue }
                    let s = CGFloat(SpaceBarFxMath.burstScale(m)) * 14
                    let p = CGPoint(x: r.midX + CGFloat(o.0 * m / 500), y: r.midY + CGFloat(o.1 * m / 500))
                    ctx.setFillColor(C.cg(BoardColor.withAlpha(accent, Int(255 * SpaceBarFxMath.burstOpacity(m)))))
                    ctx.fillEllipse(in: CGRect(x: p.x - s / 2, y: p.y - s / 2, width: s, height: s))
                }
            }
        default: break
        }
    }

    func drawSplashes(_ ctx: CGContext) {
        guard cfg.keyLightEffect == "splash", !reduceMotion else { return }
        let now = CACurrentMediaTime()
        splashes.removeAll { now - $0.1 > 0.6 }
        for (p, t) in splashes {
            let ms = (now - t) * 1000
            let rad = CGFloat(KeyLightFxMath.splashRadiusPx(ms)) / max(scale, 0.01) * 4
            ctx.setStrokeColor(C.cg(BoardColor.withAlpha(accent, Int(255 * KeyLightFxMath.splashOpacity(ms)))))
            ctx.setLineWidth(4)
            ctx.strokeEllipse(in: CGRect(x: p.x - rad, y: p.y - rad, width: rad * 2, height: rad * 2))
        }
    }

    // MARK: text + symbols

    func drawText(_ ctx: CGContext, _ s: String, size: CGFloat, bold: Bool, mono: Bool = false, color: UInt32, alpha: Double,
                  center: CGPoint, shadow: UInt32? = nil, shadowBlur: CGFloat = 3, maxWidth: CGFloat? = nil) {
        guard !s.isEmpty, size > 0 else { return }
        var font = mono ? UIFont.monospacedSystemFont(ofSize: size, weight: bold ? .bold : .medium) : UIFont.systemFont(ofSize: size, weight: bold ? .bold : .medium)
        var str = s
        if let mw = maxWidth {
            var w = (str as NSString).size(withAttributes: [.font: font]).width
            if w > mw { font = font.withSize(max(size * mw / w, size * 0.6)); w = (str as NSString).size(withAttributes: [.font: font]).width }
            while w > mw && str.count > 2 { str = String(str.dropLast(2)) + "…"; w = (str as NSString).size(withAttributes: [.font: font]).width }
        }
        let c = C.color(color).withAlphaComponent(C.color(color).cgColor.alpha * CGFloat(max(0, min(1, alpha))))
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: c]
        let sz = (str as NSString).size(withAttributes: attrs)
        ctx.saveGState()
        if let sh = shadow { ctx.setShadow(offset: CGSize(width: 0, height: 2 * scale), blur: shadowBlur * scale, color: C.cg(sh)) }
        (str as NSString).draw(at: CGPoint(x: center.x - sz.width / 2, y: center.y - sz.height / 2), withAttributes: attrs)
        ctx.restoreGState()
    }

    func drawSymbol(_ ctx: CGContext, _ name: String, in r: CGRect, size: CGFloat, color: UInt32, alpha: Double, glow: Bool = false) {
        let cfgSym = UIImage.SymbolConfiguration(pointSize: max(size * scale, 1), weight: .semibold)
        guard let img = UIImage(systemName: name, withConfiguration: cfgSym)?.withTintColor(C.color(color), renderingMode: .alwaysOriginal) else {
            return drawText(ctx, "•", size: size, bold: true, color: color, alpha: alpha, center: CGPoint(x: r.midX, y: r.midY))
        }
        let w = img.size.width / scale, h = img.size.height / scale
        ctx.saveGState()
        if glow { ctx.setShadow(offset: .zero, blur: 10 * scale, color: C.cg(BoardColor.withAlpha(accent, 200))) }
        img.draw(in: CGRect(x: r.midX - w / 2, y: r.midY - h / 2, width: w, height: h), blendMode: .normal, alpha: CGFloat(max(0, min(1, alpha))))
        ctx.restoreGState()
    }

    // MARK: function row

    func drawFunctionRow(_ ctx: CGContext) {
        let g = geo
        let rowY = Double(g.funcY)
        let ink = iconColor
        if let rg = rowGeo {
            for x in rg.seps {
                ctx.setFillColor(C.cg(separatorColor))
                ctx.fill(CGRect(x: x - 1, y: rowY + Double(g.funcH) / 2 - 21, width: 2, height: 42))
            }
        }
        for (i, t) in tiles.enumerated() {
            let r = cgRect(t.rect)
            var color = ink
            var chip: UInt32?
            switch t.token {
            case "shift":
                if state.shift == .locked { chip = accent; color = BoardColor.onAccent(accent) }
                else if state.shift == .once { color = accent }
            case "ctrl":
                if mods.ctrlHeld || state.ctrlHeld { chip = accent; color = BoardColor.onAccent(accent) } else if mods.ctrlArmed { color = accent }
            case "alt":
                if mods.altHeld || state.altHeld { chip = accent; color = BoardColor.onAccent(accent) } else if mods.altArmed { color = accent }
            case "sym":
                if onSymbols { color = accent }
            default: break
            }
            if pressedTile == i { chip = chip ?? caseTokens.toolChip }
            if let c = chip { ctx.addPath(C.roundRect(r.insetBy(dx: 10, dy: 22), 18, 18)); ctx.setFillColor(C.cg(c)); ctx.fillPath() }
            let label = t.token == "sym" && onSymbols ? "ABC" : nil
            if label == nil, let sym = FunctionRowModel.sfSymbol[t.token] {
                let name = t.token == "shift" && state.shift == .locked ? "capslock.fill" : sym
                drawSymbol(ctx, name, in: r, size: CGFloat(FunctionRowModel.iconSize) * 0.62, color: color, alpha: 1, glow: cfg.iconGlow && chip == nil && !lightDeck)
            } else {
                let text = label ?? FunctionRowModel.glyph[t.token] ?? t.token.prefix(4).uppercased()
                drawText(ctx, text, size: text.count > 2 ? 36 : 46, bold: true, color: color, alpha: 1, center: CGPoint(x: r.midX, y: r.midY),
                         shadow: cfg.iconGlow && chip == nil && !lightDeck ? BoardColor.withAlpha(accent, 160) : nil, shadowBlur: 8)
            }
        }
        if let rr = reorder, rr.from < tiles.count {
            let r = cgRect(tiles[rr.from].rect)
            let moved = CGRect(x: CGFloat(rr.x) - r.width / 2, y: r.minY, width: r.width, height: r.height)
            ctx.addPath(C.roundRect(moved.insetBy(dx: 6, dy: 14), 18, 18)); ctx.setStrokeColor(C.cg(accent)); ctx.setLineWidth(3); ctx.strokePath()
        }
    }

    var padRectDU: CGRect? {
        if searching { return nil }
        if let g = land { return g.trackpad.map { cgRect(padEngaged ? $0.engaged : $0.rest) } }
        guard let pr = rowGeo?.padRect, cfg.portCursor != "off" else { return nil }
        return cgRect(pr.offsetBy(0, Double(geo.funcY)))
    }

    /// NativeTrackpad.onDraw: the optical pad, the orb, or the joystick.
    func drawPad(_ ctx: CGContext) {
        guard let r = padRectDU else { return }
        let orb = cfg.portCursor == "orb" || (land?.trackpad?.isBall ?? false)
        let joystick = cfg.trackpadMode == "joystick"
        let lightPad = cfg.trackpadColorway == "light"
        let base: UInt32 = cfg.padTint ?? (lightPad ? SkinTokens.hex("#e9e7e0") : SkinTokens.hex("#0d0d10"))
        if orb || joystick {
            let d = min(r.width, r.height)
            let c = CGRect(x: r.midX - d / 2, y: r.midY - d / 2, width: d, height: d)
            let chrome: [GradientStop] = cfg.trackballChrome == "gold"
                ? [GradientStop(0, SkinTokens.hex("#fbe89a")), GradientStop(1, SkinTokens.hex("#8a6b22"))]
                : [GradientStop(0, SkinTokens.hex("#e2e2e2")), GradientStop(1, SkinTokens.hex("#5a5a5a"))]
            C.fill(CGPath(ellipseIn: c, transform: nil), .linear(angle: 180, stops: chrome), in: ctx)
            let inner = c.insetBy(dx: d * 0.09, dy: d * 0.09)
            let ball = cfg.trackballColor ?? (joystick ? SkinTokens.hex("#222226") : accent)
            C.fill(CGPath(ellipseIn: inner, transform: nil), .radial(cx: 0.35, cy: 0.3, rx: 0.9, ry: 0.9,
                   stops: [GradientStop(0, BoardColor.mix(ball, 0xFFFFFFFF, 0.55)), GradientStop(0.5, ball), GradientStop(1, BoardColor.shade(ball, 0.45))]), in: ctx)
            if joystick {
                let k = inner.insetBy(dx: inner.width * 0.3, dy: inner.height * 0.3)
                ctx.setFillColor(C.cg(SkinTokens.hex("#3a3a40"))); ctx.fillEllipse(in: k)
            }
            if padEngaged { ctx.setStrokeColor(C.cg(BoardColor.withAlpha(accent, 200))); ctx.setLineWidth(3); ctx.strokeEllipse(in: c.insetBy(dx: -4, dy: -4)) }
            return
        }
        let corner = CGFloat(TrackpadMath.padCornerRadius(cfg.padCornerPct, shortSide: Double(min(r.width, r.height)), autoBase: 22, autoCapFrac: 0.22))
        let shapeCorner = cfg.padShape == "circle" ? min(r.width, r.height) / 2 : corner
        let path = C.roundRect(r, shapeCorner, shapeCorner)
        C.fill(path, .linear(angle: 180, stops: [GradientStop(0, BoardColor.mix(base, lightPad ? 0xFFFFFFFF : 0xFF2A2A30, 0.35)), GradientStop(1, base)]), in: ctx)
        ctx.addPath(path)
        ctx.setStrokeColor(C.cg(padEngaged ? BoardColor.withAlpha(cfg.cursorRing ?? accent, 220) : (lightPad ? SkinTokens.rgba(0, 0, 0, 0.14) : SkinTokens.rgba(255, 255, 255, 0.08))))
        ctx.setLineWidth(padEngaged ? 3 : 2); ctx.strokePath()
        if !cfg.holoTpadDiscreet {
            drawText(ctx, "TRACKPAD", size: 18, bold: true, color: lightPad ? SkinTokens.hex("#60625e") : SkinTokens.rgba(255, 255, 255, 0.22), alpha: 1,
                     center: CGPoint(x: r.midX, y: r.maxY - 26))
        }
    }

    // MARK: strip

    func chipColors(_ s: StripChipStyle) -> (fill: UInt32?, ink: UInt32, ring: UInt32?) {
        let ink = lightDeck ? SkinTokens.hex("#26262c") : SkinTokens.hex("#eceaf6")
        switch s {
        case .primary: return (accent, BoardColor.onAccent(accent), nil)
        case .soft: return (lightDeck ? SkinTokens.rgba(0, 0, 0, 0.06) : SkinTokens.rgba(255, 255, 255, 0.08), ink, nil)
        case .noted: return (nil, ink, BoardColor.withAlpha(accent, 200))
        case .neutral: return (nil, ink, nil)
        }
    }

    func drawStrip(_ ctx: CGContext) {
        let b = stripBand
        guard b.h > 0 else { return }
        let fontPx = 50 * CGFloat(cfg.suggSize)
        var isWordRow = false
        for (i, it) in stripItems.enumerated() {
            let r = it.rect
            let pressed = pressedStrip == i
            switch it.kind {
            case .flash:
                drawText(ctx, it.text, size: 40, bold: true, color: lightDeck ? SkinTokens.hex("#26262c") : SkinTokens.hex("#eceaf6"), alpha: 1,
                         center: CGPoint(x: r.midX, y: r.midY), maxWidth: r.width - 40)
            case .number(let d):
                if pressed { ctx.setFillColor(C.cg(caseTokens.toolChip)); ctx.fill(r.insetBy(dx: 4, dy: 10)) }
                drawText(ctx, d, size: 52, bold: true, color: lightDeck ? SkinTokens.hex("#26262c") : SkinTokens.hex("#eceaf6"), alpha: 1, center: CGPoint(x: r.midX, y: r.midY))
            case .suggestion:
                if !landscape {
                    isWordRow = true
                    let ink: UInt32
                    switch it.emphasis {
                    case 2: ink = accent
                    case 1: ink = lightDeck ? SkinTokens.hex("#26262c") : SkinTokens.hex("#eceaf6")
                    default: ink = lightDeck ? SkinTokens.hex("#5a5a5c") : SkinTokens.hex("#cfcdda")
                    }
                    if pressed { ctx.setFillColor(C.cg(caseTokens.toolChip)); ctx.addPath(C.roundRect(r.insetBy(dx: 6, dy: 12), 20, 20)); ctx.fillPath() }
                    drawText(ctx, it.text, size: fontPx, bold: true, color: ink, alpha: 1, center: CGPoint(x: r.midX, y: r.midY),
                             shadow: lightDeck ? nil : SkinTokens.rgba(0, 0, 0, it.emphasis == 2 ? 0.85 : 0.7), shadowBlur: it.emphasis == 2 ? 10 : 6, maxWidth: r.width - 44)
                    continue
                }
                fallthrough
            default:
                var (fill, ink, ring) = chipColors(it.style)
                if pressed, let f = fill { fill = StripChipMath.pressedFill(f, ink) } else if pressed { fill = caseTokens.toolChip }
                let rad = CGFloat(StripChipMath.radius(Double(r.height)))
                let path = C.roundRect(r, rad, rad)
                if let f = fill { ctx.addPath(path); ctx.setFillColor(C.cg(f)); ctx.fillPath() }
                if let rg = ring { ctx.addPath(path); ctx.setStrokeColor(C.cg(rg)); ctx.setLineWidth(3); ctx.strokePath() }
                drawText(ctx, it.text, size: landscape ? CGFloat(StripChipMath.landFont) : fontPx * 0.9, bold: true, color: ink, alpha: 1,
                         center: CGPoint(x: r.midX, y: r.midY), maxWidth: r.width - CGFloat(StripChipMath.padXDu) * 2)
            }
        }
        if isWordRow {
            ctx.setFillColor(C.cg(lightDeck ? SkinTokens.rgba(0, 0, 0, 0.08) : SkinTokens.rgba(255, 255, 255, 0.07)))
            for it in stripItems.dropFirst() { ctx.fill(CGRect(x: it.rect.minX - 0.5, y: it.rect.minY + 10, width: 1, height: it.rect.height - 20)) }
            if !state.wordPrefix.isEmpty, stripItems.count > 1 {
                ctx.setFillColor(C.cg(lightDeck ? SkinTokens.rgba(0, 0, 0, 0.2) : SkinTokens.rgba(255, 255, 255, 0.25)))
                ctx.fill(CGRect(x: stripItems[1].rect.minX - 1.5, y: stripItems[1].rect.minY + 18, width: 3, height: stripItems[1].rect.height - 36))
            }
        }
    }

    // MARK: caps LED / battery lamp

    var batteryLevel: Double {
        if state.batteryLevel >= 0 { return state.batteryLevel }
        let l = UIDevice.current.batteryLevel
        return l < 0 ? -1 : Double(l)
    }

    func drawCapsTab(_ ctx: CGContext) {
        guard cfg.capsBar, let t = geo.capsTab, t.count == 4 else { return }
        let r = CGRect(x: t[0], y: t[1], width: t[2], height: t[3])
        let locked = state.shift == .locked
        let color = cfg.capsTabColor(batteryLevel: batteryLevel, capsLocked: locked)
        let lit = locked || (cfg.capsMode == "battery" && batteryLevel >= 0)
        let path = C.roundRect(r, r.height / 2, r.height / 2)
        ctx.saveGState()
        if lit {
            let glow = cfg.capsMode == "battery" && !locked ? BoardColor.withAlpha(color, 0x66) : BoardColor.withAlpha(color, 217)
            var k = 1.0
            if locked && !reduceMotion && cfg.keyLightEffect == "breathing" { k = KeyLightFxMath.capsPulseBrightness(nowMs) }
            ctx.setShadow(offset: .zero, blur: CGFloat(14 * k) * scale, color: C.cg(glow))
            ctx.addPath(path); ctx.setFillColor(C.cg(color)); ctx.fillPath()
        } else {
            ctx.addPath(path); ctx.setFillColor(C.cg(BoardColor.withAlpha(color, 46))); ctx.fillPath()
        }
        ctx.restoreGState()
        if cfg.capsMode == "battery" && UIDevice.current.batteryState == .charging || state.charging {
            drawSymbol(ctx, "bolt.fill", in: r.offsetBy(dx: r.width / 2 + 18, dy: 0), size: r.height * 1.6, color: color, alpha: 0.9)
        }
    }

    // MARK: chin

    func chinText() -> String? {
        switch cfg.chinMode {
        case "clock":
            let c = Calendar.current.dateComponents([.hour, .minute, .second], from: Date())
            return ChinDotMatrixMath.clockString(c.hour ?? 0, c.minute ?? 0, c.second ?? 0)
        case "word":
            return state.field.isPrivate ? "" : (state.wordPrefix + state.wordTail).uppercased()
        case "text", "marquee": return cfg.chinText.isEmpty ? "CLACKPAD" : cfg.chinText.uppercased()
        default: return nil
        }
    }

    func drawChin(_ ctx: CGContext) {
        let g = geo
        let top = g.bezelY + g.bezel
        guard g.kbh > top else { return }
        let r = CGRect(x: 0, y: Double(top), width: Double(g.kbw), height: Double(g.kbh - top))
        let ink = chinSkinTextColor ?? caseTokens.chinTxt
        if cfg.chinMode == "off" {
            defer { drawChinStickers(ctx, chin: r) }
            let tip = chinTicker.animating ? chinTicker.currentTip(Int64(nowMs)) : nil
            let text = tip ?? (cfg.chinText.isEmpty ? "clackpad" : cfg.chinText)
            drawText(ctx, text, size: tip == nil ? 30 : 26, bold: tip == nil, color: ink, alpha: tip == nil ? 0.55 : 0.8,
                     center: CGPoint(x: r.midX, y: r.midY), maxWidth: r.width - 120)
            return
        }
        // Dot-matrix modes (ChinDotMatrixMath).
        let (cols, rows) = ChinDotMatrixMath.gridDims(Double(r.width), Double(r.height))
        guard cols > 0, rows > 0 else { return }
        let off = ChinDotMatrixMath.gridOffset(Double(r.width), Double(r.height), cols, rows)
        var lit = Array(repeating: Array(repeating: 0.0, count: cols), count: rows)
        switch cfg.chinMode {
        case "meter", "eq":
            if meterCols.count != cols { meterCols = Array(repeating: 0, count: cols) }
            for c in 0..<cols {
                let level = cfg.chinMode == "eq" ? (reduceMotion ? 0.3 : ChinDotMatrixMath.eqLevel(nowMs, c)) : meterCols[c]
                let n = ChinDotMatrixMath.meterBarRows(level, rows)
                for rr in max(0, rows - n)..<rows { lit[rr][c] = 1 }
            }
        default:
            let grid = ChinDotMatrixMath.textDotsGrid(chinText() ?? "")
            let gw = grid.first?.count ?? 0
            let gh = grid.count
            let y0 = max(0, (rows - gh) / 2)
            var x0 = max(0, (cols - gw) / 2)
            if cfg.chinMode == "marquee" && !reduceMotion { x0 = cols - Int(marqueeX) % max(1, cols + gw) }
            for (ry, line) in grid.enumerated() where y0 + ry < rows {
                for (cx, v) in line.enumerated() {
                    let x = x0 + cx
                    if x >= 0 && x < cols && v != 0 { lit[y0 + ry][x] = cfg.chinMode == "text" && !reduceMotion ? ChinDotMatrixMath.textBreathBrightness(nowMs) : 1 }
                }
            }
        }
        let rad = CGFloat(ChinDotMatrixMath.radius)
        for y in 0..<rows {
            for x in 0..<cols {
                let a = ChinDotMatrixMath.dotAlpha(lit[y][x])
                let cx = r.minX + CGFloat(off.0) + CGFloat(Double(x) * ChinDotMatrixMath.pitch) + CGFloat(ChinDotMatrixMath.pitch / 2)
                let cy = r.minY + CGFloat(off.1) + CGFloat(Double(y) * ChinDotMatrixMath.pitch) + CGFloat(ChinDotMatrixMath.pitch / 2)
                ctx.setFillColor(C.cg(BoardColor.withAlpha(lit[y][x] > 0.03 ? accent : ink, Int(255 * a))))
                ctx.fillEllipse(in: CGRect(x: cx - rad, y: cy - rad, width: rad * 2, height: rad * 2))
            }
        }
    }

    // MARK: one-hand rail

    var oneHandRailRect: CGRect? {
        guard !landscape, geo.ohW > 0 else { return nil }
        let g = geo
        let x = cfg.oneHandSide == "left" ? Double(g.railCur) : Double(g.kbw - g.railCur - g.ohW)
        return CGRect(x: x, y: Double(g.caseTop), width: Double(g.ohW), height: Double(g.bezelY - g.caseTop))
    }

    func drawOneHandRail(_ ctx: CGContext) {
        guard let r = oneHandRailRect else { return }
        let pressed = pointers.values.contains { if case .rail = $0.target { return true }; return false }
        let a: (Double, Double) = pressed ? (0.20, 0.06) : (0.55, 0.18)
        let stops = pressed ? [GradientStop(0, SkinTokens.rgba(142, 123, 255, a.0)), GradientStop(1, SkinTokens.rgba(142, 123, 255, a.1))]
                            : [GradientStop(0, SkinTokens.rgba(0, 0, 0, a.0)), GradientStop(1, SkinTokens.rgba(0, 0, 0, a.1))]
        C.fill(CGPath(rect: r, transform: nil), .linear(angle: 90, stops: stops), in: ctx)
        ctx.setStrokeColor(C.cg(SkinTokens.rgba(255, 255, 255, 0.06))); ctx.setLineWidth(1); ctx.stroke(r.insetBy(dx: 0.5, dy: 0.5))
        ctx.saveGState()
        ctx.translateBy(x: r.midX, y: r.midY)
        ctx.rotate(by: -.pi / 2)
        drawText(ctx, "\(cfg.oneHandMult)×", size: 46, bold: true, color: accent, alpha: 1, center: .zero, shadow: accent, shadowBlur: 10)
        ctx.restoreGState()
    }

    // MARK: popup

    func drawPopup(_ ctx: CGContext) {
        guard let p = popup, p.key < keys.count else { return }
        let k = keys[p.key]
        let style = KeycapRecipe.effectiveStyle(cfg.keyStyle, .letter)
        let (pw, ph) = CapGeometry.popupSize(style, Double(k.rect.width), Double(k.rect.height))
        let caseTop = landscape ? 0.0 : Double(geo.caseTop)
        let top = max(caseTop + 20 - ph, Double(k.rect.minY) - ph + 16)
        let r = CGRect(x: Double(k.rect.midX) - pw / 2, y: max(0, top), width: pw, height: ph)
        ctx.saveGState()
        ctx.setShadow(offset: CGSize(width: 0, height: 8 * scale), blur: 16 * scale, color: UIColor(white: 0, alpha: 0.5).cgColor)
        if let img = caps.image(style: style == "holo" ? "soft" : style, kind: .letter, col: k.col, right: k.right, pressed: false,
                                w: pw, h: ph, colorway: cfg.colorway, capSize: cfg.capSize, keyStyle: cfg.keyStyle,
                                boardScale: scale, screenScale: window?.screen.scale ?? traitCollection.displayScale) {
            let pad = CGFloat(KeycapImageCache.pad)
            img.draw(in: r.insetBy(dx: -pad, dy: -pad))
        }
        ctx.restoreGState()
        let spec = KeycapRecipe.legendSpec(style: style, kind: .letter, colorway: cfg.colorway, stealth: false, braille: false, primary: legendColor, alt: accent)
        if p.armed {
            drawText(ctx, p.alt, size: 80, bold: true, color: accent, alpha: 1, center: CGPoint(x: r.midX, y: r.midY), shadow: SkinTokens.rgba(0, 0, 0, 0.8))
        } else {
            drawText(ctx, k.label, size: 80, bold: true, color: spec.color, alpha: 1, center: CGPoint(x: r.midX, y: r.midY), shadow: SkinTokens.rgba(0, 0, 0, 0.6))
        }
    }

    // MARK: quick pull overlay (NativeQuickPullOverlay)

    func drawQuickPull(_ ctx: CGContext) {
        guard let q = quickPull, q.tile < tiles.count else { return }
        let ct = caseTokens
        let top = Double(geo.suggH)
        let full = CGRect(x: 0, y: top, width: designW, height: designH - top)
        ctx.setFillColor(C.cg(BoardColor.withAlpha(ct.qgMat, 235))); ctx.fill(full)
        let tile = cgRect(tiles[q.tile].rect)
        if q.items.isEmpty {
            drawText(ctx, "Nothing here yet", size: 40, bold: true, color: ct.qgMatInk, alpha: 0.7, center: CGPoint(x: full.midX, y: full.midY))
            return
        }
        let rowH: CGFloat = 96
        let listW: CGFloat = q.wide ? 900 : 520
        let x = min(max(tile.midX - listW / 2, 20), CGFloat(designW) - listW - 20)
        var y = tile.maxY + 20
        for (i, it) in q.items.enumerated() {
            if y + rowH > full.maxY { break }
            let r = CGRect(x: x, y: y, width: listW, height: rowH - 10)
            let sel = i == q.index
            ctx.addPath(C.roundRect(r, 22, 22))
            ctx.setFillColor(C.cg(sel ? ct.qgGlow : BoardColor.withAlpha(ct.qgDeep, 120))); ctx.fillPath()
            let label = q.token == "hand" ? (it == "0" ? "Off" : "\(it)×") : it
            drawText(ctx, label, size: 44, bold: sel, color: sel ? ct.qgInk : ct.qgMatInk, alpha: 1, center: CGPoint(x: r.midX, y: r.midY), maxWidth: listW - 40)
            y += rowH
        }
    }
}
#endif
