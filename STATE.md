# Clackpad: STATE

Short, accurate index. For anything deeper follow the pointers; this file does not repeat them.

## What this is

- Native Android keyboard (IME). App version **4.2.0** (`versionCode` in `clackpad/app/build.gradle.kts`), application id and package `xyz.mdhv.clackpad` (an identifier, deliberately unchanged: see `docs/BRANDING.md`).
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
| What a human must check on a phone | `DEVICE_CHECKS.md` (the 12 for this release), `docs/MANUAL_TEST_CHECKLIST.md` (everything) |
| Privacy and Play data safety | `docs/privacy.md`, `docs/data-safety.md` |
| Original product brief | `SCOPE.md` (historical) |
| Multi-platform porting plan | `docs/PORTING_PLAN.md` (iOS status: section "Status 2026-11-17" at its end) |
| Ubuntu Touch port (Maliit plugin + QML), routes, owner steps | `ubuntu-touch/README.md`, `docs/ubuntu-touch/ROUTES.md`, `docs/ubuntu-touch/OWNER_VERIFY.md`, `.github/workflows/ubuntu-touch.yml` |
| iOS port (native Swift keyboard extension), owner steps | `ios/README.md`, `docs/IOS_DEVICE_CHECKLIST.md`, `.github/workflows/ios.yml` |

## Tests

- JS: `npm test` from the repo root (Studio, validators, extension tooling).
- Android: Gradle from `clackpad/` (see the handoff note's build section). CI: `.github/workflows/ci.yml` (lint, the full unit suite, an unsigned release bundle).

## iOS (2026-12-22)

Native Swift keyboard extension, container app and widgets under `ios/`, ported from the Android app feature by feature
(`ios/docs/PARITY.md`). Evidence:
- CI: `.github/workflows/ios.yml` runs the core tests on Linux and macOS and builds all three targets for the simulator.
- Never run on a device or simulator by hand: typing in a real app, memory ceiling, globe key, haptics, iPad layout are in
  `docs/IOS_DEVICE_CHECKLIST.md`.
- `.github/workflows/ios-release.yml` (TestFlight) has never run: it needs the owner's Apple Developer account and four secrets.
- App Review guideline 4.4.1 forbids a keyboard to launch other apps: `URLOpener` opens `clackpad://` links only.
- Bundle ids `com.asoc.clackpad` / `.keyboard` / `.widgets` are set in one place (`ios/project.yml`).

## Ubuntu Touch (2026-11-17)

Native Maliit plugin (C++) + QML keyboard + plain-JS core under `ubuntu-touch/`, imported from `origin/claude/handoff-pr7-lc9jb1` (not merged) and corrected against real headers. Core typing only. Evidence classes:
- BUILT-HERE: `node --test ubuntu-touch/tests/core.test.js` 24 pass; plugin compiles/links against real maliit-framework-dev 2.3.0 + Qt 5.15.13 and loads via `QPluginLoader`; real `KeyboardView.qml` driven offscreen against a fake input context (`ctest` 2/2); `qmllint` clean; clickable 8.10.0 parses `clickable.yaml`; `cd host-contract && node --test` 25 pass. The build found and fixed 3 launch-blocking bugs in the from-memory code (wrong plugin API, `Layout` import collision, shadowed `inputContext`).
- CI-LANE-WRITTEN: `.github/workflows/ubuntu-touch.yml` (node, Qt build + ctest, Clickable arm64 click). Never run; the Clickable container build is unproven (no Docker daemon here).
- CODE-ONLY: the `maliit` click hook in `manifest.json.in` (no evidence it exists), window area/position handling.
- NEEDS-DEVICE-VALIDATION: everything else. Whether Lomiri loads a click-delivered plugin is probably false; the realistic route is a developer sideload onto a writable rootfs. See `docs/ubuntu-touch/ROUTES.md`. No LICENSE/NAMES.md row yet (owner).

## Device verification

IME runtime behaviour (typing feel, haptics, on-device inference, layers) can only be judged on a real phone. Anything not listed as verified in `docs/MANUAL_TEST_CHECKLIST.md` should be treated as unverified.
