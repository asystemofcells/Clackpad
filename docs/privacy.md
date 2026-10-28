# Clackpad — Privacy Policy

_Last updated: 2026-06-24_

Clackpad is a keyboard (input method) for Android. Your privacy is the product's
core design constraint, not an afterthought.

## The short version

- **No keystrokes ever leave your device.** Everything you type is processed
  locally and sent only to the app you are typing into.
- **No data is collected.** Clackpad has no analytics, no accounts, no servers.
- **No data is shared** with us or any third party.
- **AI features run entirely on-device.** Next-word prediction, rewrite/tone
  tools, smart complete, glide typing, and dual-language suggestions all run
  locally. No text is transmitted for any of them.

## What stays on your device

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

None of this is transmitted off the device, and there is no remote backup.

## Permissions

- **Display over other apps** (optional) — used only to draw the landscape
  keyboard. It is not used to read screen contents.
- **Vibrate** — haptic feedback while typing.
- **Shizuku** (optional) — if you enable it, the trackpad can drive a real
  system pointer. This is local device control; nothing is transmitted.

Clackpad requests **no internet permission for keyboard input**, and does not
upload what you type under any circumstances.

## On-device AI

On supported devices, rewrite/tone and smart-complete use Google's on-device
**Gemini Nano** (via ML Kit GenAI) and the on-device Smart Reply model. These
run inside your device's AI runtime. The text you give them is **not** sent to
Google or to us — it is processed locally and discarded after the result is
produced. On unsupported devices these features stay hidden and the classical
on-device dictionary is used instead.

If you installed Clackpad from F-Droid or another non-Play store (the
`foss` build), none of the above applies: that build has no Play Billing and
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
