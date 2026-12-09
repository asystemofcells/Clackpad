#if canImport(UIKit)
import UIKit
import ImageIO
import ClackpadCore

/// Shared look and small building blocks for the tools panel and its tabs.
/// Colours are the Android panel's (`NativeToolsPanel.kt` / `.cpclip-*` CSS).
enum ToolsStyle {
    static let background = UIColor.black
    static let surface = UIColor(red: 0x16 / 255, green: 0x16 / 255, blue: 0x1F / 255, alpha: 1)      // #16161F
    static let surfaceHi = UIColor(red: 0x24 / 255, green: 0x1F / 255, blue: 0x3D / 255, alpha: 1)    // #241F3D
    static let card = UIColor(red: 0x1B / 255, green: 0x1B / 255, blue: 0x1F / 255, alpha: 1)        // #1B1B1F
    static let stroke = UIColor(white: 1, alpha: 0.10)
    static let text = UIColor(red: 0xF3 / 255, green: 0xF3 / 255, blue: 0xF5 / 255, alpha: 1)
    static let dim = UIColor(red: 0x8E / 255, green: 0x89 / 255, blue: 0xA8 / 255, alpha: 1)          // --dim
    static let accent = UIColor(red: 0x8E / 255, green: 0x7B / 255, blue: 0xFF / 255, alpha: 1)       // #8E7BFF
    static let danger = UIColor(red: 0xE5 / 255, green: 0x48 / 255, blue: 0x4D / 255, alpha: 1)
    static let warn = UIColor(red: 0xFF / 255, green: 0xA4 / 255, blue: 0x3D / 255, alpha: 1)
    static let ok = UIColor(red: 0x7F / 255, green: 0xD6 / 255, blue: 0xA0 / 255, alpha: 1)
    static let recDot = UIColor(red: 0xFF / 255, green: 0x6B / 255, blue: 0x6B / 255, alpha: 1)

    static func font(_ size: CGFloat, _ weight: UIFont.Weight = .regular) -> UIFont {
        UIFontMetrics(forTextStyle: .body).scaledFont(for: .systemFont(ofSize: size, weight: weight), maximumPointSize: size * 1.3)
    }

    static func hex(_ s: String) -> UIColor {
        var v: UInt64 = 0
        Scanner(string: s.replacingOccurrences(of: "#", with: "")).scanHexInt64(&v)
        return UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: 1)
    }
}

/// A rounded button running a closure. 44 pt minimum touch target.
final class ToolsButton: UIButton {
    private var handler: (() -> Void)?
    var primary = false { didSet { restyle() } }
    var selectedLook = false { didSet { restyle() } }

    convenience init(_ title: String?, symbol: String? = nil, primary: Bool = false, action: @escaping () -> Void) {
        self.init(type: .system)
        self.primary = primary
        handler = action
        var c = UIButton.Configuration.filled()
        c.title = title
        if let symbol { c.image = UIImage(systemName: symbol); c.imagePadding = title == nil ? 0 : 6 }
        c.cornerStyle = .medium
        c.contentInsets = NSDirectionalEdgeInsets(top: 8, leading: 12, bottom: 8, trailing: 12)
        c.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { a in
            var a = a; a.font = ToolsStyle.font(15, .semibold); return a
        }
        configuration = c
        accessibilityLabel = title ?? symbol
        addAction(UIAction { [weak self] _ in self?.handler?() }, for: .touchUpInside)
        restyle()
        heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
    }

    func setTitle(_ t: String) { configuration?.title = t; accessibilityLabel = t }

    private func restyle() {
        configuration?.baseBackgroundColor = primary ? ToolsStyle.accent : (selectedLook ? ToolsStyle.surfaceHi : ToolsStyle.surface)
        configuration?.baseForegroundColor = primary ? .white : (selectedLook ? .white : ToolsStyle.text)
        layer.borderWidth = selectedLook && !primary ? 1 : 0
        layer.borderColor = ToolsStyle.accent.cgColor
        layer.cornerRadius = 10
        accessibilityTraits = selectedLook ? [.button, .selected] : .button
    }
}

