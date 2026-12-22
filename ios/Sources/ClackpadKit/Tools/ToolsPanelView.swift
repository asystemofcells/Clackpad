#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The tools panel: a full-keyboard overlay with a navigation bar (Back + tabs) and the open
/// tab's body. Swift port of `NativeToolsPanel.kt` + `ToolsNavLayout.kt`:
///
/// * nav layouts `hfixed` (default: one row, equal widths, the user's seven `nav_fixed_tabs`),
///   `hscroll` (every tab at natural width, the bar scrolls) and `vscroll` (a narrow scrolling
///   column down the left). Landscape always uses the column and lists every tab.
/// * label modes `both` / `icon` / `text` (`nav_label_mode`).
/// * the accent Back key at the leading end (166 x 175 units, 20-unit gutter).
/// * tabs come from `ToolsTabRegistry`, are created lazily when opened and dropped when the
///   user moves to another tab (only one tab body is alive: keyboard memory is tight).
/// * a pulsing red dot on Macros while `MacroRecorder` records.
public final class ToolsPanelView: UIView {
    // MARK: public API

    public var onClose: (() -> Void)?
    public private(set) var currentTab: String?
    /// Landscape board: side column, every tab listed (Android `setLandscape`).
    public var landscape = false { didSet { if landscape != oldValue { navScrollReset = true; rebuildNav() } } }
    /// Tabs the Trackpad Row already reaches; hidden from the nav in portrait.
    public var rowShortcutTabs: Set<String> = [] { didSet { if rowShortcutTabs != oldValue { rebuildNav() } } }
    /// Host capabilities that gate tabs (Private Mode drops AI; Recovery / Float when available).
    public var caps = ToolsCatalog.Caps() { didSet { if caps != oldValue { rebuildNav() } } }

    /// Extension tool tabs (`ext.<id>.<tab>`), supplied by `ExtensionToolsTab.install()`.
    nonisolated(unsafe) static var extensionTabs: () -> [ToolsCatalog.TabSpec] = { [] }

