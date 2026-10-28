# Clackpad — Full Scope & Roadmap

> Single source of truth for the product brief. Kept in-repo so it survives
> assistant context compaction. Update this when scope changes.

Clackpad is a tactile, physical-style split QWERTY Android keyboard
(`InputMethodService` backed by a WebView running `assets/keyboard.html`),
"console-style / Nokia innovation-era" industrial design. Package
`com.clackpad.ime`.

## Hard constraints (legal / privacy — never violate)

- **All inference on-device.** No text leaves the device via any feature.
- Do **not** log, persist, or transmit input text or model output.
- Do **not** decompile or extract assets from any third-party keyboard's APK
  (legal hygiene before commercial launch). The fret/flick-up prediction concept
  originated with a third party and was **removed** for patent FTO reasons.
- No third-party brand or hardware-model names in user-facing strings, and no
  "fret" as a prediction-UI term.
- Play Store data safety: **No data collected. No data shared.**

## Landscape design (canonical — see scratchpad `dz/` design zips, 2026-06-24)

Landscape is a **short bottom-docked split keyboard** (compact rows — keep it
low; no toolbar). Left half = QWERT/ASDFG/ZXCV+**space** (space is the 5th key on
row 3), right half = YUIOP/HJKL⌫/BNM⏎. The **center console** is a MacBook
Touch-Bar-style strip with three parts:

- **Left:** a rounded-square **trackpad** (labelled), which **pops/enlarges on
  engagement** for finer control. Trackball variant supported.
- **Middle:** the **contextual content strip** — word suggestions in text mode,
  scrolling emoji in emoji mode (centred item primary/bold). Its content is
  driven by the switcher.
- **Right:** the **switcher** `‹ T ›` / `‹ 😀 ›` (top) that changes what the
  middle shows, and **below it a persistent Left Click / Right Click box** so the
  user never has to reach into the middle: **left = select** (or mouse-left in
  Shizuku/cursor mode), **right = options**.

NOT full-height side strips (superseded), NOT the portrait canvas stretched wide,
NOT a tall keyboard, NO toolbar, NO space bar inside the console (rebuilt
2026-06-24). `LANDPORT_CANVAS_H` in HorizKeebService must match buildLandPort().

## Portrait additions (canonical — design zips, 2026-06-24)

The portrait top is **two bands, no Gboard toolbar**:

1. **Suggestion strip** (top) — a horizontally-scrollable strip with **dock
   magnification**: the candidate nearest the centre is largest, the others scale
   and fade progressively toward the edges. It sits on a **gradient that fades
   black→transparent** (the keyboard body is transparent above the keys; the keys
   get their own opaque backdrop) so the app/wallpaper shows through — an
   immersive, more-spacious feel. At rest it shows common starters.
   **Emoji mode:** the magnified strip scrolls emoji **and the key grid becomes
   an emoji category picker** (Smileys/Hands/Animals/Food/Activity/Travel/
   Objects/Symbols/Flags); picking a category scrolls the strip to it.
2. **Function strip** (below) — the "black strip with the trackball in the
   middle": the function keys **shift / ?123 / emoji / menu / settings / mic**
   live on its **left** (large, well-spaced icons), the **glowing cursor control**
   sits **dead-centre** and **`alt`** sits at the **right end**. Replaces the old
   Gboard toolbar.

Then the metallic QWERTY. (Rebuilt 2026-06-24 to match the reference after the
first cut wrongly kept the Gboard toolbar, defaulted the strip to emoji, and
mis-placed the orb against the T key.)

### Portrait refinements (2026-06-25)

- **Cursor control is configurable** (`portCursor` = `orb` | `pad` | `off`): the
  centre control is the violet trackball **orb** (tinted by the trackball colour)
  or an **inset optical pad**, or hidden. It **pops/enlarges on engagement** for
  precision (portrait control grows; landscape pad stays fixed/inset — physical
  feel).
