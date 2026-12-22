# Clackpad (iOS): App Store Connect answer sheet

Copy-paste text for the App Store page. Draft: check every claim against the build you actually submit, and edit
the wording to taste. Companion to `docs/IOS_RELEASE_WALKTHROUGH.md`.

| | |
|---|---|
| Bundle IDs | app `com.asoc.clackpad`, keyboard `com.asoc.clackpad.keyboard`, widgets `com.asoc.clackpad.widgets` |
| App Group | `group.com.asoc.clackpad` |
| SKU | `clackpad-ios` |
| In-app purchase | `com.asoc.clackpad.pro`, Non-Consumable, ≈ US$4.99, Family Sharing on |
| Price | Free (Pro is the in-app purchase) |
| Minimum iOS | 16.0 (on-device writing tools need iOS 26; everything else works from 16) |
| Devices | iPhone and iPad |
| Category | Primary **Utilities**, secondary **Productivity** |
| Support URL | `https://asystemofcells.com/clackpad` |
| Marketing URL | `https://asystemofcells.com/clackpad` |
| Privacy policy URL | `https://asystemofcells.com/clackpad/privacy` (see "Privacy policy" below) |
| Contact | `clackpad@asystemofcells.com` |
| Copyright | `2026 A System of Cells` (edit to your legal name) |

## Name and subtitle

- **Name** (30 max): `Clackpad` (alternatives if taken: `Clackpad Keyboard`, `Clackpad: Typing Keyboard`)
- **Subtitle** (30 max): `A keyboard that stays private`

## Promotional text (170 max, editable any time)

Glide typing, a real trackpad, smart autocorrect and a tools panel, all on your device. No account, no tracking, no data collected.

## Description

Clackpad is a keyboard built around feel and privacy.

TYPE YOUR WAY
• Glide typing and tap typing with autocorrect that learns your own words and never sends them anywhere
• Next-word suggestions, contractions and capitalisation that stay out of your way
• A cursor trackpad for precise editing, word-by-word jumps and fast deleting
• Layouts, key styles, haptics and key sounds you can tune

A TOOLS PANEL IN THE KEYBOARD
• Clipboard history, emoji, symbols, GIFs and stickers, a calculator and unit converter, text transforms, a dictionary lookup, notes and more
• Translate and rewrite with on-device Apple Intelligence on supported devices (iOS 26)
• Add-ons ("extensions") you install yourself: themes, tabs and actions

THE CLACKPAD APP
• A live preview while you adjust Settings, themes and the bottom chin
• Notes, a personal dictionary, typing analytics that stay on your phone, backup and restore
• Home Screen widgets

PRIVATE BY DESIGN
• No account, no analytics service, no tracking
• What you type never leaves your phone. The few optional online features (your own AI provider, GIF search, the extension catalog) are off until you turn them on and contact only the service you choose
• "Allow Full Access" is optional. Clackpad types, corrects and suggests without it; Full Access only unlocks the extras that need iOS's permission: sharing settings between the keyboard and the app, clipboard history, haptics and custom sounds

CLACKPAD PRO (one-time purchase, no subscription)
Custom colours, chin skins, key sounds, the Workbench and the on-device AI tools. Everything else is free.

To turn it on: Settings → General → Keyboard → Keyboards → Add New Keyboard → Clackpad.

## Keywords (100 max, comma-separated, no spaces after commas)

`keyboard,glide,swipe,typing,trackpad,autocorrect,private,clipboard,emoji,themes,haptic,notes`

## What's new (first version)

First release of Clackpad for iPhone and iPad.

## Age rating (answer Apple's questionnaire honestly; expected result 12+)

| Question | Answer |
|---|---|
| Unrestricted web access | No (there is no browser) |
| User-generated content / chat | No |
| Mature or suggestive content, violence, gambling, etc. | None in the app. **GIF search (Tenor), when you switch it on with your own key, can return content outside our control**: answer "Infrequent/Mild" for mature/suggestive themes if you keep that feature, which gives 12+. |
| Contests, medical, etc. | No |

## App Privacy ("nutrition label")

Recommended answer: **Data Not Collected.**

Reasoning, which must stay true: the developer receives nothing. There is no server, account, analytics or crash
reporting of ours. The only network requests are ones the user switches on, each going straight from the phone to the
service the user chose (their own AI endpoint, Tenor with their own key, the public extension catalog on GitHub),
and the app does not keep or see anything beyond servicing that request. Apple counts data as "collected" only when
it is transmitted off the device and accessible to the developer or its partners beyond the real-time request.

If you prefer the most conservative reading, instead declare **User Content → Other User Content** and
**Search History** (for GIF search), purpose **App Functionality**, **not linked to the user**, **not used for
tracking**. Over-declaring is allowed; under-declaring is not. Tracking: **No**.

Privacy manifest: bundled (`ios/PrivacyInfo.xcprivacy`): no tracking, no collected data types, and the three
required-reason API categories the code uses (UserDefaults, file timestamps, system uptime).

## Privacy policy (the web page must say this before you submit)

`https://asystemofcells.com/clackpad/privacy` currently describes the Android app (`docs/store/privacy-policy.md`
begins "Clackpad is a keyboard for Android"). Before submitting, add an **iOS** section covering:

- The keyboard processes typing on the device and sends nothing to us.
- **Allow Full Access** is optional and what it enables (App Group sharing, clipboard history, haptics, custom sounds,
  the optional online features); we do not log keystrokes; nothing is transmitted to us.
- The optional online features and exactly which host each contacts (your AI endpoint, Tenor, the extension catalog at
  `raw.githubusercontent.com`).
- Data stays in the app's App Group container on the device; uninstalling Clackpad removes it. (Confirm in the build before stating anything about iCloud or an in-app "delete all data" option; do not claim either unless it exists.)
- Apple Intelligence features use Apple's on-device models.

## App Review information

**Sign-in required:** No.
**Contact:** your phone number and `clackpad@asystemofcells.com`.

**Notes for the reviewer** (paste as is):

> Clackpad is a custom keyboard. To try it: Settings > General > Keyboard > Keyboards > Add New Keyboard > Clackpad,
> then open any text field and tap the globe key to switch to Clackpad. "Allow Full Access" is optional and the
> keyboard types, autocorrects and suggests without it. Full Access only enables clipboard history, haptics, custom
> sounds and sharing settings with the container app. Nothing typed is ever sent to us; we operate no server. The
> keyboard has a globe/next-keyboard key and works fully offline.
> Clackpad Pro is a one-time non-consumable in-app purchase (com.asoc.clackpad.pro) that unlocks custom colours,
> chin skins, key sounds, the Workbench and on-device AI tools. It can be tested in the sandbox from the app's
> "Pro" screen. Optional online features (a user-supplied AI endpoint, GIF search with the user's own Tenor key and an
> extension catalog fetched from raw.githubusercontent.com) are off by default.

## Screenshots to take (on your own devices, from TestFlight)

1. The keyboard in a Messages/Notes field, typing a sentence with the suggestion strip visible.
2. Glide typing mid-swipe.
3. The Tools panel open (Clipboard or Emoji tab).
4. Settings with the live preview docked (a coloured theme).
5. The cursor trackpad in use.
6. The Pro screen.

Sizes Apple currently requires: iPhone 6.9-inch (1320 × 2868) and iPad 13-inch (2064 × 2752); check the App Store
Connect screenshot page for the current list.
