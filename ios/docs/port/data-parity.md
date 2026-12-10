# Data parity log

Covers `ClackpadCore/{Notes,Dictionary,Analytics,Extensions,Suite,Backup}` (no UI).
"Ported" means the Swift code follows the Kotlin source and the matching Kotlin unit tests were
ported to XCTest and pass on Linux (`ios/Tests/ClackpadCoreTests/Data/`). Nothing here has been
checked on a device. 358 data tests (30 XCTest classes), all passing with the official
`swift test` command on Swift 6.0.3 / Linux. Pref keys and defaults are the Android ones. Assets are read through
`Resources` (tests use `Resources.forTests()`); nothing was copied into `ios/`.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Note model, formats, text marks, day buckets | Note.kt, NoteText.kt, NoteDays.kt | ported | Text offsets are UTF-16, as on Android. |
| Note storage (list, save, delete, trash, recovery, disk-full handling) | NoteStore.kt | adapted | iOS rule: the keyboard extension and the app share data only through the App Group container. Notes are files in `AppGroup.directory(.notes)`, written atomically. The disk-full test seam is kept. |
| Note links, link chips, graph data | NoteGraph.kt, NoteLinkChips.kt, NotesGraphPage.kt (`WordGraphFeed`) | ported | Data only. The graph renderer belongs to the UI agents. |
| Note canvas model (cards, links, camera, palette, reconcile, JSON) | NoteCanvas.kt | ported | Model and maths only; no drawing. |
| Note export / import (Markdown, zip, vault import) | NoteExport.kt, NoteExportIo.kt, NoteImport.kt, NoteImporter.kt, NoteVaultImport.kt | adapted | iOS rule: there are no `content://` URIs or SAF; the app hands in file URLs from the document picker. Zip output is byte-identical to Android's (stored entries). |
| Jot capture from the keyboard | JotCapture.kt, JotStripMath.kt | ported | `FieldInfo.isPrivate` fields return `.blocked` and nothing is read or written. |
| Dictionary define lookup, did-you-mean, synonym swap | DefineLookup.kt, DefineMath.kt, Dict.kt, DictShardIndex.kt, MultiLangDict.kt, DictMerge.kt | ported | Runs against the real dictionary assets through `Resources.forTests()`. Async lookup uses a dispatch queue in place of Android's worker thread and handler. |
| Dictionary entry text helpers | DictEntryRenderer.kt (companion) | ported | Only the text helpers. The span renderer is UI. |
| Spaced repetition (FSRS, Leitner boxes) | Fsrs.kt | ported | Fuzzing uses `DataJavaRandom` so intervals match Android. |
| Wordbook | Wordbook.kt | adapted | iOS rule: no Room/SQLite in a Foundation-only core, and the extension and app must share it through the App Group. Stored as one JSON file, written atomically. Limits keep `wordbook_new_limit` (20) and `wordbook_review_limit` (200). |
| Database corruption recovery and notice | DbRecovery.kt | adapted | Same rule as above. A corrupt JSON store is moved aside and a one-time notice is raised (`takeRecoveryNotice`). |
| Word of the day | WordOfDay.kt | ported | |
| Language tiles, glyph data, drift, word rain maths | LangTiles.kt, DictLangTiles.kt, LangGlyphData.kt, DriftModel.kt, WordRainMath.kt | ported | Model and layout only; drawing is UI. |
| Analytics settings and consent | AnalyticsSettings.kt | adapted | iOS rule: one shared `Prefs` store in the App Group. Android's separate analytics prefs file becomes `analytics_*` keys in the shared prefs, with the same defaults. |
| Analytics store | AnalyticsStore.kt | adapted | Same rule as the Wordbook: a JSON day-bucket store in place of SQLite. Queries (sum, daily, top, bySub, tests) give the same results. |
| Analytics collector | AnalyticsCollector.kt | adapted | iOS rule: no host package name is exposed to a keyboard extension, so per-app stats get "" unless the controller supplies one. Private fields record nothing. |
| Analytics report, insights, captions, language stats, WPM maths | AnalyticsReport.kt, AnalyticsInsights.kt, WpmMath.kt | ported | |
| Analytics export (JSON, CSV) | AnalyticsExport.kt | ported | |
| Analytics word boost and common words | AnalyticsBoost.kt | ported | |
| Analytics word graph data | AnalyticsGraph.kt | ported | Data only. |
| Analytics visualisation payload and graph page | VizPayload.kt, AnalyticsGraphPage.kt | impossible | iOS rule for this port: the core has no UI and no WebView. These build HTML/JS payloads for a WebView page; the app agent owns the screens. |
| Extension manifest parsing and validation | ExtensionManifest.kt | ported | ExtensionManifestTest ported (26). |
| Extension packages (.cpx) | ExtensionPackage.kt | ported | Zip reading uses the built-in `DataZipReader` and `DataInflate`; no dependency. |
| Extension store (install, replace, enable, uninstall, config, failure limit, safe mode) | ExtensionStore.kt | adapted | iOS rule: App Group storage. Extensions live in `AppGroup.directory(.extensions)`. The registry file and snapshot keep Android's names. |
| Extension folder grants | ExtensionStore.kt, ExtensionActionEnv.kt (`ExtensionFolderWriter`) | adapted | iOS rule: no SAF tree URIs; folders come from the document picker as security-scoped bookmarks. A folder value may be `content://`, `file://` or `bookmark:`; `/sdcard` paths and web URLs are refused as on Android. |
| Extension registry (tools tabs, actions, suggestion surfaces, themes) | ExtensionRegistry.kt | ported | It is a static enum, as the Kotlin `object` was. |
| Extension actions and templates | ExtensionActions.kt | ported | The environment (clipboard, insert, open, share, save) is a protocol for the controller and app to supply. |
| Extension catalog client | CatalogClient.kt, ExtensionHttp.kt | adapted | iOS rule: networking goes through URLSession (no OkHttp/HttpURLConnection). HTTPS only, at most 3 redirects, byte caps kept. The network is used only when the user opens the opt-in catalog. |
| Catalog offline detection | CatalogClient.kt (ConnectivityManager check) | adapted | iOS rule: there is no ConnectivityManager. The app may pass an `isOnline` closure (for example from NWPathMonitor); with none, a no-network transport error is reported as offline. |
| Catalog browse (categories, search, sizes) | CatalogBrowse.kt | ported | |
| Example extensions in the repo | extensions/ (tested by ExampleExtensionsTest) | ported | Read from the repo checkout in tests, not copied. |
| Theme packs, parser, DTCG import, colours, accent ink | ThemePack.kt, ThemeParser.kt, ThemeDtcg.kt, AccentInk.kt | ported | |
| Theme registry, theme store, apply overrides | ThemeRegistry.kt, ThemeStore.kt, ThemeApply.kt | adapted | iOS rule: App Group storage for installed themes. Prefs overrides use the Android keys. |
| Theme render checks (Robolectric screenshot tests) | *RenderTest.kt | impossible | iOS rule for this port: tests run on Linux with no UIKit, and Robolectric does not exist. Only the data parts of those tests were ported. |
| House brand, suite data, store badges | HouseBrand.kt, SuiteData.kt, StoreBadge.kt | ported | Google Play badges are kept as data so the parsed suite matches Android; the app agent decides what to show on iOS (App Store rules). |
| Licence catalog and full texts | LicenceCatalog.kt | ported | 21 components. `vendor/g6-LICENSE.txt` is not in this checkout, so its full text returns nil and the test skips it. Before release, add the file or the About screen will show no G6 text. |
| Settings backup export and import | SettingsActivity.kt (`configJson`, `applyConfigJsonText`) | ported | `exportJSON(prefs:)` / `importJSON(_:into:)`. Values of the wrong type are skipped, control characters stripped, size caps kept. Device-only keys (`analytics_`, `safe_mode_`, `db_recovered_`) and bookkeeping keys are not exported. |
| Pref types table and ranges | PrefTypes.kt | ported | Generated from the Kotlin table (236 keys, 26 ranges). |
| Pref sanitizer | PrefSanitizer.kt, NumpadOptions.kt | ported | Repairs `user_corrections` (Lexicon), `keymap_v1` (Layout), `numpad_options` (canonical JSON, known keys and values only, custom glow upper-cased) and an unknown `numpad_scope` (dropped). The numpad-options model (`NumpadOptions`, Backup/NumpadOptions.swift) was missing and is added here with NumpadOptionsTest ported (JSONSerialization instead of org.json: a lenient org.json-only quirk such as single-quoted keys would be rejected here and fall back to defaults). |
| Vernacular / learned-words backup | SettingsActivity.kt | ported | |
| Crash report redaction | CrashRedactor.kt | adapted | iOS rule: app paths are container paths, not `/data/...`. A regex for iOS app, app-group and extension containers was added; all Android shapes are kept. |
| Crash-loop guard and safe mode | CrashLoopGuard.kt | adapted | iOS rule: one shared `Prefs` store. Android's `clackpad_safe_mode` prefs file becomes `safe_mode_*` keys. `GAP_MS` (60 s) comes from the crash-recovery module, which is not in this repository; the value is the one the tests pin. |
| Crash history storage and crash attribution | crash-recovery module, CrashAttribution.kt | impossible | Not in this repository, and on iOS crash capture is the app agent's job (no global uncaught-exception handler in a keyboard extension). `SafeMode.applyIfLooping` takes the crash times as input. |
| Farewell policy, language guess | FarewellPolicy.kt, LangGuess.kt | ported | Ported by other agents, not in data directories. |
