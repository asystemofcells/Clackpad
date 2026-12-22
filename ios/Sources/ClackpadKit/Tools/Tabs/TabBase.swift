#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Closure form of `KeyboardSearchCallback`, so a tab does not have to adopt the protocol itself.
final class SearchCallbackBridge: KeyboardSearchCallback {
    var query: ((String) -> Void)?
    var tap: ((Int) -> Void)?
    var done: ((String) -> Void)?
    func onQueryChanged(_ q: String) { query?(q) }
    func onResultTap(_ index: Int) { tap?(index) }
    func onDone(_ q: String) { done?(q) }
}

/// Common base for the built-in tabs: stores host and prefs, black background, a flash label,
/// an optional in-tab mini keyboard for search / short text, and `build()` for subclasses.
class ToolsTabBase: UIView, ToolsPanelAware {
    let host: ToolsHost
    let prefs: Prefs
    weak var panel: ToolsPanelView?
    private(set) lazy var flash = FlashLabel.attach(to: self)
    private var keyboard: MiniKeyboardView?
    /// Keeps the closures a host search calls back into (the host holds the bridge, the bridge holds the tab weakly).
    private var searchBridge: SearchCallbackBridge?

    required init(host: ToolsHost, prefs: Prefs) {
        self.host = host
        self.prefs = prefs
        super.init(frame: .zero)
        backgroundColor = ToolsStyle.background
        build()
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

    /// Subclasses lay out their views here.
    func build() {}

    var isPrivateField: Bool { host.field.isPrivate }

    /// Shows the mini keyboard over the lower part of the tab, editing `initial`.
    func showKeyboard(initial: String, onChange: @escaping (String) -> Void, onDone: (() -> Void)? = nil) {
        hideKeyboard()
        let k = MiniKeyboardView()
        k.text = initial
        k.onChange = onChange
        k.onDone = { [weak self] in self?.hideKeyboard(); onDone?() }
        k.translatesAutoresizingMaskIntoConstraints = false
        addSubview(k)
        NSLayoutConstraint.activate([
            k.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 4),
            k.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            k.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),
            k.heightAnchor.constraint(equalTo: heightAnchor, multiplier: 0.62),
        ])
        keyboard = k
        bringSubviewToFront(flash)
    }

    /// Hands a search to the keyboard's own strip (`ToolsHost.openKeyboardSearch`): the real board takes the keys, this
    /// panel hides and comes back when the search ends. Returns false when the host has no board to search on; the caller
    /// then falls back to `showKeyboard` (the in-panel mini keyboard). `.emoji` and `.dict` are searched by the host, so
    /// they take no closures.
    @discardableResult
    func openHostSearch(_ kind: KeyboardSearchKind, tabId: String, placeholder: String? = nil, initial: String = "",
                        onQuery: ((String) -> Void)? = nil, onTap: ((Int) -> Void)? = nil, onDone: ((String) -> Void)? = nil) -> Bool {
        let bridge: SearchCallbackBridge?
        if KeyboardSearchSession.isTabOwned(kind) {
            let b = SearchCallbackBridge()
            b.query = onQuery; b.tap = onTap; b.done = onDone
            bridge = b
        } else { bridge = nil }
        searchBridge = bridge
        let ok = host.openKeyboardSearch(kind: kind, tabId: tabId, placeholder: placeholder ?? SearchModeMath.placeholder(kind),
                                         initialQuery: initial, callback: bridge)
        if !ok { searchBridge = nil }
        return ok
    }

    func hideKeyboard() { keyboard?.removeFromSuperview(); keyboard = nil }
    var keyboardVisible: Bool { keyboard != nil }

    /// Copies an image for the user to paste (iOS keyboards cannot insert images).
    @discardableResult
    func copyImage(_ data: Data, uti: String, what: String) -> Bool {
        guard host.hasFullAccess, host.copyToPasteboard(imageData: data, uti: uti) else {
            flash.show("Copying \(what) needs Allow Full Access", color: ToolsStyle.warn)
            return false
        }
        host.vibrate("action")
        flash.show("Copied. Touch and hold the message box, then Paste.")
        return true
    }

    /// A vertical scroll view filling the tab with a stack inside; returns the stack.
    func scrollingStack(spacing: CGFloat = 10, inset: UIEdgeInsets = UIEdgeInsets(top: 10, left: 14, bottom: 14, right: 14)) -> UIStackView {
        let scroll = UIScrollView()
        scroll.alwaysBounceVertical = true
        scroll.indicatorStyle = .white
        addSubview(scroll)
        scroll.pinEdges(to: self)
        let stack = UIStackView()
        stack.axis = .vertical
        stack.spacing = spacing
        stack.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor, constant: inset.left),
            stack.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor, constant: -inset.right),
            stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor, constant: inset.top),
            stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor, constant: -inset.bottom),
            stack.widthAnchor.constraint(equalTo: scroll.frameLayoutGuide.widthAnchor, constant: -(inset.left + inset.right)),
        ])
        return stack
    }

    func label(_ text: String, size: CGFloat = 15, weight: UIFont.Weight = .regular, color: UIColor = ToolsStyle.text, lines: Int = 0) -> UILabel {
        let l = UILabel()
        l.text = text
        l.font = ToolsStyle.font(size, weight)
        l.textColor = color
        l.numberOfLines = lines
        return l
    }

    func hstack(_ views: [UIView], spacing: CGFloat = 8, fill: Bool = true) -> UIStackView {
        let s = UIStackView(arrangedSubviews: views)
        s.axis = .horizontal
        s.spacing = spacing
        s.distribution = fill ? .fillEqually : .fill
        s.alignment = .fill
        return s
    }
}

