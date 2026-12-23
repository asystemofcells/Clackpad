# Mac checks

Nothing here has been tried on a Mac someone uses. The automatic checks ran on GitHub's macOS 15 (Intel) and macOS 26 (Apple
silicon) machines.

**Get it on:** download `clackpad-mac-unsigned` from the pull request's macOS run, open the disk image and drag Clackpad to
Applications. It is unsigned, so macOS refuses it until you run this once in Terminal:

```bash
xattr -dr com.apple.quarantine /Applications/Clackpad.app
```

1. **Open Clackpad and press Turn on.** macOS opens System Settings and asks whether to allow Clackpad, once or twice: press Allow.
   The three steps then tick by themselves, and Clackpad's key appears in the menu bar. If step 2 stays open, press Ask again, or
   add it yourself: Keyboard, Input Sources, Edit, +, English, Clackpad.
2. **Notes: type `I saw teh cat`.** At the space, teh becomes the, and the strip shows both. Press Backspace straight away after
   another correction: your own word is back, and it isn't corrected again.
3. **Type `tomor` slowly.** The strip appears under the line. Control-1 takes the first word; clicking a word takes that one.
4. **Safari, Chrome, Slack, WhatsApp, Mail: type a few sentences fast.** Nothing is lost, doubled or out of order, and the strip
   sits by the caret. Web addresses and e-mail addresses are never changed.
5. **A password field, then Terminal and your code editor.** No strip, no corrections, every key as usual.
6. **Accents:** Option-E then E gives é. If you use another layout, its keys still type what they say.
7. **Control-Option-C in Notes and in Terminal.** The tools open by the caret. Type `rocket`, press Return: the emoji lands in the text.
   Select a sentence first and Transform changes it.
8. **Clipboard tab: turn it on, copy two things, paste one from the panel.** Then copy a password from your password manager: it
   must not appear. If macOS asks whether Clackpad may paste from other apps, allow it.
9. **On a Mac with Apple Intelligence, select a paragraph and open the tools.** A Rewrite tab is there and Replace puts the new text in.
   On other Macs there is no such tab.
10. **Restart the Mac.** Clackpad is still the input source and types at once. About, Remove takes it out again.
