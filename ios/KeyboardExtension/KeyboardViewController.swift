import UIKit
import ClackpadCore

/// Entry point for the iOS custom keyboard extension. Owns the typing engine
/// and dictionary, and hosts `KeyboardView` as the extension's input view.
///
/// Scope note (core typing only): this loads the bundled dictionary/casing
/// table and drives layout switching (letters / symbols / numeric) and the
/// correction cascade via `ClackpadCore`. It deliberately does not attempt
/// Android Clackpad's floating overlays, clipboard/emoji quick-pull, or
/// Define/Similar sheet — see `ios/README.md` for why those don't translate
/// to a stock iOS keyboard extension's sandbox.
final class KeyboardViewController: UIInputViewController {
    private var typingEngine: TypingEngine?
    private var keyboardView: KeyboardView!
    private var loadQueue = DispatchQueue(label: "xyz.mdhv.clackpad.dictload", qos: .userInitiated)

    /// Depth counter (not a bool) so a single logical edit that issues several
    /// textDocumentProxy calls in a row (apply(.replace) does N deleteBackward
    /// calls then one insertText) is still "one self-edit" even if UIKit were
    /// to deliver a selectionDidChange between those calls, not just after all
    /// of them. See selfEdit(_:) and selectionDidChange(_:) below.
    private var selfEditDepth = 0

    override func updateViewConstraints() {
        super.updateViewConstraints()
    }

    override func viewDidLoad() {
        super.viewDidLoad()

        keyboardView = KeyboardView()
        keyboardView.delegate = self
        keyboardView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboardView)
        NSLayoutConstraint.activate([
            keyboardView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            keyboardView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            keyboardView.topAnchor.constraint(equalTo: view.topAnchor),
            keyboardView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])

        loadDictionaryAndBuildEngine()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        applyKeyboardTypeForCurrentField()
    }

    override func textWillChange(_ textInput: UITextInput?) {}

    override func textDidChange(_ textInput: UITextInput?) {
        applyKeyboardTypeForCurrentField()
    }

    /// caret-move-corruption (ported from the Android fix for the same bug
    /// class — see NativeTypingEngine.onCaretMovedExternally's doc on the
    /// Android side for the full "wI'll" instead of "will" repro): UIKit
    /// calls this whenever the selection/caret changes, for ANY reason —
    /// including this controller's own insertText/deleteBackward calls, not
    /// just the user tapping elsewhere. selfEditDepth distinguishes the two:
    /// every textDocumentProxy mutation in this file goes through
    /// selfEdit(_:), which brackets it, so a selectionDidChange landing
    /// outside that bracket is a genuine external move (a tap, a hardware
    /// arrow key) and the in-progress word/pending-correction state must be
    /// dropped — otherwise a correction applied before the jump could later
    /// be revisited against whatever now sits at the new caret position.
    ///
    /// UNVERIFIED on a real device/simulator (no Xcode available in the
    /// environment this was written in — see ios/README.md's Status
    /// section): Apple does not formally document selectionDidChange firing
    /// synchronously within the same call stack as a textDocumentProxy
    /// mutation, though production keyboard extensions widely rely on this.
    /// If on-device testing shows it fires asynchronously instead, the
    /// selfEditDepth bracket here would need to become a short time-window
    /// check instead, mirroring the Android fix's own fallback for edits it
    /// can't bracket precisely.
    override func selectionDidChange(_ textInput: UITextInput?) {
        guard selfEditDepth == 0 else { return }
        typingEngine?.reset(atSentenceStart: false)
    }

    /// Wraps a block that issues one or more textDocumentProxy mutations, so
    /// the selectionDidChange callback(s) UIKit delivers for those mutations
    /// are not mistaken for an external caret move. Always call engine
    /// mutations BEFORE this (as all three call sites below already do) —
    /// this only brackets the real InputConnection-equivalent calls.
    private func selfEdit(_ body: () -> Void) {
        selfEditDepth += 1
        body()
        selfEditDepth -= 1
    }

    private func applyKeyboardTypeForCurrentField() {
        let traits = textDocumentProxy
        let isNumberField = traits.keyboardType == .numberPad || traits.keyboardType == .decimalPad
        let isPhoneField = traits.keyboardType == .phonePad
        keyboardView.setLayer(numeric: KeyboardLayout.wantsNumericKeypad(isNumberField: isNumberField, isPhoneField: isPhoneField))
    }

    private func loadDictionaryAndBuildEngine() {
        loadQueue.async { [weak self] in
            guard let self else { return }
            let bundle = Bundle(for: KeyboardViewController.self)
            let words: [String] = (bundle.url(forResource: "dict_full_en", withExtension: "txt"))
                .flatMap { try? Suggest.loadWords(from: $0) } ?? []
            let casingText: String = (bundle.url(forResource: "casing_en", withExtension: "txt"))
                .flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""

            let typoText: String = (bundle.url(forResource: "typo_map_en", withExtension: "txt"))
                .flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""

            let autocorrect = Autocorrect()
            autocorrect.extraTypos = Autocorrect.parseTypoMap(typoText)
            autocorrect.setDictionary(baseWords: words)
            let casing = CasingRules(table: CasingRules.parseTable(casingText))
            let suggest = Suggest(words: words)
            let engine = TypingEngine(autocorrect: autocorrect, casing: casing, suggest: suggest)

            DispatchQueue.main.async {
                self.typingEngine = engine
            }
        }
    }
}