/// A grid of string keys (emoji / symbols) in a collection view; cheap to build, cells reused.
final class KeyGridView: UIView, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    var items: [String] = [] { didSet { collection.reloadData(); collection.setContentOffset(.zero, animated: false) } }
    var fontSize: CGFloat = 26
    var cellSize = CGSize(width: 44, height: 44)
    var onPick: ((String) -> Void)?
    var onLongPress: ((String) -> Void)?
    var accessibilityName: ((String) -> String)?
    private let collection: UICollectionView

    init(horizontal: Bool = false) {
        let layout = UICollectionViewFlowLayout()
        layout.scrollDirection = horizontal ? .horizontal : .vertical
        layout.minimumInteritemSpacing = 2
        layout.minimumLineSpacing = 2
        collection = UICollectionView(frame: .zero, collectionViewLayout: layout)
        super.init(frame: .zero)
        collection.backgroundColor = .clear
        collection.indicatorStyle = .white
        collection.register(KeyCell.self, forCellWithReuseIdentifier: "k")
        collection.dataSource = self
        collection.delegate = self
        collection.contentInset = UIEdgeInsets(top: 4, left: 8, bottom: 8, right: 8)
        addSubview(collection)
        collection.pinEdges(to: self)
        let lp = UILongPressGestureRecognizer(target: self, action: #selector(longPress(_:)))
        collection.addGestureRecognizer(lp)
    }
    required init?(coder: NSCoder) { fatalError() }

    func collectionView(_ cv: UICollectionView, numberOfItemsInSection section: Int) -> Int { items.count }

    func collectionView(_ cv: UICollectionView, cellForItemAt ip: IndexPath) -> UICollectionViewCell {
        let c = cv.dequeueReusableCell(withReuseIdentifier: "k", for: ip) as! KeyCell
        let s = items[ip.item]
        c.label.text = s
        c.label.font = .systemFont(ofSize: fontSize)
        c.accessibilityLabel = accessibilityName?(s) ?? s
        return c
    }

    func collectionView(_ cv: UICollectionView, layout: UICollectionViewLayout, sizeForItemAt ip: IndexPath) -> CGSize { cellSize }

    func collectionView(_ cv: UICollectionView, didSelectItemAt ip: IndexPath) {
        cv.deselectItem(at: ip, animated: false)
        onPick?(items[ip.item])
    }

    @objc private func longPress(_ g: UILongPressGestureRecognizer) {
        guard g.state == .began, let ip = collection.indexPathForItem(at: g.location(in: collection)) else { return }
        onLongPress?(items[ip.item])
    }
}

final class KeyCell: UICollectionViewCell {
    let label = UILabel()
    override init(frame: CGRect) {
        super.init(frame: frame)
        label.textAlignment = .center
        label.textColor = ToolsStyle.text
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.5
        contentView.addSubview(label)
        label.pinEdges(to: contentView)
        contentView.layer.cornerRadius = 8
        isAccessibilityElement = true
        accessibilityTraits = .keyboardKey
    }
    required init?(coder: NSCoder) { fatalError() }
    override var isHighlighted: Bool { didSet { contentView.backgroundColor = isHighlighted ? ToolsStyle.surfaceHi : .clear } }
}
#endif
