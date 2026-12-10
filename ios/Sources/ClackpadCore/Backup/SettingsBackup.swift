import Foundation

/// The result of a settings import. Kotlin source: SettingsActivity.kt (`applyConfigJsonText`'s toast counts).
public struct BackupImportReport: Equatable {
    /// Prefs written from the file.
    public var applied = 0
    /// Keys whose declared type differs from what this device stores (skipped, like Android).
    public var wrongType = 0
    /// Keys that are never imported (entitlement, secrets, analytics consent).
    public var refused = 0
    /// Values the sanitizer removed or clamped afterwards.
    public var sanitized = 0
}

public enum SettingsBackupError: Error, Equatable { case notAConfig }

/// Settings export / import in Android's `.clackpad.json` format:
/// `{"clackpad_config":1,"prefs":{"<key>":{"t":"b|i|f|l|s","v":<value>}}}` (indent 2). String sets are not
/// exported (Android skips them too). Kotlin source: SettingsActivity.kt (`configJson`, `applyConfigJsonText`,
/// `extractLearnedWordsBlob`, `mergeVernacularBlob`).
public enum SettingsBackup {
    /// Never exported, never imported (Android `NON_PORTABLE_PREFS` = `pro_unlocked` + `SecretPrefs.KEYS`).
    public static let NON_PORTABLE: Set<String> = ["pro_unlocked", "byo_key", "byo_endpoint", "tenor_key", "clip_history"]
    /// Version-history bookkeeping (crash-oom1): never embedded in an export.
    public static let BOOKKEEPING: Set<String> = ["cfg_hist_1", "cfg_hist_1_ts", "cfg_hist_2", "cfg_hist_2_ts"]
    /// iOS keeps Android's separate `clackpad_analytics` file as `analytics_*` keys in the shared prefs; consent and
    /// analytics switches never travel in a settings file (on Android they were in another file, so never exported).
    public static let DEVICE_ONLY_PREFIXES = ["analytics_", "safe_mode_", "db_recovered_"]
    public static let LEARNED_WORDS = "learned_words"

    static func isDeviceOnly(_ k: String) -> Bool { DEVICE_ONLY_PREFIXES.contains { k.hasPrefix($0) } }

    /// The export; `skipKeys` drops more keys from this one export (e.g. `["learned_words"]`).
    public static func exportJSON(prefs: Prefs, skipKeys: Set<String> = []) -> Data {
        var o = DJObject()
        let all = prefs.store.allEntries()
        for k in all.keys.sorted() {
            if NON_PORTABLE.contains(k) || BOOKKEEPING.contains(k) || skipKeys.contains(k) || isDeviceOnly(k) { continue }
            guard let (t, v) = typed(k, all[k]!) else { continue }
            o[k] = .object(DJObject([("t", .string(t)), ("v", v)]))
        }
        return Data(DJWriter.write(DJObject([("clackpad_config", .int(1)), ("prefs", .object(o))]), indent: 2).utf8)
    }

    /// Imports every pref the file names (replacing), skipping non-portable keys and keys whose declared type
    /// differs from the one this device stores, then sanitises. Throws when the text is not a config.
    @discardableResult
    public static func importJSON(_ data: Data, into prefs: Prefs) throws -> BackupImportReport {
        guard let root = try? DJParser.object(data), let o = root.optObject("prefs") else { throw SettingsBackupError.notAConfig }
        var rep = BackupImportReport()
        let known = prefs.store.allEntries()
        for (k, item) in o.entries {
            if NON_PORTABLE.contains(k) || isDeviceOnly(k) { rep.refused += 1; continue }
            guard let it = item.objectValue else { continue }
            let declared = it.optString("t")
            if let existing = known[k], let actual = typed(k, existing)?.0, actual != declared { rep.wrongType += 1; continue }
            guard let v = it["v"] else { continue }
            switch declared {
            case "b": guard let b = v.boolValue else { continue }; prefs.set(k, b)
            case "i": guard let n = v.int64Value, v.isNumber else { continue }; prefs.set(k, Int(Int32(truncatingIfNeeded: n)))
            case "f": guard let d = v.doubleValue else { continue }; prefs.set(k, d)
            case "l": guard let n = v.int64Value, v.isNumber else { continue }; prefs.set(k, n)
            case "s":
                guard let raw = v.stringValue else { continue }
                let cap = k == LEARNED_WORDS ? 131072 : (k == "chin_stickers" || k == "snippets") ? 65536 : 4096
                prefs.set(k, DataText.take(DataText.replace(controlRe, raw, ""), cap))
            default: continue
            }
            rep.applied += 1
        }
        rep.sanitized = PrefSanitizer.sanitize(prefs)
        return rep
    }
    private static let controlRe = DataText.regex("[\\u0000-\\u0008\\u000B-\\u001F]")