/// A horizontally scrolling row of choose-one chips.
final class ChipBar: UIView {
    private let scroll = UIScrollView()
    private let stack = UIStackView()
    private(set) var buttons: [ToolsButton] = []
    var onSelect: ((Int) -> Void)?
    var selectedIndex = 0 { didSet { refresh() } }

    init(_ titles: [String] = []) {
        super.init(frame: .zero)
        scroll.showsHorizontalScrollIndicator = false
        stack.axis = .horizontal
        stack.spacing = 8
        scroll.translatesAutoresizingMaskIntoConstraints = false
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(scroll)
        scroll.addSubview(stack)
        NSLayoutConstraint.activate([
            scroll.leadingAnchor.constraint(equalTo: leadingAnchor), scroll.trailingAnchor.constraint(equalTo: trailingAnchor),
            scroll.topAnchor.constraint(equalTo: topAnchor), scroll.bottomAnchor.constraint(equalTo: bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor, constant: 10),
            stack.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor, constant: -10),
            stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            stack.heightAnchor.constraint(equalTo: scroll.frameLayoutGuide.heightAnchor),
            heightAnchor.constraint(equalToConstant: 48),
        ])
        setTitles(titles)
    }
    required init?(coder: NSCoder) { fatalError() }

    func setTitles(_ titles: [String]) {
        buttons.forEach { $0.removeFromSuperview() }
        buttons = titles.enumerated().map { i, t in
            ToolsButton(t) { [weak self] in self?.selectedIndex = i; self?.onSelect?(i) }
        }
        buttons.forEach(stack.addArrangedSubview)
        if selectedIndex >= titles.count { selectedIndex = 0 }
        refresh()
    }

    private func refresh() { for (i, b) in buttons.enumerated() { b.selectedLook = i == selectedIndex } }
}

/// A compact on-panel key grid for search / short text entry (`MiniKeyboard`). A keyboard
/// extension cannot type into its own text fields, so tabs that need text draw this.
final class MiniKeyboardView: UIView {
    var text = "" { didSet { onChange?(text) } }
    var onChange: ((String) -> Void)?
    var onDone: (() -> Void)?
    private var digits = false
    private var shift = false
    private let rows = UIStackView()

    init() {
        super.init(frame: .zero)
        backgroundColor = ToolsStyle.surface
        layer.cornerRadius = 12
        rows.axis = .vertical
        rows.spacing = 4
        rows.distribution = .fillEqually
        rows.translatesAutoresizingMaskIntoConstraints = false
        addSubview(rows)
        NSLayoutConstraint.activate([
            rows.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 4), rows.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            rows.topAnchor.constraint(equalTo: topAnchor, constant: 4), rows.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),
        ])
        rebuild()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func rebuild() {
        rows.arrangedSubviews.forEach { $0.removeFromSuperview() }
        let set = digits ? MiniKeyboard.digits : MiniKeyboard.letters
        for (i, r) in set.enumerated() {
            let row = UIStackView()
            row.spacing = 4
            row.distribution = .fillEqually
            if i == 2 { row.addArrangedSubview(key(digits ? "#+" : "\u{21E7}", special: true) { [weak self] in self?.shift.toggle(); self?.rebuild() }) }
            for k in r { row.addArrangedSubview(key(shift && !digits ? k.uppercased() : k) { [weak self] in self?.type(k) }) }
            if i == 2 { row.addArrangedSubview(key("\u{232B}", special: true) { [weak self] in self?.type("\u{232B}") }) }
            rows.addArrangedSubview(row)
        }
        let bottom = UIStackView()
        bottom.spacing = 4
        bottom.addArrangedSubview(key(digits ? "ABC" : "123", special: true) { [weak self] in self?.digits.toggle(); self?.rebuild() })
        let space = key("space") { [weak self] in self?.type("space") }
        bottom.addArrangedSubview(space)
        bottom.addArrangedSubview(key("Done", special: true) { [weak self] in self?.onDone?() })
        space.widthAnchor.constraint(equalTo: bottom.widthAnchor, multiplier: 0.5).isActive = true
        rows.addArrangedSubview(bottom)
    }

    private func type(_ k: String) {
        text = MiniKeyboard.apply(k, to: text, shift: shift)
        if shift && k.count == 1 { shift = false; rebuild() }
        UIDevice.current.playInputClick()
    }

    private func key(_ title: String, special: Bool = false, _ action: @escaping () -> Void) -> UIButton {
        let b = UIButton(type: .system)
        b.setTitle(title, for: .normal)
        b.titleLabel?.font = ToolsStyle.font(special ? 13 : 17, .medium)
        b.setTitleColor(ToolsStyle.text, for: .normal)
        b.backgroundColor = special ? ToolsStyle.surfaceHi : UIColor(white: 1, alpha: 0.08)
        b.layer.cornerRadius = 6
        b.accessibilityLabel = title == "\u{232B}" ? "Delete" : title
        b.addAction(UIAction { _ in action() }, for: .touchUpInside)
        return b
    }
}

