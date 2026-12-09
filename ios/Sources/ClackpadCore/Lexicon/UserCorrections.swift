import Foundation

/// The user's own autocorrect rules, typo -> fix (`UserCorrections.kt`). Android keeps the JSON
/// object in the `user_corrections` pref; iOS keeps the same JSON in `JSONBlobFile.corrections()`
/// (`AppGroup.directory(.corrections)/user_corrections.json`). The never-correct list stays in
/// the `no_correct` pref (a comma-separated string) as on Android.
public enum UserCorrections {
    public static let KEY = "user_corrections"
    public static let MAX_ENTRIES = 500
    public static let MAX_LEN = 32

    /// Trimmed, lower-cased, U+2019 -> `'`; letters plus `'`/`-` only, at least one letter, <= 32.
    public static func clean(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let w = Autocorrect.kotlinTrim(raw).lowercased().replacingOccurrences(of: "\u{2019}", with: "'")
        if w.isEmpty || w.utf16.count > MAX_LEN { return nil }
        var letters = 0
        for c in w.utf16 {
            if TextUnits.isLetter(c) { letters += 1 } else if c != 0x27 && c != 0x2D { return nil }
        }
        return letters > 0 ? w : nil
    }

    public static func pair(_ typo: String?, _ fix: String?) -> (String, String)? {
        guard let t = clean(typo), let f = clean(fix) else { return nil }
        return t == f ? nil : (t, f)
    }

    /// Ordered rules from the JSON text (bad entries dropped, at most 500).
    public static func parse(_ raw: String?) -> OrderedRules {
        guard let raw, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let obj = try? OrderedJSONObject(string: raw) else { return OrderedRules() }
        var out = OrderedRules()
        for k in obj.keys {
            if out.count >= MAX_ENTRIES { break }
            guard let v = obj.opt(k) as? String, let p = pair(k, v) else { continue }
            out[p.0] = p.1
        }
        return out
    }

    public static func toJson(_ rules: OrderedRules) -> String {
        let o = OrderedJSONObject()
        for (t, f) in rules.entries { o.put(t, f) }
        return o.toString()
    }

    public static func sanitize(_ raw: String?) -> String { toJson(parse(raw)) }
    public static func isCanonical(_ raw: String?) -> Bool { raw != nil && sanitize(raw) == raw }

    public static func load(_ blob: JSONBlobFile = .corrections()) -> OrderedRules { parse(blob.read("")) }

    public static func save(_ blob: JSONBlobFile = .corrections(), _ rules: OrderedRules) {
        blob.write(rules.isEmpty ? "" : toJson(rules))
    }

    public enum Problem: Equatable { case BAD_TYPO, BAD_FIX, SAME, FULL }

    public enum Result: Equatable {
        case ok(typo: String, fix: String)
        case rejected(Problem)
    }

    public static func check(_ rules: OrderedRules, _ typo: String?, _ fix: String?) -> Result {
        guard let t = clean(typo) else { return .rejected(.BAD_TYPO) }
        guard let f = clean(fix) else { return .rejected(.BAD_FIX) }
        if t == f { return .rejected(.SAME) }
        if rules[t] == nil && rules.count >= MAX_ENTRIES { return .rejected(.FULL) }
        return .ok(typo: t, fix: f)
    }

    public static func with(_ rules: OrderedRules, _ typo: String?, _ fix: String?) -> (OrderedRules?, Problem?) {
        switch check(rules, typo, fix) {
        case let .ok(t, f):
            var r = rules
            r[t] = f
            return (r, nil)
        case let .rejected(p): return (nil, p)
        }
    }

    public static func without(_ rules: OrderedRules, _ typo: String) -> OrderedRules {
        var r = rules
        r[Autocorrect.kotlinTrim(typo).lowercased()] = nil
        return r
    }

    // ── the never-correct list (`no_correct` pref) ──

