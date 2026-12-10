#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Sticker grid with category chips, favourites, keyword search and a "Create" tile that
/// opens the editor. Port of `ToolsTabStickers.kt` / `StickerCatalog.kt` / `DefaultStickers.kt`.
/// iOS: tapping a sticker copies a PNG to the pasteboard (Full Access); long-press = favourite / delete.
final class StickersTab: ToolsTabBase, ToolsTab, UICollectionViewDataSource, UICollectionViewDelegateFlowLayout {
    static let id = "sticker"
    static let title = "Stickers"
    static let symbol = "face.smiling.inverse"

    private enum Item { case create, sticker(String), emoji(String) }

    private let search = SearchBarView(placeholder: "Search stickers")
    private let chips = ChipBar()
    private let favToggle = ToolsButton(nil, symbol: "star") {}
    private let flow = UICollectionViewFlowLayout()
    private lazy var collection = UICollectionView(frame: .zero, collectionViewLayout: flow)
    private var all: [String] = []
    private var visibleChips: [StickerCatalog.Chip] = []
    private var chip = StickerCatalog.allId
    private var query = ""
    private var favOnly = false
    private var items: [Item] = []
    private var notice: UIView?
    private static let fallbackEmoji = ["😀", "😂", "🥹", "😍", "😎", "🤔", "😭", "😡", "👍", "👏", "🙏", "🎉", "❤️", "🔥", "✨", "💯"]

