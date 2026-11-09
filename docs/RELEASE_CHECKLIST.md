# Release checklist

Run from `clackpad/` unless a path says otherwise. Everything except the last section can be done without a device.
Companion documents: `clackpad/LAUNCH.md` (Play Console steps), `docs/SECURITY.md` (what each check protects).

## 1. Static checks (CI runs 1-3 on every push; run them locally before tagging)

- [ ] `npm test` (repo root): 151 JS logic tests.
- [ ] `bash scripts/audit_network_calls.sh` and `bash scripts/audit_webview_clients.sh` (repo root).
- [ ] `./gradlew :app:lintDebug`: must end with 0 errors. Policy and every accepted finding: `app/lint.xml`, `docs/SECURITY.md`.
- [ ] `./gradlew :app:testDebugUnitTest --tests 'xyz.mdhv.clackpad.ManifestSecurityTest' --tests 'xyz.mdhv.clackpad.ProguardRulesTest' --tests 'xyz.mdhv.clackpad.IntentGuardsTest' --tests 'xyz.mdhv.clackpad.SecretPrefsTest' --tests 'xyz.mdhv.clackpad.TranslationGuardTest' --tests 'xyz.mdhv.clackpad.SettingsHelpGuardTest'`
- [ ] `versionCode` is higher than the last upload (`app/build.gradle.kts`); `docs/data-safety.md` and `docs/privacy.md` still match behaviour if an SDK, permission or network call changed.

## 2. Build and compare

```bash
./gradlew :app:assembleDebug :app:assembleRelease                         # shipped configuration (R8 off)
cp app/build/outputs/apk/release/app-release-unsigned.apk /tmp/rel-plain.apk
./gradlew :app:assembleRelease -Pclackpad.minify=true                     # the R8 configuration
../scripts/check_r8_release.sh                                            # mapping proof (see below)
../scripts/compare_apk_components.sh app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

`compare_apk_components.sh` fails if the permission list, any component name, any `exported` flag or any intent-filter action differs between two
APKs (the `.debug` application-id suffix is normalised away). Run it debug-vs-release AND plain-vs-R8.

`check_r8_release.sh` fails if R8 renamed or stripped any manifest component class, any `@JavascriptInterface` method name, the Shizuku service/AIDL stub,
the JNI class or its native methods, or if AGP wrote a `missing_rules.txt`.

## 3. Signing (only for the Play upload)

- [ ] CI: run **Build Signed Release AAB**. It fails if any of the four signing secrets is missing and verifies the signature with `jarsigner` before publishing.
- [ ] Local: the four `CLACKPAD_*` variables from `LAUNCH.md`, `./gradlew bundleRelease`, then `jarsigner -verify app/build/outputs/bundle/release/app-release.aab` must print `jar verified`.
- [ ] `unzip -p app-release.aab base/manifest/AndroidManifest.xml | strings | grep -c debuggable` is 0 for the release bundle.

## 4. Before flipping R8 on by default (not yet done, needs a device)

R8 is off in the shipped release (owner decision, `app/build.gradle.kts`). The rules and the proof script exist so the flip is a measured step:
1. Build with `-Pclackpad.minify=true`, run `check_r8_release.sh` and `compare_apk_components.sh` (above), install, and walk every Settings section,
   the keyboard in portrait and landscape (the WebView bridge is the thing R8 would break: every key, the clipboard/GIF/AI panels), a Shizuku pointer
   session if Shizuku is installed, a local GGUF reply, Draw mode (ML Kit digital ink), Dictionary, Notes, Extensions, Analytics.
2. Only then set `isMinifyEnabled = true` (drop the property gate) in its own release. Keep `isShrinkResources = false` until the same pass is done with it on:
   `res/raw/keep.xml` protects the `getIdentifier` families (`ProguardRulesTest` fails if a new lookup uses a type it does not cover).
3. Upload the `mapping.txt` of that exact build to the Play Console (Android vitals de-obfuscation); keep it with the release.

## 5. Manual (needs a device) - see `docs/MANUAL_TEST_CHECKLIST.md`

- [ ] Fresh install on an Android 9 device and on a current one: enable Clackpad, type in three apps, portrait + landscape.
- [ ] Upgrade install over the previous release: API keys and the clipboard list are still there (the one-time move into `clackpad_secrets.xml`), settings unchanged.
- [ ] Back up / restore (or `adb shell bmgr`) to a second device: settings, snippets and notes arrive; API keys and clipboard history do not.
- [ ] Open a `.md` from a file manager and share text to Clackpad (NoteOpenActivity); open a config `.json` (SettingsActivity).
- [ ] Draw mode after the digital-ink 19.0.0 bump (the package moved to `...digitalink.recognition`): download the model, write a word.
- [ ] A 16 KB-page device or emulator image (Android 15+, `adb shell getconf PAGE_SIZE` prints 16384): the keyboard opens and a local GGUF model loads.

## Last measured (round 30, this machine)

Unsigned APKs built on this tree, `arm64-v8a` + `armeabi-v7a`, assets included (about 46 MB of dictionary data):

| Build | Bytes | MiB |
|---|---|---|
| debug | 156,628,638 | 149.4 |
| release, R8 off (shipped default) | 148,220,811 | 141.4 |
| release, `-Pclackpad.minify=true` (R8) | 134,162,742 | 127.9 |

`compare_apk_components.sh`: debug vs release 85 manifest entries identical; release vs release-with-R8 identical.
`check_r8_release.sh` on the R8 build: 22 manifest classes, 99 bridge method names and the 7 JNI natives kept, no `missing_rules.txt`.
This proves the build, not the behaviour: nothing was installed or run (no device), which is why section 4 is still open.
