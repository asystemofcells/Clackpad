import Foundation

/// A JSON text kept in one file of the App Group (the iOS home of an Android string pref).
/// Whenever the legacy pref (`legacyKey`) holds a value it is moved into the file (migration / restore).
/// Reads are cached by file modification so a per-keystroke `read()` is cheap.
public final class JSONBlobFile {
    public let url: URL
    private let prefs: Prefs?
    private let legacyKey: String
    private let lock = NSLock()
    private var cached: String?
    private var cachedStamp: Date?
    /// Bumped on every `write` from this process (cache key for parsed views).
    public private(set) var version = 0

    public init(url: URL, prefs: Prefs? = nil, legacyKey: String = "") {
        self.url = url; self.prefs = prefs; self.legacyKey = legacyKey
    }

    private func stamp() -> Date? {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.modificationDate]) as? Date
    }

    /// The stored text, or `def` when nothing is stored.
    public func read(_ def: String = "{}") -> String {
        lock.lock(); defer { lock.unlock() }
        // A value in the legacy pref (first run after an update, or a settings backup restored
        // into prefs) replaces the file and leaves the pref.
        if let p = prefs, !legacyKey.isEmpty, let legacy = p.optionalString(legacyKey) {
            writeLocked(legacy)
            p.remove(legacyKey)
            return legacy
        }
        let st = stamp()
        if st == nil { return cached ?? def }
        if let c = cached, st == cachedStamp { return c }
        guard let data = try? Data(contentsOf: url), let s = String(data: data, encoding: .utf8) else { return cached ?? def }
        cached = s
        cachedStamp = st
        return s
    }

    public func write(_ text: String) {
        lock.lock(); defer { lock.unlock() }
        writeLocked(text)
    }

    private func writeLocked(_ text: String) {
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? text.data(using: .utf8)?.write(to: url, options: .atomic)
        cached = text
        cachedStamp = stamp()
        version &+= 1
    }

    /// `learned_words.json` under `AppGroup.directory(.vernacular)`, migrating the `learned_words` pref.
    public static func vernacular(prefs: Prefs = Prefs.shared) -> JSONBlobFile {
        JSONBlobFile(url: AppGroup.directory(.vernacular).appendingPathComponent("learned_words.json"), prefs: prefs, legacyKey: "learned_words")
    }

    /// `user_corrections.json` under `AppGroup.directory(.corrections)`, migrating the `user_corrections` pref.
    public static func corrections(prefs: Prefs = Prefs.shared) -> JSONBlobFile {
        JSONBlobFile(url: AppGroup.directory(.corrections).appendingPathComponent("user_corrections.json"), prefs: prefs, legacyKey: "user_corrections")
    }
}

/// The learned-vernacular store (`VernacularStore.kt`): one JSON object with per-language
/// (`en`) and per-app (`en@pkg`) word buckets, `_pairs` (the same for two-word phrases) and
/// `_offApps` (apps where learning is paused). Android keeps it in the `learned_words` pref;
/// iOS keeps the identical JSON in `JSONBlobFile.vernacular()`. iOS hosts are anonymous
/// (`FieldInfo.hostApp` is ""), so the per-app buckets stay empty in practice.
///
/// Also holds the settings-side operations of SettingsActivity (forget one word, forget all,
/// export, merge-import).
public enum VernacularStore {
    static let OFF_APPS = "_offApps"
    static let PAIRS = "_pairs"

    /// `^[a-z][a-z']{1,23}$`
    static func vernOK(_ s: String) -> Bool {
        let u = Array(s.utf16)
        if u.count < 2 || u.count > 24 { return false }
        if !(u[0] >= 97 && u[0] <= 122) { return false }
        for c in u.dropFirst() where !((c >= 97 && c <= 122) || c == 0x27) { return false }
        return true
    }

    /// Ordered (word -> count) map.
    public typealias Bucket = OrderedCounts

