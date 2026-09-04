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
  `dev.aarso:crash-recovery`'s default uncaught-exception handler (the IME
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

`:crash-recovery` is taken as a plain Gradle subproject pointing into the
submodule, **not** `includeBuild("../shared-libraries")` — that build pins AGP
8.9.1 and Gradle refuses two AGP versions in one composite graph. This means
`git submodule update --init --recursive` is now required to configure the
build, not just to fill in assets.

## Do not touch

- **Signed-release / Play Billing config** once set: do not churn it.
- Privacy-policy target **`mdhv.xyz/clackpad/privacy`**.
- Release signing reads env vars (`CLACKPAD_KEYSTORE_*`): never commit release secrets. (The committed `clackpad-debug.keystore` is debug-only.)
- Own design language: do **not** migrate to Hyle.