- **Suggestions** always scroll and have a **tunable size** (`suggSize`).
- **Each optional extra row gets its own fret** above it: an **adaptive row**
  (numbers / code symbols / punctuation by context), the number/symbol row, and
  the punctuation row.
- **alt is hold-to-type**: holding `alt` swaps the keycap faces (the corner symbol
  becomes the big glyph, the letter drops to the corner) so you can hold it and
  type the alternates; a quick tap is a one-shot.
- **Colour options**: a global **glyph colour** (alphabets/numbers/symbols) and a
  secondary **glow/accent colour** (suggestions, orb, highlights).
- **WYSIWYG preview** docks at the exact width-derived height/shape of the real
  IME (Settings + home screen), and resizes live as rows/chin change.

### Landscape refinements (2026-06-25)

- **Shorter keys** (rows 108/104/108 in the 3200-wide canvas; `LANDPORT_CANVAS_H`
  = 390) so landscape keys aren't taller than portrait.
- The **centre console is framed in chrome** (top/bottom/side bars in the fret
  material) — no faint frets running across it.
- The console shows **multiple rows** of content and the switcher cycles
  **text / emoji / stickers / GIF**.
- **Space on both thumbs**: left row 3 = `Z X C V ␣`, right row 3 = `␣ B N M ⏎`.
- The trackpad/trackball is **fixed and inset** (does not grow on engage).

## Baseline items (do before/around the phases — needed regardless)

- [x] **Clipboard manager** — on-device recent clips, tap to paste (shipped).
- [x] **One-handed / float mode** — shift split to one side at ~65% width, side
      persisted (6c tuning applied); landscape uses the docked split.
- [x] **Iconify toolbar icons** — bundled inline (no network). Now the
      **Streamline "Sharp"** set (Iconify `streamline-sharp`, CC BY 4.0; credited
      in Settings → About). Sharp 1.5-stroke glyphs; the mic is drawn to match
      (no microphone in the free set).

## New product asks

- [x] **Immersive WYSIWYG Settings** — keyboard preview docked at the bottom of
  the Settings screen; changes apply live. The same preview is the **home
  screen** (`SetupActivity`), on by default, styled to sell, with a 5-step
  first-run **fly-through** (re-openable via the Tour button).
- [x] **Keycap alt symbols opt-in** — optional alt-symbol glyphs printed in each
  keycap corner; holding `alt` swaps the faces so the symbols can be typed in
  place. (Generic naming — no third-party-OS references, for legal hygiene.)
- [x] **Clackpad Pro ($1 one-time)** — the keyboard chin carries a small
  maker watermark by default (today the chin label `BALIGA`; see `docs/BRANDING.md`); a one-time $1 Pro unlock (`proUnlocked`)
  removes it. Everything else is free forever. (Play Billing wiring is a
  follow-up; the `pro_unlocked` flag + watermark logic are in place.)

## Completed phases

- **Phase 1** — package rename, fret/flick removal, trademark scrub.
- **Phase 2** — suggestion ribbon (3-slot, violet primary) below the toolbar.
- **Phase 3** — glide/swipe typing (on-device decoder, violet trail).
- **Phase 4** — rich `VibrationEffect.Composition` haptics + intensity slider.

---

## Phase 5 — On-Device AI Layer (ML Kit GenAI / Gemini Nano)

> **Status:** scaffolding + 5b/5c implemented. `AiEngine.kt` does real ML Kit
> capability detection (chipset pre-check + `checkFeatureStatus`), 5b Rewrite/
> Tone + Fix-grammar via `genai-rewriting`/`genai-proofreading`, and 5c via
> `smart-reply`. All AI UI in keyboard.html gates on `CFG.aiAvailable` (no stub
> UI on unsupported devices). 5a still uses the classical dictionary (no stable
> ML Kit next-word API; AICore generic inference is the future drop-in). On-device
> inference is untestable in CI — verify on a Gemini-Nano phone before release.

