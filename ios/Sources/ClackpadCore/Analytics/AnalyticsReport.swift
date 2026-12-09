import Foundation

/// Kotlin source: AnalyticsReport.kt (`DayValue`).
public struct DayValue: Equatable { public let day: Int; public let value: Double? }
/// Kotlin source: AnalyticsReport.kt (`WordCount`).
public struct WordCount: Equatable {
    public let word: String; public let count: Int64; public let personal: Bool
    public init(_ word: String, _ count: Int64, personal: Bool = false) { self.word = word; self.count = count; self.personal = personal }
}
/// Kotlin source: AnalyticsReport.kt (`TermStat`).
public struct TermStat: Equatable { public let term: String; public let count: Int64 }
/// Kotlin source: AnalyticsReport.kt (`AppStat`).
public struct AppStat: Equatable { public let pkg: String; public let sessions: Int64; public let words: Int64 }
/// Kotlin source: AnalyticsReport.kt (`LangStat`).
public struct LangStat: Equatable { public let code: String; public let label: String; public let words: Int64; public let share: Double }
/// Kotlin source: AnalyticsReport.kt (`MistakeStat`).
public struct MistakeStat: Equatable {
    public let typo: String, fix: String, applied: Int64, reverted: Int64
    public init(typo: String, fix: String, applied: Int64, reverted: Int64) { self.typo = typo; self.fix = fix; self.applied = applied; self.reverted = reverted }
    public var keptPercent: Int? {
        applied <= 0 ? nil : min(100, max(0, Int(Double(max(0, applied - reverted)) * 100.0 / Double(applied))))
    }
}
/// Kotlin source: AnalyticsReport.kt (`WpmSummary`).
public struct WpmSummary {
    public let series: [DayValue]
    public let average: Double?, latest: Double?, bestBurst: Double?
    public let trend: WpmMath.Trend
    public let lastWeek: Double?, prevWeek: Double?
    public let activeMinutes: Int64
}
/// Kotlin source: AnalyticsReport.kt (`Totals`).
public struct Totals: Equatable {
    public var words: Int64 = 0, keys: Int64 = 0, backspaces: Int64 = 0
    public var suggestionTaps: Int64 = 0, keystrokesSaved: Int64 = 0
    public var sessions: Int64 = 0, emoji: Int64 = 0, gifs: Int64 = 0, stickers: Int64 = 0, shortcuts: Int64 = 0, macros: Int64 = 0
    public var fixesApplied: Int64 = 0, fixesReverted: Int64 = 0
    public var streakDays = 0, activeDays = 0
    public init() {}
}
/// Kotlin source: AnalyticsReport.kt (`VernacularSummary`).
public struct VernacularSummary {
    public let personalWords: [WordCount]
    public let personalCount: Int
    public let dictionaryWords: [String]
    public let slang: [String]
    public let loanWords: [String]
    public let shortcuts: [TermStat]
    public let emoji: [TermStat]
    public let insisted: [MistakeStat]
}
/// Everything the dashboard shows. Kotlin source: AnalyticsReport.kt (`AnalyticsSnapshot`).
public struct AnalyticsSnapshot {
    public let today: Int, rangeDays: Int, fromDay: Int
    public let collecting: Bool, wordLevel: Bool, hasData: Bool
    public let wpm: WpmSummary
    public let speedTests: [AnalyticsTestRow], gameRuns: [AnalyticsTestRow]
    public let topWords: [WordCount]
    public let mistakes: [MistakeStat]
    public let lookups: [TermStat], lookupKinds: [TermStat]
    public let apps: [AppStat]
    public let languages: [LangStat]
    public let vernacular: VernacularSummary
    public let sessionsPerDay: [DayValue]
    public let totals: Totals
    public let insights: [Insight]
    public let dataFirstDay: Int?, dataLastDay: Int?
}

/// A suggestion the dashboard offers. Kotlin source: AnalyticsInsights.kt (`Insight`).
public struct Insight: Equatable {
    public enum Kind { case lookupRecurring, mistakeRecurring }
    public enum Action { case addToWords, saveNote, dismiss, snooze }
    public let id: String, kind: Kind, term: String, headline: String, detail: String, count: Int, actions: [Action]
}

