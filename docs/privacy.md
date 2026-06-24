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

## Children's privacy

Clackpad collects no data from anyone, including children.

## Changes

If this policy changes, the updated version will be posted at
`https://mdhv.xyz/clackpad/privacy` with a new "last updated" date.

## Contact

Questions: open an issue on the project repository.
