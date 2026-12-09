# Clackpad — multi-platform porting plan

> Part of the constellation-wide porting program (`Personal-Tracker/PORTING_PROGRAM.md`, 2026-10-06).
> Status: **PLAN — nothing in this document has been built.** Every claim about a target platform is
> labelled with its evidence class (§0). This file is owned by the lead planning session; a platform
> track updates only its own §4 row and reports in this repo's own state file, `STATE.md`.
> Written against `main` at `d133066` (2026-09-12). The change that adds this file also adds one pointer
> line each to the README.md "Docs" list and the STATE.md "Next steps" list, and touches nothing else.
> R-, OQ- and F-numbers are the program's rules (§3), owner questions (§8) and shared-foundation items (§6);
> PT:D-L is a decision in `Personal-Tracker/DECISIONS.md`.

**In one paragraph.** Clackpad's product is one 14,010-line HTML file (`keyboard.html`) that holds the whole
keyboard and all of its typing intelligence, hosted by an Android `InputMethodService` over a WebView bridge.
That file is already close to host-independent: Studio boots it in a desktop browser today behind a stubbed
bridge, and 84 Node tests exercise its extracted logic. What does not travel is the *category*: a third-party
on-screen keyboard that any app can use exists only on Android and iOS. So iOS is the single like-for-like port
(a custom keyboard extension), Linux and Windows are credible only as a reframed on-screen-keyboard app ("Clackpad
Desk"), and Ubuntu Touch and macOS can carry only thin companions. All of it waits on one keystone: turning the
bridge's synchronous reads into a host contract an asynchronous host can serve (§6, K0), which is JavaScript and
documentation and whose first half does not wait on a reframe ruling. Tier C. Nothing here is a decision: rulings
are the owner's (§8), and every "proposal" in this file is unruled.

## 0. Evidence labels (never dropped)

`PLAN` (this document) · `CI (hosted VM)` · `SIMULATOR` · `CI-APPROX — NOT DEVICE EVIDENCE` ·
`NEEDS-DEVICE-VALIDATION` (NDV) · `NEEDS-OWNER-VALIDATION` (NOV) · `NOT-APPLICABLE` (with reason). Program
additions used here: `BROWSER-HEADLESS` (headless Chromium on a hosted runner), `CONTAINER-BUILD-ONLY`.
This build environment has no phone, tablet, handheld, Mac or emulator (STATE.md "Owner-verified"; docs/REMAINING.md),
so every IME runtime behaviour on every target is NDV and no port "works" until the owner's pasted output says so.
Hosted CI can show that something compiles or that logic passes, never that a keyboard types into another app.

## 1. What this repo is, in porting terms

- **Product.** Clackpad (formerly Horizkeeb): a tactile split-QWERTY Android soft keyboard with glide typing,
  autocorrect over a 118,708-word list, on-device "Your Vernacular" learning, a trackpad that can drive the system
  pointer through Shizuku, optional on-device AI, and companions (WordNet dictionary and Leitner review, word
  graph, typing test, a game, a web configurator). Core rule: "No new network egress. Ever." (README.md; SCOPE.md).
- **State and targets today.** Active; 146 commits, 2026-06-23 to 2026-09-12. The build files say versionName
  1.2.0 / versionCode 49 and package `xyz.mdhv.clackpad` (`clackpad/app/build.gradle.kts`); `STATE.md` still says
  v0.9.0 and `com.clackpad.ime`, and README.md still documents `play`/`foss` flavours the build does not have (no
  `productFlavors`). This plan follows the build files; the stale text is a follow-up (end of §8). Targets: the
  Android IME (debug APK to a GitHub prerelease on every push to `main`; a manual signed-AAB workflow for Play
  closed testing, not evidenced as submitted); the static `web-config/` configurator (GitHub Pages must serve the
  repo root, `web-config/STUDIO.md`); Node dev tests. No Linux, macOS, Windows, iOS or Ubuntu Touch build exists,
  and no KMP, Compose, Tauri, Capacitor, Electron or PWA appears anywhere in the repo.
- **Stack.** Kotlin 2.1.0, AGP 8.13.2, Gradle 8.14.3, JDK 17, compileSdk/targetSdk 36, minSdk 28; modules `:app` and
  `:llama-native`. UI is one HTML/CSS/JS file in a WebView plus programmatic `android.widget` Views (no Jetpack
  Compose). A C++17 JNI bridge to llama.cpp compiled from source at commit `360e1349`, arm64-v8a only by owner
  choice. ML Kit, MediaPipe tasks-genai, Shizuku, Play Billing 9.1.0. Own design language; no Hyle.
- **Size (measured 2026-10-06).** Kotlin: 38 files, 19,196 lines (`find clackpad -name '*.kt' -not -path '*/build/*'`
  piped to `wc -l`); `keyboard.html` 14,010 lines / 901,098 bytes; `game.html` 891; `web-config/` html and js 2,616;
  C++ 479. Tests: 9 Node files with 84 tests (`grep -hcE '^\s*(test|it)\(' tests/*.test.js`, summed) and 2 Kotlin files
  with 24 `@Test`. CI runs `assembleDebug` and `bundleRelease` only; neither test suite runs in CI today.

## 2. Portable core vs platform-bound layers

| Module / dir | Role | Portability | Approx LOC | Notes |
|---|---|---|---|---|
| `clackpad/app/src/main/assets/keyboard.html` | The whole keyboard: layouts, autocorrect, glide, Vernacular, quick-pull, tools panel, float chrome | web | 14,010 | Reads `window.AndroidBridge` (line 2956). 35 call lines on 11 value-returning bridge methods are synchronous; 5 hard-coded `*.clackpad.local` URLs (8 lines mention the hosts) serve dictionary, GIF and sticker fetches; 15 `localStorage` uses. Boots in Chromium behind a stubbed bridge (Studio) |
| `docs/BRIDGE.md`, `web-config/shared/field-map.js` | Host contract (prose); config schema (134 rows) and the `.clackpad.json` format | other (specs) | 1,103 + 395 | BRIDGE.md's headline says 64 methods; `grep -cE '^\s*@JavascriptInterface\s*$'` finds 84 in `HorizKeebService.kt` (BRIDGE.md calls its own tally narrative). Regenerate from source (K0.1) before trusting either |
| `assets/` data: `dict_full_en.txt`, `defs/`, `dicts/`, `skins/`, `models_catalogue.json` | 118,708 words (1.04 MB), WordNet glosses (6.2 MB), 11 language packs | other | n/a | Plain files; every port ships them with their NOTICE.md obligations, referenced in place at build time, never as committed copies |
| `web-config/` | Studio and Classic configurators, profile store | web | 2,616 | Already cross-platform. Studio fetches `../clackpad/app/src/main/assets/keyboard.html` by relative path, so a host must mirror that layout. The natural settings UI for any non-Android port |
| `game.html`, `GameActivity`, word-graph (submodule), `GraphActivity` | Culture game; word graph | web (hosts android-bound) | 891 + 163 | Content is web, hosts are thin. `shared-libraries` is empty on this checkout and pinned to branch `claude/handoff-pr7-lc9jb1` |
| `HorizKeebService.kt` | IME host: WebView, bridge, floating mode, voice, clipboard, recovery ledger | android-bound | 5,293 | 67 lines mention `InputConnection`. Every port re-implements this against the target's text-input mechanism; about 1,500 lines are Android window-manager tricks with no analogue |
| `SettingsActivity.kt` with `KbConfig`, `PreviewBridge`, picker, insets | About 132 prefs, live preview, backup, model download, Pro | android-bound | ~9,158 | Must stay in lock-step with `buildConfigJson` (ARCHITECTURE_NOTES §7.1). A port's settings UI is Studio itself |
| Dictionary, Review, Wordbook, WordOfDay, widget | WordNet dictionary, Leitner review, home-screen widget | android-bound (native Views over plain text) | ~1,261 | No web implementation exists, so every non-Android host needs a new UI over the same data |
| `AiEngine`, `InkRecognizer`, `TranslateEngine`, `LocalModelAi`, `LocalGgufAi`, `RemoteAi`, `ModelCatalogue`, `ModelFitVerdict` | On-device AI; opt-in BYO endpoint | android-bound; `ModelFitVerdict`, `ModelCatalogue.isTaskCompatible` pure Kotlin (24 tests) | ~1,052 | ML Kit has no port path anywhere. The pure-Kotlin islands (also `ClipSensitivity`, `NetworkIndicator`) have no consumer off Android; no JVM host is planned |
| `clackpad/llama-native/` | llama.cpp via JNI | native-c | 696 | Upstream builds everywhere; the 398-line JNI bridge, `android/log.h` and `nativeLibraryDir` do not. Known-good only for Android arm64 |
| Shizuku files, `FallbackKeyboardView`, `FloatChromeView`, `Haptics`, `BillingManager`, `AppPrivacyRules`, `NetworkAudit`; `scripts/`, `tests/` | Pointer injection, fallback keyboard, float chrome, haptics, Play Billing, per-app rules; Node tests and the egress guard (Kotlin tree only) | android-bound; the Node tooling is other | ~1,450 + ~2,276 | Android pieces dropped or remapped per target; the Node tooling runs anywhere |

Platform-bound APIs that matter:

| API | Where | Porting impact |
|---|---|---|
| `InputMethodService`, `InputConnection`, `EditorInfo` | `HorizKeebService.kt`, manifest | This is the app category. An iOS extension's `textDocumentProxy` exposes insert, delete, cursor offset and before/after context, a small part of the bridge. Ubuntu Touch's keyboard is a Maliit plugin in the system image. macOS, Windows and Linux input-method frameworks are composition engines, not on-screen keyboards, so a desktop port is an on-screen-keyboard *app* that injects input |
| WebView, `AndroidBridge` with synchronous returns, `shouldInterceptRequest` virtual hosts | `makeKeyboardWebView`, `keyboard.html` | Every other web host (WKWebView message handlers, Qt WebChannel, WebView2, WebKitGTK/Tauri) is asynchronous, and some cannot intercept an arbitrary `https://` host. Hence K0 |
| Overlay windows, insets, floating mode, Shizuku with hidden `injectInputEvent` | `HorizKeebService.kt`, `ShizukuMouseController.kt` | No analogue. A desktop keyboard is an ordinary always-on-top window and gets pointer injection natively; iOS keyboards cannot float or inject a pointer; a confined Ubuntu Touch click is denied both |
| Haptics, speech, sensors, widget; ML Kit, MediaPipe, llama JNI; `HttpURLConnection` and `DownloadManager` (the only code-level egress) | `Haptics.kt`, the service, AI classes, `RemoteAi.kt` | Remapped or hidden by capability on every port in v1 (§3 do-not-build, §6); the egress guard is Kotlin-only (K0.8) |
| Play Billing, `pro_unlocked`, `mdhv.xyz` watermark; SharedPreferences, SAF, VIEW intent for `.clackpad.json` | `BillingManager.kt`, `KbConfig.kt` | Billing is Play-only (StoreKit 2 on Apple; nothing elsewhere, §8 Q7). Config is easy to replace: `.clackpad.json` with `field-map.js` is the portable form; `pro_unlocked` is NON_PORTABLE |
| Clipboard history, `commitContent` (GIF, sticker) | `HorizKeebService.kt` | Desktop clipboards are fine, but Wayland clipboard watching needs a protocol or focus; rich commit is Android-only; iOS keyboards write the pasteboard only with Full Access |

## 3. Binding rules this port must not break

- **On-device only; typed text is never logged, persisted or transmitted.** Data safety "No data collected. No data
  shared." stays true after every change (SCOPE.md hard constraints; docs/privacy.md; docs/data-safety.md, which
  demands a revisit when a networked SDK is added). Proposal: treat each new platform listing the same way, with a
  per-platform privacy statement first.