/// Recurring lookups / mistakes turned into insights, plus their dismiss/snooze state and actions.
/// Dismiss/snooze keys are `analytics_insight.dismiss.<id>` / `analytics_insight.snooze.<id>` (Android:
/// `insight.dismiss.<id>` in `clackpad_analytics`). Kotlin source: AnalyticsInsights.kt.
public enum AnalyticsInsights {
    public static let LOOKUP_MIN = 3
    public static let LOOKUP_DAYS = 7
    public static let SNOOZE_DAYS = 7
    public static let MISTAKE_MIN: Int64 = 3
    public static let PREF_DISMISS = "analytics_insight.dismiss."
    public static let PREF_SNOOZE = "analytics_insight.snooze."

    public static func recurringLookups(_ perTermPerDay: [String: [Int: Int64]], today: Int, min: Int = LOOKUP_MIN, days: Int = LOOKUP_DAYS) -> [(String, Int)] {
        let from = today - days + 1
        return perTermPerDay.compactMap { term, byDay -> (String, Int)? in
            let n = Int(byDay.filter { $0.key >= from && $0.key <= today }.values.reduce(0, +))
            return n >= min ? (term, n) : nil
        }.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : DataSort.javaLess($0.0, $1.0) }
    }

    public static func lookupInsight(_ term: String, _ n: Int) -> Insight {
        Insight(id: "lookup:\(term)", kind: .lookupRecurring, term: term,
                headline: "You've looked up “\(term)” \(n) times this week",
                detail: "Add it to your personal words so autocorrect leaves it alone and suggestions know it, or save it as a note to find again.",
                count: n, actions: [.addToWords, .saveNote, .snooze, .dismiss])
    }

    public static func mistakeInsights(_ stats: [MistakeStat], max: Int = 2) -> [Insight] {
        stats.filter { $0.applied >= MISTAKE_MIN }
            .sorted { $0.applied != $1.applied ? $0.applied > $1.applied : DataSort.javaLess($0.typo, $1.typo) }
            .prefix(max)
            .map { m in
                Insight(id: "typo:\(m.typo)", kind: .mistakeRecurring, term: m.typo,
                        headline: "You mistype “\(m.typo)” often",
                        detail: "Autocorrect changed it to “\(m.fix)” \(m.applied) times, and you kept the fix \(m.keptPercent ?? 100)% of the time.",
                        count: Int(m.applied), actions: [.dismiss])
            }
    }

    public static func isDismissed(_ id: String, _ p: Prefs = .shared) -> Bool { p.bool(PREF_DISMISS + id, false) }
    public static func snoozedUntil(_ id: String, _ p: Prefs = .shared) -> Int { p.int(PREF_SNOOZE + id, 0) }
    public static func isSnoozed(_ id: String, today: Int, _ p: Prefs = .shared) -> Bool { snoozedUntil(id, p) > today }
    public static func dismiss(_ id: String, _ p: Prefs = .shared) { p.set(PREF_DISMISS + id, true) }
    public static func snooze(_ id: String, today: Int, days: Int = SNOOZE_DAYS, _ p: Prefs = .shared) { p.set(PREF_SNOOZE + id, today + days) }
    public static func visible(_ all: [Insight], today: Int, _ p: Prefs = .shared) -> [Insight] {
        all.filter { !isDismissed($0.id, p) && !isSnoozed($0.id, today: today, p) }
    }

    private static let wordSplit = DataText.regex("[^\\p{L}\\p{Nd}'\\-]+")

    /// Appends the word to the `user_words` pref (comma list). False for a word that is not a word.
    public static func addToMyWords(_ word: String, _ p: Prefs = .shared) -> Bool {
        let w = DataChars.trim(word).lowercased()
        if DataText.len(w) < 2 || !AnalyticsCollector.validWord(w) { return false }
        let current = p.string("user_words", "")
        let have = DataText.split(wordSplit, current).map { $0.lowercased() }
        if have.contains(w) { return true }
        p.set("user_words", DataChars.trim(current).isEmpty ? w : "\(current),\(w)")
        return true
    }

    public static func saveAsNote(term: String, count: Int, gloss: String?, store: NoteStore? = nil) -> Note? {
        var body = "# \(term)\n\n"
        if let g = gloss, !DataChars.trim(g).isEmpty { body += DataChars.trim(g) + "\n\n" }
        body += "Looked up \(count) times in a week.\n"
        return (try? (store ?? NoteStore.shared).create(body)) ?? nil
    }
}