/// A tappable search "field": shows the query (or a placeholder) and toggles a `MiniKeyboardView`
/// hosted by the owning tab.
final class SearchBarView: UIView {
    let label = UILabel()
    private let icon = UIImageView(image: UIImage(systemName: "magnifyingglass"))
    private let clear = UIButton(type: .system)
    var placeholder = "Search" { didSet { refresh() } }
    var query = "" { didSet { refresh() } }
    var onTap: (() -> Void)?
    var onClear: (() -> Void)?

    init(placeholder: String) {
        super.init(frame: .zero)
        self.placeholder = placeholder
        backgroundColor = ToolsStyle.surface
        layer.cornerRadius = 10
        icon.tintColor = ToolsStyle.dim
        clear.setImage(UIImage(systemName: "xmark.circle.fill"), for: .normal)
        clear.tintColor = ToolsStyle.dim
        clear.accessibilityLabel = "Clear search"
        clear.addAction(UIAction { [weak self] _ in self?.query = ""; self?.onClear?() }, for: .touchUpInside)
        label.font = ToolsStyle.font(15)
        let s = UIStackView(arrangedSubviews: [icon, label, clear])
        s.spacing = 8
        s.alignment = .center
        s.translatesAutoresizingMaskIntoConstraints = false
        addSubview(s)
        NSLayoutConstraint.activate([
            s.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10), s.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -6),
            s.topAnchor.constraint(equalTo: topAnchor), s.bottomAnchor.constraint(equalTo: bottomAnchor),
            heightAnchor.constraint(equalToConstant: 40), clear.widthAnchor.constraint(equalToConstant: 36),
        ])
        isAccessibilityElement = true
        accessibilityTraits = .searchField
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
        refresh()
    }
    required init?(coder: NSCoder) { fatalError() }

    @objc private func tapped() { onTap?() }

    private func refresh() {
        label.text = query.isEmpty ? placeholder : query
        label.textColor = query.isEmpty ? ToolsStyle.dim : ToolsStyle.text
        clear.isHidden = query.isEmpty
        accessibilityLabel = placeholder
        accessibilityValue = query
    }
}

/// Icon + title + body + optional button. Empty states and Full Access / iOS-limit notices.
final class NoticeView: UIView {
    init(symbol: String, title: String, body: String, actionTitle: String? = nil, action: (() -> Void)? = nil) {
        super.init(frame: .zero)
        let img = UIImageView(image: UIImage(systemName: symbol))
        img.tintColor = ToolsStyle.accent
        img.contentMode = .scaleAspectFit
        img.heightAnchor.constraint(equalToConstant: 30).isActive = true
        let t = UILabel()
        t.text = title
        t.font = ToolsStyle.font(17, .semibold)
        t.textColor = ToolsStyle.text
        t.textAlignment = .center
        t.numberOfLines = 0
        let b = UILabel()
        b.text = body
        b.font = ToolsStyle.font(14)
        b.textColor = ToolsStyle.dim
        b.textAlignment = .center
        b.numberOfLines = 0
        let s = UIStackView(arrangedSubviews: [img, t, b])
        s.axis = .vertical
        s.spacing = 6
        s.alignment = .center
        if let actionTitle, let action { s.addArrangedSubview(ToolsButton(actionTitle, primary: true, action: action)) }
        s.translatesAutoresizingMaskIntoConstraints = false
        addSubview(s)
        NSLayoutConstraint.activate([
            s.centerYAnchor.constraint(equalTo: centerYAnchor),
            s.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 20), s.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -20),
            s.topAnchor.constraint(greaterThanOrEqualTo: topAnchor, constant: 4),
        ])
        isAccessibilityElement = false
    }
    required init?(coder: NSCoder) { fatalError() }

    /// The standard "needs Full Access" notice for image tabs.
    static func fullAccess(what: String, host: ToolsHost) -> NoticeView {
        NoticeView(symbol: "lock.open",
                   title: "Turn on Allow Full Access",
                   body: "iOS keyboards can't put \(what) straight into a message. Clackpad copies it for you to paste, and copying needs Full Access: Settings › General › Keyboard › Keyboards › Clackpad › Allow Full Access.",
                   actionTitle: "Open Clackpad", action: { host.openApp("settings/fullaccess") })
    }
}

