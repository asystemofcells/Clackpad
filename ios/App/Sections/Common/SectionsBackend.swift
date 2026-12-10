import Foundation
import UIKit
import ClackpadCore
#if canImport(WidgetKit)
import WidgetKit
#endif

// The Dictionary / Wordbook / Analytics / Extensions half of the seam (see SectionsData.swift).
// The data agent's Swift ports of these stores did not exist when this was written, so every call
// below uses the names fixed in PORT_GUIDE plus the Kotlin method names with the Context dropped
// (DefineLookup, Wordbook, Fsrs, WordOfDay, AnalyticsStore, AnalyticsReport, AnalyticsInsights,
// AnalyticsSettings, AnalyticsExport, ExtensionStore, ExtensionPackage, CatalogClient, CatalogBrowse).
// Reconcile THIS FILE ONLY against ios/docs/port/data-api.md; the views use the section models below.

// MARK: - Section models (what the views draw)

/// One sense as the dictionary screen shows it. Kotlin source: Dict.kt (`DictSense`).
struct DictSenseRow: Identifiable, Hashable {
    let id: Int
    let pos: String
    let gloss: String
    let examples: [String]
    let syn: [String]
    let ant: [String]
    let related: [String]
}

/// A lookup result. Kotlin source: DefineLookup.kt (`Query`) + Dict.kt (`DictEntry`).
struct DictResult: Equatable {
    let asked: String
    let word: String?
    let senses: [DictSenseRow]
    let suggestions: [String]
    /// The dictionary language the word was looked up in (`MultiLangDict` code).
    var lang: String = MultiLangDict.english
    /// Kana / tone-marked pinyin line for ja / zh (empty elsewhere).
    var reading: String = ""
    var found: Bool { word != nil && !senses.isEmpty }
}

/// One Wordbook row. Kotlin source: Wordbook.kt (`Entry`).
struct WordbookRow: Identifiable, Hashable {
    var id: String { word }
    let word: String
    let addedAt: Int64
    let dueAt: Int64
    let box: Int
    let isNew: Bool
    let reps: Int
    let lapses: Int
    let stateLabel: String
    /// The dictionary language the word was found in (Wordbook history carries it).
    var lang: String = MultiLangDict.english
}

/// FSRS grades. Kotlin source: Fsrs.kt (`Grade`).
enum ReviewGrade: Int, CaseIterable, Identifiable {
    case again = 1, hard = 2, good = 3, easy = 4
    var id: Int { rawValue }
    var label: String { ["", "Again", "Hard", "Good", "Easy"][rawValue] }
}

struct WordbookStats: Equatable { let learned: Int; let total: Int; let due: Int }

/// Analytics screen state. Kotlin source: AnalyticsReport.kt (`AnalyticsSnapshot` and friends).
struct AnalyticsView {
    struct DayPoint: Identifiable { let day: Int; let date: Date; let value: Double?; var id: Int { day } }
    struct Count: Identifiable { let label: String; let count: Int64; var personal = false; var id: String { label } }
    struct Mistake: Identifiable { let typo: String; let fix: String; let applied: Int64; let reverted: Int64; let kept: Int?; var id: String { typo + "→" + fix } }
    struct AppRow: Identifiable { let name: String; let sessions: Int64; let words: Int64; var id: String { name } }
    struct Lang: Identifiable { let label: String; let words: Int64; let share: Double; var id: String { label } }
    struct Test: Identifiable { let ts: Int64; let kind: String; let wpm: Double; let accuracy: Double; let extra: Int64; var id: Int64 { ts } }
    struct Insight: Identifiable {
        let id: String; let term: String; let headline: String; let detail: String; let count: Int
        let canAdd: Bool; let canNote: Bool
    }
    var collecting = false
    var wordLevel = false
    var hasData = false
    var rangeDays = 30
    var wpmSeries: [DayPoint] = []
    var wpmAverage: Double? = nil
    var wpmBest: Double? = nil
    var wpmLastWeek: Double? = nil
    var wpmPrevWeek: Double? = nil
    var activeMinutes: Int64 = 0
    var sessionsPerDay: [DayPoint] = []
    var words: Int64 = 0, keys: Int64 = 0, saved: Int64 = 0, sessions: Int64 = 0
    var fixesApplied: Int64 = 0, fixesReverted: Int64 = 0, streak = 0, activeDays = 0
    var topWords: [Count] = []
    var mistakes: [Mistake] = []
    var lookups: [Count] = []
    var apps: [AppRow] = []
    var languages: [Lang] = []
    var tests: [Test] = []
    var games: [Test] = []
    var ownWords: [Count] = []
    var insights: [Insight] = []
    var dataSpan: String? = nil
}