/// Language-bucket labels for the languages card. Same table as the typing layer's `LangGuess.label`
/// (kept here so the data layer builds on its own). Kotlin source: LangGuess.kt (`label`).
public enum AnalyticsLang {
    public static let EN = "en"
    public static let UNKNOWN = "?"
    static let SCRIPT_NAMES = [
        "Deva": "Devanagari script", "Cyrl": "Cyrillic script", "Hani": "Chinese characters (Han)",
        "Kana": "Japanese kana", "Hang": "Korean (Hangul)", "Arab": "Arabic script", "Grek": "Greek",
        "Hebr": "Hebrew", "Thai": "Thai", "Beng": "Bengali script", "Taml": "Tamil script", "other": "Other scripts",
    ]
    static let LANG_NAMES = [
        "hi": "Hindi", "es": "Español", "fr": "Français", "de": "Deutsch", "it": "Italiano", "pt": "Português",
        "nl": "Nederlands", "pl": "Polski", "tr": "Türkçe", "id": "Bahasa Indonesia", "ro": "Română",
    ]
    public static func label(_ code: String) -> String {
        if code == EN { return "English" }
        if code == UNKNOWN { return "Not recognised (names, slang, other languages)" }
        if code == "hi" { return "Hindi (romanised)" }
        if code.hasPrefix("script:") { return SCRIPT_NAMES[String(code.dropFirst(7))] ?? "Other scripts" }
        return LANG_NAMES[code] ?? code
    }
}

/// Builds the dashboard snapshot from the store. Kotlin source: AnalyticsReport.kt.
public enum AnalyticsReport {
    public static let TOP_WORDS = 25
    public static let TOP_MISTAKES = 25
    public static let TOP_APPS = 12
    public static let TOP_TERMS = 10
    /// Android `NativeVernacular.VERN_PROMOTE`.
    static let VERN_PROMOTE = 3

