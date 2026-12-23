# Clackpad — Privacy Policy

_Last updated: 2026-12-23_

Clackpad is a keyboard (input method) for Android; the Mac version has its own section below. Your privacy is the product's
core design constraint, not an afterthought.

## The short version

- **What you type stays on your phone.** Everything you type is processed locally and handed only to the app you are
  typing into. The one exception is text you send yourself with **Bring your own AI**, an optional feature that is off
  until you set it up; see "Bring your own AI" below.
- **We receive nothing.** Clackpad has no accounts, no servers and no analytics service of ours. (The optional,
  off-by-default **Analytics & Trends** screen counts how you type *on your phone only*, for you to look at.)
- **Two Google libraries inside the app talk to Google.** Google's ML Kit, which runs translation, handwriting and
  suggestions on your phone, sends Google technical measurements about itself, never your text; and Google Play Billing
  asks Google Play about Clackpad Pro. See "What Google's libraries send".
- **AI features run on your phone** unless you switch on Bring your own AI: next-word prediction, rewrite and tone,
  smart complete, translation, glide typing and two-language suggestions send no text anywhere.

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

- **Crash reports** — if Clackpad crashes, the details are saved on your phone for you to read under Settings → Advanced.
  They leave it only if you press Share and pick an app.

None of this is transmitted off the device by Clackpad. If you use Android's own **Auto Backup** (a phone setting, to your own
Google account), it can include your settings, snippets, learned words and notes so a new phone starts where the old one left off.
It never includes your API keys, your clipboard history or Analytics & Trends, which Clackpad excludes. Clackpad has no backup
service of its own.

## Bring your own AI

Off until you switch it on and enter an endpoint and an API key of your own. From then on the text an AI action works on is
sent, over HTTPS and with your key, to the endpoint you entered, under that service's own privacy policy:

- **Rewrite, tone, grammar and translate**: the text you chose, or the text just before the cursor, when you tap the action.
- **Smart complete**: up to 500 characters before the cursor, when you tap its chip.

Nothing is sent to it while you type, and nothing from a password or incognito field is ever sent. We never see the text;
there is no server of ours in between. Your key is kept in a private file that other apps cannot read and that is left out
of backups and exported settings; Clackpad adds no encryption of its own to it.

## Downloads you start

These fetch a file and send nothing you typed:

- **Extensions**: the catalog, packages, icons and pages described above.
- **Language packs** for translation (about 30 MB each) and the **handwriting model** for Draw, from Google, the first time
  you use them. On phones with Gemini Nano, Android may download the parts it needs.
- **On-device AI models**, if you tap Download: from Hugging Face for the models listed in Settings, or from the address
  you pasted.

Clackpad's own requests are HTTPS only; plain http is refused.

## What Google's libraries send

- **ML Kit** processes your text and handwriting on the phone and does not send either to Google. It does send Google
  technical data about itself: device model and Android version, the app's name and version, identifiers for this
  installation, how long operations took and how large they were, error codes, and the languages involved. Google encrypts it
  in transit and says it does not pass it to others. The app has no switch for it. Google's description:
  <https://developers.google.com/ml-kit/android-data-disclosure>.
- **Google Play Billing** asks Google Play whether this account owns Clackpad Pro and what it costs. Purchases are handled
  by Google; we never see your payment details.

Neither gives us any data.

## Permissions

- **Internet** — only for the features in the three sections above; never for typing.
- **Microphone** (optional) — only while voice typing is on, which you start from the mic; Android asks you at that moment.
  Clackpad uses your phone's own speech recognizer: on Android 12 and later an on-device one where the phone has it. Otherwise
  the phone's speech service (usually Google's) does the work and may process the sound on its servers under its own policy.
  Clackpad keeps no recording.
- **Notifications** (optional) — at most five typing tips, one a day.
- **Vibrate** — haptic feedback while typing.
- **Shizuku** (optional) — if you install and allow it, the trackpad can drive a real system pointer. This is local device
  control; nothing is transmitted.
- The libraries above also add permissions Android grants by itself: network state, keeping the phone awake during a
  download, running at start-up to finish one, Google Play purchases, and access to Android's on-device AI.

## On-device AI

On supported devices, rewrite/tone and smart-complete use Google's on-device
**Gemini Nano** (via ML Kit GenAI) and the on-device Smart Reply model. These
run inside your device's AI runtime. The text you give them is **not** sent to
Google or to us — it is processed locally and discarded after the result is
produced (see "What Google's libraries send" for the technical data that is). On unsupported devices these features stay hidden and the classical
on-device dictionary is used instead.

## Clackpad for Mac

On a Mac, Clackpad is an input method for the keyboard you already have, and an app that holds its settings. What you type,
what stays on your device and children's privacy are as above. What differs on the Mac:

- **No network at all.** Neither part makes a network connection. There is no bring-your-own AI, extension catalog, download,
  purchase or Google library on the Mac. Links in the settings app open in your browser.
- **What it reads.** While Clackpad is your input source, macOS hands it the keys you press in text fields. To correct a word it
  also reads the text around the caret (up to about 200 characters), and your selection when you open the tools. This is used
  there and then, and not kept.
- **Passwords.** When macOS says a password is being typed, Clackpad reads nothing, learns nothing and shows nothing. In
  terminals, code editors, password managers and remote desktops it stays out of the way unless you turn it on there.
- **What it keeps.** Your settings, snippets, the words it should never correct, your own corrections, and the words it learned:
  how often you used a word and which word followed it, also counted per app. Never what you wrote or when.
- **Clipboard history is off until you turn it on.** Then the last 20 copies are kept for as long as you choose (a day unless you
  change it). Copies that apps mark as concealed or temporary, as password managers do, are never read or kept, nor is anything
  copied while a password is being typed. A snippet with `{clipboard}` in it reads the clipboard when you use it.
- **Where it is.** In `Library/Application Support/Clackpad` and one preferences file in your account on this Mac. Clackpad does
  not encrypt them; other software running in your account could read them. Removing Clackpad leaves them there: delete that
  folder to erase them. Your own backups, such as Time Machine, may hold copies.
- **Rewrite**, on Macs with Apple Intelligence, uses Apple's on-device model on the text you selected, when you ask.
- **No special permissions.** Clackpad does not ask for Accessibility, Input Monitoring or Screen Recording.

## Children's privacy

Clackpad is not directed at children, and we collect no data from anyone.

## Changes

If this policy changes, the updated version will be posted at
`https://asystemofcells.com/privacy` with a new "last updated" date.

## Contact

Questions: open an issue on the project repository.
