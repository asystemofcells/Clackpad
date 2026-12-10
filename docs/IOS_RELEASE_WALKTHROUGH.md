# Putting Clackpad on the App Store: walkthrough

Written for the owner. You do **not** need a Mac: GitHub's hosted Macs build, sign and upload the app
(`.github/workflows/ios-release.yml`). The only things done by hand are Apple's web forms and your phone.

> **Honest status.** The app compiles and its logic is tested on Linux, but it has never run on a phone, and the
> release workflow below has never run at all. Plan for one or two rounds of fixing on the first TestFlight build.
> The device checklist (`docs/IOS_DEVICE_CHECKLIST.md`) is the pass/fail list for that.

Time: about an hour of forms spread over a few days (Apple's enrolment and review are the slow parts).

---

## 0. What you need

| Item | Notes |
|---|---|
| Apple Developer Program membership | US$99/year, <https://developer.apple.com/programs/enroll/>. Enrol as an **individual** (fastest, usually a day or two) or an organisation (needs a D-U-N-S number, takes longer). The name shown on the store is your legal name for an individual. |
| Paid Apps Agreement + banking + tax | App Store Connect → Business. **Required for the Pro in-app purchase to work at all**, even for a free app. |
| An iPhone/iPad to test on | You have an iPhone 12 mini and an iPad Pro: install through the TestFlight app. |
| The public contact and privacy page | `clackpad@asystemofcells.com` and `https://asystemofcells.com/clackpad/privacy` are what the store sheet assumes. **The privacy page must describe the iOS app before you submit** (the current text says Android; see `docs/store/app-store-connect.md`, "Privacy policy"). |

## 1. Apple Developer portal (developer.apple.com → Account → Identifiers)

Names matter: they are fixed in `ios/project.yml`.

1. **App Group**: Identifiers → "+" → App Groups → identifier `group.com.asoc.clackpad`, description "Clackpad shared data".
2. **Three App IDs** (type App IDs → App):

   | Description | Bundle ID | Capability |
   |---|---|---|
   | Clackpad | `com.asoc.clackpad` | App Groups, In-App Purchase |
   | Clackpad Keyboard | `com.asoc.clackpad.keyboard` | App Groups |
   | Clackpad Widgets | `com.asoc.clackpad.widgets` | App Groups |

   On each, open **App Groups → Configure** and tick `group.com.asoc.clackpad`.
3. Note your **Team ID** (Membership details), 10 characters. You need it in step 3.

You do not create certificates or provisioning profiles: the workflow signs automatically with an API key.

## 2. App Store Connect (appstoreconnect.apple.com)

1. **Users and Access → Integrations → App Store Connect API → Team Keys → "+"**: name it `ci`, access **App Manager**
   (Admin also works). **Download the `.p8` file now: Apple shows it once.** Note the **Key ID** and the **Issuer ID**
   printed above the key list.
2. **Apps → "+" → New App**: platform iOS, name **Clackpad** (if taken, see the alternatives in
   `docs/store/app-store-connect.md`), primary language English (U.S.), bundle ID `com.asoc.clackpad`, SKU `clackpad-ios`.
3. **In-App Purchases** (inside the new app) → create a **Non-Consumable**:
   product ID `com.asoc.clackpad.pro`, reference name "Clackpad Pro", price tier ≈ US$4.99,
   display name "Clackpad Pro", description "Custom colours, chin skins, key sounds, the Workbench and on-device AI tools."
   Upload a screenshot of the Pro screen for review. It must be in "Ready to Submit" state and attached to your first
   version at submission (step 7).

## 3. GitHub secrets

Repo → Settings → **Environments → New environment `app-store`** → tick **Required reviewers** and add yourself
(so nothing is signed or uploaded without your click). In that environment add four **secrets**:

| Secret | Value |
|---|---|
| `APPLE_TEAM_ID` | the Team ID from step 1 |
| `ASC_KEY_ID` | the Key ID from step 2.1 |
| `ASC_ISSUER_ID` | the Issuer ID from step 2.1 |
| `ASC_API_KEY_P8` | the **entire text** of the `.p8` file, including the BEGIN/END lines |

The repo is public, so never paste these anywhere else; secrets are not visible to pull requests from forks.

## 4. Build and upload to TestFlight

Actions → **iOS release (TestFlight)** → Run workflow (leave the version empty for 1.0.0), approve the environment
prompt. The workflow generates the project, archives with automatic signing, and uploads. Build number = the run number.

First-run failures you may see, and what they mean:

| Error | Fix |
|---|---|
| "No profiles for 'com.asoc.clackpad.…'" / "App Group … not available" | Step 1 not finished: the three App IDs must exist and each must have the App Group ticked. |
| "Authentication credentials are missing or invalid" | Wrong Key ID / Issuer ID, or the `.p8` was pasted without its BEGIN/END lines. |
| "Cloud signing permission error" | The API key's role is too low: use Admin. |
| "No app record found for bundle id" | Step 2.2 not done (the app must exist in App Store Connect before the first upload). |
| An Xcode compile error | Send me the log line; it is a code bug. |

After the upload succeeds, Apple processes the build (10-30 minutes, you get an email). If the email says
"Missing Compliance" nothing is needed (the app declares `ITSAppUsesNonExemptEncryption = false`). An email
about a **privacy manifest** or an **icon** is a bug I need to fix.

## 5. Test on your devices

1. App Store Connect → your app → **TestFlight** → Internal Testing → "+" → add yourself (you must be a user under
   Users and Access with the App Manager role or above). Internal testers need no Apple review.
2. Install **TestFlight** on the iPhone and iPad, accept the invite, install Clackpad.
3. Work through `docs/IOS_DEVICE_CHECKLIST.md`. Write the results (iOS version, date, pass/fail) into that file.
   The questions I most need answered: does it type at all; is the keyboard killed for memory while the dictionary loads;
   does the **taller default chin** (now 120 design units, about 30 pt) feel right above the globe/dictation bar and
   the home indicator on the iPhone 12 mini; does haptic feedback work without Full Access.

## 6. The store page

Fill in everything from `docs/store/app-store-connect.md` (copy-paste ready): subtitle, description, keywords,
URLs, category, age rating answers, **App Privacy** answers, review notes. Screenshots: take them on your own devices
from TestFlight (Apple wants 6.9-inch iPhone and 13-inch iPad sizes; the page lists the exact pixels, which Apple
changes now and then). Show the keyboard in use, the Tools panel, Settings with the live preview, and the Pro screen.

## 7. Submit

1. Create version **1.0.0**, choose the TestFlight build, attach the **Clackpad Pro** in-app purchase to this version.
2. Answer the export-compliance prompt only if it appears (the answer is "No non-exempt encryption").
3. Paste the review notes (they explain how to enable a keyboard; reviewers otherwise cannot find it).
4. Submit for review. Typical wait: 1-2 days. Choose **manual release** so you control the day it goes live.

## 8. Things that can get it rejected (known risks)

| Risk | What it is | Remedy if it is raised |
|---|---|---|
| **Guideline 4.4.1, keyboards "must not launch other apps besides Settings"** | The keyboard's "open Clackpad" buttons (Voice tab, settings shortcut, a few tool tabs) open the container app by a responder-chain call, which is what other keyboards do but is a grey area. | Tell me: I will turn those buttons into plain instructions ("open the Clackpad app") with a one-line switch. Lose: one tap of convenience. |
| **Full Access wording (5.1.1)** | The keyboard *requests* Full Access but works without it. The review notes and the first-run screen say exactly what it unlocks. | Keep the explainer text; do not make anything depend on it. |
| **Placeholder icon** | The icon is derived from the Android launcher art (upscaled from a small source), so it is a little soft. | Replace `ios/App/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png` with a proper 1024×1024 opaque PNG whenever you have one. |
| **In-app purchase** | Must be attached and submitted with the first version. | Step 7.1. |
| **Privacy label vs. optional online features** | "Bring your own AI", Tenor GIF search and the extension catalog send text or requests to services *you* choose. | Answer as recommended in the listing sheet; the privacy policy must describe them. |

## 9. After release

Updates: edit `MARKETING_VERSION` in `ios/project.yml` (or type the version when you run the workflow), run the
workflow, then add the new build to a new version in App Store Connect. Build numbers increase automatically.

If you do have a Mac: `brew install xcodegen`, `export CLACKPAD_TEAM_ID=<Team ID>`, `cd ios && xcodegen generate`,
open `Clackpad.xcodeproj`, pick the Clackpad scheme and your iPhone, press Run. Debug runs use the local StoreKit
file (`ios/App/Clackpad.storekit`), so the Pro purchase can be tried without paying.
