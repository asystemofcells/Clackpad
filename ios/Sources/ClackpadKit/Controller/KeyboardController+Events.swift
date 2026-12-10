#if canImport(UIKit)
import UIKit
import ClackpadCore

/// BoardEvent handling: the iOS twin of HorizKeebService's `nativeListener`
/// (HorizKeebService.kt ~5330-5760) plus handleNativeToolsToken, performGestureAction,
/// hostKeyCombo / performCtrlAction and the host* caret helpers.
extension KeyboardController {

    func handle(_ e: BoardEvent) {
        // Query mode (strip search / quick jot): typed keys edit the query buffer, not the field.
        if search != nil, handleSearchEvent(e) { return }
        switch e {
        // ── typing ──────────────────────────────────────────────
        case .char(let ch):
            if state.ctrlHeld, let l = ch.lowercased().first, l.isLetter {
                handle(state.shift != .off ? .ctrlShiftCombo(String(l)) : .ctrlCombo(String(l)))
                return
            }
            editor.endScrub()
            if ch == "." || ch == "," || ch == "?" || ch == "!" { smartDismissed = "" }
            engine.onChar(ch)
            MacroRecorder.shared.record("commitText", .string(ch))
            RecoveryBuffer.shared.noteAuthored(ch)
            AnalyticsHooks.shared.key(field: state.field)
            if prefs.string("speech_echo", "off") == "char", !state.field.isPrivate { speech.speak(ch) }
            if state.shift == .once { state.shift = .off }
            afterEdit()
        case .backspace:
            editor.endScrub()
            engine.onBackspace()
            MacroRecorder.shared.record("deleteBack")
            RecoveryBuffer.shared.noteBackwardLoss(1)
            AnalyticsHooks.shared.backspace(field: state.field)
            afterEdit()
        case .backspaceScrub(let words):
            editor.scrub(words: words)
            if words != 0 { engine.onCaretMovedExternally(); RecoveryBuffer.shared.clearAuthored() }
            afterEdit()
        case .enter:
            editor.endScrub()
            engine.onEnter()
            if state.shift == .once { state.shift = .off }
            afterEdit()
        case .space:
            editor.endScrub()
            engine.onSpace()
            MacroRecorder.shared.record("commitText", .string(" "))
            RecoveryBuffer.shared.noteAuthored(" ")
            AnalyticsHooks.shared.key(field: state.field)
            if state.shift == .once { state.shift = .off }
            afterEdit()
        case .fixLoneI:
            engine.fixLoneI()
            afterEdit()
        case .glide(let points, let centers):
            editor.endScrub()
            engine.onGlide(points: points, keyCenters: centers, capsOn: state.shift != .off, capsLocked: state.shift == .locked)
            if state.shift == .once { state.shift = .off }
            afterEdit()
        case .suggestionPicked(let word, let replacing):
            engine.onSuggestionPicked(word: word, replacing: replacing)
            afterEdit()
        case .midWordSuggestionPicked(let word, let before, let after):
            engine.onMidWordSuggestionPicked(word: word, before: before, after: after)
            afterEdit()
        case .suggestionHeld(let word):
            openTab("define", argument: word)
        case .pendingChoiceTap(let keepTyped):
            engine.onPendingChoiceTap(keepTyped: keepTyped)
            afterEdit()
        case .glideAlternativePicked(let w):
            engine.onGlideAlternativeTap(w)
            afterEdit()
        case .prefixChanged:
            refreshChips(); render()
        case .feedback(let type):
            feedback(type)

        // ── caret / selection ────────────────────────────────────
        case .cursorMove(let dx, let dy):
            moveCursor(dx: dx, dy: dy)
        case .cursorClick(let secondary):
            // Android: a pad click needs a system pointer (Shizuku); a secondary click selects
            // the word. iOS keyboards cannot set a selection.
            if secondary { selectionUnsupported() }
        case .selectWordTap, .selectStart, .selectDrag, .selectionDragEnd:
            selectionUnsupported()
        case .fnKey(let k):
            fnKey(k)

        // ── tokens / panels ──────────────────────────────────────
        case .token(let t):
            token(t)
        case .tokenHeld(let t):
            tokenHeld(t)
        case .quickPullPicked(let token, let value):
            quickPull(token: token, value: value)
        case .rowOrderChanged(let items):
            prefs.set("row_items", items.joined(separator: ","))
        case .spacePull(let dir):
            switch dir {
            case "left": handle(.char("."))
            case "right": handle(.char(","))
            case "up": gestureAction("pause_vernacular", direction: 1)
            case "down": gestureAction("toggle_second_lang", direction: 1)
            default: break
            }
        case .gesture(let g):
            if let act = GestureBindings.action(for: g, prefs: prefs) {
                gestureAction(act, direction: GestureBindings.direction(of: g))
            }

        // ── modifiers / layers ───────────────────────────────────
        case .shiftChanged(let s):
            state.shift = s
            render()
        case .modifier(let m, let down):
            if m == "ctrl" { state.ctrlHeld = down; if down { state.altHeld = false } }
            else if m == "alt" { state.altHeld = down; if down { state.ctrlHeld = false } }
            render()
        case .ctrlCombo(let l):
            state.ctrlHeld = false
            if let act = CtrlComboMap.ctrlAction(letter: l, prefs: prefs) { ctrlAction(act) }
            render()
        case .ctrlShiftCombo(let l):
            state.ctrlHeld = false
            if state.shift == .once { state.shift = .off }
            if let act = CtrlComboMap.ctrlShiftAction(letter: l, prefs: prefs) {
                switch act {
                case "hidekb": hideKeyboard()
                case "emoji": openTab("emoji")
                case "tools": token("tools")
                case "onehand": cycleOneHand()
                default: ctrlAction(act)
                }
            }
            render()
        case .layerChanged(let l):
            state.layer = l
            if l == .letters { refreshAutoCap() }
            render()
        case .oneHanded(let side):
            setOneHanded(side)
        case .nextKeyboard:
            viewController?.advanceToNextInputMode()
        }
    }

