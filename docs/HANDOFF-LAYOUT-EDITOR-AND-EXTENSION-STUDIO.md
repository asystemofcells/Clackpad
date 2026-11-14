# Handoff: QMK-style layout editor (with layers) + Extension Studio / dev side

Written at the end of the round-35 session (app 4.1.0, versionCode 170+). This is a starting brief for a fresh chat.
Read it first, then the files it points to. Anything marked "unverified" was not checked on a device.

## The two projects

1. **Layout editor on the web**: a QMK/VIA-style visual keymap editor with layers (base + momentary/toggle layers, per-key
   actions), editing what the Android keyboard renders and does.
2. **Extension Studio + dev side**: an authoring/validating/packaging/publishing tool so other people can build Clackpad
   extensions (`.cpx`), plus the developer docs, templates, test harness and a public catalog.

## What exists today (read these)

### Web Studio (the natural home for project 1)
- `web-config/` holds the Studio configurator (`studio.html`, `index.html`, `shared/`). Docs: `web-config/STUDIO.md`.
  It already edits layout/skin/effects prefs, including `layout_geometry`, an ortholinear preset and `custom_grid`
  (STUDIO.md Phases 3-4), plus Tool Layers, Ctrl Maps, Snippets, Profiles.
- Translation layer: `web-config/shared/field-map.js` (`ClackpadFieldMap`) maps Studio fields to app prefs.
- Deployed by `.github/workflows/deploy-studio.yml` to GitHub Pages, from `main` only (a `claude/**` push cannot deploy;
  the workflow header explains why). The custom-domain routing lives in another repo's Pages settings and was never confirmed.
- App side: `clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KeyLayouts.kt` (letter rows per named layout, positional alt
  hints), `PortraitKeyPlan.kt` (what the portrait board draws and which characters sit where), `ToolsNavLayout.kt`.
  Landscape uses `LandportGeometry.kt`. Custom grid support exists natively since round 20 (Settings > Keys & Layout).

**First questions for project 1** (none answered yet):
- Can today's data model express layers? Probably not: layouts are three letter rows plus alt tables. A layer model
  (list of layers, each a grid of key actions, plus layer-switch keys) needs a schema, a storage pref (validated by
  `PrefSanitizer`/`PrefTypes`, see below), a renderer change in `NativeKeyboardView`/`PortraitKeyPlan`, and an input path
  that applies the active layer. Decide the schema before building UI.
- Import/export format: a plain JSON file the web editor writes and the app imports (like theme packs), or a QR/URL?
  Keep it on-device and offline-capable; no telemetry.
- Which actions are in scope: characters, modifiers, layer toggles, macros (see the Macro tab), snippets, app shortcuts.

### Extension platform (project 2)
- Format: declarative `.cpx` zip with `extension.json`, schema `clackpad-extension/1`. Contribution kinds: `theme`,
  `toolsTab`, `action`, `suggestionSurface`, `settingsPage`. Permissions model, sandboxed pages and the bridge, config
  fields, i18n, versioning (`minClackpad` compares against the host versionCode).
- Docs: `docs/EXTENSIONS.md` (the developer guide, including a quick start and a manifest reference),
  `docs/EXTENSIONS_CATALOG.md` (catalog schema `clackpad-catalog/1` and curation policy).
- Code: `ExtensionManifest.kt`, `ExtensionPackage.kt`, `ExtensionStore.kt`, `ExtensionRegistry.kt`,
  `ExtensionPageActivity.kt`, `ExtensionPageBridge.kt`; fret styling in `FretSurface.kt`, `FretSuggestionModel.kt`.
- Examples + tooling: `extensions/` (`raised-frets`, `send-to-obsidian`, `build.sh` with `--check`, `catalog.json`,
  `index.json`, `dist/*.cpx`, `tools/`). `extensions/README.md` explains the build.
- Delivery today: `.cpx` files are attached to the `apk-debug-latest` GitHub release by `build-apk-release.yml`.
  In the app, Browse shows "Catalog unavailable" because the public catalog repo does not exist yet.

**Open items for project 2:**
- The catalog lives in the website repo `mbaliga/asystemofcells` under `extensions/clackpad/` (no separate repo); the app's Browse tab
  reads its `index.json` from raw.githubusercontent.com. Publishing is a pull request there (see `extensions/README.md`).
- Studio for extensions: a web authoring UI that edits `extension.json`, validates against the same rules as
  `ExtensionManifest`/`ExtensionPackage` (share the schema, do not fork the rules), previews contributions, and exports a `.cpx`.
- Dev side: templates/scaffold, a validator CLI (a script already validates in `extensions/build.sh --check`), a
  versioning/`minClackpad` policy, and contribution review rules (permissions are the security boundary: see `docs/SECURITY.md`).
- Decide whether to keep the `BB` abbreviation in the example folder and catalog names (a legal/IP note is in EXTENSIONS.md).

## Standing house rules (do not break)

- Dark theme. On-device only. No telemetry. Network calls only where a feature requires them, and then listed with a
  justification in the allowlist used by `scripts/audit_network_calls.sh`.
- No help paragraphs in Settings. Help text only behind an (i) on about 5% of options (`docs/SETTINGS_HELP_AUDIT.md`;
  `SettingsHelpGuardTest` fails if prose returns).
