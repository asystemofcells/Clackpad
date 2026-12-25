# Building extensions for Clackpad

Extensions add Tools Panel tabs, actions, theme packs and keyboard suggestion styling to Clackpad **without any code running inside the keyboard**. An extension is a zip (`.cpx`) of declarative JSON plus optional assets and sandboxed HTML pages. The host renders and executes everything; the extension only chooses *which* host features to use and supplies text templates.

This document is the reference. Everything here is enforced by the app at install time (`ExtensionManifestParser`, `ExtensionPackageReader`) and by the developer tool `clackpad/extensions-sdk/validate.mjs`, which implements the same rules.

- [Concepts](#concepts)
- [Quick start: a hello extension in 10 minutes](#quick-start)
- [Manifest reference](#manifest-reference)
- [Contribution kinds](#contribution-kinds)
- [Actions and templates](#actions-and-templates)
- [Permissions](#permissions)
- [Sandboxed pages and the bridge](#sandboxed-pages-and-the-bridge)
- [Config fields](#config-fields)
- [i18n](#i18n)
- [Packaging, validating, testing](#packaging-validating-testing)
- [Publishing to the catalog](#publishing-to-the-catalog)
- [Versioning and compatibility](#versioning-and-compatibility)
- [Security model: what extensions can not do](#security-model)
- [Legal and IP note for fan-made extensions](#legal-and-ip-note)
- [Worked examples: two installable extensions](#worked-examples)

## Concepts

| Term | Meaning |
|---|---|
| Package | A `.cpx` file: a zip with `extension.json` at its root. At most 5 MB, 200 entries. |
| Manifest | `extension.json`, schema `clackpad-extension/1`. Pure data. |
| Contribution | One thing the extension adds, from a fixed list of host extension points (`theme`, `toolsTab`, `action`, `suggestionSurface`, `settingsPage`). |
| Action | A named host operation (insert text, open a link, save a file...) that buttons run. |
| Permission | A capability the manifest must declare; shown to the user at install and in the detail screen. |
| Page | An `.html` file in the package shown in a sandboxed WebView with a small `window.clackpad` bridge. |

Rules that shape everything:

1. **Declarative first.** No native code, no `.dex`, no JavaScript in the keyboard process. The only code an extension can ship is JavaScript in a sandboxed page, which runs in its own Activity, never in the keyboard.
2. **Installing is not enabling.** Extensions install switched off; the user enables each one. A "Safe mode: disable all" switch turns everything off at once.
3. **Typed text moves only on a tap.** An action receives what the user typed only when the user taps one of its buttons, only if it declares `typed:read`, and never from password, incognito or never-learn fields.
4. **Strict validation.** An unknown key, permission, action type or template variable is an error, not a warning.

## Quick start

**In the browser**: open the web **Extension Studio** (`web-config/extension-studio.html`, linked from Keyboard Studio's header). Pick a starter,
edit the manifest with forms, permissions, options, actions and the Files tab, and watch the **Problems** list and the **Preview** update. When
the list says "Valid" the Export tab gives you the `.cpx`, its sha256 and a ready-made catalog entry. It runs the SDK's own validation
(`clackpad/extensions-sdk/validate-core.mjs`), so it accepts exactly what `node validate.mjs` accepts; "Open .cpx / extension.json" loads an
existing package back for editing. Nothing leaves your machine.

**On the command line**: scaffold a starter with your identity filled in (the id is permanent, so it is checked before anything is copied):

```sh
node clackpad/extensions-sdk/create.mjs hello my-ext --id io.github.you.hello --author "You"   # or: theme
cd my-ext
```

Or copy the starter by hand and change it:

```sh
cp -r clackpad/extensions-sdk/templates/hello my-ext   # or templates/theme for a theme pack
cd my-ext
```

Edit `extension.json`: set `id` (reverse-DNS, lower case, e.g. `io.github.you.hello`), `name`, `author`. The starter declares one action and one Tools Panel tab:

```json
{
  "schema": "clackpad-extension/1",
  "id": "com.example.hello",
  "name": "Hello",
  "version": "1.0.0",
  "author": "Your Name",
  "description": "A starter extension: one Tools Panel tab that types a greeting.",
  "minClackpad": 50,
  "icon": "icon.png",
  "permissions": [],
  "config": [{ "key": "name", "type": "text", "label": "Name to greet", "default": "world" }],
  "contributes": {
    "action": [{ "id": "greet", "type": "insertText", "label": "Say hello", "template": "Hello, {{config.name}}! ({{date}})" }],
    "toolsTab": [{ "id": "main", "title": "Hello", "icon": "Hi",
      "ui": [{ "type": "button", "label": "Say hello", "action": "greet", "primary": true }] }]
  }
}
```

Validate, pack, and install:

```sh
node clackpad/extensions-sdk/validate.mjs my-ext          # prints actionable errors, exit 0 when valid
node clackpad/extensions-sdk/pack.mjs my-ext hello.cpx    # validates, zips, prints size and sha256
```

Copy `hello.cpx` to the phone, then **Clackpad > Extensions > From file**. Check the permission list in the confirmation, tap Install, open the extension's row and switch it on. Open the Tools Panel: a **Hello** tab follows the built-in tabs. Tap *Say hello* in any text field.

## Manifest reference

Top-level keys (any other key is rejected):

| Key | Type | Required | Limits and rules |
|---|---|---|---|
| `schema` | string | yes | exactly `clackpad-extension/1` |
| `id` | string | yes | reverse-DNS, lower case, `[a-z][a-z0-9-]*` segments joined by `.`, at least two segments, max 64 chars. Permanent: it names the install folder and the page origin. |
| `name` | string | yes | 1 to 40 chars |
| `version` | string | yes | semver `MAJOR.MINOR.PATCH` with optional `-prerelease`; no build metadata |
| `author` | string | yes | 1 to 60 chars |
| `description` | string | yes | 1 to 140 chars, one sentence |
| `minClackpad` | integer | yes | a Clackpad `versionCode`; the app refuses a package that needs a newer build |
| `homepage` | string | no | `https://` URL, max 200 |
| `license` | string | no | SPDX-style identifier, max 40 |
| `icon` | string | no | path to a PNG in the package, at most 64 KB, ideally 64x64 |
| `permissions` | string[] | no | max 16, unique; see [Permissions](#permissions) |
| `config` | field[] | no | max 24 across `config` and `settingsPage`; see [Config fields](#config-fields) |
| `contributes` | object | yes | must declare at least one contribution (or config fields) |
| `i18n` | object | no | per-locale `name`/`description` |

Package limits: at most **5 MB** packed, **200** entries, **16 MB** unpacked in total and **5 MB** per entry; entry paths are relative, at most 160 chars, with no `..`, `.`, empty segments, backslashes, `:` or control characters; no symbolic links; no encryption; no Zip64; no case-insensitive duplicates; no entry named or ending (anywhere after the first dot) `.dex .so .apk .jar .class .odex .vdex .aar .oat .art`, and no entry whose bytes start like an ELF, DEX, Java class or nested zip. Every file the manifest points at (icon, theme files, pages) must exist in the package.

## Contribution kinds

### `theme`: a theme pack

```json
"contributes": { "theme": [ { "file": "themes/dusk.json" } ] }
```

Each entry gives exactly one of `file` (path to a `clackpad-theme/1` JSON in the package) or `pack` (the theme inline). Max 4. The pack's format key is `"format": "clackpad-theme/1"` and the file is checked at install by the theme engine's own parser ([THEMING.md](THEMING.md) has the format); a pack the engine would reject refuses the package.

While the extension is enabled each pack is registered with `ThemeRegistry` (owner = the extension id) and appears in **Settings > Appearance > Theme**, where the user selects it like any theme. Disabling, removing or Safe mode unregisters it; if it was the active theme the choice resets to Default. The keyboard learns of it through the same snapshot file as every other contribution. An extension cannot take a built-in theme id or another owner's. Starter: `clackpad/extensions-sdk/templates/theme`.

### `toolsTab`: a Tools Panel tab

```json
"toolsTab": [{
  "id": "main", "title": "Obsidian", "icon": "Ob",
  "ui": [
    { "type": "text", "text": "Send to Obsidian", "style": "title" },
    { "type": "field", "config": "vault", "label": "Vault" },
    { "type": "button", "label": "Send as note", "action": "send", "primary": true },
    { "type": "row", "children": [
      { "type": "button", "label": "Save", "action": "save" },
      { "type": "button", "label": "Copy", "action": "copy", "params": { "title": "Clip" } } ] },
    { "type": "list", "items": [ { "label": "Daily note", "action": "daily" } ] },
    { "type": "divider" }
  ]
}]
```

Max 4 tabs per extension. `title` max 14 chars (it is the nav label), `icon` max 4 characters (a text glyph; the nav draws it like the built-in "GIF" and "Tt" marks). Tabs appear in the Tools Panel nav **after the built-in tabs**, on every nav layout.

UI elements (max 60 per tab, nesting at most 3):

| `type` | Fields | Notes |
|---|---|---|
| `text` | `text` (400), `style`: `title`/`body`/`caption` | |
| `button` | `label` (40), `action`, `params`, `primary` | runs the named action |
| `row` | `children`: 1 to 3 buttons | buttons side by side |
| `list` | `items`: 1 to 24 of `{label (60), action, params}` | each row is a 48 dp tap target |
| `field` | `config` (a config key), `label`, optional `empty` (40) | shows the option's current value (a `folder` option shows its folder name); `empty` replaces "label: not set" while it is empty, e.g. "Not connected"; tap opens the extension's page in Settings (a tab cannot host a text field, since the panel *is* the keyboard) |
| `divider` | | |

`params` is up to 8 `{key: string}` pairs (value max 200), exposed to the action as `{{param.key}}`. Every `action` must name an action declared in the same manifest. All targets are at least 44 dp.

If an extension declares actions with `"quick": true` and **no** `toolsTab`, the host generates a tab named after the extension holding one button per quick action.

### `action`: a named operation

See [Actions and templates](#actions-and-templates). Actions are usable from `toolsTab` buttons and lists, from sandboxed pages (`clackpad.runAction`), and as quick buttons. (A selection-context surface is reserved; the registry exposes `actions()` for it.)

### `suggestionSurface`: styling for the frets

```json
"suggestionSurface": [{
  "surface": "frets", "fontSize": 12, "colorRole": "accent", "maxCandidates": 3,
  "placement": [0, 1, 2], "gesture": "tap", "showOnLandscape": true, "acceptSource": "host"
}]
```

Configures the keyboard's built-in **frets** suggestion surface (the silver bars between key rows). **The keyboard supplies the candidates**; the extension only styles the surface. Requires the `suggestions:surface` permission.

| Field | Values | Default |
|---|---|---|
| `surface` | `frets` (the only one) | required |
| `fontSize` | integer 8 to 18 (sp) | 12 |
| `colorRole` | `text`, `accent`, `dim` | `text` |
| `maxCandidates` | 1 to 5 | 3 |
| `placement` | fret numbers 0, 1, 2 (top to bottom), unique | `[0,1,2]` |
| `gesture` | `tap`, `flick-up`, `both` | `tap` |
| `showOnLandscape` | boolean | `true` |
| `acceptSource` | `host` only | `host` |
| `layout` | `above-next-letter` (each word over the key it would type next, falling back to an even spread), `even` (spread over the chosen frets) | `above-next-letter` |
| `look` | `plate` (each word on a raised plate on the bar), `text` (the classic plain-text look: no plate, no border, the word hangs on the fret line) | `plate` |
| `keepStrip` | boolean: keep the built-in suggestion strip; `false` lets the frets replace it (the strip's chips give way while the frets show the words) | `true` |
| `replaceStrip` | alias of `keepStrip` with the opposite sense (`replaceStrip: true` = `keepStrip: false`). Say either; if both are present they must be opposite or the manifest is rejected | `false` |
| `fromConfig` | `{surface field: config key}`: the user's option overrides the declared value. Bindable: `fontSize`, `maxCandidates` (number options), `colorRole`, `gesture`, `layout`, `look` (choice options whose values are the field's values), `keepStrip`, `showOnLandscape` (toggles) | none |

The host reads the effective values with `SuggestionSurfaceSpec.resolved(config)`; a stored value that does not fit falls back to the declared one.

How the host draws it (the extension supplies only the table above): up to `maxCandidates` of the words the strip already holds (the typed word excluded) sit on the fret above the key of the letter that follows the typed prefix (typed `th`, candidate `that` -> over `A`; with `layout: "even"` every word skips this step and goes straight to the widest free stretch of the chosen frets), one short word per bar segment, as a raised plate on the bar (`look: "plate"`) or, with `look: "text"`, as plain medium-weight text in the board's legend colour (or the `colorRole`) with a faint halo, no plate and no border, its baseline on the fret line over the key, sized at about 60% of the key legend (11 to 16 sp; `fontSize` is not used in this look); a taken spot slides the word along its bar, then to the widest free stretch, then truncates with an ellipsis (min 44 dp wide), and anything that fits nowhere is dropped. `gesture` `tap` inserts on a tap of the plate; `flick-up` inserts when a flick up starts on the key row under the word (that key does not type); `both` allows either. Insertion goes through the exact path of a strip tap (autocorrect, space, learning, privacy). Nothing shows in password, incognito or never-learn fields, with Safe mode, on the Katli board, or while a chip owns the strip. Skins without visible frets get the same plate on a thin neutral backing; each word is a TalkBack node ("Suggestion: word"). The tap zone is the bar plus at most 14 dp (7 above and 7 below; in the text look the zone also reaches up over the word, at most 14 dp above the bar): that strip of key edge beside a word is the price of the thin bar; every other key tap is unaffected. With no such extension enabled none of this code runs.

### `settingsPage`: option fields

```json
"settingsPage": { "title": "Options", "fields": [ { "key": "tone", "type": "toggle", "label": "Warm tone", "default": true } ] }
```

Same field objects as the top-level `config`; both lists are merged. The host renders them in the extension's detail screen.

## Actions and templates

Common keys: `id` (unique, `[a-z][A-Za-z0-9_-]{0,31}`), `type`, optional `label` (40), optional `quick` (boolean).

| `type` | Extra keys | What the host does | Needs |
|---|---|---|---|
| `insertText` | `template` | types the expanded text into the focused field | variables' permissions |
| `openUri` | `uriTemplate` | opens a link with `ACTION_VIEW` | `uri:<scheme>` |
| `saveToFolder` | `folder` (a `folder` config key), `fileName` (template, default `{{title}}.md`), `template`, `mode` `create` or `append`, or instead of `mode` `appendWhen` `{"config": key, "in": [values]}` (append while that choice option holds one of the values, else create) | writes a text file into the folder the user granted | `folder:write` |
| `share` | `template`, `subject` | system share sheet (`ACTION_SEND`, text/plain) | variables' permissions |
| `copyToClipboard` | `template` | puts the expanded text on the clipboard | `clipboard` |
| `launchExtensionPage` | `page` (an `.html` in the package) | opens the sandboxed page | none |
| `openSettings` | none | opens this extension's own screen in Clackpad Settings (its options and permissions), e.g. a "Connect" button | none |

`openUri` schemes are limited to `obsidian`, `logseq`, `https`, `mailto`, `geo`; the template must start with the scheme as literal text (never a variable), and the matching `uri:<scheme>` permission must be declared.

### Template variables

| Variable | Value | Needs |
|---|---|---|
| `{{typed}}` | the selection if there is one, else the whole field text, read when the user taps | `typed:read` |
| `{{selection}}` | the selected text only | `typed:read` |
| `{{clipboard}}` | the clipboard text at tap time | `clipboard` |
| `{{title}}` | `param.title` if given, else the first line of the typed text (60 chars, `#` stripped), else `Note <date time>` | none |
| `{{date}}` `{{time}}` `{{datetime}}` | `2026-01-31`, `14:05`, `2026-01-31 14:05` (device time zone) | none |
| `{{config.key}}` | the option's current value (a `folder` option expands to empty) | none |
| `{{param.key}}` | a parameter passed by the button or page, else empty | none |

### Sections and option templates

- **Sections** show text depending on an option, decided before any value is inserted (so typed text can never open or close one): `{{#config.key}}..{{/config.key}}` when a toggle is on or a text option is non-empty, `{{#config.key=value}}..{{/config.key=value}}` when a choice equals `value`, `{{^config.key}}..{{/config.key}}` for the opposite. They nest and work in every template, including `fileName` and `uriTemplate`.
- **Option templates**: a `text` option with `"template": true` holds a small template (only `{{title}}`, `{{date}}`, `{{time}}`, `{{datetime}}`, `{{param.x}}`) that is expanded one level wherever `{{config.key}}` uses it, so the user can choose a file-name pattern. It can never reach typed text, the clipboard or other options; invalid values are refused when saved.
- A long file name keeps its extension, and `[ ] # ^` are replaced like other reserved characters (a vault's links cannot contain them). `{{title}}` also falls back to the first line of the clipboard when only `{{clipboard}}` is used.

A template that uses a variable without the matching permission is **rejected at install**. If the text is empty (`{{typed}}` with nothing typed) the action refuses rather than sending a blank note. An action that uses `{{selection}}` and not `{{typed}}` refuses when nothing is selected, and an `insertText` whose result is empty types nothing. Text typed by `insertText` replaces the selection; `{{selection}}` and `{{typed}}` are trimmed, and the trimmed spaces are put back around the result.

### Escaping rules

- **One pass, no recursion.** A value is inserted verbatim and never scanned again: a clipboard that contains `{{typed}}` stays that literal text.
- **By context.** In `uriTemplate` every value is percent-encoded as UTF-8 (everything except `A-Z a-z 0-9 - _ . ~`), so typed `&`, `#` or `=` cannot add or break parameters. In `fileName` every value has `/ \ : * ? " < > |` and control characters replaced by spaces, whitespace collapsed, leading dots removed, 80 chars max. In every other template values are verbatim. Literal text written by the author is never altered.
- **Limits.** Template 4000 chars; expanded text 100,000 chars; expanded URI 8,000 chars (longer is refused). An expanded URI is re-checked: its scheme must still be on the allowlist and permitted.
- Single `{` and `}` are literal; `{{` and `}}` must form a valid `{{variable}}`.

### Example: "Send to Obsidian" (two ways)

```json
"permissions": ["typed:read", "uri:obsidian", "folder:write"],
"config": [
  { "key": "vault", "type": "text", "label": "Vault name", "default": "Main" },
  { "key": "dir", "type": "folder", "label": "Vault folder" }
],
"contributes": { "action": [
  { "id": "open", "type": "openUri", "label": "Open in Obsidian",
    "uriTemplate": "obsidian://new?vault={{config.vault}}&name={{title}}&content={{typed}}" },
  { "id": "sync", "type": "saveToFolder", "label": "Save into vault", "folder": "dir",
    "fileName": "Clackpad {{date}}.md", "mode": "append", "template": "## {{time}}\n\n{{typed}}\n" }
] }
```

`saveToFolder` is how a note syncs to a vault with no Obsidian plugin: the user picks the vault folder once in the extension's options (the system folder picker); Obsidian Sync or any sync tool does the rest.

## Permissions

| Permission | Grants | What the user sees |
|---|---|---|
| `typed:read` | `{{typed}}`/`{{selection}}` in templates | "Reads the text you just typed, when you tap its button" (amber) |
| `clipboard` | `{{clipboard}}`, `copyToClipboard`, `clipboard.read/write` in pages | "Reads or writes the clipboard, when you tap" (amber) |
| `notes:write` | `clackpad.notes.create` in pages | "Creates notes in Notes" |
| `folder:write` | `saveToFolder` into a user-chosen folder | "Writes files to a folder you choose" |
| `uri:<scheme>` | `openUri` with that scheme (`obsidian`, `logseq`, `https`, `mailto`, `geo`) | "Opens obsidian: links in other apps" (amber) |
| `net:<host>` | `clackpad.net.fetch` from sandboxed pages to exactly that host | "Connects to api.example.com (pages only)" (amber) |
| `suggestions:surface` | a `suggestionSurface` contribution | "Shows suggestions on the fret bars" |

Any other string is rejected. `net:` takes a plain lower-case host (no wildcard, port or path), at most 8. The list is shown at install and again in the detail screen, and an update that asks for a permission the installed version did not have is installed **switched off**.

**Privacy gate.** In password, incognito, "force incognito" and never-learn fields the host reads nothing and refuses every action that uses `{{typed}}`, `{{selection}}` or `{{clipboard}}` (the same `JotCapture.blocked` rule Jot and Analytics use). Actions that use none of them still run.

## Sandboxed pages and the bridge

A page is an `.html` file in the package opened by a `launchExtensionPage` action in a WebView Activity of the app:

- JavaScript on; file and content access **off**; no storage, no geolocation, no popups, safe browsing on.
- Served from the fake origin `https://ext-<id>.clackpad.local/`. Every request is answered from the package; **any other host, scheme or port gets 403**, so a page has no network of its own.
- A strict CSP on every response: `default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'none'; frame-src 'none'; form-action 'none'; base-uri 'none'`. **Inline `<script>` is blocked: put code in a `.js` file.** Served types: html, js, css, json, txt, png, jpg, gif, webp, svg, woff2. `extension.json` is never served.
- The host injects `<script src="/__clackpad__/bridge.js">` into your HTML, defining `window.clackpad`. Every method returns a Promise.

| Method | Needs | Notes |
|---|---|---|
| `clackpad.getConfig()` | | resolves to `{key: value}` of the extension's options |
| `clackpad.setConfig(key, value)` | | validated against the field; resolves `true`/`false`. `folder` options cannot be set by pages |
| `clackpad.runAction(name, params)` | a tap | runs a declared action with **no typed text** (`{{typed}}` is empty, so such actions refuse); `params` become `{{param.x}}` |
| `clackpad.toast(text)` | | a short system toast |
| `clackpad.notes.create({title, body})` | `notes:write`, a tap | creates a note |
| `clackpad.clipboard.read()` / `.write(text)` | `clipboard`, a tap | |
| `clackpad.net.fetch(url)` | `net:<host>`, a tap | `https` GET through the host's one audited client; the host must be declared; redirects must stay on declared hosts; 1 MB cap; resolves `{status, text}`; audited |

"A tap" means a touch inside the page in the last 1.5 seconds; calls without one reject with `needs a tap`. A page can never read what is typed in any field, other extensions, files or the keyboard. An extension whose page crashes the renderer or throws repeatedly is switched off.

## Config fields

```json
{ "key": "size", "type": "number", "label": "Size", "default": 3, "min": 1, "max": 5 }
```

`key` `[a-z][A-Za-z0-9_]{0,31}`, `label` max 40. Values are stored per extension (`ext.<id>.<key>`), validated on every write, and available as `{{config.key}}`.

| `type` | Extra | Stored value |
|---|---|---|
| `toggle` | `default` true/false | `"true"`/`"false"` |
| `choice` | `options`: 1 to 24 of `{value, label}`; `default` one of them | the option's `value` |
| `text` | `default`, `maxLength` 1 to 500 (default 200) | text |
| `number` | `default`, `min`, `max` | decimal string |
| `color` | `default` `#RRGGBB` | `#RRGGBB` |
| `folder` | no default | a persisted folder grant (system picker); released on change and on uninstall |

## i18n

```json
"i18n": { "es": { "name": "Hola", "description": "..." }, "pt-BR": { "name": "Olá" } }
```

Locale tags `ll` or `ll-RR`. The host shows the best match for the interface language (`pt-BR`, then `pt`), else the top-level values. Only `name` and `description` are localised; tab titles and labels are plain strings.

## Packaging, validating, testing

```sh
node clackpad/extensions-sdk/validate.mjs my-ext            # a folder
node clackpad/extensions-sdk/validate.mjs my.cpx --json     # a package, machine-readable
node clackpad/extensions-sdk/validate.mjs my-ext --host-version 50
node clackpad/extensions-sdk/pack.mjs my-ext my.cpx         # validate, zip, print sha256
```

Without the tool: `cd my-ext && zip -r -X ../my.cpx . -x '.*'` (`extension.json` must be at the root of the zip, not inside a folder) and `sha256sum my.cpx`. The Node tools need Node 18+ and no packages. `schemas/extension.schema.json` gives editors completion; it cannot express cross-field rules, so the validator is authoritative.

**Test locally by sideloading**: copy the `.cpx` to the phone, Clackpad > Extensions > From file. Sideloaded packages show a stronger warning and the `sideloaded` chip. Reinstalling the same `id` replaces it in place (and keeps it enabled if you asked for no new permissions). Use Remove to start clean. If it misbehaves, "Safe mode: disable all" turns every extension off without uninstalling.

## Publishing to the catalog

Review rules for what a maintainer checks (and what to check in your own package first) are in [EXTENSIONS_REVIEW.md](EXTENSIONS_REVIEW.md).

The catalog is a static `index.json` (schema `clackpad-catalog/1`, see [EXTENSIONS_CATALOG.md](EXTENSIONS_CATALOG.md)). The default source is `https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/index.json`; users can point Clackpad at another URL under Extensions > Source.

1. Host your `.cpx` at a stable `https` URL (a GitHub release asset works).
2. `sha256sum my.cpx` (or the hash `pack.mjs` printed).
3. Open a pull request to the catalog repository adding your entry:

```json
{ "id": "com.example.hello", "name": "Hello", "version": "1.0.0", "author": "You",
  "description": "A starter extension.", "permissions": [],
  "package": "https://github.com/you/hello/releases/download/v1.0.0/hello-1.0.0.cpx",
  "sha256": "<64 hex chars>", "homepage": "https://github.com/you/hello",
  "status": "fan-made", "noncommercial": true }
```

4. A maintainer checks the manifest, permissions, licence and IP note (see the curation policy) and merges. Updates are a new PR with a higher `version` and a new `sha256`.

The app verifies the download against `sha256` **before unpacking**, then checks the package's `id`, `version` and permissions against the entry; a package that asks for more than its entry lists is refused. `status` is the catalog's claim (`official`, `community`, `fan-made`); `official` is only believed from the default source.

## Versioning and compatibility

- `version` is semver; the catalog offers an update only when the catalog's version is higher than the installed one. Updates are manual (Extensions > Check for updates); nothing is fetched in the background.
- `minClackpad` is a Clackpad `versionCode`. Raise it when you use something newer. Catalog entries and packages that need a newer build are skipped or refused with a clear message.
- The manifest `schema` is `clackpad-extension/1`. Additive host changes keep `/1`; anything that changes the meaning of an existing key becomes `/2` and is never read by older apps. New permissions are new strings: an old app rejects a manifest that uses one, which is why you set `minClackpad`.
- Keep the `id` forever; changing it is a different extension.

### `minClackpad` policy

- **Set it to the oldest build that has everything you use**, not to "whatever is current". It is a `versionCode` (a plain integer), and
  the app and the catalog both hide or refuse a package that needs more than the installed build, so a number that is too high locks out
  people who could have run it, and one that is too low makes the install fail on a feature the old build lacks.
- Raise it when you start using a contribution kind, a config type, a template variable, a permission or a `suggestionSurface` option
  that was added after your current floor. `validate.mjs --host-version N` checks your package against build `N` before you ship, and
  the Extension Studio's "Host version" box does the same live.
- Raising it is a **new version** of your extension (never change the bytes of a published version). Keep the older `.cpx` published:
  users on an older build keep the older version.

### Version numbers

`MAJOR.MINOR.PATCH`. Patch for fixes that change no behaviour, minor for new buttons, options or tabs, major when an option's meaning changes or one is
removed (settings are stored per extension and survive updates, so renaming a config `key` orphans the user's saved value). A new
permission is always at least a minor bump: the update installs switched off until the user accepts it.

## Security model

What the host guarantees, and what an extension can **not** do:

- Run native or Dalvik code, or any code in the keyboard (IME) process. Packages containing such files are refused by name and by content.
- Read what you type, except the text handed to an action on your tap, with `typed:read`, outside private fields.
- Read other apps, other extensions, files outside its package, your clipboard without a tap and `clipboard`, or any field's text from a page.
- Reach the network from the keyboard, a tab or an action. Only sandboxed pages, only to declared `net:` hosts, only on a tap, 1 MB, audited. The host itself fetches the catalog and packages only when you open Browse, check for updates or paste a link.
- Open arbitrary links: only the five allowlisted schemes, only when declared; `intent:`, `file:`, `content:`, `javascript:` are never opened.
- Write anywhere but the single folder you picked for it.
- Install or enable itself, request a permission after install, or keep running in the background (it has nothing to run in).
- Grow unnoticed: updates that add permissions install switched off; an extension that errors five times in a row is switched off with a reason shown.

Uninstalling deletes its files and every `ext.<id>.*` setting and releases its folder grants.

## Legal and IP note

Clackpad does not ship third-party keyboard layouts, logos, fonts or sounds, and extensions must not either.

- **Do not bundle** trademarks, logos, icon sets, fonts, dictionaries or other assets you do not have the right to redistribute. Describe compatibility in words ("works with Obsidian vaults"), not with someone else's logo or name in your own name or icon.
- Name and icon must not suggest the extension is made or endorsed by a company you are not.
- List your `license` in the manifest and ship the licence text of anything you include.
- **Fan-made, non-commercial**: an extension that imitates the behaviour of a third-party product, or draws on another community's work, belongs in the catalog as `"status": "fan-made", "noncommercial": true`, is distributed free, and says so in its description. The catalog shows a `fan-made` chip and `non-commercial` label, and the app never bundles it.
- Catalog maintainers may refuse or remove an entry that bundles third-party assets or misuses a name; the app also lets users install from anywhere, at their own risk, with a stronger warning.

## Worked examples

Two real extensions live in the repository's `extensions/` folder. They are **not** bundled in the app: they are built to `.cpx`, listed in `extensions/index.json` and meant to be published in the separate `clackpad-extensions` repository. `extensions/build.sh` validates, packs deterministically and regenerates the index; `ExampleExtensionsTest` installs the committed packages and checks what they do.

### Example 1: Raised frets (`extensions/raised-frets`)

A pure-configuration extension: no action, no tab, no page. It exists to show how an extension **styles** a host surface without ever seeing text.

- `permissions: ["suggestions:surface"]`: the only permission, and the only thing the user is told at install.
- `contributes.suggestionSurface` declares the defaults for the `frets` surface. The keyboard supplies the candidates (`acceptSource: "host"`); the extension chooses how many (1 to 5), how they are accepted (tap, flick up, both), where they sit (`layout`: above the likely next letter, or evenly), whether the old strip stays (`keepStrip`), font size, colour role and landscape.
- `contributes.settingsPage` declares seven option fields, and `fromConfig` ties each surface field to the option that drives it. That is why the extension needs no code: the host resolves `maxCandidates` from the `count` option, `layout` from `placement`, and so on, and a value that does not fit falls back to the declared default.
- Legal hygiene, as the legal note above asks: the description says "inspired by classic physical-keyboard phones", the `NOTICE.md` states the project is independent, unofficial and non-commercial, trademarks belong to their owners, the icon is drawn from scratch (`extensions/tools/make-icons.sh`), and the catalog entry is `fan-made` + `noncommercial`.

### Example 2: Send to Obsidian (`extensions/send-to-obsidian`)

The most capable declarative extension: options, four actions and a Tools Panel tab, still with no code.

- **Permissions, each used by something visible**: `typed:read` (Send typed text), `clipboard` (Send clipboard), `folder:write` (the vault folder), `uri:obsidian` (Open vault).
- **How a note reaches the vault**: the `dir` option is a `folder` field. The user picks the vault folder once with the system tree picker; `saveToFolder` writes `.md` files into it, and Obsidian (and its sync) simply sees new files. No plugin, no network. `obsidian://new` would also work, but needs the text in the link; `obsidian://open` is used only by *Open vault*.
- **Three modes with one action**: `mode` is a `choice` option (`new`, `daily`, `one`). `appendWhen` makes the action append for `daily` and `one` and create otherwise. `fileName` picks the right name option with `{{#config.mode=...}}` sections; the name options are `"template": true` so the user can type `{{date}} {{title}}`. A new note never overwrites (`name (2).md`); an append adds a blank line, then a `## HH:mm` heading and the text.
- **Optional frontmatter**: a `{{#config.frontmatter}}` section wraps the `---` block (only for new notes); a nested `{{#config.tags}}` section drops the `tags:` line when the option is empty.
- **Privacy**: both send actions use `{{typed}}` / `{{clipboard}}`, so the privacy gate refuses them in password, incognito and never-learn fields. *Open vault* uses neither and works everywhere. Text is read only when the user taps.
- **The tab**: a `field` bound to the `dir` option is the status row (`Vault: <folder>` or, via `empty`, `Not connected`); buttons run `sendTyped`, `sendClipboard`, `openInObsidian`; `connect` is an `openSettings` action that opens the extension's screen, where the folder picker lives (a tab cannot host a picker, since the panel is the keyboard).
- Not affiliated with Obsidian: the description and `NOTICE.md` say so, the icon is original, and the catalog status is `community`.

Build and check both: `extensions/build.sh` (add `--check` in CI); the tests are `tests/extensions-examples.test.js` and `ExampleExtensionsTest`.
