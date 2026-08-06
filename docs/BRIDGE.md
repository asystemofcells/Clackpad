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
| `aiRewrite` | `text: String, tone: String` → `Unit` (async `onAiRewrite`/`onAiError`) | — | May route to a BYO remote endpoint (opt-in, user-configured) — see P2.5 below for the definitive network-call-site list (this doc previously said "besides Tenor GIF search"; **P2.5 confirmed Tenor GIF search does not exist anywhere in this codebase — that was a stale/incorrect claim in this file, not a real feature**; corrected here). On-device/local-model paths never leave the device. **P2.1: no-ops entirely while `currentPrivateMode` is true** (no network call, no on-device inference, no callback fires). |
| `aiComplete` | `context: String` → `Unit` (async `onAiComplete`) | — | Same routing/privacy notes as `aiRewrite`. **P2.1: no-ops while `currentPrivateMode` is true**, same as `aiRewrite`. |
| `gifList` | — → `String` (JSON array) | — | Lists locally-imported GIF filenames only; no network. |
| `insertGif` | `name: String` → `Unit` | — | Reads a local file, served via `FileProvider`; path-containment-checked against `gifsDir()`. |
| `insertSignature` | `dataUrl: String` → `Unit` | — | Decodes and writes a local PNG file; no network. |
| `recognizeInk` | `payload: String` → `Unit` (async `onInkResult`) | — | Runs ML Kit Digital Ink recognition on-device; the model itself may require a one-time download (one of two ML Kit SDK-internal egress paths — see P2.5 below for the full list). |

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
| `setNetworkActive` | `on: Boolean` | `NetworkIndicator.start()`/`stop()` — called from `RemoteAi.chat` (wrapped in try/finally around the BYO-AI HTTP request), `SettingsActivity.downloadModel`/`pollModelDownload` (start before `DownloadManager.enqueue()`, exactly-once stop on the poll's success/failure/give-up paths), `AiEngine`'s ML Kit GenAI `DownloadCallback` (`onDownloadStarted` → start, `onDownloadCompleted`/`onDownloadFailed` → stop), and `InkRecognizer.ensureModel` (start before `RemoteModelManager.download(...)`, stop in both its success and failure listeners). `NetworkIndicator` itself is attached to the live `HorizKeebService`'s `jsCall` in `onCreate` and detached in `onDestroy`, and is reference-counted so two overlapping egress calls don't let the first one's completion turn the indicator off early. | **P2.5 (second half).** Lights a small always-present dot (`#bbnetdot`, near the chin/fret band, fixed like `#bbprivate` so it survives layout rebuilds) on `keyboard.html` for exactly the span of a real, teammate-audited network call — never during normal typing, on-device-only AI inference, glide, dictation, or translation, all of which stay entirely on-device and never call `NetworkIndicator.start()`. Purely a visibility signal; unlike `setPrivateMode` it never gates or hides anything client-side. See `NetworkIndicator.kt`'s kdoc for the full call-site list and why it can't just read `HorizKeebService.mainView` directly (three of the four call sites only ever hold a plain `Context`, sometimes literally `SettingsActivity`, not the IME service). |
| `setScreenReader` | `on: Boolean` | `HorizKeebService.pushScreenReader()` — called once from `onCreate` (initial state), again from `onStartInputView`, re-sent from `makeKeyboardWebView`'s `onPageFinished` (same load-race reasoning as `setPrivateMode`), and live via `AccessibilityManager.AccessibilityStateChangeListener`/`TouchExplorationStateChangeListener` registered in `onCreate` and unregistered in `onDestroy` — so toggling TalkBack while the keyboard is already showing updates it without needing a fresh field focus. `currentScreenReader` requires BOTH `AccessibilityManager.isEnabled()` AND `isTouchExplorationEnabled()` (bare `isEnabled()` can be true for a non-touch-exploration service, e.g. Braille/switch-access-only, which isn't the drag-to-explore model this gates). | **P4.1.** Sets `keyboard.html`'s `SCREEN_READER` flag, which disarms the long-press-to-alt-glyph timer (`mkBBkey`/`mkLPKey`'s `startHold()`) so it can't fight TalkBack's own explore-by-touch + double-tap-to-activate model — every key's `role`/`aria-label` apply regardless of this flag; only the long-press gesture is gated. |
| `setReducedMotion` | `on: Boolean` | `HorizKeebService.pushReducedMotion()` — same push shape as `setScreenReader`: once from `onCreate` (initial `Settings.Global` read), again from `onStartInputView`, re-sent from `onPageFinished`, and live via a `ContentObserver` (registered `onCreate`, unregistered `onDestroy`) watching `Settings.Global.ANIMATOR_DURATION_SCALE`/`TRANSITION_ANIMATION_SCALE` — either reading `0f` counts as "on" (both are the scales Android's Accessibility ▸ "Remove animations" toggle zeroes together). | **P4.2.** Sets `keyboard.html`'s `OS_REDUCED_MOTION` flag. JS ORs it with the manual `CFG.reducedMotion` Settings toggle in `motionReduced()`; either one silences the board-lighting glyph shimmer/hue-cycle, the trackball's lively hue-cycle, the suggestion-strip glow pulse, the chin's rotating-tip flash (both the CSS pulse and the underlying `setInterval`), the spacebar-adjacent CAPS/battery underglow pulse (gated in `updateCapsBar()` since it's inline-styled, unreachable by any CSS rule), and the glide-trail comet draw (gated at its `drawGlideTrail()` call site, since it's a plain canvas repaint, not CSS). Recon finding: the plan text this shipped against claimed the OS setting was already honoured via a pre-existing `@media(prefers-reduced-motion:reduce)` CSS block — that block only ever covered key-press `transition`s plus two minor pulses (`.bbprivate`/`.bbnetdot`), not any of the paths above; this push is the actual fix, not a confirmation. See `docs/ARCHITECTURE_NOTES.md` §6.6 for the full before/after. |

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
