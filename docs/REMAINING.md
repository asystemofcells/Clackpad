# Clackpad — Remaining / deferred work

> Running log per `CLACKPAD_BUILD_PLAN.md` §11. Anything landed in code but
> **unverifiable without a real device** goes here too, even though it's not
> "deferred" in the traditional sense — it's shipped-but-unconfirmed.

## Device verification pending (all phases so far)

Nothing in this build environment has a real Android device/emulator. Every
📱 DEVICE item across every landed phase is implemented and builds/compiles
clean, but only static-verified — not run. Full steps are in
`docs/MANUAL_TEST_CHECKLIST.md`, organized by phase. As of Phase 1, pending
device verification:

- P0.3 latency baseline capture (cold start / touch→char / frame / glide spans)
- **P8.1 typed-content recovery buffer — the whole privacy-gating matrix.**
  `docs/MANUAL_TEST_CHECKLIST.md` §10.1 is a *precondition*, not a regression
  pass: `docs/ARCHITECTURE_NOTES.md` §11.5's re-entry checklist made real-device
  verification of the masking/gating a condition of building this at all, and it
  is the one item of the six that could not be met here. Nothing is captured in a
  password field, an incognito tab, or a P2.4 force-incognito app **by
  construction and by source-level test, but not by observation.** Default-OFF is
  the mitigation, not a substitute.
