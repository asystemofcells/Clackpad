# Clackpad — STATE

> Living state index. `SCOPE.md` is the full product brief/roadmap; this is the short "where we are". When they disagree, this file is newer.

## Current state (v0.9.0, Play closed-testing prep, billing wired, Phases 1–6 done, 5a next-word pending)

- Split-QWERTY Android IME (`com.clackpad.ime`) — WebView (`assets/keyboard.html`) + Kotlin `InputMethodService`. Own design language, no Hyle dependency.
- **Phases 1–4 done:** package rename + trademark scrub, suggestion ribbon, glide/swipe typing, `VibrationEffect.Composition` haptics.
- **Phase 5 (on-device AI):** 5b Rewrite/Tone + Fix-grammar (ML Kit GenAI) and 5c smart-reply implemented and gated on `CFG.aiAvailable`; **5a AI next-word still on the classical dictionary** (no stable ML Kit next-word API).
- **Phase 6 done:** code-aware mode, snippets, one-handed compact, dual-language suggestions.
- **Hardening audit (33 confirmed findings fixed):** ctrl/shift pointercancel latch (the dead-keyboard/field-wipe/frozen-strip bug: stuck ctrl turned letters into swallowed combos, x=cut, v=paste) — cancels now clear the hold flag, combos whitelist a/c/v/x/z/y with fall-through typing, modifiers reset per field and repaint after rebuilds; input restarts no longer wipe the typing context (onFieldStart restarting flag) and pushConfig dedups so restarts stop rebuilding the DOM mid-gesture; scrub-clear suppressed during glide; quick-pull: 140ms flick guard, one active pull, long-press interlock, buffer bookkeeping on inserts; backspace resyncs curWord across boundaries; acceptWord empty-word guard; autocorrect-revert on immediate backspace (restores the as-typed word and learns it ×2), autocorrected words are never learned as vernacular; Kotlin: selectWord absolute indices, clearField on main thread, WebView destroy on replace, per-field flags re-pushed after page load, chin_text newline + backslash escaping in both config builders, restore-import sanitization, clipboard store as JSON array with synchronized access.
- **Autocorrect overhaul:** base lexicon extended from 769 to ~10k frequency-ranked words (Google Trillion Word Corpus 10k, inline `WORDS_EXT`) — the tiny dict was why everyday words (attached, situation) neither corrected nor suggested. New `multiAdjFix`: same-length multi-substitution fixes where slips are adjacent keys (qttqched→attached; one non-adjacent slip tolerated on long words: situqtiok→situation). TYPO map extended (contractions arent/theyre/…, confident 3-letter slips ans→and). Autocorrect now fires at EVERY word boundary: space, enter, sentence punctuation, spacebar comma/period pulls, strip punctuation. Glide two-option ribbon: plain text + visible divider (pill/"circle" backgrounds removed; sticky :hover fixed). Spacebar SLIDE-REVEAL: pulling the cap slides it physically aside exposing an accent well with a white glyph per direction (, . EN·XX ✱), armed-brightening at the trigger threshold; etched status glyphs now opt-in (`state_glyphs`). Landscape trackpad click buttons: without Shizuku they were no-ops — first tap now offers (asks, never silently) to convert them to Copy/Paste (`tp_click_mode`).
- **Your Vernacular (6e):** on-device learning of the user's own words — counted as typed (pre-autocorrect) at word boundaries, promoted after 3 sightings into suggestions + shielded from autocorrect/typo-map. Scoped per LANGUAGE (bucket follows lang2) and per APP (app-local counts lead that app's ranking; flick UP on the spacebar pauses/resumes the layer per app, pull DOWN toggles the second suggestion language). Store: size-capped `{_offApps, "<lang>", "<lang>@<pkg>"}` JSON in prefs; never learned in password/no-suggestion fields (`setFieldSensitive`/`setFieldApp` pushed per field). Settings → Typing → "Your Vernacular": toggle, tap-to-forget chips, forget-all.
- **Quick-pull menus:** hold a function-strip icon and pull down — a reveal blooms over the keys and shows one item at a time; sliding back up cancels, lifting commits. Per-icon specs (`QP_SPECS` in `keyboard.html`): clipboard = last 3 clips, emoji/symbols/punctuation = fine-stepped scroll through many with a position counter, one-handed = pick a mode. Shift is excluded (own press logic). Reveal style is user-selectable (Settings → Appearance → Quick-pull Reveal, `quick_pull_fx`): fog (key-colorway mist, default), glow (always white), material (keycap-colour disc growing from centre). Plain taps keep each icon's normal action. Portrait only.
- **Phase 7 (compliance):** `docs/privacy.md` + `docs/data-safety.md` written; policy linked in Settings → About (host at `mdhv.xyz/clackpad/privacy` before submission). No input-text logging; data safety = no data collected/shared.
- **Pro / billing:** `proUnlocked` flag + `mdhv.xyz` chin watermark logic in place; Play Billing wired for the $1 one-time unlock.

## Next steps

- 5a AI next-word via on-device inference once a stable API lands (AICore drop-in).
- Host the privacy policy at `mdhv.xyz/clackpad/privacy` before Play submission.
- Finalize signed-release keystore + Play closed-testing track.
- Multi-platform porting plan (a plan only, nothing built): [`docs/PORTING_PLAN.md`](docs/PORTING_PLAN.md).

## Owner-verified

- On-device inference (Gemini Nano 5b/5c), haptics, and all IME runtime behaviour are **owner-verified on a real device** — the build env has no device/emulator and cannot exercise them.
