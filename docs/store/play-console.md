# Clackpad — Play Console answer sheet

> Only the **deltas** from `Personal-Tracker/store/HOUSE_DEFAULTS.md`. Listing text
> lives in `fastlane/metadata/android/en-US/`.

| | |
|---|---|
| applicationId | `xyz.mdhv.clackpad` |
| Flavors | `play` (Billing + ML Kit) · `foss` (F-Droid, neither) |
| Version at time of writing | `1.2.0` (versionCode `49`) |
| Category | **Tools** |
| Tags | keyboard, ime, split keyboard, trackpad, glide typing, privacy |
| Contact email | `clackpad@asystemofcells.com` |
| Website | `https://asystemofcells.com/clackpad` |
| Privacy policy | `https://asystemofcells.com/clackpad/privacy` |

> ⚠️ **applicationId discrepancy to settle before the first release.**
> `clackpad/app/build.gradle.kts` declares `xyz.mdhv.clackpad`, but this repo's own
> README and `Personal-Tracker/NAMES.md` both say `com.clackpad.ime`. The build file
> is ground truth for what an AAB will actually carry, so this sheet uses it. **The
> applicationId is permanent after the first production release** — reconcile the
> three sources deliberately rather than discovering it at upload. Also note
> `Personal-Tracker/NAMES.md` still files this app under the old repo name
> `Horizkeeb`; the repo is `Clackpad` now.

## Deltas from the house defaults

### Data safety — this is the section that matters for a keyboard

A keyboard sees everything a user types, so Play scrutinises this harder than for
any other app category, and users read it. Be exact.

| Question | Answer |
|---|---|
| Collect or share any user data? | **No** |
| Encrypted in transit? | Yes |
| Deletion? | Users can delete data in the app |

The claims behind that answer, each of which must stay true:

- **Keystrokes never leave the device.** No keylogging, no sync, no account.
- **The learned word list ("Your Vernacular") is a local `SharedPreferences` store**
  (see `docs/ARCHITECTURE_NOTES.md` §10.1 for why it is not `localStorage`). It is
  never uploaded and never used to train anything.
- **Clipboard history is local** and never transmitted.
- **The BYO-AI path is the one exception, and it is user-initiated.** If the user
  adds their own API key, the text they explicitly send goes to the provider they
  chose, under that provider's policy. We never see it and we run no proxy. This is
  disclosed plainly in the privacy policy. It stays **outside** the Data safety
  "collected" answer because nothing is transmitted *to us*, and the transfer is
  user-directed to a service the user configured, not a data flow this app performs
  on its own behalf.
- **ML Kit (in the `play` flavor only)** runs on device. Smart Reply, Digital Ink
  and GenAI are local inference. If a future ML Kit feature ever calls a server,
  this answer must change.

> If you add any server-side feature later, this section is the first thing to
> rewrite. A keyboard whose data-safety answer disagrees with its behaviour is the
> fastest route to a removal, not just a rejection.

### Permissions — the ones that need work

| Permission | Why | Play form? |
|---|---|---|
| `SYSTEM_ALERT_WINDOW` | The floating, resizable keyboard mode (P8). | **Yes — declaration + demo video.** |
| `RECORD_AUDIO` | Voice input, only while the mic key is held. | Declaration + a clear in-app rationale. |
| `INTERNET` | Only the optional BYO-AI request and the optional local-model download. | No |
| `VIBRATE` | Per-key haptics. | No |
| `POST_NOTIFICATIONS` | Setup and download progress. | No |
| `INJECT_EVENTS` | ⚠️ **Signature-level. A normal app can never be granted this.** It is here for the stubbed Shizuku mouse-control path (`ShizukuMouseController.kt`, Phase 2). | See below |

**`INJECT_EVENTS` needs a decision before submitting.** It is harmless at runtime
(the system simply never grants it), but it is exactly the kind of manifest entry
that draws a manual review question on a keyboard, which is already a
high-scrutiny category. Since Phase 2 is still a stub, the clean move is to remove
it from the `play` flavor's manifest and reintroduce it only if and when the
Shizuku path ships:

```xml
<uses-permission android:name="android.permission.INJECT_EVENTS" tools:node="remove" />
```

**The `SYSTEM_ALERT_WINDOW` video is the real schedule risk.** Record it before
submit day: a screen recording showing the floating keyboard being enabled and used
over another app, which is the justification. Play wants to see *why the overlay is
the feature*, not a tour of the app.

### IME-specific expectations
- Play requires a keyboard to work without any special access. It does: no login,
  no key required. Answer **All functionality available without special access**.
- The app must not read or transmit fields marked with sensitive `inputType`
  (passwords, credit cards). Confirm `EditorInfo` handling still honours this before
  release; `docs/ARCHITECTURE_NOTES.md` §2 flags a known gap here (P2.1). **That gap
  is a release blocker for a keyboard, not a nice-to-have.**

### Monetisation
- **Contains in-app purchases: YES.**
- Managed (non-consumable) product id: **`clackpad_pro`**.
- ⚠️ **Price undecided.** The repo contains both `$1` and `~$4.99` in different
  places, and the ASOC roster flags it too. Decide before creating the product;
  Play lets you change a price later, but not the product id.
- Pro gating is currently "a single boolean, weakly enforced"
  (`ARCHITECTURE_NOTES.md` §7.4). That is a business risk, not a policy one, and it
  does not block the listing.
- The `foss` flavor must ship with **no Billing at all**, which it already does.

### Content rating
- Category `Utility, Productivity, Communication, or Other`.
- **Digital purchases: YES** (`clackpad_pro`).
- **"Unrestricted internet browsing": No.** The keyboard has no browser.
- Everything else No. Expected **Everyone**.

## F-Droid

The `foss` flavor exists for this and is the cleanest example in the house: no Play
Billing, no ML Kit, no GMS, and `com.android.vending.BILLING` dropped from the
manifest. Everything else, including typing, trackpad, glide, Your Vernacular,
BYO-AI and the downloadable MediaPipe model, is identical.

- Licence: present.
- **Anti-features to declare:** `NonFreeNet` (the optional BYO-AI provider). Be
  ready to explain the downloadable MediaPipe model at review; if the model weights
  are not under a free licence, F-Droid will likely want that download gated or
  declared too. `docs/ARCHITECTURE_NOTES.md` §15 already tracks what is honestly
  not yet independently audited.

## Pre-submit checklist

- [ ] Reconcile the applicationId across build file, README and `NAMES.md`.
- [ ] Decide `clackpad_pro`'s price, then create and activate the product.
- [ ] Remove or justify `INJECT_EVENTS` in the `play` manifest.
- [ ] Record the `SYSTEM_ALERT_WINDOW` demo video.
- [ ] Close the `EditorInfo` sensitive-field gap (§2 of the architecture notes).
- [ ] Icon 512x512 and feature graphic 1024x500 produced (neither exists yet).
- [ ] 4 screenshots on a real device: split QWERTY over a real text field, the
      prediction fret, trackpad mode, the settings screen.
