# Clackpad — Architecture Notes (Phase 0 recon)

> Written against commit `d8f543b` on `claude/build-out-x4gcad`, 2026-08-06.
> Produced per `CLACKPAD_BUILD_PLAN.md` §P0.1. Where the plan and the source
> disagree, **the source wins** — every disagreement is called out explicitly
> below, not just implied.

## 0. The build plan's baseline is stale — read this first

The plan was written against a codebase state that does not match this repo.
Concretely:

| Plan assumed | Actual |
|---|---|
| Package `xyz.mdhv.clackpad` | Package **`com.clackpad.ime`** (`applicationId`/`namespace`). `mdhv.xyz` only appears as marketing text/watermark, never as a package/class identifier. |
| Baseline v1.0.2, versionCode 45 | `versionName = "0.9.0"`, **versionCode = 1** |
| `compileSdk`/`targetSdk` 35 → moving to 36 | `compileSdk = 34`, `targetSdk = 34` (installed for this recon) |
| `keyboard.html` ~700 KB | **962,696 bytes** (~940 KB), 15,078 lines as of Wave F. It is also no longer the default engine: `NativeKeyboardView`/`NativeLandscapeKeyboardView` (pure Kotlin/Canvas, no WebView) is now the default under the `native_keyboard` pref (`KbConfig.nativeKeyboardWanted`, default `true`); `keyboard.html` stays selectable as a fallback for one release. |
| Files under `com/mdhv/horizkeeb` (per stale README) | All Kotlin lives under `app/src/main/kotlin/com/clackpad/ime/`. The `IShizukuInput.aidl` path (`com/clackpad/ime/`) and `README.md`'s file map (`com/mdhv/horizkeeb`) also disagree with each other — the README is stale too. |
| An "inline calculator" exists in `keyboard.html` and needs a whitelist audit (P0.1, P0.4) | **No calculator exists anywhere in `keyboard.html`** (grepped `calc`, `Calculator`, `eval(`, `expression` — zero hits beyond layout-math `Math.*` calls). P0.4's calculator-whitelist test target doesn't exist; drop it or confirm with the user before inventing one. |
| A per-app privacy/profile system exists today, overriding only accent colour (§P2.4 says "extend" it) | **Does not exist at all.** No per-package override table of any kind. The only package-name matching anywhere is `CODE_PACKAGES.any { pkg.contains(it) }` for code-aware mode (substring match, not whole-segment — see §5). P2.4 must build this from scratch, not extend it, and should NOT reuse the `contains()` matcher for a privacy-sensitive feature. |
| Repo has a `SCOPE.md` describing app profiles (referenced by one recon pass) | `SCOPE.md` exists at repo root (not under `bb-keyboard/`) and describes product phases **1–7 that are entirely different from this plan's Phase 0–7** (suggestion ribbon, glide typing, haptics, on-device AI, code-aware mode, compliance docs — already implemented per `STATE.md`). The plan's phase numbering is unrelated to and does not supersede this prior history; don't conflate "Phase 5" in `SCOPE.md` (on-device AI) with "Phase 5" in the build plan (trackpad moat). |
| A prior README describing "H-Keeb" / "BB Split" keyboard-switcher name, Phase-2-stub Shizuku mouse control | Shizuku mouse control is **already implemented**, not stubbed: `ShizukuMouseController.kt`, `ShizukuInputService.kt`, and an AIDL contract (`IShizukuInput.aidl`) exist and are wired into the bridge (`padMove`/`padClick`/`padScroll`/`padPinch`, `pointerReady()`). The README under `bb-keyboard/README.md` is stale and describes a much earlier state of the project — do not treat it as current documentation. |

**Net assessment:** this plan's phase *content* (safety net, privacy hardening,
platform compliance, accessibility, trackpad editing, typing intelligence,
power-user surface) is still directionally sound and worth doing — the
architecture described in §0.4 of the plan (one WebView, JS bridge, config
JSON, canvas-unit hairlines) **is** accurate in shape. But every concrete
number, file path, and "already exists" claim needs to be re-derived from
this document, not from the plan text.

---

## 1. `@JavascriptInterface` bridge surface

Two bridge implementations exist, registered under the same JS-visible name
`"AndroidBridge"`:

- **`HorizKeebService.AndroidBridge`** (inner class, `HorizKeebService.kt`) —
  the real IME, installed via `addJavascriptInterface(AndroidBridge(),
  "AndroidBridge")` in `makeKeyboardWebView()`.
- **`PreviewBridge`** (`PreviewBridge.kt`, standalone class) — used by the
  Settings live preview and the home-screen showcase, so `keyboard.html` runs
  unmodified against either host.

### 1.1 Real bridge — `HorizKeebService.AndroidBridge` (40 methods)

| # | Signature | What it does |
|---|---|---|
| 1 | `commitText(text: String)` | Commits printable text via `InputConnection.commitText`. |
| 2 | `typeKey(ch: String)` | Types one char as a real `KeyEvent` when it maps to a keycode (OTP/PIN auto-advance); else falls back to `commitText`. |
| 3 | `deleteBack()` | Deletes selection if any, else one char before cursor. |
| 4 | `moveCursor(steps: Int)` | DPAD_LEFT/RIGHT repeat, capped at 50. |
| 5 | `moveCursorVert(steps: Int)` | DPAD_UP/DOWN repeat, capped at 50. |
| 6 | `keyCombo(ch: String)` | Ctrl+letter combo (a/c/v/x/z/y → select-all/copy/paste/cut/undo/redo) as a real `KeyEvent`. |
| 7 | `selectWord()` | Re-anchors selection to the surrounding word via `setSelection`. |
| 8 | `selectExtend(steps: Int)` | Shift+DPAD extend, capped at 50. |
| 9 | `selectAll()` | `performContextMenuAction(android.R.id.selectAll)`. |
| 10 | `pressEnter()` | Contextual Enter: newline / declared editor action / real Enter KeyEvent, honoring a user override pref. |
| 11 | `onArrowStart(direction: String)` | Starts ~10Hz joystick key-repeat for one direction. |
| 12 | `onArrowEnd()` | Stops the repeat loop. |
| 13 | `onTrackpadDelta(dx: Float, dy: Float)` | Raw trackpad delta; moves real pointer if Shizuku ready, else emulated DPAD cursor scrub. |
| 14 | `onTrackpadClick(secondary: Boolean)` | Click on overlay trackpad. |
| 15 | `pointerReady(): Boolean` | Whether a real system pointer is available (Shizuku). |
| 16 | `padMove(dx, dy: Float)` | Moves the real Shizuku pointer by a screen-px delta. |
| 17 | `padClick(secondary: Boolean)` | Primary/secondary click via Shizuku. |
| 18 | `padScroll(dx, dy: Float)` | Scroll wheel via Shizuku. |
| 19 | `padPinch(factor: Float)` | Pinch-zoom via Shizuku. |
| 20 | `volumeAdjust(dir: Int)` | Two-finger swipe → `STREAM_MUSIC` volume. |
| 21 | `wordJump(dir: Int)` | Two-finger horizontal swipe → Ctrl+DPAD word jump. |
| 22 | `setColorway(cw: String)` | Persists `colorway` pref. |
| 23 | `setOneHand(mult: Int, side: String)` | Persists `one_hand_mult`/`one_hand_side`. |
| 24 | `clearField(): String` | Select-all + delete, returns old text for JS-side undo. |
| 25 | `clipHistory(): String` | Clipboard history as JSON array, newest first. |
| 26 | `clipDelete(text: String)` | Removes one entry, persists. |
| 27 | `clipClear()` | Clears history, persists. |
| 28 | `openSettings()` | Launches `SettingsActivity`. |
| 29 | `startVoice()` | Toggles in-keyboard voice dictation. |
| 30 | `vibrate(type: String = "key")` | Key-click sound + graded haptic, scaled by intensity pref. |
| 31 | `aiSupported(): Boolean` | Whether on-device / BYO / local-model AI is available. |
| 32 | `aiRequestSupport()` | Re-checks AI support async, result via `onAiSupport`. |
| 33 | `textBeforeCursor(n: Int): String` | Up to `n` (clamped 1–2000) chars before cursor. |
| 34 | `textAfterCursor(n: Int): String` | Up to `n` (clamped 1–2000) chars after cursor. |
| 35 | `aiRewrite(text: String, tone: String)` | Routes to RemoteAi (BYO) → LocalModelAi → on-device AiEngine; async via `onAiRewrite`/`onAiError`. |
| 36 | `aiComplete(context: String)` | Same routing precedence; async via `onAiComplete`. |
| 37 | `gifList(): String` | GIF filenames in the app-private `gifs/` folder, newest first, JSON array: the user's imports plus the 16 bundled default GIFs seeded there on first run (`DefaultGifs`, `docs/DEFAULT_GIFS.md`). |
| 38 | `insertGif(name: String)` | Inserts via `commitContent`, checked against the field's accepted MIME types, served through a `FileProvider`. |
| 39 | `insertSignature(dataUrl: String)` | Decodes base64 PNG, writes to `gifs/sig_<nanoTime>.png`, inserts via `commitContent`. |
| 40 | `recognizeInk(payload: String)` | ML Kit Digital Ink handwriting recognition; async via `onInkResult`. |

None of these were confirmed as **definitely unused** — cross-checking against
`keyboard.html`'s JS call sites (§2 below) shows every method name has at
least one call site in JS, so **nothing to delete from the real bridge** based
on this pass. (P0.1 asked to flag unused ones; none found.)

Reverse direction — functions Kotlin calls into JS via `evaluateJavascript`,
hung on `window.*`: `applyConfig`, `resetForNewField`, `onFieldStart`,
`setGlyphBright`, `applyColorway`/`applyFretColorway`/`applyTrackpadColorway`/
`applyTrackballChrome`/`applyColors`, `onVoiceState`/`onVoicePartial`/
`onVoiceRms`, `onInkResult`, `setFieldAction`, `showSymbols`/`showVoice`/
`showDraw`/`showSign`, `onAiSupport`, `onAiRewrite`/`onAiError`/`onAiComplete`.

### 1.2 Preview bridge — `PreviewBridge` (42 methods) — real divergences from #1.1

`PreviewBridge` mirrors the real bridge's method *names* so `keyboard.html`
runs unmodified, but several are no-ops (expected — no real InputConnection,
no clipboard, no GIFs, no Shizuku in a Settings preview) and a few are
**structural mismatches worth fixing under Bridge discipline (§8.2 of the
plan)**:

- `setOneHanded(mode: String)` and `setCodeMode(on: Boolean)` exist on
  `PreviewBridge` but **do not exist on the real bridge at all** — dead/legacy
  stubs, candidates for deletion.
- `aiNextWords(context: String): String` exists on `PreviewBridge` only —
  the real bridge has no such method (it uses `aiComplete` for suggestions).
  Dead/legacy stub.
- `aiComplete(text, tone)` **signature/async mismatch**: real bridge's
  `aiComplete(context: String)` returns `Unit` and replies async via
  `onAiComplete(jsonArray)`; `PreviewBridge.aiComplete` returns `String`
  synchronously (always `""`). If `keyboard.html` ever assumes the async
  callback pattern unconditionally, the preview path silently diverges in
  behavior (not a crash — Android's bridge marshals return values — but a
  correctness gap worth a comment or fix if this file is touched).
- `moveCursorVert` and `padScroll` are **repurposed** in preview to scroll the
  *Settings list* (via an `onScrollStep` callback) rather than move a text
  caret — an intentional, not accidental, divergence; worth documenting in
  `docs/BRIDGE.md` so it's not "fixed" by mistake later.

---

## 2. `EditorInfo` handling — the P2.1 gap, confirmed

**There is no `onStartInput` override at all.** Only `onStartInputView(info:
EditorInfo?, restarting: Boolean)` (`HorizKeebService.kt:1062`), plus a
`fieldActionName(ei: EditorInfo?)` helper (`:936`) and matching inline logic
duplicated inside `pressEnter()`.

Fields actually read from `EditorInfo`, exhaustively, across the whole file:

- `info.packageName` — substring-matched against `CODE_PACKAGES` to toggle
  `currentCodeMode` (`:1070-1071`). This is the **only** IME-side use of
  `EditorInfo` for anything beyond the Enter key.
- `ei.imeOptions` — masked with `IME_MASK_ACTION`, checked against
  `IME_FLAG_NO_ENTER_ACTION` (Enter-key glyph/action only).
- `ei.inputType` — masked with `TYPE_MASK_CLASS`, checked against
  `TYPE_CLASS_TEXT` / `TYPE_TEXT_FLAG_MULTI_LINE` (Enter-key glyph only).
- `EditorInfoCompat.getContentMimeTypes(ei)` — rich-content MIME check inside
  `insertGif`/`insertSignature`.

**Confirmed absent, exactly as the plan suspected but worse than assumed:**
- `IME_FLAG_NO_PERSONALIZED_LEARNING` — zero references anywhere in Kotlin.
- Password variation types (`TYPE_TEXT_VARIATION_PASSWORD`,
  `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD`, `TYPE_TEXT_VARIATION_WEB_PASSWORD`,
  `TYPE_NUMBER_VARIATION_PASSWORD`) — never checked in `HorizKeebService.kt`.
  The one `VARIATION_PASSWORD` hit in the whole Kotlin tree is unrelated
  Settings UI (the BYO-AI API key input field).
- **Consequence**: clipboard capture, AI context (`textBeforeCursor`/
  `textAfterCursor`/`aiComplete`/`aiRewrite`), voice dictation, and clip
  history are **all active regardless of field sensitivity today.** There is
  currently no `privateMode` concept anywhere in the codebase. P2.1 is not
  "harden an existing check" — it's "add the check from zero," on both
  `EditorInfo` inspection and the bridge/JS gating side.
- `currentInputMode` is hardcoded to `"letters"` unconditionally in
  `onStartInputView` — `inputType` class/variation never drives layout
  switching (a comment confirms the old T9 numpad auto-switch was
  deliberately removed). Relevant context for P7 layout work, not a bug.

---

## 3. Clipboard history

Implemented in `HorizKeebService.kt:736-775` ("Phase 5 — fully on-device").

- **State**: in-memory `ArrayDeque<String>`, capped at 20.
- **Capture**: `ClipboardManager.OnPrimaryClipChangedListener`, registered in
  `onCreate()`, seeded from whatever's currently on the system clipboard at
  registration time. Fires globally on *any* system clipboard change — **not
  gated on IME focus or field type at all.**
- **Persistence**: `SharedPreferences` (`"clackpad_prefs"`), single string key
  `"clip_history"`, entries joined with a private separator ``.
- **Bridge surface**: `clipHistory()` (read as JSON array), `clipDelete(text)`,
  `clipClear()`.
- **Exclusion logic today: none.** `pushClip()` only filters blank/whitespace
  text. No check of `currentInputEditorInfo`'s type/variation, no check of
  `ClipDescription.EXTRA_IS_SENSITIVE`, no gating by focused-field type at
  all. This directly confirms the P2.2 need for masking/exclusion — build
  it from scratch, nothing to "extend."

---

## 4. Autocorrect / prediction learning persistence

**No Kotlin-side persistence of learned words, frequency tables, or per-app
adaptive data exists anywhere** (grepped `UserDictionary`, Room, `.db`,
`SQLiteOpenHelper`, "learned" — zero hits).

What *is* persisted via `SharedPreferences` and looks superficially similar
but is **user-authored, not learned**:
- `user_words` — free-text the user manually types in Settings.
- `no_correct` — user-authored exclusion list.
- `snippets` — user-authored `shortcut=expansion` lines.
- `dict_tech`/`dict_slang`/`dict_names` — boolean toggles for bundled
  word-list packs shipped inline in `keyboard.html` (not learned).

**Implication for P6.1**: the "local personalization store" is not a
hardening/extension task, it's greenfield — there is no existing learned-word
substrate on either side (Kotlin confirmed empty; `keyboard.html` uses no
`localStorage`/`IndexedDB` calls either — see §6, dictionaries are static
inline literals, `domStorageEnabled=true` is set but unused for persistence
as far as this recon found). Confirm with a targeted grep before P6 lands in
case something writes to WebView local storage that these three passes missed
(none of the three recon passes found such a call, but none did an exhaustive
`localStorage`/`indexedDB` grep either — worth a 30-second check before P6.1 starts).

**Status: built in Phase 6.** The targeted grep above was re-run before
P6.1 started and confirmed the same zero-hits finding. `PersonalDict.kt`
(Kotlin/SharedPreferences) is the P6.1 store; `domStorageEnabled`'s
`localStorage` finally got a real use in the SAME phase, but for the
UNRELATED P6.4 touch-calibration store, not this one — see §10 for the
full design of both and why they made opposite storage-location choices.

---

## 5. WebView setup

Single factory: `makeKeyboardWebView(mode, side, opaque): WebView`
(`HorizKeebService.kt:1228-1280`), called from `populateInputView()` (docked
keyboard) and `showOverlay()` (landscape overlay). No separate factory
elsewhere.

**`WebSettings`** (`:1230-1239`):
```kotlin
javaScriptEnabled    = true
domStorageEnabled    = true
setSupportZoom(false)
builtInZoomControls  = false
displayZoomControls  = false
loadWithOverviewMode = true
useWideViewPort      = true
cacheMode = WebSettings.LOAD_NO_CACHE
```
Plus `setBackgroundColor(...)`, `isHapticFeedbackEnabled = false` (WebView's
own virtual-key haptic is disabled so `vibrate()` is the only haptic source),
`setOnLongClickListener { true }` (suppresses the long-press haptic).

**`WebViewClient`**: yes, anonymous subclass (`:1246-1276`) overriding:
- `onPageFinished` — pushes initial config via `applyConfig($cfg)`, sets the
  Enter-key glyph via `setFieldAction(...)`.
- `shouldInterceptRequest` — serves imported GIFs from
  `gifs.clackpad.local` with a path-containment check
  (`canonicalPath.startsWith(gifsDir().canonicalPath)`) against traversal.

**`WebChromeClient`: not set anywhere.** No console logging, no permission
handling, no fullscreen video support.

**`onRenderProcessGone`: not overridden anywhere** (zero grep hits). **P1.1 is
not hardening — there is currently zero renderer-crash recovery.** A render
process crash today presumably leaves the keyboard dead until something
external (rotation, input restart, IME recreation) happens to reload it —
this needs verification on device but there's no code path that would catch
it proactively.

**WebView pre-warming: none.** WebViews are created lazily on first
`onCreateInputView`/`showOverlay`. `onCreate()` only does Shizuku connect,
clipboard load, sound pool init — no WebView work ahead of first show. **P1.3
is genuinely new work, not a tune-up.**

**Bridge injection & load**: `addJavascriptInterface(AndroidBridge(),
"AndroidBridge")` then `loadUrl("file:///android_asset/keyboard.html?mode=$mode$sideParam")`.

---

## 6. `keyboard.html` — JS-side structure (4,672 lines: ~1,040 CSS `<style>`, ~3,600 JS `<script>`)

### 6.1 Config JSON

- `const CFG={...}` defaults, starting **line 1355**.
- Entry point from Kotlin: **`function applyConfig(cfg)`** (line **2617**) —
  parses if string, then `Object.assign(CFG, cfg)` (a **merge**, so Kotlin can
  push partial updates), then re-derives second-language dictionary,
  colorways, and layout as side effects.
- A lighter sibling, **`function onFieldStart(mode, code)`** (line **2653**),
  handles per-field-focus updates (sets `CFG.codeMode`, calls
  `resetForNewField()`) without a full config rebuild — this is the reused-WebView-across-fields path.
- 74 distinct `CFG.<key>` reads found via grep (full list in the raw recon
  transcript if needed) — this is the JS-side half of the config surface
  cross-referenced against `KbConfig.kt`/`SettingsActivity.kt` in §7 below.

### 6.2 Tools/clipboard panel — lazy, confirmed

There's no separate "tools panel" built at boot. The `bbclip` panel
(`clipPanelEl`) is created on first `showClipboard()` call
(**line 3412**) and its *contents* — not just first load — are fully torn
down and rebuilt (`innerHTML=''` then rebuild) on **every** open and every
tab switch, via `buildClipboard()` (**3427-3499**). Tabs: Clipboard, GIFs,
Symbols, AI (gated on `CFG.aiAvailable`), Voice, Draw, Sign — each with its
own lazy render function, only invoked when active. **P1.4's "load tab
content on first open, not at boot" is already true today** — nothing to fix
there; if cold-start budget is still missed, the cost isn't in the tools
panel.

### 6.3 Decorative assets — lighter than assumed

- **No inline base64/data-URI images anywhere.** Chin skins are external JPGs
  referenced by relative path (`skins/{leather,carbon,marble,wood,glass}.jpg`,
  15-46 KB each on disk, not inline in the HTML). One skin (`metal`) is pure
  CSS.
- Icons are inline SVG path strings (small — not "heavy").
- Colorway/lighting-effect system (glow/gradient/shimmer/hue-shift keyframes,
  keycap style variants) is pure CSS, no image/binary assets, roughly
  300-400 of the ~1040 CSS lines.
- `game.html` (27 KB) is **fully separate and has zero references from
  `keyboard.html`** — it must be launched directly from Kotlin
  (`GameActivity.kt`/`TypingGameActivity.kt`), not lazy-loaded from within the
  keyboard WebView. P1.4's "split the two games into separate assets loaded
  on demand" is **already the case** — there's only one game entry point
  referenced from `keyboard.html`'s JS at all... actually zero, confirm
  against `GameActivity`/`TypingGameActivity` before assuming any change is
  needed here.
- Word dictionaries (base English + 11 bundled second-language lists — the
  plan text says 10, but `WORDS_HI/ES/FR/DE/IT/PT/NL/PL/TR/ID/RO` and
  `SettingsActivity`'s `langChips()` list both count 11 — + tech/slang/names
  packs) **were** all inline JS string literals, eagerly parsed at cold boot
  regardless of whether `CFG.lang2`/`CFG.dictPacks` ever selected them. **P1.4
  fixed this**: each of the 11 language lists and 3 packs now lives as its
  own file under `assets/dicts/` (`lang_<code>.json`, `pack_<name>.json`) and
  is fetched on demand — `loadLang2()` / `loadDictPacks()` /
  `fetchDictJson()`, wired into `applyConfig()` — the first time a config
  actually selects it, then cached in memory (`_lang2Cache`/`DICT_PACKS`).
  Base English (`WORDS`) is unaffected — still inline, since it's always
  needed. The on-device reliability of `file://` `fetch()` inside the
  WebView has not been verified on a real device from this build
  environment — see `docs/MANUAL_TEST_CHECKLIST.md`'s P1.4 section.

### 6.4 Core logic locations (for P0.4's headless harness)

| Feature | Function(s) | Lines |
|---|---|---|
| Autocorrect / spell scoring | `TYPO`, `editDistCap` (banded Levenshtein), `bestCorrection`, `KEY_ADJ`, `isAdjSub`, `fatFingerFix`, `applyDict`, `wordRank`, `correctionFor`, `autocorrectWord` | 1745-1882 |
| Glide/swipe decode | `glideLetterCenters`, `resamplePoly`, `decodeGlide` (coverage + path-shape + frequency scoring), `showGlideRibbon`, `commitGlideWord` | 4265-4436 |
| Swipe gesture plumbing | `attachSwipeGesture` | 4466-4592 |
| Auto-pair bracket/quote | `PAIRS`, `CLOSERS`, `autoPairHandle(ch)` | 2123-2137 |
| Code-mode symbol/variant matching | `CODE_SYMS`, `CODE_VARS` (F→false, T→true, N→null, U→undefined, C→const, L→let, R→return, I→import, E→export) | 1731-1733, consumer 2234-2238 |
| List-continue | `handleListContinue()` | 2260-2282 |
| **Inline calculator** | **does not exist** — see §0 | — |

### 6.5 Accessibility — confirmed near-zero, worse than "no ARIA"

- `role=` : **0 occurrences** in the entire file.
- `aria-` : **2 occurrences total**, both `aria-hidden="true"` on decorative
  icon SVGs — i.e. the only existing ARIA usage actively **hides** icons from
  assistive tech, it doesn't label anything.
- No `tabindex`, no `<label>`, no live regions. Keys are plain `<div>`s with
  click/touch handlers only.
- **P4.1 is a from-scratch build, not an enhancement pass.**

**P4.1 build findings (recon corrections):**
- The old split twin-thumb keyboard (`#padL`/`#padR`/`#thumbL`/`#thumbR`/
  `#stick`/`.trackpad`, built by `mkKey`/`mkFn`/`buildCols`/`buildThumb`) is
  **dead code in the shipping app**. It only renders for
  `mode=land&side=left|right`; a full grep of every real
  `makeKeyboardWebView`/`loadUrl` call site in `HorizKeebService.kt` and
  `SettingsActivity.kt` found only `mode=port` and `mode=landport` ever
  loaded. "Landscape split halves" in the plan's P4.1 text refers to the
  *other* landscape implementation — `buildLandPort`/`buildLandPortLinear`'s
  `mkLPKey`-built two-half split canvas (its own comment literally describes
  itself as `[left 5-col] | [center trackpad] | [right 5-col]`) — which is
  the one that's actually reachable and got the real fix. `mkKey`/`mkFn` got
  role/aria-label coverage anyway (cheap, guards against the path becoming
  reachable again), but it's excluded from the manual TalkBack checklist.
- `mkLPKey`'s Enter key (landport mode) was built with a **static** icon
  (`ENTERICON`, the generic return-arrow glyph) rather than the same dynamic,
  field-contextual `enterIcon()` portrait's `mkBBkey` already used — i.e. it
  never actually showed the search/send/go/done glyph the plan's P4.1 text
  assumed already existed ("the Enter key already shows the right glyph per
  field type") for landscape users. Fixed as part of P4.1 (now shares
  `enterIcon()`/`.bbenter`'s live refresh with portrait) since an accurate
  `aria-label` needs an accurate underlying value to read from — a small,
  in-scope correction, not a new feature.

### 6.6 P4.2 — accessibility settings hygiene

**Reduced motion — plan claim vs. reality.** The plan's P4.2 text asserted the
OS "Remove animations" setting was "already honoured — confirm". It was not.
Before this pass the only signal was a single
`@media(prefers-reduced-motion:reduce)` block in keyboard.html's `<style>`,
and it only did two things: killed `transition` on key elements, and set
`animation:none` on the private-mode badge (`.bbprivate`) and network-activity
dot (`.bbnetdot`). Everything else kept looping regardless of the OS setting:
- Board-lighting glyph effects — `CFG.primaryEffect`/`CFG.altEffect`'s
  `shimmer`/`shift` variants (`gshimmer`/`ghue` `@keyframes`, `html.pe-shimmer
  .bbk span` etc., ~line 444-472).
- The trackball's "lively" hue-cycle (`tbHue`, `.bborb.lively` etc., ~line
  1012).
- The suggestion-strip glow pulse (`priPulse`, `.bbrbn-sc.pri`, ~line 948).
- The chin's rotating-tip flash (`chinFlash`, `.bbchin-tip`, ~line 369) *and*
  the `startChinTips()` `setInterval` driving the text swap underneath it —
  the CSS pulse was the only visible symptom, but the 17s text-swap timer kept
  running regardless.
- The spacebar-adjacent CAPS/battery underglow pulse (`bbcapspulse`,
  `updateCapsBar()`) — set via **inline** `style.animation`, which no
  stylesheet rule (media query or otherwise) can ever override; this one was
  structurally unfixable by CSS alone.
- The glide-typing trail comet (`drawGlideTrail()`) — a plain per-touchmove
  canvas repaint, not a CSS animation at all; `prefers-reduced-motion` cannot
  touch it by construction.

There's also a second-order question the plan didn't ask but is worth
recording: even where `prefers-reduced-motion` *would* have applied, whether
this app's WebView actually maps Android's `ANIMATOR_DURATION_SCALE`/
`TRANSITION_ANIMATION_SCALE` = 0 to that CSS media feature is a Chromium/
WebView-version question this repo has no way to assert statically. Given
that uncertainty plus the coverage gap above, P4.2 added an authoritative
**native-side** signal instead of relying on the CSS media query: Kotlin reads
`Settings.Global` directly (`HorizKeebService.computeReducedMotionActive()`),
watches it live via a `ContentObserver` (mirrors P4.1's
`AccessibilityStateChangeListener` pattern exactly), and pushes
`window.setReducedMotion(on)` the same way `setScreenReader`/`setPrivateMode`
are pushed (onCreate initial read, onStartInputView, onPageFinished re-push).
JS ORs it with a new manual override (`CFG.reducedMotion`, Settings ▸ Keys ▸
Accessibility ▸ "Reduce motion") in `motionReduced()`; every path above now
checks that single function. The existing `prefers-reduced-motion` CSS block
is left in place as harmless belt-and-suspenders in case the WebView *does*
honour it.

**Text/key scale — tools panel and AI panel were hardcoded, now fixed.** The
plan asked to verify `CFG.suggSize` (Settings "Suggestion size", 0.8-1.6,
pref `sugg_size`) and `CFG.keyH` (Settings "Key Height", 0.8-1.5, pref
`key_h`) "apply everywhere, including the tools panel and AI panel". They did
not: the main keyboard already read `--sugg` (a CSS var driven by
`CFG.suggSize`, set in `applyColors()`) for its own suggestion-strip text, but
the clipboard/GIF/symbols/voice tools panel (`.bbclip-*`/`.bbsym-*`/
`.bbvoice-*`/`.bbgif-*`) and the AI toolbar/sheet (`.bbai-*`) had their own,
completely independent hardcoded `font-size`/dimension values. Fixed by (a)
routing every text `font-size` in both panels through
`calc(Npx*var(--sugg,1))`, and (b) adding a new `--keyh` CSS var (same
`applyColors()`, clamped 0.8-1.5) that fixed-dimension touch targets now scale
through — the voice-tab mic button, the clipboard "Clear all"/"Done" buttons,
the delete/pin icon buttons, the AI accept/cancel buttons, and — notably —
the two places the tools panel builds its own literal key *grids* that behave
exactly like the main keyboard's rows for this purpose: the symbol palette
(`.bbsym-cell`) and the in-panel clipboard-search "keyboard"
(`.bbclip-searchkey`). `--keyh` is scoped to these non-canvas surfaces only —
the main portrait/landscape keyboard rows are still computed directly in
`computeLayout()`/`mkBBkey` from `CFG.keyH`, unchanged.

