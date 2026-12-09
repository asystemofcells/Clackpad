import Foundation

/// The counter keys (`k`) and sub-key conventions of the analytics store. Kotlin source: AnalyticsStore.kt (`AnalyticsKeys`).
public enum AnalyticsKeys {
    public static let WORDS = "wn"
    public static let TYPED_CHARS = "tc"
    public static let ACTIVE_MS = "tms"
    public static let BEST_BURST = "tbest"
    public static let KEYS = "keys"
    public static let BACKSPACES = "bs"
    public static let SUGG_TAPS = "sg"
    public static let SUGG_SAVED = "sgs"
    public static let LANG = "lang"
    public static let APP_SESSIONS = "ap.s"
    public static let APP_WORDS = "ap.w"
    public static let SESSIONS = "sess"
    public static let FIX_AUTO_N = "mx.an"
    public static let FIX_REV_N = "mx.rn"
    public static let LOOKUP_KIND = "lk.k"
    public static let EMOJI_N = "emo.n"
    public static let GIF_N = "gif.n"
    public static let STICKER_N = "stk.n"
    public static let SNIPPET_N = "snp.n"
    public static let MACRO_N = "mac.n"
    // word-level
    public static let WORD = "w"
    public static let FIX_AUTO = "mx.a"
    public static let FIX_REV = "mx.r"
    public static let LOOKUP = "lk"
    public static let EMOJI = "emo"
    public static let SNIPPET = "snp"
    public static let PAIR_SEP: Character = "\u{1F}"
    public static let WORD_LEVEL: Set<String> = [WORD, FIX_AUTO, FIX_REV, LOOKUP, EMOJI, SNIPPET]
    public static let MAX_KEYS: Set<String> = [BEST_BURST]

    public static func pair(_ typo: String, _ fix: String) -> String { typo + String(PAIR_SEP) + fix }
    public static func splitPair(_ sub: String) -> (String, String)? {
        let u = Array(sub.utf16)
        guard let i = u.firstIndex(of: 0x1F), i > 0, i != u.count - 1 else { return nil }
        return (String(decoding: u[0..<i], as: UTF16.self), String(decoding: u[(i + 1)...], as: UTF16.self))
    }
}

/// One counter row. Kotlin source: AnalyticsStore.kt (`AnalyticsRow`).
public struct AnalyticsRow: Equatable {
    public let day: Int, key: String, sub: String, n: Int64
    public init(day: Int, key: String, sub: String, n: Int64) { self.day = day; self.key = key; self.sub = sub; self.n = n }
}

/// One speed-test / game result. Kotlin source: AnalyticsStore.kt (`AnalyticsTestRow`).
public struct AnalyticsTestRow: Equatable {
    public let ts: Int64, kind: String, wpm: Double, gross: Double, accuracy: Double, seconds: Double, extra: Int64
    public init(ts: Int64, kind: String, wpm: Double, gross: Double, accuracy: Double, seconds: Double, extra: Int64 = 0) {
        self.ts = ts; self.kind = kind; self.wpm = wpm; self.gross = gross; self.accuracy = accuracy; self.seconds = seconds; self.extra = extra
    }
}

struct AnalyticsCell: Hashable { let day: Int; let key: String; let sub: String }

/// Counter updates written in one go. Kotlin source: AnalyticsStore.kt (`AnalyticsBatch`).
public final class AnalyticsBatch {
    var adds: [AnalyticsCell: Int64] = [:]
    var addOrder: [AnalyticsCell] = []
    var maxes: [AnalyticsCell: Int64] = [:]
    var tests: [AnalyticsTestRow] = []
    public init() {}
    public var isEmpty: Bool { adds.isEmpty && maxes.isEmpty && tests.isEmpty }
    public func add(_ day: Int, _ key: String, _ sub: String, _ n: Int64) {
        if n == 0 { return }
        let k = AnalyticsCell(day: day, key: key, sub: sub)
        if adds[k] == nil { addOrder.append(k) }
        adds[k, default: 0] += n
    }
    public func max(_ day: Int, _ key: String, _ sub: String, _ n: Int64) {
        let k = AnalyticsCell(day: day, key: key, sub: sub)
        maxes[k] = Swift.max(maxes[k] ?? 0, n)
    }
    public func test(_ t: AnalyticsTestRow) { tests.append(t) }
}

