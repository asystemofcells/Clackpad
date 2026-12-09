import Foundation

/// Damaged-store handling shared by the JSON-file stores (Wordbook, AnalyticsStore): a file
/// that cannot be parsed is moved to `<file>.bad`, the store starts empty, and a one-shot
/// notice flag `db_recovered_<name>` is set in prefs for the UI to show.
/// Kotlin source: DbRecovery.kt (SQLite corruption handling, adapted to JSON files because
/// SQLite3 cannot be imported in the Linux-tested core).
enum DataStoreRecovery {
    static func flagKey(_ name: String) -> String { "db_recovered_\(name)" }

    static func park(_ file: URL, name: String, prefs: Prefs) {
        let bad = file.deletingLastPathComponent().appendingPathComponent(file.lastPathComponent + ".bad")
        try? FileManager.default.removeItem(at: bad)
        if (try? DataFiles.move(file, bad)) == nil { try? FileManager.default.removeItem(at: file) }
        prefs.set(flagKey(name), true)
    }

    static func take(name: String, prefs: Prefs) -> Bool {
        let was = prefs.bool(flagKey(name), false)
        if was { prefs.remove(flagKey(name)) }
        return was
    }
}

/// Looked-up words scheduled for review with FSRS. Android keeps them in SQLite
/// (`wordbook.db`, tables `cards` and `daily`); iOS keeps the same rows in
/// `AppGroup.directory(.wordbook)/wordbook.json`, written atomically and re-read when another
/// process (keyboard extension vs app) changed it. Kotlin source: Wordbook.kt.
public final class Wordbook {
    public static let keyNewLimit = "wordbook_new_limit"
    public static let keyReviewLimit = "wordbook_review_limit"
    public static let defaultNewLimit = 20
    public static let defaultReviewLimit = 200
    public static let capacity = 20_000
    public static let boxCount = 5
    static let legacyKey = "wordbook"
    static let storeName = "wordbook.db"
    private static let boxDays = [1, 2, 7, 21, 60]
    private let scheduler: Fsrs
    /// Deck cap (Android `CAPACITY`); settable for tests.
    var capacityLimit = Wordbook.capacity

    /// Kotlin source: Wordbook.kt (`Entry`).
    public struct Entry: Equatable {
        public let word: String
        public var addedAt: Int64
        public var dueAt: Int64 { card.due }
        public var card: FsrsCard
        public var reps: Int = 0
        public var lapses: Int = 0
        public var lang: String = MultiLangDict.english
        public init(word: String, addedAt: Int64, card: FsrsCard, reps: Int = 0, lapses: Int = 0, lang: String = MultiLangDict.english) {
            self.word = word; self.addedAt = addedAt; self.card = card; self.reps = reps; self.lapses = lapses; self.lang = lang
        }
        public var box: Int {
            guard let s = card.stability else { return 1 }
            if s < 2 { return 1 }
            if s < 7 { return 2 }
            if s < 21 { return 3 }
            if s < 60 { return 4 }
            return 5
        }
        public var isNew: Bool { card.lastReview == nil }
    }

    public let file: URL
    public let prefs: Prefs
    private let clock: () -> Int64
    private let zone: () -> TimeZone
    private let lock = NSRecursiveLock()
    private var cards: [String: Entry] = [:]
    private var daily: [Int64: (Int, Int)] = [:]
    private var loadedStamp: (Int64, Int64)? = nil

    public init(dir: URL, prefs: Prefs, clock: @escaping () -> Int64 = DataClock.nowMs,
                zone: @escaping () -> TimeZone = { .current }, scheduler: Fsrs = Fsrs()) {
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        self.file = dir.appendingPathComponent("wordbook.json")
        self.prefs = prefs
        self.clock = clock
        self.zone = zone
        self.scheduler = scheduler
    }

    nonisolated(unsafe) private static var _shared: Wordbook?
    public static var shared: Wordbook {
        get {
            let d = AppGroup.directory(.wordbook)
            if let s = _shared, s.file.deletingLastPathComponent() == d { return s }
            let s = Wordbook(dir: d, prefs: Prefs.shared)
            _shared = s
            return s
        }
        set { _shared = newValue }
    }

    // MARK: storage

    private func stamp() -> (Int64, Int64)? {
        DataFiles.exists(file) ? (DataFiles.mtime(file), DataFiles.size(file)) : nil
    }

