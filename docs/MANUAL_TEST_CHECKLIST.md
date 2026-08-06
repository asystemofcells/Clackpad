# Clackpad — Manual Test Checklist

> Every 📱 DEVICE task from `CLACKPAD_BUILD_PLAN.md` lands its exact steps
> here. This build environment has no Android device/emulator — nothing in
> this file has been run by the agent. Sections are added as each phase's
> device-only work lands; check items off as the owner verifies them.

## Phase 0 — baseline

### P0.3 — latency + lifecycle instrumentation baseline

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard, USB debugging on.

1. Clear logcat and start capturing the metric channel:
   ```bash
   adb logcat -c
   adb logcat -s ClackMetric
   ```
2. In a separate terminal, run the parser against a live or saved log:
   ```bash
   adb logcat -s ClackMetric | ./scripts/parse_metrics.sh
   # or, from a saved capture:
   adb logcat -s ClackMetric -d > /tmp/clack_metrics.log
   ./scripts/parse_metrics.sh /tmp/clack_metrics.log
   ```
3. **Cold start**: switch away from Clackpad to another keyboard, force-stop
   the Clackpad app (`adb shell am force-stop com.clackpad.ime.debug`), then
   tap into any text field and switch back to Clackpad. Repeat 10×. Confirm a
   `ClackMetric|cold_start|<ms>` line per run.
4. **Touch→character**: type a normal sentence (~50 keystrokes) in a plain
   text field. Confirm one `ClackMetric|touch2char|<ms>` line per commit.
5. **Frame time**: open the trackpad and drag it around for ~10s, then glide-type
   a few words. Confirm `ClackMetric|frame|<ms>` lines throughout.
6. **Glide decode**: glide-type 10 words of varying length. Confirm
   `ClackMetric|glide_decode|<ms>` per stroke.
7. Paste the parser's p50/p95/p99 table back into this conversation — it
   becomes the baseline in `docs/PERF_BUDGETS.md`.

**Debug overlay**: long-press the chin in a debug build (or toggle it in
Settings → Advanced, if a settings toggle was added instead) and confirm it
shows rolling p50/p95 touch→character and the last cold-start time.

- [ ] Baseline numbers captured and pasted back
- [ ] Debug overlay visible and updating live

## Phase 1 — safety net

*(scaffold — filled in when P1 lands)*

## Phase 2 — privacy hardening

*(scaffold — filled in when P2 lands)*

## Phase 3 — platform compliance

*(scaffold — filled in when P3 lands)*

## Phase 4 — accessibility

*(scaffold — filled in when P4 lands)*

## Phase 5 — trackpad moat

*(scaffold — filled in when P5 lands)*

## Phase 6 — typing intelligence

*(scaffold — filled in when P6 lands)*

## Phase 7 — power-user surface

*(scaffold — filled in when P7 lands)*