    public init(host: ToolsHost, prefs: Prefs) {
        self.host = host
        self.prefs = prefs
        super.init(frame: .zero)
        backgroundColor = ToolsStyle.background
        accessibilityViewIsModal = false
        addSubview(body)
        addSubview(nav)
        body.clipsToBounds = true
        nav.onBack = { [weak self] in self?.close() }
        nav.onTab = { [weak self] id in self?.switchTo(id) }
        caps.privateMode = host.field.isPrivate
        caps.canRecover = RecoveryBuffer.enabled(prefs.string("recovery_window", "off"))
        reloadConfig()
        prefsObserver = NotificationCenter.default.addObserver(forName: Prefs.didChange, object: nil, queue: .main) { [weak self] n in
            guard let key = n.userInfo?["key"] as? String else { return }
            if key.hasPrefix("nav_") || key == "recovery_window" {
                self?.caps.canRecover = RecoveryBuffer.enabled(prefs.string("recovery_window", "off"))
                self?.reloadConfig()
            }
        }
        macroObserver = MacroRecorder.shared.addObserver { [weak self] rec in
            DispatchQueue.main.async { self?.nav.recording = rec }
        }
        nav.recording = MacroRecorder.shared.recording
        accessibilityIdentifier = "tools-panel"
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

    deinit {
        if let o = prefsObserver { NotificationCenter.default.removeObserver(o) }
        if let m = macroObserver { MacroRecorder.shared.removeObserver(m) }
    }

    /// Registers every built-in tab with `ToolsTabRegistry` (idempotent).
    public static func registerBuiltInTabs() {
        if registered { return }
        registered = true
        ToolsTabRegistry.register(ClipTab.self)
        ToolsTabRegistry.register(EmojiTab.self)
        ToolsTabRegistry.register(SymbolsTab.self)
        ToolsTabRegistry.register(GifTab.self)
        ToolsTabRegistry.register(AiTab.self)
        ToolsTabRegistry.register(TransformTab.self)
        ToolsTabRegistry.register(MacroTab.self)
        ToolsTabRegistry.register(StickersTab.self)
        ToolsTabRegistry.register(StickerEditorTab.self)
        ToolsTabRegistry.register(VoiceTab.self)
        ToolsTabRegistry.register(SignTab.self)
        ToolsTabRegistry.register(PwGenTab.self)
        ToolsTabRegistry.register(DefineTab.self)
        ToolsTabRegistry.register(JotTab.self)
        ToolsTabRegistry.register(VernacularTab.self)
        ToolsTabRegistry.register(HandTab.self)
        ToolsTabRegistry.register(FnTab.self)
        ToolsTabRegistry.register(RecoveryTab.self)
        ToolsTabRegistry.register(FloatTab.self)
        ExtensionToolsTab.install()
    }

    /// Opens on `tab` (Android or iOS id). An id the nav does not list is pinned into it while open.
    public func open(tab: String) { open(tab: tab, suppressNav: false, pinInNav: true) }

    /// `argument`: e.g. the held suggestion word for Define (delivered to tabs adopting
    /// `ToolsTabArgumentReceiving`).
    public func open(tab: String, argument: String?) {
        open(tab: tab)
        if let a = argument, let r = current as? ToolsTabArgumentReceiving { r.receive(argument: a) }
    }

    public func open(tab: String, suppressNav: Bool, pinInNav: Bool) {
        ToolsPanelView.registerBuiltInTabs()
        let id = ToolsCatalog.canonicalId(tab)
        navSuppressed = suppressNav
        caps.privateMode = host.field.isPrivate
        if pinInNav && !suppressNav && !listed().contains(where: { $0.id == id }) && spec(id) != nil { pinned = id } else { pinned = nil }
        isHidden = false
        rebuildNav()
        switchTo(id)
        setNeedsLayout()
    }

    /// Hides the panel and fires `onClose`.
    public func close() {
        (current as? any ToolsTab)?.tabWillDisappear()
        pinned = nil
        if let onClose { onClose() } else { isHidden = true }
    }

    /// Re-reads `nav_bar_layout`, `nav_label_mode`, `nav_fixed_tabs`.
    public func reloadConfig() {
        let layout = prefs.string("nav_bar_layout", "hfixed")
        if layout != navLayout { navScrollReset = true }
        navLayout = layout
        labelMode = prefs.string("nav_label_mode", "both")
        fixedTabs = ToolsCatalog.fixedTabs(fromCSV: prefs.string("nav_fixed_tabs", ""))
        rebuildNav()
        setNeedsLayout()
    }

    /// Ids the nav lists right now, in drawn order.
    public func navTabIds() -> [String] { visible().map(\.id) }

    /// "More options": the remembered tab if the nav lists it, else the first tab.
    public func resolveNavTab(_ wanted: String?) -> String {
        let l = listed()
        return ToolsCatalog.resolveNavTab(wanted: wanted, navIds: navTabIds(), listed: l, eligible: eligible())
    }

    // MARK: state

    private let host: ToolsHost
    private let prefs: Prefs
    private let body = UIView()
    private let nav = ToolsNavView()
    private var current: UIView?
    private var navLayout = "hfixed"
    private var labelMode = "both"
    private var fixedTabs = ToolsCatalog.defaultFixedTabs
    private var pinned: String?
    private var navSuppressed = false
    private var navScrollReset = false
    private var prefsObserver: NSObjectProtocol?
    private var macroObserver: UUID?
    nonisolated(unsafe) private static var registered = false

    private var shape: String { landscape ? "vscroll" : navLayout }

    private func spec(_ id: String) -> ToolsCatalog.TabSpec? {
        ToolsCatalog.spec(id, extTabs: ToolsPanelView.extensionTabs())
    }
    private func eligible() -> [ToolsCatalog.TabSpec] {
        ToolsCatalog.eligibleTabs(caps: caps, rowShortcutTabs: rowShortcutTabs, landscape: landscape, extTabs: ToolsPanelView.extensionTabs())
    }
    private func listed() -> [ToolsCatalog.TabSpec] {
        ToolsCatalog.listedTabs(layout: navLayout, fixedTabs: fixedTabs, caps: caps, rowShortcutTabs: rowShortcutTabs,
                                landscape: landscape, extTabs: ToolsPanelView.extensionTabs())
    }
    private func visible() -> [ToolsCatalog.TabSpec] {
        ToolsCatalog.visibleTabs(listed: listed(), pinned: pinned, extTabs: ToolsPanelView.extensionTabs())
    }

    private func rebuildNav() {
        nav.configure(tabs: visible(), shape: shape, labelMode: labelMode, active: activeNavId)
        if navScrollReset { nav.resetScroll(); navScrollReset = false }
        setNeedsLayout()
    }

    private var activeNavId: String? { currentTab.map { ToolsCatalog.subTabs[$0] ?? $0 } }

    // MARK: tab lifecycle

    private func switchTo(_ id: String) {
        if id == currentTab, current != nil {
            (current as? any ToolsTab)?.tabDidAppear()
            return
        }
        if let old = current {
            (old as? any ToolsTab)?.tabWillDisappear()
            old.removeFromSuperview()
        }
        current = nil
        currentTab = id
        let view: UIView
        if let e = ToolsTabRegistry.entry(id) {
            view = e.make(host, prefs)
        } else if id.hasPrefix(ToolsCatalog.extPrefix) {
            view = ExtensionToolsTab.make(id: id, host: host, prefs: prefs)
        } else {
            view = NoticeView(symbol: "questionmark.square.dashed", title: "Not available on iOS",
                              body: "This tool has no iOS version yet.")
        }
        if let aware = view as? ToolsPanelAware { aware.panel = self }
        body.addSubview(view)
        view.frame = body.bounds
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        current = view
        nav.setActive(activeNavId)
        (view as? any ToolsTab)?.tabDidAppear()
        let title = spec(id)?.title ?? ToolsTabRegistry.entry(id)?.title ?? id
        UIAccessibility.post(notification: .screenChanged, argument: title)
    }

    /// Switches to another tab from inside a tab (sub-views such as the sticker editor).
    func show(tab id: String) { switchTo(ToolsCatalog.canonicalId(id)) }

    // MARK: layout

    public override func layoutSubviews() {
        super.layoutSubviews()
        let w = bounds.width, h = bounds.height
        guard w > 0, h > 0 else { return }
        // Design units: the Android canvas is 1637 units across a phone; cap the width used for
        // the unit so the bar keeps phone proportions on iPad / landscape.
        let u = min(w, 430) / CGFloat(NavLayout.kbw)
        let kbw = Double(w / u), kbh = Double(h / u)
        if navSuppressed {
            nav.isHidden = true
            body.frame = bounds
        } else {
            nav.isHidden = false
            let nb = NavLayout.navBounds(kbw: kbw, kbh: kbh, layout: shape)
            let bb = NavLayout.bodyBounds(kbw: kbw, kbh: kbh, layout: shape)
            nav.frame = rect(nb, u)
            body.frame = rect(bb, u)
            nav.unit = u
        }
        current?.frame = body.bounds
    }

    private func rect(_ r: NavLayout.Rect, _ u: CGFloat) -> CGRect {
        CGRect(x: CGFloat(r.x) * u, y: CGFloat(r.y) * u, width: CGFloat(r.w) * u, height: CGFloat(r.h) * u)
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { ThumbnailLoader.shared.purge() }
    }
}

/// The nav bar / column: Back pill + tab items.
final class ToolsNavView: UIView {
    var onBack: (() -> Void)?
    var onTab: ((String) -> Void)?
    var unit: CGFloat = 0.25 { didSet { if abs(unit - oldValue) > 0.0001 { setNeedsLayout() } } }
    var recording = false { didSet { items.forEach { $0.recording = recording && $0.tabId == "macro" } } }

