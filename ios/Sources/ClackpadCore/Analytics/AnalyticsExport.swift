import Foundation

/// Header facts of an export. Kotlin source: AnalyticsExport.kt (`ExportMeta`).
public struct ExportMeta {
    public let appVersion: String, generatedAtMs: Int64, wordLevel: Bool, containsWords: Bool
    public init(appVersion: String, generatedAtMs: Int64, wordLevel: Bool, containsWords: Bool) {
        self.appVersion = appVersion; self.generatedAtMs = generatedAtMs; self.wordLevel = wordLevel; self.containsWords = containsWords
    }
}

/// The user's own export of their analytics: JSON (summary + raw rows) and CSV (one section per card, RFC 4180,
/// formula-injection guarded, UTF-8 BOM). Kotlin source: AnalyticsExport.kt.
public enum AnalyticsExport {
    public static let README = "Clackpad Analytics & Trends export. Everything here was counted on this device and exported by you; " +
        "nothing was uploaded. The data is aggregated counts per day (word -> how many times that day), not a log of what " +
        "was typed: there is no keystroke history, no message text, and nothing at all from password, incognito, " +
        "no-suggestions or never-learn fields. 'level' says whether the actual words were collected (word-level) or only " +
        "numbers (counts-only). raw.rows are [day, key, sub, count]; day 'older' is everything rolled up after 90 days."

    /// ISO date of an epoch day (`LocalDate.ofEpochDay(day).toString()`).
    public static func dateOf(_ day: Int) -> String {
        let (y, m, d) = civil(Int64(day))
        return String(format: "%04d-%02d-%02d", y, m, d)
    }

    static func civil(_ z0: Int64) -> (Int64, Int64, Int64) {
        let z = z0 + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let doe = z - era * 146_097
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365
        let y = yoe + era * 400
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let d = doy - (153 * mp + 2) / 5 + 1
        let m = mp < 10 ? mp + 3 : mp - 9
        return (m <= 2 ? y + 1 : y, m, d)
    }