    override func build() {
        flow.minimumInteritemSpacing = 6
        flow.minimumLineSpacing = 6
        collection.backgroundColor = .clear
        collection.register(ToolsImageCell.self, forCellWithReuseIdentifier: "s")
        collection.register(EmojiTileCell.self, forCellWithReuseIdentifier: "e")
        collection.dataSource = self
        collection.delegate = self
        collection.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(longPress(_:))))
        search.onTap = { [weak self] in
            guard let self else { return }
            let handed = self.openHostSearch(.stickers, tabId: Self.id, initial: self.query, onQuery: { [weak self] q in
                guard let self else { return }
                self.query = q; self.search.query = q; self.refilter()
                self.host.setKeyboardSearchResults(self.matchingNames().map(Self.resultLabel))
            }, onTap: { [weak self] i in
                guard let self, self.matchingNames().indices.contains(i) else { return }
                self.send(self.matchingNames()[i])
            })
            if handed { return }
            self.showKeyboard(initial: self.query, onChange: { [weak self] q in self?.query = q; self?.search.query = q; self?.refilter() })
        }
        search.onClear = { [weak self] in self?.query = ""; self?.refilter() }
        chips.onSelect = { [weak self] i in
            guard let self, self.visibleChips.indices.contains(i) else { return }
            self.chip = self.visibleChips[i].id
            self.refilter()
        }
        favToggle.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.favOnly.toggle()
            self.favToggle.configuration?.image = UIImage(systemName: self.favOnly ? "star.fill" : "star")
            self.favToggle.accessibilityLabel = self.favOnly ? "Showing favourites" : "Show favourites"
            self.refilter()
        }, for: .primaryActionTriggered)
        favToggle.accessibilityLabel = "Show favourites"
        favToggle.setContentHuggingPriority(.required, for: .horizontal)
        let top = hstack([search, favToggle], fill: false)
        let s = UIStackView(arrangedSubviews: [top, chips, collection])
        s.axis = .vertical
        s.spacing = 4
        addSubview(s)
        s.pinEdges(to: self, UIEdgeInsets(top: 8, left: 8, bottom: 0, right: 8))
    }

    func tabDidAppear() {
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            StickerStore.shared.seedDefaultsIfNeeded()
            DispatchQueue.main.async { self?.reloadAll() }
        }
    }

    func tabWillDisappear() { ThumbnailLoader.shared.purge() }

    private func reloadAll() {
        all = StickerStore.shared.list()
        visibleChips = StickerCatalog.visibleChips(all)
        chip = StickerCatalog.resolveChip(all, requested: chip)
        chips.setTitles(visibleChips.map(\.label))
        chips.selectedIndex = visibleChips.firstIndex { $0.id == chip } ?? 0
        refilter()
    }

    private func matchingNames() -> [String] {
        let favs = Set(StickerStore.shared.favourites())
        return StickerCatalog.filter(all, chip: chip, query: query, favOnly: favOnly, isFav: { favs.contains($0) },
                                     keywords: { StickerStore.keywords($0) })
    }

    /// A sticker's caption in the strip: its first keyword, else a generic name.
    private static func resultLabel(_ name: String) -> String { StickerStore.keywords(name).first ?? "Sticker" }

    private func send(_ name: String) {
        guard let d = StickerStore.shared.data(name) else { return }
        let uti = name.lowercased().hasSuffix(".png") ? "public.png" : (name.lowercased().hasSuffix(".webp") ? "org.webmproject.webp" : "public.jpeg")
        copyImage(d, uti: uti, what: "a sticker")
    }

    private func refilter() {
        let favs = Set(StickerStore.shared.favourites())
        let isFav: (String) -> Bool = { favs.contains($0) }
        var out: [Item] = []
        if StickerCatalog.showCreateTile(chip: chip, query: query, favOnly: favOnly) { out.append(.create) }
        let names = matchingNames()
        out += names.map { .sticker($0) }
        if all.isEmpty {
            out += StickerCatalog.filterFallbackEmoji(Self.fallbackEmoji, chip: chip, query: query, favOnly: favOnly, isFav: isFav).map { .emoji($0) }
        }
        items = out
        collection.reloadData()
        notice?.removeFromSuperview(); notice = nil
        if !out.contains(where: { if case .create = $0 { return false }; return true }) && (favOnly || !query.isEmpty) {
            let n = NoticeView(symbol: favOnly ? "star" : "magnifyingglass",
                               title: favOnly ? "No favourites yet" : "No matching stickers",
                               body: favOnly ? "Long-press a sticker to make it a favourite." : "Search looks at names and keywords.")
            addSubview(n)
            n.translatesAutoresizingMaskIntoConstraints = false
            NSLayoutConstraint.activate([
                n.leadingAnchor.constraint(equalTo: collection.leadingAnchor), n.trailingAnchor.constraint(equalTo: collection.trailingAnchor),
                n.topAnchor.constraint(equalTo: collection.topAnchor), n.bottomAnchor.constraint(equalTo: collection.bottomAnchor),
            ])
            notice = n
        }
    }

    // MARK: collection

    func collectionView(_ cv: UICollectionView, numberOfItemsInSection s: Int) -> Int { items.count }

    func collectionView(_ cv: UICollectionView, layout l: UICollectionViewLayout, sizeForItemAt ip: IndexPath) -> CGSize {
        let w = cv.bounds.width
        let cols = max(4, floor(w / 84))
        let side = floor((w - (cols - 1) * 6) / cols)
        return CGSize(width: side, height: side)
    }

    func collectionView(_ cv: UICollectionView, cellForItemAt ip: IndexPath) -> UICollectionViewCell {
        switch items[ip.item] {
        case .create:
            let c = cv.dequeueReusableCell(withReuseIdentifier: "e", for: ip) as! EmojiTileCell
            c.set(symbol: "plus", label: "Create sticker")
            return c
        case .emoji(let e):
            let c = cv.dequeueReusableCell(withReuseIdentifier: "e", for: ip) as! EmojiTileCell
            c.set(text: e)
            return c
        case .sticker(let name):
            let c = cv.dequeueReusableCell(withReuseIdentifier: "s", for: ip) as! ToolsImageCell
            c.image.contentMode = .scaleAspectFit
            c.image.backgroundColor = .clear
            c.image.image = nil
            let token = UUID()
            c.token = token
            let kw = StickerStore.keywords(name).first
            c.accessibilityLabel = (kw ?? "Sticker") + (StickerStore.shared.isFavourite(name) ? ", favourite" : "")
            let maxPx = max(1, (cv.bounds.width / 4)) * (window?.screen.scale ?? 2)
            ThumbnailLoader.shared.load(StickerStore.shared.url(name), maxPixel: maxPx) { img in if c.token == token { c.image.image = img } }
            return c
        }
    }

    func collectionView(_ cv: UICollectionView, didSelectItemAt ip: IndexPath) {
        switch items[ip.item] {
        case .create: panel?.open(tab: StickerEditorTab.id, suppressNav: false, pinInNav: false)
        case .emoji(let e): host.commitText(e); host.vibrate("key")
        case .sticker(let name): send(name)
        }
    }

    @objc private func longPress(_ g: UILongPressGestureRecognizer) {
        guard g.state == .began, let ip = collection.indexPathForItem(at: g.location(in: collection)),
              case .sticker(let name) = items[ip.item] else { return }
        host.vibrate("key")
        let fav = StickerStore.shared.isFavourite(name)
        let box = UIView()
        box.backgroundColor = UIColor(white: 0, alpha: 0.88)
        let img = UIImageView(image: ThumbnailLoader.downsample(StickerStore.shared.url(name), maxPixel: 300))
        img.contentMode = .scaleAspectFit
        let close = ToolsButton("Close") { [weak box] in box?.removeFromSuperview() }
        let favB = ToolsButton(fav ? "Unfavourite" : "Favourite", symbol: fav ? "star.slash" : "star") { [weak self, weak box] in
            _ = StickerStore.shared.toggleFavourite(name)
            box?.removeFromSuperview()
            self?.refilter()
        }
        let del = ToolsButton("Delete", symbol: "trash") { [weak self, weak box] in
            StickerStore.shared.delete(name)
            box?.removeFromSuperview()
            self?.reloadAll()
        }
        let s = UIStackView(arrangedSubviews: [img, hstack([close, del, favB])])
        s.axis = .vertical
        s.spacing = 8
        box.addSubview(s)
        s.pinEdges(to: box, UIEdgeInsets(top: 8, left: 12, bottom: 8, right: 12))
        addSubview(box)
        box.pinEdges(to: self)
    }
}

