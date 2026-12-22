#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Strip search (query mode) and the edit overlay's `edit:` tokens. iOS twin of
/// HorizKeebService's `doOpenKeyboardSearch`, `doSearchQuery`, `doSearchResultTap`, `doSearchSubmit`,
/// `exitSearch`, `closeKeyboardSearch`, the Jot capture block, and `onEdit*` handlers.
///
/// The board only draws query mode (`BoardState.queryMode/queryText/queryPlaceholder/queryResults`) and sends
/// `.token("search:close")` / `.token("search:pick:<i>")`. Everything else lives here: while a search is open
/// `handle(_:)` routes typed keys and backspace into `KeyboardSearchSession` (Core) instead of the field, and
/// never reaches the typing engine, so glide, autocorrect, learning and recovery never see the query.
extension KeyboardController {

    // MARK: ToolsHost search API

    public func openKeyboardSearch(kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String,
                                   callback: KeyboardSearchCallback?) -> Bool {
        guard viewController != nil else { return false }
        if kind == .jot, JotCapture.blocked(state.field) {
            flash("Notes are off in password and private fields")
            return false
        }
        let prior = search != nil ? toolsTabBeforeSearch : nil
        if search != nil { endSearch() }
        let fromPanel = rootView.toolsVisible
        toolsTabBeforeSearch = fromPanel ? currentTab : prior
        if fromPanel {
            // Hidden, not closed: the tab stays alive so its state (and the callback it handed over) survives.
            toolsEpoch += 1
            rootView.hideTools()
        }
        searchCallback = KeyboardSearchSession.isTabOwned(kind) ? callback : nil
        search = KeyboardSearchSession(kind: kind, tabId: tabId, placeholder: placeholder, initialQuery: initialQuery)
        jot = kind == .jot ? JotSearchMachine() : nil
        editor.endScrub()
        if state.shift != .locked { state.shift = .off }
        if state.layer == .numpad { state.layer = .letters }
        syncSearchState()
        runSearch()   // the seed: Android fires onSearchQueryChanged once on open
        return true
    }

    public func setKeyboardSearchResults(_ labels: [String]) {
        guard search != nil else { return }   // a late push after the search closed is stale
        setSearchResults(labels)
    }

    public func closeKeyboardSearch() { finishTabSearch {} }

    // MARK: state

    /// Mirrors the session into the board's query-mode fields.
    func syncSearchState() {
        if let s = search {
            state.queryMode = s.kind.rawValue
            state.queryText = s.query
            state.queryPlaceholder = s.placeholder
            state.queryResults = s.results
        } else {
            state.queryMode = ""
            state.queryText = ""
            state.queryPlaceholder = ""
            state.queryResults = []
        }
        render()
    }

    func setSearchResults(_ labels: [String]) {
        guard var s = search else { return }
        s.setResults(labels)
        search = s
        syncSearchState()
    }

    /// Leaves query mode. A half-typed jot is filed as a note rather than eaten (`rescueJotBuffer`).
    func endSearch() {
        guard let s = search else { toolsTabBeforeSearch = nil; return }
        if s.kind == .jot, let j = jot, j.shouldRescue(buffer: s.query) {
            if let note = (try? NoteStore.shared.create(JotCapture.normalize(s.query))) ?? nil {
                jotLast = (note.id, nil)
                flash("Jot saved to Notes")
            }
        }
        jotDismiss?.cancel()
        jotDismiss = nil
        searchGen += 1
        search = nil
        searchCallback = nil
        jot = nil
        smartApps = []
        toolsTabBeforeSearch = nil
        syncSearchState()
    }

    /// Leaves query mode, runs `body` (the tab's reaction), then shows the tab that was open before, unless the
    /// reaction moved the panel itself (`exitSearchToPanel`).
    func finishTabSearch(_ body: () -> Void) {
        let tab = toolsTabBeforeSearch
        endSearch()
        let epoch = toolsEpoch
        body()
        if toolsEpoch == epoch, let tab { openTab(tab) }
    }

    // MARK: events while searching