    public static func bucket(_ store: OrderedJSONObject, _ key: String) -> OrderedCounts {
        var out = OrderedCounts()
        guard let o = store.optJSONObject(key) else { return out }
        for k in o.keys {
            let n = o.optInt(k, 0)
            if n > 0 && vernOK(k) { out[k] = min(n, 999) }
        }
        return out
    }

    public static func putBucket(_ store: OrderedJSONObject, _ key: String, _ m: OrderedCounts) {
        if m.isEmpty { store.remove(key); return }
        let o = OrderedJSONObject()
        for (w, n) in m.entries { o.put(w, n) }
        store.put(key, o)
    }

    private static func splitPair(_ k: String) -> (String, String)? {
        let u = Array(k.utf16)
        guard let sp = u.firstIndex(of: 0x20), sp >= 1, sp == u.lastIndex(of: 0x20) else { return nil }
        return (String(decoding: u[..<sp], as: UTF16.self), String(decoding: u[(sp + 1)...], as: UTF16.self))
    }

    public static func pairBucket(_ store: OrderedJSONObject, _ key: String) -> OrderedCounts {
        var out = OrderedCounts()
        guard let pairsObj = store.optJSONObject(PAIRS), let o = pairsObj.optJSONObject(key) else { return out }
        for k in o.keys {
            let n = o.optInt(k, 0)
            guard let (a, b) = splitPair(k) else { continue }
            if n > 0 && vernOK(a) && vernOK(b) { out[k] = min(n, 999) }
        }
        return out
    }

    public static func putPairBucket(_ store: OrderedJSONObject, _ key: String, _ m: OrderedCounts) {
        let pairsObj: OrderedJSONObject
        if let p = store.optJSONObject(PAIRS) { pairsObj = p } else { pairsObj = OrderedJSONObject(); store.put(PAIRS, pairsObj) }
        if m.isEmpty { pairsObj.remove(key); return }
        let o = OrderedJSONObject()
        for (k, n) in m.entries { o.put(k, n) }
        pairsObj.put(key, o)
    }

    /// Words with a language-wide count >= threshold, strongest (count + 3 x this app's) first.
    public static func promotedWords(_ store: OrderedJSONObject, lang: String, pkg: String, threshold: Int = 3) -> [String] {
        let wide = words(store)
        let app = pkg.isEmpty ? [:] : wordsForApp(store, pkg)
        return stableSortDesc(wide.filter { $0.value >= threshold }.map { ($0.key, $0.value + (app[$0.key] ?? 0) * 3) })
    }

