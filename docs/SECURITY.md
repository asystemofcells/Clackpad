# Clackpad — security and release-hygiene notes

Written in round 30 (hardening, lane D). Everything here is checked by something that runs: `ManifestSecurityTest`,
`ProguardRulesTest`, `IntentGuardsTest`, `SecretPrefsTest` (JVM), `scripts/audit_network_calls.sh`,
`scripts/audit_webview_clients.sh`, `scripts/check_r8_release.sh`, `scripts/compare_apk_components.sh` and lint
(`./gradlew :app:lintDebug`, policy in `clackpad/app/lint.xml`). If a table below disagrees with the manifest, the
tests fail; fix the table and the manifest together.

## Exported components

Everything else in `AndroidManifest.xml` is `android:exported="false"`; every component states the flag explicitly.

| Component | Why it is exported | What it accepts | Guard |
|---|---|---|---|
| `SettingsActivity` | Launcher (`MAIN/LAUNCHER`); the keyboard's own deep links; file-manager "open this config" | `section`, `anchor`, `pro_feature`, `pick_gif` extras; `VIEW` of `application/json` (`content:`, `file:`) | `section` must equal a known section id (unknown is ignored); `anchor` only selects a header inside that section; `pro_feature` is `take(40)` and only toasts; `pick_gif` only opens the system picker. The JSON import refuses our own private files (`IntentGuards.isOwnPrivateFile`), reads at most 2 MB (`readTextBounded`, a multi-GB "config" used to be read whole), writes only keys that already have the declared type, and never writes `NON_PORTABLE_PREFS` (`pro_unlocked` and `SecretPrefs.KEYS`). |
| `DictionaryLauncher` (alias of `DictionaryActivity`) | Second launcher icon | `MAIN/LAUNCHER` only | Takes no data. The target `DictionaryActivity` is not exported. |
| `NoteOpenActivity` | "Open with" / "Share to" for `.txt`/`.md` and shared text | `VIEW` of `text/plain`, `text/markdown`, `octet-stream` named `*.md`; `SEND` text or file | Invisible, no UI. File bytes are read through `NoteImport.read` (2 MB cap, NUL sniff, UTF-8/16 only). A `file:` Uri under the app's own data dir is refused. Everything in `handle()` runs inside `runCatching` (the activity shares a process with the keyboard; a throw would take the IME down). No other app's data is touched: only the Uri the sender was able to hand over. |
| `ClackpadWidgetProvider` | Home-screen widget (the platform delivers `APPWIDGET_UPDATE`; `DATE_CHANGED` is a system broadcast) | Only those two actions | `onReceive` acts on `ACTION_DATE_CHANGED` and otherwise defers to `AppWidgetProvider`; no extras are read. Its `PendingIntent`s are `FLAG_IMMUTABLE`. |
| `HorizKeebService` | The input method | `android.view.InputMethod` | `android:permission="android.permission.BIND_INPUT_METHOD"`: only the system can bind. `meta-data android.view.im -> @xml/method` (one `keyboard` subtype). |
| `rikka.shizuku.ShizukuProvider` | Shizuku hands the app its binder | Shizuku's own protocol | `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"` (a signature|privileged permission that only the system/Shizuku holds), as Shizuku's integration guide requires. |

