import Foundation

/// Version history: two prior checkpoints + the live config. Port of SettingsActivity
/// maybeSnapshotHistory / confirmRestoreHistory / confirmRestoreDefaults. A checkpoint is
/// taken once per app session (not per edit) and only when the config changed. The JSON
/// comes from the data agent's `SettingsBackup.exportJSON(prefs:)` (injected), with the
/// history bookkeeping keys stripped so a checkpoint never contains older checkpoints
/// (Android crash-oom1).
public enum ConfigHistory {
    public static let bookkeepingKeys: Set<String> = ["cfg_hist_1", "cfg_hist_1_ts", "cfg_hist_2", "cfg_hist_2_ts"]
    /// Never exported, never imported (Android NON_PORTABLE_PREFS + SecretPrefs.KEYS).
    public static let nonPortableKeys: Set<String> = ["pro_unlocked", "byo_key", "byo_endpoint", "tenor_key", "clip_history"]
    /// Bookkeeping a "Restore Defaults" keeps (entitlement, onboarding/farewell state).
    public static let keptOnReset: Set<String> = nonPortableKeys.union(bookkeepingKeys).union([
        "kb_seen", "kb_full_access", "ime_ever_enabled", "ime_enabled_first_ms", "ime_enabled_last_seen",
        "farewell_pending", "farewell_shown_ms", "farewell_opt_out", "tutorial_seen",
    ])
    public static let maxLength = 1_000_000

    /// The export with bookkeeping/non-portable keys removed, canonical (sorted keys).
    public static func canonical(_ export: Data) -> String? {
        guard var root = (try? JSONSerialization.jsonObject(with: export)) as? [String: Any] else { return nil }
        if var p = root["prefs"] as? [String: Any] {
            for k in bookkeepingKeys.union(nonPortableKeys) { p.removeValue(forKey: k) }
            root["prefs"] = p
        }
        guard let d = try? JSONSerialization.data(withJSONObject: root, options: [.sortedKeys]) else { return nil }
        return String(data: d, encoding: .utf8)
    }

    /// Take a checkpoint if the config changed since the last one. Returns true if written.
    @discardableResult
    public static func snapshot(prefs: Prefs, export: Data, now: Date = Date()) -> Bool {
        for slot in 1...2 where prefs.optionalString("cfg_hist_\(slot)").map({ $0.count > maxLength }) == true {
            prefs.remove("cfg_hist_\(slot)"); prefs.remove("cfg_hist_\(slot)_ts")
        }
        guard let current = canonical(export), current.count <= maxLength else { return false }
        let last1 = prefs.optionalString("cfg_hist_1")
        if last1 == current { return false }
        if let last1 {
            prefs.set("cfg_hist_2", last1)
            prefs.set("cfg_hist_2_ts", prefs.long("cfg_hist_1_ts", 0))
        }
        prefs.set("cfg_hist_1", current)
        prefs.set("cfg_hist_1_ts", Int64(now.timeIntervalSince1970 * 1000))
        return true
    }

    public struct Checkpoint: Equatable, Sendable {
        public let slot: Int
        public let json: String
        public let date: Date?
    }

    public static func checkpoints(prefs: Prefs) -> [Checkpoint] {
        (1...2).compactMap { slot in
            guard let j = prefs.optionalString("cfg_hist_\(slot)") else { return nil }
            let ts = prefs.long("cfg_hist_\(slot)_ts", 0)
            return Checkpoint(slot: slot, json: j, date: ts > 0 ? Date(timeIntervalSince1970: Double(ts) / 1000) : nil)
        }
    }

    /// Clear every pref except the ones `keptOnReset` names.
    public static func restoreDefaults(prefs: Prefs) {
        for k in prefs.store.allEntries().keys where !keptOnReset.contains(k) { prefs.remove(k) }
    }

    /// "just now" / "3 hours ago" / "5 days ago" (SettingsActivity.relTime).
    public static func relativeTime(_ date: Date?, now: Date = Date()) -> String {
        guard let date else { return "previously" }
        let mins = Int(now.timeIntervalSince(date) / 60)
        if mins < 1 { return "just now" }
        if mins < 60 { return "\(mins) minute\(mins == 1 ? "" : "s") ago" }
        if mins < 1440 { let h = mins / 60; return "\(h) hour\(h == 1 ? "" : "s") ago" }
        let d = mins / 1440; return "\(d) day\(d == 1 ? "" : "s") ago"
    }
}