    /// Kotlin `sortedByDescending` (stable) over HashMap order; ties here break by word so the
    /// result is deterministic (Java's HashMap order is not reproducible anyway).
    static func stableSortDesc(_ xs: [(String, Int)]) -> [String] {
        xs.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : $0.0 < $1.0 }.map { $0.0 }
    }

    public static func load(_ blob: JSONBlobFile) -> OrderedJSONObject { OrderedJSONObject.parseOrEmpty(blob.read("{}")) }

    public static func save(_ blob: JSONBlobFile, _ store: OrderedJSONObject) { blob.write(store.toString()) }

    /// word -> summed count over every language bucket (not per-app, not `_` keys).
    public static func words(_ store: OrderedJSONObject) -> [String: Int] {
        var out: [String: Int] = [:]
        for key in store.keys where !key.hasPrefix("_") && !key.contains("@") {
            guard let b = store.optJSONObject(key) else { continue }
            for w in b.keys { out[w, default: 0] += b.optInt(w, 0) }
        }
        return out
    }

    public static func wordsForApp(_ store: OrderedJSONObject, _ pkg: String) -> [String: Int] {
        if pkg.isEmpty { return [:] }
        var out: [String: Int] = [:]
        let suffix = "@" + pkg
        for key in store.keys where key.hasSuffix(suffix) {
            guard let b = store.optJSONObject(key) else { continue }
            for w in b.keys { out[w, default: 0] += b.optInt(w, 0) }
        }
        return out
    }

    public static func purgeWord(_ store: OrderedJSONObject, _ w: String) {
        for key in store.keys where !key.hasPrefix("_") { store.optJSONObject(key)?.remove(w) }
        purgeWordFromPairs(store, w)
    }

    public static func purgeWordFromPairs(_ store: OrderedJSONObject, _ w: String) {
        guard let pairs = store.optJSONObject(PAIRS) else { return }
        for key in pairs.keys {
            guard let bucket = pairs.optJSONObject(key) else { continue }
            for pk in bucket.keys {
                guard let (a, b) = splitPair(pk) else { continue }
                if a == w || b == w { bucket.remove(pk) }
            }
        }
    }

    public static func purgePair(_ store: OrderedJSONObject, _ pairKey: String) {
        guard let pairsObj = store.optJSONObject(PAIRS) else { return }
        for key in pairsObj.keys { pairsObj.optJSONObject(key)?.remove(pairKey) }
    }

    public static func clearAllPairs(_ store: OrderedJSONObject) { store.put(PAIRS, OrderedJSONObject()) }

    public static func pairs(_ store: OrderedJSONObject) -> [String: Int] {
        var out: [String: Int] = [:]
        guard let pairsObj = store.optJSONObject(PAIRS) else { return out }
        for name in pairsObj.keys {
            guard let b = pairsObj.optJSONObject(name) else { continue }
            for k in b.keys { out[k, default: 0] += b.optInt(k, 0) }
        }
        return out
    }

    public static func offApps(_ store: OrderedJSONObject) -> [String] {
        guard let arr = store.optJSONArray(OFF_APPS) else { return [] }
        return (0..<arr.length).map { arr.optString($0) }.filter { !$0.isEmpty }
    }

    public static func isPaused(_ store: OrderedJSONObject, _ pkg: String) -> Bool { !pkg.isEmpty && offApps(store).contains(pkg) }

    @discardableResult
    public static func togglePause(_ store: OrderedJSONObject, _ pkg: String) -> Bool {
        var cur = offApps(store)
        let nowPaused: Bool
        if let i = cur.firstIndex(of: pkg) { cur.remove(at: i); nowPaused = false } else { cur.append(pkg); nowPaused = true }
        store.put(OFF_APPS, OrderedJSONArray(cur))
        return nowPaused
    }

    @discardableResult
    public static func togglePause(_ blob: JSONBlobFile, _ pkg: String) -> Bool {
        let store = load(blob)
        let now = togglePause(store, pkg)
        save(blob, store)
        return now
    }

    public static func isPaused(_ blob: JSONBlobFile, _ pkg: String) -> Bool { isPaused(load(blob), pkg) }

    public static func resumeApp(_ store: OrderedJSONObject, _ pkg: String) {
        var cur = offApps(store)
        if let i = cur.firstIndex(of: pkg) { cur.remove(at: i); store.put(OFF_APPS, OrderedJSONArray(cur)) }
    }

    /// "word word" has been typed at least `threshold` times (a real reduplication like "bye bye").
    public static func isAttestedReduplication(_ store: OrderedJSONObject, _ word: String, threshold: Int = 3) -> Bool {
        if word.isEmpty { return false }
        return (pairs(store)["\(word) \(word)"] ?? 0) >= threshold
    }

    // MARK: settings-side operations (SettingsActivity)

    /// The learned words, strongest first, for the settings list (SettingsActivity.vernacularWordList).
    public static func list(_ blob: JSONBlobFile = .vernacular(), limit: Int = .max) -> [(word: String, count: Int)] {
        let w = words(load(blob))
        return Array(w.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(limit)).map { ($0.key, $0.value) }
    }

    /// Forget one word everywhere (word buckets and pairs).
    public static func forget(_ word: String, _ blob: JSONBlobFile = .vernacular()) {
        let store = load(blob)
        purgeWord(store, word)
        save(blob, store)
    }

    /// "Forget all learned words": the blob becomes `{}`.
    public static func forgetAll(_ blob: JSONBlobFile = .vernacular()) { blob.write("{}") }

    /// The vernacular-only export file (`clackpad-vernacular.json`): the configJson() envelope with just
    /// `learned_words`, pretty-printed with 2 spaces like Android's `toString(2)`.
    public static func exportJSON(_ blob: JSONBlobFile = .vernacular()) -> String {
        let inner = load(blob).toString()
        var q = ""
        OrderedJSON.quote(inner, into: &q)
        return "{\n  \"clackpad_config\": 1,\n  \"prefs\": {\"learned_words\": {\n    \"t\": \"s\",\n    \"v\": \(q)\n  }}\n}"
    }

    /// The `learned_words` object inside a config export, a vernacular export or a raw blob; nil otherwise.
    public static func extractLearnedWordsBlob(_ text: String) -> OrderedJSONObject? {
        guard let root = try? OrderedJSONObject(string: text) else { return nil }
        if root.has("clackpad_config") {
            guard let v = root.optJSONObject("prefs")?.optJSONObject("learned_words")?.opt("v") as? String else { return nil }
            return try? OrderedJSONObject(string: v)
        }
        return (root.has(OFF_APPS) || root.has(PAIRS)) ? root : nil
    }

    /// MERGE import: the max count per word/pair, union of `_offApps`. False when the text is not a vernacular file.
    @discardableResult
    public static func mergeImport(_ incomingText: String, _ blob: JSONBlobFile = .vernacular()) -> Bool {
        guard let incoming = extractLearnedWordsBlob(incomingText) else { return false }
        let current = load(blob)
        merge(incoming, into: current)
        save(blob, current)
        return true
    }

    static func merge(_ incoming: OrderedJSONObject, into current: OrderedJSONObject) {
        for key in incoming.keys {
            switch key {
            case OFF_APPS:
                var seen = Set<String>()
                let merged = (offApps(current) + offApps(incoming)).filter { seen.insert($0).inserted }
                current.put(OFF_APPS, OrderedJSONArray(merged))
            case PAIRS:
                let curPairs: OrderedJSONObject
                if let p = current.optJSONObject(PAIRS) { curPairs = p } else { curPairs = OrderedJSONObject(); current.put(PAIRS, curPairs) }
                let incPairs = incoming.optJSONObject(PAIRS) ?? OrderedJSONObject()
                for bk in incPairs.keys {
                    guard let incBucket = incPairs.optJSONObject(bk) else { continue }
                    let curBucket: OrderedJSONObject
                    if let b = curPairs.optJSONObject(bk) { curBucket = b } else { curBucket = OrderedJSONObject(); curPairs.put(bk, curBucket) }
                    for pk in incBucket.keys { curBucket.put(pk, max(curBucket.optInt(pk, 0), incBucket.optInt(pk, 0))) }
                }
            default:
                guard let incBucket = incoming.optJSONObject(key) else { continue }
                let curBucket: OrderedJSONObject
                if let b = current.optJSONObject(key) { curBucket = b } else { curBucket = OrderedJSONObject(); current.put(key, curBucket) }
                for w in incBucket.keys { curBucket.put(w, max(curBucket.optInt(w, 0), incBucket.optInt(w, 0))) }
            }
        }
    }
}

/// Insertion-ordered String -> Int map (Kotlin `LinkedHashMap<String, Int>`); updating a
/// key keeps its position, removing and re-adding moves it to the end.
public struct OrderedCounts: Equatable {
    private(set) var keys: [String] = []
    private var map: [String: Int] = [:]
    public init() {}
    public var count: Int { map.count }
    public var isEmpty: Bool { map.isEmpty }
    public subscript(_ k: String) -> Int? {
        get { map[k] }
        set {
            if let v = newValue {
                if map.updateValue(v, forKey: k) == nil { keys.append(k) }
            } else if map.removeValue(forKey: k) != nil {
                keys.removeAll { $0 == k }
            }
        }
    }
    public func containsKey(_ k: String) -> Bool { map[k] != nil }
    public var entries: [(String, Int)] { keys.map { ($0, map[$0]!) } }
    public mutating func removeKeys(_ ks: Set<String>) {
        if ks.isEmpty { return }
        for k in ks { map.removeValue(forKey: k) }
        keys.removeAll { ks.contains($0) }
    }
}
