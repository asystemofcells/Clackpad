# Clackpad for iOS

A from-scratch Swift port of Clackpad's **core typing** experience — this is
not a port of the Android app's rendering engine or its huge preference-driven
customisation system, both of which are Android/Canvas-specific and don't
translate to a Custom Keyboard Extension's sandbox. See "Scope" below for
exactly what this does and doesn't include, and "Known limitations" for why.

## Status (2026-11-17)

| Part | Evidence |
|---|---|
| `ClackpadCore` logic: `cd ios && swift test --disable-sandbox` (Linux, Swift 6.0.3): 37 tests, 0 failures | BUILT-HERE |
| `swiftc -parse` of `KeyboardExtension/*.swift` and `App/*.swift` (syntax only, UIKit/SwiftUI not resolved) | BUILT-HERE (syntax only) |
| UIKit extension, SwiftUI container, `project.yml`, `PrivacyInfo.xcprivacy` | CODE-ONLY: never compiled with Xcode |
| `.github/workflows/ios.yml` (Linux core tests; macOS: swift test, xcodegen, simulator build, plist checks, unsigned archive on tags/dispatch) | CI-LANE-WRITTEN: has never run |
| Typing in a real host app, memory ceiling, globe key, haptics, iPad/iPhone layouts | NEEDS-DEVICE-VALIDATION (`docs/IOS_DEVICE_CHECKLIST.md`) |

Expect the first Xcode build to need small fixes (the UIKit side was written without Xcode). Running
`swift test` on Linux found and fixed one bug in the original test suite; the engine itself passed.

### Why a native Swift port and not keyboard.html in a WKWebView
The plan (`docs/PORTING_PLAN.md`) first proposed hosting `keyboard.html` behind the K0 host contract.
Since then the audit found the shipping Android keyboard is native Canvas views and keyboard.html is
the legacy fallback/preview. The native line matches what ships and avoids a ~1 MB WebView in an
extension with a small memory ceiling. The K0 shim (`host-contract/ios/`, generated into
`apple/Shared/Resources/clackpad-ios-shim.js`) is tracked as an optional second track; it has no Swift
host side yet and nothing in `ios/` uses it.

### Parity with the current Android code
Synced 2026-11-17: `dict_full_en.txt`, `casing_en.txt` (chat initialisms such as lol/omg are no longer
recased), `typo_map_en.txt` (new: `Autocorrect.extraTypos`). `ResourceParityTests` fails if these drift
from `clackpad/app/src/main/assets/`. NOT ported (Android moved on; the Swift `Autocorrect` is a ~320
line subset of an ~820 line Kotlin one): the context-aware `ContractionPolicy`, `WordCtx` shape rules
(ALL-CAPS / mid-sentence names), the weighted noisy-channel candidate search, the n-gram next-word
model (`ngram_en.bin`), `NativeSuggest` ranking, the real `GlideDecoder` tables, Layers/keymap, config
import, vernacular learning, themes, per-app rules. Port the Kotlin test vectors (`AutocorrectTest.kt`
has 52) before extending the core.

### Privacy
No telemetry, no network, `RequestsOpenAccess=false` (CI checks it), `PrivacyInfo.xcprivacy` declares no
tracking and no collected data. The one exception the owner approved: crash reports Apple itself collects
for TestFlight / App Store builds (only if the user opted in to share with developers). Clackpad adds no
reporting of its own; the container app says so on screen.

### Bundle ids
`com.asoc.clackpad` and `com.asoc.clackpad.keyboard`, set only in `project.yml` (`CLACKPAD_BUNDLE_ID`).

### Owner steps
1. Add the `clackpad` row to NAMES.md (plan rule R11) before any App Store Connect record uses the id.
2. Apple Developer Program enrolment; a Mac or approve hosted macOS minutes (ci.yml says hosted minutes
   were unavailable on this account; macOS is billed at a multiple on private repos).
3. Run `ios.yml` by hand (Actions > iOS > Run workflow); paste the first red/green back so the lane can be fixed.
4. For signed builds: create a GitHub environment (required reviewers) holding the certificate/profile
   secrets; signing is not scripted and no signing material belongs in the repo.
5. Work through `docs/IOS_DEVICE_CHECKLIST.md` on the iPhone 12 mini and iPad Pro.
6. Add a LICENSE (none exists) and the privacy text before any store listing.

### Ported from the Android app's round-11 on-device feedback

Two bugs reported against the Android app turned out to be the same
architectural class of bug this port's `TypingEngine` shares, so their fixes
were ported here too:

