# Reviewing an extension

For catalog maintainers, and for authors who want to pass review the first time. The catalog's policy is in
[EXTENSIONS_CATALOG.md](EXTENSIONS_CATALOG.md); this is the checklist behind it. **Permissions are the security boundary**
(see the Security model in [EXTENSIONS.md](EXTENSIONS.md) and [SECURITY.md](SECURITY.md)): an extension has no code that runs in
the keyboard, so what it can do is exactly what it declares.

## 1. Mechanical (the machine does it)

- `node clackpad/extensions-sdk/validate.mjs my.cpx` passes. The catalog repository runs `./build.sh --check` on every pull request
  (the workflow ships in `extensions/.github/workflows/check.yml`, so it becomes the repository's own when `extensions/` is published as
  `clackpad-extensions`); a failing check is not reviewed further.
- The entry's `sha256` is the file's hash, and its `id`, `name`, `version`, `author`, `description` and `permissions` equal the
  package's own (the app refuses a mismatch, so a wrong entry is a broken install, not just untidy).
- `version` is higher than the previous entry's, and **no version number is re-used with different bytes**. Older `.cpx` files stay published.
- The `package` URL is `https`, stable (a release asset, not a branch file that changes), and at most 5 MB.
- `minClackpad` follows the policy in EXTENSIONS.md (oldest build that has what is used).

## 2. Permissions (the human does this)

Read the manifest next to the description. For each permission ask: *is there something visible that needs it?*

| Permission | It is justified when | Ask or refuse when |
|---|---|---|
| `typed:read` | an action's template uses `{{typed}}` / `{{selection}}` and the description says it sends or saves typed text | nothing uses those variables (the validator already refuses that), or the description does not say that typed text is used |
| `clipboard` | a template uses `{{clipboard}}` or a page reads or writes it, on a tap | it is declared "just in case" |
| `notes:write` | a page creates notes and the description says so | any other reason |
| `folder:write` | a `saveToFolder` action exists and the description names what it writes | the extension has no folder action |
| `uri:<scheme>` | an `openUri` template starts with that literal scheme | the scheme is `https` and the target is not the service the description names |
| `net:<host>` | the host is the service the description names, and it is used from a sandboxed page | any host the description does not name, an analytics or ad host, a URL-shortener or a host that serves user-supplied content |
| `suggestions:surface` | a `suggestionSurface` is contributed | otherwise |

An **update that adds a permission** is reviewed again from scratch, not as a diff: the user's install switches it off until accepted, so the
change must be worth that friction.

## 3. Pages (anything in `pages/`)

Sandboxed pages are the only third-party code. Read them. Refuse or ask for changes when a page:
- fetches from a host it does not need, sends clipboard or typed text anywhere other than the declared service, or builds URLs from data it was not given;
- loads remote scripts (the sandbox blocks most of this, but it still shows intent), uses `eval`/`new Function`, or hides behaviour in minified or obfuscated code (ask for source);
- does something the description does not say. Pages do what the description says, nothing more.

## 4. Content and naming

- No bundled third-party trademarks, logos, fonts, sounds, dictionaries or code the author cannot redistribute; a `license` is stated and the licence text ships in the package.
- The name and icon do not suggest the extension is made or endorsed by a company the author is not. Imitation of a product's behaviour is `fan-made` and `noncommercial`, free, and says it is unaffiliated.
- `status` is the maintainers' claim, not the author's: `official` only for the Clackpad maintainer's own, `community` once reviewed, `fan-made` per the rule above. Authors do not choose it.

## 5. Decision

Accept, ask for changes (say which numbered point), or decline with the reason. Keep the list sorted by `id`, one extension per pull request.
After a release, remove-without-notice reasons are the ones in the catalog policy (malware, misleading naming, bundled third-party assets,
a takedown request); installed copies keep working until the user removes them.