- P1.1 renderer-crash recovery (1st/2nd rebuild-in-place, 3rd→permanent fallback)
- P1.2 fallback keyboard (visual/interactive correctness of `FallbackKeyboardView`)
- P1.3 WebView pre-warm (actual cold-start improvement; **resident-memory delta — if a real device shows the pre-warmed WebView costing more than ~20MB RSS over baseline, that needs to come back for a decision per the plan's own stated threshold, not ship silently**)
- P1.4 lazy dictionary fetch (file:// `fetch()` reliability across WebView/API-level versions; a failure degrades to an empty word list rather than crashing, but the happy path — a second language actually working after being selected — is unverified)
- P3.1 keyboard sizing across window shapes (split-screen, landscape 3-button-nav insets, unfolded foldables) and the one-shot first-build width-correction listener (no thrash across repeated rotation/split-screen toggles)
- P3.2 predictive-back navigation in `SettingsActivity` (nested-section back, home-screen back) — functionally identical to the pre-P3.2 `onBackPressed()` path on this build (see below), so risk is low, but unverified interactively in this environment
- P4.1 TalkBack support — the entire manual TalkBack pass in
  `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 4 section. `scripts/a11y_audit.mjs`
  (wired into `npm test` via `tests/a11y-audit.test.js`, baseline 21) is a
  static heuristic only, not proof a screen reader can actually use this
  keyboard — treat P4.1 as unverified until a human runs the checklist on a
  real device.
- P4.2 reduced motion + touch-target feel — the entire manual pass in
  `docs/MANUAL_TEST_CHECKLIST.md`'s new P4.2 section (does "Remove animations"
  actually stop the glow/trail/pulse effects on real hardware; does the
  minimum-settings combination still feel tappable). The dp numbers in
  `docs/ARCHITECTURE_NOTES.md` §6.6 are computed from the code's own geometry
  formulas, not measured on a device.
- P6.1 local personalization — whether learned words actually surface in
  suggestions/autocorrect as expected, whether private-mode/per-app gating
  actually blocks learning (not just display), and the export→clear→import
  round-trip. Full steps in `docs/MANUAL_TEST_CHECKLIST.md`'s new Phase 6
  section.
- P6.2 deterministic proofreading — every rule (repeated-word/double-space/
  punctuation-spacing/capitalization) needs on-device confirmation, plus
  that the ✓/✦ buttons are truly mutually exclusive on real hardware (this
  build environment can't produce a device that both has and lacks a
  Gemini-Nano-eligible chipset to compare directly).
- P6.4 adaptive touch calibration — entirely unverifiable without a real
  touchscreen and a human's actual tap-accuracy pattern; this is a FEEL
  item by nature, not something static analysis can confirm. See
  `docs/ARCHITECTURE_NOTES.md` §10.4 for the algorithm and its known
  DOM-paint-order limitation, flagged there as the item most likely to
  need tuning after real device feedback.
  (Phase 5's own device-verification items — P5.1/P5.2/P5.3 — were tracked
  directly in `docs/MANUAL_TEST_CHECKLIST.md` rather than backfilled into
  this list; not repeated/fixed here, out of scope for this phase.)
- P7.1 Dvorak/Colemak layouts — the letter-position math was verified
  programmatically (26 unique letters, correct 10/9/7 row counts — see
  `docs/ARCHITECTURE_NOTES.md` §11.1), but whether the compacted mapping
  actually FEELS usable to a real Dvorak/Colemak typist on this physical
  key grid is unverifiable without one. Full steps in
  `docs/MANUAL_TEST_CHECKLIST.md`'s new Phase 7 section.
- P7.2 recent-emoji tray — the MRU list logic (cap, de-dup, ordering,
  `!PRIVATE_MODE` gating) is unit-testable in principle but not currently
  covered by `npm test` (no new test added this pass — see the "not
  covered by npm test" note below); real-device confirmation needed that
  taps from all three emoji-commit sites (magnified strip, key-grid tap,
  landscape strip) correctly land in the tray and that it survives a
  WebView rebuild (rotation, renderer crash recovery) since it's read
  fresh from `localStorage` at each page load.
- P7.4 automatic reduced-motion in Battery Saver — the `PowerManager.
  isPowerSaveMode()` read and the `ACTION_POWER_SAVE_MODE_CHANGED`
  broadcast receiver both compile clean and follow the exact pattern of
  the already-shipped (if still itself device-unverified — see the P4.2
  entry above) OS "Remove animations" `ContentObserver`, but live
  confirmation that toggling Battery Saver mid-session actually silences
  the animations, and that the new opt-out toggle actually suppresses it,
  needs a real device. Full steps in `docs/MANUAL_TEST_CHECKLIST.md`'s new
  Phase 7 section.
- **P8 floating keyboard mode — the largest unverified item in this list, and
  the only one that touches a new framework surface.** The whole design rests
  on `onComputeInsets` reporting `contentTopInsets = visibleTopInsets =
  <window height>` while floating, so host apps neither resize nor pan for a
  floating keyboard. That is the documented purpose of the field, the
  framework's own default uses the same value when the input view is hidden,
  and every shipping third-party floating IME (Gboard, Samsung, SwiftKey)
  demonstrably achieves this with no `SYSTEM_ALERT_WINDOW` grant — but
  `ImeInsetsSourceProvider` was rewritten in Android 11 and **nothing here has
  ever run on hardware.** `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 8 §1 is a
  go/no-go gate that must pass before anything else in that section is worth
  running. Mitigating context: the feature is opt-in and default-off, the
  docked path is `super()` plus one boolean test per traversal, and a bad
  outcome is "apps lay out oddly while a keyboard the user deliberately turned
  on is floating" — recoverable in one tap, not an `InputConnection` failure.
  Also unverified and device-only: touch fall-through timing on the first tap
  after show, OEM IME-window height clamps, split-screen touchable-region
  cropping, gesture-nav `NavigationBarController` interaction, and the
  full-screen-translucent-surface battery/thermal cost.

**`npm test` coverage added this phase**: `tests/layouts.test.js` — a
regression guard (not just a one-off check) that pulls the `LAYOUTS`
literal directly out of `keyboard.html` (a small standalone marker-based
slice, deliberately NOT routed through `scripts/extract_logic.mjs`'s
shared logic-extraction pipeline, since `LAYOUTS` is a plain data literal
with no DOM/runtime dependency to strip out) and asserts every layout
(including the two new ones) is a genuine 26-letter, 10/9/7-row partition
of A-Z — same property verified by hand in
`docs/ARCHITECTURE_NOTES.md` §11.1, now enforced on every future change.
6 new tests, baseline `npm test` count moves from 23 to 29.

**Still not covered by `npm test`**: P7.2's `RECENT_EMOJI` MRU logic
(cap/de-dup/ordering/`!PRIVATE_MODE` gating) has no dedicated unit test —
it's small enough it was reasoned through directly rather than extracted,
but a future pass could cheaply add one the same way `layouts.test.js`
does (pull `recordRecentEmoji`/`RECENT_EMOJI` out with a similar marker
slice, or fold it into `scripts/extract_logic.mjs` alongside the existing
autocorrect/glide/auto-pair/code-mode blocks if more of this file's logic
ends up needing headless coverage over time). Not attempted this pass —
flagged as a natural extension, not a gap unique to this phase.

## P4.1 scope note — tools panel accessibility deferred

P4.1 covered every key-builder path the plan enumerates for the main typing
surface: portrait letters/symbols/numpad (`mkBBkey`, the numpad button
builder), landscape split halves (`mkLPKey`, `buildLandPort`/
`buildLandPortLinear`), the suggestion strip (now `role="listbox"`/
`role="option"`), and all shift/alt/mode-toggle keys (state-synced
`aria-pressed`/`aria-label`) — see `docs/BRIDGE.md`'s Phase 4 entry and
`docs/MANUAL_TEST_CHECKLIST.md`'s Phase 4 section.

**Deliberately out of scope for P4.1**: the tools/clipboard panel's internal
UI — clipboard history cards, the pin/delete controls added in P2.3, the
GIF grid, the symbols-tab grid, the voice-dictation mic, and the
Settings-preview-only chin-sticker drag editor. `scripts/a11y_audit.mjs`
currently reports 21 interactive-looking elements without role/aria-label,
all inside this panel (see `tests/a11y-audit.test.js`'s `BASELINE = 21` —
a regression guard so this number can't silently grow, not a target to
leave alone). This is real, sizeable follow-up accessibility work for
whoever picks up the tools panel next — it was out of scope here only
because P4.1's own task list didn't name it, not because it doesn't matter.

**23 → 21, and a warning about what the number can and cannot tell you.** The
P8/P8.1 review follow-up labelled the panel's **tab factory** (`mkTab` in
`buildClipboard`), which carries all nine tabs at once. Worth internalising
before trusting this baseline again: the audit keys on the **variable name** an
element is built under, so every tab collapsed into a single `t` finding — which
means P8 and P8.1 each added a new interactive tab node ('Float', 'Recovery')
and the count could not move. A flat count is not evidence that new elements are
labelled. The remaining 21 are genuinely distinct nodes (clip cards' pin
control, the GIF/symbol grids, the search box, the voice mic, the sticker drag
editor), and they are still the deferred work described above.

Also explicitly deferred per the plan's own text ("expose the P5 editing
commands as labeled buttons when a screen reader is active"): Phase 5
(trackpad text-editing commands — select word/line, delete word, etc.)
hasn't been built yet in this codebase, so there's nothing to expose yet.
The existing landscape trackpad/joystick control got a baseline
role/aria-label of its own so it isn't a silent gap in the meantime, but
the real P5-commands-as-buttons work is blocked on Phase 5 landing first.

## P4.2 follow-up — found but out of scope

- **Landscape row height ignores `CFG.keyH` entirely.** `buildLandPortLinear`/
  `buildLandPort`'s row-height constants (`R1HL=108, R2HL=104, R3HL=108`) are
  never multiplied by `keyH`, unlike portrait's `R1H_CUR=Math.round(112*kh)`
  etc. — the "Key Height" Settings slider silently does nothing while the
  keyboard is in landscape. P4.2's task list named "the tools panel and AI
  panel" as the scale-verification surfaces, not landscape, so this wasn't
  fixed here; also, fixing it properly requires updating
  `HorizKeebService.LANDPORT_CANVAS_H` (a hardcoded `390.0` with a kdoc
  explicitly noting it "MUST match keyboard.html buildLandPort() LKH") to a
  `keyH`-aware formula, a bigger and riskier change than this pass's budget.
  See `docs/ARCHITECTURE_NOTES.md` §6.6.
- **Touch targets at the most extreme settings still fall short of ~48dp**,
  even after P4.2's invisible-hitbox expansion (measured +11-26% tappable
  area, not enough to close a ~2.5x gap). Closing it fully would mean the
  hitbox visibly encroaching past the midpoint into a neighbouring key's own
  territory (trading small keys for ambiguous-tap boundaries) or a product
  decision to narrow the one-handed width ceiling / raise the key-height
  floor — out of scope for a CSS-only fix. See the worked numbers in
  `docs/ARCHITECTURE_NOTES.md` §6.6.

