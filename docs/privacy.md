# Clackpad — Privacy Policy

_Last updated: 2026-06-24_

Clackpad is a keyboard (input method) for Android. Your privacy is the product's
core design constraint, not an afterthought.

## The short version

- **No keystrokes ever leave your device.** Everything you type is processed
  locally and sent only to the app you are typing into. (The one exception is text you yourself send with an optional,
  off-by-default feature; see "Optional features that contact a server you choose".)
- **No data is collected.** Clackpad has no analytics service, no accounts, no servers. (The optional, off-by-default
  **Analytics & Trends** screen counts how you type *on your phone only* for you to look at; see below. Nothing in it is ever
  sent anywhere.)
- **No data is shared** with us or any third party, beyond what you send yourself through those two optional features.
- **AI features run entirely on-device** (unless you switch on Bring your own AI). Next-word prediction, rewrite/tone
  tools, smart complete, glide typing, and dual-language suggestions all run
  locally. No text is transmitted for any of them.

## What stays on your device

### Extensions (optional, off until you act)

Clackpad can run **extensions**: declarative add-ons (Tools Panel tabs, actions,
themes) you install yourself under Settings → Extensions. They contain no code
that runs in the keyboard.

- **No network use in the background, ever.** The only network requests are ones
  you start: opening *Browse* (fetches one public `index.json` from the catalog
  source shown under *Source*, by default
  `raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad`), tapping *Check for
  updates*, pasting a link under *From link*, or tapping a button in an
  extension's own page that you enabled and that declared that exact host. Each
  is a plain HTTPS GET; nothing you typed is sent. Packages are checked against
  the catalog's SHA-256 before anything is unpacked.
- **Icons.** While *Browse* (or an entry's detail) is open, the app downloads each
  listed extension's icon from the catalog's own host, the same host as the catalog
  file, and from nowhere else. Icons must be small PNG files (64 KB, 256 px at most);
  anything else is ignored. They are cached on your device, so reopening *Browse*
  does not download them again. Nothing is requested when Browse is closed, and
  no screenshots are fetched.
- An extension installs **switched off**; its permissions are shown at install
  and in its detail screen. It receives the text you typed **only when you tap
  its button** and it declared `typed:read`, and **never** from password,
  incognito or never-learn fields.
- Everything an extension stores (files, options, granted folder) is on your
  device; *Remove* deletes it and releases the folder grant. Safe mode turns
  every extension off at once.

Some features store data **locally only**, in the keyboard's private storage:

- **Settings** (theme, layout, haptics, language, AI toggles).
- **Clipboard history** — the last few clips, so you can re-paste them. You can
  clear these at any time from the clipboard panel.
- **Snippets** — text shortcuts you create (e.g. `/addr`). Stored locally; never
  synced.
- **Text recovery** (**off unless you turn it on**) — if you enable it in
  Settings → Privacy, the keyboard keeps a short list of text **you typed on
  this keyboard and then deleted**, so you can put it back. Specifically:
  - It only ever holds what this keyboard typed. Text you **pasted**, text
    filled in by **autofill**, and text that was **already in the field** are
    never included — not filtered out afterwards, but never collected in the
    first place, because the feature reads its own record of what it typed
    rather than reading the text field. This includes text put back by the
    keyboard's own **Undo** after a clear-the-field swipe, and clips inserted
    from the keyboard's **Clipboard** tab: those are not things you typed, so
    they are not recorded.
  - Recovered text stays **inside the app you typed it in**. A draft you typed
    in a messaging app is not shown — and cannot be inserted — while you are in
    a different app; go back to the app you typed it in (within the time limit)
    and it is there.
  - **Nothing at all** is kept while a **password field** or an **incognito /
    private browsing** field is focused, or in any app you have marked
    incognito in Settings → Privacy.
  - At most **5 entries**, kept for **1 or 5 minutes** (your choice), then
    forgotten automatically.
  - Every entry is shown as `••••` until you tap to reveal it.
  - It is held **in memory only**. It is never written to storage, never
    included in a settings backup or export, and is cleared whenever the
    keyboard restarts or your phone reboots.
  - Note: switching away from a field also saves the draft you typed there,
    even if the app itself kept it.
  - You can wipe it at any time with "Clear all" in the Recovery tab, or turn
    the feature off, which also erases whatever it was holding.

- **Analytics & Trends** (**off unless you turn it on**) — a screen that shows *you* your typing speed, favourite words,
  spelling mistakes, what you look up, the apps you type in and the languages you mix. It is off until you turn it on from
  the explanation on its first screen (or Settings → Privacy). Two levels: **counts** (numbers only: how many words, how fast,
  sessions per app, language share, tools used, typing-test results) and, only if you also switch on **Remember which words**,
  **the words themselves** as a count per word per day — never a log of what you typed, in what order, or to whom.
  - The charts are drawn on the device by a script bundled in the app (shown in an offline, locked-down view that cannot reach
    the network); nothing is fetched and no word or count is sent anywhere to draw them.
  - **Nothing at all** is counted in a password field, an incognito/private-browsing field, a no-suggestions field, or in any
    app you marked *never learn* or *force incognito* in Settings → Privacy (not even that you opened the app).
  - It is stored in one small database in the app's private storage that Android **does not back up** and does not copy
    to a new phone; a restored phone starts with it off.
  - The only way anything leaves the device is the **Export** (JSON/CSV) *you* press, saved where you choose or handed to the
    share sheet. You can delete everything, or just the words, at any time.
  - An optional, separate switch lets the keyboard's suggestions and the **on-device** AI rewrite tools use your most-used
    words. It never applies to bring-your-own-key AI and is off by default.
  - Full details: `docs/ANALYTICS.md`.

None of this is transmitted off the device by Clackpad. If you use Android's own **Auto Backup** (a phone setting, to your own
Google account), it can include your settings, snippets, learned words and notes so a new phone starts where the old one left off.
It never includes your API keys, your clipboard history or Analytics & Trends, which Clackpad excludes. Clackpad has no backup
service of its own.

