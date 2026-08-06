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

## Current surface (40 methods, unchanged as of Phase 1)

| Method | Params → Returns | Throws | Privacy implications |
|---|---|---|---|
| `commitText` | `text: String` → `Unit` | — | Commits into whatever field is focused. No gating on password/incognito fields yet (P2.1). |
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
| `clipHistory` | — → `String` (JSON array) | — | **Returns clipboard history contents to JS.** No exclusion for password-field-sourced or secret-shaped content yet (P2.2). |
| `clipDelete` | `text: String` → `Unit` | — | Mutates clipboard history. |
| `clipClear` | — → `Unit` | — | Clears clipboard history. |
| `openSettings` | — → `Unit` | — | none |
| `startVoice` | — → `Unit` | — | Toggles on-device voice dictation; no exclusion for password/incognito fields yet (P2.1). |
| `vibrate` | `type: String = "key"` → `Unit` | — | none |
| `aiSupported` | — → `Boolean` | — | none |
| `aiRequestSupport` | — → `Unit` (async `onAiSupport`) | — | none |
| `textBeforeCursor` | `n: Int` (clamped 1–2000) → `String` | — | **Returns field content to JS**, used as AI context. No password/incognito exclusion yet (P2.1). |
| `textAfterCursor` | `n: Int` (clamped 1–2000) → `String` | — | Same as above. |
| `aiRewrite` | `text: String, tone: String` → `Unit` (async `onAiRewrite`/`onAiError`) | — | May route to a BYO remote endpoint (opt-in, user-configured) — the one legitimate network egress path besides Tenor GIF search and ML Kit model download. On-device/local-model paths never leave the device. |
| `aiComplete` | `context: String` → `Unit` (async `onAiComplete`) | — | Same routing/privacy notes as `aiRewrite`. |
| `gifList` | — → `String` (JSON array) | — | Lists locally-imported GIF filenames only; no network. |
| `insertGif` | `name: String` → `Unit` | — | Reads a local file, served via `FileProvider`; path-containment-checked against `gifsDir()`. |
| `insertSignature` | `dataUrl: String` → `Unit` | — | Decodes and writes a local PNG file; no network. |
| `recognizeInk` | `payload: String` → `Unit` (async `onInkResult`) | — | Runs ML Kit Digital Ink recognition on-device; the model itself may require a one-time download (the one legitimate ML Kit egress path). |

**None flagged as unused** — every method has at least one JS call site
(cross-checked in Phase 0 recon). Nothing removed this phase.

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
