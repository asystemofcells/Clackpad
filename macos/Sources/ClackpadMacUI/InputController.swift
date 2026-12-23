import AppKit
import Carbon.HIToolbox
import InputMethodKit
import ClackpadCore
import ClackpadMacCore

/// `TextClient` over InputMethodKit's view of the focused text field.
final class IMKTextClient: TextClient {
    weak var client: (any IMKTextInput & NSObjectProtocol)?

    var bundleID: String { client?.bundleIdentifier() ?? "" }
    var actsOnUsedKeys: Bool { ChromiumApps.contains(bundleID) }

    func selectedRange() -> NSRange? {
        guard let r = client?.selectedRange(), r.location != NSNotFound, r.length != NSNotFound else { return nil }
        return r
    }
    func text(in range: NSRange) -> String? { client?.attributedSubstring(from: range)?.string }

    func insert(_ text: String, replacing range: NSRange?) {
        client?.insertText(text, replacementRange: range ?? NSRange(location: NSNotFound, length: NSNotFound))
    }

    func caretRect() -> CGRect? {
        guard let client else { return nil }
        // The line's own rectangle first: Cocoa's text view answers `firstRect` for an empty range with nonsense.
        var line = CGRect.zero
        _ = client.attributes(forCharacterIndex: 0, lineHeightRectangle: &line)
        if IMKTextClient.usable(line) { return line }
        guard let sel = selectedRange() else { return nil }
        var actual = NSRange()
        let first = client.firstRect(forCharacterRange: NSRange(location: sel.location, length: 0), actualRange: &actual)
        return IMKTextClient.usable(first) ? first : nil
    }

    /// Some apps answer with an empty rectangle, or one that is on no screen.
    private static func usable(_ r: CGRect) -> Bool {
        r.height > 0 && r.minX.isFinite && r.minY.isFinite && !(r.minX == 0 && r.minY == 0) &&
            NSScreen.screens.contains { $0.frame.insetBy(dx: -4, dy: -4).contains(CGPoint(x: r.minX, y: r.midY)) }
    }
}

/// Apps built on Chromium, told by the engine's own data file inside the app rather than by name.
enum ChromiumApps {
    private static var known: [String: Bool] = [:]

    static func contains(_ bundleID: String) -> Bool {
        if bundleID.isEmpty { return false }
        if let k = known[bundleID] { return k }
        let app = NSRunningApplication.runningApplications(withBundleIdentifier: bundleID).first?.bundleURL ?? NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundleID)
        let answer = app.map(isChromium) ?? false
        known[bundleID] = answer
        return answer
    }

    static func isChromium(_ app: URL) -> Bool {
        let frameworks = app.appendingPathComponent("Contents/Frameworks"), fm = FileManager.default
        return ((try? fm.contentsOfDirectory(atPath: frameworks.path)) ?? []).contains {
            $0.hasSuffix(".framework") && fm.fileExists(atPath: frameworks.appendingPathComponent("\($0)/Resources/icudtl.dat").path)
        }
    }
}

public extension Key {
    init(_ e: NSEvent) {
        var m: Modifiers = []
        if e.modifierFlags.contains(.shift) { m.insert(.shift) }
        if e.modifierFlags.contains(.control) { m.insert(.control) }
        if e.modifierFlags.contains(.option) { m.insert(.option) }
        if e.modifierFlags.contains(.command) { m.insert(.command) }
        var base = e.charactersIgnoringModifiers ?? ""
        // The digit row by position, for layouts that need Shift for digits (French).
        let digits = [kVK_ANSI_1: "1", kVK_ANSI_2: "2", kVK_ANSI_3: "3", kVK_ANSI_4: "4", kVK_ANSI_5: "5", kVK_ANSI_6: "6"]
        if m.contains(.control) || m.contains(.command), Int(base) == nil, let d = digits[Int(e.keyCode)] { base = d }
        let kind: Kind
        switch Int(e.keyCode) {
        case kVK_Space: kind = .space
        case kVK_Return, kVK_ANSI_KeypadEnter: kind = .returnKey
        case kVK_Tab: kind = .tab
        case kVK_Escape: kind = .escape
        case kVK_Delete: kind = .backspace
        case kVK_LeftArrow: kind = .left
        case kVK_RightArrow: kind = .right
        case kVK_UpArrow: kind = .up
        case kVK_DownArrow: kind = .down
        default:
            let c = e.characters ?? ""
            // Function, page and Help keys arrive as private-use or control characters.
            let isText = c.unicodeScalars.allSatisfy { !(0xF700...0xF8FF).contains($0.value) && $0.value >= 0x20 && $0.value != 0x7F }
            kind = isText || !m.isDisjoint(with: [.control, .command]) ? .text(isText ? c : "") : .other
        }
        self.init(kind, m, base: base, isRepeat: e.isARepeat)
    }
}