    /// True when the event was consumed by the query (or swallowed because it makes no sense in a query).
    func handleSearchEvent(_ e: BoardEvent) -> Bool {
        switch e {
        case .char(let ch):
            searchInput(.text(ch))
            if state.shift == .once { state.shift = .off; render() }
            return true
        case .space: searchInput(.space); return true
        case .backspace: searchInput(.backspace); return true
        case .backspaceScrub(let words):
            if words > 0 { searchDeleteWord() }
            return true
        case .enter: searchInput(.enter); return true
        case .token(let t):
            if let tok = KeyboardSearchSession.parse(token: t) {
                switch tok {
                case .close: searchClose()
                case .pick(let i): if let s = search { perform(s.tap(index: i)) }
                }
                return true
            }
            // Layer keys type into the query; edit-overlay tokens act on the field.
            if t == "sym" || t == "punct" || t == "pad" || t == "blank" || t.hasPrefix("edit:") { return false }
            endSearch()   // any other token (tools, a tab, hide) wins over the query
            return false
        case .tokenHeld, .quickPullPicked:
            endSearch()
            return false
        case .ctrlCombo, .ctrlShiftCombo:
            state.ctrlHeld = false; render()
            return true
        // Nothing here may reach the field or the typing engine: no glide, no suggestions, no caret moves.
        case .fixLoneI, .glide, .suggestionPicked, .midWordSuggestionPicked, .suggestionHeld, .pendingChoiceTap,
             .glideAlternativePicked, .prefixChanged, .cursorMove, .cursorClick, .selectWordTap, .selectStart,
             .selectDrag, .selectionDragEnd, .fnKey, .spacePull:
            return true
        default:
            return false   // shift, layer, modifiers, one-handed, globe, feedback, gestures behave as usual
        }
    }

    private func searchInput(_ input: KeyboardSearchSession.Input) {
        guard var s = search else { return }
        let outcome = s.apply(input)
        search = s
        switch outcome {
        case .none: break
        case .queryChanged: syncSearchState(); runSearch()
        case .submit: searchSubmit()
        case .exit: searchBack()
        }
    }

    private func searchDeleteWord() {
        guard var s = search else { return }
        let outcome = s.deleteWord()
        search = s
        switch outcome {
        case .queryChanged: syncSearchState(); runSearch()
        case .exit: searchBack()
        default: break
        }
    }

    private func searchSubmit() {
        guard let s = search else { return }
        if s.kind == .jot { jotDo { $0.submit() }; return }
        perform(s.submit())
    }

    /// The ✕ box (`onSearchCloseRequested` then `exitSearch`).
    private func searchClose() {
        guard let s = search else { return }
        if s.kind == .jot, !s.query.isEmpty { jotDo { $0.closeRequested(hasText: true) }; return }
        searchBack()
    }

    /// Backspace on an empty buffer, or the ✕ with nothing typed (`exitSearch`).
    private func searchBack() {
        guard let s = search else { return }
        switch s.kind {
        case .jot: jotDo { $0.back(hasText: !s.query.isEmpty) }
        case .smartActionApps: endSearch()
        default: finishTabSearch {}
        }
    }

    // MARK: searching

    /// Runs the search for the current buffer (`doSearchQuery`).
    func runSearch() {
        guard let s = search else { return }
        switch s.kind {
        case .jot:
            jotDo { $0.queryChanged(s.query) }
        case .clip, .stickers, .gif, .text:
            searchCallback?.onQueryChanged(s.query)
        case .smartActionApps:
            setSearchResults(KeyboardSearchSession.filterLabels(smartApps.map(\.label), query: s.query))
        case .emoji, .dict:
            searchGen += 1
            let gen = searchGen
            let kind = s.kind
            let q = s.query.trimmingCharacters(in: .whitespaces)
            if q.isEmpty { setSearchResults([]); return }
            let lookup = defineLookup
            let cap = KeyboardSearchSession.maxResults
            bg.async { [weak self] in
                let hits = kind == .emoji ? EmojiCatalog.search(q) : lookup.headwords(q, limit: cap)
                DispatchQueue.main.async {
                    guard let self, gen == self.searchGen, self.search?.kind == kind else { return }
                    self.setSearchResults(Array(hits.prefix(cap)))
                }
            }
        }
    }

    /// A tap on a result, or Enter's top hit (`doSearchResultTap`).
    func perform(_ a: KeyboardSearchSession.Action) {
        switch a {
        case .insertEmoji(let v):
            commitText(v)   // stays open: picking several in a row is the normal case
            EmojiCatalog.recordRecent(prefs, v, isPrivate: state.field.isPrivate)
        case .define(let w):
            endSearch()
            openTab("define", argument: w)
        case .callbackTap(let i):
            let cb = searchCallback
            finishTabSearch { cb?.onResultTap(i) }
        case .done(let q):
            let cb = searchCallback
            finishTabSearch { cb?.onDone(q) }
        case .openApp(let label):
            let entry = smartApps.first { $0.label == label }
            endSearch()
            if let entry, SmartActionLinks.isSafeURL(entry.url), let url = URL(string: entry.url) {
                if !URLOpener.open(url, from: viewController) { flash("iOS didn't let the keyboard open that") }
            }
        case .jotChip(let v):
            jotDo { $0.chip(v) }
        case .ignore:
            break
        }
    }

    // MARK: phone number app list (openSmartActionApps)

