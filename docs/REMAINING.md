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