/// One installed extension. Kotlin source: ExtensionStore.kt (`InstalledExtension`, `ExtRecord`).
struct ExtensionRow: Identifiable {
    struct Choice: Hashable { let value: String; let label: String }
    struct Option: Identifiable {
        let key: String; let type: String; let label: String; let value: String
        let choices: [Choice]; let min: Double?; let max: Double?; let maxLength: Int
        var id: String { key }
    }
    struct Page: Identifiable { let id: String; let label: String; let page: String }
    let id: String
    let name: String
    let version: String
    let author: String
    let description: String
    let homepage: String?
    let status: String
    let source: String
    let enabled: Bool
    let disabledReason: String?
    let permissions: [String]
    let options: [Option]
    let pages: [Page]
    let contributes: [String]
}

/// One catalog listing. Kotlin source: CatalogClient.kt (`CatalogEntry`).
struct CatalogRow: Identifiable {
    let id: String
    let name: String
    let version: String
    let author: String
    let description: String
    let permissions: [String]
    let status: String
    let category: String?
    let tags: [String]
    let sizeBytes: Int?
    let sha256: String
    let homepage: String?
    let installedVersion: String?
    var hasUpdate: Bool
}

/// A package checked and ready to confirm. Kotlin source: ExtensionsActivity.confirmInstall.
struct PendingInstall: Identifiable {
    let id: String
    let name: String
    let version: String
    let author: String
    let permissions: [String]
    let sizeBytes: Int
    let sha256: String
    let status: String
    let sideloaded: Bool
    let replacing: String?
    fileprivate let package: ExtensionPackage
    fileprivate let source: ExtSource
}

enum ExtensionInstallError: Error { case message(String) }

// MARK: - Dictionary / Wordbook

extension SectionsData {
    nonisolated(unsafe) private static var defineLookup: DefineLookup?
    private static var define: DefineLookup {
        if let d = defineLookup { return d }
        let d = DefineLookup(resources: Resources.shared)
        defineLookup = d
        return d
    }

    static func rows(_ e: DefineEntry) -> [DictSenseRow] {
        e.senses.enumerated().map { i, s in
            DictSenseRow(id: i, pos: s.pos, gloss: s.gloss, examples: s.examples, syn: s.syn, ant: s.ant, related: s.related)
        }
    }

    /// Looks a word up (file I/O: call off the main thread). Kotlin: DefineLookup.lookup (inflections, did-you-mean).
    static func lookup(_ raw: String, lang: String = MultiLangDict.english) -> DictResult {
        let q = define.query(raw, lang: lang)
        if let e = q.entry, !e.senses.isEmpty {
            return DictResult(asked: q.asked, word: e.word, senses: rows(e), suggestions: [], lang: lang, reading: q.reading)
        }
        return DictResult(asked: q.asked, word: nil, senses: [], suggestions: Array(q.suggestions.prefix(5)), lang: lang)
    }

    /// KanjiVG path data (one SVG path per stroke, in writing order) for one ideograph, or nil when the stroke pack has none.
    static func strokes(_ ch: String) -> [String]? { define.multi.strokes(ch) }

    /// True when the bilingual pack for `lang` is in the app bundle (`mldict/<lang>/index.json`). English is always there.
    static func hasLanguagePack(_ lang: String) -> Bool {
        lang == MultiLangDict.english || Resources.shared.exists("mldict/\(lang)/index.json")
    }

    nonisolated(unsafe) private static var wordList: [String]?
    /// Prefix completions in frequency order. Same as DefineLookup.completions, which is internal to ClackpadCore
    /// (requested public in the app-sections report; switch to it then).
    static func completions(_ prefix: String, limit: Int = 8) -> [String] {
        let p = prefix.trimmingCharacters(in: .whitespaces).lowercased()
        guard p.count >= 2 else { return [] }
        if wordList == nil {
            wordList = (Resources.shared.text("dict_full_en.txt") ?? "").split(separator: "\n")
                .map { String($0.split(separator: "\t").first ?? "") }
        }
        var out: [String] = []
        for w in wordList ?? [] where w.hasPrefix(p) && w != p {
            out.append(w)
            if out.count >= limit { break }
        }
        return out
    }

