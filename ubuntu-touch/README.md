# Clackpad for Ubuntu Touch

A native port (C++ and QML) of Clackpad's typing, in two forms that share one engine and one board:

- **The Clackpad app** (`app/`, `qml/Pad.qml`): a page to write on with the Clackpad board under it, and Copy to take the
  text to any other app. This is what the click package installs, so an ordinary Ubuntu Touch phone can run it.
- **The keyboard plugin** (`src/ClackpadPlugin.*`): the same board as a Maliit input method, for every app on the phone.
  Ubuntu Touch loads keyboards only from a system folder that a click cannot write to, so this one is a developer
  install on a writable system image. `docs/ubuntu-touch/ROUTES.md` has the details.

Neither has run on an Ubuntu Touch device yet. `docs/ubuntu-touch/OWNER_VERIFY.md` is the list to go through on one.

## What it does

- Letters, two symbol pages, number and phone pads; the pad follows the field, and email and URL fields get `@` and `/`.
- Corrections when a word is closed: apostrophes with context, a typo list, acronyms and names, and the noisy-channel
  corrector from the Android app. Backspace straight after a correction, or the quoted chip, puts the typed word back
  and stops correcting it from then on.
- Suggestions and next words from the bundled n-gram model; capitals at the start of a sentence; full stop on double space.
- Glide typing with other candidates in the strip; Backspace takes the whole glided word back.
- Caps lock (double tap), Backspace repeat, accents and digits on held keys, caret movement by sliding on the space bar,
  overlapping thumbs.
- Password fields get no suggestions and no corrections, and nothing typed there is remembered.

Nothing leaves the device: neither part has any network code, and the app's confinement does not allow it.

## What it does not have

From the Android app: themes and key shapes, layers and custom keymaps, Clackpad Studio profiles, clipboard history, GIFs
and stickers, voice, on-device AI, extensions, learned words, a second language, languages other than English, auto-pairing
brackets, snippets, the inline calculator, and Pro.

## Layout

```
core/      the typing engine: C++14, no Qt. Ports of Android's Autocorrect, ContractionPolicy, CasingRules,
           NgramModel, GlideDecoder and the core of NativeTypingEngine
src/       KeyboardEngine (the engine as QML sees it) and the Maliit plugin
qml/       KeyboardView (the board), KeyButton (one drawn key), Pad (the app), core/KeyboardLayout.js (which key goes where)
app/       the app's main program, its page file and clipboard, and the click's manifest, desktop and confinement files
data/      word list, n-gram model, casing, typo, chat and loan-word lists: byte for byte the Android assets
tests/     see below
```

The host puts a `KeyboardEngine` on the QML context as `clackpadEngine`. The engine keeps its own copy of the text before
the caret and works on that, because Maliit reports the field's text late; it takes over the real text once typing pauses.
The word lists load on a worker thread, and keys type plainly until they are in.

## Build and test

```
# the engine alone, no Qt needed
cmake -S . -B build-core -DCLACKPAD_CORE_ONLY=ON -DCLACKPAD_BUILD_TESTS=ON && cmake --build build-core && ctest --test-dir build-core
node --test tests/core.test.js

# everything (Qt 5.15, maliit-framework-dev)
cmake -S . -B build -DCLACKPAD_BUILD_TESTS=ON && cmake --build build && ctest --test-dir build

# the click, in Clickable's container
clickable build --arch arm64
```

`.github/workflows/ubuntu-touch.yml` runs all of it on every pull request that touches this folder:

| Test | What it proves |
|---|---|
| `core_lexicon_test`, `core_engine_test` | The engine gives the same answers as the Android and iOS suites, on the shipped word lists |
| `core.test.js` | No layer is a dead end, keys fill the board without overlapping, shared data and tables have not drifted |
| `board_test` | Key presses, touches, glides and holds on the real board reach a pretend text field as they should |
| `pad_test` | The app's page: typing, caret, selection, copy, paste, clear and undo, saving and reopening |
| `plugin_test` | The built plugin loads, registers its window and types through a pretend Maliit server |
| click job | The arm64 click builds in the Ubuntu Touch 20.04 container and holds every file it needs |

None of these involves Lomiri, a real maliit-server or a touch screen.
