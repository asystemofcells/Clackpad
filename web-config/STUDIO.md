# Clackpad Studio

`web-config/studio.html` is a browser-based, WYSIWYG configurator for the
Clackpad keyboard. It was built across four phases on
`claude/wysiwyg-configurator`:

1. **Studio configurator** — the two-pane page itself.
2. **Geometry-derived key adjacency** — fat-finger autocorrect neighbor
   tables computed from actual rendered key positions instead of a
   hardcoded QWERTY table.
3. **Ortholinear layout preset** — a straight-column grid alternative to
   the classic staggered typewriter layout.
4. **Custom row/column grid editor** — a fully hand-authored key grid.

This document describes what Studio is, the one deployment requirement it
has that is easy to get wrong, which settings it edits actually travel with
an exported profile versus which stay behind on the device, and the known
limitations of phases 2–4.

## What it is

Studio (`web-config/studio.html`) is a left-preview / right-controls page:

- **Left**: the real `keyboard.html` — the exact file Clackpad ships in the
  app's assets — running live inside an `<iframe>`. It is not a mockup or a
  static rendering; it's booted the same way the Android host boots it (a
  stubbed `AndroidBridge`, `window.FORCE_PORT`, a `document.write()` of the
  fetched source — see the "live iframe preview" comment block in
  `studio.html` for why a plain `<iframe src="keyboard.html">` doesn't
  work). Every control change on the right calls the iframe's own
  `applyConfig()`, the same entry point the WebView-engine Android build
  used to push a config to the keyboard.
  **item10-k — this is no longer "exactly what a user would see on their
  device", and both `studio.html` and `index.html` now say so in a banner
  of their own**: since Wave F, the installed app renders with a separate
  *native* (WebView-free) engine by default (`native_keyboard` defaults to
  `true`, `KbConfig.kt:17`) — `keyboard.html` is kept only as a one-release
  fallback. This iframe cannot preview the native engine at all (it has no
  DOM/CSS for the preview to drive); see "Native-engine parity" below for
  the real fix and why it's deferred. What IS still true and load-bearing:
  every layout/skin/effects preference Studio edits is read by both
  engines from the same SharedPreferences key, so the *value* you set here
  is correct for either engine even when the *rendering* you're looking at
  is the legacy one — Studio's banner names the one remaining gap: on
  `swipe_across`, the native engine only ever captures the `glide` value
  ("Glide-type"); `delete` ("Wipe to delete") has no effect there. `auto_pair`
  used to be listed here too, before it was actually wired into the native
  engine (`NativeTypingEngine`/`AutoPair`) — **this list must be
  re-derived by grepping the current tree before every edit**, not
  restated from memory, or the banner ends up lying in the opposite
  direction (telling users a working toggle is dead).
