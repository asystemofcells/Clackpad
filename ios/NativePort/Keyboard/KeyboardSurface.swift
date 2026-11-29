import ClackpadCore
import UIKit

enum KeyboardKey: Equatable {
    case character(Character), shift, symbols, moreSymbols, letters
    case space, delete, enter, globe, emojiPage
    case literal(Character), layer(StudioKeymap.LayerCommand), inert(String)
}

enum NumberLayout: Equatable {
    case off, integer, decimal
}

final class KeyboardSurface: UIView, UIGestureRecognizerDelegate {
    var onKey: ((KeyboardKey) -> Void)?
    var onSuggestion: ((String) -> Void)?
    var onCursorMove: ((Int) -> Void)?
    var onGlide: (([GlidePoint], [Character: GlidePoint]) -> Void)?
    var onLanguage: ((KeyboardLexicon.Language) -> Void)?
    var onPaste: ((String) -> Void)?
    var onShortcut: ((String) -> Void)?
    var onLearnWords: ((Bool) -> Void)?
    var onMeasureActivity: ((Bool) -> Void)?
    var onClearLearnedWords: (() -> Void)?
    var onClearActivity: (() -> Void)?
    var onSpacePull: ((SpacePull) -> Void)?
    var onPhrases: ((Bool) -> Void)?
    var onLearningScope: ((LearningScope) -> Void)?
    var onPauseLearning: (() -> Void)?
    var onMoveWord: ((Int) -> Void)?
    var activitySummary: (() -> [KeyboardActivity.Day])?
    weak var inputModeTarget: UIInputViewController?

    private enum Page { case letters, symbols, moreSymbols, numbers, emoji, clipboard, activity, toolsPanel, learning }
    private var learnsWords = false
    private var learnsPhrases = false
    private var learningScope = LearningScope.general
    private var learningPaused = false
    private var resetChoice: String?
    private var measuresActivity = false