/// Tile with big text (emoji) or an SF symbol.
final class EmojiTileCell: UICollectionViewCell {
    private let label = UILabel()
    private let icon = UIImageView()
    override init(frame: CGRect) {
        super.init(frame: frame)
        contentView.backgroundColor = ToolsStyle.surface
        contentView.layer.cornerRadius = 10
        label.textAlignment = .center
        label.adjustsFontSizeToFitWidth = true
        icon.contentMode = .center
        icon.tintColor = ToolsStyle.accent
        icon.preferredSymbolConfiguration = UIImage.SymbolConfiguration(pointSize: 26, weight: .semibold)
        contentView.addSubview(label)
        contentView.addSubview(icon)
        label.pinEdges(to: contentView)
        icon.pinEdges(to: contentView)
        isAccessibilityElement = true
        accessibilityTraits = .button
    }
    required init?(coder: NSCoder) { fatalError() }
    func set(text: String) {
        icon.image = nil
        label.text = text
        label.font = .systemFont(ofSize: 44)
        accessibilityLabel = text
    }
    func set(symbol: String, label l: String) {
        label.text = nil
        icon.image = UIImage(systemName: symbol)
        accessibilityLabel = l
    }
    override var isHighlighted: Bool { didSet { alpha = isHighlighted ? 0.6 : 1 } }
}

/// Sticker maker: a square stage of text / emoji layers. Drag to move; pinch and rotate the
/// selected layer; Save renders a 512 x 512 transparent PNG into `StickerStore`.
/// Port of `StickerEditor.kt` / `StickerEditorMath.kt` (Android's layer handles are replaced
/// by standard iOS pinch / rotation gestures).
final class StickerEditorTab: ToolsTabBase, ToolsTab, UIGestureRecognizerDelegate {
    static let id = ToolsCatalog.stickerEditorId
    static let title = "New sticker"
    static let symbol = "paintbrush.pointed"

    private let stage = UIView()
    private var layers: [UILabel] = []
    private var model: [StickerEditorMath.Layer] = []
    private var selected: Int?
    private var baseScale = 1.0, baseRot = 0.0
    private let emojiGrid = KeyGridView(horizontal: true)