    /// `Instant.ofEpochMilli(ms).toString()` (fraction only when non-zero).
    public static func instant(_ ms: Int64) -> String {
        let day = DataClock.floorDiv(ms, 86_400_000)
        let rem = ms - day * 86_400_000
        let s = rem / 1000, frac = rem % 1000
        let base = dateOf(Int(day)) + String(format: "T%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        return base + (frac == 0 ? "" : String(format: ".%03d", frac)) + "Z"
    }

    static func round(_ v: Double, _ places: Int) -> Double {
        let m = pow(10.0, Double(places))
        return Double(WpmMath.jround(v * m)) / m
    }
    private static func num(_ v: Double?) -> DJValue { v.map { .double(round($0, 1)) } ?? .null }

    /// Snapshot + every raw row + every test row, as `toString(2)`.
    public static func toJson(_ s: AnalyticsSnapshot, rows: [AnalyticsRow], tests: [AnalyticsTestRow], meta: ExportMeta) -> String {
        func obj(_ pairs: [(String, DJValue)]) -> DJValue { .object(DJObject(pairs)) }
        func i(_ v: Int64) -> DJValue { .int(v) }
        func i(_ v: Int) -> DJValue { .int(Int64(v)) }
        let w = s.wpm
        let metaO = obj([
            ("readme", .string(README)), ("schemaVersion", i(AnalyticsStore.SCHEMA_VERSION)), ("app", .string("Clackpad")),
            ("appVersion", .string(meta.appVersion)), ("generatedAt", .string(instant(meta.generatedAtMs))),
            ("level", .string(meta.wordLevel ? "word-level" : "counts-only")), ("containsWords", .bool(meta.containsWords)),
            ("summaryRangeDays", i(s.rangeDays)), ("summaryFrom", .string(dateOf(s.fromDay))), ("summaryTo", .string(dateOf(s.today))),
            ("dataFirstDay", s.dataFirstDay.map { .string(dateOf($0)) } ?? .null),
            ("dataLastDay", s.dataLastDay.map { .string(dateOf($0)) } ?? .null),
            ("counts", obj([("rows", i(rows.count)), ("tests", i(tests.count)), ("topWords", i(s.topWords.count)),
                            ("mistakes", i(s.mistakes.count)), ("apps", i(s.apps.count))])),
        ])
        let t = s.totals
        let summary = obj([
            ("typingSpeed", obj([
                ("averageWpm", num(w.average)), ("latestWpm", num(w.latest)), ("bestBurstWpm", num(w.bestBurst)),
                ("trend", .string(w.trend.rawValue.lowercased())), ("lastWeekWpm", num(w.lastWeek)), ("previousWeekWpm", num(w.prevWeek)),
                ("activeMinutes", i(w.activeMinutes)),
                ("daily", .array(w.series.map { obj([("date", .string(dateOf($0.day))), ("wpm", num($0.value))]) })),
            ])),
            ("speedTests", testsJson(s.speedTests)),
            ("gameRuns", testsJson(s.gameRuns)),
            ("topWords", .array(s.topWords.map { obj([("word", .string($0.word)), ("count", i($0.count)), ("personal", .bool($0.personal))]) })),
            ("mistakes", .array(s.mistakes.map {
                obj([("typo", .string($0.typo)), ("fix", .string($0.fix)), ("autocorrected", i($0.applied)), ("reverted", i($0.reverted)),
                     ("fixKeptPercent", $0.keptPercent.map { i($0) } ?? .null)])
            })),
            ("lookups", obj([
                ("terms", .array(s.lookups.map { obj([("term", .string($0.term)), ("count", i($0.count))]) })),
                ("byKind", .array(s.lookupKinds.map { obj([("kind", .string($0.term)), ("count", i($0.count))]) })),
            ])),
            ("apps", .array(s.apps.map { obj([("package", .string($0.pkg)), ("sessions", i($0.sessions)), ("words", i($0.words))]) })),
            ("languages", .array(s.languages.map {
                obj([("code", .string($0.code)), ("label", .string($0.label)), ("words", i($0.words)), ("share", .double(round($0.share, 4)))])
            })),
            ("vernacular", obj([
                ("personalWords", .array(s.vernacular.personalWords.map { obj([("word", .string($0.word)), ("count", i($0.count))]) })),
                ("personalWordCount", i(s.vernacular.personalCount)),
                ("slang", .array(s.vernacular.slang.map { .string($0) })), ("loanWords", .array(s.vernacular.loanWords.map { .string($0) })),
                ("shortcuts", .array(s.vernacular.shortcuts.map { obj([("shortcut", .string($0.term)), ("count", i($0.count))]) })),
                ("emoji", .array(s.vernacular.emoji.map { obj([("emoji", .string($0.term)), ("count", i($0.count))]) })),
            ])),
            ("totals", obj([
                ("words", i(t.words)), ("keys", i(t.keys)), ("backspaces", i(t.backspaces)), ("suggestionTaps", i(t.suggestionTaps)),
                ("keystrokesSaved", i(t.keystrokesSaved)), ("sessions", i(t.sessions)), ("emoji", i(t.emoji)), ("gifs", i(t.gifs)),
                ("stickers", i(t.stickers)), ("shortcuts", i(t.shortcuts)), ("macros", i(t.macros)), ("fixesApplied", i(t.fixesApplied)),
                ("fixesReverted", i(t.fixesReverted)), ("streakDays", i(t.streakDays)), ("activeDays", i(t.activeDays)),
            ])),
        ])
        let raw = obj([
            ("rows", .array(rows.map {
                .array([.string($0.day == AnalyticsStore.ROLLED_DAY ? "older" : dateOf($0.day)), .string($0.key), .string($0.sub), .int($0.n)])
            })),
            ("tests", testsJson(tests)),
        ])
        return DJWriter.write(DJObject([("meta", metaO), ("summary", summary), ("raw", raw)]), indent: 2)
    }

    private static func testsJson(_ tests: [AnalyticsTestRow]) -> DJValue {
        .array(tests.map {
            .object(DJObject([("at", .string(instant($0.ts))), ("kind", .string($0.kind)), ("wpm", .double(round($0.wpm, 1))),
                              ("grossWpm", .double(round($0.gross, 1))), ("accuracyPercent", .double(round($0.accuracy, 1))),
                              ("seconds", .double(round($0.seconds, 1))), ("extra", .int($0.extra))]))
        })
    }

    // MARK: CSV

    /// One CSV cell: formula characters neutralised with a leading `'`, quoted when needed.
    public static func csvText(_ v: String) -> String {
        var s = v
        if let f = s.unicodeScalars.first, "=+-@\t\r".unicodeScalars.contains(f) { s = "'" + s }
        if s.unicodeScalars.contains(where: { $0 == "," || $0 == "\"" || $0 == "\n" || $0 == "\r" }) {
            return "\"" + s.replacingOccurrences(of: "\"", with: "\"\"") + "\""
        }
        return s
    }
    /// Java `Double.toString` of a value rounded to one decimal.
    static func javaDouble(_ v: Double) -> String {
        if v == v.rounded() && abs(v) < 1e7 { return String(format: "%.1f", v) }
        return DJWriter.number(v)
    }
    private static func num(_ v: Double?) -> String { v.map { javaDouble(Double(WpmMath.jround($0 * 10.0)) / 10.0) } ?? "" }
    private static func row(_ cells: String...) -> String { cells.joined(separator: ",") + "\r\n" }

    public static func dailyWpmCsv(_ s: AnalyticsSnapshot) -> String {
        row("date", "wpm") + s.wpm.series.map { row(dateOf($0.day), num($0.value)) }.joined()
    }
    public static func topWordsCsv(_ s: AnalyticsSnapshot) -> String {
        row("rank", "word", "count", "personal_word") +
            s.topWords.enumerated().map { row(String($0.offset + 1), csvText($0.element.word), String($0.element.count), String($0.element.personal)) }.joined()
    }
    public static func mistakesCsv(_ s: AnalyticsSnapshot) -> String {
        row("typed", "autocorrected_to", "autocorrected_times", "reverted_by_you_times", "fix_kept_percent") +
            s.mistakes.map { row(csvText($0.typo), csvText($0.fix), String($0.applied), String($0.reverted), $0.keptPercent.map(String.init) ?? "") }.joined()
    }
    public static func appsCsv(_ s: AnalyticsSnapshot) -> String {
        row("package", "sessions", "words") + s.apps.map { row(csvText($0.pkg), String($0.sessions), String($0.words)) }.joined()
    }
    public static func languagesCsv(_ s: AnalyticsSnapshot) -> String {
        row("code", "language", "words", "share_percent") +
            s.languages.map { row(csvText($0.code), csvText($0.label), String($0.words), num($0.share * 100)) }.joined()
    }
    public static func testsCsv(_ s: AnalyticsSnapshot) -> String {
        row("at", "kind", "wpm", "gross_wpm", "accuracy_percent", "seconds") +
            (s.speedTests + s.gameRuns).enumerated().sorted { $0.element.ts != $1.element.ts ? $0.element.ts < $1.element.ts : $0.offset < $1.offset }
            .map { $0.element }
            .map { row(instant($0.ts), csvText($0.kind), num($0.wpm), num($0.gross), num($0.accuracy), num($0.seconds)) }.joined()
    }
    public static func allCsv(_ s: AnalyticsSnapshot) -> String {
        [("daily_wpm", dailyWpmCsv(s)), ("top_words", topWordsCsv(s)), ("mistakes", mistakesCsv(s)), ("apps", appsCsv(s)),
         ("languages", languagesCsv(s)), ("typing_tests_and_game", testsCsv(s))]
            .map { "# \($0.0)\r\n\($0.1)" }.joined(separator: "\r\n")
    }
    public static func csvBytes(_ text: String) -> Data { Data([0xEF, 0xBB, 0xBF]) + Data(text.utf8) }

    /// RFC 4180 reader (round-trip checks).
    public static func parseCsv(_ text: String) -> [[String]] {
        var rows: [[String]] = []
        var cur: [String] = []
        var sb = ""
        var inQuotes = false
        var t = Array(text.unicodeScalars)
        if t.first == "\u{FEFF}" { t.removeFirst() }
        var i = 0
        func endCell() { cur.append(sb); sb = "" }
        while i < t.count {
            let c = t[i]
            if inQuotes {
                if c == "\"" { if i + 1 < t.count && t[i + 1] == "\"" { sb.unicodeScalars.append("\""); i += 1 } else { inQuotes = false } }
                else { sb.unicodeScalars.append(c) }
            } else {
                switch c {
                case "\"": inQuotes = true
                case ",": endCell()
                case "\r": break
                case "\n": endCell(); rows.append(cur); cur = []
                default: sb.unicodeScalars.append(c)
                }
            }
            i += 1
        }
        if !sb.isEmpty || !cur.isEmpty { endCell(); rows.append(cur) }
        return rows
    }

    public static func fileName(_ kind: String, day: Int) -> String { "clackpad-analytics-\(dateOf(day)).\(kind)" }

    // MARK: convenience for the app

    /// Full JSON export of [store] now. Contains words only when word-level rows exist.
    public static func json(store: AnalyticsStore = .shared, prefs: Prefs = .shared, appVersion: String = "",
                            now: Int64 = DataClock.nowMs()) -> String {
        let s = AnalyticsReport.build(store: store, today: AnalyticsStore.dayOf(now), prefs: prefs)
        let rows = store.rows()
        let words = rows.contains { AnalyticsKeys.WORD_LEVEL.contains($0.key) }
        return toJson(s, rows: rows, tests: store.tests(), meta: ExportMeta(appVersion: appVersion, generatedAtMs: now,
                                                                             wordLevel: AnalyticsSettings.wordLevel(prefs), containsWords: words))
    }

    /// Every CSV section of [store] now (without BOM; wrap with `csvBytes` for a file).
    public static func csv(store: AnalyticsStore = .shared, prefs: Prefs = .shared, now: Int64 = DataClock.nowMs()) -> String {
        allCsv(AnalyticsReport.build(store: store, today: AnalyticsStore.dayOf(now), prefs: prefs))
    }
}
