# Default GIFs

Clackpad ships 16 starter GIFs. On first run they are copied into the app's
private `filesDir/gifs/` folder, where they are ordinary **My GIFs**: the
keyboard's GIF tab lists them, tapping one inserts it (`image/gif` through the
FileProvider, exactly as for an imported GIF), and **Settings > GIFs and
Stickers** shows them in the grid with the usual × delete button. Favourites
(keyed by file name), the user's own imports and the optional Tenor results are
untouched.

Code: `DefaultGifs.kt` (pure planner + thin I/O shell, modelled on
`DefaultStickers.kt`). Assets: `clackpad/app/src/main/assets/default_gifs/`
(the 16 `.gif` files and `manifest.json`). Tests: `DefaultGifsTest`,
`DefaultGifsSeedTest`, `DefaultGifsFirstRunTest`,
`DeviceParityDefaultGifsRenderTest`.

## What is bundled, and where it comes from

**Provenance.** These GIFs were supplied by the project owner. They are
third-party copyrighted clips and memes (cartoons, film stills, webcomic
panels, viral videos). The rights belong to their respective owners; Clackpad
does not own them and nothing in this repository grants a licence to them.
**Shipping them in a distributed or Play Store build is a licensing risk that
the owner must decide on**, not something this code or this document settles.
If in doubt, remove them (below) before a public release.

The "apparent source" column is the implementer's best reading of what the
pictures themselves show (captions, watermarks, art style), and nothing more.
The uploaded files carried hash-style names, so there were no owner-supplied
file names, captions or notes to go on. The column is **unverified** (not
checked against any rights-holder or catalogue) and is there for the owner to
correct; treat every entry as "apparent", not as attribution. The one place a
franchise name does not come from the picture is the `family guy` search keyword
on clip 06, which came from the implementation brief; nothing in the clip itself
confirms it.

| # | Asset (`default_gifs/`) | Seeded as | Title (manifest) | Format | Apparent source |
|---|---|---|---|---|---|
| 01 | `01-tom-and-cat-ring.gif` | `default_tom-and-cat-ring.gif` | Tom & the cat — the ring | animated, 12 frames, 216x157 | Apparent *Tom and Jerry* cartoon frame (Tom and a white cat) |
| 02 | `02-hamster-your-meme.gif` | `default_hamster-your-meme.gif` | Hamster — your meme here | animated, 47 frames, 320x320 | Apparent viral hamster clip with a "YOUR MEME" caption overlay; origin unknown |
| 03 | `03-spongebob-toothbrush.gif` | `default_spongebob-toothbrush.gif` | SpongeBob brushing | animated, 65 frames, 320x177 | Apparent *SpongeBob SquarePants* |
| 04 | `04-dark-room-red-glow.gif` | `default_dark-room-red-glow.gif` | Dark room, red glow | animated, 45 frames, 320x179 | Dark corridor in which a red blade ignites; resembles a *Star Wars* film scene, origin not confirmed |
| 05 | `05-simpsons-thats-the-joke.gif` | `default_simpsons-thats-the-joke.gif` | That's the joke | still, 640x359 | Apparent *The Simpsons* (stand-up comedian at a microphone, "That's the joke") |
| 06 | `06-ostrich-ahaha.gif` | `default_ostrich-ahaha.gif` | Ostrich laughing | animated, 9 frames, 216x161 | Apparent animated TV clip of an ostrich captioned "Ahahaa!"; the implementation brief suggested *Family Guy*, which nothing visible in the clip confirms |
| 07 | `07-homer-brain-monkey.gif` | `default_homer-brain-monkey.gif` | Homer's brain monkey | animated, 28 frames, 320x179 | Apparent *The Simpsons* (Homer's brain as a cymbal-clapping monkey; carries an imgflip.com watermark) |
| 08 | `08-this-is-fine-dog.gif` | `default_this-is-fine-dog.gif` | This is fine | animated, 33 frames, 320x177 | Apparent "This is fine" dog-in-a-burning-room webcomic panel (*Gunshow*, K.C. Green) |
| 09 | `09-beaver-dam.gif` | `default_beaver-dam.gif` | Dam! | animated, 14 frames, 108x108 | Apparent sticker-style animation of a beaver and a boot; origin unknown |
| 10 | `10-technically-correct.gif` | `default_technically-correct.gif` | Technically correct | still, 720x527 | Apparent *Futurama* ("You are technically correct... the best kind of correct") |
| 11 | `11-nibbling-cage-bars.gif` | `default_nibbling-cage-bars.gif` | Nibbling the bars | animated, 12 frames, 108x103 | Apparent real footage of a guinea pig chewing cage bars; origin unknown |
| 12 | `12-anakin-padme-looks.gif` | `default_anakin-padme-looks.gif` | Anakin and Padmé | animated, 64 frames, 108x108 | Apparent *Star Wars* film footage (Anakin Skywalker) |
| 13 | `13-okay-this-is-crazy.gif` | `default_okay-this-is-crazy.gif` | Okay, this is crazy | animated, 17 frames, 216x144 | Apparent *Animal Crossing* clip with the subtitle "Okay, this is Crazy." |
| 14 | `14-viva-la-resolution.gif` | `default_viva-la-resolution.gif` | Viva la resolution | still, 640x595 | Apparent pixelated red portrait captioned "VIVA LA RESOLUTION" (a pun on a revolutionary poster); origin unknown |
| 15 | `15-please-sir-some-less.gif` | `default_please-sir-some-less.gif` | Please sir, may I have some less | still, 720x441 | Apparent *Oliver Twist* film still turned into a "Please sir, may I have some less" meme |
| 16 | `16-first-of-all-yikes.gif` | `default_first-of-all-yikes.gif` | First of all, yikes | still, 720x639 | Apparent red-devil meme image captioned "First of all, yikes." |

