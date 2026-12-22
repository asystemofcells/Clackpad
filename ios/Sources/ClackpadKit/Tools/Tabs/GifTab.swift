#if canImport(UIKit)
import UIKit
import ClackpadCore

/// "My GIFs": the user's GIFs plus the bundled starters, in a horizontally scrolling masonry
/// (`GifMasonryMath`), searchable by title / keyword; optional Tenor search with the user's
/// own key. Port of `ToolsTabGif.kt`, `GifMasonryMath.kt`, `DefaultGifs.kt`, `RemoteGif.kt`.
///
/// iOS: a keyboard cannot insert a GIF into the field. Tapping a GIF copies it to the
/// pasteboard (Full Access) and the user pastes. Grid cells are downsampled first frames;
/// only a long-pressed preview animates. Importing happens in the container app.
final class GifTab: ToolsTabBase, ToolsTab, UICollectionViewDataSource, UICollectionViewDelegate {
    static let id = "gif"
    static let title = "GIFs"
    static let symbol = "photo.on.rectangle"

    private enum Item { case local(String), remote(TenorSearch.Hit) }

    private let search = SearchBarView(placeholder: "Search GIFs")
    private let source = ChipBar(["My GIFs", "Online"])
    private let layout = GifMasonryLayout()
    private lazy var collection = UICollectionView(frame: .zero, collectionViewLayout: layout)
    private var items: [Item] = []
    private var query = ""
    private var online = false
    private var notice: UIView?
    private var preview: UIView?
    private let remoteThumbs = NSCache<NSString, UIImage>()
    private var searchSeq = 0

