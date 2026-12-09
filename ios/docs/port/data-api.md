# data — public API (ClackpadCore/{Notes,Dictionary,Analytics,Extensions,Suite,Backup})

Owner: data agent. Foundation-only, tested on Linux (`Tests/ClackpadCoreTests/Data/`).
Every type names its Kotlin source in its doc comment. Times are epoch **milliseconds as
`Int64`** (Android `Long`). Text offsets in `NoteText.Mark` are UTF-16 (NSString) offsets.
This file is current as of the end of the data port.

## Shared utilities

```swift
enum DJValue { null, bool, int(Int64), double, string, array([DJValue]), object(DJObject) } // org.json-like
struct DJObject  // ordered; optString/optInt/optLong/optDouble/optBoolean/optObject/optArray, put(_:_:)
enum DJParser { parse(_ String|Data) throws -> DJValue; object(_:) throws -> DJObject; array(_:) }
enum DJWriter { write(_ v: DJValue|DJObject, indent: Int = 0) -> String }  // indent>0 = org.json toString(n)
enum DataCRC32, DataSHA256 { hex(_ bytes) }, DataInflate { inflate(_:limit:) }
struct DataZipReader(Data) { entries: [DataZipEntry]; read(_ e, limit:) throws -> [UInt8] }
enum DataZipWriter { stored(_ files: [(path, bytes)]) -> Data }   // deterministic, Android-identical
struct DataJavaRandom(seed:)  // java.util.Random
struct DataRect(l, t, r, b)
enum DataClock { nowMs(), floorDiv, floorMod }
```

## Notes / Jotpad (Notes/)

```swift
struct Note { id, body, created: Int64, modified: Int64, meta: [String: String]
              title, displayTitle, source, from, tags, links, snippet }
enum NoteFormat { ext, keyTitle/keySource/keyFrom, idFor(_:body:titleHint:), slug, createdFromId,
                  serialize(_:meta:order:), parse(_:) -> (meta, order, body) }
enum NoteText { title, titleKey, links, tags, snippet(_:max:), marks(_:) -> [Mark] }
enum NoteDays { group(_:now:zone:locale:) -> [Group(label, notes)], dayNumber, stamp }

final class NoteStore {
    static var shared: NoteStore          // AppGroup.directory(.notes); recovers temps + purges trash on first use
    init(dir: URL, clock: @escaping () -> Int64 = DataClock.nowMs)
    func list() -> [Note]                 // newest first
    func get(_ id) -> Note?;  func load(_ id) -> Note?   // same
    func create(_ body, meta:, metaOrder:, createdAt:, modifiedAt:) throws -> Note?  // nil = over 2 MiB
    func update(_ id, body:, meta: nil) throws -> Note?
    func save(id: String? = nil, body:, meta: nil) throws -> Note?   // update-or-create
    func delete(_ id) -> Note?            // to .trash (7 days); keep the result for undo
    func restore(_ note) -> Note?; peekTrash(_:); restoreFromTrash(_:); purgeTrash(maxAgeMs:)
    func search(_ query, notes: [Note]? = nil) -> [Note]   // all terms; "#tag" = tag prefix
    func loadCanvas() -> CanvasState; saveCanvas(_:)
    var changeStamp: Int64; func recover() -> Int
}

// Board (NoteCanvas.kt)
enum CardStyle { postit, page }  enum BoardBg { dark, paper, grid, dots }
struct CanvasCard, CanvasConfig, CanvasCamera, CanvasState
enum CanvasPalette { cream, white, postit, all, inks, hex, parseHex, luminance, autoInk }
enum CanvasMath { clampZoom, toWorldX/Y, toScreenX/Y, hitTest, zoomAbout, fitAll, visibleWorld,
                  isVisible, autoPlace, cardAt, moved, frontZ, tilt, nudge }
enum CanvasLinks { compute(_ notes) -> [CanvasLink] }
enum CanvasJson { write(_:) -> String; parse(_:) -> CanvasState? }
enum CanvasReconcile { apply(_ state, _ notes, pendingAt: (Float, Float)?) -> (CanvasState, Bool) }

// Graph (NoteGraph.kt)
protocol WordGraphFeed { nodesTsv, edgesTsv, wordsTsv, glossShard(_ letter: Character) }
final class NoteIndex(_ notes) { note(_:), resolve(_ title), outgoing(_ note) -> [Target], incoming(_:) }
final class NoteGraph { static build(_ notes); nodes; edges; node(_:); nodeForNote(_:); nodeByLabel(_:) }
final class NotesGraphData: WordGraphFeed { init(_ graph) }

// Export / import
enum NoteExport { Format { obsidian, logseq, markdown }; ExportFile(path, bytes/text);
                  export(_:_:canvas:), sanitizeName, assignNames, convertLinks, obsidian, logseq,
                  markdown, jsonCanvas, logseqBlocks, zip(_ files) -> Data, isoUtc }
enum NoteExportIo { files(_ format, store:), zipName, shareFile(_:_:) -> URL?, writeTree(_ root, _ files) -> Int,
                    importZip(_ data, store:) -> ImportResult, importTree(_ root URL, store:) }
enum NoteImport { Result { ok(String), refused(String) }; decode(_ bytes), read(_ url), isTextLike(_:_:),
                  titleFor, exportName, pickerContentTypes }
enum NoteImporter { Outcome { imported(Note, existing:), refused(String) };
                    importURL(_ url, mime:, store:), importText(_:store:), writeBack(_ url, _ text) -> String? }
enum NoteVaultImport { parseMarkdown(_ path, _ text) -> Parsed, parseDate, isNoteFile, stem,
                       readZip(_ data) throws -> [Entry], importAll(_ store, _ entries) -> Summary }
struct LinkChip; enum LinkChips { build(_ index, _ note) }; final class ChangeGate { changed(_ stamp) }

// Jot (JotCapture.kt, JotStripMath.kt)
enum JotOutcome { saved(noteId:title:cleared:), empty, blocked, failed, unavailable }
enum JotCapture { prefClearField = "jot_clear_field", fieldReadMax, jotBufferMax,
                  blocked(privateMode:neverLearnField:sensitiveField:), blocked(_ field: FieldInfo, ...),
                  pickText(selected:before:after:), normalize, confirmTitle(_:max:),
                  capture(selected:before:after:field:privateMode:neverLearnField:clearField:store:) -> JotOutcome }
enum JotStripMath { layout(_ labels, band: DataRect, duPerDp:, textW:) -> Layout; hitBox; isPrimary }
```

