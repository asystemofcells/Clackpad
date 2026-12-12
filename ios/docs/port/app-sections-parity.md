# app-sections — parity log

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Notes list grouped by day, search, `#tag` search | NotesActivity.kt | ported | `NotesHomeView`; NoteDays groups, NoteStore.search |
| Long-press delete + Undo (7 s) | NotesActivity.kt | ported | context menu delete, snack bar Undo restores from trash |
| List / Canvas / Graph switch, remembered | NotesActivity.kt (`notes_view`, `notes_view_base`) | ported | same pref keys |
| New note, open .txt/.md | NotesActivity.kt, NoteImporter.kt | ported | `fileImporter` + NoteImporter.importURL inside the security scope |
| Open .txt/.md from Files / other apps | NotesActivity ACTION_VIEW | adapted | `SectionRoute.parse(fileURL)` imports a copy; needs CFBundleDocumentTypes (lead). |
| Save back to the opened file | NoteEditorActivity.kt (Save back) | impossible | iOS grants write access to a picked file only for that session (security scope); a later edit cannot write back without a persistent bookmark of an "open in place" document. Imported copy is edited instead. |
| Export Obsidian / Logseq / Markdown as zip, to folder, share | NotesActivity.kt, NoteExport.kt | adapted | `fileExporter` (save zip), folder picker + NoteExportIo.writeTree, share sheet. SAF tree URIs → security-scoped folder URL (iOS rule: document picker). |
| Import zip / folder (vault) | NoteVaultImport.kt | ported | NoteExportIo.importZip / importTree |
| Editor autosave (800 ms), never creates an empty note | NoteEditorActivity.kt | ported | `NoteEditorModel` |
| `[[link]]` / `#tag` tinting | NoteEditorActivity.kt | ported | UITextView, NoteText.marks UTF-16 ranges, attribute-only restyle (keeps undo, skips IME marked text) |
| Links strip → outgoing / ← incoming | NoteEditorActivity.kt / LinkChips | ported | NoteIndex.outgoing/incoming; unwritten target is created on tap |
| Monospace toggle | NoteEditorActivity.kt (`notes_mono`) | ported | |
| Split selection into new note (`[[Title]]` left, `from` meta) | NoteEditorActivity.kt | ported | |
| Share / Export .md | NoteEditorActivity.kt | ported | share sheet with a temp `.md` (NoteImport.exportName) |
| Delete from editor → Undo in list | NoteEditorActivity.kt | ported | |
| Canvas board: pan, pinch zoom, drag cards, tap open, long-press add here | NoteCanvasView.kt | ported | SwiftUI Canvas over CanvasState/CanvasMath/CanvasReconcile; long-press = hold > 0.5 s without moving |
| Card colour / size / hide | NoteCanvasView.kt | ported | long-press a card → dialog |
| Board settings (background, page colour + hex, ink, fit all, show hidden) | NoteCanvasSheet.kt | ported | sheet |
| Link / tag lines on the board | NoteCanvasView.kt (CanvasLinks) | ported | |
| Notes graph | NotesGraphActivity.kt + shared graph.html (g6) | adapted | graph.html/g6 come from the `shared-libraries` submodule, not present in the repo → native `WordGraphView` (force layout, search, 1 hop/2 hops/All, panel, Open/Write). |
| Dictionary search (250 ms debounce), did-you-mean, back trail (20) | DictionaryActivity.kt | ported | completions from dict_full_en.txt |
| Entry: headword, from-line, senses by POS (3 + "N more"), examples, chips (syn, ant not tappable, related if syn < 3, max 6) | DictionaryActivity.renderEntry / DictEntryRenderer | ported | |
| Define / Similar modes | DictionaryActivity.kt | ported | segmented control |
| Speak, copy, share | DictionaryActivity.kt | ported | AVSpeechSynthesizer, UIPasteboard, share sheet |
| Word map | DictionaryActivity (Map → graph page) | adapted | same submodule reason → `DictionaryMapView` on WordGraphView (two hops of synonyms, opposites, related) |
| Word of the day card, stats strip, Wordbook list, remove, Clear all | DictionaryActivity.kt | ported | |
| Lookup recorded to Wordbook + analytics (dict-app) + widget refresh | DictionaryActivity / DefineLookup.recordAsync | ported | WidgetCenter.reloadAllTimelines |
| Landing backdrop (drift / matrix / green / off) | DictionaryActivity (`dict_landing_fx`) | ported | `WordDriftBackdrop`, paused under Reduce Motion |
| Other-language tiles and stroke order | DictionaryActivity / MultiLangDict, DictLangTiles.kt, StrokeOrderView.kt | adapted | Screen part done: `DictLangTiles` row (code big, name small, selected tile in the accent, pref `dict_lang`, Wordbook history tap switches the language), lookups through `DefineLookup.query(lang:)`, reading line, per-language source footer and voice, Similar mode / word map English only, `StrokeSection` + `StrokeOrderView` (SwiftUI Canvas: animated per-stroke draw, tap to replay, numbered static diagram under Reduce Motion; `StrokePath` SVG parser in Core, tested). DATA: the `mldict/` pack (bilingual shards and KanjiVG strokes) is not in this repository (it ships from the shared-libraries submodule, same as Android), so `project.yml` bundles `assets/mldict` as an optional folder; with it absent the screen shows "dictionary is not included in this build" and no stroke data. Not verified against real pack data or compiled here |
| Review (FSRS): reveal, Again/Hard/Good/Easy with projected intervals, status label, learn-ahead 20 min, empty / complete / limit messages | ReviewActivity.kt | ported | `ReviewView` |
| Analytics consent / off / paused states | AnalyticsActivity.kt | ported | |
| KPIs, 7/30/90 range | AnalyticsActivity.kt | ported | |
| Tiles: typing, top words, mistakes, lookups, apps, languages, tests (+Test/Game), own words, activity | AnalyticsActivity.kt, AnalyticsCharts.kt | adapted | Swift Charts instead of the analytics-viz WebView kit (kit lives in the missing submodule). Apps tile is usually empty: iOS does not tell a keyboard the host app. |
| Insights: Add to my words / Save as note / Snooze / Dismiss | AnalyticsInsights.kt | ported | |
| Word graph | AnalyticsGraphActivity.kt | adapted | WordGraphView (submodule reason) |
| Switches: count typing, remember words, use frequent words, hide common | AnalyticsSettings.kt | ported | |
| Export JSON / CSV (save or share), delete words, delete all | AnalyticsActivity.kt, AnalyticsExport.kt | ported | fileExporter / share sheet; temp exports purged after 1 h |
| Edit corrections (Mistakes tile) | UserCorrectionsActivity.kt | not here | reached from Analytics > Mistakes and Settings > Typing; belongs to app-settings |
| Extensions list, status chip, enable switch, safe mode | ExtensionsActivity.kt | ported | |
| Install from file / link / catalog, confirm (size, SHA-256, permissions, sideload warning) | ExtensionsActivity.kt, CatalogClient.kt | ported | `.cpx` via document picker; link must be https |
| Detail: permissions, options, pages, homepage, remove | ExtensionsActivity.kt | ported | |
| Catalog browse: search, categories, Install / Update / Installed | ExtensionsActivity.kt, CatalogBrowse.kt | ported | opt-in fetch only when the catalog screen opens |
| Extension pages (sandboxed HTML + `clackpad.*` bridge) | ExtensionPageActivity.kt, ExtensionPageBridge.kt | adapted | WKWebView cannot intercept https → custom scheme `clackpad-ext://ext-<id>.clackpad.local/`; CSP header + meta, content rule list blocks http(s)/ws(s), bridge over WKScriptMessageHandler, gesture gate from a native recognizer, net.fetch native (declared hosts, https, 1 MB). |
| Typing speed test | TypingGameActivity.kt | ported | same prompts and maths; reports `speedtest` |
| Clackpad Culture game | GameActivity.kt + game.html | adapted | synchronous `GameBridge` defined by a document-start user script; the in-page keyboard (keyboard.html) is hidden and the user's selected iOS keyboard drives the game through forwarded key events — an app cannot host its own custom keyboard inside its WebView (iOS rule: third-party keyboards are system extensions). Trackpad lens aiming is lost. |
| Numpad screen | NumpadActivity.kt | not here | it is a keypad settings screen with live preview → app-settings |
| Widgets: Review & word, Word of the day, Due deck, Leitner boxes, Lookup pad | ClackpadWidgets.kt, WidgetModels.kt | ported | WidgetKit, small/medium/large; refresh at next due time; iOS 17 containerBackground |
| Widget sizing breakpoints | WidgetSizing / WidgetBreakpoints | adapted | WidgetKit hands fixed families, so the family is the layout |
| Widget word privacy (hide words, headword filter) | WidgetModels.kt (WidgetPrivacy) | ported | `widget_words_hidden` |
| Widget buttons open app screens | ClackpadWidgets PendingIntents | adapted | `widgetURL` / `Link` with `clackpad://` (iOS rule: widgets only open URLs) |
| Widget refresh after Wordbook changes | ClackpadWidgetProvider.refreshAllAsync | ported (app) | keyboard extension must also reload timelines (controller) |