    /// After any typing edit: re-arm autocap, refresh chips, re-render.
    func afterEdit() {
        refreshAutoCap()
        refreshChips()
        if let p = viewController?.textDocumentProxy {
            state.returnEnabled = FieldInfoBuilder.returnEnabled(state.field, hasText: p.hasText)
        }
        render()
    }

    // MARK: caret moves (hostMoveCursor / hostMoveCursorVert / fn keys)

    func moveCursor(dx: Int, dy: Int) {
        let b = editor.before(4000), a = editor.after(4000)
        // The visible context is often truncated (sentence / paragraph), so no clamping here:
        // UIKit stops the caret at the document edges itself.
        var off = dx
        if dy != 0 { off += TextNavigation.verticalOffset(before: b, after: a, lines: dy) }
        guard off != 0 else { return }
        editor.endScrub()
        editor.moveCaret(characters: off)
        MacroRecorder.shared.record("moveCursor", .int(off))
        engine.onCaretMovedExternally()
        afterEdit()
    }

    func fnKey(_ k: String) {
        let b = editor.before(4000), a = editor.after(4000)
        switch k {
        case "left": moveCursor(dx: -1, dy: 0)
        case "right": moveCursor(dx: 1, dy: 0)
        case "up": moveCursor(dx: 0, dy: -1)
        case "down": moveCursor(dx: 0, dy: 1)
        case "home": moveCursor(dx: -TextNavigation.lineBounds(before: b, after: a).toStart, dy: 0)
        case "end": moveCursor(dx: TextNavigation.lineBounds(before: b, after: a).toEnd, dy: 0)
        case "pgup": moveCursor(dx: 0, dy: -10)
        case "pgdn": moveCursor(dx: 0, dy: 10)
        case "tab":
            editor.insert("\t"); engine.onCaretMovedExternally(); afterEdit()
        case "esc":
            if rootView.toolsVisible { closeTools() }
        case "del", "delete":
            let n = a.isEmpty ? 0 : 1
            if n > 0 { editor.apply([.deleteAround(before: 0, after: 1)]); engine.onCaretMovedExternally(); afterEdit() }
        default:
            // F1..F12, Insert, PrtSc...: iOS keyboards can only insert text, not send key codes.
            flashUnsupported("fnkey", "\(k.uppercased()) can't be sent: iOS keyboards only type text")
        }
    }

    func wordJump(_ dir: Int) {
        let off = TextNavigation.wordJumpOffset(before: editor.before(300), after: editor.after(300), direction: dir)
        if off != 0 { moveCursor(dx: off, dy: 0) }
    }

    func selectionUnsupported() {
        flashUnsupported("select", "iOS keyboards can't select text: touch and hold in the app instead")
    }

    // MARK: ctrl actions (performCtrlAction)

