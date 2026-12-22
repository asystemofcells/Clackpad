#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Animation clock and VoiceOver. The clock replaces Android's BoardClock (a Choreographer
/// ticker): a CADisplayLink that only runs while an effect needs it and never under Reduce Motion
/// (`UIAccessibility.isReduceMotionEnabled` or the `reduced_motion` pref).
extension ClackpadBoardView {
    /// Frames per second the current effects need (0 = stop the clock).
    var fxFPS: Int {
        if cfg.chinShown && cfg.chinMode == "clock" && !landscape { return reduceMotion ? 1 : 2 }
        guard !reduceMotion, window != nil else { return 0 }
        if !splashes.isEmpty { return 60 }
        if let t = spaceBurstAt, CACurrentMediaTime() - t < 0.7 { return 60 }
        if ["breathing", "gradient", "swirl"].contains(cfg.keyLightEffect) { return 30 }
        if cfg.spaceAnim == "pulse" { return 30 }
        if cfg.primaryEffect == "shimmer" || cfg.primaryEffect == "shift" { return 30 }
        if !landscape && cfg.chinShown && ["marquee", "eq", "meter", "text"].contains(cfg.chinMode) { return 30 }
        if !landscape && cfg.chinShown && cfg.chinMode == "off" && chinTicker.animating { return 4 }
        return 0
    }

