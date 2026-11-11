# Clackpad — JS ⇄ Kotlin bridge contract

> Per `CLACKPAD_BUILD_PLAN.md` §8.2: every `@JavascriptInterface` method lands
> here in the same commit as its JS caller, with privacy implications noted.
> Seeded from the Phase 0 recon (`docs/ARCHITECTURE_NOTES.md` §1); updated as
> bridge methods are added, changed, or removed in later phases.

Two implementations exist under the same JS-visible name `"AndroidBridge"`:
**`HorizKeebService.AndroidBridge`** (the real IME) and **`PreviewBridge`**
(Settings live preview / home-screen showcase — mostly no-ops, see
`ARCHITECTURE_NOTES.md` §1.2 for the handful of real divergences). This file
documents the real bridge; assume Preview no-ops unless noted.

## Current surface (88 `@JavascriptInterface` methods on `HorizKeebService`, measured from the source by `host-contract/inventory.mjs` and enforced by `host-contract/test/contract.test.js`; the figure "64" this heading carried until K0.1 was the narrative tally at the 312f935 merge and left out 22 methods that were already shipping and are now in the table below. Narrative history, not a literal sum: 59 methods, +9 as of Phase 5 P5.1, +2 as of Phase 6 P6.1, +2 as of Phase 8 (P8), +3 as of Phase 8 (P8.1), +2 as of the P8/P8.1 review follow-up, then the 312f935 merge brought in +4 (`saveLearnedWords`/`setLang2`/`lastLang2`/`setTpClickMode`) and removed P6.1's `learnWord` (net +3, and `learnedWords()` was redeclared with a new shape — see below); P5.2/P5.3/P6.2/P6.3/P6.4 add none; Phase 7 adds none; layer 2 (learned phrasing) adds none, by design — reuses `learnedWords`/`saveLearnedWords` under a reserved `"_pairs"` key, see that entry below. This running tally is a narrative of deltas as landed, not a literal running sum — verify the actual count with `grep -c '@JavascriptInterface'` if it matters.)

P2.1 added no new `@JavascriptInterface` methods — it gates four existing
ones (`textBeforeCursor`, `textAfterCursor`, `aiRewrite`, `aiComplete`,
`startVoice`) on a new `currentPrivateMode` flag, and adds one new
**Kotlin → JS push** (`setPrivateMode`, not JS-callable — see the dedicated
section below).

P2.2 also added no new `@JavascriptInterface` methods, but changed two
existing ones' behavior/signature: `clipHistory()`'s returned JSON shape
changed from an array of plain strings to an array of `{id,text,at,sensitive}`
objects (and now filters out expired entries — see the table below), and
`clipDelete`'s parameter changed meaning from the clip's raw text to its
`id`. **This is a breaking change to that parameter's semantics** — noted
here per bridge discipline even though the method name/arity didn't change.
`PreviewBridge.clipDelete`'s parameter was renamed to match (still a no-op).

P2.3 added one new method, **`clipPin`**, and extended `clipHistory()`'s
per-item shape with a `pinned` field: `{id,text,at,sensitive,pinned}`. See
both rows below.

P5.1 added nine new methods for the trackpad editing-mode overlay
(`selectLine`, `selectParagraph`, `extendSelection`, `deleteWord`,
`deleteLine`, `moveCursorBy`, `moveCursorLine`, `pageScroll`,
`getSelectionInfo`) — no Kotlin → JS pushes, no changes to existing methods.
See the table below and the Phase 5 entry in "Changes by phase."

P5.2 and P5.3 add no new `@JavascriptInterface` methods and change no
signatures — see their own "Changes by phase" entries below for what
changed on the JS/caller side and in Kotlin doc comments only.

