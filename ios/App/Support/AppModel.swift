import SwiftUI
import Combine
import ClackpadCore

/// The Darwin notification the keyboard listens for to reload settings. Posted after
/// every pref write in this process (the keyboard runs in another process, so
/// NotificationCenter cannot reach it). Darwin notifications carry no payload.
enum DarwinNotify {
    static let prefsChanged = "com.asoc.clackpad.prefs"

    static func post(_ name: String = prefsChanged) {
        CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(),
                                             CFNotificationName(name as CFString), nil, nil, true)
    }

    /// Calls `handler` on the main queue whenever `name` is posted by any process.
    static func observe(_ name: String, handler: @escaping () -> Void) {
        let box = Unmanaged.passRetained(HandlerBox(handler)).toOpaque()   // lives for the app's lifetime
        CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), box, { _, observer, _, _, _ in
            guard let observer else { return }
            let h = Unmanaged<HandlerBox>.fromOpaque(observer).takeUnretainedValue()
            DispatchQueue.main.async { h.handler() }
        }, name as CFString, nil, .deliverImmediately)
    }

    final class HandlerBox {
        let handler: () -> Void
        init(_ h: @escaping () -> Void) { handler = h }
    }
}

/// App-wide state: the shared prefs (published as a revision counter so every view
/// re-reads on any change), the keyboard's enablement, and the Pro store.
final class AppModel: ObservableObject {
    static let shared = AppModel()

    let prefs: Prefs
    /// Bumped on every pref write (ours or the keyboard's). Views read prefs directly and
    /// depend on this to re-render.
    @Published private(set) var revision = 0
    @Published private(set) var keyboardState: KeyboardEnablement.State = .notAdded
    @Published var farewellDue = false
    /// Set by a locked Pro row; the router shows the Pro screen.
    @Published var upsellFeature: String?

    private var observers: [NSObjectProtocol] = []
    private var suppressDarwinPost = false

    init(prefs: Prefs = Prefs.shared) {
        self.prefs = prefs
        observers.append(NotificationCenter.default.addObserver(forName: Prefs.didChange, object: nil, queue: .main) { [weak self] _ in
            DarwinNotify.post()
            self?.revision &+= 1
        })
        // The keyboard posts the same name after its own writes (row order, one-handed side,
        // kb_seen). Our own posts come back here too; re-reading is harmless.
        DarwinNotify.observe(DarwinNotify.prefsChanged) { [weak self] in
            guard let self else { return }
            self.revision &+= 1
            self.refreshKeyboardState()
        }
    }

    var isPro: Bool { _ = revision; return ProPerks.isPro(prefs) }

    // MARK: Writing

    /// Write a pref (plus the companion writes Android did in onPick callbacks).
    func write(_ key: String, _ value: Any?) {
        for (k, v) in SettingsEffects.companions(key: key, value: value, prefs: prefs) { put(k, v) }
        put(key, value)
    }

    private func put(_ key: String, _ value: Any?) {
        guard let value else { prefs.remove(key); return }
        switch value {
        case let b as Bool: prefs.set(key, b)
        case let i as Int: prefs.set(key, i)
        case let l as Int64: prefs.set(key, l)
        case let d as Double: prefs.set(key, d)
        case let s as String: prefs.set(key, s)
        case let s as Set<String>: prefs.set(key, s)
        default: break
        }
    }

    // MARK: Bindings (read through `revision` so SwiftUI tracks them)

    func bool(_ key: String, _ def: Bool) -> Binding<Bool> {
        Binding(get: { [unowned self] in _ = self.revision; return self.prefs.bool(key, def) },
                set: { [unowned self] in self.write(key, $0) })
    }
    func string(_ key: String, _ def: String) -> Binding<String> {
        Binding(get: { [unowned self] in _ = self.revision; return self.prefs.string(key, def) },
                set: { [unowned self] in self.write(key, $0) })
    }
    func int(_ key: String, _ def: Int) -> Binding<Int> {
        Binding(get: { [unowned self] in _ = self.revision; return self.prefs.int(key, def) },
                set: { [unowned self] in self.write(key, $0) })
    }
    func double(_ key: String, _ def: Double) -> Binding<Double> {
        Binding(get: { [unowned self] in _ = self.revision; return self.prefs.float(key, def) },
                set: { [unowned self] in self.write(key, $0) })
    }

    /// Pro choke point (SettingsActivity.proGate): true if allowed, else routes to the Pro screen.
    func proGate(_ feature: String) -> Bool {
        if isPro { return true }
        upsellFeature = feature
        return false
    }

    // MARK: Keyboard status

    /// The keyboard extension's bundle id (project.yml: $(CLACKPAD_BUNDLE_ID).keyboard).
    var keyboardBundleID: String { (Bundle.main.bundleIdentifier ?? "com.asoc.clackpad") + ".keyboard" }

    func refreshKeyboardState() {
        // `AppleKeyboards` is the enabled-keyboards list in the global defaults domain, which
        // every app can read; iOS has no public API for this question.
        let listed = (UserDefaults.standard.object(forKey: "AppleKeyboards") as? [String])
            .map { KeyboardEnablement.isListed(appleKeyboards: $0, extensionBundleID: keyboardBundleID) }
        let seen = prefs.long(KeyboardEnablement.seenKey, 0)
        let full = prefs.bool(KeyboardEnablement.fullAccessKey, false)
        keyboardState = KeyboardEnablement.state(listed: listed, seenMs: seen, fullAccessReported: full)
        if listed != nil {
            if FarewellPolicy.update(prefs: prefs, enabled: keyboardState != .notAdded) { farewellDue = true }
        }
    }
}
