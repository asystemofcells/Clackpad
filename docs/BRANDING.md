# Branding: asystemofcells

Clackpad is a daily cell of **asystemofcells** (https://asystemofcells.com), the maker's house of
small, quiet, on-device apps. The old address, mdhv.xyz, is retired from everything a user can
see or follow. This file records what changed, what deliberately did not, and how the three
house screens (About, The House, Licences) are fed.

The app stays fully offline. Nothing here adds network code: a tap on a link hands the URL to the
user's browser (`ACTION_VIEW`), exactly like the links that were already in About. The list of
apps and the licence texts are bundled files.

## What changed

| Where | Was | Now |
|---|---|---|
| About: hero | "Clackpad" + version only | adds the site's cell-type eyebrow, "DAILY CELL by asystemofcells", in Clackpad's #E8A33D |
| About: house | "More from asystemofcells" coverflow (Animalcules, Fonebrew, Nooz, Odyssey, Hyle; links to `mdhv.xyz/animalcules`, `fonebrew.app`, `asystemofcells.dev/Nooz`) | "The house" card: wordmark, tagline, a strip of the 15 apps, a row into the whole list ([`SuiteActivity`](../clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/SuiteActivity.kt)) |
| About: contact | `clackpad@asystemofcells.com` | `clackpad@asystemofcells.com` (confirmed by the owner; the site's /contact page lists only the Nooz address); plus a "Contact page" link |
| About: links | `https://mdhv.xyz`, `https://mdhv.xyz/clackpad/privacy` | https://asystemofcells.com, `/clackpad`, `/about`, `/privacy` |
| About: licences | ~25 inline links, 4 collapsible-by-(i) notices and 2 paragraphs | one row into the compact Licences list ([`LicencesActivity`](../clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/LicencesActivity.kt)) |
| Crash screens, health card "Share report", Crash History | `clackpad@asystemofcells.com` (three copies) | `HouseBrand.SUPPORT_EMAIL`, one constant |
| Typing > Personal Dictionary hint | example word `mdhv` | `asystemofcells` |
| Game screen cross-promo (`GameActivity.openUrl`) | `https://mdhv.xyz` | `https://asystemofcells.com` |
| Studio and Config Builder pages | no maker line | a one-line "Clackpad is a daily cell by asystemofcells" with a link to `/clackpad` |
| Privacy-policy target in `docs/privacy.md`, `docs/data-safety.md`, `clackpad/LAUNCH.md`, `README.md`, `STATE.md`, `SCOPE.md` | `https://mdhv.xyz/clackpad/privacy` (and `/data-safety`) | `https://asystemofcells.com/privacy`; the Data Safety form is filled from `docs/data-safety.md` (no hosted page) |
| Code comments (`keyboard.html`, `HorizKeebService`, `CasePainter`) | "the mdhv.xyz chin watermark" | "the chin watermark" |
| Drawable `ic_mdhv_real` | the old concentric "mdhv" mark | removed; `ic_house_mark` is the site's own favicon, redrawn as a vector |
| `NOTICE.md` | long prose, no index | tightened prose, a component index, and three entries that were missing (ML Kit/MediaPipe, Android libraries, sticker packs); every notice and licence text kept |

## What deliberately stayed

| What | Why |
|---|---|
| `applicationId` and `namespace` `xyz.mdhv.clackpad`, the Kotlin package directories, JNI symbol names (`Java_xyz_mdhv_clackpad_...`) | Changing the application id orphans every install and the Play listing. It is an identifier, not branding. `BrandingGuardTest` pins it. |
| FileProvider authority, SharedPreferences names (`clackpad_prefs`), preference keys, intent actions | Persisted data and external contracts. Renaming loses user settings. |
| The signing certificate subject (`CN=Clackpad, OU=mdhv, O=mdhv.xyz`, in `MERGE-HANDOFF.md` and `HANDOFF-PR7.md`) | It is the identity of the existing keystore. A different subject means a different key, which Play would reject as the upload key. The two handoff files are allowlisted in the guard test. |
| `docs/ARCHITECTURE_NOTES.md` row about the package | A historical brief-versus-reality table. |
| The keyboard's chin label `BALIGA` (`SkinTheme.chinLabel`, `ChinDotMatrix`, keyboard.html) | A skin element mirrored from the reference boards, not a web address, and the brief said not to touch skins. It is the maker's surname, so the owner may want to change it: it is one string, and Pro users can already engrave their own. |
| Git history, `github.com/mbaliga/...` links | Repository identity; the GitHub account did not change. |

## What the site gave us

Fetched from https://asystemofcells.com on 2026-10-28 (stylesheet `/_astro/_slug_.*.css`,
`favicon.svg`, the home page's roster, `/about`, each app page).

| Token | Value | Used for |
|---|---|---|
| name | `asystemofcells`, always lower-case, bold | wordmark on About and The House |
| tagline | "small, quiet apps, on your device" (the site `<title>`) | house card, The House masthead |
| stem line | "Cells interlinked within one stem." (About page headline) | house card, The House masthead |
| `--bg` / `--surface` | `#0b0b0c` / `#121212` | card surface `#121212` on the app's own black page |
| `--ink`, muted, faint | `#f0ede6`, 62 % and 34 % of it | text on the house screens |
| `--hairline` | `rgba(240,237,230,.12)` | card and chip borders |
| `--radius` | `10px`; status pills `999px` | cards, rows, chips |
| status colours | live `#3ddc84`, beta `#08fed5`, soon muted ink | status pill on each card |
| Clackpad accent | `#E8A33D` | the About eyebrow and links, Clackpad's tile |
| house mark | `favicon.svg`: ring and dot, `#e0a458` on `#0b0b0c` | `ic_house_mark` |
| type | Hyle Grotesk (Regular/Medium/Bold), Hyle Grotesk Plus for the brand, Hyle Print | **not bundled**: no licence to ship the font is on record. The app uses the system sans at the same weights and tracking. |

The app keeps its own dark theme; the house tokens appear only on the About house sections, The
House and Licences. No keyboard skin or colourway changed.

## The House (suite) data

`clackpad/app/src/main/assets/suite.json`, parsed by `SuiteData`. Grouped and ordered exactly as
the site: four cell types (Daily, Ambient, Maker, Connective tissue) from `/about`, apps in the
home page's roster order. 15 entries as of 2026-10-28. Status is the site's own word
(`beta`, `soon`, `live`) or null where the site states none (Tools, and the two apps it links out
to). Descriptions are the apps' `<meta description>` lines. A tap opens the app's page on the site
(or its own domain, for Animalcules and Fonebrew); installed-app detection is skipped because the
apps' package names are not known to this one.

To refresh (development time, never in the app):

```
node scripts/refresh_suite.mjs           # curls the site, rewrites suite.json
node scripts/refresh_suite.mjs --check   # exit 1 if the bundled copy is stale
```

Review the diff and commit. The script preserves the two hand-maintained fields, `play` and
`ageRating`, for every app already listed.

**Logo tiles are placeholders.** The apps have no published logos (the site shows blank cards
tinted with each app's accent), so a tile is a rounded square in the app's accent with its initial.
The two real marks the owner already ships in this repo are used: Clackpad's keycap and the
Animalcules icon. Replace a placeholder by adding a drawable and an id case in
`SuiteViews.realMark`.

Site oddities handled as the site has them: Fonebrew sits under Maker cells, Tools is the last
Maker card, and "Fonts" in the site footer currently returns 404 (not linked from the app).

### Store badge and age rating

"Play Store ratings as logos" means the **age (content) rating** Google Play shows for an app, drawn as
an icon ("12+") on the card's Google Play row. It is a neutral rounded-square mark, not any rating
board's artwork (those may be used only as the store supplies them).

The app has no network and the site carries no Play data, so nothing is looked up or invented. Each
app has a nullable `play` record and a nullable `ageRating` in `suite.json`, both hand-maintained and
preserved by `scripts/refresh_suite.mjs`:

```json
"play":      { "state": "none" | "beta" | "live", "url": null },
"ageRating": { "age": 3 | 7 | 12 | 16 | 18, "asOf": "2026-10-01" }
```

To show an app's icon, put the age its Play listing (or Play Console content-rating result) shows
into `ageRating`, with the date you read it. An age that is not one of those five tiers, or a record
with no date, is refused by the parser.

| `play` | Badge | Tap |
|---|---|---|
| `null` | no store row (state unknown, or not a Play product: a Figma plugin, the design system, a typeface, web tools, and the two apps the site links out to) | the card |
| `none` | grey "Google Play · Not yet" | the card |
| `beta` | "Google Play · Beta" | the recorded URL, else the app's page on the site (the site's "Join the beta" button has no URL) |
| `live` + `url` | green "Google Play · On Google Play" | the listing URL |
| `live` without `url` | shown as "Not yet" (a Play claim needs a listing) | the card |

An `ageRating` renders as the age icon at the end of the row, on any card that has a Google Play
row (`play` not null) and is not "Not yet". Otherwise nothing is drawn. **Only Clackpad's own card carries one** (the owner asked for Clackpad's alone): `3`, as of 2026-11-01. That value is the plan in `clackpad/LAUNCH.md` (content-rating questionnaire answered for Everyone / PEGI 3), not a result read back from Play; set it to whatever the Play Console actually assigns. Clackpad's own card is `beta`:
`clackpad/LAUNCH.md` describes the closed-testing track, and the site says beta; no listing URL is
recorded anywhere in the repo.

The glyph is a neutral play triangle in the row's colour next to the words "Google Play". It is not
the official Google Play badge or logo: Google's terms require the official artwork unmodified and
with set clear space, which a 14 dp inline glyph cannot guarantee.

## Licences & attribution

Settings > About > Licences & attribution is a compact list: six collapsible groups (Dictionary
data, Fonts, Graph, AI models, Stickers & art, Code), one row per component (name, licence tag,
one line on what it is for, chevron). A tap opens the full required text in a bottom sheet, with an
"Open page" button for the project's site. No paragraph appears on the list.

Nothing was dropped. Every component of the old screen and of `NOTICE.md` is a row
(`LicenceCatalog`), with its text under `assets/licences/` (WordNet, G6 and Inter use the files that
already shipped next to their data). `NOTICE.md` stays the legal source, with a component index.
`LicenceCatalogTest` fails if a row has no text or tag, if its text loses its copyright line, or if
`NOTICE.md` stops listing its id or carrying the same line.

To add a component: add a row to `LicenceCatalog.all`, put the full text under
`assets/licences/<id>.txt`, add a section and an index row to `NOTICE.md` that carry the row's
`copyright` line.

## Open questions for the owner

1. **Contact address.** `clackpad@asystemofcells.com` (the owner confirmed it: the house uses a
   catch-all and each app mails `<app-name>@`). One constant, `HouseBrand.SUPPORT_EMAIL`.
2. **Privacy policy.** The site has one house policy at `/privacy`, not a per-app page, so
   `/clackpad/privacy` no longer exists as a target. Note that the site's policy says the *website*
   counts page views (the app's zero-telemetry claim is unchanged and is stated on its app page).
   The Play listing needs a policy URL: `/privacy` works; a Clackpad-specific page would be better.
3. **mdhv.xyz is not gone.** The site's About page still lists it as "the making-of". The app no
   longer links to it.
4. **The chin label** `BALIGA` (above).
5. **Hyle Grotesk**: if the house font is licensed for app embedding, it can replace the system sans
   on the house screens.
