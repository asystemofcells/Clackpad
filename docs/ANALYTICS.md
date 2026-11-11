# Analytics & Trends — what the keyboard has noticed, on this phone, only if you ask

The third section of the app, beside **Customization** (Settings) and **Dictionary & Thesaurus**: your typing speed, favourite
words, the spelling mistakes you keep making, what you keep looking up, where you type, the languages you mix, your own
words and tools, and a word graph. Three sections, three reasons to open Clackpad.

**It is off until you turn it on.** Fully offline: no network code was added (`scripts/audit_network_calls.sh` still reports the
same 25 allowlisted call sites, and `AnalyticsBoost`'s words never reach `RemoteAi`).

## Privacy, in one table

| | |
|---|---|
| Default | **Off.** First visit to Analytics shows one short screen with no scrolling (three lines: on this phone only, never in password/incognito fields, delete or export any time; the "also remember which words" switch, off; "Turn on analytics" / "Not now"). The full detail is this document and Settings > Privacy. Nothing is recorded before that. |
| Two levels | **Counts** (the master switch): numbers only. **Words** ("Remember which words", separate, off by default): the actual words. |
| Where | One SQLite file, `databases/analytics.db`, and one preferences file, `clackpad_analytics.xml`, in the app's private storage. |
| Backup | **Excluded** from Auto Backup and from device-to-device transfer (`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`): a restored phone starts with analytics off and asks again. Everything else is backed up exactly as before (the rules only exclude). |
| Leaves the device | Never, except through the **Export** you press (save to a file you choose, or the share sheet). |
| Delete | **Delete all analytics data** (Analytics ▸ Your data, and Settings ▸ Privacy): removes the database *file* (secure-delete is on, auto-vacuum is on; no free pages with old words survive) and the dismissed/snoozed tips. **Delete word-level data only** keeps the counts. Turning the master switch off drops anything queued and stops recording; data already stored stays until you delete it. |

### Never recorded

Nothing at all — not a word, not a keystroke, not a speed sample, **not even a session for that app** — in:

- password fields (text, visible, web and numeric password), incognito fields (`IME_FLAG_NO_PERSONALIZED_LEARNING`: Chrome/Firefox
  private tabs), no-suggestions fields (`TYPE_TEXT_FLAG_NO_SUGGESTIONS`: launcher search boxes, usernames, code boxes);
- apps on Settings ▸ Privacy's **force incognito** or **never learn** lists (and their sub-packages);
- Clackpad's own screens (they are not an app row).

The gate is `JotCapture.blocked(currentPrivateMode, currentNeverLearnField, isSensitiveField)` — the same one Jotpad uses — handed to
the collector at every field start (`AnalyticsCollector.onFieldStart`). Until a field has started, the collector is blocked.
Also never recorded: message text, keystroke order or timing (only a per-day active-minutes total), clipboard, dictation, anything
about which words followed which. A word is a **count per word per day** (`wn`/`w` rows), not a log.

## What is recorded, and what each number is computed from

Storage is one table `c(day, k, s, n)` of counters, local-day buckets; plus `t` (typing-test / game results) and `meta`.
`AnalyticsKeys` names every key.

| Metric | Key(s) | Computed from |
|---|---|---|
| Typing speed (WPM) | `tc` (net characters), `tms` (active ms), `tbest` (best burst x10) | `WpmMath.Meter`, fed on every key tap by `HorizKeebService.nativeListener.onChar` / `onBackspace`. WPM = characters / 5 per minute of **active** typing. A gap over **2 s** adds no time and ends the burst; the first key of a burst only starts the clock; a backspace takes one character back off (never below zero), so a corrected word counts once at its final length while the time still counts. A day needs ≥ 20 characters and ≥ 15 s of active typing to have a WPM, else "not enough to measure". "Best burst" = best run of ≥ 15 characters over ≥ 3 s. Swiped words and suggestion taps are **not timed**, so they are not in WPM. Trend arrow: mean of the last 7 days vs the 7 before (±3% = steady). |
| Speed tests | table `t`, kind `speedtest` | `TypingGameActivity` (the plain typing speed test that already existed): net WPM, gross WPM, accuracy, seconds. |
| Typing game | table `t`, kind `game` | `GameActivity` (Clackpad Culture): `game.html` calls the new `GameBridge.reportRun(score, wpm, accuracy, seconds)` at game over. Kept only while analytics is on. |
| Words typed | `wn` (all), `w` (word-level) | `NativeTypingEngine.onWordFinalised` after the same gate the vernacular learner uses, for words that survived; the corrected word for an autocorrect; a glided word; a suggestion tap. A reverted fix moves one count from the fix back to the typed word. Words are lower-case letters/apostrophes/hyphens up to 32 characters (no digits, URLs, handles). |
| Most-used words | `w` | Top 25 over the chosen range (7/30/90 days). Very common words ("the", "to", "and") are hidden by default (switch in the Your data tile; exports include them). |
| Spelling mistakes | `mx.a`/`mx.r` (typo `US` fix), `mx.an`/`mx.rn` totals | `NativeTypingEngine.applyCorrection` (a **spelling** fix; casing and brand fixes such as `iphone` -> `iPhone` are not mistakes) and the two revert paths (chip tap, backspace). "Fix kept %" = (fixed - reverted) / fixed. **Only mistakes autocorrect acted on are known**: a typo the keyboard did not touch is invisible. | The pairs feed **My corrections** (`UserCorrectionsActivity`, opened from the Mistakes tile's "Edit corrections"): the user edits, deletes or adds the fixes; a rule fix is recorded here like a built-in one, and with word-level analytics off the screen shows only the user's own rules and Never Correct words.
| Lookups & searches | `lk` (term), `lk.k` (kind) | Define / Similar sheet (`doOpenDefineSheet`, also the keyboard's dictionary search), the Dictionary tab (`ToolsTabDefine`), the Dictionary screen. The same term within 30 s is one lookup. |
| "You keep looking this up" | derived | A term looked up **≥ 3 times in the last 7 days** (today and the 6 before) becomes a slim banner with *Add* (to my words) (`user_words`, the personal dictionary), *Note* (save as note; Jotpad's `NoteStore`, with the WordNet gloss), *Snooze* (a week), *Dismiss*. Dismissals/snoozes live in `clackpad_analytics.xml`. A spelling-habit banner appears for a typo fixed ≥ 3 times. |
| Apps | `ap.s` (sessions), `ap.w` (words), `sess` | `EditorInfo.packageName` at `onStartInputView` — **no `PACKAGE_USAGE_STATS`**, no new permission. One session each time the keyboard opens in an app (a field restart such as pressing Send is not one; a second field in the same app within 60 s is not one; hiding the keyboard resets). Names and icons come from `PackageManager`; the manifest `<queries>` declares only "apps with a launcher icon" (not `QUERY_ALL_PACKAGES`); if a name cannot be read the package name is shown. |
| Language spread | `lang` | `LangGuess`: script first (Devanagari, Cyrillic, Han, Kana, Hangul, Arabic, Greek, Hebrew, Thai...), then the keyboard's English dictionary, then the second language's common-word list (`dicts/lang_<code>.json`, ~60-90 function words each — **not a lexicon**), else "not recognised". The English dictionary is generous (118k words) and also contains many words of other languages, so those count as English; a second language is under-counted. Your own words are never labelled English. A heuristic. |
| Your own words and touches | `emo`, `snp`, `emo.n`, `gif.n`, `stk.n`, `snp.n`, `mac.n`; the Vernacular learner's `learned_words`; `user_words` | Words the learner promoted (typed ≥ 3 times), your personal dictionary, slang and loan words matched against `chat_words_en.txt` / `loan_words_en.txt`, shortcuts expanded (`NativeTypingEngine.applySnippet`), emoji (`EmojiCatalog.recordRecent`), GIFs/stickers inserted, macros run, and fixes you reverted ("what you insist on"). |
| Habits & savings | `sess`, `wn`, `sg`, `sgs`, `keys`, `bs` | Sessions per day (14 days), streak = consecutive days with ≥ 1 word (alive if today has none yet), keystrokes saved = letters a suggestion tap typed for you (`word.length - typed prefix`), as a share of what you would have typed. |

## Bounds (it cannot grow without limit)

- Days older than **90** are rolled once a day into one "older" bucket (counts summed, best burst max-merged).
- Per-key caps keep the highest counts: 500 words/day, 4000 rolled; 150 typo pairs/day, 1000 rolled; lookups, emoji and shortcuts similarly (`AnalyticsStore.CAPS`).
- File size cap **4 MiB**: past it the caps are tightened and the file vacuumed. At most 500 test/game results kept.
- Writes are one transaction per batch: a crash or a failing statement leaves the previous state.
- The collector's queue is capped at 6,000 events; beyond it new events are dropped.

## On the typing path

The collector must never slow or break typing:

- **Key path** (`onKey`/`onBackspace`): one volatile boolean read and a few `long` additions in `WpmMath.Meter` — no allocation, no lock, no I/O, nothing queued. Every 60 keys (and at field change / keyboard hide) the totals are handed over as **one** small event.
- **Word-boundary rate** (word, fix, lookup, emoji ...): one small queue add.
- A single background thread (`clackpad-analytics`) drains the queue into the store: 20 s after the first pending event, when 96 events are waiting, and when the keyboard hides (`onFinishInputView`, `onWindowHidden`, `onDestroy`).
- Every public method is wrapped: a failure (a throwing store, clock...) is logged and swallowed. Tested: a collector whose store throws leaves the typed text exactly as typing alone would.

## Export

Analytics ▸ Export (header, and in the Your data tile): **JSON** (full structured dump) and **CSV** (daily WPM, top words, mistakes, apps, languages, tests; or all in one file under `# section` headings), each **saved** with `ACTION_CREATE_DOCUMENT` (you choose where) or **shared** with `ACTION_SEND` (a copy in `cache/exports/`, shared with a one-shot read grant through the FileProvider, deleted when an hour old on the next export or visit).

JSON: `{ meta, summary, raw }`. `meta` has a README sentence, `schemaVersion` (1), `appVersion`, `generatedAt`, `level` (`counts-only` / `word-level`), `containsWords`, the summary range and the first/last day with data. `summary` is what the screen shows. `raw.rows` is every counter row `[date | "older", key, sub, n]` and `raw.tests` the results — lossless. CSV is RFC 4180 (CRLF, quoted commas/quotes/newlines), UTF-8 with a byte-order mark, and cells that start with `= + - @` get a leading apostrophe so a spreadsheet cannot run them.

## Word graph

`AnalyticsGraphActivity` hosts the **same shared page** as the Notes graph (`shared-libraries/word-graph/assets/graph.html` + vendored `g6.min.js`), through the same fake hosts (`NotesGraphHost`, now taking a `WordGraphFeed`) and the same serve-time exact-string patch (`GraphPagePatches`, extracted unchanged from `NotesGraphPage`, so a library update that moves an anchor fails both screens' tests together). No new graph engine, no other library.

Nodes: words you type (blue circle), your own words (green triangle), misspellings (pink ellipse), a "your words" hub (amber diamond). **Size follows frequency** (log-scaled tier 1-9, written as `n7`/`r3` in the `pos` column) and the busiest words get a **gold ring** — two small additions to the page's own style functions (`AnalyticsGraphPage`, 4 replacements). Edges: typo -> the word autocorrect made of it (grey arrow), typo -> the same word again in amber when you reverted the fix ("you kept your spelling"), own word -- hub (green dashed). Tap a node: the library's panel shows its numbers ("Typed 142 times", "Autocorrect changed 'teh' to 'the' 31 times ... the fix stuck 93%") and **Look up in Dictionary** (`window.ClackpadWords.open(id)`) opens the Dictionary. At most 60 words + 25 typos and their corrections.

What the shared tool cannot do here: edges are unweighted (one thickness), there is no hover tooltip (the numbers are in the tapped node's panel), the force layout cannot be pinned or sorted (positions differ each time), it caps non-seed growth at 120 nodes (All shows everything, the graph is capped below that), and words that are neither typos nor personal float as unconnected bubbles — there is no co-occurrence data to link them, deliberately (that would be a log of what follows what). Proven in headless Chromium by `scripts/analytics_graph_check.mjs`.

## Using your words to improve suggestions and on-device AI

Opt-in, **off by default**, needs the master switch **and** word-level **and** its own switch ("Use my frequent words").

- **Data API**: `AnalyticsStore.topWords(n)` — raw (word, count) pairs.
- **(a) Suggestions**: `NativeTypingEngine.buildCandidates` appends `AnalyticsBoost.matches(prefix, 3)` to the **existing `promoted` input** the Vernacular learner already uses (same cap of three together), after the learned words. With the switch off the expression is exactly what it was; `NativeSuggest`, `NgramModel`, `ngram_en.bin` and the scoring are not touched, so the prediction benchmark does not move.
- **(b) AI prompts**: `AnalyticsBoost.vocabularyHint()` — one sentence naming up to 20 words ("keep them spelled exactly as written") — is appended to the **system prompt** of the two **on-device** engines, `LocalGgufAi` and `LocalModelAi` (`rewrite`, `complete`). `RemoteAi` (bring-your-own-key), `RemoteGif` and the ML Kit `AiEngine` never reference it; a test pins that.
- Picked words: count ≥ 5, length ≥ 3, not a very common word, plausible; at most 60 kept in memory.

## Where it lives in the app

- **Three sections** on Config's home: a band of three tiles (Customization — selected, inert; Dictionary & Thesaurus; Analytics & Trends), plus an "Analytics & Trends" row beside Dictionary and Notes. **No new launcher Activity**: `SettingsActivity` stays the launcher, so the launcher shortcuts, the file-manager config import, the `section`/`anchor` deep links (a new `section=analytics` opens the screen) and the live preview are untouched. The Analytics header carries a Config | Word | Trends pill.
- **Settings ▸ Privacy ▸ Analytics & Trends**: the three switches, *Open Analytics & Trends*, *Delete all analytics data*. These live in `clackpad_analytics`, not `clackpad_prefs`, so they are not part of a Config export/import and not restored from a backup.

## Tests

`AnalyticsStoreTest` (counting, day buckets, roll-up, caps, size cap, atomicity, corrupt file, delete-all, delete-word-level), `WpmMathTest`, `LangGuessTest`, `AnalyticsCollectorTest` (every gate, queue, dedupe, key path), `HorizKeebServiceAnalyticsTest` (through the real service, real taps and InputConnection: words, typo -> fix, revert, sessions, language, suggestion taps, and nothing in password/incognito/no-suggestions/never-learn/force-incognito/master-off, hot path, failing collector), `AnalyticsInsightsTest`, `AnalyticsReportTest`, `AnalyticsExportTest`, `AnalyticsChartsTest`, `AnalyticsActivityTest` (consent gate, off, empty, populated, actions, switches, delete, export save/share, 48 dp targets, landscape and 288 dpi), `AnalyticsGraphTest` / `AnalyticsGraphActivityTest` (TSV formats, anchors pinned to the vendored file, host 404 + CORS, bridge), `AnalyticsBoostTest`, `AnalyticsEntryPointsTest` (home tiles, search, deep link, Privacy switches, manifest, backup rules, share folder); renders `DeviceParityAnalyticsRenderTest` (`-Dskinparity=1`); `AnalyticsGraphFixtureTest` + `scripts/analytics_graph_check.mjs` for the Chromium proof.

## Dashboard layout

A row of four KPI tiles (words, WPM with week-on-week delta, sessions, mistakes fixed; two by two under 360 dp), a 7d/30d/90d segmented control with the Word graph link, then a grid of compact chart tiles (Typing speed, Top words, Apps, Languages, Mistakes, Lookups, Tests, Own words, Activity): 1 column under 360 dp, 2 from 360 dp, 3 from 600 dp (tablets, landscape). Each tile is a 1-3 word title, a chart and at most one short caption; an empty tile says "No data yet". Per-tile CSV links were dropped; Export covers every table.
