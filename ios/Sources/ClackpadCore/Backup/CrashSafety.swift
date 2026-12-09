import Foundation

/// What may not appear in a crash report: exact secrets the user stored, secret / personal shapes (keys, bearer
/// tokens, URL queries, `content://` / `file://` addresses, app-private and shared-storage paths, iOS container
/// paths) and quoted free text in an exception's message line. Kotlin source: CrashRedactor.kt.
public enum CrashRedactor {
    public static let MASK = "[redacted]"
    public static let MAX_LINE = 200
    static let MIN_SECRET_LEN = 4
    static let SECRET_PREF_KEYS = ["byo_key", "byo_endpoint", "tenor_key"]

    static let urlQuery = DataText.regex("(https?://[^\\s?\"'<>]+)\\?[^\\s\"'<>]*")
    static let opaqueUri = DataText.regex("\\b(content|file)://[^\\s\"'<>]+", .caseInsensitive)
    static let appPath = DataText.regex("(/data/(?:user/\\d+|data)/[\\w.]+/(?:files|cache|code_cache|shared_prefs|databases|no_backup))/[^\\n\"'<>]*?(?=:\\s|\\s\\(|[\\n\"'<>]|$)")
    static let sharedStorage = DataText.regex("(/storage/(?:emulated/\\d+|[0-9A-Fa-f-]+)|/sdcard|/mnt/sdcard)/[^\\n\"'<>]*?(?=:\\s|\\s\\(|[\\n\"'<>]|$)")
    /// iOS: app, app-group and extension containers (adapted: Android's /data paths do not exist on iOS).
    static let iosContainer = DataText.regex("((?:/private)?/var/mobile/Containers/(?:Data|Shared)/(?:Application|AppGroup|PluginKitPlugin)/[0-9A-Fa-f-]+)/[^\\n\"'<>]*?(?=:\\s|\\s\\(|[\\n\"'<>]|$)")
    static let keyValue = DataText.regex("(?i)\\b(api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd|authorization)([\"']?\\s*[:=]\\s*)([^\\s,;&\"']+)")
    static let bearer = DataText.regex("(?i)\\bbearer\\s+[^\\s,;\"']+")
    static let tokenShapes = [
        DataText.regex("\\b(?:sk|pk|rk)-[A-Za-z0-9_\\-]{8,}"),
        DataText.regex("\\bAIza[0-9A-Za-z_\\-]{20,}"),
        DataText.regex("\\beyJ[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\.?[A-Za-z0-9_\\-]*"),
        DataText.regex("[A-Za-z0-9_\\-+/=]{32,}"),
    ]
    static let quoted = DataText.regex("\"[^\"\\n]*\"")
    static let inputString = DataText.regex("(?i)(for input string:?|input string:?|unparseable date:?|invalid (?:color|uri|url):?)\\s*.*")
    static let valueOfType = DataText.regex("\\bValue\\s+.+?\\s+of type\\b")
    static let jsonFragment = DataText.regex("[{\\[].*")

    /// Every secret string the user stored (BYO AI key / endpoint, Tenor key, every extension option), longest first.
    public static func secretsFrom(_ prefs: Prefs, secretStore: Prefs? = nil) -> [String] {
        var out: [String] = []
        func add(_ s: String?) { if let s { let t = DataChars.trim(s); if !out.contains(t) { out.append(t) } } }
        for k in SECRET_PREF_KEYS { add(prefs.optionalString(k)); add(secretStore?.optionalString(k)) }
        for (k, v) in prefs.store.allEntries() where k.hasPrefix("ext.") { add(v as? String) }
        return out.filter { DataText.len($0) >= MIN_SECRET_LEN }.sorted { DataText.len($0) > DataText.len($1) }
    }

    public static func redact(_ text: String, secrets: [String] = []) -> String {
        if text.isEmpty { return text }
        return text.components(separatedBy: "\n").map { redactLine($0, secrets) }.joined(separator: "\n")
    }

