# Clackpad iOS: feature parity with Android

Every Android feature, per area, is logged in `port/<area>-parity.md` with its Kotlin source
and its iOS status: **ported** (same behaviour), **adapted** (same goal, different mechanism
because of an iOS rule), **impossible** (iOS gives a keyboard or app no way to do it).
Counts are rows in those logs.

| Area | Log | Ported | Adapted | Impossible |
|---|---|---|---|---|
| Typing engine, autocorrect, glide, n-gram, vernacular | [typing](port/typing-parity.md) | 24 | 8 | 0 |
| Board: layouts, key styles, trackpad, gestures, chin, fx | [board](port/board-parity.md) | 21 | 10 | 3 |
| Tools panel and its 19 tabs | [tools](port/tools-parity.md) | 25 | 20 | 4 |
| Keyboard controller, haptics, sound, AI, translation | [controller](port/controller-parity.md) | 16 | 21 | 10 |
| Notes, dictionary, analytics, extensions, themes, backup | [data](port/data-parity.md) | 27 | 14 | 3 |
| Settings app, onboarding, Pro, workbench, about | [app-settings](port/app-settings-parity.md) | 32 | 16 | 10 |
| Notes / Dictionary / Analytics / Extensions screens, games, widgets | [app-sections](port/app-sections-parity.md) | 37 | 11 | 1 |

## What iOS does not allow (the "impossible" rows, grouped by cause)

1. **A keyboard is never told which app it is typing in.** Per-app accent profiles, per-app
   privacy rules ("never learn in this app"), per-app vernacular buckets and pause, code-app
   auto-detection, payment-app detection and the Analytics "apps you type in" tile keep their
   logic but never fire. Code mode follows the field's keyboard type instead.
2. **A keyboard cannot send key codes or set the selection.** Esc, F1–F12, Ins, PgUp/PgDn,
   select-all, selection drags, shift-select, trackpad clicks and undo/redo are unavailable;
   caret movement (`adjustTextPosition`), word delete and copy/cut/paste of the existing
   selection work.
3. **No system pointer.** The Shizuku mouse pointer and its click modes have no iOS
   equivalent.
4. **No microphone in a keyboard.** The Voice tab opens the app's on-device Dictate screen,
   which copies the text or saves it as a note.
5. **No volume, light-sensor or window control.** Volume gestures, ambient glyph brightness,
   the floating keyboard and "keep keyboard on" are out.
6. **No arbitrary on-device model runtimes.** Downloadable `.task`/GGUF models are shown as
   information only; on-device AI uses Apple's Foundation Models (iOS 26) instead of Gemini
   Nano, and translation uses Apple's Translation framework.

## What needs Full Access (adapted rows)

iOS gates these behind the keyboard's Full Access switch, which Clackpad requests but never
requires: the App Group (settings, notes and learned words shared with the app), the
pasteboard (clipboard history, GIFs, stickers and signatures, which are copied for the user to
paste because a keyboard cannot insert images), haptics, custom key sounds, and the user's own
AI key. Typing, autocorrect, glide, suggestions, the trackpad, symbols, emoji, transforms and
the generator all work without it.

7. **A keyboard must not launch other apps** (App Review guideline 4.4.1). The phone, mail, maps and calendar chips copy the
   item instead of opening an app, and an extension's "open link" action explains itself. Only Clackpad's own screens open.

## Not ported yet

Nothing a user would meet as unfinished. Small differences are in the area logs (strip magnification, pinch instead of corner
handles in the sticker editor). Tests that need Android's Robolectric views have no iOS twin.

Online GIF search is off on both platforms: Google closed the Tenor API on 30 June 2026.
