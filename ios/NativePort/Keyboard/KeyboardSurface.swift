import ClackpadCore
import UIKit

enum KeyboardKey {
    case character(Character), shift, symbols, moreSymbols, letters
    case space, delete, enter, globe
}

enum NumberLayout: Equatable {
    case off, integer, decimal
}

final class KeyboardSurface: UIView, UIGestureRecognizerDelegate {
    var onKey: ((KeyboardKey) -> Void)?
    var onSuggestion: ((String) -> Void)?
    var onCursorMove: ((Int) -> Void)?
    var onGlide: (([GlidePoint], [Character: GlidePoint]) -> Void)?
    weak var inputModeTarget: UIInputViewController?

    private enum Page { case letters, symbols, moreSymbols, numbers }

    private let stack = UIStackView()
    private let suggestionStrip = UIStackView()
    private let keypad = UIStackView()
    private var suggestionButtons: [UIButton] = []
    private var letterButtons: [Character: UIButton] = [:]
    private var shiftButton: UIButton?
    private var returnButton: UIButton?
    private var page = Page.letters
    private var numberLayout = NumberLayout.off
    private var showsGlobe = false
    private var split = false
    private var uppercase = false
    private var locked = false
    private var returnLabel = "Return"
    private var glidePath: [GlidePoint] = []
    private var cursorTranslation: CGFloat = 0
    private var deleteTimer: Timer?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = UIColor(red: 0.075, green: 0.079, blue: 0.105, alpha: 1)
        stack.axis = .vertical
        stack.spacing = 5
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)
        let safe = safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: safe.leadingAnchor, constant: 4),
            stack.trailingAnchor.constraint(equalTo: safe.trailingAnchor, constant: -4),
            stack.topAnchor.constraint(equalTo: topAnchor, constant: 5),
            stack.bottomAnchor.constraint(equalTo: safe.bottomAnchor, constant: -5),
        ])

        suggestionStrip.distribution = .fillEqually
        suggestionStrip.spacing = 4
        let stripHeight = suggestionStrip.heightAnchor.constraint(equalToConstant: 31)
        stripHeight.priority = UILayoutPriority(999)
        stripHeight.isActive = true
        stack.addArrangedSubview(suggestionStrip)
        for _ in 0..<3 {
            let button = makeButton(title: "", special: true)
            button.addAction(UIAction { [weak self, weak button] _ in
                guard let word = button?.currentTitle, !word.isEmpty else { return }
                self?.onSuggestion?(word)
            }, for: .touchUpInside)
            suggestionStrip.addArrangedSubview(button)
            suggestionButtons.append(button)
        }
        showSuggestions([])

        keypad.axis = .vertical
        keypad.spacing = 4
        keypad.distribution = .fillEqually
        stack.addArrangedSubview(keypad)
        let glide = UIPanGestureRecognizer(target: self, action: #selector(trackGlide(_:)))
        glide.maximumNumberOfTouches = 1
        glide.delegate = self
        keypad.addGestureRecognizer(glide)
    }

    required init?(coder: NSCoder) { nil }

    deinit {
        deleteTimer?.invalidate()
    }

    func configure(numbers: NumberLayout, globe: Bool, wide: Bool, returnLabel: String) {
        let needsRows = keypad.arrangedSubviews.isEmpty || numbers != numberLayout
            || globe != showsGlobe || wide != split
        if numbers != numberLayout { page = numbers == .off ? .letters : .numbers }
        numberLayout = numbers
        showsGlobe = globe
        split = wide
        self.returnLabel = returnLabel
        if needsRows { buildRows() }
        returnButton?.setTitle(returnLabel, for: .normal)
        returnButton?.accessibilityLabel = returnLabel
    }

    func setShift(uppercase: Bool, locked: Bool) {
        guard self.uppercase != uppercase || self.locked != locked else { return }
        self.uppercase = uppercase
        self.locked = locked
        updateShift()
    }

    func showSuggestions(_ words: [String]) {
        for (index, button) in suggestionButtons.enumerated() {
            let word = index < words.count ? words[index] : nil
            button.setTitle(word, for: .normal)
            button.isEnabled = word != nil
            button.isAccessibilityElement = word != nil
            button.alpha = word == nil ? 0 : 1
        }
    }

    func stopRepeatingDelete() {
        deleteTimer?.invalidate()
        deleteTimer = nil
    }

    private func buildRows() {
        stopRepeatingDelete()
        keypad.arrangedSubviews.forEach { $0.removeFromSuperview() }
        letterButtons = [:]
        shiftButton = nil
        returnButton = nil

        switch page {
        case .letters:
            for (index, layout) in KeyboardLayout.lettersRows.enumerated() {
                let keys = characterKeys(layout)
                if index == 2 {
                    addRow([.shift] + keys + [.delete], splitAt: 5)
                } else {
                    addRow(keys, splitAt: 5)
                }
            }
            addRow([.symbols] + globeKey + [.character(","), .space, .character("."), .enter])
        case .symbols, .moreSymbols:
            let rows = page == .symbols ? KeyboardLayout.symbolsRows1 : KeyboardLayout.symbolsRows2
            addRow(characterKeys(rows[0]))
            addRow(characterKeys(rows[1]))
            let additional: [KeyboardKey] = page == .moreSymbols ? [.character("`")] : []
            addRow([.moreSymbols] + characterKeys(rows[2]) + additional + [.delete])
            addRow([.letters] + globeKey + [.space, .enter])
        case .numbers:
            for layout in KeyboardLayout.numericRows.prefix(3) {
                addRow(characterKeys(layout))
            }
            let separator = Locale.current.decimalSeparator?.first ?? "."
            let decimal: [KeyboardKey] = numberLayout == .decimal ? [.character(separator)] : []
            addRow(globeKey + decimal + [.character("0"), .delete, .enter])
        }

        suggestionStrip.isHidden = page == .numbers
        updateShift()
    }

    private var globeKey: [KeyboardKey] { showsGlobe ? [.globe] : [] }

    private func characterKeys(_ layout: [KeyboardLayout.Key]) -> [KeyboardKey] {
        layout.compactMap { $0.label.first.map(KeyboardKey.character) }
    }

    private func addRow(_ keys: [KeyboardKey], splitAt: Int? = nil) {
        let row = UIStackView()
        row.spacing = 4
        row.semanticContentAttribute = .forceLeftToRight
        keypad.addArrangedSubview(row)
        var unit: UIButton?
        for (index, key) in keys.enumerated() {
            if split, index == splitAt {
                let spacer = UIView()
                row.addArrangedSubview(spacer)
                spacer.widthAnchor.constraint(equalTo: row.widthAnchor, multiplier: 0.08).isActive = true
            }
            let button = makeKey(key)
            row.addArrangedSubview(button)
            if case .space = key { continue }
            if let unit {
                button.widthAnchor.constraint(equalTo: unit.widthAnchor).isActive = true
            } else {
                unit = button
            }
        }
        if let space = row.arrangedSubviews.first(where: { $0.accessibilityLabel == "Space" }),
           let unit {
            unit.widthAnchor.constraint(equalTo: space.widthAnchor, multiplier: 0.37).isActive = true
        }
    }

    private func makeKey(_ key: KeyboardKey) -> UIButton {
        let button: UIButton
        switch key {
        case .character(let character):
            button = makeButton(title: String(character), special: false)
            if page == .letters, character.isLetter { letterButtons[character] = button }
        case .shift:
            button = makeButton(title: "⇧", special: true)
            button.accessibilityLabel = "Shift"
            shiftButton = button
        case .symbols:
            button = makeButton(title: "123", special: true)
            button.accessibilityLabel = "Numbers and symbols"
        case .moreSymbols:
            button = makeButton(title: page == .symbols ? "#+=" : "123", special: true)
            button.accessibilityLabel = "Switch symbols page"
        case .letters:
            button = makeButton(title: "ABC", special: true)
            button.accessibilityLabel = "Letters"
        case .space:
            button = makeButton(title: "space", special: true)
            button.accessibilityLabel = "Space"
            button.accessibilityHint = "Drag horizontally to move the cursor"
            let cursor = UIPanGestureRecognizer(target: self, action: #selector(trackCursor(_:)))
            cursor.maximumNumberOfTouches = 1
            button.addGestureRecognizer(cursor)
            button.accessibilityCustomActions = [
                UIAccessibilityCustomAction(name: "Move cursor left") { [weak self] _ in
                    self?.onCursorMove?(-1)
                    return true
                },
                UIAccessibilityCustomAction(name: "Move cursor right") { [weak self] _ in
                    self?.onCursorMove?(1)
                    return true
                },
            ]
        case .delete:
            button = makeButton(title: "⌫", special: true)
            button.accessibilityLabel = "Delete"
            let repeatDelete = UILongPressGestureRecognizer(target: self, action: #selector(repeatDeletion(_:)))
            repeatDelete.minimumPressDuration = 0.38
            button.addGestureRecognizer(repeatDelete)
        case .enter:
            button = makeButton(title: returnLabel, special: true)
            button.accessibilityLabel = returnLabel
            returnButton = button
        case .globe:
            button = makeButton(title: "", special: true)
            button.setImage(UIImage(systemName: "globe"), for: .normal)
            button.tintColor = .white
            button.accessibilityLabel = "Next keyboard"
            button.addTarget(inputModeTarget, action: #selector(UIInputViewController.handleInputModeList(from:with:)), for: .allTouchEvents)
            return button
        }

        button.addAction(UIAction { [weak self] _ in self?.press(key) }, for: .touchUpInside)
        return button
    }

    private func makeButton(title: String, special: Bool) -> UIButton {
        var configuration = UIButton.Configuration.filled()
        configuration.cornerStyle = .medium
        configuration.baseForegroundColor = special
            ? UIColor(red: 0.89, green: 0.85, blue: 1, alpha: 1) : .white
        configuration.baseBackgroundColor = special
            ? UIColor(red: 0.18, green: 0.15, blue: 0.25, alpha: 1)
            : UIColor(red: 0.29, green: 0.30, blue: 0.35, alpha: 1)
        configuration.contentInsets = NSDirectionalEdgeInsets(top: 0, leading: 1, bottom: 0, trailing: 1)
        configuration.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { attributes in
            var adjusted = attributes
            adjusted.font = .monospacedSystemFont(ofSize: special ? 13 : 20, weight: .semibold)
            return adjusted
        }
        let button = UIButton(configuration: configuration)
        button.setTitle(title, for: .normal)
        button.titleLabel?.adjustsFontSizeToFitWidth = true
        button.titleLabel?.minimumScaleFactor = 0.55
        button.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return button
    }

    private func updateShift() {
        for (character, button) in letterButtons {
            button.setTitle(uppercase ? character.uppercased() : String(character), for: .normal)
        }
        shiftButton?.setTitle(locked ? "⇪" : uppercase ? "⬆" : "⇧", for: .normal)
        shiftButton?.accessibilityValue = locked ? "Caps lock" : uppercase ? "On" : "Off"
    }

    private func press(_ key: KeyboardKey) {
        switch key {
        case .symbols:
            page = .symbols
        case .moreSymbols:
            page = page == .symbols ? .moreSymbols : .symbols
        case .letters:
            page = .letters
        default:
            onKey?(key)
            return
        }
        buildRows()
    }

    @objc private func repeatDeletion(_ gesture: UILongPressGestureRecognizer) {
        switch gesture.state {
        case .began:
            onKey?(.delete)
            let timer = Timer(timeInterval: 0.095, repeats: true) { [weak self] _ in
                self?.onKey?(.delete)
            }
            RunLoop.main.add(timer, forMode: .common)
            deleteTimer = timer
        case .ended, .cancelled, .failed:
            stopRepeatingDelete()
        default:
            break
        }
    }

    @objc private func trackCursor(_ gesture: UIPanGestureRecognizer) {
        if gesture.state == .began { cursorTranslation = 0 }
        guard gesture.state == .began || gesture.state == .changed || gesture.state == .ended else { return }
        let distance = gesture.translation(in: self).x - cursorTranslation
        let steps = Int(distance / 13)
        guard steps != 0 else { return }
        cursorTranslation += CGFloat(steps) * 13
        onCursorMove?(steps)
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard page == .letters else { return false }
        let point = touch.location(in: keypad)
        return letterButtons.values.contains {
            $0.bounds.contains($0.convert(point, from: keypad))
        }
    }

    @objc private func trackGlide(_ gesture: UIPanGestureRecognizer) {
        let location = gesture.location(in: keypad)
        let translation = gesture.translation(in: keypad)
        let point = GlidePoint(x: Double(location.x), y: Double(location.y))
        switch gesture.state {
        case .began:
            glidePath = [
                GlidePoint(x: Double(location.x - translation.x), y: Double(location.y - translation.y)),
                point,
            ]
        case .changed:
            if glidePath.count < 256 { glidePath.append(point) }
        case .ended:
            defer { glidePath.removeAll(keepingCapacity: true) }
            guard hypot(translation.x, translation.y) >= 18 || glidePath.count >= 5 else { return }
            let centers = letterButtons.mapValues { button in
                let center = button.convert(CGPoint(x: button.bounds.midX, y: button.bounds.midY), to: keypad)
                return GlidePoint(x: Double(center.x), y: Double(center.y))
            }
            onGlide?(glidePath + [point], centers)
        default:
            glidePath.removeAll(keepingCapacity: true)
        }
    }
}
