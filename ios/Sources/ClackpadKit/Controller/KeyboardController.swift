#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The keyboard brain: the iOS equivalent of HorizKeebService.kt's native path. Owns the
/// board (`ClackpadBoardView`), the tools panel (`ToolsPanelView`) and the typing engine
/// (`NativeTypingEngine`); implements `EngineHost` and `ToolsHost` on top of the input view
/// controller's `UITextDocumentProxy`; turns every `BoardEvent` into engine calls and
/// proxy edits; pushes `BoardState` back to the board.
///
/// Main-thread only (UIKit), like the Android service's main looper.
public final class KeyboardController {
    weak var viewController: UIInputViewController?
    public let prefs: Prefs
    let resources: Resources

    public let rootView: KeyboardRootView
    let board: BoardSurface
    private(set) lazy var engine: NativeTypingEngine = makeEngine()
    lazy var editor = ProxyEditor(doc: ProxyDocument { [weak self] in self?.viewController?.textDocumentProxy })
    var toolsPanel: ToolsPanelView?

    // services
    let haptics = HapticsService()
    lazy var sounds = KeySoundService(resources: resources)
    let speech = SpeechEcho()
    let pasteboard = PasteboardWatcher()
    let battery = BatteryMonitor()

    var state = BoardState()
    /// Tools tab last opened ("tools" token reopens it). HorizKeebService.lastMoreOptionsTab.
    var lastTab = "clip"
    var currentTab: String?
    /// Argument for the tab being opened (the held word for Define), read by `toolsArgument(for:)`.
    var toolsArgument: String?
    /// Document identity, to tell a new field from a text change in the same one.
    var lastDocumentId: UUID?
    var lastField = FieldInfo()
    /// Auto-translate: segment last sent (HorizKeebService.atrLast).
    var atrLast = ""
    /// Smart-action chip currently offered, if any, and the text the user dismissed.
    var smartMatch: (type: String, label: String, text: String)?
    var smartDismissed = ""
    var proofreadWouldChange = false
    var flashedUnsupported: Set<String> = []
    // Strip search (query mode): see KeyboardController+Search.swift.
    var search: KeyboardSearchSession?
    var searchCallback: KeyboardSearchCallback?
    var searchGen = 0
    /// The tools tab that was open when a tab-owned search began (HorizKeebService.toolsTabBeforeSearch).
    var toolsTabBeforeSearch: String?
    /// Bumped whenever the tools panel opens or closes, so a search tap can tell its callback moved the panel.
    var toolsEpoch = 0
    var jot: JotSearchMachine?
    var jotLast: (noteId: String, restoreText: String?)?
    var jotDismiss: DispatchWorkItem?
    lazy var defineLookup = DefineLookup(resources: resources)
    private var observers: [NSObjectProtocol] = []
    private var darwinObserving = false
    let bg = DispatchQueue(label: "com.asoc.clackpad.engine", qos: .userInitiated)
    private var rendering = false
    private var renderPending = false

    public init(viewController: UIInputViewController, prefs: Prefs = .shared, resources: Resources = .shared) {
        self.viewController = viewController
        self.prefs = prefs
        self.resources = resources
        let b = ClackpadBoardView()
        self.board = b
        self.rootView = KeyboardRootView(board: b)
        ToolsPanelView.registerBuiltInTabs()
        board.isPreview = false
        board.onEvent = { [weak self] e in self?.handle(e) }
        board.reloadConfig(prefs)
        AIService.shared.prefs = { [weak self] in self?.prefs ?? .shared }
        AIService.shared.networkAllowed = { [weak self] in self?.hasFullAccess ?? false }
        pasteboard.isPrivateField = { [weak self] in self?.state.field.isPrivate ?? false }
        battery.onChange = { [weak self] level, charging in
            guard let self else { return }
            let on = self.prefs.string("caps_mode", "battery") == "battery"
            self.state.batteryLevel = on ? level : -1
            self.state.charging = on && charging
            self.render()
        }
        observePrefs()
    }

    deinit {
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        if darwinObserving {
            CFNotificationCenterRemoveObserver(CFNotificationCenterGetDarwinNotifyCenter(),
                                               Unmanaged.passUnretained(self).toOpaque(), nil, nil)
        }
    }

