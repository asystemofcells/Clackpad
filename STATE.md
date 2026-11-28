# Clackpad: STATE

Short, accurate index. For anything deeper follow the pointers; this file does not repeat them.

## What this is

- Native Android keyboard (IME). App version **4.1.0** (`versionCode` in `clackpad/app/build.gradle.kts`), application id and package `xyz.mdhv.clackpad` (an identifier, deliberately unchanged: see `docs/BRANDING.md`).
- The keyboard is drawn by **native views** (`NativeKeyboardView` portrait, `NativeLandscapeKeyboardView` landscape) driven by `HorizKeebService`. There is **no WebView inside the keyboard**; WebViews exist only on the extension pages screen. The old `keyboard.html` engine is a legacy fallback, not the shipping path.
- **Home-screen widgets** (`docs/widgets.md`): five App Widgets (Review & Word of the Day, Word of the Day, Due Cards, Leitner Boxes, Look Up), real Wordbook/WordNet data only, hidden by Settings > Privacy > "Widgets: counts only". Pure logic is JVM-tested (`WidgetModelsTest`); **not yet seen on a device**.
- Everything runs on the device. No telemetry, no accounts. New network calls need a reviewed entry in `scripts/audit_network_calls.sh`.

## Where to read next

| Need | File |
|---|---|
| House rules, build and test notes, status of the current work | `docs/HANDOFF-LAYOUT-EDITOR-AND-EXTENSION-STUDIO.md` |
| Layers keymap format (`clackpad-keymap/1`) | `docs/KEYMAP.md`, `clackpad/keymap-spec/` |
| Studio (web configurator) and its open questions | `web-config/STUDIO.md` |
| Extensions (format, review, catalog) | `docs/EXTENSIONS.md`, `docs/EXTENSIONS_REVIEW.md`, `docs/EXTENSIONS_CATALOG.md`, `extensions/README.md` |
| Architecture decisions | `docs/ARCHITECTURE_NOTES.md` |
| Robustness / kill switches | `docs/ROBUSTNESS.md` |
| What a human must check on a phone | `docs/MANUAL_TEST_CHECKLIST.md` |
| Privacy and Play data safety | `docs/privacy.md`, `docs/data-safety.md` |
| Original product brief | `SCOPE.md` (historical) |
| Multi-platform porting plan (a plan only, nothing built) | `docs/PORTING_PLAN.md` |

## Tests

- JS: `npm test` from the repo root (Studio, validators, extension tooling).
- Android: Gradle from `clackpad/` (see the handoff note's build section). CI: `.github/workflows/ci.yml`.

## Device verification

IME runtime behaviour (typing feel, haptics, on-device inference, layers) can only be judged on a real phone. Anything not listed as verified in `docs/MANUAL_TEST_CHECKLIST.md` should be treated as unverified.