| Method | Params → Returns | Throws | Privacy implications |
|---|---|---|---|
| `commitText` | `text: String` → `Unit` | — | Commits into whatever field is focused. Deliberately NOT gated on password/incognito fields — the user must still be able to type into a password field; P2.1 gates the *reads* (AI context) and *reactive* features (voice), not committing keystrokes. **P8.1 review follow-up: this is the AUTHORED path.** It calls `noteAuthored()`, i.e. it tells the recovery buffer's authorship ledger "the keyboard typed these characters". Only call it for text the keyboard actually produced — see `commitPastedText`/`restoreChar` for the other two provenances. `tests/recovery-source.test.js` enumerates every `noteAuthored()` call site so a new one is a conscious decision. |
| `commitPastedText` | `text: String` → `Unit` | — | **P8.1 review follow-up.** Same `InputConnection.commitText` as `commitText`; the only difference is the ledger effect, which is `clearAuthored()` — the same treatment `keyCombo('v')` (system paste) already gets. For text the keyboard did **not** author: the scrub-clear Undo (which puts back `clearField()`'s whole-field snapshot, autofill and pre-existing content included), Clipboard-tab and clip-strip pastes, and Recovery-tab restores. Privacy: strictly *reduces* what the buffer can hold; reads nothing. Emits no `touch2char` sample (a panel tap is not a keystroke). Implemented on `PreviewBridge` as a plain insert — `keyboard.html`'s `commitForeign()` has no `commitText` fallback by design. |
| `restoreChar` | `ch: String` → `Unit` | — | **P8.1 review follow-up.** The put-back half of swipe-to-delete (`attachSwipeGesture` / `attachLandSwipeDelete` call `deleteBack()` travelling left and this travelling right). Un-records the character from the ledger's still-open coalescing loss instead of sealing it, so a delete that the same gesture immediately reversed leaves no recovery entry. Falls back to ordinary authorship when the character is not the head of the open loss. Privacy: strictly *reduces* what the buffer can hold; reads nothing. Also on `PreviewBridge` as a plain insert. |
| `typeKey` | `ch: String` → `Unit` | — | Same as `commitText` (including the ledger effect), via a real KeyEvent when possible. |
| `deleteBack` | — → `Unit` | — | none |
| `moveCursor` | `steps: Int` → `Unit` | — | none |
| `moveCursorVert` | `steps: Int` → `Unit` | — | none |
| `keyCombo` | `ch: String` → `Unit` | — | none |
| `selectWord` | — → `Unit` | — | none |
| `selectExtend` | `steps: Int` → `Unit` | — | none. Pre-P5.1, char-only (no granularity). As of **P5.2**, `attachOrb`'s select-drag gesture no longer calls this (moved to `extendSelection`, see below) — still called by `attachSwipeGesture`'s separate `cursorModeOn` select-drag path, left unchanged, see the P5.2 changelog entry's scope note. |
| `selectAll` | — → `Unit` | — | none |
| `pressEnter` | — → `Unit` | — | Delegates to `performEnter()` (shared with the P1.2 fallback keyboard as of Phase 1). |
| `onArrowStart` | `direction: String` → `Unit` | — | none |
| `onArrowEnd` | — → `Unit` | — | none |
| `onTrackpadDelta` | `dx, dy: Float` → `Unit` | — | none |
| `onTrackpadClick` | `secondary: Boolean` → `Unit` | — | none |
| `pointerReady` | — → `Boolean` | — | none |
| `padMove` | `dx, dy: Float` → `Unit` | — | Moves the real system pointer (Shizuku) — could nudge focus/state in other apps. |
| `padClick` | `secondary: Boolean` → `Unit` | — | Same as above. |
| `padScroll` | `dx, dy: Float` → `Unit` | — | Same as above. |
| `padPinch` | `factor: Float` → `Unit` | — | Same as above. |
| `volumeAdjust` | `dir: Int` → `Unit` | — | none |
| `wordJump` | `dir: Int` → `Unit` | — | none |
| `setColorway` | `cw: String` → `Unit` | — | Persists a pref (cosmetic only). |
| `setOneHand` | `mult: Int, side: String` → `Unit` | — | Persists prefs (cosmetic only). |
| `setFloatMode` | `on: Boolean` → `String` (`"ok"` \| `"screen_reader"` \| `"fallback"`) | — | **P8.** none — reads no field content, never touches the `InputConnection`; only changes the geometry of the IME's *own* window (no new window, no permission). Returns a status token rather than `Unit` so the keyboard can explain a refusal in ONE round trip instead of polling a second bridge call for the reason; that means it runs **synchronously on the WebView JS thread**, so it does only cheap thread-safe checks (`SharedPreferences` read/write; `AccessibilityManager.isTouchExplorationEnabled`, a cheap binder read) and defers all window/view work to `handler.post`. Precedent for a value-returning `@JavascriptInterface`: `clearField()`, `clipHistory()`. Refuses (`"screen_reader"`) while TalkBack/touch exploration is on and (`"fallback"`) while the pure-Kotlin recovery keyboard is engaged — see `floatBlockReason()`. **Not implemented on `PreviewBridge`** (deliberate — see the P8 entry below). |
| `setFloatPreset` | `i: Int` (0 small · 1 medium · 2 large) → `Unit` | — | **P8.** none. No-op unless currently floating. Mirrors the Kotlin chrome bar's own S/M/L control; the `float_preset` SharedPreferences key (a **String** pref, `"0"`/`"1"`/`"2"`, because `SettingsActivity.carSelect` reads/writes String prefs) is the single source of truth for both surfaces. **Not implemented on `PreviewBridge`.** |
| `clearField` | — → `String` (old text) | — | Returned text is only used for JS-side undo, held in memory, never persisted or transmitted. |
| `clipHistory` | — → `String` (JSON array of `{id,text,at,sensitive,pinned}` objects, newest first) | — | **Returns clipboard history contents to JS.** `at` is capture time (epoch ms). `sensitive` (P2.2) is a heuristic classification (`ClipSensitivity.kt`: Luhn-valid card-number-shaped digit runs, bare 4–8 digit OTP-shaped runs, long mixed-case+digit no-whitespace token-shaped strings) the caller MUST render masked (•••• + explicit reveal tap), not plain text — see `keyboard.html`'s `buildClipboard()`. `pinned` (P2.3) is toggled via `clipPin` and exempts the item from expiry (below) — the JS panel sorts pinned items to the top. Expired, non-pinned entries (per the `clip_expiry` setting) are purged server-side before this returns — see `purgeExpiredClips()`. **P2.2: nothing is captured into this store at all while the field focused when the copy happened is in `currentPrivateMode`** — see `pushClip()`'s privacy note for the important caveat that this listener is global and not always attributable to a specific field. |
| `clipDelete` | `id: String` → `Unit` | — | Mutates clipboard history. **P2.2: parameter changed from the clip's raw text to its `ClipItem.id`** (ids are stable per-capture, independent of text, so this also works correctly on masked/sensitive entries the caller never displayed in plain text). |
| `clipClear` | — → `Unit` | — | Clears clipboard history — unscoped, wipes pinned items too. |
| `clipPin` | `id: String, pinned: Boolean, revealed: Boolean` → `Unit` | — | **P2.3.** Pins/unpins a clip so `purgeExpiredClips()` skips it regardless of age. Mutates clipboard history (same store as `clipDelete`). If `pinned=true` and the item is `sensitive`, this no-ops unless `revealed=true` — Kotlin has no notion of "revealed" on its own (that's an ephemeral, JS-only, panel-session concept — see `keyboard.html`'s `revealedClipIds`), so `revealed` is the caller's self-reported signal; this is a defense-in-depth backstop, not a guarantee, matching every other JS-reported signal in this bridge. Unpinning is always allowed regardless of `revealed`. The JS UI (`buildClipboard()`) already hides/disables the pin action on a masked-and-not-yet-revealed card, so in practice this path is rarely exercised, but it's the actual boundary. |
| `openSettings` | — → `Unit` | — | none |
| `startVoice` | — → `Unit` | — | Toggles on-device voice dictation. **P2.1: no-ops (does not start listening) while `currentPrivateMode` is true** — password field, `IME_FLAG_NO_PERSONALIZED_LEARNING` (Chrome/Firefox incognito), or a P2.4 force-incognito app rule. JS also skips the call client-side (see `keyboard.html`'s voice tab), but this Kotlin-side check is the actual boundary. |
| `vibrate` | `type: String = "key"` → `Unit` | — | none |
| `aiSupported` | — → `Boolean` | — | **Store flavors (`docs/ARCHITECTURE_NOTES.md` §15):** on `foss`, `AiEngine.isSupported()` always contributes `false` (ML Kit/AICore excluded from that flavor's dependency graph) — the method still returns `true` if BYO-AI or the downloaded local model is enabled, same OR-logic as `play`. No signature/shape change either flavor. |
| `aiRequestSupport` | — → `Unit` (async `onAiSupport`) | — | **Store flavors:** on `foss`, `AiEngine.checkSupport()` is a stub that always calls back `false` — no signature/shape change. |
| `textBeforeCursor` | `n: Int` (clamped 1–2000) → `String` | — | **Returns field content to JS**, used as AI context. **P2.1: returns `""` while `currentPrivateMode` is true** (password field / incognito imeOptions flag / P2.4 force-incognito app rule) — independent of whether JS itself chose not to call it. |
| `textAfterCursor` | `n: Int` (clamped 1–2000) → `String` | — | Used for AI context AND (separately) auto-pair overtype detection. **P2.1: returns `""` while `currentPrivateMode` is true**, same as `textBeforeCursor`. JS's auto-pair caller does not additionally gate this client-side (see `keyboard.html` `autoPairHandle` comment) — it relies on this Kotlin-side `""` and degrades gracefully (stops overtype-stepping, still inserts a fresh pair). |
| `aiRewrite` | `text: String, tone: String` → `Unit` (async `onAiRewrite`/`onAiError`) | — | May route to a BYO remote endpoint (opt-in, user-configured) — see P2.5 below for the definitive network-call-site list (this doc previously said "besides Tenor GIF search"; **P2.5 confirmed Tenor GIF search does not exist anywhere in this codebase — that was a stale/incorrect claim in this file, not a real feature**; corrected here). On-device/local-model paths never leave the device. **P2.1: no-ops entirely while `currentPrivateMode` is true** (no network call, no on-device inference, no callback fires). **Store flavors:** when neither BYO-AI nor the local model is enabled, the fallback `AiEngine` call on `foss` always resolves `onAiError("model unavailable on this device")` — the identical message `play`'s real `ensureReady()` uses for its own unsupported-device path, so JS can't distinguish the two cases. |
| `aiComplete` | `context: String` → `Unit` (async `onAiComplete`) | — | Same routing/privacy notes as `aiRewrite`. **P2.1: no-ops while `currentPrivateMode` is true**, same as `aiRewrite`. **Store flavors:** the `AiEngine.smartReply()` fallback on `foss` always resolves `onAiComplete("[]")` (empty list) — same shape as a real "no suggestions" response on `play`. |
| ~~`learnWord`~~ | — | — | **REMOVED at the 312f935 merge.** Was P6.1's write path into the now-deleted `PersonalDict.kt` store. 6e's "Your Vernacular" (`vernObserve()`/`vernSave()` in `keyboard.html`, writing through `saveLearnedWords` below) is the one learned-word system now — see the merge changelog entry below and `docs/ARCHITECTURE_NOTES.md`'s layer-2/merge section. Do not reintroduce this method or a second learned-word store. |
| `learnedWords` | — → `String` (JSON object, NOT the old array) | — | **Redeclared at the 312f935 merge — this is a shape change, not just an implementation swap.** P6.1's version returned a JSON **array** of learned words, most-frequent first. 6e's version (the one that won, kept the method name) returns the raw `VERN_STORE` JSON **object** string: `{_offApps:[…], "<lang>":{word:count}, "<lang>@<pkg>":{word:count}, _pairs:{…}}` — see `keyboard.html`'s `vernLoad()`/`vernFlush()`. A caller still expecting an array (e.g. a stale `PreviewBridge` implementation) is a bug; `PreviewBridge.learnedWords()` returns `"[]"`, which is that stale shape and does not reflect the real bridge — noted, not fixed here (Preview never meaningfully exercises the vernacular UI). Read-only; feeds `keyboard.html`'s `applyDict()`/`vernPromoted()`/`vernPairPromoted()`. **Deliberately NOT gated on `currentPrivateMode`** — same reasoning P6.1's version had (vocabulary already learned from PAST, already-vetted-non-private typing; the real write-time boundary is `fieldSensitive`/`vernAppOff()`/`CFG.vernacular` inside `vernObserve()`, mirroring `learnWord`'s old contract), same class as `clipHistory()`. **Post-review fix (task #17 review):** `SettingsActivity`'s per-word "forget" chip only ever purged the flat `<lang>`/`<lang>@<pkg>` buckets it reads via this method, never the `_pairs` bucket nested one level down — a forgotten word kept living inside `_pairs` and kept surfacing/protecting through the layer-2 pair path. Fixed by `SettingsActivity.purgeWordFromPairs()`, called from the same tap handler that purges the flat buckets, before the blob goes back through `saveLearnedWords` below — see `docs/ARCHITECTURE_NOTES.md` §13.6's "Post-review fixes" for the full writeup. |
| `saveLearnedWords` | `json: String` → `Unit` | — | **New at the 312f935 merge** (brought in from 6e's parallel line — see the changelog entry below). Persists the whole `VERN_STORE` blob `learnedWords()` reads back, replacing P6.1's per-word `learnWord()` fire-and-forget writes with one JSON blob write, debounced client-side 1200ms (`keyboard.html`'s `vernSave()`). Validated as a well-formed JSON object (`org.json.JSONObject` parse) and size-capped — **131072 bytes as of layer 2** (raised from the merge's original 65536; see that entry) — silently no-ops (does not throw, does not partially write) on either failure. No `currentPrivateMode` check inside this method itself: the real boundary is client-side, the same `fieldSensitive`/`vernAppOff()`/`CFG.vernacular` gates `vernObserve()` already checks before anything is ever added to the in-memory buckets this method serializes — there is nothing sensitive left to gate by the time this is called. **Post-review fix (task #17 review):** `SettingsActivity`'s per-word forget now writes a blob through this method with the matching `_pairs` entries already purged (see the `learnedWords` row above) — previously the write here persisted the `_pairs` residue right back to disk unchanged. |
| `setLang2` | `v: String` → `Unit` | — | **Pre-existed on 6e's line; brought into this branch at the 312f935 merge along with a behavior fix.** Persists the spacebar-pulldown second-language pick (`lang2` pref) and remembers the last non-off pick (`lang2_last`) for the toggle-back gesture. **Merge fix: the allow-list was widened from 7 to all 11 languages** (`hi,es,fr,de,it,pt,nl,pl,tr,id,ro`) to match Settings' `langChips` and `keyboard.html`'s `LANG2_CODES` — before the merge, this branch's version silently rejected `nl`/`pl`/`tr`/`id`/`ro` from the spacebar gesture even though Settings already offered them and the dictionaries already existed (this branch's lazy-fetch `lang_<code>.json` files, kept over the other line's inline dictionaries — see the changelog entry). Any value outside the 11-code allow-list (including malformed input) is a silent no-op. |
| `setDictLang` | `v: String` → `Unit` | — | Persists the Dictionary tab's lookup language. A separate pref from `lang2` on purpose: `lang2` is the other language the user types in and drives autocorrect, this is the language of the word being looked up. Added on `main`; the Settings preview bridge declares it as a no-op. |
| `reportBootFailure` | `stage: String, err: String` → `Unit` | — | FIX-CRASHES F1. The only way a renderer-side build failure reaches Kotlin: records it and activates the fallback keyboard. Posts to the main thread and never throws. Added on `main`. |
| `reportJsError` | `kind: String, err: String` → `Unit` | — | FIX-CRASHES F1. Non-fatal JS error (`window.onerror`, unhandled rejection): records only, never escalates. Added on `main`. |
| `keyboardReady` | `mode: String` → `Unit` | — | HEALTH-RECOVERY H1. "I have drawn a keyboard", fired on every render so the watchdog can be re-armed. Added on `main`. |
| `lastLang2` | — → `String` | — | **New at the 312f935 merge** (brought in from 6e's parallel line). Read-only complement to `setLang2`'s `lang2_last` write — lets the spacebar pull-down preview and `langSwitch()`'s toggle-back (`keyboard.html`) know which language to switch back TO after the second language was turned off, without keyboard.html needing to remember it itself across a WebView reload. |
| `setTpClickMode` | `v: String` → `Unit` | — | **New at the 312f935 merge** (brought in from 6e's parallel line). Persists whether the trackpad's click button acts as a mouse click (Shizuku pointer injection) or a Copy/Paste shortcut pair — the in-keyboard one-time offer `keyboard.html` shows the first time the trackpad's click affordance would otherwise be ambiguous. Only `"mouse"`/`"shortcuts"` are accepted; anything else is a silent no-op (the pref keeps its previous value, defaulting unset until the offer is answered). |
| `gifList` | — → `String` (JSON array) | — | Lists the filenames of the GIFs in the app-private `gifs/` folder, newest first: the user's own imports (and saved online inserts) **and the 16 bundled default GIFs**, which `DefaultGifs` seeds there on first run as `default_<slug>.gif` (see `docs/DEFAULT_GIFS.md`; the call waits for a still-running first-run copy, so it never returns a half list). Filenames only; no network. |
| `insertGif` | `name: String` → `Unit` | — | Reads a local file, served via `FileProvider`; path-containment-checked against `gifsDir()`. |
| `insertSignature` | `dataUrl: String` → `Unit` | — | Decodes and writes a local PNG file; no network. |
| `recognizeInk` | `payload: String` → `Unit` (async `onInkResult`) | — | Runs ML Kit Digital Ink recognition on-device; the model itself may require a one-time download (one of two ML Kit SDK-internal egress paths — see P2.5 below for the full list). **Store flavors:** ML Kit Digital Ink is excluded from `foss` entirely (its model can only download via a Play-services API `foss` doesn't have — see `docs/ARCHITECTURE_NOTES.md` §15.2); `InkRecognizer.recognize()` on that flavor always calls `onError()`, matching `play`'s own already-graceful failure on a Play-less device. |
| `selectLine` | — → `Unit` | — | **P5.1.** Selects the line the cursor is on (nearest `\n` each side, or field start/end), via relative Shift+DPAD key events, not `setSelection` — see `HorizKeebService`'s P5.1 section-header comment for why. A field with no `\n` anywhere falls back to select-all. Capped at `MAX_LINE_NAV` (400) chars each direction to bound key-event flood on a very long line — an honest, documented limit, not a silent wrong answer. |
| `selectParagraph` | — → `Unit` | — | **P5.1.** Same mechanism as `selectLine`, bounded by blank lines (`\n\n`) instead of single `\n`. Doesn't special-case `\r\n` (documented, deliberately unhandled edge case). |
| `extendSelection` | `granularity: String ("char"\|"word"\|"line"), direction: Int (-1/1)` → `Unit` | — | **P5.1**, signature unchanged by **P5.2**. One Shift(+Ctrl)+DPAD key event pair per call — cheap enough for P5.2's drag gesture to call rapidly, rAF-throttled/coalesced on the JS side (see the P5.2 changelog entry), not batched with a Kotlin-side steps parameter. Anchor/focus tracking is NOT hand-rolled; relies on the focused app's own baseline Shift+arrow text-editing behavior. Unknown granularity is a silent no-op. As of P5.2 this is also the method `attachOrb`'s double-tap-then-drag select gesture calls (superseding its previous direct use of `selectExtend` below for that one call site). |
| `deleteWord` | `direction: Int (-1/1)` → `Unit` | — | **P5.1.** Deletes the word before/after the cursor via a manual char-class boundary scan (same word-char rule as `selectWord`) + one `deleteSurroundingText` call — chosen over Ctrl+Backspace/Delete KeyEvents because `deleteSurroundingText` is part of the mandatory `InputConnection` contract and so degrades gracefully everywhere, unlike a Ctrl-modified KeyEvent which only works if the receiving app chose to wire that up. |
| `deleteLine` | — → `Unit` | — | **P5.1.** Deletes the current line's own content (reuses `selectLine`'s boundary scan) via one `deleteSurroundingText` call. Deliberately does not also eat the trailing newline (doesn't merge with the next line). |
| `moveCursorBy` | `granularity: String ("char"\|"word"\|"line"\|"doc"), direction: Int (-1/1)` → `Unit` | — | **P5.1.** "char"/"line" match `moveCursor`/`moveCursorVert`'s existing per-step behavior; "word" reuses `wordJump`'s exact Ctrl+DPAD technique; "doc" sends Ctrl+Home/End — the generic convention, not a manually-computed true document boundary (no `InputConnection` API exposes a field's true total length safely). Unknown granularity is a silent no-op. |
| `moveCursorLine` | `direction: Int (-1/1)` → `Unit` | — | **P5.1.** Home/End (`KEYCODE_MOVE_HOME`/`MOVE_END`, no modifier) — jumps to the start/end of the current line. Kept separate from `moveCursorBy`'s "line" granularity (which means vertical line-to-line movement, matching `moveCursorVert`) rather than overloading that enum with a fifth meaning. |
| `pageScroll` | `direction: Int (-1/1)` → `Unit` | — | **P5.1.** Page Up/Down (`KEYCODE_PAGE_UP`/`PAGE_DOWN`). Plain short `EditText`s have no "page" concept and will likely ignore this harmlessly; aimed at code editors, browsers, and other apps with real scrollable multi-page text. |
| `getSelectionInfo` | — → `String` (JSON `{start,end,hasSelection,lineStart,lineEnd}`) | — | **P5.1.** Read-only display data for the editing overlay — `start`/`end` are the focused app's own `ExtractedText.selectionStart/End` reported as-is (not a verified true absolute document offset); `lineStart`/`lineEnd` are in that same coordinate space. All fields are `-1`/`false` (explicit "unknown", never a guessed `0`) if the app won't answer `getExtractedText`. Never gated on `currentPrivateMode` — returns only integers/booleans, never field text. **Never feed these numbers into a `setSelection` call** — use the other P5.1 methods to actually move/extend selection. |
| `recoveryHistory` | — → `String` (JSON array of `{id,text,at,kind}`, newest first) | **No** | **P8.1.** The in-memory typed-content recovery buffer. `at` = capture time (epoch ms); `kind` is `"delete"` or `"leave"` and drives the card's footer wording only. Seals any still-open coalescing loss and purges expired entries before returning — one of the sweep points (capture / read / field-leave, plus a scheduled sweep armed on each push; see the review-follow-up entry below). **SCOPED TO THE FOCUSED APP:** only entries captured in the currently focused field's package are serialised — a draft typed in one app is invisible (and therefore un-insertable) from inside another. The source package is never *displayed*; it is a filter, not a label. **Reads no field text: the entries come from a Kotlin-side authorship ledger, and no capture site in the P8.1 block calls `getExtractedText`/`getTextBeforeCursor`/`getTextAfterCursor`** (guarded by `tests/recovery-source.test.js`). The caller MUST render **every** entry masked with an explicit reveal tap — unlike `clipHistory()` there is no per-item `sensitive` flag, because there is no unmasked case: every entry is verbatim text the user typed and did *not* choose to save. **Returns `[]` while `currentPrivateMode` is true.** This deliberately breaks with `learnedWords()`/`clipHistory()`'s "reads of already-vetted past data are ungated" convention — see the changelog entry below for why. Entries are not deleted by the gate; they reappear on leaving the private field, subject to TTL. **Returns `[]` when `recovery_window` is `"off"` (the default).** |
| `recoveryDelete` | `id: String` → `Unit` | No | **P8.1.** Forgets one entry by its `RecoveryItem.id` — locally generated, never derived from the text (same rationale as `ClipItem.id`), so this works on an entry the caller has only ever displayed masked. |
| `recoveryClear` | — → `Unit` | No | **P8.1.** Wipes the whole buffer, including the open coalescing window and the live ledger. Unscoped and unconditional, matching `clipClear()`'s "deliberate, explicit, user-initiated wipe-everything" framing. There is no pinning to exempt anything from it, by design. |
| `speak` | `text: String` → `Unit` | — | Speaks the text through on-device `TextToSpeech`, queued; blank text is ignored. JS calls it only when speech echo is on. No network. |
| `openUri` | `uri: String` → `Unit` | — | Launches an `ACTION_VIEW` intent for the URI (tel:, mailto:, geo:, calendar) from the smart-action chips, in a new task. The URI is whatever JS passes; the receiving app sees it. A host must restrict schemes. |
| `copyToClipboard` | `text: String` → `Unit` | — | Writes the text to the system clipboard without inserting it (e.g. a generated password). It does not go into clip history from this call. |
| `deleteForward` | — → `Unit` | — | Deletes the character after the cursor, or the selection if one exists. Marks a self-edit like `deleteBack`. |
| `keyComboShift` | `ch: String` → `Unit` | — | Ctrl+Shift+key: looks up the user's `ctrl_shift_combos` pref and performs the mapped action. Mirrors `keyCombo`. |
| `selectStart` | — → `Unit` | — | Begins a drag-select: anchors at the live caret read through `getExtractedText`. Reads field offsets, not the text, into native state only. |
| `syncContext` | — → `Unit` | — | One-shot: reads up to 80 characters before the cursor and pushes them to JS as `onCursorContext` once a trackpad drag ends. The text goes to the keyboard's own WebView only. |
| `hideKeyboard` | — → `Unit` | — | Dismisses the keyboard and records that the user collapsed it. |
| `addNeverCorrectWord` | `w: String` → `Unit` | — | Adds a word to the persistent never-correct list (letters and apostrophes, up to 32; anything else is ignored). Persists locally. |
| `setVoiceHoldMode` | `on: Boolean` → `Unit` | — | Persists the tap-to-talk or press-and-hold voice preference. |
| `openSettingsSection` | `section: String` → `Unit` | — | Opens Clackpad Config at a section id; `openSettings` is this with an empty id. |
| `holdVoiceStart` | — → `Unit` | — | Starts voice dictation (press-and-hold mode); idempotent. Unlike `startVoice` it has no `currentPrivateMode` guard in the bridge, so the JS side must not call it in private mode. |
| `holdVoiceStop` | — → `Unit` | — | Stops dictation if listening; idempotent. |
| `translateText` | `text: String` → `Unit` (async `onAiRewrite`/`onAiError`) | — | Translates to the user's target language. Routes to the user's BYO LLM endpoint when configured (opt-in egress, text leaves the device), else the local model, else on-device ML Kit Translate (a one-time model download). |
| `autoTranslate` | `source: String` → `Unit` | — | Pro-gated automatic translation, always local (ML Kit); never uses the remote route, by design. Failures are silent. |
| `gifSearchOnline` | `query: String` → `Unit` (async `onGifSearchResults`/`onGifSearchError`) | — | **Network.** Searches Tenor with the user's own key, only when the user enabled it and supplied the key; otherwise returns an empty result. The query leaves the device. |
| `insertGifOnline` | `url: String` → `Unit` | — | **Network.** Downloads the chosen result, caches it with the local GIFs, then inserts it like `insertGif`. No-op unless online GIF search is enabled. |
| `stickerList` | — → `String` (JSON array of file names, newest first) | — | Lists locally imported sticker names; no network. |
| `insertSticker` | `name: String` → `Unit` | — | Inserts a local sticker via `commitContent` if the field accepts the image type, else shows a toast. Name is resolved inside the stickers directory. |
| `saveSticker` | `dataUrl: String` → `Unit` | — | Decodes a PNG data URL from the sticker editor and saves it to the local sticker library. No network. |
| `warmInk` | — → `Unit` | — | Pre-downloads the on-device handwriting model when the Draw tab opens (one-time model download). |
| `metric` | `name: String, ms: Double` → `Unit` | — | Latency harness. No-op outside debug-metrics builds; the name `"ready"` closes the cold-start span. Logged locally under `ClackMetric`. |

**None flagged as unused** — every method has at least one JS call site
(cross-checked in Phase 0 recon, or added alongside its caller this phase).
Nothing removed this phase.

## Kotlin → JS pushes

Not `@JavascriptInterface` methods — JS can't call these. Kotlin invokes a
`window`-scoped JS global function via `WebView.evaluateJavascript(...)`
(guarded with a `typeof fn==='function'` check so it's a silent no-op before
the page has finished loading), the same mechanism already used for
`applyConfig(cfg)` and `setFieldAction(name)`. Listed here for the same
"every cross-boundary call gets documented" discipline as the JS→Kotlin
table above.

| JS function | Called with | When | Purpose |
|---|---|---|---|
| `setPrivateMode` | `on: Boolean` | `HorizKeebService.onStartInputView`, on every field focus change (after `pushFieldAction`); re-sent from `makeKeyboardWebView`'s `onPageFinished` so a freshly built WebView's very first field focus isn't missed (the first push can silently no-op if the page hadn't finished loading yet). | **P2.1.** Tells `keyboard.html` the focused field is privacy-sensitive (password field, `IME_FLAG_NO_PERSONALIZED_LEARNING` / incognito, or a P2.4 force-incognito app rule) so it can show the "Private field" indicator and hide/disable the AI tab, AI button/toolbar/sheet, sentence-completion chip, and voice-dictation start. This is a best-effort UX layer only — the real boundary is Kotlin checking `currentPrivateMode` inside each `@JavascriptInterface` method (see the table above). |
| `setNetworkActive` | `on: Boolean` | `NetworkIndicator.start()`/`stop()` — called from `RemoteAi.chat` (wrapped in try/finally around the BYO-AI HTTP request), `SettingsActivity.downloadModel`/`pollModelDownload` (start before `DownloadManager.enqueue()`, exactly-once stop on the poll's success/failure/give-up paths), `AiEngine`'s ML Kit GenAI `DownloadCallback` (`onDownloadStarted` → start, `onDownloadCompleted`/`onDownloadFailed` → stop), and `InkRecognizer.ensureModel` (start before `RemoteModelManager.download(...)`, stop in both its success and failure listeners). `NetworkIndicator` itself is attached to the live `HorizKeebService`'s `jsCall` in `onCreate` and detached in `onDestroy`, and is reference-counted so two overlapping egress calls don't let the first one's completion turn the indicator off early. | **P2.5 (second half).** Lights a small always-present dot (`#bbnetdot`, near the chin/fret band, fixed like `#bbprivate` so it survives layout rebuilds) on `keyboard.html` for exactly the span of a real, teammate-audited network call — never during normal typing, on-device-only AI inference, glide, dictation, or translation, all of which stay entirely on-device and never call `NetworkIndicator.start()`. Purely a visibility signal; unlike `setPrivateMode` it never gates or hides anything client-side. See `NetworkIndicator.kt`'s kdoc for the full call-site list and why it can't just read `HorizKeebService.mainView` directly (three of the four call sites only ever hold a plain `Context`, sometimes literally `SettingsActivity`, not the IME service). |
| `setScreenReader` | `on: Boolean` | `HorizKeebService.pushScreenReader()` — called once from `onCreate` (initial state), again from `onStartInputView`, re-sent from `makeKeyboardWebView`'s `onPageFinished` (same load-race reasoning as `setPrivateMode`), and live via `AccessibilityManager.AccessibilityStateChangeListener`/`TouchExplorationStateChangeListener` registered in `onCreate` and unregistered in `onDestroy` — so toggling TalkBack while the keyboard is already showing updates it without needing a fresh field focus. `currentScreenReader` requires BOTH `AccessibilityManager.isEnabled()` AND `isTouchExplorationEnabled()` (bare `isEnabled()` can be true for a non-touch-exploration service, e.g. Braille/switch-access-only, which isn't the drag-to-explore model this gates). | **P4.1.** Sets `keyboard.html`'s `SCREEN_READER` flag, which disarms the long-press-to-alt-glyph timer (`mkBBkey`/`mkLPKey`'s `startHold()`) so it can't fight TalkBack's own explore-by-touch + double-tap-to-activate model — every key's `role`/`aria-label` apply regardless of this flag; only the long-press gesture is gated. |
| `setReducedMotion` | `on: Boolean` | `HorizKeebService.pushReducedMotion()` — same push shape as `setScreenReader`: once from `onCreate` (initial `Settings.Global` read), again from `onStartInputView`, re-sent from `onPageFinished`, and live via a `ContentObserver` (registered `onCreate`, unregistered `onDestroy`) watching `Settings.Global.ANIMATOR_DURATION_SCALE`/`TRANSITION_ANIMATION_SCALE` — either reading `0f` counts as "on" (both are the scales Android's Accessibility ▸ "Remove animations" toggle zeroes together). **As of P7.4**, `computeReducedMotionActive()` ALSO returns true while `PowerManager.isPowerSaveMode()` is true (unless the new `auto_battery_reduced_motion` Settings toggle, default on, has been turned off) — same push, same live-update shape, now via a second live source (a `BroadcastReceiver` on `PowerManager.ACTION_POWER_SAVE_MODE_CHANGED`, registered/unregistered alongside the `ContentObserver`). | **P4.2 (+P7.4).** Sets `keyboard.html`'s `OS_REDUCED_MOTION` flag. JS ORs it with the manual `CFG.reducedMotion` Settings toggle in `motionReduced()`; either one silences the board-lighting glyph shimmer/hue-cycle, the trackball's lively hue-cycle, the suggestion-strip glow pulse, the chin's rotating-tip flash (both the CSS pulse and the underlying `setInterval`), the spacebar-adjacent CAPS/battery underglow pulse (gated in `updateCapsBar()` since it's inline-styled, unreachable by any CSS rule), and the glide-trail comet draw (gated at its `drawGlideTrail()` call site, since it's a plain canvas repaint, not CSS). Recon finding: the plan text this shipped against claimed the OS setting was already honoured via a pre-existing `@media(prefers-reduced-motion:reduce)` CSS block — that block only ever covered key-press `transition`s plus two minor pulses (`.bbprivate`/`.bbnetdot`), not any of the paths above; this push is the actual fix, not a confirmation. See `docs/ARCHITECTURE_NOTES.md` §6.6 for the full before/after. **P7.4** reuses this exact same flag/push/JS-side function for a second, automatic trigger (OS Battery Saver) rather than inventing a parallel "lite mode" signal — see the Phase 7 changelog entry below and `docs/ARCHITECTURE_NOTES.md`'s Phase 7 section. |
| `setFieldSensitive` | `isSensitiveField(ei): Boolean` | `HorizKeebService`'s field-focus path (`jsCall`, same call site as `setFieldAction`/`setPrivateMode`), and re-sent from `makeKeyboardWebView`'s `onPageFinished` guard (`"typeof setFieldSensitive==='function'&&setFieldSensitive(…)"`) for the same freshly-built-WebView race `setPrivateMode`/`setScreenReader` already guard against. | **Merged in at 312f935 (6e "Your Vernacular").** Sets `keyboard.html`'s `fieldSensitive` — the write-time gate `vernObserve()` checks before learning a single word or pair. **`isSensitiveField(ei)` is the UNION of two previously-separate predicates** — 6e's own `TYPE_TEXT_FLAG_NO_SUGGESTIONS` check and P2.1's `computePrivateMode(ei)` (password fields, `IME_FLAG_NO_PERSONALIZED_LEARNING`, the P2.4 force-incognito app list) — see `HorizKeebService.kt`'s kdoc on that method and the merge changelog entry below. This closed a real hole: pre-merge, 6e's vernacular layer would have learned from Chrome/Firefox incognito tabs and force-incognito apps, since it only ever checked its own narrower `NO_SUGGESTIONS` predicate. Distinct from `setPrivateMode` (which drives the "Private field" UI/AI-hiding) even though both ultimately read `computePrivateMode` — `setFieldSensitive` additionally fires for the plain `NO_SUGGESTIONS` case, which is not itself `currentPrivateMode`. **This union must never be narrowed** — it is deliberately broader than either input line's own check was. |
| `setFieldApp` | `pkg: String` (the focused field's `EditorInfo.packageName`, `""` if unknown) | Same call sites as `setFieldSensitive` above (paired push, same field-focus path and `onPageFinished` re-send guard). | **Merged in at 312f935 (6e "Your Vernacular").** Tells `keyboard.html` which app is focused so it can flush the OUTGOING app's per-app vernacular bucket (`vernFlush()`) and rebind the incoming one (`vernRebind()`) — `VERN_STORE["<lang>@<pkg>"]`, see the merge changelog entry and `docs/ARCHITECTURE_NOTES.md`'s layer-2/merge section. Also drives the flick-up spacebar gesture's per-app pause (`vernToggleApp()`, `VERN_STORE._offApps`) and (layer 2) resets the two-word pair chain (`lastVernWord=''`) so a pair is never fabricated across a field switch. Reads no field content — the package name only, same privacy class as `recoveryHistory()`'s app-scoping. |

## Changes by phase

- **Phase 0**: added `metric(name: String, ms: Double) → Unit` — JS reports
  its own latency spans (`frame`, `glide_decode`) and signals cold-start
  completion (`"ready"`, ms ignored) under the shared `ClackMetric` logcat
  channel. No-ops entirely when `BuildConfig.CLACKPAD_DEBUG_METRICS` is off
  (release builds). No privacy implications — timing data only, never
  persisted or transmitted.
- **Phase 1**: no bridge surface changes. `pressEnter()`'s body was factored
  into a private `performEnter()` so the JS bridge and the new P1.2
  pure-Kotlin fallback keyboard (which has no bridge/WebView at all) share
  the exact same enter-action logic instead of duplicating it.
- **Phase 2 — P2.1**: no new `@JavascriptInterface` methods. Added a new
  private field `HorizKeebService.currentPrivateMode: Boolean`, computed by
  `computePrivateMode(info: EditorInfo?)` on every `onStartInputView`
  (password inputType, `IME_FLAG_NO_PERSONALIZED_LEARNING`, or
  `AppPrivacyRules.isForceIncognitoApp` from P2.4). Gated
  `textBeforeCursor`/`textAfterCursor`/`aiRewrite`/`aiComplete`/`startVoice`
  on it (Kotlin-side, independent of JS). Added the one new Kotlin → JS push
  documented above (`setPrivateMode`). `clipHistory`/`clipDelete`/`clipClear`
  and the underlying `ClipboardManager.OnPrimaryClipChangedListener` are
  UNCHANGED this phase — `currentPrivateMode` is readable from that listener
  for a teammate's P2.2 task to gate capture on next, but P2.1 does not
  itself change clipboard behavior.
- **Phase 2 — P2.2**: no new `@JavascriptInterface` methods. `clipHistory()`'s
  return shape and `clipDelete`'s parameter meaning both changed (see the
  table above and the surface-count note). Behind those two: (1) the
  `ClipboardManager.OnPrimaryClipChangedListener` → `pushClip()` path now
  skips capturing anything while `currentPrivateMode` is true; (2) captured
  text is classified by a new `ClipSensitivity.kt` heuristic (Luhn-valid
  card numbers, bare 4–8 digit OTP-shaped runs, long token-shaped strings)
  and stored with a `sensitive` flag the JS clipboard panel renders masked;
  (3) the on-disk `clip_history` SharedPreferences value changed from a
  `CLIP_SEP`-joined flat string list to a JSON array of
  `{id,text,at,sensitive}` objects — `loadClipHistory()` auto-migrates a
  pre-P2.2 value the first time it's read, then re-saves in the new format;
  (4) a new `[CFG] clip_expiry` setting ("off"/"1h"/"24h"/"7d", default
  "24h") is enforced by `purgeExpiredClips()`, called from `clipHistory()`
  reads, the clipboard listener, and `HorizKeebService.onCreate()`.
  **Step 1 finding (system clipboard writes)**: grepped the entire Kotlin
  tree for `ClipboardManager.setPrimaryClip`/`ClipData` construction —
  **Clackpad itself never calls `setPrimaryClip`**. "Copy" is implemented by
  sending a real Ctrl+C `KeyEvent` (`keyboard.html`'s ctrl-modifier handling
  → `HorizKeebService`'s key-event path) for the focused app to handle
  itself, not by Clackpad writing to the system clipboard directly. There is
  also no password-generator feature anywhere in the app (`SettingsActivity.kt`
  and a full-repo grep both confirm). Consequently `ClipDescription
  .EXTRA_IS_SENSITIVE` has no call site to attach to — nothing was added for
  that half of step 1; see the P2.2 build report for the full reasoning.
- **Phase 2 — P2.3**: one new `@JavascriptInterface` method, `clipPin(id,
  pinned, revealed)` (see the table above for its "revealed" self-report
  caveat). `clipHistory()`'s per-item shape grew a `pinned: Boolean` field
  (`{id,text,at,sensitive,pinned}`); `PreviewBridge.clipPin` is a no-op
  (matching its always-empty `clipHistory()`). Behind the bridge surface:
  (1) `purgeExpiredClips()` now skips pinned items regardless of age; (2)
  `pushClip()` carries an item's `pinned` flag forward when the exact same
  text is copied again (previously a re-copy would silently drop it); (3) the
  keyboard's Clipboard tab gained a client-side-only search box (a small
  self-contained a-z0-9+space+backspace key strip, NOT a native `<input>` —
  see `buildClipSearchBar()`'s comment for why a native soft keyboard can't
  be summoned inside the IME's own WebView) and category filter chips (All /
  Link / Number / Email / Text, derived at render time by `classifyClip()`
  from the clip's own text, never persisted); pinned items sort to the top.
  No new `[CFG]` keys, no SettingsActivity changes, no KbConfig.kt changes —
  search/pin/category are pure in-panel UI state with no persisted
  configuration of their own (`pinned` lives inside the existing
  `clip_history` SharedPreferences value, already covered by the existing
  unscoped backup/restore dump).
- **Phase 2 — P2.5 (first half — enumerate + guard)**: no `@JavascriptInterface`
  surface changes. Full-repo audit of every network-capable call site found
  exactly **two** real ones, both already user opt-in and both already
  documented above: `RemoteAi.kt:59` (`HttpURLConnection` to the BYO-AI
  endpoint, inside `aiRewrite`/`aiComplete`'s routing) and
  `SettingsActivity.kt`'s `downloadModel()` (`android.app.DownloadManager`
  fetch of the user-pasted `localmodel_url`, gating `aiRewrite`/`aiComplete`'s
  `LocalModelAi` routing once a model is present) — **not** inside
  `LocalModelAi.kt` itself, which only reads the already-downloaded file; see
  the P2.5 build report for why that differs from the plan's phrasing. Two
  further paths are ML Kit SDK-internal downloads this app's code merely
  triggers and observes via callback, never opens a connection for directly:
  `AiEngine.kt`'s `ensureReady()` (`DownloadCallback` around GenAI
  Rewriting/Proofreading's on-device feature download) and
  `InkRecognizer.kt`'s `ensureModel()` (`RemoteModelManager.download()` for
  the Digital Ink model, used by `recognizeInk` above). **"Tenor GIF search"
  does not exist anywhere in this codebase** — `gifList`/`insertGif` above
  are, and always were, local-file-only; this doc's prior wording implying a
  live Tenor network path was wrong and has been corrected in place (see
  those two rows above). Added `NetworkAudit.kt` (not bridge-exposed — pure
  Kotlin-side debug instrument): `record(ctx, site, host)` /
  `recent()` / `readPersisted(ctx)` / `clear(ctx)`, gated end-to-end on
  `BuildConfig.CLACKPAD_DEBUG_METRICS`, wired into all four call sites above
  (the two real ones pre-request, the two ML Kit ones on their earliest
  download callback). Added `scripts/audit_network_calls.sh`, a static
  grep-based allowlist guard (see `README.md`) that fails the moment any new
  file uses a network-capable API without an explicit, reviewed allowlist
  entry — the permanent guard against a fifth path appearing unnoticed.
- **Phase 2 — P2.5 (second half — on-keyboard indicator + Settings activity
  view)**: no `@JavascriptInterface` surface changes. Added the one new
  Kotlin → JS push documented above (`setNetworkActive`), a new
  `NetworkIndicator.kt` (reference-counted attach/detach — see its kdoc) and
  a new `#bbnetdot` element/CSS/script block in `keyboard.html`, wired around
  all four real call sites from the first half's audit
  (`RemoteAi.chat`, `SettingsActivity.downloadModel`, `AiEngine`'s GenAI
  `DownloadCallback`, `InkRecognizer.ensureModel`) with a `try/finally` or
  paired-completion-callback `start()`/`stop()` at each, so the dot can never
  get stuck lit. `scripts/audit_network_calls.sh`'s allowlist gained one more
  entry, `NetworkIndicator.kt`, for the same reason `NetworkAudit.kt` is on
  it — its kdoc names "DownloadManager" in prose without ever calling it.
  Also added a **Settings → Privacy → Network activity** subsection
  (`SettingsActivity.buildNetworkActivity`, called from the existing
  `buildPrivacy`, not a new top-level section — kept consistent with where
  P2.1–P2.4's privacy controls already live) that reads
  `NetworkAudit.readPersisted(this)` and shows the last BYO-AI request
  (time + host), all logged model downloads (if any), an explicit "GIFs
  never touch the network" note (P2.5's own audit found no live GIF-search
  path — see the P2.5a build report), and a "Clear log" button
  (`NetworkAudit.clear(this)`). Since `NetworkAudit.record` is itself
  `BuildConfig.CLACKPAD_DEBUG_METRICS`-gated end to end (release builds never
  write to it — see the P2.5a entry above), this view says so explicitly
  in a release build rather than silently rendering an empty list that
  could read as "proof nothing happened."
- **Phase 4 — P4.1**: no new `@JavascriptInterface` methods. Added one new
  Kotlin → JS push, `setScreenReader` (documented above), plus a live
  `AccessibilityStateChangeListener`/`TouchExplorationStateChangeListener`
  pair so it stays current if TalkBack is toggled mid-session. Every
  interactive key across every key-builder found in a full-file grep
  (portrait's `mkBBkey` — covers letters, punctuation row, adaptive row,
  symbol/number row, space, backspace, enter; landscape's `mkLPKey`; the
  legacy split `mkKey`/`mkFn`, dead code in the shipping app but fixed
  defensively; the numpad's inline button builder) now carries
  `role="button"` and a state-accurate `aria-label`, kept in sync everywhere
  the key's face repaints (letters/alt-layer swap, sym mode, emoji mode incl.
  category tabs, the Enter key's contextual action via the same
  `curFieldAction` value `setFieldAction` already drove the glyph from).
  Modifier/mode-toggle keys (shift incl. caps-lock, alt, ctrl, `?123`, emoji,
  punctuation-strip toggle) get `aria-pressed`, resynced at every state
  change, not just at creation. Both suggestion-strip implementations —
  portrait's `ribbonEl` (`refreshSugg`/`renderCharStrip`/`renderNumberRow`)
  and landport's separate `lpStripEl` (`updateLandStrip`) — are now
  `role="listbox"` containers of `role="option"` items. The trackpad/
  joystick controls (portrait's cursor pad/orb/joystick, landport's
  trackpad/trackball) get a plain role+label; Phase 5's editing-command
  buttons (select word/line, delete word, …) are explicitly NOT built here —
  Phase 5 hasn't landed, see `docs/REMAINING.md`. The existing long-press
  (alt-glyph reveal/caps) timer and the double-tap/swipe/hold alt-symbol
  gesture (`altGestureFire`) are both disarmed while `SCREEN_READER` is true,
  so they can't fight TalkBack's own explore-by-touch + double-tap-to-activate
  model. `scripts/a11y_audit.mjs` (wired into `npm test` via
  `tests/a11y-audit.test.js`) adds a best-effort static regression guard —
  see its own header comment for exactly what it can and can't catch; it is
  explicitly NOT a substitute for the on-device manual pass in
  `docs/MANUAL_TEST_CHECKLIST.md`'s new Phase 4 section. Deliberately left
  uncovered this phase (deferred, see `docs/REMAINING.md`): the clipboard/
  GIF/symbols-tab/voice/Settings-only sticker-editor "tools panel" contents.
- **Phase 4 — P4.2**: no new `@JavascriptInterface` methods. Added one new
  Kotlin → JS push, `setReducedMotion` (documented above), a live
  `ContentObserver` on `Settings.Global.ANIMATOR_DURATION_SCALE`/
  `TRANSITION_ANIMATION_SCALE` so it stays current if the OS "Remove
  animations" setting is toggled mid-session, and a new manual `CFG.reducedMotion`
  key (Settings ▸ Keys ▸ Accessibility ▸ "Reduce motion", pref `reduced_motion`,
  added to `KbConfig.buildPreviewJson` and `HorizKeebService.buildConfigJson`
  in lock-step) — either signal being on silences the same set of animation
  paths, see `motionReduced()` in `keyboard.html` and the `setReducedMotion`
  row above. Also added `--sugg`/`--keyh`-driven scaling to the tools panel
  (clipboard/GIF/symbols/voice tabs) and AI toolbar/sheet, which previously
  had their own hardcoded text/touch-target sizes independent of the Settings
  "Suggestion size"/"Key Height" sliders — no bridge surface change, pure CSS.
  And a new invisible touch-target expansion (`.bbk::before`, `--hitpad-v`/
  `--hitpad-h`) on the portrait main keyboard's keys — also no bridge surface
  change. See `docs/ARCHITECTURE_NOTES.md` §6.6 for the full recon (including
  where the plan's "already honoured" claim didn't hold up) and the worked
  touch-target dp numbers.
- **Phase 5 — P5.1 (trackpad editing-mode overlay)**: nine new
  `@JavascriptInterface` methods (`selectLine`, `selectParagraph`,
  `extendSelection`, `deleteWord`, `deleteLine`, `moveCursorBy`,
  `moveCursorLine`, `pageScroll`, `getSelectionInfo` — see the table above),
  no new Kotlin → JS pushes. Every method drives the focused field with
  RELATIVE key events (DPAD / Shift+DPAD / Ctrl+DPAD / MOVE_HOME/END /
  PAGE_UP/DOWN) or `deleteSurroundingText` — deliberately never an absolute
  `setSelection(start,end)` call, since `getExtractedText`'s offsets are
  only trustworthy if the focused app's own `ExtractedText` windowing and
  `setSelection` coordinate space agree, exactly the "many apps report
  selection unreliably" risk the plan itself calls out. Every
  soft-keyboard-compatible app already has to implement baseline DPAD
  cursor movement, so relative navigation degrades gracefully (worst case
  it stops short of the true target) instead of risking a jump to a wrong,
  surprising position. `deleteWord`/`selectWord`'s word-boundary detection
  is a manual char-class scan (not Ctrl+Backspace/Ctrl+Delete KeyEvents),
  since `deleteSurroundingText` is part of the mandatory `InputConnection`
  contract and so works even in apps that never bothered wiring up a
  Ctrl-modified key handler. `selectLine`/`selectParagraph`/`deleteLine`
  scan outward from the cursor for `\n`/`\n\n` boundaries (capped at 4000
  chars each direction for the scan, 400 synthetic key events for the
  select variants specifically — deleting is one `deleteSurroundingText`
  call regardless of line length, no cap needed); a field with no line
  breaks at all falls back to select-all rather than a no-op. See the
  per-method kdoc in `HorizKeebService.kt` (the P5.1 section, right after
  `pressEnter`/`forceAction`) for the full reasoning behind each choice —
  it's extensive and deliberately not duplicated here.

  JS side: a new editing-mode overlay in `keyboard.html`
  (`showEditMode`/`hideEditMode`/`buildEditPanel`), entered by long-pressing
  the trackpad/cursor pad (550ms, gated off while `SCREEN_READER` is true —
  same reasoning as P4.1's key long-press gating). UPDATE (item7-b): the
  small "✎" corner badge that used to be a second, tappable entry point
  (`CFG.editIcon`, toggleable in Settings → Trackpad → "Edit-mode badge")
  has been removed on both engines — long-press is now the SOLE entry
  point, with no on/off toggle for it. The panel: arrow/word/line/doc cursor
  jumps and Home/End/Page Up/Page Down (`moveCursorBy`/`moveCursorLine`/
  `pageScroll`), select word/line/paragraph/all (`extendSelection`/
  `selectLine`/`selectParagraph`/the existing `selectAll`), delete
  word/line (`deleteWord`/`deleteLine`), and Copy/Cut/Paste/Undo/Redo —
  the last five reuse the EXISTING `keyCombo` bridge method, not
  reimplemented. A read-only recent-clips preview reuses the existing
  `clipHistory` bridge call and respects P2.2's `sensitive`/masked
  convention. Every button is a real `role="button"` + `aria-label`
  element (`mkEditBtn`), matching P4.1's convention — this phase does not
  reintroduce P4.1's "from-scratch accessibility build" gap. Dismissed via
  a scrim tap, a "Done" button, or (implicitly) re-opening the overlay
  after a field-focus change resets it.

  Deliberately NOT built this phase, per the plan's own text and current
  codebase state: P5.1's "expose the P5 editing commands as labeled
  buttons when a screen reader is active" — the overlay's buttons already
  carry `role`/`aria-label` unconditionally (available to TalkBack whenever
  the overlay is open, screen reader or not), which satisfies the spirit of
  always-labeled controls; a *separate*, screen-reader-only always-visible
  exposure of these same commands (bypassing the long-press/badge gesture
  entirely) was judged out of scope for this pass and is worth a follow-up
  once P5.1 gets real device/TalkBack verification — see
  `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 5 section and
  `docs/REMAINING.md`.

- **Phase 5 — P5.2 (trackpad selection expansion)**: **no bridge signature
  change** — `extendSelection(granularity, direction)` is unchanged from
  P5.1. What's new is purely on the JS side: `keyboard.html`'s existing
  double-tap-then-drag select gesture (`attachOrb`'s `selecting` state,
  gated on `CFG.padSelectGestures`) previously called the OLDER, pre-P5.1
  `selectExtend(steps)` method (char-only, no granularity concept) on every
  accumulated char-step during a select-drag. It now calls the P5.1
  `extendSelection(granularity, direction)` instead, escalating
  `granularity` from `"char"` → `"word"` → `"line"` as the drag travels
  further from its origin point (the pointerdown that armed the drag) —
  60px to reach `"word"`, 160px to reach `"line"` (`GRAN_WORD_PX`/
  `GRAN_LINE_PX` in `attachOrb`), de-escalating the same way if the finger
  drifts back. `selectExtend` itself is untouched and still used nowhere
  else new — it remains available/unremoved, just superseded for this one
  call site. Distance-from-origin was chosen over a held modifier key: the
  pad has no modifier that's naturally held *during* a drag (`ctrlOn` is a
  tap-to-arm toggle consumed by the next letter key, not a hold-while-
  dragging gesture, and repurposing it would silently steal it from its
  existing ctrl+key-combo job) — see the `attachOrb` P5.2 comment block for
  the full reasoning.

  Performance: `extendSelection` calls are throttled to at most once per
  animation frame via a `requestAnimationFrame`-gated flush
  (`flushSelDrag`) — raw `pointermove` samples only accumulate a local
  delta (`ax`, already-existing accelerated-drag accumulator, cheap/
  synchronous), never call the bridge directly; the rAF callback drains
  whatever accumulated that frame in one pass, firing `extendSelection` as
  many times as whole per-granularity steps fit (a fast flick across
  several word-widths in one frame fires several calls from that single
  flush, not one call per raw input sample). No Kotlin-side "steps"/batch
  parameter was added to `extendSelection` — each call is already one
  cheap synchronous JNI hop into a `handler.post` fire-and-forget on the
  Kotlin side (same shape as `moveCursor`'s existing per-step calls, which
  this codebase already calls in tight per-frame loops), so a handful of
  calls per frame was judged not a measurable cost against a 16ms frame
  budget — see the `flushSelDrag` comment in `keyboard.html` for the
  reasoning not to add one. The non-selecting cursor-move drag path
  (`moveCursor`/`moveCursorVert`) is unchanged — still dispatches
  immediately per accumulated step, not rAF-gated — to avoid touching
  already-working, unrelated behavior.

  Haptics: `bridge.vibrate('action')` fires once per granularity
  *transition* (char→word, word→line, and back), not per `extendSelection`
  call — the same `'action'` type token already used elsewhere on this pad
  for "a discrete, non-per-character moment happened" (e.g. long-press
  opening the editing overlay). No new `vibrate()` type token was added;
  `'action'` was judged the closest existing fit rather than warranting a
  new one.

  Scope note: only `attachOrb` (the default/`orb`-style portrait pad,
  gated by `CFG.padSelectGestures`) was extended. Two other gesture
  surfaces were investigated and deliberately left alone: (1)
  `attachJoystick` (the alternate `CFG.portCursor==='joystick'` pad style)
  has no select-drag capability at all pre-P5.2 (deflection-based, not
  drag-distance-based — retrofitting continuous selection onto a
  persistent-deflection joystick is a different design problem, not a
  small extension of this one); (2) `attachSwipeGesture`'s `cursorModeOn`
  path (the whole-keyboard-as-pad "cursor mode" toggle, landscape/portrait
  swipe surface) has its own, older, separate double-tap-then-drag
  `selecting`/`selectExtend` implementation that predates `CFG.
  padSelectGestures` and isn't gated by it — left on the pre-P5.1
  `selectExtend(steps)` call, unchanged, as a known asymmetry rather than
  doubling this pass's gesture-surface risk; worth a follow-up once this
  gets device feel-testing.

- **Phase 5 — P5.3 (code/terminal profile wiring)**: **no bridge changes**
  — pure JS + existing Kotlin→JS config wiring. Originally: the P5.1 "✎"
  edit-mode badge (`CFG.editIcon`, on `orbEl` in `buildPortrait`) also
  rendered when `CFG.codeMode` was true, even if `CFG.editIcon` was
  explicitly `false` — condition `CFG.editIcon!==false || CFG.codeMode`.
  `CFG.codeMode` was not a new signal: it's the pre-Phase-5
  `currentCodeMode` flag Kotlin already computes every field focus
  (`onStartInputView`'s `CODE_PACKAGES.any { pkg.contains(it) }` substring
  match) and already pushes through the existing `applyConfig`/
  `onFieldStart` JS calls.

  RETIRED (item7-b): the badge itself — and with it this whole
  badge-in-code-apps override — is gone. `CFG.codeMode` stays and still
  drives every OTHER code-aware behaviour in this file (see the
  `ADP_CODE`/word-boundary branches); only the "force the edit badge on
  in code-aware apps" special case went away, because there is no longer
  an edit badge for it to force on. Long-press-to-open-edit-mode remains
  "always on, independent of any flag", now the ONLY entry point on
  either engine. Flagging this explicitly so it is not later rediscovered
  and re-"fixed" as a regression — it is an intentional retirement, not a
  dropped feature.

  Word-jump/selection/delete "code convention" boundaries (camelCase/
  snake_case-aware `Ctrl+Arrow`) were evaluated and **deliberately
  deferred**, not built — see the P5.3 kdoc note above `extendSelection`
  in `HorizKeebService.kt` for the full reasoning. Short version:
  `moveCursorBy`/`extendSelection`/`wordJump`'s `"word"` granularity all
  delegate word-stepping to the FOCUSED APP's own Ctrl+DPAD handling
  rather than computing a boundary locally, so there's no local boundary
  logic to make code-aware without abandoning delegation for a materially
  riskier char-by-char walk to a locally-computed subword boundary — one
  that would also undermine P5.2's 60fps drag budget, which depends on
  `"word"` staying a single cheap key event pair. It's also likely
  lower-value than it first appears (VS Code/Android Studio/IntelliJ
  already do camelCase-aware Ctrl+Arrow navigation themselves in many
  configurations) and can't be feel-tested without a device. `deleteWord`
  — the one method that already scans word boundaries locally rather than
  delegating — was left unchanged too, specifically so "delete word" and
  "jump word" stay consistent with each other. Flagged as a real
  nice-to-have for a future pass with device access, not silently
  dropped; P5.3's stated DoD (badge surfacing in known editor packages,
  ordinary apps unaffected) doesn't depend on it.

- **Phase 6 — P6.1 (local personalization store)**: two new
  `@JavascriptInterface` methods, `learnWord(word)` and `learnedWords()`
  (see the table above). Greenfield — Phase 0/4/6 recon all independently
  confirmed no learned-word/personalization substrate existed anywhere
  before this (`docs/ARCHITECTURE_NOTES.md` §4). Storage is Kotlin-side
  (`PersonalDict.kt`, new file), a single JSON word→count object in the
  existing `"clackpad_prefs"` SharedPreferences file, capped at 1000
  entries with least-frequent eviction — see that file's kdoc for why this
  beat both a new Room/SQLite dependency (rejected: a flat bounded map has
  no relational shape to justify one) and a JS-only `localStorage` store
  (rejected: SharedPreferences gets Kotlin-side `currentPrivateMode`
  enforcement as the REAL privacy boundary, matching every other
  "derived from typing" bridge method in this file, plus a free ride on
  the already-shipped unscoped Settings backup/restore dump
  (`SettingsActivity.configJson()`/`importConfigFrom()` iterate
  `prefs.all` blindly) and a native "Clear learned words" button
  (`SettingsActivity.buildTyping()`) that a JS-only store couldn't offer
  without new plumbing to reach into the WebView's storage from native
  code).

  JS side: `keyboard.html` gained `noteWordEnd(word, punctChar)`, called
  from every genuine word-ending event — `onFn('space')` (both the
  double-space-to-period branch and the plain-space branch, AFTER
  `autocorrectWord()` so the LEARNED word is the corrected form), `onFn`'s
  Enter handler, `pressKey`'s punctuation branch, `typePunct` (the
  spacebar pull-gesture), and `renderCharStrip`'s per-character click
  handler (the punctuation-strip mode) — NOT the ~20 other places
  `curWord` gets reset to `''`, most of which are mid-gesture resets that
  don't represent a finished word. A punctuation allow-list
  (`WORD_END_PUNCT = , . ! ? : ;`) deliberately excludes apostrophe/
  hyphen/`@`/`#` etc.: `curWord` already fragments on ANY non-letter char
  (see `typeChar`), so including apostrophe would learn word fragments
  like `"don"` from `"don't"` typed without autocorrect — a pre-existing
  tracking limitation this allow-list avoids compounding, not something
  newly introduced. `applyDict()` now also merges `learnedWords()`'s
  result into `ACTIVE_WORDS` (after Settings' explicit "Personal
  Dictionary" words, before the static bundled packs) and `suggestWords()`
  reorders dictionary-order prefix matches by learned frequency
  (`learnedRank()`) — the latter means even words ALREADY in the base
  dictionary (not just novel personal vocabulary) get promoted when the
  user actually uses them a lot, not only brand-new out-of-dictionary
  words. Both paths no-op with zero behavior change until real learned
  data exists (`LEARNED_LIST.length` guards), so a new user sees exactly
  today's suggestion order. A brand-new (never-suggestible) word triggers
  an immediate `applyDict()` rebuild right after learning it (not waiting
  for the next Settings/field-focus `applyConfig()`) so it becomes
  suggestible without a delay — this only re-triggers the rare time a
  genuinely new word appears, never per keystroke, so the rebuild's
  O(dictionary size) cost is paid at a word boundary, never on the typing
  hot path.

  Privacy: gated Kotlin-side on `currentPrivateMode` (the real boundary,
  see `learnWord`'s table row above) — this already folds in P2.1's
  password-field/incognito-flag checks AND P2.4's force-incognito app
  rule (`computePrivateMode` already combines all three), so `PersonalDict`
  needs no separate per-app check of its own. `keyboard.html` additionally
  checks `PRIVATE_MODE` and the new `CFG.personalize` Settings toggle
  before ever calling the bridge, belt-and-suspenders, same convention as
  `doAiRewrite`/`aiContextText` above. New Settings ▸ Typing ▸ "Typing
  Intelligence" section: "Learn from my typing" toggle (`personalize_on`
  pref, default on) and a "Clear learned words" button
  (`PersonalDict.clear()`).

  `PreviewBridge.learnWord`/`learnedWords` are no-ops/`"[]"` — the
  Settings live preview and home-screen showcase have no real field
  history to learn from and aren't the user's real typing surface.

- **Phase 6 — P6.2 (deterministic proofreading) and P6.4 (adaptive touch
  calibration)**: **no bridge changes at all** — both are pure client-side
  `keyboard.html` features with no Kotlin involvement (P6.2 is a
  synchronous regex-rule pass over locally-held text; P6.4's calibration
  data lives in `localStorage`, not SharedPreferences — deliberately NOT
  routed through Kotlin, unlike P6.1, because it's tied to THIS PHYSICAL
  DEVICE's screen/digitizer and would be actively wrong to carry across
  Settings' backup/restore to a different device). See
  `docs/ARCHITECTURE_NOTES.md`'s Phase 6 section for the full design of
  both, including P6.4's algorithm and bounds.

- **Phase 6 — P6.3 (verification pass)**: `aiRewrite`'s Kotlin→JS→Kotlin
  chain (`AiEngine.proofread`/`rewrite` → `HorizKeebService.aiRewrite` →
  `jsCall("onAiRewrite"/"onAiError")` → `keyboard.html`'s `onAiRewrite`/
  `onAiError`/`showAiSheet`/`insertAiResult`) was read start to finish and
  found already complete and correct — chipset pre-check, ML Kit
  `checkFeatureStatus()` as the real gate, download-then-run with
  `NetworkAudit`/`NetworkIndicator` wired on the download path, and
  graceful degradation (`CFG.aiAvailable` false by default, flips async,
  the whole AI UI hides itself via `updateAiUi()`). **No bridge signature
  changes.** One clarifying finding not previously called out anywhere:
  the `"grammar"` tone in `aiRewrite(text, tone)` does NOT go through the
  general `rewriterFor(type)`/`RewritingRequest` path the other four tones
  use — `HorizKeebService.aiRewrite` special-cases it to call
  `AiEngine.proofread()`, a distinct ML Kit client
  (`Proofreading.getClient`/`ProofreadingRequest`) with its own
  independent `checkFeatureStatus()`/download flow. Practical
  consequence, already gracefully handled and not a bug: `CFG.aiAvailable`
  is computed from `AiEngine.checkSupport()`, which only probes the
  REWRITER client — on the (currently believed nonexistent, but not
  provably impossible) device where AICore offers Rewriting but not
  Proofreading, the "Fix grammar" chip would still render, and tapping it
  would hit `proofread()`'s own `ensureReady()` → `onUnavailable()` →
  `onAiError("model unavailable on this device")`, surfaced in the sheet
  exactly like any other AI failure — not a crash, not a hang, just a
  clear per-tap error rather than the chip pre-emptively hiding itself.
  Judged not worth a fix: a second async capability probe (proofreader's
  own `checkFeatureStatus()`) purely to hide one chip in a scenario with
  no known real device would add a second race/loading-state to reason
  about for a currently-hypothetical case. Only actual code change this
  phase: `showAiSheet(result, title)` gained an optional second parameter
  (default `'AI REWRITE'`) so P6.2's proofread sheet could reuse the same
  DOM/CSS/Cancel-Insert flow under a `'PROOFREAD'` heading — every
  existing call site (`doAiRewrite`, `onAiRewrite`) is unaffected, since
  omitting the new parameter reproduces the exact prior title.

- **Phase 7 (power-user surface, final plan phase) — P7.1 (Dvorak/Colemak
  layouts) and P7.2 (recent-emoji tray): no bridge changes at all.** Both
  are pure `keyboard.html`-side additions with zero Kotlin involvement:
  P7.1 adds two entries to the existing `LAYOUTS` map (already fully wired
  end to end via the pre-existing `layout` string pref — `CFG.layout` →
  `activeLayout()` — no enum anywhere to extend on the Kotlin side; see
  `docs/ARCHITECTURE_NOTES.md`'s Phase 7 section for the letter-compaction
  reasoning both new layouts needed). P7.2's `RECENT_EMOJI`/
  `recordRecentEmoji()` follow the exact same "local `localStorage` store,
  not routed through Kotlin/SharedPreferences" pattern P6.4's `TCAL_KEY`
  touch-calibration store already established in this file, for the same
  reason: this is a per-install/device convenience list, not something
  that should silently reappear after a Settings backup/restore onto a
  different device.

  **P7.4 (automatic reduced-motion in Battery Saver): no new bridge
  methods, but changes the meaning of an existing Kotlin→JS push** —
  `setReducedMotion`'s `on` value now also reflects OS Battery Saver
  state, not just the Accessibility "Remove animations" setting. See the
  updated `setReducedMotion` row above and `docs/ARCHITECTURE_NOTES.md`'s
  Phase 7 section for the full reasoning (short version: this
  deliberately reuses the exact P4.2 flag/push/JS function rather than
  inventing a second "lite mode" signal, per the plan's own instruction
  for this item). New native-only Settings pref, `auto_battery_reduced_motion`
  (default `true`) — read directly by `HorizKeebService.computeReducedMotionActive()`,
  never sent to JS itself (JS only ever sees the single combined
  `on` boolean, same as before).

  **P7.3 (floating/resizable keyboard mode) and P7.5's undo-history half
  were evaluated and deliberately NOT built** — no bridge changes, because
  no feature landed. Both are real, non-trivial-risk items where a
  half-built version was judged worse than a well-reasoned deferral; full
  writeups (including a concrete recon finding for P7.3 that changes its
  risk assessment from what the plan assumed) are in
  `docs/ARCHITECTURE_NOTES.md`'s Phase 7 section and
  `docs/REMAINING.md`'s "Explicitly deferred" list.

  **P7.5's backup half required no changes** — verified (not modified)
  that `SettingsActivity.configJson()`'s unscoped `prefs.all` dump still
  correctly includes Phase 6's `PersonalDict` learned-word store (same
  `"clackpad_prefs"` SharedPreferences file, rides along automatically,
  exactly as P6.1's own doc comment already claimed) and still correctly
  EXCLUDES P6.4's touch-calibration data and P7.2's new recent-emoji list
  (both `localStorage`, never touched by `configJson()`/`importConfigFrom()`
  at all, by construction — there was nothing to break either way, but
  worth confirming explicitly for a doc that already made the same claim
  about `localStorage` stores staying out of the dump).

- **Phase 8 (P8) — floating keyboard mode: +2 methods
  (`setFloatMode`, `setFloatPreset`), zero new Kotlin→JS pushes.**
  This is the item the Phase 7 entry above recorded as "evaluated and
  deliberately NOT built" (P7.3); it is now built, by a **different
  mechanism** than `docs/ARCHITECTURE_NOTES.md` §11.3 originally
  prescribed. Both new rows are in the table above. The reasoning, since
  this file documents *why*, not just *what*:

  1. **Why a tall IME window instead of a `TYPE_APPLICATION_OVERLAY`
     window.** §11.3's original sketch was a second, separate
     `FLAG_NOT_FOCUSABLE` overlay window. That was rejected outright, and
     not kept as a fallback either. An overlay would (a) need the
     `SYSTEM_ALERT_WINDOW` grant, so the feature simply would not exist
     for users who decline it — and on several OEM ROMs
     `Settings.canDrawOverlays()` can report *granted* while the vendor
     still silently blocks the window, which is undetectable at runtime;
     (b) be suppressible by any foreground app calling
     `Window.setHideOverlayWindows(true)`, making the keyboard invisible
     while the IME still believes it is shown; and — decisively — (c)
     make **every host-app view with `filterTouchesWhenObscured` drop
     ALL touches** while a non-trusted overlay overlaps its window
     (banking, payments, MDM, password managers). `setTrustedOverlay()`
     needs `INTERNAL_SYSTEM_WINDOW`, which a third-party IME can never
     have. That failure mode presents as "typing works, but the app's
     Confirm button silently does nothing" — maximally confusing, and
     created *wholly* by the overlay strategy. The shipped design instead
     keeps everything inside the framework-owned `TYPE_INPUT_METHOD`
     window (which the input dispatcher already trusts), grows that
     window to full display height while floating, and overrides
     `onComputeInsets` to publish `contentTopInsets = visibleTopInsets =
     windowHeight` plus `TOUCHABLE_INSETS_REGION` = the float frame. Net
     result: **no new permission, no second window to leak, no
     `filterTouchesWhenObscured` hazard, and "no window left on screen"
     is satisfied by construction rather than by a teardown checklist.**
     The one and only fallback is the ordinary docked keyboard.

  2. **Why the chrome bar (drag / dock / S·M·L) is Kotlin
     (`FloatChromeView.kt`) and not HTML.** An HTML drag handle would
     need a bridge round-trip per `pointermove`, on the WebView's
     JS-bridge thread, feeding back into the very element whose position
     is changing — a jitter-prone feedback loop plus per-frame bridge
     traffic on a codebase whose hard rule is "never regress typing
     latency". `MotionEvent.getRawX/getRawY` are screen coordinates and
     are therefore unaffected by the frame moving underneath the finger;
     a JS drag would also have to fight `attachSwipeGesture` and the
     `orbEngaged` suppression global. The accepted cost: the bar is
     painted by Kotlin, so it tracks only the `glow_color` accent, not
     every theme token.

  3. **Why NO new Kotlin→JS push was added.** `floatMode` and
     `floatPreset` ride the existing `applyConfig` payload, exactly as
     `oneHandMult` already does, and `pushConfig()` already fires on
     every mode change and every field focus. Note `"floatMode"` is
     emitted from the **runtime** `floatActive` field, not from the
     `float_mode` pref: JS uses it to suppress one-handed mode, and that
     suppression must match what is actually on screen (the pref can be
     on while policy — TalkBack, recovery mode — has us docked).
     `"floatPreset"` is the pref.

  4. **Why `setFloatMode` returns a value while `setFloatPreset` does
     not.** Turning floating *on* can be refused for reasons the
     keyboard cannot see (TalkBack active, recovery keyboard engaged).
     Returning `"ok" | "screen_reader" | "fallback"` lets `toggleFloating()`
     `flashMsg()` the actual reason in one call instead of adding a second
     "why not?" bridge method. A preset change can never be refused —
     it is a no-op when not floating — so it stays a fire-and-forget
     `handler.post`, like every other setter here.

  5. **Why `PreviewBridge` deliberately omits both.** This is a knowing
     deviation from this file's "assume Preview no-ops unless noted"
     rule, called out so a future reader does not "fix" it: the absence
     of `bridge.setFloatMode` is *the mechanism* that hides the
     keyboard's new Float tab in the Settings live preview and the
     home-screen showcase (`const canFloat = !!(bridge &&
     bridge.setFloatMode)` in `buildClipboard`). There is no IME window
     to float inside an Activity, so a no-op stub would render a dead
     tab. `KbConfig.buildPreviewJson` still hard-codes
     `"floatMode":false,"floatPreset":2` — the two-builder invariant
     requires the preview to emit every key the service does.

  6. **`CFG.floatMode` suppresses one-handed mode in `computeLayout()`
     without altering the `one_hand_mult` pref**, so docking restores the
     user's multiplier untouched. This is done in JS (`OH_W =
     (CFG.oneHandMult>0 && !CFG.floatMode) ? … : 0`), *not* by coercing
     `oneHandMult` to 0 in the config JSON, so the JSON never lies about
     a stored pref. It is mandatory, not cosmetic: the two narrowings
     compose multiplicatively (one-handed narrows inside the 1637 canvas,
     floating narrows the canvas's rendered width), and `oneHandMult=4`
     at preset S would give ~19dp keys. The hand icon stays in the strip
     (`placeFi` lays it out on a fixed 6-slot pixel grid, so hiding one
     would leave a hole) but is inert and explains itself via `flashMsg`.

- **Phase 8 (P8.1) — typed-content recovery buffer: +3 methods
  (`recoveryHistory`, `recoveryDelete`, `recoveryClear`), zero new
  Kotlin→JS pushes, and — deliberately — zero capture methods.**
  This is the item `docs/ARCHITECTURE_NOTES.md` §11.5 recorded as
  "evaluated and deliberately NOT built", with three objections and a
  six-item re-entry checklist. It is now built; §11.5 has been rewritten
  to answer each objection directly, and §11.7 documents the mechanism.
  All three rows are in the table above. The reasoning:

  1. **Why the buffer's content comes only from an authorship ledger, and
     never from a field read.** Every earlier sketch captured *the text
     that was disappearing from the field* and then filtered it for
     provenance — which is what generated §11.5's objection 3 ("a blur
     snapshot captures the field's FULL current content, including text
     pasted, autofilled, or already present before this keyboard ever
     touched it"). That ordering cannot be repaired: a filter you *apply*
     is a filter someone can forget to apply. P8.1 inverts it. A Kotlin
     `authoredTail` records what this keyboard commits, and destructive
     operations donate no text at all — they report a **count**, and the
     characters are taken off the ledger's tail. The consequence is
     structural rather than procedural: **the buffer cannot contain text
     the keyboard did not author, because it has no code path that reads
     the field.** Not one capture site calls `getExtractedText`,
     `getTextBeforeCursor`, or `getTextAfterCursor` — asserted by
     `tests/recovery-source.test.js` so a later refactor cannot quietly
     undo it. The single exception where a caller passes text *in* is
     `deleteBack`'s selection branch, and there the text is not trusted
     as content: it is captured only if `authoredTail.endsWith(sel)`,
     which is a provenance proof, not a heuristic.

  2. **Why the buffer is Kotlin process memory — not SharedPreferences,
     not a second prefs file, not `localStorage`.** Re-entry items 3
     (gate in Kotlin at the point of capture) and 4 (stay out of
     `configJson()`'s dump) pull in *opposite* directions for any
     SharedPreferences-backed design: Kotlin-side capture implies
     `clackpad_prefs`, and `configJson()`'s unscoped `prefs.all` loop
     then exports it — which is exactly what already silently happens to
     `clip_history`. Memory-only makes the two requirements the *same*
     requirement, with nothing left for a future maintainer to remember.
     This extends P6.4/P7.2's "exclusion by choosing storage the dump
     physically cannot see" principle one step further than
     `localStorage`, which survives reboot; process memory does not. The
     real cost is named in §11.7.2: an OS low-memory kill of the IME
     empties the buffer, and IMEs are restarted routinely. That is
     accepted — "the keyboard restarted, so the buffer is empty" reads as
     a privacy feature because it is one.

  3. **Why no capture bridge method exists.** JS never initiates a
     capture. All capture is Kotlin-side, inside the `handler.post` each
     destructive method was already using, so `currentPrivateMode` is the
     real *and only* boundary — re-entry item 3 satisfied with no JS weak
     link. `keyboard.html`'s own doctrine comment labels JS-side gates
     "best-effort"; here there is no JS gate to be best-effort *about*,
     because there is nothing for JS to call.

  4. **Why `recoveryHistory()` IS private-mode-gated where `learnedWords()`
     is not.** This is a deliberate divergence from a documented
     convention and is recorded as such. `learnedWords()` and
     `clipHistory()` are ungated on the stated grounds that reads of
     already-vetted *past* data are safe — but those return a
     frequency-ordered word list and explicitly-copied text respectively.
     This one returns **reconstructable prose, for display**, and
     painting recovered plaintext on screen while a password or incognito
     field is focused is the single context this app's posture is most
     careful about. The entries are not *deleted* by the gate — that
     would punish the user for tapping into a password box — they simply
     become invisible until the private field is left. `keyboard.html`
     independently drops the Recovery tab under `PRIVATE_MODE`, the same
     "nothing to tap through to" treatment the AI tab gets; the Kotlin
     gate is the real one.

  5. **Why there is no pin, unlike `clipPin`.** The TTL *is* the safety
     property of this store. `clipPin`'s own kdoc reasons that pinning
     lets "a secret quietly outlive its expiry window" and therefore
     refuses to pin an unrevealed sensitive clip — here that risk applies
     to **every** entry, since none of them is text the user chose to
     save, so the escape hatch is not built at all rather than built and
     restricted. `recoveryClear()` correspondingly has nothing to exempt.

  6. **Why zero added IPC on the delete path.** `PERF_BUDGETS.md` and
     `reportTouch2Char` exist to protect the 26 ms backspace auto-repeat
     floor (~38 deletes/second). A capture that re-fetched the deleted
     characters via `getTextBeforeCursor(1,0)` would add ~38 synchronous
     binder round trips per second to the hottest path in the app. The
     deleted text is read from the ledger instead, and every hook rides a
     `handler.post` that was already happening — **no new `handler.post`,
     no new IPC, on any path**. Likewise `deleteWord`/`deleteLine` needed
     no widening of `BoundScan`: a length is all the ledger requires.

  7. **Why the recovery state takes a lock when `clipHistory` does not.**
     Bridge methods run on the WebView's JS binder thread while ledger
     mutation runs on the main thread, so the two genuinely race.
     `clipHistory`'s `ArrayDeque` is read cross-thread with no
     synchronization at all; rather than replicate that, all recovery
     state is guarded by one uncontended `synchronized(recoveryLock)`.
     A few nanoseconds on an uncontended monitor is nowhere near the
     typing budget. Flagged here as an **intentional improvement on the
     neighbouring precedent**, not an inconsistency to be reconciled.

  8. **PreviewBridge deliberately omits all three**, exactly as it omits
     `setFloatMode`/`setFloatPreset`: `const canRecover = !!(bridge &&
     bridge.recoveryHistory) && !PRIVATE_MODE` in `buildClipboard` is the
     mechanism that hides the Recovery tab in the Settings live preview
     and the home-screen showcase. A no-op stub would render a tab whose
     "Turn on in Settings" button goes nowhere
     (`PreviewBridge.openSettings` is itself a no-op). Both config
     builders still emit `"recoveryWindow"` — the two-builder invariant
     requires the preview to carry every key the service does.

- **P8/P8.1 adversarial-review follow-up — +2 methods
  (`commitPastedText`, `restoreChar`), zero new Kotlin→JS pushes, one
  behaviour change to `recoveryHistory()` (app scoping).**
  A three-lens review of P8 + P8.1 found that the recovery buffer's
  headline structural guarantee — *"it cannot contain text the keyboard
  did not author, because it has no code path that reads the field"* —
  was true of the P8.1 block and false of the system, because both ends
  of the leak lived **outside** that block. The fixes and the reasoning:

  1. **Why provenance had to become part of the bridge contract rather
     than a Kotlin-side inference.** `commitText` was the single "put
     characters in the field" method, and it called `noteAuthored()`
     unconditionally *for every caller*. Several of those callers are not
     typing: `clearField()` reads the **whole field** with
     `getExtractedText` and returns it to JS so the 4-second Undo flash
     can put it back, and JS put it back through `bridge.commitText(old)`
     — so a user who scrub-cleared a field containing an autofilled
     address, a host-app paste, or a pre-existing draft, then tapped
     Undo, had that text promoted into the ledger, from where a later
     backspace run (≥ `RECOVERY_MIN_DELETE`) or a field-leave (≥
     `RECOVERY_MIN_LEAVE`) put it in the recovery buffer. The Clipboard
     tab, the trackpad clip strip and the Recovery tab did the same for
     stored clips — **including clips `ClipSensitivity` had flagged as
     card numbers or OTPs and rendered masked**, since a swipe-up inserts
     without revealing. That contradicted `docs/privacy.md`,
     `docs/data-safety.md`, the Settings hint, the in-keyboard explainer
     and §11.7.4's "zero retention" claim, all at once.

     Kotlin cannot tell these apart: at `commitText` a string is a
     string. **Only the call site knows where the characters came from**,
     so provenance became an explicit part of the contract — one method
     per provenance, each with a fixed ledger effect: `commitText` →
     `noteAuthored`, `commitPastedText` → `clearAuthored`, `restoreChar`
     → un-record. That is why this is two methods and not a boolean
     parameter on the hot path: a flag can be defaulted wrong and reads
     as an option, whereas a differently-named method makes "which of
     these three is this?" an unavoidable question at every new call
     site. `keyboard.html`'s `commitForeign()` wrapper deliberately has
     **no `commitText` fallback** — silently degrading to the ledgered
     path is precisely the defect being fixed.

  2. **Why `restoreChar` exists rather than a heuristic.** P8.1 detected
     swipe-to-delete's put-back by testing whether the committed text was
     a prefix of the still-open coalescing loss, and un-recording it if
     so. That shape is not unique to the gesture: **delete a run, then
     retype it** — the most ordinary thing a user does after a mis-held
     backspace — matches it character for character, silently eating the
     head of the pending entry, or shrinking it below
     `RECOVERY_MIN_DELETE` so it is discarded entirely. The user would
     then open Recovery and be handed a mangled fragment of their own
     draft by the one feature whose whole job is not to do that. Timing
     or length narrowing shrinks that window but cannot close it: from
     Kotlin the two cases are genuinely indistinguishable. `keyboard.html`
     already knows which one it is doing, so it now says so. One extra
     bridge method is a much better price than a safety net that
     truncates.

  3. **Why `recoveryHistory()` is now scoped to the focused app.**
     Entries carried no package and were filtered only by
     `currentPrivateMode` + TTL, so a private draft typed in a messaging
     app was fully revealable — and swipe-up insertable, into a web form
     — from inside any other app. Nothing in the docs, the Settings hint
     or the explainer disclosed that, and the feature's own framing ("put
     back text you typed and deleted") reads as excluded; it also left a
     P2.4 force-incognito app protected from *capture* but not from
     having some other app's captured draft painted inside it. Unlike the
     clipboard — whose contents the user *deliberately* copied — these
     entries are captured involuntarily, which is the same distinction
     §11.5 objection 1 and the no-`ClipSensitivity`/no-pin decisions rest
     on, so the buffer follows the stricter rule. `RecoveryItem.pkg` is a
     **filter, not a label**: it is never displayed (a source-app footer
     would leak the origin to a shoulder-surfer for no benefit, since the
     only app that can see an entry is the one it came from) and never
     persisted. Entries are filtered, not deleted — returning to the
     originating app shows them again, subject to TTL.

  4. **`PreviewBridge` implements both new methods** — the opposite of
     its `recoveryHistory`/`setFloatMode` treatment, and for the opposite
     reason. Those two are omitted *so that* `keyboard.html` hides a tab
     that would not work in the Settings live preview. These two are
     ordinary text insertion with no IME-only dependency, and because
     `commitForeign()` refuses to fall back to `commitText`, omitting
     them would silently break the clip strip, the scrub-clear Undo and
     swipe-to-delete's restore half in the preview.

- **312f935 — merge: "Your Vernacular" (6e) + quick-pull + autocorrect
  overhaul meet Phases 5-8.** This branch (Phases 5-8: trackpad moat,
  typing intelligence, power-user surface, floating mode, recovery
  buffer) merged with a parallel line of work (main: 6e's on-device
  vernacular learning, spacebar quick-pull gestures, an autocorrect
  overhaul, and a 33-bug hardening pass). Paid off here per bridge
  discipline — this entry was missing until the layer-2 vernacular work
  came back to touch the same files and found it. Bridge-relevant
  resolutions, net **+3 methods** (see the header count above):

  1. **The one genuine collision: `learnedWords()`.** Both lines
     independently built on-device learned-word storage under the SAME
     SharedPreferences key (`"learned_words"`) AND the SAME bridge method
     name (`learnedWords()`) — a Kotlin redeclaration (two function bodies
     for one signature), not a mergeable line-level conflict; git cannot
     three-way-merge "which body wins." **6e won on substance**: per-language
     AND per-app lexicon buckets (P6.1 had one flat map), a promotion
     threshold before a word may suggest (P6.1 suggested immediately),
     dictionary-overlap skipping (P6.1 tracked words the base dictionary
     already knew), per-app-weighted ranking, spacebar quick toggles
     (flick up = pause vernacular in this app, pull down = second
     language), and a real in-keyboard "learned words" list UI (Settings
     ▸ Your Vernacular). P6.1's `PersonalDict.kt` is **deleted**, and its
     `learnWord(word)` method is **removed** (see the table above — this
     is a genuine method removal, not a rename: 6e's write path is
     `vernObserve()` → `saveLearnedWords()`, a whole-blob debounced write,
     not a per-word fire-and-forget call). `learnedWords()` itself
     survives by name but its **return shape changed**: P6.1 returned a
     JSON array of learned words, most-frequent first; 6e returns the raw
     `VERN_STORE` JSON object (see the table row above). Any code still
     assuming the old array shape is stale — `PreviewBridge.learnedWords()`
     returns `"[]"`, the P6.1 shape, and was NOT updated (Preview never
     meaningfully exercises the vernacular UI, so this was low-value to
     fix and is called out rather than silently left).

     P6.1's stricter privacy predicates were **not discarded** in this
     resolution — they were grafted onto 6e's gate: `isSensitiveField()`
     is now the **union** of 6e's own `TYPE_TEXT_FLAG_NO_SUGGESTIONS` check
     and P2.1's `computePrivateMode()` (password fields,
     `IME_FLAG_NO_PERSONALIZED_LEARNING` / browser incognito, the P2.4
     force-incognito app list), delegating to `computePrivateMode()` rather
     than re-listing its predicates so the two checks can never drift apart
     again. **This closed a real hole**: pre-merge, 6e's vernacular layer on
     its own line would have kept learning from Chrome/Firefox incognito
     tabs and force-incognito apps, since it only ever checked its own
     narrower `NO_SUGGESTIONS` predicate — see `docs/ARCHITECTURE_NOTES.md`'s
     merge section for the full before/after and why this must never be
     narrowed back. Pushed to JS as the new `setFieldSensitive`/`setFieldApp`
     Kotlin→JS pushes (see the table above) — both entirely absent from
     this branch pre-merge, both now documented there for the first time.

  2. **Four bridge methods brought in whole from 6e's line**:
     `saveLearnedWords` (the write half of the `learnedWords()` pair above),
     `setLang2`/`lastLang2` (second-language persistence for the spacebar
     pull-down and its toggle-back), and `setTpClickMode` (the trackpad
     click-button mode offer). None of these existed on this branch before
     the merge; all four are documented in the table above for the first
     time by this entry.

  3. **`setLang2`'s allow-list widened 7 → 11 languages.** This branch's
     pre-merge `setLang2` only validated `hi,es,fr,de,it,pt,nl` (7 codes,
     from its own five-inline-dictionary second-language work); Settings'
     `langChips` and `keyboard.html`'s `LANG2_CODES` both already offered
     11 (adding `pl,tr,id,ro`). The spacebar pull-down gesture would
     silently reject those five even though Settings let a user pick them
     and the dictionaries existed — the fix widens the Kotlin-side
     allow-list to match, a behavior change to an existing method with no
     signature change (same "still document it" bar as P2.2's `clipDelete`
     semantics change). This branch's **lazy-fetch** `lang_<code>.json`
     dictionaries (P1.4) were kept over 6e's line's five **inline**
     dictionaries for the same five languages — a strict superset (11
     lazy-fetched codes vs. 5 inline ones) with the better cold-boot-cost
     property P1.4 was built for.

  4. **Other merge resolutions with no bridge-method-surface change, noted
     for completeness**: `clearField`'s thread-hop fix (from the 33-bug
     hardening pass) was kept, with P8.1's recovery-ledger capture riding
     inside the same `handler.post` so ordering between the two features
     is preserved (see `docs/ARCHITECTURE_NOTES.md` §11's `clearField`
     sections — still accurate post-merge). `populateInputView` adopted
     the other line's destroy-outgoing-WebView leak fix into this branch's
     structure (crash guard + floating mode + warm reuse all still apply).
     Clipboard history kept this branch's P2.2 id-based/masked/pinned model
     over the other line's older text-keyed one (strict superset, no
     method-shape change). The a11y-audit baseline moved 21 → 19 (the merge
     brought in the sticker world-editor's new controls pre-labelled with
     role/aria-label, same "label it, don't just bump the baseline" rule
     every other phase in this file follows).

  Both lines' features were verified coexisting post-merge (vernacular
  observe/flush, quick-pull, floating mode, recovery buffer, deterministic
  proofread, touch calibration); build passed; JS tests 55/55 at merge
  time. See `docs/ARCHITECTURE_NOTES.md`'s merge/layer-2 section for the
  full narrative (why 6e won, the `isSensitiveField` union in more
  detail, the `clearField`/`populateInputView` adoptions, and the lang2
  lazy-vs-inline resolution) and `docs/MANUAL_TEST_CHECKLIST.md`'s
  merged-features section for the device checks this merge specifically
  needs (vernacular in a floating keyboard, quick-pull + recovery tab
  coexistence, incognito-tab non-learning).

- **Layer 2 — learned phrasing (VERN_PAIRS).** **Zero new
  `@JavascriptInterface` methods, zero new Kotlin→JS pushes** — this is the
  point of the design, not an incidental fact: the owner's brief for this
  work explicitly required reusing the existing `saveLearnedWords`/
  `learnedWords` bridge pair rather than adding a parallel one. Two existing
  contracts change, both noted in their table rows above:

  1. **`learnedWords()`'s payload shape gains a reserved key.**
     `VERN_STORE` (the object `learnedWords()` returns and
     `saveLearnedWords()` accepts) gains `"_pairs"`, one level deeper than
     the existing `"<lang>"`/`"<lang>@<pkg>"` word buckets and shaped the
     same way one level down: `_pairs: {"<lang>": {"prev word": count},
     "<lang>@<pkg>": {"prev word": count}}`. Kotlin does not parse past "is
     this valid JSON" (`saveLearnedWords`'s `org.json.JSONObject` check) —
     the shape, including `_pairs`, is entirely `keyboard.html`'s contract
     (`vernFlush()`/`vernRebind()`/`vernLoad()`). `"_pairs"` can never
     collide with a real language-bucket key: those are always lowercase
     BCP-47-ish codes (`en`, `hi`, `en@com.example.app`, …), never starting
     with `_` — the same invariant `"_offApps"` already relied on, extended
     rather than reinvented.

  2. **`saveLearnedWords`'s size cap raised 65536 → 131072**, and
     `SettingsActivity`'s backup/restore import cap for the same
     `"learned_words"` pref raised to match (both live in
     `HorizKeebService.kt`/`SettingsActivity.kt`, see their kdoc/comments).
     Checked, not assumed: `_pairs` keys are two words ("prev word") and
     both the per-language AND per-app pair buckets accumulate across
     every app the user has ever typed in with the layer on, not just the
     currently-focused one (same accumulation pattern the pre-existing word
     buckets already had — see §13.1's per-app-bucket design) — so for a
     heavy multi-app user, `_pairs` alone can realistically approach the
     word buckets' own footprint. The old 65536 cap covered a realistic
     heavy-use case for words alone but not comfortably once pairs are
     added too; raised to 131072 rather than re-architecting the "one JSON
     blob, hard cap, silently reject if over" scheme itself, which is out
     of scope for this feature. Still a firm ceiling — `saveLearnedWords`
     silently no-ops (does not throw, does not partially persist) if a
     pathological case still exceeds it, exactly as before, just at double
     the previous threshold. The import-side cap in `SettingsActivity` MUST
     stay in sync with this one: a backup exported near the old cap and
     re-imported under a lower cap would truncate a valid JSON blob into an
     invalid one, silently discarding ALL learned vernacular (words AND
     phrasing) on re-import, not just whatever was over the new limit.

  No behavior change to `PreviewBridge`'s `learnedWords()`/`saveLearnedWords`
  stand-ins (`"[]"` / no-op respectively, per §13.1) — they never
  meaningfully exercised the vernacular UI before this and still don't.
  See `docs/ARCHITECTURE_NOTES.md` §13.6 for the design (why bigrams, not
  grammar) and the AI/deterministic proofread protections built alongside
  this bridge-contract change, and `docs/MANUAL_TEST_CHECKLIST.md`'s layer-2
  device checks.

- **Store flavors (`play` + `foss`)**: no `@JavascriptInterface` method was
  added, removed, or changed shape. `aiSupported`, `aiRequestSupport`,
  `aiRewrite`, `aiComplete`, and `recognizeInk` now have flavor-conditional
  *implementations* behind the same signatures — see each row's own
  "Store flavors" note above for exactly what each resolves to on `foss`.
  `AiEngine`/`InkRecognizer`/`BillingManager` moved from `src/main/kotlin/`
  to `src/play/kotlin/`, with a same-public-surface stub added at
  `src/foss/kotlin/`; `HorizKeebService.kt`/`SettingsActivity.kt` (shared
  `src/main`) needed no call-site changes beyond one new branch in
  `SettingsActivity.buildProSection()` on a compile-time constant
  (`BillingManager.STORE_BILLING_SUPPORTED`), which is not a bridge method
  and has no JS-visible effect. Full design: `docs/ARCHITECTURE_NOTES.md`
  §15.

- **Local GGUF inference (llama.cpp port) + `.task` catalogue entry**: no
  `@JavascriptInterface` method was added, removed, or changed shape.
  `LocalGgufAi`/`LlamaCppEngine`/the `:llama-native` module are pure Kotlin/
  native code with no bridge surface at all — `keyboard.html` has no idea a
  second local-model runtime exists, and doesn't need to. The only call-site
  changes are inside `HorizKeebService.kt`'s existing `aiRewrite`/
  `aiComplete`/`aiSupported`/`buildConfigJson()` methods, which now dispatch
  through new private `localModelEnabled()`/`localModelRewrite()`/
  `localModelComplete()` helpers instead of calling `LocalModelAi` directly
  — an internal routing change, invisible to JS and to `PreviewBridge` (which
  never modeled local-model routing at all). `ModelCatalogue.kt`'s
  `Entry.taskCompatible` was renamed/generalized to `Entry.format`/
  `Entry.runtimeSupported` (see `docs/ARCHITECTURE_NOTES.md` §16.6) — a
  Kotlin-only API used by `SettingsActivity`'s coverflow, not exposed
  through the bridge either. Full design: `docs/ARCHITECTURE_NOTES.md` §16.
