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

### P1.1 — renderer-crash recovery

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard, USB debugging on.

This exercises `HorizKeebService`'s `WebViewClient.onRenderProcessGone`
override and `handleRendererGone()` — killing the keyboard WebView's
*renderer* process (not the app process) should never take Clackpad down
with it. There's no in-app trigger for this (a real renderer crash is an OS
event), so it's induced from the shell.

1. Tap into any text field so the keyboard WebView is showing and its
   renderer process is running.
2. Find that renderer's PID. Its process name is usually
   `<package>:sandboxed_process0` (may vary by device/WebView version —
   list all processes and look for one that references the Clackpad debug
   package or the system WebView provider):
   ```bash
   adb shell ps -A | grep sandboxed_process
   ```
3. Kill it:
   ```bash
   adb shell kill -9 <pid>
   ```
4. **1st crash**: confirm Clackpad does NOT disappear or force-close — the
   keyboard should rebuild itself in place within roughly a second (a brief
   blank/flash is fine) and remain fully usable. Confirm
   `adb logcat -s Clackpad` shows a `WebView renderer process gone (mode=…,
   crash #1 this session)` line, and (debug-metrics build)
   `adb logcat -s ClackMetric` shows `renderer_gone|1.00`.
5. Repeat steps 2–3 a **2nd** time. Confirm the same recovery behaviour and
   a `crash #2` log line / `renderer_gone|1.00` metric.
6. Repeat a **3rd** time. Confirm:
   - A Toast reading "Clackpad switched to recovery mode after repeated
     crashes." appears.
   - The keyboard is now the plain grey P1.2 fallback QWERTY grid (amber
     banner at top), not the normal WebView keyboard.
   - `ClackMetric|renderer_gone|0.00` is logged (no rebuild this time).
7. With the fallback keyboard now showing permanently: tap out of the field
   and back in, and rotate the device. Confirm it keeps showing the fallback
   keyboard rather than trying (and re-crashing) the WebView again.
8. Force-stop and relaunch Clackpad (switch to another keyboard, tap
   `adb shell am force-stop com.clackpad.ime.debug`, switch back). Confirm
   the normal WebView keyboard comes back — the 3-crash counter is
   per-instance and resets on a fresh process.
9. Check `adb shell run-as com.clackpad.ime.debug cat
   /data/data/com.clackpad.ime.debug/shared_prefs/clackpad_prefs.xml | grep
   renderer_crash_total_lifetime` (or just note the logcat lines) — confirm
   the lifetime counter increased across the whole exercise (diagnostic
   only, not user-visible).

- [ ] 1st and 2nd renderer-process kills recover in place, keyboard stays usable
- [ ] 3rd kill switches permanently to the fallback keyboard and shows the Toast
- [ ] Fallback stays engaged across refocus/rotation after the 3rd crash
- [ ] A fresh Clackpad process (after force-stop) resets the crash counter and shows the normal keyboard again
- [ ] `renderer_gone` metrics and `renderer_crash_total_lifetime` pref look correct

### P1.2 — pure-Kotlin fallback keyboard ("Use simple keyboard")

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard.

This exercises `FallbackKeyboardView` wired through
`HorizKeebService.activateFallbackKeyboard("manual_setting")` — the manual
escape hatch. It renders with plain Android widgets and has zero WebView
involvement, so it should come up even if the normal keyboard is completely
broken.

1. Open Clackpad Settings → **Advanced** → **Troubleshooting** and turn on
   **Use simple keyboard**.
2. Tap into any plain text field (e.g. a notes app or a browser address bar).
   Confirm the keyboard that appears is the plain grey QWERTY grid with the
   amber **"Clackpad recovery mode — tap to restart the keyboard."** banner
   at the top — not the normal Clackpad keyboard.
3. **Typing**: tap several letter keys and confirm each one is committed into
   the field in lowercase.
4. **Shift**: tap the ⇧ key once, then tap a few letters — confirm they commit
   uppercase. Tap ⇧ again and confirm it goes back to lowercase. (This is a
   single on/off toggle, not caps-lock — no multi-tap behaviour to check.)