    private let back = UIButton(type: .system)
    private let scroll = UIScrollView()
    private var items: [NavItem] = []
    private var shape = "hfixed"
    private var labelMode = "both"
    private let topBorder = UIView()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = ToolsStyle.background
        topBorder.backgroundColor = ToolsStyle.stroke
        addSubview(topBorder)
        scroll.showsHorizontalScrollIndicator = false
        scroll.showsVerticalScrollIndicator = true
        scroll.indicatorStyle = .white
        addSubview(scroll)
        var c = UIButton.Configuration.filled()
        c.baseBackgroundColor = ToolsStyle.accent
        c.baseForegroundColor = .white
        c.image = UIImage(systemName: "chevron.backward", withConfiguration: UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold))
        c.cornerStyle = .large
        back.configuration = c
        back.accessibilityLabel = "Back to keyboard"
        back.addAction(UIAction { [weak self] _ in self?.onBack?() }, for: .touchUpInside)
        addSubview(back)
    }
    required init?(coder: NSCoder) { fatalError() }

    func configure(tabs: [ToolsCatalog.TabSpec], shape: String, labelMode: String, active: String?) {
        self.shape = shape
        self.labelMode = labelMode
        if items.map(\.tabId) != tabs.map(\.id) || items.first?.labelMode != labelMode {
            items.forEach { $0.removeFromSuperview() }
            items = tabs.map { t in
                let it = NavItem(spec: t, labelMode: labelMode)
                it.addAction(UIAction { [weak self] _ in self?.onTab?(t.id) }, for: .touchUpInside)
                scroll.addSubview(it)
                return it
            }
        }
        items.forEach { $0.recording = recording && $0.tabId == "macro" }
        setActive(active)
        setNeedsLayout()
    }

    func setActive(_ id: String?) {
        for it in items { it.active = it.tabId == id }
        if let i = items.firstIndex(where: { $0.tabId == id }) { reveal(i) }
    }

    func resetScroll() { scroll.contentOffset = .zero }

    private func reveal(_ i: Int) {
        layoutIfNeeded()
        guard items.indices.contains(i) else { return }
        scroll.scrollRectToVisible(items[i].frame.insetBy(dx: -8, dy: -8), animated: false)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let u = unit
        let kind = NavLayout.kind(shape)
        // Positions relative to this view (nav bounds origin = 0,0).
        let kbw = Double(bounds.width / u), kbh = Double(bounds.height / u)
        if kind == .vscroll {
            topBorder.frame = CGRect(x: bounds.width - 1, y: 0, width: 1, height: bounds.height)
            let br = NavLayout.backRect(kbw: kbw, kbh: kbh, layout: "vscroll")
            let hit = NavLayout.backHitRect(kbw: kbw, kbh: kbh, layout: "vscroll", minHitH: Double(44 / u))
            back.frame = CGRect(x: CGFloat(br.x) * u, y: CGFloat(hit.y) * u, width: CGFloat(br.w) * u, height: CGFloat(hit.h) * u)
            let listBottom = CGFloat(NavLayout.listBottom(kbw: kbw, kbh: kbh, layout: "vscroll", minBackHitH: Double(44 / u))) * u
            scroll.frame = CGRect(x: 0, y: 0, width: bounds.width, height: max(0, listBottom))
            let th = CGFloat(NavLayout.vscrollTabH) * u
            for (i, it) in items.enumerated() { it.frame = CGRect(x: 0, y: CGFloat(i) * th, width: bounds.width, height: th) }
            scroll.contentSize = CGSize(width: bounds.width, height: CGFloat(items.count) * th)
        } else {
            topBorder.frame = CGRect(x: 0, y: 0, width: bounds.width, height: 1)
            // Back: left gutter 20, top/bottom 20 units; tabs start after its right margin.
            let br = NavLayout.Rect(NavLayout.backMarginLeft, NavLayout.backMarginTop, NavLayout.backW,
                                    max(0, kbh - NavLayout.backMarginTop - NavLayout.backMarginBottom))
            back.frame = CGRect(x: CGFloat(br.x) * u, y: CGFloat(br.y) * u, width: CGFloat(br.w) * u, height: CGFloat(br.h) * u)
            let startX = CGFloat(NavLayout.backMarginLeft + NavLayout.backW + NavLayout.backMarginRight) * u
            scroll.frame = CGRect(x: startX, y: 0, width: max(0, bounds.width - startX), height: bounds.height)
            let tw: CGFloat = kind == .hfixed ? (items.isEmpty ? 0 : scroll.frame.width / CGFloat(items.count))
                                              : CGFloat(NavLayout.hscrollTabW) * u
            for (i, it) in items.enumerated() { it.frame = CGRect(x: CGFloat(i) * tw, y: 0, width: tw, height: bounds.height) }
            scroll.contentSize = CGSize(width: tw * CGFloat(items.count), height: bounds.height)
        }
        let showText = labelMode != "icon" && kind != .vscroll && back.bounds.height >= 44
        back.configuration?.title = showText ? "Back" : nil
        back.configuration?.imagePlacement = .top
        back.configuration?.imagePadding = 2
        back.configuration?.image = labelMode == "text" && showText ? nil
            : UIImage(systemName: "chevron.backward", withConfiguration: UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold))
    }
}