    override func build() {
        collection.backgroundColor = .clear
        collection.register(ToolsImageCell.self, forCellWithReuseIdentifier: "g")
        collection.dataSource = self
        collection.delegate = self
        collection.showsHorizontalScrollIndicator = true
        collection.indicatorStyle = .white
        collection.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(longPress(_:))))
        search.onTap = { [weak self] in
            guard let self else { return }
            // Local GIFs search on the keyboard's strip; the online (Tenor) source keeps the in-panel keyboard.
            if !self.online {
                let handed = self.openHostSearch(.gif, tabId: Self.id, initial: self.query, onQuery: { [weak self] q in
                    guard let self else { return }
                    self.query = q; self.search.query = q; self.reload()
                    self.host.setKeyboardSearchResults(self.localNames().map(Self.resultLabel))
                }, onTap: { [weak self] i in
                    guard let self, self.localNames().indices.contains(i) else { return }
                    self.sendLocal(self.localNames()[i])
                })
                if handed { return }
            }
            self.showKeyboard(initial: self.query, onChange: { [weak self] q in
                self?.query = q; self?.search.query = q
                if self?.online == false { self?.reload() }
            }, onDone: { [weak self] in self?.reload() })
        }
        search.onClear = { [weak self] in self?.query = ""; self?.reload() }
        source.onSelect = { [weak self] i in self?.online = i == 1; self?.reload() }
        let top = UIStackView(arrangedSubviews: [search])
        top.axis = .vertical
        top.spacing = 4
        if TenorSearch.enabled(prefs, key: SecretStore.get("tenor_key", prefs: prefs)) { top.addArrangedSubview(source) }
        let s = UIStackView(arrangedSubviews: [top, collection])
        s.axis = .vertical
        s.spacing = 4
        addSubview(s)
        s.pinEdges(to: self, UIEdgeInsets(top: 8, left: 8, bottom: 0, right: 0))
    }

    func tabDidAppear() {
        // Seed off the main thread (first open only), then list.
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            _ = GifStore.shared.seedDefaultsIfNeeded()
            DispatchQueue.main.async { self?.reload() }
        }
    }

    func tabWillDisappear() { closePreview(); remoteThumbs.removeAllObjects() }

    private func localNames() -> [String] { query.isEmpty ? GifStore.shared.list() : GifStore.shared.search(query) }

    private static func resultLabel(_ name: String) -> String {
        DefaultGifs.title(name, resources: .shared)
            ?? name.replacingOccurrences(of: ".gif", with: "").replacingOccurrences(of: "-", with: " ")
    }

    private func sendLocal(_ name: String) {
        guard let d = GifStore.shared.data(name) else { return }
        copyImage(d, uti: "com.compuserve.gif", what: "a GIF")
    }

    private func reload() {
        notice?.removeFromSuperview(); notice = nil
        if online {
            items = []
            collection.reloadData()
            let q = query.trimmingCharacters(in: .whitespaces)
            guard !q.isEmpty else { return showNotice("magnifyingglass", "Search Tenor", "Type what you're looking for.") }
            searchSeq += 1
            let seq = searchSeq
            TenorSearch.search(q, prefs: prefs, key: SecretStore.get("tenor_key", prefs: prefs)) { [weak self] r in
                DispatchQueue.main.async {
                    guard let self, seq == self.searchSeq else { return }
                    switch r {
                    case .success(let hits):
                        self.items = hits.map { .remote($0) }
                        self.collection.reloadData()
                        if hits.isEmpty { self.showNotice("questionmark", "No GIFs found", "Try another word.") }
                    case .failure(let e):
                        self.showNotice("wifi.exclamationmark", "Search failed", e.localizedDescription)
                    }
                }
            }
            return
        }
        let names = localNames()
        items = names.map { .local($0) }
        collection.reloadData()
        if names.isEmpty {
            if query.isEmpty {
                showNotice("photo.on.rectangle", "No GIFs yet", "Add your own GIFs in the Clackpad app; they show up here.",
                           action: ("Add GIFs", { [weak self] in _ = self?.host.openApp("gifs") }))
            } else { showNotice("magnifyingglass", "No matching GIFs", "Search looks at titles and keywords.") }
        } else if !host.hasFullAccess {
            flash.show("Sending a GIF needs Allow Full Access", color: ToolsStyle.warn)
        }
    }

    private func showNotice(_ sym: String, _ t: String, _ b: String, action: (String, () -> Void)? = nil) {
        let n = NoticeView(symbol: sym, title: t, body: b, actionTitle: action?.0, action: action?.1)
        n.translatesAutoresizingMaskIntoConstraints = false
        addSubview(n)
        NSLayoutConstraint.activate([
            n.leadingAnchor.constraint(equalTo: collection.leadingAnchor), n.trailingAnchor.constraint(equalTo: collection.trailingAnchor),
            n.topAnchor.constraint(equalTo: collection.topAnchor), n.bottomAnchor.constraint(equalTo: collection.bottomAnchor),
        ])
        notice = n
    }

    // MARK: collection

    func collectionView(_ cv: UICollectionView, numberOfItemsInSection s: Int) -> Int { items.count }

    func collectionView(_ cv: UICollectionView, cellForItemAt ip: IndexPath) -> UICollectionViewCell {
        let c = cv.dequeueReusableCell(withReuseIdentifier: "g", for: ip) as! ToolsImageCell
        let maxPx = max(c.bounds.width, c.bounds.height) * (window?.screen.scale ?? 2)
        let token = UUID()
        c.token = token
        c.image.image = nil
        switch items[ip.item] {
        case .local(let name):
            c.accessibilityLabel = DefaultGifs.title(name, resources: .shared) ?? name.replacingOccurrences(of: ".gif", with: "").replacingOccurrences(of: "-", with: " ")
            ThumbnailLoader.shared.load(GifStore.shared.url(name), maxPixel: maxPx) { img in if c.token == token { c.image.image = img } }
        case .remote(let hit):
            c.accessibilityLabel = "Online GIF"
            if let img = remoteThumbs.object(forKey: hit.thumbURL as NSString) { c.image.image = img; break }
            TenorSearch.fetch(hit.thumbURL) { [weak self] r in
                guard case .success(let d) = r, let img = ThumbnailLoader.downsample(d, maxPixel: maxPx) else { return }
                DispatchQueue.main.async {
                    self?.remoteThumbs.setObject(img, forKey: hit.thumbURL as NSString)
                    if c.token == token { c.image.image = img }
                }
            }
        }
        return c
    }

    func collectionView(_ cv: UICollectionView, didSelectItemAt ip: IndexPath) {
        switch items[ip.item] {
        case .local(let name):
            sendLocal(name)
        case .remote(let hit):
            flash.show("Downloading…")
            TenorSearch.fetch(hit.fullURL) { [weak self] r in
                DispatchQueue.main.async {
                    switch r {
                    case .success(let d): self?.copyImage(d, uti: "com.compuserve.gif", what: "a GIF")
                    case .failure: self?.flash.show("Download failed", color: ToolsStyle.warn)
                    }
                }
            }
        }
    }

    // MARK: preview (animated) with delete / save

    @objc private func longPress(_ g: UILongPressGestureRecognizer) {
        guard g.state == .began, let ip = collection.indexPathForItem(at: g.location(in: collection)) else { return }
        guard case .local(let name) = items[ip.item] else { return }
        closePreview()
        let box = UIView()
        box.backgroundColor = UIColor(white: 0, alpha: 0.85)
        let player = GifPlayerView()
        player.contentMode = .scaleAspectFit
        player.play(url: GifStore.shared.url(name), maxPixel: 360)
        let copy = ToolsButton("Copy", symbol: "doc.on.doc", primary: true) { [weak self] in
            if let d = GifStore.shared.data(name) { self?.copyImage(d, uti: "com.compuserve.gif", what: "a GIF") }
            self?.closePreview()
        }
        let del = ToolsButton("Delete", symbol: "trash") { [weak self] in
            GifStore.shared.delete(name)
            self?.closePreview()
            self?.reload()
        }
        let close = ToolsButton("Close") { [weak self] in self?.closePreview() }
        let row = hstack([close, del, copy])
        let s = UIStackView(arrangedSubviews: [player, row])
        s.axis = .vertical
        s.spacing = 8
        box.addSubview(s)
        s.pinEdges(to: box, UIEdgeInsets(top: 8, left: 12, bottom: 8, right: 12))
        addSubview(box)
        box.pinEdges(to: self)
        preview = box
        host.vibrate("key")
    }

    private func closePreview() { preview?.removeFromSuperview(); preview = nil }
}

