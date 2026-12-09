# Clackpad iOS full port: working guide

Goal: bring the iOS app to feature parity with the Android app (`clackpad/`, ~116k lines of
Kotlin, spec in `clackpad/FEATURES.md`), everything iOS allows. Where iOS forbids a feature,
build the nearest honest equivalent and record it in `ios/docs/PARITY.md` (see "Parity log").

## Architecture

```
ios/
  Package.swift
  Sources/ClackpadCore/   Foundation only. Builds + tests on Linux. All logic lives here.
    Contracts/            (shared, owned by the lead) Prefs, AppGroup, Resources, FieldInfo,
                          EngineHost/EditOp, BoardEvent/BoardState, ToolsHost
    Typing/  Lexicon/     typing engine, autocorrect, n-gram, glide, vernacular   [typing]
    Notes/ Dictionary/ Analytics/ Extensions/ Suite/ Backup/                      [data]
    Layout/               geometry + gesture maths for the board                  [board]
    Tools/                clipboard store, transforms, pwgen, macros, symbols,
                          emoji, gif/sticker stores                               [tools]
  Sources/ClackpadKit/    UIKit/SwiftUI shared by extension + app. Every file is
                          wrapped in `#if canImport(UIKit)` ... `#endif`.
    Contracts/            (lead) BoardSurface, ToolsTab, ToolsTabRegistry
    Board/                ClackpadBoardView + painters, trackpad, strip, chin, fx  [board]
    Tools/                ToolsPanelView + every tab                              [tools]
    Controller/ Services/ KeyboardController, root view, haptics, sound, speech,
                          AI + translation routing, pasteboard watcher            [controller]
  KeyboardExtension/      KeyboardViewController (thin: builds KeyboardController) [controller]
  App/                    SwiftUI container app
    (root, Settings/, Onboarding/, Pro/, About/)                                   [app-settings]
    Sections/ (Notes, Dictionary, Analytics, Extensions, Games)                    [app-sections]
  Widgets/                WidgetKit extension                                     [app-sections]
  Tests/ClackpadCoreTests/<Area>/                                                  [each owner]
