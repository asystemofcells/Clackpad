# Theming

Clackpad's theme engine: a declarative, code-free **theme pack** (`clackpad-theme/1`) that is validated, registered and laid over the user's own settings at render time. This document is the developer reference: what theming already existed, the pack format, how a pack is applied, how to author one from Hyle tokens, and how to test.

## 1. What theming existed before the engine (inventory)

### 1a. Clackpad itself

| Mechanism | Where | What it gives | Maps onto |
|---|---|---|---|
| Key styles (`key_style`) | `KbConfig.KEY_STYLES`: soft (default), sharp, angled, candy, jelly, holo, stone, chalk, slate, katli | One of ten key renderers. chalk/katli are LIGHT boards (`KbConfig.LIGHT_BOARD_STYLES`); candy/jelly/holo/stone/chalk/slate/katli hide the fret bars (`NO_FRET_STYLES`) | `KeycapPainter`, `CasePainter`, `PortraitKeyPlan`; landscape through `NativeLandscapeKeyboardView` + `LandportGeometry` |
| Colourways (`colorway`) | `SkinTokens.CASE_MAP`: silver, black, violet, forest, red, grey | Case tokens: lip, bezel, rail, toolbar, chin, key tint, quick-pull glow (`CaseTokens`) | `CasePainter`, `NativeQuickPullOverlay` |
| Fret colourways (`fret_colorway`) | `SkinTokens.FRET_MAP`: silver, black, violet, forest, gold | The metal bars between key rows (`FretTokens`) | `CasePainter` |
| Skin tokens | `SkinTokens.kt`, `SkinShaders.kt`, `SkinTheme.kt` | Number-for-number port of `assets/keyboard.html`'s `:root` / `[data-cw]` / `[data-fret]`; `SkinTheme` is the resolved bundle both boards hand their painters | all painters |
| Accent (`glow_color`, `glide_color`, `caps_color`, `key_light_color`) | `NativeKeyboardView.applyPrefs`; presets in Settings and web-config | The one accent: glow, glide trail, caps LED, board lighting, space-bar FX, trackpad. Per-app override via App Profiles (`glowOverride`) | `SkinTheme.glowColor` and every glow-driven child |
| `AccentInk` | `AccentInk.kt` | WCAG maths; the ink ON an accent chip (`onAccent` >= 3:1, `onAccentSmallText` >= 4.5:1) | locked shift, latched alt, lit chips, strip chips |
| Glyph colour / effects (`primary_color`, `alt_color`, `primary_effect`, `alt_effect`, `legend_style`) | Appearance | Legend ink and effects | `KeycapPainter` |
| Chin skins (`chin_bg`) | `CasePainter.BUILTIN_CHIN_SKINS` (leather, carbon, marble, wood, glass), `metal`, `fret`, any colour, or `url(data:image/...)` | The strip under the keys | `CasePainter.renderChinSkin` |
| Quick theme | `SettingsActivity.quickThemePresets` (Ortho, Classic, Playful, Fast, Vintage) | Five bundles that WRITE ~12 prefs in one tap (permanent; the user's earlier values are lost) | the prefs above |
| Reduce motion (`reduced_motion`, Battery Saver, OS animator scale) | `applyPrefs` | Switches every animated surface to still | `keyLightFx`, `spaceBarFx`, ... |
| Settings Live Preview | `SettingsActivity.buildPreviewDock` | A real `NativeKeyboardView` driven by the same `applyPrefs` | so a theme shows in it for free |
| `assets/keyboard.html` CSS variables, `web-config` | legacy WebView engine / Studio | The original source of the token tables above | `buildPreviewJson` (see "Not covered") |

Portrait and landscape parity: both boards build their `SkinTheme` from the same prefs in their own `applyPrefs`, so one pref overlay themes both. There is no per-orientation theme state.

### 1b. Hyle Design System (`mbaliga/Hyle-Design-System`, Apache-2.0)

Clackpad has **no Hyle dependency** (README: own design language) and the Hyle repo is not forked or edited. What Hyle offers and how it maps:

| Hyle artefact | Gives | Clackpad mapping |
|---|---|---|
| `tokens/*.json` (W3C DTCG, `$value`/`$type`) | `color` (palette.field/ink/accent/provenance/hairline/signal/material + semantic text/background/border/action/feedback aliases), `control` (tactile surfaces: surface, surface-raised, groove, edge, rim, screen, screen-ink), `dimension` (spacing, radius, control size, border), `motion` (durations 120/300/420 ms, easings), `shadow` (sm/md/lg), `typography` (family sans/mono, weights, sizes, tracking) | `ThemePack.fromDtcg` + a mapping file (section 6). colour -> palette; radius -> parametric key radius; shadow blur -> key depth; duration.calm -> `motion.calm-ms`; fontFamily -> `type.family` |
| `scripts/build-tokens.js` | Style Dictionary build to Kotlin / Android res / web / iOS | `scripts/hyle_tokens_to_theme.mjs` is the same idea with one more target: a `.cptheme` |
| `:hyle` `Finish` | `Reflective` (of-here, inert until touched, specular only) and `Radiant(tint, pulse)` (emits light, breathes) | `motion.finish` + `motion.tint`. reflective -> `space_anim=none`, `key_light_effect=none`; radiant -> `space_anim=pulse`, `key_light_effect=breathing`, `key_light_color=tint` |
| `Pulse` (2400 ms, 42-78% alpha), `RadiantHues` (RADIUM #C7EF9E, COLD_CYAN #35E0FF) | "Heartbeat, not weather" timing and the two candidate hues | The engine's own fixed breathing/pulse animations are used (not Hyle's timings); the hue comes in as `motion.tint` (`provenance.native` = RADIUM) |
| `HyleTokens.kt` | Generated constants | Not used; the JSON is the source |
| `docs/PHILOSOPHY.md` | Law: state is shown by material behaviour, never said; UI surfaces `#121212`-class not pure black; verify >= 4.5:1 text / >= 3:1 non-text | The contrast gate (section 4) enforces the same numbers; the sample themes use `#121212` / `#0a0809` surfaces |
| Fonts (Archivo, JetBrains Mono, Hyle Grotesk) | OFL fonts | **Not bundled** (docs/BRANDING.md: no licence on record). `type.family` is limited to the system sans/serif/mono |

### 1c. shared-libraries (submodule `shared-libraries`, and `mbaliga/Shared-Libraries-asoc`)

| Module | Theming it has | Use for the engine |
|---|---|---|
| `crash-recovery` | `CrashRecoveryStyle(accentLight, onAccentLight, accentDark, onAccentDark)`: the host passes plain `@ColorInt`s, the module owns the neutral paper/ink palette | A pack's `palette.accent` / `accent-ink` are exactly such a pair. Not wired yet: Clackpad does not currently pass a style (crash screen keeps neutral) |
| `cell-shell` | `SpatialShell(accentColor, scrimColor, cardColor)`: colours arrive as parameters; "nothing here reads a theme" | Same, three colours (accent, scrim = background, card = surface). Not wired |
| `word-graph` | One HTML asset with its own CSS | None |
| `Shared-Libraries-asoc` (GitHub) | Same modules plus `web/orrery-kit`; same parameter-injection convention, no theme engine | None |

Convention across all of them: **colours are injected as plain ints, never read from a design system**. The pack format follows it: a pack resolves to ints/strings, nothing links to Hyle.

## 2. The pack

A pack is one JSON file (`.json`), or a zip named `*.cptheme` containing `theme.json` plus at most two images under `images/`. Everything is data. There is no script, expression, URL or font file.

```json
{
  "format": "clackpad-theme/1",
  "id": "paper-amber",
  "name": "Paper Amber",
  "palette": { "surface": "#EEE9DC", "ink": "#2A2418", "accent": "#FFA43D", "accent-ink": "#0B0B10" },
  "keys": { "style": "chalk" }
}
```

Every token is optional except `format`, `id`, `name`. **An absent token leaves the user's own setting alone.** The empty pack (the built-in `default`) resolves to no overrides at all.

### 2.1 Schema

Colours: `#rgb`, `#rgba`, `#rrggbb`, `#rrggbbaa`, `rgb(r,g,b)`, `rgba(r,g,b,a)`. Translucent colours are composited over `palette.background` (else black) at load, so every override is an opaque `#RRGGBB`.

| Path | Type / bounds | Applied to pref | Notes |
|---|---|---|---|
| `format` | exactly `"clackpad-theme/1"` | - | any other value is rejected (a future major is not guessed at) |
| `id` | `^[a-z0-9][a-z0-9._-]{1,47}$` | - | unique; built-in ids (`default`, `stone`, `candy`, `chalk`) are reserved |
| `name` | 1..40 chars, no control characters | - | shown in the picker |
| `author`, `version`, `description` | <= 60 / 16 / 140 chars | - | metadata |
| `palette.background` | colour | - | contrast canvas only (see 4); swatch |
| `palette.surface` | colour | `chin_bg` (unless `board.*` given) | the chin/board panel; the surface `ink` is judged on |
| `palette.ink` | colour | `primary_color` (unless `keys.roles.letters`) | legend ink |
| `palette.accent` | colour | `glow_color`, `glide_color` | the one accent |
| `palette.accent-ink` | colour | - | validated against the accent (>= 3:1) and corrected; consumers still derive it with `AccentInk.onAccent` |
| `palette.danger` / `warning` / `success` | colour | `batt_low_color` / `batt_mid_color` / `batt_high_color` | the battery caps bar |
| `palette.hairline` | colour | - | carried; no keyboard surface reads it yet |
| `keys.style` | a name in `KbConfig.KEY_STYLES`, **or** a parametric object | `key_style` | |
| `keys.style` (parametric) | `{type:"parametric", form:"flat"\|"raised", radius:0..16, depth:0..1 (default 0), bevel:0..1 (default 0)}` | `key_style` | quantised onto an existing renderer: flat radius <= 3 -> sharp, else soft; raised radius > 8 and depth >= .5 -> jelly; raised radius <= 3 and bevel >= .5 -> angled; else soft |
| `keys.colorway` | silver, black, violet, forest, red, grey | `colorway` | |
| `keys.fret` | silver, black, violet, forest, gold | `fret_colorway` | |
| `keys.legend` | printed, blank, braille, stealth | `legend_style` | |
| `keys.roles.letters` | colour | `primary_color` | wins over `palette.ink` |
| `keys.roles.alt` | colour | `alt_color` | corner / alt symbols |
| `keys.roles.modifiers` | colour | `caps_color` | shift/caps latch light (unless `glow.caps`) |
| `keys.roles.cursor` | colour | `cursor_color` | trackpad cursor tint |
| `keys.roles.function`, `keys.roles.space` | colour | - | accepted and validated so packs written today stay valid; no per-role pref exists yet |
| `board.texture` | leather, carbon, marble, wood, metal, glass, fret | `chin_bg` | the bundled chin skins |
| `board.color` | colour | `chin_bg` | flat chin |
| `board.image` | bundle path `images/<name>.png\|jpg\|jpeg\|webp`, <= 200 KB, PNG/JPEG/WebP magic bytes checked | `chin_bg` as a `url(data:image/...)` | precedence: image, texture, color, `palette.surface` |
| `glow.accent` / `glide` / `caps` | colour | `glow_color` / `glide_color` / `caps_color` | override the palette-derived values |
| `type.family` | sans, serif, mono | - | carried; no legend-font pref exists yet (the keycap painters use fixed system typefaces) |
| `motion.reduce` | boolean | `reduced_motion = true` when true | `false`/absent never turns the user's own Reduce motion off |
| `motion.finish` | reflective, radiant | reflective: `space_anim=none`, `key_light_effect=none`; radiant: `space_anim=pulse`, `key_light_effect=breathing`, `key_light_color=motion.tint` (else accent) | Hyle's `Finish`. Both animations already respect Reduce motion |
| `motion.tint` | colour | `key_light_color` (radiant) | Hyle `Finish.Radiant.tint` |
| `motion.calm-ms` | 0..2000 | - | carried (Hyle `duration.calm`); engine timings are fixed |

Unknown keys, at any level, are ignored with a warning. A known key with a wrong type, an unknown enum value or an out-of-bounds number rejects the pack with a path-qualified message (`keys.style.radius: number in 0.0..16.0`).

### 2.2 Limits

| Limit | Value |
|---|---|
| theme.json | 64 KB |
| each image | 200 KB (exactly 200 KB passes), at most 2 |
| files in the zip | 8; only `theme.json` and `images/...` are read, anything else is ignored with a warning |
| whole file / total decompressed | 512 KB (zip-bomb safe: reads are capped while streaming) |
| installed packs | 32 |

Entry names are looked up, never written to disk, so a traversal name (`../x`) can do nothing.

## 3. How a pack is applied

```
ThemePack (immutable) --toPrefOverrides()--> Map<prefKey, String|Boolean>
ThemeApply.overlay(context, userPrefs) --> ThemedPrefs(userPrefs, overrides)   // or userPrefs itself
NativeKeyboardView.applyPrefs / NativeLandscapeKeyboardView.applyPrefs          // first line: val p = overlay(...)
```

* The active id is the String pref `theme_active` (`ThemeStore.ACTIVE_KEY`) in `clackpad_prefs`; blank or `default` means none.
* `ThemedPrefs` is a read-only view: the pack's keys win, every other key reads through to the user's prefs, writes go to the real prefs. Settings still edit the user's values; while a pack is active the keys it sets are masked, so choose Default to get them back.
* With no theme active (blank, `default`, unknown id, or an empty pack) `overlay` returns the very same `SharedPreferences` object, so rendering is the old code path. `ThemeApplyTest` asserts the default board is pixel-identical, portrait and landscape.
* `NativeKeyboardView`, `NativeLandscapeKeyboardView`, their children (`functionRow`, `trackpad`, FX), the Settings Live Preview and the Tools Panel glow (`HorizKeebService.toolsGlowColor`) all read the overlay. A per-app accent (App Profiles) still beats the pack's accent.
* Not covered: the legacy WebView engine's `buildPreviewJson` / `buildConfigJson`, and the numeric keypad (`NativeNumericKeypad.applyPrefs`), which is not overlaid yet.

## 4. Validation and contrast

1. `palette.ink` over `palette.surface` (both composited) must be >= **4.5:1**. If not, ink is **auto-corrected** to `AccentInk.onAccentSmallText(surface)` (white, near-black or black) and a warning says so. The pack is accepted.
2. The legend ink (`keys.roles.letters`, else `palette.ink`) over the key face the style paints (pale `#F5F3ED` for chalk/katli, dark `#1A1A1C` otherwise) must be >= **3:1** (`AccentInk.MIN_CONTRAST`); else corrected the same way. This is what keeps a light-ink pack from vanishing on chalk.
3. `palette.accent-ink` over the accent must be >= 3:1; else replaced with `AccentInk.onAccent(accent)`.
4. Structure, enums, bounds, sizes, image magic and path rules are errors (rejected, nothing installed).

Rejection is reserved for structure and safety; contrast is corrected because the failure is fixable without guessing the author's intent.

## 5. API

```kotlin
ThemePack.parse(json: String): ThemeResult
ThemeParser.parseBundle(bytes: ByteArray): ThemeResult     // .cptheme zip or bare JSON
ThemePack.fromDtcg(tokensJson: String, mapping: String): ThemeResult

ThemeRegistry.register(pack, source: ThemeSource, owner: String = ""): Boolean   // THE EXTENSION POINT
ThemeRegistry.unregister(id) / unregisterOwner(owner) / get(id) / all() / version

ThemeStore.of(context).install(zipBytes, source = IMPORTED, owner = ""): InstallResult   // validates, registers, persists
ThemeStore.of(context).uninstall(id) / loadAll()
```

**For the Extensions subsystem.** An extension that contributes a theme calls `ThemeStore.of(ctx).install(bytes, ThemeSource.EXTENSION, owner = extensionId)`, or parses itself and calls `ThemeRegistry.register(pack, ThemeSource.EXTENSION, extensionId)`. Extension packs live **in memory only**: the extension manager re-installs them at start-up, and calls `ThemeRegistry.unregisterOwner(extensionId)` when the extension is disabled or removed (if the active theme vanishes, `overlay` falls back to the user's own prefs). An extension cannot take a built-in id or another owner's id (`register` returns false). User imports (`IMPORTED`) are saved as `filesDir/themes/<id>.cptheme` and re-registered on first use per process by `ThemeStore.ensureLoaded`. Installed packs are not part of Settings backups; only `theme_active` is.

## 6. Authoring from Hyle tokens

```
node scripts/hyle_tokens_to_theme.mjs <hyle repo | tokens dir> <mapping.json> <out.cptheme>
```

The script merges `tokens/*.json`, follows `{aliases}`, converts by `$type` and writes the pack; the app validates on install. `ThemePack.fromDtcg(tokensJson, mapping)` does the same step for step in Kotlin (tested against Hyle's real token files and against the committed samples). Mapping file:

```json
{ "meta": { "id": "hyle-radiant", "name": "Hyle Radiant" },
  "map":  { "palette.ink": "color.palette.ink.pure", "keys.style.radius": "radius.md", "keys.style.depth": "shadow.md" },
  "set":  { "keys.style.form": "raised", "motion.finish": "radiant" } }
```

`map`: pack path -> dotted DTCG path. `set`: pack path -> literal. Conversions: colour as is; dimension/duration/number -> number; shadow -> blur radius / 32 clamped to 0..1 (for `keys.style.depth`); fontFamily -> mono/serif/sans by its first family. A missing token is a warning. Shipped, under `clackpad/extensions-catalog/themes/` (not in app assets): `hyle-radiant.cptheme`, `hyle-reflective.cptheme` and `mappings/*.mapping.json`. Regenerate with the script; `ThemeDtcgTest` fails if a shipped sample no longer equals the importer's output.

What a Hyle theme honestly changes: accent, ink, chin colour, battery colours, key family (Radiant raised radius 8 -> soft; Reflective flat radius 0 -> sharp), fret, and the finish (space-bar pulse and board breathing vs none). It cannot yet re-colour the key faces (they come from key style + colourway) or load Hyle's fonts.

## 7. Testing

| Test | Covers |
|---|---|
| `ThemePackTest` | parser, enums, bounds, unknown keys, contrast correction, translucent colours, overrides map, bundle/zip limits, traversal, zip bomb, no URLs |
| `ThemeDtcgTest` | DTCG import from `src/test/resources/hyle-tokens/` (Hyle's real files, Apache-2.0), alias cycles, shipped samples in sync |
| `ThemeRegistryTest` | built-ins as packs, register/ownership rules, store install/reload/delete/cap |
| `ThemeApplyTest` | identity when inactive, pixel equivalence (pack vs the same prefs by hand), landscape, Reduce motion, Settings picker (select, import result, 48dp delete) |
| `DeviceParityThemeRenderTest` | `-Dskinparity=1` renders of the samples, portrait and landscape |
| `SettingsHelpGuardTest`, `TranslationGuardTest` | no help prose; strings in hi/es/de |

Run one: `./gradlew :app:testDebugUnitTest --tests 'xyz.mdhv.clackpad.ThemePackTest'`. To try a pack by hand: Settings > Appearance > Theme > Import theme..., pick the file.
