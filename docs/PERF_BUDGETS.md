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
| **P8 floating mode — composition cost** | **no number yet** | Floating grows the IME window to full display height for as long as the keyboard is up, so the system composites a **full-screen translucent surface** instead of the ~23 % of the screen the docked window covers. This is a deliberate trade: a window sized to hug the keyboard would need a `WindowManagerService` relayout IPC *per drag frame*, so constant window geometry was chosen for drag smoothness and to keep inset churn away from the focused app. Real GPU/composition and battery cost is device-only and **completely unmeasured** — see `docs/MANUAL_TEST_CHECKLIST.md` §14 (Phase 8) for the 10-min floating-vs-docked comparison that would fill this in. If it proves expensive, the escape hatch is the rejected "resize the window on every drag frame" model: worse drag smoothness, cheaper idle. Costs nothing while floating is off (the default). |

## P8 spans (floating mode) — all device-pending

New `ClackMetric` names, same `BuildConfig.CLACKPAD_DEBUG_METRICS` gating as
everything above (the `SystemClock` reads themselves are guarded too, so release
builds pay nothing):

| Span | What it measures | Budget | Baseline (device-pending) |
|---|---|---|---|
| `float_build` | construct + attach the floating frame inside `populateInputView` | no formal budget; should be within noise of a docked build, since it reuses the same warm WebView | — |
| `float_show` / `float_dock` | full `populateInputView` round trip for a mode toggle | user-initiated, so a rotation-sized cost is acceptable | — |
| `float_relayout` | one preset change (or settle-driven relayout) | should be a layout pass only — **no page reload, no `buildPortrait()`** | — |
| `float_drag` | wall-clock duration of one drag gesture | informational | — |
| `float_move` | **mean** cost of one reposition handler call, emitted once at drag end (deliberately not per frame, so the drag path never logs at 60 Hz) | ≪ 16 ms | — |

The rule that matters most here is the pre-existing one: **`touch2char` p95 while
floating must not be worse than docked.** That check is item 14 in the Phase 8
manual checklist.

## P8.1 — typed-content recovery buffer

**P8.1 adds ZERO IPC and ZERO new `handler.post` calls to the delete and commit
paths. The backspace auto-repeat floor is unchanged.** This is the design
constraint that shaped the feature, not a happy accident, so it is recorded as a
budget rather than a note:

- `keyboard.html`'s `delTick` bottoms out at a **26 ms** repeat interval —
  roughly **38 `deleteBack()` calls per second**, each already one
  `handler.post` + one `deleteSurroundingText` binder round trip. A recovery
  buffer that re-fetched the deleted character with `getTextBeforeCursor(1,0)`
  would have **doubled the synchronous IPC on the hottest path in the app**.
- Instead every capture reads a substring of an in-process `StringBuilder`
  (`authoredTail`) and each hook rides the `handler.post` that was already
  happening. `deleteWord`/`deleteLine` likewise need only the *length* they had
  already computed, so `BoundScan` did not have to be widened.
- The only new synchronization is one **uncontended** `synchronized(recoveryLock)`
  per capture (see `ARCHITECTURE_NOTES.md` §11.7.6 — a deliberate improvement on
  `clipHistory`'s unsynchronized cross-thread access, not an inconsistency).
- No JS typing path changed at all. `typedBuffer` and `doDeleteBack` are
  untouched.
- When the feature is **off** (the default), `recoveryArmed()` short-circuits on
  a `@Volatile` field read before any work happens — so the shipped default
  costs one boolean test per commit, per delete, **and per `onUpdateSelection`**.
  That third path is named explicitly because the first build got it wrong:
  `lastLedgerEditMs` is only stamped *inside* the capture hooks, i.e. behind
  their own `recoveryArmed()` gate, so with the feature off it stayed 0 forever
  and `onUpdateSelection`'s 250 ms staleness test was vacuously true —
  `clearAuthored()`'s `synchronized` block ran on every selection update (one per
  keystroke), ahead of the pre-existing `lastSelfEditMs` early return. Tens of
  nanoseconds against a millisecond-scale budget, so **not** a measurable
  regression, but it was dead code in the shipped configuration and it made this
  bullet inaccurate. The hook now shares the capture hooks' `recoveryArmed()`
  gate; see `ARCHITECTURE_NOTES.md` §11.7.10 item 4 for why skipping the clear
  while disarmed is provably safe.
- The **scheduled TTL sweep** (§11.7.10 item 3) is armed only inside
  `pushRecoveryLocked`, i.e. only when an entry is actually created — a rare,
  already-expensive moment — never per keystroke, and each arming replaces the
  previous pending message. Zero cost on the typing path, and zero cost at all
  when the feature is off.

| Span | What it measures | Budget | Measured |
|---|---|---|---|
| `recovery_capture` | **mean** cost of one ledger append/loss record, emitted once when a coalescing window seals (deliberately not per backspace tick, so the delete path never logs at 38 Hz) | ≪ 1 ms; realistically µs — if this is ever visible against `touch2char`, the design is wrong | — |
| `recovery_read` | one `recoveryHistory()` call: seal + purge + JSON build | user-initiated (opening the Recovery tab), so a panel-build-sized cost is fine | — |

Both spans, **and their timestamp reads**, are behind
`BuildConfig.CLACKPAD_DEBUG_METRICS` — guarding only the emit would still leave
release builds paying for `System.nanoTime()` on the delete path.
`tests/recovery-source.test.js` asserts this rather than trusting review.

Device checks: Phase 8 checklist §10.8 (held-backspace feel, and `touch2char`
p50/p95 with recovery on vs. off).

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
- 2026-08-07 — P8 (floating keyboard mode) landed. Adds the five `float_*`
  spans above and one unmeasured cross-cutting cost (full-screen translucent
  IME surface while floating). The docked typing path is unchanged apart from
  a single boolean test per window traversal in the new `onComputeInsets`
  override. Still no real-device numbers anywhere in this file.
- 2026-08-07 — P8.1 (typed-content recovery buffer) landed. Adds the two
  `recovery_*` spans above. **No change to the delete/commit path's IPC or
  `handler.post` count**, and no JS typing path touched. Still no real-device
  numbers anywhere in this file.
- 2026-08-07 — P8/P8.1 adversarial-review follow-up. No new spans. Two
  perf-relevant changes: `onUpdateSelection`'s ledger clear is now gated on
  `recoveryArmed()` (the "one boolean test" bullet above is accurate again),
  and `pushRecoveryLocked` arms a single `handler.postDelayed` TTL sweep —
  off the typing path by construction, since it fires only when an entry is
  created. The two new commit variants (`commitPastedText`, `restoreChar`)
  are panel/gesture paths, not the key path; `commitPastedText` deliberately
  emits **no** `touch2char` sample, because a tools-panel tap that inserts a
  stored clip is not a keystroke and sampling it would pollute the p50/p95
  this file is defended with. Still no real-device numbers anywhere here.