    public static func neverWords(_ p: Prefs) -> [String] {
        var seen = Set<String>()
        return p.string("no_correct", "").split(separator: ",", omittingEmptySubsequences: false)
            .map { Autocorrect.kotlinTrim(String($0)) }.filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    /// `[a-z']{1,32}`
    static func isNeverWord(_ w: String) -> Bool {
        let u = Array(w.utf16)
        return !u.isEmpty && u.count <= 32 && u.allSatisfy { ($0 >= 97 && $0 <= 122) || $0 == 0x27 }
    }

    @discardableResult
    public static func addNever(_ p: Prefs, _ word: String) -> Bool {
        let w = Autocorrect.kotlinTrim(word).lowercased()
        if !isNeverWord(w) { return false }
        let have = neverWords(p)
        if have.contains(w) { return false }
        p.set("no_correct", (have + [w]).joined(separator: ","))
        return true
    }

    public static func removeNever(_ p: Prefs, _ word: String) {
        let w = Autocorrect.kotlinTrim(word).lowercased()
        let have = neverWords(p)
        if !have.contains(w) { return }
        p.set("no_correct", have.filter { $0 != w }.joined(separator: ","))
        let stats = NeverCorrectStats.load(p)
        NeverCorrectStats.remove(stats, w)
        NeverCorrectStats.save(p, stats)
    }
}

/// Insertion-ordered String -> String map (Kotlin `LinkedHashMap<String, String>`).
public struct OrderedRules: Equatable {
    public private(set) var keys: [String] = []
    private var map: [String: String] = [:]
    public init() {}
    public init(_ pairs: [(String, String)]) { for (k, v) in pairs { self[k] = v } }
    public var count: Int { map.count }
    public var isEmpty: Bool { map.isEmpty }
    public subscript(_ k: String) -> String? {
        get { map[k] }
        set {
            if let v = newValue {
                if map.updateValue(v, forKey: k) == nil { keys.append(k) }
            } else if map.removeValue(forKey: k) != nil {
                keys.removeAll { $0 == k }
            }
        }
    }
    public var entries: [(String, String)] { keys.map { ($0, map[$0]!) } }
    public var dictionary: [String: String] { map }
}

/// How often autocorrect was told to leave a word alone (`NeverCorrectStats.kt`): the
/// `no_correct_stats` pref, `{word: {count, lastMs}}`, capped at 1200 (evicts to 1000).
public enum NeverCorrectStats {
    static let PREF_KEY = "no_correct_stats"
    public static let MAX_ENTRIES = 1200
    public static let KEEP_ENTRIES = 1000

    public static func load(_ prefs: Prefs) -> OrderedJSONObject { OrderedJSONObject.parseOrEmpty(prefs.string(PREF_KEY, "{}")) }
    public static func save(_ prefs: Prefs, _ store: OrderedJSONObject) { prefs.set(PREF_KEY, store.toString()) }

    public static func counts(_ store: OrderedJSONObject) -> [(String, Int)] {
        store.keys.map { ($0, store.optJSONObject($0)?.optInt("count", 0) ?? 0) }
    }

    public static func count(_ store: OrderedJSONObject, _ word: String) -> Int {
        store.optJSONObject(Autocorrect.kotlinTrim(word).lowercased())?.optInt("count", 0) ?? 0
    }

    public static func bump(_ store: OrderedJSONObject, _ word: String, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) {
        let w = Autocorrect.kotlinTrim(word).lowercased()
        if w.isEmpty { return }
        let n = count(store, w) + 1
        store.put(w, OrderedJSONObject().put("count", n).put("lastMs", Int(nowMs)))
        evict(store)
    }

    public static func remove(_ store: OrderedJSONObject, _ word: String) { store.remove(Autocorrect.kotlinTrim(word).lowercased()) }

    private static func evict(_ store: OrderedJSONObject) {
        if store.length <= MAX_ENTRIES { return }
        let weakestFirst = store.keys.enumerated().map { ($0.element, count(store, $0.element), $0.offset) }
            .sorted { $0.1 != $1.1 ? $0.1 < $1.1 : $0.2 < $1.2 }
        let drop = weakestFirst.count - KEEP_ENTRIES
        for i in 0..<drop { store.remove(weakestFirst[i].0) }
    }

    public static func bump(_ prefs: Prefs, _ word: String) {
        let store = load(prefs)
        bump(store, word)
        save(prefs, store)
    }
}

/// Which language a typed word belongs to, for the "languages you type" stats (`LangGuess.kt`).
/// Swift has no `Character.UnicodeScript`; scripts are recognised by their Unicode blocks.
public enum LangGuess {
    public static let EN = "en"
    public static let UNKNOWN = "?"
    static let SCRIPT = "script:"