/// Small transient message at the bottom of a tab ("Copied — tap and hold the message box to paste").
final class FlashLabel: UILabel {
    private var hideWork: DispatchWorkItem?
    init() {
        super.init(frame: .zero)
        font = ToolsStyle.font(14, .medium)
        textColor = .white
        backgroundColor = ToolsStyle.surfaceHi
        textAlignment = .center
        numberOfLines = 2
        layer.cornerRadius = 10
        layer.masksToBounds = true
        alpha = 0
        isUserInteractionEnabled = false
    }
    required init?(coder: NSCoder) { fatalError() }

    override var intrinsicContentSize: CGSize {
        let s = super.intrinsicContentSize
        return CGSize(width: s.width + 24, height: s.height + 14)
    }

    func show(_ msg: String, color: UIColor = .white) {
        text = msg
        textColor = color
        superview?.bringSubviewToFront(self)
        UIAccessibility.post(notification: .announcement, argument: msg)
        hideWork?.cancel()
        UIView.animate(withDuration: 0.15) { self.alpha = 1 }
        let w = DispatchWorkItem { [weak self] in UIView.animate(withDuration: 0.3) { self?.alpha = 0 } }
        hideWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.4, execute: w)
    }

    /// Pins a flash label to the bottom centre of `view`.
    static func attach(to view: UIView) -> FlashLabel {
        let f = FlashLabel()
        f.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(f)
        NSLayoutConstraint.activate([
            f.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            f.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -10),
            f.widthAnchor.constraint(lessThanOrEqualTo: view.widthAnchor, constant: -24),
        ])
        return f
    }
}

/// Downsampled thumbnails via ImageIO (never decodes the full image; GIFs give their first
/// frame). Memory-bounded cache; decoding off the main thread.
final class ThumbnailLoader {
    static let shared = ThumbnailLoader()
    private let cache = NSCache<NSString, UIImage>()
    private let queue = DispatchQueue(label: "clackpad.thumbs", qos: .userInitiated, attributes: .concurrent)

    init() { cache.totalCostLimit = 12 * 1024 * 1024 }

    static func downsample(_ url: URL, maxPixel: CGFloat) -> UIImage? {
        let opts = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let src = CGImageSourceCreateWithURL(url as CFURL, opts) else { return nil }
        return downsample(src, maxPixel: maxPixel)
    }

    static func downsample(_ data: Data, maxPixel: CGFloat) -> UIImage? {
        guard let src = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        return downsample(src, maxPixel: maxPixel)
    }

    private static func downsample(_ src: CGImageSource, maxPixel: CGFloat) -> UIImage? {
        let o = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceShouldCacheImmediately: true,
                 kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: max(1, maxPixel)] as CFDictionary
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, o) else { return nil }
        return UIImage(cgImage: cg)
    }

    func load(_ url: URL, maxPixel: CGFloat, completion: @escaping (UIImage?) -> Void) {
        let key = "\(url.path)#\(Int(maxPixel))" as NSString
        if let hit = cache.object(forKey: key) { completion(hit); return }
        queue.async { [weak self] in
            let img = ThumbnailLoader.downsample(url, maxPixel: maxPixel)
            if let img { self?.cache.setObject(img, forKey: key, cost: Int(img.size.width * img.size.height * img.scale * img.scale * 4)) }
            DispatchQueue.main.async { completion(img) }
        }
    }

    func purge() { cache.removeAllObjects() }
}