    private func makeEngine() -> NativeTypingEngine {
        let e = NativeTypingEngine(resources: resources, host: self)
        e.applyPrefs(prefs)
        e.onAutoCapChanged = { [weak self] _ in self?.refreshAutoCap(); self?.render() }
        e.onSmartAction = { [weak self] m in
            guard let self else { return }
            self.smartMatch = m.map { (type: $0.type, label: $0.label, text: $0.text) }
            self.refreshChips(); self.render()
        }
        e.onTypingBoundary = { [weak self] _ in self?.maybeAutoTranslate() }
        e.analytics = AnalyticsHooks.shared
        return e
    }

    // MARK: install / lifecycle (forwarded by KeyboardViewController)

    public func install(in view: UIView) {
        rootView.install(in: view)
    }

    public var hasFullAccess: Bool { viewController?.hasFullAccess ?? false }

    public func viewWillAppear() {
        reloadPrefs()
        let fa = hasFullAccess
        haptics.hasFullAccess = fa
        sounds.hasFullAccess = fa
        pasteboard.hasFullAccess = fa
        haptics.prepare()
        fieldStart(force: true)
        pasteboard.start()
        if prefs.string("caps_mode", "battery") == "battery" { battery.start() } else { state.batteryLevel = -1 }
        AnalyticsHooks.shared.keyboardShown(field: state.field, prefs: prefs)
        updateHeight()
    }

    public func viewDidAppear() { updateHeight() }

    public func viewWillDisappear() {
        pasteboard.stop()
        battery.stop()
        endSearch()
        closeTools()
        RecoveryBuffer.shared.captureFieldLeave()
        bg.async { [engine] in engine.flushAndSave() }
        AnalyticsHooks.shared.keyboardHidden()
    }

    public func textWillChange() {}

    public func textDidChange() {
        guard let proxy = viewController?.textDocumentProxy else { return }
        if proxy.documentIdentifier != lastDocumentId || FieldInfoBuilder.make(proxy) != lastField {
            fieldStart(force: false)
            return
        }
        externalChange()
        state.returnEnabled = FieldInfoBuilder.returnEnabled(state.field, hasText: proxy.hasText)
        render()
    }

    public func selectionDidChange() {
        externalChange()
        render()
    }

    /// The caret or text moved for a reason other than our own edit (tap, host autocorrect,
    /// paste, hardware keys): resync the engine (Android onUpdateSelection's external branch).
    func externalChange() {
        guard !editor.isSelfEditInFlight else { return }
        editor.endScrub()
        engine.onCaretMovedExternally()
        RecoveryBuffer.shared.clearAuthored()
        refreshAutoCap()
        refreshChips()
    }

    public func viewWillTransition(to size: CGSize) {
        DispatchQueue.main.async { [weak self] in self?.updateHeight() }
    }

    public func traitCollectionDidChange() {
        board.reloadConfig(prefs)
        updateHeight()
        render()
    }

    public func viewDidLayoutSubviews() { updateHeight() }

    /// Memory warning: Android onTrimMemory. Drop everything that is rebuilt on demand.
    public func didReceiveMemoryWarning() {
        if !rootView.toolsVisible, search == nil { toolsPanel = nil; rootView.dropTools() }
        sounds.releaseAll()
        speech.stop()
        bg.async { [engine] in engine.flushAndSave() }
    }

    func updateHeight() {
        guard let vc = viewController else { return }
        let width = vc.view.bounds.width > 0 ? vc.view.bounds.width : (vc.view.window?.bounds.width ?? 0)
        // The screen, not `window.bounds`: an extension's window can be just the keyboard, which is wider than it is tall
        // and would read as landscape on an upright phone.
        let screen = (vc.view.window?.windowScene?.screen ?? UIScreen.main).bounds.size
        rootView.updateHeight(width: width, screen: screen)
    }

    // MARK: field start (HorizKeebService.onStartInputView)