    override func build() {
        stage.backgroundColor = ToolsStyle.surface
        stage.layer.cornerRadius = 12
        stage.clipsToBounds = true
        stage.isAccessibilityElement = false
        let pan = UIPanGestureRecognizer(target: self, action: #selector(pan(_:)))
        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(pinch(_:)))
        let rot = UIRotationGestureRecognizer(target: self, action: #selector(rotate(_:)))
        let tap = UITapGestureRecognizer(target: self, action: #selector(tap(_:)))
        for g in [pan, pinch, rot, tap] as [UIGestureRecognizer] { g.delegate = self; stage.addGestureRecognizer(g) }

        emojiGrid.items = Array((EmojiCatalog.literalCategories.first ?? []).prefix(60))
        emojiGrid.cellSize = CGSize(width: 40, height: 40)
        emojiGrid.onPick = { [weak self] e in self?.addLayer(type: StickerEditorMath.typeEmoji, content: e) }
        emojiGrid.heightAnchor.constraint(equalToConstant: 44).isActive = true

        let text = ToolsButton("Text", symbol: "textformat") { [weak self] in self?.editText(nil) }
        let del = ToolsButton("Remove", symbol: "trash") { [weak self] in self?.removeSelected() }
        let clear = ToolsButton("Clear") { [weak self] in self?.clearAll() }
        let save = ToolsButton("Save", symbol: "checkmark", primary: true) { [weak self] in self?.save() }
        let stageWrap = UIView()
        stageWrap.addSubview(stage)
        stage.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            stage.centerXAnchor.constraint(equalTo: stageWrap.centerXAnchor),
            stage.topAnchor.constraint(equalTo: stageWrap.topAnchor),
            stage.bottomAnchor.constraint(equalTo: stageWrap.bottomAnchor),
            stage.widthAnchor.constraint(equalTo: stage.heightAnchor),
            stage.widthAnchor.constraint(lessThanOrEqualTo: stageWrap.widthAnchor),
        ])
        let s = UIStackView(arrangedSubviews: [stageWrap, emojiGrid, hstack([text, del, clear, save])])
        s.axis = .vertical
        s.spacing = 6
        addSubview(s)
        s.pinEdges(to: self, UIEdgeInsets(top: 8, left: 10, bottom: 8, right: 10))
    }

    func tabDidAppear() {}
    func tabWillDisappear() { hideKeyboard() }

    // MARK: layers

    private func addLayer(type: String, content: String) {
        let c = stage.bounds.width / 2
        let l = StickerEditorMath.Layer(id: UUID().uuidString, type: type, content: content, x: Double(c), y: Double(c))
        model.append(l)
        let v = UILabel()
        v.isUserInteractionEnabled = false
        v.textAlignment = .center
        v.numberOfLines = 0
        layers.append(v)
        stage.addSubview(v)
        apply(model.count - 1)
        select(model.count - 1)
        host.vibrate("key")
    }

    private func apply(_ i: Int) {
        let l = model[i], v = layers[i]
        let side = max(stage.bounds.width, 120)
        if l.type == StickerEditorMath.typeEmoji {
            v.font = .systemFont(ofSize: side * 0.3)
            v.textColor = nil
        } else {
            v.font = .systemFont(ofSize: side * 0.11, weight: .heavy)
            v.textColor = .white
            v.shadowColor = .black
            v.shadowOffset = CGSize(width: 1, height: 1)
        }
        v.text = l.content
        v.transform = .identity
        let fit = v.sizeThatFits(CGSize(width: side * 0.9, height: .greatestFiniteMagnitude))
        let box = StickerEditorMath.boxSize(Double(fit.width), Double(fit.height))
        v.bounds = CGRect(x: 0, y: 0, width: box.x, height: box.y)
        v.center = CGPoint(x: l.x, y: l.y)
        v.transform = CGAffineTransform(rotationAngle: CGFloat(l.r * .pi / 180)).scaledBy(x: CGFloat(l.s), y: CGFloat(l.s))
        v.accessibilityLabel = l.content
    }

    private func select(_ i: Int?) {
        selected = i
        for (j, v) in layers.enumerated() {
            v.layer.borderWidth = j == i ? 1.5 : 0
            v.layer.borderColor = ToolsStyle.accent.cgColor
        }
    }

    private func layerIndex(at p: CGPoint) -> Int? {
        for i in model.indices.reversed() {
            let b = layers[i].bounds
            if StickerEditorMath.hitTest(model[i], boxW: Double(b.width), boxH: Double(b.height), Double(p.x), Double(p.y)) { return i }
        }
        return nil
    }

