#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Dictionary / thesaurus for the word before the caret (or a word typed in the mini
/// keyboard, or one passed with `open(tab: "define", argument:)`). Senses are grouped by part of
/// speech; tapping a synonym swaps it in for the word. Looked-up words go to the Wordbook.
/// Port of `ToolsTabDefine.kt` / `NativeDefineSheet.kt` over the data agent's `DefineLookup`.
final class DefineTab: ToolsTabBase, ToolsTab, ToolsTabArgumentReceiving {
    static let id = "define"
    static let title = "Define"
    static let symbol = "character.book.closed"

    private static let lookup = DefineLookup()
    private let search = SearchBarView(placeholder: "Look up a word")
    private var stack: UIStackView!
    private var epoch = 0
    private var fromField = ""   // the word as it appears before the caret, for synonym swaps

    override func build() {
        let outer = UIStackView()
        outer.axis = .vertical
        outer.spacing = 4
        addSubview(outer)
        outer.pinEdges(to: self, UIEdgeInsets(top: 8, left: 8, bottom: 0, right: 8))
        outer.addArrangedSubview(search)
        let holder = UIView()
        outer.addArrangedSubview(holder)
        stack = scrollingStack(spacing: 8)
        // scrollingStack pins its scroll view to self; re-home it below the search bar.
        if let scroll = stack.superview as? UIScrollView {
            scroll.removeFromSuperview()
            holder.addSubview(scroll)
            scroll.pinEdges(to: holder)
        }
        search.onTap = { [weak self] in
            guard let self else { return }
            self.showKeyboard(initial: self.search.query, onChange: { [weak self] q in self?.search.query = q },
                              onDone: { [weak self] in
                                  guard let self else { return }
                                  self.fromField = ""
                                  self.run(self.search.query)
                              })
        }
        search.onClear = { [weak self] in self?.search.query = ""; self?.render(nil) }
    }

    /// The panel delivers the argument right after `tabDidAppear`; look it up at once
    /// (the epoch check drops the field-word lookup that appear started).
    func receive(argument: String) {
        guard !argument.isEmpty else { return }
        fromField = DefineMath.lastWordToken(host.textBeforeCursor(64)) == argument ? argument : ""
        run(argument)
    }

    func tabDidAppear() {
        let w: String
        if let sel = host.selectedText(), !sel.isEmpty, !sel.contains(" ") { w = sel; fromField = "" } else {
            w = DefineMath.lastWordToken(host.textBeforeCursor(64))
            fromField = w
        }
        search.query = w
        if w.isEmpty { render(nil) } else { run(w) }
    }

    func tabWillDisappear() { epoch += 1; hideKeyboard() }

    private func run(_ q: String) {
        epoch += 1
        search.query = q
        Self.lookup.lookupAsync(q, lang: MultiLangDict.english, epoch: epoch) { [weak self] r in
            guard let self, r.epoch == self.epoch else { return }
            self.render(r)
            if r.entry != nil, !self.isPrivateField, Self.lookup.worthRecording(r.asked, lang: r.lang) {
                Self.lookup.recordAsync(r.asked, lang: r.lang)
            }
        }
    }

    private func render(_ r: DefineLookup.Query?) {
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        guard let r, !r.asked.isEmpty else {
            stack.addArrangedSubview(label("Type a word, or open Define with the cursor after a word.", color: ToolsStyle.dim))
            return
        }
        guard let e = r.entry else {
            stack.addArrangedSubview(label("No definition for \u{201C}\(r.asked)\u{201D}.", weight: .semibold))
            if !r.suggestions.isEmpty {
                stack.addArrangedSubview(label("Did you mean:", size: 13, color: ToolsStyle.dim))
                stack.addArrangedSubview(chips(r.suggestions) { [weak self] w in self?.fromField = ""; self?.run(w) })
            }
            return
        }
        let head = label(DictText.displayHeadword(e.word), size: 22, weight: .bold)
        head.accessibilityTraits = .header
        let speak = ToolsButton(nil, symbol: "speaker.wave.2") { [weak self] in self?.host.speak(e.word) }
        speak.accessibilityLabel = "Pronounce \(e.word)"
        speak.widthAnchor.constraint(equalToConstant: 48).isActive = true
        stack.addArrangedSubview(hstack([head, speak], fill: false))
        if !r.reading.isEmpty { stack.addArrangedSubview(label(r.reading, size: 13, color: ToolsStyle.dim)) }
        if r.asked.lowercased() != e.word.lowercased() {
            stack.addArrangedSubview(label(DictText.fromLine(r.asked, e.word), size: 13, color: ToolsStyle.dim))
        }
        for (pos, senses) in DictText.groupByPos(e.senses) {
            stack.addArrangedSubview(toolsHeader(DictText.posName(pos)))
            for (i, s) in senses.prefix(4).enumerated() {
                stack.addArrangedSubview(label("\(i + 1). \(s.gloss)", size: 15))
                if let ex = s.examples.first {
                    let exText = ex.count > DictText.examplesShort ? String(ex.prefix(DictText.examplesShort)) + "…" : ex
                    stack.addArrangedSubview(label("\u{201C}\(exText)\u{201D}", size: 13, color: ToolsStyle.dim))
                }
                let syn = Array(s.syn.prefix(DictText.defineSynMax))
                if !syn.isEmpty { stack.addArrangedSubview(chips(syn) { [weak self] w in self?.swap(w) }) }
            }
        }
    }