    func ctrlAction(_ action: String) {
        switch action {
        case "copy":
            guard let sel = viewController?.textDocumentProxy.selectedText, !sel.isEmpty else { return flash("Nothing selected") }
            copyToPasteboard(text: sel)
            feedback("action")
        case "cut":
            guard let sel = viewController?.textDocumentProxy.selectedText, !sel.isEmpty else { return flash("Nothing selected") }
            guard hasFullAccess else { return flash("Cut needs Allow Full Access") }
            copyToPasteboard(text: sel)
            editor.deleteBackward(count: 1)       // deletes the whole selection
            engine.onCaretMovedExternally()
            feedback("action"); afterEdit()
        case "paste":
            guard hasFullAccess else { return flash("Paste needs Allow Full Access") }
            guard let text = UIPasteboard.general.string, !text.isEmpty else { return flash("Clipboard is empty") }
            editor.selfEdit { engine.smartPaste(text) }
            engine.onCaretMovedExternally()
            RecoveryBuffer.shared.clearAuthored()
            feedback("action"); afterEdit()
        case "selectall":
            selectionUnsupported()
        case "undo", "redo":
            // UITextDocumentProxy exposes no undo manager; the host's own shake/3-finger undo works.
            flashUnsupported("undo", "Undo isn't open to keyboards: swipe left with three fingers in the app")
        default: break
        }
    }

    // MARK: gestures (performGestureAction)

    func gestureAction(_ act: String, direction: Int) {
        switch act {
        case "undo", "redo", "copy", "paste", "cut", "selectall": ctrlAction(act)
        case "hidekb": hideKeyboard()
        case "emoji": openTab("emoji")
        case "tools": token("tools")
        case "onehand": cycleOneHand()
        case "wordjump": wordJump(direction)
        case "volume":
            flashUnsupported("volume", "Keyboards can't change the volume on iOS")
        case "toggle_second_lang":
            let d = NativeTypingEngine.decideLangSwitch(currentLang2: prefs.string("lang2", "off"),
                                                        lastLang2: prefs.string("lang2_last", ""))
            if let target = d.newLang2 {
                let cur = prefs.string("lang2", "off")
                if cur != "off" && target == "off" { prefs.set("lang2_last", cur) }
                prefs.set("lang2", target)
                state.secondLanguage = target
                bg.async { [weak self] in
                    guard let self else { return }
                    self.engine.applyLangSwitch(target)
                    DispatchQueue.main.async {
                        self.board.reloadConfig(self.prefs)
                        self.feedback("action")
                        self.flash(d.flashMessage)
                        self.engine.refreshSuggestions()
                    }
                }
            } else {
                flash(d.flashMessage)
            }
        case "pause_vernacular":
            bg.async { [weak self] in
                guard let self else { return }
                let paused = self.engine.toggleVernPauseHere()
                DispatchQueue.main.async {
                    self.feedback("action")
                    self.state.vernacularPaused = paused
                    self.flash(paused ? "Vernacular paused" : "Vernacular ON")
                }
            }
        default: break
        }
    }

    func hideKeyboard() {
        closeTools()
        viewController?.dismissKeyboard()
    }

    // MARK: one-handed (hostSetOneHand / cycleOneHand)

    func setOneHanded(_ side: String) {
        if side == "off" { prefs.set("one_hand_mult", 0) }
        else {
            let m = prefs.int("one_hand_mult", 0)
            prefs.set("one_hand_mult", m > 0 ? m : 2)
            prefs.set("one_hand_side", side == "left" ? "left" : "right")
        }
        board.reloadConfig(prefs); updateHeight(); render()
    }

    func cycleOneHand() {
        let m = prefs.int("one_hand_mult", 0)
        let next: Int
        switch m { case 0: next = 2; case 2: next = 3; case 3: next = 4; default: next = 0 }
        prefs.set("one_hand_mult", next)
        board.reloadConfig(prefs); updateHeight(); render()
    }

    // MARK: tokens (handleNativeToolsToken / handleNativeToolsTokenLongPress)

    func token(_ t: String) {
        // Search tokens only mean something while a search is open (handled before this point); a late one is dropped.
        if t.hasPrefix("search:") { return }
        // The edit overlay's caret / delete / note buttons.
        if t.hasPrefix("edit:") { return editCommand(t) }
        bg.async { [engine] in engine.flushAndSave() }
        switch t {
        case "tools":
            if rootView.toolsVisible { closeTools() } else { openTab(lastTab) }
        case "sym", "punct":
            state.layer = state.layer == .letters ? .symbols : .letters
            if state.shift != .locked { state.shift = .off }
            render()
        case "pad":
            state.layer = state.layer == .numpad ? .letters : .numpad
            render()
        case "settings":
            if !openApp("settings") { flash("Open Clackpad to change settings") }
        case "hide", "collapse":
            hideKeyboard()
        case "globe":
            viewController?.advanceToNextInputMode()
        case "complete":
            aiCompleteChipTap()
        case "proofread":
            proofread()
        case "landport_mode_next":
            openTab("emoji")
        case "landport_mode_prev":
            // The console's "< mode >" switcher: Android only wires "next" (Emoji). "Back" from a tool is closing it.
            if rootView.toolsVisible { closeTools() }
        case "blank":
            break   // a spacer tile
        default:
            if t.hasPrefix("action:") { return smartChipTap(String(t.dropFirst("action:".count))) }
            if BoardTokens.tabTokens.contains(t) || t.hasPrefix("ext.") {
                if rootView.toolsVisible && currentTab == t { closeTools() } else { openTab(t) }
            } else {
                flash("Coming to iOS soon")
            }
        }
    }

