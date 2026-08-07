# Clackpad — Performance budgets

Source of truth for the four P0.3 latency spans and the plan's cross-cutting
budgets (§8.1). **No device numbers exist yet** — this build environment has
no Android device/emulator. The instrumentation is landed and builds clean;
the baseline row below gets filled in once the owner runs the steps in
`docs/MANUAL_TEST_CHECKLIST.md` → "Phase 0 baseline" and pastes back
`scripts/parse_metrics.sh`'s output.

## Spans (from `CLACKPAD_BUILD_PLAN.md` §8.1 / P0.3)

| Span | Start | End | Budget | Baseline (device-pending) |
|---|---|---|---|---|
| Cold start | `onCreateInputView` | JS posts `ready` (first `applyConfig` completes) | < 400 ms | — |
| Touch→character | WebView `ACTION_DOWN` | `commitText`/`typeKey` returns | p95 < 50 ms, ceiling 100 ms | — |
| Frame time (typing/trackpad) | JS `requestAnimationFrame` delta | — | < 16 ms, target ~10 ms app work | — |
| Glide decode | JS stroke end (`decodeGlide` call) | candidate list ready (`decodeGlide` returns) | < 5 ms (plan cites ~0.2 ms prior) | — |

## How the baseline gets captured

See `docs/MANUAL_TEST_CHECKLIST.md` → "Phase 0 baseline" for the exact `adb`
commands. In short:

```bash
adb logcat -c
adb logcat -s ClackMetric -d > /tmp/clack_metrics.log
./scripts/parse_metrics.sh /tmp/clack_metrics.log
```

Everything is gated on `BuildConfig.CLACKPAD_DEBUG_METRICS` /
`CFG.debugMetrics` — release builds emit nothing and pay nothing.

## Other cross-cutting budgets (plan §8.1) — status

| Metric | Budget | Status |
|---|---|---|
| Deterministic proofread pass (P6.2, on-demand) | < 5 ms | Implemented as a small number of single-pass regex replacements over the on-screen sentence (`deterministicProofread()`, keyboard.html) — not yet device-timed, but bounded by design (no loops beyond the repeated-word collapse's fixed-point regex, which only re-runs while it's still finding a match on already-short input). Runs on-demand (button tap), never on the keystroke path. |
| Trackpad drag-select granularity flush (P5.2) | ≤ 1 `extendSelection` bridge call batch per animation frame | Implemented via `flushSelDrag()`'s `requestAnimationFrame` gate — by construction, not measured; feel/smoothness is device-only, unverified (see `docs/MANUAL_TEST_CHECKLIST.md` P5.2). |
| Autocorrect per word | < 5 ms (baseline ~2.96 ms per plan) | Existing `autocorrectWord()` (keyboard.html:2386 — re-grep, line drifted across phases) not yet harness-timed — candidate for P0.4's `tests/` if this becomes a real bottleneck on-device. |
| Memory growth over 30 min session | ~0 (no leak) | Device-only, unverified |
| Memory after opening every tools tab | flag if > baseline + 40 MB | Device-only, unverified |

## Revision log

- 2026-08-06 — P0.3 instrumentation landed (span plumbing + `parse_metrics.sh`
  smoke-tested against synthetic log lines). No real-device numbers yet.
- 2026-08-07 — Phases 1-7 landed (safety net, privacy hardening, platform
  compliance, accessibility, trackpad moat, typing intelligence, power-user
  surface). None of this work touched the four P0.3 span instrumentation
  points themselves; the plan's own ground rule ("never regress typing
  latency") was maintained by design at every phase — see each phase's
  `docs/ARCHITECTURE_NOTES.md` section for the specific latency reasoning
  (e.g. P5.2's rAF-coalesced bridge calls, P6.1's word-boundary-only
  learning hook, P6.4's memoized calibration lookup). Still no real-device
  numbers for any row in this file — that remains the single biggest
  pending item before this build-out can be called verified rather than
  just "implemented and reasoned about."
