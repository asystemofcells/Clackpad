# Clackpad for iOS and iPadOS

This project builds a native containing app and a system keyboard extension for
iOS and iPadOS 15 or later. It uses the Swift typing core, English dictionary
and casing rules from the parent iOS directory. The extension runs without
Full Access, works offline, and keeps its in-progress composition in memory.

## Build and install

From the repository root, with Xcode and XcodeGen installed:

```sh
cd ios/NativePort
xcodegen generate
open ClackpadNative.xcodeproj
```

Run the **Clackpad** scheme on an iPhone or iPad simulator. For hardware, select
a development team for both targets and provision their bundle identifiers.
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
double-space punctuation, and glide typing. Drag horizontally on the space bar
to move the text cursor. The letter rows split when there is enough width.

The system supplies its own keyboard for secure and certain phone fields.
Android features outside this port include Studio profiles, custom layers,
clipboard history, dictation, pointer control, extensions, and Android's model
integrations.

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
