#if canImport(UIKit)
import UIKit
import ClackpadCore

// MARK: - EngineHost (HorizKeebService's `engineHost`, ~4990-5110)

extension KeyboardController: EngineHost {
    public func textBeforeCursor(_ n: Int) -> String { editor.before(n) }
    public func textAfterCursor(_ n: Int) -> String { editor.after(n) }

    public func apply(_ ops: [EditOp]) {
        editor.apply(ops)
    }

    public func setPendingChoice(_ c: PendingChoice?) { state.pendingChoice = c; render() }
    public func setGlideAlternatives(_ g: GlideAlternatives?) { state.glideAlternatives = g; render() }

    public func setWordState(prefix: String, tail: String) {
        state.wordPrefix = prefix
        state.wordTail = tail
        render()
    }

    public func setSuggestions(_ words: [String]) {
        // P2.1: nothing from a private field ever reaches the strip.
        state.suggestions = state.field.isPrivate ? [] : words
        render()
    }

    public func flash(_ msg: String) { state.flash = msg; render() }

    public func feedback(_ type: String) {
        let plan = FeedbackPlan.make(type: type, prefs: prefs, pro: ProStatus.isUnlocked(prefs))
        if let h = plan.haptic { haptics.play(h, customJSON: prefs.optionalString("custom_haptic")) }
        if let s = plan.sound { sounds.play(s, prefs: prefs) }
    }

    public func speak(_ text: String) {
        guard !state.field.isPrivate else { return }
        speech.speak(text)
    }

    public func addNeverCorrectWord(_ w: String) {
        _ = UserCorrections.addNever(prefs, w)
        engine.applyPrefs(prefs)
    }

    public func clipboardTop() -> String? {
        guard hasFullAccess else { return nil }
        return ClipStore.shared.list().first?.text
    }

    public func aiPredict(prefix: String, onResult: @escaping (String?) -> Void) {
        guard prefs.bool("ai_predict", false), !state.field.isPrivate else { return onResult(nil) }
        let before = editor.before(200)
        guard !before.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return onResult(nil) }
        AIService.shared.predictNextWord(context: before, completion: onResult)
    }

    public func onProofreadProbe(recent: String, atFieldStart: Bool) {
        let f = state.field
        let would = !f.isPrivate && !f.isRawText &&
            ProofreadBridge.wouldChange(recent, atFieldStart: atFieldStart,
                                        capitalise: f.caps != .none && prefs.bool("autocap_on", true))
        guard would != proofreadWouldChange else { return }
        proofreadWouldChange = would
        refreshChips(); render()
    }

    public func background(_ block: @escaping () -> Void) { bg.async(execute: block) }
    public func main(_ block: @escaping () -> Void) { DispatchQueue.main.async(execute: block) }
}

// MARK: - ToolsHost (HorizKeebService's ToolsHost implementation)

extension KeyboardController: ToolsHost {
    public func commitText(_ text: String) {
        guard !text.isEmpty else { return }
        editor.insert(text)
        MacroRecorder.shared.record("commitText", .string(text))
        engine.onCaretMovedExternally()
        afterEdit()
    }

    /// Text the user did not type (clips, emoji, GIF names, recovery): never recorded in a macro.
    public func commitPastedText(_ text: String) {
        guard !text.isEmpty else { return }
        editor.insert(text)
        engine.onCaretMovedExternally()
        RecoveryBuffer.shared.clearAuthored()
        afterEdit()
    }

    public func deleteBackward(_ count: Int) {
        editor.deleteBackward(count: count)
        MacroRecorder.shared.record("deleteBack")
        engine.onCaretMovedExternally()
        afterEdit()
    }

    public func selectedText() -> String? { viewController?.textDocumentProxy.selectedText }

    public func replace(before: Int, after: Int, with text: String) {
        editor.replace(before: before, after: after, with: text)
        engine.onCaretMovedExternally()
        afterEdit()
    }

    public func moveCaret(_ offset: Int) {
        guard offset != 0 else { return }
        editor.moveCaret(characters: offset)
        MacroRecorder.shared.record("moveCursor", .int(offset))
        engine.onCaretMovedExternally()
        afterEdit()
    }

    public var field: FieldInfo { state.field }

    public func closeTools() {
        guard rootView.toolsVisible else { return }
        toolsEpoch += 1
        rootView.hideTools()
        currentTab = nil
        render()
    }

    public func openTab(_ id: String) { openTab(id, argument: nil) }

    /// Opens the tools panel on `id`. `argument` (e.g. the held word for Define) is copied to
    /// the tab by the panel when it supports it; see controller-api.md.
    func openTab(_ id: String, argument: String?) {
        if !id.hasPrefix("ext."), ToolsTabRegistry.entry(id) == nil, !ToolsTabRegistry.entries.isEmpty {
            flash(id == "float" ? "A floating keyboard isn't possible on iOS" : "Not available on iOS")
            return
        }
        let panel: ToolsPanelView
        if let p = toolsPanel { panel = p } else {
            panel = ToolsPanelView(host: self, prefs: prefs)
            panel.onClose = { [weak self] in self?.closeTools() }
            toolsPanel = panel
        }
        endSearch()   // a tools tab and a running query both own the board: the newer request wins
        toolsEpoch += 1
        toolsArgument = argument
        rootView.showTools(panel)
        panel.open(tab: id, argument: argument)
        currentTab = id
        if id != "float" { lastTab = id }
        render()
    }

    public func vibrate(_ type: String) { feedback(type) }

    public func toast(_ msg: String) { flash(msg) }

    @discardableResult
    public func openApp(_ path: String) -> Bool {
        let clean = path.hasPrefix("/") ? String(path.dropFirst()) : path
        guard let url = URL(string: "clackpad://" + clean), URLOpener.open(url, from: viewController) else {
            // Never a button that does nothing: say where the thing is.
            flash("Open the Clackpad app to do that")
            return false
        }
        return true
    }

    public var isPro: Bool { ProStatus.isUnlocked(prefs) }

    public func copyToPasteboard(text: String) {
        guard hasFullAccess else { return flash("Copy needs Allow Full Access") }
        UIPasteboard.general.string = text
        pasteboard.noteOwnCopy(text)
    }

    public func copyToPasteboard(imageData: Data, uti: String) -> Bool {
        guard hasFullAccess else { return false }
        UIPasteboard.general.setData(imageData, forPasteboardType: uti)
        pasteboard.noteOwnCopy(nil)
        return true
    }

    public func aiSupported() -> Bool { AIService.shared.isSupported(prefs: prefs) }

    public func aiRewrite(_ text: String, tone: String, completion: @escaping (Result<String, Error>) -> Void) {
        guard !state.field.isPrivate else { return completion(.failure(AIServiceError.privateField)) }
        AIService.shared.rewrite(text, tone: tone, completion: completion)
    }

    public func aiComplete(_ context: String, completion: @escaping (Result<String, Error>) -> Void) {
        guard !state.field.isPrivate else { return completion(.failure(AIServiceError.privateField)) }
        AIService.shared.complete(context, completion: completion)
    }

    public func translate(_ text: String, to lang: String, completion: @escaping (Result<String, Error>) -> Void) {
        guard !state.field.isPrivate else { return completion(.failure(AIServiceError.privateField)) }
        AIService.shared.translate(text, to: lang, completion: completion)
    }
}
#endif
