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
| `keyboard.html` ~700 KB | **275,188 bytes** (~275 KB), 4,672 lines |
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
| 37 | `gifList(): String` | Imported GIF filenames, JSON array. |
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

### 11.3 P7.3 — floating/resizable mode: DEFERRED, with a recon correction

**This is the one item in Phase 7 where recon handed down a claim that
turned out to be materially wrong, and the correction changes the whole
risk calculus.** The task brief for this item asserted: *"read how the
existing overlay mechanism keeps InputConnection routing correct today (it
must, since the landscape overlay already works)."*

**That's not true.** `HorizKeebService.showOverlay()` — the function that
actually calls `windowManager.addView(kbView, landParams())` to put a real
`TYPE_APPLICATION_OVERLAY` window on screen — has **zero call sites**
anywhere in this codebase, verified by a full-file grep of
`HorizKeebService.kt` (its only other appearance is inside its own
neighbor's doc comment, which itself describes an aspirational design that
the actual `populateInputView()` code doesn't implement). `hideOverlay()`
IS called, in several cleanup paths (`onFinishInput`, `onDestroy`, etc.),
but as a defensive no-op — `overlayShown` is always `false` because nothing
ever sets it true via a real `showOverlay()` invocation. The actual,
shipping landscape keyboard is fully **docked**: `populateInputView()`
always builds `mainView` via `obtainKeyboardWebView("landport", …)` and
`c.addView(mainView, …)` into the ordinary `TYPE_INPUT_METHOD` input-view
window — the exact same mechanism portrait uses, just a different HTML
`mode=` query param. `onCreateInputView()`'s own doc comment ("the visible
keyboard is drawn in two full-height overlay windows... the IME's own input
view is just a 1px placeholder") describes a mode this app does not
currently run in.

In other words: `TYPE_APPLICATION_OVERLAY` + `windowManager.addView` is
real, compiles, and (per `canOverlay()`/`Settings.canDrawOverlays()` plus
`SettingsActivity`'s existing "Allow display over other apps (optional)"
checklist row) has a working permission-grant path already wired to a user
affordance — but it has **never actually run in production in this app**.
Building a NEW draggable/resizable floating mode on top of it would mean
extending genuinely untested, never-exercised code, not a proven mechanism
— the opposite of the recon's framing.

**Why this matters for the specific risk this item's own instructions
flagged**: IME floating windows have a real, well-documented failure mode
where a `TYPE_APPLICATION_OVERLAY` window's touch handling and the actual
`InputConnection`-bound window's focus can get out of sync, breaking core
typing. The one thing that would make extending this mechanism low-risk is
if it already had a proven track record in this exact app under real
device use — and it doesn't. There is also no device/emulator anywhere in
this build environment, so the empirical fallback ("build it carefully,
verify it doesn't regress typing on a real device before calling it done")
isn't available either. Stacking "genuinely first-use code path" on top of
"cannot be empirically verified before this phase ships" for a feature this
brief itself calls "the riskiest item in this phase" is exactly the
combination the brief's own instructions say to defer on: *"If it's not
achievable without real risk to typing reliability in the time you have,
DEFER it... a well-reasoned deferral is a fine outcome here."*

**What a future pass would need, to do this safely**: (1) first spend a
pass actually turning on `showOverlay()`/`hideOverlay()` for the EXISTING
landscape case (replacing the current docked landport build) as a
standalone, device-verified change, so the overlay mechanism has a real
production track record before anything new is layered on it; (2) only
then extend it to a draggable/resizable floating mode — likely: keep
`onCreateInputView()`'s docked window as a minimal/collapsed anchor (so
Android's normal IME lifecycle, focus, and `InputConnection` establishment
are completely untouched — this is the part that must never regress), add
a SEPARATE `FLAG_NOT_FOCUSABLE` `TYPE_APPLICATION_OVERLAY` window carrying
the actual visible/draggable keyboard UI (bridge calls already route
through `currentInputConnection` regardless of which WebView/window
initiated them, per every existing `@JavascriptInterface` method — this
part of the design is genuinely sound), with drag-to-reposition via
`WindowManager.LayoutParams.x/y` + `updateViewLayout()` and 2-3 fixed size
presets (not freeform resize, per the brief's own "plenty" bar); (3) a
mandatory device pass confirming typing reliability is unaffected BEFORE
shipping, given the stakes. None of this was attempted this pass — see
`docs/REMAINING.md` for the tracked deferral.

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

### 11.5 P7.5 — backup verification, and the undo-history deferral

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

**Undo/content-recovery half — evaluated and deliberately NOT built.** The
brief's own framing already flagged the bar this needed to clear: *"if the
privacy/scope tradeoffs don't clearly clear that bar in your judgment, it
is completely fine to defer this — a half-built, under-gated content-
recovery buffer would be a real regression against this whole project's
privacy posture, worse than not building it."* It doesn't clear that bar,
for reasons genuinely distinct from every other "derived from typing"
store this app already has:

- **P6.1's learned words are frequency counts, not text.** They cannot
  reconstruct what the user actually typed, in what order, or in what
  sentence. **P6.4's touch calibration is a per-letter geometric offset**
  with no sequence/content information at all. **P2.2's clip history
  captures only what the user explicitly, deliberately copied** — an
  opt-in action with its own already-substantial sensitivity-classification
  and reveal-tap-masking machinery (`ClipSensitivity.kt`) built specifically
  because THAT weaker case still needed it. An undo/recovery buffer, by
  definition, would store **verbatim recently-typed text the user is
  recoverably keeping around** — the first store of its kind in this app,
  a full step up in sensitivity from every existing precedent, not an
  incremental extension of one.
- **The most useful trigger for this feature is in direct tension with
  itself.** A user deleting text they just typed is sometimes an accident
  worth recovering — and sometimes a deliberate "I don't want this to
  exist" decision (typed into the wrong field, typed something and
  reconsidered before sending). A recovery buffer that's actually useful
  for the first case necessarily also defeats the second, silently, unless
  it's scoped and gated with a level of care this pass could not fully
  reason through AND verify (no device to confirm the gating/masking
  actually behaves correctly before shipping — the same class of risk
  P7.3 was deferred over, but here applied to a feature that stores raw
  content rather than just touching window/focus behavior).
- **No clean, narrow trigger design was found that stays honest to "what
  you typed through THIS keyboard."** A field-blur/field-switch snapshot
  (the most naturally available signal, and the same shape clip-history
  already uses) would capture the field's FULL current content — including
  text pasted, autofilled, or already present before this keyboard ever
  touched it, not just what the user typed here — which is a materially
  bigger and more surprising footprint than "recover what I just typed and
  lost." A pure client-side `typedBuffer`-accumulation-plus-large-deletion-
  heuristic design was sketched (see the reasoning trail in this section)
  and is more narrowly correct, but still needs real device feel-testing
  to tune the "was that a significant loss worth saving" threshold — work
  this pass didn't have a way to validate.

If a future pass revisits this, the bar to clear should match or exceed
`ClipSensitivity.kt`'s existing masking/reveal-tap treatment (arguably a
stronger bar, given the involuntary-capture concern above), plus: bounded
size (a handful of entries, not a log), `!currentPrivateMode`- and P2.4-
force-incognito-gated at the point of capture (mirroring `learnWord`'s
Kotlin-side enforcement, not just a JS-side check), excluded from
`configJson()`'s backup dump (device/session-scoped, same reasoning as
P6.4), and — given the elevated stakes of a gating bug in a feature that
stores raw content — real device verification of the masking/gating before
it ships, not just before-and-after code review. See `docs/REMAINING.md`
for the tracked deferral entry.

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
