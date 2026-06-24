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
- Do **not** decompile or extract assets from BlackBerry's APK (legal hygiene
  before commercial launch). The fret/flick-up prediction concept is
  BlackBerry's (BB10) and was **removed** for patent FTO reasons.
- No `BlackBerry / Passport / Bold / KEYone / KEY2 / BB10 / PRIV` references in
  user-facing strings, and no "fret" as a prediction-UI term.
- Play Store data safety: **No data collected. No data shared.**

## Landscape design (canonical — see scratchpad `land.png`)

Landscape is **two full-height side strips pinned to the left and right screen
edges, with the user's app visible in the centre** (the immersive console look):

- **Left strip:** QWERT / ASDFG / ZXCV (5-col left half) + alt/shift/SPACE +
  a large **joystick** below.
- **Right strip:** YUIOP / HJKL+⌫ / BNM+⏎ (right half) + shift/⏎ + a large
  **trackpad** (CLICK / ALT) below.
- **Centre:** the app shows through (requires the two overlay windows).

NOT a bottom-docked bar, and NOT the portrait canvas stretched wide. Per Phase
6c, one-handed compact mode is a *portrait* feature; rotating to landscape
auto-expands to the full side-strip layout.

## Baseline items (do before/around the phases — needed regardless)

- [x] **Clipboard manager** — on-device recent clips, tap to paste (shipped).
- [x] **One-handed / float mode** — shift split to one side (shipped; needs the
      6c tuning: ~65% width, persist side, landscape auto-expands full).
- [x] **Iconify toolbar icons** — replaced hand-drawn SVGs with the Lucide set
      (bundled inline, no network).

## New product asks

- [x] **Immersive WYSIWYG Settings** — keyboard preview docked at the bottom of
  the Settings screen; changes apply live. The same preview is the **home
  screen** (`SetupActivity`), on by default, styled to sell, with a 5-step
  first-run **fly-through** (re-openable via the Tour button).
- **OS7-style symbols opt-in** — optional BlackBerry-OS7-style symbol glyphs on
  the keycaps; enabling it also surfaces a **symbols key** in the
  trackpad / digital-buttons row.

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

## Phase 6 — Supplementary Features (after Phase 5)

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

- **7.1 Privacy policy** — explicit: no keystrokes off-device; nothing
  collected/stored/shared; AI runs on-device. Host at a stable URL
  (e.g. `mdhv.xyz/clackpad/privacy`). Link in Play listing + Settings → About.
- **7.2 Data safety form** — collected: None; shared: None; not collected, not
  shared; deletion N/A.
- **7.3 Build / release hygiene** — `minSdk ≥ 23`; `Composition` guarded by
  `SDK_INT >= S`; strip debug logging that could surface input text; run
  `./gradlew lint` and fix `SecurityDetector` warnings.
