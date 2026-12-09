# Clackpad for iOS

A native Swift port of the Android app: the keyboard extension (split board with the centre
trackpad, landscape console, typing engine, tools panel), the container app (setup, Settings
with a live preview, Notes, Dictionary & Thesaurus, Analytics & Trends, Extensions, games,
Pro) and five home-screen widgets. What iOS does not allow, and what was adapted, is listed in
[`docs/PARITY.md`](docs/PARITY.md).

## Layout

```
ios/
  Package.swift            ClackpadCore (Foundation only, tested on Linux) + ClackpadKit (UIKit)
  Sources/ClackpadCore/    all logic: Contracts, Typing, Lexicon, Layout, Tools, Controller,
                           Notes, Dictionary, Analytics, Extensions, Suite, Backup, SettingsModel
  Sources/ClackpadKit/     Board (ClackpadBoardView), Tools (ToolsPanelView + tabs),
                           Controller (KeyboardController), Services (haptics, sound, AI, ...)
  KeyboardExtension/       KeyboardViewController (thin UIInputViewController)
  App/                     SwiftUI container app (App/Sections: Notes, Dictionary, Analytics,
                           Extensions, games)
  Widgets/                 WidgetKit extension
  Tests/ClackpadCoreTests/ XCTest suites for the Core
  project.yml              XcodeGen spec (bundle ids, App Group, targets)
  docs/                    PARITY.md, PORT_GUIDE.md, port/<area>-{api,parity}.md
```

Assets are not copied: `project.yml` bundles the Android app's
`clackpad/app/src/main/assets/` files in place (dictionary, n-gram model, WordNet shards,
language packs, skins, default GIFs, licences), so both platforms ship identical data.

## Build and test

Core tests (Linux or macOS):

```bash
cd ios && swift test
```

On Linux without a Swift toolchain, use the official image:

```bash
docker run --rm -v "$PWD":/w -w /w/ios swift:6.0.3-noble swift test --disable-sandbox
```

The apps (macOS with Xcode 16+):

```bash
brew install xcodegen
```

```bash
cd ios && xcodegen generate && open Clackpad.xcodeproj
```

CI (`.github/workflows/ios.yml`) runs the Core tests on Linux and an unsigned simulator
build of all three targets on `macos-latest`, on every PR that touches `ios/` or the shared
assets; an unsigned device archive on tags and manual runs.

## Privacy

No telemetry. The keyboard requests Full Access but never requires it (see
`docs/PARITY.md`). Network use is opt-in only: the user's own AI endpoint and key, the user's
own Tenor key, and the extension catalog. Nothing is read, learned, recorded or captured in
password, one-time-code or no-suggestion fields. Analytics are off by default and stay on the
device. `PrivacyInfo.xcprivacy` declares no tracking and no collected data.

## Identifiers

`com.asoc.clackpad` (app), `.keyboard`, `.widgets`; App Group `group.com.asoc.clackpad`;
in-app purchase `com.asoc.clackpad.pro`. Set in `project.yml` and
`Sources/ClackpadCore/Contracts/AppGroup.swift`.

## Owner steps before release

1. Apple Developer Program: register the bundle ids, the App Group and the in-app purchase.
2. Signing: a GitHub environment with required reviewers holding the certificate and
   profiles; signing is deliberately not scripted.
3. Device checks: `../docs/IOS_DEVICE_CHECKLIST.md` (memory ceiling of the extension,
   `selectionDidChange` timing, caret offsets, Foundation Models and Translation inside a
   keyboard extension, opening `clackpad://` links from the keyboard).
4. Add `vendor/g6-LICENSE.txt` (the licences screen expects it).
