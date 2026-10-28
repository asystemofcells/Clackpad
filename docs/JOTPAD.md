# Jotpad — notes from the keyboard

Save a thought as a note from any app, find it in Notes, and watch the notes join up into a graph by
themselves. Fully offline: no network code was added (`scripts/audit_network_calls.sh` is unchanged).

## Storage

One UTF-8 Markdown file per note in the app-private `filesDir/notes/` (`NoteStore`). Export is "copy the folder".

- **Name / id:** `yyyyMMdd-HHmmss-slug.md` — the stamp is the creation time in **UTC**; the slug is the title,
  lower-cased, at most 40 chars. A clash appends `-2`, `-3`. Modified time is the file's own.
- **Body:** exactly what the editor shows. A bare jot has **no front matter**.
- **Optional front matter**, only for notes that need it, only these keys, only when the first line is `---`:
  ```
  ---
  title: ideas.md
  source: content://com.android.providers.../ideas.md
  from: 20261001-090000-lisbon-trip
  ---

  body...
  ```
  `title` (an imported file keeps its name), `source` (where "Save back" writes), `from` (the note this was split
  from). A file whose YAML has any other key is left alone — it is just body text.
- **Atomic writes:** temp file in the same folder, fsync, atomic rename. On open, a `.tmp` beside a real note is
  a discarded half-write (deleted); a `.tmp` with no note is promoted (a new note that died before its rename).
- **Delete = move to `.trash/`**, purged after 7 days; Undo moves it back. One monitor serialises every operation.
- **Limit:** a note over 2 MiB is refused.

## Grammar (`NoteText`)

| Thing | Rule |
|---|---|
| Title | first line with text, minus a leading `#`..`######` heading marker, ≤ 80 chars. `#idea` glued to a word is a tag, not a heading. |
| Link | `[[Title]]` or `[[Title|alias]]`; matched to a note title ignoring case and whitespace runs. Oldest note owns a shared title. No match → a **stub** node. |
| Tag | `#word` of Unicode letters/digits/`_`/`-`, at least one letter, `#` at the start or after whitespace/`( [ { " '`. So `C#`, `url#anchor`, `#2024` and `# Heading` are not tags. Case-insensitive. |
| Code | fenced blocks and `inline code` are ignored for tags and links. |

Search is a plain substring scan over title, body and tags (all terms must match; `#term` matches tags only).
`search-core` was **not** used: it is a `kotlin("jvm")` module on a version-catalog alias this app's build does not
define, so taking it would mean new settings/plugin wiring in a shared build file; for a personal notebook a scan
is instant.

## Capture from the keyboard

- **Save field as note** (`doJotSaveField`): selection, else text before + after the caret. Field untouched unless the
  explicit option `jot_clear_field` (default **off**) is on. Confirmation + **Undo**; Undo deletes the note and, if
  the field was cleared, commits the text back.
