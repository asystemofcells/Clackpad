#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Password / passphrase / PIN and username generator. Port of `ToolsTabPwGen.kt` /
/// `PasswordGen.kt` (`PwGenKindIcons` -> SF Symbols). Generated values never enter clip history
/// (Copy goes through the host, which marks it private).
final class PwGenTab: ToolsTabBase, ToolsTab {
    static let id = "pwgen"
    static let title = "Password"
    static let symbol = "key.horizontal"

    private var opts = PwOptions()
    private var usernames = false
    private let gen = PasswordGen()
    private let rng = SystemPwRandom()
    private var value = ""
    private let valueLabel = UILabel()
    private let strength = UIProgressView(progressViewStyle: .bar)
    private let strengthLabel = UILabel()
    private var stack: UIStackView!

    override func build() {
        stack = scrollingStack()
        valueLabel.font = .monospacedSystemFont(ofSize: 19, weight: .semibold)
        valueLabel.textColor = ToolsStyle.text
        valueLabel.numberOfLines = 0
        valueLabel.textAlignment = .center
        valueLabel.adjustsFontSizeToFitWidth = true
        strengthLabel.font = ToolsStyle.font(13, .semibold)
        render()
    }

    func tabDidAppear() { if value.isEmpty { regenerate() } }
    func tabWillDisappear() {}

    private func render() {
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        let kind = ChipBar(["Password", "Passphrase", "PIN", "Username"])
        kind.selectedIndex = usernames ? 3 : (PwMode.allCases.firstIndex(of: opts.mode) ?? 0)
        kind.onSelect = { [weak self] i in
            guard let self else { return }
            self.usernames = i == 3
            if i < 3 { self.opts.mode = PwMode.allCases[i] }
            self.render()
            self.regenerate()
        }
        stack.addArrangedSubview(kind)
        stack.addArrangedSubview(valueLabel)
        if !usernames {
            stack.addArrangedSubview(strength)
            stack.addArrangedSubview(strengthLabel)
        }
        stack.addArrangedSubview(hstack([
            ToolsButton("New", symbol: "arrow.clockwise") { [weak self] in self?.regenerate() },
            ToolsButton("Copy", symbol: "doc.on.doc") { [weak self] in
                guard let self, !self.value.isEmpty else { return }
                self.host.copyToPasteboard(text: self.value)
                self.flash.show("Copied")
            },
            ToolsButton("Use", symbol: "arrow.down.doc", primary: true) { [weak self] in
                guard let self, !self.value.isEmpty else { return }
                self.host.commitText(self.value)
                self.host.vibrate("key")
                self.host.closeTools()
            },
        ]))
        if usernames {
            stack.addArrangedSubview(label("Type a name before the cursor to get suggestions based on it.", size: 13, color: ToolsStyle.dim))
            return
        }
        switch opts.mode {
        case .random:
            stack.addArrangedSubview(slider("Length", value: opts.length, range: 8...64) { [weak self] v in self?.opts.length = v })
            stack.addArrangedSubview(hstack([
                toggle("A-Z", opts.upper) { [weak self] in self?.opts.upper = $0 },
                toggle("a-z", opts.lower) { [weak self] in self?.opts.lower = $0 },
            ]))
            stack.addArrangedSubview(hstack([
                toggle("0-9", opts.numbers) { [weak self] in self?.opts.numbers = $0 },
                toggle("!@#", opts.symbols) { [weak self] in self?.opts.symbols = $0 },
            ]))
        case .passphrase:
            stack.addArrangedSubview(slider("Words", value: opts.words, range: 3...8) { [weak self] v in self?.opts.words = v })
            stack.addArrangedSubview(hstack([
                toggle("Capitalise", opts.capitalize) { [weak self] in self?.opts.capitalize = $0 },
                toggle("Add number", opts.addNumber) { [weak self] in self?.opts.addNumber = $0 },
            ]))
            stack.addArrangedSubview(toggle("Symbol separators", opts.addSymbolSep) { [weak self] in self?.opts.addSymbolSep = $0 })
        case .pin:
            stack.addArrangedSubview(slider("Digits", value: opts.pinLen, range: 4...12) { [weak self] v in self?.opts.pinLen = v })
        }
    }

