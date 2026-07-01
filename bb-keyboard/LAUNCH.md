# Clackpad — Play Store launch checklist

This covers shipping a **signed Android App Bundle (.aab)** to a **Closed testing**
track and turning on the one‑time **Clackpad Pro** in‑app purchase.

## 1. One‑time: create the upload keystore

Generate an upload key (keep the file + passwords safe and **out of git**):

```bash
keytool -genkey -v -keystore clackpad-upload.jks \
  -keyalg RSA -keysize 2048 -validity 10000 -alias clackpad
```

Then export these env vars before building a release (the Gradle config reads
them — nothing secret is committed):

```bash
export CLACKPAD_KEYSTORE=/abs/path/clackpad-upload.jks
export CLACKPAD_KEYSTORE_PASSWORD=********
export CLACKPAD_KEY_ALIAS=clackpad
export CLACKPAD_KEY_PASSWORD=********
```

If these are unset the release build is simply left unsigned (the debug‑APK CI
flow is unaffected). Recommended: also enable **Play App Signing** in the
Console so Google manages the final app‑signing key.

## 2. Build the release bundle

```bash
cd bb-keyboard
./gradlew bundleRelease
# → app/build/outputs/bundle/release/app-release.aab
```

`applicationId` is `com.clackpad.ime`, `versionCode` 1, `versionName` 0.9.0.
Bump `versionCode` for every upload (`app/build.gradle.kts`).

### Or build the signed AAB in CI (no local build)

Add these **repo secrets** (Settings → Secrets and variables → Actions):

| secret | value |
| --- | --- |
| `CLACKPAD_KEYSTORE_BASE64` | `base64 -w0 clackpad-upload.jks` |
| `CLACKPAD_KEYSTORE_PASSWORD` | keystore password |
| `CLACKPAD_KEY_ALIAS` | `clackpad` |
| `CLACKPAD_KEY_PASSWORD` | key password |

Then run the **"Build Signed Release AAB"** workflow (Actions tab →
Run workflow). Download `clackpad-release-aab` from the run's Artifacts and
upload it to the Play Console. The signed `.aab` is kept as a private workflow
artifact, not a public release.

## 3. Play Console — app setup

1. Create the app (Category: Tools; free with in‑app purchases).
2. **Store listing** — name "Clackpad", short + full description, icon
   (`branding/clackpad-icon-512.png`), feature graphic, and phone screenshots
   (portrait + landscape; capture from a device or the docked preview).
3. **Privacy policy URL:** `https://mdhv.xyz/clackpad/privacy` (host it first).
4. **Data safety:** fill from `docs/data-safety.md` — no data collected; all
   typing/AI is on‑device.
5. **Content rating** questionnaire (Everyone).
6. **App access** — note that enabling the keyboard happens in system Settings.

## 4. In‑app product (Clackpad Pro)

Monetization → Products → **In‑app products** → Create:

- **Product ID:** `clackpad_pro`  ← must match `BillingManager.PRO_SKU`
- **Type:** Managed product (one‑time, non‑consumable)
- **Price:** ~$4.99 (recommended; see notes in chat)
- Activate it.

The app queries this id, shows the live localized price on the **Settings →
Advanced → Clackpad Pro** card, and on purchase persists `pro_unlocked=true`
(drops the chin watermark + unlocks Pro extras). Purchases are acknowledged
automatically; "Restore purchase" re‑queries owned products.

> Billing only works for builds installed **via Play** (closed‑testing track or
> internal app sharing) signed with the upload key. A sideloaded debug APK will
> show the graceful "purchasable once live" fallback.

## 5. Closed testing

1. Testing → **Closed testing** → create a track, add tester emails (or a
   Google Group).
2. Upload `app-release.aab`, add release notes, roll out.
3. Share the opt‑in link with testers. Testers can buy `clackpad_pro` (use a
   **license tester** account to test purchases without being charged:
   Settings → License testing in the Play Console).

## 6. Pre‑launch sanity

- [ ] Enable Clackpad in system Settings, switch to it, type in a few apps.
- [ ] Portrait + landscape both render correctly.
- [ ] Clipboard, glide typing, haptics, trackpad/orb, AI (on supported chips).
- [ ] Pro card shows the real price; purchase flow completes; watermark drops.
- [ ] Restore works on a fresh install.
