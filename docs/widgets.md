# Home-screen widgets

Clackpad ships five standard Android App Widgets (`AppWidgetProvider` + `appwidget-provider` XML +
`RemoteViews`), so any launcher can host them: Pixel Launcher, One UI, Nova, Orrery Home. Each one has a
row, a small, a medium and a large layout and draws only the app's real data: the Wordbook (Leitner deck) and the
bundled WordNet dictionary.

Built 2026-11-04. Everything below compiles and its logic is unit-tested on the JVM; **nothing here has been
seen on a phone yet.** The owner-verify list at the end is what a device has to confirm.

## The five widgets

| Widget (picker name) | Provider | Template | Default size |
|---|---|---|---|
| Clackpad: Review & Word of the Day | `ClackpadWidgetProvider` (the original, unchanged name and XML) | `card` | 3x2 |
| Clackpad: Word of the Day | `WordOfDayWidgetProvider` | `card` | 3x2 |
| Clackpad: Due Cards | `DueDeckWidgetProvider` | `list` | 4x2 |
| Clackpad: Leitner Boxes | `LeitnerBoxesWidgetProvider` | `progress` | 4x2 |
| Clackpad: Look Up | `LookupPadWidgetProvider` | `pads` | 4x2 |

All five resize down to one row (`minResizeWidth` 110dp, `minResizeHeight` 40dp) and up without limit.

### 1. Review & Word of the Day (`card`)

The original widget, kept under the same class name, manifest entry and provider XML file name
(`res/xml/clackpad_widget_info.xml`), so widgets already on someone's home screen keep working. That file's
attributes changed so it resizes (`updatePeriodMillis` 0, a loading `initialLayout`, `previewLayout`,
`targetCell*`, `minResizeHeight` 40dp).

- **Shows:** if a card is due, the most overdue word (the prompt only, never the gloss) and how many are due.
  Otherwise today's word of the day with its meaning.
- **Row and small:** the word, and a label (`REVIEW · 3 DUE` or `TODAY'S WORD`) beside it or under it.
- **Medium:** the word, up to three body lines ("Tap to recall it in Review · as of 14:05", or the first sense),
  then the due count (or the date). No label: two columns have no room for one.
- **Large:** adds the label and the card's box and the "as of" time ("Box 2 of 5 · as of 14:05") and Review / Wordbook buttons
  on the review face; a second sense, the "also" words and Look up / Word graph buttons on the word-of-the-day
  face.
- **Data:** `Wordbook.loadEntries` → `WidgetDeck.reviewFace`; `WordOfDay.pick` → `WidgetWordCard.from`. The
  lenient Wordbook read is deliberate: an unreadable Wordbook has no due card, so this widget falls through to
  the word of the day, which claims nothing about the Wordbook.
- **Tap:** review face → `ReviewActivity`; word-of-the-day face → `DictionaryActivity` on that word.
- **States:** review / word of the day / error (row and small: "Not loaded" over "Today's word"; medium and large add
  "Today's word couldn't be loaded. Tap to open the dictionary.") / withheld (a due word that fails the
  headword filter, or any due word while Settings › Privacy "Widgets: counts only" is on, shows "A card is due"
  and the count).

### 2. Word of the Day (`card`)

- **Shows:** today's word, always (the original widget swaps to Review when a card is due; this one doesn't).
- **Row and small:** word and "Today's word". **Medium:** the word, its first sense and the date it belongs to.
  **Large:** + the label, a second
  sense, up to six "also" words (or "opposite" words when there are none), and Look up / Word graph buttons.
- **Data:** `WordOfDay.pick` (deterministic per local date, from `assets/dict_full_en.txt` and `assets/defs`).
- **Tap:** card → Dictionary on the word; Word graph → `GraphActivity` on the word.
- **Stale:** the printed date is the card's "as of": if the midnight redraw runs late, the card still says which
  day's word it is. Error state as above (row and small: "Not loaded", never a word).

### 3. Due Cards (`list`)

- **Shows:** the review queue. Due cards first, most overdue first (the order Review works through), then the
  cards coming up, soonest first.