5. **Backspace**: tap ⌫ a few times and confirm it deletes one character per
   tap from the field.
6. **Space / comma / period**: tap `space`, `,`, and `.` and confirm each
   commits correctly with the field's existing text.
7. **Enter**: confirm the Enter key's label matches the field's action (e.g.
   "Return" in a multi-line notes field, "Search"/"Go"/"Send"/"Done" in a
   field that declares one — try a search box and a chat/notes app to see
   both). Tap it and confirm it performs a newline or the field's action
   as appropriate (same behaviour as the real keyboard's Enter key).
8. **Symbols page**: tap the `123` key and confirm the letter grid swaps for
   digits 0–9 plus punctuation (`. , ? ! ' " - / : ; @ ( )`). Tap a few and
   confirm they commit correctly. Tap `ABC` to swap back to letters.
9. **Restart banner**: tap the amber banner. With the setting still on,
   confirm the simple keyboard reappears (expected — the setting forces it
   every time). Turn the setting back off, tap out and back into the field,
   and confirm the normal Clackpad keyboard returns.
10. Rotate the device to landscape and back while the simple keyboard is
    showing (setting still on) — confirm it keeps working without crashing.

- [ ] Simple keyboard appears when the setting is on, in place of the WebView keyboard
- [ ] Typing, shift, backspace, space, comma, period all commit correctly
- [ ] Enter key label matches the field's action and performs the right behaviour
- [ ] Symbols page ↔ letters page swap works both directions
- [ ] Restart banner and turning the setting off both return to the normal keyboard

### P1.3 — WebView pre-warm

Prereqs: a debug build installed, Clackpad enabled and selected as the
active keyboard, USB debugging on. This only reduces *cold-start* latency
(the very first keyboard show after the Clackpad process starts) — it can't
be verified by tapping around in the emulator/UI alone; it needs the same
`ClackMetric` capture used for the P0.3 baseline, plus a memory check, both
compared **before this change** (an APK built from the parent commit) and
**after** (this build).

1. **Cold-start latency, before/after**: for both the pre-P1.3 build and
   this build, repeat the P0.3 baseline steps —
   ```bash
   adb logcat -c
   adb logcat -s ClackMetric &
   # switch away from Clackpad, then:
   adb shell am force-stop com.clackpad.ime.debug
   # tap into a text field, switch back to Clackpad, repeat 10x
   ```
   then run `./scripts/parse_metrics.sh` (or pipe a saved capture through
   it) and compare the `cold_start` p50/p95 between the two builds. Expect
   the pre-warmed build to be measurably faster on the *first* cold start
   after install/force-stop specifically (later shows reuse the docked
   WebView already and aren't affected by this change either way).
2. **Resident memory**: right after the IME first shows (still on the very
   first field focus post force-stop, before typing anything), run:
   ```bash
   adb shell dumpsys meminfo com.clackpad.ime.debug
   ```
   Note the `TOTAL PSS` (and `Native Heap` / `Graphics`) figures for both
   builds. **If pre-warm alone adds more than ~20MB of resident memory,
   stop and bring the numbers back for a decision rather than shipping it**
   — this is the threshold the build plan itself flags as a concern, and it
   has not been measured in this build environment (no device/emulator
   available here).
3. **Low-RAM devices**: on a device (or emulator profile) where
   `ActivityManager.isLowRamDevice()` returns true, confirm via logcat /
   memory numbers that no pre-warmed WebView is created — `warmWebView`
   should stay null (no measurable extra memory at IME startup, and no
   behavioural difference vs. before this change other than the normal
   first-tap cold start).
4. **Correctness sanity** (not a perf check, but confirms the reused
   instance behaves normally): force-stop Clackpad, tap into a text field
   immediately (so the pre-warmed WebView — built in `onCreate()` before any
   field was focused — is the one that gets attached) and confirm the
   keyboard looks and behaves completely normally: correct orientation,
   correct colours/config, typing/backspace/enter all work. Then rotate to
   the other orientation and confirm that keyboard (built fresh, since only
   one mode is ever pre-warmed) also looks and behaves normally.

- [ ] Cold-start `ClackMetric` p50/p95 compared before vs. after this change
- [ ] `dumpsys meminfo` PSS compared before vs. after; flagged back if pre-warm alone adds >20MB
- [ ] Low-RAM device/profile confirmed to skip pre-warming entirely
- [ ] First keyboard show after a fresh process (using the pre-warmed instance) looks and behaves identically to a normal build

### P1.4 — lazy-loaded dictionaries (second-language + add-on packs)

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard, USB debugging on.

The 10 (actually 11 — see the discrepancy note in the P1.4 build report)
bundled second-language word lists and the 3 optional dictionary packs
(`tech`/`slang`/`names`) used to be parsed as inline JS literals in
`keyboard.html` at cold boot regardless of whether they were ever used. They
now ship as separate `assets/dicts/lang_*.json` / `dicts/pack_*.json` files
and are fetched on demand — via `file:///android_asset/...` `fetch()` from
inside the WebView — the first time a config actually selects them
(`loadLang2()` / `loadDictPacks()` in keyboard.html), then cached in memory.
**This on-device fetch path has not been exercised on a real device or
emulator in this build environment** — WebView `file://` fetch behavior is
known to be finicky across API levels/WebView versions, so this manual pass
is the first real verification.

1. **Default boot (no extra load)**: fresh install, don't touch language
   settings. Confirm the keyboard opens and suggestions/autocorrect work
   normally (English only) — nothing extra should be fetched since
   `lang2` defaults to `'off'` and `dictPacks` defaults to `''`.
2. **Second-language dictionary loads on selection**: Settings → pick a
   second language (e.g. Hindi) via the language-chip picker. Switch back
   to the keyboard and start typing in a text field. Confirm dual-language
   suggestions actually appear (interleaved English + the chosen language)
   — this proves the `dicts/lang_XX.json` fetch succeeded and `WORDS2` got
   populated, not just that the pref was saved. Try at least 2 different
   languages across a session (e.g. Hindi then Spanish) and confirm
   suggestions correctly switch dictionaries each time (no stale words from
   the previous language).
3. **Dictionary pack loads on selection**: Settings → enable the `tech`
   pack (or `slang`/`names`). Type a tech-jargon word (e.g. `kubernetes`,
   partially typed) and confirm it's offered as a suggestion / accepted by
   autocorrect, proving `dicts/pack_tech.json` fetched and merged via
   `applyDict()`. Enable a second pack alongside it and confirm both packs'
   words are available.
4. **Fetch failure fallback (best-effort)**: if you can arrange a WebView
   `file://` fetch failure (older WebView build, or airplane-mode-style
   restriction — exact repro is device/version-dependent), confirm the
   keyboard does NOT crash or hang: suggestions should just silently fall
   back to English-only (empty word list for the failed language/pack)
   rather than throwing or leaving a mix of stale and new words. Check
   `adb logcat -s Clackpad chromium` for any unhandled promise rejection —
   there should be none.
5. **No re-fetch on repeat config pushes**: with a second language already
   active, change an unrelated setting (e.g. toggle vibration) so
   `applyConfig()` fires again. Confirm (via `adb logcat` or just typing
   behavior) the dictionary is not visibly re-fetched/re-applied — it should
   already be cached from step 2.

- [ ] Fresh install with default settings shows normal English suggestions immediately (no second-language/pack fetch attempted)
- [ ] Selecting a second language in Settings actually changes suggestion behavior on-device (not just the pref value)
- [ ] Switching between two different second languages within a session picks up each language's words correctly
- [ ] Enabling a dictionary pack (`tech`/`slang`/`names`) surfaces its words in suggestions/autocorrect
- [ ] A fetch failure (if reproducible) degrades to empty word list, not a crash/hang/stale mix
- [ ] Repeat `applyConfig()` calls for an already-loaded language/pack don't visibly re-fetch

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
