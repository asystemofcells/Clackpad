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

## Explicitly deferred / not built, with reasoning

- **P6.1 contacts-import path** — the plan itself reserves this behind a 🛑:
  "Ask before implementing the contacts path — it adds a runtime permission to
  an app whose whole pitch is 'no data collected'." Not building until asked.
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
