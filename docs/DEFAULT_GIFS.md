# Default GIFs

Clackpad ships **four** starter GIFs, supplied by the project owner (they replace
the 16 meme clips that shipped before; those are gone from the APK). On first run
they are copied into the app's private `filesDir/gifs/` folder, where they are
ordinary **My GIFs**: the keyboard's GIF tab lists them, tapping one inserts it
(`image/gif` through the FileProvider, as for any imported GIF), and **Settings >
GIFs and Stickers** shows them with the usual × delete button. Favourites (keyed by
file name), the user's own imports and the optional Tenor results are untouched.

Code: `DefaultGifs.kt`. Assets: `clackpad/app/src/main/assets/default_gifs/` (the
four `.gif` files and `manifest.json`). Tests: `DefaultGifsTest`, `DefaultGifsSeedTest`,
`DefaultGifsFirstRunTest`, `DeviceParityDefaultGifsRenderTest`.

## What is bundled

| # | Asset | Seeded as | Title | Format |
|---|---|---|---|---|
| 01 | `01-signing-hands.gif` | `default_signing-hands.gif` | Signing | animated, 6 frames, 341x341 |
| 02 | `02-arms-out.gif` | `default_arms-out.gif` | Arms out | animated, 3 frames, 341x341 |
| 03 | `03-cheers-at-the-bar.gif` | `default_cheers-at-the-bar.gif` | Cheers at the bar | animated, 11 frames, 341x341 |
| 04 | `04-scrolling-phone.gif` | `default_scrolling-phone.gif` | Scrolling, thinking | still, 341x341 |

**Provenance and rights.** The owner supplied these as WebP files (three animated,
one still) of themselves and friends. They were converted to GIF with ImageMagick
(`-coalesce -layers OptimizeTransparency -colors 256 -loop 0`, frame delay and size
unchanged) so that every default behaves like every other GIF in the tab, the insert
path and the `image/gif` check. Titles and keywords are descriptive labels written
from the pictures, not captions the owner supplied. The people pictured are
identifiable: shipping them in a public build is the owner's call, and anyone else
shown should have agreed to it. Total size is under 1.2 MB.

## Seeding policy

`DefaultGifs.seedIfNeeded(context, prefs, gifsDir)` is the one function; everything
else calls it.

* **Additive, with one retirement.** A default is written as `default_<slug>.gif`
  (the manifest name without its `NN-` prefix). Nothing that is not one of those
  names is read, renamed or deleted, and an existing file with a default's name is
  never overwritten. The single exception is the retirement of the first set: an
  install that moves from seed version 1 to 2 has the 16 old `default_*.gif` files
  removed, by exactly the names in `DefaultGifs.RETIRED_V1` (`retireLegacy`). The
  user's own `gif_*.gif` and `online_*.gif` files are never touched.
* **Versioned; a deleted default stays deleted.** `SEED_VERSION` (now 2) is stored in
  `default_gifs_seed_version` once a seed has fully completed. An entry is copied
  only when its `since` is greater than the stored version. A fresh install gets the
  four; an install that had version 1 loses the old sixteen and gets the four; an
  install already at 2 changes nothing, so deleting a default is permanent.
* **Restore Defaults** clears every preference, so the next start copies back any
  missing default. It never overwrites a file.
* **Never half-written.** Copy to `<name>.seeding.tmp`, fsync, stamp the mtime, rename
  into place; the version is recorded only if every file landed.
* **Order.** The list sorts by modification time, newest first; a default's mtime is
  2015-01-01 minus one second per manifest position, so the user's own GIFs list
  above the defaults and the defaults read in manifest order.
* Entry points: `HorizKeebService.onCreate` and `SettingsActivity.onCreate` seed in
  the background; every reader (`doGifList`, Settings' grid) calls `seedIfNeeded`
  itself, so a first open is never empty.

## Adding a GIF

Adding is a first-class action now:

* **Keyboard GIF tab:** a fixed, finger-wide **Add GIF** tile (dashed accent outline,
  a plus and the words "Add GIF") sits between the rail and the grid and never
  scrolls away. One tap opens Settings straight into the system file picker
  (`ToolsHost.openGifPicker`, the `pick_gif` extra), and the keyboard panel closes.
  When there are no GIFs at all, tapping the empty state does the same.
* **Settings > GIFs and Stickers:** the "Add a GIF from your device" button remains.
* The picker offers `image/gif` files (up to ~12 MB each); WebP animations are not
  imported.

## Search and labels

For the default files only, the GIF tab's local filter also matches the manifest
title and keywords ("sign", "bar", "phone"); several words must all be present. See
`DefaultGifs.searchText` / `matches`. Results rows show the manifest title for a
default until its thumbnail has decoded.

## Removing, replacing or adding a default

1. Put the file in `default_gifs/`, append an entry to `manifest.json` with
   `"since": SEED_VERSION + 1`, and raise `SEED_VERSION` (a unit test fails if they
   disagree). To drop a shipped default from existing installs, add its seeded name to
   a retire list like `RETIRED_V1`.
2. Never reuse a slug for different content: favourites and the "deleted" record are
   keyed by `default_<slug>.gif`.

## Build, size and backup

The files sit in `src/main/assets/` and are packaged as-is (about 1.1 MB, stored
uncompressed). On the device `filesDir/gifs/` holds the same. With the default
stickers this is far below the ~25 MB Auto Backup cap, which the previous 9 MB set
had pushed toward.