/// One text field being typed in. Everything `InputController` is asked by macOS is answered here, so the
/// tests can put a stand-in field behind it (InputMethodKit itself only accepts its own proxies).
public final class FieldController: NSObject {
    private let field = IMKTextClient()
    let session: TypingSession
    private let runtime: InputRuntime

    init(runtime: InputRuntime) {
        self.runtime = runtime
        session = TypingSession(engine: runtime.engine, settings: runtime.settings)
        super.init()
        session.client = field
        session.strip = runtime.strip
        session.isSecure = { [unowned runtime] in runtime.isSecure() }
    }

    var textClient: TextClient { field }

    func use(_ client: (any IMKTextInput & NSObjectProtocol)?) { if let client { field.client = client } }

    func activate() {
        runtime.activate(self)
        session.begin()
    }

    func deactivate() {
        session.end()
        runtime.deactivate(self)
    }

    func handle(_ event: NSEvent) -> Bool { event.type == .keyDown && runtime.handle(Key(event), in: self) }

    // MARK: the menu under the input menu's icon

    func menu() -> NSMenu {
        let menu = NSMenu()
        let shortcut = runtime.settings.panelShortcut
        menu.addItem(item("Tools" + (shortcut == .none ? "" : "   \(shortcut.label)"), #selector(openTools(_:))))
        let id = field.bundleID
        if !id.isEmpty {
            menu.addItem(.separator())
            let name = NSRunningApplication.runningApplications(withBundleIdentifier: id).first?.localizedName ?? id
            let current = runtime.settings.mode(for: id)
            for (m, action) in [(AppMode.full, #selector(modeFull(_:))), (.words, #selector(modeWords(_:))), (.off, #selector(modeOff(_:)))] {
                let i = item("\(m.label) in \(name)", action)
                i.state = m == current ? .on : .off
                menu.addItem(i)
            }
        }
        if SettingsLauncher.isInstalled {
            menu.addItem(.separator())
            menu.addItem(item("Settings…", #selector(openSettings(_:))))
        }
        return menu
    }

    private func item(_ title: String, _ action: Selector) -> NSMenuItem {
        let i = NSMenuItem(title: title, action: action, keyEquivalent: "")
        i.target = self
        return i
    }

    @objc func openTools(_ sender: Any?) { runtime.openTools(in: self) }
    @objc func modeFull(_ sender: Any?) { set(.full) }
    @objc func modeWords(_ sender: Any?) { set(.words) }
    @objc func modeOff(_ sender: Any?) { set(.off) }
    @objc func openSettings(_ sender: Any?) { SettingsLauncher.open(section: nil) }

    private func set(_ m: AppMode) {
        let id = field.bundleID
        guard !id.isEmpty else { return }
        runtime.settings.setMode(m == AppPolicy.defaultMode(id) ? nil : m, for: id)
        session.begin()
    }
}

/// InputMethodKit's side: macOS makes one for each text field and drops it when done.
@objc(ClackpadInputController)
public final class InputController: IMKInputController {
    private lazy var fieldController = FieldController(runtime: InputRuntime.shared)

    private func use(_ sender: Any?) { fieldController.use((sender as? (any IMKTextInput & NSObjectProtocol)) ?? client()) }

    public override func activateServer(_ sender: Any!) {
        super.activateServer(sender)
        use(sender)
        fieldController.activate()
    }

    public override func deactivateServer(_ sender: Any!) {
        fieldController.deactivate()
        super.deactivateServer(sender)
    }

    public override func recognizedEvents(_ sender: Any!) -> Int { Int(NSEvent.EventTypeMask.keyDown.rawValue) }

    public override func handle(_ event: NSEvent!, client sender: Any!) -> Bool {
        guard let event else { return false }
        use(sender)
        return fieldController.handle(event)
    }

    /// Nothing is ever held back, so there is nothing to commit.
    public override func commitComposition(_ sender: Any!) {}

    public override func menu() -> NSMenu! { fieldController.menu() }
    // The menu's commands may come back here instead of to their target, as commands to the controller.
    @objc func openTools(_ sender: Any?) { fieldController.openTools(sender) }
    @objc func modeFull(_ sender: Any?) { fieldController.modeFull(sender) }
    @objc func modeWords(_ sender: Any?) { fieldController.modeWords(sender) }
    @objc func modeOff(_ sender: Any?) { fieldController.modeOff(sender) }
    @objc func openSettings(_ sender: Any?) { fieldController.openSettings(sender) }
    public override func showPreferences(_ sender: Any!) { fieldController.openSettings(sender) }
}

/// What every text field shares: the engine, the strip, the tools panel, the clipboard history.
public final class InputRuntime {
    public private(set) static var shared: InputRuntime!

    public let settings: MacSettings
    public let engine: MacEngine
    public let strip = StripWindow()
    public let tools: ToolsPanelController
    public var isSecure: () -> Bool = { IsSecureEventInputEnabled() }
    private let recorder: ClipboardRecorder
    private var clipboardTimer: Timer?
    private weak var active: FieldController?

    /// Call after `Shared.start`.
    @discardableResult
    public static func start(resources: Resources = .shared, clipboard: ClipboardRecorder.Source = .system()) -> InputRuntime {
        shared = InputRuntime(resources: resources, clipboard: clipboard)
        return shared
    }

    private init(resources: Resources, clipboard: ClipboardRecorder.Source) {
        settings = MacSettings(Prefs.shared)
        engine = MacEngine(resources: resources, prefs: Prefs.shared)
        tools = ToolsPanelController(settings: settings)
        recorder = ClipboardRecorder(source: clipboard, store: .shared, settings: settings, isSecure: { IsSecureEventInputEnabled() })
        MacEngine.clipboardForSnippets = { NSPasteboard.general.string(forType: .string) }
        strip.view.onPick = { [weak self] i in self?.picked(i) }
        strip.onWatch = { [weak self] in self?.active?.session.checkCaret() }
        engine.warmUp()
        Shared.onChange { [weak self] c in self?.reload(c) }
        NotificationCenter.default.addObserver(forName: Prefs.didChange, object: nil, queue: .main) { [weak self] n in
            // The engine writes its own list of never-corrected words; the rest are settings it reads.
            if n.userInfo?["key"] as? String != "mac_panel_tab" { self?.reload(.settings) }
        }
        watchClipboard()
    }

    private func reload(_ c: Shared.Change) {
        switch c {
        case .settings: engine.reloadSettings(); watchClipboard()
        case .learnedWords: engine.reloadLearnedWords()
        case .clipboard: ClipStore.shared.reload()
        }
    }

    private func watchClipboard() {
        guard settings.keepsClipboard else { clipboardTimer?.invalidate(); clipboardTimer = nil; return }
        guard clipboardTimer == nil else { return }
        recorder.ignoreCurrent()
        let t = Timer(timeInterval: 0.6, repeats: true) { [weak self] _ in self?.recorder.check() }
        t.tolerance = 0.2
        RunLoop.main.add(t, forMode: .common)
        clipboardTimer = t
    }

    func activate(_ c: FieldController) {
        TRACE("activate \(c.textClient.bundleID)")
        tools.fieldIsBack(c.textClient)
        if active !== c { tools.close() }
        active = c
    }

    func deactivate(_ c: FieldController) {
        TRACE("deactivate \(c.textClient.bundleID) same=\(active === c) owns=\(tools.ownsKeyboard)")
        guard active === c else { return }
        // Opening the panel over a Chromium app is what took the keyboard from this field.
        if !tools.ownsKeyboard { tools.close() }
        strip.hideStrip()
        active = nil
    }

    func handle(_ key: Key, in c: FieldController) -> Bool {
        active = c
        if key.modifiers.contains(.control) { TRACE("handle \(key) app=\(c.textClient.bundleID) chromium=\(c.textClient.actsOnUsedKeys) secure=\(isSecure()) match=\(settings.panelShortcut.matches(key))") }
        if tools.isOpen { return tools.handle(key) }
        if !isSecure(), settings.panelShortcut.matches(key) { openTools(in: c); return true }
        return c.session.handle(key)
    }

    func openTools(in c: FieldController) {
        // A password field gets nothing from Clackpad, the panel included.
        if isSecure() { return }
        c.session.forget()
        tools.open(for: c.textClient)
    }

    private func picked(_ i: Int) {
        guard let s = active?.session else { return }
        if case .fixed? = s.shown { if i == 0 { s.undoFix() } else { s.forget() } } else { s.pick(i) }
    }
}

/// Opens the settings app from the input method's menu and the tools panel.
public enum SettingsLauncher {
    static let sectionKey = "mac_open_section"
    static var url: URL? { NSWorkspace.shared.urlForApplication(withBundleIdentifier: Identifiers.app) }
    public static var isInstalled: Bool { url != nil }
    public static func open(section: String?) {
        guard let url else { return }
        if let section { Prefs.shared.set(sectionKey, section) }
        let c = NSWorkspace.OpenConfiguration()
        c.activates = true
        NSWorkspace.shared.openApplication(at: url, configuration: c)
    }
}
