# Clackpad

> **Constellation** · `state: active` · public · [registry: `Personal-Tracker/CONSTELLATION.md`](https://github.com/mbaliga/Personal-Tracker/blob/main/CONSTELLATION.md)
> "Clackpad": tactile split-QWERTY Android IME (WebView + Kotlin), trackpad + on-device ML + haptics. Package `xyz.mdhv.clackpad`. **Own design language (unique landing screen), no Hyle dependency.**

A tactile, physical-style split QWERTY keyboard for Android: metallic keycaps,
a signature prediction "fret" strip, an optional joystick and an optical
trackpad/trackball, implemented as an Android `InputMethodService` backed by a
WebView.

The Android IME app lives in [`clackpad/`](clackpad/), see its
[README](clackpad/README.md) for architecture and build instructions.

## Docs

- [`docs/ARCHITECTURE_NOTES.md`](docs/ARCHITECTURE_NOTES.md) — bridge surface,
  config surface, WebView setup; ground truth vs. any stale planning doc.
- [`docs/PERF_BUDGETS.md`](docs/PERF_BUDGETS.md) — latency spans + budgets.
- [`docs/MANUAL_TEST_CHECKLIST.md`](docs/MANUAL_TEST_CHECKLIST.md) — every
  device-only verification step, with exact `adb` commands.
- [`docs/widgets.md`](docs/widgets.md) — the five home-screen widgets: sizes,
  data, refresh, taps, privacy, and what only a device can verify.
- [`docs/PORTING_PLAN.md`](docs/PORTING_PLAN.md) — multi-platform porting plan
  (a plan only, nothing built): iOS keyboard extension, desktop, Ubuntu Touch, macOS, Windows.

## Extensions

Clackpad can be extended without any code in the keyboard: a `.cpx` package of
declarative JSON (Tools Panel tabs, actions, theme packs, suggestion styling,
options) plus optional sandboxed pages. Users install them from a file, a pasted
link or the public catalog under **Settings > Extensions**; they install switched
off, list their permissions, and never see typed text outside an explicit tap.
Developers: [`docs/EXTENSIONS.md`](docs/EXTENSIONS.md) (reference and 10-minute
quick start), [`docs/EXTENSIONS_CATALOG.md`](docs/EXTENSIONS_CATALOG.md), and the
SDK in [`clackpad/extensions-sdk/`](clackpad/extensions-sdk/) (`validate.mjs`,
`pack.mjs`, JSON Schemas, a `hello` starter). `npm test` covers the validator.
Two worked, annotated examples (fret suggestions and Send to Obsidian) are at the end of
[`docs/EXTENSIONS.md`](docs/EXTENSIONS.md#worked-examples); their source packages, built `.cpx`
files and catalog index are in [`extensions/`](extensions/) (not bundled in the app).

## Web configurator (Studio)

[`web-config/`](web-config/) is a browser-based, WYSIWYG configurator
(`studio.html`) plus a classic flat settings-form builder (`index.html`) for
authoring a Clackpad profile outside the app — both produce the same
`.clackpad.json` a device's Settings → Backup & Restore (or the manifest's
file-open filter) imports directly. See
[`web-config/STUDIO.md`](web-config/STUDIO.md) for what it is, what travels
with an exported profile, and how it's published
(`.github/workflows/deploy-studio.yml` + `scripts/build_studio.mjs`) —
including the still-open question of which public domain serves it.

## Store flavors: `play` + `foss`

The app builds as two product flavors, same `applicationId`
(`com.clackpad.ime`), same source everywhere except three files:

- **`play`** — today's app: Play Billing (Clackpad Pro) + ML Kit GenAI/Smart
  Reply/Digital Ink. Build with `./gradlew assemblePlayDebug` /
  `bundlePlayRelease`.
- **`foss`** — for F-Droid and other non-Play stores. No Play Billing, no ML
  Kit (all Google-proprietary/Play-tied deps dropped from the dependency
  graph, along with the `com.android.vending.BILLING` manifest permission).
  Everything else — typing, trackpad, glide, Your Vernacular, BYO-AI, the
  downloadable local model (MediaPipe) — is identical. Build with
  `./gradlew assembleFossDebug`.

See [`docs/ARCHITECTURE_NOTES.md` §15](docs/ARCHITECTURE_NOTES.md) for the
full dependency-by-dependency verdict table and what's honestly *not*
independently audited for F-Droid inclusion yet.

## JS logic tests (headless, no device needed)

`assets/keyboard.html`'s pure logic (autocorrect, glide decode, auto-pair,
code-mode tables) is extracted into a DOM-free CommonJS module and tested
under Node's built-in test runner:

```bash
npm test    # regenerates tests/generated/ then runs node --test
```

See `scripts/extract_logic.mjs` for what's extracted and why, and
`tests/*.test.js` for coverage. These are regression snapshots of current
behavior, not a claim that it's optimal.

## Where built releases live

Release artifacts are **not** tracked in this repo. `.github/workflows/build-aab-release.yml`
builds the AAB and attaches it to a GitHub Release — download it from there.
`.gitignore` has had `*.apk` / `*.aab` in it the whole time, but gitignore only
applies to *untracked* files, and `clackpad/releases/clackpad-1.2.0-vc49.apk`
(98,338,346 B) + `.aab` (78,192,908 B) predated the rule — 176.5 MB of binary
every clone paid for, for nothing the Release page doesn't already cover.
DEBLOAT D1 `git rm --cached`'d both so the rule finally binds. They stay in git
*history*: shrinking that needs a history rewrite of a published branch, which
is the owner's call, not a cleanup's, so this makes future checkouts smaller
and leaves the existing pack file exactly as big as it was.

## Network egress allowlist (no device or build needed)

"No new network egress. Ever." is Clackpad's core differentiator. A static
guard greps every Kotlin source tree that ships in the APK — `clackpad/app`
**and** the `:crash-recovery` module in the `shared-libraries` submodule — for
network-capable API usage
(`HttpURLConnection`, `.openConnection(`, `DownloadManager`, OkHttp/Retrofit/
Volley, raw sockets, …) and fails if any match falls outside the small,
individually-justified allowlist of confirmed legitimate call sites:

```bash
./scripts/audit_network_calls.sh
```

See the script's header comment for the current allowlist and why each entry
is on it, and `docs/ARCHITECTURE_NOTES.md` / `docs/BRIDGE.md` for the full
network-call-site audit it was derived from.

## WebView renderer guard (no device or build needed)

Clackpad's four WebViews — the keyboard, the Settings live preview, the word
graph, the game — all share **one** renderer process (one app process, the same
`file://` origin, no `android:process` anywhere in the manifest). The default
`WebViewClient.onRenderProcessGone` returns false, and its documented
consequence is that the framework kills the whole app process. That process is
also the IME's, so a renderer death in a screen with nothing to do with typing
takes the keyboard down with it.

A second static guard fails if any `object : WebViewClient()` lacks an
`onRenderProcessGone` override:

```bash
./scripts/audit_webview_clients.sh
```

What each override *does* is a per-screen judgement (rebuild in place, close
the screen, drop a preview); the guard only enforces that one exists.

## Keyboard health + crash recovery

Two separate mechanisms, because keyboard failures come in two shapes:

- **Fatal** — a throwable, a native crash, an ANR. `ClackpadApp` installs
  `com.asystemofcells:crash-recovery`'s default uncaught-exception handler (the IME
  service runs in the default process, so this covers the keyboard too), and
  `SettingsActivity.onCreate` shows the recovery screen on the next launch. The
  module also mines `ActivityManager.getHistoricalProcessExitReasons`, so native
  deaths and ANRs surface even though no handler ever ran.
- **Non-fatal** — a renderer that is attached, correctly sized and painting
  nothing; a landscape build that threw; a float mode that gave up. Nothing
  crashes, so there is no throwable and no `ApplicationExitInfo` record.
  `HorizKeebService.recordKeyboardHealth()` writes a `kb_health_*` row and
  `SettingsActivity.healthCard()` turns it into one plain sentence at the top of
  Config's home and Advanced screens.