- **Caret-move corruption** ("wI'll" instead of "will" after tapping
  elsewhere mid-word): `KeyboardViewController` now overrides
  `selectionDidChange(_:)` and resets the typing engine's in-progress word
  whenever the selection changes for a reason other than this controller's
  own `textDocumentProxy` calls (tracked via a `selfEditDepth` counter — see
  that property's own doc comment). Unverified on a real device/simulator,
  same caveat as everything else in this file — see that doc comment for
  what to check if `selectionDidChange` turns out not to fire synchronously
  in practice.
- Android's second round-11 fix (the Enter/action key silently failing in
  apps like Snapchat) has **no iOS equivalent to port**: that bug is specific
  to `InputConnection.performEditorAction()`'s dependency on the host app
  implementing its own listener. iOS's `textDocumentProxy.insertText("\n")`
  is a lower-level, universally-honoured mechanism with no equivalent
  failure mode — there was nothing to fix here.

## Scope: core typing only

By design, this v1 port covers:

- **Layout**: a standard QWERTY keyboard, two symbols pages, and a numeric
  keypad (auto-selected for number/phone fields, mirroring Android's
  `NativeNumericKeypad` intent for OTP/PIN/amount fields).
- **Typing**: autocorrect (the same `TYPO` map, edit-distance, and
  fat-finger-slip logic as Android's `Autocorrect.kt`), sentence-start
  auto-capitalisation, double-space-to-period, exact-match contraction fixes
  ("cant" → "can't"), and acronym/proper-noun casing + "Microslop"
  (`CasingRules`, ported from Android's own round-7 feature).
- **Suggestions**: prefix completion over the bundled ~119k-word frequency
  dictionary (`Resources/dict_full_en.txt`, the exact same asset the Android
  app ships).
- **Glide/swipe typing**: a deliberately simple v1 decoder (nearest-key path
  → collapsed key sequence → dictionary subsequence match) — see
  `GlideDecoder.swift`'s own doc comment for why this is NOT a port of
  Android's own glide tables (`NativeTypingEngine.onGlide`), which are tied
  to that engine's live Canvas geometry and async pipeline.

Deliberately **out of scope for this pass** (per the initial scoping
decision): the floating app-suggestion icons for phone numbers, the
Define/Similar sheet, clipboard/emoji quick-pull overlays, the dozens of
visual customisation options (key shapes, colourways, chin display, etc.),
next-word/bigram prediction, learned vernacular, snippets, auto-pair, and the
inline calculator. Several of these (floating overlays especially) may not be
possible at all inside a stock iOS keyboard extension — see below.

## Known iOS platform limitations (why some Android features can't just be ported)

- **Memory ceiling.** iOS keyboard extensions run under a strict memory limit
  (historically ~30-80MB depending on device) and are killed, not
  soft-degraded, past it. The bundled dictionary is loaded once as a plain
  `[String]` (~5-6MB) off the main thread; anything larger (e.g. a
  second-language dictionary, learned vernacular) needs real budget-testing
  on-device before it ships, unlike Android where the OS is much more
  forgiving.
- **No floating overlays.** Android's phone-number app-suggestion icons and
  Define/Similar sheet both draw outside the keyboard's own rectangle. An
  iOS keyboard extension is confined to `UIInputViewController`'s own input
  view — it cannot draw over the host app.
- **"Full Access" gate.** Anything needing network access, clipboard beyond
  the system paste UI, or most other system services requires the user to
  grant "Full Access," which most people refuse, and which App Store review
  scrutinises closely. This port's core typing needs none of that (see
  `KeyboardExtension/Info.plist`'s `RequestsOpenAccess: false`) — keep it that
  way unless a feature is worth the install-conversion cost.
- **A container app is mandatory.** `App/` is not vestigial — Apple requires
  a normal app to exist for its extension to be installable at all; that's
  the entirety of what it does here (point the user at Settings).

## Layout

```
ios/
  Package.swift                  # SPM package: the ClackpadCore library
  Sources/ClackpadCore/          # Platform-agnostic core (no UIKit imports)
    Autocorrect.swift
    CasingRules.swift
    ContractionRules.swift
    Suggest.swift
    KeyboardLayout.swift
    TypingEngine.swift
    GlideDecoder.swift
  Tests/ClackpadCoreTests/       # XCTest suite for everything above
  KeyboardExtension/             # The actual keyboard (UIInputViewController)
    KeyboardViewController.swift
    KeyboardView.swift
    Info.plist
  App/                           # Minimal container app (see above)
  Resources/                     # Bundled into the extension target
    dict_full_en.txt
    casing_en.txt
    typo_map_en.txt
  project.yml                    # XcodeGen spec — generates the .xcodeproj
```

## Reviewer note (adversarial review, 2026-11-17)
The Swift toolchain was not re-run in the review container (disk full); the 37-test result above is the implementer's
run, reviewed by reading only. `ios/project.yml` was changed in review to reference the Info.plists via `INFOPLIST_FILE`
(complete standard keys added) instead of XcodeGen's `info:` key, which can regenerate and overwrite hand-written plists.
Both changes are CODE-ONLY until xcodegen/Xcode actually run.
