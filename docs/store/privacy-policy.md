# Privacy Policy — Clackpad

> **This is the working copy, not the hosted one.** The URL Play Console points at
> is **https://asystemofcells.com/clackpad/privacy**. Keep the two in sync by hand.
>
> Note: `Personal-Tracker/CONSTELLATION.md` records an older intended URL on the
> maker's previous domain. The house convention is now
> `asystemofcells.com/<slug>/privacy`; use that, and if the old one was ever
> published, redirect it.

**Last updated: 10 December 2026**

Clackpad is a keyboard for Android (package `xyz.mdhv.clackpad`), made by
A System of Cells. A keyboard sees everything you type, so this policy is specific
about what happens to it. The answer is: nothing leaves your device unless you
personally set up and use the optional AI feature.

## The short version

Clackpad has no accounts, no advertising, no analytics and no tracking. **Your
keystrokes never leave your device.** There is no keylogging, no sync, and no
server of ours for anything to be sent to.

## What the app collects

**Nothing.** We receive no data from the app at all. We operate no servers.

## What stays on your device

- **Everything you type.** It is passed to the app you are typing into, by Android,
  and nowhere else.
- **The words the keyboard learns from you** ("Your Vernacular"). Stored in the
  app's private on-device preferences. Never uploaded, and never used to train any
  model, ours or anyone else's.
- **Clipboard history**, if you use it.
- **Your recovery buffer** of recently typed text.
- **Your settings**, layouts and touch calibration.

All of it is removed when you uninstall the app.

## Bring your own AI, and what that means

Clackpad works fully with no AI at all, and by default it makes no AI requests.

If you choose to add **your own API key** for a provider you already use, then the
text you explicitly send with that feature goes to **that provider**, over HTTPS,
under **that provider's** privacy policy. This is a real transfer to a third party
and is worth stating plainly.

- We never see that text. There is no proxy of ours in front of it.
- Your API key is encrypted at rest on your device and is sent only to the provider
  it belongs to.
- Nothing routes anywhere automatically. There is no default cloud and no hidden
  fallback.

The Play Store build also includes on-device ML Kit features (smart reply,
handwriting, and generative suggestions). Those run **on your device** and send
nothing anywhere. An optional local model can be downloaded once; that download is
a file fetch, and the model then runs locally.

## Sensitive fields

The keyboard does not learn from, store, or suggest based on fields the app you are
using marks as sensitive, such as password and payment fields.

## Permissions, and why each exists

| Permission | Why |
|---|---|
| `SYSTEM_ALERT_WINDOW` | Optional. Only for the floating, resizable keyboard mode. |
| `RECORD_AUDIO` | Optional. Only while you hold the microphone key for voice input. |
| `INTERNET` | Optional. Only the AI request you configured, and the optional one-time local-model download. |
| `VIBRATE` | Per-key haptics. |
| `POST_NOTIFICATIONS` | Setup guidance and download progress. |

## Purchases

The optional one-time Pro unlock is processed by Google Play. We never see or
receive your payment details.

## Children

Clackpad is not directed at children and collects no personal information from
anyone, including children.

## Clackpad for iPhone and iPad

Everything above about what you type, what stays on your device, sensitive fields, purchases and children applies
to the iPhone and iPad app (bundle id `com.asoc.clackpad`) too. What differs on iOS:

- **Allow Full Access is optional.** The keyboard types, corrects and suggests without it. Full Access only lets the
  keyboard share your settings, notes and learned words with the Clackpad app, read the clipboard for clipboard history,
  use haptic feedback and custom key sounds, and reach the optional online features below. iOS wording for Full Access
  says a keyboard "can" transmit what you type: Clackpad does not. We operate no server and receive nothing.
- **Where your data lives.** In the app's private storage and its shared App Group container on your device. Uninstalling
  Clackpad removes it. Apple's own backup of your device may include it, under your Apple settings, not ours.
- **Optional online features (all off until you switch them on):** your own AI provider (text you choose to send goes
  straight to the endpoint you entered), GIF search through Tenor with your own key (your search words go to Tenor), and
  the extension catalog (fetched from `raw.githubusercontent.com`; nothing you typed is sent). We do not see or keep any
  of it.
- **Apple Intelligence.** Writing and translation tools use Apple's on-device models and Apple's Translation framework.
- **Purchases.** Clackpad Pro is a one-time purchase handled entirely by Apple (StoreKit). We receive no payment or
  identity information.
- **Voice typing** is not available inside the keyboard (iOS does not allow a keyboard to use the microphone). The app's
  Dictate screen uses Apple's speech recognition on the device.
- **No tracking.** We do not track you across apps or websites and use no advertising identifier.

## Changes

If this policy changes, the "Last updated" date above changes with it, and the
revised policy is published at this same URL.

## Contact

Clackpad is made by **A System of Cells**. Questions about this policy or the app:
clackpad@asystemofcells.com
