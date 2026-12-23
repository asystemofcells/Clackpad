# Ubuntu Touch: what to check on a device

Nothing here has been done yet. Note the device, the Ubuntu Touch version and the date beside each result.

## Get the files

1. GitHub > Actions > Ubuntu Touch > Run workflow, then download `clackpad-ubuntu-touch-arm64-unsigned`. It holds the
   `.click` and `clackpad-maliit-plugin-arm64.tar.gz`. Both are for the 20.04 framework (Qt 5).

## The app

2. Install the click (`clickable install`, or open it on the phone with UT Tweak Tool) and start Clackpad. The stock
   keyboard never comes up over it.
3. Type `so teh cat `: it becomes `So the cat `. Backspace straight after a correction puts the typed word back.
4. Glide a few words, hold `e`, slide on the space bar, type fast with two thumbs. Nothing should be lost or doubled.
5. Type a word of your own three times: it is suggested after that. Settings > Learned words forgets it.
6. Try each look and key height, turn the phone, and switch on "Vibrate on key press": it buzzes at once, or the switch
   goes back and says that the device did not allow it.
7. The button at the end of the strip: the emoji all show, in colour, and a snippet made in Settings types itself.
8. Switch on the clipboard history, copy in another app and come back: that text is in the list.
9. Copy, then paste into another app. Share as text and Save as a file each list apps, and the one picked gets the text.
10. Write two notes, delete one, Undo. Close Clackpad and open it again: it opens on the same note.

## The keyboard (writable system image only; an update removes it)

11. Make the system writable, then `sudo tar -C / -xzf clackpad-maliit-plugin-arm64.tar.gz` and restart `maliit-server`.
    If it refuses the plugin, keep its log word for word: that decides whether this route works at all.
12. If it can be chosen as the keyboard, type in the browser and in a chat app: the app is not covered, corrections work,
    Return sends, a password field shows no suggestions, a number field gets the number pad, and the look and snippets are
    those set in the app.

## Before OpenStore

13. The click is named `clackpad.mdhv`. A name cannot be changed once it is published, so confirm it first.
14. The manifest's maintainer (`ubuntu-touch/app/click/manifest.json.in`) needs a contact address, `Name <address>`: the
    one thing OpenStore's own check still reports. The listing also needs a licence. Both are left for the owner.