/// Byte-wise (SQLite BINARY collation) string order.
func dataBinaryLess(_ a: String, _ b: String) -> Bool { a.utf8.lexicographicallyPrecedes(b.utf8) }

/// The on-device analytics counters: `(day, key, sub) -> n` plus the last 500 speed-test rows, with the
/// 90-day roll-up, per-key caps and the 4 MB size limit of the Android store.
///
/// Android keeps this in SQLite (`analytics.db`, tables `c`, `t`, `meta`); iOS keeps the same rows in
/// `AppGroup.directory(.analytics)/analytics.json` (`{"v":1,"c":[[day,k,s,n]...],"t":[[id,ts,kind,wpm,gross,acc,secs,extra]...],
/// "next":id,"meta":{...}}`), written atomically after each batch and re-read when the other process (keyboard
/// extension vs app) changed the file. A file that cannot be parsed is parked as `.bad`, the store starts empty and
/// `db_recovered_analytics.db` is set (DbRecovery semantics). Kotlin source: AnalyticsStore.kt.
public final class AnalyticsStore {
    public static let DB_NAME = "analytics.db"
    public static let ROLLUP_AFTER_DAYS = 90
    public static let ROLLED_DAY = 0
    public static let MAX_TESTS = 500
    public static let MAX_BYTES: Int64 = 4 * 1024 * 1024
    public static let SCHEMA_VERSION = 1
    public static let CAPS: [(String, Int, Int)] = [
        (AnalyticsKeys.WORD, 500, 4000),
        (AnalyticsKeys.FIX_AUTO, 150, 1000),
        (AnalyticsKeys.FIX_REV, 150, 1000),
        (AnalyticsKeys.LOOKUP, 150, 1000),
        (AnalyticsKeys.EMOJI, 60, 300),
        (AnalyticsKeys.SNIPPET, 60, 300),
        (AnalyticsKeys.APP_SESSIONS, 80, 300),
        (AnalyticsKeys.APP_WORDS, 80, 300),
        (AnalyticsKeys.LANG, 40, 100),
    ]

    /// Local epoch day of [ms] in [tz] (Android `dayOf`).
    public static func dayOf(_ ms: Int64, tz: TimeZone = .current) -> Int {
        let off = Int64(tz.secondsFromGMT(for: Date(timeIntervalSince1970: Double(ms) / 1000))) * 1000
        return Int(DataClock.floorDiv(ms + off, 86_400_000))
    }

    nonisolated(unsafe) private static var _shared: AnalyticsStore?
    public static var shared: AnalyticsStore {
        get {
            let d = AppGroup.directory(.analytics)
            if let s = _shared, s.dir == d { return s }
            let s = AnalyticsStore(dir: d, prefs: Prefs.shared)
            _shared = s
            return s
        }
        set { _shared = newValue }
    }

    public let dir: URL
    public let file: URL
    private let prefs: Prefs
    private let clock: () -> Int64
    private let zone: () -> TimeZone
    private let lock = NSRecursiveLock()
    private var cells: [AnalyticsCell: Int64] = [:]
    private var testRows: [(Int64, AnalyticsTestRow)] = []
    private var nextId: Int64 = 1
    private var meta: [String: String] = [:]
    private var loadedStamp: (Int64, Int64)?
    /// Size of the last persisted file (the store's `MAX_BYTES` check reads the serialized size).
    private var lastBytes: Int64 = 0
    /// Overridable for tests (Android `MAX_BYTES`).
    var maxBytes: Int64 = AnalyticsStore.MAX_BYTES

    public init(dir: URL, prefs: Prefs, clock: @escaping () -> Int64 = DataClock.nowMs, zone: @escaping () -> TimeZone = { .current }) {
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        self.dir = dir
        self.file = dir.appendingPathComponent("analytics.json")
        self.prefs = prefs
        self.clock = clock
        self.zone = zone
    }

