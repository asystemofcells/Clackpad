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
- Examples + tooling: `extensions/` (`blackberry-style-frets`, `send-to-obsidian`, `build.sh` with `--check`, `catalog.json`,
  `index.json`, `dist/*.cpx`, `tools/`). `extensions/README.md` explains the build.
- Delivery today: `.cpx` files are attached to the `apk-debug-latest` GitHub release by `build-apk-release.yml`.
  In the app, Browse shows "Catalog unavailable" because the public catalog repo does not exist yet.

**Open items for project 2:**
- Create the public catalog repo (planned name `mbaliga/clackpad-extensions`) with `index.json`; the app's Browse tab
  reads it. This needs the owner to create the repo.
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
