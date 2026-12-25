#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The trackpad editing-mode overlay: a dimmed scrim over the whole board with a bottom sheet of
/// Move/Select, granularity, an arrow pad (hold to repeat), Home/End/Pg Up/Pg Dn, Select, Delete,
/// Clipboard rows and a strip of recent clips. Port of NativeEditOverlay.kt. The layout and the
/// event mapping are `EditOverlayMath` (ClackpadCore); this view draws with Core Graphics and
/// reports `BoardEvent`s through `emit`. It never edits text. iOS keyboards cannot select text or
/// reach the host's undo stack, so the Select, Delete and Undo/Redo rows send their events and the
/// controller decides what it can do.
final class BoardEditOverlayView: UIView {
    var emit: ((BoardEvent) -> Void)?
    var onDone: (() -> Void)?
    var clips: [String] = [] { didSet { relayout() } }

    private var selectMode = false
    private var unit = EditOverlayMath.Unit.char
    private var layout: EditOverlayMath.Layout?
    private var laidOutSize = CGSize.zero
    private var scrollY: CGFloat = 0
    private var clipScrollX: CGFloat = 0

    private var pressedArrow: String?
    private var pressedChip: (region: String, value: String)?
    private var pressedButton = -1
    private var pressedClip = -1
    private var doneDown = false
    private var downOutside = false
    private var scrollDragging = false
    private var clipDragging = false
    private var touchStart = CGPoint.zero
    private var scrollStart: CGFloat = 0
    private var clipScrollStart: CGFloat = 0
    private var repeatTimer: Timer?
    private var holdTimer: Timer?
    private var tracked: UITouch?

    private static let scrim = UIColor(red: 6 / 255, green: 5 / 255, blue: 10 / 255, alpha: 0.6)
    private static let panel = UIColor(red: 0x0b / 255, green: 0x0b / 255, blue: 0x0d / 255, alpha: 1)
    private static let title = UIColor(red: 0xe8 / 255, green: 0xe6 / 255, blue: 0xf5 / 255, alpha: 1)
    private static let segBg = UIColor(red: 0x15 / 255, green: 0x13 / 255, blue: 0x18 / 255, alpha: 1)
    private static let chipOffText = UIColor(red: 0x8a / 255, green: 0x84 / 255, blue: 0xa8 / 255, alpha: 1)
    private static let chipOnTop = UIColor(red: 0x6f / 255, green: 0x5f / 255, blue: 0xd6 / 255, alpha: 1)
    private static let chipOnBot = UIColor(red: 0x4a / 255, green: 0x3f / 255, blue: 0xae / 255, alpha: 1)
    private static let btnBg = UIColor(red: 0x1c / 255, green: 0x1a / 255, blue: 0x22 / 255, alpha: 1)
    private static let btnBorder = UIColor(white: 1, alpha: 0.08)
    private static let clipText = UIColor(red: 0xc9 / 255, green: 0xc5 / 255, blue: 0xdb / 255, alpha: 1)
    private static let clipEmpty = UIColor(red: 0x6f / 255, green: 0x6a / 255, blue: 0x86 / 255, alpha: 1)
    private static let dangerText = UIColor(red: 1, green: 0xb0 / 255, blue: 0xb0 / 255, alpha: 1)