**Prerequisites**
- Runtime device-support check via ML Kit GenAI SDK
  (`com.google.android.gms:play-services-mlkit-language-id` / the GenAI
  extension). Graceful fallback to classical n-gram prediction if unsupported.
- Gemini Nano v2 chipsets: Snapdragon 8 Elite, Dimensity 9400, Exynos 2500.
  All others fall back.

**5a. AI next-word prediction**
- Feed `documentContextBeforeInput` into Gemini Nano via ML Kit; return top 3 to
  the suggestion ribbon. Cache per last-word. Target <150 ms; if exceeded, show
  classical candidates and update async.

**5b. Rewrite / Tone toolbar**
- Secondary toolbar above the ribbon (collapsed; expand via a small AI icon at
  the ribbon's right). Options: Rephrase · Shorten · Formal · Casual · Fix
  grammar. Send selection (`before`+`after`, ≤~500 chars) with a task-specific
  system prompt; show result in a preview sheet; "Insert" replaces.
- Unsupported devices: hide the AI toolbar entirely. No stub UI.

**5c. Smart reply / sentence complete**
- At end-of-sentence (trailing `? . !` or emoji) show a single "Complete →" chip
  in the ribbon; tap calls the model with context and inserts a continuation.
- Opt-in in settings, **default off**.

**Data handling:** all on-device; no logging/persist/transmit; keep the data
safety form's "no data collected / shared" true after implementation.

## Phase 6 — Supplementary Features

> **Status:** implemented. 6a code-aware (auto-detect IDE/terminal packages +
> manual ⊞→Code toggle; code-symbol strip; long-press F→false/T→true/N→null…).
> 6b snippets (shortcut=expansion, auto-expand on space; editor in Settings).
> 6c one-handed compact at ~65% width, side persisted. 6d dual-language
> interleaved suggestions with bundled romanized Hindi + Spanish lists.

- **6a. Code-aware mode** — detect `currentInputEditorInfo.packageName` for known
  IDE/terminal apps (`com.termux`, `com.github.code`, `com.microsoft.vscode`).
  Code mode: symbol row (`{ } [ ] ( ) ; : / \` + backtick) above the ribbon;
  long-press letters for code variants (F→`false`, T→`true`/`null`/`undefined`).
  Manual toggle key for undetected apps.
- **6b. Clipboard / snippet manager** — long-press clipboard icon → bottom sheet
  with last 10 clips; pinned custom snippets (`/addr` → saved address), local
  only. No special permissions needed.
- **6c. One-handed compact mode** — toolbar toggle shifts the split fully
  left/right at ~65% width; persist last side; landscape auto-expands full.
- **6d. Dual-language simultaneous typing** — pick two active languages; ribbon
  interleaves candidates from both, ranked by probability; on-device bundled
  dictionaries. Start English + Hindi (Spanish secondary).

## Phase 7 — Compliance & Store Prep

> **Status:** docs written (`docs/privacy.md`, `docs/data-safety.md`); privacy
> policy linked in Settings → About (the house policy is at asystemofcells.com/privacy;
> a Clackpad-specific page is still to be hosted). Build hygiene: no input-text logging anywhere; `lintDebug` clean
> (no SecurityDetector findings). minSdk 28; Composition haptics guarded by
> SDK_INT ≥ S.

- **7.1 Privacy policy** — explicit: no keystrokes off-device; nothing
  collected/stored/shared; AI runs on-device. Host at a stable URL
  (today `asystemofcells.com/privacy`, the house policy). Link in Play listing + Settings → About.
- **7.2 Data safety form** — collected: None; shared: None; not collected, not
  shared; deletion N/A.
- **7.3 Build / release hygiene** — `minSdk ≥ 23`; `Composition` guarded by
  `SDK_INT >= S`; strip debug logging that could surface input text; run
  `./gradlew lint` and fix `SecurityDetector` warnings.