    /// [loadAsset] reads `chat_words_en.txt` / `loan_words_en.txt` (default: `Resources.shared`).
    public static func build(store: AnalyticsStore = .shared,
                             today: Int = AnalyticsStore.dayOf(DataClock.nowMs()),
                             rangeDays: Int? = nil, hideCommon: Bool? = nil,
                             prefs: Prefs = .shared,
                             loadAsset: ((String) -> String?)? = nil) -> AnalyticsSnapshot {
        let rangeDays = rangeDays ?? AnalyticsSettings.rangeDays(prefs)
        let hideCommon = hideCommon ?? AnalyticsSettings.hideCommon(prefs)
        let loadAsset = loadAsset ?? { Resources.shared.text($0) }
        let from = today - rangeDays + 1
        let range = store.dayRange()

        let chars = store.daily(AnalyticsKeys.TYPED_CHARS, from: from, to: today)
        let ms = store.daily(AnalyticsKeys.ACTIVE_MS, from: from, to: today)
        let series = (from...today).map { d in DayValue(day: d, value: WpmMath.wpm(chars[d] ?? 0, ms[d] ?? 0)) }
        let values = series.map(\.value)
        let known = values.compactMap { $0 }
        let best10 = store.sum(AnalyticsKeys.BEST_BURST, from: from, to: today)
        let last7 = values.suffix(7).compactMap { $0 }
        let prev7 = values.dropLast(7).suffix(7).compactMap { $0 }
        func avg(_ a: [Double]) -> Double { a.reduce(0, +) / Double(a.count) }
        let msTotal = ms.values.reduce(0, +)
        let wpm = WpmSummary(series: series, average: WpmMath.wpm(chars.values.reduce(0, +), msTotal), latest: known.last,
                             bestBurst: best10 > 0 ? Double(best10) / 10.0 : nil, trend: WpmMath.trend(values),
                             lastWeek: last7.count >= 2 ? avg(last7) : nil, prevWeek: prev7.count >= 2 ? avg(prev7) : nil,
                             activeMinutes: msTotal / 60_000)

        let tests = store.tests(limit: 40, kind: "speedtest")
        let games = store.tests(limit: 40, kind: "game")

        let personal = personalWordSet(prefs)
        let raw = store.top(AnalyticsKeys.WORD, limit: hideCommon ? TOP_WORDS * 4 : TOP_WORDS, from: from, to: today)
        let topWords = raw.lazy.filter { !hideCommon || !CommonWords.isCommon($0.0) }.prefix(TOP_WORDS)
            .map { WordCount($0.0, $0.1, personal: personal.contains($0.0)) }

        let mistakes = mistakeStats(store, from: from, to: today)

        let lookupPerDay = store.dailyForSubs(AnalyticsKeys.LOOKUP, from: from, to: today)
        let lookups = store.top(AnalyticsKeys.LOOKUP, limit: TOP_TERMS, from: from, to: today).map { TermStat(term: $0.0, count: $0.1) }
        let kinds = store.top(AnalyticsKeys.LOOKUP_KIND, limit: Int.max, from: from, to: today).map { TermStat(term: $0.0, count: $0.1) }

        let appSessions = store.top(AnalyticsKeys.APP_SESSIONS, limit: Int.max, from: from, to: today)
        let appWords = store.top(AnalyticsKeys.APP_WORDS, limit: Int.max, from: from, to: today)
        let sessMap = Dictionary(appSessions, uniquingKeysWith: { a, _ in a })
        let wordMap = Dictionary(appWords, uniquingKeysWith: { a, _ in a })
        var seen = Set<String>(); var pkgs: [String] = []
        for k in appSessions.map(\.0) + appWords.map(\.0) where seen.insert(k).inserted { pkgs.append(k) }
        let apps = pkgs.filter { $0 != AnalyticsCollector.OWN_PACKAGE }
            .map { AppStat(pkg: $0, sessions: sessMap[$0] ?? 0, words: wordMap[$0] ?? 0) }
            .sorted { a, b in
                if a.sessions != b.sessions { return a.sessions > b.sessions }
                if a.words != b.words { return a.words > b.words }
                return DataSort.javaLess(a.pkg, b.pkg)
            }.prefix(TOP_APPS)

        let langWords = store.top(AnalyticsKeys.LANG, limit: Int.max, from: from, to: today)
        let langTotal = max(1, langWords.map(\.1).reduce(0, +))
        let languages = langWords.map { LangStat(code: $0.0, label: AnalyticsLang.label($0.0), words: $0.1, share: Double($0.1) / Double(langTotal)) }

        let sess = store.daily(AnalyticsKeys.SESSIONS, from: today - 13, to: today)
        let sessionsPerDay = ((today - 13)...today).map { DayValue(day: $0, value: Double(sess[$0] ?? 0)) }
        let wordDays = store.daily(AnalyticsKeys.WORDS, from: today - 400, to: today)
        var t = Totals()
        t.words = store.sum(AnalyticsKeys.WORDS, from: from, to: today)
        t.keys = store.sum(AnalyticsKeys.KEYS, from: from, to: today)
        t.backspaces = store.sum(AnalyticsKeys.BACKSPACES, from: from, to: today)
        t.suggestionTaps = store.sum(AnalyticsKeys.SUGG_TAPS, from: from, to: today)
        t.keystrokesSaved = store.sum(AnalyticsKeys.SUGG_SAVED, from: from, to: today)
        t.sessions = store.sum(AnalyticsKeys.SESSIONS, from: from, to: today)
        t.emoji = store.sum(AnalyticsKeys.EMOJI_N, from: from, to: today)
        t.gifs = store.sum(AnalyticsKeys.GIF_N, from: from, to: today)
        t.stickers = store.sum(AnalyticsKeys.STICKER_N, from: from, to: today)
        t.shortcuts = store.sum(AnalyticsKeys.SNIPPET_N, from: from, to: today)
        t.macros = store.sum(AnalyticsKeys.MACRO_N, from: from, to: today)
        t.fixesApplied = store.sum(AnalyticsKeys.FIX_AUTO_N, from: from, to: today)
        t.fixesReverted = store.sum(AnalyticsKeys.FIX_REV_N, from: from, to: today)
        t.streakDays = streak(Array(wordDays.keys), today: today)
        t.activeDays = wordDays.keys.filter { $0 >= from && $0 <= today }.count

        let vern = vernacular(store, prefs, from, today, personal, mistakes, loadAsset)

        let all = AnalyticsInsights.recurringLookups(lookupPerDay, today: today).map { AnalyticsInsights.lookupInsight($0.0, $0.1) } +
            AnalyticsInsights.mistakeInsights(mistakes)
        let insights = AnalyticsInsights.visible(all, today: today, prefs)

        return AnalyticsSnapshot(today: today, rangeDays: rangeDays, fromDay: from,
                                 collecting: AnalyticsSettings.isOn(prefs), wordLevel: AnalyticsSettings.wordLevel(prefs),
                                 hasData: !store.isEmpty(), wpm: wpm, speedTests: tests, gameRuns: games, topWords: Array(topWords),
                                 mistakes: mistakes, lookups: lookups, lookupKinds: kinds, apps: Array(apps), languages: languages,
                                 vernacular: vern, sessionsPerDay: sessionsPerDay, totals: t, insights: insights,
                                 dataFirstDay: range?.0, dataLastDay: range?.1)
    }