    private func chips(_ words: [String], _ tap: @escaping (String) -> Void) -> UIView {
        let s = UIScrollView()
        s.showsHorizontalScrollIndicator = false
        let row = UIStackView(arrangedSubviews: words.map { w in ToolsButton(w) { tap(w) } })
        row.spacing = 6
        s.addSubview(row)
        row.pinEdges(to: s)
        row.heightAnchor.constraint(equalTo: s.heightAnchor).isActive = true
        s.heightAnchor.constraint(equalToConstant: 40).isActive = true
        return s
    }

    /// Replaces the looked-up word before the caret with `synonym` (keeps a leading capital).
    private func swap(_ synonym: String) {
        let before = host.textBeforeCursor(64)
        guard !fromField.isEmpty, let plan = DefineMath.swapPlan(before, expect: fromField, synonym: synonym) else {
            host.commitText(synonym)
            return
        }
        host.deleteBackward(fromField.count)   // iOS deletes by character, not UTF-16 unit
        host.commitText(plan.1)
        fromField = plan.1
        host.vibrate("key")
        flash.show("Replaced with \u{201C}\(plan.1)\u{201D}", color: ToolsStyle.ok)
    }
}

/// Jot: save the selection or the whole field as a note (`JotCapture` -> `NoteStore`), with an
/// option to clear the field afterwards, undo, and recent notes. Port of `ToolsTabJot.kt`.
final class JotTab: ToolsTabBase, ToolsTab {
    static let id = "jot"
    static let title = "Jot"
    static let symbol = "square.and.pencil"

    private var stack: UIStackView!
    private var lastSaved: (id: String, cleared: String?)?

    override func build() { stack = scrollingStack() }
    func tabDidAppear() { render() }
    func tabWillDisappear() {}

    private func render() {
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        if isPrivateField {
            stack.addArrangedSubview(NoticeView(symbol: "lock", title: "Jot is off in private fields", body: "Nothing from password or private fields is saved."))
            return
        }
        let preview = JotCapture.pickText(selected: host.selectedText(), before: host.textBeforeCursor(JotCapture.jotBufferMax),
                                          after: host.textAfterCursor(JotCapture.jotBufferMax))
        stack.addArrangedSubview(label(preview.isEmpty ? "Type or select something to jot it down." : String(preview.prefix(160)),
                                       size: 14, color: preview.isEmpty ? ToolsStyle.dim : ToolsStyle.text, lines: 4))
        let clear = UISwitch()
        clear.isOn = prefs.bool(JotCapture.prefClearField, false)
        clear.onTintColor = ToolsStyle.accent
        clear.accessibilityLabel = "Clear the field after saving"
        clear.addAction(UIAction { [weak self, weak clear] _ in
            guard let self, let clear else { return }
            self.prefs.set(JotCapture.prefClearField, clear.isOn)
        }, for: .valueChanged)
        let cl = label("Clear the field after saving", size: 14)
        cl.isAccessibilityElement = false
        stack.addArrangedSubview(hstack([cl, clear], fill: false))
        var buttons: [UIView] = [ToolsButton("Open notes", symbol: "note.text") { [weak self] in _ = self?.host.openApp("notes") }]
        if let last = lastSaved {
            buttons.append(ToolsButton("Undo", symbol: "arrow.uturn.backward") { [weak self] in self?.undo(last) })
        }
        buttons.append(ToolsButton("Save note", symbol: "square.and.arrow.down", primary: true) { [weak self] in self?.save() })
        stack.addArrangedSubview(hstack(buttons))

        let recent = NoteStore.shared.list().prefix(5)
        if !recent.isEmpty {
            stack.addArrangedSubview(toolsHeader("Recent notes"))
            for n in recent {
                let b = ToolsButton(n.displayTitle) { [weak self] in _ = self?.host.openApp("notes/\(n.id)") }
                b.contentHorizontalAlignment = .leading
                b.accessibilityHint = n.snippet
                stack.addArrangedSubview(b)
            }
        }
    }

