#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Clipboard history as a looping coverflow. Port of `ToolsTabClip.kt` (+ `ClipFlowMath.kt`):
/// cards overlap with geometric depth falloff; tap or swipe a card up to paste; swipe down
/// arms it (dims, red bin bar), swipe down again or tap the bar to forget, tap the card to
/// call it off; sensitive clips show •••• until tapped; pin to keep past expiry; category
/// chips and search.
///
/// iOS: history is captured by the keyboard controller from `UIPasteboard` changes, which
/// needs Allow Full Access; without it the tab explains that.
final class ClipTab: ToolsTabBase, ToolsTab {
    static let id = "clip"
    static let title = "Clipboard"
    static let symbol = "doc.on.clipboard"

    private let chips = ChipBar(ClipFlowMath.categories.map(\.label))
    private let search = SearchBarView(placeholder: "Search clips")
    private let flow = CoverflowView()
    private var all: [ClipItem] = []
    private var category = "all"
    private var query = ""
    private var revealed = Set<String>()
    private var notice: UIView?

    override func build() {
        let top = UIStackView(arrangedSubviews: [search, chips])
        top.axis = .vertical
        top.spacing = 6
        top.translatesAutoresizingMaskIntoConstraints = false
        addSubview(top)
        addSubview(flow)
        flow.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            top.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
            top.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
            top.topAnchor.constraint(equalTo: topAnchor, constant: 8),
            flow.leadingAnchor.constraint(equalTo: leadingAnchor),
            flow.trailingAnchor.constraint(equalTo: trailingAnchor),
            flow.topAnchor.constraint(equalTo: top.bottomAnchor, constant: 4),
            flow.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),
        ])
        chips.onSelect = { [weak self] i in
            self?.category = ClipFlowMath.categories[i].id
            self?.reload(keepCenter: false)
        }
        search.onTap = { [weak self] in
            guard let self else { return }
            let handed = self.openHostSearch(.clip, tabId: Self.id, initial: self.query, onQuery: { [weak self] q in
                guard let self else { return }
                self.query = q; self.search.query = q; self.reload(keepCenter: false)
                self.host.setKeyboardSearchResults(self.matches().map(Self.resultLabel))
            }, onTap: { [weak self] i in
                guard let self, self.matches().indices.contains(i) else { return }
                self.paste(self.matches()[i])
                self.host.vibrate("suggest")
            })
            if handed { return }
            self.showKeyboard(initial: self.query, onChange: { [weak self] q in
                self?.query = q; self?.search.query = q; self?.reload(keepCenter: false)
            })
        }
        search.onClear = { [weak self] in self?.query = ""; self?.reload(keepCenter: false) }
        flow.delegate = self
    }

    func tabDidAppear() {
        ClipStore.shared.reload()
        all = ClipFlowMath.sortPinnedFirst(ClipStore.shared.list())
        reload(keepCenter: false)
    }

    func tabWillDisappear() { revealed.removeAll() }

    /// The clips the current category and query show (the strip's results).
    private func matches() -> [ClipItem] {
        ClipFlowMath.filter(ClipFlowMath.filter(all, category: category), search: query)
    }

    /// A clip as a one-line chip; sensitive clips never print their text into the strip.
    private static func resultLabel(_ c: ClipItem) -> String {
        if c.sensitive { return "••••" }
        let one = c.text.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces)
        if one.isEmpty { return "(empty clip)" }
        return one.count > 40 ? String(one.prefix(39)) + "…" : one
    }

    private func reload(keepCenter: Bool) {
        notice?.removeFromSuperview(); notice = nil
        var list = ClipFlowMath.filter(all, category: category)
        list = ClipFlowMath.filter(list, search: query)
        if all.isEmpty {
            if !host.hasFullAccess {
                let n = NoticeView(symbol: "doc.on.clipboard", title: "Clipboard history needs Full Access",
                                   body: "iOS only lets a keyboard see what you copy when Allow Full Access is on. History stays on this device.",
                                   actionTitle: "How to turn it on", action: { [weak self] in _ = self?.host.openApp("settings/fullaccess") })
                showNotice(n)
                return
            }
            flow.setCards(ClipFlowMath.samples.map { .sample(title: $0.title, tip: $0.tip) }, keepCenter: false)
            return
        }
        if list.isEmpty {
            flow.setCards([])
            showNotice(NoticeView(symbol: "magnifyingglass", title: "No matching clips", body: "Try another filter or search."))
            return
        }
        flow.setCards(list.map { .clip($0, masked: $0.sensitive && !revealed.contains($0.id)) }, keepCenter: keepCenter)
    }

    private func showNotice(_ n: UIView) {
        n.translatesAutoresizingMaskIntoConstraints = false
        insertSubview(n, aboveSubview: flow)
        NSLayoutConstraint.activate([
            n.leadingAnchor.constraint(equalTo: flow.leadingAnchor), n.trailingAnchor.constraint(equalTo: flow.trailingAnchor),
            n.topAnchor.constraint(equalTo: flow.topAnchor), n.bottomAnchor.constraint(equalTo: flow.bottomAnchor),
        ])
        notice = n
    }

    fileprivate func paste(_ item: ClipItem) {
        host.commitPastedText(item.text)
        host.vibrate("action")
        flash.show("Pasted")
    }

    fileprivate func forget(_ item: ClipItem) {
        ClipStore.shared.delete(id: item.id)
        all.removeAll { $0.id == item.id }
        host.vibrate("action")
        reload(keepCenter: true)
        flash.show("Forgotten")
    }

    fileprivate func togglePin(_ item: ClipItem) {
        if item.sensitive && !revealed.contains(item.id) && !item.pinned {
            flash.show("Reveal it first to pin it", color: ToolsStyle.warn)
            return
        }
        ClipStore.shared.pin(id: item.id, pinned: !item.pinned, revealed: revealed.contains(item.id) || !item.sensitive)
        all = ClipFlowMath.sortPinnedFirst(ClipStore.shared.list())
        reload(keepCenter: true)
    }

    fileprivate func reveal(_ item: ClipItem) {
        revealed.insert(item.id)
        reload(keepCenter: true)
    }
}

