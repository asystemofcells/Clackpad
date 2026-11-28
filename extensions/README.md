# Clackpad extensions

Source packages, built `.cpx` files and the catalog index for the first externally installable [Clackpad](https://github.com/asystemofcells/Clackpad) extensions. They are **not** part of the app: Clackpad downloads them only when you open Extensions > Browse.

| Extension | Id | Status |
|---|---|---|
| [Raised frets](raised-frets/) | `dev.asystemofcells.frets.raised` | fan-made, non-commercial |
| [Send to Obsidian](send-to-obsidian/) | `dev.asystemofcells.sendto.obsidian` | community, non-commercial |

Both are independent, unofficial projects, not affiliated with any phone maker or with Obsidian (see each `NOTICE.md`). Code is MIT; the icons are original artwork.

## Layout

```
index.json          the catalog (schema clackpad-catalog/1), generated
catalog.json        what goes into the index: status and non-commercial flag per extension
dist/               built packages, <id>-<version>.cpx, committed (the index points at them)
<extension>/        extension.json, icon.png, README.md, LICENSE, NOTICE.md, CHANGELOG.md
tools/build.mjs     validate, pack deterministically, regenerate the index
tools/make-icons.sh redraws both icons with ImageMagick
build.sh            wrapper: ./build.sh, ./build.sh --check, ./build.sh --vendor-sdk
.github/workflows/check.yml   runs ./build.sh --check on every pull request (the catalog repo's CI)
```

## Where this is published

The published copy lives in the website repository, [`mbaliga/asystemofcells`](https://github.com/mbaliga/asystemofcells), under `extensions/<app>/` (one folder per app; this one is `extensions/clackpad/`). The app's default catalog source is `https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/index.json` and each index entry points at `.../extensions/clackpad/dist/<file>.cpx`. There is no separate catalog repository.

This folder is the tested mirror: the Clackpad test suite installs the real `dist/*.cpx` from here. To publish a change, copy the extension folders, `catalog.json`, `dist/` and `index.json` into `extensions/clackpad/` of the website repo, run `node extensions/tools/build.mjs clackpad --check` there (it must print OK), and open a pull request.

## Releasing a new version

1. Change the extension, bump `version` in its `extension.json` (never reuse a version number with different bytes) and add a line to its `CHANGELOG.md`.
2. If the extension needs a newer Clackpad, raise `minClackpad`.
3. `./build.sh` writes `dist/<id>-<new version>.cpx` and updates `index.json` (hash, version, date). Keep older `.cpx` files in `dist/`.
4. Commit and push. Users get the update from Extensions > Check for updates; nothing is fetched in the background.

Curation rules for new entries are in `docs/EXTENSIONS_CATALOG.md` of the Clackpad repository.