## Optional features that contact a server you choose

Two features send something you provide to a server **you** set up, and only after you switch them on:

- **Bring your own AI**: when you tap an AI action, the text you chose to rewrite, complete or translate is sent, with your own API
  key, to the endpoint you entered. Nothing is sent otherwise.
- **Online GIF search**: when you search, the words you typed and your own Tenor key are sent to Google's Tenor service.

Extensions, and the optional model download, make plain HTTPS requests you start; they carry nothing you typed. Everything is HTTPS;
plain http is refused. Your keys are kept in a private file that is not part of any backup or exported settings file.

## Permissions

- **Display over other apps** (optional) — used only to draw the landscape
  keyboard. It is not used to read screen contents.
- **Vibrate** — haptic feedback while typing.
- **Microphone** (optional) — only when you tap the mic for dictation; asked at that moment, and prefers on-device recognition.
- **Notifications** (optional) — occasional tips.
- **Internet** — only for the optional features in the next section; never for typing.
- **Shizuku** (optional) — if you enable it, the trackpad can drive a real
  system pointer. This is local device control; nothing is transmitted.

Clackpad does not use the internet for keyboard input, and does not upload what
you type under any circumstances. The only text that can leave your phone is what
you explicitly send through the two optional features below.

## On-device AI

On supported devices, rewrite/tone and smart-complete use Google's on-device
**Gemini Nano** (via ML Kit GenAI) and the on-device Smart Reply model. These
run inside your device's AI runtime. The text you give them is **not** sent to
Google or to us — it is processed locally and discarded after the result is
produced. On unsupported devices these features stay hidden and the classical
on-device dictionary is used instead.

If a non-Play build (the planned `foss` flavor for F-Droid; the repository does
not produce one yet) is ever published, none of the above applies to it: that build has no Play Billing and
no ML Kit at all, so Gemini Nano and Smart Reply are simply not present.
Rewrite/tone and smart-complete still work if you set up "Bring your own AI"
with your own endpoint, or download the optional open on-device model —
both already covered by this policy's other sections, and unchanged between
builds.

## Children's privacy

Clackpad collects no data from anyone, including children.

## Changes

If this policy changes, the updated version will be posted at
`https://asystemofcells.com/privacy` with a new "last updated" date.

## Contact

Questions: open an issue on the project repository.
