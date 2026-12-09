import Foundation

/// Key-value preference storage shared by the keyboard extension and the container app.
///
/// Keys and value types are the Android app's `clackpad_prefs` keys verbatim (see
/// `clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/PrefTypes.kt`), so a `.clackpad.json`
/// backup exported on Android imports on iOS and vice versa. Port Android call sites
/// literally: `p.getString("ac_strength", "balanced")` becomes
/// `prefs.string("ac_strength", "balanced")`, with the Android default at the call site.
///
/// On iOS the store is `UserDefaults(suiteName: AppGroup.identifier)`; the extension can
/// only read it (and only write it) when the user granted Full Access, otherwise it falls
/// back to the extension's own defaults (Apple rule), see `AppGroup`.
public protocol PrefStore: AnyObject {
    func object(forKey key: String) -> Any?
    func set(_ value: Any?, forKey key: String)
    func allEntries() -> [String: Any]
}

/// In-memory store for tests, previews and the no-Full-Access fallback.
public final class InMemoryPrefStore: PrefStore {
    private var values: [String: Any]
    private let lock = NSLock()
    public init(_ values: [String: Any] = [:]) { self.values = values }
    public func object(forKey key: String) -> Any? { lock.lock(); defer { lock.unlock() }; return values[key] }
    public func set(_ value: Any?, forKey key: String) {
        lock.lock(); defer { lock.unlock() }
        if let value { values[key] = value } else { values.removeValue(forKey: key) }
    }
    public func allEntries() -> [String: Any] { lock.lock(); defer { lock.unlock() }; return values }
}

/// `UserDefaults`-backed store (the App Group suite on iOS).
public final class UserDefaultsPrefStore: PrefStore {
    public let defaults: UserDefaults
    public init(_ defaults: UserDefaults) { self.defaults = defaults }
    public func object(forKey key: String) -> Any? { defaults.object(forKey: key) }
    public func set(_ value: Any?, forKey key: String) {
        if let value { defaults.set(value, forKey: key) } else { defaults.removeObject(forKey: key) }
    }
    public func allEntries() -> [String: Any] {
        // Only our own keys: UserDefaults also returns the global domain.
        defaults.persistentDomain(forName: AppGroup.identifier) ?? defaults.dictionaryRepresentation()
    }
}

/// Typed accessors with Android `SharedPreferences` semantics: a stored value of the wrong
/// type reads as the default (Android's PrefSanitizer drops it; we just ignore it).
public final class Prefs {
    public let store: PrefStore
    public init(store: PrefStore) { self.store = store }

    /// Posted (object: the Prefs instance, userInfo["key"]) after every write through this object.
    public static let didChange = Notification.Name("ClackpadPrefsDidChange")

    public func string(_ key: String, _ def: String) -> String { store.object(forKey: key) as? String ?? def }
    public func optionalString(_ key: String) -> String? { store.object(forKey: key) as? String }
    public func bool(_ key: String, _ def: Bool) -> Bool {
        if let b = store.object(forKey: key) as? Bool { return b }
        return def
    }
    public func int(_ key: String, _ def: Int) -> Int {
        if let i = store.object(forKey: key) as? Int { return i }
        if let n = store.object(forKey: key) as? NSNumber { return n.intValue }
        return def
    }
    public func float(_ key: String, _ def: Double) -> Double {
        if let d = store.object(forKey: key) as? Double { return d }
        if let n = store.object(forKey: key) as? NSNumber { return n.doubleValue }
        return def
    }
    public func long(_ key: String, _ def: Int64) -> Int64 {
        if let n = store.object(forKey: key) as? NSNumber { return n.int64Value }
        return def
    }
    public func stringSet(_ key: String, _ def: Set<String>) -> Set<String> {
        if let a = store.object(forKey: key) as? [String] { return Set(a) }
        return def
    }
    public func contains(_ key: String) -> Bool { store.object(forKey: key) != nil }

    public func set(_ key: String, _ value: String?) { write(key, value) }
    public func set(_ key: String, _ value: Bool) { write(key, value) }
    public func set(_ key: String, _ value: Int) { write(key, value) }
    public func set(_ key: String, _ value: Double) { write(key, value) }
    public func set(_ key: String, _ value: Int64) { write(key, NSNumber(value: value)) }
    public func set(_ key: String, _ value: Set<String>) { write(key, value.sorted()) }
    public func remove(_ key: String) { write(key, nil) }

    private func write(_ key: String, _ value: Any?) {
        store.set(value, forKey: key)
        NotificationCenter.default.post(name: Prefs.didChange, object: self, userInfo: ["key": key])
    }

    /// Process-wide instance. The app and the extension each set this once at launch
    /// (`Prefs.shared = Prefs(store: AppGroup.prefStore())`); tests leave the in-memory default.
    nonisolated(unsafe) public static var shared = Prefs(store: InMemoryPrefStore())
}