    /// The (type letter, JSON value) Android would export for a stored value; nil for sets and unknown types.
    /// The generated `PrefTypes` table decides between bool / int / float / long when the store returns an NSNumber.
    static func typed(_ key: String, _ v: Any) -> (String, DJValue)? {
        if let s = v as? String { return ("s", .string(s)) }
        if v is [String] || v is Set<String> { return nil }
        let declared = PrefTypes.TABLE[key] ?? ""
        switch v {
        case let b as Bool where type(of: v) == Bool.self: return ("b", .bool(b))
        case let i as Int where type(of: v) == Int.self:
            if declared.contains("L") && !declared.contains("I") { return ("l", .int(Int64(i))) }
            if declared.contains("F") && !declared.contains("I") { return ("f", .double(Double(i))) }
            return ("i", .int(Int64(i)))
        case let d as Double where type(of: v) == Double.self:
            if !d.isFinite { return nil }
            return ("f", .double(d))
        case let f as Float where type(of: v) == Float.self:
            if !f.isFinite { return nil }
            return ("f", .double(Double(f)))
        case let l as Int64 where type(of: v) == Int64.self: return ("l", .int(l))
        default: break
        }
        guard let n = v as? NSNumber else { return nil }
        let objc = String(cString: n.objCType)
        if declared == "B" || objc == "c" || objc == "B" { return ("b", .bool(n.boolValue)) }
        if declared == "F" || objc == "d" || objc == "f" {
            let d = n.doubleValue
            return d.isFinite ? ("f", .double(d)) : nil
        }
        if declared == "L" { return ("l", .int(n.int64Value)) }
        if declared == "I" { return ("i", .int(Int64(n.int32Value))) }
        let x = n.int64Value
        return Int32(exactly: x) != nil ? ("i", .int(x)) : ("l", .int(x))
    }

    // MARK: vernacular (learned words) export / merge

    /// Just the learned-words blob, in the config envelope (Android "Export vernacular").
    public static func exportVernacular(prefs: Prefs) -> Data {
        let blob = prefs.optionalString(LEARNED_WORDS) ?? "{}"
        let p = DJObject([(LEARNED_WORDS, .object(DJObject([("t", .string("s")), ("v", .string(blob))])))])
        return Data(DJWriter.write(DJObject([("clackpad_config", .int(1)), ("prefs", .object(p))]), indent: 2).utf8)
    }

    /// The learned-words object from a full or vernacular-only export, or a raw blob with `_offApps` / `_pairs`.
    public static func extractLearnedWords(_ text: String) -> DJObject? {
        guard let root = try? DJParser.object(text) else { return nil }
        if root.has("clackpad_config") {
            guard let v = root.optObject("prefs")?.optObject(LEARNED_WORDS)?.string("v") else { return nil }
            return try? DJParser.object(v)
        }
        return root.has("_offApps") || root.has("_pairs") ? root : nil
    }

    /// MERGE import: max count per word / pair, union of `_offApps`. Returns false when the text is not a vernacular file.
    @discardableResult
    public static func mergeVernacular(_ text: String, into prefs: Prefs) -> Bool {
        guard let incoming = extractLearnedWords(text) else { return false }
        var cur = (try? DJParser.object(prefs.optionalString(LEARNED_WORDS) ?? "{}")) ?? DJObject()
        func ints(_ o: DJObject?) -> [(String, Int)] { (o?.keys ?? []).map { ($0, o!.optInt($0)) } }
        for k in incoming.keys {
            switch k {
            case "_offApps":
                var merged: [String] = []
                for a in (cur.optArray("_offApps") ?? []) + (incoming.optArray("_offApps") ?? []) {
                    if let s = a.coercedNonEmpty, !merged.contains(s) { merged.append(s) }
                }
                cur["_offApps"] = .array(merged.map { .string($0) })
            case "_pairs":
                var cp = cur.optObject("_pairs") ?? DJObject()
                let ip = incoming.optObject("_pairs") ?? DJObject()
                for bk in ip.keys {
                    var cb = cp.optObject(bk) ?? DJObject()
                    for (pk, n) in ints(ip.optObject(bk)) { cb[pk] = .int(Int64(max(cb.optInt(pk), n))) }
                    cp[bk] = .object(cb)
                }
                cur["_pairs"] = .object(cp)
            default:
                guard let ib = incoming.optObject(k) else { continue }
                var cb = cur.optObject(k) ?? DJObject()
                for (w, n) in ints(ib) { cb[w] = .int(Int64(max(cb.optInt(w), n))) }
                cur[k] = .object(cb)
            }
        }
        prefs.set(LEARNED_WORDS, DJWriter.write(cur))
        return true
    }
}