    static func scriptOf(_ v: UInt32) -> String? {
        func r(_ a: UInt32, _ b: UInt32) -> Bool { v >= a && v <= b }
        if r(0x0900, 0x097F) || r(0xA8E0, 0xA8FF) { return "Deva" }
        if r(0x0400, 0x052F) || r(0x1C80, 0x1C8F) || r(0x2DE0, 0x2DFF) || r(0xA640, 0xA69F) { return "Cyrl" }
        if r(0x4E00, 0x9FFF) || r(0x3400, 0x4DBF) || r(0x20000, 0x323AF) || r(0xF900, 0xFAFF) || r(0x2E80, 0x2FDF) ||
            v == 0x3005 || v == 0x3007 || r(0x3021, 0x3029) || r(0x3038, 0x303B) { return "Hani" }
        if r(0x3040, 0x309F) || r(0x30A0, 0x30FF) || r(0x31F0, 0x31FF) || r(0xFF66, 0xFF9F) { return "Kana" }
        if r(0xAC00, 0xD7AF) || r(0x1100, 0x11FF) || r(0x3130, 0x318F) || r(0xA960, 0xA97F) || r(0xD7B0, 0xD7FF) || r(0xFFA0, 0xFFDC) { return "Hang" }
        if r(0x0600, 0x06FF) || r(0x0750, 0x077F) || r(0x0870, 0x08FF) || r(0xFB50, 0xFDFF) || r(0xFE70, 0xFEFF) { return "Arab" }
        if r(0x0370, 0x03FF) || r(0x1F00, 0x1FFF) { return "Grek" }
        if r(0x0590, 0x05FF) || r(0xFB1D, 0xFB4F) { return "Hebr" }
        if r(0x0E00, 0x0E7F) { return "Thai" }
        if r(0x0980, 0x09FF) { return "Beng" }
        if r(0x0B80, 0x0BFF) { return "Taml" }
        // Latin / Common / Inherited letters
        if v < 0x0250 || r(0x0250, 0x02FF) || r(0x1D00, 0x1DBF) || r(0x1E00, 0x1EFF) || r(0x2C60, 0x2C7F) ||
            r(0xA720, 0xA7FF) || r(0xAB30, 0xAB6F) || r(0xFF21, 0xFF3A) || r(0xFF41, 0xFF5A) || r(0x2070, 0x209F) ||
            r(0x2100, 0x214F) { return nil }
        return "other"
    }

    /// `script:Xxxx` for the first letter outside Latin/Common/Inherited, else nil.
    public static func script(_ word: String) -> String? {
        for sc in word.unicodeScalars {
            switch sc.properties.generalCategory {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: break
            default: continue
            }
            if let s = scriptOf(sc.value) { return SCRIPT + s }
        }
        return nil
    }

    public static func of(_ word: String, isEnglish: (String) -> Bool, lang2: String, isLang2: (String) -> Bool) -> String {
        if let s = script(word) { return s }
        if isEnglish(word) { return EN }
        if lang2 != "off" && !lang2.isEmpty && isLang2(word) { return lang2 }
        return UNKNOWN
    }

    static let SCRIPT_NAMES: [String: String] = [
        "Deva": "Devanagari script", "Cyrl": "Cyrillic script", "Hani": "Chinese characters (Han)",
        "Kana": "Japanese kana", "Hang": "Korean (Hangul)", "Arab": "Arabic script", "Grek": "Greek",
        "Hebr": "Hebrew", "Thai": "Thai", "Beng": "Bengali script", "Taml": "Tamil script", "other": "Other scripts",
    ]

    public static func label(_ code: String) -> String {
        if code == EN { return "English" }
        if code == UNKNOWN { return "Not recognised (names, slang, other languages)" }
        if code == "hi" { return "Hindi (romanised)" }
        if code.hasPrefix(SCRIPT) { return SCRIPT_NAMES[String(code.dropFirst(SCRIPT.count))] ?? "Other scripts" }
        return TypingConstants.LANG_NAMES[code] ?? code
    }
}

/// Word lists from `assets/dicts/` (`DictAssets.kt`): `pack_<name>.json` (tech, slang, names)
/// and `lang_<code>.json` (second languages), JSON arrays of strings, cached.
public enum DictAssets {
    nonisolated(unsafe) private static var cache: [String: [String]] = [:]
    private static let lock = NSLock()
    nonisolated(unsafe) public static var resources: Resources?

    public static func pack(_ name: String, _ res: Resources? = nil) -> [String] { load("pack_\(name)", res) }
    public static func lang(_ code: String, _ res: Resources? = nil) -> [String] { load("lang_\(code)", res) }

    private static func load(_ stem: String, _ res: Resources?) -> [String] {
        lock.lock()
        if let c = cache[stem] { lock.unlock(); return c }
        lock.unlock()
        var words: [String] = []
        let r = res ?? resources ?? Resources.shared
        if let text = r.text("dicts/\(stem).json"), let arr = try? OrderedJSONArray(string: text) {
            for i in 0..<arr.length {
                let w = Autocorrect.kotlinTrim(arr.optString(i, ""))
                if !w.isEmpty { words.append(w) }
            }
        }
        lock.lock(); defer { lock.unlock() }
        if cache[stem] == nil { cache[stem] = words }
        return cache[stem] ?? words
    }

    public static func release() { lock.lock(); cache.removeAll(); lock.unlock() }
}