```

Assets are the Android ones, referenced in place by `project.yml`
(`clackpad/app/src/main/assets/...`). Load them through `Resources.shared.text("defs/a.txt")`;
in tests use `Resources.forTests()`. Never copy assets into `ios/`.

## Ownership (write ONLY inside your own paths)

| Agent | Owns |
|---|---|
| typing | `Sources/ClackpadCore/Typing/`, `Sources/ClackpadCore/Lexicon/`, the old top-level `Sources/ClackpadCore/*.swift` (move them into Typing/), `Tests/ClackpadCoreTests/Typing/` and the existing top-level test files |
| data | `Sources/ClackpadCore/{Notes,Dictionary,Analytics,Extensions,Suite,Backup}/`, `Tests/ClackpadCoreTests/Data/` |
| board | `Sources/ClackpadCore/Layout/`, `Sources/ClackpadKit/Board/`, `Tests/ClackpadCoreTests/Layout/` |
| tools | `Sources/ClackpadCore/Tools/`, `Sources/ClackpadKit/Tools/`, `Tests/ClackpadCoreTests/Tools/` |
| controller | `Sources/ClackpadKit/Controller/`, `Sources/ClackpadKit/Services/`, `KeyboardExtension/` |
| app-settings | `App/` except `App/Sections/` |
| app-sections | `App/Sections/`, `Widgets/` |
| lead | `Contracts/`, `Package.swift`, `project.yml`, CI, READMEs, `docs/PARITY.md` merge |

If you need a change in a file you do not own (a contract, Package.swift), do not edit it:
write the request in your final report. If you need an API another agent owns, read their
files (shared working tree, they appear as they write them) and their API note
`ios/docs/port/<agent>-api.md`. Code against the names fixed below even before they exist.

## Cross-area API names (fixed; owners must provide exactly these)

typing:
- `final class NativeTypingEngine` — `init(resources: Resources, host: EngineHost)`,
  `applyPrefs(_ p: Prefs)`, `onFieldStart(_ field: FieldInfo)`, `onCaretMovedExternally()`,
  `onChar(_ ch: String)` (the full key path incl. autocap, auto-pair, calc, snippets),
  `onBackspace()`, `onSpace()`, `onEnter()` (list continue / auto-indent / calc), `onGlide(points:keyCenters:)`,
  `onSuggestionPicked(word:replacing:)`, `onPendingChoiceTap(keepTyped:)`, `toggleVernPauseHere() -> Bool`,
  `applyLangSwitch(_ lang2: String)`, `shouldAutoCap() -> Bool`. Names may gain parameters; keep these entry points.
- `VernacularStore` (learned words: list, forget, forgetAll, export JSON, merge-import), `UserCorrections`.
data:
- `NoteStore.shared` (list/load/save/delete/search, Markdown files in `AppGroup.directory(.notes)`), `JotCapture`.
- `DefineLookup(resources:)` → `lookup(_ word: String) -> DefineEntry?` (WordNet shards in `defs/`).
- `Wordbook.shared`, `Fsrs`, `WordOfDay`.
- `AnalyticsStore.shared`, `AnalyticsCollector.shared` (`wordTyped`, `correctionApplied`, `correctionReverted`, `lookup`, `sessionKeystrokes`...).
- `ExtensionRegistry.shared`, `ExtensionPackage` (.cpx), `ThemeRegistry`.
- `SettingsBackup.exportJSON(prefs:) -> Data`, `SettingsBackup.importJSON(_:into:) throws` (Android `.clackpad.json` compatible).
- `SuiteData`, `LicenceCatalog`.
board:
- `public final class ClackpadBoardView: UIView, BoardSurface` with `public init()`.
- `SkinPalette` / colourway tables usable by the app's settings pickers.
tools:
- `public final class ToolsPanelView: UIView` — `init(host: ToolsHost, prefs: Prefs)`, `open(tab: String)`,
  `var onClose: (() -> Void)?`, `registerBuiltInTabs()` (static).
- `ClipStore.shared` (`record(text:)`, list, pin, delete, clear), `MacroStore.shared`, `GifStore.shared`,
  `StickerStore.shared`, `TextTransforms`, `PasswordGen`.
controller:
- `public final class KeyboardController` (owns board, tools panel, engine; implements EngineHost + ToolsHost).
- `AIService.shared` (Apple on-device model via FoundationModels when available, BYO key, translation).
- `ProStatus.isUnlocked` (reads `pro_unlocked` pref written by the app's StoreKit code).
app-sections:
- SwiftUI views `NotesHomeView`, `DictionaryHomeView`, `AnalyticsHomeView`, `ExtensionsHomeView`,
  `TypingGameView`, `CultureGameView` (each `init()` with no arguments).

## Conventions

- Port from the Kotlin source, not from memory. Keep Android's pref keys and defaults
  (`clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/PrefTypes.kt` lists every key and type).
- Mark each ported type with a doc line naming its Kotlin source file.
- Swift 5.9 language mode; must compile with Swift 6.0.3 on Linux (Core) and Xcode 16 (Kit, App).
  Global mutable state: `nonisolated(unsafe) static var`.
- No new third-party dependencies. No network except: the user's own BYO AI endpoint, the
  user's own Tenor key, the extension catalog fetch, all opt-in, mirroring Android.
- Privacy: nothing is read, learned, recorded or captured in `FieldInfo.isPrivate` fields.
- iOS 16 deployment target; newer APIs behind `if #available` / `#if canImport(...)`.

## Verifying

Core (Linux): a Docker daemon runs in this container. Use your OWN build path so agents do
not collide:

```bash
cd /home/user/Clackpad && docker run --rm -v "$PWD":/w -w /w/ios swift:6.0.3-noble \
  swift test --disable-sandbox --build-path /tmp/build-<agent> --filter <YourTestClassPrefix>
```

Other agents edit the same tree concurrently, so a build can break because of someone
else's half-written file. If the error is not in your paths, wait a minute and retry, or
build an isolated scratch package: a `Package.swift` in your scratchpad whose target
directory contains symlinks to `Contracts/` plus your own folders (and any folder you depend on).

Kit / App / Widgets (UIKit, SwiftUI): no iOS SDK exists here, so they cannot be type-checked.
Syntax-check every file you write:

```bash
docker run --rm -v "$PWD":/w swift:6.0.3-noble swiftc -parse /w/ios/<file>.swift
```

then review your UIKit/SwiftUI code against the API carefully (real signatures, availability,
main-thread rules, extension-safe APIs only: no `UIApplication.shared` in Kit or the extension).
Keep the Core/Kit split strict so as much logic as possible is tested on Linux.

## Parity log

Write `ios/docs/port/<agent>-parity.md`: one row per Android feature in your area:
`Feature | Android source | iOS status (ported / adapted / impossible) | Notes`. Be exact:
"adapted" and "impossible" rows say which iOS rule forces it. The lead merges these into
`ios/docs/PARITY.md`.

## Do not

- Do not run `git commit`, `git push`, `git checkout`, `git stash` or anything that changes
  git state. The lead commits.
- Do not edit files outside your ownership.
- Do not claim something works on a device. Nothing here has run on iOS.
