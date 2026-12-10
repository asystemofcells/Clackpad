#if canImport(UIKit)
import UIKit
import ClackpadCore

/// AI rewrite (tones) and translate. Works on the selection, or else on the text before the
/// caret (`AiTabLogic.context`). The panel shows the result first; Insert puts it back.
/// Port of `ToolsTabAi.kt` (cards/glyph art are simplified to tone buttons with SF Symbols).
/// iOS: requests go through `host.aiRewrite / translate` (the controller picks the on-device
/// model or the user's own key); without Full Access a network model is unavailable.
final class AiTab: ToolsTabBase, ToolsTab {
    static let id = "ai"
    static let title = "AI"
    static let symbol = "sparkles"

    private let stack = UIStackView()
    private let status = UILabel()
    private let result = UITextView()
    private let actions = UIStackView()
    private var ctx: AiTabLogic.Context?
    private var lastOp: (() -> Void)?
    private var output = ""
    private var seq = 0

    override func build() {
        let s = scrollingStack()
        status.font = ToolsStyle.font(14)
        status.textColor = ToolsStyle.dim
        status.numberOfLines = 0
        s.addArrangedSubview(status)

        s.addArrangedSubview(toolsHeader("Rewrite"))
        let tones = AiTabLogic.tones.map { t in
            ToolsButton(t.label, symbol: t.symbol) { [weak self] in self?.rewrite(tone: t.id, label: t.label) }
        }
        for row in stride(from: 0, to: tones.count, by: 3) { s.addArrangedSubview(hstack(Array(tones[row..<min(row + 3, tones.count)]))) }
        s.addArrangedSubview(ToolsButton("Continue writing", symbol: "text.append") { [weak self] in self?.complete() })

        s.addArrangedSubview(toolsHeader("Translate"))
        let langs = ChipBar(AiTabLogic.translateLangs.map(\.name))
        langs.selectedIndex = AiTabLogic.translateLangs.firstIndex { $0.code == AiTabLogic.translateTarget(prefs) } ?? 0
        langs.onSelect = { [weak self] i in
            guard let self else { return }
            let code = AiTabLogic.translateLangs[i].code
            self.prefs.set("translate_lang", code)
            self.translate(to: code)
        }
        s.addArrangedSubview(langs)
        s.addArrangedSubview(ToolsButton("Translate", symbol: "globe", primary: true) { [weak self] in
            guard let self else { return }
            self.translate(to: AiTabLogic.translateTarget(self.prefs))
        })

        result.isEditable = false
        result.isScrollEnabled = false
        result.backgroundColor = ToolsStyle.card
        result.textColor = ToolsStyle.text
        result.font = ToolsStyle.font(16)
        result.layer.cornerRadius = 10
        result.textContainerInset = UIEdgeInsets(top: 10, left: 8, bottom: 10, right: 8)
        result.isHidden = true
        s.addArrangedSubview(result)

        actions.axis = .horizontal
        actions.spacing = 8
        actions.distribution = .fillEqually
        actions.isHidden = true
        actions.addArrangedSubview(ToolsButton("Discard") { [weak self] in self?.reset() })
        actions.addArrangedSubview(ToolsButton("Redo", symbol: "arrow.clockwise") { [weak self] in self?.lastOp?() })
        actions.addArrangedSubview(ToolsButton("Copy", symbol: "doc.on.doc") { [weak self] in
            guard let self else { return }
            self.host.copyToPasteboard(text: self.output)
            self.flash.show("Copied")
        })
        actions.addArrangedSubview(ToolsButton("Insert", symbol: "arrow.down.doc", primary: true) { [weak self] in self?.insert() })
        s.addArrangedSubview(actions)
    }

    func tabDidAppear() { reset() }
    func tabWillDisappear() { seq += 1 }

    private func reset() {
        seq += 1
        output = ""
        result.isHidden = true
        actions.isHidden = true
        refreshContext()
    }

    private func refreshContext() {
        ctx = AiTabLogic.context(selected: host.selectedText(), before: host.textBeforeCursor(500))
        if !host.aiSupported() {
            status.text = "AI isn't available. Turn on Apple Intelligence, or add your own AI key in Clackpad settings (needs Allow Full Access)."
        } else if isPrivateField {
            status.text = "AI is off in password and private fields."
        } else if let c = ctx {
            status.text = c.fromSelection ? "Works on your selection." : "Works on the text before the cursor (\(c.text.count) characters)."
        } else {
            status.text = "Type or select some text first."
        }
    }