    override init(frame: CGRect) {
        super.init(frame: frame)
        isOpaque = false
        backgroundColor = .clear
        isMultipleTouchEnabled = false
        accessibilityViewIsModal = true
    }
    required init?(coder: NSCoder) {
        super.init(coder: coder)
        isOpaque = false
        backgroundColor = .clear
        isMultipleTouchEnabled = false
        accessibilityViewIsModal = true
    }
    deinit { stopTimers() }

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != laidOutSize { relayout() }
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { stopTimers() }
    }

    private func stopTimers() {
        repeatTimer?.invalidate(); repeatTimer = nil
        holdTimer?.invalidate(); holdTimer = nil
    }

    private func measure(_ s: String) -> Double {
        Double((s as NSString).size(withAttributes: [.font: UIFont.systemFont(ofSize: 12, weight: .medium)]).width)
    }

    private func relayout() {
        laidOutSize = bounds.size
        guard bounds.width > 0, bounds.height > 0 else { layout = nil; return }
        let l = EditOverlayMath.layout(width: Double(bounds.width), boardHeight: Double(bounds.height), selectMode: selectMode,
                                       unit: unit, clips: clips) { [unowned self] in self.measure($0) }
        layout = l
        unit = l.unit
        scrollY = min(max(scrollY, 0), CGFloat(l.maxScroll))
        clipScrollX = min(max(clipScrollX, 0), CGFloat(l.clipMaxScroll))
        setNeedsDisplay()
        UIAccessibility.post(notification: .layoutChanged, argument: nil)
    }

    // MARK: geometry helpers

    private func rect(_ r: LRect) -> CGRect { CGRect(x: r.left, y: r.top, width: r.width, height: r.height) }

    /// A view point as content-space (sheet-local, scrolled) coordinates.
    private func content(_ p: CGPoint) -> (x: Double, y: Double, sheetY: Double)? {
        guard let l = layout else { return nil }
        let sy = Double(p.y) - l.sheetTop
        return (Double(p.x), EditOverlayMath.contentY(sy, bodyStartY: l.bodyStartY, scrollY: Double(scrollY)), sy)
    }

    // MARK: drawing

    override func draw(_ rect0: CGRect) {
        guard let l = layout, let ctx = UIGraphicsGetCurrentContext() else { return }
        let w = bounds.width
        ctx.setFillColor(Self.scrim.cgColor); ctx.fill(bounds)
        ctx.setFillColor(Self.panel.cgColor); ctx.fill(CGRect(x: 0, y: l.sheetTop, width: w, height: bounds.height - CGFloat(l.sheetTop)))
        ctx.saveGState()
        ctx.translateBy(x: 0, y: CGFloat(l.sheetTop))
        label("Edit", at: CGPoint(x: CGFloat(l.padH), y: CGFloat(l.done.centerY)), size: 18, color: Self.title, align: .left)
        drawPrimary(rect(l.done), "Done", pressed: doneDown)
        ctx.saveGState()
        ctx.clip(to: CGRect(x: 0, y: CGFloat(l.bodyStartY), width: w, height: CGFloat(l.sheetHeight - l.bodyStartY)))
        ctx.translateBy(x: 0, y: -scrollY)

        drawSegBg(segBounds(l.modeChips.map { $0.rect }))
        for c in l.modeChips {
            let on = (c.id == "select") == selectMode
            drawChip(rect(c.rect), c.id == "move" ? "Move" : "Select", on: on, pressed: pressedChip?.region == "mode" && pressedChip?.value == c.id)
        }
        drawSegBg(segBounds(l.unitChips.map { $0.rect }))
        for c in l.unitChips {
            drawChip(rect(c.rect), c.id.rawValue.capitalized, on: c.id == unit,
                     pressed: pressedChip?.region == "unit" && pressedChip?.value == c.id.rawValue)
        }
        for (dir, glyph) in [("up", "▲"), ("down", "▼"), ("left", "◀"), ("right", "▶")] {
            if let r = l.arrows[dir] { drawArrow(rect(r), glyph, pressed: pressedArrow == dir) }
        }
        var idx = 0
        func section(_ buttons: [EditOverlayMath.Button]) {
            for b in buttons { drawFlat(rect(b.rect), b.label, pressed: pressedButton == idx, danger: b.danger); idx += 1 }
        }
        section(l.jump)
        sublabel("Select", l.selectLabelY, l); section(l.select)
        sublabel("Delete", l.deleteLabelY, l); section(l.delete)
        sublabel("Clipboard", l.clipboardLabelY, l); section(l.clipboard)
        sublabel("Recent clips", l.clipsLabelY, l)
        drawClips(l)
        ctx.restoreGState()
        ctx.restoreGState()
    }

    private func label(_ s: String, at c: CGPoint, size: CGFloat, color: UIColor, align: NSTextAlignment = .center, weight: UIFont.Weight = .medium) {
        let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: size, weight: weight), .foregroundColor: color]
        let sz = (s as NSString).size(withAttributes: attrs)
        let x = align == .left ? c.x : c.x - sz.width / 2
        (s as NSString).draw(at: CGPoint(x: x, y: c.y - sz.height / 2), withAttributes: attrs)
    }

    private func sublabel(_ s: String, _ y: Double, _ l: EditOverlayMath.Layout) {
        label(s, at: CGPoint(x: CGFloat(l.padH), y: CGFloat(y + l.sublabelLineH / 2)), size: 12, color: Self.chipOffText, align: .left, weight: .semibold)
    }

    private func segBounds(_ rs: [LRect]) -> CGRect {
        guard let f = rs.first else { return .zero }
        var u = rect(f)
        for r in rs.dropFirst() { u = u.union(rect(r)) }
        return u.insetBy(dx: -6, dy: -6)
    }

    private func drawSegBg(_ r: CGRect) {
        Self.segBg.setFill()
        UIBezierPath(roundedRect: r, cornerRadius: 14).fill()
    }

    private func gradient(_ r: CGRect, radius: CGFloat) {
        guard let ctx = UIGraphicsGetCurrentContext() else { return }
        ctx.saveGState()
        UIBezierPath(roundedRect: r, cornerRadius: radius).addClip()
        let g = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: [Self.chipOnTop.cgColor, Self.chipOnBot.cgColor] as CFArray, locations: [0, 1])!
        ctx.drawLinearGradient(g, start: CGPoint(x: r.minX, y: r.minY), end: CGPoint(x: r.minX, y: r.maxY), options: [])
        ctx.restoreGState()
    }

    private func drawChip(_ r: CGRect, _ text: String, on: Bool, pressed: Bool) {
        if on { gradient(r, radius: 10) }
        if pressed { UIColor(white: 0, alpha: 0.24).setFill(); UIBezierPath(roundedRect: r, cornerRadius: 10).fill() }
        label(text, at: CGPoint(x: r.midX, y: r.midY), size: 13, color: on ? .white : Self.chipOffText)
    }

    private func drawFlat(_ r: CGRect, _ text: String, pressed: Bool, danger: Bool) {
        let path = UIBezierPath(roundedRect: r, cornerRadius: 12)
        (pressed ? Self.btnBg.blended(0.25) : Self.btnBg).setFill(); path.fill()
        Self.btnBorder.setStroke(); path.lineWidth = 1; path.stroke()
        label(text, at: CGPoint(x: r.midX, y: r.midY), size: 13, color: danger ? Self.dangerText : Self.title)
    }

    private func drawPrimary(_ r: CGRect, _ text: String, pressed: Bool) {
        gradient(r, radius: 12)
        if pressed { UIColor(white: 0, alpha: 0.24).setFill(); UIBezierPath(roundedRect: r, cornerRadius: 12).fill() }
        label(text, at: CGPoint(x: r.midX, y: r.midY), size: 13, color: .white)
    }

    private func drawArrow(_ r: CGRect, _ glyph: String, pressed: Bool) {
        let path = UIBezierPath(roundedRect: r, cornerRadius: 14)
        (pressed ? Self.btnBg.blended(0.25) : Self.btnBg).setFill(); path.fill()
        Self.btnBorder.setStroke(); path.lineWidth = 1; path.stroke()
        label(glyph, at: CGPoint(x: r.midX, y: r.midY), size: r.height * 0.38, color: Self.title)
    }

    private func drawClips(_ l: EditOverlayMath.Layout) {
        let strip = rect(l.clipStrip)
        if clips.isEmpty {
            label("No clips yet.", at: CGPoint(x: strip.minX, y: strip.midY), size: 12, color: Self.clipEmpty, align: .left)
            return
        }
        guard let ctx = UIGraphicsGetCurrentContext() else { return }
        ctx.saveGState()
        ctx.clip(to: strip)
        ctx.translateBy(x: -clipScrollX, y: 0)
        for (i, lr) in l.clipItems.enumerated() where i < clips.count {
            let r = rect(lr)
            let path = UIBezierPath(roundedRect: r, cornerRadius: 12)
            (pressedClip == i ? Self.btnBg.blended(0.25) : Self.btnBg).setFill(); path.fill()
            Self.btnBorder.setStroke(); path.lineWidth = 1; path.stroke()
            let font = UIFont.systemFont(ofSize: 12, weight: .medium)
            let para = NSMutableParagraphStyle(); para.lineBreakMode = .byTruncatingTail
            let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: Self.clipText, .paragraphStyle: para]
            let h = (clips[i] as NSString).size(withAttributes: [.font: font]).height
            let textRect = CGRect(x: r.minX + CGFloat(l.clipPadH), y: r.midY - h / 2, width: max(r.width - CGFloat(l.clipPadH) * 2, 0), height: h)
            (clips[i] as NSString).draw(in: textRect, withAttributes: attrs)
        }
        ctx.restoreGState()
    }

    // MARK: touch

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard tracked == nil, let t = touches.first, let l = layout else { return }
        tracked = t
        let p = t.location(in: self)
        touchStart = p
        scrollStart = scrollY
        clipScrollStart = clipScrollX
        pressedChip = nil; pressedButton = -1; pressedClip = -1; pressedArrow = nil
        doneDown = false; scrollDragging = false; clipDragging = false
        if Double(p.y) < l.sheetTop {
            downOutside = true   // the dimmed scrim: a tap closes
            setNeedsDisplay()
            return
        }
        downOutside = false
        guard let c = content(p) else { return }
        let sheetY = c.sheetY
        doneDown = sheetY < l.bodyStartY && l.done.contains(c.x, c.y)
        var hit = doneDown
        if let i = l.allButtons.firstIndex(where: { $0.rect.contains(c.x, c.y) }) { pressedButton = i; hit = true }
        if let (dir, _) = l.arrows.first(where: { $0.value.contains(c.x, c.y) }) {
            pressedArrow = dir; hit = true
            fireArrow(dir)
            holdTimer = Timer.scheduledTimer(withTimeInterval: Double(EditOverlayMath.repeatHoldMs) / 1000, repeats: false) { [weak self] _ in
                guard let self, self.pressedArrow != nil else { return }
                self.repeatTimer = Timer.scheduledTimer(withTimeInterval: Double(EditOverlayMath.repeatIntervalMs) / 1000, repeats: true) { [weak self] _ in
                    guard let self, let d = self.pressedArrow else { self?.repeatTimer?.invalidate(); return }
                    self.fireArrow(d)
                }
            }
        }
        if let m = l.modeChips.first(where: { $0.rect.contains(c.x, c.y) }) { pressedChip = ("mode", m.id); hit = true }
        if let u = l.unitChips.first(where: { $0.rect.contains(c.x, c.y) }) { pressedChip = ("unit", u.id.rawValue); hit = true }
        if !hit && l.clipStrip.contains(c.x, c.y) {
            let cx = c.x + Double(clipScrollX)
            let cand = l.clipItems.firstIndex { $0.left <= cx && cx <= $0.right } ?? -1
            if cand >= 0 || l.clipMaxScroll > 0 { pressedClip = cand; hit = true }
        }
        if !hit && sheetY >= l.bodyStartY && l.maxScroll > 0 { scrollDragging = true }
        setNeedsDisplay()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let t = tracked, touches.contains(t), let l = layout else { return }
        let p = t.location(in: self)
        if scrollDragging {
            scrollY = min(max(scrollStart - (p.y - touchStart.y), 0), CGFloat(l.maxScroll))
            setNeedsDisplay(); return
        }
        if pressedClip >= 0 || clipDragging || (pressedClip == -1 && l.clipMaxScroll > 0 && clipStripTouched(l)) {
            let dx = p.x - touchStart.x, dy = p.y - touchStart.y
            if !clipDragging && abs(dy) > EditOverlayMath.scrollSlop && abs(dy) > abs(dx) {
                // A mostly vertical drag that began on the strip belongs to the body's scroll.
                pressedClip = -1; clipDragging = false
                if l.maxScroll > 0 { scrollDragging = true; scrollStart = scrollY; touchStart = p }
                return
            }
            if !clipDragging && abs(dx) > EditOverlayMath.scrollSlop { clipDragging = true; pressedClip = -1 }
            if clipDragging {
                clipScrollX = min(max(clipScrollStart - dx, 0), CGFloat(l.clipMaxScroll))
                setNeedsDisplay(); return
            }
        }
        if let dir = pressedArrow, let c = content(p), !(l.arrows[dir]?.contains(c.x, c.y) ?? false) {
            stopTimers(); pressedArrow = nil; setNeedsDisplay()
        }
    }

    private func clipStripTouched(_ l: EditOverlayMath.Layout) -> Bool {
        guard let c = content(touchStart) else { return false }
        return l.clipStrip.contains(c.x, c.y)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let t = tracked, touches.contains(t), let l = layout else { return }
        tracked = nil
        let p = t.location(in: self)
        defer { clearPressed(); setNeedsDisplay() }
        if scrollDragging { scrollDragging = false; return }
        if clipDragging { clipDragging = false; return }
        if downOutside {
            downOutside = false
            if Double(p.y) < l.sheetTop { emit?(.feedback("action")); onDone?() }
            return
        }
        stopTimers()
        guard let c = content(p) else { return }
        if doneDown && l.done.contains(c.x, c.y) { emit?(.feedback("action")); onDone?(); return }
        let buttons = l.allButtons
        if pressedButton >= 0, pressedButton < buttons.count, buttons[pressedButton].rect.contains(c.x, c.y) {
            let b = buttons[pressedButton]
            emit?(.feedback("action"))
            for e in EditOverlayMath.events(b.action, selecting: selectMode) { emit?(e) }
            if case .clipboard("note") = b.action { onDone?() }
            return
        }
        if pressedClip >= 0, pressedClip < clips.count, l.clipStrip.contains(c.x, c.y) {
            emit?(.feedback("suggest"))
            emit?(EditOverlayMath.pasteEvent(clips[pressedClip]))
            onDone?()
            return
        }
        if let pc = pressedChip {
            if pc.region == "mode", let m = l.modeChips.first(where: { $0.id == pc.value && $0.rect.contains(c.x, c.y) }) {
                selectMode = m.id == "select"
                emit?(.feedback("key"))
                relayout()
            } else if pc.region == "unit", let u = l.unitChips.first(where: { $0.id.rawValue == pc.value && $0.rect.contains(c.x, c.y) }) {
                unit = u.id
                emit?(.feedback("key"))
            }
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        tracked = nil
        stopTimers()
        downOutside = false; scrollDragging = false; clipDragging = false
        clearPressed()
        setNeedsDisplay()
    }

    private func clearPressed() {
        pressedArrow = nil; pressedChip = nil; pressedButton = -1; pressedClip = -1; doneDown = false
        stopTimers()
    }

    private func fireArrow(_ dir: String) {
        emit?(.feedback("key"))
        for e in EditOverlayMath.arrowEvents(dir, selecting: selectMode, unit: unit) { emit?(e) }
        setNeedsDisplay()
    }

    // MARK: VoiceOver

    override var accessibilityElements: [Any]? {
        get {
            guard let l = layout else { return [] }
            var out: [UIAccessibilityElement] = []
            func add(_ label: String, _ r: LRect, header: Bool = false, trait: UIAccessibilityTraits = .button, _ action: (() -> Void)? = nil) {
                let e = BoardKeyElement(accessibilityContainer: self)
                e.accessibilityLabel = label
                e.accessibilityTraits = trait
                var cr = rect(r)
                cr.origin.y += CGFloat(l.sheetTop) - (r.top >= l.bodyStartY ? scrollY : 0)
                e.accessibilityFrameInContainerSpace = cr
                e.onActivate = action
                out.append(e)
            }
            add("Done", l.done) { [weak self] in self?.emit?(.feedback("action")); self?.onDone?() }
            for m in l.modeChips {
                add(m.id == "move" ? "Move" : "Select", m.rect, trait: [.button, (m.id == "select") == selectMode ? .selected : []]) { [weak self] in
                    self?.selectMode = m.id == "select"; self?.relayout()
                }
            }
            for u in l.unitChips {
                add(u.id.rawValue.capitalized, u.rect, trait: [.button, u.id == unit ? .selected : []]) { [weak self] in self?.unit = u.id; self?.setNeedsDisplay() }
            }
            for (dir, r) in l.arrows.sorted(by: { $0.key < $1.key }) {
                add("Move \(dir)", r) { [weak self] in self?.fireArrow(dir) }
            }
            for b in l.allButtons {
                add(b.aria, b.rect) { [weak self] in
                    guard let self else { return }
                    for e in EditOverlayMath.events(b.action, selecting: self.selectMode) { self.emit?(e) }
                    if case .clipboard("note") = b.action { self.onDone?() }
                }
            }
            for (i, r) in l.clipItems.enumerated() where i < clips.count {
                let text = clips[i]
                let cr = LRect(r.left - Double(clipScrollX), r.top, r.right - Double(clipScrollX), r.bottom)
                add("Paste clip: \(text)", cr) { [weak self] in self?.emit?(EditOverlayMath.pasteEvent(text)); self?.onDone?() }
            }
            return out
        }
        set {}
    }
}

private extension UIColor {
    /// This colour mixed toward black by `t`.
    func blended(_ t: CGFloat) -> UIColor {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        getRed(&r, green: &g, blue: &b, alpha: &a)
        return UIColor(red: r * (1 - t), green: g * (1 - t), blue: b * (1 - t), alpha: a)
    }
}
extension ClackpadBoardView {
    /// Pad hold: the trackpad edit overlay covers the board until Done.
    func showEditOverlay() {
        guard !isPreview, editOverlay == nil else { return }
        let o = BoardEditOverlayView(frame: bounds)
        o.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        o.clips = Array(quickPullItems("clip").prefix(EditOverlayMath.maxClips))
        o.emit = { [weak self] in self?.emit($0) }
        o.onDone = { [weak self] in self?.hideEditOverlay() }
        addSubview(o)
        editOverlay = o
        emit(.feedback("action"))
    }

    func hideEditOverlay() {
        editOverlay?.removeFromSuperview()
        editOverlay = nil
        setNeedsDisplay()
    }
}

#endif
