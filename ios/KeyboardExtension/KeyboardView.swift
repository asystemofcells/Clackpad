import UIKit
import ClackpadCore

protocol KeyboardViewDelegate: AnyObject {
    func keyboardView(_ view: KeyboardView, didTapCharacter ch: Character)
    func keyboardView(_ view: KeyboardView, didTapWordBoundary breaker: Character)
    func keyboardViewDidTapBackspace(_ view: KeyboardView)
    func keyboardView(_ view: KeyboardView, didFinishGlide path: [GlidePoint], keyCenters: [Character: GlidePoint])
    func keyboardView(_ view: KeyboardView, didTapSuggestion word: String)
}

/// Renders the keyboard surface (suggestion bar + key rows) and turns touches
/// into calls on `KeyboardViewDelegate`. Built from plain `UIButton`s in
/// `UIStackView`s rather than custom Core Graphics drawing — simpler to get
/// right without Android Clackpad's decade of skin/colourway/key-shape
/// customisation, which is out of scope for this core-typing port (see
/// `ios/README.md`).
final class KeyboardView: UIView {
    private enum Layer { case letters, symbols1, symbols2, numeric }

    weak var delegate: KeyboardViewDelegate?

    private let suggestionStack = UIStackView()
    private let rowsStack = UIStackView()
    private var isShifted = false
    private var layer: Layer = .letters
    private var letterButtons: [Character: UIButton] = [:]