    private func ensureLoaded() {
        let s = stamp()
        if let l = loadedStamp, let s, l == s { return }
        if loadedStamp == nil && s == nil && cards.isEmpty {
            // First open with no file: migrate the pre-database JSON pref, as onCreate did.
            migrateLegacy()
            loadedStamp = (0, 0)
            return
        }
        if s == nil { loadedStamp = (0, 0); return }
        cards = [:]; daily = [:]
        guard let data = try? Data(contentsOf: file), let root = try? DJParser.object(data),
              let arr = root.optArray("cards") else {
            DataStoreRecovery.park(file, name: Wordbook.storeName, prefs: prefs)
            loadedStamp = (0, 0)
            return
        }
        for v in arr {
            guard let o = v.objectValue else { continue }
            let w = o.optString("word")
            if w.isEmpty { continue }
            func optD(_ k: String) -> Double? { o[k]?.doubleValue }
            func optL(_ k: String) -> Int64? { o[k]?.int64Value }
            let card = FsrsCard(state: CardState.of(o.optInt("state", 1)), step: optL("step").map { Int($0) },
                                stability: optD("stability"), difficulty: optD("difficulty"),
                                due: o.optLong("due"), lastReview: optL("last_review"))
            cards[w] = Entry(word: w, addedAt: o.optLong("added_at"), card: card, reps: o.optInt("reps"),
                             lapses: o.optInt("lapses"), lang: o.optString("lang", MultiLangDict.english))
        }
        for v in root.optArray("daily") ?? [] {
            guard let o = v.objectValue else { continue }
            daily[o.optLong("day")] = (o.optInt("introduced"), o.optInt("reviewed"))
        }
        loadedStamp = s
    }

    private func persist() {
        var arr: [DJValue] = []
        for e in cards.values.sorted(by: { $0.word < $1.word }) {
            var o = DJObject()
            o.put("word", e.word); o.put("lang", e.lang); o.put("added_at", e.addedAt)
            o.put("state", e.card.state.value)
            o["step"] = e.card.step.map { .int(Int64($0)) } ?? .null
            o["stability"] = e.card.stability.map { .double($0) } ?? .null
            o["difficulty"] = e.card.difficulty.map { .double($0) } ?? .null
            o.put("due", e.card.due)
            o["last_review"] = e.card.lastReview.map { .int($0) } ?? .null
            o.put("reps", e.reps); o.put("lapses", e.lapses)
            arr.append(.object(o))
        }
        var days: [DJValue] = []
        for (d, v) in daily.sorted(by: { $0.key < $1.key }) {
            days.append(.object(DJObject([("day", .int(d)), ("introduced", .int(Int64(v.0))), ("reviewed", .int(Int64(v.1)))])))
        }
        let root = DJObject([("v", .int(2)), ("cards", .array(arr)), ("daily", .array(days))])
        if (try? DataFiles.atomicWrite(file, Data(DJWriter.write(root).utf8))) != nil { loadedStamp = stamp() }
    }

    private func locked<T>(_ f: () -> T) -> T { lock.lock(); defer { lock.unlock() }; return f() }

    static func legacyRowToCard(_ o: DJObject) -> (String, Int64, FsrsCard)? {
        let w = o.optString("w")
        if DataChars.trim(w).isEmpty { return nil }
        return (w, o.optLong("t"), Fsrs.migrateLeitner(o.optInt("b", 1), dueAt: o.optLong("d", 0)))
    }

    private func migrateLegacy() {
        guard let raw = prefs.optionalString(Wordbook.legacyKey), let arr = try? DJParser.array(raw) else { return }
        var any = false
        for v in arr {
            guard let o = v.objectValue, let (w, added, card) = Wordbook.legacyRowToCard(o), cards[w] == nil else { continue }
            cards[w] = Entry(word: w, addedAt: added, card: card)
            any = true
        }
        if any { persist() }
    }

    public func takeRecoveryNotice() -> Bool {
        locked { ensureLoaded() }
        return DataStoreRecovery.take(name: Wordbook.storeName, prefs: prefs)
    }

    // MARK: reads

