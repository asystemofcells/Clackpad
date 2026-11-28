# Clackpad extension catalog

The catalog is one static file, `index.json`, schema `clackpad-catalog/1` (`clackpad/extensions-sdk/schemas/catalog.schema.json`). The app fetches it **only when the user opens Extensions > Browse** or taps *Check for updates*, never in the background.

Default source (documented public source; the repository is created and owned by the maintainer):
`https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/index.json`
The user can change it in Extensions > Source (for example to `asystemofcells.dev` later). If it cannot be reached the screen says "Catalog unavailable"; with no network, "Offline".

## Schema

```json
{
  "schema": "clackpad-catalog/1",
  "name": "Clackpad extensions",
  "updated": "2026-11-03",
  "extensions": [
    {
      "id": "com.example.hello",
      "name": "Hello",
      "version": "1.0.0",
      "author": "You",
      "description": "One sentence, 140 characters at most.",
      "permissions": ["typed:read", "uri:obsidian"],
      "package": "https://github.com/you/hello/releases/download/v1.0.0/hello-1.0.0.cpx",
      "sha256": "64 lower-case hex characters",
      "homepage": "https://github.com/you/hello",
      "icon": "https://.../icon.png",
      "status": "fan-made",
      "noncommercial": true,
      "minClackpad": 50
    }
  ]
}
```

| Field | Rule |
|---|---|
| `id`, `name`, `version`, `author`, `description` | same limits as the manifest; must equal the package's own values |
| `permissions` | every permission the package declares (the app refuses a package that asks for more) |
| `package` | `https` URL of the `.cpx`, max 5 MB |
| `sha256` | of the exact `.cpx` bytes; verified before unpacking |
| `status` | `official` (made by the Clackpad maintainer), `community` (independent, reviewed), `fan-made` (tribute or imitation of a third-party product; not affiliated) |
| `noncommercial` | `true` for free fan work; shown as a label |
| `category` | optional, one of `typing`, `writing`, `productivity`, `appearance`, `accessibility`, `developer`; any other value is ignored (the entry stays, with no category). Browse shows a chip per category in use |
| `tags` | optional, at most 5 short strings (1 to 24 characters, no control characters); invalid items are dropped. Searchable and shown in the detail |
| `size` | optional, the package size in bytes (a non-negative integer); shown in the detail. Display only, the download is still capped at 5 MB |
| `icon` | optional `https` URL of a PNG. Fetched only while Extensions > Browse or an entry's detail is on screen, under these rules: the icon's host must **equal the host of the catalog source** (redirects included; no third-party hosts), at most **64 KB**, **PNG** only (checked by its signature), at most **256 x 256 px**. Cached on the device (`cache/ext-icons`, keyed by a hash of the URL) so reopening Browse makes no repeat request. If it fails, a letter placeholder is shown. Screenshots are never fetched |
| `minClackpad` | optional; entries needing a newer build are hidden |

Entries that are malformed, use an unknown permission or status, duplicate an `id`, or need a newer Clackpad are skipped silently (never a crash). At most 500 entries; the file is capped at 1 MB. `official` is shown only when the catalog came from the default source; from any other source it is shown as `community`.

Compute the hash: `sha256sum my.cpx` (Linux), `shasum -a 256 my.cpx` (macOS), or take it from `node pack.mjs`.

## Curation policy

An entry is accepted when all of these hold:

1. **It validates**: `node validate.mjs my.cpx` passes and the entry's `sha256`, `id`, `version`, `permissions` match the package.
2. **Least permission**: each permission is used by something visible in the manifest. `typed:read` and `net:*` need a one-line justification in the PR.
3. **No bundled third-party IP**: no trademarks, logos, fonts, sounds, dictionaries or code the author cannot redistribute; the licence is stated and the licence text ships in the package.
4. **Honest naming**: no use of another company's name or logo as the extension's identity; imitation of a product's behaviour is `fan-made` and `noncommercial`, free, and described as unaffiliated.
5. **No surprises**: the description says what it does; sandboxed pages do what the description says; any `net:` host is the service the description names.
6. **Maintained**: a working homepage or repository and an author who can be contacted.

How a maintainer actually checks each of these, permission by permission, is in [EXTENSIONS_REVIEW.md](EXTENSIONS_REVIEW.md).

Removal: an entry may be removed without notice for malware, misleading naming, bundled third-party assets, or a takedown request from a rights holder. A removed entry stops appearing in Browse; already-installed copies keep working until the user removes them (the app never auto-updates or auto-removes).

Pull-request process: fork the catalog repository, add or change one entry (one extension per PR), keep the list sorted by `id`, run the validator in CI, and describe the change. Updates bump `version` and `sha256`; never re-use a version number with different bytes.
