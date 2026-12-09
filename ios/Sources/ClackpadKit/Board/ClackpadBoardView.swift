#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The Clackpad keyboard surface: portrait split board with a centre trackpad, landscape
/// console/linear board, numpad. Port of NativeKeyboardView.kt (+ NativeLandscapeKeyboardView.kt,
/// NativeFunctionRow.kt, NativeTrackpad.kt, KeycapPainter.kt, CasePainter.kt). Draws with
/// Core Graphics in Android's design units (portrait 1637 wide, landscape 3200 wide) times one
/// scale; all geometry and gesture maths live in ClackpadCore/Layout. Never edits text: it
/// reports `BoardEvent`s and renders `BoardState`.
public final class ClackpadBoardView: UIView, BoardSurface {
    // MARK: BoardSurface
    public var onEvent: ((BoardEvent) -> Void)?
    public var isPreview = false
    /// Optional quick-pull item source (token -> items). Nil: QuickRecents + built-in lists.
    public var quickPullItemsProvider: ((String) -> [String])?

    // MARK: model
    var prefs: Prefs?
    var cfg = BoardConfig()
    var state = BoardState()
    var landscape = false
    var landscapeHint: Bool?
    /// Design units -> points.
    var scale: CGFloat = 1
    var xOffset: CGFloat = 0
    var geo = PortraitLayout.compute(PortraitGeometryInput())
    var land: LandportGeometry?
    var keys: [BKey] = []
    var rowGeo: FunctionRowModel.RowGeometry?
    var tiles: [FunctionRowModel.Tile] = []
    var stripItems: [StripItem] = []
    var numpadCells: [BKey] = []
    var designW: Double { landscape ? Double(LandportLayout.LW) : Double(PortraitLayout.KBW) }
    var designH: Double { landscape ? Double(land?.kbh ?? LandportLayout.LKH) : Double(geo.kbh) }

    // MARK: machines
    let shift = ShiftMachine()
    let mods = ModifierMachine()
    let gestures = GestureAdapter()
    let pad = TrackpadGesture()
    var layerState = LayerState()
    var pointers: [ObjectIdentifier: Pointer] = [:]
    var nextPointerId = 1
    var multiActive = false

    // MARK: render caches
    let caps = KeycapImageCache()
    var deckImage: UIImage?
    var deckKey = ""
    let trailLayer = CAShapeLayer()
    let fxLayer = CALayer()
    var displayLink: CADisplayLink?
    var fxStart = CACurrentMediaTime()
    var splashes: [(CGPoint, CFTimeInterval)] = []
    var spaceBurstAt: CFTimeInterval?
    let chinTicker = ChinTipTicker()
    var meterCols: [Double] = []
    var marqueeX = 0.0
    var lastFxTick = CACurrentMediaTime()
    var a11yCache: [UIAccessibilityElement]?
    var observers: [NSObjectProtocol] = []

    // MARK: transient UI state
    var popup: (key: Int, alt: String, armed: Bool)?
    var quickPull: QuickPullState?
    var reorder: (from: Int, to: Int, x: Double)?
    var padEngaged = false
    var spaceDrag: (dx: Double, dy: Double)?
    var pressedTile: Int?
    var pressedStrip: Int?
    var lastTap: (key: Int, t: Int64)?
    var padSelecting = false

