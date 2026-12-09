#if canImport(UIKit)
import Foundation
import Security
import ClackpadCore

/// The user's own credentials (BYO-AI endpoint + key, Tenor key). Swift twin of
/// SecretPrefs.kt: kept OUT of the ordinary prefs so a settings export never carries them
/// and an import can never set them. On iOS they live in the Keychain, in the App Group's
/// access group (an App Group id is a valid keychain access group without a separate
/// keychain-sharing entitlement), so the app writes and the keyboard reads the same item.
/// If the Keychain refuses (e.g. the extension has no Full Access, or the entitlement is
/// missing in a dev build) the value falls back to the plain pref of the same name, which
/// is also where an Android `.clackpad.json` could have put a legacy value; a successful
/// Keychain write removes that pref copy (SecretPrefs.migrate).
public enum SecretStore {
    public static let keys: Set<String> = ["byo_key", "byo_endpoint", "tenor_key"]
    static let service = "com.asoc.clackpad.secrets"

    public static func get(_ key: String, prefs: Prefs = Prefs.shared) -> String {
        precondition(keys.contains(key), "\(key) is not a secret")
        if let v = keychainRead(key) { return v }
        return prefs.string(key, "")
    }

    public static func set(_ key: String, _ value: String?, prefs: Prefs = Prefs.shared) {
        precondition(keys.contains(key), "\(key) is not a secret")
        let v = value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if v.isEmpty {
            keychainDelete(key)
            if prefs.contains(key) { prefs.remove(key) }
            return
        }
        if keychainWrite(key, v) {
            if prefs.contains(key) { prefs.remove(key) }
        } else {
            prefs.set(key, v)
        }
    }

    /// Move any pref-held legacy value into the Keychain (call from the app at launch).
    public static func migrateFromPrefs(_ prefs: Prefs = Prefs.shared) {
        for k in keys {
            guard let v = prefs.optionalString(k), !v.isEmpty else { continue }
            if keychainRead(k) == nil, keychainWrite(k, v) { prefs.remove(k) }
            else if keychainRead(k) != nil { prefs.remove(k) }
        }
    }

    private static func baseQuery(_ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: key,
         kSecAttrAccessGroup as String: AppGroup.identifier]
    }

    static func keychainRead(_ key: String) -> String? {
        var q = baseQuery(key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
              let data = out as? Data, let s = String(data: data, encoding: .utf8), !s.isEmpty else { return nil }
        return s
    }

    @discardableResult
    static func keychainWrite(_ key: String, _ value: String) -> Bool {
        let data = Data(value.utf8)
        let q = baseQuery(key)
        let upd: [String: Any] = [kSecValueData as String: data]
        let st = SecItemUpdate(q as CFDictionary, upd as CFDictionary)
        if st == errSecSuccess { return true }
        if st != errSecItemNotFound { return false }
        var add = q
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
    }

    static func keychainDelete(_ key: String) {
        SecItemDelete(baseQuery(key) as CFDictionary)
    }

    /// RemoteAi.enabled / configFrom.
    public static func byoConfig(_ prefs: Prefs = Prefs.shared) -> ByoConfig? {
        guard prefs.bool("byo_enabled", false) else { return nil }
        let endpoint = get("byo_endpoint", prefs: prefs)
        let c = ByoConfig(endpoint: endpoint, key: get("byo_key", prefs: prefs), model: prefs.string("byo_model", ""),
                          provider: ByoConfig.provider(pref: prefs.string("byo_provider", "auto"), endpoint: endpoint))
        return c.isComplete ? c : nil
    }
}
#endif
