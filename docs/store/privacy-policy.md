# Privacy Policy — Clackpad

> **This is the working copy, not the hosted one.** The URL Play Console points at
> is **https://asystemofcells.com/clackpad/privacy**. Keep the two in sync by hand.
>
> Note: `Personal-Tracker/CONSTELLATION.md` records an older intended URL on the
> maker's previous domain. The house convention is now
> `asystemofcells.com/<slug>/privacy`; use that, and if the old one was ever
> published, redirect it.

**Last updated: 25 December 2026**

Clackpad is a keyboard for Android (package `xyz.mdhv.clackpad`) and for iPhone and iPad (`com.asoc.clackpad`), made by
A System of Cells. A keyboard sees everything you type, so this policy is specific about what happens to it.

## The short version

**What you type stays on your phone.** The one exception is text you send yourself with "Bring your own AI", which is off
until you set it up with your own account. We have no accounts, no advertising, no servers and no analytics service, and we
receive nothing. On Android, Google's own libraries inside the app send Google technical measurements, never your text; that is
described below.

## What we collect

**Nothing.** We receive no data from the app at all. We operate no servers.

## What stays on your device

- **Everything you type.** It is passed to the app you are typing into, and nowhere else.
- **The words the keyboard learns from you** ("Your Vernacular"). Never uploaded, and never used to train any model.
- **Clipboard history**, snippets, notes, your word lists and your settings, layouts and touch calibration.
- **Text recovery** and **Analytics & Trends**, both off until you turn them on. Recovery lives in memory only.
- **Crash reports**, kept for you to read. They leave the phone only if you share one.

All of it is removed when you uninstall the app. If Android's Auto Backup is on, your own Google account may hold a copy of
your settings, snippets, learned words and notes; API keys, clipboard history and Analytics & Trends are left out of it.

## Bring your own AI, and what that means

Clackpad works fully with no AI at all, and by default it makes no AI requests to anyone.

If you add **your own API key** for a service you already use, then the text an AI action works on (what you chose, or up to
500 characters before the cursor) goes to **that service**, over HTTPS, when you tap the action, under **that service's**
privacy policy. We never see it. Nothing is sent while you type, and nothing from a password or incognito field is ever sent.
Your key is stored in the app's private storage, is left out of backups and exports, and goes only to the endpoint you entered.

## Downloads you start

Extensions (from the public catalog on GitHub, or a link you paste), language packs and the handwriting model (from Google),
and on-device AI models (from Hugging Face, or an address you paste). These fetch files and send nothing you typed.

## What Google's libraries send (Android)

- **ML Kit** does translation, handwriting and suggestions on your phone. It does not send your text or handwriting to Google.
  It does send Google technical data about itself: device model and Android version, app name and version, identifiers for this
  installation, timings, sizes, error codes and the languages involved. Google encrypts it in transit and says it does not pass
  it to others. Google's description: https://developers.google.com/ml-kit/android-data-disclosure
- **Google Play Billing** checks with Google Play whether you own Clackpad Pro and what it costs.

## Sensitive fields

The keyboard does not learn from, store, or send anything from fields the app you are using marks as passwords or incognito,
or from apps you marked "force incognito" in Settings.

In apps you marked "never learn", nothing you type is learned or counted. Clipboard history, Text recovery (if you turned it on)
and the AI actions you tap still work there; "force incognito" turns those off too.

On Android, a copy that another app marks as sensitive, as password managers do, is never kept in clipboard history, and you can
turn the history off in Settings, under Privacy.

## Permissions, and why each exists (Android)

| Permission | Why |
|---|---|
| `INTERNET` | Only the features named above. Never for typing. |
| `RECORD_AUDIO` | Optional. Only while you dictate. Your phone's own speech recognizer does the work, on the device where the phone has one; otherwise the phone's speech service may process the sound on its servers. |
| `POST_NOTIFICATIONS` | Optional. At most five typing tips, one a day. |
| `VIBRATE` | Haptics. |

The libraries add permissions Android grants by itself: network state, staying awake during a download, finishing one after a
restart, Google Play purchases and Android's on-device AI.

## Purchases

The optional one-time Pro unlock is processed by Google Play. We never see or
receive your payment details.

## Children

Clackpad is not directed at children, and we collect no personal information from anyone.

## Clackpad for iPhone and iPad

Everything above about what you type, what stays on your device, bring your own AI and children applies to the iPhone and iPad
app too. What differs on iOS:

- **No Google libraries.** Neither ML Kit nor Play Billing is in this app.
- **Allow Full Access is optional.** The keyboard types, corrects and suggests without it. Full Access only lets the
  keyboard share your settings, notes and learned words with the Clackpad app, read the clipboard for clipboard history,
  use haptic feedback and custom key sounds, and reach the optional online features below. iOS wording for Full Access
  says a keyboard "can" transmit what you type: Clackpad sends text only to an AI endpoint you set up, only when you tap an
  AI action. We operate no server and receive nothing.
- **Where your data lives.** In the app's private storage and its shared App Group container on your device. Uninstalling
  Clackpad removes it. Apple's own backup of your device may include it, under your Apple settings, not ours.
- **Optional online features (off until you use them):** your own AI provider, and the extension catalog (fetched from
  `raw.githubusercontent.com`; nothing you typed is sent).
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