    private func locked<T>(_ f: () -> T) -> T { lock.lock(); defer { lock.unlock() }; return f() }

    // MARK: storage

    private func stamp() -> (Int64, Int64)? { DataFiles.exists(file) ? (DataFiles.mtime(file), DataFiles.size(file)) : nil }

    private func ensureLoaded() {
        let s = stamp()
        if let l = loadedStamp, let s, l == s { return }
        cells = [:]; testRows = []; nextId = 1; meta = [:]
        guard let s else { loadedStamp = (0, 0); return }
        guard let data = try? Data(contentsOf: file), let root = try? DJParser.object(data), let c = root.optArray("c") else {
            DataStoreRecovery.park(file, name: AnalyticsStore.DB_NAME, prefs: prefs)
            loadedStamp = (0, 0)
            return
        }
        for v in c {
            guard let a = v.arrayValue, a.count == 4, let day = a[0].int64Value, let k = a[1].stringValue,
                  let sub = a[2].stringValue, let n = a[3].int64Value else { continue }
            cells[AnalyticsCell(day: Int(day), key: k, sub: sub)] = n
        }
        for v in root.optArray("t") ?? [] {
            guard let a = v.arrayValue, a.count == 8, let id = a[0].int64Value else { continue }
            testRows.append((id, AnalyticsTestRow(ts: a[1].int64Value ?? 0, kind: a[2].stringValue ?? "", wpm: a[3].doubleValue ?? 0,
                                                  gross: a[4].doubleValue ?? 0, accuracy: a[5].doubleValue ?? 0,
                                                  seconds: a[6].doubleValue ?? 0, extra: a[7].int64Value ?? 0)))
        }
        testRows.sort { $0.0 < $1.0 }
        nextId = Swift.max(root.optLong("next", 1), (testRows.last?.0 ?? 0) + 1)
        if let m = root.optObject("meta") { for (k, v) in m.entries { if let sv = v.stringValue { meta[k] = sv } } }
        lastBytes = s.1
        loadedStamp = s
    }

    private func serialize() -> Data {
        var c: [DJValue] = []
        c.reserveCapacity(cells.count)
        for r in sortedRows() { c.append(.array([.int(Int64(r.day)), .string(r.key), .string(r.sub), .int(r.n)])) }
        let t: [DJValue] = testRows.map { id, r in
            .array([.int(id), .int(r.ts), .string(r.kind), .double(r.wpm), .double(r.gross), .double(r.accuracy), .double(r.seconds), .int(r.extra)])
        }
        var m = DJObject()
        for k in meta.keys.sorted() { m.put(k, meta[k]!) }
        let root = DJObject([("v", .int(Int64(AnalyticsStore.SCHEMA_VERSION))), ("c", .array(c)), ("t", .array(t)),
                             ("next", .int(nextId)), ("meta", .object(m))])
        return Data(DJWriter.write(root).utf8)
    }

    @discardableResult
    private func persist() -> Bool {
        var data = serialize()
        if Int64(data.count) > maxBytes {
            shrink()
            data = serialize()
        }
        guard (try? DataFiles.atomicWrite(file, data)) != nil else { return false }
        lastBytes = Int64(data.count)
        loadedStamp = stamp()
        return true
    }

    private func sortedRows() -> [AnalyticsRow] {
        cells.map { AnalyticsRow(day: $0.key.day, key: $0.key.key, sub: $0.key.sub, n: $0.value) }.sorted {
            if $0.day != $1.day { return $0.day < $1.day }
            if $0.key != $1.key { return dataBinaryLess($0.key, $1.key) }
            return dataBinaryLess($0.sub, $1.sub)
        }
    }

    /// The one-shot "your analytics data was damaged and has been reset" notice.
    public func takeRecoveryNotice() -> Bool {
        locked { ensureLoaded() }
        return DataStoreRecovery.take(name: AnalyticsStore.DB_NAME, prefs: prefs)
    }

    // MARK: write