/// Collection cell showing one downsampled image.
final class ToolsImageCell: UICollectionViewCell {
    let image = UIImageView()
    var token: UUID?
    override init(frame: CGRect) {
        super.init(frame: frame)
        image.contentMode = .scaleAspectFill
        image.clipsToBounds = true
        image.layer.cornerRadius = 8
        image.backgroundColor = ToolsStyle.surface
        contentView.addSubview(image)
        image.pinEdges(to: contentView)
        isAccessibilityElement = true
        accessibilityTraits = .button
    }
    required init?(coder: NSCoder) { fatalError() }
    override var isHighlighted: Bool { didSet { alpha = isHighlighted ? 0.6 : 1 } }
}

/// Column masonry that scrolls sideways (`GifMasonryMath`), scaled from design units to the
/// collection height.
final class GifMasonryLayout: UICollectionViewLayout {
    private var attrs: [UICollectionViewLayoutAttributes] = []
    private var size: CGSize = .zero

    override func prepare() {
        super.prepare()
        guard let cv = collectionView else { return }
        let n = cv.numberOfSections > 0 ? cv.numberOfItems(inSection: 0) : 0
        let h = cv.bounds.height - cv.adjustedContentInset.top - cv.adjustedContentInset.bottom
        // Fit about two rows of cells: content height in design units ~ 640.
        let u = max(0.1, h / 640)
        let cells = GifMasonryMath.layout(count: n, contentHeight: Double(h / u))
        attrs = cells.map { c in
            let a = UICollectionViewLayoutAttributes(forCellWith: IndexPath(item: c.index, section: 0))
            a.frame = CGRect(x: CGFloat(c.x) * u, y: CGFloat(c.y) * u, width: CGFloat(c.w) * u, height: CGFloat(c.h) * u)
            return a
        }
        size = CGSize(width: CGFloat(GifMasonryMath.contentWidth(cells)) * u, height: h)
    }

    override var collectionViewContentSize: CGSize { size }
    override func layoutAttributesForElements(in rect: CGRect) -> [UICollectionViewLayoutAttributes]? { attrs.filter { $0.frame.intersects(rect) } }
    override func layoutAttributesForItem(at ip: IndexPath) -> UICollectionViewLayoutAttributes? { attrs.indices.contains(ip.item) ? attrs[ip.item] : nil }
    override func shouldInvalidateLayout(forBoundsChange b: CGRect) -> Bool { b.height != collectionView?.bounds.height }
}
#endif