    static func wordOfDay() -> DictResult? {
        guard let e = WordOfDay.pick(resources: Resources.shared) else { return nil }
        return DictResult(asked: e.word, word: e.word, senses: rows(e), suggestions: [])
    }

    /// Kotlin: DefineLookup.recordAsync (Wordbook.recordLookup) + AnalyticsCollector.lookup kind "dict-app".
    static func recordLookup(_ word: String, lang: String = MultiLangDict.english) {
        let w = lang == MultiLangDict.english ? word.lowercased() : word
        guard define.worthRecording(w, lang: lang) else { return }
        define.record(w, lang: lang)
        recordAnalyticsLookup(w)
        reloadWidgets()
    }

    static func wordbook() -> [WordbookRow] {
        Wordbook.shared.loadEntries().map { e in
            WordbookRow(word: e.word, addedAt: e.addedAt, dueAt: e.dueAt, box: e.box, isNew: e.isNew,
                        reps: e.reps, lapses: e.lapses, stateLabel: stateLabel(e), lang: e.lang)
        }
    }

    private static func wordbookKey(_ word: String, _ lang: String) -> String { lang == MultiLangDict.english ? word.lowercased() : word }
    static func wordbookContains(_ word: String, lang: String = MultiLangDict.english) -> Bool { Wordbook.shared.find(wordbookKey(word, lang)) != nil }
    static func wordbookAdd(_ word: String, lang: String = MultiLangDict.english) { Wordbook.shared.recordLookup(wordbookKey(word, lang), lang: lang); reloadWidgets() }
    static func wordbookRemove(_ word: String) { Wordbook.shared.removeWord(word); reloadWidgets() }
    static func wordbookClear() { Wordbook.shared.clear(); reloadWidgets() }
    static func wordbookStats() -> WordbookStats {
        WordbookStats(learned: Wordbook.shared.learnedCount, total: Wordbook.shared.size, due: Wordbook.shared.dueCount())
    }

    /// Today's review queue (limits applied). Kotlin: Wordbook.dueEntries.
    static func reviewQueue() -> [WordbookRow] {
        Wordbook.shared.dueEntries().map { e in
            WordbookRow(word: e.word, addedAt: e.addedAt, dueAt: e.dueAt, box: e.box, isNew: e.isNew,
                        reps: e.reps, lapses: e.lapses, stateLabel: stateLabel(e), lang: e.lang)
        }
    }

    /// Cards due right now ignoring the daily limits. Kotlin: Wordbook.dueIgnoringLimits.
    static func reviewWaiting() -> Int { Wordbook.shared.dueIgnoringLimits() }

    /// Grades a card; returns its next due time (ms) or nil if the word is gone.
    @discardableResult
    static func grade(_ word: String, _ g: ReviewGrade) -> Int64? {
        let due = Wordbook.shared.grade(word, Grade.of(g.rawValue))?.due
        reloadWidgets()
        return due
    }

    /// Projected next interval per grade, in ms from now. Kotlin: Wordbook.projections.
    static func projections(_ word: String) -> [ReviewGrade: Int64] {
        var out: [ReviewGrade: Int64] = [:]
        for (g, ms) in Wordbook.shared.projections(word) {     // already intervals (Fsrs.projectedIntervalMs)
            if let rg = ReviewGrade(rawValue: g.value) { out[rg] = max(0, ms) }
        }
        return out
    }

    private static func stateLabel(_ e: Wordbook.Entry) -> String {
        let base: String
        if e.isNew { base = "NEW" }
        else {
            switch e.card.state {
            case .learning: base = "LEARNING"
            case .relearning: base = "RELEARNING"
            default: base = "LEVEL \(e.box) OF \(Wordbook.boxCount)"
            }
        }
        return e.lapses > 0 ? "\(base) · \(e.lapses) lapse\(e.lapses == 1 ? "" : "s")" : base
    }

    /// Widgets show the Wordbook; refresh them after every write (Android: WordbookWidgets.refresh).
    static func reloadWidgets() {
        #if canImport(WidgetKit)
        WidgetCenter.shared.reloadAllTimelines()
        #endif
    }
}

// MARK: - Analytics