extension ClipTab: CoverflowDelegate {
    func coverflow(_ f: CoverflowView, tapped card: CoverflowView.Card) {
        guard case .clip(let item, let masked) = card else { return }
        if masked { reveal(item) } else { paste(item) }
    }
    func coverflow(_ f: CoverflowView, swipedUp card: CoverflowView.Card) {
        guard case .clip(let item, _) = card else { return }
        paste(item)
    }
    func coverflow(_ f: CoverflowView, forget card: CoverflowView.Card) {
        guard case .clip(let item, _) = card else { return }
        forget(item)
    }
    func coverflow(_ f: CoverflowView, pin card: CoverflowView.Card) {
        guard case .clip(let item, _) = card else { return }
        togglePin(item)
    }
}

protocol CoverflowDelegate: AnyObject {
    func coverflow(_ f: CoverflowView, tapped card: CoverflowView.Card)
    func coverflow(_ f: CoverflowView, swipedUp card: CoverflowView.Card)
    func coverflow(_ f: CoverflowView, forget card: CoverflowView.Card)
    func coverflow(_ f: CoverflowView, pin card: CoverflowView.Card)
}

/// The looping coverflow (3 copies while more than one card, wrapped silently in the middle).
/// Geometry from `ClipFlowMath` in design units; only the ~7 cards near the centre have views.
final class CoverflowView: UIView, UIGestureRecognizerDelegate {
    enum Card: Equatable {
        case clip(ClipItem, masked: Bool)
        case sample(title: String, tip: String)
    }

    weak var delegate: CoverflowDelegate?
    private var cards: [Card] = []
    private var scrollLeft: Double = 0
    private var views: [Int: ClipCardView] = [:]
    private var armed: Int?
    private var link: CADisplayLink?
    private var anim: (from: Double, to: Double, start: CFTimeInterval, dur: Double)?
    private var panAxis: Int = 0 // 0 undecided, 1 horizontal, 2 vertical
    private var verticalDy: CGFloat = 0
    private var unit: CGFloat { max(0.05, bounds.width / CGFloat(NavLayout.kbw)) }

