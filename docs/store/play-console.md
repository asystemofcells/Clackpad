# Clackpad — Play Console answer sheet

> Only the **deltas** from `Personal-Tracker/store/HOUSE_DEFAULTS.md`. Listing text
> lives in `fastlane/metadata/android/en-US/`.

| | |
|---|---|
| applicationId | `xyz.mdhv.clackpad` |
| Build | One release variant (Billing + ML Kit). A `foss` build for F-Droid is planned, not in the repository |
| Status | Live on Google Play. Next upload: `4.2.0` (versionCode `173`) |
| Category | **Tools** |
| Tags | keyboard, ime, ortholinear keyboard, trackpad, glide typing, privacy |
| Contact email | `clackpad@asystemofcells.com` |
| Website | `https://asystemofcells.com/clackpad` |
| Privacy policy | `https://asystemofcells.com/clackpad/privacy` |

The applicationId is `xyz.mdhv.clackpad` and is permanent now that the app is on Play (`docs/BRANDING.md`).

## Deltas from the house defaults

### Data safety — this is the section that matters for a keyboard

A keyboard sees everything a user types, so Play scrutinises this harder than for
any other app category, and users read it. Be exact.

The answers, row by row, are in [`docs/data-safety.md`](../data-safety.md). In short: typed text is never collected; ML Kit
sends Google technical data (Diagnostics, Device or other IDs), and Play counts a library's collection as the app's.

The claims behind that answer, each of which must stay true:

- **Keystrokes never leave the device by themselves.** No keylogging, no sync, no account.
- **The learned word list ("Your Vernacular") is a local `SharedPreferences` store.** Never uploaded, never used for training.
- **Clipboard history is local** and never transmitted.
- **Bring your own AI is the one path for typed text, and it is user-initiated**: the user's own endpoint and key, on the
  user's tap. We never see it and we run no proxy.

> If you add any server-side feature later, this section is the first thing to
> rewrite. A keyboard whose data-safety answer disagrees with its behaviour is the
> fastest route to a removal, not just a rejection.

### Permissions — the ones that need work

| Permission | Why | Play form? |
|---|---|---|
| `RECORD_AUDIO` | Voice typing, asked at the first tap of the mic. | Declaration + the in-app request. |
| `INTERNET` | Optional features only: BYO-AI, extensions, model and language downloads. | No |
| `VIBRATE` | Haptics. | No |
| `POST_NOTIFICATIONS` | At most five typing tips. | No |

`SYSTEM_ALERT_WINDOW` was removed in 4.2.0: nothing drew an overlay any more (the floating keyboard lives inside the IME's own
window), so there is no declaration or demo video to make. `INJECT_EVENTS` was never declared by the shipping manifest.
`scripts/check_release_permissions.sh` (CI) fails if the shipped list changes.

### IME-specific expectations
- Play requires a keyboard to work without any special access. It does: no login,
  no key required. Answer **All functionality available without special access**.
- The app must not read or transmit fields marked with sensitive `inputType` (passwords). `HorizKeebService.isSensitiveField`
  and `computePrivateMode` gate learning, clipboard, recovery, analytics and AI; the unit suite covers them.

### Monetisation
- **Contains in-app purchases: YES.**
- Managed (non-consumable) product id: **`clackpad_pro`**.
- ⚠️ **Price undecided.** The repo contains both `$1` and `~$4.99` in different
  places, and the ASOC roster flags it too. Decide before creating the product;
  Play lets you change a price later, but not the product id.
- Pro gating is currently "a single boolean, weakly enforced"
  (`ARCHITECTURE_NOTES.md` §7.4). That is a business risk, not a policy one, and it
  does not block the listing.
- A future F-Droid build must ship with **no Billing at all**.

### Content rating
- Category `Utility, Productivity, Communication, or Other`.
- **Digital purchases: YES** (`clackpad_pro`).
- **"Unrestricted internet browsing": No.** The keyboard has no browser.
- Everything else No. Expected **Everyone**.

## F-Droid

Planned only: the repository builds one variant, with Play Billing and ML Kit, which F-Droid does not accept. A build without
both would need its own Gradle flavor (`docs/ARCHITECTURE_NOTES.md` §15 has the design).

- Licence: present.
- **Anti-features to declare:** `NonFreeNet` (the optional BYO-AI provider). Be
  ready to explain the downloadable MediaPipe model at review; if the model weights
  are not under a free licence, F-Droid will likely want that download gated or
  declared too. `docs/ARCHITECTURE_NOTES.md` §15 already tracks what is honestly
  not yet independently audited.

## Pre-submit checklist

- [ ] Decide `clackpad_pro`'s price, then create and activate the product.
- [ ] Update the Data safety form from `docs/data-safety.md`, and the hosted privacy page from `docs/store/privacy-policy.md`.
- [ ] If an earlier release declared `SYSTEM_ALERT_WINDOW` in the Console, remove that declaration after this upload.
- [ ] Icon 512x512 and feature graphic 1024x500 produced (neither exists yet).
- [ ] 4 screenshots on a real device: the keyboard over a real text field, the
      prediction fret, trackpad mode, the settings screen.