/// One nav entry: SF Symbol (or Android's text glyph) and/or a label.
final class NavItem: UIControl {
    let tabId: String
    let labelMode: String
    private let icon = UIImageView()
    private let glyph = UILabel()
    private let label = UILabel()
    private let dot = UIView()
    var active = false { didSet { restyle() } }
    var recording = false {
        didSet {
            dot.isHidden = !recording
            if recording && !UIAccessibility.isReduceMotionEnabled {
                let a = CABasicAnimation(keyPath: "opacity")
                a.fromValue = 1; a.toValue = 0.25; a.duration = 0.8; a.autoreverses = true; a.repeatCount = .infinity
                dot.layer.add(a, forKey: "pulse")
            } else { dot.layer.removeAllAnimations() }
            restyle()
        }
    }

    init(spec: ToolsCatalog.TabSpec, labelMode: String) {
        tabId = spec.id
        self.labelMode = labelMode
        super.init(frame: .zero)
        icon.image = UIImage(systemName: spec.symbol)
        icon.contentMode = .scaleAspectFit
        glyph.text = spec.textIcon
        glyph.font = .systemFont(ofSize: 15, weight: .bold)
        glyph.textAlignment = .center
        label.text = spec.title
        label.font = ToolsStyle.font(11, .medium)
        label.textAlignment = .center
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.7
        dot.backgroundColor = ToolsStyle.recDot
        dot.layer.cornerRadius = 4
        dot.isHidden = true
        [icon, glyph, label, dot].forEach { $0.isUserInteractionEnabled = false; addSubview($0) }
        isAccessibilityElement = true
        accessibilityLabel = spec.title
        restyle()
    }
    required init?(coder: NSCoder) { fatalError() }

