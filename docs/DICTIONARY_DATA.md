# Dictionary and thesaurus data

The keyboard's Define / Similar sheet, the Dictionary tab and the Dictionary screen all read one
on-device corpus: **Princeton WordNet 3.0**, rebuilt in round 20 from the full database by
`scripts/build_wordnet_defs.py` and shipped as `clackpad/app/src/main/assets/defs/<a-z>.txt`.

## Why it was rebuilt

The shards shipped through round 19 kept at most three senses per word, nouns first, no example
sentences, and synonyms for only a minority of words. "key" opened on three odd noun senses (a lock
key, "something crucial for explaining", "pitch of the voice") with no verb, no adjective, nothing about
keyboards or music, and its Similar tab said "No synonyms or opposites on record". A phone dictionary
(Apple's, Google's, Merriam-Webster's) shows every common sense, by part of speech, most frequent first.

## What is in the data

| | |
|---|---|
| Source | WordNet 3.0 `dict/` files, unmodified, from the PyPI sdist `wn==0.0.23` (sha256 pinned in the script) |
| Words | every key of `assets/dict_full_en.txt` that is a WordNet lemma or an inflection of one (an inflection whose base is rare, such as "keystrokes", ships its base too), plus every single-word WordNet lemma of at most 20 characters with a non-zero SemCor count that is not proper-noun-only; 50,258 headwords + 32,018 aliases |
| Senses | the common senses of each word: at most **6 per part of speech, 12 in all**, taken round-robin so a rare part of speech keeps its leading sense; WordNet orders a lemma's synsets by frequency, so sense 1 is the commonest |
| Part-of-speech order | the noun leads unless another part of speech is clearly what the word is used as (SemCor tag count at least 30 and three times the noun's: "run" and "show" are verbs, "well" an adverb, "good" an adjective; "bat" and "key", whose few verb/adjective tags are noise, stay nouns); the rest follow as noun, verb, adjective, adverb ("key": noun, verb, adjective) |
| Per sense | gloss, up to two example sentences, synonyms, antonyms, related words |
| Synonyms | every other lemma of the sense's synset (single words first, then by SemCor count, at most 10; multi-word names keep their spaces) |
| Antonyms | WordNet's lexical antonym pointers, direct and through satellite adjectives (a satellite inherits its head's antonym) |
| Related | for a sense with fewer than three synonyms: similar-to (adjectives), pertainym, hypernyms, derivationally related forms; single words only, at most 5. A word with nothing at all to compare is built again with the wordier related words (multi-word hypernyms, a hyponym) so Similar is never empty for a word that has a definition |
| Inflections | `=lemma` alias rows from WordNet's own morphy rules and exception lists. WordNet also lists many forms as words of their own ("hands" = guardianship in a divorce case, "eyes" = opinion, "needs" = an adverb, "banks" = the botanist), and a headword like that shadows the word the reader means. So: a regular plural or third-person form whose base is at least twice as used (SemCor tag counts) is only an alias of its base ("hands" = hand, "banks" = bank); a plural that is a word in its own right ("pants", "glasses", "thanks", "means", "physics" and the other "-ics" disciplines) keeps its entry; a form whose base is used more but not twice as much keeps its entry and leads with "plural of service" (a tap away from the base); a weak participle or comparative ("running", "tried", "bigger", "taken") is only an alias of its verb or adjective unless it is also a noun people use ("rose"/"roses", "feeling"/"feelings": the plural is a common typing word), and the plural of such an alias is an alias of the same word ("sightings" = sight, so the app never has to guess it by peeling endings: "roses" would peel to "ros" before "rose"), while "left", "thought", "building" and "longer" keep their entry and end with a line saying which word they are also a form of. Of the 5,000 commonest typing words, every regular plural or -s form of another common word reaches its base or says so (`DictWordNetDataTest`) |
| Left out | proper-noun senses of ordinary words ("Francis Scott Key" under "key"), WordNet's drug-slang lists ("street names for heroin" under "snow") and "a kilogram of a narcotic drug", words that are only proper nouns (unless they are in the typing dictionary). The drugs themselves ("opiate", "morphine", "methadone") are ordinary dictionary words and stay |

## Format

```
word TAB sense RS sense RS ...        one line per headword, sorted by the UTF-8 bytes of the word
word TAB =lemma                       an inflected form: one alias hop
sense = pos US gloss US syn US ant US examples US related
```

`RS` = U+001E, `US` = U+001F; synonym/antonym/related lists are comma-separated, examples are separated by
U+0002; trailing empty fields are dropped; `pos` is `n | v | adj | adv`. The first four fields are the old
format, so `keyboard.html` and the word-graph screen (which read only the first sense's gloss) are
unaffected.

`assets/defs/core_words.txt` (about 340 hand-written entries for the commonest words, now including "key")
and `function_words.txt` (274) use the same row format. They still lead: for those words the curated senses
come first and WordNet's senses are merged in after them, except the ones that say what a curated sense
already says (shared synonym, shared antonym, mostly the same content words) and names/abbreviations
("in" is not indium). A curated sense that lacks synonyms, opposites or related words borrows them from the
WordNet sense it duplicates. See `DictMerge.kt`.

## Size and speed

| | before (round 19) | after |
|---|---|---|
| `assets/defs/` raw | 6,554,273 bytes | 11,039,012 bytes (ceiling: 14 MB) |
| `assets/defs/` deflated (what the APK stores) | about 2.37 MB (2,369,937) | about 4.06 MB (4,060,456) |
| shards | 26 + 2 | 26 + 2 + the licence file |

A lookup reads **one** shard (the headword's first letter, 5 KB to 1.3 MB) as raw bytes, indexes its lines
(`DictShardIndex`) and binary-searches it; the last three shards stay cached and the whole dictionary is never
in memory at once. Measured on the JVM (Robolectric, `DictWordNetDataTest`): a cold lookup, including the
shard read, averages 4.7 ms (worst 13.9 ms, over eight different shards); a warm one 0.4 ms. A phone inflates
the APK's deflate stream first, which is not included.

## Rebuilding

```
python3 -I scripts/build_wordnet_defs.py --fetch /tmp/wordnet30            # download, verify, unpack WordNet 3.0
python3 -I scripts/build_wordnet_defs.py --wordnet-dir /tmp/wordnet30/wordnet-3.0
python3 -I scripts/build_wordnet_defs.py --wordnet-dir ... --report        # also print a sample
python3 -I scripts/test_build_wordnet_defs.py                              # offline unit tests of the builder
WORDNET_DIR=/tmp/wordnet30/wordnet-3.0 python3 -I scripts/test_build_wordnet_defs.py   # + checks on the built data
```

The build is deterministic. The network is touched at build time only (the app never fetches data), through
the environment's HTTPS proxy with certificate verification on.

## Licence

WordNet is permissively licensed on condition that the notice is reproduced on all copies, including
modifications. It is kept verbatim in `clackpad/app/src/main/assets/defs/WORDNET-LICENSE.txt` (copied from
the distribution's `LICENSE`, so it ships inside the APK with the data), reproduced in full in `NOTICE.md`,
shown under Settings > About > Licences & attribution, and every definition sheet's footer reads
"WordNet 3.0 · Princeton University". The licence's no-publicity clause applies: Princeton's name is
not used in store listings or marketing.

## The sheet's layout (the blank grey area)

The in-keyboard sheet is a `MATCH_PARENT` child of the IME's input view, which is `WRAP_CONTENT`. It had no
`onMeasure`, and a plain `View` answers an `AT_MOST` measure with the whole available height, so the moment
it was visible the keyboard's window grew to nearly the whole screen: the board stayed at the top of it, the
sheet drew over the board's top rows (the bottom key row peeking out underneath) and the rest of the window
was an empty grey area. Every earlier test measured its container `EXACTLY`, the one way that hides it.
`NativeDefineSheet.onMeasure` now pins the sheet to the board's height (as `NativeToolsPanel` already did),
`DefineSheetWindowFitTest` measures the container the way the window does (xxhdpi and 288dpi), and a sheet
taller than the board scrolls inside it. The Settings Live Preview dock hosts the same sheet over its board
(`SettingsActivity.previewDefineSheet`), so the strip's Define and Similar work there too.

**The scroll hint never draws over text** (`ScrollHint.kt`, shared by the sheet and the Dictionary tab). While
an entry is taller than the room it has, the body ends 50 design units above the foot and the down chevron
sits in that strip; a thin thumb on the right and a short fade over the body's last line complete the hint,
and the chevron goes at the end of the scroll. (The first version drew the chevron over the last lines, where
a 120-unit fade left the glyphs about 75% opaque and the chevron cut across words in 11 of 44 review frames.)
The tests assert that every pixel in the strip outside the chevron's box is the sheet's plain background, at
several scroll offsets, and that a tap in the strip reaches no word.