/// FAREWELL-FLOW: noticing that the keyboard was removed. Port of FarewellPolicy.kt.
/// On iOS "enabled" comes from `KeyboardEnablement` (the app's own reading on launch).
public enum FarewellPolicy {
    public static let minTenureMs: Int64 = 60 * 60 * 1000
    public static let repeatFloorMs: Int64 = 90 * 24 * 60 * 60 * 1000

    public static func shouldShowFarewell(everEnabled: Bool, lastSeenEnabled: Bool, farewellPending: Bool,
                                          firstEnabledMs: Int64, lastShownMs: Int64, optedOut: Bool, nowMs: Int64) -> Bool {
        if optedOut || !everEnabled { return false }
        if !lastSeenEnabled && !farewellPending { return false }
        if firstEnabledMs <= 0 || nowMs - firstEnabledMs < minTenureMs { return false }
        if lastShownMs > 0 && nowMs - lastShownMs < repeatFloorMs { return false }
        return true
    }

    public struct Observation: Equatable, Sendable {
        public var enabled, everEnabled, lastSeenEnabled, farewellPending: Bool
        public var firstEnabledMs, lastShownMs: Int64
        public var optedOut: Bool
        public var nowMs: Int64
        public init(enabled: Bool, everEnabled: Bool, lastSeenEnabled: Bool, farewellPending: Bool,
                    firstEnabledMs: Int64, lastShownMs: Int64, optedOut: Bool, nowMs: Int64) {
            self.enabled = enabled; self.everEnabled = everEnabled; self.lastSeenEnabled = lastSeenEnabled
            self.farewellPending = farewellPending; self.firstEnabledMs = firstEnabledMs; self.lastShownMs = lastShownMs
            self.optedOut = optedOut; self.nowMs = nowMs
        }
    }

    public struct Step: Equatable, Sendable {
        public var everEnabled: Bool?
        public var firstEnabledMs: Int64?
        public var lastSeenEnabled: Bool?
        public var farewellPending: Bool?
        public var showFarewell = false
        public var writesNothing: Bool { everEnabled == nil && firstEnabledMs == nil && lastSeenEnabled == nil && farewellPending == nil }
    }

    public static func next(_ o: Observation) -> Step {
        if o.enabled {
            return Step(everEnabled: o.everEnabled ? nil : true,
                        firstEnabledMs: o.firstEnabledMs <= 0 ? o.nowMs : nil,
                        lastSeenEnabled: o.lastSeenEnabled ? nil : true,
                        farewellPending: o.farewellPending ? false : nil)
        }
        let show = shouldShowFarewell(everEnabled: o.everEnabled, lastSeenEnabled: o.lastSeenEnabled,
                                      farewellPending: o.farewellPending, firstEnabledMs: o.firstEnabledMs,
                                      lastShownMs: o.lastShownMs, optedOut: o.optedOut, nowMs: o.nowMs)
        return Step(lastSeenEnabled: o.lastSeenEnabled ? false : nil,
                    farewellPending: show ? true : (o.farewellPending ? false : nil),
                    showFarewell: show)
    }

    /// Read, decide and persist in one go (Android updateImeLifecycleState). Returns whether to show.
    public static func update(prefs: Prefs, enabled: Bool, now: Date = Date()) -> Bool {
        let step = next(Observation(
            enabled: enabled, everEnabled: prefs.bool("ime_ever_enabled", false),
            lastSeenEnabled: prefs.bool("ime_enabled_last_seen", false), farewellPending: prefs.bool("farewell_pending", false),
            firstEnabledMs: prefs.long("ime_enabled_first_ms", 0), lastShownMs: prefs.long("farewell_shown_ms", 0),
            optedOut: prefs.bool("farewell_opt_out", false), nowMs: Int64(now.timeIntervalSince1970 * 1000)))
        if let v = step.everEnabled { prefs.set("ime_ever_enabled", v) }
        if let v = step.firstEnabledMs { prefs.set("ime_enabled_first_ms", v) }
        if let v = step.lastSeenEnabled { prefs.set("ime_enabled_last_seen", v) }
        if let v = step.farewellPending { prefs.set("farewell_pending", v) }
        return step.showFarewell
    }
}