    private func regenerate() {
        if usernames {
            let seed = host.textBeforeCursor(60).split(whereSeparator: \.isNewline).last.map(String.init) ?? ""
            let cands = UsernameGen.fromSeed(seed, rng)
            value = cands.first ?? UsernameGen.anon(rng, digits: 2)
            valueLabel.text = ([value] + cands.dropFirst()).joined(separator: "\n")
            valueLabel.accessibilityLabel = value
            return
        }
        value = gen.generate(opts)
        valueLabel.text = value
        valueLabel.accessibilityLabel = value
        let s = PwStrength.compute(opts)
        strength.progress = Float(s.pct) / 100
        strength.progressTintColor = ToolsStyle.hex(s.colorHex)
        strengthLabel.text = "Strength: \(s.label)"
        strengthLabel.textColor = ToolsStyle.hex(s.colorHex)
    }

    private func slider(_ title: String, value: Int, range: ClosedRange<Int>, _ set: @escaping (Int) -> Void) -> UIView {
        let l = label("\(title): \(value)", size: 14)
        let s = UISlider()
        s.minimumValue = Float(range.lowerBound)
        s.maximumValue = Float(range.upperBound)
        s.value = Float(value)
        s.tintColor = ToolsStyle.accent
        s.accessibilityLabel = title
        s.addAction(UIAction { [weak self, weak l, weak s] _ in
            guard let s else { return }
            let v = Int(s.value.rounded())
            s.value = Float(v)
            l?.text = "\(title): \(v)"
            set(v)
            self?.regenerate()
        }, for: .valueChanged)
        let v = UIStackView(arrangedSubviews: [l, s])
        v.axis = .vertical
        v.spacing = 2
        return v
    }

    private func toggle(_ title: String, _ on: Bool, _ set: @escaping (Bool) -> Void) -> UIView {
        let sw = UISwitch()
        sw.isOn = on
        sw.onTintColor = ToolsStyle.accent
        sw.accessibilityLabel = title
        sw.addAction(UIAction { [weak self, weak sw] _ in
            guard let sw else { return }
            set(sw.isOn)
            self?.regenerate()
        }, for: .valueChanged)
        let l = label(title, size: 14)
        l.isAccessibilityElement = false
        return hstack([l, sw], fill: false)
    }
}

/// Voice: iOS keyboard extensions cannot use the microphone, so this tab explains that and
/// opens the Clackpad app's dictation screen (text comes back through the shared clipboard /
/// App Group). Port of `ToolsTabVoice.kt` (adapted).
final class VoiceTab: ToolsTabBase, ToolsTab {
    static let id = "voice"
    static let title = "Voice"
    static let symbol = "mic"

    override func build() {
        let s = scrollingStack()
        s.addArrangedSubview(NoticeView(symbol: "mic.slash", title: "Keyboards can't use the microphone on iPhone",
                                        body: "Apple doesn't let keyboards record audio. Dictate in the Clackpad app, then paste the text here. You can also use the dictation key on the system keyboard."))
        s.addArrangedSubview(ToolsButton("Dictate in Clackpad", symbol: "mic.fill", primary: true) { [weak self] in
            guard let self else { return }
            if !self.host.openApp(VoicePrefs.appPath) { self.flash.show("Couldn't open Clackpad", color: ToolsStyle.warn) }
        })
        let hold = UISwitch()
        hold.isOn = VoicePrefs.holdMode(prefs)
        hold.onTintColor = ToolsStyle.accent
        hold.accessibilityLabel = "Hold the mic key to talk"
        hold.addAction(UIAction { [weak self, weak hold] _ in
            guard let self, let hold else { return }
            VoicePrefs.setHoldMode(self.prefs, hold.isOn)
        }, for: .valueChanged)
        let l = label("Hold the mic key to talk (in the app)", size: 14)
        l.isAccessibilityElement = false
        s.addArrangedSubview(hstack([l, hold], fill: false))
    }

    func tabDidAppear() {}
    func tabWillDisappear() {}
}

/// Floating keyboard: impossible on iOS (the system owns the keyboard window). Port of
/// `ToolsTabFloat.kt` as an explanation only; hidden from the nav (`ToolsCatalog.Caps.canFloat`).
final class FloatTab: ToolsTabBase, ToolsTab {
    static let id = "float"
    static let title = "Float"
    static let symbol = "rectangle.on.rectangle"