    /// Consecutive days with words ending today (or yesterday, if nothing yet today).
    public static func streak(_ wordDays: [Int], today: Int) -> Int {
        let set = Set(wordDays)
        var d = set.contains(today) ? today : today - 1
        var n = 0
        while set.contains(d) { n += 1; d -= 1 }
        return n
    }

    public static func allMistakeStats(_ store: AnalyticsStore, limit: Int = 2000) -> [MistakeStat] {
        mistakeStats(store, from: AnalyticsStore.ROLLED_DAY, to: Int.max, limit: limit)
    }

    public static func mistakeStats(_ store: AnalyticsStore, from: Int, to: Int, limit: Int = TOP_MISTAKES) -> [MistakeStat] {
        let appliedL = store.top(AnalyticsKeys.FIX_AUTO, limit: Int.max, from: from, to: to)
        let revertedL = store.top(AnalyticsKeys.FIX_REV, limit: Int.max, from: from, to: to)
        let applied = Dictionary(appliedL, uniquingKeysWith: { a, _ in a })
        let reverted = Dictionary(revertedL, uniquingKeysWith: { a, _ in a })
        var seen = Set<String>(); var subs: [String] = []
        for k in appliedL.map(\.0) + revertedL.map(\.0) where seen.insert(k).inserted { subs.append(k) }
        let stats = subs.compactMap { sub -> MistakeStat? in
            guard let (typo, fix) = AnalyticsKeys.splitPair(sub) else { return nil }
            return MistakeStat(typo: typo, fix: fix, applied: applied[sub] ?? 0, reverted: reverted[sub] ?? 0)
        }
        return Array(stats.sorted { a, b in
            let x = a.applied + a.reverted, y = b.applied + b.reverted
            return x != y ? x > y : DataSort.javaLess(a.typo, b.typo)
        }.prefix(limit))
    }

    private static let userWordSplit = DataText.regex("[^\\p{L}\\p{Nd}'\\-]+")

    /// `user_words` pref split as Android `NativeSuggest.userWords` (words over 1 char, first 500).
    public static func userWords(_ p: Prefs) -> [String] {
        let raw = p.string("user_words", "")
        if DataChars.trim(raw).isEmpty { return [] }
        return Array(DataText.split(userWordSplit, raw).filter { DataText.len($0) > 1 }.prefix(500))
    }

    /// Learned vernacular words (`learned_words` JSON, `{lang:{word:n}}`; `_meta` and `lang@pkg` buckets skipped).
    /// Kotlin source: VernacularStore.kt (`words`).
    static func learnedWords(_ p: Prefs) -> [String: Int] {
        guard let raw = p.optionalString("learned_words"), let o = try? DJParser.object(raw) else { return [:] }
        var out: [String: Int] = [:]
        for (key, v) in o.entries where !key.hasPrefix("_") && !key.contains("@") {
            guard let bucket = v.objectValue else { continue }
            for (w, n) in bucket.entries { out[w, default: 0] += Int(n.int64Value ?? Int64(n.doubleValue ?? 0)) }
        }
        return out
    }

    public static func personalWordSet(_ p: Prefs) -> Set<String> {
        var out = Set<String>()
        for (w, n) in learnedWords(p) where n >= VERN_PROMOTE { out.insert(w) }
        for w in userWords(p) { out.insert(w.lowercased()) }
        return out
    }

    private static func vernacular(_ store: AnalyticsStore, _ prefs: Prefs, _ from: Int, _ to: Int, _ personal: Set<String>,
                                   _ mistakes: [MistakeStat], _ loadAsset: (String) -> String?) -> VernacularSummary {
        let promoted = learnedWords(prefs).filter { $0.value >= VERN_PROMOTE }
            .sorted { $0.value != $1.value ? $0.value > $1.value : DataSort.javaLess($0.key, $1.key) }
        func list(_ name: String) -> Set<String> {
            guard let t = loadAsset(name) else { return [] }
            return Set(DataChars.splitLines(t).map { DataChars.trim($0).lowercased() }.filter { !$0.isEmpty && !$0.hasPrefix("#") })
        }
        let chat = list("chat_words_en.txt")
        let loan = list("loan_words_en.txt")
        let typed = store.top(AnalyticsKeys.WORD, limit: 400, from: from, to: to).map(\.0)
        var seen = Set<String>(); var mine: [String] = []
        for w in promoted.map(\.key) + typed + personal.sorted(by: DataSort.javaLess) where seen.insert(w).inserted { mine.append(w) }
        return VernacularSummary(
            personalWords: promoted.prefix(12).map { WordCount($0.key, Int64($0.value), personal: true) },
            personalCount: promoted.count,
            dictionaryWords: Array(userWords(prefs).prefix(20)),
            slang: Array(mine.filter { chat.contains($0) }.prefix(12)),
            loanWords: Array(mine.filter { loan.contains($0) && !chat.contains($0) }.prefix(12)),
            shortcuts: store.top(AnalyticsKeys.SNIPPET, limit: 8, from: from, to: to).map { TermStat(term: $0.0, count: $0.1) },
            emoji: store.top(AnalyticsKeys.EMOJI, limit: 8, from: from, to: to).map { TermStat(term: $0.0, count: $0.1) },
            insisted: Array(mistakes.filter { $0.reverted > 0 }.sorted { $0.reverted > $1.reverted }.prefix(6)))
    }
}

