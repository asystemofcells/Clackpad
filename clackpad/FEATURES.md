# Clackpad — Feature List & Specification

**Package** `xyz.mdhv.clackpad` · **Version** 1.0.3 (versionCode 46)
**minSdk** 28 (Android 9) · **compileSdk / targetSdk** 35 (Android 15)

Clackpad is an Android input method (IME) that recreates a split-QWERTY mechanical
keyboard with an optical trackpad built into the middle of the board. Since Wave F
the default typing surface is a pure Kotlin/Canvas engine (`NativeKeyboardView` /
`NativeLandscapeKeyboardView`) with no WebView anywhere in the loop, drawing onto
the same fixed **1637-unit-wide design canvas** (`PortraitGeometry`/`LandportGeometry`
for the layout maths, `KeycapPainter`/`CasePainter` for the drawing) that is scaled
to whatever width the window gives it. The original engine — a single WebView
rendering `assets/keyboard.html` onto that same canvas — stays selectable for one
release via Settings ▸ Advanced ▸ "Native keyboard" as a fallback. Either way the
Kotlin service owns the Android side (InputConnection, sensors, ML, audio, haptics,
billing); with the native engine it drives the board directly, and with the
WebView engine it hands the WebView a JSON config blob instead.

Everything below is what the app actually does today, taken from the shipping
source rather than from a roadmap.

---

## Table of contents