/// Is Clackpad added as a keyboard? iOS gives an app no public API for this; two readings:
/// the `AppleKeyboards` array in the app's global defaults domain (lists enabled keyboard
/// bundle ids, readable by any app), and `kb_seen` — the time (ms) the keyboard last
/// appeared, which the keyboard writes to the shared prefs (only reaches the app with Full Access).
public enum KeyboardEnablement {
    public static let seenKey = "kb_seen"
    public static let fullAccessKey = "kb_full_access"

    public static func isListed(appleKeyboards: [String], extensionBundleID: String) -> Bool {
        appleKeyboards.contains { $0 == extensionBundleID || $0.hasPrefix(extensionBundleID + ".") }
    }

    public enum State: Equatable, Sendable { case notAdded, addedNoFullAccess, ready }

    /// `listed`: AppleKeyboards reading (nil when unknown). `seenMs`: kb_seen.
    public static func state(listed: Bool?, seenMs: Int64, fullAccessReported: Bool) -> State {
        if seenMs > 0 && fullAccessReported { return .ready }
        if listed == true || seenMs > 0 { return fullAccessReported ? .ready : .addedNoFullAccess }
        return .notAdded
    }
}

/// `clackpad://` deep links.
public enum DeepLinkRoute: Equatable, Sendable {
    case home
    case settings(SettingsSection, anchor: String?)
    case search(String)
    case notes, newNote
    /// `clackpad://notes/<id>` (the keyboard's Jot tab opens a note by id).
    case openNote(String)
    case dictionary(word: String?)
    case analytics, extensions
    case typingGame, cultureGame
    case pro
    case dictate(saveAsNote: Bool)
    case onboarding
    case house, licences, privacy, crashHistory, workbench
    /// The Full Access explainer (`settings/fullaccess`, opened by keyboard tabs that need it).
    case fullAccess

    /// Parse `clackpad://<host>/<path...>?query`. Unknown links go home rather than failing.
    public static func parse(_ url: URL) -> DeepLinkRoute {
        guard url.scheme?.lowercased() == "clackpad" else { return .home }
        let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let query = Dictionary((comps?.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { a, _ in a })
        let host = (url.host ?? "").lowercased()
        let parts = url.path.split(separator: "/").map { String($0).removingPercentEncoding ?? String($0) }
        switch host {
        case "settings", "config":
            if let q = query["search"], !q.isEmpty { return .search(q) }
            guard let first = parts.first?.lowercased() else { return .home }
            if first == "pro" { return .pro }
            if first == "fullaccess" || first == "full-access" { return .fullAccess }
            // Android's Settings anchor names the keyboard still uses.
            if first == "recovery" { return .settings(.privacy, anchor: "Text recovery") }
            guard let s = SettingsSection(rawValue: first) else { return .home }
            let anchor = parts.count > 1 ? parts[1...].joined(separator: "/") : query["anchor"]
            return .settings(s, anchor: anchor?.isEmpty == true ? nil : anchor)
        case "search": return .search(query["q"] ?? parts.joined(separator: " "))
        case "notes", "note":
            guard let first = parts.first, !first.isEmpty else { return .notes }
            return first == "new" ? .newNote : .openNote(first)
        case "jot": return .newNote
        case "dictionary", "define":
            let w = parts.first ?? query["word"]
            return .dictionary(word: (w?.isEmpty ?? true) ? nil : w)
        case "analytics": return .analytics
        case "extensions": return .extensions
        case "game", "games":
            return parts.first?.lowercased() == "culture" ? .cultureGame : .typingGame
        case "pro": return .pro
        case "dictate", "voice": return .dictate(saveAsNote: query["note"] == "1" || parts.first == "note")
        case "setup", "onboarding": return .onboarding
        case "house", "suite": return .house
        case "licences", "licenses": return .licences
        case "privacy": return .privacy
        case "crashes", "crash-history": return .crashHistory
        case "workbench": return .workbench
        case "fullaccess", "full-access": return .fullAccess
        default:
            if let s = SettingsSection(rawValue: host) { return .settings(s, anchor: parts.first) }
            return .home
        }
    }
}