The health card is **passive and self-expiring**: it renders nothing at all
unless the keyboard actually degraded in the last 48 hours, it never dialogs,
there is at most **one** toast per IME instance across all health events, and
Dismiss hides that event rather than the feature. False positives here cost a
happy user their trust, so anything that condemns a keyboard (see
`READY_TIMEOUT_MS` and the three-rung ladder in `onReadyTimeout`) is deliberately
slow and cheap-first. Nothing is ever sent anywhere without a tap: **Share
report** is an `ACTION_SEND` hand-off, and `audit_network_calls.sh` covers the
crash-recovery module precisely so that stays checkable.

## Farewell flow (IME disabled)

Disabling an IME kills its process, so the app's only long-lived component is
the thing being torn down: `onDestroy()` has no ordering guarantee during a
disable, a `ContentObserver` registered by the service dies with it, and
background Activity starts are blocked from Android 10 regardless. There is no
supported way to show anything *at* the moment of disabling, and a
notification-on-disable is a deliberate non-goal for the same reason.

So `SettingsActivity.updateImeLifecycleState()` polls
`InputMethodManager.getEnabledInputMethodList()` on resume and offers
`FarewellActivity` on the enabled -> disabled **edge**. The whole state machine
is `FarewellPolicy.next()` — a pure function with whole-journey unit tests
(`FarewellPolicyTest`), because "shows twice" and "never shows" are both bugs in
the ORDER of its pref writes rather than in its rules. It shows at most once:
guarded by the edge itself (`ime_enabled_last_seen`), a one-hour minimum tenure
so nobody mid-setup is asked why they left, a 90-day floor, and a permanent
"Don't ask again".

The enabled/disabled reading is confirmed against a second, independently
stored one (`Settings.Secure.DEFAULT_INPUT_METHOD`) before a disable is ever
acted on. Being absent from the enabled list while still being the system's
default IME means the system is mid-change — an app update, a profile switch —
not that anybody turned the keyboard off; that reads as *inconclusive*, writes
no prefs and leaves the edge unconsumed, so a transient gap can never ask a
happy user why they left.

Nothing is transmitted. **Send feedback** builds the text only when tapped and
hands it to `ACTION_SENDTO`/`mailto:` (falling back to an `ACTION_SEND`
chooser); **Rate on Play** is an `ACTION_VIEW` hand-off. The device-context
block is in the visible message body, labelled as editable, and includes one
line from the health ledger only when `KeyboardHealth.shouldShow()` — the health
card's own gate, dismissals included — would have shown it. Both surfaces go
through that one gate: the card calls it directly, because it renders a
multi-line layout, and the farewell calls `KeyboardHealth.summaryLine()`, which
needs a single string and delegates its whole decision to it. So an event the
user dismissed is never volunteered into their email.

`:crash-recovery` is taken as a plain Gradle subproject pointing into the
submodule, **not** `includeBuild("../shared-libraries")` — that build pins AGP
8.9.1 and Gradle refuses two AGP versions in one composite graph. This means
`git submodule update --init --recursive` is now required to configure the
build, not just to fill in assets.

## Do not touch

- **Signed-release / Play Billing config** once set: do not churn it.
- Privacy-policy target **`asystemofcells.com/privacy`** (the house policy; `docs/privacy.md` is the app-specific text).
- Release signing reads env vars (`CLACKPAD_KEYSTORE_*`): never commit release secrets. (The committed `clackpad-debug.keystore` is debug-only.)
- Own design language: do **not** migrate to Hyle.

## Licence

Source-available, view only: see [LICENSE](LICENSE). You may read the code and propose changes through pull requests. You may not copy, build, run, modify or reuse any part of it, for commercial or non-commercial purposes, without written permission: see [COMMERCIAL-LICENSE.md](COMMERCIAL-LICENSE.md). Third-party components keep their own licences (`NOTICE.md`), and the example extensions under `extensions/` are MIT licensed.

The app itself is freemium: free to install and use, with optional paid extras. The store listing covers the app; this licence covers the source.