Privacy: `JotCapture.capture` returns `.blocked` (and writes nothing) for `FieldInfo.isPrivate`.

## Dictionary (Dictionary/)

```swift
final class DefineLookup(resources: Resources = .shared)
    lookup(_ word) -> DefineEntry?; lookup(_:lang:); query(_:lang:epoch:) -> Query
    lookupAsync(_:lang:epoch:callback:); didYouMean(_:) -> [String]
    record(_:lang:wordbook:), recordAsync, worthRecording(_:lang:)
    static lastWordToken, swapPlan(_:expect:synonym:), osaDistance, didYouMeanCandidates,
           posName, groupByPos, displayHeadword, fromLine
enum DefineMath, DictText                                   // pure helpers
struct DefineSense, DefineEntry; final class Dict, DictShardIndex, MultiLangDict (english = "en")
enum FsrsParams; enum Grade { again, hard, good, easy }; enum CardState; struct FsrsCard
final class Fsrs(parameters:desiredRetention:...)  retrievability, review(_:_:_:fuzz:), projectedIntervalMs
final class Wordbook  // JSON store (Android: SQLite)
    static shared; init(dir:prefs:clock:...)
    keys wordbook_new_limit (20) / wordbook_review_limit (200); capacity 20_000
    recordLookup(_:lang:), find, removeWord, clear, size, learnedCount, loadEntries, rows
    dueEntries(now:), dueCount, nextDue, dueIgnoringLimits, grade(_:_:now:) -> FsrsCard?,
    projections, projectionsFor, markResult(_:correct:), takeRecoveryNotice()
enum WordOfDay { pick(epochDay:resources:) -> DefineEntry? }
enum LangTiles, DictLangTiles, LangGlyphData, DriftModel, WordRainMath; final class DriftEngagement
```

## Analytics (Analytics/)

```swift
enum AnalyticsSettings   // prefs analytics_* (Android keys/defaults): isOn/setOn, wordLevel, useWords,
                         // consentSeen, hideCommon, rangeDays, deleteAll(_:store:)
enum AnalyticsKeys; struct AnalyticsRow, AnalyticsTestRow; final class AnalyticsBatch
final class AnalyticsStore   // JSON day-bucket store (Android: SQLite)
    static shared; init(dir:prefs:clock:zone:); static dayOf(_:tz:)
    write(_ batch) -> Bool, deleteAll, deleteWordLevel, sum, daily, top, topWords, bySub,
    dailyForSubs, tests(limit:kind:), rows, rowCount, dayRange, isEmpty, sizeBytes, takeRecoveryNotice
final class AnalyticsCollector
    static shared; static validWord; refreshConfig(discardPending:)
    onFieldStart(pkg:blocked:restarting:)  // blocked == FieldInfo.isPrivate etc. -> nothing recorded
    onKeyboardHidden, onKey(nowUptimeMs:), onBackspace, wordTyped, wordReverted, spellingFix,
    correctionApplied/Reverted, suggestionTaken, lookup(term:kind:fromApp:), used, emoji, snippet,
    testResult(...), flushAsync, flushBlocking, discardPending, pendingCount
enum CommonWords, AnalyticsBoost (matches, topWords, vocabularyHint, reload)
enum AnalyticsReport { build(store:...) -> AnalyticsSnapshot, streak, mistakeStats, userWords, ... }
enum AnalyticsInsights (recurringLookups, dismiss/snooze/visible, addToMyWords, saveAsNote)
enum AnalyticsText (captions), AnalyticsLang, WpmMath
enum AnalyticsExport { toJson, json(store:prefs:...), csv(...), *Csv, parseCsv, fileName }
final class AnalyticsWordGraph, AnalyticsGraphData   // graph data only, no renderer
```