    private func run(_ label: String, tone: String? = nil, _ op: @escaping (String, @escaping (Result<String, Error>) -> Void) -> Void) {
        refreshContext()
        guard host.aiSupported(), !isPrivateField else {
            if !host.aiSupported() { _ = host.openApp("settings/ai") }
            return
        }
        guard let c = ctx else { return flash.show("Type or select some text first") }
        seq += 1
        let mine = seq
        status.text = "\(label)…"
        status.accessibilityLabel = status.text
        UIAccessibility.post(notification: .announcement, argument: status.text)
        op(c.text) { [weak self] r in
            DispatchQueue.main.async {
                guard let self, mine == self.seq else { return }
                switch r {
                case .success(let text):
                    var out = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    // Grammar tone only: put back learned words the model "corrected" away (VernacularGuard).
                    if let tone, !out.isEmpty {
                        let store = VernacularStore.load(.vernacular(prefs: self.prefs))
                        out = AiVernacular.guardResult(tone: tone, input: c.text, output: out, store: store)
                    }
                    self.output = out
                    self.result.text = self.output
                    self.result.isHidden = false
                    self.actions.isHidden = false
                    self.status.text = label
                    UIAccessibility.post(notification: .layoutChanged, argument: self.result)
                case .failure(let e):
                    self.status.text = "Couldn't finish: \(e.localizedDescription)"
                    self.flash.show("AI request failed", color: ToolsStyle.warn)
                }
            }
        }
    }

    private func rewrite(tone: String, label: String) {
        lastOp = { [weak self] in self?.rewrite(tone: tone, label: label) }
        run(label, tone: tone) { [weak self] t, done in self?.host.aiRewrite(t, tone: tone, completion: done) }
    }

    private func complete() {
        lastOp = { [weak self] in self?.complete() }
        run("Continue writing") { [weak self] t, done in self?.host.aiComplete(t, completion: done) }
    }

    private func translate(to code: String) {
        lastOp = { [weak self] in self?.translate(to: code) }
        run("Translate to \(AiTabLogic.langName(code))") { [weak self] t, done in self?.host.translate(t, to: code, completion: done) }
    }

    private func insert() {
        guard !output.isEmpty, let c = ctx else { return }
        // The field may have changed while the request ran: re-read before replacing.
        let now = AiTabLogic.context(selected: host.selectedText(), before: host.textBeforeCursor(500))
        guard now == c else {
            host.copyToPasteboard(text: output)
            flash.show("Text changed; result copied instead", color: ToolsStyle.warn)
            return
        }
        AiTabLogic.insert(output, for: c, host: host)
        host.vibrate("key")
        reset()
        host.closeTools()
    }
}

/// Text transforms (case, lines, encode/decode): `TextTransforms`, 17 ops.
/// Works on the selection, else on the text before the caret. Port of `ToolsTabTransform.kt`.
final class TransformTab: ToolsTabBase, ToolsTab {
    static let id = "xform"
    static let title = "Transform"
    static let symbol = "textformat.alt"

    private let preview = UILabel()

    override func build() {
        let s = scrollingStack()
        preview.font = ToolsStyle.font(13)
        preview.textColor = ToolsStyle.dim
        preview.numberOfLines = 2
        s.addArrangedSubview(preview)
        for g in TextTransforms.groups {
            s.addArrangedSubview(toolsHeader(g.name))
            let buttons = g.ids.compactMap { id in
                TextTransforms.transform(id).map { t in ToolsButton(t.label) { [weak self] in self?.apply(id, label: t.label) } }
            }
            for row in stride(from: 0, to: buttons.count, by: 2) { s.addArrangedSubview(hstack(Array(buttons[row..<min(row + 2, buttons.count)]))) }
        }
    }

    func tabDidAppear() {
        let (text, sel) = source()
        preview.text = text.isEmpty ? "Type or select some text first." : (sel ? "Selection: " : "Before cursor: ") + String(text.suffix(80))
    }

    private func source() -> (String, Bool) {
        if let s = host.selectedText(), !s.isEmpty { return (s, true) }
        return (host.textBeforeCursor(2000), false)
    }

    private func apply(_ id: String, label: String) {
        let (text, sel) = source()
        guard !text.isEmpty else { return flash.show("Type or select some text first") }
        guard let out = TextTransforms.apply(id, text), out != text else { return flash.show("Nothing to change") }
        if sel { host.replace(before: 0, after: 0, with: out) } else {
            host.deleteBackward(text.count)
            host.commitText(out)
        }
        host.vibrate("key")
        flash.show(label, color: ToolsStyle.ok)
        tabDidAppear()
    }
}

/// Record, name, replay and manage keystroke macros (`MacroStore`, `MacroRecorder`, `MacroMath`).
/// Recording happens on the main keyboard: Record closes the panel, the controller feeds
/// `MacroRecorder.shared.record(...)`, and the nav shows a red dot until Stop. Port of `ToolsTabMacro.kt`.
final class MacroTab: ToolsTabBase, ToolsTab {
    static let id = "macro"
    static let title = "Macros"
    static let symbol = "record.circle"