    /// Widget read of the deck: `[{w, t, lang}]`.
    public func rows() -> [DJValue] {
        locked {
            ensureLoaded()
            return cards.values.sorted { $0.word < $1.word }.map {
                .object(DJObject([("w", .string($0.word)), ("t", .int($0.addedAt)), ("lang", .string($0.lang))]))
            }
        }
    }
    public func loadEntries() -> [Entry] {
        locked { ensureLoaded(); return cards.values.sorted { $0.addedAt != $1.addedAt ? $0.addedAt > $1.addedAt : $0.word < $1.word } }
    }
    public var size: Int { locked { ensureLoaded(); return cards.count } }
    public var learnedCount: Int { locked { ensureLoaded(); return cards.values.filter { ($0.card.stability ?? 0) >= 21 }.count } }
    public func find(_ word: String) -> Entry? { locked { ensureLoaded(); return cards[word] } }
    public static func intervalDays(_ box: Int) -> Int { boxDays[min(max(box, 1), boxCount) - 1] }

    // MARK: writes

    public func recordLookup(_ word: String, lang: String = MultiLangDict.english) {
        if DataChars.trim(word).isEmpty { return }
        let now = clock()
        locked {
            ensureLoaded()
            if var e = cards[word] {
                e.addedAt = now; e.lang = lang; cards[word] = e
            } else {
                cards[word] = Entry(word: word, addedAt: now, card: FsrsCard(due: now), lang: lang)
                prune()
            }
            persist()
        }
    }

    public func removeWord(_ word: String) { locked { ensureLoaded(); if cards.removeValue(forKey: word) != nil { persist() } } }
    public func clear() { locked { ensureLoaded(); cards = [:]; daily = [:]; persist() } }

    private func prune() {
        if cards.count <= capacityLimit { return }
        let excess = cards.count - capacityLimit
        let victims = cards.values.filter { $0.card.lastReview == nil }
            .sorted { $0.addedAt != $1.addedAt ? $0.addedAt < $1.addedAt : $0.word < $1.word }.prefix(excess)
        for v in victims { cards.removeValue(forKey: v.word) }
    }

    public func dueEntries(now: Int64? = nil) -> [Entry] {
        let t = now ?? clock()
        let (newLeft, reviewLeft) = remainingToday(now: t)
        return locked {
            ensureLoaded()
            let reviews = reviewLeft <= 0 ? [] : Array(cards.values.filter { $0.card.due <= t && $0.card.lastReview != nil }
                .sorted { $0.card.due != $1.card.due ? $0.card.due < $1.card.due : $0.word < $1.word }.prefix(reviewLeft))
            let fresh = newLeft <= 0 ? [] : Array(cards.values.filter { $0.card.due <= t && $0.card.lastReview == nil }
                .sorted { $0.addedAt != $1.addedAt ? $0.addedAt > $1.addedAt : $0.word < $1.word }.prefix(newLeft))
            return reviews + fresh
        }
    }

    public func dueCount(now: Int64? = nil) -> Int {
        let t = now ?? clock()
        let (newLeft, reviewLeft) = remainingToday(now: t)
        return locked {
            ensureLoaded()
            let due = cards.values.filter { $0.card.due <= t }
            let reviews = reviewLeft <= 0 ? 0 : min(due.filter { $0.card.lastReview != nil }.count, reviewLeft)
            let fresh = newLeft <= 0 ? 0 : min(due.filter { $0.card.lastReview == nil }.count, newLeft)
            return reviews + fresh
        }
    }

    public func nextDue(now: Int64? = nil) -> Entry? { dueEntries(now: now).first }

    public func dueIgnoringLimits(now: Int64? = nil) -> Int {
        let t = now ?? clock()
        return locked { ensureLoaded(); return cards.values.filter { $0.card.due <= t }.count }
    }

    @discardableResult
    public func grade(_ word: String, _ rating: Grade, now: Int64? = nil) -> FsrsCard? {
        let t = now ?? clock()
        return locked {
            ensureLoaded()
            guard var e = cards[word] else { return nil }
            let next = scheduler.review(e.card, rating, t)
            let lapsed = rating == .again && e.card.state == .review
            let wasNew = e.isNew
            e.card = next
            e.reps += 1
            if lapsed { e.lapses += 1 }
            cards[word] = e
            let day = localDay(t)
            let cur = daily[day] ?? (0, 0)
            daily[day] = (cur.0 + (wasNew ? 1 : 0), cur.1 + 1)
            daily = daily.filter { $0.key >= day - 7 }
            persist()
            return next
        }
    }