    private let stack = UIStackView()
    private let suggestionStrip = UIStackView()
    private let keypad = UIStackView()
    private let tools = UIStackView()
    private let emojiGroups: [(label: String, symbols: String)] = [
        ("Smileys", "😀😃😄😁😆😂🤣😊🥰😍🤩😘😎🤔😴😢😭😡"),
        ("Hands", "👋🤚✋👌✌️🤞🤟🤘🤙👈👉👍👎👏🙌🫶🙏💪"),
        ("Nature", "🐶🐱🐭🐹🐰🦊🐻🐼🐯🦁🐸🐵🌻🌷🌿🌵🌈⭐"),
        ("Food", "🍎🍊🍋🍉🍇🍓🫐🥑🍔🍕🌮🍜🍣🍦🍪🎂☕🍵"),
        ("Travel", "🚗🚕🚌🚆🚲✈️🚀🚢🗺️🏖️🏔️🏙️🌅🎡🏠⛺"),
        ("Symbols", "❤️🧡💛💚💙💜🖤🤍💔✨🔥✅❌⚠️💯🎉🔔🎵"),
    ]
    private let accents: [Character: String] = [
        "a": "àáâãäåāăąæ", "c": "çćč", "d": "ďđ",
        "e": "èéêëēěę", "g": "ğ", "i": "ìíîïīı",
        "l": "ł", "n": "ñńň", "o": "òóôõöøōőœ",
        "r": "ř", "s": "ßśšş", "t": "ťț", "u": "ùúûüūůű", "y": "ýÿ", "z": "źżž"
    ]
    private static let cornerRows = ["1234567890", "@#$_&-+()/", "*\"'!:;?"]
    private static let androidSymbols = ["@#$&-+=()/", "*\"'!?:;%~", "^|[]{}\\"]
    private static let symbolAlternates: [Character: Character] = [
        "-": "_", "/": "\\", "\\": "/", "(": "[", ")": "]", "[": "(", "]": ")",
        "{": "<", "}": ">", "\"": "`", "'": "`", "$": "€", "@": "&", "+": "±",
        "=": "≈", "%": "‰", "^": "°", "*": "×", "~": "¬", "|": "¦", "!": "¡",
        "?": "¿", ":": "÷", ";": "…", "#": "№"
    ]
    private var emojiGroup = 0
    private var language = KeyboardLexicon.Language.off
    private var studioProfile: StudioKeyboardProfile?
    private var studioKeymap: StudioKeymap?
    private var customGrid: [[String]]?
    private var layers = StudioLayerState()
    private var momentaryKeys: [(UIButton, StudioKeymap.LayerCommand)] = []
    private var pendingHold: StudioKeymap.LayerCommand?
    private lazy var holdRecognizer = UILongPressGestureRecognizer(target: self, action: #selector(holdLayer(_:)))
    private lazy var multiFinger = MultiFingerRecognizer(target: self, action: #selector(trackMultiFinger(_:)))
    private var accentColor: UIColor { Self.color(studioProfile?.accentColor) ?? appearances.accent }
    private var skin: KeyboardSkin { KeyboardSkin(caseColor: studioProfile?.caseColor, style: studioProfile?.keyStyle) }
    private var letterLayout = UserDefaults.standard.string(forKey: "layout")
        .flatMap(LetterLayout.init(rawValue:)) ?? .qwerty
    private var appearances = UserDefaults.standard.string(forKey: "keyAppearance")
        .flatMap(KeyAppearance.init(rawValue:)) ?? .graphite
    private var suggestionButtons: [UIButton] = []
    private var letterButtons: [Character: UIButton] = [:]
    private var shiftButtons: [UIButton] = []
    private var returnButtons: [UIButton] = []
    private var page = Page.letters
    private var numberLayout = NumberLayout.off
    private var showsGlobe = false
    private var split = false
    private var uppercase = false
    private var locked = false
    private var returnLabel = "Return"
    private var glidePath: [GlidePoint] = []
    private let glideTrail = CAShapeLayer()
    private var cursorTranslation: CGFloat = 0
    private var deleteTimer: Timer?

    private enum LetterLayout: String, CaseIterable {
        case qwerty, qwertz, azerty, dvorak, colemak

        var rows: [String] {
            switch self {
            case .qwerty: return ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
            case .qwertz: return ["qwertzuiop", "asdfghjkl", "yxcvbnm"]
            case .azerty: return ["azertyuiop", "qsdfghjkl", "wxcvbnm"]
            case .dvorak: return ["pyfgcrlwvz", "aoeuidhtn", "qjkxbms"]
            case .colemak: return ["qwfpgjluyo", "arstdhnei", "zxcvbkm"]
            }
        }
    }

    private enum KeyAppearance: String, CaseIterable {
        case graphite = "Graphite"
        case violet = "Violet"
        case amber = "Amber"

        var accent: UIColor {
            switch self {
            case .graphite: return UIColor(red: 0.56, green: 0.48, blue: 1, alpha: 1)
            case .violet: return UIColor(red: 0.81, green: 0.62, blue: 1, alpha: 1)
            case .amber: return UIColor(red: 1, green: 0.64, blue: 0.24, alpha: 1)
            }
        }

        var metal: UIColor {
            switch self {
            case .graphite: return UIColor(white: 0.26, alpha: 1)
            case .violet: return UIColor(red: 0.29, green: 0.24, blue: 0.38, alpha: 1)
            case .amber: return UIColor(red: 0.36, green: 0.29, blue: 0.21, alpha: 1)
            }
        }
    }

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

        tools.axis = .horizontal
        tools.spacing = 4
        tools.distribution = .fillEqually
        let toolsHeight = tools.heightAnchor.constraint(equalToConstant: 31)
        toolsHeight.priority = UILayoutPriority(999)
        toolsHeight.isActive = true
        stack.addArrangedSubview(tools)

        keypad.axis = .vertical
        keypad.spacing = 4
        keypad.distribution = .fillEqually
        stack.addArrangedSubview(keypad)
        let glide = UIPanGestureRecognizer(target: self, action: #selector(trackGlide(_:)))
        glide.maximumNumberOfTouches = 1
        glide.delegate = self
        keypad.addGestureRecognizer(glide)
        glideTrail.fillColor = nil
        glideTrail.lineWidth = 4
        glideTrail.lineCap = .round
        glideTrail.lineJoin = .round
        glideTrail.zPosition = 1
        keypad.layer.addSublayer(glideTrail)
        holdRecognizer.minimumPressDuration = 0.15
        holdRecognizer.delegate = self
        keypad.addGestureRecognizer(holdRecognizer)
        multiFinger.delegate = self
        keypad.addGestureRecognizer(multiFinger)
    }

    required init?(coder: NSCoder) { nil }

    deinit {
        deleteTimer?.invalidate()
    }

    func applyStudioProfile(_ profile: StudioKeyboardProfile?) {
        guard studioProfile != profile else { return }
        studioProfile = profile
        customGrid = profile?.geometry == "custom" ? StudioKeymap.customRows(profile?.customGrid) : nil
        studioKeymap = profile?.layersEnabled == true ? StudioKeymap(profile?.layerMap) : nil
        layers = StudioLayerState()
        if let layout = profile?.layout.flatMap(LetterLayout.init(rawValue:)) {
            letterLayout = layout
        }
        if !keypad.arrangedSubviews.isEmpty {
            buildRows()
        }
    }

    func setLanguage(_ language: KeyboardLexicon.Language) {
        guard self.language != language else { return }
        self.language = language
        if !keypad.arrangedSubviews.isEmpty { buildRows() }
    }

    func configurePersonalization(learnsWords: Bool, measuresActivity: Bool) {
        guard self.learnsWords != learnsWords || self.measuresActivity != measuresActivity else { return }
        self.learnsWords = learnsWords
        self.measuresActivity = measuresActivity
        if !keypad.arrangedSubviews.isEmpty { buildRows() }
    }

    private static func color(_ hex: String?) -> UIColor? {
        guard let hex, hex.count == 7, hex.first == "#",
              let value = UInt32(hex.dropFirst(), radix: 16) else { return nil }
        return UIColor(red: CGFloat((value >> 16) & 255) / 255,
                       green: CGFloat((value >> 8) & 255) / 255,
                       blue: CGFloat(value & 255) / 255, alpha: 1)
    }

    func configure(numbers: NumberLayout, globe: Bool, wide: Bool, returnLabel: String) {
        let needsRows = keypad.arrangedSubviews.isEmpty || numbers != numberLayout
            || globe != showsGlobe || wide != split
        if numbers != numberLayout { page = numbers == .off ? .letters : .numbers }
        if numbers != numberLayout || wide != split { layers = StudioLayerState() }
        numberLayout = numbers
        showsGlobe = globe
        split = wide
        self.returnLabel = returnLabel
        if needsRows { buildRows() }
        for button in returnButtons {
            button.setTitle(returnGlyph, for: .normal)
            button.accessibilityLabel = returnLabel
        }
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

    func configurePhrases(enabled: Bool, scope: LearningScope, paused: Bool) {
        guard enabled != learnsPhrases || scope != learningScope || paused != learningPaused else { return }
        learnsPhrases = enabled
        learningScope = scope
        learningPaused = paused
        if page == .toolsPanel || page == .learning { buildRows() }
    }

    func resetLayers() {
        guard layers.active != nil else { return }
        layers = StudioLayerState()
        buildRows()
    }

    func stopRepeatingDelete() {
        deleteTimer?.invalidate()
        deleteTimer = nil
    }

    private func buildRows() {
        stopRepeatingDelete()
        backgroundColor = skin.boardColor
        for button in suggestionButtons {
            button.configuration?.baseBackgroundColor = skin.roleFill
            button.configuration?.baseForegroundColor = skin.roleInk
        }
        keypad.arrangedSubviews.forEach { $0.removeFromSuperview() }
        keypad.distribution = page == .clipboard || page == .toolsPanel ? .fill : .fillEqually
        letterButtons = [:]
        momentaryKeys = []
        shiftButtons = []
        returnButtons = []
        tools.arrangedSubviews.forEach { $0.removeFromSuperview() }
        tools.isHidden = numberLayout != .off || split
        if !tools.isHidden { buildTools() }

        switch page {
        case .letters:
            if !split, studioProfile?.numberRow == true {
                addRow("1234567890".map(KeyboardKey.literal))
            }
            var bottom = [.symbols] + globeKey + [.character(",")]
            if let grid = displayGrid() {
                for (index, row) in grid.enumerated() {
                    addGridRow(row, index: index)
                }
                let cells = grid.flatMap { $0 }
                if layers.active == nil || layers.active == studioKeymap?.home.id {
                    if !cells.contains(.shift) { bottom.append(.shift) }
                    if !cells.contains(.delete) { bottom.append(.delete) }
                }
                if !cells.contains(.space) { bottom.append(.space) }
                bottom.append(.character("."))
                if !cells.contains(.enter) { bottom.append(.enter) }
            } else if !split {
                addPortraitRows(letterLayout.rows, key: KeyboardKey.character)
                if studioProfile?.punctuationRow == true { addRow(",.?!':;-@#".map(KeyboardKey.literal)) }
                break
            } else {
                for (index, layout) in letterLayout.rows.enumerated() {
                    let keys = layout.map(KeyboardKey.character)
                    let rowKeys = index == 2 ? [.shift] + keys + [.delete] : keys
                    let console: UIView?
                    if split {
                        switch index {
                        case 0: console = makeCursorPad()
                        case 1: console = makeTool("‹", label: "Move cursor left") { $0.onCursorMove?(-1) }
                        default: console = makeTool("›", label: "Move cursor right") { $0.onCursorMove?(1) }
                        }
                    } else {
                        console = nil
                    }
                    addRow(rowKeys, splitAt: rowKeys.count / 2, console: console)
                }
                bottom += [.space, .character("."), .enter]
            }
            if !split, studioProfile?.punctuationRow == true {
                addRow(",.?!':;-@#".map(KeyboardKey.literal))
            }
            addRow(bottom, splitAt: bottom.count / 2, console: split ? makeEmojiSwitcher() : nil)

        case .symbols, .moreSymbols:
            if page == .symbols, !split {
                addRow("1234567890".map(KeyboardKey.literal))
                addPortraitRows(Self.androidSymbols, key: KeyboardKey.literal)
                if studioProfile?.punctuationRow == true { addRow(",.?!':;-@#".map(KeyboardKey.literal)) }
                break
            }
            let rows = page == .symbols ? KeyboardLayout.symbolsRows1 : KeyboardLayout.symbolsRows2
            addRow(characterKeys(rows[0]))
            addRow(characterKeys(rows[1]))
            let additional: [KeyboardKey] = page == .moreSymbols ? [.character("`")] : []
            addRow([.moreSymbols] + characterKeys(rows[2]) + additional + [.delete])
            addRow([.letters] + globeKey + [.space, .enter])
        case .emoji:
            let names = UIStackView()
            names.distribution = .fillEqually
            names.spacing = 4
            keypad.addArrangedSubview(names)
            for (index, group) in emojiGroups.enumerated() {
                let title = String(group.symbols.prefix(1))
                names.addArrangedSubview(makeTool(title, label: group.label,
                                                  selected: index == emojiGroup) {
                    $0.emojiGroup = index
                    $0.buildRows()
                })
            }
            let symbols = Array(emojiGroups[emojiGroup].symbols.prefix(18))
            for start in stride(from: 0, to: symbols.count, by: 9) {
                addRow(symbols[start..<min(start + 9, symbols.count)].map(KeyboardKey.character))
            }
            addRow([.letters] + globeKey + [.space, .delete, .enter])
        case .clipboard:
            buildClipboard()
        case .toolsPanel:
            buildToolsPanel()
        case .learning:
            buildLearningPage()
        case .activity:
            buildActivity()
        case .numbers:
            for layout in KeyboardLayout.numericRows.prefix(3) {
                addRow(characterKeys(layout))
            }
            let separator = Locale.current.decimalSeparator?.first ?? "."
            let decimal: [KeyboardKey] = numberLayout == .decimal ? [.character(separator)] : []
            addRow(globeKey + decimal + [.character("0"), .delete, .enter])
        }

        suggestionStrip.isHidden = page == .numbers || page == .emoji || page == .clipboard || page == .activity || page == .toolsPanel
            || page == .learning
            || studioProfile?.suggestions == false
        updateShift()
    }

    private func displayGrid() -> [[KeyboardKey]]? {
        let layer = studioKeymap?.layer(layers.active)
        let customRows = split ? customGrid.map(StudioKeymap.landscapeCustomRows) : customGrid
        let rows = layer.flatMap { studioKeymap?.resolvedRows(for: $0) } ?? customRows
        guard let rows, !split || rows.count <= 4,
              let columns = rows.map(\.count).max() else { return nil }
        return rows.map { row in
            row.map(keyForCell) + Array(repeating: .inert(""), count: columns - row.count)
        }
    }

    private func keyForCell(_ cell: String) -> KeyboardKey {
        switch cell {
        case "space": return .space
        case "bksp": return .delete
        case "enter": return .enter
        case "shift": return .shift
        case "sym": return .symbols
        case "tools": return .emojiPage
        case "": return .inert("")
        case "none": return .inert("·")
        case "ctrl": return .inert("Ctrl")
        case "alt": return .inert("Alt")
        default: break
        }
        if let character = StudioKeymap.punctuation[cell] { return .literal(character) }
        if let command = StudioKeymap.LayerCommand(cell), let studioKeymap {
            let destination = studioKeymap.layer(command.target)
            if destination.id == command.target, !split || (destination.rows?.count ?? 0) <= 4 {
                return .layer(command)
            }
            return .inert("")
        }
        guard cell.unicodeScalars.count == 1, let scalar = cell.unicodeScalars.first,
              let character = cell.first, !character.isWhitespace,
              !CharacterSet.controlCharacters.contains(scalar) else { return .inert("") }
        if StudioKeymap.isLetter(cell), let lower = character.lowercased().first {
            return .character(lower)
        }
        return .literal(character)
    }

    private func addGridRow(_ cells: [KeyboardKey], index: Int) {
        let row = UIStackView()
        row.spacing = 4
        row.semanticContentAttribute = .forceLeftToRight
        keypad.addArrangedSubview(row)
        let midpoint = split ? (cells.count + 1) / 2 : cells.count
        var column = 0
        var basis: (view: UIView, span: Int)?
        while column < cells.count {
            if split, column == midpoint {
                let console = index == 0 ? makeCursorPad() : makeEmojiSwitcher()
                row.addArrangedSubview(console)
                console.widthAnchor.constraint(equalTo: row.widthAnchor, multiplier: 0.15).isActive = true
            }
            let key = cells[column]
            var span = 1
            if case .space = key {
                let limit = column < midpoint ? midpoint : cells.count
                while column + span < limit {
                    guard case .space = cells[column + span] else { break }
                    span += 1
                }
            }
            let button = makeKey(key)
            row.addArrangedSubview(button)
            if let basis {
                button.widthAnchor.constraint(equalTo: basis.view.widthAnchor,
                                              multiplier: CGFloat(span) / CGFloat(basis.span)).isActive = true
            } else {
                basis = (button, span)
            }
            column += span
        }
    }

    private func addPortraitRows(_ rows: [String], key: (Character) -> KeyboardKey) {
        addGridRow(rows[0].map(key), index: 0)
        addGridRow(rows[1].map(key) + [.delete], index: 1)
        let tail = rows[2].map(key)
        let space: [KeyboardKey] = [.space, .space]
        let third = studioProfile?.geometry == "ortho"
            ? tail + space : Array(tail.prefix(4)) + space + Array(tail.dropFirst(4))
        addGridRow(third + [.enter], index: 2)
    }

    private func buildTools() {
        if page == .letters, displayGrid() == nil {
            for key in [.shift, .symbols] + globeKey {
                tools.addArrangedSubview(makeKey(key))
            }
        }
        if page == .symbols {
            for key in [.letters, .moreSymbols] + globeKey { tools.addArrangedSubview(makeKey(key)) }
        }
        tools.addArrangedSubview(makeEmojiSwitcher())
        tools.addArrangedSubview(makeTool("‹", label: "Move cursor left") { $0.onCursorMove?(-1) })
        tools.addArrangedSubview(makeCursorPad())
        tools.addArrangedSubview(makeTool("›", label: "Move cursor right") { $0.onCursorMove?(1) })
        let clipboard = makeTool("▤", label: "Clipboard", selected: page == .clipboard) { $0.toggleClipboard() }
        clipboard.accessibilityIdentifier = "keyboard.clipboard"
        tools.addArrangedSubview(clipboard)
        tools.addArrangedSubview(makeTool("⌘", label: "Keyboard tools", selected: page == .toolsPanel) {
            $0.resetChoice = nil
            $0.page = $0.page == .toolsPanel ? .letters : .toolsPanel
            $0.buildRows()
        })
        let settings = makeButton(title: "⋯", special: true)
        settings.accessibilityLabel = "Keyboard layouts and colors"
        settings.showsMenuAsPrimaryAction = true
        let layouts = LetterLayout.allCases.map { option in
            UIAction(title: option.rawValue.uppercased(), state: option == letterLayout ? .on : .off) { [weak self] _ in
                guard let self else { return }
                self.letterLayout = option
                UserDefaults.standard.set(option.rawValue, forKey: "layout")
                self.page = .letters
                self.buildRows()
            }
        }
        let colors = KeyAppearance.allCases.map { option in
            UIAction(title: option.rawValue, state: option == appearances ? .on : .off) { [weak self] _ in
                self?.appearances = option
                UserDefaults.standard.set(option.rawValue, forKey: "keyAppearance")
                self?.buildRows()
            }
        }
        let languages = KeyboardLexicon.Language.allCases.map { option in
            UIAction(title: option.title, state: option == language ? .on : .off) { [weak self] _ in
                self?.onLanguage?(option)
            }
        }
        settings.menu = UIMenu(children: [
            UIMenu(title: "Layout", options: .displayInline, children: layouts),
            UIMenu(title: "Color", options: .displayInline, children: colors),
            UIMenu(title: "Second language", image: UIImage(systemName: "globe"), children: languages),
        ])
        tools.addArrangedSubview(settings)
    }

    private func buildToolsPanel() {
        let content = addScrollablePage()
        func row(_ title: String, label: String? = nil, selected: Bool = false,
                 action: @escaping (KeyboardSurface) -> Void) {
            let button = makeTool(title, label: label ?? title, selected: selected, action: action)
            button.heightAnchor.constraint(equalToConstant: 35).isActive = true
            content.addArrangedSubview(button)
        }

        row(learnsWords ? "Learn words · On" : "Learn words · Off", label: "Learn words", selected: learnsWords) {
            $0.onLearnWords?(!$0.learnsWords)
        }
        row(measuresActivity ? "Measure typing activity · On" : "Measure typing activity · Off",
            label: "Measure typing activity", selected: measuresActivity) { $0.onMeasureActivity?(!$0.measuresActivity) }
        let views = UIStackView()
        views.distribution = .fillEqually
        views.spacing = 4
        views.addArrangedSubview(makeTool("Typing activity", label: "View typing activity") {
            $0.page = .activity
            $0.resetChoice = nil
            $0.buildRows()
        })
        views.addArrangedSubview(makeTool("Phrase learning", label: "Phrase learning and profiles") {
            $0.page = .learning
            $0.buildRows()
        })
        views.heightAnchor.constraint(equalToConstant: 35).isActive = true
        content.addArrangedSubview(views)
        for item in KeyboardExtension.load() where item.enabled {
            for action in item.actions {
                row(action.label, label: item.name + ": " + action.label) {
                    if let text = action.render(values: item.values) {
                        $0.onShortcut?(item.name + ": " + action.label)
                        $0.onPaste?(text)
                        $0.page = .letters
                        $0.buildRows()
                    }
                }
            }
        }
        row(resetChoice == "words" ? "Confirm clear learned words" : "Clear learned words") {
            if $0.resetChoice == "words" { $0.onClearLearnedWords?(); $0.resetChoice = nil }
            else { $0.resetChoice = "words" }
            $0.buildRows()
        }
        row(resetChoice == "activity" ? "Confirm clear typing activity" : "Clear typing activity") {
            if $0.resetChoice == "activity" { $0.onClearActivity?(); $0.resetChoice = nil }
            else { $0.resetChoice = "activity" }
            $0.buildRows()
        }
        addPageFooter([])
    }

    private func buildLearningPage() {
        keypad.addArrangedSubview(makeTool(learnsPhrases ? "Learn phrases · On" : "Learn phrases · Off",
                                          label: "Learn phrases", selected: learnsPhrases) {
            $0.onPhrases?(!$0.learnsPhrases)
        })
        let profiles = UIStackView()
        profiles.distribution = .fillEqually
        profiles.spacing = 4
        for scope in LearningScope.allCases {
            profiles.addArrangedSubview(makeTool(scope.rawValue, label: "Learning profile: " + scope.rawValue,
                                                 selected: learningScope == scope) { $0.onLearningScope?(scope) })
        }
        keypad.addArrangedSubview(profiles)
        let pause = learningPaused ? "Resume learning in this field" : "Pause learning in this field"
        keypad.addArrangedSubview(makeTool(pause, label: pause) { $0.onPauseLearning?() })
        addRow([.letters] + globeKey)
    }

    private func addScrollablePage() -> UIStackView {
        let scroll = UIScrollView()
        scroll.accessibilityIdentifier = "keyboard.panel.scroll"
        scroll.alwaysBounceVertical = true
        let content = UIStackView()
        content.axis = .vertical
        content.spacing = 5
        content.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(content)
        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            content.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            content.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor),
            content.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor),
            content.widthAnchor.constraint(equalTo: scroll.frameLayoutGuide.widthAnchor),
        ])
        keypad.addArrangedSubview(scroll)
        return content
    }

    private func addPageFooter(_ more: [KeyboardKey]) {
        addRow([.letters] + globeKey + more)
        keypad.arrangedSubviews.last?.heightAnchor.constraint(equalToConstant: 34).isActive = true
    }

    private func buildActivity() {
        let days = activitySummary?() ?? []
        let today = days.first ?? KeyboardActivity.Day()
        let week = days.reduce(into: 0) { $0 += $1.words }
        let rows = [
            "Today: \(today.characters) characters · \(today.words) words",
            "Past 7 days: \(week) words",
            today.wordsPerMinute.map { "\($0) WPM today" } ?? "WPM needs more typing",
        ]
        for (index, text) in rows.enumerated() {
            let label = UILabel()
            label.text = text
            label.textColor = skin.roleInk
            label.textAlignment = .center
            label.font = .monospacedSystemFont(ofSize: 14, weight: .medium)
            label.adjustsFontSizeToFitWidth = true
            label.accessibilityIdentifier = "keyboard.activity.\(index)"
            keypad.addArrangedSubview(label)
        }
        addRow([.letters] + globeKey)
    }

    private func toggleClipboard() {
        page = page == .clipboard ? .letters : .clipboard
        buildRows()
    }

    private func buildClipboard() {
        let clips = addScrollablePage()
        let shelf = ClipboardShelf.load()
        if shelf.clips.isEmpty {
            let empty = UILabel()
            empty.text = "Save clips in the Clackpad app."
            empty.textColor = skin.roleInk
            empty.textAlignment = .center
            empty.numberOfLines = 0
            empty.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
            clips.addArrangedSubview(empty)
        }
        for clip in shelf.clips.sorted(by: { $0.pinned && !$1.pinned }) {
            let preview = clip.text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
            let button = makeTool(String(preview.prefix(100)), label: "Paste " + String(preview.prefix(60))) {
                $0.onPaste?(clip.text)
                $0.toggleClipboard()
            }
            button.heightAnchor.constraint(equalToConstant: 37).isActive = true
            clips.addArrangedSubview(button)
        }
        addPageFooter([.delete, .enter])
    }

    private func makeEmojiSwitcher() -> UIButton {
        makeTool("☺", label: "Emoji keyboard", selected: page == .emoji) {
            $0.page = $0.page == .emoji ? .letters : .emoji
            $0.buildRows()
        }
    }

    private func makeTool(_ title: String, label: String, selected: Bool = false,
                          action: @escaping (KeyboardSurface) -> Void) -> UIButton {
        let button = makeButton(title: title, special: true)
        button.accessibilityLabel = label
        if selected {
            button.accessibilityTraits.insert(.selected)
            button.configuration?.baseForegroundColor = accentColor
        }
        button.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            action(self)
        }, for: .touchUpInside)
        return button
    }

    private func makeCursorPad() -> UIButton {
        let pad = makeButton(title: "⠿", special: true)
        pad.configuration?.baseForegroundColor = accentColor
        pad.configuration?.baseBackgroundColor = UIColor(white: 0.10, alpha: 1)
        switch studioProfile?.cursorStyle {
        case "off":
            pad.alpha = 0
            pad.isUserInteractionEnabled = false
            pad.isAccessibilityElement = false
        case "orb": pad.setTitle("◉", for: .normal)
        case "joystick": pad.setTitle("✛", for: .normal)
        default: break
        }
        pad.accessibilityLabel = "Optical trackpad"
        pad.accessibilityHint = "Drag horizontally to move the text cursor"
        let cursor = UIPanGestureRecognizer(target: self, action: #selector(trackCursor(_:)))
        cursor.maximumNumberOfTouches = 1
        pad.addGestureRecognizer(cursor)
        pad.accessibilityCustomActions = [
            UIAccessibilityCustomAction(name: "Move cursor left") { [weak self] _ in
                self?.onCursorMove?(-1)
                return true
            },
            UIAccessibilityCustomAction(name: "Move cursor right") { [weak self] _ in
                self?.onCursorMove?(1)
                return true
            },
        ]
        return pad
    }

    private var globeKey: [KeyboardKey] { showsGlobe ? [.globe] : [] }

    private func characterKeys(_ layout: [KeyboardLayout.Key]) -> [KeyboardKey] {
        layout.compactMap { $0.label.first.map(KeyboardKey.character) }
    }

    private func addRow(_ keys: [KeyboardKey], splitAt: Int? = nil, console: UIView? = nil) {
        let row = UIStackView()
        row.spacing = 4
        row.semanticContentAttribute = .forceLeftToRight
        keypad.addArrangedSubview(row)
        var unit: UIButton?
        for (index, key) in keys.enumerated() {
            if split, index == splitAt {
                let center = console ?? UIView()
                row.addArrangedSubview(center)
                center.widthAnchor.constraint(equalTo: row.widthAnchor, multiplier: 0.15).isActive = true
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
            if page == .letters, character.isLetter {
                letterButtons[character] = button
                var variants: [(Character, KeyboardKey)] = []
                if let corner = cornerSymbol(for: character) {
                    variants.append((corner, .literal(corner)))
                    decorateCorner(corner, on: button)
                }
                variants += (accents[character] ?? "").map { ($0, .character($0)) }
                installAlternates(variants, on: button)
            }
        case .literal(let character):
            button = makeButton(title: String(character), special: false)
            if page == .symbols, let alternate = Self.symbolAlternates[character] {
                decorateCorner(alternate, on: button)
                installAlternates([(alternate, .literal(alternate))], on: button)
            }
        case .layer(let command):
            let target = studioKeymap?.layer(command.target).label ?? command.target
            button = makeButton(title: target, special: true)
            button.accessibilityLabel = "Layer: " + target
            if command.operation == .momentary {
                momentaryKeys.append((button, command))
                button.accessibilityHint = "Hold to use this layer or tap to use it for one key"
            }
        case .inert(let title):
            button = makeButton(title: title, special: true)
            button.isEnabled = false
            button.isAccessibilityElement = false
            if title.isEmpty { button.alpha = 0 }
        case .emojiPage:
            button = makeEmojiSwitcher()
            return button
        case .shift:
            button = makeButton(title: "⇧", special: true)
            button.accessibilityLabel = "Shift"
            shiftButtons.append(button)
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
            button.accessibilityHint = "Swipe left for period, right for comma, down to switch language, or up to pause learning. Use the trackpad to move the cursor."
            let pull = UIPanGestureRecognizer(target: self, action: #selector(trackSpacePull(_:)))
            pull.maximumNumberOfTouches = 1
            button.addGestureRecognizer(pull)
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
            button = makeButton(title: returnGlyph, special: true)
            button.accessibilityLabel = returnLabel
            returnButtons.append(button)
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

    private var returnGlyph: String {
        switch returnLabel {
        case "Return": return "↵"
        case "Search": return "⌕"
        case "Next", "Continue": return "→"
        case "Send": return "↑"
        case "Done": return "✓"
        default: return returnLabel
        }
    }

    private func cornerSymbol(for character: Character) -> Character? {
        for (row, letters) in letterLayout.rows.enumerated() {
            if let index = Array(letters).firstIndex(of: character) { return Array(Self.cornerRows[row])[index] }
        }
        return nil
    }

    private func decorateCorner(_ alternate: Character, on button: UIButton) {
        let label = UILabel()
        label.text = String(alternate)
        label.font = .monospacedSystemFont(ofSize: 9, weight: .medium)
        label.textColor = skin.letterInk.withAlphaComponent(0.70)
        label.isAccessibilityElement = false
        label.isUserInteractionEnabled = false
        label.translatesAutoresizingMaskIntoConstraints = false
        button.addSubview(label)
        NSLayoutConstraint.activate([
            label.topAnchor.constraint(equalTo: button.topAnchor, constant: 3),
            label.trailingAnchor.constraint(equalTo: button.trailingAnchor, constant: -4),
        ])
    }

    private func installAlternates(_ variants: [(Character, KeyboardKey)], on button: UIButton) {
        guard !variants.isEmpty else { return }
        button.menu = UIMenu(children: variants.map { character, key in
            UIAction(title: String(character)) { [weak self] _ in self?.press(key) }
        })
        button.accessibilityCustomActions = variants.map { character, key in
            UIAccessibilityCustomAction(name: "Type " + String(character)) { [weak self] _ in
                self?.press(key)
                return true
            }
        }
    }

    private func makeButton(title: String, special: Bool) -> UIButton {
        var configuration = UIButton.Configuration.filled()
        configuration.cornerStyle = .medium
        let glyph = studioProfile?.primaryColor
        let customInk = glyph?.lowercased() == "#f2f2f2" ? nil : Self.color(glyph)
        configuration.baseForegroundColor = special ? skin.roleInk : customInk ?? skin.letterInk
        if special {
            configuration.baseBackgroundColor = skin.roleFill
        } else if studioProfile?.caseColor != nil || studioProfile?.keyStyle != nil || appearances == .graphite {
            configuration.baseBackgroundColor = .clear
            configuration.background.customView = skin.face()
        } else {
            configuration.baseBackgroundColor = appearances.metal
        }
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
        for button in shiftButtons {
            button.setTitle(locked ? "⇪" : uppercase ? "⬆" : "⇧", for: .normal)
            button.accessibilityValue = locked ? "Caps lock" : uppercase ? "On" : "Off"
        }
    }

    private func press(_ key: KeyboardKey) {
        switch key {
        case .symbols:
            page = .symbols
        case .moreSymbols:
            page = page == .symbols ? .moreSymbols : .symbols
        case .letters:
            page = .letters
        case .layer(let command):
            layers.select(command)
            buildRows()
            return
        default:
            onKey?(key)
            if layers.consumeOneShot() { buildRows() }
            return
        }
        _ = layers.consumeOneShot()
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
        let sensitivity = CGFloat(max(0.4, min(studioProfile?.cursorSensitivity ?? 1, 2.2)))
        let pointsPerStep = 13 / sensitivity
        let steps = Int(distance / pointsPerStep)
        guard steps != 0 else { return }
        cursorTranslation += CGFloat(steps) * pointsPerStep
        onCursorMove?(steps)
    }

    @objc private func trackSpacePull(_ gesture: UIPanGestureRecognizer) {
        guard gesture.state == .ended else { return }
        let offset = gesture.translation(in: self)
        switch SpacePull.release(x: offset.x, y: offset.y) {
        case .tap: press(.space)
        case .cancelled: break
        case let action: onSpacePull?(action)
        }
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard page == .letters else { return false }
        if gestureRecognizer === multiFinger { return studioProfile?.multiGestures != false }
        let point = touch.location(in: keypad)
        if gestureRecognizer === holdRecognizer {
            pendingHold = momentaryKeys.first { $0.0.bounds.contains($0.0.convert(point, from: keypad)) }?.1
            return pendingHold != nil
        }
        if let studioKeymap, studioKeymap.layer(layers.active).id != studioKeymap.home.id { return false }
        let frames = letterButtons.values.map { $0.convert($0.bounds, to: keypad) }
        return frames.contains {
            $0.insetBy(dx: -2, dy: -3).contains(point)
        }
    }

    @objc private func trackMultiFinger(_ input: MultiFingerRecognizer) {
        guard input.state == .began, let gesture = input.gesture else { return }
        let action: String?
        switch gesture {
        case .twoUp: action = studioProfile?.twoUp
        case .twoDown: action = studioProfile?.twoDown
        case .twoLeft: action = studioProfile?.twoLeft ?? "wordjump"
        case .twoRight: action = studioProfile?.twoRight ?? "wordjump"
        case .pinchIn: action = studioProfile?.pinchIn
        case .pinchOut: action = studioProfile?.pinchOut
        case .threeUp: action = studioProfile?.threeUp
        case .threeDown: action = studioProfile?.threeDown
        }
        switch action {
        case "wordjump": onMoveWord?(gesture.direction)
        case "hidekb": inputModeTarget?.dismissKeyboard()
        case "emoji": page = .emoji; buildRows()
        case "tools": page = .toolsPanel; buildRows()
        default: break
        }
    }

    @objc private func holdLayer(_ gesture: UILongPressGestureRecognizer) {
        switch gesture.state {
        case .began:
            guard let pendingHold else { return }
            layers.select(pendingHold, held: true)
            buildRows()
        case .ended, .cancelled, .failed:
            pendingHold = nil
            let previous = layers.active
            layers.release()
            if previous != layers.active { buildRows() }
        default:
            break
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
            drawTrail()
        case .changed:
            if glidePath.count < 256 {
                glidePath.append(point)
                drawTrail()
            }
        case .ended:
            defer { clearTrail() }
            let path = glidePath + [point]
            let visited = Set(path.compactMap { sample in
                let location = CGPoint(x: sample.x, y: sample.y)
                return letterButtons.first { _, button in
                    button.bounds.contains(button.convert(location, from: keypad))
                }?.key
            })
            let pitch = letterButtons.values.first?.bounds.width ?? 35
            let length = zip(path, path.dropFirst()).reduce(0.0) { distance, pair in
                distance + hypot(pair.1.x - pair.0.x, pair.1.y - pair.0.y)
            }
            guard visited.count >= 2, visited.count >= 3 || length >= pitch * 0.9 else { return }
            let centers = letterButtons.mapValues { button in
                let center = button.convert(CGPoint(x: button.bounds.midX, y: button.bounds.midY), to: keypad)
                return GlidePoint(x: Double(center.x), y: Double(center.y))
            }
            onGlide?(path, centers)
        default:
            clearTrail()
        }
    }

    private func drawTrail() {
        guard let first = glidePath.first else { return }
        let trace = UIBezierPath()
        trace.move(to: CGPoint(x: first.x, y: first.y))
        for point in glidePath.dropFirst() { trace.addLine(to: CGPoint(x: point.x, y: point.y)) }
        glideTrail.strokeColor = accentColor.withAlphaComponent(0.8).cgColor
        glideTrail.path = trace.cgPath
    }

    private func clearTrail() {
        glidePath.removeAll(keepingCapacity: true)
        glideTrail.path = nil
    }
}