## Extensions & themes (Extensions/)

```swift
enum ExtensionLimits, ExtPerm; struct ExtIssue, ConfigField, ToolsTabSpec, SuggestionSurfaceSpec ...
enum ActionSpec; struct ExtensionManifest; enum ExtensionManifestParser; enum ExtTemplate
final class ExtensionPackage (.cpx); enum PackageResult { ok(ExtensionPackage), rejected([ExtIssue]) }
enum ExtensionPackageReader { read(_ bytes, hostVersion:) -> PackageResult; nameProblem }
final class ExtensionStore     // folder per extension + registry JSON
    static shared (AppGroup .extensions + Prefs.shared, recovers once)
    init(root:prefs:releaseGrant:hostVersion:clock:)
    install(_:source:status:) -> InstallOutcome { installed(id:replacedVersion:keptEnabled:), failed }
    list, get, setEnabled(_:on:), uninstall, safeMode/setSafeMode, recordFailure(_:reason:)
    (FAILURE_LIMIT 5), disableForCrash, recordSuccess, config, setConfig(_:key:value:) -> Bool,
    catalogUrl/setCatalogUrl, snapshotPath, addListener
enum ExtensionRegistry    // static (NOT .shared): attach(root), setSource, refreshIfChanged,
    toolsTabs, actions, suggestionSurfaces, themes, enabled, safeMode, isEmpty, tab, live,
    action, surfaceFor, generation; nested TabEntry (navId "ext:<id>:<tab>"), ActionEntry, ...
enum ExtensionThemes { sync(root:) }
protocol ExtActionEnv (clipboardText, insertText, openUri, saveToFolder, share, copy, launchPage,
    openSettings, nowMillis, timeZone)
final class ActionRunner(env:) { run(_:actionId:params:gesture:) -> ActionResult { done, refused, failed } }
enum ExtTemplateEngine, ExtensionFolderWriter
protocol ExtTransport; final class ExtensionHttp (URLSession, https only, 3 redirects, byte cap)
final class CatalogClient(transport:isOnline:hostVersion:)   // static shared
    fetch() -> CatalogResult { ok(entries, skipped:), offline, unavailable }
    download(_ entry: CatalogEntry) -> DownloadResult { ok(pkg), hashMismatch, entryMismatch,
    failed(kind), rejected(issues) }; downloadLink; async overloads; static isNewer, effectiveStatus
enum CatalogBrowse { CATEGORIES, visible(_:query:category:hasUpdate:), humanSize, ... }
enum AccentInk; struct ThemePack; enum ThemeParser, ThemeDtcg, ThemeColor, ThemeLimits
enum ThemeRegistry { register, unregister, unregisterOwner, get, all, DEFAULT_ID }
final class ThemeStore(dir:) { install(_:source:owner:) -> ThemeInstallResult, ACTIVE_KEY "theme_active" }
enum ThemeApply { overrides(_ prefs:, themesDir:, extensionsRoot:) }
```

The network is touched only by `CatalogClient`/`ExtensionHttp`, and only when the user opens
the opt-in catalog.

## Suite / About (Suite/)

```swift
enum HouseBrand; enum PlayState; struct SuitePlay, SuiteAgeRating, SuiteGroup, SuiteApp (isSelf, monogram)
struct Suite { appsIn(_ group) }
enum SuiteData { load(_ resources: Resources = .shared) throws -> Suite; parse(_:) throws }
enum StoreState, StoreBadge; enum StoreBadges { resolve(...) }
enum LicenceGroup: CaseIterable { title }; struct LicenceComponent
enum LicenceCatalog { all (21), inGroup(_:), fullText(_:resources:) -> String? }
```

## Backup (Backup/)

```swift
enum PrefTypes { TABLE (236 keys -> type), RANGES (26) }    // generated from PrefTypes.kt
enum SettingsBackup
    exportJSON(prefs: Prefs, skipKeys: Set<String> = []) -> Data   // sorted, indent 2
    importJSON(_ data: Data, into: Prefs) throws -> BackupImportReport(applied, wrongType, refused, sanitized)
    NON_PORTABLE, BOOKKEEPING (cfg_hist_*), DEVICE_ONLY_PREFIXES (analytics_, safe_mode_, db_recovered_)
    exportVernacular, extractLearnedWords, mergeVernacular
enum PrefSanitizer { sanitize(_ prefs:, table:, ranges:) -> Int }
enum CrashRedactor { MASK, MAX_LINE 200, secretsFrom, redact }
enum CrashLoopGuard { THRESHOLD 3, GAP_MS 60_000, FRESH_MS 600_000, isLoop }
enum SafeMode { applyIfLooping(_:store:now:times:), apply, lastResult, noticeDue, markNoticeSeen, undo }
```
