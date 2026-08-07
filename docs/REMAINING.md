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
- P1.1 renderer-crash recovery (1st/2nd rebuild-in-place, 3rd→permanent fallback)
- P1.2 fallback keyboard (visual/interactive correctness of `FallbackKeyboardView`)
- P1.3 WebView pre-warm (actual cold-start improvement; **resident-memory delta — if a real device shows the pre-warmed WebView costing more than ~20MB RSS over baseline, that needs to come back for a decision per the plan's own stated threshold, not ship silently**)
- P1.4 lazy dictionary fetch (file:// `fetch()` reliability across WebView/API-level versions; a failure degrades to an empty word list rather than crashing, but the happy path — a second language actually working after being selected — is unverified)
- P3.1 keyboard sizing across window shapes (split-screen, landscape 3-button-nav insets, unfolded foldables) and the one-shot first-build width-correction listener (no thrash across repeated rotation/split-screen toggles)
- P3.2 predictive-back navigation in `SettingsActivity` (nested-section back, home-screen back) — functionally identical to the pre-P3.2 `onBackPressed()` path on this build (see below), so risk is low, but unverified interactively in this environment
- P4.1 TalkBack support — the entire manual TalkBack pass in
  `docs/MANUAL_TEST_CHECKLIST.md`'s Phase 4 section. `scripts/a11y_audit.mjs`
  (wired into `npm test` via `tests/a11y-audit.test.js`, baseline 23) is a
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
currently reports 23 interactive-looking elements without role/aria-label,
all inside this panel (see `tests/a11y-audit.test.js`'s `BASELINE = 23` —
a regression guard so this number can't silently grow, not a target to
leave alone). This is real, sizeable follow-up accessibility work for
whoever picks up the tools panel next — it was out of scope here only
because P4.1's own task list didn't name it, not because it doesn't matter.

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

## Explicitly deferred / not built, with reasoning

- **P7.3 floating/resizable keyboard mode** — evaluated and deliberately
  NOT built. Real infrastructure exists (`TYPE_APPLICATION_OVERLAY` +
  `windowManager.addView`, `SYSTEM_ALERT_WINDOW` already a granted
  manifest permission with an existing Settings affordance to request it),
  but a full-file recon found `HorizKeebService.showOverlay()` — the
  function that actually creates that overlay window — has **zero call
  sites anywhere in this codebase**. The landscape "overlay" this item's
  own brief assumed was proven-in-production is in fact dead code; the
  real, shipping landscape keyboard is fully docked. This is a genuine
  recon correction, not a restatement of the brief's own framing — it
  means extending this mechanism for a NEW draggable/resizable mode would
  mean building on top of never-exercised code, materially riskier than
  assumed, for a feature class (IME floating windows) that already has a
  well-known failure mode (touch/focus routing breaking core typing) and
  in a build environment with no device to verify against before shipping.
  Full reasoning, including what a future pass would need to do this
  safely (prove out the existing overlay path for its CURRENT landscape
  use first, on a real device, before layering anything new on it), in
  `docs/ARCHITECTURE_NOTES.md` §11.3.
- **P7.5 undo/content-recovery history** — evaluated and deliberately NOT
  built. Every existing "derived from typing" store in this app (P6.1
  learned-word frequency counts, P6.4 geometric touch offsets, P2.2
  explicitly-user-copied clip history) is a materially weaker/narrower
  signal than what a real recovery buffer needs: verbatim, recoverable,
  recently-typed TEXT — the first store of its kind in this app, not an
  incremental extension of an existing one. Also found: the most available
  trigger design (snapshot on field blur/switch) would capture the FULL
  field content, not just what this keyboard typed, which is a bigger and
  more surprising footprint than intended; and the feature is in tension
  with itself — a deliberate delete-before-send is a real, common reason
  text disappears, which this would work directly against. No trigger
  design was found that's both narrowly correct AND fully reasoned through
  in the time available, and this build environment has no device to
  verify the masking/gating actually behaves correctly before shipping —
  a materially higher-stakes gap for a feature that stores raw content
  than for P7.3's window-routing risk. Full reasoning, including the bar a
  future attempt should clear (matching or exceeding `ClipSensitivity.kt`'s
  existing masking treatment, Kotlin-side privacy gating at the point of
  capture, exclusion from the Settings backup dump, mandatory device
  verification before shipping), in `docs/ARCHITECTURE_NOTES.md` §11.5.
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
- **`targetSdk` 36 bump (P3.2)** — left at 34 by default; the plan reserves the
  decision behind a 🛑 (compliance/store-listing consequences). The
  `OnBackInvokedCallback` migration landed in `SettingsActivity` as part of
  Phase 3 (SDK-gated, API 33+, registered alongside the existing
  `onBackPressed()` fallback), independent of the targetSdk decision, per the
  plan's own "implement the callback path either way" instruction — but it's
  dormant in this build: the system only dispatches to a registered
  `OnBackInvokedCallback` when `android:enableOnBackInvokedCallback` is `true`
  in the manifest, which stays unset (defaults to `false` at `targetSdk` 34)
  and is bundled with this same reserved targetSdk-36 decision, not flipped
  independently. `GameActivity`/`TypingGameActivity` needed no changes (no
  existing back override; default finish() behavior is preserved
  automatically under predictive back). `HorizKeebService`'s tools/AI panels
  have no back-wiring, before or after — confirmed nothing to migrate there
  (see `docs/MANUAL_TEST_CHECKLIST.md` P3.2 for the full investigation).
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