extension SectionsData {
    static var analyticsOn: Bool { AnalyticsSettings.isOn() }
    static var analyticsConsentSeen: Bool { AnalyticsSettings.consentSeen() }
    static var analyticsWordLevel: Bool { AnalyticsSettings.wordLevel() }
    static var analyticsUseWords: Bool { AnalyticsSettings.useWords() }
    static var analyticsHideCommon: Bool { AnalyticsSettings.hideCommon() }
    static var analyticsRange: Int { AnalyticsSettings.rangeDays() }
    static func setAnalyticsOn(_ on: Bool) { AnalyticsSettings.setOn(on); AnalyticsSettings.setConsentSeen() }
    static func setAnalyticsConsentSeen() { AnalyticsSettings.setConsentSeen() }
    static func setAnalyticsWordLevel(_ on: Bool) { AnalyticsSettings.setWordLevel(on) }
    static func setAnalyticsUseWords(_ on: Bool) { AnalyticsSettings.setUseWords(on) }
    static func setAnalyticsHideCommon(_ on: Bool) { AnalyticsSettings.setHideCommon(on) }
    static func setAnalyticsRange(_ days: Int) { AnalyticsSettings.setRangeDays(days) }

    static func dateOf(day: Int) -> Date { Date(timeIntervalSince1970: TimeInterval(day) * 86_400) }

    /// Builds the dashboard (database reads: call off the main thread). Kotlin: AnalyticsReport.build.
    static func analytics() -> AnalyticsView {
        let s = AnalyticsReport.build(store: AnalyticsStore.shared, rangeDays: AnalyticsSettings.rangeDays())
        var v = AnalyticsView()
        v.collecting = s.collecting
        v.wordLevel = s.wordLevel
        v.hasData = s.hasData
        v.rangeDays = s.rangeDays
        v.wpmSeries = s.wpm.series.map { .init(day: $0.day, date: dateOf(day: $0.day), value: $0.value) }
        v.wpmAverage = s.wpm.average
        v.wpmBest = s.wpm.bestBurst
        v.wpmLastWeek = s.wpm.lastWeek
        v.wpmPrevWeek = s.wpm.prevWeek
        v.activeMinutes = s.wpm.activeMinutes
        v.sessionsPerDay = s.sessionsPerDay.map { .init(day: $0.day, date: dateOf(day: $0.day), value: $0.value) }
        v.words = s.totals.words; v.keys = s.totals.keys; v.saved = s.totals.keystrokesSaved
        v.sessions = s.totals.sessions; v.fixesApplied = s.totals.fixesApplied; v.fixesReverted = s.totals.fixesReverted
        v.streak = s.totals.streakDays; v.activeDays = s.totals.activeDays
        v.topWords = s.topWords.map { .init(label: $0.word, count: $0.count, personal: $0.personal) }
        v.mistakes = s.mistakes.map { .init(typo: $0.typo, fix: $0.fix, applied: $0.applied, reverted: $0.reverted, kept: $0.keptPercent) }
        v.lookups = s.lookups.map { .init(label: $0.term, count: $0.count) }
        v.apps = s.apps.map { .init(name: $0.pkg, sessions: $0.sessions, words: $0.words) }
        v.languages = s.languages.map { .init(label: $0.label, words: $0.words, share: $0.share) }
        v.tests = s.speedTests.map { .init(ts: $0.ts, kind: $0.kind, wpm: $0.wpm, accuracy: $0.accuracy, extra: $0.extra) }
        v.games = s.gameRuns.map { .init(ts: $0.ts, kind: $0.kind, wpm: $0.wpm, accuracy: $0.accuracy, extra: $0.extra) }
        v.ownWords = s.vernacular.personalWords.map { .init(label: $0.word, count: $0.count, personal: true) }
        v.insights = s.insights.map {
            .init(id: $0.id, term: $0.term, headline: $0.headline, detail: $0.detail, count: $0.count,
                  canAdd: $0.actions.contains(.addToWords), canNote: $0.actions.contains(.saveNote))
        }
        if let a = s.dataFirstDay, let b = s.dataLastDay {
            let f = DateFormatter(); f.dateStyle = .medium; f.timeZone = TimeZone(identifier: "UTC")
            v.dataSpan = "\(f.string(from: dateOf(day: a))) – \(f.string(from: dateOf(day: b)))"
        }
        return v
    }

