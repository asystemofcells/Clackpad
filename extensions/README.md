# Clackpad extensions

Source packages, built `.cpx` files and the catalog index for the first externally installable [Clackpad](https://github.com/mbaliga/Clackpad) extensions. They are **not** part of the app: Clackpad downloads them only when you open Extensions > Browse.

| Extension | Id | Status |
|---|---|---|
| [Fret suggestions (BB-style)](blackberry-style-frets/) | `dev.asystemofcells.frets.bbstyle` | fan-made, non-commercial |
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

## Publishing this folder as `clackpad-extensions`

The default catalog source in the app is `https://raw.githubusercontent.com/mbaliga/clackpad-extensions/main/index.json`, and each index entry points at `.../main/dist/<file>.cpx`. So the contents of this folder become the root of the `clackpad-extensions` repository:

1. Create the empty repository `mbaliga/clackpad-extensions` on GitHub (public).
2. From a Clackpad checkout: copy this folder's contents into a clone of it, then run `CLACKPAD=/path/to/Clackpad ./build.sh --vendor-sdk` so the repository carries its own copy of the validator and packer in `sdk/`.
3. `./build.sh --check` must print OK (it fails if `dist/` or `index.json` is stale).
4. Commit everything, including `dist/*.cpx` and `index.json`, and push to `main`.
5. In Clackpad: Extensions > Browse should now list both. Install from there to confirm the sha256 check passes.

## Releasing a new version

1. Change the extension, bump `version` in its `extension.json` (never reuse a version number with different bytes) and add a line to its `CHANGELOG.md`.
2. If the extension needs a newer Clackpad, raise `minClackpad`.
3. `./build.sh` writes `dist/<id>-<new version>.cpx` and updates `index.json` (hash, version, date). Keep older `.cpx` files in `dist/`.
4. Commit and push. Users get the update from Extensions > Check for updates; nothing is fetched in the background.

Curation rules for new entries are in `docs/EXTENSIONS_CATALOG.md` of the Clackpad repository.
