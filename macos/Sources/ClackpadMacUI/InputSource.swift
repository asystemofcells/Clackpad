import AppKit
import Carbon.HIToolbox

/// Puts the input method where macOS looks for it, and asks macOS about it.
public enum InputMethod {
    public enum State: Int, Comparable {
        /// Not in the Input Methods folder, or an older copy is.
        case missing
        /// In place, but not in the list of input sources.
        case installed
        /// In the list, not the one in use.
        case added
        case inUse
        public static func < (a: State, b: State) -> Bool { a.rawValue < b.rawValue }
    }

    static let bundleName = "Clackpad Keyboard.app"
    public static var installedURL: URL {
        FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Input Methods/\(bundleName)", isDirectory: true)
    }
    /// The copy the settings app carries.
    public static var embeddedURL: URL? {
        let u = Bundle.main.bundleURL.appendingPathComponent("Contents/SharedSupport/\(bundleName)", isDirectory: true)
        return FileManager.default.fileExists(atPath: u.path) ? u : nil
    }

    private static func version(_ url: URL) -> String? {
        guard let d = NSDictionary(contentsOf: url.appendingPathComponent("Contents/Info.plist")) else { return nil }
        return "\(d["CFBundleShortVersionString"] ?? "") (\(d["CFBundleVersion"] ?? ""))"
    }

    public static var state: State {
        guard let have = version(installedURL) else { return .missing }
        if let e = embeddedURL, version(e) != have { return .missing }
        guard let mode = source(Identifiers.inputMode), flag(mode, kTISPropertyInputSourceIsEnabled), isAllowed(mode: true) else { return .installed }
        return flag(mode, kTISPropertyInputSourceIsSelected) ? .inUse : .added
    }

    static func source(_ id: String) -> TISInputSource? {
        let filter = [kTISPropertyInputSourceID as String: id] as CFDictionary
        return (TISCreateInputSourceList(filter, true)?.takeRetainedValue() as? [TISInputSource])?.first
    }

    static func flag(_ s: TISInputSource, _ key: CFString) -> Bool {
        guard let p = TISGetInputSourceProperty(s, key) else { return false }
        return CFBooleanGetValue(Unmanaged<CFBoolean>.fromOpaque(p).takeUnretainedValue())
    }

    /// Copies the input method into place (replacing an older one) and tells macOS about it.
    public static func install() throws {
        guard let from = embeddedURL else { throw CocoaError(.fileNoSuchFile) }
        let to = installedURL, fm = FileManager.default
        try fm.createDirectory(at: to.deletingLastPathComponent(), withIntermediateDirectories: true)
        let fresh = to.deletingLastPathComponent().appendingPathComponent(".\(UUID().uuidString).app", isDirectory: true)
        try fm.copyItem(at: from, to: fresh)
        if fm.fileExists(atPath: to.path) { _ = try fm.replaceItemAt(to, withItemAt: fresh) } else { try fm.moveItem(at: fresh, to: to) }
        // An older copy still running is let go; macOS starts the new one at the next key.
        NSRunningApplication.runningApplications(withBundleIdentifier: Identifiers.input).forEach { $0.terminate() }
        LSRegisterURL(to as CFURL, true)
        let status = TISRegisterInputSource(to as CFURL)
        if status != noErr { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
    }

    /// Asks macOS to add Clackpad to the input sources. macOS opens System Settings and asks the person to
    /// allow it, so this only starts things: `state` says when it has happened. The input method and its one
    /// mode are allowed separately; this asks for whichever is still missing.
    public static func add() {
        let next = isAllowed(mode: false) ? Identifiers.inputMode : Identifiers.input
        if let s = source(next) { TISEnableInputSource(s) }
    }

    /// What the person has allowed, from macOS's own record of it (only ever read here). The text services
    /// call a source enabled as soon as it is asked for, so they can't be used for this.
    private static func isAllowed(mode: Bool) -> Bool {
        for (domain, key) in [("com.apple.inputsources", "AppleEnabledThirdPartyInputSources"), ("com.apple.HIToolbox", "AppleEnabledInputSources")] {
            CFPreferencesAppSynchronize(domain as CFString)
            let list = CFPreferencesCopyAppValue(key as CFString, domain as CFString) as? [[String: Any]] ?? []
            if list.contains(where: { $0["Bundle ID"] as? String == Identifiers.input && ($0["Input Mode"] as? String == Identifiers.inputMode) == mode }) { return true }
        }
        return false
    }

    @discardableResult
    public static func select() -> Bool {
        guard let s = source(Identifiers.inputMode) else { return false }
        return TISSelectInputSource(s) == noErr
    }

    private static var waiting: Timer?
    /// Chooses Clackpad as soon as it is in the list, for as long as `seconds`.
    public static func selectWhenAllowed(within seconds: TimeInterval, then done: @escaping (Bool) -> Void = { _ in }) {
        waiting?.invalidate()
        let end = Date().addingTimeInterval(seconds)
        var askedForMode = isAllowed(mode: false)
        waiting = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { t in
            let now = state
            if now == .added { select() }
            // The first question answered: ask the second.
            if now == .installed, !askedForMode, isAllowed(mode: false) { askedForMode = true; add() }
            if now == .inUse || Date() > end { t.invalidate(); done(now == .inUse) }
        }
    }

    /// One line per source of ours, for `--turn-on`.
    public static var report: String {
        [Identifiers.input, Identifiers.inputMode].map { id in
            guard let s = source(id) else { return "\(id): unknown to macOS" }
            return "\(id): enabled \(flag(s, kTISPropertyInputSourceIsEnabled)), selectable \(flag(s, kTISPropertyInputSourceIsSelectCapable)), selected \(flag(s, kTISPropertyInputSourceIsSelected))"
        }.joined(separator: "\n")
    }

    /// Takes Clackpad out of the input sources and the Input Methods folder. Settings and words stay.
    public static func remove() throws {
        for id in [Identifiers.inputMode, Identifiers.input] {
            if let s = source(id) { TISDeselectInputSource(s); TISDisableInputSource(s) }
        }
        NSRunningApplication.runningApplications(withBundleIdentifier: Identifiers.input).forEach { $0.terminate() }
        if FileManager.default.fileExists(atPath: installedURL.path) { try FileManager.default.removeItem(at: installedURL) }
    }

    public static func openKeyboardSettings() {
        if let u = URL(string: "x-apple.systempreferences:com.apple.Keyboard-Settings.extension") { NSWorkspace.shared.open(u) }
    }

    /// macOS's own spelling correction is on (System Settings > Keyboard > Text Input > Edit).
    public static var systemAlsoCorrects: Bool {
        CFPreferencesAppSynchronize(kCFPreferencesAnyApplication)
        return (CFPreferencesCopyAppValue("NSAutomaticSpellingCorrectionEnabled" as CFString, kCFPreferencesAnyApplication) as? Bool) ?? true
    }
}