    private var stack: UIStackView!
    private var pending: [MacroMath.Step]?
    private var observer: UUID?

    override func build() { stack = scrollingStack() }

    func tabDidAppear() {
        if observer == nil {
            observer = MacroRecorder.shared.addObserver { [weak self] _ in DispatchQueue.main.async { self?.render() } }
        }
        render()
    }

    func tabWillDisappear() {
        if let o = observer { MacroRecorder.shared.removeObserver(o); observer = nil }
        hideKeyboard()
    }

    private func render() {
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        let rec = MacroRecorder.shared
        if rec.recording {
            stack.addArrangedSubview(label("Recording: \(rec.steps.count) steps so far. Type on the keyboard, then come back here.", color: ToolsStyle.recDot))
            stack.addArrangedSubview(hstack([
                ToolsButton("Discard") { rec.discard() },
                ToolsButton("Stop", symbol: "stop.fill", primary: true) { [weak self] in
                    let steps = rec.stop()
                    if steps.isEmpty { self?.flash.show("Nothing recorded") } else { self?.askName(steps) }
                },
            ]))
        } else if let steps = pending {
            stack.addArrangedSubview(label("Name your macro (\(MacroMath.summary(steps)))"))
            stack.addArrangedSubview(hstack([
                ToolsButton("Discard") { [weak self] in self?.pending = nil; self?.hideKeyboard(); self?.render() },
                ToolsButton("Name it", symbol: "keyboard", primary: true) { [weak self] in self?.askName(steps) },
            ]))
        } else {
            stack.addArrangedSubview(ToolsButton("Record a macro", symbol: "record.circle", primary: true) { [weak self] in
                rec.start()
                self?.host.toast("Recording. Open Tools > Macros to stop.")
                self?.host.closeTools()
            })
        }
        let macros = MacroStore.shared.list()
        if !macros.isEmpty { stack.addArrangedSubview(toolsHeader("Saved")) }
        if macros.isEmpty && pending == nil && !rec.recording {
            stack.addArrangedSubview(label("No macros yet. Record typing, deletes and cursor moves, then replay them with one tap.", color: ToolsStyle.dim))
        }
        for m in macros {
            let play = ToolsButton(m.name, symbol: "play.fill") { [weak self] in self?.play(m) }
            play.accessibilityHint = MacroMath.summary(m.steps)
            play.contentHorizontalAlignment = .leading
            let ren = ToolsButton(nil, symbol: "pencil") { [weak self] in self?.rename(m.name) }
            ren.accessibilityLabel = "Rename \(m.name)"
            let del = ToolsButton(nil, symbol: "trash") { [weak self] in
                MacroStore.shared.delete(m.name)
                self?.flash.show("Deleted \(m.name)")
                self?.render()
            }
            del.accessibilityLabel = "Delete \(m.name)"
            for b in [ren, del] { b.widthAnchor.constraint(equalToConstant: 48).isActive = true }
            let row = hstack([play, ren, del], fill: false)
            stack.addArrangedSubview(row)
            let sum = label(MacroMath.summary(m.steps), size: 12, color: ToolsStyle.dim, lines: 1)
            sum.isAccessibilityElement = false
            stack.addArrangedSubview(sum)
        }
    }

    private func askName(_ steps: [MacroMath.Step]) {
        pending = steps
        render()
        var name = "Macro \(MacroStore.shared.list().count + 1)"
        let save: () -> Void = { [weak self] in
            let n = name.trimmingCharacters(in: .whitespaces)
            MacroStore.shared.save(name: n.isEmpty ? "Macro" : n, steps: steps)
            self?.pending = nil
            self?.flash.show("Saved", color: ToolsStyle.ok)
            self?.render()
        }
        if openHostSearch(.text, tabId: Self.id, placeholder: "Macro name", initial: name,
                          onQuery: { name = $0 }, onDone: { name = $0; save() }) { return }
        showKeyboard(initial: name, onChange: { name = $0 }, onDone: save)
    }

    private func rename(_ old: String) {
        var name = old
        let finish: () -> Void = { [weak self] in
            let n = name.trimmingCharacters(in: .whitespaces)
            if !n.isEmpty, n != old { MacroStore.shared.rename(old, to: n) }
            self?.render()
        }
        if openHostSearch(.text, tabId: Self.id, placeholder: "Macro name", initial: old,
                          onQuery: { name = $0 }, onDone: { name = $0; finish() }) { return }
        showKeyboard(initial: old, onChange: { name = $0 }, onDone: finish)
    }

    private func play(_ m: MacroMath.Macro) {
        host.closeTools()
        let skipped = MacroMath.play(m.steps, host: host)
        if skipped > 0 { host.toast("\(skipped) step(s) can't run on iPhone and were skipped") }
    }
}
#endif