    /// Applies a batch: adds (never below zero), maxes, test rows (newest 500 kept), the daily roll-up and the caps.
    @discardableResult
    public func write(_ batch: AnalyticsBatch) -> Bool {
        if batch.isEmpty { return true }
        return locked {
            ensureLoaded()
            var touched = Set<String>()
            for k in batch.addOrder {
                let n = batch.adds[k] ?? 0
                cells[k] = Swift.max(0, (cells[k] ?? 0) + n)
                touched.insert(k.key)
            }
            for (k, n) in batch.maxes { cells[k] = Swift.max(cells[k] ?? 0, n) }
            if batch.adds.values.contains(where: { $0 < 0 }) { cells = cells.filter { $0.value > 0 } }
            for t in batch.tests { testRows.append((nextId, t)); nextId += 1 }
            if !batch.tests.isEmpty && testRows.count > AnalyticsStore.MAX_TESTS {
                testRows.removeFirst(testRows.count - AnalyticsStore.MAX_TESTS)
            }
            maintain(touched)
            return persist()
        }
    }

    private func maintain(_ touched: Set<String>) {
        let today = AnalyticsStore.dayOf(clock(), tz: zone())
        let last = meta["rollup_day"].flatMap { Int($0) } ?? Int.min
        if last != today { rollUp(today); meta["rollup_day"] = String(today) }
        for (key, perDay, rolled) in AnalyticsStore.CAPS where touched.contains(key) { capKey(key, perDay, rolled) }
    }

    private func rollUp(_ today: Int) {
        let cutoff = today - AnalyticsStore.ROLLUP_AFTER_DAYS
        struct Agg { var sum: Int64 = 0; var max: Int64 = Int64.min }
        var old: [String: [String: Agg]] = [:]
        var doomed: [AnalyticsCell] = []
        for (c, n) in cells where c.day > AnalyticsStore.ROLLED_DAY && c.day < cutoff {
            var a = old[c.key, default: [:]][c.sub, default: Agg()]
            a.sum += n; a.max = Swift.max(a.max, n)
            old[c.key, default: [:]][c.sub] = a
            doomed.append(c)
        }
        if doomed.isEmpty { return }
        for (key, subs) in old {
            for (sub, a) in subs {
                let k = AnalyticsCell(day: AnalyticsStore.ROLLED_DAY, key: key, sub: sub)
                let cur = cells[k] ?? 0
                cells[k] = AnalyticsKeys.MAX_KEYS.contains(key) ? Swift.max(cur, a.max) : cur + a.sum
            }
        }
        for c in doomed { cells[c] = nil }
        for (key, perDay, rolled) in AnalyticsStore.CAPS { capKey(key, perDay, rolled) }
    }