- **Right**: tabbed visual controls — Colors, Keys & Legends, Lighting, Chin
  & Stickers, Tool Layers, Ctrl Maps, Snippets, Profiles — that write into a
  shared profile store (`web-config/shared/profiles.js`, backed by
  `localStorage` in *your browser*, not the keyboard's) and push to the
  preview on every change via `pushConfigToPreview()`.
- **Translation layer**: `web-config/shared/field-map.js` (`ClackpadFieldMap`)
  is the verified snake_case-pref ↔ camelCase-CFG translator, cross-checked
  directly against `HorizKeebService.buildConfigJson()` / `KbConfig.kt` on
  the Android side (see that file's header comment for the full provenance
  and row count). It's what lets Studio's controls and `keyboard.html`'s
  `CFG` object agree on shape without hand-maintained duplication drifting
  out of sync.
- **Sibling page**: `web-config/index.html` ("Classic list view", linked from
  Studio's header) is the original flat settings-form config builder that
  predates Studio. Both pages share the same profile store and the same
  export/import JSON shape (`{clackpad_config:1, prefs:{key:{t,v}}}`), so a
  profile built in one imports cleanly into the other — but `index.html`
  itself has no link back to Studio; they're accessed independently.
- **Output**: "Export & Download" produces a JSON profile a user pastes into
  or imports from the real app's Settings screen. Studio does not talk to a
  device directly — it's a config *author*, not a config *pusher*.

## Publishing: GitHub Pages via `scripts/build_studio.mjs` (item10-l)

The repo has a `.github/workflows/deploy-studio.yml` workflow that builds
`scripts/build_studio.mjs`'s `dist/` output (see that script's own header
comment for exactly what it copies and why) and publishes it as a GitHub
Pages PROJECT page for this repo — `https://<owner>.github.io/Clackpad/studio/studio.html`
at minimum. Pushing to `main` under `web-config/**` or the production
`keyboard.html` re-triggers it; it can also be run on demand
(`workflow_dispatch`).

Whether it ALSO answers at a custom apex domain (`asystemofcells.com/Clackpad`,
`asystemofcells.dev/Clackpad`, or similar) is a fact about the *owner's other*
repo — the one hosting `<owner>.github.io` — not something this workflow
configures: a project Pages site inherits its owning account's user-site
custom domain automatically once that account's user site has one, but nothing
here can read or write that other repo's settings. Before adding a `CNAME`
file to this repo's published artifact, three things need a human's
confirmation, not a guess (they've never all appeared consistently in this
codebase's own strings — `asystemofcells.dev` and `asystemofcells.com` both
show up across `SettingsActivity.kt`/README, so the live TLD is genuinely
ambiguous from the code alone):

1. Which TLD is actually live and DNS-configured — `.com` or `.dev`.
2. Which repo owns that domain's user-Pages site.
3. That the owning account really is the personal user `mbaliga` (confirmed
   as this repo's own remote owner) and not a separate org — a project page
   only inherits a domain from a user site owned by the SAME account.

Until that's answered, the workflow publishes to the plain `github.io` URL
only — functional and share-able on its own, just not yet at the
`asystemofcells.*` vanity domain.

**Once a human confirms all three of the above**, the one-line change to
make is: add a file named `CNAME` (no extension) containing just the
confirmed domain (e.g. `asystemofcells.com`) to `scripts/build_studio.mjs`'s
output — a single `cpSync`/`writeFileSync` call writing it into `OUT` (the
`dist/` root, alongside `studio/`) is enough; GitHub Pages reads that file
from the published artifact and configures the domain from it automatically
on the next deploy. Do not commit a `CNAME` (or hardcode a domain string
anywhere in this workflow) before that confirmation — see the three open
questions above.

## Native-engine parity: the real fix, deferred (item10-k)

The honesty banner Studio's preview pane and `index.html`'s hero now show
(see "What it is" above) is the SHORT-TERM fix for the preview/reality gap
Wave F opened — it tells the truth about what's being previewed instead of
silently going stale. It is not the fix that makes the preview pixel-match
what most users actually run.

The proper fix is a genuine native-engine preview, and it's a real
engineering project, not a tweak:

1. **Port the pure-math pieces already proven Android-free** —
   `PortraitGeometry`, `PortraitKeyPlan`, `SkinTokens`, `CasePainterMath`,
   and `CapGeometry` (all in `clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/`)
   carry the SAME "no Android types, no I/O" discipline `GlideDecoder`/
   `Autocorrect` do (see each file's own class doc) specifically so they
   *can* be ported to plain JS without dragging in `android.*` — that
   discipline is what makes this project tractable instead of a rewrite.
2. Reimplement them (by hand or via a mechanical transpile) as
   `web-config/shared/native-geom.js`, mirroring `field-map.js`'s own
   "verified against the Kotlin source" convention — a parity test file
   analogous to the existing `tests/*.test.js` suite, asserting the JS
   output against captured Kotlin values, is what keeps this from drifting
   the way a hand-copied port always eventually does.
3. Draw the result on a `<canvas>` in Studio's preview pane (replacing, or
   sitting alongside, the `keyboard.html` iframe), driven by the exact same
   profile-store values `pushConfigToPreview()` already computes — no new
   settings surface, just a second renderer for the values that already
   exist.

This is deliberately out of scope for the item10-k honesty fix: it's a
multi-file, cross-language port with its own parity-testing burden, not a
copy edit. The banner exists so users aren't misled in the meantime.

## Local dev: serving `web-config/` WITHOUT the build script

`studio.html` fetches the real keyboard source with a **relative path**:

```js
fetch('../clackpad/app/src/main/assets/keyboard.html')
```

That path only resolves if `web-config/` and `clackpad/` are siblings on
whatever's actually serving the page. Concretely:

- **Settings → Pages → Source → Deploy from a branch**, folder **`/` (root)**
  — not `/web-config`.
- If Pages is instead pointed at the `web-config/` folder (a common
  first-instinct choice, since that's "the config tool"), the fetch 404s:
  Studio's controls still render, but the iframe preview stays blank/broken
  because there's no `clackpad/` directory one level up from where the page
  is actually being served.
- This was confirmed against a local static server during this integration
  pass: serving `web-config/` alone as document root, the iframe never
  resolves the keyboard; serving the **repo root** (so `/web-config/studio.html`
  and `/clackpad/app/src/main/assets/keyboard.html` both hang off the same
  origin), the fetch succeeds and the live preview boots normally in both
  portrait and landport orientations.

If you ever need to verify this after a Pages config change, the check is
simple: open Studio, and if the left pane never shows a keyboard (stays
empty under the "This is the real Clackpad keyboard…" caption), Pages is
very likely still folder-scoped to `web-config/` instead of `/`.

## Persistence scope: what travels with an exported profile

Studio's controls, and the Colors/Keys & Legends/etc. tabs, only ever edit
fields that go through `ClackpadFieldMap.PAIRS` — the same
SharedPreferences-backed fields `HorizKeebService.buildConfigJson()` reads on
a real device. As of Phase 4 that's **134 mapped rows / 132 distinct
pref-backed settings** (three `dict_*` booleans count once as the
`dictPacks` group), covering colors, lighting, keycap shape/legend, layout
(including Phase 3's `layout_geometry` and Phase 4's `custom_grid`), ctrl
maps, snippets, gesture behavior, and more. **Anything reachable through a
Studio tab is portable**: export it as a profile JSON, import it into the
app on any device, and it applies identically.

What does **not** travel, because it was never part of that schema in the
first place — this is device- or WebView-local state, not a Studio gap:

- **Learned/adaptive data**, kept in the WebView's own `localStorage`, keyed
  to that specific installation:
  - Adaptive **touch calibration** nudges per key (`tcalNudge()` /
    `TCAL_KEY`) — the *toggle* (`touch_cal_on`) is portable, the *learned
    offsets themselves* are not.
  - **Recent emoji** picks (`RECENT_EMOJI_KEY`).
  - **GIF/sticker favorites** (`favKey(kind)`).
  - **Saved Macros** (recorded action sequences, `clackpad_macros`) — distinct
    from **Snippets**, which *is* a portable pref (`snippets`).
- **Clip history**, held on the Android side via `AndroidBridge.clipHistory()`
  and tied to that device's actual clipboard — nothing to export.
- **App Profiles** (per-installed-app glow color): backed by a real
  `app_profiles` SharedPreferences string, and IS wired into
  `field-map.js`'s `PAIRS` (`{pref:'app_profiles', cfg:null, kind:'raw'}` —
  `cfg:null` because there is no CFG/keyboard.html twin, only a device-side
  effect; it round-trips through export/import as an opaque string of
  `pkgsubstring=#RRGGBB` lines, same as the native Settings screen writes).
  There is still no dedicated Studio TAB for authoring it visually (see
  "Device/WebView-local-only UI" below) — that part of the original gap
  remains — but the claim that it was entirely unreachable from the
  portable schema is now stale.
- **One explicitly-declared non-portable pref**: `pro_unlocked` (billing
  entitlement state — `NON_PORTABLE_PREFS` in `studio.html`). Deliberately
  excluded from export/import; it's an account/purchase fact, not a
  preference.
- **Runtime-only `CFG` fields**, computed live and never persisted at all,
  by design (`field-map.js`'s header enumerates these against
  `buildConfigJson()`'s 136–137 total emitted keys): `floatMode` (whether
  the keyboard is currently drawn in the Kotlin floating frame), `preview`
  (true only inside Settings' own live-preview/showcase), `chinEdit` (true
  only during interactive sticker-editing), `aiAvailable` (on-device Gemini
  Nano hardware/OS capability check), `codeMode` (detected from the focused
  field, not chosen), `inputMode` (`'letters'`/`'num'`, set by Kotlin on
  field focus), and `CFG.gifOnlineEnabled` (a live network/API-availability
  signal computed by Kotlin — **not** the same thing as the portable
  `gif_online_enabled` *preference toggle*, which is the user's "I want to
  search GIFs online" choice and does export normally).

### Device/WebView-local-only UI

**App Profiles** — the per-app glow-color tile grid — is authorable from
Studio (`buildAppProfilesPanel()`, "Gap-3 fix" in `studio.html`): a package-
substring + colour-picker list editor over the same `app_profiles` pref the
native Settings screen's tile grid writes. It has no LIVE-PREVIEW effect in
the browser, though — the real device resolves the override per FOCUSED app
before building the config JSON, and there is no "focused app" concept in
this static preview — so editing it here only ever travels via
export/import, never updates the iframe on the left. That is a real,
by-design limitation of the browser context, not a missing Studio tab.

## Layers tab (round 36)

A QMK/VIA/Oryx-style keymap editor. Layer chips (plus an add-layer chip: blank, copy of this layer, or a starter) over a keyboard-shaped
grid (ragged rows allowed; row and key add/remove controls). Select a key, then pick what it does from the docked key picker: **search**
the catalog, or just **type** a character to assign it (this replaces the old "Any character" tab), or browse the groups (letters, digits,
symbols, board keys and punctuation words, layer keys `mo`/`tg`/`to`/`osl`, blank/none/`trans`). The picker also has **Copy** (then tap
keys to paste) and **Swap**. **Undo/Redo** cover every edit, and **Revert** returns to the last saved keymap. A layer that no key can reach
shows an **unreachable-layer warning** (with the keys that would fix it). Two starting points: **Start from an example** (a home grid with a
hold key to Fn) or **Import**; a home layer can also stay the live phone keyboard (`rows:null`). Format and rules:
`docs/KEYMAP.md`. Code: `web-config/shared/layers-panel.js` (the tab) over `web-config/shared/keymap.js` (the validator, a twin of the app's
`KeymapModel.kt`, pinned to it by `clackpad/keymap-spec/fixtures/cases.json`).

- Every edit is validated; a **valid** keymap is stored canonical in the profile's `keymap_v1` pref (and `keymap_on` is the switch), an
  **invalid** one is not stored and the reason is shown, so the last valid keymap is what exports.
- Both prefs are `cfg:null` rows in `field-map.js` (like `app_profiles`): they travel with export/import only. The live `keyboard.html`
  preview cannot draw layers, so **the grid is the preview**; a pixel-accurate native preview is the deferred `native-geom.js` project above.
- **Export** writes the standalone `.cpkeymap.json` file the app's Settings Import accepts; **Import** reads one back.
- `tests/studio-layers.test.js` drives the tab in Chromium when Playwright is installed (skipped otherwise).

### Layers tab: DEFERRED (needs a schema or app change; not built in the web UI)

Each item needs the change shown; none can be done in `layers-panel.js` alone.

- **Layer colours / per-layer RGB**: a `color` field on a layer in the schema (`keymap.js`, `KeymapModel.kt`, fixtures) plus renderer support in the app.
- **Per-key colours, custom key labels or icons**: a per-cell object grammar (cells are plain strings today) in both validators and the renderer.
- **Tap/hold and double-tap keys, modified keys (e.g. Ctrl+C)**: a new cell grammar in `keymap.js` and `KeymapModel.kt`, plus tap-timing logic in the app (`docs/KEYMAP.md` lists these as reserved).
- **TT (tap-toggle) and layer mod/lock keycodes**: new layer-op tokens in both validators and app handling of tap counts and locks.
- **Combos and macros**: a new top-level section in the schema and an engine in the app (reserved in `docs/KEYMAP.md`).
- **More than 8 layers (Oryx allows 32)**: raise `MAX_LAYERS` in `keymap.js` and `KeymapModel.kt` and update the fixtures.
- **Revisions and share links**: need a server or account store, which conflicts with the on-device, no-network rule; not planned.
- **Heatmap / typing training**: needs on-device key-press statistics from the app and an export path for them.

## Known limitations, phase by phase

**Phase 1 — Studio configurator**
- The keyboard preview is a real, live `keyboard.html`, but it runs with a
  stubbed `AndroidBridge` — every bridge call (`commitText`, `vibrate`,
  `clipHistory`, etc.) is a local no-op/mock. Anything that depends on a
  real device (actual clipboard contents, actual on-device AI availability,
  actual haptics) will look inert in the preview even though the setting
  controlling it works correctly once applied on a real device.
- See "Persistence scope" above for the full list of settings Studio simply
  doesn't surface (App Profiles, learned/local-only data).

**Phase 2 — Geometry-derived key adjacency**
- Two regressions were found and fixed within the phase's own commits
  before merge, both now resolved and covered by the existing test suite:
  the neighbor-distance threshold (`NEIGHBOR_DIST_MULT`) initially didn't
  match the distance the analysis was actually computed against, and
  `deriveKeyAdjacency()` was only ever called from `buildPortrait()`,
  leaving `KEY_ADJ` permanently empty (and fat-finger autocorrect silently
  disabled) in landport/landscape mode. No open issues from this phase.

**Phase 3 — Ortholinear layout preset**
- Fixed a pre-existing (pre-Phase-3, not introduced by this epic) bug in
  passing: landscape rendering had always used a hardcoded QWERTY-letters
  literal regardless of the selected character layout; it now goes through
  `activeLayout()` + `activeGeometry()` like portrait does.
- No known open issues.

**Phase 4 — Custom row/column grid editor**
- **Landscape rendering of a custom grid is a documented, intentional
  simplification**: landport's canvas has a fixed 10/9/7 hardware key-slot
  shape with no flexible row/column layout of its own, so a custom grid's
  letters are flattened into that fixed shape via `landscapeLetterRows()`
  rather than rendered with the grid's own (possibly ragged, up-to-8-row)
  structure. Portrait renders the custom grid's actual shape faithfully;
  landscape approximates it. This is called out directly in the Phase 4
  commit message as an accepted tradeoff, not an oversight.
- The visual, drag-free click-to-hold/click-to-drop Grid Editor exists in
  Studio **and, since round 20, natively**: Settings > Keys & Layout >
  Custom Grid draws the grid as keycaps (letters AND the special keys —
  Space, Enter, Backspace, Shift — as real cells; tap a key then a cell to
  swap, a "Special keys" palette lists every key and which are unplaced).
  The raw JSON field is still there under "Advanced". The special keys are a
  **native-only token grammar** (`space`/`bksp`/`enter`/`shift` cells in a
  pipe-separated row, e.g. `"A|B|space|space|enter"`; side-by-side `space`
  cells are one wide spacebar) that Studio and `keyboard.html` do not know:
  the WebView fallback engine is handed the letters-only grid instead
  (token cells become blanks, see `KbConfig.customGridJson`) and keeps its
  own fixed backspace/space/enter. See `docs/ARCHITECTURE_NOTES.md` §17.
- An invalid/incomplete grid (not all 26 letters exactly once) is rejected
  back to `"[]"` at read time by `KbConfig.customGridJson()` on-device, and
  Studio's own Save button is gated on the same "N letters unplaced"
  validation client-side — but the raw Settings `EditText` field itself does
  **not** block typing an invalid grid; it only silently falls back to
  Staggered once saved, with no in-context error shown there.

## Verification

This document's deployment-requirement and persistence-scope claims were
verified directly during this integration pass, not assumed:

- Serving `web-config/` alone vs. the repo root, confirming the iframe fetch
  behavior described above.
- Reading `web-config/shared/field-map.js`'s own provenance comments and
  cross-referencing the runtime-only `CFG` field list against
  `keyboard.html`'s `CFG` defaults and `HorizKeebService.buildConfigJson()`.
- Grepping every `localStorage.getItem`/`setItem` call site in
  `keyboard.html` to enumerate device-local-only data.
- `git diff origin/main..HEAD` to confirm `SettingsActivity.kt`'s only
  change in this branch is additive (Grid Geometry / Custom Grid fields)
  and unrelated to App Profiles.
