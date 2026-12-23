import AppKit
import ClackpadCore
import ClackpadMacCore

/// The prediction strip: one slim metal bar, the words divided by hairlines, the best one brightest.
/// Drawn by hand so it is on screen in the same frame it is asked for.
public final class StripView: NSView {
    struct Cell { var text: String; var legend: String; var ink: NSColor; var weight: NSFont.Weight; var rect = CGRect.zero; var struck = false }

    public var onPick: (Int) -> Void = { _ in }
    private(set) var cells: [Cell] = []
    private var content: StripContent = .words([])
    private var hovered: Int?
    private var pressed: Int?
    static let height: CGFloat = 32
    static let maxWord: CGFloat = 190

    public override var isFlipped: Bool { true }
    public override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    public func set(_ c: StripContent) {
        content = c
        hovered = nil; pressed = nil
        layoutCells()
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setAccessibilityLabel(cells.map(\.text).joined(separator: ", "))
        needsDisplay = true
    }

    private func layoutCells() {
        let look = Look(effectiveAppearance)
        switch content {
        case .words(let w):
            cells = w.enumerated().map { i, s in Cell(text: s, legend: "\(i + 1)", ink: i == 0 ? look.ink : look.softInk, weight: .semibold) }
        case .fixed(let from, let to):
            cells = [Cell(text: from, legend: "⌫", ink: look.softInk, weight: .medium), Cell(text: to, legend: "", ink: look.accent, weight: .semibold)]
        }
        var x: CGFloat = 4
        for i in cells.indices {
            let text = min(attributed(cells[i]).size().width, StripView.maxWord)
            let legend = cells[i].legend.isEmpty ? 0 : legendText(cells[i], look).size().width + 5
            let w = ceil(max(text + legend + 24, 48))
            cells[i].rect = CGRect(x: x, y: 0, width: w, height: StripView.height)
            x += w
        }
        setFrameSize(CGSize(width: x + 4, height: StripView.height))
    }

    private func attributed(_ c: Cell) -> NSAttributedString {
        let p = NSMutableParagraphStyle(); p.lineBreakMode = .byTruncatingTail
        return NSAttributedString(string: c.text, attributes: [.font: NSFont.systemFont(ofSize: 13.5, weight: c.weight), .foregroundColor: c.ink, .paragraphStyle: p])
    }
    private func legendText(_ c: Cell, _ look: Look) -> NSAttributedString {
        NSAttributedString(string: c.legend, attributes: [.font: NSFont.monospacedDigitSystemFont(ofSize: 9.5, weight: .semibold), .foregroundColor: look.faintInk])
    }

    public override func viewDidChangeEffectiveAppearance() { layoutCells(); needsDisplay = true }

    public override func draw(_ dirty: NSRect) {
        let look = Look(effectiveAppearance)
        let r = bounds.insetBy(dx: 0.5, dy: 0.5)
        let shape = NSBezierPath(roundedRect: r, xRadius: 9, yRadius: 9)
        NSGradient(colors: look.body)?.draw(in: shape, angle: 90)
        NSGraphicsContext.saveGraphicsState()
        shape.addClip()
        if let i = pressed ?? hovered, cells.indices.contains(i) {
            (pressed != nil ? look.hairline : look.hover).setFill()
            NSBezierPath(roundedRect: cells[i].rect.insetBy(dx: 2, dy: 4), xRadius: 6, yRadius: 6).fill()
        }
        look.hairline.setFill()
        for c in cells.dropFirst() { CGRect(x: c.rect.minX - 0.5, y: 8, width: 1, height: StripView.height - 16).fill() }
        for c in cells {
            let text = attributed(c), size = text.size()
            let legend = c.legend.isEmpty ? nil : legendText(c, look)
            let lw = legend.map { $0.size().width + 5 } ?? 0
            let tw = min(size.width, StripView.maxWord)
            let x = c.rect.midX - (tw + lw) / 2
            text.draw(in: CGRect(x: x, y: (StripView.height - size.height) / 2, width: ceil(tw) + 1, height: size.height))
            if let legend { legend.draw(at: CGPoint(x: x + tw + 5, y: (StripView.height - legend.size().height) / 2 + (c.legend == "⌫" ? 0 : 1))) }
        }
        NSGraphicsContext.restoreGraphicsState()
        // The metal lip: bright above, dark below.
        let ring = NSBezierPath(roundedRect: r, xRadius: 9, yRadius: 9)
        ring.append(NSBezierPath(roundedRect: r.insetBy(dx: 1, dy: 1), xRadius: 8, yRadius: 8))
        ring.windingRule = .evenOdd
        NSGradient(colors: look.lip)?.draw(in: ring, angle: 90)
    }