- **Row:** `3 due now`, `Next: Fri` or `No cards yet`, beside "Due cards".
- **Small:** one number and a word: `3 due now` with "Tap to review", or `0 due now` with "Next: Fri", or
  `0 cards` / "No cards yet".
- **Medium:** header with the due count (or "Nothing due"), three rows and an "as of 14:05" footer. **Large:**
  five rows and a footer: "24 cards in your Wordbook · as of 14:05". The rows clip first; the footer stays.
- **Rows:** a shape for the state (● due, ○ coming up; TalkBack hears "due" / "coming up"), the word, then words:
  "due · Box 2" for a due card, the day it comes up for the rest ("14:00", "tomorrow", "Fri", "12 Nov").
  These are calendar labels, not countdowns, so they stay true between redraws.
- **Data:** `Wordbook.loadEntriesStrict` → `WidgetDeck.summary` / `WidgetDeck.rows`. The strict read throws on a
  stored Wordbook that isn't a JSON array, so a corrupt one shows the error face instead of "No cards yet".
- **Tap:** anything due → `ReviewActivity`; nothing due → `DictionaryActivity` (the Wordbook list).
- **States:** empty ("No cards yet. Look up a word in the Dictionary and it joins your deck."), nothing due,
  error ("Couldn't read your Wordbook."), withheld words counted ("1 word not shown"), counts only ("Words are
  hidden on the home screen. Change it in Settings › Privacy.", with the count and "as of" still shown).

### 4. Leitner Boxes (`progress`)

- **Shows:** how the Wordbook is spread across the five boxes (box 1 daily, then every 3, 7, 14, 30 days,
  `Wordbook.intervalDays`). Counts only, no words.
- **Row:** "5 of 24", "in box 5". **Small:** the same and a bar. **Medium:** one column per box (count over "Box n"), then the
  box-5 bar and "5 of 24 in box 5". **Large:** a row per box ("Box 2 · every 3 days", bar, count; label and bar
  split 6:3) and a footer "3 due now · as of 14:05".
- Every bar sits next to its number and has a spoken description ("Box 2: 6 of 24 words").
- **Data:** `Wordbook.loadEntriesStrict` → `WidgetDeck.summary` (a corrupt Wordbook is the error face).
- **Tap:** anything due → Review; otherwise → Dictionary.
- **States:** empty ("No words yet"), error, as above.

### 5. Look Up (`pads`)

- **Shows:** the Dictionary's search bar and one-tap pads. A widget cannot hold a text field, so the bar opens
  `DictionaryActivity` with `EXTRA_FOCUS_SEARCH`: search field focused, keyboard up. Nothing typed passes
  through the widget.
- **Row** (one launcher row, three or more columns): the look-up bar alone. **Small** (two columns): one pad, the
  search icon over "Look up". Either is one tap target. **Medium:** + Review, Wordbook, Graph. **Large:** + Typing
  (the speed test), Culture (the game), Keyboard (Clackpad settings). Pads are at least 56dp tall and grow with
  the font scale (`wrap_content` over a `minHeight`), so the label under the icon is not cut off at 1.3-2x.
- The bar opens the Dictionary with `SOFT_INPUT_STATE_VISIBLE`: the keyboard comes up on that forward navigation
  only, not again every time the Dictionary regains focus (back from Review or Graph, a dialog closing).
- **Data:** today's word only, so Graph opens the word graph on it (an empty graph search if the dictionary
  assets can't be read).
- The games keep no state a widget could show (the typing test stores nothing; Culture's state lives in its
  WebView), so they are pads here rather than widgets of their own.

## How they work

- **Pure logic** lives in `WidgetModels.kt` with no `android.*` import: size classes and breakpoints
  (`WidgetSizing`), the headword filter (`WidgetPrivacy`), Wordbook summaries (`WidgetDeck`), calendar labels and
  the next redraw time (`WidgetTime`), the word card (`WidgetWordCard`). `WidgetModelsTest` (JUnit) covers
  it, including a check that the layout choice matches the launcher's own pick at every size from 0 to 700dp
  and one that the breakpoints leave the measured room for each layout's labels.
- **Sizes.** API 31+: each update is a `RemoteViews(Map<SizeF, RemoteViews>)` with all four layouts and the
  launcher switches between them without waking the app. API 28-30: the provider reads
  `OPTION_APPWIDGET_MIN_WIDTH` × `OPTION_APPWIDGET_MAX_HEIGHT` and redraws in `onAppWidgetOptionsChanged`.
  Breakpoints follow what each layout needs to fit at 1x font scale, in dp (the reasoning is in the comment
  on `WidgetSizing`):

  | Widgets | Medium from | Large from | Why |
  |---|---|---|---|
  | cards | 120 × 117 | 200 × 218 | three lines of meaning and the date; header, senses, related words and two buttons |
  | Due Cards | 200 × 130 | 200 × 196 | a row's word next to "due · Box 2"; medium has the "as of" footer |
  | Leitner Boxes | 240 × 120 | 260 × 190 | five ~42dp columns ("Box 5", a 3-digit count); "Box 5 · every 30 days" |
  | Look Up | 240 × 136 | 240 × 200 | three pads with "Wordbook" whole up to ~1.15x, smaller above that; rows that can grow |

  The medium and large heights grow with the system font size (`WidgetBreakpoints.forFont`), so at a large font a
  widget steps down a layout instead of cutting a line in half. Above 1.15x the small Due Cards and Leitner Boxes
  drop their name and the word cards say "Today".

  One launcher row upright (about 100dp) is small, on its side (about 51dp) the row layout; two or three columns of Due Cards, Leitner Boxes or Look Up
  get the small layout; on a typical phone a 4x2 widget may already get the large layout, because it fits.
- **Reading** happens in `onUpdate` on a worker thread under `goAsync()` (`ClackpadWidgetBase`): a
  SharedPreferences read, and for the word of the day a 1 MB asset read. Nothing is cached, so nothing new is
  written to disk or backed up.
- **Pushed, not polled** (`updatePeriodMillis="0"` everywhere, including the original widget, which used 30
  minutes). `ClackpadWidgets.refreshAll` sends each provider an explicit `APPWIDGET_UPDATE`; it runs after every
  Wordbook write (a lookup, a removal, clearing the Wordbook, grading a card in Review) and after a Settings
  config import, version restore or "Restore Defaults", all of which can rewrite the `wordbook` pref.
- **Boundaries.** After each redraw one inexact, non-waking alarm (`AlarmManager.setWindow`, `RTC`, a 10-minute
  window, no exact-alarm permission) is set for the next local midnight or the next card falling due, whichever
  comes first, so the redraw lands within about 10 minutes of the boundary once the phone is awake. (A plain
  `set` would let it drift by 75% of the lead time: up to an hour on Android 12+, without limit on 9-11.) It lands
  in the non-exported `WidgetRefreshReceiver`, which also redraws on `TIME_SET`, `TIMEZONE_CHANGED` and
  `LOCALE_CHANGED`. The alarm is cancelled when the last Clackpad widget is removed. After a reboot the system
  sends placed widgets an `APPWIDGET_UPDATE` itself, which re-arms it; no `BOOT_COMPLETED`, no new permission.
- **Taps** are explicit, immutable `PendingIntent`s into the app's own activities (request code = widget id ×
  16 + slot, so two words never share one). `FLAG_ACTIVITY_CLEAR_TOP` makes a tap land on what it names even if
  that screen is already open on another word; screens that only need to come forward also get `SINGLE_TOP`.
  No URL schemes, no broadcast-driven state changes: every widget only opens the app.