- Every user-visible string goes in `res/values/strings.xml` with hi/es/de translations (`TranslationGuardTest`).
- Touch targets 44-48 dp, TalkBack labels.
- Prefs: add keys to `PrefTypes.kt` and validate in `PrefSanitizer`. Generator `scripts/gen_pref_types.py` has drifted on
  this base (it rewrites unrelated keys), so two rounds hand-added lines; fix the generator or keep the pattern.
- Keep crash-recovery code off the typing path (`CrashRecoveryHardeningTest` greps `HorizKeebService.kt`,
  `NativeTypingEngine.kt`, `NativeKeyboardView.kt` for `SafeMode.`, `CrashRecovery.` etc.). New risky features get a
  `Containment` kill switch and a fallback (see `docs/ROBUSTNESS.md`).
- No WebView inside the keyboard itself. WebViews exist only in the extension pages activity.
- Architecture notes live in `docs/ARCHITECTURE_NOTES.md` (sections 20-23 cover extensions, bloom, corner radius, Numpad).

## Build and test notes (this environment)

- Gradle from `clackpad/`. Robolectric must run offline:
  `export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Drobolectric.offline=true -Drobolectric.dependency.dir=<dir with the jars>"`
  because Maven Central rate-limits the sandbox IP.
- The harness kills a command after 30 minutes, so the full suite runs in two halves. Gradle `--tests` has NO character
  classes (`[A-I]*` finds nothing and fails with "No tests found", which looks like a pass if you only read the tail).
  Pass one flag per letter: `--tests 'xyz.mdhv.clackpad.A*' --tests 'xyz.mdhv.clackpad.B*' ...`, and check for
  `BUILD SUCCESSFUL`, not just the exit code of a piped command. Each half takes roughly 11-13 minutes.
- Disk is a fixed allowance: full runs write temp files and fail with "No space left on device" (129 spurious failures once).
  Remove merged worktrees before a full run.
- Device-parity renders: `DeviceParityHarness` with `-Dskinparity=1`; qualifiers `w405dp-h900dp-xxhdpi`,
  `w675dp-h1400dp-288dpi`, landscape `w896dp-h405dp-land-xxhdpi`. PNGs land in `clackpad/app/build/device-parity/`.
- Releases: `build-apk-release.yml` (debug APK + `.cpx` attached to the `apk-debug-latest` release),
  `build-aab-release.yml` (signed AAB, manual, needs the signing secrets), `ci.yml`, `deploy-studio.yml` (main only).
- The repo is private, so raw GitHub URLs are not reachable from a phone; share release asset links.

## Known unverified / open from this session

- The Numpad keypad (Classic and Holo), the Numpad settings section, and the trackpad corner-radius slider have never
  been run on a device (only Robolectric renders). Bloom-expanded pad corners were not rendered.
- Static shortcuts debug package mismatch, landscape "Done" clipping in the saved Jot band, generator portrait gap.
- Play data-safety declarations for BYO-AI and Tenor are an owner decision.
- Five Dictionary tests (`DictionaryLandingTest`, `DictionaryDriftGestureTest`) failed once in a full A-I run and passed
  on re-run; cause never found. Treat as a suspected order-dependent flake.

## Status after round 36 (both projects started)

**Project 1, layers.** Schema `clackpad-keymap/1` ([KEYMAP.md](KEYMAP.md)); `KeymapModel.kt` + `web-config/shared/keymap.js` pinned together by
`clackpad/keymap-spec/fixtures/cases.json`; app side (`PortraitKeyPlan.planKeymap`, layer state in `NativeKeyboardView`, `keymap_v1`/`keymap_on`,
Settings switch, standalone `.cpkeymap.json` import, `Containment.Feature.KEYMAP`); Studio **Layers** tab. Architecture note §24.
- *Checked here:* the model and the plan math compile and pass on a plain JVM; the JS suite passes (`npm test`); the Layers tab was driven in Chromium.
- *Not checked (no Android SDK in that session):* the Gradle build, `KeymapPrefTest`, and every `NativeKeyboardView`/`SettingsActivity` change were
  written and read-checked only (a whole-tree compile showed no error other than missing Android classes, and the two exhaustive `when`s were
  confirmed). Run the Gradle build and the manual checklist item 12 before merging.
- *Open:* landscape (keeps the live board), chords/tap-hold/snippet/macro/extension actions (reserved in `/1`), a pixel-accurate native preview.

**Project 2, extension dev side.** `validate-core.mjs` (pure rules, shared by the CLI and the browser) and `zip-core.mjs` (writer shared with `pack.mjs`,
byte-identical output); `create.mjs` scaffold; **Extension Studio** (`web-config/extension-studio.html`, built into the site by `build_studio.mjs`);
`minClackpad` and version policy in EXTENSIONS.md; reviewer checklist [EXTENSIONS_REVIEW.md](EXTENSIONS_REVIEW.md); a CI workflow for the catalog repo
(`extensions/.github/workflows/check.yml`).
- *Catalog:* published from the website repo `mbaliga/asystemofcells` (`extensions/clackpad/`), PR open there. Until it merges to `main`, Browse shows "Catalog unavailable".
- *Open:* contributions without a form (Tools tabs, settings page, fret styling, themes, i18n) are edited as JSON in the Studio; the app-side checks in
  `ExtensionManifest.kt`/`ExtensionPackage.kt` are the authority and were not re-run against the new Studio output on a device.