/// Small caption strings of the dashboard cards (English; Android string resources inlined). Kotlin source: AnalyticsText.kt.
public enum AnalyticsText {
    public static func shortDate(_ day: Int, locale: Locale = .current) -> String {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(identifier: "UTC")!
        let d = cal.dateComponents([.day, .month], from: Date(timeIntervalSince1970: Double(day) * 86_400))
        let f = DateFormatter(); f.locale = locale
        return "\(d.day!) \(f.shortMonthSymbols[d.month! - 1])"
    }
    public static func wpm(_ v: Double) -> String { String(WpmMath.jround(v)) }
    public static func trendArrow(_ t: WpmMath.Trend) -> String {
        switch t { case .UP: return "↑"; case .DOWN: return "↓"; case .FLAT: return "→"; case .UNKNOWN: return "" }
    }
    public static func wpmDelta(_ w: WpmSummary) -> String {
        let arrow = trendArrow(w.trend)
        guard !arrow.isEmpty, let last = w.lastWeek, let prev = w.prevWeek, w.trend != .FLAT else { return arrow }
        return arrow + wpm(abs(last - prev))
    }
    public static func typingCaption(_ w: WpmSummary) -> String? { w.bestBurst.map { "Best burst \(wpm($0))" } }
    public static func testsCaption(_ tests: [AnalyticsTestRow], _ game: [AnalyticsTestRow]) -> String? {
        if let best = tests.max(by: { $0.wpm < $1.wpm }) { return "Best \(wpm(best.wpm)) WPM, \(WpmMath.jround(best.accuracy))%" }
        if let g = game.map(\.wpm).max() { return "Game best \(wpm(g)) WPM" }
        return nil
    }
    public static func wordsCaption(_ words: [WordCount]) -> String? { words.first.map { "“\($0.word)” ×\($0.count)" } }
    public static func keptPercent(_ t: Totals) -> Int? {
        t.fixesApplied <= 0 ? nil : Int(WpmMath.jround(Double(max(0, t.fixesApplied - t.fixesReverted)) * 100.0 / Double(t.fixesApplied)))
    }
    public static func mistakesCaption(_ t: Totals) -> String? { keptPercent(t).map { "\($0)% kept" } }
    public static func lookupsCaption(_ l: [TermStat], _ kinds: [TermStat]) -> String? {
        let total = kinds.map(\.count).reduce(0, +)
        if let f = l.first { return "“\(f.term)” ×\(f.count)" }
        return total > 0 ? "\(total) lookup\(total == 1 ? "" : "s")" : nil
    }
    public static func appsCaption(_ apps: [AppStat], label: (String) -> String) -> String? {
        guard let f = apps.first else { return nil }
        let total = max(1, apps.map(\.sessions).reduce(0, +))
        return "\(label(f.pkg)) \(WpmMath.jround(Double(f.sessions) * 100.0 / Double(total)))%"
    }
    public static func languagesCaption(_ l: [LangStat]) -> String? {
        guard let top = l.first(where: { $0.code != AnalyticsLang.UNKNOWN }) else { return nil }
        return "\(top.label) \(WpmMath.jround(top.share * 100))%"
    }
    public static func vernacularCaption(_ v: VernacularSummary) -> String? {
        v.personalCount > 0 ? "\(v.personalCount) word\(v.personalCount == 1 ? "" : "s") of yours" : nil
    }
    public static func habitsCaption(_ t: Totals) -> String? {
        if t.words == 0 { return nil }
        if t.streakDays >= 2 { return "\(t.streakDays)-day streak" }
        return "\(t.activeDays) active day\(t.activeDays == 1 ? "" : "s")"
    }
}