    static func insightAdd(_ i: AnalyticsView.Insight) -> Bool { AnalyticsInsights.addToMyWords(i.term) }
    static func insightNote(_ i: AnalyticsView.Insight) -> Note? {
        AnalyticsInsights.saveAsNote(term: i.term, count: i.count, gloss: define.lookup(i.term)?.senses.first.map { DictText.plainGloss($0.gloss) })
    }
    static func insightSnooze(_ i: AnalyticsView.Insight) { AnalyticsInsights.snooze(i.id, today: AnalyticsStore.dayOf(DataClock.nowMs())) }
    static func insightDismiss(_ i: AnalyticsView.Insight) { AnalyticsInsights.dismiss(i.id) }

    static func analyticsExportJSON() -> Data { Data(AnalyticsExport.json(store: AnalyticsStore.shared).utf8) }
    static func analyticsExportCSV() -> Data { Data(AnalyticsExport.csv(store: AnalyticsStore.shared).utf8) }
    static func analyticsDeleteWords() { AnalyticsStore.shared.deleteWordLevel() }
    static func analyticsDeleteAll() { AnalyticsSettings.deleteAll() }

    /// A dictionary lookup counted by analytics (only when it is on and word-level). Kotlin: AnalyticsCollector.lookup.
    static func recordAnalyticsLookup(_ term: String) {
        guard AnalyticsSettings.isOn() else { return }
        AnalyticsCollector.shared.lookup(term: term, kind: "dict-app")
    }

    /// Speed test / game result. Kotlin: AnalyticsCollector.testResult (only when analytics is on).
    static func reportTestResult(kind: String, netWpm: Double, grossWpm: Double, accuracy: Double, seconds: Double, extra: Int64) {
        guard AnalyticsSettings.isOn() else { return }
        AnalyticsCollector.shared.testResult(kind: kind, wpm: netWpm, gross: grossWpm, accuracy: accuracy, seconds: seconds, extra: extra)
    }
}

// MARK: - Extensions

extension SectionsData {
    private static var ext: ExtensionStore { ExtensionStore.shared }

    static var extensionsSafeMode: Bool { ext.safeMode }
    static func setExtensionsSafeMode(_ on: Bool) { ext.setSafeMode(on) }

    static func extensions() -> [ExtensionRow] { ext.list().map(row) }
    static func extensionRow(_ id: String) -> ExtensionRow? { ext.get(id).map(row) }

    private static func row(_ x: InstalledExtension) -> ExtensionRow {
        let m = x.manifest
        let cfg = ext.config(x.record.id)
        let options = m.config.map { f in
            ExtensionRow.Option(key: f.key, type: f.type.wire, label: f.label, value: cfg[f.key] ?? f.defaultValue ?? "",
                                choices: f.choices.map { ExtensionRow.Choice(value: $0.value, label: $0.label) }, min: f.min, max: f.max, maxLength: f.maxLength)
        }
        let pages: [ExtensionRow.Page] = m.actions.compactMap {
            if case .launchPage(let id, let label, _, let page) = $0 { return .init(id: id, label: label, page: page) }
            return nil
        }
        var contributes: [String] = []
        if !m.toolsTabs.isEmpty { contributes.append("\(m.toolsTabs.count) tools tab\(m.toolsTabs.count == 1 ? "" : "s")") }
        if !m.actions.isEmpty { contributes.append("\(m.actions.count) action\(m.actions.count == 1 ? "" : "s")") }
        if !m.themes.isEmpty { contributes.append("\(m.themes.count) theme\(m.themes.count == 1 ? "" : "s")") }
        if !m.suggestionSurfaces.isEmpty { contributes.append("suggestions") }
        let locale = Locale.current.identifier
        return ExtensionRow(id: x.record.id, name: m.displayName(locale), version: m.version, author: m.author,
                            description: m.displayDescription(locale), homepage: m.homepage, status: x.record.status,
                            source: x.record.source.wire, enabled: x.record.enabled, disabledReason: x.record.disabledReason,
                            permissions: x.record.permissions, options: options, pages: pages, contributes: contributes)
    }

    static func setExtensionEnabled(_ id: String, _ on: Bool) { ext.setEnabled(id, on: on) }
    static func uninstallExtension(_ id: String) { ext.uninstall(id) }
    static func setExtensionOption(_ id: String, key: String, value: String?) -> Bool { ext.setConfig(id, key: key, value: value) }

