#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Extension tool tabs (`ext.<id>.<tab>`). Port of `ExtensionToolsTab.kt`: an extension's declarative `toolsTab`
/// (text, buttons, a list, a bound option) drawn natively; a button tap runs the named action through `ActionRunner`
/// with the privacy gate in front. Field text is read only when the tapped action's template uses it.
///
/// iOS differences: a bound option cannot be edited here (this panel is the keyboard), so a tap opens the extension's
/// screen in the app. An action that needs the system pasteboard (a copy, a share, or `{{clipboard}}`) needs Allow Full
/// Access; the tab says so instead of failing silently. A share becomes a copy (a keyboard cannot present a share sheet).
final class ExtensionToolsTab: ToolsTabBase, ToolsTab {
    static let id = "ext"
    static let title = "Extension"
    static let symbol = "puzzlepiece.extension"

    private var stack: UIStackView?
    private let status = UILabel()
    private var navId = ""
    private lazy var env = KeyboardExtensionEnv(host: host, anchor: self)

    /// Hook called by `ToolsPanelView.registerBuiltInTabs()`: the nav lists one entry per enabled extension tab, read
    /// from the registry snapshot each time (so enabling an extension in the app shows up the next time the panel opens).
    static func install() {
        ToolsPanelView.extensionTabs = {
            ExtensionToolsTab.prepareRegistry()
            return ExtensionRegistry.toolsTabs().map { e in
                ToolsCatalog.TabSpec(id: ToolsCatalog.canonicalId(e.navId), title: e.tab.title, symbol: ExtensionToolsTab.symbol,
                                     textIcon: e.tab.icon.isEmpty ? nil : e.tab.icon)
            }
        }
    }

    static func prepareRegistry() {
        ExtensionRegistry.attach()
        ExtensionRegistry.refreshIfChanged()
    }

    static func entry(forPanelId id: String) -> ExtensionRegistry.TabEntry? {
        prepareRegistry()
        return ExtensionRegistry.toolsTabs().first { ToolsCatalog.canonicalId($0.navId) == id }
    }

    /// The factory the panel uses for an `ext.<id>.<tab>` id.
    static func make(id: String, host: ToolsHost, prefs: Prefs) -> ExtensionToolsTab {
        let t = ExtensionToolsTab(host: host, prefs: prefs)
        t.navId = id
        t.render()
        return t
    }

    override func build() {
        stack = scrollingStack(spacing: 8)
        status.font = ToolsStyle.font(14)
        status.numberOfLines = 2
        status.textColor = ToolsStyle.dim
    }

    func tabDidAppear() { render() }
    func tabWillDisappear() {}

    // MARK: drawing

    private func render() {
        guard let stack else { return }
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        guard let entry = ExtensionToolsTab.entry(forPanelId: navId) else {
            stack.addArrangedSubview(NoticeView(symbol: "puzzlepiece.extension", title: "Extension unavailable",
                                                body: "This extension is off or was removed. Manage extensions in the Clackpad app.",
                                                actionTitle: "Open extensions", action: { [weak self] in _ = self?.host.openApp("extensions") }))
            return
        }
        accessibilityLabel = entry.tab.title
        for n in entry.tab.ui { add(n, entry: entry) }
        status.text = nil
        stack.addArrangedSubview(status)
    }

    private func add(_ n: UiNode, entry: ExtensionRegistry.TabEntry) {
        guard let stack else { return }
        let extId = entry.extId
        switch n {
        case .text(let text, let style):
            let l = label(text, size: style == "title" ? 17 : style == "caption" ? 13 : 15,
                          weight: style == "title" ? .bold : .regular,
                          color: style == "caption" ? ToolsStyle.dim : ToolsStyle.text)
            stack.addArrangedSubview(l)
        case .button(let b):
            stack.addArrangedSubview(ToolsButton(b.label, primary: b.primary) { [weak self] in self?.run(extId, b.action, b.params) })
        case .row(let buttons):
            stack.addArrangedSubview(hstack(buttons.map { b in
                ToolsButton(b.label, primary: b.primary) { [weak self] in self?.run(extId, b.action, b.params) }
            }))
        case .list(let items):
            for it in items {
                stack.addArrangedSubview(ToolsButton(it.label) { [weak self] in self?.run(extId, it.action, it.params) })
            }
        case .field(let key, let lbl, let empty):
            let live = ExtensionRegistry.live(extId)
            let raw = live?.config[key] ?? ""
            let v = live?.manifest.field(key)?.type == .folder ? folderLabel(raw) : raw
            let text = v.isEmpty && !empty.isEmpty ? empty : lbl + ": " + (v.isEmpty ? "not set" : v)
            stack.addArrangedSubview(ToolsButton(text, symbol: "slider.horizontal.3") { [weak self] in self?.openExtensionScreen(extId) })
        case .divider:
            let d = UIView()
            d.backgroundColor = ToolsStyle.stroke
            d.heightAnchor.constraint(equalToConstant: 1).isActive = true
            stack.addArrangedSubview(d)
        }
    }

