# Clackpad for iOS and iPadOS

This project builds a native containing app and a system keyboard extension for
iOS and iPadOS 15 or later. It uses the Swift typing core, English dictionary
and casing rules from the parent iOS directory, plus the same Studio, Culture
game, keyboard preview and WordNet assets as Android. The extension runs
without Full Access, works offline, and keeps its composition in memory.

## Build and install

From the repository root, with Xcode and XcodeGen installed:

```sh
git submodule update --init shared-libraries
cd ios/NativePort
xcodegen generate
open ClackpadNative.xcodeproj
```

Run the **Clackpad** scheme on an iPhone or iPad simulator. For hardware, select
a development team for the app and its three extensions. Provision their
bundle identifiers and register the App Groups in
Configuration/AppGroups.entitlements for profiles, widgets, and the Jotpad share inbox.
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
double-space punctuation, bracket and quote pairing, glide typing, inline
calculation and unit conversion, list continuation, and auto-indent. The tools
row opens emoji and the clipboard shelf, moves the caret, and offers layouts,
colors, and eleven bundled second-language lists. The Android portrait grid
puts Backspace beside the second letter row and Space and Return on the third.
The symbol board uses the same grid plus a number strip. Hold a letter for its
corner symbol or accented variants. Move the cursor with the optical trackpad.
Swipe Space left for a period, right for a comma, down to switch the second
language, or up to pause or resume learning and analytics in the current field.
Two-finger horizontal swipes move by word. Compatible Studio multi-finger
assignments can also open emoji or tools, or dismiss the keyboard. At landscape
widths, the rows split around a compact editing console.

Keyboard tools offers opt-in typing activity, Vernacular word learning, and
phrase learning. An unknown word that survives three space boundaries enters
the suggestion list and is protected from autocorrection. A two-word phrase
typed three times can suggest its second word before you begin typing it.
General, Work, and Personal learning profiles store separate histories by
second language. Choose the profile in Keyboard tools for the current field.
iOS's text proxy supplies a document identifier, so profile selection is manual.
The local activity panel shows the last seven days with Full Access off.

## Companion tools

- **Studio** runs the bundled configurator and keyboard preview offline. Import
  and export Clackpad JSON profiles. Apply to iOS Keyboard sends the supported
  settings through the containing app's App Group. The keyboard reads layouts,
  aligned and custom grids, Layers keymaps, case colorways, key styles, glyph
  and accent colors, trackpad settings, optional portrait number and punctuation rows,
  suggestion visibility, capitalization, correction strength, double-space
  punctuation, auto-pair, manual words, protected words, and vocabulary packs.
  Layers support toggle, switch, one-shot and hold actions.
- **Dictionary & Thesaurus** looks up the bundled English WordNet shards
  offline, including definitions, examples, synonyms, antonyms and related words.
  The shared Android assets also provide German, French, Italian, Spanish,
  Japanese, Korean, Chinese and Arabic definitions with readings where available,
  plus animated KanjiVG stroke diagrams for covered Japanese and Chinese characters.
  **Word Graph** lets you follow those relationships from one word to another.
- **Culture** runs the bundled Android typing game with its original keyboard
  preview as the controller.
- **Wordbook and Review** save successful lookups and schedule cards with the
  Android FSRS-6 rules. Reveal a definition, then grade the card.
- **Jotpad** stores Markdown with search, tags, links and backlinks, a movable
  card canvas, a whole-notebook link graph, and delete with undo. Import a
  Markdown file, ZIP archive, or folder. Export Plain Markdown, Obsidian
  (including JSON Canvas), or Logseq as a ZIP. Use Clackpad in the iOS share
  sheet to send selected text to Jotpad.
- **Clipboard** saves text explicitly in the companion app with optional
  pins and expiration. Open the keyboard clipboard to insert a saved clip.
  **GIFs and Stickers** provides bundled GIFs and Android sticker packs, local
  imports, search, favorites, and copying for apps that accept image paste.
- **Widgets** include Review & Word of the Day, Word of the Day, Due Cards,
  Review Progress, and Look Up. Due words are hidden by default.
- **Typing Speed Test** scores Android's prompts offline. An opt-in saves
  finished scores on the device. **Writing Tools** offers proofreading,
  rewriting, summarizing, completion, and translation on devices with an
  available Apple Intelligence on-device model.
- **Analytics & Trends** is off by default. It summarizes typing speed, sessions,
  corrections, lookups, languages, test and game results, learning profiles,
  and timesaving actions over 7, 30, or 90 days. Optional word-level data powers
  rankings, the word graph, and frequent-word suggestions. Export JSON or CSV
  to Files, delete word-level data, or delete everything from the dashboard.
  Live keyboard statistics use the local App Group and require **Allow Full
  Access** for Clackpad in iOS Settings. The extension uses no network services.
  The separate activity panel and keyboard learning work with Full Access off.
- **Extension Studio** uses the bundled Android SDK for editing, validating,
  importing, and exporting extension packages. **Installed Extensions** lets
  you add permissionless text actions from a `.cpx` file and run them from
  Keyboard tools. Text options, date, and time can be used in those actions.

## Remaining differences

The native keyboard uses the Android material palette with iOS rendering.
Remaining differences include exact keycap sizes and material details, some
gesture actions, automatic app identification for learning and analytics,
keyboard-side clipboard capture and notes, direct rich-content insertion,
and extension capabilities beyond local text insertion. Analytics summarizes
manual learning profiles. Writing Tools runs in the companion app. Ctrl and Alt grid
actions, the Android floating overlay, dictation, and system-wide pointer
injection require different iOS workflows. iOS supplies its own keyboard for
secure and certain phone fields.

## Simulator tests

Run the Clackpad scheme tests on an iPhone simulator in English. The smoke suite
checks Dictionary, Wordbook review, Jotpad, the Typing Speed Test, Studio and
Extension Studio, Culture, widget routes, the app-to-keyboard clipboard, and the
system keyboard's text editing and emoji. System integration checks add the
Clackpad widget to the simulator Home Screen and send a draft through the
iOS share sheet. The parity checks exercise vault formats, learning thresholds,
typing activity, and package validation.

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