**What was changed from what the owner sent.** Eleven files (01-04, 06-09,
11-13) are the owner's original animated GIFs, byte for byte (their sha256
values are pinned in `DefaultGifsTest`). The other five (05, 10, 14, 15, 16)
were static WebP images; they were converted to single-frame GIFs (longest side
at most 720 px, 256 colours) so that every default behaves like every other GIF
in the tab, the insert path and the `image/gif` MIME check. Nothing was resized
or recompressed after that, and none of the files is re-encoded at build time.

Total size: 9,034,501 bytes (about 8.6 MiB).

## Seeding policy

`DefaultGifs.seedIfNeeded(context, prefs, gifsDir)` is the one function;
everything else calls it.

* **Additive only.** A default is written as `default_<slug>.gif` (the manifest
  file name without its `NN-` prefix, so re-numbering never renames a file, and
  favourites, which are keyed by file name, stay valid forever). Nothing that
  is not one of those names is ever read, renamed or deleted; the user's
  `gif_*.gif` imports and `online_*.gif` inserts are never touched; an existing
  file with a default's name is never overwritten. The only deletions are this
  code's own leftover `<default name>.seeding.tmp` scratch files.
* **Versioned; a deleted default stays deleted.** `SEED_VERSION` (currently 1)
  is stored in the `default_gifs_seed_version` pref once a seed has fully
  completed. A manifest entry is only ever copied when its `since` is greater
  than the stored version, so deleting a default is permanent: it is not
  re-added by a later start, nor by a stored version that is current while the
  file is missing. A future bump adds new GIFs as new entries with
  `since = SEED_VERSION + 1` and raises `SEED_VERSION`; existing installs
  receive exactly those. A fresh install receives everything. (While the version
  is not yet stored, i.e. after a partly failed first seed, Settings records
  each default the user deletes in `default_gifs_deleted`, and the retry skips
  those too.)
* **Restore Defaults.** Settings > Restore Defaults clears every preference,
  including the two above, so the next start copies back whichever default
  GIFs are missing. It never touches a user's own GIFs or overwrites a file.
* **Never half-written.** Each file is copied to `<name>.seeding.tmp` in the
  same folder (the GIF list only shows `.gif`), fsynced, stamped with its
  modification time, then renamed into place; a failed copy (disk full, killed
  stream, 0 bytes) deletes its temp file, so a truncated `.gif` cannot exist.
  The version is recorded only if every wanted file landed; otherwise the next
  process start retries just the missing files. Within one process a folder
  that failed is not retried again, so a full disk is not hammered on every tab
  open.
* **Order.** The GIF list is sorted by modification time, newest first. A
  seeded file's mtime is `2015-01-01T00:00:00Z` minus one second per manifest
  position, not "now": the user's own GIFs (real, recent mtimes) always list
  above the defaults, and the defaults list in manifest order, 01 first.
  (If a filesystem refuses `setLastModified`, the default would take "now" and
  sort above older imports; the seeder logs a warning but still seeds.)
* **Concurrency.** One process-wide lock serialises every seeding run, so the
  service and Settings can both call it at any time and each file is copied
  exactly once.

### Entry points, and why it is background but never half-empty

* `HorizKeebService.onCreate` calls `DefaultGifs.seedInBackground(...)`, next to
  `DefaultStickers.seedIfNeeded`. On first run that starts a worker thread; on
  every later start it is one pref read and no thread.
* `SettingsActivity.onCreate` calls the same, because the user may open Settings
  before the keyboard has ever run.
