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

### P2.1 — honor password and incognito fields

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard. This is the core privacy gate and is genuinely
impossible to verify interactively without a device — everything below is
📱 DEVICE-only.

What this phase built: `HorizKeebService.currentPrivateMode: Boolean`,
recomputed on every `onStartInputView` (i.e. every field focus, including a
reused-WebView field switch — not just a fresh keyboard show) from `EditorInfo`
inputType/imeOptions plus a teammate's P2.4
`AppPrivacyRules.isForceIncognitoApp(this, pkg)`. Pushed to `keyboard.html`
via a new Kotlin → JS push, `window.setPrivateMode(on)` (see
`docs/BRIDGE.md`'s "Kotlin → JS pushes" section — this is NOT a
`@JavascriptInterface` method, JS cannot call it). JS shows a pulsing amber
"Private field" badge (fixed to the top of the keyboard, survives
portrait/landscape rebuilds) plus an inset border tint on the keyboard body,
and hides/disables the AI tab, AI ✦ button/tone-toolbar/rewrite-sheet, the
"Complete →" chip, and voice-dictation start. Kotlin independently no-ops
`textBeforeCursor`/`textAfterCursor`/`aiRewrite`/`aiComplete`/`startVoice`
whenever `currentPrivateMode` is true, regardless of what JS does — **that
Kotlin-side check is the real boundary being tested here, not the JS UI**, so
don't stop at "the badge showed up."

1. **Password field, text**: open any app with a normal password field (e.g.
   a login screen's password box, or Chrome's "New account" password field on
   a signup form). Focus it. Confirm: the amber "Private field" badge appears
   at the top of the keyboard immediately; the keyboard's case gets a visible
   amber inset border; the AI tab is absent from the Clipboard/Tools panel's
   tab strip (not just greyed out — gone); the ✦ AI button (if it was visible
   on a prior normal field) is hidden; opening the Voice tab shows "Voice
   dictation is off for private/incognito fields" and tapping the mic does
   nothing (no "Listening…" state, no permission prompt).
2. **Password field, numeric (PIN)**: focus a PIN-style field that uses the
   numeric keyboard with `TYPE_NUMBER_VARIATION_PASSWORD` (e.g. many banking
   app PIN screens, or a "set device PIN" style field if you can find one that
   still docks Clackpad instead of switching to the system numeric pad).
   Confirm the same indicator/gating as step 1.
3. **Chrome / Firefox incognito**: open Chrome in an Incognito tab (or Firefox
   in a Private tab), navigate to any page with a text field (a search box,
   a comment box, google.com's search bar), and focus it. Confirm the same
   indicator/gating as step 1 — this path goes through
   `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`, not a password inputType,
   so it's testing a genuinely different code path than steps 1–2.
4. **Normal field — no false positive**: focus an ordinary text field in a
   normal (non-incognito) tab/app with no privacy rule configured for it (e.g.
   a Notes app, or Chrome in a regular tab). Confirm: no badge, no border
   tint, the AI tab is present in the tools panel (assuming AI is otherwise
   available/configured — see the AI section of this checklist if separate),
   voice dictation starts normally on mic tap.
5. **Field switch within one app (reused WebView)**: in a login form with
   separate username then password fields, tab from username → password
   without the keyboard fully closing/reopening. Confirm the badge/tint
   appear the moment the password field gains focus (not delayed, not stuck
   from the previous field) and disappear again if you tab back to username.
6. **P2.4 force-incognito app rule**: in Settings → Privacy, add a rule for
   some ordinary app (e.g. a notes or messaging app you don't mind testing
   with) with **Force incognito** On. Open that app and focus ANY plain text
   field (not a password field) — confirm the badge/gating fire purely off
   the app-level rule, with no password inputType or incognito imeOptions
   involved. Then remove the rule and confirm a normal field in that same app
   no longer shows the badge.
7. **Landscape**: repeat step 1 (or 3) with the device rotated to landscape.
   Confirm the badge and border tint still appear (landscape's `.lport-cv`
   board gets the same tint rule) — landscape has no AI/voice tools panel at
   all today, so there's nothing to hide/disable there, just confirm the
   visual indicator.
8. **Defense-in-depth sanity (optional, requires ADB/logcat or a debug
   build with visible errors)**: with a password field focused, if the AI
   tab/button were somehow still reachable (e.g. a stale build), confirm
   tapping a rewrite tone or the Complete chip produces no result (no
   `onAiRewrite`/`onAiComplete` callback, no text change) — i.e. the Kotlin
   bridge method itself is refusing, not just the JS UI being hidden.

- [ ] Password field (text variation) shows the badge/tint and hides/blocks AI + voice
- [ ] Password field (numeric/PIN variation) shows the badge/tint and hides/blocks AI + voice
- [ ] Chrome/Firefox incognito or private browsing shows the badge/tint and hides/blocks AI + voice
- [ ] A normal field shows no badge/tint and AI/voice work normally (no false positive)
- [ ] Switching fields within one app (reused WebView) updates the badge live, no stale state
- [ ] A P2.4 force-incognito app rule triggers the gate on a plain (non-password) field in that app
- [ ] Landscape orientation shows the same badge/border tint as portrait

### P2.2 — sensitive clipboard handling

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard. Everything below is 📱 DEVICE-only.

What this phase built: (1) **capture gating** — `HorizKeebService`'s global
`ClipboardManager.OnPrimaryClipChangedListener` → `pushClip()` now skips
capturing anything at all while `currentPrivateMode` (P2.1) is true for the
last-focused field, though this is best-effort — the listener fires for ANY
clipboard change on the device, not only ones that went through Clackpad, so
"currentPrivateMode was false" only describes Clackpad's own last-focused
field, not necessarily where the copy actually happened; (2) **content-shape
masking** — a new `ClipSensitivity.kt` heuristic flags Luhn-valid
card-number-shaped digit runs (13–19 digits), bare 4–8 digit OTP-shaped runs,
and long (>20 char) mixed-case+digit token-shaped strings as `sensitive`;
flagged items render as `••••••••••` in the keyboard's Clipboard tab until
explicitly tapped to reveal (swiping up still inserts them unrevealed — see
`keyboard.html`'s `buildClipboard()` comment for why that's intentional, not
a leak); (3) **expiry** — a new Settings → Privacy → **Clipboard** setting
(`clip_expiry`: Off / 1 Hour / 24 Hours / 7 Days, default 24 Hours) purges
clip-history entries older than the window, enforced on every
`clipHistory()` read plus opportunistic sweeps at IME creation and on every
new capture. The on-disk format changed from a flat joined string list to a
JSON array of `{id,text,at,sensitive}` objects; a pre-upgrade history
auto-migrates the first time it's loaded (existing entries get "now" as
their captured-at time, since the old format didn't record one, and are
freshly re-classified for sensitivity).

**Step 1 finding — no system-clipboard-write test applies here**: Clackpad
was confirmed (full-repo grep, see the P2.2 build report) to never call
`ClipboardManager.setPrimaryClip`/construct `ClipData` itself anywhere —
"Copy" is implemented by sending a Ctrl+C `KeyEvent` for the focused app to
handle, and there is no password-generator feature in the app. So there is
no `ClipDescription.EXTRA_IS_SENSITIVE`-flagged write path to verify a
redacted system paste-preview for — skip that check, it doesn't apply to
this codebase as it stands today.

1. **Card-number-shaped paste masked**: in any app (e.g. Notes), type or
   paste a Luhn-valid test card number, e.g. `4111 1111 1111 1111`, and copy
   it (select the text, Copy). Open Clackpad's Clipboard tab (tools panel →
   Clipboard). Confirm the entry shows as a dotted `••••••••••` card with an
   amber-tinted border, NOT the plain digits, and its caption reads "tap to
   reveal · swipe up inserts". Tap the card once: confirm it now shows the
   real digits (still doesn't insert on that tap). Tap it again (now
   revealed): confirm it inserts into the focused field. Close and reopen
   the Clipboard tab: confirm it's masked again (reveal state doesn't
   persist across panel opens).
2. **OTP-shaped paste masked**: copy a bare 6-digit string, e.g. `482913`
   (no spaces/letters). Confirm the same masked-card treatment as step 1.
   As a negative check, copy a 6-digit string WITH separators, e.g.
   `48-2913` or `482 913`, and confirm it is NOT masked (the OTP heuristic
   only fires on a bare digit run).
3. **High-entropy token masked**: copy a long random-looking string with
   mixed case, digits, and no spaces and no `http(s)://`/`www.` prefix (25+
   chars), e.g. `aB3xQ9zK7mP2wR5tY8uV1nJ4`. Confirm it's masked the same way.
4. **No false positives on ordinary text**: copy a normal sentence, a short
   word, a URL (e.g. `https://example.com/some/long/path?query=1234567890`),
   and a short (<13 digit) plain number. Confirm NONE of these are masked —
   they should render and insert exactly as before this phase.
5. **Swipe-up inserts a still-masked card without revealing it**: with a
   masked card present and NOT yet tapped-to-reveal, swipe up on the card
   (rather than tapping). Confirm the real text is inserted into the focused
   field even though the card itself never displayed it on screen — this is
   the intended "paste a secret without ever showing it" behavior.
6. **Delete works on masked entries**: tap × on a still-masked card. Confirm
   it's removed from the history immediately (delete is keyed by a stable
   per-item id now, not the — possibly never-displayed — text, so this
   should work identically for masked and plain entries).
7. **Capture gated while a private field is focused**: focus a password
   field (so the P2.1 badge/tint is showing — see the P2.1 section above),
   then, in a DIFFERENT normal text field in that SAME app/keyboard session
   (or via Android's own text-selection toolbar in that password field, on
   apps that even allow copying from one), copy some new, distinctive text.
   Immediately open the Clipboard tab: confirm that specific text does NOT
   appear — note the "best-effort" caveat above; this is really testing
   "content copied while Clackpad's last-known field was private doesn't get
   captured", not a perfect global guarantee. Then focus a normal field and
   copy something else: confirm THAT one appears normally, proving capture
   resumed correctly.
8. **Expiry removes an old item**: Settings → Privacy → **Clipboard**, set
   expiry to **1 Hour**. Copy something distinctive, confirm it appears in
   the Clipboard tab. Force the item to look old enough to expire without
   waiting a full hour: either (a) change your device clock forward by
   >1 hour, reopen the keyboard (triggers the IME-creation sweep) or copy
   something new (triggers the capture-time sweep) or simply reopen the
   Clipboard tab (triggers the read-time filter in `clipHistory()`), then
   confirm the old item is gone and a freshly-copied item after the clock
   change still appears; or (b) if clock changes are impractical on your
   test device, just confirm the round-trip the other direction — set
   expiry to **Off**, copy something, wait, confirm it's still there no
   matter how long the keyboard stays open (i.e. "Off" really means never).
9. **Expiry survives Settings relaunch**: after step 8, back out of Settings
   entirely and reopen it. Confirm Privacy → Clipboard still shows the
   expiry option you picked (SharedPreferences-backed, so this should be
   automatic — same guarantee as every other setting in this app).

- [ ] Card-number-shaped clip (Luhn-valid, 13–19 digits) renders masked with a working reveal tap
- [ ] Bare 4–8 digit OTP-shaped clip renders masked; the same digits WITH separators do not
- [ ] Long mixed-case+digit no-whitespace token-shaped clip renders masked
- [ ] Ordinary sentences/words/URLs/short numbers are never masked (no false positives)
- [ ] Swipe-up inserts a still-masked card's real text without ever displaying it
- [ ] Delete (×) works on a masked entry
- [ ] Clipboard capture is skipped while the last-focused field was private/incognito, and resumes correctly afterward
- [ ] Setting expiry to a short window actually removes an old entry (via any sweep trigger); "Off" never expires anything
- [ ] The clip-expiry choice persists across a Settings relaunch

### P2.3 — clipboard usability: search, pin, categories

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard. Everything below is 📱 DEVICE-only. Builds directly on
P2.2's store — the exact clip-history item shape is now
`{id,text,at,sensitive,pinned}` (see `docs/BRIDGE.md`).

What this phase built: (1) **search** — a search box at the top of the
Clipboard tab; since `keyboard.html`'s WebView IS the IME's own window
(Android does not stack a second soft keyboard on top of the one currently
showing), the box does NOT use a native `<input>` — tapping it opens a small
self-contained a–z0–9+space+backspace key strip (`buildClipSearchKeys()`)
that only mutates a local JS string and re-filters the rendered list, never
touching `bridge.commitText` or the main typing pipeline; (2) **pin** — a 📌
button per card (`clipPin` bridge method) that exempts the item from P2.2's
`purgeExpiredClips()` age sweep; disabled on a masked-and-not-yet-revealed
card both in the JS UI and, independently, in the Kotlin `clipPin` handler
(the "revealed" flag JS passes it is a self-report, not independently
verifiable — see `docs/BRIDGE.md`); (3) **category filter chips** — All /
Link / Number / Email / Text, computed client-side from each clip's text via
cheap regexes (`classifyClip()`), nothing persisted. Search and category
compose (both narrow the same list); pinned items sort to the top of
whatever's currently visible. "Clear all" remains unscoped — it wipes the
FULL history (ignoring any active search/category filter, and including
pinned items), unchanged from before this phase.

1. **Search narrows the list**: with several distinct clips in history (copy
   3–4 different short phrases first), open the Clipboard tab, tap the search
   box to open the key strip, and type a few letters that appear in only ONE
   of your clips. Confirm the coverflow narrows to just that matching card
   (others disappear) as you type each letter — not just after a full word.
   Tap ⌫ a few times and confirm the list widens back out as the query
   shrinks; tap the × next to the query and confirm the full list returns.
2. **Search with no matches**: type a query that matches none of your clips
   (e.g. random letters). Confirm a "No clips match…" message appears in
   place of the coverflow (NOT the first-run "How it works" sample cards —
   those should only appear when the history is truly empty, not when a
   search/filter just narrows it to zero).
3. **Category chips filter correctly**: copy one of each: a URL (e.g.
   `https://example.com`), an email address (e.g. `someone@example.com`), a
   phone-number-shaped string (e.g. `555-123-4567`), and a plain sentence.
   Open the Clipboard tab and tap each chip in turn — **Link**: confirm only
   the URL card shows. **Email**: confirm only the email card shows.
   **Number**: confirm only the phone-shaped card shows. **Text**: confirm
   the plain sentence shows (and NOT the URL/email/number ones). **All**:
   confirm every card returns. Tap **All** again is a no-op sanity check.
4. **Search + category compose**: with the same clips as step 3, tap the
   **Text** chip, then type a search query that matches your plain sentence.
   Confirm it still shows. Then change the query to something that only
   matches the URL's text (which is filtered out by the **Text** chip).
   Confirm NOTHING shows (i.e. the category filter and the search filter both
   apply — this is testing "at the same time", not "either/or").
5. **Pin an item and confirm it survives past its would-be expiry**: Settings
   → Privacy → **Clipboard**, set expiry to **1 Hour**. Copy something
   distinctive, confirm it appears in the Clipboard tab, and tap its 📌 to pin
   it (confirm the card gets a warm-tinted border and the pin icon lights up,
   and the card moves to the front of the coverflow). Force it past the
   1-hour window the same way the P2.2 checklist does (change the device
   clock forward >1 hour, then trigger any sweep — reopen the keyboard, copy
   something new, or just reopen the Clipboard tab) and confirm the PINNED
   item is still there while a genuinely non-pinned item copied before the
   clock change is gone. Tap the 📌 again to unpin it, trigger another sweep,
   and confirm it now expires like anything else.
6. **A masked/unrevealed item cannot be pinned**: copy a card-number-shaped
   or OTP-shaped string (see the P2.2 checklist for exact test values) so it
   renders masked (••••••••••). Confirm its 📌 button is visibly
   dimmed/inert and tapping it does nothing (no border tint change, no
   "pinned" state). Tap the card once to reveal it (per P2.2 behavior),
   confirm the 📌 button now looks normal/active, tap it, and confirm it
   pins successfully (border tint + icon light up). Close and reopen the
   Clipboard tab (which re-masks the card, per P2.2 — reveal state doesn't
   persist across panel opens): confirm the card is masked again BUT still
   shows as pinned (the pin itself did persist — only the "revealed" display
   state is panel-session-only).
