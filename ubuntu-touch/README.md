# Clackpad for Ubuntu Touch

A native port (C++ and QML) of Clackpad's typing, in two forms that share one engine, one board and one folder of settings:

- **The Clackpad app** (`app/`, `qml/Pad.qml`): notes to write with the Clackpad board under them, and Copy or Share to
  take the text to any other app. This is what the click package installs, so an ordinary Ubuntu Touch phone can run it.
- **The keyboard plugin** (`src/ClackpadPlugin.*`): the same board as a Maliit input method, for every app on the phone.
  Ubuntu Touch loads keyboards only from a system folder that a click cannot write to, so this one is a developer
  install on a writable system image. `docs/ubuntu-touch/ROUTES.md` has the details.

Neither has run on an Ubuntu Touch device yet. `docs/ubuntu-touch/OWNER_VERIFY.md` is the list to go through on one.

## What it does

Typing, in both:

- Letters, two symbol pages, number and phone pads; the pad follows the field, and email and URL fields get `@` and `/`.
- Corrections when a word is closed: apostrophes with context, a typo list, acronyms and names, and the noisy-channel
  corrector from the Android app. Backspace straight after a correction, or the quoted chip, puts the typed word back
  and stops correcting it from then on.
- Suggestions and next words from the bundled n-gram model; capitals at the start of a sentence; full stop on double space.
- Learned words, by Android's rules: a word outside the dictionary is learned the third time it is typed, then suggested,
  glided and left alone; phrases typed three times are suggested as a whole. Nothing is learned from passwords or fields
  that ask for no suggestions, and, stricter than Android, nothing from email and URL fields.
- Glide typing with other candidates in the strip; Backspace takes the whole glided word back.
- Caps lock (double tap), Backspace repeat, accents and digits on held keys, caret movement by sliding on the space bar,
  overlapping thumbs.
- Password fields get no suggestions and no corrections, and nothing typed there is remembered.

Behind the button at the end of the strip, in both:

- An emoji pad with the recently used first.
- Snippets: a shortcut and a space, or a tap, types a text, with `{date}`, `{time}`, `{clipboard}` and `{cursor}`.
- Clipboard history, off until it is switched on: 20 texts for a day, longer when pinned. What looks like a card number,
  a code or a token is hidden until tapped. It only sees the clipboard while Clackpad is in front (see ROUTES.md).
- Settings: five looks (Classic, Ortho, Fast and Vintage, and the light Chalk), key height, corrections, suggestions,
  learning, vibration, clipboard history, and the learned words, each of which can be forgotten.

The app alone has any number of notes, deleting with Undo, sharing as text or as a file through the Content Hub, and
making and changing snippets. A keyboard that is plugged in types into it too.

Nothing leaves the device: neither part has any network code, and the app's confinement does not allow it.

## What it does not have

From the Android app: layers, custom keymaps and Clackpad Studio profiles, other key shapes and colours, GIFs and
stickers, voice, on-device AI, extensions, a second language, languages other than English, emoji search, macros,
auto-pairing brackets, the inline calculator, and Pro. The looks do not follow the system's light or dark setting.

## Layout

```
core/      the typing engine: C++14, no Qt. Ports of Android's Autocorrect, ContractionPolicy, CasingRules, NgramModel,
           GlideDecoder, NativeVernacular (LearnedWords), snippets, clip history and the core of NativeTypingEngine
src/       KeyboardEngine (the engine as QML sees it), UserData (settings and memory, and their files), BoardArt (paints
           the looks), Haptics, and the Maliit plugin
qml/       KeyboardView (the board and its panels), KeyButton (one drawn key), Pad (the app), the lists both use, and
           core/ (which key goes where, the colours of the looks, the emoji)
app/       the app's main program, its notes and clipboard, and the click's manifest, desktop and confinement files
data/      word list, n-gram model, casing, typo, chat and loan-word lists: byte for byte the Android assets
tests/     see below
```

The host puts a `KeyboardEngine` on the QML context as `clackpadEngine` and a `UserData` as `clackpadUser`. The engine
keeps its own copy of the text before the caret and works on that, because Maliit reports the field's text late; it takes
over the real text once typing pauses. The word lists load on a worker thread, and keys type plainly until they are in.

Settings, learned words, snippets and clips are in `~/.config/clackpad.mdhv/`, notes in `~/.local/share/clackpad.mdhv/notes/`.

## Build and test

```
# the engine alone, no Qt needed
cmake -S . -B build-core -DCLACKPAD_CORE_ONLY=ON -DCLACKPAD_BUILD_TESTS=ON && cmake --build build-core && ctest --test-dir build-core
node --test tests/core.test.js

# everything (Qt 5.12 or later, maliit-framework-dev)
cmake -S . -B build -DCLACKPAD_BUILD_TESTS=ON && cmake --build build && ctest --test-dir build
QT_QPA_PLATFORM=offscreen QT_QUICK_BACKEND=software build/tests/shots pictures   # every page and look, as JPEG files

# the click, in Clickable's container
clickable build --arch arm64
```

`.github/workflows/ubuntu-touch.yml` runs all of it on every pull request that touches this folder, the Qt tests twice: on
Qt 5.15 and in the Ubuntu Touch 20.04 container on Qt 5.12, which is what phones have. Started by hand, it also keeps the
pictures.

| Test | What it proves |
|---|---|
| `core_lexicon_test`, `core_engine_test`, `core_memory_test` | The engine gives the same answers as the Android and iOS suites, on the shipped word lists; what is learned, expanded and kept, and what never is |
| `core.test.js` | No layer is a dead end, keys fill the board without overlapping, the looks are readable, shared data and tables have not drifted |
| `board_test` | Key presses, touches, glides, holds and every panel on the real board reach a pretend text field as they should; settings hold at once and after a restart |
| `pad_test` | The app: typing, caret, selection, notes, copy, paste, snippets, settings, saving and reopening; in the container also that the Content Hub's list of apps opens |
| `haptics_test` | The buzz reaches a pretend vibration service, and the switch goes back when nobody answers |
| `plugin_test` | The built plugin loads, registers its window, types through a pretend Maliit server and uses the app's settings |
| click job | The arm64 click builds in the Ubuntu Touch 20.04 container, holds every file it needs and passes the OpenStore's review apart from the maintainer |

None of these involves Lomiri, a real maliit-server, a touch screen or another app taking what is shared.
