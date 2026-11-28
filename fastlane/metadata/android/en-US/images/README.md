# images/

Sizes and check commands: `Personal-Tracker/store/ASSET_SPECS.md`.

## Needed, none present yet

- `icon.png` — 512x512, **no alpha**. Clackpad has its own design language (a
  deliberate exception to the house Hyle system, per `CONSTELLATION.md`), so the
  icon should come from the app's own landing-screen identity, not Hyle tokens.
- `featureGraphic.png` — 1024x500, no alpha. The keycap texture at large scale is
  the obvious subject.
- `phoneScreenshots/` — 2 to 8, 1080x1920, no alpha, on a real device:
  1. The split QWERTY over a real text field, mid-sentence.
  2. The prediction fret strip with candidates showing.
  3. Trackpad mode moving a cursor in real text.
  4. The settings or landing screen (its own visual identity is a selling point).

```sh
adb exec-out screencap -p > shot.png
magick shot.png -background black -alpha remove -alpha off phoneScreenshots/01.png
```

Keyboards photograph badly at thumbnail size. Prefer shots that are mostly
keyboard, with just enough of the host app to give it context.