    public init() {
        super.init(frame: .zero)
        commonInit()
    }
    required init?(coder: NSCoder) {
        super.init(coder: coder)
        commonInit()
    }
    private func commonInit() {
        isMultipleTouchEnabled = true
        isOpaque = false
        backgroundColor = .clear
        contentMode = .redraw
        isAccessibilityElement = false
        trailLayer.fillColor = nil
        trailLayer.lineCap = .round
        trailLayer.lineJoin = .round
        layer.addSublayer(trailLayer)
        fxLayer.isHidden = true
        layer.addSublayer(fxLayer)
        UIDevice.current.isBatteryMonitoringEnabled = true
        let nc = NotificationCenter.default
        for name in [UIDevice.batteryLevelDidChangeNotification, UIDevice.batteryStateDidChangeNotification] {
            observers.append(nc.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in self?.setNeedsDisplay() })
        }
        observers.append(nc.addObserver(forName: UIAccessibility.reduceMotionStatusDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            guard let self else { return }
            self.pad.bloomEnabled = self.cfg.padBloom != "off" && !self.reduceMotion
            self.updateFxClock(); self.setNeedsDisplay()
        })
        rebuild()
    }
    deinit {
        displayLink?.invalidate()
        observers.forEach { NotificationCenter.default.removeObserver($0) }
    }

    // UIKit overrides live in the class body; the work is in the extensions.
    public override func draw(_ rect: CGRect) { drawBoard(rect) }
    public override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) { for t in touches { begin(t) }; setNeedsDisplay() }
    public override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) { for t in touches { move(t) } }
    public override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) { for t in touches { end(t, cancelled: false) }; setNeedsDisplay() }
    public override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { for t in touches { end(t, cancelled: true) }; setNeedsDisplay() }
    public override func didMoveToWindow() {
        super.didMoveToWindow()
        updateFxClock()
        if window != nil { setNeedsLayout() }
    }
    public override var accessibilityElements: [Any]? {
        get { boardAccessibilityElements() }
        set {}
    }

    var reduceMotion: Bool { UIAccessibility.isReduceMotionEnabled || cfg.reducedMotion }

    // MARK: BoardSurface

    public func render(_ s: BoardState) {
        let layerChanged = s.layer != state.layer
        state = s
        shift.adopt(s.shift)
        if !s.ctrlHeld && mods.ctrlOn && !mods.ctrlHeld { mods.reset() }
        if layerChanged { rebuildKeys() }
        rebuildStrip()
        a11yCache = nil
        setNeedsDisplay()
        updateFxClock()
    }

    public func reloadConfig(_ prefs: Prefs) {
        self.prefs = prefs
        cfg = BoardConfig(prefs: prefs)
        gestures.config = cfg.gestures
        pad.padSens = cfg.padSens
        pad.padAccel = cfg.padAccel
        pad.selectGestures = cfg.padSelectGestures
        pad.bloomEnabled = cfg.padBloom != "off" && !reduceMotion
        pad.orb = cfg.portCursor == "orb"
        shift.dblTapMs = Int64(cfg.dblTapMs)
        chinTicker.configure(enabled: cfg.chinHints && cfg.chinShown, reducedMotion: reduceMotion)
        caps.purge()
        deckImage = nil
        rebuild()
    }

    public func preferredHeight(forWidth width: CGFloat, landscape: Bool) -> CGFloat {
        landscapeHint = landscape
        let c = cfg
        if landscape {
            let g = LandportLayout.compute(c.landportInput())
            return ceil(CGFloat(g.kbh) * width / CGFloat(LandportLayout.LW))
        }
        let g = PortraitLayout.compute(c.portraitInput())
        var s = width / CGFloat(PortraitLayout.KBW)
        let maxH = screenHeight * 0.58
        if maxH > 0, CGFloat(g.kbh) * s > maxH { s = maxH / CGFloat(g.kbh) }
        return ceil(CGFloat(g.kbh) * s)
    }

    var screenHeight: CGFloat {
        if let s = window?.windowScene?.screen { return s.bounds.height }
        return UIScreen.main.bounds.height
    }

    // MARK: layout

    public override func layoutSubviews() {
        super.layoutSubviews()
        let isLand = landscapeHint ?? (traitCollection.verticalSizeClass == .compact)
        if isLand != landscape { landscape = isLand; rebuild() } else { updateScale() }
        trailLayer.frame = bounds
        fxLayer.frame = bounds
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.verticalSizeClass != traitCollection.verticalSizeClass {
            landscapeHint = nil
            setNeedsLayout()
        }
    }

    func updateScale() {
        let w = bounds.width
        guard w > 0 else { return }
        var s = w / CGFloat(designW)
        if !landscape, bounds.height > 0, CGFloat(designH) * s > bounds.height + 0.5 { s = bounds.height / CGFloat(designH) }
        if s != scale { deckImage = nil }
        scale = s
        xOffset = (w - CGFloat(designW) * s) / 2
    }

    func rebuild() {
        if landscape {
            land = LandportLayout.compute(cfg.landportInput())
        } else {
            land = nil
            let ohm = cfg.oneHandMult
            geo = PortraitLayout.compute(cfg.portraitInput(oneHandMult: ohm, oneHandSide: cfg.oneHandSide))
        }
        updateScale()
        deckImage = nil
        rebuildKeys()
        rebuildStrip()
        a11yCache = nil
        setNeedsDisplay()
        updateFxClock()
    }

    /// Design-unit point for a view point.
    func du(_ p: CGPoint) -> (Double, Double) {
        (Double((p.x - xOffset) / scale), Double(p.y / scale))
    }
    func viewRect(_ r: CGRect) -> CGRect {
        CGRect(x: r.minX * scale + xOffset, y: r.minY * scale, width: r.width * scale, height: r.height * scale)
    }
    func viewPoint(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: CGFloat(x) * scale + xOffset, y: CGFloat(y) * scale) }

    func emit(_ e: BoardEvent) {
        guard !isPreview else { return }
        onEvent?(e)
    }
}

/// One drawn, touchable key in design units.
struct BKey {
    enum Role { case letter, bksp, enter, space, punc, sym, adaptive, tools, cursorLeft, wordLeft, shift, action, globe, numStrip, numpad, modifier }
    var rect: CGRect
    var role: Role
    var label: String
    var output: String
    var alt: String?
    var col: Int?
    var row: Int
    var right: Bool
    var capKind: KeycapRecipe.CapKind
    var action = ""
    var a11y: String
}

/// One strip chip/word in design units.
struct StripItem {
    enum Kind { case suggestion(String), pendingKeep, pendingTake, glideAlt(String), action(String), number(String), flash, token(String) }
    var rect: CGRect
    var kind: Kind
    var text: String
    var style: StripChipStyle
    var emphasis: Int  // 0 plain, 1 best, 2 selected
}

/// Quick-pull overlay state (NativeFunctionRow item4 / QuickPullMath).
struct QuickPullState {
    var token: String
    var tile: Int
    var items: [String]
    var index: Int
    var engagedAt: Int64
    var wide: Bool
}

/// One finger on the board.
final class Pointer {
    enum Target { case none, key(Int), tile(Int), pad, strip(Int), rail, numpad(Int) }
    let id: Int
    var target: Target
    let downDU: (Double, Double)
    var lastDU: (Double, Double)
    let downTime: CFTimeInterval
    var path: [CGPoint] = []          // view points (for glide)
    var pathLen: Double = 0
    var visited: [String] = []
    var gliding = false
    var scrub: ScrubDeleteMath?
    var scrubbing = false
    var longFired = false
    var longWork: DispatchWorkItem?
    var repeatTimer: Timer?
    var repeats = 0
    var cancelled = false
    var spacePull: SpacebarPullDetector?
    var quickPullCandidate = false
    init(id: Int, target: Target, at p: (Double, Double), t: CFTimeInterval) {
        self.id = id; self.target = target; downDU = p; lastDU = p; downTime = t
    }
    func stopTimers() { longWork?.cancel(); longWork = nil; repeatTimer?.invalidate(); repeatTimer = nil }
}
#endif