- **Look.** Clackpad's own design language, not Hyle: the Dictionary/Review card colours at night
  (`#101018` card, `#8E7BFF` accent, monospace upper-case labels), the same roles on a light ground by day
  (`values/` vs `values-night/colors.xml`; every text colour at least 4.5:1 on its ground). Root view
  `@android:id/background`, launcher corner radius on API 31+ (`values-v31/dimens.xml`), 18dp below.
  Secondary text 12sp, body 14sp and up, every text view ellipsizes; every control is at least 48dp tall and
  has a spoken description. Pre-API-31 picker previews are vectors (`widget_preview_*.xml`); API 31+ previews
  are layouts with sample WordNet content (`layout/widget_preview_*.xml`).

## Privacy

- **No network, no permission, no new dependency.** The widgets read the Wordbook and the bundled assets.
  `scripts/audit_network_calls.sh` finds no network-capable API in any widget file.
- **Typed input never reaches a widget.** No widget reads the Vernacular store (`learned_words`), the
  clipboard, snippets, or anything the keyboard saw.
- **Wordbook words** are dictionary lookups made in Clackpad's own Dictionary screen, stored as the resolved
  WordNet headword. The original widget already showed one; Due Cards shows up to five. Because the `wordbook`
  pref also travels through config import (untrusted text), every word passes `WidgetPrivacy.headword` first:
  lower-case letters with `'` `-` `.` only, at most 32 characters. Anything else (a sentence, a PIN, a URL, an
  address) is withheld and only counted.
