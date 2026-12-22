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
language packs, skins, default GIFs, licences), so both platforms ship identical data. The other-language dictionaries and
the sticker packs come from the `shared-libraries` submodule: run `git submodule update --init` first.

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
`docs/PARITY.md`). Network use is opt-in only: the user's own AI endpoint and key, and the extension catalog. Nothing is read, learned, recorded or captured in
password, one-time-code or no-suggestion fields. Analytics are off by default and stay on the
device. `PrivacyInfo.xcprivacy` declares no tracking and no collected data.

## Identifiers

`com.asoc.clackpad` (app), `.keyboard`, `.widgets`; App Group `group.com.asoc.clackpad`;
in-app purchase `com.asoc.clackpad.pro`. Set in `project.yml` and
`Sources/ClackpadCore/Contracts/AppGroup.swift`.

## Owner steps before release

1. Apple Developer Program: register the bundle ids, the App Group and the in-app purchase.
2. Signing: the `app-store` GitHub environment with a required reviewer and four secrets, then run
   `.github/workflows/ios-release.yml` (`../docs/IOS_RELEASE_WALKTHROUGH.md`).
3. Device checks: `../docs/IOS_DEVICE_CHECKLIST.md` (memory ceiling of the extension,
   `selectionDidChange` timing, caret offsets, Foundation Models and Translation inside a
   keyboard extension, opening `clackpad://` links from the keyboard).
