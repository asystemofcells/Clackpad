# Clackpad for iOS and iPadOS

This project builds a native containing app and a system keyboard extension for
iOS and iPadOS 15 or later. It uses the Swift typing core, English dictionary
and casing rules from the parent iOS directory, plus the same Studio, Culture
game, keyboard preview and WordNet assets as Android. The extension runs
without Full Access, works offline, and keeps its composition in memory.

## Build and install

From the repository root, with Xcode and XcodeGen installed:

```sh
cd ios/NativePort
xcodegen generate
open ClackpadNative.xcodeproj
```

Run the **Clackpad** scheme on an iPhone or iPad simulator. For hardware, select
a development team for both targets. Provision their bundle identifiers and
register the App Group in Configuration/KeyboardProfile.entitlements to enable
Studio profile transfer.
After installation, go to **Settings › General › Keyboard › Keyboards › Add
New Keyboard** and select **Clackpad**. The containing app includes a practice
field. Use the globe key to switch keyboards.

For an unsigned simulator build:

```sh
xcodebuild -project ClackpadNative.xcodeproj -scheme Clackpad \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath DerivedData CODE_SIGNING_ALLOWED=NO build
```

## Typing

Clackpad has two symbol pages, number and decimal layouts, shift and caps lock,
hold-to-delete, English completions, autocorrect, contraction and casing fixes,
double-space punctuation, Android-style bracket and quote pairing, and glide
typing. The tools row opens emoji categories, moves the caret, and selects a
layout or color. Drag horizontally on the optical trackpad or space bar to move
the text cursor. At landscape widths, the main rows split around a compact
editing console.

## Companion tools

- **Studio** runs the bundled configurator and keyboard preview offline. Import
  and export Clackpad JSON profiles. Apply to iOS Keyboard sends the supported
  settings through the containing app's App Group. The keyboard reads layouts,
  custom grids, Layers keymaps, glyph and accent colors, trackpad settings,
  optional portrait number and punctuation rows,
  suggestion visibility, capitalization, correction strength, double-space
  punctuation and auto-pair. Layers support toggle, switch, one-shot and hold
  actions. Android Ctrl and Alt cells remain inert on iOS.
- **Dictionary & Thesaurus** looks up the bundled English WordNet shards
  offline, including definitions, examples, synonyms, antonyms and related words.
- **Culture** runs the bundled Android typing game with its original keyboard
  preview as the controller.

Android parity work remains for layout styling, multilingual typing
and personalization, clipboard and rich-content tools, Jotpad, review, widgets,
analytics, extensions and on-device model actions. iOS supplies its own keyboard
for secure and certain phone fields. Dictation and system-wide pointer features
need iOS-specific workflows.

## Simulator tests

Run the Clackpad scheme tests on an iPhone simulator in English. The smoke suite
checks the bundled Dictionary, Studio preview and profile transfer, Culture
controller, and system keyboard typing, cursor edits, symbols, auto-pair and
emoji insertion.

## Device checks

- Install and enable Clackpad with Full Access off. In the practice field and
  in Notes, type a sentence, choose a completion, and switch back to the
  system keyboard with the globe key.
- Type `teh`, `cant`, and a double space at the end of a word. Move the cursor
  into an existing word and verify corrections never delete neighbouring text.
- Try both symbol pages, shift and caps lock, long-press Delete, horizontal
  space-bar drag, and glide typing. Repeat in landscape and on iPad.
- Compare a number field, decimal field, URL field and secure field. Verify
  number keys follow the input type and corrections stay off in the URL field.
- With VoiceOver, check the globe, shift, return, and the space bar's cursor
  actions. On hardware, profile launch memory and glide latency before release.
