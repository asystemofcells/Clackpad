import Foundation

/// Learned-vernacular runtime (`NativeVernacular.kt`, typing-2): counts the user's own words
/// (and two-word phrases) per language and per app; a word seen `VERN_PROMOTE` times joins the
/// suggestion strip and is shielded from autocorrect. Persisted as the `learned_words` JSON in
/// `JSONBlobFile.vernacular()` (Android: the `learned_words` pref), saved with a 1.2 s debounce.
public final class NativeVernacular {
    public static let VERN_PROMOTE = 3
    public static let VERN_MAX = 1200
    public static let VERN_APP_MAX = 400
    public static let PAIR_PROMOTE = 3
    public static let PAIR_MAX = 600
    public static let PAIR_APP_MAX = 600
    public static let SAVE_DEBOUNCE_MS = 1200
    static let MAX_JSON_LEN = 131_072

    public var lang = "en"
    public var app = "" { didSet { lastVernWordInternal = "" } }
    public var enabled = true
    public var pairsEnabled = true
    public var sensitive = false { didSet { lastVernWordInternal = "" } }
    /// Dictionary words (never "learned" unless already tracked).
    public var wordSet: Set<String> = []

    private let blob: JSONBlobFile
    private let exec: (@escaping () -> Void) -> Void
    private let schedule: (Int, @escaping () -> Void) -> Void
    private var store = OrderedJSONObject()
    private var learned = OrderedCounts()
    private var learnedApp = OrderedCounts()
    private var pairs = OrderedCounts()
    private var pairsApp = OrderedCounts()
    private var lastVernWordInternal = ""
    private var saveScheduled = false