    /// Live-tracked glide path, recorded while a pan gesture is over the
    /// letters layer. Cleared at gesture end regardless of outcome.
    private var glidePath: [GlidePoint] = []
    private var isGliding = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        setUp()
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        setUp()
    }

    private func setUp() {
        backgroundColor = .secondarySystemBackground

        suggestionStack.axis = .horizontal
        suggestionStack.distribution = .fillEqually
        suggestionStack.spacing = 4
        suggestionStack.translatesAutoresizingMaskIntoConstraints = false

        rowsStack.axis = .vertical
        rowsStack.distribution = .fillEqually
        rowsStack.spacing = 6
        rowsStack.translatesAutoresizingMaskIntoConstraints = false

        addSubview(suggestionStack)
        addSubview(rowsStack)
        NSLayoutConstraint.activate([
            suggestionStack.topAnchor.constraint(equalTo: topAnchor, constant: 4),
            suggestionStack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 4),
            suggestionStack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            suggestionStack.heightAnchor.constraint(equalToConstant: 36),

            rowsStack.topAnchor.constraint(equalTo: suggestionStack.bottomAnchor, constant: 4),
            rowsStack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 4),
            rowsStack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -4),
            rowsStack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),
        ])

        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.maximumNumberOfTouches = 1
        addGestureRecognizer(pan)

        rebuildRows()
    }

    func setSuggestions(_ words: [String]) {
        suggestionStack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        for word in words {
            let button = UIButton(type: .system)
            button.setTitle(word, for: .normal)
            button.addAction(UIAction { [weak self] _ in
                guard let self else { return }
                self.delegate?.keyboardView(self, didTapSuggestion: word)
            }, for: .touchUpInside)
            suggestionStack.addArrangedSubview(button)
        }
    }

    func setLayer(numeric: Bool) {
        layer = numeric ? .numeric : .letters
        rebuildRows()
    }

    // MARK: - Layout construction

    private func rebuildRows() {
        rowsStack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        letterButtons.removeAll()

        switch layer {
        case .letters:
            for row in KeyboardLayout.lettersRows {
                rowsStack.addArrangedSubview(makeCharacterRow(row, isLetters: true))
            }
            rowsStack.addArrangedSubview(makeBottomRow())
        case .symbols1:
            for row in KeyboardLayout.symbolsRows1 {
                rowsStack.addArrangedSubview(makeCharacterRow(row, isLetters: false))
            }
            rowsStack.addArrangedSubview(makeBottomRow())
        case .symbols2:
            for row in KeyboardLayout.symbolsRows2 {
                rowsStack.addArrangedSubview(makeCharacterRow(row, isLetters: false))
            }
            rowsStack.addArrangedSubview(makeBottomRow())
        case .numeric:
            for row in KeyboardLayout.numericRows {
                rowsStack.addArrangedSubview(makeCharacterRow(row, isLetters: false))
            }
        }
    }

    private func makeCharacterRow(_ keys: [KeyboardLayout.Key], isLetters: Bool) -> UIStackView {
        let row = UIStackView()
        row.axis = .horizontal
        row.distribution = .fillEqually
        row.spacing = 4
        for key in keys {
            let label = isLetters && isShifted ? key.label.uppercased() : key.label
            let button = makeKeyButton(title: label)
            if isLetters, let ch = label.first {
                letterButtons[Character(label.lowercased())] = button
                button.addAction(UIAction { [weak self] _ in
                    guard let self else { return }
                    self.delegate?.keyboardView(self, didTapCharacter: ch)
                    // Standard shift-for-one-letter behaviour (not caps lock).
                    if self.isShifted {
                        self.isShifted = false
                        self.rebuildRows()
                    }
                }, for: .touchUpInside)
            } else if let ch = key.label.first {
                button.addAction(UIAction { [weak self] _ in
                    guard let self else { return }
                    if ch == "." || ch == "," || ch == "!" || ch == "?" {
                        self.delegate?.keyboardView(self, didTapWordBoundary: ch)
                    } else {
                        self.delegate?.keyboardView(self, didTapCharacter: ch)
                    }
                }, for: .touchUpInside)
            }
            row.addArrangedSubview(button)
        }
        return row
    }

    private func makeBottomRow() -> UIStackView {
        let row = UIStackView()
        row.axis = .horizontal
        row.distribution = .fill
        row.spacing = 4

        let shift = makeKeyButton(title: "⇧")
        shift.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.isShifted.toggle()
            self.rebuildRows()
        }, for: .touchUpInside)

        let symbols = makeKeyButton(title: layer == .letters ? "123" : "ABC")
        symbols.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.layer = (self.layer == .letters) ? .symbols1 : .letters
            self.rebuildRows()
        }, for: .touchUpInside)

        let space = makeKeyButton(title: "space")
        space.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.delegate?.keyboardView(self, didTapWordBoundary: " ")
        }, for: .touchUpInside)

        let backspace = makeKeyButton(title: "⌫")
        backspace.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.delegate?.keyboardViewDidTapBackspace(self)
        }, for: .touchUpInside)

        let returnKey = makeKeyButton(title: "return")
        returnKey.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.delegate?.keyboardView(self, didTapWordBoundary: "\n")
        }, for: .touchUpInside)

        [shift, symbols, space, backspace, returnKey].forEach { row.addArrangedSubview($0) }
        space.widthAnchor.constraint(greaterThanOrEqualTo: shift.widthAnchor, multiplier: 3).isActive = true
        return row
    }

    private func makeKeyButton(title: String) -> UIButton {
        let button = UIButton(type: .system)
        button.setTitle(title, for: .normal)
        button.backgroundColor = .systemBackground
        button.layer.cornerRadius = 6
        return button
    }

    // MARK: - Glide typing

    /// Only armed while the letters layer is showing — swiping across
    /// symbols/numeric keys just drags between discrete taps, as on most
    /// keyboards.
    @objc private func handlePan(_ gesture: UIPanGestureRecognizer) {
        guard layer == .letters else { return }
        let point = gesture.location(in: self)
        switch gesture.state {
        case .began:
            isGliding = true
            glidePath = [GlidePoint(x: point.x, y: point.y)]
        case .changed:
            guard isGliding else { return }
            glidePath.append(GlidePoint(x: point.x, y: point.y))
        case .ended:
            guard isGliding else { return }
            glidePath.append(GlidePoint(x: point.x, y: point.y))
            isGliding = false
            if glidePath.count >= 6 { // short drags are taps, not glides
                delegate?.keyboardView(self, didFinishGlide: glidePath, keyCenters: currentKeyCenters())
            }
            glidePath = []
        default:
            isGliding = false
            glidePath = []
        }
    }

    private func currentKeyCenters() -> [Character: GlidePoint] {
        var centers: [Character: GlidePoint] = [:]
        for (ch, button) in letterButtons {
            let frame = button.convert(button.bounds, to: self)
            centers[ch] = GlidePoint(x: frame.midX, y: frame.midY)
        }
        return centers
    }
}
