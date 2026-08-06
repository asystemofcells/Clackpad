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
| Proofread pass (visible sentence) | < 5 ms | Not yet implemented (P6.2) |
| Autocorrect per word | < 5 ms (baseline ~2.96 ms per plan) | Existing `autocorrectWord` (keyboard.html:1867) not yet harness-timed — add to P0.4's `tests/` |
| Memory growth over 30 min session | ~0 (no leak) | Device-only, unverified |
| Memory after opening every tools tab | flag if > baseline + 40 MB | Device-only, unverified |

## Revision log

- 2026-08-06 — P0.3 instrumentation landed (span plumbing + `parse_metrics.sh`
  smoke-tested against synthetic log lines). No real-device numbers yet.