    /// Keeps the top [rolled] subs of the rolled bucket and the top [perDay] of each ordinary day (by n desc, then sub).
    private func capKey(_ key: String, _ perDay: Int, _ rolled: Int) {
        var byDay: [Int: [(String, Int64)]] = [:]
        for (c, n) in cells where c.key == key { byDay[c.day, default: []].append((c.sub, n)) }
        for (day, rows) in byDay {
            let limit = day == AnalyticsStore.ROLLED_DAY ? rolled : perDay
            if rows.count <= limit { continue }
            let sorted = rows.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : dataBinaryLess($0.0, $1.0) }
            for (sub, _) in sorted.dropFirst(Swift.max(0, limit)) { cells[AnalyticsCell(day: day, key: key, sub: sub)] = nil }
        }
    }

    /// The file passed MAX_BYTES despite the caps: halve every cap, four rounds.
    private func shrink() {
        var f = 2
        for _ in 0..<4 {
            for (key, perDay, rolled) in AnalyticsStore.CAPS { capKey(key, Swift.max(10, perDay / f), Swift.max(20, rolled / f)) }
            f *= 2
        }
    }

    /// Deletes everything, file included.
    public func deleteAll() {
        locked {
            cells = [:]; testRows = []; nextId = 1; meta = [:]
            for suffix in ["", ".tmp", ".bad"] { try? FileManager.default.removeItem(at: URL(fileURLWithPath: file.path + suffix)) }
            loadedStamp = nil
            lastBytes = 0
        }
    }

    /// Deletes the word-level rows (the words, typo pairs, lookup terms, emoji and shortcuts) and keeps the counts.
    public func deleteWordLevel() {
        locked {
            ensureLoaded()
            cells = cells.filter { !AnalyticsKeys.WORD_LEVEL.contains($0.key.key) }
            persist()
        }
    }

    // MARK: reads

    private func read<T>(_ f: () -> T) -> T { locked { ensureLoaded(); return f() } }

    public func sum(_ key: String, from: Int = AnalyticsStore.ROLLED_DAY, to: Int = Int.max, sub: String? = nil) -> Int64 {
        read {
            let isMax = AnalyticsKeys.MAX_KEYS.contains(key)
            var acc: Int64 = 0
            for (c, n) in cells where c.key == key && c.day >= from && c.day <= to && (sub == nil || c.sub == sub!) {
                acc = isMax ? Swift.max(acc, n) : acc + n
            }
            return acc
        }
    }

    /// Per-day totals (the rolled bucket excluded).
    public func daily(_ key: String, from: Int, to: Int) -> [Int: Int64] {
        read {
            let isMax = AnalyticsKeys.MAX_KEYS.contains(key)
            var out: [Int: Int64] = [:]
            for (c, n) in cells where c.key == key && c.day >= from && c.day <= to && c.day > AnalyticsStore.ROLLED_DAY {
                if let cur = out[c.day] { out[c.day] = isMax ? Swift.max(cur, n) : cur + n } else { out[c.day] = n }
            }
            return out
        }
    }

    /// Subs by total in the range, highest first (ties by sub), at most [limit].
    public func top(_ key: String, limit: Int, from: Int = AnalyticsStore.ROLLED_DAY, to: Int = Int.max) -> [(String, Int64)] {
        read {
            var acc: [String: Int64] = [:]
            for (c, n) in cells where c.key == key && c.day >= from && c.day <= to { acc[c.sub, default: 0] += n }
            let sorted = acc.sorted { $0.value != $1.value ? $0.value > $1.value : dataBinaryLess($0.key, $1.key) }
            return sorted.prefix(Swift.max(0, limit)).map { ($0.key, $0.value) }
        }
    }

    public func topWords(_ n: Int, from: Int = AnalyticsStore.ROLLED_DAY) -> [(String, Int64)] { top(AnalyticsKeys.WORD, limit: n, from: from) }

    /// Every sub's total (map form of [top]).
    public func bySub(_ key: String, from: Int = AnalyticsStore.ROLLED_DAY, to: Int = Int.max) -> [String: Int64] {
        Dictionary(top(key, limit: Int.max, from: from, to: to), uniquingKeysWith: { a, _ in a })
    }

    public func dailyForSubs(_ key: String, from: Int, to: Int) -> [String: [Int: Int64]] {
        read {
            var out: [String: [Int: Int64]] = [:]
            for (c, n) in cells where c.key == key && c.day >= from && c.day <= to && c.day > AnalyticsStore.ROLLED_DAY {
                out[c.sub, default: [:]][c.day] = n
            }
            return out
        }
    }

    /// Test rows, newest first.
    public func tests(limit: Int = AnalyticsStore.MAX_TESTS, kind: String? = nil) -> [AnalyticsTestRow] {
        read {
            var out: [AnalyticsTestRow] = []
            for (_, r) in testRows.reversed() where kind == nil || r.kind == kind! {
                if out.count >= limit { break }
                out.append(r)
            }
            return out
        }
    }

    /// Every counter row, by day, key, sub.
    public func rows() -> [AnalyticsRow] { read { sortedRows() } }
    public func rowCount() -> Int { read { cells.count } }
    public func dayRange() -> (Int, Int)? {
        read {
            let days = cells.keys.map(\.day).filter { $0 > AnalyticsStore.ROLLED_DAY }
            guard let lo = days.min(), let hi = days.max() else { return nil }
            return (lo, hi)
        }
    }
    public func isEmpty() -> Bool { rowCount() == 0 && tests(limit: 1).isEmpty }
    public func sizeBytes() -> Int64 { DataFiles.exists(file) ? DataFiles.size(file) : 0 }
}