// MARK: - KeyboardViewDelegate

extension KeyboardViewController: KeyboardViewDelegate {
    func keyboardView(_ view: KeyboardView, didTapCharacter ch: Character) {
        guard var engine = typingEngine else {
            selfEdit { textDocumentProxy.insertText(String(ch)) }
            return
        }
        if let edit = engine.onCharacter(ch) {
            apply(edit, insertedFallback: String(ch))
        } else {
            selfEdit { textDocumentProxy.insertText(String(ch)) }
        }
        typingEngine = engine
        refreshSuggestions()
    }

    func keyboardView(_ view: KeyboardView, didTapWordBoundary breaker: Character) {
        guard var engine = typingEngine else {
            selfEdit { textDocumentProxy.insertText(String(breaker)) }
            return
        }
        if breaker == " ", engine.currentWord.isEmpty {
            // Two spaces in a row (currentWord was already cleared by the
            // previous boundary) — offer the double-space-to-period edit.
            if let edit = engine.onSecondSpace() {
                apply(edit, insertedFallback: " ")
                typingEngine = engine
                refreshSuggestions()
                return
            }
        }
        if let edit = engine.onWordBoundary(breaker: breaker) {
            apply(edit, insertedFallback: String(breaker))
        } else {
            selfEdit { textDocumentProxy.insertText(String(breaker)) }
        }
        typingEngine = engine
        refreshSuggestions()
    }

    func keyboardViewDidTapBackspace(_ view: KeyboardView) {
        guard var engine = typingEngine else {
            selfEdit { textDocumentProxy.deleteBackward() }
            return
        }
        if !engine.currentWord.isEmpty {
            engine.onBackspaceWithinWord()
        }
        selfEdit { textDocumentProxy.deleteBackward() }
        typingEngine = engine
        refreshSuggestions()
    }

    func keyboardView(_ view: KeyboardView, didFinishGlide path: [GlidePoint], keyCenters: [Character: GlidePoint]) {
        guard var engine = typingEngine else { return }
        // Built per-gesture rather than kept resident: glides are infrequent
        // relative to key taps, and this reuses the engine's own already-loaded
        // word list rather than holding a second copy.
        let decoder = GlideDecoder(keyCenters: keyCenters, words: engine.dictionaryWords)
        guard let best = decoder.decode(path: path, max: 5).first else { return }
        selfEdit { textDocumentProxy.insertText(best + " ") }
        engine.reset(atSentenceStart: false)
        typingEngine = engine
        refreshSuggestions()
    }

    func keyboardView(_ view: KeyboardView, didTapSuggestion word: String) {
        // Replace the in-progress word with the tapped suggestion.
        guard var engine = typingEngine else { return }
        let toDelete = engine.currentWord.utf16.count
        selfEdit {
            for _ in 0..<toDelete { textDocumentProxy.deleteBackward() }
            textDocumentProxy.insertText(word + " ")
        }
        engine.reset(atSentenceStart: false)
        typingEngine = engine
        refreshSuggestions()
    }

    private func apply(_ edit: TypingEngine.Edit, insertedFallback: String) {
        selfEdit {
            switch edit {
            case .insert(let text):
                textDocumentProxy.insertText(text)
            case .replace(let deleteCount, let text):
                for _ in 0..<deleteCount { textDocumentProxy.deleteBackward() }
                textDocumentProxy.insertText(text)
            }
        }
    }

    private func refreshSuggestions() {
        guard let engine = typingEngine else { return }
        keyboardView.setSuggestions(engine.candidates(max: 3, restWhenEmpty: false))
    }
}