    private var showIcon: Bool { labelMode != "text" }
    private var showLabel: Bool { labelMode != "icon" }
    /// SF Symbols where they exist; Android's text glyphs ("GIF", "Tt", "ID") only where no symbol fits.
    private var useGlyph: Bool { icon.image == nil && glyph.text != nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        let b = bounds
        let iconSize = min(24, b.height * 0.42)
        let labelH: CGFloat = showLabel ? 14 : 0
        let gap: CGFloat = showIcon && showLabel ? 3 : 0
        let total = (showIcon ? iconSize : 0) + gap + labelH
        var y = (b.height - total) / 2
        icon.isHidden = !showIcon || useGlyph
        glyph.isHidden = !showIcon || !useGlyph
        if showIcon {
            let r = CGRect(x: (b.width - iconSize) / 2, y: y, width: iconSize, height: iconSize)
            icon.frame = r
            glyph.frame = r.insetBy(dx: -10, dy: 0)
            y += iconSize + gap
        }
        label.isHidden = !showLabel
        label.frame = CGRect(x: 2, y: y, width: b.width - 4, height: labelH)
        dot.frame = CGRect(x: b.midX + iconSize / 2 - 2, y: (b.height - total) / 2 - 2, width: 8, height: 8)
    }

    private func restyle() {
        let c = active ? ToolsStyle.accent : ToolsStyle.text
        icon.tintColor = c
        glyph.textColor = c
        label.textColor = active ? ToolsStyle.accent : ToolsStyle.dim
        accessibilityTraits = active ? [.button, .selected] : .button
        accessibilityValue = recording ? "recording" : nil
    }

    override var isHighlighted: Bool { didSet { alpha = isHighlighted ? 0.6 : 1 } }
}
#endif