Not exported, deliberately: `FileProvider` (`grantUriPermissions` only, per-insert one-shot grants), `ExtensionPageActivity`
(its `ext_id`/`ext_page` extras are re-checked against the store: the extension must exist, be enabled, outside safe mode,
and declare that page), `ExtensionsActivity`, `GraphActivity`, `NotesGraphActivity`, `AnalyticsGraphActivity`, `VoicePermissionActivity`,
`FarewellActivity`, `CrashHistoryActivity` (and `shared-libraries`' `CrashRecoveryActivity`), the note editors, and every game screen.

`PendingIntent`s: `ClackpadWidgetProvider` (3, all `FLAG_IMMUTABLE`) and `HorizKeebService` (1, `FLAG_IMMUTABLE`). None is mutable.
Static shortcuts (`res/xml/shortcuts.xml`) target non-exported activities by class, which the launcher may do for the app's own shortcuts.

## Where the keyboard hands things to other apps

`openUri` (the keyboard page's bridge), the smart-action chips and the app-launch chips all go through
`IntentGuards.isSafeViewUri`: `http(s)`, `tel`, `mailto`, `geo`, `sms/smsto`, `market`, and `content://com.android.calendar/` only;
at most 2048 chars; no control characters. `intent:`, `file:`, `javascript:` and every other `content:` authority are refused.
Extension `openUri` has its own stricter check in `ExtensionActions` (a literal scheme from `ExtensionLimits.URI_SCHEMES`, a granted
`uri:<scheme>` permission, no whitespace) and is deliberately not routed through the general list, because it allows `obsidian:`/`logseq:`.

## Permissions

| Permission | Why |
|---|---|
| `SYSTEM_ALERT_WINDOW` | Optional; the landscape side strips are overlay windows (`landParams`, `TYPE_APPLICATION_OVERLAY`). Never used to read the screen. |
| `VIBRATE` | Key haptics. |
| `RECORD_AUDIO` | Dictation only, asked at the first tap of the mic through `VoicePermissionActivity`. |
| `POST_NOTIFICATIONS` | Occasional discovery tips. |
| `INTERNET` | Extension catalog/packages (user-initiated GET), optional BYO-AI, optional Tenor search, optional model download. Cleartext is refused (`network_security_config.xml`). |

The merged manifest in the built APK also carries what libraries add: `com.android.vending.BILLING` (Play Billing),
`ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `FOREGROUND_SERVICE`, `RECEIVE_BOOT_COMPLETED` (WorkManager, pulled in by ML Kit's model
downloader), `com.google.android.apps.aicore.service.BIND_SERVICE` (Gemini Nano), `moe.shizuku.manager.permission.API_V23` and the
`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` AndroidX adds. `ManifestSecurityTest` pins the SOURCE manifest's five;
`scripts/compare_apk_components.sh` lists and diffs what actually ships (85 entries, identical in debug and release). `QUERY_ALL_PACKAGES` is not requested; `<queries>` names
three messaging packages and the launcher-activity intent (to show app names in Analytics).

## Network

All traffic is HTTPS only. `network_security_config.xml`: `cleartextTrafficPermitted="false"`, system trust anchors only, no user CAs,
no per-domain exceptions. The model download (`SettingsActivity.downloadModel`) used to accept `http://` and hand the file to a native
loader; it now requires `https://`. `RemoteAi` no longer follows redirects (the `Authorization` header would otherwise be replayed to
the redirect target). The request allowlist is `scripts/audit_network_calls.sh` (CI runs it).

## Payment keypad (Settings > Numpad)

The payment keypad (`NativeNumpadKeypad`) is a native Canvas view: no WebView, no JavaScript, no bridge, no network and no new
permission (the haptics reuse the existing `VIBRATE`). Its digit typefaces are bundled static TTFs (`res/font/kp_*.ttf`, OFL-1.1, listed on
the Licences screen). Its only input is the user's own taps. Keys are handed to the same commit/backspace path as the native numeric keypad,
and are never logged, stored or counted by the keypad itself (it has no analytics hook and does nothing different in password/PIN
fields: it types exactly what was tapped, like `NativeNumericKeypad`). Its settings are two strings in `clackpad_prefs`
(`numpad_scope`, `numpad_options`); `NumpadOptions.sanitize` keeps only the five known keys with known values, at every read, at every write
and at process start (`PrefSanitizer`), so a hand-edited import cannot put anything else in front of the painter.

## WebViews

| WebView | Loads | JS | Bridge | file/content access | Notes |
|---|---|---|---|---|---|
| Keyboard (`HorizKeebService.makeKeyboardWebView`) | `file:///android_asset/keyboard.html` | on (it is the keyboard) | `AndroidBridge` (`@JavascriptInterface` methods only) | off (explicit) | other hosts are served locally by `shouldInterceptRequest`; `gifs.`/`stickers.` containment uses `IntentGuards.isInside` (canonical path + separator) |
| Settings live preview | `file:///android_asset/keyboard.html?preview=1` | on | `PreviewBridge` (stubs) | off (explicit) | |
| `GraphActivity`, `NotesGraphActivity`, `AnalyticsGraphActivity` | `https://*.local` fake hosts answered by `shouldInterceptRequest` | on | `ClackpadNotes` / `ClackpadWords` (small) | off | `shouldOverrideUrlLoading` returns true |
| `ExtensionPageActivity` | `https://ext-<id>.clackpad.local/` (the sandbox) | on | `__cpNative.call` only; the dispatcher enforces the extension's declared permissions | off, file-URL access off, mixed content blocked, Safe Browsing on, DOM storage off | The only WebView that runs third-party-authored code. |
| `GameActivity` | `file:///android_asset/game.html` | on | `GameBridge` | off (explicit) | |

Every `WebViewClient` handles `onRenderProcessGone` (`audit_webview_clients.sh`). No WebView enables remote debugging.
`ManifestSecurityTest` asserts that every source file that builds a `WebView` sets `allowFileAccess`/`allowContentAccess` to false and never
enables universal file access.

## What is stored, backed up and exported

| Data | Where | Auto Backup / device transfer | Settings export |
|---|---|---|---|
| BYO-AI key and endpoint, Tenor key | `clackpad_secrets.xml` (`SecretPrefs`) | **excluded** | never written; never importable |
| Clipboard history (verbatim copied text) | `clackpad_secrets.xml` | **excluded** | never written; never importable |
| Analytics (counts, optional words) | `analytics.db`, `clackpad_analytics.xml` | **excluded** | has its own export button |
| Settings, snippets, learned words, extension options | `clackpad_prefs.xml` | included (Google-encrypted; end-to-end when the lock screen is set) | written (learned words optional) |
| Notes, GIFs, stickers, installed extensions | `files/` | included | not part of it |
| Analytics export file | `cache/exports/` | not backed up (cache) | purged on next export / launch |

Before round 30 the API keys and the clipboard history sat in `clackpad_prefs.xml`, so they were in the cloud backup AND written
verbatim into every exported config file (a file the app itself says is "expected to be handed to someone else"), and a hostile config
could set `byo_endpoint`/`byo_key` and point the user's typed text at another server. `SecretPrefs` moves them on first launch
(`ClackpadApp.onCreate`) and `SettingsActivity.NON_PORTABLE_PREFS` now includes them.
Extension options (including a granted folder's Uri string) stay in `clackpad_prefs.xml` and are backed up; the Uri is only a name,
the persisted SAF grant itself is never restored, so after a restore the extension reports "no folder" until the user picks it again.
The crash log written by `shared-libraries/crash-recovery` is a stack trace, not typed text.

## Logging

`Log.*` calls were read for interpolated values: none writes typed text, clipboard contents, a key, a query or a note. The
WebView console is forwarded at ERROR (keyboard) / WARNING+ERROR (preview) only, and the page's own `console.error` calls log
exceptions, not input. `NetworkAudit` logs hosts only, debug builds only. There is no Timber.
Exception messages are passed to `Log` as throwables: `org.json` exceptions can quote a few characters of the offending JSON
(for example a malformed `learned_words`), which stays in logcat of a debuggable build; release is not debuggable.

## Release build

- `debuggable` is set only on the `debug` build type (`ManifestSecurityTest` rejects it in the manifest and in the release block).
- R8 is **off by default** for release (owner decision, see `app/build.gradle.kts`); `-Pclackpad.minify=true` builds it, with the keep
  rules in `proguard-rules.pro` for everything reached by name (WebView bridges, Shizuku user service + AIDL, JNI class, application class,
  annotations) and `res/raw/keep.xml` for the drawables/mipmaps `getIdentifier` looks up. `scripts/check_r8_release.sh` proves them against
  the real `mapping.txt`; the procedure and the on-device pass that is still required before flipping the default are in `docs/RELEASE_CHECKLIST.md`.
- Native libraries are 16 KB page aligned (`libclackpad-llama.so` linked with `max-page-size=16384`; `digital-ink-recognition` 19.0.0,
  whose `libdigitalink.so` is aligned, replaced 18.1.0, whose was not). Lint `Aligned16KB` stays enabled.
- The Play bundle keeps all languages in the base split (`bundle.language.enableSplit = false`) because the app applies its own locale below Android 13.

## Third-party libraries

Versions pinned in `app/build.gradle.kts`, `settings.gradle.kts` and the wrapper. No dependency uses a dynamic version.

| Library | Version | Notes |
|---|---|---|
| Android Gradle Plugin / Kotlin / Gradle | 8.13.2 / 2.1.0 / 8.14.3 (`distributionSha256Sum` pinned) | |
| androidx.core:core-ktx / androidx.autofill | 1.13.1 / 1.1.0 | newer exist; no known security fix between |
| Shizuku api / provider | 13.1.5 | |
| ML Kit smart-reply / language-id / translate | 17.0.4 / 17.0.6 / 17.0.3 | on-device models, downloaded by Google Play services |
| ML Kit digital-ink-recognition | 19.0.0 | transitively `okhttp 3.12.1` and `okio 2.0.0` (from `digital-ink-common`) for the model download only; both are old (okhttp 3.12 is end-of-life). Not reachable from app code and no app data goes through it; cannot be bumped without ML Kit's own release. |
| ML Kit genai-rewriting / genai-proofreading | 1.0.0-beta1 | beta; chipset gated; fails soft |
| MediaPipe tasks-genai | 0.10.24 | bundles protobuf-javalite that predates CVE-2024-7254 (deeply nested protobuf groups, DoS). It parses only the user-chosen local model file. Update with MediaPipe. |
| Guava | 33.2.1-android | |
| Play Billing (`billing`, not `-ktx`) | 9.1.0 | |
| llama.cpp | commit `360e1349f0009c5ad99d21e3c4546b707addc68a` | fetched by CMake `FetchContent` at that exact commit at build time (needs network on a clean build) |
| Test only: JUnit, org.json (reference), Robolectric | 4.13.2 / 20240303 / 4.14.1 | never packaged |

I checked these against what I know; no scanner was run (no network scanners, by instruction). Dependency verification metadata
(`gradle/verification-metadata.xml`) was **not** enabled: it needs hashes for every AGP/KGP/Robolectric artifact and their transitive
POMs, the build here is run offline-ish behind a rate-limited proxy, and one missing entry turns a clean build into a failure.
Revisit when the dependency set stops moving. What is in place instead: the wrapper checksum, `gradle/actions/wrapper-validation` in CI,
and exact versions everywhere.

## CI

`.github/workflows/ci.yml` (new, read-only token, no secrets): wrapper validation, `npm test`, both audit scripts, `:app:lintDebug`, and the
JVM guard tests above. `build-apk-release.yml` outputs are unchanged (it gained `timeout-minutes` and `fail_on_unmatched_files`, so a missing APK
fails the job instead of publishing an empty "latest" release). `build-aab-release.yml` now takes the keystore through `env` instead of
interpolating the secret into the script, requires all four signing secrets (it used to check only the keystore), verifies the bundle
signature with `jarsigner` before publishing, and deletes the keystore afterwards.
Actions are pinned to major tags (`@v4`). Pinning to commit SHAs is better and was not done because the SHAs could not be looked up
from this environment; do it with Dependabot or `pin-github-action` when convenient.
The AAB is published to a prerelease (Release assets do not count against Actions storage). If the repository is public, so is that bundle:
it holds no secret (it is signed with the upload key, whose private half stays in secrets) but it is a Play-ready build. Make the repo or the
release private if that matters.

## Lint

`./gradlew :app:lintDebug` on this tree (AGP 8.13.2): 27 errors and 1,412 warnings before; 0 errors and 232 warnings after.
No `MissingPermission`, `UnsafeIntentLaunch`, `ExportedContentProvider`, `HardcodedDebugMode`, `Recycle` or `MissingTranslation` finding was reported at any point. Fixed: `NewApi` (Haptics, AppLocale,
ExtensionsActivity: runtime guards were there but through a local `sdk` val lint cannot follow, and one real unguarded
`unregisterOnBackInvokedCallback`), `ByteOrderMark` (four literal BOMs in source, now `"﻿"`), `Aligned16KB`, `AppBundleLocaleChanges`.
Suppressed in code, each with its reason at the site: `GestureBackNavigation` x3 (the 13+ callback is registered; the override is the older path),
`RestrictedApi` x1 (androidx.autofill's own documented builders), `WrongThread` x1 (a few-ms PNG that must hand off on the main thread),
`SetJavaScriptEnabled` x2 (the keyboard and its preview are bundled pages; the other WebViews already carried a justification).
Turned down in `lint.xml` with reasons: `UseKtx`, `ViewConstructor`, `DrawAllocation`, `DiscouragedApi`, dependency freshness,
icon duplicates, `ApplySharedPref`, `LockedOrientationActivity`, `UnusedAttribute`, `StaticFieldLeak` (four named files, all hold the application context),
the one German `Typos` hit. Left visible as warnings, not fixed: `SetTextI18n`, `ClickableViewAccessibility`, `ObsoleteSdkInt` (harmless dead branches),
`MissingQuantity`/`PluralsCandidate`, `UnusedResources` (four strings), `TypographyEllipsis`.