    func updateFxClock() {
        let fps = fxFPS
        if fps == 0 {
            displayLink?.invalidate(); displayLink = nil
            return
        }
        if displayLink == nil {
            let link = CADisplayLink(target: WeakLinkTarget(self), selector: #selector(WeakLinkTarget.tick(_:)))
            link.add(to: .main, forMode: .common)
            displayLink = link
            lastFxTick = CACurrentMediaTime()
        }
        displayLink?.preferredFramesPerSecond = fps
    }

    func fxTick() {
        let now = CACurrentMediaTime()
        let dt = (now - lastFxTick) * 1000
        lastFxTick = now
        if cfg.chinMode == "marquee" {
            let gw = ChinDotMatrixMath.textDotsGrid(chinText() ?? "").first?.count ?? 0
            marqueeX = ChinDotMatrixMath.marqueeAdvance(marqueeX, dt, gw)
        }
        if cfg.chinMode == "meter", !meterCols.isEmpty { meterCols = ChinDotMatrixMath.meterDecay(meterCols) }
        if let t = spaceBurstAt, now - t > 0.7 { spaceBurstAt = nil }
        setNeedsDisplay()
        if fxFPS == 0 { updateFxClock() }
    }

    // MARK: VoiceOver

    func boardAccessibilityElements() -> [Any] {
        do {
            if let c = a11yCache { return c }
            var out: [UIAccessibilityElement] = []
            func add(_ label: String, _ du: CGRect, traits: UIAccessibilityTraits, hint: String? = nil, value: String? = nil, action: (() -> Void)? = nil) {
                let e = BoardKeyElement(accessibilityContainer: self)
                e.accessibilityLabel = label
                e.accessibilityHint = hint
                e.accessibilityValue = value
                e.accessibilityTraits = traits
                e.accessibilityFrameInContainerSpace = viewRect(du)
                e.onActivate = action
                out.append(e)
            }
            if searching {
                add("Close search", cgRect(SearchBandMath.closeRect(band: searchStripRect)), traits: .button) { [weak self] in self?.emit(.token("search:close")) }
                for (i, r) in searchLayout.rects.enumerated() where state.queryResults.indices.contains(i) {
                    add(state.queryResults[i], cgRect(r).offsetBy(dx: CGFloat(-searchScroll), dy: 0), traits: .button) { [weak self] in self?.emit(.token("search:pick:\(i)")) }
                }
            }
            if let qr = quickRowRectDU, let lay = quickLayout {
                for (i, token) in quickTokens.enumerated() where lay.shown(i, scroll: quickScroll) {
                    let tr = lay.tileRect(i, scroll: quickScroll)
                    add(LandportQuickRow.label(token), cgRect(LRect(qr.left + tr.left, qr.top + tr.top, qr.left + tr.right, qr.top + tr.bottom)),
                        traits: .button) { [weak self] in self?.fireQuickToken(token) }
                }
            }
            if fretShown, let c = fretCfg {
                for s in fretSegs {
                    add(s.word, cgRect(FretBoard.plateRect(s, fretLayout, c, scale: Double(scale))), traits: .button, hint: "Suggestion") { [weak self] in
                        guard let self else { return }
                        self.emit(.suggestionPicked(word: s.word, replacing: self.state.wordPrefix))
                    }
                }
            }
            for it in stripItems {
                switch it.kind {
                case .flash: add(it.text, it.rect, traits: .staticText)
                case .suggestion(let w): add(w, it.rect, traits: .button, hint: "Suggestion") { [weak self] in self?.stripTap(it) }
                default: add(it.text, it.rect, traits: .button) { [weak self] in self?.stripTap(it) }
                }
            }
            for t in tiles {
                let name = FunctionRowModel.names[t.token] ?? t.token
                var v: String?
                if t.token == "shift" { v = state.shift == .locked ? "Caps lock" : (state.shift == .once ? "On" : "Off") }
                add(name, cgRect(t.rect), traits: [.keyboardKey], value: v) { [weak self] in self?.activateTile(t.token) }
            }
            if let p = padRectDU { add("Trackpad", p, traits: [.allowsDirectInteraction], hint: "Drag to move the cursor") }
            for k in keys + numpadCells {
                var v: String?
                if k.role == .shift { v = state.shift == .locked ? "Caps lock" : (state.shift == .once ? "On" : "Off") }
                let label = k.role == .letter && k.capKind == .letter ? k.output : k.a11y
                add(label, k.rect, traits: .keyboardKey, hint: k.alt.map { "Alternate: \(a11yName($0))" }, value: v) { [weak self] in self?.activateKey(k) }
            }
            if let r = oneHandRailRect { add("One-handed width \(cfg.oneHandMult)", r, traits: .button) { [weak self] in self?.cycleOneHand() } }
            a11yCache = out
            return out
        }
    }

    /// VoiceOver double-tap (standard mode). Typing mode sends real touches instead.
    func activateKey(_ k: BKey) {
        switch k.role {
        case .letter, .sym, .punc, .adaptive, .numpad, .numStrip: commitChar(k.output)
        case .bksp: emit(.backspace)
        case .enter: emit(.enter)
        case .space: emit(.space)
        case .shift: shift.tap(now: nowMsInt); emit(.shiftChanged(shift.state))
        case .globe: emit(.nextKeyboard)
        case .tools: emit(.token("tools"))
        case .modifier: if mods.tap(k.action) { emit(.modifier(k.action, k.action == "ctrl" ? mods.ctrlArmed : mods.altArmed)) }
        case .cursorLeft: emit(.cursorMove(dx: -1, dy: 0))
        case .wordLeft: emit(.fnKey("home"))
        case .action: if k.action == "sym" || k.action == "tools" { emit(.token(k.action)) }
        }
        a11yCache = nil
    }

    func activateTile(_ tok: String) {
        switch tok {
        case "shift": shift.tap(now: nowMsInt); emit(.shiftChanged(shift.state))
        case "ctrl", "alt": if mods.tap(tok) { emit(.modifier(tok, tok == "ctrl" ? mods.ctrlArmed : mods.altArmed)) }
        case "hand": cycleOneHand()
        case "blank": break
        default: emit(.token(tok))
        }
        a11yCache = nil
    }
}

final class BoardKeyElement: UIAccessibilityElement {
    var onActivate: (() -> Void)?
    override func accessibilityActivate() -> Bool {
        guard let f = onActivate else { return false }
        f(); return true
    }
}

/// Breaks the CADisplayLink -> target retain cycle.
final class WeakLinkTarget: NSObject {
    weak var view: ClackpadBoardView?
    init(_ v: ClackpadBoardView) { view = v }
    @objc func tick(_ link: CADisplayLink) {
        guard let v = view else { link.invalidate(); return }
        v.fxTick()
    }
}
#endif