    func tokenHeld(_ t: String) {
        switch t {
        case "tools": openTab("float")
        case "jot": openTab("jot")
        default: token(t)
        }
    }

    func quickPull(token: String, value: String) {
        switch token {
        case "clip", "emoji", "sym", "punct":
            commitPastedText(value)
            feedback("action")
        case "fn":
            fnKey(value.lowercased())
            feedback("action")
        case "hand":
            if let m = Int(value) {
                prefs.set("one_hand_mult", m)
                feedback("action")
                board.reloadConfig(prefs); updateHeight(); render()
            }
        default: break
        }
    }

    // MARK: smart action chips (onSmartChipOpen / onSmartChipCopy / onSmartChipDismiss)

    func smartChipTap(_ label: String) {
        guard let m = smartMatch else { return }
        switch label {
        case "Copy":
            copyToPasteboard(text: m.text)
            flash("Copied")
        case "Dismiss":
            smartDismissed = m.text
            smartMatch = nil
            refreshChips(); render()
        default:
            // The phone chip is "the share sheet but made intelligent": a list of apps that can act on the number.
            if m.type == "phone" { return openSmartActionApps(phone: m.text) }
            if let s = SmartActionLinks.url(type: m.type, text: m.text), SmartActionLinks.isSafeURL(s), let url = URL(string: s) {
                if !URLOpener.open(url, from: viewController) { flash("iOS didn't let the keyboard open that") }
            }
        }
    }

    // MARK: AI complete chip (doAiCompleteChipTap)

    func aiCompleteChipTap() {
        guard !state.field.isPrivate else { return }
        guard ProStatus.isUnlocked(prefs) else { return flash("Clackpad Pro perk") }
        let context = editor.before(500)
        guard !context.isEmpty else { return }
        state.actionChips.removeAll { $0 == "Complete" }
        render()
        AIService.shared.complete(context) { [weak self] r in
            guard let self, case .success(let text) = r, !text.isEmpty else { return }
            let needsLead = !(self.editor.before(1).hasSuffix(" "))
            self.editor.insert((needsLead ? " " : "") + text)
            self.engine.onCaretMovedExternally()
            self.feedback("suggest")
            self.afterEdit()
        }
    }

    // MARK: proofread chip (doProofread)

    func proofread() {
        let f = state.field
        guard !f.isPrivate, !f.isRawText else { return }
        let before = editor.before(4000)
        guard !before.isEmpty else { return }
        guard let fixed = ProofreadBridge.fix(before, capitalise: f.caps != .none && prefs.bool("autocap_on", true)),
              fixed != before else { return }
        editor.apply([.replace(before: before.count, text: fixed)])
        engine.onCaretMovedExternally()
        proofreadWouldChange = false
        afterEdit()
    }

    // MARK: translate as you type (maybeAutoTranslateBoundary / applyAutoTranslation)

    func maybeAutoTranslate() {
        let mode = prefs.string("auto_translate", "off")
        guard AutoTranslate.eligible(proUnlocked: ProStatus.isUnlocked(prefs), mode: mode, privateField: state.field.isPrivate),
              let seg = AutoTranslate.closedSegment(text: editor.before(4000), mode: mode, last: atrLast) else { return }
        atrLast = seg
        let target = prefs.string("translate_lang", "es")
        AIService.shared.translateOnDevice(seg, to: target) { [weak self] r in
            guard let self, case .success(let out) = r else { return }
            let window = self.editor.before(AutoTranslate.windowLength(source: seg))
            guard let op = AutoTranslate.swap(window: window, source: seg, translated: out) else { return }
            self.editor.apply([op])
            self.atrLast = out.trimmingCharacters(in: .whitespacesAndNewlines)
            self.engine.onCaretMovedExternally()
            self.afterEdit()
        }
    }
}
#endif