    private func editText(_ index: Int?) {
        var current = index.map { model[$0].content } ?? ""
        var idx = index
        let change: (String) -> Void = { [weak self] t in
            guard let self else { return }
            current = t
            if let i = idx, self.model.indices.contains(i) {
                self.model[i].content = t
                self.apply(i)
            } else if !t.isEmpty {
                self.addLayer(type: StickerEditorMath.typeText, content: t)
                idx = self.model.count - 1
            }
        }
        let done: () -> Void = { [weak self] in
            if let i = idx, current.trimmingCharacters(in: .whitespaces).isEmpty { self?.remove(i) }
        }
        // The caption is typed on the real board (a `.text` search with a Done chip); the mini keyboard is the fallback.
        if openHostSearch(.text, tabId: Self.id, placeholder: "Sticker text", initial: current,
                          onQuery: change, onDone: { _ in done() }) { return }
        showKeyboard(initial: current, onChange: change, onDone: done)
    }

    private func remove(_ i: Int) {
        guard model.indices.contains(i) else { return }
        layers[i].removeFromSuperview()
        layers.remove(at: i)
        model.remove(at: i)
        select(nil)
    }

    private func removeSelected() { if let i = selected { remove(i) } }
    private func clearAll() { layers.forEach { $0.removeFromSuperview() }; layers = []; model = []; select(nil) }

    // MARK: gestures

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith o: UIGestureRecognizer) -> Bool {
        (g is UIPinchGestureRecognizer || g is UIRotationGestureRecognizer) && (o is UIPinchGestureRecognizer || o is UIRotationGestureRecognizer)
    }

    @objc private func tap(_ g: UITapGestureRecognizer) {
        let p = g.location(in: stage)
        if let i = layerIndex(at: p) {
            if selected == i && model[i].type == StickerEditorMath.typeText { editText(i) } else { select(i) }
        } else { select(nil) }
    }

    @objc private func pan(_ g: UIPanGestureRecognizer) {
        if g.state == .began { select(layerIndex(at: g.location(in: stage)) ?? selected) }
        guard let i = selected else { return }
        let t = g.translation(in: stage)
        model[i].x = min(Double(stage.bounds.width), max(0, model[i].x + Double(t.x)))
        model[i].y = min(Double(stage.bounds.height), max(0, model[i].y + Double(t.y)))
        g.setTranslation(.zero, in: stage)
        layers[i].center = CGPoint(x: model[i].x, y: model[i].y)
    }

    @objc private func pinch(_ g: UIPinchGestureRecognizer) {
        guard let i = selected else { return }
        if g.state == .began { baseScale = model[i].s }
        model[i].s = min(StickerEditorMath.maxScale, max(StickerEditorMath.minScale, baseScale * Double(g.scale)))
        apply(i)
    }

    @objc private func rotate(_ g: UIRotationGestureRecognizer) {
        guard let i = selected else { return }
        if g.state == .began { baseRot = model[i].r }
        model[i].r = (baseRot + Double(g.rotation) * 180 / .pi).rounded()
        apply(i)
    }

    // MARK: export

    private func save() {
        guard !model.isEmpty, stage.bounds.width > 0 else { flash.show("Add some text or an emoji first"); return }
        let sel = selected
        select(nil)
        let out = CGFloat(StickerEditorMath.exportSize)
        let fmt = UIGraphicsImageRendererFormat()
        fmt.scale = 1
        fmt.opaque = false
        let bg = stage.backgroundColor
        stage.backgroundColor = .clear
        let k = out / stage.bounds.width
        let png = UIGraphicsImageRenderer(size: CGSize(width: out, height: out), format: fmt).pngData { ctx in
            ctx.cgContext.scaleBy(x: k, y: k)
            stage.layer.render(in: ctx.cgContext)
        }
        stage.backgroundColor = bg
        select(sel)
        do {
            _ = try StickerStore.shared.add(pngData: png, suggestedName: "sticker")
            clearAll()
            flash.show("Sticker saved", color: ToolsStyle.ok)
            panel?.open(tab: StickersTab.id)
        } catch {
            flash.show("Couldn't save the sticker", color: ToolsStyle.warn)
        }
    }
}
#endif
