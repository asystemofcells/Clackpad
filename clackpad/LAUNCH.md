# Clackpad, Play Store launch checklist

This covers shipping a **signed Android App Bundle (.aab)** to a **Closed testing**
track and turning on the one-time **Clackpad Pro** in-app purchase.

Key facts:
- **applicationId / package:** `xyz.mdhv.clackpad`
- **versionCode:** 171  **versionName:** 4.1.0 (read from `app/build.gradle.kts`; bump `versionCode` for every upload, in `app/build.gradle.kts`)
- **In-app product id:** `clackpad_pro` (must match `BillingManager.PRO_SKU`)
- **Privacy policy URL:** https://asystemofcells.com/privacy (the house policy; app-specific text: `docs/privacy.md`)
- **Data safety:** `docs/data-safety.md` (no hosted page; the Play form is filled from it)

## 1. One-time: create the upload keystore

Generate an upload key and keep the file plus its passwords safe and **out of git**
(store them in a password manager, with a backup). You need this exact key to sign
every future update.

```bash
keytool -genkeypair -v -keystore clackpad-upload.jks \
  -keyalg RSA -keysize 2048 -validity 10000 -alias clackpad
```

Then export these env vars before building a release (the Gradle config reads them,
so nothing secret is committed):

```bash
export CLACKPAD_KEYSTORE=/abs/path/clackpad-upload.jks
export CLACKPAD_KEYSTORE_PASSWORD=********
export CLACKPAD_KEY_ALIAS=clackpad
export CLACKPAD_KEY_PASSWORD=********
```

If these are unset the release build is simply left unsigned (the debug-APK CI flow
is unaffected). Recommended: also enable **Play App Signing** in the Console so Google
manages the final app-signing key. With Play App Signing, a lost upload key can be
reset from the Console.

## 2. Build the signed release bundle

```bash
cd clackpad
./gradlew bundleRelease
# output: app/build/outputs/bundle/release/app-release.aab
```

Verify the bundle before uploading:

```bash
# package name should be xyz.mdhv.clackpad
unzip -p app/build/outputs/bundle/release/app-release.aab base/manifest/AndroidManifest.xml | strings | grep xyz.mdhv.clackpad
# signature should verify
jarsigner -verify app/build/outputs/bundle/release/app-release.aab
```

### Or build the signed AAB in CI (no local build)

Add these **repo secrets** (Settings, Secrets and variables, Actions):

| secret | value |
| --- | --- |
| `CLACKPAD_KEYSTORE_BASE64` | `base64 -w0 clackpad-upload.jks` |
| `CLACKPAD_KEYSTORE_PASSWORD` | keystore password |
| `CLACKPAD_KEY_ALIAS` | `clackpad` |
| `CLACKPAD_KEY_PASSWORD` | key password |

Then run the **"Build Signed Release AAB"** workflow (Actions tab, Run workflow).
Download `app-release.aab` from the "Clackpad signed AAB (latest)" prerelease (Releases page) and upload it to the Play
Console. It is published as a Release asset (so it does not count against Actions storage); if the repository is public the bundle is too. It contains no secret. The workflow fails if any signing secret is missing and verifies the signature before publishing.

## 3. Play Console, app setup

1. Create the app (Category: Tools; free with in-app purchases).
2. **Store listing:** name "Clackpad", short and full description, icon
   (`branding/clackpad-icon-512.png`), feature graphic (1024x500), and phone
   screenshots (portrait and landscape; capture from a device or the docked preview).
3. **Privacy policy URL:** https://asystemofcells.com/privacy.
4. **Data safety:** fill the form to match `docs/data-safety.md`.
   No data is collected or shared by the developer; the only off-device flows are
   user-initiated (voice via the device recognizer, optional bring-your-own-AI, optional Tenor GIF search,
   Google Play Billing). Encrypted in transit: yes.
5. **App access:** "All functionality is available without special access." There is
   no login. In the instructions box, note that the keyboard is enabled in Android
   Settings so a reviewer can test it.
6. **Content rating** questionnaire (Everyone / PEGI 3). Answer the "online content"
   question Yes because of the on-device / bring-your-own AI text features.

## 4. In-app product (Clackpad Pro)

Monetize, Products, **In-app products**, Create:

- **Product ID:** `clackpad_pro` (must match `BillingManager.PRO_SKU`)
- **Type:** Managed product (one-time, non-consumable)
- **Price:** your choice (the app shows the live localized price)
- Activate it.

The app queries this id, shows the live localized price on the **Settings, Advanced,
Clackpad Pro** card, and on purchase persists `pro_unlocked=true` (drops the chin
watermark and unlocks Pro extras). Purchases are acknowledged automatically; "Restore
purchase" re-queries owned products.

> Billing only works for builds installed **via Play** (closed-testing track or
> internal app sharing) signed with the upload key. A sideloaded debug APK shows the
> graceful "purchasable once live" fallback.

## 5. Closed testing

1. Testing, **Closed testing**, create a track, add tester emails (or a Google Group;
   set the group so anyone can join via link to recruit testers).
2. Upload `app-release.aab`, add release notes, roll out.
3. Share the opt-in link with testers. Testers can buy `clackpad_pro` (use a
   **license tester** account to test purchases without being charged:
   Settings, License testing in the Play Console).

New personal developer accounts must run a closed test with at least 20 testers for
14 continuous days before applying for production.

## 6. Pre-launch sanity

Run `docs/RELEASE_CHECKLIST.md` first (lint, R8 proof, manifest comparison, signing check).


- [ ] Enable Clackpad in system Settings, switch to it, type in a few apps.
- [ ] Portrait and landscape both render correctly.
- [ ] Clipboard, glide typing, haptics, trackpad/orb, AI (on supported chips).
- [ ] Pro card shows the real price; purchase flow completes; watermark drops.
- [ ] Restore works on a fresh install.