## P8 follow-ups — found while building floating mode, deliberately not fixed there

- **P8.1: `deleteWord` / `deleteLine` / `clearField` / `keyCombo` /
  `commitVoiceText` never set `lastSelfEditMs`.** Consequence:
  `onUpdateSelection`'s 250 ms self-edit guard does not fire after any of them,
  so `onCursorContext` clobbers `keyboard.html`'s `typedBuffer` with
  post-operation *field* content (≤80 chars). A pre-existing coherence bug
  affecting autocap and suggestion quality, **observed while building P8.1 and
  deliberately not fixed there**: stamping `lastSelfEditMs` in those methods
  would *suppress* `onCursorContext` after them and thereby change existing
  typing-intelligence behaviour — precisely the kind of change that should not
  ride along inside an unrelated feature under a "never regress typing
  reliability" rule. P8.1 itself is immune (it keeps its own
  `lastLedgerEditMs` clock — see `ARCHITECTURE_NOTES.md` §11.7.6). Fixing it
  needs its own change, with its own autocap/suggestion testing.

- **The dead `TYPE_APPLICATION_OVERLAY` path is now definitively dead — delete
  it in a SEPARATE commit.** P8 chose the tall-IME-window strategy and
  deliberately left `showOverlay()`, `hideOverlay()` (and all six of its call
  sites), `landParams()`, `canOverlay()`, `leftStrip`, `rightStrip`,
  `overlayShown`, and `AndroidManifest.xml`'s `SYSTEM_ALERT_WINDOW`
  declaration exactly as it found them — untouched, so a reviewer of the P8
  diff never has to verify a "this deletion is behaviour-preserving"
  equivalence argument on the single most critical file in the app. With P8
  landed there is now **no plausible future consumer** of that code. Removing
  it should also drop the permission from the manifest and revisit
  `SettingsActivity`'s "Allow display over other apps (optional)" checklist
  row, `statusLine()`'s "Display-over-apps:" line and `setupSig()`'s
  `canDrawOverlays` component. Do it on its own, with its own review.