* Every place that **reads** the list first calls `seedIfNeeded` itself:
  `HorizKeebService.doGifList()` (what the GIF tab calls) and Settings'
  `buildGifsAndStickers`. If the worker is mid-copy they wait on the same lock
  (for as long as the copy still has to run, first open only), so a first
  open never shows the empty "No GIFs yet" state or half a list, and nothing is
  copied twice. The worker runs at normal thread priority on purpose: a UI
  thread that is waiting on it would otherwise be blocked behind a
  background-priority thread.
* Why not synchronously in `onCreate`: the copy is about 9 MB of file I/O (read
  from the APK, written and fsynced 16 times) and the IME's start path must not
  carry that. Measured on the build machine (JVM, Robolectric's asset reader, a
  local disk, fsync included, `DefaultGifsSeedTest`'s "real bundled assets"
  test prints it): **57 ms** for all 16 files (9,034,501 bytes). That is a
  lower bound, not a phone number: no device was available to time it, and
  phone flash with fsync is slower, so the design assumes tens to a few hundred
  milliseconds there and keeps it off the main thread. It happens once per
  install.

## Search and labels

The GIF tab's local filter (the real keyboard's GIF search, `GifTabView
.onQueryChanged`) matches a file's name as before and, **for the default files
only**, also their manifest title and keywords: "fine", "yikes" or "futurama"
find the right clip; several words must all be present ("tom cat"). A file that
is not a default is matched on its name alone, so results for the user's own
GIFs do not change. See `DefaultGifs.searchText` / `matches`.

**Results row titles.** In the keyboard's GIF search row each result is a
thumbnail; until it has decoded (or if it never does) the board used to paint
the raw file name tail-ellipsised into the square cell, which for a default
reads "….gif". For the defaults the tab now supplies a small title cell
(`GifTitleDrawable`, the manifest `title` wrapped over a few lines) through the
board's existing thumbnail channel; the user's own files still get the board's
file-name fallback. Only what is painted changes: the label list pushed to the
board is still the file names, and a tap is resolved by that label, so tap
routing is untouched (`DefaultGifs.displayTitle` is the mapping).

The GIF tab and the Settings grid are drawn without per-cell content
descriptions today, so there is nothing to relabel with the manifest title; no
new accessibility plumbing was added.

## Removing, replacing or adding a default

1. Delete `default_gifs/<NN>-<slug>.gif` and its line in
   `default_gifs/manifest.json`. Keep the other files' numbers as they are
   (the numeric prefix is only an ordering aid; names are derived from the
   slug).
2. Remove its row from the pinned table in `DefaultGifsTest` (the table is the
   record of exactly which files the owner supplied) and from the table above.
3. **Never reuse a slug for different content**: favourites and the "deleted"
   record are keyed by `default_<slug>.gif`. To replace a clip, give the new one
   a new slug.
4. Installs that already have the file keep their copy until the user deletes it
   (the seeder never deletes a default). If a clip must disappear from existing
   devices too, that needs a retire list in `DefaultGifs`, which does not exist
   yet.
5. To add GIFs: put the file in `default_gifs/`, append an entry with
   `"since": SEED_VERSION + 1`, and raise `SEED_VERSION` (a unit test fails if
   they disagree).

## Build and APK

The files sit in `src/main/assets/`, which Gradle packages as-is. Nothing in
`app/build.gradle.kts` (no `noCompress`/`aaptOptions`/`androidResources`, no
packaging excludes, no lint options, `isShrinkResources = false` and
resource shrinking never touches `assets/` anyway) changes how they are
handled. Android's default no-compress list includes `.gif`, so they are stored
uncompressed in the APK: expect the APK to grow by about the size of the files,
roughly 9 MB (GIF is already compressed, so there is nothing for deflate to
save), and `filesDir` to grow by the same amount on first run. No network
access is involved anywhere.

## Backup size

Auto Backup is on by default (the manifest sets none of `allowBackup`,
`dataExtractionRules` or `fullBackupContent`), so `filesDir` counts toward the
roughly 25 MB per-app cloud backup cap. The seeded GIFs add about 9.0 MB
(9,034,501 bytes) to `filesDir/gifs/`, on top of about 12.9 MB (12,920,608
bytes) of default stickers that `DefaultStickers` already seeds into
`filesDir/stickers/`: about 22 MB of re-creatable files before any of the
user's own content, which leaves little headroom (Android stops backing up an
app whose data is over the cap). This is not changed here. Options: (1) exclude
the seeded files with backup rules (`dataExtractionRules` for Android 12+,
`fullBackupContent` for older versions), which match by directory or path, so
the defaults would first need a directory of their own (the GIF list, the insert
path, the FileProvider paths and Settings would then read two folders); (2) keep
them in `noBackupFilesDir`, which is never backed up, with the same two-folder
reads. Either way the seed-version pref must not be restored without the files
(exclude it too, or have the seeder key on file presence), or a restored
install would believe the defaults are already seeded.