    override init(frame: CGRect) {
        super.init(frame: frame)
        clipsToBounds = true
        let pan = UIPanGestureRecognizer(target: self, action: #selector(onPan(_:)))
        pan.delegate = self
        addGestureRecognizer(pan)
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(onTap(_:))))
        isAccessibilityElement = false
    }
    required init?(coder: NSCoder) { fatalError() }

    private var setLen: Int { cards.count }
    private var count: Int { ClipFlowMath.renderCount(setLen) }
    private func card(at i: Int) -> Card { cards[i % max(1, setLen)] }
    private var flowW: Double { Double(bounds.width / unit) }
    private var flowH: Double { Double(bounds.height / unit) }

    func setCards(_ c: [Card], keepCenter: Bool = false) {
        let oldCenter = centered
        cards = c
        armed = nil
        views.values.forEach { $0.removeFromSuperview() }
        views.removeAll()
        let idx: Int
        if keepCenter, setLen > 0 {
            let within = oldCenter % max(1, setLen)
            idx = ClipFlowMath.startIndex(setLen) + min(within, setLen - 1)
        } else { idx = ClipFlowMath.startIndex(setLen) }
        scrollLeft = ClipFlowMath.scrollLeftForCentered(index: idx, flowWidth: flowW)
        setNeedsLayout()
        accessibilityElementsDirty()
    }

    private var centered: Int { ClipFlowMath.centeredIndex(count: count, flowWidth: flowW, scrollLeft: scrollLeft) }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, setLen > 0 else { return }
        if anim == nil && panAxis == 0 {
            // Keep the snapped card centred across size changes.
            scrollLeft = ClipFlowMath.scrollLeftForCentered(index: centered, flowWidth: flowW)
        }
        render()
    }

    private func render() {
        let u = unit
        let frames = ClipFlowMath.cardFrames(count: count, flowWidth: flowW, flowHeight: flowH, scrollLeft: scrollLeft)
        var keep = Set<Int>()
        // Draw back to front: farthest first so the centred card is on top.
        for f in frames.filter({ $0.opacity > 0.01 }).sorted(by: { $0.distance > $1.distance }) {
            keep.insert(f.index)
            let v = views[f.index] ?? {
                let nv = ClipCardView()
                nv.onPin = { [weak self, weak nv] in
                    guard let self, let nv, let i = self.views.first(where: { $0.value === nv })?.key else { return }
                    self.delegate?.coverflow(self, pin: self.card(at: i))
                }
                nv.onBin = { [weak self, weak nv] in
                    guard let self, let nv, let i = self.views.first(where: { $0.value === nv })?.key else { return }
                    self.armed = nil
                    self.delegate?.coverflow(self, forget: self.card(at: i))
                }
                views[f.index] = nv
                addSubview(nv)
                return nv
            }()
            v.configure(card(at: f.index), armed: armed == f.index, center: f.isCenter)
            let w = CGFloat(f.width) * u, h = CGFloat(f.height) * u
            v.bounds = CGRect(x: 0, y: 0, width: w, height: h)
            v.center = CGPoint(x: CGFloat(f.centerX) * u, y: bounds.midY + (f.isCenter && panAxis == 2 ? min(0, verticalDy) * 0.5 + max(0, verticalDy) * 0.3 : 0))
            v.alpha = CGFloat(f.opacity)
            v.layer.zPosition = CGFloat(-f.distance)
            bringSubviewToFront(v)
        }
        for (i, v) in views where !keep.contains(i) { v.removeFromSuperview(); views[i] = nil }
    }

    // MARK: gestures

    override func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
        g is UIPanGestureRecognizer ? setLen > 0 : super.gestureRecognizerShouldBegin(g)
    }

    @objc private func onPan(_ g: UIPanGestureRecognizer) {
        let t = g.translation(in: self)
        switch g.state {
        case .began:
            stopAnim()
            panAxis = 0
            verticalDy = 0
        case .changed:
            if panAxis == 0 { panAxis = abs(t.x) >= abs(t.y) ? 1 : 2 }
            if panAxis == 1 {
                scrollLeft -= Double(t.x / unit)
                g.setTranslation(.zero, in: self)
                scrollLeft = ClipFlowMath.wrappedScrollLeft(scrollLeft, flowWidth: flowW, setLen: setLen)
                if armed != nil { armed = nil }
            } else {
                verticalDy = t.y
            }
            render()
        case .ended, .cancelled:
            let v = g.velocity(in: self)
            if panAxis == 1 {
                let projected = scrollLeft - Double(v.x / unit) * 0.25
                let target = ClipFlowMath.centeredIndex(count: count, flowWidth: flowW, scrollLeft: projected)
                animate(to: ClipFlowMath.scrollLeftForCentered(index: target, flowWidth: flowW))
            } else if panAxis == 2, g.state == .ended {
                let c = centered
                if verticalDy < -40 || v.y < -500 {
                    armed = nil
                    if case .clip = card(at: c) { delegate?.coverflow(self, swipedUp: card(at: c)) }
                } else if verticalDy > 40 || v.y > 500 {
                    if case .clip = card(at: c) {
                        if armed == c { armed = nil; delegate?.coverflow(self, forget: card(at: c)) } else { armed = c }
                    }
                }
            }
            panAxis = 0
            verticalDy = 0
            render()
        default: break
        }
    }

    @objc private func onTap(_ g: UITapGestureRecognizer) {
        let p = g.location(in: self)
        // Topmost card under the finger.
        guard let (i, _) = views.filter({ $0.value.frame.contains(p) }).max(by: { $0.value.layer.zPosition < $1.value.layer.zPosition }) else { return }
        if i == centered {
            if armed == i { armed = nil; render(); return }
            delegate?.coverflow(self, tapped: card(at: i))
        } else {
            armed = nil
            animate(to: ClipFlowMath.scrollLeftForCentered(index: i, flowWidth: flowW))
        }
    }

    // MARK: snapping animation

    private func animate(to target: Double) {
        stopAnim()
        anim = (scrollLeft, target, CACurrentMediaTime(), UIAccessibility.isReduceMotionEnabled ? 0.01 : 0.28)
        let l = CADisplayLink(target: self, selector: #selector(step))
        l.add(to: .main, forMode: .common)
        link = l
    }

    @objc private func step() {
        guard let a = anim else { stopAnim(); return }
        let t = min(1, (CACurrentMediaTime() - a.start) / a.dur)
        let e = 1 - pow(1 - t, 3)
        scrollLeft = a.from + (a.to - a.from) * e
        if t >= 1 {
            stopAnim()
            scrollLeft = ClipFlowMath.wrappedScrollLeft(scrollLeft, flowWidth: flowW, setLen: setLen)
            accessibilityElementsDirty()
        }
        render()
    }

    private func stopAnim() { link?.invalidate(); link = nil; anim = nil }

    override func willMove(toWindow newWindow: UIWindow?) {
        super.willMove(toWindow: newWindow)
        if newWindow == nil { stopAnim() }
    }

    // MARK: accessibility: one element per unique card, with paste / forget / pin actions

    private var a11y: [UIAccessibilityElement]?
    private func accessibilityElementsDirty() { a11y = nil }

    override var accessibilityElements: [Any]? {
        get {
            if let a11y { return a11y }
            let built: [UIAccessibilityElement] = cards.enumerated().map { i, c in
                let e = UIAccessibilityElement(accessibilityContainer: self)
                switch c {
                case .clip(let item, let masked):
                    e.accessibilityLabel = masked ? "Hidden clip, double tap to reveal" : item.text
                    e.accessibilityHint = "Double tap to paste"
                    e.accessibilityCustomActions = [
                        UIAccessibilityCustomAction(name: "Paste") { [weak self] _ in
                            guard let self else { return false }; self.delegate?.coverflow(self, swipedUp: c); return true },
                        UIAccessibilityCustomAction(name: item.pinned ? "Unpin" : "Pin") { [weak self] _ in
                            guard let self else { return false }; self.delegate?.coverflow(self, pin: c); return true },
                        UIAccessibilityCustomAction(name: "Forget") { [weak self] _ in
                            guard let self else { return false }; self.delegate?.coverflow(self, forget: c); return true },
                    ]
                case .sample(let title, let tip):
                    e.accessibilityLabel = "\(title). \(tip)"
                }
                e.accessibilityFrameInContainerSpace = bounds.insetBy(dx: bounds.width * 0.3, dy: 0)
                e.accessibilityTraits = .button
                _ = i
                return e
            }
            a11y = built
            return built
        }
        set { }
    }
}