7. **Delete, clear-all, and swipe-insert still work alongside filters**: with
   a search query and/or category chip active narrowing the list, swipe down
   on a still-visible card (the native tab: it dims and shows a red bin bar
   saying "Tap or swipe down again to delete"), then swipe down on it again,
   or tap the bar — the bin or the words beside it — and confirm it's removed
   (and doesn't reappear if you clear the filter). Tapping the card instead
   calls the delete off and pastes nothing. (Tap × on the WebView keyboard.) With a filter still active, tap **Clear all** and
   confirm it removes the ENTIRE history (including cards the current filter
   was hiding), not just the filtered-visible ones — this is the documented
   "unscoped" behavior, not a bug. Swipe up on an unfiltered masked card to
   confirm insert-without-reveal still works exactly as in the P2.2
   checklist.

- [ ] Typing in the search box narrows the coverflow live, character by character, and clearing it restores the full list
- [ ] An unmatched search query shows a distinct "no matches" message, not the empty-history sample cards
- [ ] Each category chip (Link / Number / Email / Text) shows only matching clips; "All" restores everything
- [ ] An active category chip and a search query compose (both apply at once)
- [ ] A pinned item survives past its configured expiry window; unpinning it makes it expire normally again
- [ ] A masked/unrevealed clip's pin button is inert; it becomes pinnable immediately after reveal
- [ ] A pin persists across closing/reopening the panel even though its "revealed" display state does not
- [ ] Delete and swipe-insert still work correctly with a filter active; "Clear all" still wipes the entire history regardless of any active filter

### P2.4 — per-app privacy rules

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard.

This phase built the storage/query API (`AppPrivacyRules.kt`) and the
Settings → **Privacy** section CRUD UI over it. It deliberately did **not**
wire `isNeverLearnApp()`/`isForceIncognitoApp()` into `HorizKeebService`
itself — that was left to P2.1 (computing a `privateMode` flag), which has
since landed (`isForceIncognitoApp` now feeds
`HorizKeebService.computePrivateMode()` — see the P2.1 section above; step 6
there specifically exercises a force-incognito rule end-to-end). The plan's
stated P2.4 DoD ("verified via the learned-words viewer") still can't be run
— no learned-word store exists anywhere in this codebase yet (a later,
unrelated phase builds one; confirmed via full-repo grep, see
`docs/ARCHITECTURE_NOTES.md` §4). Everything below is UI/storage-only
verification; the matcher itself (`packageMatchesRule`) was already verified
by direct execution of the compiled bytecode against 14 cases (exact match,
sub-package, sibling-package false positive, lookalike-prefix false positive,
rule-longer-than-pkg, case sensitivity, blank inputs) — see the build report,
not this checklist.

1. **Add a rule via the picker**: Settings → **Privacy** → **+ Add app rule**.
   Confirm a dialog opens with a search box and a scrollable list of installed
   apps (icon + name + package name). Type a few letters of an installed
   app's name and confirm the list filters live to matching name/package.
   Tap an app. Confirm the dialog closes and a new rule card appears in
   **Per-app rules** for that app, with both **Never learn** and **Force
   incognito** already On (the picker's default).
2. **Toggle a rule's fields independently**: on that rule card, tap **Never
   learn** Off, leave **Force incognito** On. Back out of Settings entirely
   (home → relaunch Settings) and confirm the rule still shows Never
   learn=Off, Force incognito=On — i.e. it actually persisted, not just an
   in-memory UI state.
3. **Remove a rule**: tap **Remove** on a rule card. Confirm it disappears
   immediately and does not reappear after leaving/re-entering the Privacy
   section.
4. **Curated presets — none installed**: on a device/profile with none of the
   curated preset apps installed (see `AppPrivacyRules.CURATED_PRESET` for
   the current list), tap **Check for known sensitive apps**. Confirm a toast
   says none are installed and **no rule is added** (check the Per-app rules
   list is unchanged).
5. **Curated presets — some installed**: install (or use a device that
   already has) at least one app from the curated preset list, e.g. Google
   Authenticator, Microsoft Authenticator, Authy, LastPass, Bitwarden,
   1Password, or Dashlane. Tap **Check for known sensitive apps**. Confirm a
   confirmation dialog lists exactly the installed preset app(s) by name and
   requires an explicit **Add** tap — canceling must add nothing (verify by
   reopening Privacy afterward). After tapping **Add**, confirm each listed
   app now has a rule with both toggles On.
6. **Curated presets — idempotent**: with the same preset app(s) already
   ruled from step 5, tap **Check for known sensitive apps** again. Confirm a
   toast says all installed preset apps already have a rule, and no duplicate
   rule/card appears.
7. **Backup/restore carries rules**: with at least one rule present, go to
   Settings → **Advanced** → **Save configuration to file**. Remove all rules
   (or reinstall the app to reset `clackpad_prefs`), then **Load configuration
   from file** using the saved file. Confirm the Privacy section shows the
   same rule(s) restored — this is expected for free (SharedPreferences-backed
   settings are covered by the existing unscoped backup/restore dump), but
   worth confirming the JSON blob round-trips cleanly through
   `configJson()`/`importConfigFrom()`.
8. **Segment-boundary sanity on-device**: add a rule for a short, generic
   package prefix that also happens to be a prefix of some other installed
   app's package name at the *string* level but not the *segment* level (e.g.
   if both `com.example` and `com.example2.somepackage` are resolvable/
   installed) — with P2.1 now wired in, confirm only the true sub-package
   (`com.example.*`) triggers the private-field indicator when focusing a
   field in that app, and the sibling package (`com.example2.*`) does not.

- [ ] App picker opens, filters by name/package, and adding a rule works end-to-end
- [ ] Per-rule toggles (Never learn / Force incognito) persist independently across a Settings relaunch
- [ ] Remove takes a rule out immediately and permanently
- [ ] Curated-preset check reports "none installed" correctly and adds nothing when none are present
- [ ] Curated-preset check lists only installed preset apps, adds nothing without an explicit confirm tap, and is idempotent on a second run
- [ ] Rules round-trip through Save/Load configuration (backup/restore)

### P2.5 — network egress allowlist + audit log

Prereqs: a **debug** build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk` — debug builds have
`CLACKPAD_DEBUG_METRICS=true`, which is what gates all logging below; a
release build must show **zero** log lines and an unchanged
`network_audit_log` pref for the same steps).

This phase found exactly **two** real app-code network call sites
(`RemoteAi.kt`'s BYO-AI HTTP request, `SettingsActivity.kt`'s local-model
`DownloadManager` fetch — see the build report for the full enumeration and
why the plan's "Tenor GIF search" assumption doesn't correspond to any real
code) plus two ML Kit SDK-internal model-download paths (`AiEngine.kt`,
`InkRecognizer.kt`) instrumented via their own completion/progress callbacks.
`scripts/audit_network_calls.sh` is a static, no-device guard for all of
this — run it any time from a repo checkout, no build required:
```bash
./scripts/audit_network_calls.sh
```
It must print `audit_network_calls: OK …` and exit 0 against a clean tree.

1. **Static guard passes clean**: run `./scripts/audit_network_calls.sh`
   above from repo root. Confirm exit code 0 and the printed allowlist names
   exactly `RemoteAi.kt`, `SettingsActivity.kt`, `NetworkAudit.kt`.
2. **Static guard catches a new call site**: temporarily add a throwaway
   `.kt` file anywhere under `clackpad/app/src/main/kotlin` containing an
   `HttpURLConnection`/`.openConnection(` call, re-run the script, confirm it
   exits non-zero and names the exact offending file:line, then delete the
   throwaway file.
3. **RemoteAi audit log (debug build)**: enable **Use my own AI endpoint** in
   Settings → AI with any syntactically valid `https://` endpoint + a dummy
   key, then trigger **AI Rewrite** or **AI Complete** on some text (the
   request itself will fail with a bad key/host — that's fine, the log entry
   fires before the connection attempt). Capture logcat:
   ```bash
   adb logcat -s ClackNetworkAudit
   ```
   Confirm one `RemoteAi.chat -> <your endpoint's host>` line with a
   multi-frame Kotlin stack trace, and that the endpoint's **path/query is
   never printed** — host only.
4. **Local-model download audit log (debug build)**: in Settings → AI →
   **Downloadable On-device Model**, paste any `https://…` URL into **Model
   URL (.task)** and tap **Download model** (a 404/unreachable host is fine —
   the log entry fires before `DownloadManager.enqueue()`). Confirm a
   `SettingsActivity.downloadModel -> <host>` line in `adb logcat -s
   ClackNetworkAudit`.
5. **Release build stays silent**: repeat steps 3–4 against a **release**
   build (or a debug build with `CLACKPAD_DEBUG_METRICS` hand-flipped false)
   and confirm zero `ClackNetworkAudit` lines appear, and
   `NetworkAudit.readPersisted()` (inspect via a temporary debug hook, or via
   `adb shell run-as com.clackpad.ime.debug cat
   shared_prefs/clackpad_prefs.xml` and check the `network_audit_log` key) is
   unchanged/absent.
6. **Persistence survives process death**: after step 3 or 4, force-stop the
   app (`adb shell am force-stop com.clackpad.ime.debug`), relaunch Settings,
   and confirm `NetworkAudit.readPersisted(context)` (or the raw
   `network_audit_log` SharedPreferences value, same `adb shell run-as` pull
   as above) still contains the earlier entry — i.e. it round-tripped through
   SharedPreferences, not just the in-memory ring buffer.

- [ ] `scripts/audit_network_calls.sh` passes against the clean tree and exits 0
- [ ] The script correctly fails (non-zero, exact file:line) on an injected new network call site
- [ ] `RemoteAi.chat` audit log line appears on a BYO-AI request, host-only, with a stack trace
- [ ] `SettingsActivity.downloadModel` audit log line appears on a model-URL download tap, host-only
- [ ] No `ClackNetworkAudit` log lines and no `network_audit_log` writes in a release build
- [ ] Persisted log survives a force-stop / process restart

#### P2.5 (second half) — on-keyboard network indicator + Settings activity view

This half is impossible to verify from the JS test harness or a `gradlew`
build alone — it needs a real device/emulator to confirm the indicator
actually lights during a real request and, just as importantly, stays off
the rest of the time.

7. **Indicator is off during ordinary typing/AI**: open the keyboard in any
   text field, type normally for a while, then (with BYO-AI OFF and no local
   model configured, so `aiRewrite`/`aiComplete` route to on-device
   `AiEngine`/on-device Smart Reply only) trigger AI Rewrite/Complete, draw
   mode ink recognition (once its model is already downloaded), voice
   dictation, and glide typing. Confirm the small dot near the bottom-right
   corner of the keyboard (`#bbnetdot`) never lights up for any of these —
   they're either on-device inference or pure UI/input, never one of the
   four real egress paths.
8. **Indicator lights for a real BYO-AI request**: enable **Use my own AI
   endpoint** in Settings → AI with a real (or at least reachable)
   `https://` endpoint + key, return to the keyboard, and tap **AI Rewrite**
   or **AI Complete**. Confirm the dot lights the moment you tap (or very
   shortly after) and turns back off once the response (or an error, e.g. a
   bad key) comes back — it should not stay lit past the request completing,
   and should not flicker on for on-device-only fallback paths when BYO-AI
   is off.
9. **Indicator lights for a local-model download**: in Settings → AI →
   **Downloadable On-device Model**, paste a real reachable `.task` URL and
   tap **Download model**. Confirm the dot lights while the download is
   running (this may be the one case where the keyboard isn't currently
   shown — reopen it mid-download to check) and turns off once the download
   finishes (success or failure). Also test navigating away from the AI
   section mid-download (Settings stops polling at that point) and confirm
   the dot does not stay stuck on if you reopen the keyboard afterward.
10. **Indicator lights for the on-device model's own first-time download**:
    on a device that hasn't yet downloaded the ML Kit Digital Ink model
    (fresh install, or after clearing the app's data), open the keyboard's
    draw/handwriting mode and write something. Confirm the dot lights during
    that one-time model fetch and turns off once recognition is ready to
    run; repeat the same gesture again and confirm the dot does NOT light
    the second time (model is already downloaded, `ready` short-circuits).
11. **Settings → Privacy → Network activity shows real logged events**: on a
    **debug** build, after steps 8–10 above, open Settings → Privacy and
    scroll to the new **Network activity** subsection. Confirm: the
    "Bring-your-own AI" card shows the endpoint's host (not the full URL)
    and a plausible timestamp from step 8; "Model downloads" lists entries
    for steps 9 and/or 10 with friendly labels; the "GIFs" note explicitly
    says GIFs never touch the network (no fabricated GIF entry appears, ever
    — confirm by trying My GIFs / importing a GIF and checking the log gains
    no new row for it).
12. **"Clear log" works**: tap **Clear log** in that same subsection, confirm
    a confirmation toast, and that the subsection now shows "No BYO-AI
    requests logged." / "No model downloads logged." Re-trigger one of steps
    8–10 and confirm a fresh entry reappears (clearing doesn't disable
    future logging).
13. **Release build shows the honest empty state**: repeat step 11 on a
    **release** build (or a debug build with `CLACKPAD_DEBUG_METRICS`
    hand-flipped false, matching step 5 above). Confirm the subsection shows
    the explicit "logging is compiled into debug builds only" note plus
    "No … logged" for every category — never a stale or misleadingly-empty
    list with no explanation.

- [ ] `#bbnetdot` stays off through normal typing, on-device AI, glide, dictation, and draw-mode recognition once its model is already downloaded
- [ ] `#bbnetdot` lights during a real BYO-AI request and turns off when it completes or errors
- [ ] `#bbnetdot` lights during the local-model `DownloadManager` fetch and turns off on completion, failure, or after navigating away mid-download
- [ ] `#bbnetdot` lights during the Digital Ink model's one-time download and stays off on a repeat recognition once the model is cached
- [ ] Settings → Privacy → Network activity shows the real logged BYO-AI host + timestamp, model download entries, and an explicit "GIFs never touch the network" note
- [ ] "Clear log" empties the subsection immediately and future events still log correctly afterward
- [ ] A release build's Network activity subsection explicitly says logging is debug-build-only rather than silently showing an empty list

## Phase 3 — platform compliance

### P3.1 — edge-to-edge / IME insets (keyboard sizing across window shapes)

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard. `compileSdk`/`targetSdk` stay at 34 this phase (a later,
reserved decision — see `docs/REMAINING.md`), so none of this is about
edge-to-edge *enforcement* kicking in; it's about `HorizKeebService` deriving
the correct keyboard height across window shapes it doesn't fully control.

What this phase found and changed: `populateInputView()` /
`relayoutPortraitHeight()` derived the docked keyboard's height from
`resources.displayMetrics.widthPixels`. Investigation (see the P3 build
report for the full reasoning and sources) found this is **not** the
split-screen bug it looked like — Android's soft-keyboard window is a
per-*display* system window that docks full display-width regardless of
which split-screen pane has focus (it's documented to visually overlap the
*other*, unfocused pane rather than confine itself to the focused one), so
DisplayMetrics and the real window width converge to the same number there.
It's still not the most robust source of truth in general — e.g. left/right
navigation-bar insets on landscape 3-button-nav phones, or an unconfirmed
future Android freeform/desktop-windowing change, could make the two diverge
— so `HorizKeebService` now prefers the input-view container's actual
laid-out width (`availableWidthPx()`), falling back to DisplayMetrics only
for the very first build before any layout has happened yet, with a one-shot
`OnGlobalLayoutListener` correcting the height once the real width is known.
The overlay-window path (`landParams()`, landscape + `SYSTEM_ALERT_WINDOW`
permission) and `ShizukuMouseController.setScreen()` deliberately still use
raw DisplayMetrics — both are keyed to the *physical display*, not this
window, on purpose (see the code comments at each site).

1. **Normal portrait**: open the keyboard in a plain full-screen app in
   portrait. Confirm all rows (letters, number row if enabled, trackpad,
   suggestion strip, chin) render fully — no clipped row at the bottom, no
   extra blank gap, and the keyboard's visible height looks the same as
   before this change (nothing should look different device-to-device from a
   normal single-app portrait session).
2. **Normal landscape**: rotate to landscape in a plain full-screen app.
   Confirm the split thumb-keyboard + centre trackpad layout renders at the
   correct aspect ratio (matches `LANDPORT_CANVAS_H:3200`) — no squish, no
   clipped edge, no letterboxing.
3. **Split-screen, portrait**: put Clackpad's host app into split-screen
   (top/bottom) with another app, in portrait. Focus a field in the Clackpad
   pane. Confirm the keyboard renders at full width with the correct height
   (same proportions as step 1) — per the investigation above, expect it to
   still span the *physical* screen width (may visually extend past/over the
   other split pane — that's expected existing Android behavior, not a
   regression from this change) rather than being squeezed into just the
   focused pane's half.
4. **Split-screen, landscape** (tablet/large-screen or a phone that supports
   landscape split): same as step 3 but with the device rotated to landscape.
   Confirm no clipped rows and no overlap with the navigation bar.
5. **Re-derived height after entering/leaving split-screen**: with the
   keyboard already showing, enter split-screen, then leave it again (back to
   single full-screen). Confirm the keyboard's height visibly adjusts back
   correctly both times — no leftover "half-sized" or oversized keyboard from
   the previous window shape, no visible flash/jump beyond the normal
   rebuild-on-configuration-change flicker.
6. **Landscape 3-button nav bar (if available on your test device)**: on a
   phone using 3-button (not gesture) navigation, rotate to landscape so the
   nav bar renders as a vertical bar on one edge. Confirm the docked keyboard
   isn't clipped under/behind that bar and fills the actual visible width
   correctly.
7. **Unfolded foldable (if available)**: unfold the device with the keyboard
   already showing (or fold→unfold while it's showing). Confirm the keyboard
   rebuilds at the new (larger) width with correct proportions — no stale
   cover-screen-sized keyboard left over, no clipped rows.
8. **No layout-thrash regression sanity**: with `adb logcat -s Clackpad`
   running, rotate the device back and forth a few times and enter/leave
   split-screen a few times. Confirm no repeating/looping layout log spam and
   the keyboard settles quickly each time (the first-build width-correction
   listener is one-shot and should never fire more than once per fresh
   `onCreateInputView`).

- [ ] Normal portrait renders all rows with no clipping
- [ ] Normal landscape renders at the correct split-keyboard aspect ratio
- [ ] Split-screen portrait shows the keyboard at the correct full-width height (no squeeze into the half-pane)
- [ ] Split-screen landscape shows no clipped rows or nav-bar overlap
- [ ] Height re-derives correctly both entering and leaving split-screen with the keyboard already open
- [ ] Landscape 3-button-nav bar (if available) doesn't clip the keyboard
- [ ] An unfolded foldable (if available) rebuilds the keyboard at the new width with no stale sizing
- [ ] No layout-thrash/log-spam from the one-shot first-build width correction across repeated rotation/split-screen toggles

### P3.2 — predictive back (`OnBackInvokedCallback` migration)

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`).

What this phase built: `SettingsActivity`'s deprecated `onBackPressed()` now
delegates to a shared `performBackNavigation()` (close the current section →
else exit), and on API 33+ that same logic is *also* registered via the raw
platform `android.window.OnBackInvokedCallback` (SDK-gated;
`SettingsActivity` stays a plain `Activity`, not AndroidX
`ComponentActivity`/`AppCompatActivity`, so the AndroidX
`OnBackPressedDispatcher` compatibility path isn't available here without a
much larger, out-of-scope base-class change). **This is forward-looking,
defensive work only — it changes nothing about current behavior.** The
system only ever dispatches to a registered `OnBackInvokedCallback` when the
app opts in via the `android:enableOnBackInvokedCallback` manifest
attribute, which stays unset this phase (defaults to `false` at `targetSdk`
34) — confirmed absent from `AndroidManifest.xml` both before and after this
phase. Flipping it is bundled with the same reserved `targetSdk`-36 decision
noted in `docs/REMAINING.md`. So predictive back's system-level gesture
preview will **not** activate for this app in this build regardless of
device OS version, even on an Android 13+/14+/15+ phone with predictive back
turned on in Developer Options — that's expected, not a bug, until a later
phase flips the manifest flag.

`HorizKeebService` (the IME itself) has no back-press handling at all,
before or after this phase — confirmed by a full grep of the file for
`onBackPressed`/`KEYCODE_BACK`/`OnBackInvoked` (no matches) and by reading
how the tools/AI panels in `keyboard.html` actually close: every panel
(clipboard, AI sheet, emoji, numpad, menu) toggles a CSS `show` class off via
an explicit close/✕ button click handler or a tap-outside dismiss, never a
key/back listener. So there's genuinely nothing to migrate there — closing
those panels via the hardware/gesture back action was never supported before
this phase and still isn't after it; adding that would be a new feature, out
of scope here. `GameActivity`/`TypingGameActivity` also have no back
overrides before or after this phase — both rely on the platform's default
back behavior (finish the activity), which continues to work correctly
under predictive back with zero code changes needed (default back-callback
behavior is preserved automatically by the framework when no app callback
intercepts it).

1. **Back from a nested Settings section (device back button/gesture)**: open
   Clackpad Settings, tap into any section (e.g. **Appearance**), then press
   the hardware back button or perform the back gesture. Confirm it returns
   to the section list (home), NOT out of Settings entirely — matches the
   existing "close current section" behavior exactly.
2. **Back from the Settings home screen**: from the section list (home),
   press back again. Confirm Settings exits normally (same as before this
   phase — a plain `finish()`-equivalent).
3. **Repeat 1–2 with a Bluetooth/hardware keyboard's Back/Escape key** (if
   available) as an alternate back-trigger path, and confirm identical
   behavior.
4. **Tools/AI panels are unaffected by back**: open the keyboard, open the
   Clipboard tab (or AI sheet), then press back/perform the back gesture
   while it's open. Confirm the panel does NOT close via back (this is the
   documented existing behavior, not a bug) — only the panel's own close/✕
   button or tapping outside it closes it.
5. **GameActivity / TypingGameActivity back**: open Clackpad Culture (or the
   Typing Speed Test) from Settings, then press back. Confirm it exits the
   activity normally, same as before this phase.
6. **Future check, once a later phase bumps `targetSdk` and flips
   `enableOnBackInvokedCallback`**: on an Android 13+ device with predictive
   back enabled in Developer Options, repeat steps 1–2 and confirm the
   predictive-back preview animation (the section content slightly shrinking
   /following your finger before committing) plays correctly and still lands
   on the same "close section → else exit" behavior. Not applicable to this
   phase's build — included here so it isn't forgotten later.

- [ ] Back from a nested Settings section returns to the section list, not out of Settings
- [ ] Back from the Settings home screen exits Settings normally
- [ ] A hardware/Bluetooth keyboard's Back/Escape key behaves identically to the gesture/button back
- [ ] Tools/AI panels in the keyboard do not close on back (confirmed as existing, unchanged behavior)
- [ ] GameActivity and TypingGameActivity both exit normally on back
- [ ] (Future, post-targetSdk-bump) predictive-back preview animation plays correctly and lands on the same behavior

## Phase 4 — accessibility

### P4.1 — TalkBack-navigable keys

**This entire section is unverified.** Everything below builds and the
static/heuristic checks in `scripts/a11y_audit.mjs` (wired into `npm test` as
`tests/a11y-audit.test.js`) pass, but a real screen reader against real touch
hardware inside a WebView is exactly the kind of interaction this build
environment cannot exercise. **Do not treat TalkBack support as confirmed
until every box below is checked by a human on a real device.**

Prereqs: a debug build installed (`adb install -r
app/build/outputs/apk/debug/app-debug.apk`), Clackpad enabled and selected as
the active keyboard, a device (not just an emulator, if possible — touch
exploration timing/synthesis can behave differently under emulation).

1. **Turn on TalkBack**: Settings → Accessibility → TalkBack → on. (Or
   Settings → Accessibility → Text-to-speech / shortcut, depending on OEM.)
   Confirm TalkBack's own onboarding/tutorial doesn't interfere — dismiss it,
   then open any app with a text field and tap in to bring up Clackpad.
   - [ ] Clackpad's board comes up and TalkBack immediately announces
         something sensible when you explore the first key (not silence, not
         "unlabeled button").
2. **Screen-reader push sanity**: with TalkBack already on BEFORE opening the
   keyboard, confirm the long-press-to-reveal-alt-glyph timer and the
   double-tap/swipe/hold alt-symbol gesture do NOT interfere with a normal
   TalkBack double-tap-to-activate on a letter key (i.e. double-tapping a
   focused key types exactly that one letter, nothing extra, no accidental
   alt-symbol substitution). Then toggle TalkBack OFF and immediately ON again
   *while the keyboard is still showing* (don't dismiss the field) — this
   exercises `HorizKeebService`'s live `AccessibilityStateChangeListener`/
   `TouchExplorationStateChangeListener` (see `docs/BRIDGE.md`'s
   `setScreenReader` entry) rather than only the once-at-creation read.
   - [ ] Long-press/alt-glyph gestures are inert while TalkBack is on
   - [ ] Toggling TalkBack off/on mid-session updates behavior without needing
         to switch away from the field and back
3. **Type a sentence via touch-explore + lift**: drag a finger slowly across
   the letter keys (touch exploration) and confirm each key is announced by
   name as the finger passes over it, then lift/double-tap to commit a
   character. Type a short sentence this way, including at least one use of
   the space key (should announce "space") and one punctuation key from the
   punctuation row or suggestion-strip punctuation mode (should announce
   "comma"/"period", not the bare glyph).
   - [ ] Each key is announced by a meaningful name while exploring
   - [ ] Lifting/double-tapping commits the explored key, not some other key
   - [ ] Space and punctuation keys announce word names, not raw symbols
4. **Shift**: explore to the shift key. Confirm the announcement includes
   "shift" and its current state ("off"). Activate it once (single tap
   equivalent) and confirm the announcement changes to "shift, on" (state
   actually re-announced, not stale). Double-tap it quickly (caps-lock
   gesture) and confirm it announces "shift, locked". Type a letter with caps
   lock on, then tap shift again to drop back to "shift, off".
   - [ ] Shift's announced state matches its actual off/on/locked state at
         every step, not just the state it had when first explored
   - [ ] The shift key's TalkBack actions menu (swipe up-then-right, or the
         local context menu) offers **Lock caps** when shift is off/on and
         **Unlock caps** when it is locked; choosing one speaks "Caps lock on"
         / "Caps lock off" and the key reads "shift, locked" / "shift, off"
         without any double-tap timing. The same on the landscape board's
         shift chip.
5. **Backspace**: explore to the backspace key, confirm it announces
   "backspace", activate it, confirm it deletes the last character typed.
6. **Suggestion strip**: type a partial word so the suggestion strip
   populates. Explore into the strip and confirm TalkBack treats it as a list
   of selectable options (announces something like "list" entering it, and
   each candidate is announced by its actual word, not a generic label).
   Select one and confirm it's accepted into the field.
   - [ ] Suggestion strip reads as a list/listbox of options, not a wall of
         unlabeled generic elements
   - [ ] Selecting a suggestion actually accepts that word
7. **Tools panel**: explore to the tools/clipboard icon in the function strip,
   activate it, and confirm the panel opens and TalkBack can navigate into it.
   **Known gap**: the clipboard cards, GIF grid, symbols-tab grid, voice mic,
   and Settings-only sticker editor inside this panel do NOT yet have
   role/aria-label coverage (out of scope for P4.1 — see
   `docs/REMAINING.md`'s P4.1 entry) — confirm they're at least reachable
   (not that they're well-labeled) and note anything that's a hard dead-end
   for a screen-reader-only user.
8. **Landscape (landport) mode**: rotate to landscape and repeat steps 3–6
   against the split-canvas landscape layout (`buildLandPort`/
   `buildLandPortLinear`, `mkLPKey`) — it's a separate key-builder from
   portrait's, fixed independently in this phase.
   - [ ] Landscape keys are announced correctly and the same gesture-gating
         applies
   - [ ] The landscape trackpad/trackball control announces as a cursor
         control (not silent) when explored — confirm it does NOT attempt to
         expose Phase-5 text-editing commands (select word/line, delete word,
         etc.) since those don't exist in this build; see `docs/REMAINING.md`
9. **Focus order**: with TalkBack's linear swipe-navigation (not touch
   explore), swipe through the whole keyboard once in each orientation and
   confirm the order roughly follows visual reading order (top strip → letter
   rows top-to-bottom, left-to-right; landscape's two halves in a sensible
   left-then-right or interleaved-by-row order — whichever it turns out to be,
   note it here since this can only be confirmed by actually swiping through
   it on-device).
   - [ ] Focus order is not visibly scrambled/backwards in either orientation

### P4.2 — accessibility settings hygiene

**This entire section is unverified.** The build/JS-side reasoning is static
(computed dp numbers, code paths traced by hand — see
`docs/ARCHITECTURE_NOTES.md`'s §6.6) and `npm test` stays green, but whether
reduced motion *feels* right and whether small/narrow settings are actually
comfortable to type on is exactly the kind of judgment this build environment
cannot make. **Do not treat either sub-feature as confirmed until every box
below is checked by a human on a real device.**

Prereqs: same as P4.1 — a debug build installed and Clackpad active as the
keyboard.

1. **OS "Remove animations" — actually stops things, not just dims them**:
   Settings → Accessibility → "Remove animations" (exact path is OEM-
   dependent; on stock Android it's under Accessibility ▸ general settings,
   sometimes surfaced as a Developer Options "Window/Transition/Animator
   scale = Off" instead — either should trigger this). With it ON, open
   Clackpad on a field and:
   - [ ] If a glyph colour effect ("Glow"/"Shimmer"/"Shift" etc. under
         Settings ▸ Appearance ▸ Glyph Colour, or Alt Symbol Glyphs) is
         configured, the shimmer sheen / hue-cycle is fully stopped, not just
         slowed or dimmed
   - [ ] If the trackball is set to "Lively" (Settings ▸ Trackpad), its
         colour-cycling stops
   - [ ] A word in the suggestion strip that would normally glow-pulse (the
         top/primary candidate) holds a steady glow instead of pulsing
   - [ ] Wait out a full ~17s chin-tip cycle (bottom watermark/chin band) with
         the app closed and reopened once first — confirm the tip text is
         either never shown or, if shown, does NOT pulse/flash
   - [ ] If CAPS-lock LED mode is set to "Battery" (Settings ▸ CAPS-lock
         Light) and the device is plugged in charging, the underglow bar
         below the spacebar glows steady, not pulsing
   - [ ] Glide-type a word (drag across letters) — no moving comet/trail
         stroke is drawn across the keys during the drag (the word should
         still commit correctly; only the visual trail should be gone)
   - [ ] Toggle "Remove animations" OFF again *while the keyboard is still
         showing* (don't dismiss the field) and confirm the effects above come
         back live, without needing to switch fields — this exercises the
         `ContentObserver` in `HorizKeebService`, not just the once-at-open
         read (mirrors P4.1's TalkBack-toggle-mid-session check)
2. **Manual override toggle, independent of the OS setting**: with OS "Remove
   animations" OFF, go to Settings ▸ Keys ▸ Accessibility ▸ "Reduce motion"
   and turn it ON.
   - [ ] The same set of effects in step 1 stop, confirming the manual
         toggle works on its own (not merely riding along with the OS
         setting)
   - [ ] Turn the manual toggle back OFF (OS setting still off) and confirm
         animations resume
3. **Suggestion/key scale reaches the tools panel and AI panel, not just the
   main keyboard**: Settings ▸ Keys ▸ "Key Height" and Settings ▸ Suggestion
   size — push each to its minimum, then its maximum, and for each extreme
   check both the main keyboard AND (open the tools icon) the clipboard tab,
   symbols tab, GIF tab, and voice tab, and (if AI is available on your
   device/build) the AI toolbar and preview sheet.
   - [ ] At max Suggestion size, text in the clipboard list, symbol grid
         labels, voice status text, and the AI sheet's body text are all
         visibly larger than at the minimum — not just the main keyboard's
         suggestion strip
   - [ ] At max Key Height, the symbol-grid keys, the clipboard search
         "keyboard" keys, the voice mic button, the clipboard Clear-all/Done
         buttons, and the AI accept/cancel buttons are all visibly larger
         (taller/bigger tap targets) than at the minimum
   - [ ] Nothing overflows, clips, or overlaps at either extreme in either
         panel
4. **Small/narrow settings still feel tappable**: set Key Height to its
   minimum (0.8) and, from the keyboard's own one-handed icon, cycle the
   one-handed rail to its widest (4×) on either side.
   - [ ] Typing a full sentence at this combination is uncomfortable/fiddly
         (expected — see `docs/ARCHITECTURE_NOTES.md`'s §6.6 worked numbers,
         this combination is genuinely below the ~48dp guideline even after
         the P4.2 hitbox fix) but **not so bad that adjacent keys are
         genuinely ambiguous** — note any specific key-pair you keep
         mis-hitting, since that's exactly the boundary-overlap risk the
         hitbox expansion was designed to avoid
   - [ ] Tapping just outside a key's visible face (in the thin gap between
         rows/columns) still reliably registers as a press on the nearest key
         instead of doing nothing — this is the actual, on-finger effect of
         the `.bbk::before` hitbox expansion and can only be judged by touch,
         not by reading the CSS
   - [ ] Return Key Height and one-handed width to comfortable settings and
         confirm normal typing still feels right (no regression from the
         hitbox change at non-extreme settings)

## Phase 5 — trackpad moat

### P5.1 — trackpad editing-mode overlay

Prereqs: a debug build installed, Clackpad enabled and selected as the
active keyboard. This is the plan's own explicitly-called-out "needs
feel-testing" item — correctness AND feel both matter here, and every
`InputConnection` operation below depends on how well the FOCUSED APP
(not Clackpad) implements text editing, which varies a lot. Run the same
steps in all four app types before treating this as verified — a
correction in one app type doesn't mean the others behave the same way.

**Entry/exit**
1. Tap into a plain text field (Notes app or similar). Long-press the
   trackpad/cursor pad and hold ~0.6s without moving your finger — confirm
   a haptic tick and the editing-mode overlay opens. Repeat starting a
   normal drag instead (move before the hold completes) — confirm the
   overlay does NOT open and normal cursor-drag behavior happens instead.
2. Close the overlay (tap the "Done" button, then reopen and tap outside
   the panel/scrim) — confirm both close it and return to the normal
   keyboard.
3. In Settings → Trackpad, turn off "Edit-mode badge" — confirm the small
   "✎" badge disappears from the pad but long-press still opens the
   overlay. Turn it back on — confirm the badge returns and tapping it
   also opens the overlay (and does NOT also trigger the pad's own
   tap/drag/select gesture underneath it).

**Core actions — repeat this whole block in: a plain Notes-style app, a
code editor app (if available), a terminal-emulator app (if available),
and a browser address bar / a `<textarea>` on a real webpage**

4. Type a few lines of text with blank lines between some of them (so
   both single-line and multi-line/paragraph cases exist), then:
   - [ ] **Arrow/word/line/doc jumps**: confirm char, word, line, and
     doc-start/end cursor movement each land where expected
   - [ ] **Home / End**: jumps to the start/end of the current line
   - [ ] **Page Up / Page Down**: in a long/scrollable field only — a short
     field may harmlessly ignore this, note if so rather than treating it
     as a failure
   - [ ] **Select word / line / paragraph / all**: each selects the
     expected span (visually highlighted in the field); test with the
     cursor on a blank line and on the very first/last line too
   - [ ] **Delete word (before/after)**: removes exactly one word,
     skipping adjacent whitespace first, same as desktop word-delete
   - [ ] **Delete line**: removes the current line's content but not its
     surrounding newlines (doesn't merge with the next line)
   - [ ] **Copy / Cut / Paste / Undo / Redo**: work exactly as they did
     before this phase (these reuse the existing Ctrl-combo path, not new
     code — regression-check only)
   - [ ] **Clipboard preview strip**: shows recent items, tapping one
     pastes it; a masked/sensitive item stays masked here too
5. Note explicitly, per app, anything that didn't work as expected —
   this is exactly the kind of app-specific `InputConnection` quirk the
   plan warns about, not necessarily a Clackpad bug. Compare against the
   app-behavior confidence notes in `docs/ARCHITECTURE_NOTES.md` §9 and
   update that table with real findings once you've tested.

- [ ] Long-press and badge both open the overlay; badge visibility follows
      its Settings toggle
- [ ] Overlay closes via Done button and scrim tap
- [ ] All core actions verified in a plain text app
- [ ] All core actions verified in a code editor
- [ ] All core actions verified in a terminal emulator
- [ ] All core actions verified in a browser text field
- [ ] Any app-specific discrepancies noted and fed back into
      `docs/ARCHITECTURE_NOTES.md` §9's confidence table

### P5.2 — trackpad selection expansion

Prereqs: same as P5.1 above. This tests the double-tap-then-drag select
gesture on the trackpad/cursor pad (the default "orb"-style pad,
`Settings → Trackpad → Cursor control` set to its default or "orb" — the
"joystick" style does not have this gesture, see the P5.2 BRIDGE.md entry
for why). Like P5.1, this needs FEEL judged on a real device, not just
correctness — the 60fps requirement in particular cannot be verified any
other way; ask for this explicitly if it wasn't already covered.

**Escalation and smoothness — repeat in the same 4 app types as P5.1
(plain Notes-style app, code editor, terminal emulator, browser text
field/textarea)**

1. Tap into a text field with several lines of text (so there's room to
   select past a single line). Tap once on the pad, then quickly tap again
   and hold, and drag slowly to the right without lifting.
   - [ ] The selection visibly grows character-by-character at first
   - [ ] Confirm the growth looks smooth/continuous as you drag, not
     jerky or stepped/stuttery — this is the 60fps requirement; watch
     specifically for any stutter or frame hitching as the drag continues,
     not just whether the selection eventually reaches the right place
2. Keep dragging further (past roughly a couple of centimeters of travel
   from where the drag started):
   - [ ] Feel/confirm a distinct haptic tick right as the selection
     visibly starts jumping by whole WORDS instead of characters
   - [ ] Selection continues growing smoothly at word granularity
3. Keep dragging further still:
   - [ ] A second haptic tick when it escalates again to whole LINES
   - [ ] Selection grows by full lines, still smoothly
4. Without lifting, drag back toward the start point:
   - [ ] Selection shrinks correspondingly
   - [ ] Haptic ticks fire again on the way back down through
     line→word and word→char (de-escalation), not just on the way up
5. Lift, and repeat the whole drag but FAST (a quick flick covering the
   same word/line distance in a fraction of the time):
   - [ ] Selection still lands in the right place — no visible lag or
     "catching up" stutter, and no dropped/skipped granularity tier
6. Confirm ordinary single-drag cursor MOVEMENT (no preceding double-tap)
   still feels exactly as it did before this phase — this gesture only
   changes the double-tap-then-drag SELECT path, not plain cursor-move
   drags.

- [ ] Selection grows/shrinks smoothly (no jerkiness) while dragging, in
      all 4 app types
- [ ] Haptic tick fires on every char↔word and word↔line transition, both
      escalating and de-escalating
- [ ] Fast flicks land correctly with no visible stutter or skipped tier
- [ ] Plain (non-select) cursor-drag movement unaffected
- [ ] Any app-specific discrepancies noted (same app-behavior caveat as
      P5.1 — this drives the same `extendSelection` bridge method)

### P5.3 — code/terminal profile wiring

Prereqs: same as P5.1/P5.2. Needs a real code editor app and/or terminal
emulator app installed (the same ones used for P5.1/P5.2's "code editor"/
"terminal emulator" rows) plus one ordinary text app, to check both sides
of the DoD ("known editor package surfaces editing mode without extra
configuration; ordinary apps are unaffected").

1. In Settings → Trackpad, turn OFF "Edit-mode badge".
2. Open a plain text field in an ordinary app (Notes, Messages, etc.):
   - [ ] Confirm the "✎" badge does NOT appear on the pad (general
     preference respected, matches pre-P5.3 behavior)
3. Switch to a code editor app (or terminal emulator) — one from
   `CODE_PACKAGES` in `HorizKeebService.kt` (Termux, VS Code, an
   IntelliJ/Android-Studio-family IDE, an SSH client, Spck/Acode/Juno/
   Quoda, etc. — whichever you have installed) and focus a text field
   there:
   - [ ] Confirm the "✎" badge DOES appear on the pad even though the
     general setting is still off — long-press still also opens the
     overlay as before
4. Switch back to the ordinary app from step 2 without restarting the
   keyboard (just tap into its field):
   - [ ] Confirm the badge disappears again — the override is per-field,
     not sticky
5. Turn "Edit-mode badge" back ON in Settings, then repeat steps 2-3:
   - [ ] Badge shows in both the ordinary app and the code app (no
     regression to the normal on-by-default behavior)
6. In the code editor/terminal, open the editing overlay and exercise a
   few word-jump/select/delete-word actions:
   - [ ] Note whether the app's OWN Ctrl+Arrow handling already treats
     camelCase/snake_case identifiers as multiple stops (many code
     editors do this natively) — this is expected/acceptable; Clackpad
     itself does not add its own subword boundary logic this phase (see
     `docs/BRIDGE.md`'s P5.3 entry for why this was deferred). Record
     what you actually observe either way, for a future pass.

- [ ] Badge hidden in an ordinary app when the general setting is off
- [ ] Badge shown in a code-aware app even when the general setting is
      off, and reverts when focus moves back to an ordinary app
- [ ] Badge behaves normally (setting-driven) when the general setting is
      on, in both app types
- [ ] Word-jump/select/delete-word behavior in a real code editor
      observed and recorded (informational — not a pass/fail gate this
      phase, since code-convention boundaries were deliberately deferred)

## Phase 6 — typing intelligence

Nothing in this build environment has a real Android device/emulator — every
item below is implemented and builds/tests clean (JS syntax-checked, 23/23
`npm test` passing, Kotlin `assembleDebug` succeeds) but is UNVERIFIED on
real hardware. Do not treat anything below as confirmed working until run.

### P6.1 — local personalization store

Prereqs: a debug build installed, Clackpad enabled and selected.

1. In an ordinary app, type several distinctive words that are NOT common
   English (a made-up name, a slang term, project jargon) several times
   each, ending each with a space or period so they're committed as whole
   words (see `docs/BRIDGE.md`'s P6.1 entry for exactly which key events
   count as a "word boundary").
   - [ ] After typing one of these words 3-4 times across separate
     sentences, start typing its first few letters again — confirm it now
     appears in the suggestion strip (it wasn't in the base dictionary
     before this).
2. Type a COMMON English word (e.g. "the") unusually often in a short
   session, then start typing its prefix among other same-prefix words
   (e.g. "th") — informational only (hard to visually confirm reordering
   among already-common words without instrumentation); note whether it
   still appears prominently, not whether it visibly "moved."
3. Open Settings → Typing → "Typing Intelligence":
   - [ ] Turn OFF "Learn from my typing", then repeat step 1 with a NEW
     made-up word — confirm it does NOT later appear in suggestions (the
     toggle actually gates learning).
   - [ ] Turn it back on, tap "Clear learned words", then check that a
     previously-learned word from step 1 no longer suggests early (may
     need to type enough of the prefix that only the cleared word would
     have differentiated the ranking — use a word unlikely to already be
     in the base dictionary).
4. Focus a password field (or any field with Chrome/Firefox's incognito
   mode, or an app you've marked force-incognito in Settings → Privacy →
   Per-App Rules) and type a distinctive made-up word there several times:
   - [ ] Confirm it does NOT later appear in suggestions when typed
     elsewhere — private-mode gating actually blocks learning, not just
     display.
5. Settings → Backup & Restore → export a config file, then (on the same
   device, to check the plumbing without needing a second phone) clear
   learned words, then import that same file back:
   - [ ] Confirm previously-learned words are suggestible again — learned
     vocabulary rides the existing backup/restore dump as designed.

- [ ] Novel personal words become suggestible after repeated use
- [ ] "Learn from my typing" toggle actually gates learning (not just a
      UI no-op)
- [ ] "Clear learned words" actually clears (verified via suggestion
      behavior, not just absence of a crash)
- [ ] Private-mode fields (password/incognito/force-incognito app) do not
      contribute learned words
- [ ] Learned words survive an export → clear → import round-trip

### P6.2 — deterministic proofreading

> **Round 20 (native keyboard):** the ✓ described below is now a labelled
> **"Fix typos"** chip at the right end of the suggestion strip, and it is
> contextual: it appears ONLY while the text you just typed has something it
> would fix (a repeated word, a doubled space, a space before punctuation, a
> sentence that does not start with a capital), and goes away once it has
> been tapped. On a device: type `the the ` -> the chip appears, the
> candidates stay clear of it; tap it -> `the `, chip gone; type clean text ->
> no chip at all. It is never shown in private fields, code apps, or e-mail /
> web-address / search-filter fields; in a search box that asks for no capitals
> `weather today ` raises nothing (only a repeat or spacing fault would) and a
> tap never capitalises. The chip withdraws a few words after the fault. With
> eight suggestions showing, the chip appearing and leaving must not move any
> candidate or the divider (also in one-handed mode), and no half-cut word may
> sit beside it. Landscape: the same chip along the bottom of the console
> strip, and the autocorrect pair / glide alternatives / phone chips have
> comfortable padding (no text-hugging pills). The Settings -> "Local
> proofreading" toggle still removes it. The numbered steps below describe the
> older WebView surface (its own bare tick is unchanged) and are kept for
> reference.

Prereqs: same as P6.1. Best tested on a device WITHOUT Gemini Nano support
(most non-flagship hardware) so the ✓ button is actually visible — see
step 0. If your test device DOES support Gemini Nano, temporarily turn off
Settings → Typing Intelligence... (there's no direct "force AI off" toggle;
note the AI ✦ button's presence/absence as observed and adjust expectations
accordingly, or test on a second, older device if available).

0. Open the AI toolbar area (top-right of the suggestion row):
   - [ ] Record whether you see the ✦ (AI) icon or a ✓ (proofread) icon —
     they're mutually exclusive by design (`docs/ARCHITECTURE_NOTES.md`
     §10.2). If ✦ appears, P6.2's own icon can't be directly observed on
     this device/session; the rest of this section still applies once you
     find or simulate a non-AI-capable session.
1. With the ✓ icon visible, type: `I  went to  the the store.` (note the
   doubled spaces and doubled "the") into a text field, then tap ✓:
   - [ ] The preview sheet shows the corrected text: doubled spaces
     collapsed to one, "the the" collapsed to "the".
2. Type: `hello , world !` (spaces before punctuation) and tap ✓:
   - [ ] Preview shows `hello, world!` (or with capitalization per #3
     below) — no space before the comma/exclamation mark.
3. Type: `hello world. this is a test.` (lowercase after the period) and
   tap ✓:
   - [ ] Preview shows `Hello world. This is a test.` — capitalized after
     the sentence-ending period.
4. Type a perfectly clean sentence and tap ✓:
   - [ ] Preview shows "No issues found — looks good." and the Insert
     button does nothing harmful if tapped (no-op, same as Cancel).
5. Tap Insert on a real correction (from step 1 or 2) — confirm it
   replaces the original text in the field with the corrected version
   (same replace-then-commit behavior as the existing AI rewrite sheet).
6. In a code editor / IDE app (code-mode auto-detected), type a lowercase
   identifier after a period-like context, e.g. `foo.bar` mid-code, and
   run proofread:
   - [ ] Confirm it does NOT get capitalized (CFG.codeMode should skip
     rule 4 — the sentence-capitalization rule).
7. Focus a private/incognito field and confirm the ✓/✦ button is hidden
   entirely (same as the existing AI toolbar's private-mode behavior).
8. Settings → Typing → "Typing Intelligence" → turn off "Local
   proofreading":
   - [ ] Confirm the ✓ button disappears (on a non-AI-capable session).

- [ ] Repeated-word collapse works
- [ ] Double-space collapse works
- [ ] Space-before-punctuation strip works
- [ ] Sentence capitalization works, and is skipped in code-mode fields
- [ ] "No issues found" path shown for already-clean text, Insert is a
      harmless no-op there
- [ ] Insert actually replaces the field's text with the corrected version
- [ ] Hidden in private/incognito fields
- [ ] Hidden entirely when both AI is available AND proofread toggle is on
      (mutual exclusivity — should never see both icons at once)
- [ ] "Local proofreading" Settings toggle actually hides/shows the button

### P6.3 — AI proofreading (verification only, not new this phase)

This is Phase 5's existing "Fix grammar" AI tone chip — P6.3 was a
verification pass, not new construction (see `docs/BRIDGE.md`'s "P6.3
(verification pass)" changelog entry). Only worth a spot-check here since
the underlying feature predates this phase and should already be covered
by any earlier Phase 5 device pass.

1. On a device with a Gemini Nano-eligible chipset (flagship Snapdragon 8
   Elite / Dimensity 9400+ / Exynos 2500-class SoC, per
   `AiEngine.chipsetEligible()`), confirm the ✦ AI button appears (not the
   ✓ proofread button — mutually exclusive, see P6.2 above) and that "Fix
   grammar" in its tone toolbar still works end-to-end (may trigger a
   one-time on-device model download first — watch for the network
   indicator dot lighting during that download only, never during
   inference itself).
2. On a device WITHOUT such a chipset, confirm the ✓ proofread button
   (P6.2) appears instead — this is the intended fallback path, not a
   missing feature.

- [ ] "Fix grammar" AI chip still works on eligible hardware (regression
      check only — this phase made no functional changes to it)
- [ ] Non-eligible hardware shows the P6.2 fallback instead, not nothing

### P6.4 — adaptive touch calibration

Prereqs: same as above. This is the phase's most open-ended, hardest to
verify item — see `docs/ARCHITECTURE_NOTES.md` §10.4 for the full
algorithm and its known DOM-paint-order limitation. Feel/precision testing
needs a real device; nothing here can be meaningfully judged from code
alone.

1. As a brand-new install (or after clearing app data), type normally for
   a few minutes across ordinary words:
   - [ ] Confirm typing feels EXACTLY as it did before this phase — no
     detectable change with zero calibration data (this is the hard
     "degrades to today's behavior" requirement; any perceptible
     difference here on fresh install would be a real bug).
2. If you know you tend to miss a specific key in a consistent direction
   (e.g. "I often get 'w' when I mean 'e'"), deliberately type that
   letter 40-plus times over a normal typing session (mixed into real
   words, not one long identical mash) so the rolling window
   (`TCAL_MAX_SAMPLES=40`) fully populates for that key:
   - [ ] After that, informally judge whether borderline taps near that
     key's edge (aimed at it but slightly off) resolve correctly more
     often than before — this is a FEEL judgment, not a pass/fail
     assertion; record what you observe either way.
3. Settings → Typing → "Typing Intelligence" → turn off "Adaptive touch
   calibration", then repeat a similar typing burst:
   - [ ] Confirm typing again feels like the pre-calibration baseline
     (toggle actually disables the nudge, not just a UI no-op).
4. No explicit "reset calibration" control exists (deliberate, see
   §10.4) — confirm this isn't a jarring absence in practice; if a tester
   strongly wants one, note that as product feedback for a future pass
   rather than treating its absence as a bug.

- [ ] Fresh install / zero calibration data feels indistinguishable from
      pre-Phase-6 typing
- [ ] After sustained lopsided taps on one key, any change in
      borderline-tap resolution is recorded (even if inconclusive — this
      is the item most likely to need tuning after real feedback)
- [ ] "Adaptive touch calibration" Settings toggle observably changes
      behavior
- [ ] No crashes/visual glitches on the keyboard's rendered key
      positions at any point (the hard requirement: visible keys must
      never move, only the invisible hit-test padding)

## Phase 7 — power-user surface

Nothing in this build environment has a real Android device/emulator — every
item below is implemented and builds/tests clean (JS syntax-checked, 29/29
`npm test` passing — up from 23, see `tests/layouts.test.js` — Kotlin
`assembleDebug` succeeds) but is UNVERIFIED on real hardware. Do not treat
anything below as confirmed working until run. This is the FINAL phase of
the build plan — P7.3 (floating/resizable mode) and P7.5's undo/content-
recovery half were evaluated and deliberately NOT built (see
`docs/ARCHITECTURE_NOTES.md` §11.3/§11.5 and `docs/REMAINING.md`'s
"Explicitly deferred" list for the full reasoning), so there is nothing to
test for either — noted below rather than silently omitted.

### P7.1 — Dvorak/Colemak layouts

Prereqs: a debug build installed, Clackpad enabled and selected.

1. Settings → Keys & Layout → "Keyboard Layout" — confirm two new options
   appear alongside QWERTY/QWERTZ/AZERTY: Dvorak ("DV") and Colemak ("CM").
   - [ ] Both are selectable and the hint text below the picker explains
     the compaction caveat (this keyboard's fixed grid isn't a perfect
     physical match for either).
2. Select Dvorak:
   - [ ] The top-row keys now read `P Y F G C R L W V Z` left to right
     (portrait letters mode), home row `A O E U I D H T N`, bottom row
     `Q J K X B M S` — matches `LAYOUTS.dvorak` in
     `docs/ARCHITECTURE_NOTES.md` §11.1 exactly (also enforced statically
     by `tests/layouts.test.js`).
   - [ ] Type a full sentence using only the on-screen keys — confirm
     every letter commits the expected character, no dead/blank keys.
   - [ ] Long-press/alt-symbol behavior on these keys still works normally
     (this only remaps which LETTER a slot shows, not the alt-symbol/
     long-press mechanism itself).
3. Select Colemak: repeat step 2's checks against `LAYOUTS.colemak`
   (`Q W F P G J L U Y O` / `A R S T D H N E I` / `Z X C V B K M`).
4. Switch back to QWERTY:
   - [ ] Confirm the keyboard reverts to the exact original layout — no
     leftover state from Dvorak/Colemak (this should be a pure, stateless
     re-render from `activeLayout()`).
5. Landscape mode (`buildLandPort`/`mkLPKey`) with Dvorak or Colemak
   selected:
   - [ ] Confirm the landscape split keyboard ALSO reflects the selected
     layout (it shares the same `activeLayout()`/`LAYOUTS` source — this
     step is really just confirming there's no separate, un-updated
     landscape-only letter table).

- [ ] Dvorak and Colemak both selectable in Settings, with explanatory
      hint text
- [ ] Every physical key slot in both new layouts produces its documented
      letter — no blank/dead keys — in both portrait and landscape
- [ ] Switching layouts and back to QWERTY leaves no stale state
- [ ] A real Dvorak/Colemak typist's subjective feel (muscle-memory
      transfer, given the documented compaction) — record as open
      feedback, not pass/fail; see `docs/ARCHITECTURE_NOTES.md` §11.1 for
      why perfect physical fidelity isn't achievable on this key grid

### P7.2 — recently-used emoji tray

Prereqs: same as above.

1. Fresh install (or clear app data): open the emoji panel (portrait —
   tap the emoji key).
   - [ ] Category tabs on the top row show the ORIGINAL categories
     starting from Smileys — no empty "Recent" tab shown by default (the
     tray starts on Smileys when there's no history yet).
2. Tap a handful of different emoji (e.g. 5-6 across a couple of
   categories) to commit them into a text field.
   - [ ] Re-open the emoji panel — confirm a new 🕐 "Recent" tab now
     appears as the FIRST category tab (top-row, leftmost).
   - [ ] Tap it — confirm it shows exactly the emoji you tapped, most
     recently used FIRST.
3. Tap one of the OLDER emoji in the Recent tray again:
   - [ ] Confirm it moves to the front (most-recent-first re-ordering),
     not duplicated.
4. Tap more than 30 distinct emoji total across a session:
   - [ ] Confirm the Recent tray caps at 30 entries (oldest fall off).
5. Focus a private/incognito field (password field, or an app on your
   Settings → Privacy → Per-App Rules force-incognito list) and tap an
   emoji you've never used before:
   - [ ] Confirm it does NOT appear in the Recent tray afterward (private-
     mode gating actually blocks recording, not just display).
6. Force-close and reopen the app (or restart the IME process, e.g. via
   Settings → apps → force stop) to confirm the tray isn't just an
   in-memory session artifact:
   - [ ] Recent emoji from before the restart still appear (persisted via
     `localStorage`, survives a WebView rebuild).
7. Settings → Backup & Restore → export a config file, clear app data
   entirely, reinstall/reopen, then import that same file back:
   - [ ] Confirm the Recent emoji tray is EMPTY after import (this is
     deliberate — see `docs/ARCHITECTURE_NOTES.md` §11.2 — recent emoji
     are device/install-local and intentionally do NOT travel with a
     Settings backup, unlike P6.1's learned words).
8. Tap an emoji from the landscape strip's emoji tab (not the portrait
   category grid):
   - [ ] Confirm it ALSO shows up in the portrait Recent tray afterward
     (both surfaces feed the same underlying store).

- [ ] Recent tab appears only once there's history, and shows the correct
      most-recent-first order
- [ ] Re-tapping a recent emoji bumps it to the front, not duplicated
- [ ] Caps at 30 entries
- [ ] Private-mode fields do not contribute to the Recent tray
- [ ] Recent emoji persist across an IME/app restart
- [ ] Recent emoji do NOT travel through Settings export/import (by
      design — device/install-local, same treatment as P6.4 touch
      calibration)
- [ ] Landscape and portrait emoji taps share one Recent list

### P7.3 — floating/resizable mode: NOT BUILT, nothing to test

Deliberately deferred — no code shipped this phase. See
`docs/ARCHITECTURE_NOTES.md` §11.3 for the full recon finding (the
existing overlay-window mechanism this item would have extended turned out
to be dead/never-exercised code, not the proven mechanism the plan
assumed) and `docs/REMAINING.md` for the tracked deferral. Nothing to
manually verify here; do not spend a device pass looking for a feature
that was not built.

### P7.4 — automatic reduced motion in Battery Saver

Prereqs: same as above. A device/emulator where you can toggle Battery
Saver on demand (Quick Settings tile, or Settings → Battery → Battery
Saver).

1. With Battery Saver OFF and the manual "Reduce motion" toggle OFF
   (Settings → Keys & Layout → Accessibility), confirm animations run
   normally (board-lighting glow/shimmer if enabled, chin rotating tips,
   etc. — baseline, unrelated to this item, just establishing a clean
   starting state).
2. Turn Battery Saver ON (without touching either Clackpad Settings
   toggle):
   - [ ] Confirm the keyboard's animations stop WITHOUT needing to open
     Clackpad's own Settings — board-lighting glow/shimmer, trackball
     hue-cycle, glide-typing trail, chin rotating-tip flash, spacebar/CAPS
     underglow pulse all silence themselves automatically (same full list
     P4.2's manual toggle already covers — see
     `docs/ARCHITECTURE_NOTES.md` §6.6).
   - [ ] Do this WITHOUT closing/reopening the keyboard first — confirm
     it reacts live, mid-session (the `BroadcastReceiver` on
     `ACTION_POWER_SAVE_MODE_CHANGED` should catch this without a field
     refocus).
3. Turn Battery Saver back OFF:
   - [ ] Confirm animations resume automatically (live, no refocus
     needed).
4. Settings → Keys & Layout → Accessibility → turn OFF "Auto-reduce motion
   in Battery Saver", then turn Battery Saver ON again:
   - [ ] Confirm animations keep running DESPITE Battery Saver being on —
     the opt-out actually suppresses the automatic behavior.
5. With the opt-out from step 4 still off, manually turn on "Reduce
   motion" (the separate P4.2 toggle) with Battery Saver OFF:
   - [ ] Confirm animations still stop — the manual toggle is completely
     independent of the new opt-out (the opt-out only controls the
     AUTOMATIC Battery-Saver-driven trigger, not the manual one).
6. Re-enable the opt-out (turn "Auto-reduce motion in Battery Saver" back
   on) — confirm it's the default state for a fresh install too (check
   with a clean app-data install if convenient).

- [ ] Battery Saver ON automatically silences the full P4.2 animation list
      with no manual Settings visit
- [ ] Reacts live, mid-session, in both directions (on → off and off → on)
- [ ] "Auto-reduce motion in Battery Saver" opt-out toggle actually
      suppresses the automatic behavior when off
- [ ] The opt-out doesn't affect the separate manual "Reduce motion"
      toggle's own behavior
- [ ] Default (fresh install) is opt-out ON (auto-behavior active by
      default)

### P7.5 — backup verification, and undo/content-recovery (recovery half BUILT as P8.1 — see §10)

**Backup half** — this phase made no code changes (verified only, see
`docs/ARCHITECTURE_NOTES.md` §11.5), so this is a regression check against
Phase 6's existing backup/restore pass, now also covering Phase 7's own
new prefs:

1. Set several Phase 7 preferences to non-default values: pick a non-
   QWERTY layout (P7.1), build up some Recent emoji history (P7.2 — note
   this should NOT be expected to survive, see below), turn OFF "Auto-
   reduce motion in Battery Saver" (P7.4).
2. Settings → Backup & Restore → export a config file.
3. Change those same settings back to their defaults (or clear app data
   and reinstall, for a stronger test), then import the exported file.
   - [ ] Confirm the selected layout (P7.1) is restored correctly.
   - [ ] Confirm the "Auto-reduce motion in Battery Saver" toggle's OFF
     state (P7.4) is restored correctly.
   - [ ] Confirm P6.1's learned words are STILL restored correctly (no
     regression from Phase 7's changes to this same file/pass).
   - [ ] Confirm the Recent emoji tray (P7.2) is EMPTY after import,
     REGARDLESS of what it contained before export — this is correct,
     deliberate behavior (device/install-local, not part of the backup by
     design), not a bug to file.
   - [ ] Confirm P6.4's touch-calibration data is similarly untouched by
     import (still device-local, unaffected either way).

- [ ] All Phase 7 SharedPreferences-backed settings (layout,
      auto-battery-reduced-motion) survive export → import
- [ ] Phase 6 learned words still survive export → import (no Phase 7
      regression)
- [ ] Recent emoji (P7.2) and touch calibration (P6.4) correctly do NOT
      travel through backup/restore — confirm this is what actually
      happens, not just what the docs claim

**Undo/content-recovery half** — not built *this* phase, but subsequently
BUILT as **P8.1**. See `docs/ARCHITECTURE_NOTES.md` §11.5 (the objections,
now answered) and §11.7 (the mechanism). **Its device-verification matrix is
the new §10 at the end of this file, and it is entirely unverified** — the
re-entry checklist's item 5 ("real device verification of the masking/gating
before it ships") is the one item that could not be met in the build
environment.

## Phase 8 — floating keyboard mode (P8)

**Everything in this section is DEVICE-ONLY and currently UNVERIFIED.** This
feature has never run on hardware — there is no device or emulator in the build
environment it was written in. It is opt-in and default-off (Settings ▸
Floating keyboard, or hold the tools icon in the function strip → Float tab),
and the docked keyboard is untouched when it is off, but nothing below has been
observed working. See `docs/ARCHITECTURE_NOTES.md` §12.11 for the risk each item
maps to.

Turn it on: **Clackpad Config ▸ Floating keyboard** (takes effect the next time
the keyboard opens), or from the keyboard itself: **hold the tools icon → Float
tab → tap the toggle**. Turn it off with one tap on the **chevron at the left of
the floating keyboard's grab bar**.

### 1. GATE CHECK — do this first, before trusting anything else (R1)

The entire design rests on `onComputeInsets` reporting
`contentTopInsets = visibleTopInsets = <window height>` while floating, so the
host app is told the IME's content area is zero-height. If some Android version
derives the IME `InsetsSource` from the window *frame* instead, every
`adjustResize` app collapses its content the moment the keyboard appears.

- [ ] Turn floating on. Open **Gmail** (compose), **Chrome** (a page with a text
      field), **Signal/WhatsApp**, and at least one known `adjustPan` app.
- [ ] Confirm **no app resizes** its content when the floating keyboard appears.
- [ ] Confirm **no app pans/scrolls** its content when the floating keyboard
      appears.
- [ ] Confirm typing itself is unaffected in all four.
- [ ] Repeat on as many of Android **9 / 11 / 13 / 14** as are available — the
      relevant framework class (`ImeInsetsSourceProvider`) was rewritten in 11.

**If this fails, stop.** Report it and turn the feature back off; do not work
around it by switching to an overlay window (that path was evaluated and
rejected — see `ARCHITECTURE_NOTES.md` §11.3).

### 1a. COLD-START SIZING — the review's other stop-the-line check

Two P8 defects found by the follow-up review were **first-build-only**, so they
are invisible to any test that toggles float on from an already-running
keyboard. Both need a genuinely cold IME process.

Cold-start recipe (do it before **each** item below): turn floating **on**,
then `adb shell am force-stop com.clackpad.ime` (or Settings ▸ Apps ▸ Clackpad
▸ Force stop), then tap into a text field so the IME process starts from
scratch **with float already enabled**.

- [ ] The floating keyboard appears at its **normal size** — not a 1-pixel
      sliver, and not "only the grab bar is visible". *`floatSizePx()` used to
      size against `rootContainer?.width`, which is 0 (not null) before the
      first layout pass, collapsing the frame to 1 px wide with the WebView
      positioned entirely outside it.*
- [ ] Type immediately, before touching anything else — keys land.
- [ ] Repeat the cold start ~10× (the old failure's only corrector was a
      one-shot layout listener, so it was timing-dependent).
- [ ] Cold-start in **landscape** with float on, and cold-start with each of
      the S / M / L presets.
- [ ] **One-handed suppression survives a cold start.** Set one-handed to 3× or
      4× while docked, turn floating on, then cold-start as above. → keys are
      **not** double-narrowed, and the hand icon flashes "One-handed is off
      while floating". *`CFG.floatMode` used to be stale on this path: a
      pre-warmed WebView had already finished loading with `floatMode:false`,
      and the float build adopted it without a reload, so `computeLayout`'s
      `!CFG.floatMode` guard never fired.*
- [ ] **The Float tab's toggle reads correctly on a cold start.** Cold-start
      floating, open tools ▸ **Float** → it says floating is **on**, and one tap
      **docks** the keyboard (rather than doing a full rebuild flash and staying
      floating).
- [ ] The mirror case: force three renderer crashes' worth of recovery is not
      practical by hand, but do confirm that after **docking** from a float
      session the docked keyboard shows the one-handed rail again and does
      **not** flash "One-handed is off while floating".

### 2. Typing reliability while floating (the non-negotiable one)

In **each** of: Gmail, Chrome, WhatsApp/Signal, a terminal app (Termux), a
password field, and a search box —

- [ ] Commit ordinary text; confirm characters land in the right order.
- [ ] Backspace, including backspace over a selection.
- [ ] Autocap at sentence start behaves as when docked.
- [ ] Move the caret by tapping in the middle of a word — confirm shift/autocap
      re-sync (`onUpdateSelection` → `onCursorContext` still reaches the float
      WebView, which *is* `mainView`).
- [ ] The contextual Enter glyph matches the field (search / send / go / done /
      return).
- [ ] Insert a GIF (`commitContent`) — confirm it lands, or degrades exactly as
      it does docked in apps that refuse rich content.
- [ ] A snippet expansion fires.
- [ ] Glide typing produces the same candidates as docked.
- [ ] Voice dictation starts and commits.
- [ ] In the **password field**: confirm the private-field indicator shows and
      AI/voice surfaces are hidden, exactly as docked (P2.1 is orthogonal to
      this feature, but confirm floating did not disturb it).

### 3. Touch fall-through (R2, R6)

- [ ] Taps **outside** the floating keyboard reach the app: buttons, links,
      scrolling, and focusing a *different* text field.
- [ ] Tap the **outermost key columns** and the **extreme top and bottom rows**
      of the floating keyboard — no dropped taps at the region edge (the
      touchable region is exactly the frame, with no padding, by design).
- [ ] The **first tap immediately after the keyboard appears** is not lost.
      Cycle focus/blur rapidly ~20× and tap a key immediately each time.
- [ ] Repeat the fall-through check on Android 9 / 11 / 13 / 14 if available.

### 4. Drag

- [ ] Drag to all four corners and against each edge. Confirm clamping (the
      frame never leaves the screen) and no clipping.
- [ ] Confirm the app underneath does **not** reflow or flicker during the drag
      (the IME window height is constant for the whole float session precisely
      so this cannot happen).
- [ ] Drag hard into an edge, then back out — confirm **no lost travel** (the
      host accumulates an unclamped virtual position for exactly this).
- [ ] A short tap on the grabber (below the touch slop) does **not** move the
      keyboard.
- [ ] Put a second finger down mid-drag to force an `ACTION_CANCEL`; confirm the
      position is still saved (drag end fires on cancel too).
- [ ] Dismiss and reopen the keyboard — the position is restored.

### 5. Size presets (S / M / L)

Both from the chrome bar's S/M/L button and from Settings ▸ Floating keyboard.

- [ ] Cycling presets causes **no page reload and no flash** (only `.bbfit`'s
      width changes; the existing `ResizeObserver` reflows).
- [ ] Height changes proportionally — the keyboard is never stretched or
      squashed.
- [ ] Hit-testing still lands on the right key at each scale. Type a full pangram
      at S, at M, and at L (validates `scalePortrait` and `attachSwipeGesture`
      sharing the single `rect.width / KBW` scale assumption).
- [ ] **L should be the same key size as the normal docked portrait keyboard.**
      Compare side by side; if L is noticeably smaller, the preset math is wrong.
- [ ] With every optional row enabled (adaptive + symbol + punctuation rows,
      chin on, suggestion size 1.7) **in landscape**, confirm preset L clamps to
      fit rather than overflowing or clipping.

### 6. Rotation (per-orientation position)

- [ ] Park the keyboard in a corner in portrait, rotate to landscape, rotate
      back — the portrait position is restored.
- [ ] Set a *different* position in landscape; rotate back and forth — each
      orientation keeps its own spot.
- [ ] Physical key size is unchanged across the rotation (presets are fractions
      of the shortest display side, so this should hold).
- [ ] Rotate in both directions, and rotate while the tools panel is open.

### 7. Teardown — nothing may ever be left on screen

For each of the following, confirm **no keyboard fragment remains visible**:

- [ ] Dismiss the keyboard (back / tap outside the field).
- [ ] Switch apps.
- [ ] Home.
- [ ] Recents, then swipe the host app away.
- [ ] Lock the screen, unlock.
- [ ] Switch to another IME and back.
- [ ] Force-stop the host app while floating.
- [ ] Open Clackpad Config from the keyboard (this dismisses the IME).
- [ ] Rotate while floating.
- [ ] Disable Clackpad as an input method entirely while floating.

### 8. Recovery paths

- [ ] **Renderer crash while floating.** Force one (e.g. adb-kill the WebView
      renderer process). The keyboard should come back **at the same position
      and the same size**.
- [ ] **Third renderer crash.** The lifeboat (pure-Kotlin recovery keyboard)
      appears **docked, at normal height, and FULLY TAPPABLE**. This is the
      single most important negative check in this section — if the lifeboat is
      visible but dead, `activateFallbackKeyboard`'s float reset or its
      `applyWindowGeometry()` calls are broken.
- [ ] **Settings ▸ Advanced ▸ "Use simple keyboard"** while floating: lifeboat
      appears docked, fully tappable, window height back to normal.
- [ ] Turn "Use simple keyboard" back off — the floating keyboard returns.

### 9. Accessibility (R5)

- [ ] Turn TalkBack **on** while floating. Confirm the keyboard **docks** at the
      next field focus, and that turning float on from the Float tab shows
      "Floating is off while TalkBack is on".
- [ ] Turn TalkBack **off** — floating returns at the next keyboard open.
- [ ] With TalkBack on and the keyboard docked, confirm P4.1's existing key
      labels/long-press gating are unchanged (no regression).
- [ ] With TalkBack on, walk the Float tab's toggle and S/M/L chips — each should
      announce its label and pressed state.
- [ ] With TalkBack on and floating forced off, confirm the grab bar's three
      controls are still reachable in the *docked* case — trick question: there
      is no grab bar when docked. Just confirm nothing extra is announced.

### 10. One-handed interaction

- [ ] Turn one-handed mode on (2×/3×/4×) while docked, then turn floating on:
      the rail disappears and keys are **not** double-narrowed.
- [ ] Tap the hand icon while floating: it flashes "One-handed is off while
      floating" and does nothing else.
- [ ] Dock again: the **saved one-handed multiplier and side are restored**
      exactly (the pref is never modified while floating).

### 11. Split-screen, freeform, external displays

- [ ] Split-screen: is any part of the floating keyboard untouchable? (R6 —
      `WindowState.getTouchableRegion`'s crop-to-task-bounds may apply.) Drag it
      over the *other* pane and try to type.
- [ ] Freeform / desktop windowing, if the device supports it.
- [ ] External display / Samsung DeX: the keyboard floats on the correct display
      and stays usable.

### 12. Gesture navigation and system interaction

- [ ] Gesture-nav: back / home / recents edge swipes still work with the
      keyboard floating over the screen edges (R8).
- [ ] 3-button nav: the floating keyboard does not sit under the nav bar
      unreachably.
- [ ] Shizuku pointer injection with the floating keyboard up — clicks outside
      the region reach the app.

### 13. Known limitation to confirm, not file as a bug (R7)

- [ ] Confirm that apps do **not** scroll the focused field above the floating
      keyboard, and that the keyboard can therefore cover the field being typed
      into. **This is inherent to floating IMEs** (we deliberately report a zero
      IME inset — that is the whole feature; Gboard behaves identically). Note it
      in release notes; do not "fix" it by reporting a real inset, which would
      undo the feature.

### 14. Performance (R4)

- [ ] Ten minutes of typing **floating** vs ten minutes **docked**: compare
      battery drain and device temperature. Floating composites a full-screen
      translucent surface for as long as the keyboard is up (vs ~23 % of the
      screen docked) — see `docs/PERF_BUDGETS.md`.
- [ ] `adb logcat -s ClackMetric` and compare `cold_start` float vs docked.
- [ ] Collect the new P8 spans and paste them into `docs/PERF_BUDGETS.md`:
      `float_build`, `float_show`, `float_dock`, `float_relayout`, `float_drag`,
      `float_move`.
- [ ] Confirm `touch2char` p95 while floating is **not worse** than docked. This
      is the hard project rule; if it regressed, the feature is wrong.

### 15. Settings surface

- [ ] Clackpad Config ▸ Floating keyboard toggle and the S/M/L segmented control
      both persist and both drive the keyboard at the next open.
- [ ] The setup checklist's "Allow display over other apps (optional)" row is
      **unchanged** and still describes the (unused) overlay permission —
      floating needs **no permission at all**, so that row must not have been
      relabelled.
- [ ] The Settings **live preview** and the home-screen showcase render normally
      and show **no Float tab** in their tools panel (`PreviewBridge`
      deliberately omits the bridge methods).
- [ ] Export → import config: `float_mode`, `float_preset` and the four position
      keys (`float_x_port`/`float_y_port`/`float_x_land`/`float_y_land`) ride the
      existing unscoped `prefs.all` dump. Confirm the restored install comes back
      floating, at the right size. (Position restoring across *different-sized*
      devices is fraction-based, so it should land in a sane spot rather than
      off-screen — confirm it does.)

## 10. Typed-content recovery buffer (P8.1)

**Everything in this section is DEVICE-ONLY and currently UNVERIFIED.** This
feature has never run on hardware — there is no device or emulator in the build
environment it was written in.

This section carries a specific, named obligation. `docs/ARCHITECTURE_NOTES.md`
§11.5's re-entry checklist made **real device verification of the masking and
gating** a precondition for building this at all, on the stated grounds that
"a gating bug in a feature that stores raw content" is higher-stakes than the
window-routing risks other deferred items carried. Items 1–7 below ARE that
precondition. They are not a nice-to-have regression pass: **if any of §10.1
fails, the feature is a privacy regression and should be reverted, not
patched around.**

What makes shipping this unverified defensible in the meantime is that it is
**off by default** and inert until deliberately enabled — see §10.6.

Turn it on: **Clackpad Config ▸ Privacy ▸ Text recovery ▸ 1 min / 5 min**
(takes effect at the next field focus — this service has no SharedPreferences
change listener). View it: the **Recovery** tab in the tools panel (tap the
tools icon in the function strip).

### 10.1 Privacy gating — the acceptance tests

Each of these types text, destroys it, and then asserts **nothing was
captured**. "Nothing captured" means: open the Recovery tab afterwards (in a
normal field, since the tab is hidden in private ones) and confirm no entry
appeared.

1. [ ] **Text password field** (`TYPE_TEXT_VARIATION_PASSWORD` — any app's
       login screen): type 60 characters, hold backspace until empty.
       → Recovery tab is **absent from the tab strip entirely** while the
       password field is focused; after leaving it, the buffer has **no**
       entry from that field.
2. [ ] **Visible-password / web-password variants** (`TYPE_TEXT_VARIATION_
       VISIBLE_PASSWORD`, `TYPE_TEXT_VARIATION_WEB_PASSWORD` — e.g. a
       "show password" toggle, a browser login form): same, both.
3. [ ] **Numeric password / PIN field** (`TYPE_NUMBER_VARIATION_PASSWORD`):
       same.
4. [ ] **Incognito browser tab** (Chrome or Firefox private tab, which set
       `IME_FLAG_NO_PERSONALIZED_LEARNING`): type into the address bar and a
       page text field, delete it all. → no entry from either.
5. [ ] **P2.4 force-incognito app rule.** Settings ▸ Privacy ▸ + Add app rule,
       add an ordinary app (a notes app is easiest to observe). Type 100
       characters in it and delete them. → **no entry.** This specifically
       confirms `computePrivateMode`'s *fourth* term
       (`AppPrivacyRules.isForceIncognitoApp`) reaches the capture gate, which
       is the half of re-entry item 3 that is easiest to wire up and forget.
       Then remove the rule, repeat in the same app → an entry **does** appear
       (proving the previous step tested the rule, not a coincidence).
6. [ ] **Paste, then delete.** Copy 200 characters from elsewhere, paste with
       Ctrl+V (the on-screen ctrl key → `keyCombo('v')`), then delete it all.
       → **no entry.** *This is the objection-3 acceptance test.*
7. [ ] **Autofill, then delete.** Let a password manager or Autofill fill a
       field, then delete the contents. → **no entry.**
8. [ ] **Clip-panel paste, then delete** (review follow-up — the finding this
       item exists for). Copy a card-number-shaped string (e.g.
       `4111 1111 1111 1111`) so `ClipSensitivity` flags it. Open the tools
       panel ▸ **Clipboard** tab; the card is rendered masked. **Swipe up on
       the masked card to insert it without revealing it.** Then hold backspace
       over the 16 digits. → **no entry.** Repeat from the trackpad edit
       panel's clip strip. *This is the second objection-3 acceptance test:
       until the review, both of these paths went through `commitText` and fed
       the authorship ledger, so the pasted card became a recovery entry that
       `clipClear()` and the clip-expiry setting do not reach.*
9. [ ] **Scrub-clear Undo, then delete** (review follow-up). Focus a field that
       **already holds text this keyboard never typed** — an existing note
       draft, an autofilled address, or text pasted with the *host app's own*
       long-press Paste. Trigger the scrub-clear gesture (three horizontal
       reversals), then tap **Undo**. The text comes back. Now delete ≥12
       characters of it, then navigate away. → **no entry, from either the
       delete or the leave.**

### 10.2 Provenance — capturing only what this keyboard typed

10. [ ] Focus a field that **already has text** in it (e.g. an editable note).
        Type 30 characters at the end, then select-all and delete.
        → **no entry** — the selection is not a suffix of the ledger, so the
        `endsWith` provenance check refuses it. (Contrast with #11.)
11. [ ] In an **empty** field, type 60 characters, select-all, delete.
        → an entry **does** appear (the whole selection was ours).
12. [ ] Type 40 characters, then use voice dictation to add a sentence, then
        delete everything. → the entry includes the dictated text (dictation
        *through this keyboard* is authored by it), and nothing else.
13. [ ] Insert a GIF or a signature into a field with other typed text, then
        delete backwards past it. → no entry containing text from before the
        GIF (the ledger is dropped at `commitContent`).
13a.[ ] **Delete, then retype the same prefix** (review follow-up). Type
        `Meeting at 3pm tomorrow`, hold backspace until the field is empty,
        then retype `Meeting moved to 4`. → the recovery entry is the
        **complete** original sentence, not `at 3pm tomorrow`. Variant: delete
        `meeting agenda` (14 chars) and retype 3 matching characters → the
        entry still exists and is still 14 characters, not silently discarded
        for falling under the 12-character floor. *Before the review, retyping
        ate the head of the pending entry one character at a time, because the
        swipe-restore un-record was inferred from the text rather than signalled
        by the gesture.*
13b.[ ] **Swipe-delete, then swipe back** (the case 13a must not break).
        With Settings ▸ swipe-across = delete, swipe left across the keys to
        delete ~20 characters and, **without lifting**, swipe right to restore
        them all. → **no entry at all** — the deletion did not survive the
        gesture. Repeat in landscape (the split-half key grid has its own
        gesture handler). Also confirm the characters come back in the right
        order, which is the typing-reliability half of this item.
14a.[ ] **Cross-app scope** (review follow-up). In app A (e.g. Signal) type a
        60-character draft and switch to app B (e.g. Chrome) **without
        sending**. In app B, open the Recovery tab → the app-A draft is **not
        listed**. Return to app A within the retention window and focus a field
        → it **is** listed, and restores. *Entries are filtered by the app they
        were captured in, not deleted, so both halves must hold.*

### 10.3 Thresholds, coalescing and bounds

12. [ ] Type 200 characters, **hold backspace for ~3 seconds** until the field
        is empty. → **exactly ONE** entry, not ~110. (This is the coalescing
        test; ~38 deletes/second at the auto-repeat floor.)
13. [ ] Type 8 characters, delete them. → **no** entry (`MIN_DELETE = 12`).
14. [ ] Type 30 characters, delete them, wait 3 seconds, type 30 more, delete
        those. → **two** separate entries (the 1200 ms coalescing window
        expired between them).
15. [ ] Produce **6** separate qualifying losses. → only the newest **5**
        remain (`MAX_ENTRIES`).
16. [ ] Type a draft of 60+ characters and **switch to another field** without
        deleting. → an entry appears, `MIN_LEAVE = 40`. Type a draft of ~20
        characters and switch away → **no** entry.
17. [ ] Type a draft and press **send/search/go** (the action key). → **no**
        entry. A sent message was delivered, not lost.
18. [ ] **Swipe-delete then swipe-restore** (the horizontal swipe gesture that
        deletes characters, then swipe back to restore them). → **no entry
        left behind**, because the restore consumes the pending loss.

### 10.4 Masking and restore UX

19. [ ] Open the Recovery tab with entries present. → **every** card shows
        `••••••••••`, with no exceptions and regardless of content shape.
        (Unlike clip cards, there is no "not sensitive-looking, so shown in
        plain text" case here.)
20. [ ] Tap a masked card → it reveals. Tap again → it inserts into the field
        and the panel closes. (Two taps, never one.)
21. [ ] **Swipe up on a still-masked card** → it inserts **without ever having
        been displayed**. This is deliberate, not a bug.
22. [ ] Swipe down on a card, or tap its `×` → it is forgotten; the others
        remain.
23. [ ] "Clear all" in the Recovery tab → all entries gone. Confirm it does
        **not** also clear the Clipboard tab's history, and vice versa.
24. [ ] Reveal a card, close the panel, reopen it. → the card is **masked
        again** (`revealedRecoveryIds` is panel-session-only).
25. [ ] Confirm there is **no pin control** on a recovery card at all.

### 10.5 Retention and lifetime

26. [ ] With the window set to **1 min**: capture an entry, wait 70 seconds,
        reopen the panel. → gone.
27. [ ] With the window set to **5 min**: capture an entry, confirm it is
        still there at ~2 minutes and gone after ~6.
28. [ ] **Force-stop the keyboard** (Settings ▸ Apps ▸ Clackpad ▸ Force stop,
        or switch to another IME and back) → buffer **empty**. Memory-only.
28a.[ ] **The idle-expiry test** (review follow-up). Window set to **1 min**.
        Capture an entry, then **put the phone down and do not touch the
        keyboard for 10 minutes** — no further typing, no panel opens. Then, in
        a debug build, dump the IME process heap
        (`adb shell am dumpheap <pid> /data/local/tmp/h.hprof`, pull it, and
        search it for the captured string) → the text must be **absent**.
        Before the review the sweep ran only on capture and on read, so with
        neither happening an entry sat in the warm IME process's heap
        indefinitely; a `handler.postDelayed` sweep now retires it on time.
        A weaker but device-only-friendly version of this check: after the 10
        minutes, open the Recovery tab → empty (this passes either way, which
        is exactly why the heap dump is the real test).
29. [ ] Rotate the device with entries present → entries **survive** (the
        ledger and buffer are Kotlin-side; only the WebView is rebuilt).
30. [ ] Set Text recovery back to **Off** → the next panel open shows the
        explainer, and the previously-captured entries are **gone**, not
        merely hidden (turning it off is a wipe).
31. [ ] **THE BACKUP TEST (re-entry item 4).** Capture a recognisable entry
        (e.g. type and delete `zzrecoverytest12345`). Settings ▸ Backup &
        Restore ▸ export a config file. Open the exported JSON in a text
        editor and **grep it for `zzrecoverytest`** → it must be **absent**.
        Also confirm no `recovery_*` key holds any content (only
        `recovery_window`, whose value is `"60s"`/`"5m"`/`"off"`).

### 10.6 Default-off and discoverability

32. [ ] **On a fresh install**, before touching any setting: type and delete a
        long passage, then open the Recovery tab. → the tab shows the
        **explainer**, not entries. Nothing was retained.
33. [ ] The tab's own Off / 1 min / 5 min control turns recovery on right
        there (no trip to Settings), and Settings → Privacy → Text recovery
        then shows the same choice. With entries listed, the "Keep: …" chip
        opens the same control, plus "Clear all" and "Done"; Off there wipes
        the entries.
34. [ ] `clearField`'s existing **4-second Undo flash** (scrub-clear gesture)
        still works with recovery **OFF** — this is the always-on,
        zero-retention safety net and P8.1 must not have changed it.
34a.[ ] The Undo flash still restores the **full** previous field contents
        after the review's `commitPastedText` rerouting — the ledger change
        must not have cost the undo anything. (Its privacy half is §10.1 #9.)
35. [ ] With recovery **ON**, a scrub-clear produces **both** the Undo flash
        **and** a recovery entry.

### 10.7 Accessibility

36. [ ] **TalkBack: a masked card must not read its contents aloud.** Focus a
        masked recovery card → it announces "hidden recovered text, tap to
        reveal" and **nothing of the text itself**. This is the single most
        important a11y item in this section: masking that is defeated by the
        screen reader is not masking.
37. [ ] Reveal it, then focus it again → it announces "restore text: …".
38. [ ] The `×`, the (i), the "Keep: …" chip, the Off / 1 min / 5 min
        choices, "Clear all" and "Done" all announce with their labels, and
        opening (i) reads the privacy note aloud.

### 10.8 No typing regression

39. [ ] With recovery **ON**, held-backspace auto-repeat still feels identical
        (no stutter at the 26 ms floor). The capture is a ledger substring, not
        an IPC — but confirm on hardware.
40. [ ] With recovery **ON**, sustained fast typing shows no change in
        touch→char latency. In a debug build, long-press the keyboard to show
        the metrics overlay and compare p50/p95 against recovery OFF; also
        check `adb logcat -s ClackMetric` for the `recovery_capture` span
        (emitted once per coalesced loss, as a per-capture mean).

## 11. Merged-features interaction (312f935 merge)

Nothing here is new UI — every feature below has its own section above with
the full walkthrough. This section exists only because 312f935 merged two
previously-independent lines of work (§13 of `docs/ARCHITECTURE_NOTES.md`
has the full story), and a feature interaction that works fine on either
line **alone** is exactly the kind of thing that can silently break only
where they now share code, so it's worth its own explicit device pass
rather than trusting "each half passed its own section." Unverified on real
hardware like everything else in this file — do not treat as confirmed
until run.

**Engine note:** every vernacular-LEARNING step below (promotion after 3
sightings, per-app buckets) exercises `keyboard.html`'s learner and is only
meaningful with the WebView fallback active (Settings ▸ Advanced ▸ turn
`native_keyboard` off) — the native engine does not yet observe or promote
new words (`docs/ARCHITECTURE_NOTES.md` §13.7). Steps that only toggle or
read the EXISTING store (pause/resume, forget, the "What Clackpad learned"
screen, the never-learn-app gate) are real on either engine.

1. [ ] **Vernacular in a floating keyboard.** Turn on Floating keyboard
       (Settings ▸ Keys, or the P8 flow in §"Phase 8" above) and undock the
       keyboard. In a floating session: type a made-up word 3+ times across
       separate word boundaries → confirm it still gets learned and later
       suggests (same acceptance criteria as the old P6.1 §"Phase 6" section
       above, now exercised through 6e's `vernObserve()`). Flick the
       spacebar UP to pause vernacular in the current app while floating →
       confirm the ✱ status glyph (if `state_glyphs` is on) dims and no new
       words are learned until flicked back. Floating mode rebuilds the
       WebView on dock/undock (§13.4's leak-fix note is about exactly this
       rebuild path) — after toggling float on and off a few times, confirm
       previously-learned words are STILL suggestible (the in-memory
       `LEARNED`/`LEARNED_APP` Maps get reloaded from the bridge on each
       fresh page load via `vernLoad()`, not carried across the rebuild in
       JS memory — this is the thing most likely to have silently broken).
2. [ ] **Quick-pull + Recovery tab coexistence.** Pull the spacebar DOWN
       (second-language quick toggle) and UP (vernacular pause) a few times
       with the Recovery window on (Settings, `recovery_window` != off).
       Confirm: (a) the quick-pull gestures still work exactly as in their
       own section above — no dead zone, no accidental language switch when
       you meant to pause vernacular or vice versa (they're opposite
       directions on the same gesture, worth confirming they're not
       confusable in practice, not just in code); (b) neither gesture
       creates a spurious Recovery-tab entry (they never call
       `bridge.commitText`, so nothing should be authored into the ledger);
       (c) open the Recovery tab immediately after a few pulls → the tab
       still opens normally and any real typed-then-deleted content from
       before the pulls is still there, undisturbed.
3. [ ] **Incognito tab does NOT learn — the hole this merge closed.** This is
       the highest-priority check in this section: open a genuinely private
       browsing tab (Chrome/Firefox incognito) and type a distinctive
       made-up word several times, ending each with a space. Switch to a
       normal (non-incognito) tab or app and start typing that word's
       prefix → it must **NOT** appear in suggestions. Before 312f935, 6e's
       vernacular layer on its own line only checked
       `TYPE_TEXT_FLAG_NO_SUGGESTIONS` and had no incognito awareness at
       all — this check would have FAILED (the word would have been
       learned) prior to the merge's `isSensitiveField()` union fix
       (`docs/ARCHITECTURE_NOTES.md` §13.2). Also confirm the existing
       per-app force-incognito rule (Settings ▸ Privacy ▸ Per-App Rules)
       blocks vernacular learning the same way — same union predicate,
       same acceptance bar as §"Phase 2 — privacy hardening"'s P2.1/P2.4
       sections above, now also covering this feature.

## 12. Layer 2 — learned phrasing

`docs/ARCHITECTURE_NOTES.md` §13.6 has the full design and — just as
important — the honest limits: this is two-word memorization of what the
user has actually typed, not a grammar model. Nothing below should be read
as "the keyboard understands dialect grammar" — it doesn't, and isn't meant
to. Prereqs: same as §"Phase 6 — typing intelligence"'s P6.1 section
above (a debug build, Settings ▸ Typing ▸ Your Vernacular visible).

1. [ ] **Settings toggle exists and is correctly gated.** Settings ▸ Typing
       ▸ Your Vernacular → confirm "Learn my phrasing" appears directly
       under "Learn my vernacular," defaults ON, and its hint states the
       bigrams-not-grammar limit honestly (not "learns your grammar" or
       similar overclaim).
2. [ ] **A reduplicated pair is learned and leads suggestions.** In an
       ordinary app, type a distinctive two-word sequence you wouldn't
       normally type (e.g. a made-up phrase like "zeb zeb" or reduplicate
       an uncommon word) at least 3 times across separate sentences, each
       ending with a space/punctuation. Then type the first word alone and
       start the second word's first letter → confirm the learned
       continuation appears, and leads ahead of ordinary same-prefix
       suggestions (per §13.6, pair leads rank ahead of the single-word
       vernacular lead).
3. [ ] **"Learn my phrasing" OFF stops NEW pairs, but not already-learned
       ones.** Turn the toggle off, type a NEW distinctive pair 3+ times →
       confirm it does NOT later lead suggestions. Turn it back on, confirm
       a pair learned in step 2 (before it was turned off) still predicts.
4. [ ] **Deterministic proofread (✓) protects an attested pair.** With the
       ✓ proofread button available (see §"Phase 6"'s P6.2 section for how
       to get it visible), type a sentence with your attested pair from
       step 2 doubled back-to-back if applicable, or more directly: type
       "different different" 3+ times elsewhere to promote it, then in a
       fresh field type `I found different different things and the the
       cat sat.` and tap ✓ → confirm the preview shows `the the` collapsed
       to `the` but `different different` left untouched. This is the
       literal "different different survives, the the still collapses"
       acceptance bar from the design brief.
5. [ ] **AI "Fix grammar" no longer rewrites attested vernacular.** This is
       the headline device check for this whole layer — the JS/Kotlin
       logic is covered by `tests/vernacular-layer2.test.js`'s AI-guard
       tests, but the end-to-end path (real model output through the
       actual guard through actual insertion) is device-only. On a device
       where the ✦ AI button is available (Gemini Nano-eligible chipset,
       or BYO/local-model AI configured — see §"Phase 6"'s P6.3 section):
       promote a vernacular word or pair (e.g. type "finna" 3+ times, or a
       reduplicated pair, until it's promoted — watch for the "Learned
       “finna”" flash), then type a sentence using it with a nearby genuine
       error, e.g. `I finna go their tommorow`, and tap ✦ → "Fix grammar".
       - [ ] Confirm the preview sheet's result still contains "finna" (not
             rewritten to "going to" or dropped) — the attested word
             survived the model's normalization.
       - [ ] Separately confirm an UNRELATED nearby typo in the same text
             (e.g. "their"→"there", "tommorow"→"tomorrow") — if it landed
             in a separate hunk from "finna" — still got fixed. If your
             test phrase put the typo immediately adjacent to "finna" in
             one contiguous span, the WHOLE span may revert instead (see
             §13.6's "the AI guard can lose a real fix" limit) — try a
             phrase with the typo further from the vernacular word to
             confirm typos still get fixed in the normal case.
       - [ ] Turn "Learn my vernacular" OFF (the master toggle) and repeat
             with a fresh word — confirm the guard does NOT protect an
             unpromoted/unattested word (nothing to attest, nothing to
             protect) and that the guard code path itself is skipped
             (`CFG.vernacular` gate).
       - [ ] **(Post-review) Word right before punctuation still survives.**
             Type a sentence where the attested word is immediately
             followed by a comma or period with no space, e.g.
             `I am finna, tired today` or `I am finna. Tired today`, then
             tap ✦ → "Fix grammar" → confirm "finna" still survives even
             though it's glued to the punctuation. The diff/revert logic
             and the punctuation-stripping fix itself are covered by
             `tests/vernacular-layer2.test.js`; this step is only to
             confirm the real on-device model + guard pipeline agrees.
       - [ ] **(Post-review) Multi-line message keeps its line breaks.**
             Compose a message with blank lines / paragraph breaks (e.g.
             "Hi team,\n\nI recieve the file today.\nThanks!"), tap ✦ →
             "Fix grammar" → confirm the preview and the inserted result
             both keep the original line breaks — they must NOT collapse
             into one space-joined line. (The join(' ')-flattening bug this
             guards against is fixed and unit-tested in
             `tests/vernacular-layer2.test.js`; this step confirms it
             end-to-end against a real model's output shape.)
6. [ ] **Private/incognito fields: no pair learning, no crash.** Focus a
       password field or incognito tab, type a would-be pair 3+ times →
       confirm no "Learned" flash for a pair and it never predicts
       elsewhere afterward (same acceptance bar as §11 item 3 above,
       extended to pairs).
7. [ ] **No typing-latency regression.** Sustained fast typing with "Learn
       my phrasing" ON shows no change in touch→char latency versus it
       OFF — pair tracking rides the same word-boundary events word
       learning already uses, so this should be a no-op path performance-
       wise; worth a real device confirmation per this file's standing
       "never regress typing latency" bar. **(Post-review)** Specifically
       worth confirming with a near-full `VERN_PAIRS` bucket (heavy
       multi-app user, hundreds of learned pairs) — `suggestWords()` scans
       the whole bucket on every keystroke's suggestion refresh whenever a
       previous word is set; see `docs/ARCHITECTURE_NOTES.md` §13.6's
       "Evaluated and rejected" note for why this was left as a plain scan
       rather than restructured, pending this confirmation.
8. [ ] **(Post-review) Forgetting a word in Settings also drops its
       learned pairs.** Type a distinctive two-word sequence (e.g. "my ex")
       3+ times to promote both the words and the "my ex" pair, confirm it
       leads suggestions after typing "my ", then go to Settings ▸ Typing ▸
       Your Vernacular and tap the "ex" chip to forget it. Back in the
       keyboard, type "my " again → confirm "ex" no longer leads
       suggestions, and confirm a proofread/AI-guard pass no longer
       protects "ex" from being rewritten. (Previously the per-word forget
       only cleared the flat word buckets, leaving the pair alive in
       `_pairs` — see `docs/ARCHITECTURE_NOTES.md` §13.6's "Post-review
       fixes" and `docs/BRIDGE.md`'s `learnedWords` row.)

## 13. Model catalogue coverflow (task #18)

`docs/ARCHITECTURE_NOTES.md` §14 has the full design — read it first,
especially §14.3 (the GGUF-vs-`.task` format mismatch) and §14.7 (what's
unit-tested vs. device-only). None of the checks below have been run on a
real device; everything here is unverified per this file's standing rule.
Prereqs: a debug build, Settings ▸ AI ("Downloadable On-device Model"
section is already there today — the coverflow sits above it as "One-Click
Models").

1. [ ] **Coverflow renders 7 tiles.** Settings ▸ AI → confirm a horizontally
       scrollable row of tiles appears under "One-Click Models", one per
       official-release entry (Qwen2.5-1.5B/3B/7B, Gemma-3-4B, Llama-3.1-8B,
       Qwen3-14B, Phi-4-14B) — the "abliterated" siblings and the two
       null-`downloadUrl` placeholder entries from Nooz's catalogue must NOT
       appear (§14.2's filter).
2. [ ] **Centered tile is visibly larger/brighter than the side tiles**, and
       scrolling smoothly rescales tiles as they cross the center, snapping
       the nearest tile to center when you lift your finger.
3. [ ] **Every tile is honestly marked "Not usable by Clackpad yet."** Per
       §14.3, this is the expected/correct state for every tile in the
       bundled catalogue today (all `.gguf`, none `.task`) — this is NOT a
       bug. Confirm no tile shows a "Download" button; each instead shows a
       "Why not?" button.
4. [ ] **"Why not?" opens an honest explanation.** Tap it (or tap the tile
       itself) → confirm the dialog names the actual reason (GGUF vs. a
       `.task` bundle Clackpad's engine needs), not a vague "unavailable,"
       and shows the entry's HF source repo.
5. [ ] **Size and estimated min-RAM are still shown** on an incompatible
       tile (context, even though the verdict badge itself is replaced by
       the incompatibility notice) — spot-check one tile's numbers against
       `ai-catalogue/models.json`'s `sizeBytes` for that `id` (e.g.
       Qwen2.5-1.5B-instruct-q4 = 1,100,000,000 bytes → "1.0 GB").
6. [ ] **Every tile is TalkBack-focusable with a full label.** Enable
       TalkBack, swipe through the AI section → confirm each tile is
       reachable as one focus stop and announces name, size, and state in
       that order (not three separate unlabeled sub-elements, not silent).
7. [ ] **Plain taps work with no swipe required.** With TalkBack OFF, tap a
       tile that is NOT currently centered (e.g. one near the scroll edge)
       → confirm its action (today: the "why not" dialog) fires from that
       single tap, without first needing to scroll it to center.
8. [ ] **The end-to-end download/enable flow (device-only, needs a real
       `.task`-compatible entry — none exist in the bundled catalogue
       today, see §14.3/§14.7).** To exercise this without waiting on a
       Nooz catalogue update: temporarily rename one small entry's
       `hfFile`/`downloadUrl` in a local copy of
       `models_catalogue.json` to end in `.task` (do NOT commit this — it's
       a test-only edit; the file stays a `.gguf` in reality and would still
       fail to load, so this only exercises the DOWNLOAD/UI plumbing, not
       real inference), reinstall, and:
       - [ ] Confirm that tile now shows a real verdict badge (fits
             comfortably / tight / won't fit, matching your device's actual
             RAM/storage) and a "Download" button instead of "Why not?".
       - [ ] Tap Download → confirm a dialog shows the size and a note
             about using Wi-Fi/mobile data, with Download/Cancel buttons.
       - [ ] Confirm → confirm the SAME progress line the pre-existing
             manual "Model URL" flow shows (percent + MB) appears on the
             tile itself, and the on-keyboard network-activity dot lights
             while it's in flight (§P2.5b precedent).
       - [ ] Tap the tile's Cancel button mid-download → confirm the
             `DownloadManager` job actually stops (check the system
             Downloads/notification list, not just the UI), the partial
             `.part` file is removed, the network-activity dot turns back
             off within ~1s, and the tile returns to a "Download" state
             (not stuck "Downloading…").
       - [ ] Let a download complete → confirm `localmodel_enabled` turns
             on automatically (Settings ▸ AI's "Use my downloaded model"
             toggle should now read ON without you touching it) and that
             tile now shows "Downloaded — active" with a "Delete model"
             button, matching §14.5.
       - [ ] Tap "Delete model" → confirm the file is gone
             (`LocalModelAi.isDownloaded()` false — the pre-existing manual
             flow's own "Delete model" button, if visible, should also now
             read "not downloaded") and the tile returns to a fresh
             "Download" state.
9. [ ] **Space exhaustion is honest.** On a device (or after filling
       storage) where free space is under ~500 MB + a tile's size, confirm
       that tile's verdict reads "Won't fit" (not "Tight") even if the
       device has plenty of RAM — §14.4's storage-is-an-absolute-gate rule.
       If you can't easily fill a real device's storage, this is also
       covered by `ModelFitVerdictTest.kt`'s
       `verdict is WONT_FIT on storage alone even with unlimited RAM` case
       — treat that as the automated proxy for this check.
10. [ ] **No typing-latency regression.** The coverflow only builds when
        Settings ▸ AI is opened (not on every keystroke/keyboard frame) —
        confirm ordinary typing in another app shows no change in
        touch→char latency with this change present versus a build without
        it, per this file's standing "never regress typing latency" bar.

## 14. Store flavors — `play` + `foss` (F-Droid)

`docs/ARCHITECTURE_NOTES.md` §15 has the full design and the
dependency-by-dependency verdict table — read it first. None of the checks
below have been run on a real device; everything here is unverified per
this file's standing rule. Prereqs: install the `foss` debug APK
(`./gradlew installFossDebug`, or side-load
`app/build/outputs/apk/foss/debug/app-foss-debug.apk`) on a device that
**does have Play services present but not signed in / not the active
account**, if possible, so a genuine "billing unreachable" state is being
tested rather than just "Play Store absent."

### 14.1 Pro section shows the coming-soon state, never fetches a price

1. [ ] Settings ▸ Advanced → scroll to "Clackpad Pro" (or wherever the Pro
       section currently lives) → confirm the perks card renders exactly as
       it does on `play` (same perk list, same "Clackpad is free forever…"
       hint).
2. [ ] Confirm the unlock control reads **"Pro unlock — coming soon on this
       store"**, is visibly disabled/dimmed, and tapping it does nothing (no
       toast, no crash, no billing UI of any kind).
3. [ ] Confirm there is **no "Restore purchase" link** in this state (there
       is nothing to restore — no billing client exists in this flavor).
4. [ ] Confirm the hint text under the button explains Play Billing isn't
       included in this build, without implying Pro is coming to this store
       "soon" in the literal sense — the label is about the unlock
       mechanism, not a roadmap promise.
5. [ ] **No billing network/service calls.** Watch `adb logcat` for any
       `BillingClient`/Play Store service-connection log lines while opening
       this section repeatedly — confirm there are none (the `foss`
       `BillingManager` stub's `start()` is a true no-op; nothing in it ever
       calls `BillingClient.newBuilder` at all, since the class doesn't
       exist in this flavor's classpath).
6. [ ] **A restored backup with `pro_unlocked=true` still works.** Using the
       `play` build (or by hand-editing SharedPreferences on a rooted/debug
       device — `pro_unlocked` is deliberately excluded from the app's own
       export/import per §7.4/`NON_PORTABLE_PREFS`, so this needs a
       lower-level path), set `pro_unlocked=true`, then open Settings ▸
       Advanced on `foss` → confirm the section shows the unlocked "Clackpad
       Pro unlocked" state and the thank-you hint, with **no crash and no
       attempt to verify the flag against a billing client that doesn't
       exist**. This is the "don't crash on the flag" requirement — the
       entitlement key itself is non-portable by design; this only confirms
       the app doesn't choke on a device that happens to have it set true.

### 14.2 AI degradation states

7. [ ] Settings ▸ AI → confirm the status line settles on the same
       "isn't available on this chipset" message `play` shows on an
       unsupported chipset (this is honest: Gemini Nano genuinely isn't
       available in this build, full stop — the message doesn't need
       flavor-specific wording to remain true). No crash, no hang on
       "Checking device support…".
8. [ ] Confirm "AI next-word predictions" / "Smart sentence complete" toggle
       normally; with no BYO-AI and no downloaded local model configured,
       confirm typing produces ordinary dictionary-based suggestions with no
       error toasts.
9. [ ] Configure "Bring Your Own AI" with a real OpenAI-compatible endpoint
       → confirm Rewrite/Tone and Smart Complete work exactly as they do on
       `play` with BYO-AI configured (this path never touched ML Kit on
       either flavor).
10. [ ] Download an on-device model via "Downloadable On-device Model" (or
        the One-Click Models coverflow) → confirm the MediaPipe-backed
        local-model Rewrite/Tone/Complete flow works exactly as on `play`
        (this path is MediaPipe, unaffected by the flavor split).
11. [ ] Draw mode (handwriting → text): confirm drawing a stroke and
        submitting it fails gracefully — no crash, `onInkResult("")`
        behavior, whatever the keyboard's existing empty-result UI does
        today — since `InkRecognizer` on `foss` always reports failure (the
        model can only ever download via a Play-services API this flavor
        doesn't have; `play` already fails the same way on a Play-less
        device, per §15.2).

### 14.3 Manifest / build sanity (can be done without a device)

12. [x] `./gradlew assemblePlayDebug` and `./gradlew assembleFossDebug` both
        end `BUILD SUCCESSFUL` — verified by the agent, see
        `docs/ARCHITECTURE_NOTES.md` §15.5.
13. [x] `com.android.vending.BILLING` is present in
        `app/build/intermediates/merged_manifest/playDebug/.../
        AndroidManifest.xml` and absent from the `fossDebug` equivalent —
        verified by the agent, see §15.5.
14. [ ] Install both flavors side-by-side is **not expected to work** (same
        `applicationId`, no suffix, by design — see §15) — confirm
        installing `foss` over an existing `play` install (or vice versa)
        is rejected by the OS as a signature mismatch (different debug
        keystores would differ per flavor's actual signing, or F-Droid's own
        signing for a real `foss` release) rather than silently corrupting
        either install. This is expected/acceptable per the task's explicit
        "update-in-place is NOT required" scoping — just confirm the
        failure mode is a clean install rejection, not a broken app.

## 15b. Local GGUF inference (llama.cpp port) + `.task` catalogue entry

This section is almost ENTIRELY device-only. This build environment has no
Android device/emulator — everything below is genuinely unverified, not
"probably fine." See `docs/ARCHITECTURE_NOTES.md` §16 for what WAS
verified (real compile, real link, real APK packaging, real license/URL
checks) and what that leaves open.

1. [ ] On a real arm64-v8a device: Settings → AI → One-Click Models →
       download one small GGUF entry (e.g. a `phi4` or small `qwen3` tile).
       Confirm the download completes via the existing DownloadManager UI
       and the tile flips to "Downloaded — active."
2. [ ] With that GGUF model active, trigger Rewrite (any tone) and Complete
       from the keyboard. Confirm real, coherent generated text appears —
       not just "no crash." Compare output quality/latency subjectively
       against the existing MediaPipe `.task` path if a `.task` model is
       also tried.
3. [ ] Confirm `LlamaCppEngine`'s single-thread executor holds up under
       rapid repeated taps (mash Rewrite several times quickly) — no ANR,
       no crash, no garbled output from two calls racing (they shouldn't be
       able to, by construction — see §16.8 — but this is exactly the kind
       of thing that only shows up on a real device under real timing).
4. [ ] Force-switch models mid-use: download a GGUF model, use it once,
       then download the `.task` entry (or vice versa) and confirm the
       PREVIOUS model's file is actually gone (`adb shell run-as
       com.clackpad.ime.debug ls files/models/` — expect exactly one of
       `local.gguf`/`local.task`, never both) and the new one works.
5. [ ] Kill and relaunch the keyboard (or the whole app process) with a
       GGUF model active, then trigger Rewrite again — confirm
       `LlamaCppEngine`'s process-global native state (a fresh process
       means a fresh, unloaded model) reloads correctly rather than
       crashing on stale native pointers from a previous process.
6. [ ] On an **armeabi-v7a-only** device (or one that reports it, if a real
       32-bit-only phone isn't available): confirm every GGUF tile shows
       "Not usable on this device" / "Needs a 64-bit ARM device" (never a
       download that silently fails), and that `.task` tiles remain
       unaffected — the ABI restriction should be GGUF-specific, not
       global.
7. [ ] Download the one `.task` catalogue entry (FunctionGemma 270M) and
       confirm: (a) the download itself succeeds (the whole point of
       switching from litert-community's gated releases to this verified
       ungated mirror — see §16.5), (b) the confirm-download dialog showed
       its Gemma Terms of Use license BEFORE the download started, (c) it
       actually loads via the existing MediaPipe `LocalModelAi` path
       (unchanged by this task) and produces SOME output — it is a
       function-calling model, not a general chat model, so don't expect
       fluent prose; confirm it doesn't crash or hang instead.
8. [ ] Memory/thermal: load the LARGEST GGUF entry a device's `ModelFitVerdict`
       says "Fits comfortably," run several Rewrite/Complete calls back to
       back, and watch for OOM kills or the device visibly throttling —
       the RAM threshold math (`ModelFitVerdict`'s `RAM_WEIGHT_MULTIPLIER`/
       `RAM_COMFORTABLE_FACTOR`) is Clackpad's own conservative ESTIMATE
       (see that file's kdoc), not measured against a real llama.cpp
       process's actual footprint — this is the first real chance to find
       out if it's conservative enough.
9. [ ] Confirm the format badge ("GGUF · llama.cpp" / "TASK · MediaPipe")
       renders correctly and legibly on both the tile and — via TalkBack —
       is announced in the tile's contentDescription (see
       `SettingsActivity.tileContentDescription()`).
10. [ ] Confirm the non-permissive-license row (shown on the card for any
        entry whose license isn't Apache 2.0/MIT — currently every Gemma/
        Llama 3 entry) renders legibly and doesn't visually overflow the
        tile at any device font-scale setting.

## Home-screen widgets (2026-11-04)

The five widgets, their sizes, data, refresh and taps are described in
[`docs/widgets.md`](widgets.md); its **Owner-verify** list is the full
device checklist. Nothing there has been run by the agent. Steps that
`adb` can help with (debug build, package `xyz.mdhv.clackpad.debug`):

1. [ ] Place each of the five widgets from the launcher's widget picker
       and work through `docs/widgets.md` §Owner-verify items 1-11.
2. [ ] Confirm the widgets are bound and see their sizes:
       ```bash
       adb shell dumpsys appwidget | grep -A8 xyz.mdhv.clackpad
       ```
3. [ ] Confirm exactly one pending boundary alarm (midnight or the next
       card due, with a 10-minute window) and that it is gone after the
       last Clackpad widget is removed:
       ```bash
       adb shell dumpsys alarm | grep -B2 -A6 'xyz.mdhv.clackpad'
       ```
4. [ ] Time and time zone: in Settings → System → Date & time, turn off
       automatic time zone and pick another zone, then change the time
       manually past a card's due time. Every placed widget redraws (day
       names, "as of" times, due vs coming up). Switch the phone's
       language and confirm the day names follow.
5. [ ] Settings › Privacy › "Widgets: counts only": On hides every word on
       Due Cards and the Review & Word of the Day widget at once; Off
       brings them back.
6. [ ] Look Up bar: the Dictionary opens with the keyboard up; dismiss it,
       open a word's graph and come back: the keyboard stays down.
## 16. Custom Grid editor — every key visible (round 20, item D)

Robolectric covers the logic and layout (`CustomGridModelTest`,
`CustomGridPlanTest`, `SettingsCustomGridEditorTest`,
`NativeKeyboardViewCustomGridShiftTest`); these need a real device.

1. [ ] Settings > Keys & Layout > Grid Geometry > Custom, with nothing saved:
       the editor shows the default board — Q..P / A..L + backspace / Z X C V,
       a wide space, B N M + enter — and the "Special keys" palette lists
       Space, Enter, Backspace and Shift. Nothing on the live keyboard changes.
2. [ ] Select a key, tap another cell: they swap. Select the spacebar and
       press Wider/Narrower: it grows/shrinks one cell. Tap an empty cell then
       "Shift": a shift key appears there. Every control is comfortably tappable.
3. [ ] Rearrange (move Enter, put Shift bottom-left) and type in a real field:
       the keys sit and work where the editor put them. On the grid Shift: tap =
       one capital, two quick taps = caps lock (the key and the Trackpad Row
       tile both show the lock), a tap on the lock releases it, hold Shift and
       type with a second finger.
4. [ ] An existing letters-only custom grid (saved before this update) still
       loads: Backspace/Enter/Space read "unplaced — default spot" and the board
       still has them; opening the editor changes nothing until you edit.
5. [ ] Turn the Punctuation row switch (editor) on: the row appears under the
       keys; Shift's "Trackpad Row ›" link scrolls to that editor.
6. [ ] With the WebView keyboard (Settings > Advanced > "Native keyboard" off) and a
       custom grid that has special keys: the letters keep the custom
       arrangement (backspace/space/enter at the WebView's own fixed spots).
7. [ ] Landscape with a custom grid: unchanged (letters in the grid's reading
       order on landscape's own fixed keys; no shift key from the grid).
8. [ ] Move the spacebar by selecting an empty cell and tapping the Space chip,
       and by selecting a letter and tapping the bar: the bar stays ONE key
       (the chip never says "2 bars"). With a letters-only grid, place Space
       from the chip: it comes out two cells wide, and the amber note naming
       the letters the default Space covers goes away.
9. [ ] On a small phone (360dp) or with the Large font, select the spacebar:
       Narrower / Wider and Copy / Clear / Done are all fully readable, one
       line each.

## 17. Suggestion strip — divider over the trackpad, dictionary / thesaurus icons (round 21, item A)

Native portrait keyboard only (landscape's strip sits beside the trackpad and is unchanged).
The unit and Robolectric renders prove the geometry (the divider is measured within a pixel of
the orb's centre in every state); what only a phone can show is how it reads and feels.

1. [ ] Type `Dg` in a search box (nothing to suggest): the thin divider stands directly above
       the trackpad orb in the function row, and `Dg` sits to its left. (It used to stand at
       about 61% of the board's width, right of the orb.)
2. [ ] Type `the`: the typed word is left of the divider, the best suggestion right of it, the
       rest trail off to the right. Drag the suggestions left/right: they scroll as before; the
       next keystroke puts the divider back over the trackpad.
3. [ ] Nothing typed (next-word suggestions): no divider, the first suggestion sits over the
       trackpad. Set Settings > "Suggestion size" to its largest (and its smallest, 0.8, which the board treats as 1.0): the divider is still over the
       trackpad, with the typed word, shrunk if need be, left of it.
4. [ ] Type a very long word (`internationalization`): it stays readable left of the divider
       (smaller, then ending in "..."), never running under the dictionary / thesaurus icons
       or across the divider.
5. [ ] Trigger "Fix typos" (`the the `): the chip at the right end does not touch the
       suggestions or the divider.
6. [ ] One-handed mode (either side, 2x and 3x): the trackpad moves with the keys, and the
       divider moves with it: still directly above the orb.
7. [ ] The first strip icon is the solid tilted book with M over D (the dictionary: opens
       Define); the second is the approximately-equal sign (a wave over two bars; opens
       Similar). Both about the same height, press-dimmed, easy to hit.

## R21-B. Tools Panel fling / inertia (round 21, item B)

Robolectric cannot show motion, so the feel is only checkable on a phone. The
physics are pinned by `FlingMathTest`, `ToolsTabClipFlingTest` and
`ToolsFlingSurfacesTest`; the filmstrips are `DeviceParityClipFlingFilmstripTest`
(`-Dskinparity=1`, `build/device-parity/clip_fling_*.png`).

1. [ ] Clipboard with 5+ clips: push the cards HARD with one finger and lift
       while still moving. They keep rolling for about two seconds, slowing
       like a flywheel, wrap round the loop past the last clip, and come to rest
       with one card exactly centred. No jolt as they stop, no bounce, no
       overshoot. A medium flick rolls about 3-4 cards in roughly 1.5 s.
2. [ ] A very hard flick never goes more than about 8 cards (about one lap of a
       7-8 clip loop), in roughly 1.3-1.7 s; it starts at the finger's own speed
       (no slow-down at lift-off) and sheds it a little faster than a gentle one.
3. [ ] Flick the other way: same, backwards.
4. [ ] While the cards are still clearly moving, touch them with one finger and
       lift (no drag): they stop right where they are, then ease onto the nearest
       card. Nothing is pasted, armed or deleted, even if the finger landed on a
       card or on the red bar of an armed card.
4b. [ ] Flick, wait until the cards have visibly come to rest (the last
       half-second of the roll is a barely-moving creep), and tap the centred
       card: it pastes on the FIRST tap (the creep does not count as "catching").
4c. [ ] Flick, then at once tap a category chip (123 / @ / Abc) or the search
       button on the rail: it answers on the first tap (the chip filters, the
       search opens); the rail never "catches" the cards. Try it with the rail
       on the right (Nav bar layout: Vertical) too.
5. [ ] While rolling, touch and DRAG: the cards follow the finger one for one
       from where they were and a new flick rolls again.
6. [ ] A slow drag that you hold still before lifting eases onto the nearest
       card as before (no roll). A tap on a card still pastes; a short wobble
       under the touch slop is still a tap; swipe down still arms, swipe down
       again deletes; swipe up pastes; the pin badge and the category rail work.
7. [ ] Settings > Keys > Accessibility > Reduce motion ON (and, separately, the
       phone's Battery Saver ON with "Auto-reduce motion in Battery Saver"
       left on): a flick no longer rolls; the cards ease onto the nearest card
       as before. Turn both off and the roll is back.
8. [ ] Settings > Nav bar layout: Vertical (rail on the right): the same roll.
       Landscape board: the same roll.
9. [ ] Flick the Clipboard, then switch tab or close the panel mid-roll: no
       crash, no stray movement when you reopen it.
10. [ ] Other surfaces now coast after a flick and stop dead at their ends (no
       glow, no bounce), and a touch on a coasting surface only stops it (no
       tap lands): Dictionary entry (a long word like "key"), Macros list (6+
       saved macros), Transform rows (short screen / large font), GIF
       masonry, AI tone cards, the nav tab strip (hscroll and vscroll), and the
       Text Recovery cards (rolls on and rests on a card; 3+ entries).
10b. [ ] Same rule on those surfaces: a control beside the coasting list answers
       on its first tap (GIF search/recents icons, Dictionary language boxes and
       search box, Transform category strip, AI translate card while the tone
       row coasts, Text Recovery corner chip, nav Back), and a tap after the
       coast has all but stopped lands on what it settled on.
10c. [ ] Sticker editor: tap the emoji tool, flick the emoji strip along the
       bottom: it coasts and stops at its ends; a touch on the coasting strip
       only stops it (no emoji added), the next tap adds one.
11. [ ] Already coasted before and should feel unchanged: Symbols (grid and
       category strip), Emoji, Stickers, Vernacular list.

12. [ ] Layers (Settings > Keys & Layout > Layers keymap, with a keymap from the web Studio's Layers tab imported). Robolectric tests
       already drive hold / toggle / one-shot / reset on hide / rollover across a layer change (`NativeKeyboardViewLayersTest`,
       `LayerStateTest`), so this item is only what needs a person and a phone:
       a. Fast two-thumb typing across a `mo:` key, releasing in sloppy order: nothing dropped, nothing doubled.
       b. A normal sentence at full speed on the home layer with layers on: no change in feel; glide typing still works.
       c. The lit look of a latched `tg:`/`to:` key and an armed `osl:` key reads clearly on your skin, and on one light-on-dark extreme.
       d. TalkBack: every layer key reads sensibly, a click on a `mo:` key acts as next-key-only, and each layer change is announced.
       e. Rotate to landscape and back, switch apps, hide and reopen the keyboard: always home.
       e2. Landscape (person-only): a layer of up to 3 rows by 10 columns splits evenly around the trackpad and reads well at thumb
       reach; a 4-row or 12-column layer is usable or only legal; a layer of 5+ rows or 13+ columns never strands you (the board stays
       as it was); `mo:` held with one thumb while the other types, in sloppy release order, drops and doubles nothing; the lit look of
       a latched key reads on your skin in landscape; the `ctrl`/`tools`/`shift` cells behave like the chips; TalkBack reads each key.
       f. A dense layer (10 by 5): is it usable, or only legal?
       Not automated and not yet covered by a test: screen-reader click on `mo:`, glide being off on a non-home layer, the
       Containment kill-switch fallback, reset on a new field.