    private func save() {
        let sel = host.selectedText()
        let before = host.textBeforeCursor(JotCapture.jotBufferMax)
        let after = host.textAfterCursor(JotCapture.jotBufferMax)
        let clearField = prefs.bool(JotCapture.prefClearField, false) && (sel ?? "").isEmpty
        switch JotCapture.capture(selected: sel, before: before, after: after, field: host.field, clearField: clearField) {
        case .saved(let id, let title, let cleared):
            var removed: String?
            if cleared {
                removed = before + after
                host.replace(before: before.count, after: after.count, with: "")
            }
            lastSaved = (id, removed)
            host.vibrate("key")
            flash.show("Saved \u{201C}\(title)\u{201D}", color: ToolsStyle.ok)
        case .empty: flash.show("Nothing to save")
        case .blocked: flash.show("Jot is off in private fields")
        case .failed, .unavailable: flash.show("Couldn't save the note", color: ToolsStyle.warn)
        }
        render()
    }

    private func undo(_ last: (id: String, cleared: String?)) {
        _ = NoteStore.shared.delete(last.id)
        if let t = last.cleared, !t.isEmpty { host.commitText(t) }
        lastSaved = nil
        flash.show("Note removed")
        render()
    }
}

/// Words the keyboard has learned from you (`VernacularStore`, typing agent): review, forget
/// one, forget all; "never correct" adds a word to the never-correct list.
/// Port of `ToolsTabVernacular.kt`. Per-app pause needs the host app id, which iOS does not
/// expose to keyboards, so it is not offered.
final class VernacularTab: ToolsTabBase, ToolsTab {
    static let id = "vern"
    static let title = "Learned"
    static let symbol = "brain"

    private var stack: UIStackView!
    private var query = ""
    private let search = SearchBarView(placeholder: "Search learned words")

    override func build() {
        stack = scrollingStack(spacing: 6)
        search.onTap = { [weak self] in
            guard let self else { return }
            self.showKeyboard(initial: self.query, onChange: { [weak self] q in self?.query = q; self?.search.query = q; self?.render() })
        }
        search.onClear = { [weak self] in self?.query = ""; self?.render() }
    }

    func tabDidAppear() { render() }
    func tabWillDisappear() { hideKeyboard() }

    private func render() {
        stack.arrangedSubviews.forEach { if $0 !== search { $0.removeFromSuperview() } }
        if search.superview == nil { stack.addArrangedSubview(search) }
        let all = VernacularStore.list()
        let q = query.lowercased()
        let words = q.isEmpty ? all : all.filter { $0.word.lowercased().contains(q) }
        if all.isEmpty {
            stack.addArrangedSubview(label("No learned words yet. Words you type that aren't in the dictionary show up here once you've used them a few times.", color: ToolsStyle.dim))
            return
        }
        stack.addArrangedSubview(label("\(all.count) learned word\(all.count == 1 ? "" : "s")", size: 13, color: ToolsStyle.dim))
        for w in words.prefix(200) {
            let name = label("\(w.word)  ·  \(w.count)", size: 15)
            name.accessibilityLabel = "\(w.word), used \(w.count) times"
            let never = ToolsButton(nil, symbol: "checkmark.shield") { [weak self] in
                self?.host.addNeverCorrectWord(w.word)
                self?.flash.show("Won't autocorrect \u{201C}\(w.word)\u{201D}")
            }
            never.accessibilityLabel = "Never correct \(w.word)"
            let forget = ToolsButton(nil, symbol: "trash") { [weak self] in
                VernacularStore.forget(w.word)
                self?.flash.show("Forgot \u{201C}\(w.word)\u{201D}")
                self?.render()
            }
            forget.accessibilityLabel = "Forget \(w.word)"
            for b in [never, forget] { b.widthAnchor.constraint(equalToConstant: 48).isActive = true }
            stack.addArrangedSubview(hstack([name, never, forget], fill: false))
        }
        stack.addArrangedSubview(ToolsButton("Forget all learned words", symbol: "trash") { [weak self] in self?.confirmForgetAll() })
    }

    private func confirmForgetAll() {
        let box = UIView()
        box.backgroundColor = UIColor(white: 0, alpha: 0.88)
        let n = NoticeView(symbol: "exclamationmark.triangle", title: "Forget all learned words?", body: "This can't be undone.")
        let row = hstack([
            ToolsButton("Cancel") { [weak box] in box?.removeFromSuperview() },
            ToolsButton("Forget all", symbol: "trash", primary: true) { [weak self, weak box] in
                VernacularStore.forgetAll()
                box?.removeFromSuperview()
                self?.render()
            },
        ])
        let s = UIStackView(arrangedSubviews: [n, row])
        s.axis = .vertical
        s.spacing = 8
        box.addSubview(s)
        s.pinEdges(to: box, UIEdgeInsets(top: 12, left: 12, bottom: 12, right: 12))
        addSubview(box)
        box.pinEdges(to: self)
    }
}