    static func isFrame(_ line: String) -> Bool {
        let t = DataChars.trimStart(line)
        return t.hasPrefix("at ") || (t.hasPrefix("... ") && t.hasSuffix(" more"))
    }

    private static func redactLine(_ line: String, _ secrets: [String]) -> String {
        var s = line
        for sec in secrets where !sec.isEmpty && s.contains(sec) { s = s.replacingOccurrences(of: sec, with: MASK) }
        func g(_ m: NSTextCheckingResult, _ i: Int, _ src: String) -> String { DataText.group(m, i, src) ?? "" }
        var src = s
        s = DataText.replace(opaqueUri, src) { "\(g($0, 1, src))://\(MASK)" }; src = s
        s = DataText.replace(urlQuery, src) { "\(g($0, 1, src))?\(MASK)" }; src = s
        for re in [appPath, sharedStorage, iosContainer] { s = DataText.replace(re, src) { "\(g($0, 1, src))/\(MASK)" }; src = s }
        if isFrame(line) { return s }
        s = DataText.replace(keyValue, src) { "\(g($0, 1, src))\(g($0, 2, src))\(MASK)" }; src = s
        s = DataText.replace(bearer, s, "Bearer \(MASK)")
        for re in tokenShapes { s = DataText.replace(re, s, MASK) }
        src = s
        s = DataText.replace(inputString, src) { "\(g($0, 1, src)) \(MASK)" }
        s = DataText.replace(valueOfType, s, "Value \(MASK) of type")
        s = DataText.replace(quoted, s, "\"\(MASK)\"")
        let ns = s as NSString
        let brace = ns.range(of: "{").location
        if brace != NSNotFound { s = ns.substring(to: brace) + DataText.replace(jsonFragment, ns.substring(from: brace), "{\(MASK)}") }
        return DataText.len(s) > MAX_LINE ? DataText.take(s, MAX_LINE) + "…" : s
    }
}

/// The crash-loop rule: THRESHOLD crashes each within GAP_MS of the next, the newest within FRESH_MS of now and after
/// the last safe-mode application. Kotlin source: CrashLoopGuard.kt.
public enum CrashLoopGuard {
    public static let THRESHOLD = 3
    /// Android takes this from the crash-recovery module's streak window (not in this repository); 60 s, as the tests pin.
    public static let GAP_MS: Int64 = 60_000
    public static let FRESH_MS: Int64 = 10 * 60_000

    public static func isLoop(_ capturesNewestFirst: [Int64], now: Int64, after: Int64 = 0) -> Bool {
        let times = capturesNewestFirst.filter { $0 > after }
        guard let newest = times.first else { return false }
        if newest > now || now - newest > FRESH_MS { return false }
        var run = 1
        for i in 1..<max(times.count, 1) where i < times.count {
            if times[i - 1] - times[i] > GAP_MS { break }
            run += 1
            if run >= THRESHOLD { return true }
        }
        return run >= THRESHOLD
    }
}

/// What safe mode switches off (every extension via the registry's safe mode, the active theme, analytics
/// collection), remembering what it changed so Undo restores exactly that. Android's separate `clackpad_safe_mode`
/// file is kept as `safe_mode_*` keys in the shared prefs. Kotlin source: CrashLoopGuard.kt (`SafeMode`).
public enum SafeMode {
    static let K_APPLIED = "safe_mode_applied_ms", K_SEEN = "safe_mode_notice_seen_ms", K_PREV_THEME = "safe_mode_prev_theme"
    static let K_PREV_ANALYTICS = "safe_mode_prev_analytics", K_EXT_OFF = "safe_mode_ext_off", K_THEME_RESET = "safe_mode_theme_reset"
    static let K_ANALYTICS_OFF = "safe_mode_analytics_off", K_ACTIVE = "safe_mode_active"

    public struct Result: Equatable {
        public let extensionsOff: Bool, themeReset: Bool, analyticsOff: Bool
        public var any: Bool { extensionsOff || themeReset || analyticsOff }
    }