    override func build() {
        let n = NoticeView(symbol: "rectangle.on.rectangle.slash", title: "Floating keyboard isn't available on iPhone",
                           body: "iOS places third-party keyboards at the bottom of the screen. On iPad you can pinch the system keyboard to float it. Try One-handed mode instead.",
                           actionTitle: "One-handed mode", action: { [weak self] in self?.panel?.open(tab: HandTab.id) })
        addSubview(n)
        n.pinEdges(to: self, UIEdgeInsets(top: 12, left: 12, bottom: 12, right: 12))
    }
    func tabDidAppear() {}
    func tabWillDisappear() {}
}

/// One-handed mode: width multiplier and side (`OneHandPrefs`; the board reads the prefs).
/// Port of `ToolsTabHand.kt`.
final class HandTab: ToolsTabBase, ToolsTab {
    static let id = "hand"
    static let title = "One hand"
    static let symbol = "hand.raised"

    private let status = UILabel()
    private let widths = ChipBar(OneHandPrefs.widthChips.map(\.label))
    private let sides = ChipBar(OneHandPrefs.sideChips.map(\.label))

    override func build() {
        let s = scrollingStack()
        status.font = ToolsStyle.font(14)
        status.textColor = ToolsStyle.dim
        status.numberOfLines = 0
        s.addArrangedSubview(toolsHeader("Keyboard width"))
        s.addArrangedSubview(widths)
        s.addArrangedSubview(toolsHeader("Side"))
        s.addArrangedSubview(sides)
        s.addArrangedSubview(status)
        widths.onSelect = { [weak self] i in
            guard let self else { return }
            OneHandPrefs.set(self.prefs, mult: OneHandPrefs.widthChips[i].mult, side: OneHandPrefs.side(self.prefs))
            self.refresh()
        }
        sides.onSelect = { [weak self] i in
            guard let self else { return }
            OneHandPrefs.set(self.prefs, mult: OneHandPrefs.mult(self.prefs), side: OneHandPrefs.sideChips[i].side)
            self.refresh()
        }
    }

    func tabDidAppear() { refresh() }
    func tabWillDisappear() {}

    private func refresh() {
        let m = OneHandPrefs.mult(prefs), side = OneHandPrefs.side(prefs)
        widths.selectedIndex = OneHandPrefs.widthChips.firstIndex { $0.mult == m } ?? 0
        sides.selectedIndex = OneHandPrefs.sideChips.firstIndex { $0.side == side } ?? 0
        status.text = OneHandPrefs.status(mult: m, side: side)
    }
}

/// Function keys. iOS keyboards can only send text and move the caret, so Tab / Del / Home /
/// End work (`FnKeyActions`) and Esc, F1-F12, Ins, PgUp, PgDn are shown disabled.
/// Port of `ToolsTabFn.kt` / `FnKeys.kt`.
final class FnTab: ToolsTabBase, ToolsTab {
    static let id = "fn"
    static let title = "Fn"
    static let symbol = "fn"

    private var stack: UIStackView!

    override func build() { stack = scrollingStack(spacing: 8) }

    func tabDidAppear() { render() }
    func tabWillDisappear() {}

    private func render() {
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        let recents = ToolsRecents.list(prefs, token: "fn").compactMap { FnKeys.byId($0) }.filter { FnKeyActions.isSupported($0.id) }
        if !recents.isEmpty {
            stack.addArrangedSubview(toolsHeader("Recent"))
            stack.addArrangedSubview(hstack(recents.map(button)))
        }
        let keys = FnKeys.keys
        for row in stride(from: 0, to: keys.count, by: FnKeyActions.columns) {
            let slice = Array(keys[row..<min(row + FnKeyActions.columns, keys.count)])
            var views = slice.map(button)
            while views.count < FnKeyActions.columns { views.append(UIView()) }
            stack.addArrangedSubview(hstack(views))
        }
        stack.addArrangedSubview(label("Greyed-out keys need a hardware key code, which iPhone keyboards can't send.", size: 12, color: ToolsStyle.dim))
    }

    private func button(_ k: FnKeys.Key) -> UIView {
        let ok = FnKeyActions.isSupported(k.id)
        let b = ToolsButton(k.label) { [weak self] in
            guard let self else { return }
            if FnKeyActions.perform(k.id, host: self.host) {
                self.host.vibrate("key")
                ToolsRecents.record(self.prefs, token: "fn", item: k.id, isPrivate: self.isPrivateField)
            }
        }
        b.isEnabled = ok
        b.alpha = ok ? 1 : 0.35
        if !ok { b.accessibilityHint = "Not available on iPhone" }
        return b
    }
}
#endif