    /// Plain words for a permission. Kotlin: ExtensionsActivity.permissionText.
    static func permissionText(_ p: String) -> String {
        switch p {
        case "typed:read": return "Read the text you type into the field when you run one of its actions"
        case "clipboard": return "Read and write the clipboard when you tap something in it"
        case "notes:write": return "Create notes"
        case "folder:write": return "Save files into a folder you pick"
        case "suggestions:surface": return "Show suggestions in the suggestion strip"
        default:
            if p.hasPrefix("net:") { return "Connect to \(p.dropFirst(4))" }
            if p.hasPrefix("uri:") { return "Open \(p.dropFirst(4)): links" }
            return p
        }
    }

    /// Checks a .cpx package before the confirm sheet. Kotlin: ExtensionPackage.read + ExtensionsActivity.confirmInstall.
    static func checkPackage(_ data: Data, source: ExtSource = .sideload, status: String = "sideloaded") -> Result<PendingInstall, ExtensionInstallError> {
        switch ExtensionPackage.read([UInt8](data)) {
        case .rejected(let issues):
            return .failure(.message(issues.first.map { "\($0.path): \($0.message)" } ?? "That is not a Clackpad extension."))
        case .ok(let pkg):
            return .success(pending(pkg, source: source, status: status))
        }
    }

    private static func pending(_ pkg: ExtensionPackage, source: ExtSource, status: String) -> PendingInstall {
        let m = pkg.manifest
        return PendingInstall(id: m.id, name: m.name, version: m.version, author: m.author, permissions: m.permissions,
                              sizeBytes: pkg.sizeBytes, sha256: pkg.sha256, status: status,
                              sideloaded: source == .sideload, replacing: ext.get(m.id)?.record.version,
                              package: pkg, source: source)
    }

    static func install(_ p: PendingInstall) -> Result<String, ExtensionInstallError> {
        switch ext.install(p.package, source: p.source, status: p.status) {
        case .installed(let id, _, _): return .success(id)
        case .failed(let reason): return .failure(.message(reason))
        }
    }

    static var catalogURL: String { ext.catalogUrl() }

    /// The opt-in catalog fetch (network; call off the main thread). Kotlin: CatalogClient.fetch.
    static func fetchCatalog() async -> Result<[CatalogRow], ExtensionInstallError> {
        let installed = Dictionary(ext.list().map { ($0.record.id, $0.record.version) }, uniquingKeysWith: { a, _ in a })
        switch await CatalogClient.shared.fetch(ext.catalogUrl()) {
        case .ok(let entries, _):
            lastCatalog = entries
            return .success(entries.map { e in
                let have = installed[e.id]
                return CatalogRow(id: e.id, name: e.name, version: e.version, author: e.author, description: e.description,
                                  permissions: e.permissions, status: CatalogClient.effectiveStatus(ext.catalogUrl(), e.status),
                                  category: e.category, tags: e.tags, sizeBytes: e.sizeBytes, sha256: e.sha256, homepage: e.homepage,
                                  installedVersion: have, hasUpdate: have.map { CatalogClient.isNewer(e.version, $0) } ?? false)
            })
        case .offline: return .failure(.message("You're offline."))
        default: return .failure(.message("The catalog is unavailable right now."))
        }
    }

    /// Downloads a catalog package (sha-256 checked) or a pasted https link. Kotlin: CatalogClient.download / downloadLink.
    /// Entries from the last successful catalog fetch; a catalog install downloads one of these.
    nonisolated(unsafe) private static var lastCatalog: [CatalogEntry] = []

    static func download(catalog id: String) async -> Result<PendingInstall, ExtensionInstallError> {
        guard let entry = lastCatalog.first(where: { $0.id == id }) else {
            return .failure(.message("Refresh the catalog and try again."))
        }
        let status = CatalogClient.effectiveStatus(ext.catalogUrl(), entry.status)
        return downloaded(await CatalogClient.shared.download(entry), source: .catalog, status: status)
    }

    static func download(link: String) async -> Result<PendingInstall, ExtensionInstallError> {
        guard let u = URL(string: link.trimmingCharacters(in: .whitespacesAndNewlines)), u.scheme == "https" else {
            return .failure(.message("Paste an https:// link to a .cpx file."))
        }
        return downloaded(await CatalogClient.shared.downloadLink(u.absoluteString), source: .url, status: "sideloaded")
    }