    /// The phone chip's list of apps that can act on a number. iOS cannot ask which apps are installed, so the list is
    /// fixed (Call, WhatsApp, Messages, Telegram, Signal); one that is not installed opens its web page instead.
    func openSmartActionApps(phone: String) {
        smartDismissed = phone
        smartMatch = nil
        refreshChips()
        if search != nil { endSearch() }
        smartApps = SmartActionLinks.appLaunchURLs(phone: phone)
        var s = KeyboardSearchSession(kind: .smartActionApps, tabId: "")
        s.setResults(smartApps.map(\.label))
        search = s
        syncSearchState()
    }

    // MARK: quick jot (the Jot block of HorizKeebService)

    func jotDo(_ step: (inout JotSearchMachine) -> [JotSearchMachine.Effect]) {
        guard var m = jot else { return }
        let effects = step(&m)
        jot = m
        for e in effects {
            switch e {
            case .setResults(let r): setSearchResults(r)
            case .saveBuffer: saveJotBuffer()
            case .end: jotDismiss?.cancel(); jot = nil; endSearch()
            case .undoLast: undoJot()
            case .typeIntoField(let t): commitText(t)
            }
        }
    }

    private func saveJotBuffer() {
        guard let s = search else { return }
        let text = JotCapture.normalize(s.query)
        if text.isEmpty { return flash("Type something to save") }
        guard let note = (try? NoteStore.shared.create(text)) ?? nil else { return flash("Could not save that note") }
        jotLast = (note.id, nil)
        var m = jot ?? JotSearchMachine()
        let effects = m.saved()
        jot = m
        // The band now says what happened: a fresh, empty query with the message as its placeholder.
        search = KeyboardSearchSession(kind: .jot, tabId: s.tabId, placeholder: "Saved \u{201C}\(JotCapture.confirmTitle(note))\u{201D}")
        syncSearchState()
        for case .setResults(let r) in effects { setSearchResults(r) }
        jotDismiss?.cancel()
        let work = DispatchWorkItem { [weak self] in
            if self?.jot?.phase == .saved { self?.jotDo { _ in [.end] } }
        }
        jotDismiss = work
        DispatchQueue.main.asyncAfter(deadline: .now() + JotSearchMachine.savedBandSeconds, execute: work)
    }

    private func undoJot() {
        guard let last = jotLast else { return }
        jotLast = nil
        if NoteStore.shared.delete(last.noteId) != nil, let t = last.restoreText { commitPastedText(t) }
    }

    // MARK: edit overlay tokens

    /// `edit:word:±1`, `edit:doc:start|end`, `edit:select:*`, `edit:delete:*`, `edit:note`.
    func editCommand(_ token: String) {
        guard let cmd = EditCommand.parse(token: token) else { return flash("Not available on iOS") }
        switch cmd.plan(before: editor.before(4000), after: editor.after(4000)) {
        case .moveCaret(let n):
            moveCursor(dx: n, dy: 0)
        case .moveToEdge(let forward):
            moveToEdge(forward: forward, attempts: 40)
        case .delete(let before, let after):
            editor.endScrub()
            editor.apply([.deleteAround(before: before, after: after)])
            MacroRecorder.shared.record("deleteBack")
            if before > 0 { RecoveryBuffer.shared.noteBackwardLoss(before) }
            engine.onCaretMovedExternally()
            feedback("action")
            afterEdit()
        case .selectionUnsupported:
            // The overlay button tells the user every time: a keyboard cannot select text on iOS.
            flash(EditCommand.selectionFlash)
        case .saveNote:
            saveFieldAsNote()
        case .nothing:
            break
        }
    }

    /// The proxy shows only the text near the caret, so a jump to the start or end of the document repeats until
    /// nothing is left on that side (UIKit clamps at the edge).
    private func moveToEdge(forward: Bool, attempts: Int) {
        let ctx = forward ? editor.after(4000) : editor.before(4000)
        guard attempts > 0, !ctx.isEmpty else {
            engine.onCaretMovedExternally()
            afterEdit()
            return
        }
        editor.endScrub()
        editor.moveCaret(characters: forward ? ctx.count : -ctx.count)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [weak self] in
            self?.moveToEdge(forward: forward, attempts: attempts - 1)
        }
    }

    /// `edit:note` (doJotSaveField): the selection, else the text around the caret, becomes a note.
    func saveFieldAsNote() {
        let outcome = JotCapture.capture(selected: viewController?.textDocumentProxy.selectedText,
                                         before: editor.before(JotCapture.fieldReadMax), after: editor.after(JotCapture.fieldReadMax),
                                         field: state.field, clearField: false)
        switch outcome {
        case .saved(let id, let title, _):
            jotLast = (id, nil)
            feedback("action")
            flash("Saved \u{201C}\(title)\u{201D} to Notes")
        case .empty: flash("Nothing to save")
        case .blocked: flash("Notes are off in password and private fields")
        case .failed, .unavailable: flash("Could not save that note")
        }
    }
}
#endif