/// One clipboard card.
final class ClipCardView: UIView {
    private let body = UILabel()
    private let kind = UIImageView()
    private let foot = UILabel()
    private let pin = UIButton(type: .system)
    private let bin = UIButton(type: .system)
    var onPin: (() -> Void)?
    var onBin: (() -> Void)?
    private var baseFont = ToolsStyle.font(15)

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = ToolsStyle.card
        layer.cornerRadius = 14
        layer.borderWidth = 1
        layer.borderColor = ToolsStyle.stroke.cgColor
        body.numberOfLines = 0
        body.textColor = ToolsStyle.text
        body.lineBreakMode = .byTruncatingTail
        foot.font = ToolsStyle.font(11)
        foot.textColor = ToolsStyle.dim
        kind.tintColor = ToolsStyle.dim
        kind.contentMode = .scaleAspectFit
        pin.addAction(UIAction { [weak self] _ in self?.onPin?() }, for: .touchUpInside)
        bin.backgroundColor = ToolsStyle.danger
        bin.setImage(UIImage(systemName: "trash"), for: .normal)
        bin.tintColor = .white
        bin.accessibilityLabel = "Forget this clip"
        bin.addAction(UIAction { [weak self] _ in self?.onBin?() }, for: .touchUpInside)
        [body, kind, foot, pin, bin].forEach(addSubview)
        clipsToBounds = true
        isAccessibilityElement = false
    }
    required init?(coder: NSCoder) { fatalError() }

    func configure(_ card: CoverflowView.Card, armed: Bool, center: Bool) {
        switch card {
        case .clip(let item, let masked):
            body.text = masked ? ClipFlowMath.mask : item.text
            baseFont = ToolsStyle.font(masked ? 22 : 15, masked ? .bold : .regular)
            let cat = ClipFlowMath.classify(item.text)
            kind.image = UIImage(systemName: ["link": "link", "email": "envelope", "number": "number"][cat] ?? "text.alignleft")
            foot.text = armed ? "Swipe down again to forget" : (masked ? "Tap to reveal" : relative(item.at))
            pin.isHidden = false
            pin.setImage(UIImage(systemName: item.pinned ? "pin.fill" : "pin"), for: .normal)
            pin.tintColor = item.pinned ? ToolsStyle.accent : ToolsStyle.dim
            pin.alpha = masked && !item.pinned ? 0.3 : 1
            pin.accessibilityLabel = item.pinned ? "Unpin" : "Pin"
            layer.borderColor = (item.pinned ? ToolsStyle.accent : ToolsStyle.stroke).cgColor
        case .sample(let title, let tip):
            body.text = "\(title)\n\(tip)"
            baseFont = ToolsStyle.font(13)
            kind.image = UIImage(systemName: "lightbulb")
            foot.text = nil
            pin.isHidden = true
            layer.borderColor = ToolsStyle.stroke.cgColor
        }
        bin.isHidden = !armed
        body.alpha = armed ? 0.45 : 1
        pin.isUserInteractionEnabled = center
        bin.isUserInteractionEnabled = center
        setNeedsLayout()
    }

    private func relative(_ at: Int64) -> String {
        let secs = max(0, Date().timeIntervalSince1970 - Double(at) / 1000)
        if secs < 60 { return "just now" }
        if secs < 3600 { return "\(Int(secs / 60)) min ago" }
        if secs < 86400 { return "\(Int(secs / 3600)) h ago" }
        return "\(Int(secs / 86400)) d ago"
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let b = bounds
        let pad = max(8, b.width * 0.06)
        let k = min(b.width, b.height)
        // Scale the text with the card so distant cards stay legible but smaller.
        let scale = max(0.6, min(1.2, b.width / 160))
        kind.frame = CGRect(x: pad, y: pad, width: 16 * scale, height: 16 * scale)
        pin.frame = CGRect(x: b.width - 40, y: 0, width: 40, height: 40)
        let binH: CGFloat = bin.isHidden ? 0 : max(30, k * 0.2)
        bin.frame = CGRect(x: 0, y: b.height - binH, width: b.width, height: binH)
        foot.frame = CGRect(x: pad, y: b.height - binH - pad - 14, width: b.width - 2 * pad, height: 14)
        let top = kind.frame.maxY + 6
        body.frame = CGRect(x: pad, y: top, width: b.width - 2 * pad, height: max(0, foot.frame.minY - top - 4))
        body.font = baseFont.withSize(baseFont.pointSize * min(1, scale))
    }
}
#endif