/// Plays one GIF with ImageIO (only the selected GIF animates; the grid shows still
/// thumbnails). Frames are decoded one at a time, downsampled, never all held in memory:
/// a keyboard extension has a small memory budget.
final class GifPlayerView: UIImageView {
    private var source: CGImageSource?
    private var delays: [Double] = []
    private var maxPixel: CGFloat = 240
    private var link: CADisplayLink?
    private var index = 0
    private var elapsed: Double = 0
    private var last: CFTimeInterval = 0

    func play(url: URL, maxPixel: CGFloat) {
        stop()
        self.maxPixel = maxPixel
        guard let src = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary) else { return }
        source = src
        let n = CGImageSourceGetCount(src)
        delays = (0..<n).map { i in
            guard let p = CGImageSourceCopyPropertiesAtIndex(src, i, nil) as? [CFString: Any],
                  let g = p[kCGImagePropertyGIFDictionary] as? [CFString: Any] else { return 0.1 }
            let d = (g[kCGImagePropertyGIFUnclampedDelayTime] as? Double) ?? (g[kCGImagePropertyGIFDelayTime] as? Double) ?? 0.1
            return d < 0.02 ? 0.1 : d
        }
        index = 0
        image = frame(0)
        if window != nil { startLink() }
    }

    /// CADisplayLink retains its target, so the link only exists while on screen.
    private func startLink() {
        guard link == nil, delays.count > 1, !UIAccessibility.isReduceMotionEnabled else { return }
        let l = CADisplayLink(target: self, selector: #selector(tick(_:)))
        l.preferredFramesPerSecond = 30
        l.add(to: .main, forMode: .common)
        link = l
        last = 0
    }

    private func frame(_ i: Int) -> UIImage? {
        guard let src = source else { return nil }
        let o = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceShouldCacheImmediately: true,
                 kCGImageSourceThumbnailMaxPixelSize: maxPixel] as CFDictionary
        return CGImageSourceCreateThumbnailAtIndex(src, i, o).map { UIImage(cgImage: $0) }
    }

    @objc private func tick(_ l: CADisplayLink) {
        if last == 0 { last = l.timestamp; return }
        elapsed += l.timestamp - last
        last = l.timestamp
        guard !delays.isEmpty else { return }
        var advanced = false
        while elapsed >= delays[index] {
            elapsed -= delays[index]
            index = (index + 1) % delays.count
            advanced = true
        }
        if advanced, let f = frame(index) { image = f }
    }

    func stop() {
        link?.invalidate(); link = nil
        source = nil; delays = []; last = 0; elapsed = 0
    }

    override func willMove(toWindow newWindow: UIWindow?) {
        super.willMove(toWindow: newWindow)
        if newWindow == nil { link?.invalidate(); link = nil } else { startLink() }
    }

    deinit { link?.invalidate() }
}

extension UIView {
    /// Pins to the superview's edges with insets.
    func pinEdges(to v: UIView, _ inset: UIEdgeInsets = .zero) {
        translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            leadingAnchor.constraint(equalTo: v.leadingAnchor, constant: inset.left),
            trailingAnchor.constraint(equalTo: v.trailingAnchor, constant: -inset.right),
            topAnchor.constraint(equalTo: v.topAnchor, constant: inset.top),
            bottomAnchor.constraint(equalTo: v.bottomAnchor, constant: -inset.bottom),
        ])
    }
}

/// Section header label.
func toolsHeader(_ text: String) -> UILabel {
    let l = UILabel()
    l.text = text.uppercased()
    l.font = ToolsStyle.font(12, .semibold)
    l.textColor = ToolsStyle.dim
    l.accessibilityTraits = .header
    return l
}

/// Tabs that accept an argument from the opener (Define: the held word).
public protocol ToolsTabArgumentReceiving: AnyObject {
    func receive(argument: String)
}

/// Tabs that want to know the panel they live in (to switch tab or close).
protocol ToolsPanelAware: AnyObject {
    var panel: ToolsPanelView? { get set }
}
#endif