- **"No new network egress. Ever."** `scripts/audit_network_calls.sh` fails the build on network-capable APIs outside
  its allowlist; a new call site joins the allowlist in the same commit with a written justification. User-asked
  egress today: the BYO-AI endpoint, user-initiated model download, opt-in GIF search. docs/REMAINING.md: "Cloud
  sync / accounts / any new network egress" is "not on the table regardless of other instructions". No telemetry,
  ever. A port needs an equivalent guard for its host language (K0.8); v1 of every port has no egress path.
- **Own design language; never Hyle** (README "Do not touch"; PT:D-L). This plan proposes no Hyle dependency, token
  file, `Tokens.qml` or F1 consumption, and none may be added.
- **Do-not-touch** (README.md): signed-release and Play Billing config; the privacy URL `mdhv.xyz/clackpad/privacy`;
  signing only through `CLACKPAD_KEYSTORE*` environment variables; no committed secrets. No port job holds a key (R5, R6).
- **Legal hygiene** (SCOPE.md; NOTICE.md): never decompile or extract assets from any third-party keyboard, on any
  OS; the removed flick-up prediction concept stays removed; no third-party brand or hardware-model names in
  user-facing strings (device names appear here only as validation targets). WordNet's notice travels verbatim with
  its no-publicity clause (Princeton's name stays out of store listings); wordfreq Apache-2.0, G6 MIT, llama.cpp
  and ggml MIT, Streamline CC BY 4.0 and the Gemma Terms (shown before any Gemma download) ship in every port.
- **Identity and bridge discipline.** Package `xyz.mdhv.clackpad`; `bb-keyboard/` and `com.clackpad.ime` are never
  resurrected (HANDOFF-PR7 §8); a port changes no Android identifier and writes no per-platform identifier before a
  NAMES.md row exists (R11). Every bridge method is documented in docs/BRIDGE.md in the same commit as its JS
  caller; `buildConfigJson` and `buildPreviewJson` carry identical key sets; `pro_unlocked` is never exported.
- **Do-not-build** (docs/REMAINING.md): cloud sync, accounts, any new egress; contacts import (ask first); more
  cosmetic or lighting packs; native-script Indic input; a hard Gemini Nano dependency; Gboard/SwiftKey AI-suite
  parity; always-on generative rewriting. This plan adds none; desktop-side substitutes for ML Kit are
  not planned. **Apple platforms are the exception, by owner ruling 2026-11-19:** iOS, iPadOS and macOS use Apple's own
  on-device model through the Foundation Models framework (IOS.7), under the same limits Android's AI already has
  (optional, capability-gated, user-initiated, on-device, never a hard dependency).
- **Environment honesty and privacy gates** (STATE.md; docs/REMAINING.md; docs/PERF_BUDGETS.md "No device numbers
  exist yet"; docs/privacy.md). P8 floating mode, P8.1 recovery and GGUF have never run on hardware, and a port
  never claims device behaviour. Recovery is default-OFF, memory-only, masked and never active in password,
  incognito or user-marked-incognito fields; private mode gates `textBeforeCursor`, `textAfterCursor`,
  `aiRewrite`, `aiComplete` and `startVoice`. A port preserves these before shipping the feature (K0.9).
- **llama.cpp and flavours** (ARCHITECTURE_NOTES §15-16; HANDOFF-PR7 Decision A, "Ask the user. Do not infer it."):
  llama.cpp is compiled from source at `360e1349`, arm64-v8a only by owner choice ("skip 32-bit"), and the pin is
  bumped only after a real build, so a desktop or Apple build at that commit is new ground. §15 designs `play`/`foss`
  same-surface stubs that the build does not have; this plan reuses the stub *pattern* as capability flags (K0.6)
  and neither assumes nor reopens the decision.
- **Regression protections, data and submodule** (HANDOFF-PR7 §7-8; MERGE-HANDOFF §7): keep the two LAUNCHER entries,
  the 118,708 words, the Dictionary/Review/Graph activities, the widget and the notices. Re-tuning autocorrect against
  the 118k list is "the single highest-risk item"; K0b is sequenced around it. The model catalogue is refreshed only by
  a human running `scripts/refresh_model_catalogue.sh`. `shared-libraries` must be checked out or the graph ships
  blank; it is an asset source set, not `includeBuild`, because the two repos' AGP versions cannot coexist.
- **Two standing gaps, not rules.** There is no LICENSE file (NOTICE.md says "Clackpad's own project license" without
  naming one), which gates every store or distro submission. Colour meaning is not a rule here and the program's I-3
  scope for non-Hyle repos is open (OQ-26); the owner is red-green colourblind and Studio declares green and red
  status tokens (`web-config/studio.html` lines 15, 65-66, 131-132), not audited here. Until ruled, nothing new a
  port adds encodes meaning in red or green alone.

## 4. Target matrix (owner's order)

| Target | Feasibility | Approach | Blockers | Effort (eng-weeks, estimate) | Evidence today |
|---|---|---|---|---|---|
| Ubuntu Touch | reframe | Thin companions only: a Studio click and a dictionary/review click hosting web content (webapp-container or a QML web view, chosen by a spike). The keyboard cannot be a click: Lomiri's keyboard is a Maliit plugin in the system image and layouts reach it by upstream merge request | No third-party keyboard path (`NOT-APPLICABLE` for "Clackpad as an Ubuntu Touch keyboard"); K0; web host and local-file loading unverified; clipboard and haptics under confinement unknown; no licence; no device on record (OQ-1) | 4, excluding K0 | PLAN |
| Linux desktop | reframe | "Clackpad Desk": an on-screen keyboard and trackpad app for touch laptops, 2-in-1s, handhelds in desktop mode, accessibility use. `keyboard.html` in a web shell (Tauri 2, R8's default for web content) behind the K0 contract; text injection layered by environment; trackpad becomes native pointer injection; settings are Studio; AppImage and deb first | No single injection path (GNOME exposes no third-party input-method protocol; surrounding-text reads exist only where a protocol offers them); K0; focus behaviour of an always-on-top keyboard per compositor unknown; no on-device voice engine; no licence; private-repo CI (OQ-20) | 10, of which about 3-4 is K0 | PLAN |
| iOS / iPadOS | moderate | The one like-for-like port: a custom keyboard extension hosting `keyboard.html` in a WKWebView with an async script-message bridge and a URL-scheme handler for the virtual hosts, plus a SwiftUI container (Studio, dictionary, review, graph, game). Unsupported capabilities hidden by flag; AI through Apple's Foundation Models framework, capability-gated, once the IOS.7 spike shows the keyboard extension can call it | Extension memory ceiling (community-reported 48-60 MB, unverified) against a WebView-hosted UI; no network or shared container without Allow Full Access (settings and Pro path unknown); no microphone; haptics unknown; App Review of a WebView keyboard unknown; Apple Program and delivery route (OQ-2); K0 | 12, of which about 4 is K0 | PLAN |
| macOS | reframe | The iOS container's companions (Studio, dictionary, review, graph, game) through "Designed for iPad" or a Mac shell over the same WKWebView host. An optional keyboard window (`CGEventPost` under the Accessibility permission, sharing the desktop adapter) is not recommended before demand | No keyboard category (extensions are an iOS/iPadOS concept); Accessibility injection gives no reliable surrounding text; depends on the iOS host; no Mac on record (OQ-5); no licence | 4 (thin app; the window adds about 5, not planned) | PLAN |
| Windows | reframe | "Clackpad Desk" on the Linux shell (WebView2), `SendInput` for keys and pointer, UI Automation text reads where an app supports them, else keystroke-only; MSI and portable zip | Category reframe (a touch keyboard cannot be replaced); UI Automation reads are app-dependent; depends on the Linux shell; signing route (OQ-3); no touch Windows device on record; no licence | 6 (about 3-4 if the Linux shell is reused unchanged) | PLAN |

- **Effort accounting.** The cells are the program's §5 figures. K0 (about 3-4 weeks, an estimate) sits inside
  the Linux and iOS cells and outside Ubuntu Touch's, so the cells overlap: they sum to 36 and a de-duplicated figure is
  about 32-33. All are estimates for one engineer who knows the stack, spikes passing first time; not a schedule.
- **Ubuntu Touch.** The program's §5 cell names an upstream layout contribution as the nearest reframe: a QML layout for
  the system keyboard, a UI rewrite without `keyboard.html`, shipped through the system image rather than OpenStore.
  Estimated here at 10 weeks or more and not planned (no UT step covers it) unless the owner asks (§8 Q3); the 4
  weeks are the thin clicks. Even if an unmodified APK ran under Waydroid (OQ-21; owner-device evidence only), an
  Android keyboard in that container could serve only Android apps inside it, not native Lomiri apps: an inference.
- **Where the program's platform briefs lean harder than its rows.** The macOS brief recommends an InputMethodKit
  input method carrying only the prediction engine (notarised pkg, not the Mac App Store; "low value; schedule last or
  skip with the owner's sign-off"), with skipping macOS in favour of the iPad build as its listed alternative; neither
  is planned here (§8 Q4). The Windows brief recommends skipping Windows for v1; the Linux brief names a Fcitx5 addon
  as an alternative shape (whether `keyboard.html` can live in one is unknown; not planned). The rows stay as the
  program states them, owner-gated (§8 Q2, Q4).

## 5. Tier and sequencing

**Tier C: thin or reframe** (program §5). The shipping shape (IME, WebView, overlay tricks, Shizuku, ML Kit and
MediaPipe, Play Billing) has an installable third-party counterpart only on Android and iOS. Of the five targets
only iOS keeps it; Linux and Windows are reframes; Ubuntu Touch and macOS are companions. Per program R12 each
README says what it is ("keyboard extension", "on-screen keyboard app (desktop)", "companion apps") and is never
called a port of the Android app. **Proposal (unruled):** if the owner answers §8 Q1 yes, re-tier to B for iOS only
and move it earlier in the iOS wave. The program's row stays C until then.

| Program wave (§7) | What Clackpad does there | Build-entry | Gate before it starts (the program's gate is the first item) | Device-entry |
|---|---|---|---|---|
| P-0 Foundation | K0a only (new files; repo-local; consumes no F-item) | none | The owner says go (§8 Q8) | none |
| P-UT b, reframes | Thin Studio and dictionary clicks (the program lists IME reframes here, only on OQ-6) | F7's webapp template; K0a, K0.5 | OQ-6; OQ-21 ruled; licence before OpenStore | An Ubuntu Touch device or a recorded CI-only waiver (OQ-1) |
| P-LX Linux desktop | "Clackpad Desk", last in the program's P-LX order, only on OQ-6 | K0 complete; F9 lanes; manual-dispatch on a private repo until OQ-20 | OQ-6; K0b sequenced per §8 Q8; licence | Steam Deck Desktop Mode; the Dell only if OQ-5 says Linux; the RedMagic under Termux:X11 |
| P-iOS | The keyboard extension (OQ-6), late in the program's order; Swift plus WKWebView, so only F9/F10's Apple lanes, no F1/F5 or CMP-iOS recipe | `macos-latest` lanes; K0 complete | OQ-6; OQ-2; results of spikes IOS.1 and IOS.2; privacy statement; licence | The Apple Developer Program and the delivery route OQ-2 picks; the iPad Pro M4; iPhone items NDV until one exists |
| P-mac | Companion app only if asked; rides IOS.4 | The P-iOS container exists | OQ-6 (skip is allowed) | No Mac on record: NOV (OQ-5) |
| P-win | "Clackpad Desk" after P-LX | P-LX binaries; the R3 Windows path lint first | OQ-3 or accepted unsigned | The Dell while it is still Windows (OQ-5) |

Repo-local gates from this repo's own documents. **Recommendation, owner may waive (§8 Q8):** (1) owner device
verification of the Android baseline: P8 floating mode, P8.1 recovery, GGUF (docs/REMAINING.md); (2) the MERGE-HANDOFF
§7 autocorrect re-tune against the 118k list; (3) the Play closed-testing submission (STATE.md "Next steps", not
evidenced as done); (4) a project licence; (5) the `shared-libraries` repin. K0a needs none of them; K0b should wait
for (1) and (2) so a typing-core regression can be attributed; any host needs (4) before a store or distro submission.

## 6. Work breakdown

New top-level directories, disjoint from `clackpad/`, `web-config/`, `docs/`, `scripts/` and `tests/` (program R1):
`host-contract/`, `companion/`, `desktop/` (`shell/`, `linux/`, `windows/`, `macos/`), `apple/`, `ubuntu-touch/`,
`packaging/<os>/`. Every CI file below is new; the three existing workflows are not edited, and the APK workflow
(triggered only by `clackpad/**`) is not triggered by the new directories (R3). New workflows pin actions by SHA, upload
no Actions artifact, build unsigned, publish only to draft Releases on tags, and do not copy the APK workflow's
prerelease-on-every-push (R6). The repo's own gate stays green through every step (R2): `./gradlew assembleDebug` in
`clackpad/`, `npm test` at the root, `scripts/audit_network_calls.sh`.

### K0. The keystone, shared by every target (about 3-4 weeks, estimate)

Placement: `host-contract/` (new, Node-only, its own `package.json`, so root `npm test` is unchanged); K0.4-K0.6 also
edit `keyboard.html` through the repo's normal PR process. CI: `.github/workflows/host-contract.yml` (ubuntu-latest, Node,
no listener, R5). **K0a** (K0.1-K0.3, K0.7-K0.9) adds files only and changes nothing Android ships. **K0b** (K0.4-K0.6)
edits the typing core and starts only on the owner's answer to §8 Q8.

- **K0.1 Inventory.** Regenerate the method list from the annotations in `HorizKeebService.kt` and `PreviewBridge.kt`
  and reconcile with BRIDGE.md (headline 64, measured 84). Classify each method (command, value-returning read,
  Kotlin-to-JS push) and each read (hot-path per keystroke, panel-time, action-with-result). First reading from the
  call sites, to confirm: hot-path are `textBeforeCursor` and `textAfterCursor` (auto-capitalise, double-space,
  auto-pair overtype, AI context; `keyboard.html` near lines 6861, 8135-8158, 8629, 8751) and `pointerReady` (touch
  handlers, near 13127-13947); panel-time are `clipHistory`, `recoveryHistory`, `learnedWords`, `lastLang2`,
  `gifList`, `stickerList`; action-with-result are `setFloatMode` and `clearField`. `getSelectionInfo` and
  `aiSupported` have no JS caller. Done when a Node check fails on any annotated method missing from the inventory
  (`CONTAINER-BUILD-ONLY`; `CI (hosted VM)`).
- **K0.2 Host contract.** `host-contract/host-contract.json` plus prose, versioned: per method the arguments, result,
  ordering guarantee, privacy note (BRIDGE.md's column) and capability name. A Node test cross-checks it against both
  Kotlin bridges and the BRIDGE.md rows. It supplements BRIDGE.md; that file's same-commit rule stays.
- **K0.3 Virtual-host harness.** `host-contract/virtual-host/`: a scripted in-memory text field and a
  contract-conforming stub host running the real `keyboard.html` in headless Chromium (`BROWSER-HEADLESS`), answering
  dictionary, GIF and sticker fetches by request interception and binding no port. Its first run uses today's file
  and synchronous path to record baseline behaviour (a regression baseline, not a quality claim). CI also runs the
  existing `npm test` for the first time; whether it passes there, and whether Chromium is available in this
  container, are unknown. Studio's Proxy stub becomes a second consumer later.
- **K0.4 (K0b) Adapter.** One `ClackpadHost` shim in `keyboard.html`. With `window.AndroidBridge` present it calls it
  synchronously, so Android behaviour is meant to be unchanged. Otherwise panel-time reads become promises and hot-path
  reads become host-pushed state read from a local cache, the shape the existing `setPrivateMode` and `applyConfig`
  pushes use. Required rule: the host pushes updated context before it acknowledges an edit, so the next keystroke never
  reads stale text. With no context the fallback is the existing `typedBuffer` path in `realBefore()` (near line 8629),
  a "keystroke-only mode" whose autocorrect quality is unmeasured and must be measured, not assumed. Done when all 35
  call lines use the shim; the harness, `npm test`, `assembleDebug` and the egress guard are green; and, NDV and NOV, the
  owner re-runs the typing sections of `docs/MANUAL_TEST_CHECKLIST.md` (auto-pair, backspace, autocorrect, trackpad).
- **K0.5 (K0b) Asset base.** Replace the five hard-coded `*.clackpad.local` URLs with a host-supplied base whose default
  equals today's values (Android unchanged). Custom-scheme handlers on other engines may not intercept
  arbitrary `https://` hosts; unverified per engine, so each host's first spike checks it.
- **K0.6 (K0b) Capability flags.** The host declares capabilities (surrounding text, selection operations, pointer
  injection, clipboard history, rich commit, haptics, voice, floating, on-device AI, billing, egress kinds); UI needing a
  missing one is hidden, as `CFG.aiAvailable` already hides AI (SCOPE.md Phase 5: "hide the AI toolbar entirely"). This
  is the pattern of ARCHITECTURE_NOTES §15.3 without Gradle flavours. Android sends no capability block and keeps
  today's behaviour.
- **K0.7 Config schema test.** A Node test in `host-contract/tests/` cross-checking `field-map.js` against the key sets of
  `buildConfigJson` and `buildPreviewJson`; it closes the "no shared-schema test exists yet" gap in docs/REMAINING.md.
- **K0.8 Egress guard for hosts.** A new `host-contract/scripts/audit_network_calls_hosts.sh` (the existing
  `scripts/audit_network_calls.sh` is untouched) scans `host-contract/`, `desktop/`, `apple/`, `ubuntu-touch/`,
  `companion/` and the fetch/XHR/WebSocket/EventSource/sendBeacon sites in HTML for anything outside the virtual hosts.
  Each host also ships deny-by-default navigation and a CSP admitting only the virtual hosts. Port v1 has an empty
  allowlist; a later opt-in (BYO endpoint, GIF search, model download) joins it in the same commit with a written
  justification, as the repo's rule says.
- **K0.9 Privacy-semantics matrix.** `host-contract/PRIVACY_PARITY.md`: per host, which of the repo's gates can be honoured
  (secure-field detection, host-app identity for per-app rules and Vernacular scopes, an incognito signal, memory-only
  retention). A feature whose gate a host cannot honour stays hidden there until the owner rules otherwise (§3). Initial
  reading, from general platform knowledge and not the program briefs, unverified: iOS exposes a secure-text-entry flag
  but no host-app identity or incognito signal, so the recovery buffer, per-app rules and per-app Vernacular scopes
  would be hidden there.

### UT. Ubuntu Touch (`ubuntu-touch/`, `companion/`; 4 weeks excluding K0)

Gate: OQ-6 (thin only), OQ-1 or a recorded CI-only waiver, OQ-21 ruled, K0a and K0.5; F7's webapp template if that route wins.
- **UT.1 Spike.** Which web host a confined 24.04-2.x click can use for bundled local content (webapp-container or a
  QML web view): local-file loading, an async bridge, a scheme handler for the virtual hosts. Unknown today;
  `CI-APPROX — NOT DEVICE EVIDENCE` at best, and the verdict is NDV.
- **UT.2 `ubuntu-touch/studio/`.** Studio with its live preview running behind a contract stub; profile import and
  export through content hub (`content_exchange` policy group; NDV). The click mirrors the repo layout so
  `../clackpad/...` resolves (STUDIO.md).
- **UT.3 `companion/dictionary/` and `ubuntu-touch/dictionary/`.** A new web implementation of dictionary and Leitner
  review over the existing plain-text data, in Clackpad's own design language, reused by iOS, macOS and desktop. The
  word graph (needs the repin, §8 Q14) and typing test only if the owner wants them.
- **UT.4 CI `.github/workflows/ubuntu-touch.yml`.** Clickable build in F7's digest-pinned arm64 image: compile-only on
  PRs, package on `main`/tags, unsigned, click-review lint. The click name needs a NAMES.md row first (R11). Evidence
  `CI-APPROX — NOT DEVICE EVIDENCE`; every behaviour NDV.

### LX. Linux desktop (`desktop/shell/`, `desktop/linux/`, `packaging/linux/`; 10 weeks including K0)

Gate: OQ-6 (desktop reframe wanted), K0 complete, OQ-20, a licence before any distro or store submission, §5's repo-local gates.
- **LX.1 Injection spike (NDV; CI can only compile).** For KDE Plasma Wayland (SteamOS 3.8 Desktop Mode defaults to
  Wayland, per the program's Linux brief), wlroots compositors, GNOME and X11/XWayland: which of the Wayland input-method
  and virtual-keyboard protocols, XTest, uinput and the RemoteDesktop portal with libei (a candidate from general
  knowledge, not in the briefs, unverified) can commit text, delete, read surrounding text and move a pointer, and what
  a focus-less always-on-top window needs per compositor. A compositor typically admits one input-method client, so
  binding the protocol may displace an installed one: unknown. A headless wlroots compositor in CI would be `CI-APPROX`.
- **LX.2 `desktop/shell/`.** A Tauri 2 shell (R8's default for web content; R8 names no framework for input injection,
  which stays Clackpad's own layer) hosting `keyboard.html`: contract adapter, asset handler for the virtual base,
  deny-by-default navigation and CSP, a window that does not take focus. Qt WebEngine is the alternative only if the
  constellation standardises on Qt (§8 Q10). A browser or PWA cannot inject input into other applications, so R8's
  PWA-first step does not apply to the keyboard (inference).
- **LX.3 `desktop/linux/inject/`.** One injection trait; backends in the order the spike justifies (XTest and uinput
  first as the simplest, Wayland protocols next), each declaring its capabilities (K0.6) so a backend without
  surrounding text runs keystroke-only. **LX.4 Trackpad:** native pointer injection replaces Shizuku (capability
  `pointerInject`). **LX.5 Settings:** Studio embedded; config is a plain `.clackpad.json` in the XDG config directory.
- **LX.6 Local AI.** None in v1 (capability hidden). Optional, owner-decided (§8 Q9): a llama.cpp desktop build at the
  pinned commit through F8 with models imported from disk (no downloader, so no egress), or routing through asom's
  loopback endpoint, which waits on asom's own desktop node (OQ-7d). Voice is hidden (no bundled on-device engine;
  whisper.cpp would be a new dependency, not planned). Haptics are a no-op or the key-click sound.
- **LX.7 `packaging/linux/`.** AppImage and deb first (the program's repo-local choice, because Flatpak sandboxing blocks
  uinput; revisit if the portal route works), a tarball with `install.sh`, Flatpak later; built on ubuntu-22.04 for the
  glibc baseline.
- **LX.8 CI `.github/workflows/desktop-linux.yml`.** Build and adapter tests on ubuntu-22.04; package lanes on
  `main`/tags only. `CI (hosted VM)` for compile and tests; every injection behaviour NDV on the Deck (Desktop Mode),
  the Dell only if OQ-5 says Linux, and the RedMagic under Termux:X11 (no Wayland, Vulkan or BlueZ; whether a keyboard
  that reaches only that session's X11 apps helps anyone is unknown). No Gaming Mode claim.

### IOS. iOS and iPadOS (`apple/`; 12 weeks including about 4 for K0)

Gate: OQ-6 (an iOS keyboard wanted), OQ-2, K0 complete, a privacy statement and a licence ruling before any listing,
`macos-latest` minutes on a private repo (OQ-20).
- **IOS.1 Memory spike (device-only; NDV).** `keyboard.html` (901 KB) with lazy dictionary fetch in a WKWebView inside a
  keyboard extension: resident memory, cold start, jetsam kills, with numbers pasted from the iPad Pro M4 (the only
  Apple device on record) and an iPhone when one exists. The ceiling is community-reported at 48-60 MB; Apple states
  none. Pass means those numbers, never a verdict from CI. If it fails: a
  container-app-only release (the app macOS also wants), or a Swift rewrite of the keyboard UI, a different product that
  contradicts "the HTML file is the keyboard", is not estimated here and is the owner's call.
- **IOS.2 State-without-Full-Access spike (device-only; NDV).** Per the program's iOS brief a keyboard extension has no
  network and no shared container unless the user grants Allow Full Access. Settings authored in Studio (container),
  the Pro entitlement and any export of learned words all need extension-to-container state. Test what works with
  `RequestsOpenAccess` off, what haptics do, and what the next-keyboard (globe) requirement needs. The program brief says
  the default build must work without Full Access; if settings need it, the owner decides (§8 Q6).
- **IOS.3 `apple/ClackpadKeyboard/` (Swift 6).** `UIInputViewController` with a WKWebView, a script-message bridge and a
  URL-scheme handler for the virtual base. `textDocumentProxy` covers `commitText`, `deleteBack`, `moveCursor`,
  `textBeforeCursor` and `textAfterCursor` (a bounded window, not the whole field; bounds unverified); the secure-entry flag backs
  password gating. Hidden by capability: `selectWord`, `selectLine`, `keyCombo`, `deleteLine`, clipboard history into the
  host, GIF and sticker commit, floating mode, trackpad, voice, AI, per-app rules and the recovery buffer (until K0.9
  shows a gate). AI: hidden by capability until IOS.7 proves it can run where the text is. The extension stays model-free
  (Apple says the system model is not loaded into an extension's memory, so using it does not count against the extension's
  limit; a model of our own would, and is not planned on iOS).
- **IOS.4 `apple/ClackpadApp/` (SwiftUI).** Enable-keyboard onboarding, Studio (repo layout mirrored behind the scheme
  handler), dictionary and review (`companion/dictionary/`), word graph, game. A StoreKit 2 one-time Pro only if the
  owner carries Pro to iOS and IOS.2 shows how the extension learns the entitlement.
- **IOS.5 Project and CI.** `apple/project.yml` (XcodeGen, F10), `PrivacyInfo.xcprivacy`, container and extension bundle
  ids only after NAMES.md rows (R11), the `RequestsOpenAccess` decision recorded, `CODE_SIGNING_ALLOWED=NO` on PRs.
  `.github/workflows/ios.yml` on `macos-latest`: simulator build and tests (`SIMULATOR`), unsigned archive on tags.
- **IOS.6 Distribution is the owner's alone (OQ-2, OQ-3).** TestFlight uploads tester crash reports to the developer
  automatically, an OS-level egress the privacy copy must disclose and the owner must accept. A "Data Not Collected"
  label is an aim to check against the shipped build, not a claim. iPad keyboard sizing for the landscape console
  design (SCOPE.md) is unverified.
- **IOS.7 AI through Apple's Foundation Models framework (owner ruling 2026-11-19; device spike first).**
  *What it is.* Apple's on-device language model for Apple Intelligence, reached through the Foundation Models framework
  (`import FoundationModels`; `SystemLanguageModel`, `LanguageModelSession`). It is the Apple counterpart of what Android
  reaches through AICore and Gemini Nano via ML Kit GenAI (`AiEngine.kt`). The name is "Foundation Models", not an "AI kit".
  *Facts checked against Apple's own sources (2026-11-19):* available from iOS 26, iPadOS 26 and macOS 26 on Apple
  Intelligence-compatible devices with Apple Intelligence on; the app must check `SystemLanguageModel.default.availability`
  (available, or unavailable with a reason) before creating a session; it depends on region and device language
  (`supportsLocale`); an Apple DTS engineer states the system model is not loaded into the app or extension's memory and so
  does not count against an extension's memory limit.
  *Unverified, and the first thing to settle:* the same Apple answer says some extensions do not allow XPC "due to privacy
  reason" and so cannot use a model through the framework; Apple does not say which, and no source found says whether a
  **custom keyboard extension** can. Later OS releases have also changed what "available" requires (for example a Siri
  setting), so read the current documentation at build time.
  *Spike (device-only; NDV), before any feature work:* from a keyboard extension with `RequestsOpenAccess` off, then on,
  report `availability`, one short `respond(to:)`, memory and time. Pass: a reply from inside the extension. Fail: it is
  unavailable there; then the options are (a) AI only in the container app on text the user pastes or shares in (weak),
  (b) a "rewrite" action that hands the selected text to the container and back (needs IOS.2's shared state), or (c) hide
  AI on iOS. The owner picks; do not build (b) before the spike says (a) is the best that works.
  *Features, mapped from what Android ships (`AiEngine.kt`):* Rewrite / tone (`rewrite`), Fix grammar (`proofread`) and Smart
  reply (`smartReply`) become a `LanguageModelSession` with fixed instructions per action; Smart reply asks for a short list
  of replies as a structured result (`@Generable`) so the UI never parses free text. Everything is user-initiated, one tap,
  on the text the user chose; no always-on rewriting and no next-word augmentation (both stay on the do-not-build list).
  *Gating and privacy:* the existing capability flag (`CFG.aiAvailable`, which already hides every AI surface) is set from
  `availability`; when it is false nothing AI is drawn. No text is logged, stored or sent anywhere: the model runs on the
  device, adds no network call, and the Data Safety and privacy statements stay true. Bring-your-own-AI stays an Android and
  desktop option and is not carried to iOS in this item.
  *macOS:* the same framework exists on macOS 26, so the MAC port inherits this item rather than adding its own.
  *Not planned:* any bundled or downloaded model on iOS (memory and review risk), and any fallback to a network service.
### MAC. macOS (`apple/`, `desktop/macos/`, `packaging/macos/`; 4 weeks)

Gate: the iOS container exists (IOS.4) or the owner picks skip; no Mac on record, so every gate is NOV (OQ-5).
- **MAC.1 Spike.** "Designed for iPad" presence, or a Mac Catalyst or SwiftUI shell over the same WKWebView host. A
  keyboard extension has no use on the Mac (inference), so this is companions only; whether the iPad container is
  offered usefully on a Mac is unknown. **MAC.2 Optional keyboard window:** `CGEventPost` plus Accessibility
  permission, sharing the desktop adapter, keystroke-only; about 5 more weeks, not recommended before demand.
- **MAC.3 CI `.github/workflows/desktop-macos.yml`** on `macos-latest`: unsigned; notarisation only as a disabled template (R6).

### WIN. Windows (`desktop/windows/`, `packaging/windows/`; 6 weeks)

Gate: LX.2 and LX.3 exist; OQ-3 route or accepted unsigned; the R3 path lint first; OQ-5 (the Dell's fate; no touch Windows device on record).
- **WIN.1 Host.** The same shell on WebView2 (virtual-host mapping is native there), `SendInput` for keys and pointer, UI
  Automation text reads where supported, else keystroke-only through the capability flags. **WIN.2 Focus:** the window
  must not take activation from the target app; a no-activate window style is a candidate, unverified.
- **WIN.3 `packaging/windows/`.** Per-machine MSI and a portable zip, unsigned; the winget manifest only as a disabled
  template; identifiers after NAMES.md rows. **WIN.4 CI `.github/workflows/desktop-windows.yml`** on windows-2025, path
  lint first; `CI (hosted VM)` only; NDV.

## 7. Shared foundation this repo consumes or provides

| Program item (§6) | Clackpad | Note |
|---|---|---|
| F1 hyle-kmp, `Tokens.qml` | **Never** | PT:D-L and README. The Ubuntu Touch clicks and the iOS container use Clackpad's own palette. The program's OQ-17 lists Clackpad among the Hyle `includeBuild` consumers, but `clackpad/settings.gradle.kts` includes only `:app` and `:llama-native` and nothing depends on Hyle: OQ-17 blocks nothing here, the Android pins stay, and this plan needs no Kotlin or KMP change |
| F2 crash-recovery | Not consumed | Clackpad has its own renderer-crash recovery in the keyboard (P1.1). The registry records a `:crash-recovery` integration PR ("Horizkeeb #5"), but this checkout's `main` has no `ClackpadApplication` and no `includeBuild`, so it is treated as not landed |
| F3, F5, F12 | Not consumed | No KMP or Compose; the portable core is JavaScript |
| F4 asom-client | Not consumed | F4 is Kotlin. A desktop host that talks to asom later speaks the frozen v1 HTTP contract directly, after asom's desktop node exists (OQ-7d) |
| F6 platform-ports | Not in v1 | No keys and no egress in v1; relevant only if a BYO endpoint is ever ported (OQ-22) |
| F7 ubuntu-touch-shell | Consumes the webapp template, Clickable image, click-review and policy checker, OpenStore account, `DEVICE_CHECKLIST_UT.md` | Not the jlink JVM bridge or S-UT1: Clackpad's logic is JavaScript |
| F8 native-engines pin | Optional consumer (LX.6); provides evidence | Same commit `360e1349` as Nooz. F8 takes asom's `llama.cpp.pin` as the source of the hash; Clackpad's "bump only after a real build" rule stays |
| F9 CI matrix | Consumes lanes, not the Gradle matrix | The Windows path lint, the `macos-latest` simulator job shape, SHA-pinned actions, the no-artifact rule |
| F10 packaging | Consumes WiX and winget, entitlements and notarisation templates, XcodeGen with `PrivacyInfo.xcprivacy` and the Apple lints, `tauri.conf.json` with the host-bridge contract (here `ClackpadHost`), nFPM deb | AppImage-first is Clackpad's repo-local secondary format (program §4.2) |
| F11 evidence and checklists | Consumes the templates | Checklists land as `docs/DEVICE_CHECKLIST_<OS>.md` beside, not inside, `MANUAL_TEST_CHECKLIST.md` |

Clackpad provides the host-contract pattern and virtual-host harness (a candidate for other web-hosted apps; no
other plan asks for it yet), `field-map.js` with the `.clackpad.json` format as a reference for config interchange,
the dictionary web companion (reusable only by its own hosts), and evidence that llama.cpp at `360e1349` builds
for Android arm64 and nothing about any other target. It needs from Shared-Libraries-asoc the word-graph package as
static files from a tag or `main` rather than the feature branch, and nothing else.

## 8. Open questions for the owner

| # | Question | Blocks | Program ref |
|---|---|---|---|
| 1 | Is an iOS App Store keyboard wanted (Apple Developer Program, StoreKit replacing the $1 Play unlock, a WebView keyboard's memory and App Review risk)? It is the only like-for-like port. | IOS.*; the iOS-only re-tier to B | OQ-6, OQ-2 |
| 2 | Do you want the desktop reframe ("Clackpad Desk" for handhelds, touch laptops, 2-in-1s, accessibility) or thin companions only? | LX.*, WIN.* | OQ-6, OQ-5 |
| 3 | Ubuntu Touch: accept that the keyboard cannot be a click; thin clicks only, an upstream QML layout, or skip? Does a Waydroid answer suffice? | UT.* | OQ-6, OQ-21, OQ-1 |
| 4 | macOS: skip (iPad as the Apple surface), thin companion, a keyboard window, or the macOS brief's InputMethodKit input method carrying only the prediction engine (notarised pkg; "low value")? | MAC.* | OQ-6 |
| 5 | Project licence (none exists), and do the no-brand-names and WordNet no-publicity rules cover store metadata that must name platforms? | Every store or distro submission | OQ-12 and OQ-4 do not list Clackpad: proposed addition |
| 6 | Is requiring "Allow Full Access" ever acceptable on iOS (settings, Pro, a BYO endpoint), or must the extension work without it with extension-private settings only? | IOS.2-IOS.4, StoreKit | OQ-2 (disclosure) |
| 7 | Pro watermark where there is no billing (Linux, Ubuntu Touch, Windows, non-Play stores): ship without it, honour system, or keep it? | Non-Play, non-Apple listings | OQ-4 |
| 8 | Sequencing: may K0a start now? Should K0b wait for the device pass of P8, P8.1 and GGUF, the MERGE-HANDOFF §7 autocorrect re-tune and Play closed testing, or run in parallel? Recommendation: K0a now, K0b after at least the Android baseline device pass. | K0.4-K0.6, so every host | none |
| 9 | Desktop local AI: none in v1 (this plan's default), embedded llama.cpp through F8, or routing through asom's loopback endpoint (needs an allowlist entry and a UI statement)? | LX.6 | OQ-7d, OQ-24 |
| 10 | Desktop shell: follow program rule R8 (Tauri 2), or standardise on Qt WebEngine to overlap with Ubuntu Touch? | LX.2, WIN.1 | R8; OQ-15 only partly |
| 11 | Flavours: confirm HANDOFF-PR7 Decision A resolved as "skip" (the build has none) and say whether `foss` is ever reinstated. This plan needs only capability flags. | Nothing in K0; any F-Droid story | none |
| 12 | Does I-3 (colour never alone) bind Clackpad's own design language and Studio's green and red status tokens? | Port UI copy review | OQ-26 |
| 13 | CI visibility and minutes: the program lists Clackpad private (the README header says public); Pages needs repo-root serving. Are macOS and Windows lanes manual-dispatch? | `ios.yml`, `desktop-*.yml` triggers | OQ-20 |
| 14 | Repin `shared-libraries` from `claude/handoff-pr7-lc9jb1` to a tag or `main` before non-Android hosts consume the word graph? | The graph in every companion | none (Shared-Libraries-asoc) |
| 15 | Devices and accounts: an iPhone or iPad plus the Developer Program for IOS.1 and IOS.2; a Steam Deck, a touch Windows device and an Ubuntu Touch device for the desktop and UT checks; a Mac? | Every device gate | OQ-1, OQ-2, OQ-5 |
| 16 | Identifiers: container and extension bundle ids, click name, Flatpak id and MSI GUID each need a NAMES.md row; the NAMES.md Clackpad row still says `com.clackpad.ime`. | Every manifest | OQ-25 |

**Follow-ups outside this plan (listed, not done here; rewriting stale text needs the owner's word).** `STATE.md`
(v0.9.0, `com.clackpad.ime`); README.md's store-flavours section; `clackpad/README.md` (an older state); SCOPE.md's
package name; docs/privacy.md and data-safety.md, which describe a `foss` build not on disk; BRIDGE.md's method-count
headline; the program's OQ-12 and OQ-17 lists (Clackpad missing from one, listed as an `includeBuild` consumer in the
other); `Personal-Tracker` NAMES.md's Clackpad row.

## 9. Sources read

This repo (read 2026-10-06; nothing built or run): `README.md`, `STATE.md`, `SCOPE.md`, `HANDOFF-PR7.md` (§5, §8, §10),
`MERGE-HANDOFF.md` (§7-8), `NOTICE.md`, `package.json`, `.gitmodules`, `clackpad/README.md`, the three Gradle files and
`AndroidManifest.xml`, `clackpad/llama-native/` (build file, `CMakeLists.txt`, JNI and engine heads), `HorizKeebService.kt`,
`PreviewBridge.kt`, `GraphActivity.kt`, `ShizukuInputService.kt`, `assets/keyboard.html` (bridge, fetch and storage greps;
call sites near lines 2956, 5936, 6861, 8129-8158, 8629, 8751, 13127), `assets/game.html`, `web-config/` (`STUDIO.md`,
`studio.html`, `index.html`), `docs/ARCHITECTURE_NOTES.md` (§0, §5, §6, §15, §16), `docs/BRIDGE.md`, `docs/REMAINING.md`,
`docs/PERF_BUDGETS.md`, `docs/MANUAL_TEST_CHECKLIST.md` (headings), `docs/privacy.md`, `docs/data-safety.md`, the two
`scripts/` headers, the three workflows, and the Node and Kotlin test files (counts). Program side:
`Personal-Tracker/PORTING_PROGRAM.md` and `Personal-Tracker/porting/platforms/{ubuntu-touch,linux,ios,macos,windows}.md`.

## Owner rulings and the proposed line (added 2026-10-07)

Status: PLAN. Nothing here is built, run on a device, signed or submitted. The program-level plan is Personal-Tracker `PORTING_PROGRAM.md` ([PR #10](https://github.com/mbaliga/Personal-Tracker/pull/10)), which holds the owner's rulings and section 5A, the proposed port / no-port line. The cells, estimates and open questions above are this repo's original plan and are unedited. Where the owner has since answered a question, the answer is below. Section 5A is a proposal; the owner has not yet confirmed it.

### Where Clackpad sits in the proposed line (program section 5A.3, a proposal)

| Target       | Verdict | Weeks and flags |
| ------------ | ------- | --------------- |
| Ubuntu Touch | no-port | -               |
| Linux        | no-port | -               |
| iOS/iPadOS   | port    | 12w g           |
| macOS        | no-port | -               |
| Windows      | no-port | -               |

Key: `follows` means it ports only as far as the products that depend on it; `exists` means the program reads it as already running there, unverified (finish, verify and sign); flags: `g` gated on a prerequisite, `r` re-estimate or floor, `o` its own program, `s` scope note. The program's P4, P8, P12 and P13 gate whole columns or repos and are not flagged per cell. A port verdict counts the deliverable in the line; where this repo's plan calls a deliverable a reframe (program rule R12) it keeps that label. Tests cited in the reason: (a) the owner said it is needed there; (b) its job is really done on that OS by real users; (c) that OS is where it is sold or its audience is; it has no reason to exist if (x) its surface is absent or untouchable, (y) the capability is forbidden or impossible, or (z) the only form is a thin wrapper or a different product nobody asked for. P-numbers and OQ-numbers refer to the program plan (Personal-Tracker `PORTING_PROGRAM.md`, sections 5A.5 and 8).

Reason: iOS is the one like-for-like port (a keyboard extension). UT has no third-party keyboards and desktops have physical ones.

### Owner rulings that apply here

- **Ubuntu Touch scope (2026-10-06):** "Native only, no substitutes" for Android-only products (the program marks this repo's Ubuntu Touch cell as a substitute). This plan's own Ubuntu Touch cell above (thin Studio and dictionary clicks) is a substitute the ruling excludes, which is why the proposed verdict is no-port. **OQ-21:** "No, native ports only" (Waydroid is not accepted).
- **OQ-31 Mac (2026-10-06 and 2026-10-07):** "Buy a Mac", and on 2026-10-07 an Apple-silicon Mac mini, not yet bought; no Apple device gate is called checkable before then.
- **Apple (OQ-2, 2026-10-06):** "Whatever let's me sell apps on the app store": the paid Developer Program and the App Store are the target channel. TestFlight is not used until the exception to I-1 (OQ-32, drafted as PROPOSED-1, not approved) is approved.
- **OQ-20 CI (2026-10-06):** "Linux-only CI when private (Recommended)": this repo is private, so the program's ios-sim and ios-device-build lanes do not run while it stays private (an owner Mac is a third route for Apple builds).
- **Repo-specific:** Clackpad's iOS port is Swift plus WKWebView, so no Kotlin or Compose Multiplatform pin applies and the program's OQ-17 and OQ-38 rulings do not bind it; this plan notes that the program's OQ-17 list names Clackpad wrongly. It has no LICENSE yet (plan section 3), which is needed before any store submission; the iOS spikes IOS.1 and IOS.2 (program P15) are the gate behind the g flag; K0, the host-contract keystone, is this plan's own first step and is not a program prerequisite.
- **Directives (2026-10-06):** "Draft amendments for approval": program directives I-1 to I-12 and rules R1 to R12 are unchanged; PROPOSED-1 to PROPOSED-4 in Personal-Tracker `DECISIONS.md` are drafts awaiting the owner.

### Prerequisites and open questions that touch this repo (program sections 5A.5 and 8)

Prerequisites (program-level; not costed here):

- program P8: An Apple-silicon Mac (OQ-31: a Mac mini chosen on 2026-10-07, not yet bought)
- program P15: Clackpad's iOS spikes IOS.1 (memory ceiling) and IOS.2 (works without Full Access)

Owner questions in the program register that concern this repo (status as of 2026-10-07):

- OQ-2 (ruled): Apple Developer Program and the delivery route
- OQ-6 (open): Reframes to accept or reject: an iOS keyboard extension and 'Clackpad Desk'
- OQ-17 (ruled): Toolchain pins: the pin is ruled; the "Also" approvals (converting shared modules to kotlin("multiplatform"), asom's no-KMP rule staying asom-local) are unanswered
- OQ-20 (ruled): CI minutes, storage and repo visibility
- OQ-21 (ruled): Waydroid as the Ubuntu Touch answer
- OQ-26 (open): I-3 scope for the non-Hyle repos (Clackpad is named)
- OQ-31 (ruled): CI for App Store builds; which Mac
- OQ-32 (open): Exception to I-1 for TestFlight and App Store crash reports
- OQ-38 (ruled): iOS toolchain pin

When the owner confirms or changes the line, this repo's original cells above stay as the engineering detail; only the verdicts and re-costs in program section 5A change.

## Update 2026-10-14: the market lens, iPadOS and the owner's latest answers

Status: PLAN. Nothing here is built, run on a device, signed or submitted. This update follows the section "Owner rulings and the proposed line (added 2026-10-07)" above and the program plan's section 5A.12 (Personal-Tracker `PORTING_PROGRAM.md`, [PR #10](https://github.com/mbaliga/Personal-Tracker/pull/10)), which governs where the two differ. It records the owner's market lens and answers of 2026-10-13 and 2026-10-14; the proposed line is still a proposal. Two tests were added to the program's section 5A.1: (d) a real gap, or we are better or cheaper ("better" only where it has been measured; free alone is no gap when free tools exist); (w) mature free alternatives abound and the app adds nothing.

### Where Clackpad sits now (program section 5A.12, a proposal)

| Target       | Verdict, weeks and flags |
| ------------ | ------------------------ |
| Ubuntu Touch | no-port                  |
| Linux        | no-port                  |
| iPhone       | port 12w g (later)       |
| iPad         | follows                  |
| macOS        | no-port                  |
| Windows      | no-port                  |

The Apple column is now split: iPhone and iPad are judged apart. Where an app ports to both, the weeks are counted once on the lead cell and the other reads follows. The wave (early or later) is for the iPad, and for the iPhone where it leads.

### What changed for this repo

- iPhone is now the lead Apple cell: **port, later wave, 12 weeks**, with the iPad following the same keyboard extension (the earlier section had one iOS cell, port 12w). The owner's iPhone 12 mini is the device it could be tried on once a build route exists.
- Ubuntu Touch stays no-port: a third-party keyboard there exists only through a privileged, beta route (Fcitx5 on OpenStore), and the scope ruling excludes substitutes.

### Owner answers that apply here

- **TestFlight (PT:D-BD, approved 2026-10-14):** "Approve PROPOSED-1 as drafted". Directive I-1 now carries an exception for crash reports that Apple collects on TestFlight and the App Store. The app does not transmit those reports and adds no crash-reporting or analytics SDK of its own, and its README, store listing and about/privacy page must name the exception. This supersedes any statement in the earlier section that TestFlight is not used until the exception is approved. Any repo-local no-telemetry rule here is a restatement that PT:D-BD does not amend; recording the exception there is for the owner.
- **Mac mini timing (OQ-31, 2026-10-14):** "Use hosted macOS runners on public repos first, buy later". This repo is private, so hosted macOS builds are billed (the program's figure is about 10 times the rate, not independently verified) and its Apple work waits for the Mac mini; the owner chose to make only Clavis public (5A.12), so this repo stays private.
- **Apple ids and signing:** Apple bundle ids use `com.asoc.<appname>` (OQ-25, in part; a NAMES.md row first, R11). Signing material is to live in GitHub environment secrets behind a required-approval gate (OQ-3, Apple half). The owner will enrol in the Apple Developer Program ("Not yet, I'll enrol"); until then every Apple build is a simulator or unsigned hosted build.
- **Apple devices:** the owner has an iPad Pro M4, an Apple Pencil and an iPhone 12 mini; the Mac mini is not yet bought, and nothing is device-verified.
- **Skin contract (OQ-39, 2026-10-14):** proposed conformance level for this app: Level 1 (cost class C) or Level 0 (cost 0.5 days), the owner's choice; it stays outside Hyle's look. The owner chose Tier 1 (palette) everywhere first and every app declaring its own level; the assistant chose JSON, not XML, after the owner asked for a check; the draft spec is Personal-Tracker `porting/skin-contract/SPEC-DRAFT.md`. This is a proposal, not decided for this app.

When the owner confirms or changes the line, this repo's original cells above stay as the engineering detail; only the verdicts and re-costs in program section 5A.12 change.

## Update 2026-11-19: iOS AI is in, through Apple's Foundation Models framework

The owner ruled that iOS should also have AI, using Apple's on-device model (the Apple counterpart of Android's
AICore / Gemini Nano). This reverses two lines above: "AI-free v1" for iOS, and "Apple- or desktop-side substitutes for ML
Kit are not planned" (now desktop-only). Scope and limits are IOS.7: optional, capability-gated, user-initiated, on-device,
no new egress, never a hard dependency. The one thing no source settles is whether a custom keyboard extension may call the
framework; IOS.7's device spike answers it before any AI work starts, and the owner decides the fallback if it cannot.


## Status 2026-11-17: iOS (owner request overrides the proposed no-port line for scope)

| Item | State | Evidence |
|---|---|---|
| Line chosen | Native Swift keyboard (UIKit extension + `ClackpadCore` SPM), NOT keyboard.html in a WKWebView. Reason: the shipping Android keyboard is native views and keyboard.html is only the legacy fallback/preview (STATE.md), so hosting it would port a non-shipping engine, and a 972 KB WebView is a worse fit for the iOS extension memory ceiling. The K0 WKWebView shim (`host-contract/ios/`, `apple/Shared/Resources/`) is kept as an optional second track for Studio/keyboard.html parity | decision |
| `ClackpadCore` tests | 37 pass on Linux Swift 6.0.3 | BUILT-HERE |
| Extension, container, `project.yml` | written, syntax-parsed only | CODE-ONLY |
| `.github/workflows/ios.yml` | written, actionlint clean | CI-LANE-WRITTEN |
| Bundle ids | `com.asoc.clackpad`, `com.asoc.clackpad.keyboard` (one variable in `ios/project.yml`); R11 NAMES.md row pending | owner follow-up |
| Typing in a real app, memory, haptics, iPad | unknown | NEEDS-DEVICE-VALIDATION |

Details, gaps and owner steps: `ios/README.md`, `docs/IOS_DEVICE_CHECKLIST.md`.


## Status 2026-11-17: Ubuntu Touch (owner request overrides the proposed no-port line for scope)

| Item | State | Evidence |
|---|---|---|
| Line chosen | Native Maliit plugin (C++/QML) with a plain-JS core, from the handoff-pr7 branch, corrected against real maliit-framework-dev 2.3.0 headers. It is a standalone keyboard, not the Android app and not a layout contribution | decision |
| Delivery | Not a store click: system-dir plugin load via developer sideload on a writable rootfs (route A). Upstream layout (B) and Fcitx5 (C) not built. See `docs/ubuntu-touch/ROUTES.md` | investigated |
| JS core tests | 24 pass on node | BUILT-HERE |
| Plugin compile + load, QML smoke | pass (Qt 5.15.13, offscreen, fake input context); no Maliit server, no Lomiri | BUILT-HERE |
| `.github/workflows/ubuntu-touch.yml` | written, YAML parsed | CI-LANE-WRITTEN |
| `maliit` click hook, window area | written | CODE-ONLY |
| Loading in maliit-server, typing, sizing | unknown | NEEDS-DEVICE-VALIDATION |

Details and owner steps: `ubuntu-touch/README.md`, `docs/ubuntu-touch/OWNER_VERIFY.md`.