- **Quick jot** (`KeyboardSearchKind.JOT`): reuses the board's query mode — every key goes to a buffer shown in the
  strip band (`NativeKeyboardView.openSearch`), the results row holds **Save ✓**; Enter also saves. Buffer cap 2000
  chars (a search term's is 48). ✕ / Back with text asks **Discard ✕ / Keep typing** (a second ✕ discards). A forced
  close (field change, panel opening, keyboard hiding) **saves** the buffer instead of dropping it. After saving, the
  band reads *Saved “…”* with **Undo / Done** (auto-dismiss 6 s); a key pressed there is ordinary typing into the field.
- **Entry points:** the Jot Tools tab (nav-deduped like every tab: hidden from the nav when the Trackpad Row has a
  `jot` icon; listed in the landscape side column always; not in the default `hfixed` seven); the `jot` Trackpad Row
  token (tap opens the tab, **hold saves the field**); the **Note** button in the trackpad edit sheet's Clipboard row
  (the selection toolbar); Settings ▸ Notes; launcher long-press shortcuts *Notes* and *New note*; Share-to-Clackpad.
- **Privacy:** refused — and nothing is read — when the keyboard's own learning gate says private: password fields,
  `IME_FLAG_NO_PERSONALIZED_LEARNING` (incognito), `TYPE_TEXT_FLAG_NO_SUGGESTIONS`, force-incognito apps and
  never-learn apps (`currentPrivateMode || currentNeverLearnField || isSensitiveField`). Quick jot is refused there
  too. Chosen deliberately strict; the cost is that launcher search boxes and username fields (no-suggestions) refuse.

## The Notes screen and graph

`NotesActivity`: list newest-first grouped by creation day, title + snippet + tags, search, long-press delete with
Undo bar, New, Open file, **List | Graph** toggle. `NotesGraphActivity` hosts the graph.

### Graph = the shared `word-graph` page, fed notes

Reused unchanged from `shared-libraries/word-graph/assets`: `graph.html` (patched at serve time, below),
`vendor/g6.min.js`, `vendor/g6-LICENSE.txt` (shown in Licenses & Attribution). Not used: the WordNet TSVs.
The host (`NotesGraphHost`) answers the library's four fake hosts: `notes.wordgraph.local/index.html` (the page),
`graph.wordgraph.local/{nodes,edges,words}.tsv` (generated), `vendor.wordgraph.local/g6.min.js` (asset),
`dict.wordgraph.local/defs/{a-z,_}.txt` (note excerpts). Every response, 404s included, has
`Access-Control-Allow-Origin: *`; a bad path under our hosts is 404, never `null`.

TSV mapping (`NoteGraph` / `NotesGraphData`, identical line shapes to the library's files):

| File | Line | Notes |
|---|---|---|
| `nodes.tsv` | `label TAB pos` | id = zero-based line number; labels unique (`Same`, `Same (2)`), tabs/newlines/RS/US flattened, never empty. pos: `n` note (blue circle), `a` stub (green triangle), `v` tag hub (amber diamond) |
| `edges.tsv` | `idA,code,idB` (base 36) | `h` `[[link]]` linker→target (grey arrow); `s` note—`#tag` hub, only for tags used by ≥ 2 notes (green dashed); `m` split-from child→parent (amber arrow) |
| `words.tsv` | `lower-label TAB id` | the page's `?word=` lookup |
| `defs/<l>.txt` | `lower-label TAB n US excerpt` | shard = first letter a-z, else `_`; excerpt ≤ 280 chars. `n US` keeps a leading `=` from reading as an alias |

### What had to be added, and why (`NotesGraphPage`)

The page could not be driven unmodified: WordNet wording everywhere, no way to hand a tapped node back to the host,
`a-z`-only gloss shards (titles starting with a digit, emoji or other scripts would have no excerpt), an empty
landing view without `?word=`, and ego-network only. Instead of forking its 719 lines or vendoring another library,
`NotesGraphPage.patch` applies ~25 **exact-string replacements** to the library's own `graph.html` at serve time,
~35 added lines in all: wording/legend; an **All** button and `?all=1` (whole graph: every node is a seed of a
0-hop `egoNetwork`); an **Open note** panel button calling `window.ClackpadNotes.open(id)` (stub → "Write this
note", tag hub → hidden); substring title search (clusters appear as the page's own sense chips); `_` shard;
`innerHTML` of a note title replaced by `textContent` (titles are user text and the page has a host bridge); a phone
CSS tweak. Each anchor must match exactly once or `patch` returns null and the unmodified page is served (ego-network
by `?word=`, no Open-note). `NotesGraphPageTest` pins every anchor against the vendored file. The behaviour half of the patch (everything except the wording) now lives in `GraphPagePatches`, and the host takes a `WordGraphFeed`, so the Analytics word graph (`docs/ANALYTICS.md`) reuses both unchanged; `NotesGraphPage.REPLACEMENTS` is the same list as before.

Tap a node → the library's panel shows the excerpt; **Open note** opens the editor. **Limitations of the shared tool
for this use:** layout/cap constants are the library's (`NODE_CAP` 120 applies to non-seed growth only, so *All* shows
every note but a very large notebook gets slow); the lookup is by exact or substring *title*, not full text; rapid
re-renders (typing two searches within a second) make G6 log `Node not found` console errors — **the unmodified page
does the same** (reproduced against the WordNet data); no native selection of several nodes.

## Files

`NoteOpenActivity` (exported, invisible) accepts VIEW of `text/plain`, `text/markdown`, `text/x-markdown`
(`content:`/`file:`) and `application/octet-stream` named `*.md`/`*.markdown`, and SEND of those types — a file
(`EXTRA_STREAM`) or plain text (`EXTRA_TEXT`, a "Share to Clackpad" from WhatsApp etc.). The **Open** button uses
`ACTION_OPEN_DOCUMENT` (`text/*`, octet-stream, x-markdown; `.md` is also accepted by extension).

- Guards: > 2 MiB refused with a message (never reads more than 2 MiB + 1); UTF-8 with or without BOM, UTF-16 with BOM;
  a NUL byte in the first 8 KiB or invalid UTF-8 is refused (no mojibake, no crash); CRLF → LF.
- An imported file becomes a note titled with its **file name**, `source:` = its Uri. Re-opening the same source opens
  the existing note instead of duplicating or overwriting it.
- **Save back** (editor ⋯ menu, only for imported notes): writes the text to the same Uri (`"wt"`), using the
  persistable read+write grant requested at pick time. A one-shot grant (file manager VIEW) usually cannot write; the
  editor then says so and offers **Export as .md** (`ACTION_CREATE_DOCUMENT`).

## Tests

`NoteTextTest`, `NoteStoreTest`, `NoteGraphTest`, `NotesGraphPageTest` (patch + hosts), `NoteImportTest` (decoding,
capture rules, day grouping), `NotesScreensTest` (list, import, door, manifest), `NoteEditorActivityTest`,
`NotesGraphActivityTest`, `JotSettingsTest`, `HorizKeebServiceJotTest` (capture through the real board and an
InputConnection), `JotEntryPointsTest`; renders `DeviceParityJot*RenderTest` (`-Dskinparity=1`).
`scripts/notes_graph_check.mjs` loads the real patched page and vendored G6 in headless Chromium with the generated
data and screenshots it (needs the `NotesGraphFixtureTest` output).
