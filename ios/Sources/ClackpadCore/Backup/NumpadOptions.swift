import Foundation

/// The Numpad section's settings: `numpad_scope` (where the payment keypad is used) and `numpad_options`, ONE small JSON
/// object the keypad reads, e.g. `{"style":"holo","digits":"inter","period":"middot","del":"arrow","haptic":"thock","glow":"cyan"}`.
///
/// The JSON is only ever written in the canonical form `sanitize` returns: exactly the known keys, each with one of its
/// known values (anything else falls back to the default; "glow" also takes a custom #RRGGBB, stored upper-case), so a
/// restored backup or a hand-edited import can never put an unknown key or value in front of the keypad.
/// `PrefSanitizer` runs the same repair at process start. Kotlin source: NumpadOptions.kt.
public enum NumpadOptions {
    public static let KEY_SCOPE = "numpad_scope"
    public static let KEY_OPTIONS = "numpad_options"

    public static let SCOPE_PAYMENT = "payment"
    public static let SCOPE_ALL = "all"
    public static let SCOPE_OFF = "off"
    public static let SCOPES = [SCOPE_PAYMENT, SCOPE_ALL, SCOPE_OFF]

    /// Key -> allowed values; the first value of each list is its default. Order is the order the Numpad screen shows.
    public static let SCHEMA: [(key: String, values: [String])] = [
        ("style", ["classic", "holo"]),
        ("digits", ["arimo", "inter", "dmsans", "figtree", "geist", "sora"]),
        ("period", ["period", "middot", "bullet", "comma"]),
        ("del", ["outline", "solid", "arrow", "text"]),
        ("haptic", ["click", "off", "tick", "thock"]),
        // Holo legend glow: a named preset, "accent" (follow the keyboard's glow / accent colour) or a custom #RRGGBB.
        ("glow", ["cyan", "accent", "violet", "magenta", "amber", "green", "white"]),
    ]

    /// Keys that also accept a custom colour (#RRGGBB) besides their presets.
    private static let COLOUR_KEYS: Set<String> = ["glow"]

    /// RGB of each named "glow" preset ("accent" resolves at runtime from the keyboard's `glow_color`).
    public static let GLOW_PRESETS: [(name: String, rgb: Int)] = [
        ("cyan", 0x37E6FF), ("violet", 0x9C86FF), ("magenta", 0xFF4FD8), ("amber", 0xFFB23D), ("green", 0x3DFF9A), ("white", 0xF4F7FF),
    ]
    public static let ACCENT_FALLBACK = "#8E7BFF"

    /// More than this is not a keypad setting; refused before parsing.
    public static let MAX_JSON = 2048

    private static func allowed(_ key: String) -> [String]? { SCHEMA.first { $0.key == key }?.values }

    /// `^#[0-9A-Fa-f]{6}$`
    public static func isCustomColour(_ v: String) -> Bool {
        let u = Array(v.utf16)
        return u.count == 7 && u[0] == 0x23 && u.dropFirst().allSatisfy {
            ($0 >= 0x30 && $0 <= 0x39) || ($0 >= 0x41 && $0 <= 0x46) || ($0 >= 0x61 && $0 <= 0x66)
        }
    }

    public static func defaultValue(_ key: String) -> String { allowed(key)?.first ?? "" }

    /// `value` in its canonical form when `key` allows it, else nil.
    public static func canonicalValue(_ key: String, _ value: String?) -> String? {
        guard let ok = allowed(key), let value else { return nil }
        if ok.contains(value) { return value }
        if COLOUR_KEYS.contains(key) && isCustomColour(value) { return value.uppercased() }
        return nil
    }

    /// The opaque RGB for a stored "glow" value: a preset, a custom #RRGGBB, or for "accent" the keyboard's `accentHex`.
    /// Anything unparseable falls back to the default accent violet.
    public static func glowRGB(_ value: String, accentHex: String?) -> Int {
        if let p = GLOW_PRESETS.first(where: { $0.name == value }) { return p.rgb }
        let hex = value == "accent" ? accentHex?.trimmingCharacters(in: .whitespaces) : value
        if let hex, isCustomColour(hex), let n = Int(hex.dropFirst(), radix: 16) { return n }
        return Int(ACCENT_FALLBACK.dropFirst(), radix: 16) ?? 0x8E7BFF
    }

    /// The scope to use for a stored value: anything unknown means the default, payment apps only.
    public static func scopeOf(_ raw: String?) -> String { raw.flatMap { SCOPES.contains($0) ? $0 : nil } ?? SCOPE_PAYMENT }

    public static func scope(_ p: Prefs) -> String { scopeOf(p.string(KEY_SCOPE, SCOPE_PAYMENT)) }

    private static func parse(_ json: String?) -> [String: Any]? {
        guard let json, json.utf16.count <= MAX_JSON, let d = json.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: d)) as? [String: Any]
    }

    /// Canonical JSON for `json`: every known key present in schema order, unknown keys dropped, unknown values replaced by the default.
    public static func sanitize(_ json: String?) -> String {
        let src = parse(json)
        let body = SCHEMA.map { entry -> String in
            let v = (src?[entry.key] as? String).flatMap { canonicalValue(entry.key, $0) } ?? entry.values[0]
            return "\"\(entry.key)\":\"\(v)\""
        }
        return "{" + body.joined(separator: ",") + "}"
    }

    /// True when `json` is already exactly what `sanitize` would return.
    public static func isCanonical(_ json: String?) -> Bool { json != nil && sanitize(json) == json }

    /// The value of `key` in `json` after validation ("" for an unknown key).
    public static func valueOf(_ json: String?, _ key: String) -> String {
        let clean = parse(sanitize(json))
        return clean?[key] as? String ?? ""
    }

    /// `json` with `key` set to `value` (ignored when `key` does not allow `value`).
    public static func with(_ json: String?, _ key: String, _ value: String) -> String {
        guard let v = canonicalValue(key, value) else { return sanitize(json) }
        var cur = parse(sanitize(json)) ?? [:]
        cur[key] = v
        let body = SCHEMA.map { "\"\($0.key)\":\"\((cur[$0.key] as? String) ?? $0.values[0])\"" }
        return "{" + body.joined(separator: ",") + "}"
    }

    public static func load(_ p: Prefs) -> String { sanitize(p.contains(KEY_OPTIONS) ? p.string(KEY_OPTIONS, "") : nil) }
}
