import ClackpadCore
import UIKit

final class KeyboardController: UIInputViewController {
    private let surface = KeyboardSurface()
    private let glideQueue = DispatchQueue(label: "clackpad.glide", qos: .userInitiated)
    private let lexiconQueue = DispatchQueue(label: "clackpad.lexicon", qos: .userInitiated)
    private var engine: TypingEngine?
    private var lexicon: KeyboardLexicon?
    private var protectedWords: Set<String> = []
    private var dictionary: Set<String> = []
    private let personalization = KeyboardPersonalization()
    private let analytics = KeyboardAnalytics()
    private var lastCorrection: (typed: String, inserted: String, word: String)?
    private var revertedWord: String?
    private var prioritySuggestions: Suggest?
    private var context: KeyboardContext?
    private var candidates: [String] = []
    private var updatingDocument = false
    private var glideGeneration = 0
    private var sizeConstraint: NSLayoutConstraint?
    private var shiftOverride: Bool?
    private var capsLocked = false
    private var lastShiftTime: TimeInterval?
    private var numberLayout = NumberLayout.off
    private var studioProfile: StudioKeyboardProfile?

    override func viewDidLoad() {
        super.viewDidLoad()
        surface.inputModeTarget = self
        surface.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(surface)
        NSLayoutConstraint.activate([
            surface.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            surface.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            surface.topAnchor.constraint(equalTo: view.topAnchor),
            surface.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        let height = view.heightAnchor.constraint(equalToConstant: 244)
        height.priority = UILayoutPriority(999)
        height.isActive = true
        sizeConstraint = height

        surface.onKey = { [weak self] in self?.press($0) }
        surface.onSuggestion = { [weak self] in self?.chooseSuggestion($0) }
        surface.onCursorMove = { [weak self] in self?.moveCursor(by: $0) }
        surface.onMoveWord = { [weak self] in self?.moveByWord($0) }
        surface.onGlide = { [weak self] in self?.decodeGlide(path: $0, centers: $1) }
        surface.onPaste = { [weak self] in self?.paste($0) }
        surface.onShortcut = { [weak self] title in
            guard let self, self.canMeasure else { return }
            self.analytics.shortcut(title)
        }
        surface.onSpacePull = { [weak self] in self?.performSpacePull($0) }
        surface.onPhrases = { [weak self] enabled in
            self?.personalization.learnsPhrases = enabled
            self?.updatePersonalization()
            self?.refreshSuggestions()
        }
        surface.onLearningScope = { [weak self] scope in
            self?.personalization.changeScope(scope)
            self?.analytics.setScope(scope)
            self?.updatePersonalization()
            self?.refreshSuggestions()
        }
        surface.onPauseLearning = { [weak self] in self?.togglePauseLearning() }
        surface.onLearnWords = { [weak self] enabled in
            self?.personalization.learnsWords = enabled
            self?.updatePersonalization()
            self?.refreshSuggestions()
        }
        surface.onMeasureActivity = { [weak self] enabled in
            self?.personalization.measuresActivity = enabled
            self?.updatePersonalization()
        }
        surface.onClearLearnedWords = { [weak self] in
            self?.personalization.clearWords()
            self?.updatePersonalization()
            self?.refreshSuggestions()
        }
        surface.onClearActivity = { [weak self] in self?.personalization.clearActivity() }
        surface.activitySummary = { [weak self] in self?.personalization.activity.summary ?? [] }
        surface.onLanguage = { [weak self] language in
            UserDefaults.standard.set(language.rawValue, forKey: "secondLanguage")
            if language != .off { UserDefaults.standard.set(language.rawValue, forKey: "lastSecondLanguage") }
            self?.loadLexicon(language)
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        analytics.updateAccess(hasFullAccess, immediately: true)
        let profile = StudioKeyboardProfile.load()
        if let choice = profile?.secondLanguage, choice != studioProfile?.secondLanguage,
           let language = KeyboardLexicon.Language(rawValue: choice) {
            UserDefaults.standard.set(language.rawValue, forKey: "secondLanguage")
            if language != .off { UserDefaults.standard.set(language.rawValue, forKey: "lastSecondLanguage") }
        }
        studioProfile = profile
        surface.applyStudioProfile(studioProfile)
        updatePersonalization()
        let language = UserDefaults.standard.string(forKey: "secondLanguage")
            .flatMap(KeyboardLexicon.Language.init(rawValue:)) ?? .off
        loadLexicon(language)
        configureEngine()
        context = nil
        syncContext()
        updateSurface()
        refreshSuggestions()
    }

    private func loadLexicon(_ language: KeyboardLexicon.Language) {
        personalization.changeLanguage(language.rawValue)
        surface.setLanguage(language)
        let requested = KeyboardLexicon(profile: studioProfile, language: language)
        guard lexicon != requested else { return }
        lexicon = requested
        clearTyping()
        engine = nil
        protectedWords = []
        dictionary = []
        prioritySuggestions = nil
        let bundle = Bundle(for: KeyboardController.self)
        lexiconQueue.async { [weak self] in
            let loaded = requested.load(from: bundle)
            DispatchQueue.main.async {
                guard let self, self.lexicon == requested else { return }
                self.engine = loaded.engine
                self.protectedWords = loaded.protectedWords
                self.prioritySuggestions = loaded.priority
                self.dictionary = loaded.dictionary
                self.configureEngine()
                self.refreshSuggestions()
            }
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        personalization.endSession()
        analytics.endSession()
        surface.stopRepeatingDelete()
        surface.resetLayers()
        clearTyping()
        context = nil
        capsLocked = false
    }

    override func viewWillLayoutSubviews() {
        super.viewWillLayoutSubviews()
        updateSurface()
    }

    override func textDidChange(_ textInput: UITextInput?) {
        documentChanged()
    }

    override func selectionDidChange(_ textInput: UITextInput?) {
        documentChanged()
    }

    private func documentChanged() {
        guard isViewLoaded, !updatingDocument else { return }
        syncContext()
        updateSurface()
        refreshSuggestions()
    }

    private func readContext() -> KeyboardContext? {
        let proxy = textDocumentProxy
        guard let document = ClackpadDocumentIdentifier(proxy) else { return nil }
        guard proxy.isSecureTextEntry != true else {
            return KeyboardContext(document: document, before: nil, after: nil, hasSelection: false)
        }
        return KeyboardContext(
            document: document,
            before: proxy.documentContextBeforeInput.map { String($0.suffix(48)) },
            after: proxy.documentContextAfterInput.map { String($0.prefix(24)) },
            hasSelection: !(proxy.selectedText?.isEmpty ?? true)
        )
    }

    private func syncContext() {
        let current = readContext()
        guard context != current else { return }
        if context?.document != current?.document {
            analytics.updateAccess(hasFullAccess)
            capsLocked = false
            surface.resetLayers()
            personalization.changeScope(.general)
            personalization.paused = false
            analytics.setScope(.general)
            updatePersonalization()
        }
        personalization.endSession()
        analytics.stopBurst()
        clearTyping()
        context = current
    }

    private func clearTyping() {
        personalization.resetChain()
        lastCorrection = nil
        revertedWord = nil
        glideGeneration += 1
        engine?.reset(atSentenceStart: false)
        shiftOverride = nil
        lastShiftTime = nil
        candidates = []
        surface.showSuggestions([])
    }

    private func editDocument(_ body: (UITextDocumentProxy) -> Void) {
        updatingDocument = true
        defer { updatingDocument = false }
        body(textDocumentProxy)
        context = readContext()
    }

    private var allowsLanguageTools: Bool {
        let proxy = textDocumentProxy
        guard proxy.isSecureTextEntry != true,
              proxy.autocorrectionType != .no,
              numberLayout == .off else { return false }
        switch proxy.keyboardType {
        case .URL, .emailAddress, .twitter, .webSearch, .asciiCapable:
            return false
        default:
            return true
        }
    }

    private var allowsPersonalization: Bool {
        allowsLanguageTools && (textDocumentProxy.textContentType?.rawValue ?? "").isEmpty
    }

    private var canMeasure: Bool { allowsPersonalization && !personalization.paused }

    private func updatePersonalization() {
        surface.configurePersonalization(learnsWords: personalization.learnsWords,
                                        measuresActivity: personalization.measuresActivity)
        surface.configurePhrases(enabled: personalization.learnsPhrases, scope: personalization.scope,
                                 paused: personalization.paused)
    }

    private func togglePauseLearning() {
        personalization.paused.toggle()
        personalization.resetChain()
        analytics.endSession()
        updatePersonalization()
        refreshSuggestions()
    }

    private func performSpacePull(_ action: SpacePull) {
        switch action {
        case .comma: press(.literal(","))
        case .period: press(.literal("."))
        case .learning: togglePauseLearning()
        case .language:
            let defaults = UserDefaults.standard
            let current = defaults.string(forKey: "secondLanguage") ?? "off"
            if current != "off" {
                defaults.set(current, forKey: "lastSecondLanguage")
                surface.onLanguage?(.off)
            } else if let code = defaults.string(forKey: "lastSecondLanguage"),
                      let language = KeyboardLexicon.Language(rawValue: code) {
                surface.onLanguage?(language)
            }
        default: break
        }
    }

    private func configureEngine() {
        engine?.autocorrectEnabled = studioProfile?.autocorrection ?? true
        engine?.doubleSpacePeriodEnabled = studioProfile?.doubleSpace ?? true
        let strength = studioProfile?.correctionStrength ?? "balanced"
        engine?.acStrength = ["gentle", "balanced", "aggressive"].contains(strength) ? strength : "balanced"
    }

    private var automaticShift: Bool {
        guard studioProfile?.autocapitalization != false else { return false }
        let proxy = textDocumentProxy
        guard numberLayout == .off, proxy.isSecureTextEntry != true else { return false }
        switch proxy.autocapitalizationType {
        case .allCharacters:
            return true
        case .words:
            return context?.before?.last.map { $0.isWhitespace } ?? !proxy.hasText
        case .sentences:
            guard let before = context?.before else { return !proxy.hasText }
            if before.last?.isNewline == true { return true }
            let trimmed = before.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty || trimmed.last.map { ".!?".contains($0) } == true
        default:
            return false
        }
    }

    private var uppercase: Bool { capsLocked || (shiftOverride ?? automaticShift) }

    private func updateSurface() {
        let proxy = textDocumentProxy
        switch proxy.keyboardType {
        case .decimalPad:
            numberLayout = .decimal
        case .numberPad, .asciiCapableNumberPad, .phonePad:
            numberLayout = .integer
        default:
            numberLayout = .off
        }

        let returnLabel: String
        switch proxy.returnKeyType {
        case .done: returnLabel = "Done"
        case .go: returnLabel = "Go"
        case .next: returnLabel = "Next"
        case .search: returnLabel = "Search"
        case .send: returnLabel = "Send"
        case .join: returnLabel = "Join"
        case .continue: returnLabel = "Continue"
        case .route: returnLabel = "Route"
        default: returnLabel = "Return"
        }
        let landscape = view.window?.windowScene?.interfaceOrientation.isLandscape == true
        let wide = view.bounds.width >= 500
        let height: CGFloat = landscape && traitCollection.userInterfaceIdiom == .phone ? 197 : 244
        if sizeConstraint?.constant != height { sizeConstraint?.constant = height }
        surface.configure(numbers: numberLayout, globe: needsInputModeSwitchKey, wide: wide, returnLabel: returnLabel)
        surface.setShift(uppercase: uppercase, locked: capsLocked)
    }

    private func press(_ key: KeyboardKey) {
        syncContext()
        guard context != nil else { return }
        if key != .delete, key != .shift { lastCorrection = nil }
        if allowsPersonalization {
            switch key {
            case .character(let character), .literal(let character):
                personalization.key(1)
                if canMeasure {
                    if character.unicodeScalars.contains(where: { $0.properties.isEmojiPresentation || $0.value == 0xFE0F }) {
                        analytics.emoji(String(character))
                    } else { analytics.key(1) }
                }
            case .space, .enter:
                personalization.key(1)
                if canMeasure { analytics.key(1) }
            case .delete:
                personalization.key(-1)
                if canMeasure, lastCorrection == nil { analytics.key(-1) }
            default: break
            }
        }
        glideGeneration += 1
        if case .shift = key {
            toggleShift()
        } else {
            lastShiftTime = nil
            switch key {
            case .character(let character):
                typeCharacter(character)
            case .literal(let character):
                typeCharacter(character, followsShift: false)
            case .space:
                typeBoundary(" ")
            case .enter:
                typeBoundary("\n")
            case .delete:
                deleteKey()
            default:
                break
            }
        }
        updateSurface()
        refreshSuggestions()
    }

    private func toggleShift() {
        let time = Date.timeIntervalSinceReferenceDate
        if capsLocked {
            capsLocked = false
            shiftOverride = false
            lastShiftTime = nil
        } else if let lastShiftTime, (0..<0.32).contains(time - lastShiftTime) {
            capsLocked = true
            shiftOverride = nil
            self.lastShiftTime = nil
        } else {
            shiftOverride = !uppercase
            lastShiftTime = time
        }
    }

    private func typeCharacter(_ character: Character, followsShift: Bool = true) {
        guard character.isLetter || character == "'" else {
            typeBoundary(character)
            return
        }

        let text = followsShift && character.isLetter && uppercase ? character.uppercased() : String(character)
        if context?.hasSelection == true { clearTyping() }
        if allowsLanguageTools, let typed = text.first {
            _ = engine?.onCharacter(typed)
        } else {
            engine?.reset(atSentenceStart: false)
        }
        editDocument { $0.insertText(text) }
        shiftOverride = nil
    }

    private var allowsAutoPair: Bool {
        studioProfile?.autoPair != false && numberLayout == .off && textDocumentProxy.isSecureTextEntry != true
    }

    private func deleteKey() {
        if let correction = lastCorrection, context?.before?.hasSuffix(correction.inserted) == true,
           context?.atWordEnd == true {
            clearTyping()
            replaceTrailing(correction.inserted.count, with: correction.typed)
            for character in correction.typed { _ = engine?.onCharacter(character) }
            revertedWord = correction.typed.lowercased()
            if canMeasure { analytics.correction(typed: correction.typed, final: correction.word, reversed: true) }
            return
        }
        lastCorrection = nil
        if context?.before?.last?.isWhitespace != false { personalization.resetChain() }
        if allowsAutoPair, let context, AutoPair.canDeleteEmptyPair(in: context) {
            clearTyping()
            editDocument { proxy in
                proxy.adjustTextPosition(byCharacterOffset: 1)
                proxy.deleteBackward()
                proxy.deleteBackward()
            }
        } else {
            if context?.hasSelection == true {
                clearTyping()
            } else {
                engine?.onBackspaceWithinWord()
            }
            editDocument { $0.deleteBackward() }
        }
    }

    private func typeBoundary(_ boundary: Character) {
        if let edit = editorAction(for: boundary) {
            clearTyping()
            replaceTrailing(edit.delete, with: edit.insert)
            return
        }
        if allowsAutoPair, let context, let edit = AutoPair.edit(for: boundary, in: context) {
            clearTyping()
            editDocument { proxy in
                switch edit {
                case .insert(let pair):
                    proxy.insertText(pair)
                    proxy.adjustTextPosition(byCharacterOffset: -1)
                case .stepOver:
                    proxy.adjustTextPosition(byCharacterOffset: 1)
                }
            }
            return
        }
        let fallback = String(boundary)
        guard allowsLanguageTools, var engine, let context, context.atWordEnd else {
            clearTyping()
            editDocument { $0.insertText(fallback) }
            return
        }

        let expected: String
        let edit: TypingEngine.Edit?
        if boundary == " ", engine.currentWord.isEmpty, context.before?.last == " ",
           let period = engine.onSecondSpace() {
            expected = " "
            edit = period
        } else {
            expected = engine.currentWord
            edit = engine.onWordBoundary(breaker: boundary)
        }
        self.engine = engine
        let matchingText = expected == " " ? context.before?.last == " " : context.endsWithWholeWord(expected)
        let word = expected.lowercased()
        if matchingText, !word.isEmpty, word != " ", allowsPersonalization {
            personalization.recordWord()
        }
        let vernacularProtected = allowsPersonalization && !personalization.paused
            && personalization.learnsWords && personalization.vernacular.protects(word)
        var committed = word
        let wasReverted = revertedWord == word
        revertedWord = nil
        if case .replace(let count, let text) = edit, count == expected.count, matchingText,
           !protectedWords.contains(word), !vernacularProtected, !wasReverted {
            replaceTrailing(count, with: text)
            personalization.resetChain()
            if expected != " ", let corrected = text.split(whereSeparator: { !$0.isLetter && $0 != "'" && $0 != "’" }).first {
                committed = String(corrected)
                if let original = TypingAnalytics.word(word), let replacement = TypingAnalytics.word(committed),
                   original != replacement {
                    lastCorrection = (expected, text, committed)
                    if canMeasure { analytics.correction(typed: expected, final: committed) }
                }
            }
        } else {
            editDocument { $0.insertText(fallback) }
            if boundary == " ", matchingText, allowsPersonalization {
                let learnedBefore = personalization.vernacular.protects(word)
                personalization.observe(word, dictionary: dictionary)
                if canMeasure, !learnedBefore, personalization.vernacular.protects(word) { analytics.learned(word) }
                personalization.finishPhrase(word, continues: true)
            } else {
                personalization.resetChain()
            }
        }
        if canMeasure, matchingText, !wasReverted {
            analytics.word(committed, language: analyticsLanguage(committed))
        }
        shiftOverride = nil
    }

    private func analyticsLanguage(_ word: String) -> String {
        for scalar in word.unicodeScalars {
            switch scalar.value {
            case 0x0900...0x097F: return "Devanagari"
            case 0x0600...0x06FF: return "Arabic script"
            case 0x3040...0x30FF: return "Japanese"
            case 0x4E00...0x9FFF: return "Han"
            case 0xAC00...0xD7AF: return "Korean"
            case 0x0400...0x052F: return "Cyrillic"
            default: continue
            }
        }
        if lexicon?.language != .off, let language = lexicon?.language,
           let words = prioritySuggestions, words.suggest(prefix: word.lowercased(), max: 1).first == word.lowercased() {
            return language.title
        }
        return dictionary.contains(word.lowercased()) ? "English" : "Unrecognised"
    }

    private func editorAction(for boundary: Character) -> EditorActions.Edit? {
        guard boundary == "\n" || boundary == "=", numberLayout == .off,
              context?.hasSelection == false, textDocumentProxy.isSecureTextEntry != true,
              let before = textDocumentProxy.documentContextBeforeInput, !before.isEmpty else { return nil }
        if boundary == "=" {
            guard studioProfile?.inlineCalculator != false else { return nil }
            return EditorActions.calculate(before: String(before.suffix(41)))
        }
        guard textDocumentProxy.returnKeyType == .default || textDocumentProxy.returnKeyType == nil else { return nil }
        return EditorActions.enter(before: String(before.suffix(221)),
                                   continueList: studioProfile?.continueLists != false,
                                   indent: studioProfile?.autoIndent != false)
    }

    private func replaceTrailing(_ count: Int, with text: String) {
        editDocument { proxy in
            for _ in 0..<count { proxy.deleteBackward() }
            if !text.isEmpty { proxy.insertText(text) }
        }
    }

    private func refreshSuggestions() {
        if allowsLanguageTools, let context, context.atWordEnd,
           let engine, !engine.currentWord.isEmpty,
           context.endsWithWholeWord(engine.currentWord) {
            var words: [String] = []
            if allowsPersonalization, !personalization.paused {
                let phrases = personalization.continuations(prefix: engine.currentWord)
                let learned = personalization.learnsWords
                    ? personalization.vernacular.completions(for: engine.currentWord, limit: 3) : []
                words = (phrases + learned.filter { !phrases.contains($0) }).prefix(3)
                    .map { Suggest.matchCase(typed: engine.currentWord, word: $0) }
            }
            let priority = prioritySuggestions?.suggest(prefix: engine.currentWord, max: 3) ?? []
            let frequent = canMeasure ? analytics.suggestions(prefix: engine.currentWord) : []
            for candidate in frequent + priority + engine.candidates(max: 3) where words.count < 3 {
                if !words.contains(where: { $0.caseInsensitiveCompare(candidate) == .orderedSame }) {
                    words.append(candidate)
                }
            }
            candidates = capsLocked || textDocumentProxy.autocapitalizationType == .allCharacters
                ? words.map { $0.uppercased() } : words
        } else if allowsPersonalization, let context, context.atWordEnd, context.before?.last == " " {
            candidates = personalization.continuations(prefix: "")
                .map { capsLocked ? $0.uppercased() : $0 }
        } else {
            candidates = []
        }
        surface.showSuggestions(candidates)
    }

    private func chooseSuggestion(_ word: String) {
        syncContext()
        guard allowsLanguageTools, candidates.contains(word),
              let context, context.atWordEnd,
              let prefix = engine?.currentWord,
              (prefix.isEmpty ? context.before?.last == " " : context.endsWithWholeWord(prefix)) else { return }
        clearTyping()
        replaceTrailing(prefix.count, with: word + " ")
        if canMeasure { analytics.suggestion(word: word, prefixLength: prefix.count, language: analyticsLanguage(word)) }
        if allowsPersonalization {
            personalization.finishPhrase(word.lowercased(), continues: true, learn: false)
        }
        updateSurface()
        refreshSuggestions()
    }

    private func moveCursor(by offset: Int) {
        personalization.endSession()
        analytics.stopBurst()
        clearTyping()
        editDocument { $0.adjustTextPosition(byCharacterOffset: offset) }
        updateSurface()
    }

    private func moveByWord(_ direction: Int) {
        guard textDocumentProxy.isSecureTextEntry != true else { return }
        let text: [Character]
        if direction < 0 { text = Array((textDocumentProxy.documentContextBeforeInput ?? "").suffix(128).reversed()) }
        else { text = Array((textDocumentProxy.documentContextAfterInput ?? "").prefix(128)) }
        func isWord(_ character: Character) -> Bool { character.isLetter || character.isNumber || character == "'" }
        let leading = text.prefix { !isWord($0) }.count
        let word = text.dropFirst(leading).prefix(while: isWord).count
        if leading + word > 0 { moveCursor(by: direction * (leading + word)) }
    }

    private func paste(_ text: String) {
        guard textDocumentProxy.isSecureTextEntry != true else { return }
        clearTyping()
        editDocument { $0.insertText(text) }
        updateSurface()
    }

    private func decodeGlide(path: [GlidePoint], centers: [Character: GlidePoint]) {
        syncContext()
        guard allowsLanguageTools, let engine, engine.currentWord.isEmpty,
              let context, context.atWordEnd,
              context.before?.last.map({ $0.isLetter || $0.isNumber }) != true else { return }
        let words = engine.dictionaryWords
        let capitalize = uppercase
        let allCaps = capsLocked || textDocumentProxy.autocapitalizationType == .allCharacters
        glideGeneration += 1
        let generation = glideGeneration
        glideQueue.async { [weak self] in
            let decoder = GlideDecoder(keyCenters: centers, words: words)
            guard let best = decoder.decode(path: path, max: 1).first else { return }
            DispatchQueue.main.async {
                guard let self, self.glideGeneration == generation, self.readContext() == context else { return }
                let text = allCaps ? best.uppercased()
                    : capitalize ? best.prefix(1).uppercased() + best.dropFirst() : best
                self.clearTyping()
                self.editDocument { $0.insertText(text + " ") }
                if self.canMeasure { self.analytics.word(text, language: self.analyticsLanguage(text)) }
                self.refreshSuggestions()
                self.updateSurface()
            }
        }
    }
}