private extension DJValue {
    /// org.json `optString` of an array element, non-empty.
    var coercedNonEmpty: String? { if isNull { return nil }; let s = coercedString; return s.isEmpty ? nil : s }
}

/// Makes the shared prefs safe to read: a value of a type the code does not read the key with is dropped, a non-finite
/// float is dropped, the layers keymap is validated / canonicalised, `user_corrections` is repaired, a slider value is
/// clamped into its bounds. Kotlin source: PrefSanitizer.kt.
public enum PrefSanitizer {
    /// Returns how many values were removed or rewritten.
    @discardableResult
    public static func sanitize(_ p: Prefs, table: [String: String] = PrefTypes.TABLE, ranges: [String: (Double, Double)] = PrefTypes.RANGES) -> Int {
        var n = 0
        for (k, v) in p.store.allEntries() {
            guard let allowed = table[k] else { continue }
            if !matches(allowed, v) { p.remove(k); n += 1; continue }
            if k == NumpadOptions.KEY_OPTIONS, let s = v as? String, !NumpadOptions.isCanonical(s) { p.set(k, NumpadOptions.sanitize(s)); n += 1; continue }
            if k == NumpadOptions.KEY_SCOPE, let s = v as? String, !NumpadOptions.SCOPES.contains(s) { p.remove(k); n += 1; continue }
            if k == UserCorrections.KEY, let s = v as? String, !UserCorrections.isCanonical(s) {
                let clean = UserCorrections.sanitize(s)
                if UserCorrections.parse(s).isEmpty { p.remove(k) } else { p.set(k, clean) }
                n += 1; continue
            }
            if k == "keymap_v1", let s = v as? String {
                let r = KeymapModel.parse(s)
                if !r.ok { p.remove(k); n += 1 } else if let c = r.canonical, c != s { p.set(k, c); n += 1 }
                continue
            }
            guard let r = ranges[k] else { continue }
            if allowed.contains("I"), let i = intValue(v) {
                if Double(i) < r.0 || Double(i) > r.1 { p.set(k, min(max(i, Int(r.0)), Int(r.1))); n += 1 }
            } else if allowed.contains("F"), let d = doubleValue(v) {
                if d < r.0 || d > r.1 { p.set(k, min(max(d, r.0), r.1)); n += 1 }
            }
        }
        return n
    }

    private static func isBool(_ v: Any) -> Bool {
        if type(of: v) == Bool.self { return true }
        if let n = v as? NSNumber { let t = String(cString: n.objCType); return t == "c" || t == "B" }
        return false
    }
    private static func intValue(_ v: Any) -> Int? {
        if isBool(v) { return nil }
        if type(of: v) == Int.self { return v as? Int }
        if type(of: v) == Int64.self { return (v as? Int64).map { Int($0) } }
        if let n = v as? NSNumber, type(of: v) != Double.self { let t = String(cString: n.objCType); if t != "d" && t != "f" { return n.intValue } }
        return nil
    }
    private static func doubleValue(_ v: Any) -> Double? {
        if isBool(v) { return nil }
        if let d = v as? Double, type(of: v) == Double.self { return d }
        if let f = v as? Float, type(of: v) == Float.self { return Double(f) }
        if let i = v as? Int, type(of: v) == Int.self { return Double(i) }
        if let l = v as? Int64, type(of: v) == Int64.self { return Double(l) }
        if let n = v as? NSNumber { return n.doubleValue }
        return nil
    }

    /// iOS stores Android floats as Double and ints as Int / NSNumber: a whole number is accepted for F (UserDefaults
    /// cannot tell 1.0 from 1), any integer for I and L; a non-finite float never.
    static func matches(_ allowed: String, _ v: Any) -> Bool {
        allowed.contains { c in
            switch c {
            case "S": return v is String
            case "B": return isBool(v)
            case "T": return v is [String] || v is Set<String>
            case "I", "L": return intValue(v) != nil
            case "F": return doubleValue(v).map { $0.isFinite } ?? false
            default: return false
            }
        }
    }
}