    static func extensionsNeedSafeMode(wasSafe: Bool, anyEnabled: Bool) -> Bool { !wasSafe && anyEnabled }

    /// Apply safe mode if `times` (crash capture times, newest first) show a loop not yet answered.
    @discardableResult
    public static func applyIfLooping(_ prefs: Prefs = .shared, store: ExtensionStore? = nil, now: Int64 = DataClock.nowMs(), times: [Int64]) -> Bool {
        if times.isEmpty || !CrashLoopGuard.isLoop(times, now: now) { return false }
        if !CrashLoopGuard.isLoop(times, now: now, after: prefs.long(K_APPLIED, 0)) { return false }
        _ = apply(prefs, store: store, now: now)
        return true
    }

    @discardableResult
    public static func apply(_ prefs: Prefs = .shared, store: ExtensionStore? = nil, now: Int64 = DataClock.nowMs()) -> Result {
        let st = store ?? ExtensionStore.shared
        let extOff = extensionsNeedSafeMode(wasSafe: st.safeMode, anyEnabled: st.list().contains { $0.record.enabled })
        if extOff { st.setSafeMode(true) }
        let theme = prefs.string(ThemeStore.ACTIVE_KEY, "")
        let themeReset = !DataChars.trim(theme).isEmpty && theme != ThemeRegistry.DEFAULT_ID
        if themeReset { prefs.set(K_PREV_THEME, theme); prefs.set(ThemeStore.ACTIVE_KEY, "") }
        let analyticsWasOn = AnalyticsSettings.isOn(prefs)
        if analyticsWasOn {
            prefs.set(K_PREV_ANALYTICS, true)
            prefs.set(AnalyticsSettings.KEY_ON, false)   // direct write: keeps stored data and pending counts
            AnalyticsCollector.shared.refreshConfig(discardPending: false)
        }
        prefs.set(K_APPLIED, now); prefs.set(K_ACTIVE, true)
        prefs.set(K_EXT_OFF, extOff); prefs.set(K_THEME_RESET, themeReset); prefs.set(K_ANALYTICS_OFF, analyticsWasOn)
        return Result(extensionsOff: extOff, themeReset: themeReset, analyticsOff: analyticsWasOn)
    }

    public static func lastResult(_ prefs: Prefs = .shared) -> Result? {
        guard prefs.bool(K_ACTIVE, false) else { return nil }
        return Result(extensionsOff: prefs.bool(K_EXT_OFF, false), themeReset: prefs.bool(K_THEME_RESET, false), analyticsOff: prefs.bool(K_ANALYTICS_OFF, false))
    }

    public static func noticeDue(_ prefs: Prefs = .shared) -> Bool {
        prefs.bool(K_ACTIVE, false) && prefs.long(K_APPLIED, 0) > prefs.long(K_SEEN, 0) && lastResult(prefs)?.any == true
    }

    public static func markNoticeSeen(_ prefs: Prefs = .shared) { prefs.set(K_SEEN, prefs.long(K_APPLIED, 0)) }

    /// Put back exactly what `apply` changed; anything the user changed since is left alone.
    public static func undo(_ prefs: Prefs = .shared, store: ExtensionStore? = nil) {
        if let r = lastResult(prefs) {
            if r.extensionsOff { (store ?? ExtensionStore.shared).setSafeMode(false) }
            if r.themeReset && DataChars.trim(prefs.string(ThemeStore.ACTIVE_KEY, "")).isEmpty {
                prefs.set(ThemeStore.ACTIVE_KEY, prefs.string(K_PREV_THEME, ""))
            }
            if r.analyticsOff && !AnalyticsSettings.isOn(prefs) {
                prefs.set(AnalyticsSettings.KEY_ON, true)
                AnalyticsCollector.shared.refreshConfig(discardPending: false)
            }
        }
        prefs.set(K_ACTIVE, false); prefs.set(K_SEEN, prefs.long(K_APPLIED, 0))
    }
}