1. [Architecture](#1-architecture)
2. [Layouts & form factors](#2-layouts--form-factors)
3. [Typing engine](#3-typing-engine)
4. [Dictionary & languages](#4-dictionary--languages)
5. [Trackpad & cursor control](#5-trackpad--cursor-control)
6. [Gestures](#6-gestures)
7. [The tools panel](#7-the-tools-panel)
8. [AI & translation](#8-ai--translation)
9. [Appearance](#9-appearance)
10. [Sound, haptics & lighting](#10-sound-haptics--lighting)
11. [Accessibility](#11-accessibility)
12. [Settings app](#12-settings-app)
13. [Extras](#13-extras)
14. [Privacy & network](#14-privacy--network)
15. [Clackpad Pro](#15-clackpad-pro)
16. [Configuration reference](#16-configuration-reference)

---

## 1. Architecture

| Piece | File | Role |
|---|---|---|
| Keyboard UI (native, default) | `NativeKeyboardView.kt` / `NativeLandscapeKeyboardView.kt` + `PortraitGeometry`/`LandportGeometry`, `KeycapPainter`/`CasePainter`, `NativeToolsPanel` + `ToolsTab*`, `ToolsHost`, `NativeTrackpad`, `ChinDotMatrix`/`KeyLightFx`/`SpaceBarFx` | Every pixel of the keyboard, all layout maths, autocorrect, the tools panel, board lighting — pure Kotlin/Canvas, no WebView |
| Keyboard UI (legacy fallback) | `assets/keyboard.html` (~700 KB) | The original WebView engine — same feature set, kept for one release behind Settings ▸ Advanced ▸ "Native keyboard" |
| IME service | `HorizKeebService.kt` | InputConnection, native board hosting (default) or WebView hosting (fallback), config push, sensors, speech, ML, clipboard |
| Settings | `SettingsActivity.kt` | Full configuration UI with a live keyboard preview (native or WebView, matching the pref) |
| Config bridge | `KbConfig.kt` | Builds the same config JSON for the Settings preview, and the shared `native_keyboard`/long-press-timing pref helpers both engines read |
| Preview bridge | `PreviewBridge.kt` | No-op JS bridge so the WebView preview renders without a live input field |

**Rendering model.** The keyboard draws on a 1637-unit canvas and applies a single
CSS `scale()` to fit the window width. One consequence worth knowing when editing:
a `1px` CSS value becomes sub-pixel on a real phone, so hairlines are specified in
canvas units (3 units), not pixels.

**Bridge API.** `keyboard.html` reaches Android through `window.AndroidBridge`,
which exposes 60+ `@JavascriptInterface` methods across text editing
(`commitText`, `deleteBack`, `moveCursor`, `selectWord`, `keyCombo`…), pointer
control (`padMove`, `padClick`, `padScroll`, `padPinch`), media (`gifList`,
`stickerList`, `insertSignature`), AI (`aiRewrite`, `aiComplete`, `translateText`,
`autoTranslate`) and system integration (`vibrate`, `speak`, `volumeAdjust`,
`openSettings`).

**Sizing.** The docked view's height is derived from the render width and the
canvas aspect. It is measured from the container's real laid-out width, not from
`DisplayMetrics` — those differ in split-screen, freeform windowing and on
unfolded foldables — and a layout listener re-derives it on every window resize.

---

## 2. Layouts & form factors

### Portrait — split QWERTY with a centre trackpad

The signature layout. Two key halves flank an optical trackpad occupying the
middle column, with a function row and an optional chin below.

- **Letter layouts:** QWERTY, QWERTZ, AZERTY
- **Optional rows:** a number/symbol row above QWERTY, a punctuation row below
  row 3, or a single *adaptive* row that changes content by context
  (numbers / punctuation / code)
- **Side rails:** optional curved or flat cheeks down the outer edges
- **Key height:** per-row multiplier, 0.8×–1.5× (default 1.2×)
- **One-handed mode:** collapses the board toward one side at 2×, 3× or 4× rail
  width, flippable left/right by long-press
- **Suggestion row:** can be hidden entirely for a shorter keyboard

### Landscape — docked console

Two thumb halves with the trackpad between them, on a 3200-unit canvas. Two
arrangements — **console** (curved, thumb-oriented) and **linear** — plus a width
multiplier (0.7×–1.3×) that the key halves absorb.

**Quick-access buttons:** your Trackpad Row (Settings ▸ Trackpad Row) also shows
in landscape, as a strip of icon buttons under the suggestion words in the
centre console (under the suggestion strip in the linear layout). Same icons,
order and skin as the portrait row; a tap does what the same icon does in
portrait, holding *tools* opens Float. Shift, Ctrl, Alt and the trackpad are
the console's own controls, so they are not repeated; Symbols/Punctuation (no
symbol layer here), One-handed (portrait-only) and Blank (a spacer) are left
out. More buttons than fit scroll sideways (a chevron shows which way, and a
button is either shown whole or not at all). Buttons open the Tools Panel over
the board with its tabs in a side column, so the tab keeps the board's full
height. That column is the way between tabs here (the buttons are under the
panel), so it lists every tab, scrolls the open one into view, and shows a
scroll bar; Back, in its foot, is a 44 dp target and returns to typing. To keep
two lines of suggestions beside the buttons the suggestion text gives way a
little (never below 0.85×) on a thin board or at a large Suggestion size; on
the two thinnest Key Height stops that existed before the range was widened to 0.6–2.0 (0.8×, 0.85×) the 44 dp buttons keep their
height and the suggestions drop to one line instead.

**Clear of the silver trims:** every control of the centre console — the
suggestion strip, the quick-access buttons, the trackpad, Shift/Ctrl/Alt, the
mode toggle and the Left/Right Click pads — stands in the band between the
console frame's top and bottom silver bars, 5–8 design units clear of each,
with one 8-unit gap between neighbours; in the linear layout the columns stand
14 units clear of the bar above and the one below. Nothing is drawn over a bar
at any key height, split, trackpad setting or key style.

### Function row

A drag-editable strip of up to nine items: `shift`, `sym`, `emoji`, `tools`,
`pad`, `hand`, `punct`, `ctrl`, `alt`. Order and membership are user-defined.

**Quick-pull:** hold any strip icon and pull down to flip through its recent
items without opening a panel — the last few clips, emoji, symbols, punctuation
or one-handed widths. Taps keep each icon's normal action. Three reveal styles:
**Fog** (mists the keys in the key colour), **Glow** (always white), or
**Material** (a disc of the keycap colour growing from the centre).

---

## 3. Typing engine

### Correction & prediction

- **Autocorrect** with three strengths (native engine; measured in `docs/PREDICTION_BENCHMARK.md`):
  - *Gentle* — the typo list and the apostrophe rules only
  - *Balanced* (default) — plus a noisy-channel fix: the dictionary word a thumb most plausibly meant
    (neighbouring key, swapped pair, dropped or doubled letter), applied only when it is clearly the one
  - *Aggressive* — a wider budget and a lower bar
- **Apostrophes by context** — `dont`, `im`, `thats` are restored wherever they stand, in a field that
  asked for no capitals or no suggestions too; `ill`, `lets`, `id`, `its` only after the words that make
  them contractions; `were`, `well`, `hell` never
- **Left alone**: names, `iPhone`, words glued to a URL, address, `@handle` or number, any dictionary
  word; everything in code apps and address / filter fields; in a no-suggestions field everything but
  the apostrophes; in password and incognito fields, everything
- **Auto-capitalise** follows what the focused field asks for (sentences, words or characters; a search
  box or an address field asks for none); the Settings switch can only turn it off. It owns the sentence
  capital and the lone `i`. The acronym table (`usa` → `USA`) and Microslop (off until chosen) have switches of their own,
  and a contraction fix (`im` → `I’m`, `i'm` → `I'm`) is not a capitalisation, so it happens either way
- **Editing inside a word** — with the caret between two letters (a tap into `i|m`, a trackpad drag that
  ends there) the whole word is the unit: the strip echoes and offers the whole token (`I'm`, never the
  fragment `'m`), a chip replaces all of it (before and after the caret, no extra space) and leaves the
  caret after it, and an apostrophe typed into a lone `i` that makes `i'm` / `i'll` / `i've` / `i'd`
  turns it into `I` at once. A space typed inside a word splits it and fixes neither half. The text
  after the caret is read once, only when the caret lands after a letter, and never in password,
  no-suggestions or incognito fields; typing itself reads nothing more
- **Next word and completion** from an on-device n-gram model, with your own vernacular on top
- **Double-space → period**
- **Never-correct list** — words autocorrect must leave alone
- **Personal dictionary** — suggested but never auto-corrected
- **Undo-correct** — the correction is reversible from the suggestion strip: the
  strip shows the typed word and the fix side by side until you move on, and a
  single backspace is the fast path back to what you typed. Every strip chip's label reads at 4.5:1
  or better, the accent-filled one on every accent colour
- **WebView fallback engine** (`native_keyboard=false`): the old JavaScript corrector, with the
  context rules for `ill` and `lets` ported; the noisy channel, the casing table and the field gating
  are native-only

### Your Vernacular

> **Engine status:** the learning pipeline described below (word-boundary
> counting, 3-sighting promotion, per-app buckets) lives in `keyboard.html`
> and runs on the **WebView fallback engine only**. The native engine (the
> shipping default as of Wave F) does not yet observe or promote new words —
> see `docs/ARCHITECTURE_NOTES.md` §13.7 for the exact gap. What IS real on
> native today: the "What Clackpad learned" screen and Settings chip strip
> read/write the same on-device `learned_words` store, so anything the
> WebView engine has ever learned stays visible and manageable even while
> the native engine is active; the spacebar's pause-vernacular flick (pull
> **up**) is wired for real on native (it just has nothing new to pause
> learning of yet); the pull-**down** second-language toggle is still a
> native "coming soon" (see item5-f).

The keyboard learns how *you* write. Words the stock dictionary doesn't know are
counted at word boundaries; after three sightings they join your suggestions and
autocorrect stops "fixing" them — vernacular, community spellings, names and
in-jokes are treated as your language rather than typos to stamp out.

- The lexicon is kept **per language**, and each app builds its own voice: what
  you type most in an app leads that app's suggestions
- Reverting a correction is itself a signal — the word you put back is learned
- Nothing is ever learned in password or no-suggestion fields, NOR in an app
  the user has marked "Never learn from this app" in Settings → Privacy
- Quick toggles live on the spacebar (see below); learned words are listed in
  Settings ("What Clackpad learned") and can be forgotten individually,
  per-phrase, or all at once; a vernacular-only export/merge-import backs the
  store up separately from a full Settings config
- Entirely on-device

### Glide typing

Draw through the letters to type a word. The decoder resamples the stroke to 24
points, scores candidates on stroke shape, and uses fat-finger tolerance on the
first and last letters (a stroke that starts one key over still counts). Lookup is
indexed by first letter, first+last letter and length, so decode stays at
~0.3 ms even against the 118,708-word dictionary.

Horizontal swipe across keys is a mutually exclusive choice: **glide-type**
(default), **swipe-to-delete**, or off. The glide trail has a configurable colour
and length (0.4× comet → 2.0× ribbon). A glided word is cased like typed keys: capital first
letter at a sentence or word start (or with shift), every letter under the caps lock or in a
field that asks for capital characters.

### Text intelligence

| Feature | Behaviour |
|---|---|
| **Auto-pair** | Brackets and double quotes close themselves — but only where the closer lands sensibly (end of field, before whitespace, before other closing punctuation), so typing `(` in front of existing prose doesn't staple `()` into the middle of a sentence. Apostrophes are deliberately excluded so contractions aren't broken. |
| **Inline calculator** | Type `12*7=` and it becomes `84 `. Also does unit conversion. The expression is whitelisted to arithmetic characters before evaluation — no identifiers can reach the evaluator. |
| **Smart paste** | Trims, normalises smart quotes/dashes to ASCII, strips URL tracking parameters |
| **Auto-indent** | Enter carries the current line's leading whitespace, plus one level after an opening bracket |
| **List continue** | Enter continues bullet and numbered lists |
| **Smart action chips** | When recent text looks like a phone number, email, date or street address, the suggestion row offers Call / Email / Calendar / Maps plus Copy. Purely local pattern matching; automatically off in code-aware apps. |
| **Snippets** | `/addr`-style shortcuts expanding to stored text, on-device |
| **Code-aware mode** | Auto-enables in editors and terminals: symbol strip and code-oriented long-press variants. Matched on whole dot-separated package segments, so an ordinary app can't trip it. |

### Modifiers & shortcuts

- **Ctrl combos** — user-editable letter→command map (defaults: A select-all,
  C copy, V paste, X cut, Z undo, Y redo). Mapped letters light up on the keycaps
  while Ctrl is held.
- **Ctrl+Shift combos** — a second, entirely user-defined tier that also reaches
  keyboard-side actions (hide keyboard, emoji, tools, one-handed).
- **Modifier labels** — text (`ctrl`/`alt`) or Mac glyphs (`⌃`/`⌥`).
- **Contextual Enter key** — the action glyph follows the field
  (search / go / send / done / next / return), or can be pinned.

### Alt glyphs

Every key carries a secondary symbol in its corner. Reaching it is a configurable
gesture: **hold** (default, 400 ms), **double-tap**, **swipe**, or off. The
long-press window is deliberately 400 ms rather than Android's 500 ms — long
enough that unhurried typing doesn't misfire into the symbol layer, short enough
that the gesture still feels quick.

---

## 4. Dictionary & languages

### The word list

**118,708 words**, shipped as `assets/dict_full_en.txt` (1.0 MB) and loaded at
startup. There is no size setting: a smaller list "corrects" ordinary words it
has never heard of and gives glide typing less to aim at, so shipping anything
less was only ever a cost. A ~9,500-word list inline in `keyboard.html`
bootstraps typing for the few hundred ms before the asset lands, and is the
fallback if that load ever fails. Frequency-ordered and fully on-device.

The list is built from wordfreq's frequency ranking, with everything past
rank 60,000 filtered against a real English lexicon (web2 + gcide). The raw
frequency tail past that point is mostly surnames and place names, which don't
help glide typing and actively prevent genuine typos being corrected. Inflections
absent from the lexicon are admitted only where they follow ordinary English
spelling rules — so `showpieces` and `skewing` are in, while misspellings like
`prefered` and `worrys` are not.

Measured cost against the old 60k list: glide decode
0.18 ms → 0.21 ms, autocorrect 1.33 ms → 2.96 ms per word.

### Extra dictionary packs

Tech & coding terms · Internet slang · Common names

### Second language

Dual-language suggestions alongside English, for: Hindi, Spanish, French, German,
Italian, Portuguese, Dutch, Polish, Turkish, Indonesian, Romanian, Tagalog
(Taglish), Tamil (Tanglish), Malayalam (Manglish), Japanese, Korean, Chinese.

The last six are romanised/loanword vocabularies — the way those languages are
actually typed on a Latin keyboard, not transliteration tables.

---

### Dictionary & thesaurus

Every word's meaning, synonyms and antonyms, on-device, from **Princeton WordNet
3.0**: about 50,000 headwords plus 31,000 inflected forms aliased to their base word.

Two ways in:

- **Hold a suggestion chip** — instead of accepting the word, you get what it
  *means*. The cheapest possible "am I using the right word?", with no extra
  chrome in the strip and the word already under your finger.
- **The Dictionary tab** in the tools panel — a search box, pre-filled with
  whatever you are typing, for words already committed or never typed at all.

Each entry shows every common sense (up to six per part of speech, twelve in all) grouped
by part of speech, the commonest first, each with its definition, an example sentence,
synonyms and antonyms. **Define** reads like a dictionary; **Similar** reads like a thesaurus:
synonym chips under each sense, opposites on their own line and, where a sense has few synonyms,
related words (tap one to look it up). **Tapping a synonym swaps it for the word you are
typing** — see a better word, take it. Multi-word synonyms ("crystal clear")
are reference only, since they cannot cleanly replace a single word.

Inflections resolve without needing to be stored: `wrangled` → wrangle,
`biggest` → big, `tried` → try, `studies` → study. Regular endings are peeled
back and retried, so forms no bundled list would carry still work.

The data is sharded by first letter (`assets/defs/a.txt` … `z.txt`, 10.9 MB
total, ~4.2 MB in the download). A lookup reads only the letter it needs and
the last three stay cached; the shard is searched in place rather than parsed
(a cold lookup is a few milliseconds). Rebuilt from the full WordNet 3.0 by
`scripts/build_wordnet_defs.py` — see `docs/DICTIONARY_DATA.md`. The Settings
Live Preview shows the same definition sheet over its board.

---

## 5. Trackpad & cursor control

Four cursor-control modes: **pad** (default optical trackpad), **orb**,
**joystick**, or off.

### In-field caret control

Moves the caret through the InputConnection. Tunable sensitivity (0.4–2.2) and
pointer acceleration (0 linear → 1 strong ramp).

### Click buttons

The landscape trackpad's click buttons inject real mouse clicks only while
Shizuku is running. Without it they would do nothing, so the keyboard offers
once to repurpose them as Copy/Paste — or the mode can be set outright in
Settings (**Ask when needed** / **Mouse clicks** / **Copy · Paste**).

### Selection gestures

Double-tap-drag to select · double-tap to select a word · triple-tap for
right-click.

### System pointer (optional, via Shizuku)

With Shizuku installed, running and authorised, cursor mode upgrades to a **real
Android mouse pointer** that can move, click, scroll and pinch in any app —
exactly as if a physical mouse were connected. No restricted permission is ever
requested; injection happens inside Shizuku's own process, so the same APK stays
Play-Store-safe. When Shizuku isn't present the controller stays inert and the
keyboard falls back silently.

### Appearance

- **Modes:** optical pad or trackball
- **Colourways:** dark, steel, violet
- **Trackball chrome:** silver, gold, rose, blue (plus marble and glowing
  finishes under Pro)
- **Precision bloom:** the dot-grid glow can scope to the whole keyboard or just
  the pad, or be switched off. Dragging a finger across the portrait pad makes it
  grow (2.4x for the whole-keyboard scope, 3.2x for the gridlined pad, or your
  own "Bloom size" from 1.5x to 4x) once the finger has moved a few dp; a plain
  tap does not grow it. Cursor speed is the same as without the growth
- **Spacing:** independent gaps above and below the trackpad row
- **Discreet mode** *(holo style only):* the pad dissolves into the case — faint
  grid lines, no rim

---

## 6. Gestures

### Multi-touch (fully configurable)

| Gesture | Default |
|---|---|
| Two-finger swipe up / down | Volume |
| Two-finger swipe left / right | Jump caret by word |
| Pinch in / out | None |
| Three-finger swipe up / down | None |

Any of them can be bound to: volume, word-jump, undo, redo, copy, paste,
select-all, hide keyboard, emoji, tools panel, or one-handed mode.

### Single-touch

- Spacebar pull right → `,`, pull left → `.`; pull **down** toggles the second
  suggestion language, pull **up** pauses your vernacular in the current app.
  Pulling slides the keycap aside — inside the key's own outline, which never
  changes shape — to reveal an accent-coloured well with the glyph for what the
  pull will do, brightening once past the trigger point. Optional etched status
  glyphs (`EN·HI`, `✱`) can be left on the cap.
  On the native engine, pull **up** (pause vernacular) is real; pull **down**
  (second language) is still a "coming soon" placeholder — see item5-f.
- Swipe across keys → glide type, or wipe to delete
- Swipe up on a clipboard card → paste; swipe down arms it (red bin bar), swipe down again or tap the bar → forget
- Long-press the one-handed icon → flip side

---

## 7. The tools panel

A full-keyboard overlay with a bottom navigation bar. Ten tabs; the fixed bar
shows seven of them, user-chosen.

### Jot — save as note, and the Notes app section
Jotpad turns a passing thought into a note without leaving the app you are in (WhatsApp, Claude, anything). Everything stays on the device as plain Markdown files; see [docs/JOTPAD.md](../docs/JOTPAD.md).
- **Save field as note** — one tap on the Jot tab (or hold the `jot` Trackpad Row icon, or tap **Note** in the trackpad edit sheet) saves the selection, else the whole field. The field is never changed unless you switch on **Also clear field** (off by default). A confirmation with **Undo** follows (Undo also puts back text the capture cleared).
- **Quick jot** — type a NEW idea into the strip band instead of the field (the board's query mode, `KeyboardSearchKind.JOT`); **Save ✓** or Enter files it. ✕ / Back on typed text asks *Discard / Keep typing*, and a forced close (field change, panel) saves the buffer rather than losing it.
- **Private fields are refused** — password, incognito, no-suggestions and "never learn" apps: nothing is read or captured.
- **Notes screen** (Settings ▸ Notes, launcher shortcuts): newest-first by day with search and `#tags`, long-press to delete with Undo, a **List | Graph** toggle. **Graph** reuses the shared word-graph page: `[[links]]`, shared `#tags` and "split from" draw it by themselves.
- **Editor + files** — minimal autosaving editor with a links strip, monospace toggle, share, split-selection-to-note, export as `.md`. Open `.txt`/`.md` from the Notes screen, a file manager, or Share-to-Clackpad (text too); an opened file keeps its name and can be saved back.

### Analytics & Trends — the app's third section
The app has three sections and three reasons to come back to it: **Customization**, **Dictionary & Thesaurus** and **Analytics & Trends**, side by side as a band of tiles at the top of Config's home (the launcher, deep links, shortcuts and file import still land on Config). Analytics shows, on this phone only, only if you turn it on: typing speed (daily WPM, best burst, trend), your typing-test and typing-game results, your most-used words and a **word graph** (the shared word-graph page: bigger = typed more, mistakes linked to the word autocorrect made of them), your most common spelling mistakes ("autocorrect fixes it 93% of the time; you reverted it twice"), what you keep looking up (a tip after 3 lookups in 7 days: *Add to my words / Save as note / Snooze / Dismiss*), the apps you type in (name and icon, no usage-access permission), your language spread, your own words, slang, shortcuts and emoji, streaks and keystrokes saved. Export JSON/CSV; delete everything any time; never recorded in private fields or never-learn apps; not backed up. An optional switch lets suggestions and the on-device AI use your frequent words. See [docs/ANALYTICS.md](../docs/ANALYTICS.md).

### Navigation layouts

- **hfixed** *(default)* — one row, equal widths, seven chosen tabs
- **hscroll** — every tab at natural width, bar scrolls
- **vscroll** — a narrow scrollable column down the left

The accent key at the left end is **Back** (166 × 175 units, near-square with a
20-unit gutter). Labels can be icon+text, icon-only or text-only.

### Tabs

| Tab | What it does |
|---|---|
| **Clipboard** | Coverflow of clip history. Cards overlap with geometric depth falloff (0.70× per position). Tap or swipe up to paste. Swipe down arms a card (it dims and shows a red bin bar); swipe down again, or tap the bar, to forget it; tap the card to call it off. Everything stays on-device. |
| **GIFs** | Your imported GIFs by default, plus 16 starter GIFs bundled in the app and copied into **My GIFs** on first run (they live below your own, are searchable by title and keyword, and can be deleted like any other; a deleted one never comes back — see `docs/DEFAULT_GIFS.md`). |
| **Symbols** | Categorised symbol picker |
| **AI** | Rephrase · Shorten · Formal · Casual · Fix grammar · Translate. Preview then insert. |
| **Transform** | 17 text operations in three groups — **Case:** UPPERCASE, lowercase, Title Case, camelCase, PascalCase, snake_case, kebab-case, CONSTANT_CASE · **Lines:** trim whitespace, sort, dedupe, join · **Encode/Decode:** URL encode/decode, Base64 encode/decode, JSON pretty-print |
| **Macros** | Record a keystroke sequence and replay it. Recording continues in the background with a pulsing red dot on the nav tab. |
| **Stickers** | Your own images, insertable into any app that accepts rich content |
| **Voice** | On-device dictation. Tap-to-talk or press-and-hold (walkie-talkie), switchable in-panel. Live waveform-reactive mic and ripple. |
| **Sign** | Handwriting → text via on-device ML Kit Digital Ink, plus signature capture |
| **Generator** | Password and username generator with a length slider |

---

## 8. AI & translation

### Three routes, in priority order

1. **Built-in Gemini Nano** (on-device, where the chipset supports it)
2. **Bring your own API key** (the only feature in the app that can use the network)
3. **A downloadable on-device model** (`.task`), browsable through the **Nooz**
   catalogue — a curated list of models that are actually free and actually
   downloadable

### Features

- **AI rewrite** — five tones, preview-then-insert
- **Smart sentence complete** — a "Complete" chip at the end of a sentence
  (opt-in, default off)
- **AI next-word prediction** — augments dictionary suggestions where supported

### Inline translation

A **Translate** action in the AI tab auto-detects the source language and
translates to your chosen target. It works both directions: type in a foreign
language and translate out, or paste foreign text and translate it in.

### Translate as you type *(Pro)*

Translates what you have just written, the moment you finish it. Three positions:

- **Off**
- **Each sentence** — swaps as soon as a sentence closes. Closer to what you
  meant, but less context for the translator.
- **Each paragraph** — waits for a line break. Slower to appear, usually a better
  translation, because the model sees the whole thing.

Design notes:

- **Always on-device**, even when a BYO API key is configured. This fires by
  itself every few seconds while you type — a network round trip per sentence
  would be slow, would spend your API quota unasked, and would quietly ship
  everything you write to a third party. The manual action keeps its routing.
- **Safe to type through.** The model runs asynchronously, so the field is
  re-read before the swap and only replaced if it still ends with exactly what
  was sent (plus at most whitespace typed since). Carrying on with the next word,
  backspacing, or moving the caret all cause the translation to be dropped rather
  than stamped over text that has moved. The swap is one atomic batch edit.

**Target languages:** English, Hindi, Spanish, French, German, Italian,
Portuguese, Dutch, Polish, Turkish, Indonesian, Romanian.
Language-pair models download once on first use, then run entirely locally.

---

## 9. Appearance

### Case colourways

Black *(default)* · Violet · Forest · Red · Grey — with independent fret-bar
colouring (silver and others).

### Keycap shapes (7)

| Shape | Character |
|---|---|
| **Soft** *(default)* | Rounded classic caps with fret bars |
| **Sharp** | Hard-edged |
| **Angled** | Bevelled |
| **Candy** | Pale ribbed plastic over a brushed deck |
| **Jelly** | Translucent, with a per-column smile-curve arc |
| **Holo** | Frosted glass, no frets — optional discreet trackpad |
| **Stone** | Near-black carved granite with a per-letter LED pip (19-colour hash) |

Candy, Jelly, Holo and Stone hide the fret bars and use a fixed row gap instead.
Settings previews are generated by screenshotting the *real* keycap CSS pulled
verbatim out of `keyboard.html`, so the tiles are pixel-true rather than
hand-drawn approximations.

### Legends

- **Printed** *(default)* · **Blank** · **Braille** (Unicode cells) ·
  **Stealth** (dark-on-dark)
- Keycaps can stay uppercase always, or follow shift/caps-lock state
- Glyph colour, brightness (0.3–1.0), and effects: glow, gradient, shimmer, shift
- Alt corner glyphs have their own independent colour and effect

### The chin

A dot-matrix strip below the spacebar with seven modes: off, text, marquee,
clock, word-of-the-day, meter, EQ. Under Pro it takes a custom background
(colour, CSS gradient or image) and draggable/resizable emoji stickers.

### CAPS-lock light

A soft-plastic LED bar under the spacebar. Shows caps-lock state, or doubles as a
**battery lamp** — colour by level with configurable thresholds and colours, and
a pulse while charging.

### App profiles

Per-app accent-colour overrides, matched on package substring.

---

## 10. Sound, haptics & lighting

- **Key click sounds:** off *(default)*, clack, thock, tick, system, or custom
- **Haptics:** global effect plus per-action overrides — follow, auto, click,
  tick, double, heavy, soft, custom
- **Audio Effects & Haptics Workbench** *(Pro)* — design your own key sounds and
  haptic curves in-app
- **Board lighting:** none *(default)*, breathing, splash, gradient, swirl —
  QMK/Planck-style, with an independent tint
- **Space bar animation:** none *(default)*, glow, pulse, fire, burst, scene
- **Ambient glyph brightness** — keycap legends react to the light sensor

---

## 11. Accessibility

- **Spoken feedback** — on-device TTS echoes what's typed, per character or per
  word (the opposite direction from dictation)
- **Braille legends** — Unicode braille cells on the keycaps
- **Colour-blind preview** — deuteranopia / protanopia / tritanopia simulation as
  a theme-design aid. Settings-preview only; never applied by the real keyboard.
- **Reduced motion** — manual override; the OS-level "Remove animations" setting
  is already honoured automatically
- **Suggestion text scale** — 0.8×–1.6×
- **Key height** — 0.8×–1.5× per row

---

## 12. Settings app

A ten-section configuration app with **live keyboard preview** — every change
renders immediately on a real, non-typing instance of the keyboard driven by the
same config JSON the IME uses.

**Sections:** Setup · Keys · Appearance · Trackpad · Typing · Gestures · GIFs ·
AI · Advanced · About

Also included:

- **Full-text settings search** with synonyms (prefix-matched across title,
  synonyms and section)
- **Backup & restore** — export/import the whole configuration as JSON
- **Version history**
- **Guided setup** with a quick-theme picker

---

## 13. Extras

- **Typing speed game** — pick a prompt, type it, get WPM and accuracy. Fully
  offline.
- **Clackpad "Culture"** — a typing-survival game that uses the keyboard itself
  (keys, trackpad orb, glide, long-press) as its controller. Self-contained
  WebView, fully offline.
- **Perpetual keyboard-on** — re-shows the window if the system hides it while a
  field is still focused. Deliberately narrow: it never fights a manual collapse
  and never fires when there's no live input connection.
- **Password/username generator** with a length slider
- **Clipboard history** with per-item delete and clear-all
- **The house** — About lists the whole asystemofcells suite (15 apps, grouped by the
  site's four cell types, each with the site's one-liner and status, tap to open its page in
  the browser) from a bundled, dated list; nothing is fetched. A small Google Play row shows
  each app's store state (and a rating only if one is recorded, none today). See
  `docs/BRANDING.md`.
- **Licences & attribution** — a compact list (six collapsible groups, one row per
  component) with each full licence text one tap away in a bottom sheet

---

## 14. Privacy & network

The Play data-safety declaration is **no data collected, no data shared**, and the
code is written to keep that true.

**Runs entirely on-device:** typing, autocorrect, glide, dictionaries, clipboard,
snippets, macros, transforms, voice dictation, handwriting recognition,
translation, Gemini Nano, local `.task` models, smart action chips, the games.

**What can touch the network, always on your own tap:**

| Feature | Network use |
|---|---|
| Bring-your-own AI | Your API key, your endpoint |
| ML Kit model downloads | One-time fetch of a translation or ink model from Google's model host; everything afterwards is local |
| On-device AI model downloads | From Hugging Face, or the address you paste |
| Extensions | Catalog, packages and icons, while you browse them |

Two libraries also talk to Google by themselves: ML Kit's technical metrics (never text) and Play Billing. See `docs/privacy.md`.

The dictionary asset is served to the WebView through an intercepted
`dict.clackpad.local` host rather than a plain `file://` fetch, which modern
WebView blocks outright. The interceptor sends
`Access-Control-Allow-Origin` — without it the page's opaque `file://` origin
makes the request cross-origin and the fetch rejects silently.

---

## 15. Clackpad Pro

The whole keyboard is free forever — every key, gesture, the trackpad and glide
typing. Pro is a **one-time unlock** ($4.99).

**Perks:**

- Hide the chin watermark, or engrave your own name
- Custom chin skins and your own background image
- Custom colours everywhere (keys, glow, trackball, caps LED)
- Custom key-press sounds
- Design your own key sounds and haptics in the Audio Effects & Haptics Workbench
- Marble and glowing trackball finishes
- On-device AI tools where supported — including **translate as you type**

Gating is enforced in three places: the Settings UI (locked rows that route to the
Pro section), the config builders (a `proNow` clamp so a stale preference can't
smuggle a perk into the keyboard), and the service itself (backstops inside
`aiRewrite`, `aiComplete` and `autoTranslate`).

---

## 16. Configuration reference

Roughly 100 settings reach the keyboard as a single JSON blob. Selected keys:

### Layout
`layout` · `landLayout` · `landSplit` · `keyH` · `puncRow` · `symRow` ·
`adaptiveRow` · `rails` · `railShape` · `oneHandMult` · `oneHandSide` ·
`rowItems` · `suggRow` · `enterAction`

### Typing
`autocorrect` · `acStrength` · `autocap` · `dblspace` · `autoPair` ·
`listContinue` · `autoIndent` · `smartPaste` · `inlineCalc` · `smartChips` ·
`dictPacks` · `userWords` · `noCorrect` · `lang2` · `snippets` ·
`vernacular` · `stateGlyphs` ·
`swipeAcross` · `glideLen` · `glideColor`

### Input behaviour
`longpressMs` (400) · `dblTapMs` (300) · `altGesture` · `altGlyphs` ·
`ctrlCombos` · `ctrlShiftCombos` · `modSymbols`

### Trackpad
`trackpadMode` · `portCursor` · `padSens` · `padAccel` · `padSelectGestures` ·
`padBloom` · `padGapTop` · `padGapBottom` · `padTint` · `joyStyle` ·
`trackballColor` · `trackballChrome` · `cursorColor` · `cursorRing`

### Gestures
`multiGestures` · `gest2up` · `gest2down` · `gest2left` · `gest2right` ·
`gestPinchIn` · `gestPinchOut` · `gest3up` · `gest3down`

### Appearance
`colorway` · `fretColorway` · `keyStyle` · `legendStyle` · `capSize` · `rowGap` ·
`fretH` · `primaryColor` · `primaryEffect` · `altColor` · `altEffect` ·
`glyphBright` · `glowColor` · `capsOnKeys` · `modTint` · `iconGlow` ·
`holoTpadDiscreet`

### Chin & lighting
`chin` · `chinMode` · `chinText` · `chinH` · `chinBg` · `chinStickers` ·
`chinHints` · `capsBar` · `capsMode` · `capsColor` · `battHigh` · `battLow` ·
`battHighColor` · `battMidColor` · `battLowColor` · `keyLightEffect` ·
`keyLightColor` · `spaceAnim`

### Feedback
`vibrate` · `keySound` · `popup` · `ambientGlyph` · `speechEcho` ·
`reducedMotion` · `suggSize` · `colorBlindSim`

### AI & translation
`aiAvailable` · `aiPredict` · `aiComplete` · `codeMode` · `translateLang` ·
`autoTranslate`

### Tools panel
`navBarLayout` · `navLabelMode` · `navFixedTabs` · `quickPullFx` · `tpClickMode`

---

*Generated from the Clackpad source at version 1.0.3 (vc46).*