    /// A granted folder as the user knows it: its last path segment, never the raw URL or bookmark.
    private func folderLabel(_ raw: String) -> String {
        if raw.hasPrefix("file://"), let u = URL(string: raw) { return u.lastPathComponent }
        return raw.isEmpty ? "" : "Folder chosen"
    }

    private func openExtensionScreen(_ extId: String) {
        if host.openApp("extensions?id=\(extId)") { host.closeTools() }
    }

    // MARK: running an action

    private func run(_ extId: String, _ actionId: String, _ params: [String: String]) {
        ExtensionToolsTab.prepareRegistry()
        guard let live = ExtensionRegistry.live(extId), let spec = live.manifest.action(actionId) else {
            return say("That action is not available.", ok: false)
        }
        // Not a failure of the extension, so it is not counted against it (recordFailure).
        if case .openUri = spec { return say("Keyboards can't open other apps on iPhone and iPad.", ok: false) }
        if ActionRunnerUse.needsPasteboard(spec) && !host.hasFullAccess {
            return say("This needs Allow Full Access (Settings > Keyboards > Clackpad).", ok: false)
        }
        let result = ActionRunner(env: env).run(live, actionId: actionId, params: params, gesture: gesture(for: spec))
        switch result {
        case .done:
            host.vibrate("action")
            if case .openSettings = spec { return host.closeTools() }
            say("Done", ok: true)
            DispatchQueue.global(qos: .utility).async { ExtensionStore.shared.recordSuccess(extId) }
        case .refused(let why):
            say(refusalText(why), ok: false)
        case .failed:
            say("That did not work.", ok: false)
            DispatchQueue.global(qos: .utility).async { ExtensionStore.shared.recordFailure(extId, reason: "action \(actionId)") }
        }
    }

    /// What the runner may read for one tap: nothing in a private field, the field text only when the action's
    /// template uses it.
    private func gesture(for spec: ActionSpec) -> ExtGestureContext {
        if host.field.isPrivate { return .BLOCKED }
        guard ActionRunnerUse.readsField(spec) else { return .NONE }
        return ExtGestureContext(blocked: false, typed: host.textBeforeCursor(2000) + host.textAfterCursor(2000),
                                 selection: host.selectedText())
    }

    private func refusalText(_ w: ExtRefusal) -> String {
        switch w {
        case .PRIVATE_FIELD: return "Not available in password and private fields."
        case .NOTHING_TYPED: return "Type or select some text first."
        case .NO_FOLDER: return "Pick a folder for this extension first."
        case .NO_PERMISSION, .UNKNOWN_ACTION, .BAD_URI, .TOO_LONG: return "This extension is not allowed to do that."
        }
    }

    private func say(_ t: String, ok: Bool) {
        status.text = t
        status.textColor = ok ? ToolsStyle.ok : ToolsStyle.warn
        status.accessibilityLabel = t
        UIAccessibility.post(notification: .announcement, argument: t)
    }
}

/// The keyboard's side effects for an extension action. Anything that needs the pasteboard needs Allow Full Access.
final class KeyboardExtensionEnv: ExtActionEnv {
    private unowned let host: ToolsHost
    private weak var anchor: UIResponder?

    init(host: ToolsHost, anchor: UIResponder) {
        self.host = host
        self.anchor = anchor
    }

    func clipboardText() -> String? { host.hasFullAccess ? UIPasteboard.general.string : nil }

    func insertText(_ text: String) -> Bool {
        host.commitText(text)
        return true
    }

    func openUri(_ uri: String) -> Bool {
        guard let u = URL(string: uri) else { return false }
        return URLOpener.open(u, from: anchor)
    }

    func saveToFolder(_ folderValue: String, fileName: String, content: String, append: Bool) -> Bool {
        ExtensionFolderWriter.write(folderValue: folderValue, fileName: fileName, content: content, append: append)
    }

    func share(_ text: String, subject: String) -> Bool { copy(text) }

    func copy(_ text: String) -> Bool {
        guard host.hasFullAccess else { return false }
        host.copyToPasteboard(text: text)
        return true
    }

    func launchPage(extId: String, page: String) -> Bool { host.openApp("extensions?id=\(extId)") }
    func openSettings(extId: String) -> Bool { host.openApp("extensions?id=\(extId)") }
}
#endif