    // MARK: mouse

    private func index(at e: NSEvent) -> Int? {
        let p = convert(e.locationInWindow, from: nil)
        return cells.firstIndex { $0.rect.contains(p) }
    }
    public override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: bounds, options: [.mouseMoved, .mouseEnteredAndExited, .activeAlways], owner: self))
    }
    public override func mouseMoved(with e: NSEvent) { hovered = index(at: e); needsDisplay = true }
    public override func mouseExited(with e: NSEvent) { hovered = nil; needsDisplay = true }
    public override func mouseDown(with e: NSEvent) { pressed = index(at: e); needsDisplay = true }
    public override func mouseDragged(with e: NSEvent) { if index(at: e) != pressed { pressed = nil; needsDisplay = true } }
    public override func mouseUp(with e: NSEvent) {
        let p = pressed
        pressed = nil
        needsDisplay = true
        if let p, p == index(at: e) { onPick(p) }
    }
}

/// TEMPORARY, CI only.
func TRACE(_ s: String) {
    guard let h = FileHandle(forWritingAtPath: "/tmp/clackpad-trace.txt") else { return }
    h.seekToEndOfFile(); h.write(Data(("\(Date().timeIntervalSince1970) \(s)\n").utf8)); try? h.close()
}

/// A window that never takes the keyboard from the app being typed in.
class QuietPanel: NSPanel {
    init(_ view: NSView) {
        super.init(contentRect: view.bounds, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        contentView = view
        level = .popUpMenu
        isOpaque = false
        backgroundColor = .clear
        hasShadow = true
        hidesOnDeactivate = false
        isReleasedWhenClosed = false
        animationBehavior = .none
        collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .transient, .ignoresCycle]
    }
    /// Set for the tools panel over a Chromium app: the panel then has the keyboard itself, although its app
    /// stays in the background and the one being typed in stays in front.
    var onKey: ((NSEvent) -> Void)?
    var onLoseKeyboard: () -> Void = {}
    override var canBecomeKey: Bool { onKey != nil }
    override func sendEvent(_ e: NSEvent) {
        if let onKey, e.type == .keyDown { onKey(e) } else if onKey != nil, e.type == .keyUp { return } else { super.sendEvent(e) }
    }
    override func performKeyEquivalent(with e: NSEvent) -> Bool {
        guard let onKey, e.type == .keyDown else { return super.performKeyEquivalent(with: e) }
        onKey(e)
        return true
    }
    override func becomeKey() { super.becomeKey(); TRACE("panel becomeKey \(onKey != nil)") }
    override func resignKey() { super.resignKey(); TRACE("panel resignKey"); onLoseKeyboard() }
    override var canBecomeMain: Bool { false }
}

/// Puts a box under the line being typed, or over it where there is no room, and keeps it on the caret's screen.
public enum Placement {
    public static func origin(size: CGSize, caret: CGRect, screens: [CGRect], gap: CGFloat = 6, leftInset: CGFloat = 12) -> CGPoint {
        let screen = screens.first { $0.insetBy(dx: -2, dy: -2).contains(CGPoint(x: caret.midX, y: caret.midY)) } ?? screens.first ?? caret
        var y = caret.minY - gap - size.height
        if y < screen.minY + 4 { y = caret.maxY + gap }
        if y + size.height > screen.maxY - 4 { y = screen.maxY - 4 - size.height }
        let x = min(max(caret.minX - leftInset, screen.minX + 4), screen.maxX - 4 - size.width)
        return CGPoint(x: x.rounded(), y: y.rounded())
    }
}

public final class StripWindow: StripPresenter {
    public let view = StripView()
    private lazy var panel = QuietPanel(view)
    private var watch: Timer?
    /// Called now and then while the strip shows.
    public var onWatch: () -> Void = {}

    public init() {}
    public var isVisible: Bool { panel.isVisible }
    public var frame: CGRect { panel.frame }

    public func showStrip(_ content: StripContent, at caret: CGRect) {
        view.set(content)
        let origin = Placement.origin(size: view.frame.size, caret: caret, screens: NSScreen.screens.map(\.visibleFrame))
        panel.setFrame(CGRect(origin: origin, size: view.frame.size), display: true)
        panel.invalidateShadow()
        if !panel.isVisible { panel.orderFrontRegardless() }
        if watch == nil {
            let t = Timer(timeInterval: 0.35, repeats: true) { [weak self] _ in self?.onWatch() }
            RunLoop.main.add(t, forMode: .common)
            watch = t
        }
    }

    public func hideStrip() {
        watch?.invalidate()
        watch = nil
        panel.orderOut(nil)
    }
}
