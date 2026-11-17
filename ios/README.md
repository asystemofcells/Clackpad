# Clackpad for iOS

A from-scratch Swift port of Clackpad's **core typing** experience — this is
not a port of the Android app's rendering engine or its huge preference-driven
customisation system, both of which are Android/Canvas-specific and don't
translate to a Custom Keyboard Extension's sandbox. See "Scope" below for
exactly what this does and doesn't include, and "Known limitations" for why.

## Status: untested — no CI, no device run yet

This code was written without access to Xcode, macOS, or a Swift toolchain
(the environment it was authored in is a Linux container with neither). It
has **not been compiled, run, or tested on a simulator or device.** The
`ClackpadCore` package's logic (Autocorrect/CasingRules/ContractionRules/
Suggest/TypingEngine/GlideDecoder) was hand-traced against its own unit tests
line by line, and is a close, careful port of the equivalent, already-shipped,
already-tested Android Kotlin (`Autocorrect.kt`, `CasingRules.kt`,
`NativeSuggest.kt`'s `ContractionRules`) — but "hand-traced" is not "compiled
and passing." Before relying on this:

```sh
cd ios
swift test                       # exercises ClackpadCore's own logic, no Xcode needed
brew install xcodegen            # only needed once
xcodegen generate                # produces Clackpad.xcodeproj
open Clackpad.xcodeproj          # build & run the "Clackpad" scheme on a simulator,
                                  # then enable the keyboard under Settings and test it
                                  # in a real text field
```

Expect a first-pass build to need small fixes — API surface typos, a missed
`import`, an Auto Layout constraint conflict — none of which could be caught
without a Swift compiler in the loop.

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
  project.yml                    # XcodeGen spec — generates the .xcodeproj
```
