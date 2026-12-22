# Ubuntu Touch: what to check on a device

Nothing here has been done yet. Note the device, the Ubuntu Touch version and the date beside each result.

## Get the files

1. GitHub > Actions > Ubuntu Touch > Run workflow, then download `clackpad-ubuntu-touch-arm64-unsigned`. It holds the
   `.click` and `clackpad-maliit-plugin-arm64.tar.gz`. Both are for the 20.04 framework (Qt 5).

## The app

2. Install the click (`clickable install`, or open it on the phone with UT Tweak Tool) and start Clackpad.
3. Type `so teh cat `: it becomes `So the cat `. Backspace straight after a correction puts the typed word back.
4. Glide a few words, hold `e`, slide on the space bar, type fast with two thumbs. Nothing should be lost or doubled.
5. Copy, then paste into another app. Close Clackpad and open it again: the page is still there.
6. Turn the phone, and try it in a window on a tablet: keys fit and the page stays visible.
7. The stock keyboard never comes up over the app.

## The keyboard (writable system image only; an update removes it)

8. Make the system writable, then `sudo tar -C / -xzf clackpad-maliit-plugin-arm64.tar.gz` and restart `maliit-server`.
   If it refuses the plugin, keep its log word for word: that decides whether this route works at all.
9. If it can be chosen as the keyboard, type in the browser and in a chat app: the app is not covered, corrections work,
   Return sends, a password field shows no suggestions, and a number field gets the number pad.

## Before OpenStore

10. The click is named `clackpad.mdhv`. A name cannot be changed once it is published, so confirm it first.
11. The manifest's maintainer (`ubuntu-touch/app/click/manifest.json.in`) needs a contact address, `Name <address>`: the
    one thing OpenStore's own check still reports. The listing also needs a licence. Both are left for the owner.