- ~~**Pre-existing WebView leak in `populateInputView`.** `c.removeAllViews()`
  drops the previous `mainView` **without calling `.destroy()`** — a
  WebView/renderer-process leak on every rotation and every mode change. This
  predates P8 (P8 just exercises the path more often, since a float↔dock
  toggle is a full rebuild) and was left alone deliberately: fixing it means
  reasoning about destroy-vs-reuse against the warm-WebView pool and the
  renderer-crash recovery path, which is its own change.~~ **Fixed by the
  312f935 merge** (adopted from the parallel line's 33-bug hardening pass —
  see `docs/ARCHITECTURE_NOTES.md` §13.4 for the fix and why it composes
  cleanly with P8's own additions to the same method). The `metricsOverlay`
  half below is unrelated and still open. The same line also
  orphans `metricsOverlay` without nulling the field (debug builds only; P8
  did fix the *removal* side of that, which now uses the view's real parent).
- **Reload-free rotation while floating** (optimisation, not a bug).
  `onConfigurationChanged` ignores `newConfig` and does a full
  `populateInputView()` teardown+rebuild for every configuration change, which
  reloads the page. Floating already re-derives its size from the shortest
  display side, so a rotation could in principle skip the rebuild entirely and
  just re-run `relayoutFloat()` + `applyFloatPosition()` when nothing but the
  orientation changed. Not attempted: it changes rotation behaviour for the
  docked path too, and there is no device here to confirm the result.
- **P8 itself is entirely device-unverified** — see the "Device verification
  pending" section above and `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 8
  section. The `contentTopInsets` gate check is the go/no-go item.

## P8/P8.1 adversarial-review follow-up — what was fixed, and what remains open

A three-lens review of the P8 + P8.1 working tree produced six
major-or-critical findings and four minor/nit ones; **all were addressed** (see
`ARCHITECTURE_NOTES.md` §11.7.10 and §11.7.5, and `BRIDGE.md`'s follow-up
changelog entry). Two of them were live privacy defects — foreign text entering
the authorship ledger through `commitText`, and the buffer being readable across
apps — and two were first-build-only float defects invisible to any test that
toggles float on from a running keyboard. New device-only checks landed in
`MANUAL_TEST_CHECKLIST.md` §1a (cold-start float sizing and `CFG.floatMode`
staleness), §10.1 #8–#9, §10.2 #13a/#13b/#14a, §10.5 #28a and §10.6 #34a. **All
of them are unverified**, like everything else in P8/P8.1.

Still open after the follow-up:

- **The `onComputeInsets` degenerate branch is still nearly unreachable**, and
  therefore still untested. With `floatSizePx()` fixed it should never produce a
  0-sized frame, so the empty-touchable-region path is a last resort that only a
  future regression can reach. It is now written explicitly and its comment
  matches its behaviour, but nobody has seen it run.
- **`deferFloatWindowSettle()`'s re-arm is bounded at `FLOAT_SETTLE_TRIES = 5`
  by judgement, not measurement.** If some decor never reports a usable height
  within five global-layout passes, the float window keeps the DisplayMetrics
  height estimate — which costs drag range only, never correctness, but the
  number itself is a guess made without a device.
- **Recovery entries are scoped by package string equality.** Apps that report
  no `EditorInfo.packageName` all share the `""` scope. Believed rare and
  strictly safer than the previous unscoped behaviour, but unverified against a
  real app that does this.

## Explicitly deferred / not built, with reasoning

- **armeabi-v7a GGUF/llama.cpp support** — deliberately not attempted. The
  Nooz module this was ported from has never built for armeabi-v7a either;
  doing so here would be genuinely untested territory, not a small
  extension of a known-good port. The owner chose "skip 32-bit" explicitly
  when asked. `:llama-native` is arm64-v8a only; `LocalGgufAi
  .deviceAbiSupported()` gates the UI honestly. See
  `docs/ARCHITECTURE_NOTES.md` §16.2/§16.11.
- **More `.task` catalogue entries** — the license-gating problem (every
  official Google/litert-community Gemma `.task` release returns HTTP 401
  for Clackpad's anonymous downloader) is systemic, not specific to any one
  model. Exactly one verified, ungated, real entry was found and shipped
  (a 270M function-calling model, third-party mirror). See
  `docs/ARCHITECTURE_NOTES.md` §16.5/§16.11.
- **Per-file re-verification of GGUF catalogue entries' licenses** — the 17
  pre-existing GGUF entries' `license` field is a family-level attribution
  (Qwen→Apache 2.0, Phi→MIT, etc. — well-established public facts), not an
  independent per-file check the way the one `.task` entry's URL/license
  was. See `docs/ARCHITECTURE_NOTES.md` §16.6.

- ~~**P7.3 floating/resizable keyboard mode**~~ — **BUILT as P8.** No longer
  deferred. Shipped as a repositionable child view inside the IME's own
  full-height `TYPE_INPUT_METHOD` window, with an `onComputeInsets` override
  publishing a zero-height content inset plus a `TOUCHABLE_INSETS_REGION`
  equal to the float frame — **not** the `TYPE_APPLICATION_OVERLAY` route this
  entry and `ARCHITECTURE_NOTES.md` §11.3 originally sketched. The recon
  correction recorded here (that `showOverlay()` has zero call sites and the
  shipping landscape keyboard is fully docked) remains true and is *why* the
  overlay route was rejected outright rather than merely deprioritised; the
  chosen route needs **no permission, adds no window, and cannot be defeated
  by `filterTouchesWhenObscured` or `setHideOverlayWindows`**. Design,
  rejected alternatives and full risk list: `docs/ARCHITECTURE_NOTES.md`
  §11.3 (superseded/adjudication) and §12 (what was built).
  **Caveat that must not be lost: it has never run on a device.** It is
  opt-in and default-off, and the docked path is untouched, but every item in
  `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 8 section — starting with the
  `contentTopInsets` gate check — ships unverified.

- **~~P7.5 undo/content-recovery history — deferred~~ → BUILT as P8.1.**
  This was deferred with three objections and a six-item re-entry checklist.
  It has now been built, and the objections were designed against rather than
  waived. The design that unblocked it: a Kotlin-side **authorship ledger**
  (`authoredTail`) is the sole data source for every capture, so destructive
  operations report only a *count* and the buffer **cannot contain text the
  keyboard did not author — it has no code path that reads the field.** That
  answers the "a blur snapshot captures the FULL field" objection structurally
  rather than by filtering. Memory-only (not SharedPreferences, not
  `localStorage`), 5 entries, 60s/5min TTL, every entry masked, no pinning,
  **default OFF**. Full record: `docs/ARCHITECTURE_NOTES.md` §11.5 (the
  objections, answered one by one) and §11.7 (the mechanism);
  `docs/BRIDGE.md`'s P8.1 changelog entry for the three new methods.
  **Caveat that must not be lost: re-entry item 5 — real-device verification
  of the masking and gating — was NOT met.** There is no device or emulator in
  this build environment. `docs/MANUAL_TEST_CHECKLIST.md` §10 carries that
  obligation forward; §10.1 in particular is a precondition, not a regression
  pass, and default-OFF is what makes shipping it unverified defensible.

- **P7.1 full user-programmable custom-remap editor** — the plan's P7.1
  text names this as a possible extension beyond fixed layout presets.
  Evaluated and judged a materially larger, open-ended UI/UX surface (a
  full remap-editing screen, validation, import/export of a user-defined
  map) than the "well-defined, low-risk" shape the five fixed presets
  (QWERTY/QWERTZ/AZERTY/Dvorak/Colemak, the last two new this phase) share
  — not attempted. See `docs/ARCHITECTURE_NOTES.md` §11.6.
- **P6.1 contacts-import path** — the plan itself reserves this behind a 🛑:
  "Ask before implementing the contacts path — it adds a runtime permission to
  an app whose whole pitch is 'no data collected'." Not building until asked.
  The personalization store itself (learn from the user's OWN typing,
  bounded/evictable, privacy-gated) was built this phase — see
  `docs/ARCHITECTURE_NOTES.md` §10.1 and `PersonalDict.kt` — with zero
  contacts-list integration, exactly as scoped.
- **P6.1 no explicit "reset touch calibration" control (P6.4)** — the
  rolling 40-sample window per key ages out stale data on its own within
  ~40 more taps of that key, and the applied nudge is capped at 4px, so the
  blast radius of NOT having a manual reset is small. Judged lower priority
  than the rest of this phase's scope; worth adding if real device feedback
  says otherwise. See `docs/ARCHITECTURE_NOTES.md` §10.4.
- **P6.2 "insert missing space after punctuation"** (`"Hello,world"` →
  `"Hello, world"`) — evaluated and rejected as a deterministic-proofread
  rule: too easily wrong for decimals (`"3,000"`), times (`"12:30"`), URLs,
  file paths, and emoticons. The plan's own bar ("wrong more often than
  right is worse than none") isn't clearly met. See `deterministicProofread()`'s
  comment in `keyboard.html` and `docs/ARCHITECTURE_NOTES.md` §10.2.
- **P6.3 separate `proofreader.checkFeatureStatus()` capability probe** —
  `CFG.aiAvailable` is computed from only the REWRITER client's support
  check; the "Fix grammar" chip could theoretically render on a
  (currently-believed-nonexistent) device where AICore offers Rewriting
  but not Proofreading specifically, and would then fail per-tap with a
  clear error message instead of pre-emptively hiding itself. Judged not
  worth a second async capability probe/loading-state for a currently
  hypothetical scenario — see `docs/BRIDGE.md`'s "P6.3 (verification
  pass)" changelog entry for the full reasoning.
- **P6.4 calibration scoped to portrait's standard 3-row QWERTY grid
  only** — landscape's separate `mkLPKey` key builder and the
  context-adaptive extra row (`CFG.adaptiveRow`) are NOT calibrated.
  Extending to those would mean either duplicating the calibration logic
  against a differently-shaped key builder (landscape) or solving the
  per-mode key-identity ambiguity a non-standard row would introduce
  (adaptive row) — both real, scoped-out extensions, not oversights. See
  `docs/ARCHITECTURE_NOTES.md` §10.4.
- **~~`targetSdk` 36 bump (P3.2)~~ — DONE.** The 🛑 the plan reserved this
  behind was a timing call, and Play made it for us: from **2026-08-31** no
  app update may target below 36 (extension window to 2026-11-01). `compileSdk`
  and `targetSdk` are now 36 in both `:app` and `:llama-native`, which forced
  AGP 8.3.2 → 8.13.2 and Gradle 8.6 → 8.14.3 (AGP 8.3 cannot compile against
  API 36; AGP 8.13 needs Gradle ≥ 8.13). The three targeting behavior changes
  that come with it:
  - **Predictive back is now live.** `android:enableOnBackInvokedCallback` is
    `true` in the manifest, so the `OnBackInvokedCallback` Phase 3 registered
    defensively in `SettingsActivity` stopped being dormant and became the only
    back path on API 33+ — at `targetSdk` 36 `onBackPressed()` is no longer
    called at all and `KEYCODE_BACK` is not dispatched. Phase 3's read that
    `GameActivity`/`TypingGameActivity` need no changes held up (no back
    override; default finish() is preserved automatically), as did the finding
    that `HorizKeebService`'s tools/AI panels have nothing to migrate. One
    correction to the Phase 3 code: the exit branch no longer re-enters
    `super.onBackPressed()` from inside the callback — see the kdoc on
    `performBackNavigation`.
  - **Edge-to-edge is mandatory** and Android 15's
    `windowOptOutEdgeToEdgeEnforcement` escape hatch is disabled on Android 16
    devices. Each Activity now consumes its own insets via
    `SystemBarInsets.kt`; `TypingGameActivity` also moved off
    `Theme.DeviceDefault.Light.DarkActionBar`, whose ActionBar lives in the
    decor where content-level inset padding cannot reach it. The IME service is
    deliberately not a client of any of this — it is not an Activity.
  - **Large-screen orientation overrides — accepted, not worked around.** At
    `targetSdk` 36 `android:screenOrientation` is ignored on displays ≥ sw600dp,
    so `GameActivity`'s `portrait` lock no longer holds on tablets and unfolded
    foldables. Left as-is on purpose: the documented opt-out
    (`PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY`) is already announced as
    dead at API 37, so taking it would buy one release of nothing and leave
    debt behind. `GameActivity` already declares
    `configChanges="orientation|screenSize"`, so it reflows rather than
    recreating, and Clackpad is a phone keyboard — phones are under sw600dp and
    are unaffected. **Untested on a real large-screen device** (no tablet in the
    loop); if `game.html` turns out to assume portrait, that is the thing to
    fix, not the manifest.
- **Cloud sync / accounts / any new network egress** — explicit "do not
  build" in the plan (§9, §P7.5). Not on the table regardless of other
  instructions.
- **§9 "do not build" list** — more games/lighting/cosmetic packs, full
  native-script Indic input, a hard Gemini Nano dependency, Gboard/SwiftKey
  AI-suite parity, always-on generative rewriting. None of these are planned.

## Known pre-existing gaps carried forward (not newly introduced)

- Two independently-hand-maintained config JSON builders (`KbConfig.kt` /
  `HorizKeebService.buildConfigJson()`) can drift — see
  `docs/ARCHITECTURE_NOTES.md` §7.1. No shared-schema test exists yet; worth
  adding once a phase touches config more heavily (P6/P7 both add several
  `[CFG]` keys).
- `docs/ARCHITECTURE_NOTES.md` §0 catalogs several other plan-vs-source
  mismatches found in Phase 0 (stale README, dead overlay-window code path
  confirmed in P1.1's recon, 11-not-10 bundled second languages, etc.) — not
  repeated here, see that doc.