    /// `schedule(ms, block)` runs `block` later (default: main queue); `exec` hops to the save thread.
    public init(blob: JSONBlobFile = .vernacular(),
                exec: @escaping (@escaping () -> Void) -> Void = { $0() },
                schedule: ((Int, @escaping () -> Void) -> Void)? = nil) {
        self.blob = blob
        self.exec = exec
        self.schedule = schedule ?? { ms, block in
            DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(ms), execute: block)
        }
    }

    public var lastWord: String { lastVernWordInternal }

    private func langKey() -> String { lang }
    private func appKeyOrNull() -> String? { app.isEmpty ? nil : "\(lang)@\(app)" }

    public func load() {
        var parsed = OrderedJSONObject.parseOrEmpty(blob.read("{}"))
        parsed = migrateFlatIfNeeded(parsed)
        if parsed.optJSONArray("_offApps") == nil { parsed.put("_offApps", OrderedJSONArray()) }
        if parsed.optJSONObject("_pairs") == nil { parsed.put("_pairs", OrderedJSONObject()) }
        store = parsed
        rebind()
    }

    private func migrateFlatIfNeeded(_ o: OrderedJSONObject) -> OrderedJSONObject {
        var flat = o.length > 0
        for k in o.keys {
            let v = o.opt(k)
            if !(v is Int || v is Double) { flat = false; break }
        }
        return flat ? OrderedJSONObject().put("en", o) : o
    }

    public func rebind() {
        learned = VernacularStore.bucket(store, langKey())
        learnedApp = appKeyOrNull().map { VernacularStore.bucket(store, $0) } ?? OrderedCounts()
        pairs = VernacularStore.pairBucket(store, langKey())
        pairsApp = appKeyOrNull().map { VernacularStore.pairBucket(store, $0) } ?? OrderedCounts()
    }

    public func appOff() -> Bool { !app.isEmpty && VernacularStore.isPaused(store, app) }

    public struct Observation: Equatable {
        public let learned: Bool
        public let promotedNow: String?
        public init(_ learned: Bool, _ promotedNow: String? = nil) { self.learned = learned; self.promotedNow = promotedNow }
    }

    @discardableResult
    public func observe(_ rawWord: String, trackPair: Bool = true) -> Observation {
        if !enabled || sensitive || appOff() || rawWord.isEmpty {
            if trackPair { lastVernWordInternal = "" }
            return Observation(false)
        }
        let w = rawWord.lowercased()
        if !VernacularStore.vernOK(w) {
            if trackPair { lastVernWordInternal = "" }
            return Observation(false)
        }
        let pairDirty = trackPair ? observePair(w) : false
        if wordSet.contains(w) && !learned.containsKey(w) {
            if pairDirty { scheduleSave() }
            return Observation(false)
        }
        let n = (learned[w] ?? 0) + 1
        learned[w] = min(n, 999)
        if !app.isEmpty { learnedApp[w] = min((learnedApp[w] ?? 0) + 1, 999) }
        let promotedNow = n == NativeVernacular.VERN_PROMOTE ? w : nil
        NativeVernacular.evict(&learned, NativeVernacular.VERN_MAX, 1000)
        NativeVernacular.evict(&learnedApp, NativeVernacular.VERN_APP_MAX, 300)
        scheduleSave()
        return Observation(true, promotedNow)
    }

    private func observePair(_ w: String) -> Bool {
        let prev = lastVernWordInternal
        lastVernWordInternal = w
        if !pairsEnabled || prev.isEmpty { return false }
        let key = "\(prev) \(w)"
        pairs[key] = min((pairs[key] ?? 0) + 1, 999)
        if !app.isEmpty { pairsApp[key] = min((pairsApp[key] ?? 0) + 1, 999) }
        NativeVernacular.evict(&pairs, NativeVernacular.PAIR_MAX, 500)
        NativeVernacular.evict(&pairsApp, NativeVernacular.PAIR_APP_MAX, 500)
        return true
    }

    /// Over `cap`: keep the `keep` strongest (stable by insertion order among equal counts).
    static func evict(_ map: inout OrderedCounts, _ cap: Int, _ keep: Int) {
        if map.count <= cap { return }
        let weakestFirst = map.entries.enumerated().sorted { $0.element.1 != $1.element.1 ? $0.element.1 < $1.element.1 : $0.offset < $1.offset }
        let drop = weakestFirst.count - keep
        map.removeKeys(Set(weakestFirst.prefix(drop).map { $0.element.0 }))
    }

    /// Kotlin `sortedByDescending` on an ordered sequence (stable).
    private static func sortDescStable(_ xs: [(String, Int)]) -> [String] {
        xs.enumerated().sorted { $0.element.1 != $1.element.1 ? $0.element.1 > $1.element.1 : $0.offset < $1.offset }.map { $0.element.0 }
    }

    public func promoted() -> [String] {
        NativeVernacular.sortDescStable(learned.entries.filter { $0.1 >= NativeVernacular.VERN_PROMOTE }
            .map { ($0.0, $0.1 + (learnedApp[$0.0] ?? 0) * 3) })
    }

    public func pairContinuations(_ prevWord: String, _ prefix: String, max: Int = 2) -> [String] {
        if appOff() || prevWord.isEmpty { return [] }
        let pfx = prevWord + " "
        let pl = pfx.utf16.count
        var xs: [(String, Int)] = []
        for (k, n) in pairs.entries where n >= NativeVernacular.PAIR_PROMOTE && k.hasPrefix(pfx) {
            let cont = String(decoding: Array(k.utf16)[pl...], as: UTF16.self)
            if cont != prefix && cont.utf16.count > prefix.utf16.count && cont.hasPrefix(prefix) {
                xs.append((cont, n + (pairsApp[k] ?? 0) * 3))
            }
        }
        return Array(NativeVernacular.sortDescStable(xs).prefix(max))
    }

    public func pairContinuationsRest(_ prevWord: String, max: Int = 4) -> [String] {
        if appOff() || prevWord.isEmpty { return [] }
        let pfx = prevWord + " "
        let pl = pfx.utf16.count
        func followersOf(_ map: OrderedCounts) -> [String] {
            NativeVernacular.sortDescStable(map.entries.filter { $0.1 >= NativeVernacular.PAIR_PROMOTE && $0.0.hasPrefix(pfx) })
                .map { String(decoding: Array($0.utf16)[pl...], as: UTF16.self) }
                .filter { !$0.isEmpty }
        }
        let appFollowers = followersOf(pairsApp)
        let langFollowers = followersOf(pairs).filter { !appFollowers.contains($0) }
        return Array((appFollowers + langFollowers).prefix(max))
    }

    /// The text (one word or a two-word phrase) has been learned.
    public func attested(_ text: String) -> Bool {
        if !enabled || appOff() { return false }
        let raw = text.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.isEmpty { return false }
        let words = raw.split(whereSeparator: { $0.isWhitespace }).map { cleanWord(String($0)) }.filter { !$0.isEmpty }
        if words.count == 1 {
            let t = words[0]
            return (learned[t] ?? 0) + (learnedApp[t] ?? 0) >= NativeVernacular.VERN_PROMOTE
        }
        if words.count != 2 { return false }
        let t = "\(words[0]) \(words[1])"
        return (pairs[t] ?? 0) + (pairsApp[t] ?? 0) >= NativeVernacular.PAIR_PROMOTE
    }

    /// `^[^a-z']+|[^a-z']+$` removed.
    private func cleanWord(_ w: String) -> String {
        let u = Array(w.utf16)
        func ok(_ c: UInt16) -> Bool { (c >= 97 && c <= 122) || c == 0x27 }
        var a = 0, b = u.count
        while a < b && !ok(u[a]) { a += 1 }
        while b > a && !ok(u[b - 1]) { b -= 1 }
        return String(decoding: u[a..<b], as: UTF16.self)
    }

    /// Pause / resume learning for the current app. Always false on iOS (hosts are anonymous).
    public func togglePauseHere() -> Bool {
        if app.isEmpty { return false }
        let fresh = VernacularStore.load(blob)
        let now = VernacularStore.togglePause(fresh, app)
        VernacularStore.save(blob, fresh)
        store.put("_offApps", fresh.optJSONArray("_offApps") ?? OrderedJSONArray())
        lastVernWordInternal = ""
        return now
    }

    private func scheduleSave() {
        if saveScheduled { return }
        saveScheduled = true
        schedule(NativeVernacular.SAVE_DEBOUNCE_MS) { [weak self] in
            guard let self else { return }
            self.exec { self.saveScheduled = false; self.flushAndSave() }
        }
    }

    private func flush() {
        VernacularStore.putBucket(store, langKey(), learned)
        if let k = appKeyOrNull() { VernacularStore.putBucket(store, k, learnedApp) }
        VernacularStore.putPairBucket(store, langKey(), pairs)
        if let k = appKeyOrNull() { VernacularStore.putPairBucket(store, k, pairsApp) }
    }

    /// Write now, evicting the weakest entries while the JSON is over 128 KB.
    public func flushAndSave() {
        flush()
        var json = store.toString()
        var guardN = 0
        while json.utf16.count > NativeVernacular.MAX_JSON_LEN && guardN < 4096 {
            let evicted = evictWeakest(pairsFirst: true) || evictWeakest(pairsFirst: false)
            if !evicted { break }
            flush()
            json = store.toString()
            guardN += 1
        }
        blob.write(json)
    }

    private func evictWeakest(pairsFirst: Bool) -> Bool {
        // the first entry with the smallest count across the two maps (Kotlin's iteration order)
        var bestN = Int.max
        var which = -1
        var targetKey = ""
        let maps = pairsFirst ? [pairs, pairsApp] : [learned, learnedApp]
        for (mi, m) in maps.enumerated() {
            for (k, v) in m.entries where v < bestN { bestN = v; which = mi; targetKey = k }
        }
        if which < 0 { return false }
        switch (pairsFirst, which) {
        case (true, 0): pairs[targetKey] = nil
        case (true, _): pairsApp[targetKey] = nil
        case (false, 0): learned[targetKey] = nil
        default: learnedApp[targetKey] = nil
        }
        return true
    }
}