    func fieldStart(force: Bool) {
        guard let vc = viewController else { return }
        let proxy = vc.textDocumentProxy
        let f = FieldInfoBuilder.make(proxy)
        endSearch()   // a query belongs to the field it was started in (a half-typed jot is filed first)
        RecoveryBuffer.shared.captureFieldLeave()
        RecoveryBuffer.shared.refresh(prefs: prefs)
        RecoveryBuffer.shared.setScope("", isPrivate: f.isPrivate)
        lastField = f
        lastDocumentId = proxy.documentIdentifier
        editor.endScrub()
        atrLast = ""
        smartMatch = nil
        smartDismissed = ""
        proofreadWouldChange = false
        state.field = f
        state.returnKey = f.returnKey
        state.returnEnabled = FieldInfoBuilder.returnEnabled(f, hasText: proxy.hasText)
        state.hasFullAccess = hasFullAccess
        state.needsGlobe = vc.needsInputModeSwitchKey
        state.layer = f.wantsNumeric ? .numpad : .letters
        state.ctrlHeld = false; state.altHeld = false
        state.secondLanguage = prefs.string("lang2", "off")
        state.macroRecording = MacroRecorder.shared.recording
        state.suggestions = []
        state.pendingChoice = nil
        state.glideAlternatives = nil
        engine.applyPrefs(prefs)
        engine.onFieldStart(f)
        if state.shift != .locked { state.shift = .off }
        refreshAutoCap()
        refreshChips()
        AnalyticsHooks.shared.fieldStart(f, prefs: prefs)
        render()
    }

    // MARK: prefs (Prefs.didChange in-process, Darwin notification from the app)

    private func observePrefs() {
        observers.append(NotificationCenter.default.addObserver(forName: Prefs.didChange, object: nil, queue: .main) { [weak self] n in
            guard let self, (n.object as AnyObject?) === self.prefs || n.object == nil else { return }
            self.reloadPrefs()
        })
        // The container app posts this after writing prefs in its own process.
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        let me = Unmanaged.passUnretained(self).toOpaque()
        CFNotificationCenterAddObserver(center, me, { _, observer, _, _, _ in
            guard let observer else { return }
            let c = Unmanaged<KeyboardController>.fromOpaque(observer).takeUnretainedValue()
            DispatchQueue.main.async { c.reloadPrefs() }
        }, KeyboardController.prefsDarwinName as CFString, nil, .deliverImmediately)
        darwinObserving = true
    }

    /// The Darwin notification name the app posts after writing prefs.
    public static let prefsDarwinName = "com.asoc.clackpad.prefs"

    /// Re-read everything that depends on prefs.
    public func reloadPrefs() {
        ProofreadBridge.invalidate()
        if let ud = (prefs.store as? UserDefaultsPrefStore)?.defaults { ud.synchronize() }
        board.reloadConfig(prefs)
        engine.applyPrefs(prefs)
        state.secondLanguage = prefs.string("lang2", "off")
        state.vernacularPaused = false
        if prefs.string("caps_mode", "battery") != "battery" { state.batteryLevel = -1 }
        refreshChips()
        updateHeight()
        render()
    }

    // MARK: render

    /// Push `state` to the board. `flash` is one-shot: cleared after it is handed over.
    func render() {
        if rendering { renderPending = true; return }
        rendering = true
        state.hasFullAccess = hasFullAccess
        state.macroRecording = MacroRecorder.shared.recording
        board.render(state)
        state.flash = nil
        rendering = false
        if renderPending { renderPending = false; render() }
    }

    /// Flash an "iOS doesn't allow this" note once per keyboard session per feature.
    func flashUnsupported(_ key: String, _ msg: String) {
        guard !flashedUnsupported.contains(key) else { return }
        flashedUnsupported.insert(key)
        flash(msg)
    }

    // MARK: shift / autocap

    func refreshAutoCap() {
        guard state.shift != .locked, state.layer == .letters || state.layer == .symbols || state.layer == .symbols2 else { return }
        state.shift = engine.shouldAutoCap() ? .once : .off
    }

    // MARK: strip chips (smart action / Complete / Proofread)

    func refreshChips() {
        var chips: [String] = []
        let f = state.field
        if !f.isPrivate {
            if let m = smartMatch, prefs.bool("smart_chips", true), m.text != smartDismissed {
                // Copying is all a keyboard may do with it: see URLOpener.
                if hasFullAccess, let c = SmartActionLinks.copyChip(type: m.type) { chips.append(c) }
            }
            if prefs.bool("ai_complete", false), ProStatus.isUnlocked(prefs), AIService.shared.isSupported(prefs: prefs) {
                let t = editor.before(500).trimmingCharacters(in: .whitespacesAndNewlines)
                if !t.isEmpty, SmartActionLinks.endsSentenceOrEmoji(t) { chips.append("Complete") }
            }
            if prefs.bool("proofread_on", true), proofreadWouldChange, !f.isRawText, !AIService.shared.isSupported(prefs: prefs),
               !chips.contains("Complete") {
                chips.append("Proofread")
            }
        }
        state.actionChips = chips
    }
}
#endif