    private static func downloaded(_ r: DownloadResult, source: ExtSource, status: String) -> Result<PendingInstall, ExtensionInstallError> {
        switch r {
        case .ok(let pkg):
            return .success(pending(pkg, source: source, status: status))
        case .hashMismatch: return .failure(.message("The download did not match the catalog's checksum."))
        case .entryMismatch: return .failure(.message("The package is not the one the catalog lists."))
        case .rejected(let issues): return .failure(.message(issues.first?.message ?? "That package was rejected."))
        case .failed: return .failure(.message("Download failed."))
        }
    }

    // Extension pages (ExtensionPageView).

    static func extensionPageContext(id: String, page: String) -> ExtensionPageContext? {
        guard let x = ext.get(id), x.record.enabled, !ext.safeMode else { return nil }
        let title = x.manifest.actions.compactMap { a -> String? in
            if case .launchPage(_, let label, _, let p) = a, p == page { return label }
            return nil
        }.first ?? x.manifest.name
        let perms = Set(x.record.permissions)
        return ExtensionPageContext(extId: id, page: page, title: title, dir: x.dir, permissions: perms) { toast in
            ExtensionPageBridge.Hooks(
                currentConfig: { ext.config(id) },
                setConfig: { k, v in ext.setConfig(id, key: k, value: v) },
                fieldType: { k in x.manifest.field(k)?.type.wire },
                runAction: { action, params in runPageAction(extId: id, actionId: action, params: params) },
                createNote: { title, body in noteCreate(body.isEmpty ? "# \(title)\n" : "# \(title)\n\n\(body)") != nil },
                clipboardRead: { UIPasteboard.general.string },
                clipboardWrite: { s in UIPasteboard.general.string = s; return true },
                toast: toast,
                fetch: { url, hosts, done in PageFetcher(hosts: hosts).get(url, done: done) },
                onOutcome: { ok, reason in if ok { ext.recordSuccess(id) } else { ext.recordFailure(id, reason: reason) } }
            )
        }
    }

    static func recordExtensionFailure(id: String, reason: String) { ext.recordFailure(id, reason: reason) }

    /// An action run from an extension page: an explicit tap, but with no typed text or selection (a page never
    /// sees the field). Returns nil on success, else the refusal text. Kotlin: ExtensionPageActivity runAction.
    static func runPageAction(extId: String, actionId: String, params: [String: String]) -> String? {
        ExtensionRegistry.refreshIfChanged()
        guard let live = ExtensionRegistry.live(extId) else { return "This extension is off." }
        switch ActionRunner(env: PageActionEnv.shared).run(live, actionId: actionId, params: params, gesture: .NONE) {
        case .done: return nil
        case .failed: return "That action did not work."
        case .refused(let why):
            switch why {
            case .NO_PERMISSION: return "This extension does not have permission for that."
            case .UNKNOWN_ACTION: return "This extension has no action called \(actionId)."
            case .PRIVATE_FIELD, .NOTHING_TYPED: return "That action needs typed text, which a page cannot read."
            case .NO_FOLDER: return "Pick a folder for this extension first."
            case .BAD_URI: return "That link is not allowed."
            case .TOO_LONG: return "That is too long."
            }
        }
    }
}


/// Side effects for actions run from an extension page inside the app (not the keyboard: there is no field
/// to insert into, so `insertText` copies instead).
final class PageActionEnv: ExtActionEnv {
    static let shared = PageActionEnv()
    func clipboardText() -> String? { UIPasteboard.general.string }
    func insertText(_ text: String) -> Bool { UIPasteboard.general.string = text; return true }
    func openUri(_ uri: String) -> Bool {
        guard let u = URL(string: uri) else { return false }
        DispatchQueue.main.async { UIApplication.shared.open(u) }
        return true
    }
    func saveToFolder(_ folderValue: String, fileName: String, content: String, append: Bool) -> Bool {
        ExtensionFolderWriter.write(folderValue: folderValue, fileName: fileName, content: content, append: append)
    }
    func share(_ text: String, subject: String) -> Bool { UIPasteboard.general.string = text; return true }
    func copy(_ text: String) -> Bool { UIPasteboard.general.string = text; return true }
    func launchPage(extId: String, page: String) -> Bool {
        // Opens the extension's detail screen, which lists its pages.
        guard let u = URL(string: "clackpad://extensions?id=\(extId)") else { return false }
        DispatchQueue.main.async { UIApplication.shared.open(u) }
        return true
    }
}