    public func projections(_ word: String, now: Int64? = nil) -> [Grade: Int64] {
        guard let card = find(word)?.card else { return [:] }
        return projectionsFor(card, now: now)
    }
    public func projectionsFor(_ card: FsrsCard, now: Int64? = nil) -> [Grade: Int64] {
        let t = now ?? clock()
        var out: [Grade: Int64] = [:]
        for g in Grade.allCases { out[g] = scheduler.projectedIntervalMs(card, g, t) }
        return out
    }
    public func markResult(_ word: String, correct: Bool) { grade(word, correct ? .good : .again) }

    private func localDay(_ now: Int64) -> Int64 {
        let off = Int64(zone().secondsFromGMT(for: Date(timeIntervalSince1970: Double(now) / 1000))) * 1000
        return DataClock.floorDiv(now + off, Fsrs.dayMs)
    }

    private func limitPref(_ key: String, _ def: Int) -> Int {
        let v = prefs.optionalString(key).flatMap { Int(DataChars.trim($0)) } ?? def
        return max(v, 0)
    }
    public var newLimit: Int { limitPref(Wordbook.keyNewLimit, Wordbook.defaultNewLimit) }
    public var reviewLimit: Int { limitPref(Wordbook.keyReviewLimit, Wordbook.defaultReviewLimit) }

    /// (new cards left, reviews left) today; 0 limit means unlimited.
    public func remainingToday(now: Int64? = nil) -> (Int, Int) {
        let nl = newLimit, rl = reviewLimit
        let (introduced, reviewed) = doneToday(now: now)
        return (nl <= 0 ? Int.max : max(nl - introduced, 0), rl <= 0 ? Int.max : max(rl - reviewed, 0))
    }
    public func doneToday(now: Int64? = nil) -> (Int, Int) {
        let t = now ?? clock()
        return locked { ensureLoaded(); return daily[localDay(t)] ?? (0, 0) }
    }

    public static func formatInterval(_ ms: Int64) -> String {
        let mins = Double(ms) / 60_000.0
        let days = Double(ms) / Double(Fsrs.dayMs)
        func jround(_ d: Double) -> Int64 { Int64((d + 0.5).rounded(.down)) }
        if ms < 60_000 { return "<1m" }
        if mins < 60 { return "\(jround(mins))m" }
        if days < 1 { return "\(jround(mins / 60))h" }
        if days < 30 { return "\(jround(days))d" }
        if days < 365 { return String(format: "%.1fmo", days / 30.4375) }
        return String(format: "%.1fy", days / 365.25)
    }
}

/// Deterministic daily word from the 5,000–40,000 frequency band of `dict_full_en.txt`,
/// seeded with the epoch day through `java.util.Random` so both platforms pick the same word.
/// Kotlin source: WordOfDay.kt.
public enum WordOfDay {
    private static let bandStart = 5_000
    private static let bandEnd = 40_000
    nonisolated(unsafe) private static var cache: [String: [String]] = [:]
    private static let lock = NSLock()

    private static func words(_ r: Resources) -> [String] {
        lock.lock(); defer { lock.unlock() }
        if let c = cache[r.baseURL.path] { return c }
        let list = (r.text("dict_full_en.txt") ?? "").split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        cache[r.baseURL.path] = list
        return list
    }

    /// `epochDay` is days since 1970-01-01 of the local date (Android `LocalDate.toEpochDay()`).
    public static func pick(epochDay: Int64, resources: Resources = .shared) -> DefineEntry? {
        let all = words(resources)
        if all.isEmpty { return nil }
        let band = Array(all[min(bandStart, all.count)..<min(bandEnd, all.count)])
        if band.isEmpty { return nil }
        var rnd = DataJavaRandom(seed: epochDay)
        let start = rnd.nextInt(band.count)
        let dict = Dict.shared(resources)
        for i in 0..<band.count {
            let w = band[(start + i) % band.count]
            if w.count < 4 || !w.unicodeScalars.allSatisfy({ ("a"..."z").contains($0) }) { continue }
            if let e = dict.lookup(w), !e.senses.isEmpty { return e }
        }
        return nil
    }

    public static func pick(date: Date = Date(), zone: TimeZone = .current, resources: Resources = .shared) -> DefineEntry? {
        let ms = Int64(date.timeIntervalSince1970 * 1000)
        let off = Int64(zone.secondsFromGMT(for: date)) * 1000
        return pick(epochDay: DataClock.floorDiv(ms + off, Fsrs.dayMs), resources: resources)
    }
}