- **Counts only.** Settings › Privacy › "Widgets: counts only" (pref `widget_words_hidden`, off by default like
  everything else on that screen) withholds every Wordbook word: Due Cards shows the counts, "as of" and "Words
  are hidden on the home screen", and the original widget's review face shows "A card is due". Turning it on or
  off redraws every placed widget at once. Strategy §6 asks for this per widget in a configure step; it is one
  app-wide switch here, because no widget has a configure step.
- **Leitner Boxes** shows counts only; **Word of the Day** and **Look Up** show dictionary content only.
- **No engagement mechanics:** no streaks, no badges, no overdue pressure. A due card is "due"; there is no
  "overdue by 5 days".

## Known limits

- A force-stop cancels the alarm; the widgets then wait for the next app use or Wordbook write (on Android 15+
  the system also greys widgets out until the app is opened). The printed date and "as of" time stay true.
- "Counts only" is one switch for all widgets (Settings › Privacy), not a per-widget configure step.
- Pre-existing, not changed here: Settings' config import caps imported strings at 4096 characters, the
  `wordbook` pref included, so a Wordbook over about 4 KB comes back truncated. The Dictionary then reads it as
  empty; Due Cards and Leitner Boxes show "Couldn't read your Wordbook" instead of "No cards yet".
- RTL is not supported by the app (`supportsRtl="false"`); the layouts use start/end anyway.

## Owner-verify (needs a phone)

1. Each of the five appears in the widget picker of Pixel Launcher, One UI and Orrery Home, with its preview
   (API 31+ layout preview, older vector preview).
2. Placing each one: the loading face is replaced within a second or two by real data.
3. Resizing through one row, 2x2, 4x2 and 4x3: the layout switches (small / medium / large), nothing overlaps,
   the buttons on the large card stay whole, list rows and box rows clip cleanly at the bottom.
4. An already-placed original widget survives the app update and redraws.
5. Look a word up in the Dictionary, grade a card in Review, clear the Wordbook, import a config: every
   placed widget updates right away.
6. Leave a card to fall due and the date to roll over with the phone locked: the widgets update when the
   phone is next unlocked. Change the time zone and the language: day names and times redraw.
7. Taps: each lands on the named screen even when that screen is already open on another word (Dictionary on
   the word, Review, Wordbook list, Graph on today's word, Typing test, Culture, Keyboard settings). The Look Up
   bar opens the Dictionary with the field focused and the keyboard up; after dismissing the keyboard, going to
   Review or Graph and back, or closing the "Clear Wordbook?" dialog does not bring it back.
8. Day and night: both palettes are legible on light and dark wallpapers.
9. TalkBack reads every pad and button by its description, the row state ("due" / "coming up") and the box
   bars ("Box 2: 6 of 24 words"); 1.3x and 2x font scale stay readable (Look Up pad labels whole, rows growing
   rather than cut off).
10. OEM battery managers (One UI, RedMagic): the midnight / due redraw still arrives after a day in the
    background, within about 10 minutes of the boundary once the screen is on.
11. Settings › Privacy › "Widgets: counts only": On hides every word on Due Cards and the review face right
    away (counts, "as of" and the hidden note remain); Off brings them back.