/// Recently deleted text (`RecoveryBuffer`, memory only, off by default). Cards start masked:
/// tap reveals, Restore re-types it, Delete forgets it. Port of `ToolsTabRecovery.kt` /
/// `RecoveryHelpers.kt` (swipe-up/down cards became buttons plus VoiceOver actions).
final class RecoveryTab: ToolsTabBase, ToolsTab {
    static let id = "recover"
    static let title = "Recover"
    static let symbol = "arrow.uturn.backward.circle"

    private var stack: UIStackView!
    private var revealed = Set<String>()
    private var timer: Timer?

    override func build() { stack = scrollingStack(spacing: 8) }

    func tabDidAppear() {
        render()
        // Items expire; refresh while visible.
        timer = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in self?.render() }
    }

    func tabWillDisappear() {
        timer?.invalidate(); timer = nil
        revealed.removeAll()
    }

    private func render() {
        let window = prefs.string("recovery_window", "off")
        RecoveryBuffer.shared.refresh(prefs: prefs)
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        guard RecoveryBuffer.enabled(window) else {
            stack.addArrangedSubview(NoticeView(symbol: "arrow.uturn.backward.circle", title: "Recovery is off",
                                                body: "Turn on text recovery in Clackpad settings to keep text you delete for 60 seconds or 5 minutes. It stays in memory only.",
                                                actionTitle: "Open settings", action: { [weak self] in _ = self?.host.openApp("settings/recovery") }))
            return
        }
        let items = RecoveryBuffer.shared.list()
        if items.isEmpty { stack.addArrangedSubview(label(RecoveryBuffer.emptyText(window), color: ToolsStyle.dim)); return }
        for it in items { stack.addArrangedSubview(card(it)) }
        stack.addArrangedSubview(ToolsButton("Clear all", symbol: "trash") { [weak self] in
            RecoveryBuffer.shared.wipe()
            self?.render()
        })
    }

    private func card(_ it: RecoveryBuffer.Item) -> UIView {
        let st = RecoveryBuffer.cardState(it, revealed: revealed)
        let body = label(st.body, size: 15, color: st.masked ? ToolsStyle.dim : ToolsStyle.text, lines: 4)
        body.isUserInteractionEnabled = true
        body.addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(toggleReveal(_:))))
        body.accessibilityIdentifier = it.id
        body.accessibilityLabel = st.label
        body.accessibilityTraits = .button
        let restore = ToolsButton("Restore", symbol: "arrow.uturn.backward", primary: true) { [weak self] in self?.restore(it) }
        let del = ToolsButton("Delete", symbol: "trash") { [weak self] in
            RecoveryBuffer.shared.delete(id: it.id)
            self?.render()
        }
        let v = UIStackView(arrangedSubviews: [body, hstack([del, restore])])
        v.axis = .vertical
        v.spacing = 6
        v.isLayoutMarginsRelativeArrangement = true
        v.layoutMargins = UIEdgeInsets(top: 10, left: 10, bottom: 10, right: 10)
        v.backgroundColor = ToolsStyle.card
        v.layer.cornerRadius = 12
        return v
    }

    @objc private func toggleReveal(_ g: UITapGestureRecognizer) {
        guard let id = g.view?.accessibilityIdentifier else { return }
        if revealed.contains(id) { revealed.remove(id) } else { revealed.insert(id) }
        render()
    }

    private func restore(_ it: RecoveryBuffer.Item) {
        host.commitPastedText(it.text)
        RecoveryBuffer.shared.delete(id: it.id)
        host.vibrate("key")
        flash.show("Restored", color: ToolsStyle.ok)
        render()
    }
}

/// Extension tool tabs (`ext.<id>.<tab>`). Android renders an extension's declarative
/// `toolsTab` (text, buttons, a list, a bound option) and runs actions through `ActionRunner`.
/// The iOS extension registry and action runner (data agent) do not exist yet, so `install()`
/// registers nothing and the nav shows no extension tabs. See tools-parity.md.
final class ExtensionToolsTab: ToolsTabBase, ToolsTab {
    static let id = "ext"
    static let title = "Extension"
    static let symbol = "puzzlepiece.extension"

    /// Hook called by `ToolsPanelView.registerBuiltInTabs()`. When an `ExtensionRegistry` lands,
    /// set `ToolsPanelView.extensionTabs` and register one `ToolsTabRegistry.Entry` per tab here.
    static func install() {
        ToolsPanelView.extensionTabs = { [] }
    }

    override func build() {
        let n = NoticeView(symbol: "puzzlepiece.extension", title: "Extensions aren't available yet",
                           body: "Extension tool tabs aren't supported in this version of Clackpad for iPhone.")
        addSubview(n)
        n.pinEdges(to: self, UIEdgeInsets(top: 12, left: 12, bottom: 12, right: 12))
    }
    func tabDidAppear() {}
    func tabWillDisappear() {}
}
#endif
