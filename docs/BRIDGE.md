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

## Current surface (41 methods, +1 as of Phase 2 P2.3)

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

| Method | Params → Returns | Throws | Privacy implications |
|---|---|---|---|
| `commitText` | `text: String` → `Unit` | — | Commits into whatever field is focused. Deliberately NOT gated on password/incognito fields — the user must still be able to type into a password field; P2.1 gates the *reads* (AI context) and *reactive* features (voice), not committing keystrokes. |
| `typeKey` | `ch: String` → `Unit` | — | Same as `commitText`, via a real KeyEvent when possible. |
| `deleteBack` | — → `Unit` | — | none |
| `moveCursor` | `steps: Int` → `Unit` | — | none |
| `moveCursorVert` | `steps: Int` → `Unit` | — | none |
| `keyCombo` | `ch: String` → `Unit` | — | none |
| `selectWord` | — → `Unit` | — | none |
| `selectExtend` | `steps: Int` → `Unit` | — | none |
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
| `clearField` | — → `String` (old text) | — | Returned text is only used for JS-side undo, held in memory, never persisted or transmitted. |
| `clipHistory` | — → `String` (JSON array of `{id,text,at,sensitive,pinned}` objects, newest first) | — | **Returns clipboard history contents to JS.** `at` is capture time (epoch ms). `sensitive` (P2.2) is a heuristic classification (`ClipSensitivity.kt`: Luhn-valid card-number-shaped digit runs, bare 4–8 digit OTP-shaped runs, long mixed-case+digit no-whitespace token-shaped strings) the caller MUST render masked (•••• + explicit reveal tap), not plain text — see `keyboard.html`'s `buildClipboard()`. `pinned` (P2.3) is toggled via `clipPin` and exempts the item from expiry (below) — the JS panel sorts pinned items to the top. Expired, non-pinned entries (per the `clip_expiry` setting) are purged server-side before this returns — see `purgeExpiredClips()`. **P2.2: nothing is captured into this store at all while the field focused when the copy happened is in `currentPrivateMode`** — see `pushClip()`'s privacy note for the important caveat that this listener is global and not always attributable to a specific field. |
| `clipDelete` | `id: String` → `Unit` | — | Mutates clipboard history. **P2.2: parameter changed from the clip's raw text to its `ClipItem.id`** (ids are stable per-capture, independent of text, so this also works correctly on masked/sensitive entries the caller never displayed in plain text). |
| `clipClear` | — → `Unit` | — | Clears clipboard history — unscoped, wipes pinned items too. |
| `clipPin` | `id: String, pinned: Boolean, revealed: Boolean` → `Unit` | — | **P2.3.** Pins/unpins a clip so `purgeExpiredClips()` skips it regardless of age. Mutates clipboard history (same store as `clipDelete`). If `pinned=true` and the item is `sensitive`, this no-ops unless `revealed=true` — Kotlin has no notion of "revealed" on its own (that's an ephemeral, JS-only, panel-session concept — see `keyboard.html`'s `revealedClipIds`), so `revealed` is the caller's self-reported signal; this is a defense-in-depth backstop, not a guarantee, matching every other JS-reported signal in this bridge. Unpinning is always allowed regardless of `revealed`. The JS UI (`buildClipboard()`) already hides/disables the pin action on a masked-and-not-yet-revealed card, so in practice this path is rarely exercised, but it's the actual boundary. |
| `openSettings` | — → `Unit` | — | none |
| `startVoice` | — → `Unit` | — | Toggles on-device voice dictation. **P2.1: no-ops (does not start listening) while `currentPrivateMode` is true** — password field, `IME_FLAG_NO_PERSONALIZED_LEARNING` (Chrome/Firefox incognito), or a P2.4 force-incognito app rule. JS also skips the call client-side (see `keyboard.html`'s voice tab), but this Kotlin-side check is the actual boundary. |
| `vibrate` | `type: String = "key"` → `Unit` | — | none |
| `aiSupported` | — → `Boolean` | — | none |
| `aiRequestSupport` | — → `Unit` (async `onAiSupport`) | — | none |
| `textBeforeCursor` | `n: Int` (clamped 1–2000) → `String` | — | **Returns field content to JS**, used as AI context. **P2.1: returns `""` while `currentPrivateMode` is true** (password field / incognito imeOptions flag / P2.4 force-incognito app rule) — independent of whether JS itself chose not to call it. |
| `textAfterCursor` | `n: Int` (clamped 1–2000) → `String` | — | Used for AI context AND (separately) auto-pair overtype detection. **P2.1: returns `""` while `currentPrivateMode` is true**, same as `textBeforeCursor`. JS's auto-pair caller does not additionally gate this client-side (see `keyboard.html` `autoPairHandle` comment) — it relies on this Kotlin-side `""` and degrades gracefully (stops overtype-stepping, still inserts a fresh pair). |
| `aiRewrite` | `text: String, tone: String` → `Unit` (async `onAiRewrite`/`onAiError`) | — | May route to a BYO remote endpoint (opt-in, user-configured) — the one legitimate network egress path besides Tenor GIF search and ML Kit model download. On-device/local-model paths never leave the device. **P2.1: no-ops entirely while `currentPrivateMode` is true** (no network call, no on-device inference, no callback fires). |
| `aiComplete` | `context: String` → `Unit` (async `onAiComplete`) | — | Same routing/privacy notes as `aiRewrite`. **P2.1: no-ops while `currentPrivateMode` is true**, same as `aiRewrite`. |
| `gifList` | — → `String` (JSON array) | — | Lists locally-imported GIF filenames only; no network. |
| `insertGif` | `name: String` → `Unit` | — | Reads a local file, served via `FileProvider`; path-containment-checked against `gifsDir()`. |
| `insertSignature` | `dataUrl: String` → `Unit` | — | Decodes and writes a local PNG file; no network. |
| `recognizeInk` | `payload: String` → `Unit` (async `onInkResult`) | — | Runs ML Kit Digital Ink recognition on-device; the model itself may require a one-time download (the one legitimate ML Kit egress path). |

**None flagged as unused** — every method has at least one JS call site
(cross-checked in Phase 0 recon). Nothing removed this phase.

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