**Known gap found but NOT fixed here (scope discipline):** the landscape
split keyboard's row heights (`buildLandPortLinear`/`buildLandPort`'s
`R1HL=108, R2HL=104, R3HL=108`) are **literal constants** — `CFG.keyH` is
never multiplied in for landscape, unlike portrait's `R1H_CUR = Math.round(112
*kh)` etc. "Key Height" silently does nothing while the keyboard is in
landscape. This wasn't in the plan's named "tools panel and AI panel" scope,
and fixing it properly means also updating
`HorizKeebService`'s `LANDPORT_CANVAS_H` constant (hardcoded `390.0`, with a
kdoc explicitly noting it "MUST match keyboard.html buildLandPort() LKH") to
a `keyH`-aware formula, which is a bigger, riskier change than this pass's
budget — flagged here for a follow-up, not silently dropped.

**Minimum touch-target sizing — worked numbers.** The canvas is authored at a
fixed 1637-design-unit width (`KBW`) and rendered via
`kb.style.transform='scale(baseS)'` where `baseS = fit.clientWidth/KBW`
(`~line 3769-3772`); `fit.clientWidth` is the WebView's CSS-px viewport width,
which — given `<meta name="viewport" content="width=device-width,
initial-scale=1.0">` — equals the device's dp width 1:1. So **1 design unit ≈
(device dp width / 1637) dp**. This ratio isn't recorded anywhere else in the
repo (the plan assumed it was; it wasn't), so it's captured here. Using
**360dp** as a representative small-Android reference width (a common
"sw360dp" bucket; the conclusion below is not sensitive to this choice — it
holds at 412dp too, see below) gives `baseS ≈ 0.2199`.

At the worst realistic combination the plan named — `key_h` at its Settings
floor (0.8) stacked with `one_hand_mult` at its Settings ceiling (4) — plus
the cosmetic side rail (`rails_on`, defaults off but a legal combination)
also switched on, the single most conservative/narrowest pairing achievable —
home-row (`R2H_CUR`) keys are the shortest row and the one-handed side's key
columns are the narrowest:
- Row height: `R2H_CUR = round(108*0.8) = 86` units → **≈18.9dp** tappable
  height before any fix.
- Column width: `KEY_W_CUR = floor((1637 − 62·2 − 480 − 9·14)/10) = 90` units
  → **≈19.8dp** tappable width before any fix.

Both are far under the ~48dp guideline — and so, for what it's worth, is the
**default** configuration (`key_h=1.2`, no one-hand rail): `R2H_CUR=130u≈
28.6dp`, `KEY_W_CUR=151u≈33.2dp`. This isn't a P4.2 regression; it's how dense
10-column soft keyboards work on phone-width screens generally (Gboard-class
keyboards land in a similar 30-40dp range) — 48dp per-key on a 360dp-wide
screen would need roughly 480dp+ of keyboard width for 10 columns.

The invisible-hitbox fix (`.bbk::before`, `--hitpad-v`/`--hitpad-h`, computed
in `computeLayout()` as ~42% of the current fret gap / column gap on each
side — bounded so two adjacent keys' expanded hitboxes can never overlap, even
at the Settings floor for "Fret Bar Height" of 12 units) reclaims real but
bounded area:
- Row height after: `86 + 2×11 = 108` units → **≈23.8dp** (+26%).
- Column width after: `90 + 2×5 = 100` units → **≈22.0dp** (+11%).

**Honest bottom line: this does not reach 48dp at the extreme stacked
combination**, on a 360dp phone or a 412dp one (`baseS≈0.2517`: 86u→21.6dp
before/27.2dp after; 90u→22.7dp before/25.2dp after). Reaching literal 48dp
there would require the hitbox to visibly encroach well past the midpoint of
the fret/column gap into a neighbouring key's own territory, which trades one
usability problem (small keys) for another (ambiguous taps at the boundary
always resolving to whichever key is later in DOM paint order) — worse, not
better. The fix measurably helps (+11-26% tappable area) without touching the
visual design (the plan's explicit constraint) and without any boundary
ambiguity, but closing the remaining gap at the most extreme user-chosen
settings would need a product decision (e.g. narrowing the `one_hand_mult`
ceiling or raising the `key_h` floor), not a CSS trick — out of scope here,
flagged for follow-up. The spacebar is excluded from the numbers above: its
`clip-path` trapezoid also clips its own `::before`, so the hitbox expansion
degrades to a no-op there — harmless (it's already the widest key on the
board) but worth knowing if it's ever investigated later.

---

## 7. Config surface (`KbConfig.kt` / `SettingsActivity.kt` / `PreviewBridge.kt`)

### 7.1 Two independently-maintained JSON builders — already drifting

- **Settings/preview**: `KbConfig.buildPreviewJson(p, aiAvailable)`
  (`KbConfig.kt:42-136`), called from `SettingsActivity.refreshPreview()`.
- **Real IME**: `HorizKeebService.buildConfigJson()` (`:1340-1439`), called
  from `pushConfig()`.

Both are hand-written string builders reading the same `"clackpad_prefs"`
keys, meant to stay in lock-step. **Confirmed divergences today:**
- `buildConfigJson()` includes `snippets` and `codeMode`; `buildPreviewJson()`
  has **neither** — Snippets and Code Mode can't be felt in the Settings
  preview at all.
- `chinEdit` is hardcoded `true` in preview vs `false` in the real IME
  (intentional — sticker drag affordance — but a manually-kept-in-sync
  literal with no shared source of truth).
- `aiAvailable` computation differs: preview only checks on-device
  `AiEngine.isSupported()`; the real service also OR's in BYO-enabled and
  local-model-enabled. **Preview can under-report AI availability** for the
  two opt-in paths even though Settings lets you configure them.
- **No schema or test asserts field parity between the two builders.** Any
  future `[CFG]` key added to one and forgotten in the other (§8.3 of the
  plan) will silently desync with nothing catching it. Worth a harness test
  once P0.4 lands (assert both builders emit the same key set for a given
  prefs snapshot).

### 7.2 Settings-backed keys — ~80 reachable from the UI, plus dead ones

Full enumeration lives in the raw recon transcript (organized by Settings
section: Setup, Keys & Layout, Appearance, Trackpad, Typing, Feedback, My
GIFs, AI, Advanced/Pro, About). Notable findings:

- **3 fully orphaned prefs** — read by `KbConfig.kt`/`HorizKeebService.kt`
  but never written by any code path: `trackball_color`, `trackpad_colorway`,
  `trackball_chrome`. (The UI actually writes `cursor_color`/`cursor_ring`
  instead — those work; the three orphans are dead reads with no writer.)
- **1 dead shadow key**: `mod_symbols_s` — written by a `carSelect(...)` call
  but never read back anywhere; the real value comes from the paired
  `mod_symbols` boolean.
- `one_hand_mult` is **not settable from the Settings UI at all** — only
  written by the live keyboard's own bridge (`setOneHand()`) when the user
  cycles the one-hand icon on the keyboard itself.

### 7.3 Backup/restore — exists, but as an unscoped raw dump

`configJson()`/`importConfigFrom()` (`SettingsActivity.kt:2591-2670`) do a
**generic dump/restore of the entire `SharedPreferences` map**, not a curated
field list. Because it's unscoped:
- Nothing from §7.2 can be "orphaned by omission" — the mechanism can't miss
  a key.
- But it **will** export/import `key_sound_custom` (a local absolute file
  path — meaningless after reinstall/device change), internal bookkeeping
  like `tutorial_seen`, and the dead `mod_symbols_s`.
- **It exports/imports `pro_unlocked` directly**, with no special-casing —
  a hand-edited or shared config file can set `pro_unlocked:true` and grant
  Pro without going through `BillingManager` at all. This is a real gap, not
  hypothetical — flagging for whoever owns billing integrity, independent of
  this plan's scope.

### 7.4 Pro-gating — a single boolean, weakly enforced

`pro_unlocked` is set **only** by `BillingManager.kt:109-110` on verified
purchase/restore. The gating pattern is **not** "hide the Settings control" —
every picker/toggle stays interactive regardless of `pro_unlocked`. The one
concrete enforcement point found in Kotlin, identical in both JSON builders:
```kotlin
val chinShown = chinOn || !pro   // watermark chin forced on until Pro
```
Most other advertised "Pro perks" (custom colours, key sounds, trackball
chrome finishes, AI tools) are **not enforced anywhere in Kotlin** as of this
recon — they render/function today regardless of `pro_unlocked`. Relevant if
any Phase 6/7 work is meant to be Pro-gated per §8.3 of the plan — there's no
established `proNow`-clamp pattern to imitate; check with the user before
inventing one.

### 7.5 Settings search — does not exist

No search box, no keyword/synonym index on any setting row. Navigation is a
flat 10-item home list → section drill-down. Any `[CFG]` key added per §8.3
of the plan ("a settings-search synonym") has **no existing mechanism to hook
into** — that requirement is currently unsatisfiable as written and should be
either descoped or built as new infrastructure, which is a bigger lift than
the plan implies for a single new key.

### 7.6 Per-app override / privacy-tier system — does not exist (repeats §0)

Confirmed via full-package grep: no `AppProfile`, no per-package pref
namespace, no `PackageManager`-keyed table anywhere. The only package
matching in the app is `CODE_PACKAGES.any { pkg.contains(it) }` for code-aware
mode (`HorizKeebService.kt:66-71`) — a **plain substring match**, not a
whole-dot-segment match, and it only toggles the code-symbol strip, never any
accent/colour. P2.4 and P5.3 both need this matcher to reject bad matches like
`notcom.github.evil` — write a proper segment-anchored matcher (e.g. split on
`.` and compare segment-for-segment, or anchor with `^`/`.` boundaries), don't
reuse `contains()`.

---

## 8. Cross-cutting corrections to the plan text

1. **§0.4 table** — `PreviewBridge.kt`'s role description ("No-op JS bridge
   for the preview") undersells it: most methods are no-ops, but
   `onStickersChanged`, `moveCursorVert`/`padScroll` (Settings-list scroll
   repurposing), haptics, and cursor/text manipulation on the preview
   `EditText` are real, non-trivial behavior. Treat it as "the preview's
   bridge implementation," not literally a no-op stub, when touching it.
2. **§8.2 "delete unused bridge methods found in P0.1"** — none found unused
   on the *real* bridge. Three methods on `PreviewBridge` specifically
   (`setOneHanded`, `setCodeMode`, `aiNextWords`) look like dead legacy
   stubs and are reasonable deletion candidates, but confirm no JS call site
   depends on them existing (even as a no-op) before removing — a
   `bridge.setCodeMode?.(...)`-style optional call would silently no-op
   either way, but an unconditional call without a null-guard would throw if
   removed.
3. **P0.4's calculator test target doesn't exist** — see §0. Either drop that
   bullet from P0.4's DoD or confirm with the user whether a calculator was
   expected/planned elsewhere and got cut.
4. **P1.4's "dictionary is already lazily fetched"** — false; it's eager and
   inline (§6.3). If cold-start P1.4 work is scoped to *confirm and not
   regress* lazy dictionary loading, there's nothing to confirm — it needs to
   be **built** if dictionary weight turns out to matter for the P0.3 cold-start
   budget once real numbers come back from the device.
5. **P2.4 "today app profiles only override accent colour... extend the
   profile model"** — there is no profile model today at all (§7.6). This is
   new-build work, not an extension.

---

## 9. P5.1 — trackpad editing overlay: `InputConnection` reliability by app type

Every P5.1 bridge method (`selectLine`, `selectParagraph`, `extendSelection`,
`deleteWord`, `deleteLine`, `moveCursorBy`, `moveCursorLine`, `pageScroll`,
`getSelectionInfo` — see `docs/BRIDGE.md`) drives the focused field through
one of two mechanisms: **relative key events** (DPAD, Shift/Ctrl+DPAD,
MOVE_HOME/END, PAGE_UP/DOWN) or **`deleteSurroundingText`/manual boundary
scans** via `getTextBeforeCursor`/`getTextAfterCursor`. Deliberately never an
absolute `setSelection(start, end)` call — `ExtractedText`'s offsets are only
trustworthy if the focused app's own windowing and `setSelection` coordinate
space agree, which the plan itself flags as unreliable across apps. This
table is **reasoned confidence, not measurement** — nothing here has run on
a device. Update it with real findings once `docs/MANUAL_TEST_CHECKLIST.md`'s
Phase 5 pass is actually run.

| Mechanism | Plain `EditText` (Notes-style app) | Code editor app | Terminal emulator | Browser text field / `<textarea>` |
|---|---|---|---|---|
| Plain DPAD (char move) | High confidence — this is baseline IME behavior every text view must support. | High confidence, same reason. | Medium — some terminal emulators intercept DPAD for their own scrollback/cursor model rather than passing it to the underlying `InputConnection`; behavior is app-specific. | High confidence for native `<input>`/`<textarea>` via Chrome's IME bridge; embedded custom editors (e.g. a web-based code editor inside a WebView-based app) inherit the "code editor" row's uncertainty instead. |
| Shift+DPAD (char/line select) | High — same baseline contract as plain DPAD. | High to medium — most code editors build on standard Android text-editing widgets even with custom syntax highlighting layered on top. | Medium-low — terminal emulators frequently implement a custom selection model (e.g. long-press-drag rectangle-select) that may not honor Shift+DPAD as extend-selection at all. | High for native fields; uncertain for embedded custom editors. |
| Ctrl+DPAD (word move/select) | Medium — `Ctrl` modifier support on a soft-keyboard-originated `KeyEvent` is NOT part of the mandatory `InputConnection` contract; many simple `EditText` usages happen to inherit it from the platform's default key handling, but a heavily customized view may not. | Medium — same caveat; more likely to be honored in an app built around keyboard shortcuts. | Low-medium — terminals often reserve Ctrl+arrow for their own shortcuts (or pass it through to a shell, which has its own readline-style word-jump that may or may not match). | Medium — depends on the specific web page/editor's own `keydown` handling; Chrome's native `<textarea>` generally honors it, a custom JS editor (e.g. CodeMirror/Monaco embedded in a WebView) may intercept it differently. |
| Ctrl+Home/End ("doc" jump) | Medium — same mandatory-contract caveat as Ctrl+DPAD. | Medium. | Low — likely reserved by the terminal/shell. | Medium, same as Ctrl+DPAD. |
| Page Up/Down | Medium-high for genuinely scrollable multi-line fields; a harmless no-op on short single-line fields (expected, not a bug). | Medium-high. | Medium — terminals often use Page Up/Down for scrollback, which is arguably the *more* useful behavior here even if it's not "move the text cursor." | Medium-high for a large `<textarea>`; depends on the page's own scroll handling otherwise. |
| `deleteSurroundingText` (word/line delete) | High confidence — this IS part of the mandatory `InputConnection`/`BaseInputConnection` contract, unlike the KeyEvent-based mechanisms above. This is exactly why P5.1 chose it over Ctrl+Backspace/Delete KeyEvents for `deleteWord`. | High. | High — even a minimal custom `InputConnection` implementation has to support this for basic backspace to work at all. | High for native fields; embedded custom editors depend on how faithfully they implement `InputConnection` (most do, since basic typing/backspace requires it). |
| `getExtractedText` (for `getSelectionInfo`) | High — returns real, trustworthy offsets. | Medium-high. | Medium — some terminal emulators return a degenerate/placeholder `ExtractedText` since their "document" model doesn't map cleanly to a flat text buffer. | Medium — Chrome's `ExtractedText` for a web `<textarea>` is generally reliable; a custom embedded editor's fidelity varies. |

**Practical implication for the manual test pass**: expect the terminal
emulator to be the roughest edge case (custom selection models, Ctrl+key
conflicts with shell shortcuts), and plain `EditText`-style apps to be the
smoothest. Every mechanism above degrades to "does less than expected,"
never "corrupts the field or jumps somewhere wrong" — that graceful-failure
property was the explicit design goal (see `HorizKeebService.kt`'s P5.1
section-header comment), not an accident.

## 10. Phase 6 — typing intelligence

Confirms and builds on §4's recon: no learned-word substrate, no
deterministic (non-AI) proofreading, and no touch-calibration logic existed
anywhere before this phase — all three (P6.1, P6.2, P6.4) are genuinely
greenfield. P6.3 (capability-gated AI proofreading via the existing `aiRewrite`
bridge method with `tone==="grammar"`) already existed from Phase 5 and was
verified, not rebuilt — see `docs/BRIDGE.md`'s "P6.3 (verification pass)"
changelog entry for the full read-through and the one clarifying finding
(the `"grammar"` tone routes to a distinct `AiEngine.proofread()` client, not
the general rewriter — already gracefully handled, not a bug).

### 10.1 P6.1 — local personalization store: why SharedPreferences, not localStorage

`keyboard.html` sets `domStorageEnabled=true` (§5) but nothing used
`localStorage`/`IndexedDB` before this phase. Two storage options were
weighed for the learned-word store:

1. **JS-only `localStorage`** — simplest, no new bridge methods, and the
   task brief's own hint ("route through existing commit-text call sites")
   suggested this might be sufficient.
2. **Kotlin `SharedPreferences` via two new bridge methods** (`learnWord`,
   `learnedWords`) — chosen instead, for three concrete reasons:
   - **Privacy architecture consistency.** Every other "derived from the
     user's own typing" feature in this app (§2's `currentPrivateMode`,
     clip capture, AI context reads) enforces its privacy boundary
     Kotlin-side, with any client-side check treated explicitly as
     "best-effort UX, not the real boundary" (see `setPrivateMode`'s row in
     `docs/BRIDGE.md`). A JS-only `localStorage` store would have been the
     ONE learning-from-typing feature in this codebase whose only privacy
     enforcement lived in JS — a real, if subtle, architectural
     inconsistency a future reviewer would likely flag.
   - **Free backup/restore.** `SettingsActivity.configJson()`/
     `importConfigFrom()` already dump/restore `prefs.all` unscoped (§2.2's
     `clip_history`, snippets, dictionaries, etc. all ride this for free).
     A learned-vocabulary store SHOULD travel with a user's backup — it's
     personal data worth keeping, unlike P6.4's touch calibration (see
     10.4) which should NOT.
   - **Native "Clear learned words" button.** A JS-only `localStorage`
     store has no clean path for a native `SettingsActivity` control to
     read/clear it (the Settings live preview's WebView shares an origin
     with the real IME's WebView, but reaching into it from a Kotlin
     `Activity` for a simple "clear" button is real plumbing a
     SharedPreferences-backed store gets for free, matching
     `NetworkAudit.clear()`/`clipClear()`'s existing precedent).

   Rejected in the other direction: a new Room/SQLite dependency. The store
   is a small, bounded (see below), flat word→count map with no relational
   structure — a real database is pure overhead for a shape this simple,
   and every other feature-scale store in this app already lives in the
   same `"clackpad_prefs"` SharedPreferences file (`PersonalDict.kt`
   follows that precedent exactly).

**Bounding/eviction**: capped at 1000 entries (`PersonalDict.MAX_WORDS`),
least-frequent (LFU) eviction on overflow — see `PersonalDict.kt`'s kdoc for
why LFU beat LRU here (no per-entry timestamp exists or is worth adding;
frequency is already the exact signal the feature wants back out, so
keeping the highest-frequency entries under the cap keeps exactly what
matters).

**Word-boundary detection**: `keyboard.html` decides WHEN a word is
"finished" (space, Enter, or a narrow punctuation allow-list — see
`docs/BRIDGE.md`'s P6.1 changelog entry for the exact call sites and why
apostrophe/hyphen are excluded from that allow-list). `curWord` is reset to
`''` in roughly 20 places in this file; only ~6 of them represent a
genuinely finished word, and only those got a `noteWordEnd()` call —
instrumenting every reset would have learned mid-word fragments from
gesture/mode-switch resets (alt-symbol commits, ctrl combos, emoji picks,
etc.), polluting the store with noise.

### 10.2 P6.2 — deterministic proofreading: rule selection

Four rules, chosen for a low false-positive rate over broader coverage (see
`deterministicProofread()`'s own comment in `keyboard.html` for the per-rule
reasoning): collapse multi-space runs, collapse repeated consecutive words,
strip space-before-punctuation, and capitalize after a sentence end
(skipped in `CFG.codeMode`). One rule was deliberately NOT built: inserting
a missing space AFTER punctuation (`"Hello,world"` → `"Hello, world"`) —
rejected because it's genuinely ambiguous against decimals (`"3,000"`),
times (`"12:30"`), URLs, file paths, and emoticons, and the plan's own bar
("wrong more often than right is worse than none") isn't clearly met.

**UI surface**: reuses the existing P6.3 "Fix grammar" AI-sheet DOM/CSS
(`aiSheetEl`, the Cancel/Insert row) under a distinct icon (a plain
checkmark, not the ✦ AI sparkle — deliberately NOT implying this runs any
model) and heading (`'PROOFREAD'` vs `'AI REWRITE'`, via `showAiSheet()`'s
new optional `title` parameter). The button occupies the EXACT same screen
slot as the AI ✦ button and the two are mutually exclusive
(`updateAiUi()`'s `proofOk = CFG.localProofread!==false && !CFG.aiAvailable
&& !PRIVATE_MODE`) — chosen over showing both simultaneously because the
AI "Fix grammar" chip already covers every case the deterministic pass
does and more, so surfacing both would just be visual clutter with no
added capability on capable devices. This directly serves the stated
purpose: devices that will never pass `AiEngine.chipsetEligible()` (i.e.
most non-flagship hardware — see `AiEngine.kt`'s kdoc) get a real, if
narrower, on-device proofreading affordance instead of nothing.

**Native board, round 20**: the plain checkmark above was a bare, unlabelled
glyph shown whenever the field had any text, and the owner could not tell what
it did. The native boards now draw a labelled **"Fix typos"** chip
(`StripChipMath.PROOFREAD_LABEL`) and offer it only when tapping it WOULD
change the text just typed: `VernacularGuard.proofreadWouldChange` asks the
same `deterministicProofread` the tap runs, over the read of the field the
typing engine already makes on every keystroke
(`NativeTypingEngine.candidates` -> `EngineHost.onProofreadProbe`), so the
gate costs no `InputConnection` round trip of its own (the old gate did one
`getTextBeforeCursor(1)` per keystroke). Never offered in code fields or
private mode and, after the round-20 review, never in an e-mail / web-address /
filter field (`isRawTextInputType`, which the typing engine leaves exactly as
typed); a field whose app asked for no capitals (a search box) keeps the chip
for repeats and spacing but the sentence-capital rule is dropped from both the
gate and the tap (`VernacularGuard.deterministicProofread(capitalise=...)`, also
off when the user's Auto-capitalise pref is off). The verdict looks only at the
last `VernacularGuard.PROBE_TAIL` (60) characters, so the chip withdraws a few
words after the fault. The attested-pair predicate is the same
`VernacularStore.isAttestedReduplication` the tap uses, so a user's own
"different different" never raises it.

*Strip stability.* The chip is contextual, so it toggles per keystroke; the
candidate strip is therefore anchored and clamped against the CHIP-LESS viewport
(`NativeKeyboardView.stripLayoutViewport`) and only the visible, clipped area
gives way (`stripViewport`). A candidate the chip's edge would cut in half is
withheld (not drawn, not hit-testable: `suggBehindChip`). Toggling the chip moves
no candidate and no divider (pinned by `NativeKeyboardViewStripChipTest`, at rest,
with a typed word, one-handed, at sugg_size 1.7). Landscape: the console strip is
a small block, so the lines above the chip only move when they would otherwise run
under it (and lines that no longer fit are dropped, best-ranked first).

*One chip rule, both boards* (`StripChipMath`): every chip on the strip (pending
choice, glide alternatives, smart chips, Complete, Fix typos) has padding of at
least 14 dp each side, type no smaller than the ordinary suggestions, a minimum
width, equal-width columns with a visible gap, and one fill/ink rule
(`StripChipMath.colors`). Portrait lays them in one row inside the strip band;
landscape (`stacked` / `flow` / `bottomChip`) stacks or wraps them inside the
console strip, because ~137 dp cannot hold two 14 dp-padded chips side by side at
xxhdpi. At the biggest sugg_size the landscape smart-chip row gives up its plain
question, then "✕", then "Copy" rather than draw past the strip.

### 10.3 P6.1/P6.2 config surface

Three new `[CFG]` keys, all pure client-side/UX toggles (not privacy
boundaries — see the note on each in `HorizKeebService.buildConfigJson()`):
`personalize` (`personalize_on` pref, default on), `localProofread`
(`proofread_on` pref, default on), `touchCal` (`touch_cal_on` pref, default
on). Added in lock-step to `KbConfig.buildPreviewJson()` per §7's existing
two-builder-drift caveat. Settings UI: a new "Typing Intelligence" section
in `SettingsActivity.buildTyping()`, placed after "Never Correct" and
before "Second Language" (keeps it grouped with the other
dictionary/correction controls it interacts with).

### 10.4 P6.4 — adaptive touch calibration: algorithm and bounds

**Mechanism**: extends P4.2's existing invisible hit-target expansion
(`.bbk::before`, `--hitpad-v`/`--hitpad-h`, see §6.6) with two new CSS
custom properties, `--nx`/`--ny`, that shift the SAME padding budget
asymmetrically toward one side instead of growing it — reclaiming a few px
from the side the user rarely misses toward and giving it to the side they
favor. At `--nx=--ny=0` (a brand-new user, or `touchCal` off) the CSS
formula reduces algebraically to the exact pre-P6.4 expression — verified
by inspection, not just by intent: `top: calc(-1*var(--hitpad-v,0) +
var(--ny,0px))` etc. with the vars unset collapses to
`calc(-1*var(--hitpad-v,0))`, identical to the P4.2 original.

**Signal**: every genuinely committed tap (not a drag/gesture — `dist<14`
in `mkBBkey`'s `fire()`) on a plain a-z letter key (portrait mode only;
punctuation/symbol/emoji layouts and landscape's separate `mkLPKey` builder
are excluded — see `recordTapCalibration()`'s kdoc) records the offset
between where the tap actually landed and that key's own geometric centre
(`keyCenterOf()`, already used by the glide decoder — same
client-px→logical-canvas-px conversion via `kb.getBoundingClientRect()` /
`rect.width/KBW`, reused here via the new `PORT_KB_EL` global instead of a
per-tap DOM query). This is EVERY committed tap, not just ones later
"corrected" by backspace — a plain rolling average of raw offsets is the
same technique mainstream system keyboards use for touch calibration, and
avoids the extra complexity/fragility of trying to infer "was this
specific tap a mistake" from a backspace-then-retype pattern.

**Storage**: `localStorage` (key `clackpad_touchcal_v1`), a rolling window
of the last 40 samples per letter (`TCAL_MAX_SAMPLES`) — old data ages out
naturally as new taps arrive, so a changed grip (e.g. after resizing
one-handed mode) or a screen replacement self-corrects within ~40 more taps
on each affected key, with no explicit "reset calibration" UI needed. That
control was deliberately NOT built this pass — the small, self-limiting
blast radius (see the bound below) made it low-priority against the rest
of this phase's scope.

**Why `localStorage`, not `SharedPreferences` (unlike P6.1)**: touch
calibration is calibrated to THIS PHYSICAL DEVICE's exact screen/digitizer
characteristics. Carrying it across Settings' backup/restore to a
different phone would be actively wrong, not just unhelpful — the opposite
of P6.1's learned vocabulary, which SHOULD travel with the user. This is a
principled, not incidental, reason the two P6 stores made opposite storage
choices.

**Bound**: `TCAL_MAX_NUDGE = 4` px (logical canvas units, same space as
`--hitpad-h`/`-v`), applied at READ time in `tcalNudge()` — independent of
how far the underlying rolling average has drifted, so a burst of bad data
(a stylus, a glide-overshoot sample, a butt-dial) can't blow the hitbox out
even before the rolling window ages it out. This is a fixed, conservative
constant rather than one derived to mathematically guarantee zero overlap
with a neighboring key's own hitpad allocation (`--hitpad-h` is a small,
fixed `floor(14*0.42)=5px`; the neutral strip between two adjacent
symmetric hitpads is only `COL_GAP - 2*hitpad_h = 14-10 = 4px` wide, per
`computeLayout()`'s own comment) — i.e. at the cap, a nudge CAN reach past
that neutral strip into a few px of the neighbor's own claimed hitpad
territory.

**Known limitation, worth device verification**: where two keys' expanded
`::before` hitboxes genuinely overlap, CSS resolves the tap to whichever
sibling is LATER in DOM order (paints on top), not to whichever hitbox the
calibration nudge favors. Since keys are built left-to-right/top-to-bottom,
this means a nudge is more reliably effective in the direction that
already aligns with the existing DOM-order tie-break than against it. This
is real and was a conscious tradeoff, not an oversight: the alternative
(custom JS pointer-event interception with `elementFromPoint` at an
adjusted coordinate, bypassing native hit-testing entirely) was rejected as
meaningfully riskier — it would mean re-implementing hit-testing outside
the browser's own dispatch for every key's already-substantial gesture
surface (long-press timers, double-tap detection, pointer capture for
drag-select — all wired per-key-element today), a much larger blast radius
for a "simple, low-risk" pass. The chosen CSS-var approach reuses a
mechanism already proven in production (P4.2) and, even in the
worst-affected direction, never regresses below today's un-padded key box
— the real, visible `<button>` element itself is completely unaffected by
`--nx`/`--ny`, only the already-invisible padding layer moves. Likely the
single item in this phase most worth revisiting once real device/touch
data is available — see `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 6 section.

**Also out of scope, by design**: the context-adaptive extra row
(`CFG.adaptiveRow`) and landscape's `mkLPKey` key builder are entirely
separate from `mkBBkey` and were not touched — P6.4 only calibrates
portrait's standard 3-row QWERTY letter grid. A physical key element's
`--nx`/`--ny` are also set ONCE at creation (`mkBBkey` time) and don't
change if that same button later repaints to a different mode's glyph
(sym/emoji) without a full `buildPortrait()` rebuild — so a letter key's
accumulated nudge stays applied to its hitbox even while temporarily
displaying, say, a symbol-mode digit. Given the small bound (4px) and that
`recordTapCalibration()` itself only ever records data while
`keyMode==='letters'`, this is judged low-risk and was left as a known,
documented scope edge rather than adding mode-transition nudge-clearing
logic for a comparatively rare case.

## 11. Phase 7 — power-user surface (final plan phase)

Five items (P7.1–P7.5). Three landed (P7.1, P7.2, P7.4), one was evaluated
and deliberately deferred with a recon finding that changes its risk
assessment from what the plan assumed (P7.3), and one was evaluated and
deliberately deferred on privacy-scope grounds (P7.5's undo half). P7.5's
backup half needed no changes — verified only, see `docs/BRIDGE.md`'s Phase
7 changelog entry.

### 11.1 P7.1 — Dvorak/Colemak layouts: the compaction problem

The plan text frames this as "well-defined, low-risk" and it is — for the
Kotlin/config-plumbing side. `CFG.layout` is (and was already, pre-Phase-7)
a plain string pref with no enum anywhere to extend: `SettingsActivity`'s
`carSelect("Keyboard Layout", "layout", …)` just needed two more `Opt`
entries, and `HorizKeebService.buildConfigJson()`/`KbConfig.kt` already pass
whatever string is stored straight through to `activeLayout()` in
`keyboard.html`. Zero Kotlin logic changes.

The actual work was in the LETTER DATA itself. `LAYOUTS` is a fixed
10/9/7-letter-count grid (`r1`/`r2`/`r3`), because that's exactly how many
of the 26 physical alpha-key slots a real QWERTY/QWERTZ/AZERTY keyboard
puts on each row too (row2's semicolon and row3's comma/period/slash are
punctuation keys, never letters, so they were never part of this grid to
begin with) — which is exactly why QWERTZ and AZERTY dropped in with only
minor, signature swaps.

Dvorak and Colemak do **not** split 10/9/7 on a real desktop keyboard, so
both needed a deliberate compaction to fit this fixed grid:

- **Colemak** — true layout is row1 9 letters + 1 punctuation slot (the
  semicolon moves to where QWERTY's `P` is), row2 10 letters (Colemak fills
  the home row's old semicolon slot with `O`), row3 unchanged from QWERTY's
  shape (7 letters). Row2's one-letter overflow (`O`) moves to fill row1's
  one-letter gap — mechanically the same "an overflow letter from a full
  row plugs a punctuation-shaped gap elsewhere" move AZERTY's row3 already
  used pre-Phase-7 (see the `LAYOUTS` comment in `keyboard.html`), just
  applied row2→row1 instead of row2→row3. Row3 needs no adjustment.
- **Dvorak** — true layout is row1 7 letters + 3 punctuation slots, row2 10
  letters (fills the semicolon slot with `S`), and row3 6 letters +
  semicolon within the first 7 QWERTY-row3-shaped slots — with three MORE
  real Dvorak letters (`W`, `V`, `Z`) living further right on the same
  physical bottom row, on the comma/period/slash keys, i.e. genuinely
  outside this grid's 7-slot row3 on a real keyboard. Compaction: row2's
  one-letter overflow (`S`) plus those three "keys that don't exist in this
  grid" letters (`W`/`V`/`Z`) — four homeless letters total — exactly fill
  row1's 3-letter gap and row3's 1-letter gap.

Both were verified programmatically (not just by eye) to be genuine
26-letter partitions — every letter used exactly once, none dropped or
duplicated — see the full reasoning and the exact resulting strings in
`keyboard.html`'s `LAYOUTS` comment. **Honest limitation, stated in both the
code comment and the new Settings hint text**: this compaction means
neither Dvorak nor Colemak on this keyboard is a 100% physically-faithful
reproduction of the real desktop layout — muscle memory transfers closely
but not perfectly. Reshaping the physical key grid itself to fit either
layout's true row lengths was explicitly out of scope (the plan's own
framing: "don't touch the physical key layout/shape, only which character
each position produces").

The much bigger, open-ended "fully user-programmable custom-remap editor"
the plan also gestures at was evaluated and NOT built — see §11.6/
`docs/REMAINING.md`.

### 11.2 P7.2 — recently-used emoji tray

Added as a live pseudo-category prepended to `EMOJI_CATS` at index 0 (icon
🕐), whose `list` field IS the `RECENT_EMOJI` array itself (not a copy) —
`recordRecentEmoji()`'s in-place `unshift`/`splice` is therefore reflected
immediately everywhere `EMOJI_CATS[0]` is read, with no separate sync step.
This has one clean, un-asked-for side effect worth recording: row1 (10
physical top-row slots) previously only had 9 real categories, so its 10th
key fell through `paintEmojiMode`'s category-tab condition
(`reg.col<cats.length`) into the "else" branch and rendered as a plain
tappable emoji cell instead of a tab. With 10 categories now, row1 becomes
ALL category tabs — a more consistent shape for a category-tab row, and not
a regression (that 10th cell's emoji is still reachable, just one tap-a-
category away instead of directly on row1).

**Storage**: `localStorage` (key `clackpad_recent_emoji_v1`), capped at 30
entries, most-recent-first, de-duplicated on re-use — same mechanism and
same reasoning as P6.4's `TCAL_KEY` touch-calibration store (§10.4): this is
a per-install/device "what have I actually tapped recently" convenience,
not vocabulary that should silently reappear after a Settings backup/
restore lands on a different device. Recording is gated on `!PRIVATE_MODE`,
matching every other "recorded from what the user actually committed" store
in this file (P6.1 `learnWord`, P6.4 touch calibration) — an emoji tap is a
real committed keystroke like any other, even though on its own an emoji
choice reveals far less than committed text. Reading the list back to paint
the tray is NOT gated, for the same reason P6.1's `learnedWords()` isn't:
it's already-committed, already-vetted-non-private past data being
displayed, not a live read of the currently-focused field.

**Deliberately not built this pass, see `docs/REMAINING.md`**: skin-tone
variants and in-panel emoji search. Both are real, larger features (a
variant picker needs its own UI affordance per-emoji; search needs either a
real text input wired into this panel or a lot more curated keyword
metadata than `EMOJI_CATS` currently carries) that the recon flagged as
"use your judgment" rather than in-scope, and the recent-emoji tray was
judged the clearly higher-value, lower-risk item to spend this pass's
budget on.

### 11.3 P7.3 — floating/resizable mode: BUILT IN P8, by a different mechanism than this note recommended

**Status: SUPERSEDED.** This section originally recorded P7.3 as deferred and
sketched a route to building it later. The feature shipped in **P8** — see
§12 below for the design that was actually built. Everything in the
"recon correction" part of this note is still accurate and still load-bearing;
what changed is the recommended *route*, both steps of which were considered
again in P8 and **explicitly rejected**. Both records are kept here on purpose:
the recon correction is why the overlay path looked risky, and the rejection is
why it was not taken even so.

#### What was, and remains, true (the recon correction)

The Phase 7 task brief for this item asserted: *"read how the existing overlay
mechanism keeps InputConnection routing correct today (it must, since the
landscape overlay already works)."*

**That's not true.** `HorizKeebService.showOverlay()` — the function that
actually calls `windowManager.addView(kbView, landParams())` to put a real
`TYPE_APPLICATION_OVERLAY` window on screen — has **zero call sites** anywhere
in this codebase, verified by a full-file grep of `HorizKeebService.kt` (its
only other appearance is inside its own neighbor's doc comment, which itself
describes an aspirational design that the actual `populateInputView()` code
doesn't implement). `hideOverlay()` IS called, in several cleanup paths
(`onFinishInput`, `onDestroy`, etc.), but as a defensive no-op — `overlayShown`
is always `false` because nothing ever sets it true via a real `showOverlay()`
invocation. The actual, shipping landscape keyboard is fully **docked**:
`populateInputView()` always builds `mainView` via
`obtainKeyboardWebView("landport", …)` and `c.addView(mainView, …)` into the
ordinary `TYPE_INPUT_METHOD` input-view window — the exact same mechanism
portrait uses, just a different HTML `mode=` query param.
`onCreateInputView()`'s own doc comment ("the visible keyboard is drawn in two
full-height overlay windows... the IME's own input view is just a 1px
placeholder") describes a mode this app does not currently run in.

In other words: `TYPE_APPLICATION_OVERLAY` + `windowManager.addView` is real,
compiles, and has a working permission-grant path already wired to a user
affordance — but it has **never actually run in production in this app**. As of
P8 that is still exactly as true as it was: P8 did not touch `showOverlay()`,
`hideOverlay()`, `landParams()`, `canOverlay()`, `leftStrip`, `rightStrip`,
`overlayShown`, or the `SYSTEM_ALERT_WINDOW` declaration in
`AndroidManifest.xml`. **P8 left the dead overlay path exactly as dead as it
found it** — see `docs/REMAINING.md` for the tracked follow-up to delete it in
a separate, reviewable commit.

#### What this note recommended, and why P8 rejected both steps

This note previously prescribed: *"(1) first spend a pass actually turning on
`showOverlay()`/`hideOverlay()` for the EXISTING landscape case (replacing the
current docked landport build) as a standalone, device-verified change… (2)
only then extend it to a draggable/resizable floating mode — likely… add a
SEPARATE `FLAG_NOT_FOCUSABLE` `TYPE_APPLICATION_OVERLAY` window carrying the
actual visible/draggable keyboard UI."*

**Step (1) was rejected.** It converts a *working, shipping, docked* landscape
mode into an untested overlay that no user asked for, purely to buy the overlay
mechanism a track record. That doubles the untested surface (docked landscape
regressions PLUS a first-ever production overlay) and puts the regression risk
on a mode people already rely on, to de-risk a feature that turned out not to
need the overlay at all.

**Step (2) was rejected**, on four grounds, none of which is fixable from a
third-party IME:

- **`filterTouchesWhenObscured` (decisive).** Any host-app view with that flag
  set drops **every** touch while a non-trusted overlay window overlaps its
  window — the standard hardening in banking, payment, MDM and password-manager
  apps. `setTrustedOverlay()` requires `INTERNAL_SYSTEM_WINDOW`, which we can
  never hold. The presentation is maximally confusing: typing works, and the
  app's "Confirm transfer" button silently does nothing. A docked
  `TYPE_INPUT_METHOD` window never triggers this, because the input dispatcher
  already trusts it.
- **`Window.setHideOverlayWindows(true)` / `HIDE_OVERLAY_WINDOWS`** lets any
  foreground app make the keyboard invisible while the IME still believes it is
  shown.
- **The permission.** `SYSTEM_ALERT_WINDOW` is a grant the user can simply
  decline, and on several OEM ROMs `Settings.canDrawOverlays()` can report
  *granted* while the vendor still blocks the window — `addView` succeeds and
  shows nothing, undetectably.
- **A new leak class.** A second window needs a teardown matrix in which any
  single miss strands a keyboard over other apps with no dismissal short of
  force-stopping the IME, and nothing structural enforces the invariant against
  future edits.

A hybrid ("tall IME window normally, overlay when that fails") was also
considered and rejected: there is **no runtime signal** for "this ROM ignored
our `contentTopInsets`", so there is no condition on which to switch, and the
hybrid would need the permission anyway — reintroducing all of the above for
exactly the users the fallback was meant to help. The single fallback is the
ordinary docked keyboard.

#### What survived from this note

Its core technical insight was correct and is preserved *verbatim* in the
shipped design: *"bridge calls already route through `currentInputConnection`
regardless of which WebView/window initiated them."* P8 leans on it from the
other direction — by keeping the floating WebView **as** `mainView`, every
`@JavascriptInterface` method AND every Kotlin→JS push (`jsCall`,
`pushConfig`, `pushFieldAction`, `onUpdateSelection`) keeps working with zero
changes. Its instinct that the docked IME window's focus/lifecycle "must never
regress" is also exactly what the shipped design protects, by never adding a
window at all.

The one thing this note asked for that P8 could **not** deliver is *"a mandatory
device pass confirming typing reliability is unaffected BEFORE shipping"* —
there is still no device or emulator in this build environment. See §12's
"Unverified" subsection and `docs/MANUAL_TEST_CHECKLIST.md` §19.

### 11.4 P7.4 — automatic reduced motion in Battery Saver

Deliberately reuses P4.2's existing mechanism end to end rather than adding
a parallel signal: `HorizKeebService.computeReducedMotionActive()` now ALSO
returns true while `PowerManager.isPowerSaveMode()` is true, unless the new
`auto_battery_reduced_motion` Settings pref (default `true`) has been
turned off. Same push (`setReducedMotion`), same JS-side flag
(`OS_REDUCED_MOTION`), same `motionReduced()` consumer — see §6.6 and
`docs/BRIDGE.md`'s updated `setReducedMotion` row. A `BroadcastReceiver` on
`PowerManager.ACTION_POWER_SAVE_MODE_CHANGED`, registered in `onCreate`/
unregistered in `onDestroy`, mirrors the existing `ContentObserver` pattern
exactly so toggling Battery Saver mid-session (no field refocus needed)
reaches JS live, same as toggling the OS "Remove animations" setting
already does.

`ACTION_POWER_SAVE_MODE_CHANGED` is a protected system broadcast, so no
`RECEIVER_EXPORTED`/`RECEIVER_NOT_EXPORTED` flag is required on this app's
API 33+ targeting even though `registerReceiver` is called with a real
listener instance (that flag requirement applies to unprotected/custom
broadcasts, not system ones) — confirmed against current Android
documentation, not assumed.

The opt-out toggle is intentionally **native-only** — it gates what
`computeReducedMotionActive()` computes on the Kotlin side and is never
sent to JS as its own `[CFG]` key; JS only ever sees the single already-
existing combined `on` boolean via `setReducedMotion`, unchanged in shape.
This keeps the change minimal: no new JS-side concept, no new `CFG` key to
keep in sync between `HorizKeebService.buildConfigJson()` and
`KbConfig.kt` (see §7.1's two-builder-drift caveat) — a real reason to
prefer a native-only gate here over threading a new flag through the
existing JSON blob for a decision JS never needs to know the REASON for
(only the final on/off).

### 11.5 P7.5 — backup verification, and the undo-history deferral (REVERSED — built as P8.1, see §11.7)

**Backup half — verified, not changed.** `SettingsActivity.configJson()`
dumps `prefs.all` from the single `"clackpad_prefs"` SharedPreferences file
unscoped and type-tagged; `importConfigFrom()` restores it the same way.
Confirmed by reading `PersonalDict.kt` directly: it stores its learned-word
JSON under a key in that exact same SharedPreferences file, so it rides
along in the dump automatically, exactly as claimed in `docs/BRIDGE.md`'s
P6.1 changelog entry. Confirmed the opposite for the two things that
should NOT travel: P6.4's touch-calibration data and P7.2's new
recent-emoji list are both `localStorage`, which `configJson()` never
touches (it only ever reads the Kotlin-side SharedPreferences instance) —
by construction, not by any check that could have been forgotten. Nothing
needed fixing; this is recorded here because the brief specifically asked
for confirmation, not because a bug was found.

**Undo/content-recovery half — deferred here, then BUILT in P8.1.** This
subsection originally recorded the feature as deliberately not built, with
three objections and a six-item re-entry checklist. It was revisited and
built; the objections were not waived, they were designed against. The
mechanism lives in §11.7 — what follows is the record of the reversal and a
direct answer to each objection **as it was written**, because the objections
were correct for the design they were evaluating and a later reader deserves
to see both halves.

**What changed between the two passes.** Nothing about the privacy posture,
and nothing about the objections' validity. What changed is the *data flow*.
Every design considered in the first pass captured **the text that was
disappearing from the field**, then filtered it for provenance. That ordering
is what generated objection 3, and it cannot be repaired — a filter you APPLY
is a filter someone can forget to apply. P8.1 inverts it: a Kotlin-side
authorship **ledger** records what this keyboard commits, and that ledger is
the *sole* data source for every capture. Destructive operations donate no
text; they report only *how many characters of the ledger just died*.

> **The recovery buffer cannot contain text the keyboard did not author,
> because it has no code path that reads the field.** Not one capture site
> calls `getExtractedText`, `getTextBeforeCursor`, or `getTextAfterCursor`.
> (Guarded by `tests/recovery-source.test.js`, not just by review.)

That is the same species of guarantee this section already praises above for
P6.4/P7.2's `localStorage` choice — *by construction, not by any check that
could have been forgotten*.

**A correction to this section's own framing, found on re-reading the
source.** The original text called an undo buffer *"the first store of its
kind in this app, a full step up in sensitivity from every existing
precedent."* That measured the feature against the wrong baseline.
`keyboard.html`'s `typedBuffer` was *already* an unbounded, verbatim,
never-length-capped in-memory record of everything typed — and it is not
gated on `PRIVATE_MODE` at all (`typeChar` appends unconditionally). It is
still there; P8.1 does not touch it. So "verbatim typed text existing in this
process's memory" was not new. The genuine delta was narrower, and is exactly
what P8.1 had to justify: **(a)** text *surviving past* the destructive op
(`typedBuffer` decrements in lockstep with deletion), and **(b)** a
user-visible surface that renders it back. Both are real. Both are what the
gating below is for.

**Objection 1 — "categorically novel; a full step up in sensitivity."**
*Partly conceded* (see the correction above), and the conceded part is what
the rest of the design pays for. The comparison to P6.1 (frequency counts),
P6.4 (geometric offsets) and P2.2 (deliberately-copied text) was accurate.
The answer is that P8.1 is stricter than every one of those precedents on
every axis simultaneously:

| Axis | `clip_history` (P2.2/P2.3) | P8.1 recovery buffer |
|---|---|---|
| Entries | 20 | **5** |
| Retention | 1h/24h/7d/off, default **24h** | 60s or 5min, default **OFF** |
| Persisted | SharedPreferences (survives reboot) | **never written to disk** |
| In the `configJson()` backup dump | **yes** (pre-existing, unflagged) | **structurally impossible** |
| Masking | only heuristic-`sensitive` items | **every entry, unconditionally** |
| Pinning (an escape from expiry) | supported | **refused by construction** |
| Visible in a private field | yes | **no — tab dropped AND bridge returns `[]`** |
| Capture gate | `pushClip`'s `currentPrivateMode` | same gate, **plus** the ledger cannot fill at all |

**Objection 2 — "the feature is in tension with itself: a deliberate delete
is a real reason text disappears."** *Not dissolved — it is real* — but
bounded to a short, disclosed, opt-in window by four independent mechanisms:
**default OFF** (a user who never opts in has no retention at all, so the
tension only exists for someone who read the tradeoff and accepted it); a
**60s/5min TTL** versus clip history's 24h; **memory-only**, so process death
is a second free expiry and there is deliberately **no pin** (`clipPin`'s own
kdoc reasons that pinning lets *"a secret quietly outlive its expiry
window"* — here that would apply to every entry, so the escape hatch is
simply not built); and **`MIN_DELETE = 12`**, which keeps the single most
common deliberate delete — backspacing a word or two you reconsidered — out
of the buffer entirely.

*Honestly unmitigated:* a user who opts in, types 200 characters they regret,
deletes them, and is shoulder-surfed within 60 seconds. That is the residual
cost of the feature existing. It is disclosed verbatim in the Settings hint,
not buried.

**Objection 3 — "no honest trigger design; a blur snapshot captures the full
field."** *Fully answered for the deletion triggers; explicitly bounded for
the blur trigger.* The blur snapshot **is** built — but it snapshots
`authoredTail`, never the field. Pasted, autofilled and pre-existing text are
not "filtered out"; they are unreachable. The objection's specific failure
mode is structurally absent, not defended against.

The objection's second half — that a `typedBuffer` heuristic *"needs real
device feel-testing to tune the threshold"* — is answered by moving the
tuning risk somewhere it cannot hurt. The thresholds are conservative
constants, not tuned heuristics, and every one errs toward capturing *less*;
getting them wrong is **not a privacy bug** (too low = a few extra short
entries in a 5-entry, 60-second, masked, memory-only, default-off buffer; too
high = the feature is merely less useful). Neither is the class of failure
this section was protecting against.

*One residual over-capture, named rather than hand-waved:* the blur snapshot
can retain a draft that **was not actually lost** — the user switches fields
within an app and the first field still holds the text. The ledger prevents
capturing text the keyboard didn't type; it cannot tell whether the host app
discarded the draft. Mitigations: `MIN_LEAVE = 40` (over 3× `MIN_DELETE`),
the same TTL, and one sentence in the Settings hint stating it plainly. This
is the honest cost of serving the "I navigated away and lost my draft" case
at all.

**The six-item re-entry checklist, item by item.**

| # | Requirement | Status |
|---|---|---|
| 1 | Match/exceed `ClipSensitivity`'s masking + reveal-tap | **Exceeded.** Every entry masked unconditionally; same two-tap reveal-then-insert; same swipe-up-inserts-while-masked; pinning refused entirely. `ClipSensitivity` is deliberately **not** run — it would be a *downgrade*, implying unmatched entries are safe to show. |
| 2 | Bounded — a handful, not a log | **5 entries**, 2000 chars each, coalesced so a 3-second backspace hold yields **one** entry, not ~110. |
| 3 | `!currentPrivateMode` + P2.4, gated **in Kotlin** at capture | **Met twice over.** `recoveryArmed()` gates every entry point and `pushRecoveryLocked()` re-checks at the single funnel. `computePrivateMode` already folds in `isForceIncognitoApp`, so P2.4 comes free. There is **no JS-side capture path at all** to be a weak link — none exists to write. |
| 4 | Excluded from `configJson()`'s dump | **Met in the strongest available form.** Not SharedPreferences, not a second prefs file, not `localStorage`, not a `StringSet`. Process memory. `configJson()` iterates `prefs.all`; there is no key. |
| 5 | Real device verification before shipping | **NOT met, and cannot be here** — no device or emulator in this environment. `docs/MANUAL_TEST_CHECKLIST.md` §10 carries the full gating/masking matrix as explicitly **unverified**, and default-OFF is what makes shipping an unverified privacy feature defensible: it is inert until a human deliberately enables it, presumably on a device where they can watch it behave. |
| 6 | Tracked entry in `docs/REMAINING.md` | Flipped from deferred to built, pointing here and at §11.7. |

### 11.6 Also evaluated and out of scope: full custom-remap editor (P7.1)

A fully user-programmable "assign any character to any key" remap editor
(as opposed to P7.1's fixed Dvorak/Colemak/QWERTZ/AZERTY presets) was
named in the plan's P7.1 text as a possible extension. Evaluated and judged
out of scope for this pass: it's a materially larger, open-ended UI/UX
surface (a full remap-editing screen, validation that every physical slot
still maps to something, import/export of a user's custom map, probably
its own new `[CFG]` key holding a full custom layout rather than a
5-value enum) that doesn't share P7.1's "well-defined, low-risk" shape the
five fixed presets do. See `docs/REMAINING.md`.

### 11.7 P8.1 — typed-content recovery buffer (the design that closed §11.5)

*Numbered under §11 rather than §13 because it closes §11.5's deferral and a
reader arriving at that objection list needs the answer adjacent to it. It is
chronologically Phase 8 work, built after §12's floating mode.*

#### 11.7.1 The one idea

An authorship **ledger**, not a content snapshot. `authoredTail` is a Kotlin
`StringBuilder` holding the trailing run of characters *this keyboard
committed* immediately before the caret — bounded at 2000 chars and
privacy-gated at every append. It is the **sole** data source for every
capture. A destructive operation never donates text; it reports a *count*, and
`noteBackwardLoss(n)` takes those characters off the ledger's tail.

Concretely, the whole capture surface is four methods and none of them has an
`InputConnection` in scope:

| Method | What it is told | Where the characters come from |
|---|---|---|
| `noteAuthored(text)` | the text we just **authored** | — (this is the append) |
| `noteRestored(text)` | a swipe-delete put-back (see 11.7.5) | — (append, plus an un-record) |
| `noteBackwardLoss(n)` | a **count** | ledger tail |
| `noteSelectionLoss(sel)` | the selection, already in `deleteBack`'s hand | ledger tail, **and only if `authoredTail.endsWith(sel)`** |
| `captureFieldLeave()` | nothing | whole ledger |

"Authored" is the load-bearing word, and it is decided by the **call site**, not
inferred here — see 11.7.10, which is where the review found the original build
getting this wrong.

`noteSelectionLoss` is the one place a caller passes text in, and it is not
trusted as content: the `endsWith` test is a *provenance proof*. A selection
that is not a suffix of what we authored contains text we did not type — so it
captures nothing and drops the ledger.

#### 11.7.2 Why Kotlin memory, and the argument against it

**The case against, taken seriously:** persistence would survive an Android
low-memory kill of the IME process, which is *not* rare — IMEs are restarted
routinely. A user who loses text, switches apps to check something, and comes
back to a restarted IME finds an empty buffer. That is a genuine real-world
failure of the feature's stated purpose.

**Why it loses anyway:**

1. **It collapses re-entry items 3 and 4 from opposed into identical.**
   Kotlin-side capture (item 3) implies `clackpad_prefs`, and
   `configJson()`'s unscoped `prefs.all` loop exports it (item 4 violated —
   exactly what already silently happens to `clip_history`). Of the three
   escapes available, a separate prefs file still needs someone to *remember*
   not to point `SettingsActivity.prefs` at it, and the `StringSet` trick
   relies on an incidental type-switch behaviour. Memory-only makes the two
   requirements the same requirement, with nothing left to remember.
2. **The use case is seconds-to-minutes.** With a 60s default a persisted
   store would spend approximately all its life holding expired entries
   awaiting a sweep. Reboot survival is retention the feature does not use.
3. **Persistence converts objection 2 from bounded to unbounded.** A
   deliberately-deleted secret written to disk outlives the process, the
   reboot, and — absent perfect sweep discipline — the TTL.
4. **`clip_history` is the in-repo cautionary precedent:** plaintext on disk
   *and* silently exported by `exportConfig()` to any user-chosen file.
5. **The failure mode is benign and legible.** "The keyboard restarted, so the
   buffer is empty" reads as a privacy feature, because it is one.

**Kotlin rather than JS** because the ledger must outlive a WebView page
reload — `populateInputView()` builds a fresh WebView on first show and every
rotation, and renderer-crash recovery reloads the page; all three zero JS
state. Kotlin is also where `currentPrivateMode` is authoritative, which item 3
requires regardless.

#### 11.7.3 Why not `typedBuffer`

`keyboard.html`'s `typedBuffer` is the right *idea* — its exclusion of pastes,
clip-panel inserts, `commitContent` and `commitVoiceText` is exactly the
asymmetry an honest feature wants. (The ledger keeps `commitVoiceText`
deliberately — dictation *through this keyboard* is authored by it — and, as of
11.7.10, matches `typedBuffer` on clip-panel inserts too, which the first build
silently regressed on.) It is unusable as the *mechanism*: it is
truncated to 80 chars by `onCursorContext` on any caret move, wrong after
typing-over-selection (it grows while the field shrinks), zeroed by every page
reload, absent entirely on the fallback keyboard, and — decisively — on the
wrong side of the boundary item 3 requires. `authoredTail` is `typedBuffer`'s
intent relocated to Kotlin and made honest: privacy-gated, length-capped, and
**cleared rather than truncated** when provenance is lost.

**`typedBuffer` itself is not modified.** No JS typing path changes at all.
That is the strongest available guarantee against regressing typing latency or
reliability.

#### 11.7.4 Capture and clear matrix

Ledger maintenance (every site; "clear" = seal any pending loss, then drop the
ledger):

| Site | Action | Why |
|---|---|---|
| `commitText`, `typeKey` | `noteAuthored` | the append |
| `commitPastedText` | **clear, no capture** | foreign text: clip-panel/clip-strip paste, Recovery restore, scrub-clear Undo (11.7.10) |
| `restoreChar` | `noteRestored` | swipe-delete put-back: un-record, don't seal (11.7.5) |
| `commitVoiceText` | `noteAuthored(prefix+text)` | dictated *through this keyboard* is authored by it |
| `performEnter` newline branches | `noteAuthored("\n")` | an ordinary character |
| `performEnter` action / raw-key branches | **clear, no capture** | a sent message was delivered, not lost |
| `keyCombo(any)` | clear | cut/paste/undo are opaque; we cannot even confirm the host honoured Ctrl |
| `insertGif` / `insertSignature` | clear | `commitContent`'s span length is unknown to us |
| `onUpdateSelection` (not our own edit) | clear | caret moved; we no longer know what precedes it |
| `onStartInputView` | clear | new/restarted field |
| `onFinishInput` / `onFinishInputView(true)` | **capture**, then clear | the leave snapshot |
| fallback keyboard `onChar`/`onBackspace`/`onEnter` | clear | see 11.7.7 |
| `onDestroy` | wipe everything | |

Captures:

| Destructive op | Captured | Extra IPC |
|---|---|---|
| `deleteBack`, no selection | last **1** char of the ledger | **0** |
| `deleteBack`, selection | `sel` **iff** it is a ledger suffix | **0** |
| `deleteWord(dir<0)` | `min(delLen, ledgerLen)` from the tail | **0** |
| `deleteWord(dir>=0)` | **nothing** — forward text is never ledger-backed | 0 |
| `deleteLine` | `min(b.toStart, ledgerLen)`; `b.toEnd` ignored | **0** |
| `clearField` | the whole ledger (**never `old`**) | **0** |
| Field leave | the whole ledger, if `>= MIN_LEAVE` | **0** |
| `keyCombo('x'/'v')`, `pressEnter` send | **nothing** | 0 |

Three things this settles that earlier sketches got wrong:

- **`BoundScan` needs no widening.** An earlier design proposed carrying
  `before`/`after` strings through it so `deleteLine` could compute the doomed
  text. Unnecessary: `b.toStart` is a length and the ledger has the characters.
- **`deleteBack`'s single-char path adds nothing.** At the 26 ms auto-repeat
  floor a `getTextBeforeCursor(1,0)` would be ~38 extra synchronous binder
  round trips per second on the hottest path in the app.
- **`clearField` keeps `old` away from the buffer.** `old` is the whole field
  — pasted and pre-existing text included — and it is right there in a local.
  It stays a JS closure variable driving the existing 4-second Undo flash with
  zero retention. That flash is unchanged and remains always-on even with
  recovery OFF, covering the single worst loss (scrub-clear) for free.

  **CORRECTION (review follow-up).** As originally built this was *false*, and
  it is worth recording exactly how, because the error is instructive: the read
  side was clean, but the Undo tap handed `old` straight back through
  `bridge.commitText(old)`, and `commitText` called `noteAuthored()` for every
  caller — so the whole previous field entered the ledger by the front door.
  The claim is true again only because the Undo now goes through
  `commitPastedText` (11.7.10). Nothing about the *read* had to change; the
  defect was entirely on the re-entry side, which is why every assertion scoped
  to the P8.1 block missed it.

#### 11.7.5 Coalescing — why a held backspace is one entry, not 110

A held backspace fires ~38 `deleteBack()` calls per second (`delTick`'s 26 ms
floor). One entry per call would be a log of single characters. So deletions
accumulate into an **open** `pendingLoss` — each new loss **prepended**,
because deletions travel right-to-left and the buffer must read in original
text order — and only *sealed* losses become entries. The window seals when
`now - pendingLossAt > 1200 ms`, or on any non-deletion ledger event, or on a
`recoveryHistory()` read. On seal it promotes **iff** `length >= 12`.

Net: a 3-second hold that destroyed ~110 characters produces exactly **one**
entry; a 4-character correction produces **none**.

**Swipe-delete restore leaves no trace.** `keyboard.html`'s swipe paths call
`bridge.deleteBack()` travelling left and `bridge.restoreChar(ch)` travelling
right, and `noteRestored` consumes the matching head of the still-open loss
instead of sealing it. Swipe-delete-then-swipe-back therefore ends with an
empty `pendingLoss` and no entry at all.

**Why that is an explicit signal and not a heuristic.** The first build put the
check inside `noteAuthored` — "if the committed text is a prefix of the open
loss, un-record it". The review's counter-example is the ordinary one: *delete a
run, then retype it.* Type "Meeting at 3pm tomorrow", hold backspace to clear
it, start retyping "Meeting moved to 4" — the first eight characters each match
the head of `pendingLoss` and are eaten one by one, so the stored entry becomes
"at 3pm tomorrow". Delete 14 characters and retype 3 and the survivor is 11,
below `RECOVERY_MIN_DELETE`, so it is discarded outright and the safety net is
silently gone. The un-record was also time-unbounded: `RECOVERY_COALESCE_MS` is
consulted in `recordLossLocked`, never in `noteAuthored`, so an open loss stayed
prefix-edible indefinitely. Narrowing by timestamp and length shrinks the window
but cannot close it — from Kotlin the swipe restore and the retype are the same
sequence of one-character commits. `keyboard.html` knows which one it is doing,
so it now says so, and the heuristic is gone rather than tuned. Cost: one bridge
method (`restoreChar`, see `docs/BRIDGE.md`). See 11.7.10.

**Delete-then-retype, in the matrix's terms:** the retyped characters are
`noteAuthored`, which *seals* the pending loss. The deletion therefore keeps its
own entry (intact, at full length) and the retyped text starts a fresh ledger —
which is exactly what the user wants from a safety net that has just watched
them destroy a sentence.

#### 11.7.6 Threading, and one deliberate improvement on the precedent

Bridge methods run on the WebView's JS binder thread; all ledger mutation runs
on the main thread inside existing `handler.post` blocks. The two genuinely
race. `clipHistory`'s `ArrayDeque` is read cross-thread with **no**
synchronization at all; rather than replicate that, all recovery state is
guarded by a single uncontended `synchronized(recoveryLock)`. A few nanoseconds
on an uncontended monitor is nowhere near the typing budget, and it is strictly
better than the precedent it sits beside — recorded here as an intentional
divergence, not an inconsistency.

**A separate clock.** `deleteWord`, `deleteLine`, `clearField` and `keyCombo`
never stamp `lastSelfEditMs` (see 11.7.8), so `onUpdateSelection`'s 250 ms
guard does not fire after them and would wipe the ledger microseconds after
each. The recovery block therefore keeps its own `lastLedgerEditMs`, stamped by
its own mutators. This couples to nothing and changes no existing behaviour —
which is precisely why it was preferred over "just stamp `lastSelfEditMs` too".

#### 11.7.7 Deliberate gaps (documented, not silently omitted)

- **Fallback keyboard** (`FallbackKeyboardView`) does **not** feed the buffer.
  It is the lifeboat for a broken WebView; adding a content store to the
  emergency path is the wrong risk trade, and the viewing UI lives in the very
  WebView that is by definition unavailable. Its three handlers *do* call
  `clearAuthored()` — the opposite of wiring it up: without that the ledger
  would go stale (still describing a caret that fallback typing has moved) and
  a later delete back in the WebView could name the wrong characters.
- **Typing over a selection.** `commitText` does not read the selection (that
  would cost an IPC on the hottest path), so after an overtype the ledger's
  tail can name characters the field no longer holds. They are still characters
  *this keyboard typed*, so the structural guarantee is intact; only the "was
  it lost just now" precision degrades. Bounded by the 2000-char cap and the
  TTL. **Known limitation, accepted deliberately.**
- **Forward deletions** capture nothing. **Losses > 2000 chars** keep only the
  most recent 2000.

#### 11.7.8 Observed and NOT fixed

`deleteWord` / `deleteLine` / `clearField` / `keyCombo` / `commitVoiceText` do
not set `lastSelfEditMs`, so `onUpdateSelection` proceeds after each and
`onCursorContext` clobbers `typedBuffer` with post-operation field content
(≤80 chars). This is a **pre-existing coherence bug** affecting autocap and
suggestions, not introduced here. It was deliberately *not* bundled into P8.1:
stamping `lastSelfEditMs` in those methods would suppress `onCursorContext`
after them and thereby change existing typing-intelligence behaviour — exactly
the kind of change the "never regress typing reliability" rule exists to stop
being made as a side effect of an unrelated feature. P8.1 is immune to it via
its own clock (11.7.6). Filed in `docs/REMAINING.md`.

#### 11.7.9 Testing posture

Re-entry item 5 (real-device verification) **cannot be met in this
environment**. What exists instead:

- `tests/recovery-ui.test.js` — the masking rule, payload sanitization and the
  on/off decision, extracted DOM-free by `scripts/extract_logic.mjs`. The
  load-bearing assertion is that a masked card leaks no fragment of its text
  into **either** its body **or** its `aria-label`.
- `tests/recovery-source.test.js` — a source-level invariant guard, because the
  central claim ("no code path reads the field") is a property of the whole
  capture path rather than of any function's return value, and is falsified the
  moment someone adds a `getTextBeforeCursor` during an unrelated refactor. It
  also pins the bounds, both privacy gates, the fail-to-OFF default in *every*
  read site, the absence of persistence, the absence of pinning, and that the
  instrumentation's *timestamp reads* — not merely its emits — are behind
  `BuildConfig.CLACKPAD_DEBUG_METRICS`. These were mutation-tested: each
  assertion was confirmed to fail when its invariant is broken.
- There is **no Kotlin test source set** in this project and adding JUnit +
  Robolectric to unit-test an `InputMethodService` would be two new gradle
  dependencies for one feature. The source guard is the strongest check
  available without them.
- `docs/MANUAL_TEST_CHECKLIST.md` §10 carries the device matrix, marked
  **unverified**.

**What this posture missed, and the structural lesson.** Every source assertion
above was scoped to `recoveryBlock()` — the region between the P8.1 header
comment and `jsonStringArray`. The buffer's headline guarantee was nonetheless
violated by code entirely *outside* that region (`clearField` read the field,
`commitText` re-admitted the result), so the scan proved a property of a text
range rather than of the system. `tests/recovery-source.test.js` now also
enumerates **every `noteAuthored()` call site in the whole file** by enclosing
function, pins `noteRestored`'s single call site, and scans `keyboard.html` for
foreign text being handed to `bridge.commitText`. The general form of the
lesson: *a provenance boundary must be pinned at every call site, not inside the
neighbourhood that documents it.*

#### 11.7.10 Adversarial-review follow-up (P8 + P8.1)

A three-lens review (typing reliability / privacy / correctness-integration) of
the P8 + P8.1 working tree produced six major-or-critical findings. All are
fixed; the two with design content are 11.7.5's `restoreChar` and this section.
`docs/BRIDGE.md`'s "P8/P8.1 adversarial-review follow-up" entry carries the
bridge-contract reasoning; recorded here are the parts that are *not* bridge
surface.

**1 — Provenance became part of the commit contract.** `commitText` fed the
ledger for every caller, including three that are not typing at all (scrub-clear
Undo, clipboard-panel/clip-strip paste, Recovery-tab restore). A single
`commitText` therefore promoted autofilled, host-app-pasted and pre-existing
text — and clips `ClipSensitivity` had masked as card numbers or OTPs, since a
swipe-up inserts *without* revealing — into the ledger, from where an ordinary
backspace run or a field-leave captured it. There are now three commit methods,
one per provenance, each with a fixed ledger effect. Two methods rather than a
boolean parameter: a flag reads as an option and can be defaulted wrong, whereas
a differently-named method forces "which of these three is this?" at every new
call site.

**2 — The buffer is scoped to the capturing app.** `RecoveryItem` gained a
`pkg`, stamped from the focused field's package at capture, and
`recoveryHistoryJson` serialises only entries matching the *currently* focused
package. Before this, a draft typed in a messaging app was revealable and
swipe-up-insertable from inside any other app; nothing disclosed that, and it
left a P2.4 force-incognito app protected from capture but not from having
another app's draft painted inside it. This is the same distinction §11.5
objection 1 rests on: the clipboard holds text the user *chose* to copy, these
entries are captured involuntarily, so the buffer takes the stricter rule rather
than the clipboard's. The package is a **filter, never a label** — displaying
"from Signal" on a card would leak the origin to a shoulder-surfer for no
benefit, since the only app that can see an entry is the one it came from — and
it is never persisted. Entries are filtered, not deleted; returning to the
originating app shows them again, subject to TTL.

**3 — The TTL is now swept on a timer, not only opportunistically.** The kdoc
claimed a three-point sweep (capture / read / field leave) but `captureFieldLeave`
only reached a purge when it actually *pushed*. With no further capture and no
panel read — type, delete, put the phone down — entries sat in the warm IME
process's heap indefinitely, hours past a one-minute expiry. Unreachable through
the bridge (every read purges first), but visible to a bugreport, an
ANR/tombstone dump, a debugger or swap, which undercuts the memory-only + TTL
argument that `docs/data-safety.md` rests on. Fixed three ways: the field-leave
sweep is now unconditional, `refreshRecoveryTtl` sweeps on its on-path (so
shortening 5m → 1min retires entries immediately), and `pushRecoveryLocked` arms
a single `handler.postDelayed` sweep for the oldest surviving entry's expiry.
The timer is the one that makes the claim true; the other two are cheap and keep
the buffer tidy without it. **Deliberately unlike `purgeExpiredClips`**, which
stays timer-free: the clipboard is persisted anyway, so lazy sweeping there
changes only *when a file is rewritten*, whereas here the TTL **is** the safety
property. Costs nothing on the typing path — armed only when an entry is
actually created, never per keystroke, and each arming replaces the previous.

**4 — `onUpdateSelection`'s ledger guard is armed-gated.** `lastLedgerEditMs` is
only stamped *inside* the capture hooks, i.e. behind their own `recoveryArmed()`
gate, so with the feature off (the shipped default) it stayed 0 forever and the
250 ms staleness test was vacuously true — `clearAuthored()`'s synchronized block
ran on every `onUpdateSelection`, which the framework dispatches per keystroke,
ahead of the pre-existing `lastSelfEditMs` early return. Not a measurable
regression (an uncontended monitor and two branches on empty `StringBuilder`s,
tens of nanoseconds against a millisecond budget) but dead code in the shipped
configuration and not what `PERF_BUDGETS.md` described. The hook now shares the
capture hooks' `recoveryArmed()` gate. Safe because nothing can append while
disarmed and disarming wipes, so there is provably nothing to clear.

**5 — Float sizing: `?:` where every neighbour uses a zero-check.**
`floatSizePx()` read `rootContainer?.width ?: dm.widthPixels`. On the cold-start
path the container is non-null and has width **0** — this file documents that
itself in `deferFirstLayoutWidthFix`'s kdoc — so the elvis never fired, `maxW`
collapsed to 1, `FLOAT_MIN_W_DP` was clamped down to it, and the first floating
keyboard of the session was built one pixel wide with the WebView positioned
entirely outside its own frame. `onComputeInsets` would then publish a
1 × chrome-height touchable region: no usable keyboard at all for that frame.
Now `availableWidthPx()` — the existing helper the docked branch two lines away
already calls, and the same rule `applyFloatPosition()` and
`floatUsableHeightPx()` encode. `deferFloatWindowSettle()` additionally
**re-arms** (bounded by `FLOAT_SETTLE_TRIES`) instead of self-destructing when a
callback carries no usable height: `ViewRootImpl` dispatches `onGlobalLayout` on
a global-attribute recompute, not only after a real layout, so the first
callback can legitimately be useless — and it was the only corrector this path
had.

**6 — Config is pushed on every build, not left to `onPageFinished`.** A rebuild
does not imply a page load: P1.3's `obtainKeyboardWebView` can adopt a
**pre-warmed** WebView whose page already finished loading (`prewarmWebView`
`loadUrl`s immediately, and the float build's `("port", null, opaque = false)`
tuple matches the spare exactly). Its `onPageFinished` had already fired, with a
config built before `floatActive` was known — so the floating keyboard ran with
`CFG.floatMode === false`. That silently defeated `computeLayout`'s
`!CFG.floatMode` one-handed suppression, which §12 calls *mandatory, not a
nicety* (one-handed 4× at preset S gives ~19 dp keys), left `setOneHand` live
inside the small frame, and inverted the Float tab's toggle. The race ran the
other way after a renderer-crash recovery: a later *docked* build could adopt a
page whose `CFG.floatMode` was true. `populateInputView()` now ends with an
unconditional `pushConfig()`. Safe on a fresh page (`typeof
applyConfig==='function'&&` no-ops until load) and it removes the dependence on
an unsequenced page-load callback entirely, which is the actual defect —
`onPageFinished` rebuilds the JSON at fire time, so both orders converge.

**7 — `onComputeInsets`' degenerate branch says what it does.** The early return
left super's `TOUCHABLE_INSETS_VISIBLE` while `visibleTopInsets` had already been
set to the full window height; `WindowState.getTouchableRegion()` applies the
visible insets to the frame, so the resulting region is *empty* — the whole
window untouchable, the exact opposite of the comment's "the whole window stays
touchable". The block comment 20 lines above already said so, correctly, in its
"(2) and (3) are COUPLED" note; the file contradicted itself. The **behaviour**
is right and is kept: with no laid-out frame there is no keyboard to hit, so
passing touches through leaves the app usable and recoverable, whereas a
touchable full-screen transparent window would swallow every tap and let the
user neither type nor tap. It is now written explicitly
(`TOUCHABLE_INSETS_REGION` + empty region) rather than emerging from an
interaction between two settings, and the comment matches.

## 12. Phase 8 (P8) — floating keyboard mode

Supersedes §11.3, which recorded this feature as deferred and prescribed a
`TYPE_APPLICATION_OVERLAY` route. Read §11.3 first for *why that route was
rejected*; this section is *what was actually built*.

### 12.1 The invariant

> **The floating WebView *is* `mainView`, inside the IME's own window, at
> `?mode=port`, in both orientations.**

Everything else follows from that one decision, and all of it is load-bearing:

- **Zero Kotlin→JS push sites change.** `jsCall`, `pushConfig`,
  `pushFieldAction` and `onUpdateSelection`'s cursor-context push all target
  `mainView` and only `mainView` (recon landmine #4). Because the float WebView
  *is* `mainView`, none of them needed broadening.
- **`handleRendererGone`'s `wasMain` branch stays the live branch** (landmine
  #3: a WebView held in any *new* field would have fallen through to the `else`
  arm, which destroys the replacement and shows nothing).
- **No new HTML mode**, so `computeLayout` / `buildPortrait` / `scalePortrait` /
  `attachSwipeGesture` / `recordTapCalibration` are untouched, and the
  mode-regex fragility in `keyboard.html`'s mode-wiring IIFE
  (`/mode=land/` matching `mode=landport`) is never exercised. This is a direct
  dividend of the fixed product decision that floating always uses the vertical
  layout.
- The WebView tuple is **`("port", null, opaque = false)` — byte-identical to
  docked portrait** — so `obtainKeyboardWebView`'s warm-view reuse still works
  across a float↔dock toggle in portrait, and `warmWebViewOpaque`'s never-reset
  quirk (landmine #10) stays latent instead of being activated.
- **No new permission, and no new window.** `AndroidManifest.xml` is unchanged.

### 12.2 View tree

```
IME window  (TYPE_INPUT_METHOD, MATCH_PARENT × WRAP_CONTENT, bottom-anchored)  ← never touched
└── @android:id/inputArea → mInputFrame
    └── rootContainer : FrameLayout                     ← existing field
        │   height = WRAP_CONTENT             (docked — unchanged)
        │   height = settled window height    (floating)
        └── floatFrame : FrameLayout   LP(fw, fh, TOP|START) + leftMargin/topMargin
            ├── mainView : WebView        LP(MATCH_PARENT, fh − chromePx, TOP), topMargin = chromePx
            └── floatChrome : FloatChromeView  LP(MATCH_PARENT, chromePx, TOP)
```

**Hard rule: reposition by mutating `floatFrame.layoutParams.leftMargin/topMargin`
plus `requestLayout()` — never `setTranslationX/Y`.** `onComputeInsets` is
dispatched from `ViewRootImpl.performTraversals()` *after* layout, so a position
change that goes through `requestLayout()` is reflected in the same traversal. A
translation is not guaranteed to be, and the touchable region is what decides
whether keystrokes land at all.

**Why the window stays full height for the whole float session** rather than
being resized to hug the keyboard: a hugging window would force a
`WindowManagerService` relayout IPC *per drag frame*, plus an insets
recomputation and an app-side inset dispatch each time. Constant window geometry
makes a drag a pure in-process child reposition — no IPC, no app-visible churn,
no chance of an inset storm reaching the focused app mid-drag. The price is a
full-screen translucent surface composited while floating (see
`docs/PERF_BUDGETS.md`). That the IME decor is *already* transparent is
confirmed by this repo's own code: docked portrait builds its WebView with
`opaque = false` → `Color.TRANSPARENT`, on the stated grounds that the app and
wallpaper show through. A taller decor is still transparent.

### 12.3 `onComputeInsets` — the entire contract with the window manager

This is the one genuinely new framework surface the feature adds. Docked
behaviour is byte-identical to before: `super()` computes it, and a
`if (!floatActive) return` guard bails before anything is changed — one boolean
test per traversal on the docked typing path.

While floating we assert three coupled things:

| field | value | why |
|---|---|---|
| `contentTopInsets` | window height | "the IME's content area is zero-height" → no app reserves space or resizes. This is the same value `InputMethodService`'s own default uses when the input view is not visible. |
| `visibleTopInsets` | window height | "the IME visibly covers nothing" → feeds the app's `mVisibleInsets`, hence `ViewRootImpl`'s `adjustPan` scroll-into-view. Without it, `adjustPan` apps pan as if a full-screen IME appeared. |
| `touchableInsets` + `touchableRegion` | `TOUCHABLE_INSETS_REGION`, region = exactly the float frame | taps outside the keyboard reach the app underneath. |

The last two are **coupled**: the default `TOUCHABLE_INSETS_VISIBLE` combined
with a zero-height `visibleTopInsets` would make the whole window untouchable
and the keyboard a picture. **A partial implementation of this override is worse
than none.**

Implementation notes that are easy to get wrong:

- `Insets.touchableRegion` is a **`final` field** (verified with `javap` against
  `android-34/android.jar`, alongside `contentTopInsets`, `visibleTopInsets`,
  `touchableInsets` and the four `TOUCHABLE_INSETS_*` constants) — mutate it with
  `.set(...)`, never reassign.
- The region comes from a **live `getLocationInWindow`** on the frame, never
  from stored screen coordinates: the IME window origin is not the screen
  origin, and Android 11+'s `NavigationBarController` inserts its own chrome
  *inside* the IME window. Reading the frame's post-layout position in window
  space is self-correcting for both.
- **No padding.** Exactly the frame. Larger creates a dead zone that neither
  types nor reaches the app; smaller drops taps on the outer key columns.
- **Allocation-free** — the method runs on every traversal of a window
  containing a 60fps WebView, so the `IntArray(2)` is preallocated as a field.
  `ViewRootImpl` short-circuits the `setInsets` IPC when the computed insets are
  unchanged, so a stationary floating keyboard costs one `getLocationInWindow`
  plus one `Region.set` per traversal and no IPC.
- **The degenerate early-return is deliberate, but ORDER MATTERS.** The two
  content-inset assignments happen *before* the "is the frame laid out yet"
  check, and only the touchable region is skipped when it is not. Reason: if we
  bailed out entirely on an unmeasured frame we would fall through to `super()`'s
  *shown* computation, which reports the whole — now full-height — input frame as
  content, telling every `adjustResize` app that a full-screen IME just appeared,
  for one frame. The keyboard is not visible in that frame either, so "we cover
  nothing" is simply true, and asserting it early costs nothing. What the
  degenerate path *does* keep from `super()` is `TOUCHABLE_INSETS_VISIBLE`, i.e.
  the **whole window stays touchable**: a transient frame where the **app** misses
  a tap is recoverable; a frame where the **keyboard** misses a tap is a typing
  regression, and that is the one thing this project must never ship.
- The `!isInputViewShown` guard stops a stale region being published while
  hiding, and is safe to return from entirely: when the input view is not shown,
  `InputMethodService`'s own default already reports a zero-height content area,
  which is exactly what we would be asserting.

### 12.4 Window height: over-ask, then settle

The IME window is `MATCH_PARENT × WRAP_CONTENT`, so its height is driven by
`rootContainer`'s explicit `LayoutParams.height`, clamped by the decor's
`AT_MOST` measure. **There is no `getMaxHeight()` on `InputMethodService`** —
confirmed against the android-34 stubs, which carry `getMaxWidth()` and nothing
else — so `applyWindowGeometry()` asks for the whole display and
`deferFloatWindowSettle()` (a one-shot `OnGlobalLayoutListener` modelled exactly
on the existing `deferFirstLayoutWidthFix`: detach first, unconditionally, then
identity-guard) reads back what was actually granted.

Deliberately **not** `WindowInsets`-derived: over-asking is safe (the window
manager clamps and the settle corrects), whereas under-asking silently loses
drag reach at the top of the screen with no signal.

**Residual-error policy:** the settle is best-effort and may converge one
status-bar height short on some decors; an OEM that hard-clamps IME window
height simply settles smaller. That costs **drag range only, never
correctness**, because the touchable region always comes from a live
`getLocationInWindow` on the frame, not from `floatWindowPx`. `relayoutFloat()`
re-derives on every subsequent show, so any residual converges.
`floatWindowPx` is reset to `0` at the top of the float build so a rotation
never sizes against the previous orientation's settled value.

`applyWindowGeometry()` is idempotent and is called from several places on
purpose — including **after the build/reuse branch in `onStartInputView`**,
which is the one place guaranteed to run post-attach. That is what makes
correctness independent of whether `setInputView()` replaces the LayoutParams
set in `onCreateInputView` (unverifiable offline: no AOSP sources in this
environment, and the SDK stubs carry no method bodies).

### 12.5 Size presets — the honest arithmetic

`KEY_W_CUR` is **151** of `KBW = 1637` — note the `138` initializer in
`keyboard.html` is immediately overwritten by `computeLayout()`
(`floor((1637 − 9×14)/10) = 151`). So one key is **9.22 %** of the keyboard's
rendered width. Presets are fractions of the **shortest display side**, which
has the useful property that preset **L in landscape reproduces exactly today's
docked-portrait key size** (a phone's portrait width and its landscape height
are the same physical dimension).

| | frame width (393 dp-wide phone) | key width |
|---|---|---|
| today, docked portrait | 393 dp | **36 dp** |
| float **L** (1.00) — **default** | 393 dp | **36 dp** |
| float **M** (0.89) | 350 dp | 32 dp |
| float **S** (0.78) | 307 dp | 28 dp |
| *(rejected 0.66)* | *259 dp* | *24 dp* |

The shipping docked keyboard is **already** at ~36 dp, below the 48 dp guidance
P4.2's hit-target expansion was aiming at, and `--hitpad-v`/`--hitpad-h` are
design-unit pads that shrink with everything else. Floating cannot improve this;
it can only make it worse. **Therefore the presets are deliberately
conservative: floating buys position, not size reduction. L is the default and
is a no-op on key size. Nothing below 0.78 ships.**

Sizing reuses `portraitCanvasHeight()` — the same ratio the docked path uses —
so there is no second height model to keep in sync, and the aspect is never
distorted (`scalePortrait()` is a single uniform scalar, and both
`attachSwipeGesture`'s hit-testing and `recordTapCalibration` assume
`rect.width / KBW` is the only scale in play). When the aspect-derived height
would overflow the window, the **width** is shrunk and the height re-derived, so
the failure mode is "smaller than requested", never "clipped".

Resize is genuinely free: only `.bbfit`'s width changes, so keyboard.html's
existing `ResizeObserver(scalePortrait)` reflows with **no `buildPortrait()`, no
`applyConfig()` and no page reload**.

**Position** is persisted as fractions of *free travel*, **per orientation**
(`float_x_port`/`float_y_port`/`float_x_land`/`float_y_land`), defaulting to
`x = 0.5, y = 1.0` — centred at the bottom, i.e. exactly where the docked
keyboard already was. First entry into float mode should look like nothing moved
except that a grab bar appeared.

### 12.6 No CSS changes at all

`keyboard.html` gained JS only. `body.dock{background:#070707}` paints the
WebView's interior, and in float mode the WebView *is* the panel, so that is
exactly the wanted panel fill. Corner rounding and the drop shadow come from
`floatFrame`'s own `GradientDrawable` + `clipToOutline` + `elevation`. If
`clipToOutline` fails to clip a hardware-layered WebView on some device the
corners are square — cosmetic only, no functional fallback needed.

### 12.7 Chrome bar (`FloatChromeView.kt`)

Three **real child views** in a horizontal row — dock button, drag grabber,
S/M/L button — not one custom-drawn view with hit zones, so TalkBack works with
zero custom `AccessibilityNodeProvider` code. Modelled on `FallbackKeyboardView`:
a plain Kotlin `LinearLayout` plus a listener interface, owning no
`InputConnection` and no service reference.

Drag lives entirely in Kotlin, on the grabber's `setOnTouchListener`, using
`event.rawX/rawY` and `ViewConfiguration.scaledTouchSlop`. `dragging` only
latches after the slop is exceeded (so a tap is still a tap, and reaches
`performClick`), and the first reported delta still spans DOWN→now so the frame
does not visually jump when the drag latches. `ACTION_CANCEL` is treated exactly
like `ACTION_UP` — a second finger anywhere on the keyboard can cancel this
pointer, and a swallowed `onDragEnd` would lose the saved position. The host
accumulates deltas into an **unclamped** virtual position, so dragging into an
edge and back out does not silently eat travel.

See `docs/BRIDGE.md`'s P8 entry for why this is Kotlin rather than an HTML drag
handle.

### 12.8 Graceful degradation, and the teardown matrix

| condition | behaviour |
|---|---|
| `float_mode` off (the default) | Docked. `onComputeInsets` is `super` + one boolean test. |
| 3+ renderer crashes, or `force_fallback_keyboard` | Pure-Kotlin lifeboat, docked, window height reset to `WRAP_CONTENT`. |
| **TalkBack / touch exploration on** | **Docked.** A stated functional limitation, not a mitigation: a full-height IME window makes the IME's accessibility window bounds the whole screen, and explore-by-touch ordering under that is unverified and could quietly undercut the real P4.1 work. Re-evaluated live via the existing `touchExplorationStateListener` → next `onStartInputView` → rebuild gate. The bridge returns `"screen_reader"` and the keyboard says so. |
| build throws / degenerate size / null container | Caught → `floatActive = false` → falls through to the existing docked build. Three consecutive failures force-disable the pref. |
| frame not yet laid out | `onComputeInsets` early-returns → whole window touchable (see §12.3). |
| OEM clamps IME window height | Drag range shrinks; everything else works. |
| split-screen / freeform | Window settles small; float works within it. If `WindowState.getTouchableRegion`'s crop-to-task-bounds applies to `TYPE_INPUT_METHOD`, part of the keyboard may be untouchable — device check, no clean mitigation. |
| secondary display / DeX | No guard needed: nothing here uses `windowManager`; everything is inside the IME's own window on whatever display the IME is on, and the service's `Resources` are already updated per-display. |
| anything else | Docked keyboard. **Never nothing.** |

**"No window left on screen" is satisfied by construction, not by discipline** —
that is the single biggest structural advantage of this strategy and the main
reason it was chosen. `onFinishInputView`, `onWindowHidden`, `onFinishInput` and
`onDestroy` needed **no new code at all**, because there is nothing outside the
framework-owned IME window. The only exits that needed work are the two that
replace the view tree:

- **`activateFallbackKeyboard`** — MANDATORY, and the single most important line
  in the matrix. Resets `floatActive`/`floatFrame`/`floatChrome`/`builtFloat`/
  `floatWindowPx` *before* `removeAllViews()`, then calls `applyWindowGeometry()`
  synchronously **and** posted. Without it the lifeboat renders inside a still
  full-height window whose touchable region points at a destroyed frame:
  **visible but untappable — exactly the failure the lifeboat exists to
  prevent.** The synchronous call closes the one-frame window in which `super`'s
  insets would report a full-screen IME.
- **`handleRendererGone`** — captures `crashed.parent` before detaching and
  re-adds the replacement to `crashedParent ?: rootContainer`. In float mode the
  parent is `floatFrame`, and the pre-existing hard-coded `rootContainer` would
  have re-added the fresh view as a full-width *sibling* of the float frame.
  Because `dockedLayoutParams` already carries the frame-relative
  width/height/topMargin, **position and size survive a renderer crash for
  free** — the thing `landParams()` throws away in the overlay design (recon
  landmine #2).

Two other call sites needed float awareness for correctness rather than
teardown: `populateInputView` must call `deferFloatWindowSettle()` **instead of**
`deferFirstLayoutWidthFix()` (which would derive the WebView height from the
*container* width — the whole screen — and clobber the float height), and
`relayoutPortraitHeight` must delegate to `relayoutFloat()` **before** its
`isLandscape()` bail, because float uses the portrait canvas in landscape too.

### 12.9 The rebuild gate

`onStartInputView`'s gate became
`mainView == null || builtLandscape != isLandscape() || builtFloat != floatWanted()`.

This is a deliberately **minimal** extension, not a `builtLandscape → KbMode`
enum refactor: this line is on the typing-reliability critical path, and getting
it wrong means either a rebuild flash on every "press send" field restart or a
mode change that never takes. A bigger rewrite buys nothing here.

It is also the *only* thing that makes the Settings toggle take effect. **This
service has no `SharedPreferences.OnSharedPreferenceChangeListener`** — a claim
worth stating explicitly because it is easy to assume otherwise; a grep for
`OnSharedPreferenceChangeListener|registerOnSharedPreference` across
`HorizKeebService.kt` returns nothing. Settings changes reach the keyboard at
the next `onStartInputView`, via `pushConfig()` on the reuse path or a full
rebuild on this gate. The same gate is what drops float when TalkBack is
switched on mid-session, when the third renderer crash lands, and when "use
simple keyboard" is enabled.

### 12.10 Instrumentation

All behind `BuildConfig.CLACKPAD_DEBUG_METRICS`, via the existing `clackMetric`
logcat channel (`scripts/parse_metrics.sh`), with the timestamp reads themselves
also guarded so release builds pay nothing:

| metric | meaning |
|---|---|
| `float_build` | construct + attach the floating frame (the show cost) |
| `float_show` / `float_dock` | full `populateInputView` round trip for a mode toggle |
| `float_relayout` | a preset change / settle-driven relayout |
| `float_drag` | wall-clock duration of one drag gesture |
| `float_move` | **mean** cost of one reposition, emitted ONCE at `onDragEnd` — deliberately not per frame, so the drag path never logs at 60 Hz |

### 12.11 Risks, and what is unverifiable without a device

**This feature has never run on hardware.** There is no device or emulator in
this build environment. Everything below is reasoned from source and the public
API contract, and every item in `docs/MANUAL_TEST_CHECKLIST.md` §19 ships marked
**unverified**.

- **R1 (the gate item).** The whole design rests on `contentTopInsets = window
  height` producing a zero-height IME insets source. It is the documented
  purpose of the field, the framework's own default uses the same value when the
  input view is hidden, and Gboard/Samsung Keyboard/SwiftKey all ship draggable
  floating modes that work on stock Android with **no `SYSTEM_ALERT_WINDOW`
  grant** and without resizing the host app — so the public `InputMethodService`
  API is demonstrably sufficient. But `ImeInsetsSourceProvider` was rewritten in
  Android 11, and if some version derives the IME `InsetsSource` from the window
  *frame* and ignores the given content insets, every `adjustResize` app would
  collapse its content whenever the keyboard appears. **Verify this first, on a
  device, before trusting anything else here.** Blast radius if it misbehaves is
  bounded and opt-in: `float_mode` defaults false, the docked path is `super`
  plus one boolean test, and the bad outcome is "apps lay out oddly while a
  keyboard the user deliberately turned on is floating" — recoverable in one tap,
  not an `InputConnection` failure.
- **R2.** Touch fall-through has a one-frame window (`insetsPending`) where a tap
  can be lost. §12.3's degenerate-case policy makes that frame *whole-window
  touchable* rather than *nothing touchable*, so the worst case is a swallowed
  tap on the app, not a dropped keystroke. Ordering cannot be proved offline, and
  "the first tap after the keyboard appears" is precisely the tap you must never
  lose.
- **R3.** Samsung/MIUI have historically constrained IME window height.
  Degrades (shorter drag range) rather than breaks, *because* usable height is
  measured rather than assumed.
- **R4.** A full-screen translucent surface is composited for as long as the
  keyboard is up (vs ~23 % of the screen docked). Real GPU/composition and
  battery cost with no number attached — see `docs/PERF_BUDGETS.md`. Applies only
  while floating. If it proves expensive, the escape hatch is the rejected
  "window sized to the keyboard, resized on drag" model: worse drag smoothness,
  cheaper idle.
- **R5.** TalkBack semantics — mitigated by refusing float outright, which is a
  genuine "this feature does not work with TalkBack", not a fix. Note
  `rootContainer.importantForAccessibility = NO_HIDE_DESCENDANTS` on the empty
  area is **not** proposed: it would also hide the float frame's descendants. A
  future pass wanting it must apply it to the container and re-enable it on the
  frame, and re-verify.
- **R6.** Split-screen may crop the touchable region
  (`WindowState.getTouchableRegion`'s crop-to-task-bounds). A keyboard dragged
  over the other pane could become visible-but-dead. `availableWidthPx`'s
  existing doc comment already flags split-screen as under-investigated.
- **R7.** **Apps will not scroll the focused field above the floating keyboard.**
  We report a zero IME inset — that is the point — so `adjustResize`/`adjustPan`/
  `scrollIntoView` do nothing for us and the keyboard can cover the very field
  being typed into. Inherent to floating IMEs (Gboard behaves identically), but
  users will report it.
- **R8.** Android 11+'s `NavigationBarController` inserts IME nav-bar chrome
  inside the window on gesture-nav devices; its behaviour with a full-height
  window is unverified. The touchable region stays correct (live
  `getLocationInWindow`), but the reachable bottom edge may be off by a nav-bar
  height.
- **R9.** The rebuild gate sits on the typing-reliability critical path — see
  §12.9 for why the change was kept to one clause.
- **R10.** `floatSizePx()` mixes two unit systems (`round(w × canvasH/1637) +
  chromePx`: design units plus dp). Contained *only* because the chrome bar is
  100 % Kotlin and the HTML knows nothing about it. The moment someone puts an
  HTML element in that bar it becomes a two-copy sync problem exactly like
  `portraitCanvasHeight()`/`LANDPORT_CANVAS_H`.
- **R11.** Aspect lock means "smaller" always means "shorter" — `KBH` is in
  design units and everything rides one `baseS`. S is genuinely cramped in both
  axes. Inherent to the canvas model, and the reason the presets stop at 0.78.

### 12.12 Pre-existing issues found while building this, deliberately NOT fixed

Both are in `populateInputView`'s `c.removeAllViews()` and predate P8; fixing
them inside the P8 diff would have mixed unrelated behaviour changes into a
review that already spans a new framework override. Tracked in
`docs/REMAINING.md`:

- ~~`removeAllViews()` drops the previous `mainView` **without calling
  `.destroy()`** — a WebView/renderer leak on every rotation, present
  today.~~ **Fixed by the 312f935 merge** (adopted from the parallel line's
  33-bug hardening pass) — `populateInputView` now calls
  `mainView?.let { old -> runCatching { old.destroy() } }` immediately
  before `c.removeAllViews()`. This bullet is kept, struck through rather
  than deleted, so a reader of `docs/REMAINING.md`'s matching entry (also
  now marked resolved) can find where the "still open" claim used to live.
  See §13.4 below for the fix itself and why it composes cleanly with P8's
  own structure.
- The same line orphans `metricsOverlay` without nulling the field. (P8 *did*
  touch the debug metrics overlay, but only to re-parent it to `floatFrame` and
  to remove it from its real parent rather than assuming `rootContainer` — both
  required for the debug overlay to remain usable while floating.) **Still
  open** — the merge's leak fix above did not touch this; unlike `mainView`,
  nothing calls `.destroy()` on `metricsOverlay` because it isn't a WebView,
  but the dangling field reference is still a (much smaller, debug-build-only)
  leak.

## 13. The 312f935 merge — "Your Vernacular" (6e) meets Phases 5–8

This branch (§§2–12 above: privacy hardening, platform compliance,
accessibility, the trackpad moat, typing intelligence, the power-user
surface, floating mode, the recovery buffer) merged with a parallel line of
work — `main`, carrying 6e's on-device vernacular learning, the spacebar
quick-pull gestures, an autocorrect overhaul, and a 33-bug hardening pass.
`docs/BRIDGE.md` has the bridge-contract-level record of every method added,
removed, or reshaped by this merge; this section is the narrative — what
collided, why each side won what it won, and what a future reader needs to
know before touching any of this code again. §13.6 continues this section
with the layer-2 (learned phrasing) work built on top of it afterward.

### 13.1 The collision: two learned-word stores, one pref key, one method name

Both lines independently built "the keyboard learns words the user actually
types" on-device. Both landed on the same shape of solution — a bounded
word→count map, gated on privacy — and, without coordination, both claimed:

- the same SharedPreferences key, `"learned_words"`;
- the same `@JavascriptInterface` method name, `learnedWords()`.

That is a **Kotlin redeclaration** (two competing function bodies for one
signature), not a mergeable line-level conflict — git's three-way merge has
no way to combine "return a JSON array" and "return a JSON object" into one
function. A human (or, here, the agent doing the merge) has to pick.

**6e won on substance.** Side by side:

| | P6.1 (`PersonalDict.kt`, this branch, pre-merge) | 6e "Your Vernacular" (`main`) |
|---|---|---|
| Storage shape | one flat `{word:count}` map | per-**language** AND per-**app** buckets (`VERN_STORE["<lang>"]`, `VERN_STORE["<lang>@<pkg>"]`) |
| When a word becomes suggestible | immediately, on first sighting | after `VERN_PROMOTE` (3) sightings — a threshold, not instant |
| Words the base dictionary already knows | tracked and counted anyway | skipped (`ACTIVE_SET.has(w)&&!LEARNED.has(w)` — see §6.4-era `applyDict()`) |
| Ranking | frequency order only | per-app usage weighted **3×** language-wide counts, so each app leads with its own voice |
| User-facing surface | a Settings toggle + a "Clear learned words" button | the toggle, a "Clear all" action, AND a real learned-word chip list (tap one to forget it), plus spacebar quick gestures (flick up = pause vernacular in this app; pull down = second-language toggle) |
| Write path | `learnWord(word)` — one bridge call per committed word, fire-and-forget | in-memory `LEARNED`/`LEARNED_APP` Maps, debounced (1200ms) whole-blob write via `saveLearnedWords(json)` |

P6.1 was not without merit — its privacy predicate was **stricter** than
6e's own (see §13.2) — but on the feature itself 6e was the strict superset.
Resolution: **`PersonalDict.kt` is deleted. `learnWord()` is removed** (a
genuine method removal — 6e's write path doesn't have a per-word method to
keep). **`learnedWords()` survives by name but its shape changed**: P6.1
returned a JSON array (most-frequent first); 6e returns the raw `VERN_STORE`
object. `docs/BRIDGE.md`'s table row for `learnedWords` and its new
merge changelog entry carry the full contract; do not reintroduce a second
learned-word store or method under either old name — if a future feature
needs yet another kind of "thing learned from typing," it should be a new,
distinctly-named bridge method, precisely so this collision cannot repeat.

### 13.2 `isSensitiveField()` — grafting P6.1's stricter gate onto 6e's

P6.1's privacy boundary was `currentPrivateMode` — the same `computePrivateMode()`
predicate P2.1 built (password fields, `IME_FLAG_NO_PERSONALIZED_LEARNING` /
browser incognito, and the P2.4 force-incognito app list). 6e's own gate,
built independently on `main`, only checked one thing: the field's
`EditorInfo.inputType` for `TYPE_TEXT_FLAG_NO_SUGGESTIONS`. Neither side had
seen the other's work, so neither predicate is "wrong" in isolation — they
were solving overlapping but not identical problems (P6.1: "never learn from
a private field"; 6e: "never learn from a field that told us not to
personalize suggestions at all") — but shipping only 6e's narrower check
would have **reopened a hole P2.1/P2.4 had already closed for every other
learning-adjacent feature**: vernacular would have kept learning from Chrome/
Firefox incognito tabs and force-incognito apps, since `NO_SUGGESTIONS` says
nothing about incognito state.

The fix, `HorizKeebService.isSensitiveField(ei)`:

```kotlin
private fun isSensitiveField(ei: EditorInfo?): Boolean {
    val noSugg = ((ei?.inputType ?: 0) and TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
    return noSugg || computePrivateMode(ei)
}
```

Deliberately the **union**, not an intersection or a replacement of either
side — and deliberately **delegates to** `computePrivateMode()` rather than
re-listing its three predicates inline, so the two checks (this one and
`currentPrivateMode` itself, still used everywhere else — AI, voice,
clipboard capture, recovery buffer) share one source of truth and cannot
drift apart on a future edit to either. Pushed to JS as the new
`setFieldSensitive`/`setFieldApp` pair (§13.1's write path reads
`fieldSensitive`, set from this), documented in `docs/BRIDGE.md`'s Kotlin→JS
pushes table for the first time by the same commit that added this section.
**This union must never be narrowed** — per the task history that produced
it, narrowing it back to either side's original, narrower predicate
reintroduces the exact hole this merge closed.

### 13.3 `clearField` — thread-hop + ledger-capture composition, not a rewrite

Two unrelated fixes touched the same method from the two merged lines: this
branch's P8.1 made `clearField()` capture the old field text into the
recovery ledger before returning it (§11's `clearField` sections describe
the full authorship/provenance contract this participates in — still
accurate post-merge, nothing about the shape changed); the other line's
33-bug hardening pass fixed a **thread-hop bug** — `clearField()` doing
`InputConnection` work off the main thread in a path that needed
`handler.post`. These are orthogonal concerns (one is about *what* gets
captured, the other about *which thread* the capture and the underlying
field mutation happen on), so the merge resolution is a straightforward
composition, not a rewrite: the thread-hop fix's `handler.post` wrapping is
kept, and P8.1's ledger capture rides **inside that same `handler.post`**
rather than outside it — so the capture and the field mutation stay
ordered relative to each other exactly as P8.1 required, now on the correct
thread. No bridge contract change (`clearField`'s signature and return
value are untouched); noted here because it's a real example of "two
patches to the same function, both correct, composed rather than one
overwriting the other" — the failure mode a naive merge (or a careless
manual resolution) could easily have produced instead.

### 13.4 The WebView `.destroy()` leak fix — adopted, not re-derived

§12.12 (and `docs/REMAINING.md`) recorded, as of P8, a pre-existing bug:
`populateInputView`'s `c.removeAllViews()` drops the previous `mainView`
without calling `.destroy()` on it — a WebView/renderer-process leak on
every rotation and every float↔dock toggle. P8's own review deliberately
left it alone (fixing it meant reasoning about destroy-vs-reuse against the
warm-WebView pool and the renderer-crash recovery path — its own change,
not something to fold into an already-large floating-mode diff).

The other merged line's 33-bug hardening pass fixed exactly this, and the
merge **adopted that fix into this branch's structure** rather than
re-deriving it: `mainView?.let { old -> runCatching { old.destroy() } }`
now runs immediately before `c.removeAllViews()`. "Adopted into this
branch's structure" matters here specifically because P8 had, by the time
of the merge, made `populateInputView` responsible for more than it was
when the other line wrote its fix (floating-mode teardown, the debug
metrics overlay re-parenting from §12.12's second bullet) — the fix is the
other line's, but its exact placement relative to P8's own additions to
that method was re-verified as part of the merge, not assumed safe by
inspection alone. §12.12 above and `docs/REMAINING.md`'s matching entry are
both updated (struck through, not deleted) to point here rather than
silently going stale. The `metricsOverlay` dangling-reference issue from
§12.12's second bullet is **unrelated and still open** — nothing about this
fix touches it.

### 13.5 Second language: lazy-fetch dictionaries kept over inline ones

Both lines built a second-suggestion-language feature independently. The
other line's version shipped five languages (`nl`, `pl`, `tr`, `id`, `ro`)
as dictionaries **inlined directly in `keyboard.html`**. This branch's P1.4
had already generalized second-language dictionaries to **lazy-fetched**
JSON (`lang_<code>.json`, fetched on first selection and cached in
`_lang2Cache`, see `loadLang2()`) specifically so the WebView doesn't parse
every possible language's word list at cold boot when at most one is ever
active — and P1.4's dictionary set already covered all 11 languages
Settings' `langChips` offers, a strict superset of the other line's five.
Resolution: **this branch's lazy-fetch dictionaries were kept**; the other
line's five inline ones were dropped as redundant, not merged alongside
them (two representations of the same five languages would just be a
second, contradictable source of truth).

What the merge **did** need to fix: `HorizKeebService.setLang2(v)`'s
allow-list — written against this branch's original 7-language dictionary
set, before P1.4 widened to 11 — still only validated
`hi,es,fr,de,it,pt,nl`. Settings and `keyboard.html`'s `LANG2_CODES` both
already offered 11; the spacebar pull-down gesture (`langSwitch()` in
`keyboard.html`, driven by `bridge.setLang2`) would have silently rejected
`pl`/`tr`/`id`/`ro` even though a user could pick any of them from Settings
and the dictionary already existed for lazy-fetch. Widened to match — see
`docs/BRIDGE.md`'s `setLang2` table row and the merge changelog entry for
the exact allow-list.

### 13.6 Layer 2 — learned PHRASING, and what it honestly does not claim

Layer 1 (6e, §13.1) learns individual **words**. The owner's brief for this
follow-up work drew a sharp, correct line between that and **vernacular
STRUCTURE** — BEV habitual "be," copula absence, reduplication (Indian
English "different different") — and was explicit that a keyboard cannot
model dialect grammar and must not pretend to. This section documents what
was actually built instead, and is deliberately as clear about the limit as
about the feature: **this is bigram memorization, not grammar.** It has
exactly two obligations, both load-bearing on the rest of this section:
never erase the user's language, and predict it well. Both are pattern-
matching on the user's own attested two-word sequences; neither involves
anything that could be called a grammatical rule.

**Storage — `VERN_PAIRS`, same shape as `VERN_STORE`, one level down.** A
new module-level pair of live Maps in `keyboard.html`, `VERN_PAIRS`/
`VERN_PAIRS_APP`, mirroring `LEARNED`/`LEARNED_APP` exactly: per-language and
per-app buckets, the same `vernFlush()`/`vernRebind()`/`vernLoad()` cycle,
the same eviction shape (`PAIR_MAX`/`PAIR_APP_MAX` = 600, evicting down to
500 by lowest count when exceeded), the same promotion threshold constant
value (`PAIR_PROMOTE = 3`, same number as `VERN_PROMOTE` but a distinct
constant — the two thresholds are allowed to diverge later without one
accidentally changing the other). Persisted through the *existing*
`saveLearnedWords`/`learnedWords` bridge pair under a reserved `"_pairs"`
key inside the same `VERN_STORE` JSON blob — no new bridge surface (see
`docs/BRIDGE.md`'s layer-2 changelog entry for the exact shape and the
JSON-size-cap consequence, 65536 → 131072).

**Observation — same boundaries, deliberately no dictionary-overlap skip.**
A pair `(prevWord, w)` is recorded at exactly the word boundaries
`vernObserve()` already fires at (space/punctuation/Enter, post-autocorrect
— see §13.1's table) — no new call sites; the tracking lives inside
`vernObserve()` itself via a module-level `lastVernWord`, reset to `''`
whenever a privacy gate fails (`fieldSensitive`, `vernAppOff()`,
`CFG.vernacular===false`) or the focused field/app changes
(`setFieldSensitive`/`setFieldApp`), so a pair is never fabricated across a
sensitive-field or app boundary. Unlike word-learning, pair-learning
**does not skip words the base dictionary already knows**
(`vernObservePair()` has no `ACTIVE_SET`/`LEARNED` check at all) — this is
deliberate and is the whole point: "different" is an entirely ordinary
dictionary word, so word-layer learning would never flag it, but
"different different" typed three times is exactly the reduplication
pattern this layer exists to protect. `vernMaybeRevert()`'s "learn it hard"
double-call (§13.1) passes `trackPair=false` on its second call so a single
revert event can't fabricate a same-word self-pair the user never actually
typed twice in a row.

**Prediction.** `suggestWords(w)` gains a THIRD lead tier, ranked ahead of
the existing single-word vernacular lead: if the previous committed word
(`lastVernWord`) plus the current prefix match a promoted pair, that
continuation leads suggestions — a two-word match is a stronger signal than
single-word frequency, so it goes first. Same `vernAppOff()` gate as the
existing word lead; deliberately NOT gated on `CFG.vernacular` at read time
(same "off pauses new learning, already-learned still works" convention the
word layer already established, per the Settings hint on both toggles).

**Evaluated and rejected (review of task #17): indexing `VERN_PAIRS` by
prefix.** `suggestWords()`'s layer-2 lead does a full `VERN_PAIRS.forEach`
(up to `PAIR_MAX`=600 entries) on top of the pre-existing `LEARNED.forEach`
(up to `VERN_MAX`=1200) on every keystroke's suggestion refresh, whenever
`lastVernWord` is set and the app isn't paused — a real, additive,
unmeasured cost flagged in review. Left as-is rather than restructured into
a prefix-indexed map: both scans together are, worst case, ~1800 iterations
of trivial string ops (`indexOf`/`slice`/`startsWith` on short strings) —
sub-millisecond on any device this app targets, the same order of magnitude
mainstream keyboards already spend per-keystroke on prediction, and the
`VERN_PAIRS` scan specifically mirrors a pattern (`LEARNED.forEach` at a
*higher* cap) already shipping and accepted. An indexed structure would
need cache invalidation wired into every `VERN_PAIRS` mutation site
(`vernObservePair`'s insert/evict, `vernRebind`/`vernLoad` on field/app/
language switch, `vernFlush`) — real correctness surface for a cost that is
plausible, not measured, to be a problem. Left for a real device profile
(`docs/MANUAL_TEST_CHECKLIST.md`) to confirm before spending that
complexity budget; revisit if profiling shows otherwise.

**Protection — deterministic.** `deterministicProofread()`'s repeated-word
collapse (rule 2) now takes an `isAttestedPair` hook — a `word => boolean`
function asking "has the user attested `(word, word)` as a promoted pair?"
— defaulting to the real `vernAttested()` check but overridable, which is
what makes the regex logic itself unit-testable without the live
`VERN_PAIRS` Map (`tests/vernacular-layer2.test.js`). A doubled word the
hook confirms is left alone entirely; everything else still collapses
exactly as before. "The the" still collapses for everyone; "different
different" survives for a user who has actually typed it enough times to
promote it — not for a user who hasn't, which is the honest boundary: this
protects ATTESTED phrasing, not any string that merely looks like
reduplication.

**Protection — AI (the actual dialect-erasure fix).** This is the part of
the brief worth restating plainly: an on-device or BYO grammar model WILL
normalize dialect toward "standard" English, because that is what it is
trained to do, and there is no setting that turns that off. **This feature
does not, and cannot, stop that.** What it does instead: `window.onAiRewrite`
(the single JS funnel every AI backend's result passes through — see
`docs/BRIDGE.md`'s `aiRewrite` row) word-diffs the model's OUTPUT against
the INPUT that was actually sent, for the `"grammar"` tone only (rephrase/
shorten/formal/casual are expected to substantially rewrite — there is no
sensible "span the model shouldn't have touched" for them). `_diffWords()`
is a plain word-level LCS diff (`O(n·m)` DP over ≤500-char contexts, so
trivially cheap) — deliberately not a real NLP diff, per the brief's "keep
it simple and conservative." `aiVernacularGuard()` walks the resulting edit
script, groups consecutive non-matching ops into hunks, and for any hunk
that **removed or rewrote** a span containing a promoted vernacular word OR
a promoted pair (checking the deleted tokens themselves, plus each hunk
boundary against its immediate unchanged neighbour, so a pair split across
a hunk edge is still caught), reverts that WHOLE hunk to the user's
original input — including any unrelated real fix (a genuine typo
correction) that happened to land in the same contiguous span. That
"revert the whole hunk, not just the vernacular token" choice is the
literal implementation of "when ambiguous, favour the user's own input":
this feature would rather occasionally leave a real typo uncorrected than
risk silently keeping a model's erasure of the user's own words. Gated
behind `CFG.vernacular` at the call site in `doAiRewrite()`/`onAiRewrite`
(`aiPendingTone` tracks which tone is pending so the guard only ever runs
for `"grammar"`).

**Settings.** "Learn my phrasing" (`vernacular_pairs_on` pref, default ON)
sits directly under "Learn my vernacular" in the existing "Your Vernacular"
section, and the section's hint was extended to state the bigrams-not-
grammar limit in the user's own words, not just this file's. Turning it off
stops new pair-learning; already-promoted pairs keep predicting and keep
their proofread protection (same convention as the master toggle).

**Bug fixed while building this, unrelated to layer 2's own logic but
directly blocking it from ever taking effect on a real device:**
`HorizKeebService.buildConfigJson()` — the function the REAL keyboard
service uses to push `CFG` to `keyboard.html` — never read or emitted
`vernacular`, `stateGlyphs`, or `tpClickMode` at all, even though
`KbConfig.kt`'s Settings-preview builder always has. Because
`keyboard.html`'s `applyConfig()` does `Object.assign(CFG, cfg)`, a key
that was never in `cfg` simply never overwrites `CFG`'s bundled default —
so on a real device, `CFG.vernacular` silently stayed at its compiled-in
default (`true`) forever, meaning **the "Learn my vernacular" Settings
toggle had zero runtime effect on a real device** (turning it off never
actually reached JS), and the same was true for the etched-spacebar-glyphs
and trackpad-click-mode toggles. Found because layer 2's new "Learn my
phrasing" sub-toggle is specified as "gated by the master vernacular
toggle," which made the master toggle's own dead wiring immediately
observable. Fixed by adding the four missing reads (`vernacular`,
`vernPairs`, `stateGlyphs`, `tpClickMode`) to `buildConfigJson()`, matching
`KbConfig.kt`. This was a pre-existing bug from BEFORE layer 2 (present
since whenever the two config builders first diverged, likely the 312f935
merge — 6e's own `vernacular`/`stateGlyphs`/`tpClickMode` reads only ever
landed in `KbConfig.kt`, not in the real service's builder), not something
layer 2 introduced; fixing it here rather than filing it separately was the
only responsible option, since shipping a second toggle gated on a flag
that was already silently broken would have compounded rather than
surfaced the problem.

**Post-review fixes (review of task #17, applied in the same commit as this
note's update):**

- **`aiVernacularGuard()` was flattening all whitespace to single spaces.**
  The original implementation rebuilt the returned text with
  `outTokens.join(' ')` — every line break, blank line, and multi-space run
  in the ORIGINAL text was destroyed the instant the model changed anything
  anywhere, which is virtually always true for a grammar-fix request, not an
  edge case. Fixed by tokenizing both `input` and `output` with a helper
  (`_tokenizeWS()`) that records the exact whitespace run preceding each
  word, then reconstructing the result token-by-token using each emitted
  token's OWN source whitespace (the model's output for accepted/unchanged
  spans, the user's input for reverted spans) instead of a fixed separator.
  Untouched regions now keep their original formatting verbatim; only the
  text immediately adjacent to a hunk boundary can still pick up the
  neighboring side's spacing (an accepted, narrow edge case — see
  `tests/vernacular-layer2.test.js`'s whitespace-preservation cases).
- **`vernAttested()` had no punctuation stripping, so an attested word or
  pair right before a clause/sentence boundary ("deadass.", "finna,") failed
  the lookup and lost its protection** — exactly the common end-of-clause
  case both proofread protections exist for, since `aiVernacularGuard()`'s
  diff tokens come from `/\S+/g` (punctuation stays attached to the word)
  while `vernObserve()` only ever learns the clean, `VERN_RE`-gated word.
  Fixed by adding `vernCleanWord()` (strips leading/trailing characters
  outside `VERN_RE`'s alphabet — lowercase letters plus interior apostrophe
  — from each of the up to two words in the lookup text) inside
  `vernAttested()` itself, so every caller (the deterministic collapse's
  default hook, `aiVernacularGuard()`'s word/pair/adjacency checks) is fixed
  at the one shared hook, not patched per call site.
- **Settings' per-word "forget" left `_pairs` residue.** `SettingsActivity
  .vernacularWordList()`'s tap-to-forget handler purged the word from the
  flat `<lang>`/`<lang>@<pkg>` buckets only — it skips any store key
  starting with `_` (so `_pairs` was never visited), and even without that
  skip a naive `.remove(w)` wouldn't find anything in `_pairs`' nested
  `{"prev word": count}` shape. A forgotten word therefore kept living
  inside `VERN_PAIRS` on the keyboard side, still leading suggestions
  (`suggestWords()`) and still protected from both proofreaders
  (`vernAttested()`) — the opposite of the Settings copy's guarantee ("Tap a
  learned word below to forget it"). Fixed with a new
  `purgeWordFromPairs()` helper, called from the same tap handler right
  after the flat-bucket purge: it scans every `_pairs` language/app bucket
  and removes any pair key where either half equals the forgotten word,
  before the (now-corrected) blob is written back through
  `saveLearnedWords`. See `docs/BRIDGE.md`'s `learnedWords`/
  `saveLearnedWords` rows for the corresponding note. Only the sledgehammer
  "Forget all N learned words" action (which resets the whole blob to `{}`)
  was ever complete; there is still no dedicated per-pair forget UI, only
  this cleanup riding along on the per-word one.

**What this deliberately does NOT claim, stated plainly for whoever reads
this next:**

- **No grammar model of any kind.** No parts of speech, no dependency
  parse, no notion of "habitual be" or "copula" as concepts — just
  literal two-word string co-occurrence counts.
- **No generalization.** Learning "different different" teaches nothing
  about "similar similar" or any other reduplication the user has not
  personally typed enough times. Every promoted pair is one the user
  specifically, repeatedly typed — there is no pattern extraction across
  pairs.
- **False negatives are the default, not the exception.** A construction
  the user has used fewer than `PAIR_PROMOTE` (3) times, or is using for
  the first time, gets no protection at all — this is a memory of
  attested habits, not a dialect model that recognizes a category.
- **A false positive is possible and accepted.** Any two words a user
  happens to type consecutively three times — including an accidental
  repeat from a laggy tap that the user never noticed and would have
  wanted corrected — can promote and then resist both proofreaders. This
  is the same tradeoff `deterministicProofread()`'s original repeated-word
  rule already accepted for deliberate emphasis ("no no no") — layer 2
  narrows, rather than eliminates, that false-positive surface.
- **The AI guard can lose a real fix.** As described above, a hunk that
  mixes an attested word with an unrelated genuine correction reverts
  the whole hunk. This is the accepted cost of "favour the user's input
  when ambiguous" rather than a defect to fix by making the diff finer-
  grained — a finer-grained diff risks accepting a *rewrite* of the
  vernacular token disguised as a nearby "fix," which is the actual
  failure mode this feature exists to prevent.

### 13.7 What's actually native vs. WebView-only, post Wave F cutover

Wave F (§ elsewhere in this file) made the native engine the shipping
default, but this whole §13's "Your Vernacular"/layer-2 machinery was ported
and verified against `keyboard.html` running in the WebView — porting the
KOTLIN EQUIVALENTS of the pure logic did not, on its own, wire them into the
native input path. As of this writing:

- **Learning itself (item5-a) has not landed on native.** No native code
  observes committed words or promotes new ones into `learned_words` —
  `HorizKeebService.performGestureAction` still routes
  `"toggle_second_lang"`/`"pause_vernacular"` through `nativeComingSoon()`
  (the pause half is now real — see below), and nothing calls anything
  resembling `NativeSuggest`-style word learning. Every bucket in
  `learned_words` on a native-only install was written by the WebView
  engine at some point; a device that has never opened the WebView fallback
  has nothing to show in "Your Vernacular"/"What Clackpad learned" yet.
- **`VernacularGuard.aiVernacularGuard`** (§13.6's AI half) IS wired — see
  `ToolsTabAi.onAiRewrite`'s `isVernAttestedLite` predicate.
- **`VernacularGuard.deterministicProofread`** (the non-AI half — the
  advertised "Local proofreading" ✓ chip, `proofread_on`, default ON) is
  ported but was, before item5-x2, uncalled anywhere in main sources except
  its own test — no native view drew the chip and nothing invoked the
  function, so an on-by-default advertised feature was entirely absent on
  the default engine.
- **The pause-vernacular spacebar gesture (item5-c)** and the per-app
  "Never learn from this app" gate (item5-x1) are the two pieces of this
  area that do NOT depend on item5-a's learning engine to be real — both
  are gates/toggles over state that already exists (`_offApps`,
  `AppPrivacyRules`), not new learning — and are wired as of this pass.

The practical rule for anyone reading this file after a native-engine
change: "ported" only means the Kotlin function exists and passes its unit
test against the JS behaviour. Whether anything on the native input path
actually CALLS it is a separate, must-verify-by-grep question — this
section's own history (§13.1) is exactly the kind of bug that assuming
otherwise produces.

---

## 14. Model catalogue coverflow (task #18)

Nooz (`mbaliga/nooz`, a sibling repo/org — recon done against a local
checkout at `/workspace/mbaliga/nooz`) publishes `ai-catalogue/models.json`,
a hand-curated, periodically-updated list of downloadable open-source AI
models with real, individually-verified download mirrors. This task wires
that catalogue into Clackpad's Settings "AI" section as a horizontally
scrolling, coverflow-style row of tiles under a new "One-Click Models"
header, above the pre-existing (unchanged) manual "Model URL (.task)" +
"Download model" / "Import a .task file…" controls.

### 14.1 What got bundled, and why nothing is fetched at runtime

`clackpad/app/src/main/assets/models_catalogue.json` is a byte-for-byte
copy of Nooz's `ai-catalogue/models.json` (schema, `_note`, and all 22
`models` entries untouched), plus four Clackpad-added, `_`-prefixed
provenance fields (`_clackpadSource`, `_clackpadFetchedAt`,
`_clackpadRefreshNote`, `_clackpadUsageNote`) — the same underscore
convention Nooz's own schema uses for its CI-internal `_lastProbeStatus`
field, so a consumer of the raw JSON knows at a glance which fields are
opaque metadata rather than part of the documented catalogue contract.

This is a **bundled, offline snapshot**, not a live fetch, and that is a
hard requirement, not a preference: Clackpad's own "no new network egress"
rule and Nooz's own `ai-catalogue/README.md` "Consumer contract" (a
catalogue refresh must be an explicit, human-reviewed action, never
automatic/background) point at the same answer. `scripts/refresh_model_
catalogue.sh <path-to-local-nooz-checkout>` is the one supported way to pull
a newer snapshot — a human runs it by hand, reviews the diff, and commits
it; it is not wired into Gradle, CI, or the app itself in any way. No new
file in this task appears in `scripts/audit_network_calls.sh`'s allowlist,
because none of them open a network connection — `ModelCatalogue.kt` only
ever does `ctx.assets.open(...)`, a local-file read.

### 14.2 What Clackpad actually shows as tiles (the filter, and why)

`ModelCatalogue.loadTiles()` reads the bundled JSON and keeps only entries
where:

- **`kind == "LLM_GGUF"`.** Clackpad's local-model feature is text
  rewrite/complete only. Nooz's catalogue also lists `SD_IMAGE` (Stable
  Diffusion checkpoints) and `TTS_ONNX` (Kokoro text-to-speech) entries —
  both are real, useful models for Nooz's own apps, but irrelevant to
  anything Clackpad does; showing them in a picker for AI text tools would
  only confuse, not help.
- **`policySafe == true`.** Nooz's catalogue pairs most official/licensed
  releases with an "abliterated" (uncensored community remix) sibling.
  `policySafe` is, per Nooz's own README, "the closest thing to a license
  signal" in the schema. Clackpad's one-click picker defaults to the safe
  half only — nothing elsewhere in the AI section asks the user to opt into
  that distinction, so a picker that's supposed to be a safe, one-tap
  default shouldn't quietly offer both side by side.
- **`downloadUrl != null`.** Two entries (`qwen3-4b-instruct-q4`,
  `gemma3-4b-q4`) are intentionally left without a verified mirror by
  Nooz's own honesty rules (never guess a URL). Nothing to download, so no
  tile.

At the time this was written, that leaves **7 tiles**: the official
Qwen2.5-1.5B/3B/7B, Gemma-3-4B, Llama-3.1-8B, Qwen3-14B, and Phi-4-14B
instruct releases.

### 14.3 The format mismatch, and what "usable by Clackpad yet" means

This is the central honesty problem this task exists to solve rather than
paper over. Clackpad's `LocalModelAi` wraps **MediaPipe LLM Inference**
(`com.google.mediapipe:tasks-genai`), which loads a **`.task` bundle** —
tokenizer plus converted weights, produced by MediaPipe's own conversion
tooling. Every entry in Nooz's `ai-catalogue` today is a **raw `.gguf`**
file, meant for **llama.cpp** (the runtime Nooz's own `core/inference`
module runs via a JNI binding). These are not interchangeable: pointing
`LlmInference.createFromOptions` at a `.gguf` file does not work. Clackpad
does not have a llama.cpp runtime, and this task deliberately does not add
one — "no new deps without strong justification" and "the tiles feed the
existing path" are both explicit hard constraints on this work.

Rather than let a tile's Download button silently produce an unusable file
(a successful `DownloadManager` job followed by a model that will never
load), every tile computes real per-entry format compatibility:

```
ModelCatalogue.Entry.taskCompatible
  = (hfFile ?: downloadUrl ?: "").substringBefore('?').substringBefore('#')
      .endsWith(".task", ignoreCase = true)
```

This is a genuine file-extension check on the entry's own data, not a
hardcoded `false` — `ModelCatalogueTest.kt` exercises it directly. Today it
evaluates `false` for all 7 tiles (they're all `.gguf`), so every tile
honestly shows **"Not usable by Clackpad yet"** with a "Why not?" button
that opens a short explanation (the format mismatch, in plain language,
plus the entry's `hfRepo`/Nooz's own `note` for provenance) instead of a
Download button. Tapping "Download" never appears as an option for an
incompatible entry — there is no path in this UI that starts a doomed
download.

The size / minimum-RAM / fit-verdict numbers are still computed and shown
on an incompatible tile (useful context — "here's what it would take if it
worked"), but the verdict badge itself is replaced by the incompatibility
notice, since that's the actually-blocking fact.

**If Nooz's catalogue is ever refreshed with a genuine `.task`-format
entry**, `refresh_model_catalogue.sh` picks it up as plain data and
`taskCompatible` starts evaluating `true` for that entry automatically —
no code change needed. That entry would then show a real Download button,
go through `confirmAndDownload()` → the exact same `SettingsActivity.
downloadModel()`/`pollModelDownload()` the pre-existing manual "Model URL"
flow already uses (same `NetworkAudit`/`NetworkIndicator` wiring, same
`DownloadManager` job, same `scripts/audit_network_calls.sh` allowlist
entry — nothing new), and on success would persist `localmodel_catalogue_id`
+ flip `localmodel_enabled = true` so `HorizKeebService.aiRewrite`/
`aiComplete`'s existing routing picks it up immediately. **This path is
implemented and exercised by the unit tests around its pure pieces, but —
because no real catalogue entry qualifies today — the end-to-end
download/enable flow itself has never been run against a real network
download.** See `docs/MANUAL_TEST_CHECKLIST.md` for how to verify it by
hand (temporarily editing the bundled JSON's `hfFile` extension for a small
entry) rather than claiming it works from code review alone.

### 14.4 Fit-verdict thresholds — provenance, stated plainly

`ModelFitVerdict.kt` (zero Android imports, JVM-unit-tested in
`ModelFitVerdictTest.kt`) computes a three-state verdict — **fits
comfortably / tight / won't fit** — from a model's `sizeBytes`, the
device's total RAM, and free storage:

- **Storage is an absolute gate, checked first**: `availableStorageBytes -
  sizeBytes >= 500 MB` (a fixed safety margin). If a model can't even be
  downloaded and kept with headroom to spare, the verdict is `WONT_FIT`
  regardless of RAM. **This 500 MB margin is borrowed verbatim from Nooz's
  own `StorageBudget.canDownload` default** (`core/inference/.../
  ModelManager.kt`) — real, shipped prior art to borrow from.
- **RAM is then checked against an estimated minimum**: `estimateMinRam =
  ceil(sizeBytes * 1.2) + 512 MB`. **These three numbers — the 1.2×
  multiplier, the 512 MB flat overhead, and the 1.5× "comfortable" factor
  below — are Clackpad's own estimate, NOT borrowed from Nooz.** This is
  stated explicitly because Nooz's own recon was explicit that no RAM check
  exists anywhere in its codebase (grepped `LocalLlamaProvider.kt` too,
  nothing) and there is no `ram` field in its `models.json` schema — there
  was nothing to borrow. The reasoning behind each number:
  - `1.2×`: a Q4-quantized GGUF's weights load into RAM at roughly 1:1 with
    their on-disk size; llama.cpp-style inference then needs headroom on
    top for the KV cache, activation buffers, and the loader itself, which
    community reports for 4-bit quants commonly put at 15–30% over the raw
    file size. 1.2× is the middle of that range, not the optimistic end.
  - `512 MB`: a flat allowance for the OS + this app's own baseline
    footprint, present whether or not a model is loaded.
  - `1.5×` (of the estimated minimum) is the "comfortably" line — enough
    slack that background apps/the OS aren't fighting the model for memory
    and risking an OOM kill.
  These are deliberately round and deliberately rounded **up** — the
  design bias throughout is "never claim something fits when it might
  not," matching this task's own framing that an honest "won't fit" beats
  an optimistic guess that fails on-device.
- `totalRamBytes >= comfortableAt` → **FITS_COMFORTABLY**;
  `totalRamBytes >= minRam` → **TIGHT**; otherwise **WONT_FIT**.

Real device numbers come from `ActivityManager.MemoryInfo.totalMem` and
`StatFs(getExternalFilesDir(null)).availableBytes` — both read fresh each
time the "ai" section (re)renders, in `SettingsActivity.
deviceTotalRamBytes()`/`deviceAvailableStorageBytes()`. Neither is a
network call, and neither reads across app boundaries.

### 14.5 One-click flow, single-model-slot constraint

Clackpad's `LocalModelAi` has always stored exactly one local model at a
fixed path (`getExternalFilesDir(null)/models/local.task`) — this task does
not add multi-model storage (that would be a genuinely new subsystem, out
of scope). Tapping "Download" on a tile therefore **replaces** whatever
local model was previously downloaded, exactly like the pre-existing
"Re-download model" button already did; the confirm dialog says so
explicitly, alongside the download size and a note that it uses whatever
connection (Wi-Fi or mobile data/roaming) is currently active, matching the
pre-existing manual flow's own `setAllowedOverMetered(true)`/
`setAllowedOverRoaming(true)` behavior (unchanged).

`SettingsActivity.downloadModel()` gained one new, optional,
backward-compatible parameter: `onSuccess: (() -> Unit)? = null`. The
pre-existing manual "Model URL (.task)" button omits it (unchanged
behavior: the user must still flip "Use my downloaded model" themselves
after a manual download). The coverflow's `confirmAndDownload()` passes a
callback that persists which catalogue entry was chosen
(`localmodel_catalogue_id` pref) and flips `localmodel_enabled = true` on
success, so `HorizKeebService.aiRewrite`/`aiComplete`'s existing routing
(`RemoteAi` → `LocalModelAi` → `AiEngine`) picks up the new model
immediately — no bridge changes, no new routing logic, the existing
precedence order is untouched.

**Cancel** reuses the same `currentDownloadId`/`currentDownloadCatalogueId`
fields the poll loop already tracks: clearing `currentDownloadId` is itself
the cancel signal — `pollModelDownload()`'s existing "give up" guard was
extended from `currentSection != "ai" || !statusTv.isAttachedToWindow` to
also check `currentDownloadId != id`, so the next poll tick (≤800ms later)
notices the mismatch, stops the network indicator via the existing
`onDone`/`stopIndicatorOnce` mechanism, and stops rescheduling itself — no
new polling loop, no risk of polling a removed `DownloadManager` job
forever. **Delete** reuses the exact same logic the pre-existing "Delete
model" button already had (`LocalModelAi.reset()` + delete the model file +
clear `localmodel_enabled`), now also clearing `localmodel_catalogue_id`.

### 14.6 Coverflow UI — native views, no library

`SettingsActivity.buildModelCoverflow()` is a `HorizontalScrollView` around
a horizontal `LinearLayout` of fixed-size tile views — no new dependency, no
`RecyclerView`, no `ViewPager2`, matching this file's own existing
"programmatic views only" convention. A `View.OnScrollChangeListener`
(API 23+, `minSdk` is 28 so always available) recomputes each tile's
scale/alpha by distance from the scroll view's current center on every
scroll tick, and — debounced 140ms after the last scroll event — animates
`smoothScrollTo` the nearest tile's center, giving the "centered tile
scaled up, side tiles smaller/dimmed, snaps into place" coverflow look with
nothing beyond stock `View` APIs.

Every tile is directly tappable **at any scroll position** — the whole card
has a single `OnClickListener` that dispatches to the right action for its
current state (confirm-download / cancel / delete / "why not usable"
info), so nothing requires a swipe-to-center gesture first; per task
requirement #5, this satisfies "must also work with plain taps." Each tile
is `isFocusable = true` with a single `contentDescription` in a fixed
"name, size, state. Double-tap for details." shape (`tileContentDescription
()`), covering the accessibility requirement without introducing a new
role/label convention beyond what `FloatChromeView.kt`/
`FallbackKeyboardView.kt` already establish elsewhere in this codebase.

### 14.7 What's unit-tested vs. what's device-only

`ModelFitVerdict.kt` is entirely free of Android imports by design — every
threshold, edge case (exact boundary values, storage-as-absolute-gate,
zero-size input), and the human-readable byte formatter are covered by
plain JUnit4 tests in `ModelFitVerdictTest.kt`, runnable with `./gradlew
testPlayDebugUnitTest` (or `testFossDebugUnitTest` — both flavors run the
identical shared-source test; either is representative) and no emulator.
**Post-review note:** this section originally said `./gradlew
testDebugUnitTest`, which was correct when written but became ambiguous
once §15's `store` flavor dimension (`play`/`foss`) landed — Gradle's
variant-aware task naming now requires a flavor-qualified task name and
fails outright on the old bare one (`Task 'testDebugUnitTest' is ambiguous
… Candidates are: 'testFossDebugUnitTest', 'testPlayDebugUnitTest'`).
`ModelCatalogue.isTaskCompatible()` —
the other genuinely pure piece of this task's logic — is covered the same
way in `ModelCatalogueTest.kt`. `ModelCatalogue.parseTiles()`/`loadTiles()`
themselves are NOT unit-tested: they parse `org.json`, which is a
stub-that-throws class on this project's plain-JVM test classpath (no
Robolectric in this project, and adding it purely to test a small JSON
filter wasn't judged worth a new test-only framework dependency) — that
parse/filter path is exercised by the app actually running instead. The
coverflow's scroll/scale/snap mechanics, the confirm/cancel/delete dialogs,
and — because no real catalogue entry is `taskCompatible` today — the
actual end-to-end download flow triggered from a tile, are all device-only
and unverified by any automated test; see `docs/MANUAL_TEST_CHECKLIST.md`.

## 15. Store flavors — `play` + `foss` (F-Droid)

A `store` flavor dimension (`app/build.gradle.kts`) splits the app into two
build variants, orthogonal to the existing `debug`/`release` build-type axis:
`playDebug`, `playRelease`, `fossDebug`, `fossRelease`. `applicationId` stays
`com.clackpad.ime` for **both** — no suffix. F-Droid's own convention is to
ship under the same id as the "real" app; update-in-place over an existing
`play` install was explicitly out of scope for this split, so nothing forces
a suffix either way.

- **`play`** — today's behavior, byte-for-byte unchanged. Play Billing +
  ML Kit GenAI (Rewriting/Proofreading via AICore/Gemini Nano) + ML Kit
  Smart Reply + ML Kit Digital Ink, exactly as before. Verified: `git diff`
  on every file moved into `app/src/play/` is comment-only plus one new
  compile-time constant (`BillingManager.STORE_BILLING_SUPPORTED = true`);
  no runtime logic changed.
- **`foss`** — for F-Droid and other non-Play stores. Drops every dependency
  that is either nonfree or requires Play services at compile time, and the
  one manifest permission tied to it.

### 15.1 Why this split, not a runtime flag

Play Billing and ML Kit's GenAI/Smart Reply/Digital Ink SDKs are
Google-proprietary and (billing, digital ink) require live Play services to
do anything at all. F-Droid's inclusion policy forbids shipping nonfree code
in the APK it builds and signs, regardless of whether that code path is ever
exercised at runtime — a compile-time `if (isFoss)` guard around the same
`com.android.billingclient`/`com.google.mlkit:*` dependencies would still
fail F-Droid's build recipe. The only clean fix is a source-set split that
removes the dependencies from `foss`'s classpath entirely, which is what the
`store` flavor dimension does.

### 15.2 The verdict table

Recon classified every Play/ML-Kit-adjacent dependency and call site before
any code moved, specifically to separate "actually needs source-splitting"
from "already degrades gracefully and doesn't need touching":

| Dependency / Component | Verdict | Why |
|---|---|---|
| `androidx.core:core-ktx` | keep in both | Pure AndroidX, no Play tie |
| `dev.rikka.shizuku:api` / `:provider` (+ `ShizukuMouseController`/`ShizukuInputService`) | keep in both | Not Play/Google — a separate optional root/shell helper app; F-Droid itself ships Shizuku |
| `com.google.mlkit:smart-reply` | **drop in `foss`** | Pulls Firebase `datatransport`/GMS-adjacent components; F-Droid's anti-nonfree/anti-tracking policy disallows Google proprietary SDKs regardless of on-device-only behavior |
| `com.google.mlkit:digital-ink-recognition` | **drop in `foss`** | Model download hard-requires Play services' `RemoteModelManager`; already gracefully unusable without Play, so dropping it changes nothing functionally for a Play-less user — just removes dead weight + the nonfree dep |
| `com.google.mlkit:genai-rewriting` / `genai-proofreading` | **drop in `foss`** | Requires AICore (`com.google.android.apps.aicore.service.BIND_SERVICE`), Google proprietary, flagship-only anyway; already fails soft when absent |
| `com.google.guava:guava` | **drop in `foss`** | Only pulled in for ML Kit GenAI's `ListenableFuture` callback API in the `play`-only `AiEngine.kt`; MediaPipe's `LlmInference` API (`LocalModelAi.kt`) doesn't need it, and nothing else in the tree touches Guava — confirmed by grep before moving it |
| `com.android.billingclient:billing-ktx` | **drop in `foss`** | F-Droid forbids Play Billing outright (nonfree, requires Play Store) |
| `com.google.mediapipe:tasks-genai` | keep in both | No Play/Google service dependency; pure on-device native inference over a user-downloaded file via the existing audited download path |
| `com.android.vending.BILLING` permission | **flavor manifest overlay** | `app/src/play/AndroidManifest.xml` adds it back for `play` only; `foss` merges nothing extra |
| AICore `BIND_SERVICE` + `<queries>` package, `com.google.android.gms.version` meta-data, `ProxyBillingActivity`/`GoogleApiActivity` | **removed automatically in `foss`** | Transitively injected by the ML Kit/billing deps above; disappear once those deps leave the `foss` dependency graph — no manual manifest surgery needed, verified against the merged manifest (below) |
| `SettingsActivity.buildProSection()`'s unlock button | **flavor-source-split via a flag, not a duplicated file** | See §15.3 |
| `NetworkAudit`, `NetworkIndicator`, `RemoteAi` (BYO-AI), `LocalModelAi`'s `.task` model download | keep in both, unmodified | Flavor-neutral; the one egress path that must stay identical across flavors per this repo's "no new network egress" rule |
| Everything in `keyboard.html` / `HorizKeebService.kt` (typing core, Your Vernacular, glide, floating mode, etc.) | keep in both, unmodified | No Play/billing/ML-Kit dependency at all — purely local JS/Kotlin logic |

**Net finding, unchanged from recon**: runtime degradation without Play
services was already solid everywhere except the billing "Pro will be
purchasable once the app is live on Play. Hang tight!" toast, which is
actively wrong messaging for a flavor that will never be on Play (see
§15.3). The real problem for a `foss` flavor was never runtime crashes — it
is F-Droid's build-time ban on nonfree/tracking deps.

### 15.3 Three same-surface stub pairs, zero shared-code call-site changes

`BillingManager.kt`, `AiEngine.kt`, and `InkRecognizer.kt` moved from
`src/main/kotlin/` to `src/play/kotlin/` unchanged (comment-only diff, see
§15). Each gets a `src/foss/kotlin/` sibling with the **exact same public
surface** — same class/object name, same method signatures — so
`SettingsActivity.kt` and `HorizKeebService.kt` (shared `src/main`, used by
both flavors) needed **zero changes to any AI/billing/ink call site**:

- **`BillingManager`** (`foss`): constructor is a no-op besides storing
  nothing; `priceText` is always `null`; `start()`/`queryOwned()`/`end()` are
  no-ops; `launchPurchase()` always returns `false`. A new companion
  constant, `STORE_BILLING_SUPPORTED` (`true` in `play`, `false` in `foss`),
  is the ONE new thing shared code branches on.
- **`AiEngine`** (`foss`): `isSupported()`/`checkSupport()` always report
  `false`; `rewrite()`/`proofread()` always call `onError("model
  unavailable on this device")` — the identical message `play`'s real
  `ensureReady()` already uses for its own `onUnavailable` path, so the UI
  can't tell the difference; `smartReply()` always returns `emptyList()`.
- **`InkRecognizer`** (`foss`): `recognize()` always calls `onError()`.

`SettingsActivity.buildProSection()` is the one place that needed an actual
UI branch (not just a stub swallowing a call), because leaving the real
`play` copy verbatim would show a button that promises a purchase this store
can never fulfil. It now reads:

```kotlin
if (pro) { /* unchanged: thank-you state, from a truthy pro_unlocked flag
              on EITHER flavor — this branch runs before the check below,
              so a restored backup's flag is honored on foss too */ }
if (!BillingManager.STORE_BILLING_SUPPORTED) {
    // foss: disabled button, "Pro unlock — coming soon on this store",
    // no billing?.priceText read at all (no price fetch), no Restore link
    return
}
// play: unchanged — live price, launchPurchase, Restore
```

`pro_unlocked` itself needed no new handling: it was already a plain
SharedPreferences boolean the keyboard honors wherever it's true (chin
watermark, Pro extras), and it is already excluded from backup export/import
portability by `NON_PORTABLE_PREFS` (§7.4) — restoring a backup onto `foss`
with `pro_unlocked=true` in it just keeps working, since nothing in this
split touches how that flag is *read*, only how (`play`) or whether
(`foss`) it can be *set true by a purchase*.

### 15.4 F-Droid-clean, honestly

Even after dropping the four ML Kit artifacts and Guava, this flavor is
**not independently audited against F-Droid's full inclusion criteria** —
that recon covered the dependencies this repo controls directly (Play
Billing, ML Kit, the manifest permission they pull in) but did not walk
`dev.rikka.shizuku:*` or MediaPipe's own transitive dependency trees for
nonfree/tracking sub-components. Both are kept in `foss` because they carry
no Play/Google service tie (§15.2), which is the specific, narrow claim this
split verifies — not a blanket "this passes F-Droid RFP review" claim.
Anyone submitting `foss` to F-Droid should run its own dependency scan
before submission.

### 15.5 Verification performed

- `./gradlew assemblePlayDebug` and `./gradlew assembleFossDebug` both end
  `BUILD SUCCESSFUL`.
- Merged-manifest diff, `app/build/intermediates/merged_manifest/{play,foss}
  Debug/.../AndroidManifest.xml`: `com.android.vending.BILLING`,
  `com.google.android.apps.aicore.service.BIND_SERVICE`, the AICore
  `<queries>` package, and `com.google.android.gms.version` are present in
  `playDebug`'s merged manifest and **absent** from `fossDebug`'s.
  `applicationId` (`com.clackpad.ime.debug` for the debug build type) is
  identical between the two.
- `npm test` stays green on both flavors (this split touches no
  `keyboard.html`/JS logic at all — the JS test harness doesn't know
  flavors exist).
- Device-only verification (Pro section's disabled state, AI degradation
  states, no crash on a restored `pro_unlocked=true` backup) is unverified
  by this agent — see `docs/MANUAL_TEST_CHECKLIST.md`.

## 16. Local GGUF inference — the llama.cpp port, and the `.task` catalogue addition

Closes the gap §14 left open: every model-catalogue tile said "Not usable by
Clackpad yet" because the catalogue is (almost entirely) `.gguf` and Clackpad
had no runtime that could load one. This section adds that runtime, plus one
hand-curated `.task` entry, plus a per-tile format badge and license
disclosure. Scope was explicitly approved by the owner after seeing REAL
measured numbers (a live native compile, and a direct HTTP verification of
every `.task` candidate's license/access gating) rather than estimates —
both are recorded below because they turned out to matter.

### 16.1 Port strategy: compile from source, not bundle a prebuilt `.so`

The recon question that decided everything: does llama.cpp ship a prebuilt
Android artifact Clackpad could just depend on? No. Nooz — a sibling app in
the same owner's constellation, `core/inference/` — doesn't bundle one
either: it fetches llama.cpp's actual C/C++ source at a pinned commit via
CMake's `FetchContent` and compiles it as part of its own native build. That
is real, non-trivial native compilation, not a Maven dependency, so this
port mirrors Nooz's structure exactly rather than inventing a different one:
a new, isolated Gradle module (`:llama-native`, mirroring Nooz's
`:core:inference` isolation), its own `externalNativeBuild`/CMake block, and
a small JNI bridge (`clackpad_llama_jni.cpp`, ported line-for-line in
substance from Nooz's `nooz_llama_jni.cpp`, itself adapted from llama.cpp's
own maintained Android reference sample).

**This was verified with a real, complete compile in this repo's own build
environment before being wired into `:app` at all** — not assumed to work
because Nooz's copy works. Two builds, in order:
1. A standalone `cmake --build` (outside Gradle entirely) against llama.cpp's
   exact pinned commit (`360e1349f0009c5ad99d21e3c4546b707addc68a`) with
   Nooz's exact CMake flags, to prove the toolchain (NDK 27.2.12479018,
   CMake 3.22.1 — neither was installed in this environment before this
   task; both installed via `sdkmanager` at the exact versions Nooz pins)
   can actually produce `libllama.so`/`libggml*.so` for arm64-v8a here.
   Succeeded in ~93s.
2. The real `:llama-native:assembleDebug` / `./gradlew assemblePlayDebug
   assembleFossDebug` — the actual Gradle-driven build, which failed once
   (see §16.3) before succeeding for real.

### 16.2 Why `:llama-native` is arm64-v8a only, and what that means

Nooz's own module restricts to `arm64-v8a` (`ndk { abiFilters +=
listOf("arm64-v8a") }`) and has never built for `armeabi-v7a`. This port
keeps that restriction — an armeabi-v7a attempt would be genuinely untested
territory for this exact CMake/JNI setup, not a known-good port, and the
owner explicitly chose "skip 32-bit" over spending build time on an unproven
path when asked directly.

Consequence, made explicit rather than left to be discovered as a bug:
`:llama-native`'s own `build.gradle.kts` sets `ndk.abiFilters =
[arm64-v8a]`, deliberately narrower than `:app`'s own `[arm64-v8a,
armeabi-v7a]`. On an armeabi-v7a-only device, `:llama-native`'s AAR
contributes NO `.so` for that ABI at all — `System.loadLibrary("clackpad-
llama")` throws `UnsatisfiedLinkError`, which `LlamaCppEngine.ensureBackend()`
catches and memoizes as `nativeLibAvailable = false` (never retried — a
missing native lib is a per-process fact, not transient). `LocalGgufAi
.deviceAbiSupported()` is the cheap, UI-time equivalent check
(`Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }`) used BEFORE ever offering
a GGUF tile as downloadable, so a 32-bit device sees an honest "Not usable on
this device" (`SettingsActivity.showIncompatibleInfoDialog`), not a download
that would sit on disk unable to run.

### 16.3 Real bug found and fixed: `:app` had no pinned `ndkVersion`

The first full `assemblePlayDebug`/`assembleFossDebug` run succeeded, but
Gradle logged: `Unable to strip the following libraries, packaging them as
they are: libclackpad-llama.so, libggml-base.so, libggml-cpu.so, libggml.so,
libllama-common.so, libllama.so.` — meaning the new libraries shipped
UNSTRIPPED (debug symbols intact), at roughly 129 MB combined instead of the
expected few MB.

Before assuming this was specific to the new module, it was checked against
a clean baseline (`git stash`, rebuild `:app:assemblePlayDebug` alone): the
SAME warning already fired for libraries that predate this task entirely —
`libdigitalink.so`, `liblanguage_id_l2c_jni.so`,
`libllm_inference_engine_jni.so`, `libpredictor_jni.so` (all pre-existing
MediaPipe/ML Kit native libraries). **This was a pre-existing bug in
Clackpad's build, not something this task introduced** — `:app`'s own
`android {}` block had no `ndkVersion` pinned, so AGP's native-lib-stripping
step (a separate concern from `:llama-native`'s own `externalNativeBuild`,
which WAS correctly pinned) silently resolved a different, apparently
incompatible NDK for stripping duty, and fell back to packaging every merged
`.so` — including MediaPipe's own, on every build before this one —
unstripped.

Fix: pin `ndkVersion = "27.2.12479018"` in `:app`'s own `android {}` block,
matching `:llama-native`'s pin. Confirmed against the baseline first (the
pre-existing MediaPipe libraries strip cleanly too, independent of anything
GGUF-related), then against the full build with `:llama-native` restored.
**Net effect: every future debug APK — not just the ones with GGUF
support — should be smaller than every one built before this fix**, since
the pre-existing MediaPipe/ML Kit libraries were shipping with debug symbols
this whole time. This is a real, verified side benefit, not a guess — see
the before/after sizes below.

### 16.4 Real, measured size numbers (not estimates)

With stripping fixed, the actual compressed contribution of every
llama.cpp-related library, arm64-v8a only, measured directly from the built
APKs (`unzip`/`zipfile` inspection, not a claim):

| Library | Size (stripped) |
|---|---|
| `libclackpad-llama.so` (the JNI bridge itself) | 0.05 MB |
| `libggml.so` | 0.12 MB |
| `libggml-cpu.so` | 0.77 MB |
| `libggml-base.so` | 1.11 MB |
| `libllama.so` | 3.42 MB |
| `libllama-common.so` | 4.23 MB |
| **Total** | **≈9.7 MB** |

This is HIGHER than an earlier standalone-CMake-probe estimate of ~5.4 MB
that was reported mid-task — that probe only built the `llama`/`ggml`
CMake targets directly and missed that `llama-common` (chat templates,
sampler, tokenizer helpers) links as its OWN separate shared library under
`BUILD_SHARED_LIBS=ON`, not folded into `libllama.so`. The number above is
from the real, complete `:app` package step and is the one that matters.

Full APK totals, same build, both flavors (also smaller than before, per
§16.3's stripping fix):
- `play` debug: 68.5 MB total
- `foss` debug: 40.3 MB total (no ML Kit/Play Billing — see §15)

### 16.5 The `.task` catalogue entry: why there's exactly one

Every official Google/`litert-community` Gemma `.task` release was checked
with a DIRECT, unauthenticated HTTP request (`curl -sSIL`, not a page-text
summary) against its `resolve/main/...` download URL. Every single one
returned `401 Unauthorized` — confirmed, not inferred, on
`litert-community/Gemma3-1B-IT`'s `gemma3-1b-it-int4.task`. Hugging Face
gates every official Gemma repo behind a login + license click-through; a
plain `DownloadManager` request (which is how Clackpad's existing
`downloadModel()` works, and always has) cannot pass that gate. This
matches the exact failure mode the owner flagged up front for Kaggle-hosted
models — same problem, different host.

The ONE real, verified, ungated `.task` file found (same direct-HTTP-status
method, confirmed `200` redirecting to an unauthenticated signed CDN URL):
`lukauux/functiongemma-flutter-task`'s `functiongemma-flutter_q8_ekv1024
.task` (297,795,584 bytes) — a third-party community MediaPipe conversion of
Google's `functiongemma-270m-it`. It is a small **function-calling** model,
not a general chat/rewrite model; the catalogue's `note` field and
`SettingsActivity`'s confirm-download dialog both say so explicitly rather
than overselling it. Still under the Gemma Terms of Use (a third-party
conversion doesn't change the underlying model's license), which
`ModelCatalogue.Entry.license` carries and both the tile card AND the
confirm-download dialog surface distinctly — not buried, per the owner's
explicit condition for shipping it at all.

A second mirror of the identical file (`sasha-denisov/functiongemma-flutter-
gemma-demo`) was found and NOT used: its page carried no license statement
at all, a strictly worse provenance than the one that does, for the exact
same bytes.

### 16.6 `ModelCatalogue.kt`'s format model

`Entry.taskCompatible` (a `.task`-only boolean) is gone — replaced with
`Entry.format: Format` (`GGUF | TASK | UNKNOWN`, pure filename-extension
logic, `formatOf()`) and `Entry.runtimeSupported` (format is known at all).
`runtimeSupported` is intentionally NOT the same as "usable on THIS device"
— a GGUF entry can be `runtimeSupported == true` and still fail
`SettingsActivity.entryUsableHere()` on an armeabi-v7a device (§16.2). Kept
as two separate checks deliberately: one is a portable fact about the file
(testable on the plain JVM, see `ModelCatalogueTest.kt`), the other needs
`Build.SUPPORTED_ABIS` and has no business in a pure/testable class.

`parseTiles()`'s filter widened from `kind == "LLM_GGUF"` to `kind ==
"LLM_GGUF" || kind == "LLM_TASK"` — `LLM_TASK` is this catalogue's own
addition, not one of Nooz's `kind` values, since Nooz's own catalogue has no
`.task` entries to draw from.

Every `LLM_GGUF`/`LLM_TASK` entry also gained a `license` field, absent from
Nooz's original schema. For the 17 pre-existing GGUF entries this is a
FAMILY-LEVEL attribution (Qwen → Apache 2.0, Phi → MIT, Llama 3 → Llama 3
Community License, Gemma → Gemma Terms of Use) — well-established, publicly
documented facts about each model family's own release, NOT independently
re-verified per-file this pass the way the one `.task` entry's URL/gating
was. Worth a real per-file check before this list grows much further or
before any entry's license materially changes what Clackpad's UI or Play/
F-Droid store listings claim.

### 16.7 Routing: two runtimes, one active model at a time

`LocalGgufAi.kt` (new) mirrors `LocalModelAi.kt`'s exact public shape
(`modelFile`/`isDownloaded`/`enabled`/`rewrite`/`complete`/`reset`) so
`HorizKeebService`'s AI dispatch never needs to know two runtimes exist —
`localModelEnabled()`/`localModelRewrite()`/`localModelComplete()` (new,
`HorizKeebService.kt`) are the single dispatch point, picking whichever
runtime's file is actually present.

"Clackpad keeps one local model at a time" (the coverflow's own pre-existing
confirm-dialog copy) now holds across BOTH formats by construction:
`LocalModelAi.modelFile()` is `models/local.task`, `LocalGgufAi.modelFile()`
is `models/local.gguf` — different fixed paths — and
`SettingsActivity.downloadModel()` deletes whichever format ISN'T the one
about to be fetched before starting a new download. `deleteActiveModel()`
resets/deletes both regardless of which is present (a delete on a
non-existent file is a silent no-op).

### 16.8 Not a coroutine port

Nooz's `LlamaCppEngine` confines every native call to a
`kotlinx.coroutines` single-thread dispatcher and exposes a `suspend fun`.
Clackpad has ZERO coroutines dependency anywhere — every other on-device AI
call (`LocalModelAi`, `AiEngine`) already uses a raw background `Thread`/
callback shape. This port's `LlamaCppEngine.kt` (in `:llama-native`) uses a
plain single-thread `java.util.concurrent.ExecutorService` instead — the
identical "exactly one thread ever touches the native globals" guarantee
llama.cpp's C state needs, without adding a build dependency for one file.
Deliberate deviation from the source it was ported from, not an oversight.

### 16.9 `logging.h`'s API-30 fix (the second real build failure)

The first real `:llama-native:assembleDebug` failed to compile at all:
`'__android_log_is_loggable' is unavailable: introduced in Android 30`.
Nooz's own module sets `minSdk = 31` and never hits this. `:llama-native`
cannot: a library module's `minSdk` cannot exceed the consuming `:app`
module's (28, chosen to cover the RedMagic 11 Pro — see `:app`'s own
comment), and raising the WHOLE APP's floor from 28 to 30/31 just to keep
one logging micro-optimization would exclude every pre-Android-12 device
from installing Clackpad at all — a wildly disproportionate cost. Fixed
with a compile-time guard (`#if __ANDROID_API__ >= 30`) that always attempts
the log below API 30 rather than pre-filtering by loggability; logcat's own
buffer-priority filtering still governs what's actually visible either way,
so the only real cost is formatting a string that gets filtered — negligible
for these call sites (model load, decode errors; never the per-token
generation loop, which never calls `LOGv`/`LOGd`).

### 16.10 What's still unverified

This environment has no Android device or emulator. Everything above was
verified as far as "does it compile, link, and package correctly" — nothing
here verifies that a downloaded GGUF model actually LOADS and GENERATES
correct text on a real device. See `docs/MANUAL_TEST_CHECKLIST.md`'s new
section for exactly what a human needs to check before this is more than
"builds successfully."

### 16.11 Also evaluated and deliberately not built

- **armeabi-v7a GGUF support** — see §16.2. Not attempted; genuinely
  untested territory, not a small extension.
- **A second/third `.task` catalogue entry** — the license-gating problem
  (§16.5) is systemic to how Google distributes Gemma `.task` bundles, not
  specific to any one model; finding more would mean more of the same
  narrow, function-calling-model third-party-mirror search, not obviously
  worth the time for this pass. A future pass could look at non-Gemma
  architectures MediaPipe's own docs mention supporting (Falcon, StableLM)
  if any ship pre-converted `.task` bundles anywhere ungated.
- **Per-file re-verification of the 17 existing GGUF entries' family-level
  license attributions** — see §16.6's honesty note.

## 17. Tools Panel — rules the round-20 fixes settled

**17.1 "More options" (the `tools` token) opens a tab the nav lists.** The panel's nav deliberately has
no entry for a tab the user's Trackpad Row already has a button for (`NativeToolsPanel.allTabs`, portrait
only; the landscape column lists everything). The service remembers the last tab opened WITH the nav
(`lastMoreOptionsTab`; a tab opened from its own row button — row mode, no nav — is never remembered) and
asks `NativeToolsPanel.resolveNavTab(last)`: the remembered tab if the nav still lists it (a sub-view such
as the sticker editor counts as its parent), else Clipboard if listed, else the first tab of the nav as
drawn (on `hfixed`, the user's first pick). `HorizKeebService.openToolsTab` is the one place the panel is
opened from: it never opens a tab the nav cannot show; the Float long-press and the Macros badge are
"deep links" (`openToolsTabFromDeepLink`) — row mode if the row has that button, otherwise the nav gains an
entry for the tab (`open(..., pinInNav = true)`) until the panel closes. `ToolsTabEnv.switchTab` keeps the
mode the panel is in and never lands on an unlisted tab. An in-tab search returns to the tab it started
from (`toolsTabBeforeSearch`), row mode included.

**17.2 A vector drawable drawn twice per frame with two alphas draws both with the last one on a phone.**
`VectorDrawable` alpha lives in a native tree all copies of a resource share, and a hardware canvas reads
it when the frame is rendered, not when the draw is recorded. Software canvases (every Robolectric render)
apply it at once, so no unit-test render shows the bug. The AI tab's 5.5 %-opacity watermark copy of each
card icon (keyboard.html `.cpai-card .wm`) therefore came out as bold as the icon, taller than the card
and over its label, and round 20 removed it. **Round 22 brought the ghost back, immune to the bug** (17.2a).

**17.2a The AI tab's tone cards are the user's Figma design (round 22, item A).** Frame 298 x 396 "spec px",
one uniform scale `cardH / 396` (`AiCardMath`): a 12-px card filled with `#20202C -> #151618` computed over
414 and clipped at 396, an Inter Light 39 label (line 44, +0.01 em, box top 326), the icon's 73.84 "ring
box" at (110.16, 136) with 6.15 strokes centred on their lines (so the ink reaches 3.08 beyond the box: the
Figma CSS lists geometry, not stroke), and behind it the same glyph at 5 % opacity, clipped by the card.
Icon and label are centred on the card; the user's render left them where the 298 frame had them on its
276-wide cards (+11 spec px, `shiftSpec`), and the render test compares with that shift.
The four user glyphs were traced from their render (`AiToneArt`: arcs, a Catmull-Rom squiggle and wave, a
chevron prompt, the T as two rectangles) and are built once per glyph as ONE filled outline
(`Paint.getFillPath` per stroked element, united with `Path.op`), so a glyph draws with one op in one alpha
and never darkens where strokes cross. Drawn with a `Paint`, a ghost shares nothing: a Paint is copied into
the display list when the op is recorded. `AiCardGhostTest` emulates the phone (`StickyAlphaDevice`: a
drawable's alpha resolves at render time to the last alpha set on any un-mutated copy of its resource; the
view is drawn twice, record then render) and proves for all five tones, free and Pro, that the ghost's
luminance step is <= 8 % of the icon's, nothing is painted outside the cards, and icon and label stay
opaque; two positive controls show the old shared-drawable ghost is caught. The ghosts of cards 2-4 in the
user's render are x 3.85 (not the CSS's x 3.2716 of card 1) and card 2's is turned half way round: all five
placements are data on `AiGlyph`. Which glyph is on which tone is `AiTabView.TONES`' third column (a guess
from the card order; one-line swap). Label face: Inter Light subset bundled as `assets/fonts` (OFL, `NOTICE.md`).
Layout (`AiCardMath.layoutPanel`): a compact Translate chip over one row of design-aspect cards that take the
body's height (capped at 540 du), 4 whole + part of the fifth on a phone, centred when all fit; the Pro hint
goes first when it would squeeze the cards below 250 du. The chip is the content width while the row scrolls and
lines up with the row (min 800 du) when every card fits (landscape). On a real phone the free body is 650 du
(cards 458 du, hint under them: four whole + 37 % of the fifth, scrolls 248 du); 586 du is only the body at which
the free row happens to fit after the shrink-to-fit rule. The no-model state's model chips are laid out by
`AiCardMath.chipLayout` (name and tag centred in their own slots, bottom padding inside the scaled content): the
old `drawChip` put the name's centre on the slot's bottom edge, which was invisible while the carousel was
squeezed to 64 du and hung every name half out of its tile once this chip freed the room (`AiCarouselChipTest`
checks the pixels). keyboard.html's `.cpai-card` is untouched (radius 30,
flat `#1b1b1f`, 46-px Roboto label, a card-wide `.wm`): it differs from the spec on every point above.

**17.3 Type scale (`ToolsType`).** A label, sub-tab title, row label or heading is never larger than the
text it labels. BODY 58 / LABEL 48 / CAPTION 45 du (14.3 / 11.9 / 11.1 sp on the 405 dp phone), LABEL =
0.83 x BODY. Transform was on the scale; the tabs that pre-dated it kept their reference sizes and only had
their label capped at their body (`ToolsType.title`) until round 22 moved them on as well (17.4). `TextCensus` records every string a view tree draws
with its on-screen px size and cap height, and `ToolsTypeScaleTest` asserts the rule on that, not on
constants. The audit table is in `ToolsTypeScale.kt`.

**17.4 Round 22 / item B: every tab on the scale, a Dictionary that folds, a landscape audit.**

*Type scale.* Every tab's body text (list rows, buttons, hints, status lines, the generated text, the sign hint)
is now `ToolsType.BODY` (58 du, 14.3 sp on the 405 dp phone); labels are `LABEL` (48 du, 0.83 x body) and the
annotations `CAPTION` (45 du). The Dictionary entry's gloss is `BODY_DENSE` (49 du, 12.1 sp), the one stated
exception: it is a dense reading surface that has to show ~3 senses of `key` in a 1215 x 530 body, and 12 sp is
the floor a body may go to. Tabs were re-flowed rather than shrunk: Macros wraps its hero label under the record
key, Recovery lets its control block scroll and skips meta lines that have no room, Vernacular puts its header
in the one scroller and lays words in 2-4 columns, Float stacks or (short body) puts the toggle and chips on one
row, Hand/Sign/Voice use scrolling or wrapped blocks, the Generator wraps its preview to two lines before it
narrows it. `ToolsTabAudit` (cases in `ToolsTabAuditCases`) draws every tab state through `TextCensus` and asserts,
per text role, that labels <= body, body >= the floor, nothing is clipped (a clip that cuts text, an overlap, a
run off the panel) and every control a case lists has a touch box >= 44 dp in its short dimension (the lists are
per case: see 17.5 for what each tab's list holds and what it does not), at 1215 px xxhdpi, at 288 dpi, and on
the two landscape boards. Hit-target exceptions are named in the cases with the reason (the Generator's side
button stacks at a 39 dp pitch, the Emoji / Symbols / Stickers / Clipboard reference-matched strips and grids,
inline dictionary links in running text). The AI tab (`ToolsTabAi.kt`, `AiCardMath.kt`) was not touched by this
item: its card labels are 34.1 px (11.4 sp), the Pro hint 25.2 px (8.4 sp) and the CHANGE affordance 22.3 px
(7.4 sp) at 1215 px, so it still needs BODY / LABEL / CAPTION there.

Body text as drawn at 1215 px (font size px / sp on the 405 dp phone, measured by `TextCensus` before on ee9937b,
now by `ToolsTabAudit`; the 288 dpi render is the same board and gives the same numbers):

| tab | before | now |
|---|---|---|
| Transform | 43.0 / 14.3 | 43.0 / 14.3 (already on the scale) |
| Macros | 26.7 / 8.9 | 43.0 / 14.3 |
| Recovery | 31.2 / 10.4 (cards 26.7-27.6 / 8.9-9.2) | 43.0 / 14.3 (card meta 33.4 / 11.1) |
| Vernacular | 23.8-29.7 / 7.9-9.9 | 43.0 / 14.3 (counts 33.4 / 11.1) |
| Float | 25.2-29.7 / 8.4-9.9 | 43.0 / 14.3 |
| Hand | 22.3-29.7 / 7.4-9.9 | 43.0 / 14.3 |
| Sign | 23.8 / 7.9 | 43.0 / 14.3 |
| Voice | 25.2 status, 33.4 buttons (from the constants: the text is on a software layer) | 43.0 / 14.3 |
| GIFs | 25.2 / 8.4 (search, from the constants) | 43.0 / 14.3 (the "online" tag 33.4 / 11.1) |
| Clipboard | 31.6 / 10.5 | 43.0 / 14.3 |
| Generator | 37.1 / 12.4 | 43.0 / 14.3 (labels 35.6 / 11.9) |
| Dictionary | gloss 32.6 / 10.9 | gloss 36.4 / 12.1 (BODY_DENSE), search / chip / landing copy 43.0 / 14.3 |
| Symbols, Emoji, Stickers | 60.9, 45-75, 41.9 | unchanged: reference glyph grids and the strip chips |
| AI | 22.3-34.1 / 7.4-11.4 | unchanged (not part of this item) |

*Dictionary density.* While an entry or a lookup shows, the nine 48 dp tiles fold into a one-tile chip (the
current language, in the accent) beside the search box; a tap on the chip unfolds the row (and choosing a tile
folds it again). The landing and Settings keep the big tiles. The headword and its first part of speech share a
line. Entry viewport on the 1215 px board, measured on the round-21 head (ee9937b) and now: 482 px body 207 ->
372 px, 530 px body 255 -> 420 px (these two are the out area; the strip a scrolling entry keeps for its chevron is
37 px of it, so the viewport the reader gets is 335 / 383 px, see 17.5); "key" shows 1 sense and a sliver before, 3
senses now (`ToolsTabDefineDensityTest`).

*Landscape.* `ToolsTabLandscapeAuditTest` runs the same audit at `w896dp-h405dp-land-xxhdpi` (the phone's 16 sp
BODY) and `w640dp-h360dp-land-xhdpi`, where the du are 0.71 of that board's: BODY lands at 11.6 sp (the Dictionary
gloss 9.8 sp) and Transform rows at 32.7 dp, which is physically what a 91 dp tall body allows with a 48 dp toggle
and a 14 sp text; that board is held to its own floors (9.5 / 9 / 30 dp) and the audit says so.

**17.5 Round 22 / item B, after the adversarial review.** The review found the first pass blind to states the audit
never drew; each is now a case in `ToolsTabAuditCases` (so all four boards check it) and a unit test.

- *Generator, long text.* The two-line preview fed a CENTER-aligned paint to a centred `StaticLayout`, which centres
  twice (every password past ~37 characters drew half its width to the left, off the box). A `StaticLayout` also
  broke a 64 character password after its first "?" and ellipsized the rest. The two lines are now explicit halves
  (`splitPreview`: the middle of a password or PIN, the separator nearest the middle of a passphrase or username), each
  drawn centred by the one-line path's own paint, with the leading and padding a two-line block can spare; a 64
  character password sets at 12 sp (49 du) on the phone, where it was 10 sp. The fit is cached per (text, box, size),
  not recomputed on every draw. Audit cases `pwgen_long` / `pwgen_passphrase` fence the text into the preview box
  (`AuditCase.within`); `ToolsTabPwGenShortBodyTest` holds the size and that nothing is lost.
- *Voice, live transcript.* Capped at two lines with an ellipsis on the END, it froze on the first words. It now keeps
  the newest words: an ellipsis leads, the last two lines follow (`partialLayoutFor`). The status and partial paints
  and layouts are built once, not per frame of the listening animation.
- *Hit targets the audit did not list.* The GIF rail's two icons were touched only inside their 66 du glyph square
  (16 dp), the Clipboard pin only inside its 57.6 du badge (17 dp on the centred card). The GIF rail is now as wide as a
  finger and gives each icon a 44 dp box (the icons sit one box apart; two still fit a 91 dp body); the pin's box is the
  card's top-right corner, 44 dp each way and always covering the badge. Both are in the audit (`gif`, `clip`).
  Mutating either back to the glyph size fails the audit at 1215 px and 288 dpi. Still NOT held to 44 dp, as accepted
  exceptions with their reason in the cases: the Symbols category strip (26.7 dp tall) and the Stickers strip
  (28.7 dp) are the reference's 108 du row; the Emoji category icons (34.7 dp) and the Clipboard rail's filter chips
  (28.8 dp) share a 160 dp body with the grid / five filters. The AI tab is `reportOnly` (another agent's), and the
  Stickers grid draws no text for the census to size.
- *Clipboard help cards.* The tip was cut by an ellipsis on the short landscape body. A card shorter than 440 local
  du pads 30 du instead of 56, and where the full tip still does not fit its lines the card shows the short tip
  (`ClipFlowMath.SAMPLES_COMPACT`); portrait keeps the full copy. `clip_empty` fails any ellipsis.
- *Recovery.* The open privacy note is taller than the body at BODY size: the block scrolls and now has the
  Dictionary's `ScrollHint` (thumb, fade, a chevron in a strip the text never enters). The meta lines on a short
  landscape card stay dropped (no room under the dots).
- *Vernacular.* The link now reads "All apps →" (it was "Full list & every app →"), so that at BODY the status line,
  the link and Pause share one 48 dp row on the phone: the first screen is the header and two word rows again.
- *Hand.* Chip padding 14 -> 28 du and 18 du between neighbours: "Right hand" no longer touches its border.
- *Dictionary measurements.* The out-area numbers in 17.4 were taken with the entry's scroll strip not yet counted
  (`directBody` skipped the recording that sets the entry's height); it is counted now. Real figures at the 1215 px
  board: 482 px body 335 px viewport, 530 px body 383 px. "Three senses" holds for the gloss: at 530 px senses 1-3 show
  their definition and examples whole, and the third's "Synonyms:" line is the first thing under the fold (the
  test measures gloss and caption lines apart, with `TextCensus(ignoreClips = true)` so lines a layout would cull are
  seen); at 482 px two senses are whole and the third has its first line. The search box is 140 du in the folded
  state and `max(140, 44 dp - half the gap)` while the tile row sits right under it, because the box's touch box must
  reach 44 dp before the tile boxes begin; that is the small height change when the row folds.

## 18. Custom Grid: every key is a cell (round 20, item D)

**The complaint.** "When arranging the keys, the space, enter, caps, backspace
etc keys must also be available and visible — how else would a user be able to
customize it?" Settings > Keys & Layout > Custom Grid showed a 3x10 grid of the
26 letters only. `space`/`bksp`/`enter` existed as grid tokens
(`KbConfig.CUSTOM_GRID_TOKENS`) but were reachable only through a modal
per-cell picker, and a grid with none of them silently got all three appended
at fixed positions by `PortraitKeyPlan.plan` — keys that exist on the board,
cannot be seen in the editor and cannot be moved.

**What the editor is now** (`SettingsActivity.customGridEditor`, rules in the
Android-free `CustomGridModel`, key faces in `CustomGridKeyCapView`):
- The grid is drawn as keycaps with the board's real glyphs (the
  `ic_key_bksp`/`ic_key_enter`/`ic_fn_shift` vectors, a spacebar as wide as its
  cells). Tap a key to select it, tap another cell to swap (a spacebar moves as
  one key); tap an empty cell then a key (or a key then a cell) to place it.
  Selected key: Clear / Copy (a second Shift) / Done, and — on a line of their
  own above those — Narrower / Wider for the spacebar. Every action-bar button
  is a single line (autosized down to 10sp, never wrapped mid-word) and a line
  holds at most three, so the bar fits a 360dp phone and the Large font.
- A "Special keys" palette lists Space, Enter, Backspace and Shift with their
  state (placed, ×n, or **unplaced**; "default spot" for the three the board
  appends itself), and a tray lists any letter that is not in the grid.
- **The starter is the real default board**, special keys in their real places
  (`KbConfig.defaultCustomGrid`: backspace after L, enter after M, a two-cell
  space between V and B — or under cols 8-9 for the ortho board — built from the
  current character layout). It is shown, never written: opening the editor
  does not touch the pref, so legacy grids (letters only; the board keeps
  appending the three fixed keys) and token grids load with zero migration.
- Validation line, raw JSON field, the 26-letter rule and landscape's
  `flattenCustomGridForLandscape` are unchanged and stay in sync; the saved
  JSON round-trips every token.
- **Raw JSON format** (the Advanced field's explanation was removed from the
  Settings page in the help diet, see `SETTINGS_HELP_AUDIT.md`; the visual
  editor writes this for you): a JSON array of row strings, uppercase A-Z for a
  letter, a space for a blank, every letter exactly once across all rows or the
  grid is ignored and the board falls back to Staggered. A row with special keys
  is written as pipe-separated cells, e.g. `"A|B|space|space|enter"`; a cell is
  a letter, blank (nothing between the pipes), `space`, `bksp`, `enter`,
  `shift`, or a punctuation key: `comma`, `period`, `question`, `exclaim`,
  `apostrophe`, `colon`, `semicolon`, `hyphen`, `at`, `hash`. Side-by-side
  `space` cells make one wide spacebar.

**Decisions.**
- *Space spans* use the **no-new-grammar option**: horizontally adjacent
  `space` cells in a row merge into one `Kind.SPACE` slot (`n * colW`) in
  `PortraitKeyPlan.plan`. A `"space:4"` token would have needed a validator
  change, a span-aware editor model and field-map parity for nothing. The one
  behaviour change: a pre-existing grid with two adjacent `space` cells (only
  reachable via the old per-cell picker) is now one wide bar instead of two
  adjacent ones — same typing result.
- *Shift is a real grid token* (`"shift"` -> `Kind.SHIFT`/`CapKind.SHIFT`),
  because the portrait board can drive it through the existing caps state
  machine with no new state: `onKeyDown` calls `shiftDown()`, the ACTION_UP /
  ACTION_CANCEL branches call `shiftUp()` (clean release = same cell and < 16dp;
  anything else is `cancelled`, exactly `NativeFunctionRow`'s rule), the pointer
  is pinned like the spacebar's so a slide cannot strand it "held", `rebuildKeys`
  releases it, and `fireKey(SHIFT)` (TalkBack click, slide-in) is `tapShift()`.
  So tap, double-tap lock, `lastTapReleasedLock` swallow, hold-and-chord and
  `FieldCaps` autocap behave identically to the Trackpad Row tile, and both
  keys show the same state (one-shot = accent arrow, LOCKED = accent chip, plus
  the function-row tile and the caps tab).
- *Punctuation is not a grid cell.* The punctuation row (`punc_row`) is a whole
  optional row anchored under the letter block, and comma/full stop are
  spacebar pulls; only the number/adaptive rows are similar fixed rows. Making
  them tokens would add grammar for no board change, so the editor shows the
  punctuation row as the fixed row it is, with its switch, and says where the
  others are.
- *WebView fallback.* keyboard.html's `validateCustomGrid` rejects a pipe row
  (and so the WHOLE grid). Because the editor now saves tokens for everyone who
  edits, `KbConfig.customGridJson` hands the WebView engine the letters-only
  grid (token cells -> blanks); legacy rows pass through byte for byte. Not
  verified in a real WebView here.
- *Touch targets.* Every control except the grid cells is >= 44dp in both
  directions; a grid cell is 48dp tall but only ~36dp wide at 10 columns on a
  405dp phone ((405 - 36 margins - 8 box padding) / 10), ~32dp at 360dp and
  ~63dp at 675dp (the width is bounded by the 10-column board; cells are
  full-width tap targets with a 2dp visual inset).

**Review fix-up (same round).**
- *A spacebar is one key however wide.* Moving it never tears it: the palette
  "cell, then Space chip" flow and "select a letter, tap the bar" both go through
  `CustomGridModel.moveKey`, which moves the WHOLE run (a key moved onto a bar
  moves the bar to the key's cell and the displaced keys take the bar's old
  cells); a bar that would land on part of ANOTHER bar is refused and the tap
  just moves the selection. Placing an unplaced Space (every legacy grid) makes
  it **two cells wide** when a blank neighbour exists (the board's own spacebar
  is two columns wide). Placing a not-yet-placed letter straight onto a bar cell
  still replaces just that cell (a bar cut in the middle becomes two bars, which
  the Space chip then reports as "placed · 2 bars").
- *Legacy grids say what the board will do.* The fixed BKSP/ENTER/SPACE the
  board appends to a grid that does not place them can sit on top of letters
  (the legacy 3x10 default: the Space lands on B and N).
  `CustomGridModel.coveredByDefaultSpots` runs the board's own `plan` on the
  stock geometry and the editor's note turns amber: "the default Space covers
  B, N". It does not draw ghost cells; the keys stay "unplaced".
- *Copy.* "1 letter unplaced" (singular) in `KbConfig`, `field-map.js` and
  `keyboard.html` (kept byte-for-byte in sync); the remove-row dialog lists a
  spacebar once; the Shift chip only claims "on the Trackpad Row" when the row
  still has a shift tile (otherwise it says there is no Shift on the board).
- *Known limits at the end of round 20 (the movable-punctuation, ex-Ortho starter and 44dp-cell ones are fixed in
  the round 22 follow-up below).* Punctuation keys are drawn but cannot be moved
  (they are a fixed row). The Custom board draws no alt-glyph corner hints, so
  the starter looks plainer than the staggered board after the first save. The
  starter for a user who was on Ortho before selecting Custom is the staggered
  arrangement (the stored `layout_geometry` is already "custom" by the time the
  editor opens). A 10-column grid cell is < 44dp wide on every phone.


**Round 22 (item C) — the "known limits" above, fixed.**
- *A cell is never under 44dp.* The grid sits in a sideways scroller (`CustomGridScrollView`, arithmetic in
  `CustomGridScrollMath`): its rows are measured EXACTLY `max(viewport, cols x 44dp + padding)` wide (a
  `HorizontalScrollView` measures its child UNSPECIFIED whatever it asks for, which leaves a row of weighted cells
  nothing to share, so `measureChildWithMargins` is overridden). Ten columns need 448dp, so every phone scrolls
  (it takes ~7.5 columns at 360dp, ~8.5 at 405dp); a tablet or a grid of <= 6 columns fits and does not scroll.
  Each side that has more gets a 30dp strip: 14dp fully covered (the chevron sits there, clear of every key cap) and
  a 16dp ramp; the two gradients are built once per size and a revealed key is brought clear of the strip. The
  rounded box (`CustomGridFrame`) fills itself, clips its content to its shape and draws its 1dp outline ABOVE the
  scroller, so the square fades can never wipe the outline or poke out of a corner (it does not lean on
  `clipToOutline`). `CustomGridOverviewView` (shown only while scrolling,
  decided at MEASURE time so a sibling measured later in the same pass needs no second layout) draws the whole grid
  as bars with a frame on the part in view, and a tap or drag on it moves the window (>= 44dp tall; hidden from
  TalkBack, which scrolls the grid itself by focus). A selected, moved or placed key (a spacebar's whole run) is
  scrolled into view by the next layout (`revealColumns`; a glide, or a jump under reduce motion --
  `MotionPrefs.reduced`), and so is a column added with Cols +. The caption under the strip is read to TalkBack as
  "scroll the grid with the scroll actions" (the strip itself is a pointer aid, hidden from TalkBack). The Pick key
  dialog (letters, specials, punctuation, Clear: 520dp) sits in a ScrollView.
- *Punctuation is movable.* Ten new cell tokens, `CUSTOM_GRID_PUNC_TOKENS`: `comma period question exclaim apostrophe
  colon semicolon hyphen at hash` (words, never the bare character, so a legacy character row cannot mean one and
  the JSON stays readable: `"A|S|comma|period|enter"`). They are deliberately NOT in `CUSTOM_GRID_TOKENS` (four
  members, relied on elsewhere); `KbConfig.isCustomGridToken` is the union and `validateCustomGrid` accepts it, so
  a pre-round-22 grid parses and validates exactly as before. `PortraitKeyPlan.plan`'s custom branch emits a
  `Kind.PUNC` slot (label = the character, `gridCell = true`) sized to its cell, so typing, the popup and the
  one-shot-shift spending are the punctuation row's own code path; the cap is the key style's LETTER cap (the row's
  keys keep their untagged cap), and Ctrl's dimming stays letters-only. The punctuation keys have no long-press
  alternates on the row and have none here either (nothing to preserve). A key placed in the grid is an extra copy:
  the optional `punc_row` row still draws its ten keys under the grid and keeps its switch. WebView fallback and
  landscape read letters only (a punctuation cell is a blank / skipped, like every other token).
- *The geometry the user came from.* Tapping Custom in Grid Geometry writes `layout_geometry_before_custom`
  (the geometry it replaced; Staggered/Ortho remove it). `KbConfig.defaultCustomGrid(prefs)` uses it, so an ex-Ortho
  user's starter is the ortho arrangement, and the unsaved starter follows the buttons live. `KbConfig.boardGeometry`
  also keeps the BOARD on that geometry while Custom has no valid grid (it used to fall through to staggered, a
  visible jump before a single key was touched); with no pref (every existing install) it is byte for byte the old
  behaviour.
- *A key on a spacebar never leaves two bars.* `CustomGridModel.put` of a key that is not in the grid (an unplaced
  letter, a fresh copy) onto a bar cell: an end cell narrows the bar by one, a middle cell keeps the longer side
  (the left on a tie) and blanks the other; a PLACED key still swaps / relocates the whole bar (`moveKey`). The editor
  draws a bar as one view, so a tap always lands on its first cell; the middle is reachable through the model (raw
  JSON edits, other callers).
- *Chips.* The palette state is one short line of at most 12 characters (`2 wide`, `placed`, `placed ×2`,
  `default spot`, `Trackpad Row`, `not on board`), so the four chips draw it at ONE size at 360dp and 320dp (it used to
  autosize "on Trackpad Row" down to 9sp); never wrapped, even at 1.6x font; TalkBack gets the long sentence.
- *Not verified on a device:* the fade/chevron/overview drawing and the scroll physics are Robolectric software
  canvas renders and unit-tested arithmetic (the frame's own `clipPath` and outline are rendered and pixel-tested
  there); the Pick key dialog's real height clamping and TalkBack's use of the scroll actions are not. The
  `layout_geometry_before_custom` board hand-off is tested at the NativeKeyboardView level only.

## 19. Language tile rows: the 44dp touch floor (round 22, item C)

**The complaint.** Round 21's tiles were ~42dp wide on a 405dp phone, ~35dp tall on an 896dp landscape board (a 28dp
floor under 700dp) and ~32dp wide on a 320dp phone: the Dictionary tab squeezed nine tiles into the width and the
height it was given.

**What `LangTiles.layout` does now** (all new parameters default to the old behaviour, so every existing call
compiles and behaves as before apart from the two floors below):
- *Height floor 28dp -> 44dp* (`MIN_TILE_H_DP`) as the default of `minTileHeightDp`. A caller can still pass a lower one
  (see the Dictionary tab below).
- *Pitch floor 44dp* (`MIN_PITCH_DP`). A one-row layout trims its side padding, down to half a gap, until each
  tile's touch box (tile + gap) is 44dp wide: nine tiles fit unscrolled, every box >= 44dp, from `9 x 44 = 396dp` up
  (a 405dp phone gets a 44.0dp pitch where it had 43.97, a 400dp phone 44.0 where it had 43.4). The drawn tile is the
  box less the gap (41.5dp); the 44dp promise is the touch box, which is what accessibility measures.
- *`scrollable = true, scrollX = ...`* (opt-in). Below 378dp (`9 x (44 - SQUEEZE_TOLERANCE_DP)`) the row stays ONE row of
  44dp-wide tiles (46.5dp pitch) wider than the tab, shifted by `scrollX` (clamped); `Layout.maxScrollX/contentWidth/
  viewportWidth` say how far it goes, tiles and touch boxes come back already shifted, the first/last boxes run to the
  block's edges. From 378dp to 396dp a scrollable row still shares the width (boxes 42-44dp): scrolling a 393dp phone's
  row to gain 0.3dp a box would hide tiles for nothing. A caller that does not opt in gets the squeezed row it always
  got (a caller that cannot scroll must not be handed tiles it cannot reach).
- `LangTiles.drawRow` clips a scrolling row to the viewport and fades the sides that have more (a DST_OUT gradient in a
  layer, plus a chevron; the gradients are cached per size, nothing is allocated per frame), and draws a row that fits
  exactly as before. `LangTiles.scrollToReveal` is the offset that brings tile i into view (half a tile of context on
  open, none after a tap so a fully visible tile never moves under the finger). `LangTileRowScroller` owns the offset,
  the drag (a horizontal drag past the platform's touch slop only; a plain tap and a mostly-vertical drag fall
  through), the fling (`FlingScroller.rollFree`), catching a coast, and `reveal`.

**The Dictionary tab is wired** (`DefineContentView`; the review found the first cut of this item left it out, so
nothing below 396dp had changed): it lays the row out with `scrollable = true`, draws it through `LangTiles.drawRow`,
gives `LangTileRowScroller` the touches that start in the row's band, brings the chosen language into view on open
(half a tile of context), on a pick (none) and when its size changes, and marks tiles that are scrolled out as not
visible to the user. TalkBack: while the row scrolls the tab says it is scrollable and takes
`ACTION_SCROLL_FORWARD/BACKWARD` (a page at a time), which is how a TalkBack user reaches the languages that are
off screen.

**The row and the entry: one rule set (the merge of this item with 17.4's folding row).** The row is on screen only while
a language is being CHOSEN: on the landing, and unfolded over an entry (a tap on the chip beside the search box; picking a
tile folds it again). Over an entry it is folded into the chip, so the entry has the body (a 455 du landscape body: 297 du
under the search box, where this item first left it 205 du under a shortened row). Wherever the row shows, its tiles are
44-48dp tall with 44dp-plus touch boxes and it scrolls sideways rather than squeeze below 44dp wide. How tall is
`DefineContentView.langsLayout`, two tiers by what the body UNDER the row keeps (an entry, or the landing's invitation):

| body | tiles grow from 44 to 48dp while it keeps | tiles give up 44dp below | what that gives |
|---|---|---|---|
| tall (>= 520 du; portrait is 650 du+) | `MIN_OUT_DU` 205 du | `TIGHT_OUT_DU` 140 du | 48dp at 360dp and up, 44dp at 300-320dp; the invitation keeps both lines at 320dp (169 du) |
| short (< 520 du; landscape is 455 du) | `SHORT_OUT_DU` 80 du | `SHORT_OUT_DU` 80 du | 48dp at 840dp and up, 46dp at 800dp (the invitation drops to its first line, 78 du); 41.7dp at 760dp |

Only a body that cannot hold a 44dp row AND the least under it draws the tiles shorter, down to `CRAMPED_TILE_H_DP`
(28dp, the pre-round-22 floor): a 640dp landscape phone (28.2dp tiles, 31dp touch boxes, the hint whole; its 91dp body
is a 43dp search box, a row and one line) and a Float window under ~290dp. That is the one named exception to 44dp.
This replaces the grid side's `LANDING_MIN_OUT_DU` (a 140 du two-line hint that BODY text, 58 du a line, outgrew) and its
`SHORT_BODY_MIN_TILE_H_DP` stop-gap ("the entry state stops needing this once the row collapses"): both are gone, and the
open entry no longer gives its tile height back, it gives its row back. The search box is a 44dp touch box now (17.4), which
is why "44dp tiles from 760dp up" on the landscape landing became "from 800dp up".

**Settings rows** (`LangTileGrid`) were already wrapping grids of >= 48dp tiles and are unchanged.

**Glyph provenance** (`scripts/gen_lang_glyphs.py --check <font-dir>`): reproduces `LangGlyphData.kt` byte for byte
from the Noto Bold files recorded in the script (versions + SHA-256); NOTICE.md carries the fonts' own family
names, versions and copyright lines and the OFL text (compared word for word with the fonts' own OFL files).

## 20. Extensions platform (round 27)

Full developer reference: `docs/EXTENSIONS.md`. What the code does and why:

- **Declarative only.** `ExtensionManifest.kt` (parser + strict validator, Android-free), `ExtensionPackage.kt` (zip reader: central directory first, then bounded inflate; refuses traversal, symlinks, Zip64, encryption, native/Dalvik code by name and magic bytes, bombs by declared and actual size), `ExtensionPermissions.kt`. Unknown key/permission/action type/template variable = error. `clackpad/extensions-sdk/validate.mjs` mirrors the rules; `tests/extensions-sdk.test.js` keeps them honest.
- **Storage.** `ExtensionStore` owns `filesDir/extensions/<id>/` (unpacked, never executed), `registry.json` (enabled, source, status, failure counter, reason) and `snapshot.json`; all writes are temp + fsync + atomic rename. Installs are DISABLED; an update stays enabled only if it adds no permission; five consecutive failures disable with a reason; safe mode empties the snapshot; uninstall removes files, `ext.<id>.*` prefs and releases folder grants. Options live in `clackpad_prefs` as `ext.<id>.<key>` and are validated on every write.
- **Keyboard side.** `ExtensionRegistry` reads ONLY `snapshot.json`. It is re-stat'ed once when the Tools Panel opens (`NativeToolsPanel.open`) and never on the typing path; the query methods read one volatile reference to immutable data and return a shared empty list when nothing is installed (`ExtensionRegistryTest` pins zero IO and zero allocation). No cross-process call exists; if the IME ever moves to its own process this file hand-off is already the contract. The snapshot is re-parsed through the same validator, so a hand-edited snapshot cannot add power.
- **Tools Panel.** Enabled `toolsTab`s become `ext:<id>:<tab>` nav entries after the built-ins (`NativeToolsPanel.extSpecs`, cached per registry generation) and render natively in `ExtensionToolsTabView` (Jot's style, ToolsType scale, 48 dp+ targets). A button tap calls `ToolsHost.extensionGesture(readText)`, which applies the `JotCapture.blocked` gate (nothing is read in a private field and the field text is read only when the action's template uses it), then `ActionRunner`.
- **Actions.** `ActionRunner` + `ExtTemplateEngine`: single-pass expansion (no recursion), escaping by context (URI percent-encoding, filename sanitising), caps (100k text, 8k URI), scheme allowlist re-checked after expansion, permissions re-checked at run time, side effects behind `ExtActionEnv` (real: `AndroidExtensionActionEnv`; `saveToFolder` uses the SAF tree grant only).
- **Pages.** `ExtensionPageActivity` + `ExtensionPageSandbox` (fake origin `ext-<id>.clackpad.local`, everything else 403, CSP, no inline script) + `ExtensionPageBridge` (the whole API; acting calls need a touch in the last 1.5 s and the matching permission). Page JS never runs in the keyboard.
- **Network.** `ExtensionHttp` is the one HTTP client (https only, redirects stay https, byte cap enforced while reading, no cookies/credentials, per-hop host filter for page fetches, reports each host to `NetworkAudit`); `CatalogClient` is pure logic over an `ExtTransport` (sha256 before unpack, entry/package cross-check). It is on the `audit_network_calls.sh` allowlist. Requests happen only on Browse / Check for updates / From link / a page's declared fetch.
- **Themes.** `ThemeSink` (no-op default) is the seam to the theme engine: the store registers/unregisters packs when an extension is enabled/disabled/removed.
- **Not built here:** the frets suggestion renderer (this change defines the contribution, validation and `ExtensionRegistry.surfaceFor("frets")`), a selection-context surface for actions, and the Settings home tile for Extensions (another change wires it; `ExtensionsActivity.intent(context)`).

## 21. Trackpad bloom expansion (round 34)

- **What moves.** `NativeTrackpad.setBloomExpanded` tweens `expandProgress` (0..1; 120 ms ease-out up, 160 ms back, reduce-motion or a disabled animator scale jumps) and `applyExpandProgress` turns it into a real `View.scaleX/scaleY` about the pad centre plus a `translationX/Y` that keeps the grown pad inside the window (`TrackpadMath.bloomShiftX`, axis-agnostic; the pad sits in the top row, so the vertical shift stops the window cropping it). `NativeFunctionRow` and `NativeKeyboardView` already set `clipChildren=false` so the grown pad draws above the keys.
- **When.** Only the portrait optical pad (`padBloomEnlarge`: PORTRAIT chrome, `port_cursor=pad`, `pad_bloom != off`). It starts once the finger is more than `BLOOM_SLOP_DP` (6 dp) from where it landed, so a tap never grows it; a long-press select drag grows when it moves. Mode scale: `keyboard` 2.4x, `pad` 3.2x, `off` none; `pad_bloom_size` (1.5-4, absent = mode default) overrides it. The orb and the landscape console pad are unchanged.
- **Sensitivity is unchanged.** A scaled View reports local coordinates shrunk by its scale, so the gesture math (`downX/lastX`, tap distance, move threshold) reads `MotionEvent.rawX/rawY` (screen px) and never sees the scale; `NativeTrackpadBloomExpandTest` replays one finger path with bloom off, keyboard and pad and asserts identical `onPointerDelta` steps.
- **Touch ownership.** The gesture that started on the pad keeps receiving its moves (normal touch capture). While the pad eases back, a NEW touch that lands only on the leftover enlarged margin is declined in `onTouchEvent` so the buttons underneath get it. Detach/pref change resets the scale at once.
- **Off.** `pad_bloom=off` draws no dot grid and does not scale (the engaged rim brighten stays). keyboard.html treats `off` as no bloom target. Not verified on a device.

## 22. Trackpad corner radius (round 35)

- `pad_corner_radius` (int 0..100, absent = Auto) is read by `NativeTrackpad`; `TrackpadMath.padCornerRadius` turns it into px (percent of half the short side, so 0 is square and 100 a full circle/stadium; Auto keeps each skin's own capped corner). One radius feeds clip, fill, ring and glow on both the portrait and the landscape console pad; the grown bloom pad scales the whole view, so the radius scales with it. Settings: "Corner radius" slider plus an Auto chip under Precision Bloom. Rendered on the Robolectric harness only, not verified on a device.

## 23. Payment keypad and the Numpad section (round 35)

- **What.** A native Canvas keypad shown INSTEAD of `NativeNumericKeypad` on payment screens, plus a sixth Settings section for it. Two styles in one view (`NativeNumpadKeypad`): Classic, the round-key keypad on a 600u square panel (the reference page's own gradients, generated into `NumpadArt`; recess and cap painted once per size into two bitmaps and stamped per key; seeded film grain, `OVERLAY`-blended over the panel), and Holo, a near-black glass card of four full-width rows with hairline rules and column ticks on a pitch-black ground, its thin legends (delete glyph included, at the same blur) glowing in the chosen glow colour; a pressed cell glows brighter and wider. No WebView anywhere: Classic was ported from the provided HTML (geometry, colours, press states, glyph shapes, 420 ms / 70 ms backspace repeat) and the two were compared side by side (`DeviceParityNumpadRenderTest`, `-Dskinparity=1`).
- **When.** `NumpadPolicy.wantsPaymentKeypad(scope, inputType, pkg, hint, label, landscape)`, pure and unit-tested: a NUMBER or PHONE class field (decimal and number-password are variations of NUMBER) AND (a package on the built-in payment list, a number-password field (a PIN box), or a hint/label with amount / PIN / OTP / card / CVV / expiry / pay ...), or any such field when "Use for" is "All number fields"; never when it is "Off". Portrait only, like the native numeric keypad (the pad is near-square and does not fit a landscape keyboard height). The scope setting is `numpad_scope` (`payment` default, `all`, `off`).
- **Wiring.** `HorizKeebService.onStartInputView` computes `currentPaymentKeypad` per field; `activateNativeKeyboard` docks `nativeNumpadView` (created lazily by `obtainNumpad`, reused afterwards, dropped in `onDestroy`) or falls back to `NativeNumericKeypad`; the reuse gate rebuilds when the payment/native choice changes (`usingPaymentKeypad`). Keys go through `nativeListener.onChar` / `onBackspace`, the path `NativeNumericKeypad` uses. A `SharedPreferences` listener pushes option changes into an open keypad. There is no Enter key (Classic has none either); the app's own button submits.
- **Options.** One JSON pref `numpad_options` ({style: classic|holo, digits: arimo|inter|dmsans|figtree|geist|sora, period: period|middot|bullet|comma, del: outline|solid|arrow|text, haptic: off|tick|click|thock, glow: cyan|accent|violet|magenta|amber|green|white or a custom #RRGGBB stored upper-case}) validated by `NumpadOptions.sanitize` and by `PrefSanitizer`; `PrefTypes` lists both keys. `glow` colours Holo's legends; "accent" follows the keyboard's `glow_color` (theme pack applied), and the service listener re-applies on a `glow_color` change too. Haptics are `KeypadHaptics` (predefined effects on Android 10+, timed waveforms below), with the Numpad's own Off/Tick/Click/Thock choice.
- **Fonts.** Android cannot load woff2, so `scripts/gen_keypad_fonts.py` cuts static, digit-only TTFs from the page's variable woff2 files: a Classic weight and a thin Holo weight per typeface (Figtree bottoms out at 300 and Arimo at 400, so those two are the least thin in Holo), plus Hanken Grotesk for Arimo's "1". Licences: `assets/licences/keypad-fonts.txt`, `NOTICE.md`, the Licences screen.
- **Settings.** `NumpadActivity` (home tile "Numpad"; Settings home is now two rows of three equal tiles) docks the real keypad at the top, full window width like the keyboard's own numpad, as a live preview (taps play the chosen haptics; every option change, glow included, redraws it), then Use for / Style / Glow colour (Holo only) / Digits typeface / Period glyph / Delete glyph / Haptics, no prose. It is built from `SettingsUi` (the shared Settings palette, section title, upper-case group headers, car-button bars with seated fret pills, swatch chips, preview dock chrome), so it matches the Settings section pages; the glow dropper opens `ColorPickerDialog` behind the same Pro gate as Settings' custom colours. Holo itself: pitch-black ground, near-black glass, legends drawn as a blurred `setShadowLayer` glow pass in the glow colour under a crisp tinted-white core; card shaders are cached per size and colour.
- **Robustness.** `Containment.Feature.NUMPAD`: see ROBUSTNESS.md. **Not verified on a device**: haptics feel, the `OVERLAY` grain on a hardware canvas, TalkBack traversal, the real keyboard window height.

## 24. My corrections (round 36)

- **What.** The autocorrects Clackpad has identified become rules the user controls, not history. Edit a fix and the user's version wins over the built-in one; delete a pair to stop fixing that word (the typo joins the Never Correct list, pref `no_correct`); add a pair of your own. Screen: `UserCorrectionsActivity` (plain views, AppLocale-wrapped, 48 dp rows, one Undo strip after a delete). Entry points: Analytics > Mistakes tile ("Edit corrections") and Settings > Typing under Never Correct; the Settings home has no new tile.
- **Store.** `user_corrections` in `clackpad_prefs`: one JSON object `typo -> fix`, owned by `UserCorrections` (pure): letters, apostrophes and hyphens, 1-32 characters, typo != fix, at most 500 rules, garbage dropped. `PrefSanitizer` repairs it once per process start and `PrefTypes` lists the key (added by hand; `gen_pref_types.py` has drifted on this base and was not run). It is user data like `user_words`: it stays in Auto Backup and the Config export (`backup_rules.xml` and `data_extraction_rules.xml` only exclude analytics and secrets), and it is never logged or sent anywhere.
- **Engine.** `NativeTypingEngine.applyPrefs` parses the pref only when the raw string changed and hands the map to `Autocorrect.userRules` (a @Volatile field, no per-keystroke prefs read; same "settings land at the next field start" discipline as `user_words`). `Autocorrect.fixFor` consults it right after the shields (never-correct list, this session's reverted fixes, second language, glued tokens, mixed case) and before contractions, the TYPO maps and the noisy channel, so a rule applies at every strength and also fixes `Teh` / `TEH` (the engine re-cases a TYPO fix from what was typed). The engine's own gates are untouched: no rule in a private, never-learn, code or address field, or in a field that asked for no suggestions (those only get contractions), and none with Autocorrect off. A rule fix goes through `applyCorrection` like a built-in one, so it is counted in analytics (`mx.a`) and a revert (chip tap, backspace) shields it for the session and adds the typo to Never Correct.
- **Rows.** `CorrectionRows.build` merges the user's rules, the identified pairs (`AnalyticsReport.allMistakeStats`, all time, only while word-level analytics is on) and the Never Correct words: "Your fix" (a rule), "Clackpad's fix" (an identified pair not yet touched), "Left alone" (a Never Correct word; its button is Allow). Counts and kept % come from the pair that matches the shown fix. With analytics off only rules and Never Correct words are listed.
- **Delete.** A rule of the user's own just goes; a rule over, or a row for, a fix Clackpad had (an identified pair, or a typo in the built-in `Autocorrect.TYPO` map) also adds the typo to Never Correct, because otherwise the built-in fix would fire again. Undo restores exactly what that delete changed. Adding a rule for a typo that is on the Never Correct list takes it off, since the list would silence the rule.
- **Not verified on a device**: TalkBack traversal, the keyboard over the inline fields, and the real typing flow (the engine is exercised through its fake host only). A rule whose typo holds an apostrophe or hyphen is stored but cannot fire (the engine only corrects `[a-z]+` words).
## 24. Layers: the keymap (round 36, docs/KEYMAP.md)

- **What.** An ordered list of layers, each a grid of key actions, schema `clackpad-keymap/1`. The home layer may be `rows: null`, meaning the live board (`layout` + `layout_geometry` + `custom_grid`), so nothing changes for anyone who has not opted in. Off by default (`keymap_on`).
- **Model.** `KeymapModel.kt` is Android-free with its own strict JSON reader; `web-config/shared/keymap.js` is its twin. `clackpad/keymap-spec/fixtures/cases.json` pins both to the exact canonical output (`KeymapModelTest`, `tests/keymap.test.js`). A bad cell is repaired to a blank and counted; a bad structure (including a sticky layer with no way out) makes the whole keymap unused.
- **Plan.** `PortraitKeyPlan.planKeymap` lays a layer out like the custom-grid branch of `plan`, and emits the existing kinds where one fits (letters, punctuation cells, space/bksp/enter/shift/tools). One new kind, `ACTION`, carries `KeySlot.action` for the rest (`sym`/`ctrl`/`alt`, `mo:`/`tg:`/`to:`/`osl:`, an inert key). The home layer with explicit rows keeps the guarantee that backspace, space and enter exist.
- **View.** `NativeKeyboardView` keeps `keymapLayer` (`to:`/`tg:`), `heldLayer` (`mo:`, ended by its own pointer's release or a cancel), `oneShotLayer` (`osl:`, ended by the next typing key). Effective layer = held, else one-shot, else toggled. Layers reset to home on a new field, when the window is hidden, and on every `applyPrefs`. Glide is off on a non-home layer (`altLayerActive`). A screen-reader click on a `mo:` key acts as a one-shot layer. Not shown under `?123` or the katli lattice.
- **Prefs.** `keymap_v1` (string, canonical JSON) and `keymap_on` (boolean) in `PrefTypes`; `PrefSanitizer` drops a keymap that does not validate and rewrites a valid one canonical. They ride in the normal settings export; the Settings import also accepts a standalone `.cpkeymap.json` (stored canonical and switched on). The WebView fallback engine ignores them.
- **Landscape (round 37).** `LandportKeymapPlan.plan` (Android-free) lays a layer out around the trackpad: the grid is split at the column midpoint into the existing left and right clusters (`LandportKey.right`), three rows reuse the live board's own row bands, other row counts share the band. More than 4 rows or 12 columns, or a home layer that is the live board, returns null and the live landscape board stays. `LandportKey.Kind` gained `PUNC` (a literal, typed as written) and `ACTION` (`LandportKey.action`: layer ops, `shift`/`ctrl`/`alt`/`tools`, or inert); both exist only when layers are on. `LandportLayers` (Android-free) owns the `LayerState`, the announcement, the lit rule and the rollover carry; `NativeLandscapeKeyboardView` holds one only when `KbConfig.keymap` is non-null, so with layers off nothing new is reachable. Same rules as portrait: a finger down across a layer change keeps the key it pressed (carried across a layer-change rebuild only), reset on hide, new field, settings read, detach/rotation. A layer that cannot be laid out in landscape is left at once (back to home) so nobody is stranded; `sym` has no landscape equivalent and is inert.
- **Limits.** Chords, tap/hold, snippet, macro and extension actions are reserved for a later `/1` addition. Landscape: at most 4 rows by 12 columns (see above); glide is off on a non-home layer. Chords, tap/hold, snippet, macro and extension actions are reserved for a later `/1` addition. **Not verified on a device**: the code was written and checked without the Android SDK (see the PR for what was and was not run).


## 25. Analytics charts drawn by the ASOC viz-kit

- **What.** The nine chart tiles of Analytics & Trends are ONE offline WebView (`AnalyticsVizView`) that draws a grid of cards with the shared `viz-kit` (ASOC.viz 0.3.0, Apache-2.0; `NOTICE.md` `asoc-viz`). The shell stays native: consent and off states, KPI row, insight banners, range control, word-graph button, the typing test and game buttons, the Data tile. The nine native tiles and `AnalyticsCharts.kt` are kept as the fallback.
- **Files.** `viz.js` and `viz-charts.js` are copied from `shared-libraries/web/viz-kit` into assets by the Gradle task `copyVizKit` (never vendored; `-PvizKitDir=` overrides the source). `assets/analytics-viz.html` is Clackpad's own generic page: it has no text; every string, colour and number arrives in the payload.
- **Payload.** `AnalyticsVizPayload` (Android-free, JVM-tested) builds `{tone, ink, ground, lang, columns, labels, cards:[{id,title,caption?,desc,kind,data,opts?,empty?,select?,legend?}]}` from `AnalyticsSnapshot` through a string resolver. Untrusted strings (words, app labels) are JSON string values only (`VizJson` escapes `< > & '` and U+2028/9 too); the host hands the JSON to the page as one quoted literal in `AnalyticsViz.render("...")`, the page `JSON.parse`s it and sets text with `textContent`.
- **Mapping.** typing `line`; top words `bars` (tap opens the Dictionary through `openWord`); apps `bars`; languages `fan` sweep 360; mistakes `fan` sweep 360; lookups `bars`; tests `line`; own words `bars` (three textures); activity `line` with `step` (one count per day; the kit's `calendar` hard-codes English month and weekday names, and 14 days is only two columns).
- **Containment.** `Feature.ANALYTICS_VIZ`. No WebView, a failed page (error, 404, `AnalyticsViz.render` not "ok"), no height within 10 s, or a dead renderer => `AnalyticsVizView` calls back once and the screen redraws with the native tiles. A build without the kit files (`AnalyticsVizHost.available` false) draws the native tiles without counting a failure.
- **Lockdown.** Same pattern as the word graph: JS on, no file/content access, no DOM storage, `blockNetworkLoads`, no cache, only `analytics.clackpad.local/{analytics-viz.html,viz.js,viz-charts.js}` answered (404 for any other path, 403 for any other host, never null), a CSP of `default-src 'none'`, `onRenderProcessGone` handled, links never navigate, a bridge `ClackpadViz` with exactly `onHeight(px)` and `openWord(word)`.
- **Not verified on a device**: WebView rendering on a phone, TalkBack through the WebView's content, memory and start-up cost of the extra WebView, `blockNetworkLoads` together with the intercepted fake host.
