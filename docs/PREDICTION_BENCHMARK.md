# Prediction and autocorrect benchmark

Step 1 of the prediction/autocorrect optimisation: a reproducible benchmark that measures the REAL
on-device engine, so that later changes can be judged against numbers rather than impressions.
Everything in this document was produced by commands in this repository, run on 2026-10-18 against
engine commit `809a0e3586eabd67b2cb4643bc1a86c9e57f3ef3`; the numbers below are pasted from those runs.

Sections 1 to 12 and Appendix A describe the engine FROZEN at that commit (the baseline). What the next-word / prefix-completion optimisation pass
(round 19) changed, and how it scored against this baseline, is in [Round 19 results — next word](#round-19-results--next-word).

- [1. What is measured](#1-what-is-measured)
- [2. How to run it](#2-how-to-run-it)
- [3. Data ledger and licences](#3-data-ledger-and-licences)
- [4. Split protocol and leakage controls](#4-split-protocol-and-leakage-controls)
- [5. The typing surface: what is production code](#5-the-typing-surface-what-is-production-code)
- [6. Metric definitions](#6-metric-definitions)
- [7. Typo noise model](#7-typo-noise-model)
- [8. Results: the shipped engine](#8-results-the-shipped-engine)
- [9. Results: Python baselines and headroom](#9-results-python-baselines-and-headroom)
- [10. What the benchmark already found](#10-what-the-benchmark-already-found)
- [11. Commercial keyboards](#11-commercial-keyboards)
- [12. Limitations](#12-limitations)
- [Round 19 results — next word](#round-19-results--next-word)
- [Round 19 results — autocorrect](#round-19-results--autocorrect)
- [Round 22 results — the typing and prediction loose ends](#round-22-results--the-typing-and-prediction-loose-ends)
- [Appendix A: full output of the frozen test run](#appendix-a-full-output-of-the-frozen-test-run)

## 1. What is measured

The engine under test is the English path of the native keyboard: `NativeKeyboardView` (word
tracking, auto-capitalisation, lone "i" fix, strip building) driving `NativeTypingEngine`
(`NativeSuggest` prefix completion over `assets/dict_full_en.txt` and next-word prediction from
`assets/bigrams_en.txt`, `Autocorrect`, `ContractionRules`, `CasingRules`). Seven things are scored:

| task | question it answers |
|---|---|
| next word | with nothing typed, how often is the word the user wants among the first 1, 3, 5, 8 suggestions, given the previous 0-3 words? |
| prefix completion | after 1, 2, 3 typed letters (with 0, 1, 2 previous words known), is the wanted word among the suggestions? |
| keystroke saving rate (KSR) | typing real messages with the suggestions, what fraction of key presses is saved? Also the 1,000 most-used phrases. |
| autocorrect on typos | of words typed wrongly (synthetic keyboard slips at 1/3/6 % per character, real public misspellings, curated misspellings), how many are fixed, left alone, or changed to a wrong word? |
| autocorrect false positives | of words typed CORRECTLY (incl. names, slang, acronyms, URLs, numbers), how many are wrongly changed? This is the number that matters most for trust. |
| capitalisation and apostrophes | sentence starts, "I", proper nouns, acronyms, restoring `dont` to `don't`, leaving `ill`/`its`/`were` alone |
| cost | per-key latency, cold-load time, retained heap of the tables, asset bytes (JVM, labelled as such) |

English only, printable ASCII only (accents, emoji and other scripts are excluded: see
[Limitations](#12-limitations)). The app stays fully offline: nothing here is app code except two
test-only helpers in the existing test source set, and `scripts/audit_network_calls.sh` is unaffected.

## 2. How to run it

Python side (once; standard library + `numpy`, `pyarrow`, `symspellpy`; optional `onnxruntime`, `tokenizers`):

```sh
export BENCH_CACHE=/path/outside/the/repo          # raw corpora and everything derived live here
python3 -m venv venv && venv/bin/pip install numpy pyarrow symspellpy onnxruntime tokenizers
venv/bin/python scripts/prediction_bench/fetch_corpora.py --cache $BENCH_CACHE      # ~2 min, ~190 MB, prints the licence ledger
venv/bin/python scripts/prediction_bench/make_splits.py   --cache $BENCH_CACHE      # ~1.5 min, writes $BENCH_CACHE/derived/sets/{dev,test}/
venv/bin/python scripts/prediction_bench/build_lists.py   --cache $BENCH_CACHE      # ~35 s, top words / n-grams / phrases from TRAIN
python3 -m unittest discover -s scripts/prediction_bench/tests                      # 81 tests, ~1 s
```

Kotlin side, full run (about 3 minutes on a 4-core machine; test split; use `-Dbench.split=dev` while tuning):

```sh
cd clackpad
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionBenchmarkTest \
    -Dbench=1 -Dbench.data=$BENCH_CACHE/derived/sets -Dbench.split=test \
    -Dbench.commit=$(git rev-parse HEAD)
# writes app/build/prediction-bench/metrics.json, metrics.md and per_item.jsonl.gz   (-Dbench.out=DIR overrides)
# per_item.jsonl.gz = every observation (id, document, groups, 0/1 values, no text): what the paired comparison below reads
```

The committed test excerpts and lists can be used without any download:
`-Dbench.data=$PWD/../scripts/prediction_bench/testsets -Dbench.split=test` takes about a minute and scores next word, prefix
completion, KSR, false positives, capitalisation, the curated sets and the phrases on the redistributable sources (SMS, oasst1,
HH-RLHF, Tatoeba, Gutenberg; the "formal" slice is Gutenberg alone). The synthetic-typo, real-misspelling and unseen-domain tables
come out empty, because their data (C4, DailyDialog, EmpatheticDialogues, the misspelling lists and the typo files derived from the
corpora) is not redistributed. A first-time reader can run this variant to see the harness work end to end, but the frozen baseline
numbers are from the full data.

CI smoke (about 17 s with a warm Gradle daemon, 8 s of that is the benchmark itself; it types 24 messages, asks 96 next-word targets, corrects 36
typos and runs the curated rows from a 120 KB committed sample, guarding against the harness rotting; its numbers mean nothing):

```sh
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionBenchmarkTest -Dbench=smoke
```

Python baselines (about 20 minutes on a shared 4-core machine: the Kneser-Ney trigram is about 15 of them and Norvig about 2; `--skip-norvig` drops the latter) and checks:

```sh
venv/bin/python scripts/prediction_bench/run_baselines.py --cache $BENCH_CACHE --split test \
    --engine-metrics clackpad/app/build/prediction-bench/metrics.json
venv/bin/python scripts/prediction_bench/lm_baseline.py --cache $BENCH_CACHE --split test        # optional LM ceiling, ~80 s
# prove the Python port of the engine equals the Kotlin engine (run the Kotlin side with -Dbench.dump=1 first):
python3 scripts/prediction_bench/check_port.py --dump <metrics dir> --data $BENCH_CACHE/derived/sets --split test --scale 1.0
# compare a new run with the frozen baseline. PAIRED per-item test when per_item.jsonl.gz sits next to the new metrics.json and
# <baseline>_items.jsonl.gz next to the baseline; --unpaired (or a missing file) falls back to "do the two intervals overlap"
python3 scripts/prediction_bench/compare_to_baseline.py <new metrics.json> [--baseline scripts/prediction_bench/baseline_current_dev.json]
```

Normal `./gradlew test` is unaffected: `PredictionBenchmarkTest` is skipped unless `-Dbench` is set.
The two ungated test classes added here (`PredictionBenchMetricsTest`, `PredictionBenchKeyboardTest`)
run in about 6 seconds.

`scripts/prediction_bench/baseline_current.json` (TEST split) and `baseline_current_dev.json`
(DEV split), with their `*_items.jsonl.gz` per-item companions, are the FROZEN numbers of the shipped engine, from the runs
reported below, before anyone changed it. Do not regenerate them to make a change look better; compare against them.
(They were regenerated once, with the engine untouched, after the adversarial review of this benchmark changed the
measurement itself: KSR got intervals, lenient KSR moved to the same units as strict, the misspelling sets are now split by gold
word, and the casing name frames lost their sentence-start row. See section 4.)

## 3. Data ledger and licences

Source-selection rule, enforced by the `use` field in `fetch_corpora.py` and by `make_splits.py`:
data that may be used to build SHIPPED statistics must be public domain, CC0, CC-BY, ODC-By,
Apache-2.0 or MIT, with attribution recorded. Non-commercial, share-alike or unclear-licence sets are
used ONLY as held-out evaluation material and are flagged "eval-only, never feeds shipped data";
`make_splits.py` asserts that no eval-only source can land in the train split, and `build_lists.py`
and the n-gram baseline read nothing but `train_units.tsv`.

Raw text is only ever written to the cache directory outside the repository. What IS committed
(`scripts/prediction_bench/testsets/`, 2.6 MB, with a `NOTICE.md` carrying the attributions) is limited to
short held-out excerpts of the sources marked "test excerpts" below, the hand-written curated sets,
and aggregate frequency lists. C4 web text is not committed even though the dataset licence would
allow it, because the individual pages carry their own copyright.

| id | what | licence | use | redistributed in repo | bytes | revision / version |
|---|---|---|---|---|---|---|
| `sms_uci` | SMS Spam Collection (UCI), ham+spam text | CC BY 4.0 | ship (train statistics allowed) | test excerpts | 203,415 | - |
| `oasst1` | OpenAssistant oasst1 (prompter messages, English) | Apache-2.0 | ship (train statistics allowed) | test excerpts | 41,596,430 | fdf72ae0827c… |
| `hh_rlhf_helpful` | Anthropic HH-RLHF helpful-base (HUMAN turns only) | MIT | ship (train statistics allowed) | test excerpts | 17,075,322 | 09be8c5bbc57… |
| `tatoeba_eng` | Tatoeba English sentences | CC BY 2.0 FR (a CC0 subset exists; this file is the full per-language export) | ship (train statistics allowed) | test excerpts | 24,908,986 | - |
| `c4_en` | allenai/c4 en, shard 00000 (first ~24 MB compressed only) | ODC-By 1.0 (dataset); underlying pages carry their own copyright | ship (train statistics allowed) | no (regenerated from the host) | 61,892,370 | 1588ec454efa… |
| `gutenberg` | Project Gutenberg, 40 public-domain books | Public domain (US) | ship (train statistics allowed) | test excerpts | 28,285,624 | - |
| `dailydialog` | DailyDialog (ConvLab mirror of li2017dailydialog) | CC BY-NC-SA 4.0 | **eval-only, never feeds shipped data** | no (regenerated from the host) | 3,738,236 | 745c1796cfe2… |
| `empathetic` | EmpatheticDialogues (Estwld parquet mirror, train+valid+test) | CC BY-NC 4.0 upstream (Rashkin et al. 2019; the mirror's card says Apache-2.0, which contradicts the upstream licence, so the stricter one is assumed) | **eval-only, never feeds shipped data** | no (regenerated from the host) | 6,021,423 | e85c6e00b972… |
| `wiki_misspellings` | Wikipedia: Lists of common misspellings / For machines | CC BY-SA 4.0 (share-alike) | **eval-only, never feeds shipped data** | no (regenerated from the host); but 143 of the 190 hand-picked pairs in `curated_misspell_curated.jsonl` are entries of this list, so that one file is attributed to Wikipedia and distributed under CC BY-SA 4.0 | 99,150 | - |
| `birkbeck` | Birkbeck spelling-error corpus (R. Mitton; the 'birkbeck' amalgamation is served as missp.dat) + aspell.dat | unclear (no licence stated on the host page; originates from the Oxford Text Archive) -> treated as eval-only | **eval-only, never feeds shipped data** | no (regenerated from the host); 149 of the 190 hand-picked pairs in `curated_misspell_curated.jsonl` also occur here (single-word facts; see the note below the table) | 378,259 | - |

Exact URLs and sha256 of every downloaded file (retrieved 2026-10-18):

- `sms_uci`
  - https://archive.ics.uci.edu/static/public/228/sms+spam+collection.zip: 203,415 bytes, sha256 `1587ea43e58e82b1…`
- `oasst1`
  - https://huggingface.co/datasets/OpenAssistant/oasst1/resolve/main/data/train-00000-of-00001-b42a775f407cee45.parquet: 39,516,251 bytes, sha256 `bbfadf5ed1278ba2…`
  - https://huggingface.co/datasets/OpenAssistant/oasst1/resolve/main/data/validation-00000-of-00001-134b8fd0c89408b6.parquet: 2,080,179 bytes, sha256 `24002597bb13a7ed…`
- `hh_rlhf_helpful`
  - https://huggingface.co/datasets/Anthropic/hh-rlhf/resolve/main/helpful-base/train.jsonl.gz: 16,200,131 bytes, sha256 `518a5bf288456fc9…`
  - https://huggingface.co/datasets/Anthropic/hh-rlhf/resolve/main/helpful-base/test.jsonl.gz: 875,191 bytes, sha256 `8be3fc1a13b27901…`
- `tatoeba_eng`
  - https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2: 24,908,986 bytes, sha256 `bb3dcc28a8984a26…`
- `c4_en`
  - https://huggingface.co/datasets/allenai/c4/resolve/main/en/c4-train.00000-of-01024.json.gz: 61,892,370 bytes, sha256 `0726233b316fd879…`
- `gutenberg`
  - https://www.gutenberg.org/cache/epub/1342/pg1342.txt ... (40 files; ids are listed in `fetch_corpora.py` `GUTENBERG_IDS`; total 28,285,624 bytes)
- `dailydialog`
  - https://huggingface.co/datasets/ConvLab/dailydialog/resolve/main/data.zip: 3,738,236 bytes, sha256 `b1f38f3bf5431f93…`
- `empathetic`
  - https://huggingface.co/datasets/Estwld/empathetic_dialogues_llm/resolve/main/data/train-00000-of-00001.parquet: 5,223,090 bytes, sha256 `df922ae128495c6f…`
  - https://huggingface.co/datasets/Estwld/empathetic_dialogues_llm/resolve/main/data/test-00000-of-00001.parquet: 798,333 bytes, sha256 `b64b752385922096…`
- `wiki_misspellings`
  - https://en.wikipedia.org/w/index.php?title=Wikipedia:Lists_of_common_misspellings/For_machines&action=raw: 99,150 bytes, sha256 `3b6a9290e5aaad96…`
- `birkbeck`
  - https://www.dcs.bbk.ac.uk/~ROGER/missp.dat: 368,933 bytes, sha256 `ed7d8c91961a1201…`
  - https://www.dcs.bbk.ac.uk/~ROGER/aspell.dat: 9,326 bytes, sha256 `0198fa5c343f82f0…`

Licence evidence captured by the fetch script (text found on the licence page / dataset card at fetch time):

- `sms_uci` (https://archive.ics.uci.edu/dataset/228/sms+spam+collection): "ida Jos Hidalgo DOI 10.24432/C5CC84 License This dataset is licensed under a Creative Commons Attribution 4.0 International (CC BY 4.0) license. This allows for the sharing and adaptation of the datasets for a"
- `oasst1` (https://huggingface.co/datasets/OpenAssistant/oasst1/resolve/main/README.md): "--- license: apache-2.0 dataset_info: features: - name: message_id dtype: string -"
- `hh_rlhf_helpful` (https://huggingface.co/datasets/Anthropic/hh-rlhf/resolve/main/README.md): "--- license: mit tags: - human-feedback --- # Dataset Card for HH-RLHF ## Da"
- `tatoeba_eng` (https://tatoeba.org/en/terms_of_use): "on of contents. Tatoeba's technical infrastructure uses the default Creative Commons Attribution 2.0 France license (CC-BY 2.0 FR) for the use of textual sentences. The BY mention impl"
- `c4_en` (https://huggingface.co/datasets/allenai/c4/resolve/main/README.md): "- bg-Latn - el-Latn - hi-Latn - ja-Latn - ru-Latn - zh-Latn license: - odc-by multilinguality: - multilingual size_categories: - n<1K - 1"
- `gutenberg` (https://www.gutenberg.org/policy/permission.html): "ission requests we receive do not require a custom response. The vast majority of Project Gutenberg eBooks are in the public domain in the US. This means that nobody can grant, or withhold, permission"
- `dailydialog` (https://huggingface.co/datasets/ConvLab/dailydialog/resolve/main/README.md): "HF dataset tags: license:cc-by-nc-sa-4.0"
- `empathetic` (https://huggingface.co/datasets/Estwld/empathetic_dialogues_llm/resolve/main/README.md): "--- language: - en license: apache-2.0 size_categories: - 10K<n<100K task_categories: - text-gener"
- `wiki_misspellings` (https://en.wikipedia.org/wiki/Wikipedia:Copyrights): "irst. Then review the licenses: the [[Wikipedia:Text of the Creative Commons Attribution-ShareAlike 4.0 International License/Creative Commons Attribution-ShareA"
- `birkbeck` (https://www.dcs.bbk.ac.uk/~ROGER/corpora.html): "ed.dat holbrook-missp.dat aspell.dat wikipedia.dat birkbeck The birkbeck file contains 36,133 misspellings of 6,136 words. It is an amalgamation of errors taken from the native-spea"

Attribution strings:

- `sms_uci`: Almeida, T.A. and Hidalgo, J.M.G. (2011). SMS Spam Collection. UCI Machine Learning Repository. doi:10.24432/C5CC84. CC BY 4.0.
- `oasst1`: OpenAssistant Conversations Dataset (OASST1), LAION/OpenAssistant contributors, Apache-2.0. https://huggingface.co/datasets/OpenAssistant/oasst1
- `hh_rlhf_helpful`: Bai et al. (2022), Anthropic HH-RLHF dataset, MIT licence. https://huggingface.co/datasets/Anthropic/hh-rlhf (only the crowd-worker 'Human:' turns are used).
- `tatoeba_eng`: Tatoeba contributors, https://tatoeba.org, CC BY 2.0 FR.
- `c4_en`: C4 (Raffel et al. 2020), hosted by AI2 as allenai/c4, ODC-By 1.0, derived from Common Crawl.
- `gutenberg`: Project Gutenberg ebooks (public domain in the USA); Gutenberg boilerplate stripped.
- `dailydialog`: Li et al. (2017), DailyDialog, IJCNLP. CC BY-NC-SA 4.0. EVAL-ONLY, never feeds shipped data.
- `empathetic`: Rashkin et al. (2019), Towards Empathetic Open-domain Conversation Models, ACL. CC BY-NC 4.0. EVAL-ONLY, never feeds shipped data.
- `wiki_misspellings`: Wikipedia contributors, 'Lists of common misspellings/For machines', CC BY-SA 4.0. EVAL-ONLY, never feeds shipped data.
- `birkbeck`: Mitton, R., Birkbeck spelling error corpus (Oxford Text Archive); Atkinson's aspell test set. Licence not stated. EVAL-ONLY, never feeds shipped data.

Notes on individual entries:

- UCI's SMS collection contains ham and spam; only the ham messages (real person-to-person text) are used.
  It is Singapore/UK flavoured (`u noe where r u now`), which is honest conversational text but not a typical US keyboard user.
- HH-RLHF: only the crowd-worker "Human:" turns of `helpful-base` are used (the assistant turns are model output).
  OASST1: only English prompter turns. Both are people writing to an AI assistant, which is a real and growing
  use of a keyboard but skews the vocabulary ("what are some", "can you give me").
- EmpatheticDialogues: the mirror's card says Apache-2.0, the upstream licence is CC BY-NC 4.0; the stricter one is assumed.
- Birkbeck: the host page states no licence and the corpus comes from the Oxford Text Archive; treated as eval-only.
  The Wikipedia list is share-alike, which is fine for evaluation and not for shipping.
- The hand-written misspelling set (190 typed-to-gold pairs) is NOT independent of the public lists (the first version of `curated.py` called it
  external-source-free, which was wrong): 143 of its pairs are verbatim entries of the Wikipedia list, 149 are in the Birkbeck
  corpus, 34 in the aspell list (176 of 190 are in at least one list; 14 in none), checked against the cached copies. A single typed
  to gold word pair is a fact rather than prose, but the overlap is real, so `curated_misspell_curated.jsonl` is attributed to Wikipedia
  in `testsets/NOTICE.md` and distributed under CC BY-SA 4.0; it is used for evaluation only. The full lists are never copied.
- Ideas not used: Enron email (personal data), WildChat/LMSYS (terms of use), Reddit and Twitter dumps (unclear licence).
  No commercial keyboard logs exist here, which is the biggest gap in the data (see Limitations).

## 4. Split protocol and leakage controls

- **Document level.** A document is a message (SMS), a message tree (oasst1), a conversation (HH-RLHF), a
  sentence (Tatoeba), a web page (C4) or a book (Gutenberg). `split_of(source, doc_id)` is
  `sha1("clackpad-pred-bench-v1 | split | source | doc_id")[:8] mod 100`: `[0,80)` train, `[80,90)` dev, `[90,100)` test.
  It depends on nothing else (no file order, no randomness, no model), so it is stable across machines and re-downloads.
  `tests/test_data.py` recomputes it from the protocol text with `hashlib` and pins a 40-document golden string,
  so changing the salt or the algorithm fails a test.
- **Test is never touched while tuning.** Tune on dev (`-Dbench.split=dev`, `baseline_current_dev.json`); look at
  test once at the end. Dev and test of the same source never share a document or a conversation.
- **Unseen-domain slice** = sources that are never trained on: DailyDialog and EmpatheticDialogues (also eval-only by licence).
  They cannot leak into shipped data because they are never read when train statistics are built. For them
  the hash buckets are `[0,50)` dev, `[50,100)` test.
- **Three slices**: `conv` (SMS, oasst1 prompter, HH-RLHF human turns, Tatoeba), `formal` (C4 web text, Gutenberg books),
  `unseen` (DailyDialog, EmpatheticDialogues). Every table is broken down by slice and source in `metrics.json`.
- **Exact duplicates.** Short messages repeat in real life ("ok", "thank you"), so duplicates of a train unit are
  not removed from test; they are FLAGGED (`dup_train`) and counted below, so a reader can see how much of a test set
  is verbatim train text. Within a split a unit text appears once.
- **Deterministic sampling.** Which units/targets/typos are kept is a hash rank of their ids (`unit_rank`), never a PRNG
  state; `make_splits.py` has been run three times and every file that no one edited in between (all but the six curated files
  that were corrected once, see the hand-written-sets bullet) was byte-identical (`diff -r`). The re-run after the adversarial
  review changed exactly six of the 70 evaluation files (the dev and test halves of `misspell_real`, `curated_misspell_curated`
  and `curated_casing_entities`) and reproduced the other 64 byte for byte. Three full Kotlin runs of the final
  data with the same engine (the one before the frozen run, the frozen run, and a run of the committed code) produced identical
  `tasks` tables (all 20 tasks, 466 groups, values and intervals; the failure lists and the false-positive offender lists too) and a
  byte-identical `per_item.jsonl.gz`; only the cost block (timings) differs between them.
- **Dictionary contamination cannot be excluded.** `dict_full_en.txt` has unknown provenance and could have been built
  from text that overlaps these corpora; nothing in the benchmark can check that.
- **Misspellings are split by gold word, not by pair.** The public misspelling lists hold several misspellings per target
  word (Birkbeck: about six). The first version split by a hash of the (typed, gold) pair, and the adversarial review measured the
  result: 1,690 of the 2,500 test pairs (68 %) had a gold word that also occurred in dev, 8 curated-dev pairs sat in the public test
  set and 7 curated-test rows were scored twice. A tuner who adds per-word entries on dev (typo-map rows, per-word boosts) would have
  been rewarded on test. Both misspelling sets now use ONE function, `common.gold_split_of(gold)` (sha1 of the gold word, 50/50),
  so every misspelling of a word, from every list, is on the same side, and the curated pairs are removed from the public pool.
  `make_splits.py` asserts this on every run (`manifest.json` records `gold_words_on_both_sides: 0`,
  `curated_pairs_in_public_pool: 0`); the measured overlap is now 0 of 2,500 test pairs. One residual channel remains:
  22 misspelled strings occur on both sides aimed at different words (ambiguous slips such as `form`), which cannot be separated by gold word.
- **Hand-written sets** (`curated.py`) are split 50/50 dev/test by a hash of the row id (misspellings: by gold word, above). They were corrected once after the
  first full run, before the baseline was frozen, because reading that run's failure list showed three errors in the SETS (not in the
  engine): a brand frame that contained the word `cant` (so the row also tested contraction restoring), a reference text that
  capitalised the letter after a leading digit (`2Day`), and text-speak rows that did not accept the conventional all-caps form of
  an initialism (`LOL`). 16 more contraction look-alike rows were added and `tests/test_data.py` now guards all three. No engine
  behaviour was changed or looked at to decide any of this beyond those failure lists. Two consequences to keep in mind: the
  text-speak row accepts the all-caps initialism form because the engine produces it, which makes that row partly fitted to the
  engine under test (read it as a regression check, not an independent measurement); and the test rows are frozen from now on.
  The adversarial review then found a fourth defect and it was fixed once, before the baseline was re-frozen: the name frame
  `{x} is coming to dinner` put the name at the start of a sentence, where the board's auto-capitalisation capitalises it whatever the
  casing table contains, so 5 of the 9 test name rows were passed for free. That frame is replaced by `we invited {x} to dinner`
  and `tests/test_data.py` forbids any frame that starts with the entity.

Corpus sizes after normalisation (`manifest.json`; units are typeable messages or sentences of at most 160 characters):

| source | train docs | train units | train words | dev docs | test docs | dev units kept | test units kept | test units also in train | next-word targets | prefix targets |
|---|---|---|---|---|---|---|---|---|---|---|
| `c4_en` | 21,212 | 244,074 | 3,705,556 | 2,650 | 2,684 | 900 | 900 | 4 | 1,200 | 800 |
| `dailydialog` | 0 | 0 | 0 | 6,635 | 6,483 | 700 | 700 | 0 | 1,200 | 800 |
| `empathetic` | 0 | 0 | 0 | 11,065 | 11,014 | 700 | 700 | 0 | 1,200 | 800 |
| `gutenberg` | 34 | 125,991 | 1,901,378 | 1 | 5 | 600 | 600 | 3 | 1,200 | 800 |
| `hh_rlhf_helpful` | 21,187 | 41,992 | 457,227 | 2,675 | 2,617 | 500 | 500 | 5 | 1,200 | 800 |
| `oasst1` | 11,955 | 20,091 | 238,485 | 1,677 | 1,541 | 500 | 500 | 16 | 1,200 | 800 |
| `sms_uci` | 3,669 | 4,127 | 50,913 | 414 | 455 | 495 | 500 | 55 | 1,200 | 800 |
| `tatoeba_eng` | 243,139 | 245,241 | 1,836,178 | 202,312 | 201,665 | 500 | 500 | 0 | 1,200 | 800 |

Typing units per pass (first N per source in hash-rank order): KSR 150 per source (1,200 units), plain typing for false
positives 300 per source (2,400), lower-case typing for capitalisation 200 per source. Next-word 1,200 targets and prefix
800 targets per source (9,600 next-word targets, plus 21,309 re-asks for the context sweep, and 42,249 prefix evaluations in
the test split). Typos: 2,000 per error rate. Real misspellings: 2,500.

## 5. The typing surface: what is production code

`PredictionBenchKeyboard` (test source set) drives the production view and engine with the real bundled
assets, the way `HorizKeebService.nativeListener` wires them per keystroke:

- **Production, unchanged:** `NativeKeyboardView.commitForTest` (the same `commit()` every key press funnels through:
  `fixLoneI`, `WordPrefixRules`, `prefixLeadCap`, sentence auto-capitalisation, `onWordFinalised`, strip building in
  `setSuggestions` including the typed word it prepends), `acceptSuggestionForTest`, `backspaceForTest` with
  `onBackspaceIntercept` first, and the whole of `NativeTypingEngine`, `NativeSuggest`, `Autocorrect`,
  `ContractionRules`, `CasingRules`, `NativeVernacular`.
- **Stand-ins (the complete list):** (1) the InputConnection is a `StringBuilder` and the listener applies
  `commitText`/`deleteSurroundingText` to it, as the service's `onChar`/`onBackspace`/`onFixLoneI`/`onSuggestionPicked`/`apply`
  do (minus the recovery-ledger and macro bookkeeping, which does not change text); (2) the two executors are queues drained
  after every key, background first then main, in production's order, with the same stale-result generation guard;
  (3) auto-pair, double-space period, inline calculator, list continue, auto indent, vernacular learning and AI next-word are
  switched off through the app's own prefs: they are not prediction/autocorrect, and vernacular learning would otherwise
  adapt to the held-out text while it is being scored (the run measures a FRESH INSTALL: the shipped static data).
- Two private view fields production code reads (`shiftState`, `suggestions`) are read by reflection so nothing is
  re-implemented; a rename fails loudly. `PredictionBenchKeyboardTest` pins the behaviours the numbers rest on.
- **Cross-check.** `baselines.AppModel` is an independent Python port of the non-personalised suggestion path. On a
  quarter-scale test run `check_port.py` compared 7,815 next-word and 10,376 prefix candidate lists from the real
  Kotlin engine with the port: **0 mismatches** (same words, same order, same case). The first attempt had 971
  mismatches, which exposed a real engine behaviour (finding F2 below) the port had initially "corrected".

## 6. Metric definitions

**Intervals.** Every rate carries a 95 % interval. The default is a **document-level (cluster) percentile bootstrap** (1,000
resamples of documents, seed 20260101): items from one document are correlated, so resampling items would give intervals that are
too narrow. **KSR is a ratio** and has its own interval from the same bootstrap, recomputing sum(saved)/sum(plain) on each
resample (the harness stores it as `ksr`, `ksr_lenient`, `ksr_lenient_minus_strict` next to the `saved` and `plain` columns, whose
own intervals are of the numerator and denominator separately and are not the KSR interval). Two exceptions, flagged in
`metrics.json` (`"wilson": [...]`): a 0/1 metric that is exactly 0 % or 100 % in a group, and a 0/1 metric in a set where every item
is its own document (the hand-written rows, the real-misspelling pairs), get the **Wilson score interval** treating the items as
independent. A percentile bootstrap collapses to a point at the boundary (it used to print `0.0 [0.0, 0.0]` for 0 of 247
contraction targets and for 0 of 26,592 dictionary words, and `100.0 [100.0, 100.0]` for 35 of 35 curated rows); Wilson gives
an upper bound of 1.5 % for 0 of 247 and a lower bound of 90.1 % for 35 of 35. At the boundary the clustering cannot be
estimated, so a Wilson bound there is a lower bound on the true uncertainty. A dagger (†) marks a group whose bootstrap
interval rests on fewer than 30 **effective documents** (Kish: (sum n_d)² / sum n_d²). The formal slice is the case: half of its
items come from 5 test books, so its effective cluster count is about 12 to 13 for the next-word, KSR and false-positive tasks (27 for
the typo sets; the conversational and unseen slices have hundreds) and its intervals, although wide, are narrower
than they should be (resampling 5 books cannot capture how another set of books would behave). The bootstrap does not reach the
uncertainty of the choice of corpora at all.
`PredictionBenchMetricsTest` (19 tests) and `tests/test_metrics.py` check every definition below on toy cases whose answers are
worked out by hand. The Python and Kotlin metric code use the same definitions and the same user model, but their bootstrap random
number generators differ (`java.util.Random` against numpy's `default_rng`, same seed), so the same observations give interval
endpoints that can differ by a tenth of a point between the Kotlin table and a Python baseline column (for example `app_python`,
whose candidate lists are proven identical to the engine's, shows 10.9 where the engine shows 11.0 as the lower end of next-word
top-3); point estimates are identical.

**Matching.** Gold and candidate are compared lower-cased with the curly apostrophe folded (`don’t` = `don't`). A second
"exact case" figure requires the candidate's case to match the gold word's (a sentence-initial `The` is not satisfied by `the`).

**Next word.** The field holds the text before the target word (original case and punctuation), truncated to the last
`n` words; the engine is asked for its suggestions at an empty prefix (`NativeTypingEngine.candidates("")`, up to 8). Headline
rows use the natural context `min(i, 3)` words; "sweep" rows evaluate the same targets with exactly 1, 2, 3 words of context.
top-k = gold within the first k; MRR@8 = mean of 1/rank over the first 8 (0 if absent). The strip shows 3 candidates in
portrait and about 8 in landscape.

**Prefix completion.** The first `j` letters of the gold word (in the gold's own case) are typed after `nprev` words of
context (0, 1, 2), for words longer than `j`. Two rows: the **engine list** (what `candidates()` returns) and the **visible
strip** top-3 after `NativeKeyboardView.setSuggestions` has prepended the typed word, which takes one of the three slots.

**KSR (keystroke saving rate)** = 1 - keys_with_suggestions / keys_plain. User model, identical in Kotlin and Python
(`runKsr`): before the first letter of every word and after every typed letter, look at the first 3 visible suggestions
(`strict`: exact case); if one is the gold word, tap it (1 key), which also commits the following space; if punctuation
follows the word directly, deleting the auto-inserted space costs 1 key; every other character costs 1 key; shift is free;
the space the board inserts after a comma costs nothing in either arm; if autocorrect changed what was typed at a boundary
the user taps backspace once (the engine's own revert) and retypes the breaker if the revert dropped it. `keys_plain` is the
character count minus those comma spaces. Reported strict (exact case) and lenient (case-insensitive), BOTH on the same 1,200
units (an earlier version ran the lenient pass on every second unit, which made the two columns incomparable), plus the paired
per-unit difference lenient minus strict with its own interval; and keystrokes saved per word (= characters saved per word), taps per word,
undos per word, and how often the final text equals the gold text.

**Phrases.** The same KSR user model on the top-1,000 phrases built from the TRAIN split (`build_lists.py`; a phrase must
be common in at least two conversational sources and is dropped if it is a contiguous part of a longer kept phrase that
accounts for 70 % of its occurrences) and on 202 hand-written everyday messaging phrases. The data-driven list is
dominated by what the licensed corpora contain (assistant-style prompts, Singlish SMS), hence the hand-written list too.
These are not held-out data (they are train-derived or hand-written); they are the "most used phrases" probe.

**Autocorrect on typos.** The field holds `so ` (mid-sentence), the misspelling is typed and a space ends the word. Outcome:
*corrected* = output equals gold; *left as typed*; *changed to a wrong word* = anything else. Slices: edit distance (OSA)
1 / 2 / 3+, whether the typed form is itself a dictionary word (a real-word error, which this engine almost never corrects, F5),
whether the gold word is in the dictionary, and "gold in the visible strip" (could the user at least tap it).

**False positives.** Every unit of correct text is typed exactly as written, no suggestions taps; every word boundary the
engine saw is an event. A change is classified *spelling* (a different word), *apostrophe* (an apostrophe inserted:
`dont` to `don’t`; reported separately because in informal text that may be wanted), *casing* (`usa` to `USA`), or
*microslop* (the deliberate `microsoft` to `Microslop` feature; excluded). The false-positive rate is the share of word
events whose change is *spelling*, overall and by word type: in the engine's dictionary top-5,000 / rarer, not in the
dictionary and lower-case / capitalised mid-sentence (names) / ALL CAPS (acronyms), or part of a URL / number / handle chunk.
The most frequent individual changes are listed in `metrics.json` under `autocorrect_changes_on_correct_text`.

**Capitalisation.** Each unit is typed all in lower case with no shift, the board's autocap and nothing else deciding capitals;
output tokens are aligned to gold tokens (LCS on lower-cased words) and scored per category: capitalised sentence starts,
the pronoun `I` (`I`, `I'm`, `I'll` ...), capitalised mid-sentence words (proper nouns), ALL-CAPS words, and false capitals
on gold-lower-case words.

**Curated sets** (hand-written, all-lower-case typing, whole output compared with the expected text): contractions to
restore, contraction look-alikes that must be left alone (`ill`, `its`, `were`, `well`, `hell`, `lets` as a verb, `id`,
`ans`, `wed`, `shed`), `i` / `i'm` capitalisation, 126 lower-case proper nouns/brands/acronyms, ordinary words that are also names
(`may`, `will`, `mark`, `apple`) that must not change, chat abbreviations that must be left alone (acceptable expansions
listed per row; the all-caps form of an initialism such as `LOL` is accepted), and 190 common human misspellings.

**Cost.** Per-key wall time (commit + candidates + autocorrect, everything drained) over the ~194,000 keys of the typing
passes, by key class, in a Robolectric JVM on a desktop CPU: **not device latency**. Cold load: time to construct board and
engine, load `dict_full_en`, bigrams, casing, build the autocorrect indexes and type one word, first engine in the JVM
(JIT-cold) and again after `NativeSuggest.release()` (JIT-warm). Retained heap: `totalMemory - freeMemory` after four forced
GCs, with the engine constructed but nothing loaded, minus the same after the first autocorrect lookup and prefix scan (word
list, its HashSet and rank map, length buckets, byte index, bigram map): JVM object sizes, not ART's. Asset bytes are file sizes.

## 7. Typo noise model

For each character of a word, independently with probability *p* (1 %, 3 %, 6 % per character) one error operation is
applied there; a word of *L* letters gets about *pL* errors. At 1 % nearly every corrupted word has exactly one error; at
6 % a quarter have two or more. Operations and weights: adjacent-key substitution 0.35 (a neighbour on the real phone QWERTY
geometry, centre distance up to 1.5 key widths, weight 1/d²), transposition 0.15, omission 0.20, adjacent-key insertion 0.10,
doubled letter 0.10, missed double letter 0.10 (falls back to omission when there is no double). Words are drawn token by token
(so frequent words are drawn proportionally often) from the held-out split, corrupted with a PRNG seeded from
(split, rate, unit id, token index), and kept only if the corruption changed the word. The first letter is corrupted like any
other, which makes the set slightly harder than real typing. The model neither reads nor mirrors the engine's own adjacency
table (`Autocorrect.DEFAULT_KEY_ADJ`). `tests/test_data.py` checks the operation mix against the weights, that substitutions are
always physically adjacent keys, determinism, and that each operation does what it says.

Real misspellings (eval-only lists, see the ledger): the Wikipedia "for machines" list, the Birkbeck corpus and Atkinson's aspell
list, filtered to single lower-case words of 3+ letters. Birkbeck is mostly orthographic errors by children and adult learners
(`accordingly` typed as `o`), not keyboard slips, so a low fix rate there is expected of any corrector; the edit-distance-1 rows
are the comparable ones.

## 8. Results: the shipped engine

Frozen run: test split, engine commit `809a0e3586`, `-Dbench=1`, 161 s wall. Full output is in
[Appendix A](#appendix-a-full-output-of-the-frozen-test-run) and `scripts/prediction_bench/baseline_current.json`.
Headline numbers (percent, 95 % CI):

| metric | all | conv | formal | unseen |
|---|---|---|---|---|
| next word top-1 | 5.4 [5.0, 5.9] | 5.2 [4.6, 5.9] | 5.2 [4.4, 6.1] † | 6.0 [5.0, 7.0] |
| next word top-3 | 11.6 [11.0, 12.2] | 11.4 [10.6, 12.3] | 12.2 [11.0, 13.4] † | 11.3 [10.1, 12.6] |
| next word top-5 | 14.9 [14.2, 15.5] | 14.8 [13.8, 15.8] | 14.8 [13.4, 15.9] † | 15.2 [13.7, 16.6] |
| next word MRR@8 | 9.2 [8.8, 9.7] | 9.1 [8.4, 9.8] | 9.3 [8.3, 10.1] † | 9.6 [8.5, 10.6] |
| next word top-3, targets that are contractions | 0.0 [0.0, 1.5] | 0.0 [0.0, 3.0] | 0.0 [0.0, 12.9] | 0.0 [0.0, 3.9] |
| prefix, 1 letter(s), 1 previous word: top-3 (engine list) | 38.6 [37.3, 39.7] | 38.1 [36.3, 39.9] | 36.3 [31.8, 38.5] † | 41.7 [39.3, 44.2] |
| prefix, 1 letter(s), 1 previous word: top-3 (visible strip) | 31.6 [30.4, 32.8] | 31.0 [29.2, 32.5] | 30.3 [26.7, 32.5] † | 34.2 [31.7, 36.6] |
| prefix, 2 letter(s), 1 previous word: top-3 (engine list) | 53.6 [52.1, 55.1] | 52.9 [50.8, 54.9] | 48.2 [42.6, 50.9] † | 60.8 [57.8, 63.8] |
| prefix, 2 letter(s), 1 previous word: top-3 (visible strip) | 44.6 [43.1, 46.3] | 44.3 [41.9, 46.4] | 38.0 [31.9, 41.2] † | 52.3 [49.2, 55.3] |
| prefix, 3 letter(s), 1 previous word: top-3 (engine list) | 70.9 [69.3, 72.5] | 70.6 [68.6, 72.8] | 63.8 [58.9, 67.3] † | 79.3 [76.4, 82.0] |
| prefix, 3 letter(s), 1 previous word: top-3 (visible strip) | 63.3 [61.6, 64.9] | 63.9 [61.8, 66.3] | 56.3 [50.4, 60.1] † | 69.7 [66.4, 72.8] |
| KSR strict (3 visible suggestions) | 30.3 [29.7, 30.9] | 29.5 [28.6, 30.3] | 30.5 [29.3, 32.6] † | 31.5 [30.6, 32.3] |
| KSR lenient (case-insensitive, same units) | 30.7 [30.1, 31.4] | 30.2 [29.4, 30.9] | 30.8 [29.6, 32.9] † | 31.7 [30.8, 32.5] |
| KSR lenient minus strict (paired) | +0.4 pp [0.3, 0.6] | +0.7 pp [0.5, 1.0] | +0.3 pp [0.2, 0.4] | +0.2 pp [0.1, 0.3] |
| keystrokes saved per word | 1.53 | 1.48 | 1.64 | 1.50 |
| text typed with suggestions ends equal to gold | 98.3 [97.5, 99.0] | 97.8 [96.6, 99.0] | 100.0 [98.7, 100.0] | 97.7 [95.7, 99.0] |
| typos 1%/char: corrected to gold | 35.9 [33.8, 37.9] | 34.8 [31.0, 38.3] | 35.6 [32.7, 38.6] † | 37.9 [33.7, 42.1] |
| typos 1%/char: changed to a WRONG word | 17.5 [15.8, 19.1] | 17.8 [15.1, 20.6] | 18.3 [16.2, 20.8] † | 15.6 [12.6, 18.8] |
| typos 3%/char: corrected to gold | 30.8 [28.6, 32.8] | 28.5 [25.4, 31.8] | 32.4 [28.6, 35.8] † | 31.4 [27.3, 35.5] |
| typos 3%/char: changed to a WRONG word | 17.2 [15.5, 18.7] | 17.5 [14.5, 20.4] | 17.5 [15.0, 19.9] † | 16.0 [12.6, 19.7] |
| typos 6%/char: corrected to gold | 32.1 [29.8, 34.2] | 33.3 [30.0, 37.0] | 31.8 [28.0, 35.4] † | 30.8 [26.6, 35.0] |
| typos 6%/char: changed to a WRONG word | 15.8 [14.1, 17.4] | 15.7 [13.0, 18.4] | 16.2 [13.6, 18.5] † | 15.1 [12.1, 18.4] |
| real misspellings, edit distance 1 (the comparable row): corrected / wrong word | 7.9 [6.3, 9.7] / 27.0 [24.3, 29.9] | | | |
| real misspellings, Wikipedia list (adult slips): corrected / wrong word | 8.2 [5.4, 12.3] / 17.6 [13.5, 22.8] | | | |
| real misspellings, all lists pooled (88 % Birkbeck children's errors; diluted): corrected / wrong word | 3.7 [3.0, 4.5] / 22.9 [21.3, 24.6] | | | |
| curated common misspellings: corrected / wrong word | 16.7 [10.4, 25.7] / 17.8 [11.2, 26.9] | | | |
| FALSE POSITIVE: correct word changed to another spelling | 0.4 [0.3, 0.5] | 0.5 [0.4, 0.7] | 0.3 [0.2, 0.4] † | 0.1 [0.0, 0.2] |
| ... of which common dictionary words | 0.00 [0.00, 0.02] | | | |
| ... of which rarer dictionary words | 0.0 [0.0, 0.1] | | | |
| ... of which unknown lower-case words (slang, rare, typos in the source) | 4.5 [3.5, 5.7] | | | |
| ... of which names (capitalised, unknown) | 4.4 [2.3, 6.4] | | | |
| ... of which ALL-CAPS acronyms | 25.0 [11.1, 44.1] † | | | |
| ... of which URL / number / handle chunks | 3.1 [0.4, 7.1] | | | |
| apostrophe inserted into a correct word (separate, may be wanted) | 0.2 [0.1, 0.3] | 0.3 [0.2, 0.4] | 0.0 [0.0, 0.0] † | 0.3 [0.2, 0.5] |
| whole text typed exactly: left unchanged | 89.5 [88.0, 91.3] | 88.3 [86.3, 90.1] | 88.8 [85.2, 94.8] † | 92.5 [90.4, 94.7] |
| typed in lower case: sentence starts capitalised | 95.1 [91.3, 98.2] | | | |
| typed in lower case: pronoun I (I, I'm, I'll ...) | 91.8 [88.9, 94.6] | | | |
| typed in lower case: proper nouns capitalised | 9.7 [7.3, 12.8] | | | |
| typed in lower case: ALL-CAPS acronyms restored | 7.8 [3.2, 16.5] † | | | |
| typed in lower case: false capital on a lower-case word (lower is better) | 0.3 [0.2, 0.5] | | | |
| curated, contractions restored (dont to don't) (n=35) | 100.0 [90.1, 100.0] | | | |
| curated, contraction look-alikes left alone (n=17) | 76.5 [52.7, 90.4] | | | |
| curated, i / i'm capitalisation (n=16) | 87.5 [64.0, 96.5] | | | |
| curated, lower-case proper nouns / brands / acronyms capitalised (n=61) | 75.4 [63.3, 84.5] | | | |
| curated, names that are ordinary words left alone (n=14) | 100.0 [78.5, 100.0] | | | |
| curated, text-speak kept or acceptable (n=21) | 95.2 [77.3, 99.2] | | | |
| KSR on the top-1,000 data-driven phrases | 36.7 [35.8, 37.5] (14.8 keys plain, 9.4 with suggestions, per phrase) | | | |
| KSR on the hand-written everyday phrases | 38.3 [36.4, 40.3] (14.6 keys plain, 9.0 with suggestions, per phrase) | | | |


Cost on the JVM (not a device; the machine is shared with other jobs, so the first of two identical runs is quoted at the end for comparison): letter key p50 0.065 ms, p95 1.04 ms, p99 1.28 ms (155,190 keys); word-boundary key p50 0.013 ms, p95 0.060 ms, p99 3.1 ms (38,963 keys; autocorrect on an unknown word scans the dictionary); cold load 2.7 s for the first engine in the JVM (class loading and JIT) and 95 ms with a warm JIT; retained heap of the loaded tables 23.3 MB; assets 1,172,055 bytes (`dict_full_en.txt` 1,041,323, `bigrams_en.txt` 123,134, `casing_en.txt` 7,598). Other run: letter key p50 0.065 ms, p99 1.31 ms; word-boundary key p99 3.1 ms; cold load 2.6 s first, 136 ms warm; heap 23.3 MB. The accuracy tables of the two runs are identical (checked key by key).

## 9. Results: Python baselines and headroom

Same items, same metric code, trained only on the TRAIN split (10.5 M tokens, 4.5 M distinct trigrams, 40,000-word
vocabulary, discounts d3 = 0.828, d2 = 0.742). `app_freq_only` is frequency-ordered prefix completion with a fixed starter
list (the shipped algorithm without its bigram table); `app_python` is the port of the shipped path, checked equal to the
Kotlin engine; `app_python_ctxfix` is the shipped algorithm with the bigram lookup keyed on the REAL previous word (what the
code's own comments intend, see F2); `kn_trigram` is interpolated Kneser-Ney trigram ("what a small on-device n-gram can do",
about 4.5 M trigram types here, i.e. far too big to ship as is); SymSpell (symspellpy, MIT; edit distance 1 and 2) and Norvig's
corrector run over the app's own 118,708-word lexicon with train-split frequencies. These autocorrectors replace any word that is
not in the lexicon with its most frequent neighbour within edit distance 1 (SymSpell d1) or 2, never touch real words, and have no
names list, no casing and no strength setting. They are references for what a plain edit-distance lookup achieves on the same items,
not candidates to ship.

split `test`. Percent with a 95% interval: document-level bootstrap (KSR: bootstrap of sum(saved)/sum(plain)); Wilson for 0/1 metrics at 0 % or 100 % and for sets where every item is its own document. † = fewer than 30 effective documents (Kish), so the interval is too narrow.

#### Next word, top-3 (natural context)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| all | 11.6 [11.0, 12.2] | 7.7 [7.1, 8.4] | 11.6 [10.9, 12.2] | 11.6 [10.9, 12.2] | 29.8 [28.9, 30.9] |
| conv | 11.4 [10.6, 12.3] | 6.9 [6.2, 7.6] | 11.4 [10.4, 12.4] | 11.4 [10.4, 12.4] | 31.8 [30.3, 33.1] |
| formal | 12.2 [11.0, 13.4] † | 9.8 [8.3, 10.9] † | 12.2 [11.0, 13.3] † | 12.2 [11.0, 13.3] † | 24.9 [22.6, 26.4] † |
| unseen | 11.3 [10.1, 12.6] | 7.2 [6.1, 8.3] | 11.3 [10.2, 12.5] | 11.3 [10.2, 12.5] | 30.8 [29.1, 32.6] |

#### Next word, top-1

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| all | 5.4 [5.0, 5.9] | 3.7 [3.2, 4.2] | 5.4 [5.0, 5.9] | 5.4 [5.0, 5.9] | 18.5 [17.6, 19.5] |
| conv | 5.2 [4.6, 5.9] | 3.2 [2.7, 3.8] | 5.2 [4.6, 5.8] | 5.2 [4.6, 5.8] | 20.2 [19.0, 21.4] |
| formal | 5.2 [4.4, 6.1] † | 5.8 [4.8, 6.6] † | 5.2 [4.4, 6.0] † | 5.2 [4.4, 6.0] † | 14.8 [13.6, 16.0] † |
| unseen | 6.0 [5.0, 7.0] | 2.5 [1.9, 3.2] | 6.0 [5.0, 6.9] | 6.0 [5.0, 6.9] | 18.8 [17.4, 20.3] |

#### Next word, MRR@8

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| all | 9.2 [8.8, 9.7] | 6.2 [5.6, 6.8] | 9.2 [8.8, 9.7] | 9.2 [8.8, 9.7] | 25.7 [24.8, 26.6] |
| conv | 9.1 [8.4, 9.8] | 5.5 [5.0, 6.1] | 9.1 [8.4, 9.8] | 9.1 [8.4, 9.8] | 27.5 [26.3, 28.7] |
| formal | 9.3 [8.3, 10.1] † | 8.5 [7.2, 9.4] † | 9.3 [8.4, 10.1] † | 9.3 [8.4, 10.1] † | 21.1 [19.5, 22.3] † |
| unseen | 9.6 [8.5, 10.6] | 5.3 [4.6, 6.1] | 9.6 [8.6, 10.5] | 9.6 [8.6, 10.5] | 26.6 [25.2, 28.0] |

#### Next word, top-3 by words of context (same targets)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| n=1 | 11.7 [10.9, 12.4] | 7.6 [6.9, 8.4] | 11.7 [11.0, 12.4] | 11.7 [11.0, 12.4] | 18.2 [17.3, 19.2] |
| n=2 | 11.7 [10.9, 12.4] | 7.6 [6.9, 8.4] | 11.7 [11.0, 12.4] | 11.7 [11.0, 12.4] | 29.5 [28.4, 30.6] |
| n=3 | 11.7 [10.9, 12.4] | 7.6 [6.9, 8.4] | 11.7 [11.0, 12.4] | 11.7 [11.0, 12.4] | 29.5 [28.4, 30.6] |

#### Prefix completion after 1 letter(s), top-3 (engine list)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| nprev=0 | 37.9 [36.6, 39.1] | 37.9 [36.7, 39.0] | 37.9 [36.7, 39.0] | 37.9 [36.7, 39.0] | 25.7 [24.7, 26.7] |
| nprev=1 | 38.6 [37.3, 39.7] | 38.6 [37.3, 39.8] | 38.6 [37.3, 39.8] | 39.8 [38.6, 41.0] | 51.7 [50.4, 52.9] |
| nprev=2 | 38.3 [36.9, 39.5] | 38.3 [36.9, 39.5] | 38.3 [36.9, 39.5] | 39.5 [38.2, 40.7] | 59.9 [58.4, 61.3] |

#### Prefix completion after 2 letter(s), top-3 (engine list)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| nprev=0 | 53.7 [52.3, 55.1] | 54.1 [52.7, 55.5] | 53.7 [52.3, 55.0] | 54.1 [52.7, 55.5] | 48.0 [46.8, 49.5] |
| nprev=1 | 53.6 [52.1, 55.1] | 54.1 [52.6, 55.6] | 53.6 [52.1, 55.1] | 54.7 [53.2, 56.2] | 67.5 [66.1, 68.9] |
| nprev=2 | 52.9 [51.3, 54.4] | 53.4 [51.9, 55.0] | 52.9 [51.4, 54.5] | 54.0 [52.6, 55.5] | 71.5 [70.1, 72.9] |

#### Prefix completion after 3 letter(s), top-3 (engine list)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| nprev=0 | 71.0 [69.4, 72.6] | 71.5 [69.8, 73.3] | 71.0 [69.3, 72.8] | 71.0 [69.3, 72.8] | 66.2 [64.4, 68.1] |
| nprev=1 | 70.9 [69.3, 72.5] | 71.4 [69.9, 73.1] | 70.9 [69.3, 72.6] | 71.0 [69.4, 72.7] | 81.2 [79.8, 82.7] |
| nprev=2 | 70.5 [68.8, 72.4] | 71.1 [69.5, 72.8] | 70.5 [68.9, 72.3] | 70.7 [69.0, 72.5] | 82.7 [81.2, 84.1] |

#### Prefix completion, visible-strip top-3 (1 letter)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| nprev=0 | 30.7 [29.5, 31.9] | 30.7 [29.6, 31.8] | 30.7 [29.6, 31.8] | 30.7 [29.6, 31.8] | 20.8 [19.8, 21.7] |
| nprev=1 | 31.6 [30.4, 32.8] | 31.6 [30.5, 32.8] | 31.6 [30.5, 32.8] | 33.0 [31.8, 34.2] | 45.0 [43.8, 46.2] |
| nprev=2 | 31.3 [30.0, 32.5] | 31.3 [30.0, 32.5] | 31.3 [30.0, 32.5] | 32.5 [31.3, 33.7] | 54.3 [53.0, 55.7] |

#### Keystroke saving rate (3 visible suggestions, strict case)

| group | engine (shipped) | app_freq_only | app_python | app_python_ctxfix | kn_trigram |
|---|---|---|---|---|---|
| all | 30.3 [29.7, 30.9] | 29.9 [29.3, 30.5] | 30.6 [30.0, 31.2] | 30.6 [29.9, 31.2] | 41.6 [40.9, 42.4] |
| conv | 29.5 [28.6, 30.3] | 29.2 [28.3, 29.9] | 30.0 [29.1, 30.7] | 30.1 [29.2, 30.9] | 42.7 [41.5, 43.8] |
| formal | 30.5 [29.3, 32.6] † | 30.2 [29.1, 31.9] † | 30.6 [29.4, 32.4] † | 30.6 [29.3, 32.6] † | 39.7 [38.9, 41.0] † |
| unseen | 31.5 [30.6, 32.3] | 31.0 [30.2, 31.9] | 31.7 [30.9, 32.6] | 31.7 [30.9, 32.6] | 42.3 [41.4, 43.3] |

#### Synthetic typos, 1% per character: corrected to gold

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 35.9 [33.8, 37.9] | 66.7 [64.4, 68.9] | 68.2 [65.8, 70.3] | 68.2 [65.8, 70.4] |
| ed:1 | 36.1 [34.0, 38.2] | 68.1 [66.0, 70.2] | 68.1 [66.0, 70.2] | 68.1 [66.0, 70.2] |
| ed:2 | 22.0 [10.0, 35.7] | 0.0 [0.0, 8.6] | 70.7 [55.8, 85.0] | 70.7 [55.8, 85.0] |
| ed:3+ | n/a | n/a | n/a | n/a |
| typed_in_dict:true | 2.3 [1.1, 3.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] |
| typed_in_dict:false | 45.1 [43.0, 47.4] | 85.1 [83.3, 86.8] | 87.0 [85.3, 88.6] | 87.0 [85.3, 88.6] |

#### Synthetic typos, 1% per character: changed to a wrong word

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 17.5 [15.8, 19.1] | 9.0 [7.8, 10.1] | 9.8 [8.6, 11.1] | 9.8 [8.6, 11.1] |
| ed:1 | 17.3 [15.6, 19.0] | 8.7 [7.4, 9.9] | 9.4 [8.3, 10.7] | 9.4 [8.2, 10.7] |
| ed:2 | 26.8 [14.3, 41.9] | 22.0 [9.5, 36.4] | 26.8 [12.8, 41.9] | 26.8 [12.8, 41.9] |
| ed:3+ | n/a | n/a | n/a | n/a |
| typed_in_dict:true | 1.4 [0.4, 2.6] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] |
| typed_in_dict:false | 22.0 [20.0, 23.9] | 11.4 [9.8, 13.0] | 12.5 [10.9, 14.2] | 12.5 [10.9, 14.2] |

#### Synthetic typos, 3% per character: corrected to gold

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 30.8 [28.6, 32.8] | 61.7 [59.7, 63.7] | 64.9 [62.9, 66.9] | 65.0 [63.0, 67.0] |
| ed:1 | 32.5 [30.0, 34.8] | 66.3 [64.0, 68.5] | 66.3 [64.0, 68.5] | 66.4 [64.1, 68.6] |
| ed:2 | 8.1 [3.9, 13.4] | 0.0 [0.0, 2.8] | 47.4 [37.0, 57.8] | 48.1 [37.8, 58.6] |
| ed:3+ | 0.0 [0.0, 49.0] | 0.0 [0.0, 49.0] | 0.0 [0.0, 49.0] | 0.0 [0.0, 49.0] |
| typed_in_dict:true | 1.9 [0.7, 3.3] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] |
| typed_in_dict:false | 38.8 [36.1, 41.2] | 78.7 [76.8, 80.7] | 82.8 [81.1, 84.7] | 82.9 [81.2, 84.8] |

#### Synthetic typos, 3% per character: changed to a wrong word

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 17.2 [15.5, 18.7] | 10.8 [9.3, 12.2] | 12.6 [11.2, 14.0] | 12.5 [11.0, 13.9] |
| ed:1 | 17.0 [15.4, 18.6] | 9.5 [8.0, 10.8] | 10.5 [9.1, 11.9] | 10.4 [9.1, 11.8] |
| ed:2 | 18.5 [11.8, 24.7] | 28.9 [21.6, 36.4] | 41.5 [32.8, 49.3] | 40.7 [32.3, 48.6] |
| ed:3+ | 25.0 [4.6, 69.9] | 0.0 [0.0, 49.0] | 25.0 [4.6, 69.9] | 25.0 [4.6, 69.9] |
| typed_in_dict:true | 1.2 [0.2, 2.3] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] |
| typed_in_dict:false | 21.6 [19.5, 23.6] | 13.7 [11.9, 15.4] | 16.1 [14.2, 17.7] | 15.9 [14.1, 17.6] |

#### Synthetic typos, 6% per character: corrected to gold

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 32.1 [29.8, 34.2] | 58.7 [56.2, 60.7] | 63.9 [61.7, 65.9] | 63.9 [61.7, 65.9] |
| ed:1 | 35.1 [32.9, 37.6] | 66.9 [64.5, 69.2] | 66.9 [64.5, 69.2] | 66.9 [64.5, 69.2] |
| ed:2 | 11.6 [7.6, 16.4] | 0.0 [0.0, 1.7] | 46.9 [40.3, 53.7] | 46.9 [40.3, 53.7] |
| ed:3+ | 0.0 [0.0, 14.3] | 0.0 [0.0, 14.3] | 0.0 [0.0, 14.3] | 0.0 [0.0, 14.3] |
| typed_in_dict:true | 1.8 [0.7, 3.3] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] |
| typed_in_dict:false | 40.4 [37.7, 43.3] | 74.9 [72.4, 77.0] | 81.6 [79.5, 83.5] | 81.6 [79.5, 83.5] |

#### Synthetic typos, 6% per character: changed to a wrong word

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 15.8 [14.1, 17.4] | 10.5 [9.0, 12.1] | 12.9 [11.4, 14.4] | 12.9 [11.4, 14.4] |
| ed:1 | 15.3 [13.7, 16.9] | 7.6 [6.3, 9.1] | 8.5 [7.2, 9.9] | 8.5 [7.2, 9.9] |
| ed:2 | 20.5 [14.9, 25.9] | 33.0 [27.1, 39.2] | 45.1 [38.0, 51.6] | 45.1 [38.0, 51.6] |
| ed:3+ | 0.0 [0.0, 14.3] | 4.3 [0.0, 15.0] † | 34.8 [14.3, 54.2] † | 34.8 [14.3, 54.2] † |
| typed_in_dict:true | 2.1 [0.8, 3.5] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] | 0.0 [0.0, 0.9] |
| typed_in_dict:false | 19.5 [17.7, 21.5] | 13.3 [11.6, 15.5] | 16.5 [14.5, 18.7] | 16.5 [14.5, 18.7] |

#### Real public misspellings: corrected to gold

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 3.7 [3.0, 4.5] | 27.0 [25.3, 28.7] | 36.4 [34.6, 38.3] | 36.6 [34.8, 38.5] |
| ed:1 | 7.9 [6.3, 9.7] | 69.7 [66.7, 72.5] | 69.7 [66.7, 72.5] | 69.7 [66.7, 72.5] |
| ed:2 | 2.7 [1.6, 4.3] | 0.0 [0.0, 0.7] | 41.9 [37.9, 46.1] | 42.1 [38.1, 46.2] |
| ed:3+ | 0.1 [0.0, 0.6] | 0.0 [0.0, 0.4] | 0.0 [0.0, 0.4] | 0.4 [0.2, 1.1] |

#### Real public misspellings: changed to a wrong word

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 22.9 [21.3, 24.6] | 20.4 [18.9, 22.0] | 35.8 [34.0, 37.7] | 35.6 [33.8, 37.5] |

#### FALSE POSITIVES: correct words changed (spelling)

| group | engine (shipped) | symspell_d1 | symspell_d2 | norvig |
|---|---|---|---|---|
| all | 0.4 [0.3, 0.5] | 0.7 [0.5, 0.8] | 1.0 [0.8, 1.1] | 1.0 [0.8, 1.1] |
| conv | 0.5 [0.4, 0.7] | 1.0 [0.8, 1.2] | 1.3 [1.1, 1.6] | 1.3 [1.1, 1.6] |
| formal | 0.3 [0.2, 0.4] † | 0.6 [0.4, 0.7] † | 1.0 [0.8, 1.3] † | 1.0 [0.8, 1.3] † |
| unseen | 0.1 [0.0, 0.2] | 0.1 [0.1, 0.2] | 0.2 [0.1, 0.3] | 0.2 [0.1, 0.3] |
| dict_top5k | 0.00 [0.00, 0.02] | 0.00 [0.00, 0.02] | 0.00 [0.00, 0.02] | 0.00 [0.00, 0.02] |
| dict_rare | 0.0 [0.0, 0.1] | 0.0 [0.0, 0.1] | 0.0 [0.0, 0.1] | 0.0 [0.0, 0.1] |
| oov_lower | 4.5 [3.5, 5.7] | 7.3 [5.8, 8.7] | 10.1 [8.5, 12.0] | 10.1 [8.5, 12.0] |
| oov_name | 4.4 [2.3, 6.4] | 7.9 [4.3, 10.9] | 14.7 [8.9, 19.9] | 14.7 [8.9, 19.9] |
| oov_acronym | 25.0 [11.1, 44.1] † | 71.1 [56.0, 87.5] † | 81.6 [70.4, 93.3] † | 81.6 [70.4, 93.3] † |
| url_number_handle | 3.1 [0.4, 7.1] | 5.8 [0.9, 11.7] | 8.1 [3.0, 14.1] | 8.1 [3.0, 14.1] |



Optional upper bound, distilgpt2 (82 M parameters, Apache-2.0, ONNX fp32 run with onnxruntime; no torch needed), next word
only, whole sentence-so-far as context, first 250 targets per source (2,000), words read off the next-token distribution
(`lm_baseline.py` explains why this is a lower bound for words that need several GPT-2 tokens and an upper bound for the
common single-token words):

| | targets | top-1 | top-3 | top-5 | MRR@8 |
|---|---|---|---|---|---|
| distilgpt2, all targets | 2,000 | 17.1 | 28.0 | 33.8 | 23.9 |
| distilgpt2, single token targets | 1,774 | 19.2 | 31.5 | 38.0 | 26.9 |

Single-token targets are 88.7 % of the sample. No confidence intervals here: this is a one-off ceiling, not a tracked metric.

## 10. What the benchmark already found

These are measurements of the frozen engine, not opinions; each is a candidate target for the optimisation pass. (Round 19 took F5 to F8 and the autocorrect half of F4: see "Round 19 results — autocorrect" below; the numbers in this section stay those of the frozen engine.)

**F1. The engine predicts the next word from one word of context, and uses no trigram.** Asking the same 7,103
targets with exactly 1, 2 and 3 previous words gives identical results to the last digit (top-3 11.7 % in all three
rows; the sweep table in Appendix A). The next-word list comes from `NativeSuggest.bigramFollowers(prevWord)`, a table of
3,651 head words with at most 6 followers each, topped up with a fixed starter list (`the and you that have for with this`).
A Kneser-Ney trigram trained on the same TRAIN split reaches 29.8 % top-3 on the same targets (the shipped path
11.6 %, frequency-only 7.7 %), a gap of 18.2 points. That gap is NOT all "using the context it is given",
because the Kneser-Ney model is trained in-domain (on the train split of the same corpora the test items come from) while the engine's
bigram table was built from WordNet glosses. The context sweep separates the two: with ONE word of context the trigram model
(effectively an interpolated bigram) already reaches 18.2 % against the engine's 11.7 %, so about 6.5 points are better bigram
DATA, and the other 11 or so (18.2 to 29.5) come from the second context word. The unseen-domain slice, whose sources are in
nobody's train split, is a partial control for memorisation: the trigram still scores 30.8 % there against the engine's 11.3 %
(conv 31.8 against 11.4), so the gap is not an artefact of testing on the training domain, although the trained text is
conversational too. The distilgpt2 ceiling is 31.5 % top-3 on single-token targets.

**F2. While a word is being typed, the bigram table is looked up under the half-typed word, so it never helps
completion.** `NativeTypingEngine.candidates` takes the "previous word" from the last run of letters in the field text before the
caret. With nothing typed that is the word before the space; after one letter has been typed it is the half-typed word itself
(`th`), which has no entry, so the bigram leads are empty for every prefix of one letter or more. Prefix completion therefore
ignores context: top-3 after one letter is 37.9 / 38.6 / 38.3 % with 0 / 1 / 2 previous words known (engine list, Appendix A).
The same algorithm with the lookup keyed on the real previous word (`app_python_ctxfix`; the Python port was checked equal to
the Kotlin engine over 18,191 lists) scores 39.8 % top-3 after one letter with one previous word (shipped 38.6 %), a gain of about one point (the table has only 3,651 heads with
at most 6 followers each); the larger prize is F1.
The port first disagreed with the engine on 971 lists precisely because it had "fixed" this; the quirk is real. A related
detail: the previous word is split at apostrophes (`don't` is read as `t`), so the table is consulted under a fragment after a contraction.

**F3. The typed word takes one of the three visible slots, which costs 7 to 9 points of top-3 at every prefix length.**
After the first letter the strip is `[typed word, suggestion, suggestion]` in portrait. Top-3 after 1 letter is 38.6 % for the
engine's list but 31.6 % for what is visible (2 letters: 53.6 vs 44.6; 3 letters: 70.9 vs 63.3). Whether that slot is worth
its cost (it is the place the user taps to keep the word as typed) is a product decision, but it is a measurable one now.

**F4. Contractions and the pronoun "I" cannot be predicted.** None of the 247 contraction targets (`don't`, `it's`, `I'm`) is in the
engine's top 8 (0.0 % [0.0, 1.5], Wilson; the bigram table contains no apostrophe forms at all), and the pronoun "I" is in the top 3 for 3.1 % of its
294 targets, always as lower-case `i` (exact-case top-3: 0 of 294). Such words are only rescued afterwards by `ContractionRules`
and `fixLoneI`, when the user has already typed them.

**F5. Autocorrect fixes about a third of typing slips, changes another sixth into a wrong word, and does nothing about real-word errors.**
At 3 % errors per character: 30.8 % corrected [28.6, 32.8], 52.1 % left as typed, 17.2 % changed to a wrong word [15.5, 18.7]. When
the engine acts, it is right about 64 % of the time. Typos that happen to spell another word (21.6 % of the set, for example
`from` typed as `form`) are corrected 1.9 % [0.7, 3.3] of the time and changed to another word 1.2 %: the engine does no context-sensitive correction. (So "never
touches a real word" is true of words typed as intended, F6, with the contraction look-alikes of F8 as the exception, not of real-word slips.)
Typos two edits away are corrected 8.1 % of the time. On real public misspellings the rows to read are the comparable ones: at edit
distance 1 (967 pairs) the engine corrects 7.9 % [6.3, 9.7] and changes 27.0 % [24.3, 29.9] to a wrong word, i.e. it is wrong three to
four times as often as right; on the Wikipedia list (255 pairs, adult slips) 8.2 % [5.4, 12.3] against 17.6 % [13.5, 22.8]. The pooled
headline (3.7 % [3.0, 4.5] corrected, 22.9 % [21.3, 24.6] wrong, 2,500 pairs) is diluted by Birkbeck, which is 88 % of the set
(2,211 pairs, children's orthographic errors, 968 pairs in all at edit distance 3 or more). On the 90 hand-picked common misspellings
of the test half 16.7 % [10.4, 25.7] are corrected, 65.6 % are left as typed and 17.8 % are changed to a wrong word (`gaurd` becomes
`gauge`, `cheif` becomes `shelf`, `dilema` becomes `cinema`, `preceed` becomes `pressed`; `acheive`, `calender`, `concious`,
`enviroment`, `occassion` and 54 more are left as typed).
For contrast (section 9), SymSpell at edit distance 1 over the same lexicon corrects 61.7 % of the 3 % synthetic typos with
10.8 % changed to a wrong word, and 27.0 % of the real misspellings (edit distance 1: 69.7 % against the engine's 7.9 %),
at a false-positive rate of 0.7 % against the engine's 0.4 % (the intervals do not overlap: the engine's upper end is 0.47 %, SymSpell's lower end 0.55 %, which the one-decimal tables round to the same 0.5). The engine is more careful with
words it does not know (4.5 % of unknown lower-case words changed against 7.3 %; acronyms 25.0 % against 71.1 %), yet it gives
up about half of the fixes a plain edit-distance lookup finds and is wrong more often when it does act. So the fix rate has
headroom, and combining an edit-distance lookup with a gate for names and acronyms is the obvious experiment.

**F6. Autocorrect's false positives are all unknown words: names, slang, acronyms, handles.** 0.4 % of word events (109 of 28,930) are
changed to a different spelling [0.3, 0.5]; none of the 26,592 dictionary words is (95 % upper bound 0.014 %, Wilson, events treated as
independent; the 58 apostrophe insertions, F8, are counted in a separate column). For words not in the dictionary: lower-case
slang or typos in the source 4.5 % [3.5, 5.7], capitalised names 4.4 % [2.3, 6.4], ALL-CAPS acronyms 25.0 % [11.1, 44.1],
URL / number / handle chunks 3.1 % [0.4, 7.1]. The most frequent offenders in the test split: `Ziri` to `Siri` (9), `Manette` to `Nanette` (3),
`chikku` to `chinky` (3), `numpy` to `bumpy` (2), `mrng` to `meng` (2), plus single hits such as `Grisha`, `Stiva`, `Barsad`, `AAMI`,
`IDEMA` and `NZIER`. Typed exactly as written, 10.5 % of the 2,400 test messages come out different (unchanged: 89.5 % [88.0, 91.3]);
apostrophe insertions (`dont`, `thats`, `im`, `cant` and their capitalised forms: 0.2 % of words, probably wanted) are the most
frequent single change.

**F7. Proper nouns are mostly not capitalised: 9.7 % of mid-sentence capitalised words come out capitalised when typed in lower
case.** The casing table has 351 entries: 301 "always" entries (acronyms, tech and consumer brands, places, languages and nationalities,
months, days) and 50 context-dependent words; it has no section for given names. Sentence starts (95.1 %) and the pronoun I (91.8 %)
work, false capitals are rare (0.3 %), and all-caps acronyms are restored for 7.8 % of the cases in running text. On the curated
checklist 46 of 61 entities are capitalised; the misses are all nine given names (0 of 9: `robert`, `michael`, `jennifer`, `matthew`,
`emma`, `liam`, `laura`, `rachel`, `amanda`) and `scotland`, `snapchat`, `atm`, `vpn`, `american`, `british`: the table is a list, not a
model. (An earlier version of the set passed 5 of the 9 name rows for free: their frame put the name at the start of a sentence, where
the board's auto-capitalisation capitalises it whatever the table says. Removing that frame lowered this row from 83.6 % to 75.4 %.)

**F8. Contraction and text-speak rules have sharp edges (curated sets, test half).** Restoring `dont`, `im`, `ive` ... works
(35 of 35; Wilson lower bound 90.1 %). Real words that look like contractions are rewritten: `ill` becomes `I'll` ("i feel ill today" becomes "I feel I'll
today", "the hospital treats the ill" becomes "the I'll"), and `lets` becomes `let's` in "she lets the dog out" (13 of 17 look-alike
rows pass, 76.5 % [52.7, 90.4]). `i'm` and `i'll` typed WITH the apostrophe mid-sentence are not capitalised ("well i'll see" becomes
"Well i'll see", "i'm not sure if i'm ready" keeps its second `i'm`: 14 of 16 `i` rows pass). The chat abbreviations survive (20 of 21 rows; the
casing table turns `thx` into `THX`). Names that are also ordinary words (`may`, `will`, `mark`, `apple`) are left alone (14 of 14).

**F9. At the start of a sentence the empty-prefix suggestion list is lower-case.** Of 1,087 sentence-start targets the right word is in
the top 3 for 5.1 %, but with the right capitalisation for none (0 of 1,087); the same holds for capitalised mid-sentence words (3.1 %
ignoring case, 0 with case) and the pronoun I (3.1 % and 0). KSR strict (30.3 %) and lenient (30.7 %), run on the same 1,200 units, differ by +0.4 points
[0.3, 0.6] (paired), so the effect on keystroke savings is small. This benchmark does not score what the board does with a tapped lower-case word at a sentence start.

**F10. Typing messages with the suggestions saves 30.3 % of key presses, and whole common phrases 37 to 38 %.** KSR strict is 30.3 %
[29.7, 30.9] (conv 29.5 [28.6, 30.3], formal 30.5 [29.3, 32.6] †, unseen 31.5 [30.6, 32.3]); keystrokes saved per word 1.53; 0.82 suggestion taps per word. The 1,000 most frequent training phrases
save 36.7 % [35.8, 37.5] (14.8 keys down to 9.4), the 202 hand-written everyday phrases 38.3 % [36.4, 40.3] (14.6 down to 9.0). 98.3 % of the texts typed with
suggestions end up character-for-character equal to the target, i.e. suggestion taps and autocorrect rarely corrupt text under this
user model; the exceptions are the false positives of F6. The cost side is small: see section 8.

## 11. Commercial keyboards

We cannot run Gboard, Microsoft SwiftKey, the iOS keyboard or Samsung Keyboard in this sandbox, so none of them
appears in the measured tables. What follows is only what could be traced to a source that was actually opened for this
document on 2026-10-18; anything not found is said to be not found.

### 11a. Published figures that can be verified

| source | what it reports | metric and conditions | comparable to our numbers? |
|---|---|---|---|
| Hard, Rao, Mathews, Ramaswamy, Beaufays, Augenstein, Eichner, Kiddon, Ramage. *Federated Learning for Mobile Keyboard Prediction.* 2018 (v2 2019), arXiv:1811.03604 (cs.CL), https://arxiv.org/abs/1811.03604 | Gboard next-word prediction. Table 3, server-hosted logs: **n-gram FST baseline top-1 13.0 %, top-3 22.1 %**; server-trained CIFG 16.5 % / 27.1 %; federated CIFG 16.4 % / 27.0 %. Table 4, client caches, top-1: n-gram 12.5 ± 0.2, server CIFG 15.0 ± 0.5, federated CIFG 15.8 ± 0.3. Table 5, live traffic "prediction impression recall": n-gram 5.24 / 11.05 (top-1 / top-3), federated CIFG 5.82 / 13.75. | Recall = correct predictions / total tokens. Test: 25,000 sentences from opted-in US Gboard users' text logs (4.1 words per sentence on average; the paper gives the logs data overall as about 60 % chat, not a figure for this test set specifically); the n-gram is Gboard's production 5-gram FST (1.25 M n-grams, 164 k unigrams) and **includes personalised user-history, contacts and email models**; the CIFG has a 10,000-word vocabulary and is 1.4 MB. | **No.** Different text (real keyboard logs, mostly chat, vs public corpora here), personalised baseline, different token counting (all tokens vs our word targets, OOV counted as misses), different vocabulary. Same order of magnitude as our next-word 5.4 % top-1 / 11.6 % top-3 only in the weakest sense: our engine has NO trigram and ONE word of context; their production n-gram is 5-gram with personalisation. |
| Trnka and McCoy. *Evaluating Word Prediction: Framing Keystroke Savings.* ACL-08: HLT Short Papers, pp. 261-264, 2008, https://aclanthology.org/P08-2066/ | The definition we use: KS = (keys_normal - keys_with_prediction) / keys_normal. Table 1: a trigram model trained and tested separately on each corpus reaches 48.9 % (AAC email), 43.8 % (Callhome), 48.3 % (Charlotte), 42.3 % (SBCSAE), 49.0 % (MICASE), 60.4 % (Switchboard), 53.1 % (Slate) keystroke savings. Text: 58.7 % with 5 predictions on Switchboard word prediction (theoretical limit 78.4 %). The paper cites Copestake (1997) that 50-60 % may be the most to expect in practice. | Simulated "perfect" user who takes a prediction as soon as it appears; punctuation outside words removed; capitals count as one key press; a speak/newline key is included; windows of 1-10 predictions in the figures (the text I read does not state the window for Table 1); in-domain training and testing per corpus. | **No.** Our KSR (30.3 % strict, 3 visible slots, one of which holds the typed word after the first letter, punctuation costs keys, no in-domain training) uses a stricter user model; it is the same formula. The paper is the reason this document states its user model explicitly: a KSR number is meaningless without it. |
| Yu, Kulkarni, Lee, Kim (Samsung). *An Embedded Deep Learning based Word Prediction.* 2017, arXiv:1707.01662 (cs.CL), https://arxiv.org/abs/1707.01662 | Table 3, keystroke savings / word prediction rate: proposed model 65.11 / 34.38 %, **Apple 64.35 / 33.73, SwiftKey 62.39 / 31.14, Samsung 59.81 / 28.84, Google 58.89 / 28.02**. | A manually curated set of 102 sentences (926 words, 3,746 characters, formal and informal) typed into each commercial keyboard and judged by three human evaluators; personalisation minimised "to the best of our efforts"; the same number of predictions for all solutions. KSS = share of key strokes not pressed against a keyboard without prediction or completion; WPR = percent of correct word predictions. Keyboard versions are not stated. | **No.** The authors are Samsung employees and the paper proposes a model that tops the table; 102 sentences is a small sample; the version of each keyboard is not given; the metric is the same family as ours but the data, the user model and the number of predictions differ. It is the only third-party-style comparison across the four products found. |
| Xu, Zhang, Andrew, Choquette-Choo, Kairouz, McMahan, Rosenstock, Zhang. *Federated Learning of Gboard Language Models with Differential Privacy.* 2023, arXiv:2305.18465 (comment: ACL industry track), https://arxiv.org/abs/2305.18465 | Gboard's language-model features: next-word prediction (NWP, vocabulary about 10-20 k words), Smart Compose inline suggestions, on-the-fly rescoring (about 30 k words); training accuracy tracked as "top-1 in-vocab accuracy". No end-user accuracy table to compare with. | n/a | Not comparable (no numbers for our metrics). Cited for the architecture and vocabulary sizes: tens of thousands of words, neural, trained on-device. |
| Ramaswamy, Mathews, Rao, Beaufays. *Federated Learning for Emoji Prediction in a Mobile Keyboard.* 2019, arXiv:1906.04329 (cs.CL), https://arxiv.org/abs/1906.04329 | Gboard emoji prediction: best federated model Accuracy@1 0.256, best server-trained 0.239 (Table 2); a word-level LM for next word reaches Accuracy@1 of 13.7 % on that paper's vocabulary. | Accuracy@1 over examples that contain an emoji; the 13.7 % is a pre-training LM on the paper's own vocabulary. | Not comparable. Clackpad has no emoji prediction. |

What these sources do support, carefully: a production keyboard's n-gram predictor, with personalisation, hits the first
suggestion about 12-13 % of the time on real chat logs and the first three about 22 %; a small neural model adds a few points
(top-1 +3.5, top-3 +5.0 on the logs); keystroke savings under a generous user model are 42-60 % for in-domain trigram word
prediction and 59-65 % on a small mixed set for the four commercial keyboards. Our shipped engine is at 5.4 % / 11.6 % on public text
(different data) and 30.3 % KSR under a stricter model; the Python Kneser-Ney trigram trained on the same public train split is
the apples-to-apples yardstick for what a small n-gram can do on THIS data (section 9).

Searched for and not found: any SwiftKey, Apple or Samsung statement of top-k accuracy or KSR in their own documentation;
independent peer-reviewed top-3 comparison of Gboard and SwiftKey. Industry figures such as "keystrokes saved" totals are
marketing counts, not evaluations, and are not used.

### 11b. Feature parity matrix (documented behaviour)

Each cell is what the vendor's own support page says; page IDs in brackets are listed below the table. "Not found" means the
pages opened for this document do not mention it, which is weaker than "not supported". Clackpad's status is from this
repository's code at the benchmarked commit.

| behaviour | Gboard | Microsoft SwiftKey | iOS keyboard | Samsung Keyboard | **Clackpad (this repo)** |
|---|---|---|---|---|---|
| Autocorrect as you type | "Misspelled words might be corrected as you type." [G1] | With autocorrect or quick prediction insert on, "Microsoft SwiftKey will automatically insert a prediction for you when you tap the spacebar"; without it the spacebar inserts a plain space [S1] | "Auto-Correction uses your keyboard dictionary to spellcheck words as you type"; on by default [A1] | "Auto replace will complete or replace the word you are typing with the word it thinks is the most likely for the sentence"; accepted with space or enter [M1] | **Yes**: typo map + edit-distance, strength gentle/balanced/aggressive, never-correct list |
| Undo / reject a correction | "To undo any corrections that may have been made automatically, tap Backspace" [G1] | "Undo autocorrect on backspace" restores what you typed; Android only, "not currently support[ed] ... on Microsoft SwiftKey for iOS" [S2] | "Reject a correction: Tap the 'x'. If you reject the same suggestion a few times, iPhone stops suggesting it" [A2]; iOS 17+ underlines corrected words and a tap opens alternatives [A1] | Not found [M1, M2] | **Yes**: backspace within 4 s restores the typed word, plus a typed/fixed chip; reverting adds the word to the never-correct list |
| Next-word prediction | Suggestion types "like next words or emojis" can be chosen [G1]; three candidates in the strip, centre one first [G3] | "predicting the words that you are going to want to write next (next word prediction)"; the bar offers three options [S1] | "you can see choices for words and phrases you'd probably type next", based on past conversations, writing style and Safari sites [A1] | "The keyboard will suggest words for you as you are typing" [M2]; "Over time, predictive text learns your typing habits" [M1] | **Yes, weak**: 3,651-head bigram table with at most 6 followers, one word of context |
| Phrase / longer prediction | Smart Compose offers inline suggestions "to make sentences easier to complete" [G1] | Not found [S1] | "Predictions that complete your word or phrase appear inline as you're typing" (language-dependent) [A2] | The "Suggest text corrections" option: "The keyboard will automatically correct grammar and phrases for you" [M2] | **Partial**: optional AI "Complete" chip; no n-gram phrase prediction |
| Emoji prediction | Emoji are one of the selectable suggestion types [G1] | Android: "Emoji predictions" toggle, listed languages only, "not ... on Microsoft SwiftKey for iOS" [S4] | "suggested words, emoji, and information appear above the onscreen keyboard" [A2] | "The keyboard will suggest emojis that match what you are typing" [M2] | **No** emoji in the strip (emoji panel only) |
| Auto-capitalisation | An "Auto-capitalization" toggle in Text correction; the page tells you to turn it off "if it causes unwanted alterations" [G2] | "Auto Capitalize allows you to start new sentences with a capital letter" [S3] | Hardware keyboard (the page is titled "Change typing assistance options for Magic Keyboard with iPhone"): "capitalizes proper nouns and the first words in sentences as you type" [A3], quoted from the first read of the page; a later re-fetch returned only its navigation, so this quote is not re-verified; on-screen: not found [A1, A2, A4] | "Auto capitalize will automatically capitalize the first letter of each sentence" [M1, M2] | **Yes**: sentence starts and lone `i` to `I`; proper nouns only for a short casing table |
| Contractions / apostrophes | Not found [G1, G2] | Not found [S1] | Not found [A1, A2] | Not found [M1, M2] | **Partial**: ~45-form table (`dont`, `im`, `ive` ...); `i'm` typed with an apostrophe is not capitalised; `ill`, `lets` always rewritten |
| Personalisation | "Gboard saves the words you type to help you with spelling ... saved only to your device" [G2]; add words to the dictionary [G1] | "also learns from you as you type", you can teach it new words [S1] | Suggestions based on your past conversations, writing style, Safari sites [A1] | "learn your frequently used words, as well as new words"; "Erase personalized predictions" [M1, M2] | **Yes, on device only**: learned words and word pairs (promoted after 3 uses), your own words list, per-app pause; no cloud |
| Suggestions shown | 3 [G3] | 3 [S1] | not stated on the pages opened | not stated | up to 12 in a scrolling strip, 3 visible in portrait |

Sources, all opened on 2026-10-18:
[G1] https://support.google.com/gboard/answer/7068415 (Get word suggestions & fix mistakes);
[G2] https://support.google.com/gboard/answer/9058584 (Fix problems with Gboard);
[G3] Hard et al. 2018, arXiv:1811.03604 (section 1, "Gboard includes three candidates in the suggestion strip" in section 6);
[S1] https://support.microsoft.com/en-us/swiftkey-keyboard/how-does-the-microsoft-swiftkey-prediction-bar-work;
[S2] https://support.microsoft.com/en-us/swiftkey-keyboard/how-to-use-undo-autocorrect-on-backspace;
[S3] https://support.microsoft.com/en-us/swiftkey-keyboard/how-do-i-turn-off-autocaps-in-my-microsoft-swiftkey-keyboard;
[S4] https://support.microsoft.com/en-us/swiftkey-keyboard/how-can-i-make-emoji-show-up-in-the-prediction-bar;
[A1] https://support.apple.com/en-us/104995 (Auto-Correction and predictive text on iPhone, iPad, iPod touch);
[A2] https://support.apple.com/guide/iphone/use-predictive-text-iphd4ea90231/ios;
[A3] https://support.apple.com/guide/iphone/change-typing-assistance-options-iph6e86c4826/ios;
[A4] https://support.apple.com/guide/iphone/iph3c50f96e/ios (Type with the onscreen keyboard);
[M1] https://www.samsung.com/us/support/answer/ANS10013525/ (Adjust auto-correct and predictive text);
[M2] https://www.samsung.com/us/support/answer/ANS10001592/ (Adjust keyboard settings).
Product behaviour and menu names change between versions; these pages were current on the access date and may have been
revised since.

## 12. Limitations

- **Not real keyboard logs.** Production keyboards are tuned on, and graded against, text typed on phones by their own users. This
  benchmark uses public corpora: SMS (about 4,500 messages, Singapore/UK slang), prompts written to AI assistants (oasst1, HH-RLHF), Tatoeba's
  artificial sentences ("Tom and Mary" dominates its frequency lists), web text, books, and two dialogue corpora. The
  conversation slice is not a typical user's chat history, and absolute numbers will differ on real logs; use the benchmark to
  compare versions of the engine against each other, not to predict a user's experience.
- **English, printable ASCII only.** Accents, emoji, other scripts, URLs with non-ASCII are dropped; multi-language packs, glide
  typing, auto-pair, double-space, inline calculator and personalisation are not measured (switched off on purpose).
- **The user model is a model.** KSR assumes a user who always taps the first gold suggestion that appears in the first three
  slots, never misreads, and finds backspace undo when autocorrect is wrong. Real users take suggestions less often (so real
  savings are lower) and also type the first letter and then glance at the strip (so a rule that works only from the second
  letter is optimistic). Shift is free. Commas auto-space. Numbers are comparable between engine versions, not to other papers.
- **Typos are synthetic or from children's spelling tests.** The noise model is documented but invented; real finger slips differ
  (first-letter accuracy, hand posture, key-specific bias). Birkbeck is orthographic, not mechanical. All typo rows are for
  isolated words after "so "; since round 19 two running-text tasks (typos inside typed sentences, contractions typed without the apostrophe) score the context-aware parts, but real-word errors are still not scored as fixable (no engine here corrects them).
- **Small curated sets.** The hand-written sets have 14 to 90 rows per half; their Wilson intervals are wide (35 of 35 is
  "at least 90 %", not "100 %") and a single row moves a number by 1 to 8 points. Treat them as a checklist of behaviours, not a
  statistic. The dev half of a set is for tuning; the test
  half stays frozen (but these rows are public in this repository, so they are not secret).
- **Test text can be partly seen at train time by the dictionary.** `dict_full_en.txt` has unknown provenance; the benchmark's
  train statistics (n-gram baseline, lists) cannot leak into the test split but the shipped dictionary might overlap it.
- **Gutenberg is lumpy, and the formal slice is thin.** 40 books split by document gives 1 dev book and 5 test books; half of the
  formal slice's items come from those 5 books, so its effective number of clusters is about 12 to 13 (Kish) and every formal-slice
  bootstrap interval is marked †. A bootstrap over 5 books understates how much another set of books would differ; read the formal
  slice as indicative and the all-slice and conversational numbers as the ones with usable intervals. More books or a finer
  grain of document would change the split protocol and every number, so it is left as a known weakness.
- **Duplicates.** 11 % of the SMS test units also occur in train (see section 4); exact-duplicate-free numbers would be lower
  for any memorising model.
- **JVM cost numbers.** Latency, cold load and heap are measured on a desktop JVM under Robolectric. They rank versions of
  the engine against each other on one machine; they are not Android numbers and vary run to run (the p99 especially).
- **Strip assumptions.** Three visible suggestions in portrait is taken from the task brief; the actual number depends on
  word widths. The "visible strip" figures include the typed word the strip prepends; the "engine list" figures do not.
- **Keystroke counts use the first 150 units per source** (1,200 units), so the KSR intervals (a bootstrap of sum(saved)/sum(plain)
  over documents) reflect that sample, not the whole test split. The strict and lenient KSR use the same units.
- **Comparison with commercial keyboards is by literature only** (section 11), with all the caveats stated there.

## Round 19 results — next word

Round 19 replaces the engine's next-word and prefix-completion data and ranking; autocorrect, casing rules and the strip are
untouched. Everything below is produced by commands in this repository: the baseline is the frozen
`baseline_current_dev.json` / `baseline_current.json` (engine `809a0e3586`), the new numbers are
`PredictionBenchmarkTest` runs of the engine at the commit named in each table, and the tables are rendered by
`scripts/prediction_bench/round19_tables.py` (paired differences from `per_item.jsonl.gz`, so the "difference" interval is
tighter than the two level intervals).

- [R19.1 What was built](#r191-what-was-built)
- [R19.2 Method and the overfitting guard](#r192-method-and-the-overfitting-guard)
- [R19.3 Results: dev and test](#r193-results-dev-and-test)
- [R19.4 Budgets](#r194-budgets)
- [R19.5 What happened to findings F1 to F10](#r195-what-happened-to-findings-f1-to-f10)
- [R19.6 What did NOT help](#r196-what-did-not-help)
- [R19.7 Tests that changed on purpose](#r197-tests-that-changed-on-purpose)
- [R19.8 Caveats](#r198-caveats)
- [R19.9 Reproducing it](#r199-reproducing-it)
- [R19.10 The adversarial review and its fix-up](#r1910-the-adversarial-review-and-its-fix-up)

### R19.1 What was built

**The data.** `assets/ngram_en.bin` (2,618,616 bytes) is a counts-derived model, no text. `scripts/build_ngrams.py` builds it,
deterministically (two builds in one process and across processes are byte-identical, `--verify`), from
`<cache>/derived/train_units.tsv` only, i.e. the TRAIN split of the six sources the ledger (section 3) marks "ship": `sms_uci`,
`oasst1`, `hh_rlhf_helpful`, `tatoeba_eng`, `c4_en`, `gutenberg` (8.2 M word tokens, 681,516 units). The script refuses by name
the four eval-only sources (`dailydialog`, `empathetic`, `wiki_misspellings`, `birkbeck`) and refuses any source that is not on
the ship list; `tests/test_ngrams.py` pins both. Dev and test documents are never in `train_units.tsv`
(document-level split, section 4). The attributions are in `NOTICE.md`. The build's parameters and counts are recorded in
`scripts/ngram_en.provenance.json` (sha256 `7f4d83a85dc1ab0f…`, built against `dict_full_en.txt` with CRC-32 2201028575).

**Cleaning, and what the corpora must not teach** (added by the review fix-up, R19.10). The text is cleaned before it is tokenised:
HTML entities are decoded (`&amp;`, `don&apos;t`; the first build tokenised them and learned the words `amp`, `lt`, `gt`, `apos`), the SMS
number placeholders `<#>`, `<DECIMAL>`, `<TIME>` become a number, URLs, e-mail addresses, other placeholders and markup tags end the
sentence, the stop after a title (`Mr. Elton`) does not, and `Open Assistant` / `Assistant` are not words of the two assistant corpora
(they are the addressee of every prompt). Then, a name the novels and the translation exercises are about (`Tom`, `Darcy`,
`Zarathustra`) is not taught by those two sources: a word with at least 3 capitalised mid-sentence uses, 90 % of its mid-sentence uses
capitalised, and not `I` or one of its contractions, is a name, and the windows that END in a name are not counted from Tatoeba or
Gutenberg, at every order alike (8,436 names; every other word those sources teach is kept). A name keeps what SMS, OASST, HH-RLHF
and C4 teach, so `Monday`, `London` and the names real people type survive; a character that only a novel knows falls back to the
dictionary order, where it ranks last.

**Tokens.** Words (`[A-Za-z]+('[A-Za-z]+)*`, lower-cased, so `don't`, `I'm` are one token), numbers (one token `<num>`), commas
(`<comma>`), and sentence ends (`. ! ?`, a line break, and the start of the field all begin a sentence: `<s>`); everything else is
transparent; a stop at the very END of the text before the caret (`www.`, `It works.`, a closing quote or bracket allowed) is not yet
a sentence end, because the board arms its capitalisation on a stop followed by whitespace. The same specification is implemented three times (builder, `ngram_runtime.py`, `NgramModel.contextOf`) and pinned by
tests in each. The vocabulary is the dictionary's own lines plus the two words it omits, `a` and `I`
(`dict_full_en.txt` has no one-letter words, which is why the old engine could never rank `a` or `I` properly); the 50,000 most
frequent in the training text are the model's words, the other 68,000 dictionary words stay reachable through the dictionary order.

**Smoothing.** Interpolated Kneser-Ney with one absolute discount per order, D = 1.0 in weighted-count units
(continuation counts below the top order, raw counts for n-grams that begin at `<s>`). Sources are pooled with per-token weights
SMS 3, OASST 2, HH-RLHF 2, Tatoeba 0.5, C4 1, Gutenberg 1 (tuned on dev; Tatoeba's weight is a product judgement, see R19.6). The
unigram is `continuation^0.5 * frequency^0.5`, normalised; model ids are the unigram ranks, so id order IS the prefix-completion
scan order.

**Pruning and quantisation.** An n-gram entry is kept when its likelihood gain `count * ln(p / backoff estimate)` is at least theta
(0.6 / 10.2 / 20.3 nats for bigram / trigram / 4-gram), at most K per context (1000 / 40 / 12), and a context is kept when its summed gain
reaches 12.2 / 24.4 (trigram / 4-gram). The backoff weight of a context is the ARPA one
(`(1 - sum p kept) / (1 - sum p lower-order of the kept)`), so a pruned model is still normalised. Scores are `-ln p` in 1/12 nat
steps in one byte; backoff weights one signed byte. Where the bytes go (the file's sections add up to the file size):

| section | contexts | entries | bytes |
|---|---|---|---|
| header, unigram scores (1 byte x 50,000), dictionary index (3 bytes x 50,000), extra words, 1,341 capital forms | | | 204,091 |
| bigram heads (30,361; 13.0 followers each, up to 1,000) | 30,361 | 396,129 | 1,340,192 |
| trigram pairs (67,999; 2.2 continuations each) | 67,999 | 150,768 | 860,298 |
| 4-gram triples (17,169; 1.5 continuations each) | 17,169 | 25,561 | 214,035 |

**Scoring at run time** (`NgramModel.kt`, integers only, so Kotlin and the Python reference agree bit for bit): a word's score is the
backoff recursion `s = -q1[w]`, then for the bigram, trigram and 4-gram context that exist `s = stored ? -q : bow + s`, with two guards
(R19.10): when the bigram head stores at least 8 followers, a word it does not store at the bigram step scores at most one unit below the
weakest one it does (`min(bow + s, -q_weakest - 1)`), so the unigram order can no longer put `and to of is` ahead of every real follower of
`the`; and a word may be offered right after itself only when the bigram stores that pair with `-ln p <= 5` (`bye bye`, `ha ha`; not `the the`,
`no no`, `very very`: typos and diversity in the web text), as the next word and as a completion. The
candidates are the stored followers of the three contexts, the first 24 unigram-order words that match the typed prefix (or, with
nothing typed, the top 32 unigram words), ranked by (score, id). Short lists are topped up from the dictionary order, so a rare prefix
still completes. The engine reads 100 characters before the caret (`CONTEXT_READ`; one IPC call, as before), cuts off the
half-typed word (F2), and builds the context: at most the last three tokens, ending at the last sentence start or before an unknown
word.

**What the engine does with the list** (`NativeTypingEngine.buildCandidates`, `NativeSuggest.suggest`):

1. Learned pairs lead, then the user's promoted words and "your words", then the model, then the dictionary scan: the contract is
   unchanged. In the empty-prefix state the model's list is cut so that the user's two promoted words always keep a slot, and the
   model's list is only used when the model has evidence for the context (otherwise the old starter list stands behind the
   promoted words, as before).
2. With the half-typed word removed, the previous word is now the real previous word for the learned pairs too (F2 was an engine
   bug, not only a model gap), and an apostrophe stays inside it (`don't`, not `t`).
3. After `. ! ?` or a line break, and in an empty field, the empty-prefix list is the sentence-start distribution and every entry
   is capitalised the way the board's auto-capitalisation would type it (so `I`, `The`, `Thanks` are the exact strings to tap). The strip and the
   model agree on what a sentence start is: terminal punctuation followed by whitespace, a line break (and blanks after it), or an empty
   field. The word just typed is not offered again unless the model stores it following itself strongly (`bye bye`).
4. Words that the training text mostly writes with a capital (1,341: `I`, `I'm`, `Monday`, `London`, ...; at least 15 mid-sentence uses,
   at least 90 % capitalised) and the acronyms and brands of `casing_en.txt` get their canonical spelling; a typed capital still
   capitalises the whole list, as before.
5. Nothing is ever inserted by the model: every suggestion is a tap target. Privacy and never-correct gates live in
   `HorizKeebService.onPrefixChanged` and in the engine's private-mode checks and are untouched; in a private field
   `textBeforeCursor` returns nothing, so the model would see an empty context anyway.
6. The dictionary scan is skipped when the model already holds every completion of the prefix (`Inputs.modelComplete`), which is
   why the per-key p95 dropped.

Illustration (the cased lists the strip is built from, from the shipped asset; my own probes, not benchmark items. The fix-up used the
rows from `the ` down to `hey ` as the failures to remove, so they are no longer independent of the tuning):

| text before the caret | candidates |
|---|---|
| `` | I, The, What, He, How, It, You, This |
| `Thanks. ` | I, The, What, He, How, It, You, This |
| `thank ` | you, God, goodness, heaven, your, ye, the, me |
| `thank you ` | for, so, very, to, that, all, again, and |
| `thank you so ` | much, long, that, I, you, many, far, dearly |
| `let me ` | know, see, tell, be, go, try, hear, ask |
| `see you ` | in, at, there, again, tomorrow, later, soon, all |
| `how a` | about, are, am, and, an, all |
| `how are y` | you, your, young, yet, ye, younger |
| `Hey, ` | I'm, I, my, what, and, can, hey, but |
| `good m` | morning, movie, man, my, money, manners |
| `happy ` | new, birthday, to, with, and, holidays, morning, thanksgiving |
| `I am going to b` | be, bed, buy, become, bring, build |
| `what time ` | of, is, do, does, did, you, are, should |
| `see you at 5 ` | pm, am, a, and, in, per, to, degrees |
| `don’t ` | you, be, forget, let, worry, make, get, go |
| `can you ` | give, tell, help, explain, provide, recommend, please, write |
| `i wa` | want, was, wanted, wasn't, wake, watch |
| `the ` | first, only, new, most, best, old, other, two |
| `I saw the ` | white, same, first, most, best, other, flashes, world |
| `I saw the t` | time, two, top, truth, table, three |
| `of the ` | world, year, same, first, new, day, house, most |
| `your ` | answer, mother, own, first, father, opinion, information, body |
| `i love you ` | I, so, too, and, more, both, my, can |
| `good night ` | sleep, sweet, and, in, to, of, I, at |
| `I need to` | today, too, together, told, took, top |
| `Da` | Dan, Day, David, Data, Darling, Damn |
| `hey ` | you, there, I, so, I've, babe, guys, hey |
| `It works.` | for, in, of, with, like, and, on, well |

Things to read off it honestly. `how a` offers `about` before `are` (the training mix has more "how about" than "how are"; `are` is
second, and the brief's example of `are` first is NOT met; `NgramModelTest` pins the real order). The sentence starters are the web's and
the books': `Thanks` is the 40th sentence starter and `Hey`, `Hi`, `Hello`, `Ok`, `Sorry`, `Sure` are beyond the 300th, so a chat reply
does not start with them (the brief named `thanks` and `hey`; this is not met, see R19.8). `good night ` still pads with `and, in, to, of` after `sleep, sweet`, because `night and / in / of` are real bigrams and the
context is sparse. `thank ` offers `God, goodness, heaven`: Gutenberg. R19.8 has the rest.

### R19.2 Method and the overfitting guard

- **Tuning ran on the DEV split only, and only on its `conv` and `formal` slices.** The tuning loop (a Python reference of the
  run-time scoring, `scripts/prediction_bench/ngram_runtime.py`, scored 600 next-word targets, 300 prefix targets and 100 to 150 KSR
  units per conv/formal source) never loaded `dailydialog` or `empathetic` items, so the unseen-domain slice was not used to steer
  anything; the dev unseen numbers below were read for the first time in the tables of R19.3, after every parameter was fixed.
  The test split was run only after that, on the final commit (and re-run once, unchanged in every parameter, after the defect
  named below was fixed; R19.3 says so again with the evidence).
- **The Python reference and the Kotlin engine agree item by item.** `check_ngram_port.py` compares every candidate list the real
  engine produced in a dev run (`-Dbench.dump=1`) with the reference: 30,348 next-word lists and 42,165 prefix lists of the full dev run (all eight sources) are identical (case-insensitive; the casing table's one respelling `Wi-Fi` counts as `wifi`; a list that starts with the fat-finger `closest` entry counts as equal to the reference list). The first dev dump had 11 prefix lists that differed: the casing table respells `wifi` as `Wi-Fi`, which the strip's own prefix filter rejects while `wif` is typed. That was a real engine defect, now fixed and pinned by a test.
- **Hand-curated lists.** No hand-written list was used to tune anything. The two phrase lists are reported as "in-sample" (the
  1,000 most frequent TRAIN-split phrases: the n-gram model has seen them) and "hand-written" (the 202 everyday messaging phrases;
  never displayed by any of the views used while tuning, so it is the only phrase number that is out of sample). The sanity probes in R19.1 were written
  for this document and are in neither list.
- **Dictionary order.** `dict_full_en.txt` is untouched, so `Autocorrect`'s ranking (another agent's file) is exactly as before;
  the new unigram order lives in `ngram_en.bin`.
- **The review fix-up (R19.10) kept the same guard.** Every decision in it (the unstored-word guard and its two thresholds, the repeat
  threshold, the name test, the cleaning rules) was made on DEV, looking at the conv and formal slices and at the failing
  contexts the reviewer named; the dev unseen-domain slice was printed next to them in every comparison as a control, and no choice
  turned on it. The test split was never used to choose anything: it was run once, on the final commit, after the dev run and the
  Kotlin/Python parity check. (The reviewer had looked at test numbers of the first build, which is why this round did not tune on
  them.) The probe table in R19.1 is NOT independent of the fix-up: its first rows are the failures that were removed.
- **Budget gating.** The pruning thresholds were scaled with a bisection on the estimated file size (`estimate_size`, exact for
  format 1) so that every variant compared in R19.6 had the same size, 2.6 MB.

### R19.3 Results: dev and test

These are the numbers of the engine AFTER the review fix-up (R19.10), commit `4d26efa`. They replace the tables of the first build
(`0da285c`), which are kept in the git history; the fix-up moved every headline test figure by 0.3 points or less (list at the end of this section).

Headline (test split, all slices, the reported run; baseline = the frozen engine, difference = paired, with its 95 % interval):
next word top-1 5.4 -> 18.7 %, top-3 11.6 -> 30.2 % (+18.6 [+17.6, +19.7]), top-5 14.9 -> 36.4 %, MRR@8 9.2 -> 25.9 %;
prefix completion at one letter with one previous word, top-3 38.6 -> 54.3 % (engine list) and 31.6 -> 47.2 % (visible strip),
two letters 53.6 -> 68.4 %, three letters 70.9 -> 80.1 %; KSR 30.3 -> 40.6 % (strict) and 30.7 -> 41.1 % (lenient); the
hand-written phrases 38.3 -> 47.9 % KSR. The unseen-domain slice, which nothing was trained or tuned on, improves nearly as much as the conversational one
(next word top-3 11.3 -> 31.0 %, against 11.4 -> 32.4 % in conv, KSR 31.5 -> 41.9 %); the formal slice improves less (top-3 12.2 -> 25.0 %, KSR 30.5 -> 38.7 %), probably because the training mix leans conversational.

Context length (the F1 sweep, same targets with exactly 1 / 2 / 3 words of context, top-3, test): conv 19.6 / 29.9 / 31.8 %, formal
19.5 / 25.2 / 25.7 %, unseen 21.9 / 30.0 / 30.9 % (the old engine: 11.7 / 11.7 / 11.7 %, the same in every row). Sentence-start targets:
top-3 21.3 % with the right capitalisation for 21.0 % (old: 5.1 % and 0 %). Dev: 22.3 % and 22.1 %.

What the fix-up cost and bought on the TEST split, first build -> fix-up (the benchmark rewards some of what the review removed, see R19.10):
next word top-1 18.8 -> 18.7, top-3 30.3 -> 30.2, top-5 36.3 -> 36.4, MRR@8 26.0 -> 25.9; prefix top-3 at 1 / 2 / 3 letters (engine list)
54.0 -> 54.3, 68.1 -> 68.4, 80.3 -> 80.1; KSR 40.7 -> 40.6; conv top-3 32.7 -> 32.4, formal 24.9 -> 25.0, unseen 30.9 -> 31.0. On dev (Python
reference, per source) the Tatoeba items lose 0.9 points of top-3 (a quarter of the conv targets are Tatoeba sentences, many of them about Tom) and the SMS
items 0.8 (14 of 1,200 dev SMS targets are the entity artefacts `lt` / `gt` / `amp`): R19.10.

The test split was run once for this commit (and twice for the first build, where the second run was of the commit that fixed the `wifi` respelling
defect named in R19.2). No parameter was changed after looking at a test number, in either round.

#### Dev split (engine `4d26efa`)

split `dev`, engine `4d26efa6fe6fe18142c9fd98de937404a5ca6e7c` against `809a0e3586`; percent, 95 % interval of each level; last column = new minus old in points with a paired document-level 95 % interval; † = fewer than 30 effective documents


##### conv (next-word targets: 4800)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.5 [4.9, 6.1] | 20.4 [19.2, 21.6] | +14.9 [+13.6, +16.2] |
| next word top-3 | 12.2 [11.2, 13.2] | 32.7 [31.3, 34.2] | +20.5 [+19.1, +21.9] |
| next word top-5 | 15.3 [14.3, 16.4] | 38.3 [36.7, 39.8] | +23.0 [+21.5, +24.5] |
| next word MRR@8 | 9.5 [8.8, 10.2] | 27.8 [26.5, 29.0] | +18.3 [+17.1, +19.4] |
| next word top-3, exact case | 11.3 [10.4, 12.3] | 31.8 [30.3, 33.3] | +20.5 [+19.1, +21.9] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 38.5 [36.7, 40.2] | 54.2 [52.3, 56.0] | +15.7 [+14.1, +17.2] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 31.3 [29.6, 32.9] | 46.5 [44.6, 48.4] | +15.2 [+13.6, +16.7] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 53.6 [51.4, 55.8] | 68.3 [66.2, 70.2] | +14.6 [+13.0, +16.4] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 45.4 [43.3, 47.6] | 62.0 [59.9, 64.0] | +16.6 [+14.9, +18.3] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 71.7 [69.5, 74.0] | 80.8 [78.8, 82.7] | +9.1 [+7.3, +10.8] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 65.8 [63.5, 68.4] | 75.7 [73.6, 77.9] | +9.9 [+8.0, +11.7] |
| KSR strict (3 visible suggestions) | 30.4 [29.5, 31.2] | 41.8 [40.7, 43.0] | +11.5 [+10.7, +12.3] |
| KSR lenient (case-insensitive) | 31.1 [30.4, 31.9] | 42.8 [41.8, 44.0] | +11.7 [+11.0, +12.5] |

##### formal (next-word targets: 2400)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.6 [3.9, 6.2] † | 15.7 [13.3, 16.8] † | +10.1 [+8.4, +11.7] |
| next word top-3 | 12.8 [10.7, 13.7] † | 27.0 [22.9, 28.5] † | +14.2 [+10.9, +15.4] |
| next word top-5 | 16.2 [14.0, 17.3] † | 32.5 [27.7, 34.2] † | +16.2 [+12.3, +17.6] |
| next word MRR@8 | 9.9 [8.2, 10.6] † | 22.8 [19.8, 23.9] † | +12.9 [+10.7, +13.8] |
| next word top-3, exact case | 11.3 [9.3, 12.3] † | 26.8 [22.5, 28.3] † | +15.5 [+11.9, +16.8] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 37.9 [32.1, 40.0] † | 51.1 [43.2, 53.9] † | +13.2 [+9.6, +14.5] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 31.9 [27.4, 33.6] † | 45.6 [39.7, 47.7] † | +13.7 [+10.4, +14.9] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 52.6 [44.0, 56.4] † | 64.6 [58.0, 67.2] † | +12.0 [+10.2, +16.5] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 42.0 [34.7, 45.0] † | 58.6 [51.7, 61.3] † | +16.6 [+14.3, +19.9] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 64.3 [59.2, 66.7] † | 74.6 [69.9, 76.8] † | +10.3 [+8.0, +13.1] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 57.9 [53.8, 60.7] † | 69.0 [63.3, 71.4] † | +11.1 [+7.2, +12.9] |
| KSR strict (3 visible suggestions) | 30.7 [29.6, 33.0] † | 39.9 [39.0, 42.0] † | +9.2 [+7.8, +9.8] |
| KSR lenient (case-insensitive) | 31.0 [29.8, 33.2] † | 40.0 [39.0, 42.1] † | +9.0 [+7.7, +9.6] |

##### unseen (next-word targets: 2400)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.7 [4.7, 6.7] | 18.0 [16.5, 19.8] | +12.3 [+10.8, +13.9] |
| next word top-3 | 11.6 [10.3, 13.0] | 29.8 [28.0, 31.7] | +18.2 [+16.4, +20.1] |
| next word top-5 | 15.4 [13.9, 17.0] | 35.8 [33.9, 37.9] | +20.4 [+18.5, +22.4] |
| next word MRR@8 | 9.5 [8.4, 10.5] | 25.3 [23.8, 27.1] | +15.8 [+14.4, +17.4] |
| next word top-3, exact case | 10.9 [9.6, 12.2] | 29.6 [27.7, 31.5] | +18.7 [+16.9, +20.6] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 41.8 [39.4, 44.5] | 58.2 [55.7, 60.6] | +16.4 [+13.9, +18.8] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 34.2 [31.7, 36.8] | 49.7 [47.4, 52.3] | +15.5 [+13.2, +18.3] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 59.2 [56.5, 61.9] | 73.5 [71.1, 76.1] | +14.3 [+12.0, +16.8] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 49.4 [46.7, 52.1] | 66.7 [64.0, 69.5] | +17.3 [+14.7, +19.8] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 77.6 [74.6, 80.6] | 86.0 [83.6, 88.4] | +8.5 [+6.2, +10.9] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 69.7 [66.5, 72.9] | 81.9 [79.3, 84.4] | +12.2 [+9.4, +14.8] |
| KSR strict (3 visible suggestions) | 30.8 [30.0, 31.6] | 41.9 [40.9, 42.8] | +11.0 [+10.3, +11.7] |
| KSR lenient (case-insensitive) | 31.2 [30.3, 31.9] | 42.3 [41.3, 43.2] | +11.1 [+10.3, +11.8] |

##### all (next-word targets: 9600)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.6 [5.1, 6.0] | 18.6 [17.8, 19.6] | +13.1 [+12.1, +14.1] |
| next word top-3 | 12.2 [11.5, 12.9] | 30.6 [29.6, 31.6] | +18.3 [+17.4, +19.5] |
| next word top-5 | 15.6 [14.8, 16.3] | 36.2 [35.3, 37.3] | +20.6 [+19.6, +21.8] |
| next word MRR@8 | 9.6 [9.0, 10.0] | 25.9 [25.1, 26.8] | +16.3 [+15.5, +17.3] |
| next word top-3, exact case | 11.2 [10.6, 11.8] | 30.0 [29.1, 30.9] | +18.8 [+17.9, +19.8] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 39.2 [37.8, 40.4] | 54.4 [53.0, 55.6] | +15.2 [+14.1, +16.4] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 32.2 [31.0, 33.3] | 47.1 [45.7, 48.2] | +14.9 [+13.8, +16.0] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 54.7 [52.8, 56.4] | 68.6 [67.4, 70.0] | +13.9 [+12.5, +15.4] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 45.5 [44.0, 47.0] | 62.3 [61.0, 63.7] | +16.8 [+15.6, +18.0] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 71.2 [69.5, 73.1] | 80.5 [79.0, 82.1] | +9.2 [+8.0, +10.4] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 64.7 [62.9, 66.8] | 75.5 [74.0, 77.2] | +10.8 [+9.3, +12.0] |
| KSR strict (3 visible suggestions) | 30.6 [29.9, 31.3] | 41.2 [40.4, 42.3] | +10.7 [+10.2, +11.2] |
| KSR lenient (case-insensitive) | 31.1 [30.4, 31.8] | 41.8 [40.9, 42.9] | +10.7 [+10.3, +11.3] |

##### kinds of next-word target (conv + formal pooled by slice)

| target kind | slice | current engine top-3 | Round 19 top-3 | exact-case top-3 now |
|---|---|---|---|---|
| kind:pronoun_I | conv (n=155) | 3.9 [1.3, 7.3] | 89.0 [84.1, 93.5] | 89.0 [84.1, 93.5] |
| kind:pronoun_I | formal (n=49) | 0.0 [0.0, 7.3] † | 77.6 [50.0, 85.7] † | 77.6 [50.0, 85.7] † |
| kind:pronoun_I | unseen (n=87) | 2.3 [0.0, 5.9] | 82.8 [74.1, 90.1] | 82.8 [74.1, 90.1] |
| kind:contraction | conv (n=112) | 0.0 [0.0, 3.3] | 8.9 [4.4, 14.3] | 8.9 [4.4, 14.3] |
| kind:contraction | formal (n=33) | 0.0 [0.0, 10.4] † | 6.1 [0.0, 12.5] † | 6.1 [0.0, 12.5] † |
| kind:contraction | unseen (n=88) | 0.0 [0.0, 4.2] | 3.4 [0.0, 7.0] | 3.4 [0.0, 7.0] |
| kind:cap_mid | conv (n=191) | 4.7 [1.6, 8.1] | 13.6 [8.0, 19.5] | 1.6 [0.0, 3.6] |
| kind:cap_mid | formal (n=126) | 4.0 [1.0, 7.4] † | 6.3 [2.6, 11.0] † | 1.6 [0.0, 4.6] † |
| kind:cap_mid | unseen (n=29) | 0.0 [0.0, 11.7] † | 0.0 [0.0, 11.7] † | 0.0 [0.0, 11.7] † |
| sentence_start:true | conv (n=611) | 4.6 [2.9, 6.4] | 22.7 [19.4, 26.2] | 22.7 [19.4, 26.2] |
| sentence_start:true | formal (n=219) | 14.6 [7.6, 17.9] † | 23.7 [13.5, 27.4] † | 23.7 [13.5, 27.4] † |
| sentence_start:true | unseen (n=320) | 4.7 [2.5, 7.4] | 20.6 [16.6, 24.8] | 19.7 [15.7, 23.8] |
| in_dict:false | conv (n=393) | 17.0 [13.4, 20.8] | 61.3 [55.8, 66.7] | 56.2 [51.0, 61.7] |
| in_dict:false | formal (n=121) | 22.3 [16.1, 32.8] † | 60.3 [36.7, 68.9] † | 60.3 [36.7, 68.9] † |
| in_dict:false | unseen (n=161) | 19.9 [14.2, 26.2] | 75.2 [68.3, 82.0] | 72.7 [65.6, 79.8] |

##### phrases typed with the suggestions

| list | current engine KSR | Round 19 KSR | difference (paired) |
|---|---|---|---|
| top-1,000 phrases from the TRAIN split (in-sample for the n-gram model) | 36.7 [35.8, 37.5] | 54.3 [53.2, 55.3] | +17.6 [+16.7, +18.5] |
| 202 hand-written everyday phrases (never used for tuning) | 38.3 [36.4, 40.3] | 47.9 [45.8, 49.8] | +9.6 [+7.7, +11.5] |

##### cost (JVM, not a device)

| | current engine | Round 19 |
|---|---|---|
| letter key p50 / p95 / p99 ms | 0.061 / 1.010 / 1.271 | 0.062 / 0.385 / 0.550 |
| word boundary key p50 / p95 / p99 ms | 0.013 / 0.059 / 0.151 | 0.021 / 0.057 / 0.165 |
| all keys p50 / p95 / p99 ms | 0.027 / 0.948 / 1.267 | 0.046 / 0.357 / 0.547 |
| retained heap of the loaded tables, MB | 23.3 | 29.1 |
| cold load, first engine in the JVM / warm JIT, ms | 2561 / 57 | 2629 / 155 |
| asset bytes | 1,172,055 | 3,667,537 |


#### Test split (engine `4d26efa`)

split `test`, engine `4d26efa6fe6fe18142c9fd98de937404a5ca6e7c` against `809a0e3586`; percent, 95 % interval of each level; last column = new minus old in points with a paired document-level 95 % interval; † = fewer than 30 effective documents


##### conv (next-word targets: 4800)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.2 [4.6, 5.9] | 20.7 [19.5, 21.9] | +15.5 [+14.3, +16.8] |
| next word top-3 | 11.4 [10.6, 12.3] | 32.4 [31.0, 33.8] | +21.0 [+19.7, +22.4] |
| next word top-5 | 14.8 [13.8, 15.8] | 38.7 [37.2, 40.2] | +23.9 [+22.6, +25.3] |
| next word MRR@8 | 9.1 [8.4, 9.8] | 27.9 [26.7, 29.1] | +18.8 [+17.8, +20.0] |
| next word top-3, exact case | 10.6 [9.8, 11.5] | 31.6 [30.2, 33.0] | +21.0 [+19.7, +22.4] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 38.1 [36.3, 39.9] | 53.7 [51.9, 55.5] | +15.5 [+13.8, +17.0] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 31.0 [29.2, 32.5] | 46.9 [45.2, 48.6] | +15.9 [+14.2, +17.5] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 52.9 [50.8, 54.9] | 68.5 [66.5, 70.4] | +15.6 [+13.8, +17.4] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 44.3 [41.9, 46.4] | 61.8 [59.7, 63.8] | +17.5 [+15.7, +19.5] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 70.6 [68.6, 72.8] | 80.9 [79.0, 82.8] | +10.2 [+8.5, +12.1] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 63.9 [61.8, 66.3] | 76.4 [74.5, 78.5] | +12.5 [+10.7, +14.4] |
| KSR strict (3 visible suggestions) | 29.5 [28.6, 30.3] | 41.5 [40.2, 42.6] | +11.9 [+11.2, +12.6] |
| KSR lenient (case-insensitive) | 30.2 [29.4, 30.9] | 42.3 [41.2, 43.4] | +12.1 [+11.5, +12.8] |

##### formal (next-word targets: 2400)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.2 [4.4, 6.1] † | 14.3 [13.0, 15.4] † | +9.1 [+7.8, +10.3] |
| next word top-3 | 12.2 [11.0, 13.4] † | 25.0 [22.7, 26.4] † | +12.8 [+11.0, +14.1] |
| next word top-5 | 14.8 [13.4, 15.9] † | 31.0 [26.9, 33.2] † | +16.2 [+13.0, +18.1] |
| next word MRR@8 | 9.3 [8.3, 10.1] † | 21.2 [19.3, 22.2] † | +11.9 [+10.4, +12.9] |
| next word top-3, exact case | 11.2 [10.1, 12.4] † | 24.7 [22.1, 26.1] † | +13.4 [+11.2, +14.8] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 36.3 [31.8, 38.5] † | 50.9 [45.8, 53.8] † | +14.6 [+11.7, +16.7] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 30.3 [26.7, 32.5] † | 44.4 [40.3, 46.9] † | +14.1 [+11.5, +16.2] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 48.2 [42.6, 50.9] † | 61.4 [55.6, 64.4] † | +13.2 [+11.3, +15.5] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 38.0 [31.9, 41.2] † | 56.0 [50.5, 58.8] † | +18.1 [+16.1, +20.8] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 63.8 [58.9, 67.3] † | 72.7 [67.1, 76.0] † | +8.9 [+5.9, +10.7] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 56.3 [50.4, 60.1] † | 67.3 [60.9, 71.0] † | +10.9 [+8.6, +13.2] |
| KSR strict (3 visible suggestions) | 30.5 [29.3, 32.6] † | 38.7 [37.9, 40.1] † | +8.2 [+7.1, +8.9] |
| KSR lenient (case-insensitive) | 30.8 [29.6, 32.9] † | 38.9 [38.0, 40.3] † | +8.0 [+7.0, +8.8] |

##### unseen (next-word targets: 2400)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 6.0 [5.0, 7.0] | 19.2 [17.7, 20.7] | +13.3 [+11.8, +14.8] |
| next word top-3 | 11.3 [10.1, 12.6] | 31.0 [29.2, 32.8] | +19.7 [+18.0, +21.5] |
| next word top-5 | 15.2 [13.7, 16.6] | 37.1 [35.2, 38.9] | +21.9 [+20.1, +23.8] |
| next word MRR@8 | 9.6 [8.5, 10.6] | 26.8 [25.4, 28.3] | +17.3 [+15.9, +18.7] |
| next word top-3, exact case | 10.8 [9.6, 12.1] | 30.6 [28.7, 32.4] | +19.9 [+18.2, +21.6] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 41.7 [39.3, 44.2] | 59.2 [56.7, 61.5] | +17.5 [+15.1, +19.8] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 34.2 [31.7, 36.6] | 50.5 [47.8, 53.3] | +16.4 [+13.9, +18.8] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 60.8 [57.8, 63.8] | 75.3 [72.9, 77.9] | +14.6 [+12.1, +17.0] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 52.3 [49.2, 55.3] | 68.8 [66.2, 71.6] | +16.5 [+13.7, +19.3] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 79.3 [76.4, 82.0] | 86.8 [84.2, 89.0] | +7.5 [+5.3, +9.9] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 69.7 [66.4, 72.8] | 82.7 [79.8, 85.3] | +13.0 [+10.6, +15.6] |
| KSR strict (3 visible suggestions) | 31.5 [30.6, 32.3] | 41.9 [40.9, 42.8] | +10.4 [+9.7, +11.2] |
| KSR lenient (case-insensitive) | 31.7 [30.8, 32.5] | 42.2 [41.2, 43.1] | +10.5 [+9.8, +11.2] |

##### all (next-word targets: 9600)

| metric | current engine | Round 19 | difference (paired) |
|---|---|---|---|
| next word top-1 | 5.4 [5.0, 5.9] | 18.7 [17.8, 19.8] | +13.3 [+12.4, +14.3] |
| next word top-3 | 11.6 [11.0, 12.2] | 30.2 [29.2, 31.2] | +18.6 [+17.6, +19.7] |
| next word top-5 | 14.9 [14.2, 15.5] | 36.4 [35.4, 37.3] | +21.5 [+20.6, +22.4] |
| next word MRR@8 | 9.2 [8.8, 9.7] | 25.9 [25.1, 26.9] | +16.7 [+15.9, +17.6] |
| next word top-3, exact case | 10.8 [10.2, 11.4] | 29.6 [28.7, 30.7] | +18.8 [+17.9, +19.8] |
| prefix, 1 letter(s), 1 previous word: top-3, engine list | 38.6 [37.3, 39.7] | 54.3 [53.1, 55.6] | +15.8 [+14.6, +16.9] |
| prefix, 1 letter(s), 1 previous word: top-3, visible strip | 31.6 [30.4, 32.8] | 47.2 [45.8, 48.4] | +15.6 [+14.4, +16.6] |
| prefix, 2 letter(s), 1 previous word: top-3, engine list | 53.6 [52.1, 55.1] | 68.4 [66.9, 69.7] | +14.7 [+13.7, +15.9] |
| prefix, 2 letter(s), 1 previous word: top-3, visible strip | 44.6 [43.1, 46.3] | 62.0 [60.6, 63.5] | +17.4 [+16.2, +18.7] |
| prefix, 3 letter(s), 1 previous word: top-3, engine list | 70.9 [69.3, 72.5] | 80.1 [78.6, 81.6] | +9.2 [+7.9, +10.2] |
| prefix, 3 letter(s), 1 previous word: top-3, visible strip | 63.3 [61.6, 64.9] | 75.5 [73.8, 77.1] | +12.2 [+10.9, +13.4] |
| KSR strict (3 visible suggestions) | 30.3 [29.7, 30.9] | 40.6 [39.9, 41.5] | +10.4 [+9.9, +10.8] |
| KSR lenient (case-insensitive) | 30.7 [30.1, 31.4] | 41.1 [40.3, 42.0] | +10.4 [+10.0, +10.9] |

##### kinds of next-word target (conv + formal pooled by slice)

| target kind | slice | current engine top-3 | Round 19 top-3 | exact-case top-3 now |
|---|---|---|---|---|
| kind:pronoun_I | conv (n=140) | 5.0 [2.1, 8.6] | 92.9 [88.2, 97.1] | 92.9 [88.2, 97.1] |
| kind:pronoun_I | formal (n=38) | 0.0 [0.0, 9.2] † | 60.5 [41.2, 80.0] † | 60.5 [41.2, 80.0] † |
| kind:pronoun_I | unseen (n=116) | 1.7 [0.0, 4.3] | 87.9 [81.7, 93.9] | 87.9 [81.7, 93.9] |
| kind:contraction | conv (n=126) | 0.0 [0.0, 3.0] | 14.3 [8.1, 20.6] | 14.3 [8.1, 20.6] |
| kind:contraction | formal (n=26) | 0.0 [0.0, 12.9] † | 0.0 [0.0, 12.9] † | 0.0 [0.0, 12.9] † |
| kind:contraction | unseen (n=95) | 0.0 [0.0, 3.9] | 4.2 [1.0, 8.6] | 4.2 [1.0, 8.6] |
| kind:cap_mid | conv (n=187) | 4.3 [1.6, 7.1] | 12.8 [7.6, 19.0] | 2.1 [0.5, 4.5] |
| kind:cap_mid | formal (n=136) | 1.5 [0.0, 3.9] | 7.4 [3.1, 13.0] | 1.5 [0.0, 4.1] |
| kind:cap_mid | unseen (n=37) | 2.7 [0.0, 8.8] † | 10.8 [2.6, 21.1] † | 2.7 [0.0, 8.8] † |
| sentence_start:true | conv (n=582) | 4.1 [2.6, 5.9] | 20.3 [17.0, 23.7] | 20.1 [16.8, 23.5] |
| sentence_start:true | formal (n=182) | 11.5 [6.5, 14.8] † | 15.9 [10.9, 21.3] † | 15.9 [10.9, 21.3] † |
| sentence_start:true | unseen (n=323) | 3.1 [1.5, 5.1] | 26.3 [21.5, 30.9] | 25.4 [20.8, 30.0] |
| in_dict:false | conv (n=392) | 14.8 [11.4, 18.3] | 59.2 [54.2, 64.3] | 55.1 [50.1, 60.3] |
| in_dict:false | formal (n=111) | 15.3 [9.0, 22.2] † | 46.8 [36.1, 60.5] † | 45.9 [34.5, 59.4] † |
| in_dict:false | unseen (n=192) | 16.7 [11.6, 21.6] | 80.2 [74.5, 85.6] | 77.6 [71.5, 83.5] |

##### phrases typed with the suggestions

| list | current engine KSR | Round 19 KSR | difference (paired) |
|---|---|---|---|
| top-1,000 phrases from the TRAIN split (in-sample for the n-gram model) | 36.7 [35.8, 37.5] | 54.3 [53.2, 55.3] | +17.6 [+16.7, +18.5] |
| 202 hand-written everyday phrases (never used for tuning) | 38.3 [36.4, 40.3] | 47.9 [45.8, 49.8] | +9.6 [+7.7, +11.5] |

##### cost (JVM, not a device)

| | current engine | Round 19 |
|---|---|---|
| letter key p50 / p95 / p99 ms | 0.065 / 1.038 / 1.281 | 0.060 / 0.375 / 0.527 |
| word boundary key p50 / p95 / p99 ms | 0.013 / 0.060 / 3.057 | 0.020 / 0.056 / 3.970 |
| all keys p50 / p95 / p99 ms | 0.028 / 0.974 / 1.289 | 0.045 / 0.352 / 0.534 |
| retained heap of the loaded tables, MB | 23.3 | 29.1 |
| cold load, first engine in the JVM / warm JIT, ms | 2657 / 95 | 2687 / 157 |
| asset bytes | 1,172,055 | 3,667,537 |


### R19.4 Budgets

| budget | limit | Round 19 | verdict |
|---|---|---|---|
| added APK assets | <= 3 MB | `ngram_en.bin` 2,618,616 bytes added, `bigrams_en.txt` (123,134 bytes) removed: net +2,495,482; total shipped data assets 3,667,537 bytes (was 1,172,055) | within |
| added lazily loaded heap | <= 12 MB | retained heap of the tables 29.1 MB against 23.3 MB: +5.8 MB (the old bigram map is gone, the model's arrays and indexes are in) | within |
| per-key p95 latency | <= 1.5 x baseline (letter key 1.56 ms) | letter key p95 0.375 ms (baseline 1.038); word-boundary key p95 0.056 ms (baseline 0.060, limit 0.090); all keys p95 0.352 ms (baseline 0.974) | within (faster: the dictionary scan is gone for most prefixes) |
| cold load | off the main thread as today | the model is loaded by `NativeSuggest.ngramModel` on the suggest executor at the first candidate request, together with the dictionary's other lazy tables; JVM cold load 2687 ms (first engine, JIT-cold; baseline 2657) and 157 ms warm (baseline 95; the first build measured 110 ms with the same loading code, and this run shared the machine with another agent's builds, so read it as noisy). The model is now also loaded in the same background call as the dictionary when the keyboard is built (`HorizKeebService`), so the first strip does not wait for it | as today |
| network | none | the app code gains none; `scripts/audit_network_calls.sh` passes (25 allowlisted sites, none new) | within |
| reproducible build | deterministic | `build_ngrams.py --verify` rebuilds twice and compares bytes; the sha256 is recorded | within |

The JVM numbers are the harness's own (Robolectric on a shared desktop CPU, `totalMemory - freeMemory` after four GCs), as for the
baseline; they rank the two engines on one machine and are not device figures.

### R19.5 What happened to findings F1 to F10

- **F1 (no context beyond one word, no trigram): fixed.** With the same targets and 1, 2, 3 words of context the conversational
  top-3 is 20.6 / 29.8 / 32.2 % (dev, conv; it was 12.7 / 12.7 / 12.7 %): the second and third word are used.
- **F2 (the bigram looked up under the half-typed word): fixed** in `NativeTypingEngine` for both the model and the learned pairs.
- **F3 (the typed word takes a visible slot): not touched**, it is strip building in `NativeKeyboardView`; the gap between the engine
  list and the visible strip is still 6 to 7 points at one letter (test, conv: 53.3 against 46.7 %).
- **F4 (`I` and contractions cannot be predicted): mostly fixed.** The pronoun is now offered, correctly cased, and contraction
  targets are no longer impossible (see the kind table), though they remain hard.
- **F5 to F8 (autocorrect, false positives, proper nouns, contraction rules): not touched** (`Autocorrect.kt` belongs to another
  agent). Capital forms for the suggestions are new, but typing a lower-case name still depends on the casing table.
- **F9 (lower-case sentence starts): fixed**: the empty-prefix list is capitalised after a sentence end.
- **F10 (30 % KSR): see the tables.**

### R19.6 What did NOT help

These are measurements of variants on the dev conv + formal
slices, with the Python reference (600 next-word and 300 prefix targets per source, KSR on 100 to 150 units per source; KSR
differences below 0.1 point are noise). Rows about depth, orders, smoothing and source weights compare variants at the same file size (2.6 MB, thresholds rescaled
by bisection); the rows about the unigram, the vocabulary and the run-time knobs keep the thresholds fixed. They are why the defaults are what they are.

| variant | result |
|---|---|
| **Depth of the bigram lists** (trigrams held to the remaining budget) | KSR 40.5 (K=60) / 41.1 (120) / 41.7 (250) / 41.9 (500) / 42.15 (1000): rare, context-specific followers matter more for completion than more trigram pairs. |
| **More bytes** for the same design | 1.8 MB 41.60, 2.6 MB 42.15, 3.4 MB 42.32, 4.5 MB 42.39, 5.5 MB 42.47. Size is not the lever, list depth is: a 10.5 MB model with shallow bigram lists (K=120, trigrams down to 3 nats) scored 41.17, below the 2.6 MB model with K=1000. |
| **4-grams** | at equal size KSR is the same (42.16 against 42.15 without), top-3 for the next word is +1.1 points in conv. Kept for the next word and for phrases (25,956 entries, 217 KB). |
| **Smoothing constant** | absolute discount 0.9 against 1.0 at equal size: KSR 40.37 against 40.65 (pooled sources); 1.2 against 1.0 with the conv-heavy weights 41.09 against 41.13. A discount of 1 also removes the singletons of the pooled sources, which is what keeps the model small. |
| **Source weights** | pooling equally 40.65; conv sources up (SMS 3, OASST 2, HH 2) 41.1; conv sources up much more and C4, Gutenberg, Tatoeba down 40.7 (formal slice 37.9 against 39.5). Tatoeba 0.5 costs 0.01, 0.3 costs 0.14: Tatoeba's placeholder names ("Tom", "Mary") were the 3rd word offered at a sentence start at weight 1; at 0.5 `Tom` was still 4th, which is why R19.10 stops Tatoeba and Gutenberg teaching names at all. |
| **Comma and number as context tokens** | commas +0.3 point top-3 in conv, numbers no change; kept (cheap, and `see you at 5` -> `pm`). |
| **Unigram = continuation, frequency or a mix** (0 / 0.5 / 1), **vocabulary 40k / 50k / 60k words** | KSR within 0.1 point of each other. |
| **Run-time knobs**: 16 / 32 / 64 prefix matches taken from the unigram order, 24 / 32 / 100 words scored for an empty prefix | identical to 0.1 point. |
| **Pruning shape**: context-level minimum gain 0 / 6 / 20, trigram-to-bigram threshold ratio 2 / 5 / 10 | within 0.1 point of each other. |
| **Ranking by expected keystrokes saved** (a bonus `lambda * ln(characters saved)`, lambda 0.15 / 0.3 / 0.6) | KSR -0.01 / -0.04 / -0.12; conv next-word top-1 0.0 / -0.2 / -1.8. Not adopted. |
| **A recency cache** (words already in the last 100 characters get a bonus 6 / 12 / 20 units = 0.5 / 1 / 1.7 nat) | KSR +0.03 / +0.02 / -0.10, nothing on the 3-word contexts of the next-word task. Not adopted. |
| **Unstored-word guard (R19.10), dev conv+formal+unseen, Python reference, the first build's asset** | No guard: next word top-3 conv 33.1 / formal 26.9 / unseen 29.6, prefix top-3 after one previous word and 2 letters formal 65.5, KSR 42.16. Cap at the weakest stored follower of a bigram head with >= 8 / 16 / 32 followers: 33.1 / 27.0 / 29.7, 67.0 (all three), KSR 42.24 / 42.23 / 42.24: a free improvement, and the head-size threshold does not matter. A flat penalty on unstored words instead (12 / 24 / 36 units = 1 / 2 / 3 nats): 66.4 / 66.8 / 66.8, KSR 42.21 / 42.23 / 42.23, a little worse than the cap and one more constant. Adopted: the cap with 8. |
| **Repeat threshold (R19.10)**: a word may follow itself when its stored `q` is at most 72 / 60 / 48 / 36 | identical on dev to 0.01 KSR (benchmark items rarely repeat a word); chosen by the failure case (`the the` is stored at q = 70, `bye bye` at 15, `ha ha` 15, `hey hey` 39, `yeah yeah` 57): 60. |
| **Cleaning and names (R19.10)**, dev, per source top-3 next word | HTML entities, placeholders, URLs, tags, `Open Assistant`: SMS 26.7 -> 25.9 (14 of 1,200 dev SMS targets are `lt` / `gt` / `amp`, which the first build predicted and nobody types), every other source within 0.1. Names left out of Tatoeba and Gutenberg: Tatoeba 33.0 -> 32.0, Gutenberg 29.3 -> 29.3, C4 24.7 -> 24.7; dev unseen 29.7 -> 29.8. The benchmark rewards the cast of characters (a quarter of the conv targets are Tatoeba sentences); the product does not. |
| **The unigram order alone** (no context), against the dictionary order, top-3 on dev conv | 1 letter 37.6 against 37.6, 2 letters 56.0 against 54.2, 3 letters 75.6 against 72.3; formal 37.6 / 52.1 / 67.1 against 37.9 / 52.5 / 65.2. The existing dictionary order was already a good unigram order: almost all of the gain is context. |

### R19.7 Tests that changed on purpose

Tests that pinned the old bigram data or the old empty-prefix list, and why they changed:

- `NativeSuggestTest`: `the shipped bigram asset parses and every head has at most 6 followers` pinned `bigrams_en.txt`, which no
  longer exists; replaced by `the shipped n-gram asset loads against the bundled dictionary`. New tests for the layering (promoted words keep
  their slot, learned pairs lead the model, `modelComplete`).
- `NativeTypingEngineTest`: `an empty prefix returns the REST-state starter list`, `the REST-state ...` and the three AI tests
  that read `NativeSuggest.REST` from an empty field: an empty field now offers capitalised sentence starters, the lower-case starter
  list remains only for a previous word the model never saw (`zibblequonk `), so those tests set that field up and a new one pins
  the sentence starters. New: context of a half-typed word (F2), reach of the context, sentence cut, capitalisation, learned pair
  outranks the model at rest and mid-word, promoted words keep a slot, curly apostrophe, AI word capitalised at a sentence start.
- `PredictionBenchKeyboardTest`: `a new field starts with autocap on and the starter list showing` (now: sentence starters) and
  `engine list after a word starts with that word's bigram followers from the shipped table` (now: the ranking for both words of
  `thank you `).
- The review fix-up (R19.10): `NgramModelTest` `how a` now pins `about` first and `are` in the top three (it asserted only the latter and a test comment
  claimed "must now lead"); the engine test of the same example says the same. A vacuous assertion (`contextOf("it costs 5.") ... .let { listOf(...) }` compared a list
  with a copy of itself) now tests the dangling-stop rule. `the context reaches back two and three words and across a comma` never tested a comma and
  three words that a one-word read would also get right: it is now `the context reaches back three words, whatever their length`
  (`attention deficit hyperactivity ` -> `disorder`, 32 characters) plus a real comma test. Mutation check of the engine tests: the five mutants
  that had survived (`CONTEXT_READ` 100 -> 24, `modelComplete` always false, the repeat exclusion deleted, the apostrophe split in the previous
  word, the learned-pair lead removed from the prefix path) are all killed now, and so are the four new rules (unstored guard, repeat strength,
  dangling stop, sentence-start agreement): 9 of 9. `NativeSuggest.dictionaryScans` is a test hook that makes "no frequency scan when the model is complete" observable.
- New: `NgramModelTest` (18 plain-JUnit tests against the shipped asset: file checks incl. refusing another dictionary, tokens,
  contexts, ranking, completion, casing, ASCII guard; 25 after the fix-up) and `tests/test_ngrams.py` (18 Python tests: tokens, licence gate, windows,
  Kneser-Ney normalisation, format round trip, pruning limits, determinism, capital forms; 33 after the fix-up: cleaning, names, and seven properties of
  the shipped asset incl. its sha256 against the provenance file). `PredictionBenchmarkTest` measures
  `ngram_en.bin` in the asset bytes.

### R19.8 Caveats

- **The training mix is not a keyboard user's.** SMS is Singapore/UK ("ok lor" is a predicted bigram), OASST and HH-RLHF are prompts
  to an assistant ("can you give me", "write a"), Tatoeba is translation exercises, C4 and Gutenberg are not chat. `on my` is
  followed by `own` before `way`, and the 8th slot of a landscape list can be an odd word (`how are` ends in `these, things, those, frequent`). Absolute numbers on real chat will differ; this
  is a first honest model, not Gboard's. The unseen-domain slice (dialogue corpora that are not trained on) is the control, and it moves the same way.
  What the fix-up (R19.10) removed: entity artefacts, the novels' and exercises' cast of names, `the -> and to of`. What is still there and
  not fixed: Singapore SMS words (`lor`, `da`, `plz`, `sir` after `call me`), `hello` -> `world` (code prompts in OASST), `thank` -> `God, goodness,
  heaven` and `good morning` -> `princess` (Gutenberg), and the sentence-start list has `Thanks` 40th and no `Hey`, `Hi`, `Ok`, `Sure`, `Sorry` in
  its first 300 (the brief named `thanks` and `hey`; an extra weight for chat openers was considered and not built; round 22 built it and measured it, R22.3: rejected).
- **`how a` -> `are` first (the brief's example) is not met**: `about` leads, `are` is second (R19.1). Not tuned, because the only way to
  make it lead is to override what the corpora say about "how about" against "how are" (round 22 counted them: R22.3).
- **Weights were tuned on dev, and the dev conv slice contains the same four sources the weights favour** (the splits are
  disjoint documents of the same distributions). The unseen slice and the test split say how much of that transfers.
- **Phrase KSR**: the top-1,000 list is built from the TRAIN split the model was trained on, so its gain is partly memorisation (in
  sample); the 202 hand-written phrases are out of sample but few (intervals are wide).
- **The formal slice is 5 books and a few thousand web pages** (†: fewer than 30 effective documents; its intervals are too narrow).
- **The in-app "Licenses & Attribution" screen now lists the six corpora** (links, no licence texts; added by the fix-up, R19.10, with `NOTICE.md` as the full list).
- **JVM cost numbers** (see R19.4), not device numbers. The JVM retained +5.8 MB for the 2.6 MB file: the file bytes plus about 3 MB of
  indexes (id-to-dictionary map, context offsets, first-letter buckets, the word hash table, scratch). ART's sizes will differ; every array is primitive.
- **Not done**: multi-word chips (the strip stays one word per slot, which keeps the benchmark's user model valid), an on-device
  recency cache, personalised re-weighting of the model, other languages (the old English-only scope stays).

### R19.9 Reproducing it

```sh
# data as in section 2, then
python3 scripts/build_ngrams.py --cache $BENCH_CACHE --verify          # ~1 min; writes assets/ngram_en.bin and scripts/ngram_en.provenance.json
python3 -m unittest discover -s scripts/prediction_bench/tests         # 103 tests
cd clackpad && ./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.NgramModelTest --tests xyz.mdhv.clackpad.NativeSuggestTest \
    --tests xyz.mdhv.clackpad.NativeTypingEngineTest --tests xyz.mdhv.clackpad.PredictionBenchKeyboardTest
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionBenchmarkTest -Dbench=1 -Dbench.data=$BENCH_CACHE/derived/sets \
    -Dbench.split=dev -Dbench.dump=1 -Dbench.out=/tmp/r19dev -Dbench.commit=$(git rev-parse HEAD)
python3 scripts/prediction_bench/check_ngram_port.py --dump /tmp/r19dev --data $BENCH_CACHE/derived/sets --split dev
python3 scripts/prediction_bench/round19_tables.py /tmp/r19dev/metrics.json        # the tables above
# the strip as the user sees it, at two densities (writes app/build/device-parity/r19_*.png, lowdpi_r19_*.png and r19_lists.txt)
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionStripRenderTest -Dskinparity=1
```

### R19.10 The adversarial review and its fix-up

After the first build a skeptical reviewer reproduced the headline numbers (they held) and then looked at what the strip actually shows. Three
defects were user-visible and invisible to the benchmark; five more were smaller. All eight were confirmed by re-running them; none was
disputed. What changed, and what it did, measured on the DEV dump of the real Kotlin engine (30,348 next-word lists, 42,165 prefix lists, all
eight sources; the first build's dump was produced by the reviewer from commit `eb6af16`, the new one from `4d26efa`):

| finding | cause | change | effect |
|---|---|---|---|
| **major** `the ` -> `and, to, of, is` (centre chip `and`) | in the backoff a word the bigram head does not store scores `bow + unigram`, and the unigram order (the top 32 words are always in the pool) beat every real follower of a head that spreads its mass over thousands of words (`the`, bow -3/12) | the guard of R19.1 (cap at the weakest stored follower for heads with >= 8 followers) | lists with `and`, `to` or `of` in the top 3: after `the` 779 of 1,233 -> 0, `their` 35 of 44 -> 0, `our` 12 of 38 -> 0, `your` 36 of 192 -> 0, `my` 26 of 231 -> 0; `her` stays at 41 of 86 because `told her to` is real. `I saw the t` no longer offers `to` and `the`. Dev, guard alone (Python reference): next word top-3 unchanged, prefix completion up to +1.5 points (formal, two letters), KSR +0.06 |
| **major** `Tom`, `Darcy`, `Zarathustra` lead short prefixes and the empty strip | Tatoeba's `Tom` and the casts of 40 novels are the most frequent capitalised words of the corpus mix | Tatoeba and Gutenberg no longer teach names (R19.1); titles keep the name in the sentence; a looser name test (3 uses) because names that start sentences are rarely seen in the middle of one | `Tom` in the top 3 of next-word lists 119 -> 0; any of 11 corpus names 150 -> 0; of the 170 `to` prefix lists `Tom` was in the top 3 in 143, now 0; prefix lists with a corpus name in the top 3 although the gold word is not one: 1,642 -> 7. `Da` -> `Dan, Day, David`; `Z` -> `Zone, Zero, Zip`; the empty strip `I, The, What, He, How, It, You, This` |
| **major** `amp`, `lt`, `gt` after `i love you` and `good night` | the SMS text is HTML-escaped (`&amp;`, `&lt;#&gt;`) and was tokenised as it stood (also `&apos;` in C4, which cut `don&apos;t` into `don`, `apos`, `t`) | the cleaning of R19.1; `tests/test_ngrams.py` fails if one of seven artefact tokens is a top follower of any context with enough followers to fill a strip | artefact tokens in the top 3 of a list: 27 -> 0 |
| minor `how a` -> `are` first; chat openers; assistant artefacts | the corpus mix | `Open Assistant` / `Assistant` removed from the two assistant corpora (`hey ` no longer offers `assistant`); the other two are **not met** and now said so (R19.1, R19.8, test names) | `how a`: `about, are, am`; `Thanks` is the 40th sentence starter |
| minor tests blind to five mutants, a test that never tested a comma, a vacuous assertion | | R19.7 | 9 of 9 mutants killed |
| minor a stop with nothing after it (`www.`, `It works.`) gave the sentence-start list in mixed case | `contextOf` read a stop as a sentence end at once, the board only when whitespace follows | R19.1 (tokens), `isSentenceStart` mirrors the model | `It works.` -> `for, in, of, with`; `It works. ` -> `I, The, What` |
| minor licences not in the app | | `SettingsActivity`: the six corpora on the Licenses & Attribution screen | |
| minor first strip waits for the model | only the dictionary was pre-warmed | `HorizKeebService` loads the model in the same background call | |

**What it cost, and what the benchmark cannot see.** On dev, in the Python reference and per source (top-3 next word): SMS 26.7 -> 25.9
(14 of its 1,200 targets are the entity artefacts), Tatoeba 33.0 -> 32.0, the other six sources within 0.1; the dev unseen slice moves from 29.6 to 29.8
(top-3), formal from 26.9 to 27.0, conv from 33.1 to 32.7. All of the cost is in items whose gold word the review says nobody should be
offered; the aggregate benchmark rewards them (a quarter of the conv targets are Tatoeba sentences), the product does not. The test split is within 0.3 points of the first
build everywhere (R19.3). This is the ablation (Python reference, dev, 600 KSR units; the first column is the first build's asset
with no guard):

| variant | next word top-1/3/5 conv | formal | unseen | prefix top-3, 1/2/3 letters conv | formal | KSR (all) |
|---|---|---|---|---|---|---|
| first build | 20.7 / 33.1 / 38.8 | 15.6 / 26.9 / 32.1 | 18.0 / 29.6 / 35.5 | 54.3 / 68.7 / 82.4 | 50.4 / 65.5 / 77.1 | 42.16 |
| + guards (unstored cap, repeat) | 20.7 / 33.1 / 38.9 | 15.6 / 27.0 / 32.1 | 18.0 / 29.7 / 35.5 | 54.8 / 69.3 / 82.6 | 50.4 / 67.0 / 77.1 | 42.22 |
| + cleaning (no name rule) | 20.6 / 32.9 / 38.7 | 15.6 / 27.0 / 32.1 | 18.0 / 29.7 / 35.5 | 54.6 / 69.4 / 82.6 | 50.4 / 67.0 / 77.1 | 42.15 |
| + names left out (final) | 20.4 / 32.7 / 38.3 | 15.7 / 27.0 / 32.5 | 18.0 / 29.8 / 35.8 | 54.6 / 69.0 / 82.1 | 50.0 / 67.0 / 76.8 | 41.98 |

**Verification.** The Kotlin engine and the Python reference agree on every list of the new dev dump (30,348 of 30,348 next-word lists, 42,165 of
42,165 prefix lists, `check_ngram_port.py`). Renders of the strip for the reviewer's contexts at 405 dp xxhdpi and at 288 dpi
(`PredictionStripRenderTest`): `I saw the ` -> `white, same, first, most, best, other`; `i love you ` -> `I, so, too, and, more, both`; `I need to` ->
`today, too, together, told, took, top`; a bare field -> `I, The, What, He, How, It, You`; `how a` -> `about, are, am, and, an, all`; `I saw the t` ->
`time, two, top, truth, table, three`. (The harness sets the typed word by reflection: `setWordState` makes the service ask its own,
empty, engine and would replace the list.)

**Still open** (round 22 measured the first two, R22.3: both stay as they are). `how a` -> `are`; the chat openers; the Singapore SMS words; a model of the user's own register (the vernacular layer, which this
benchmark switches off, is the only personalisation); nothing was measured on a device.

## Round 19 results — autocorrect

Scope of this round: autocorrect, apostrophes and contractions, capitalisation, and the guard rails around them. The next-word and
prefix models are another round's work (`NativeSuggest.kt`, `bigrams_en.txt` were not touched), so every next-word, prefix and KSR row of
section 8 is unchanged to the last digit except where noted below.

**Engine under test**: the review fix-up commit on top of `c6cde0a` (R19.13). R19.1 to R19.12 were first written for `f11c162` (the later commit `36e62e6`,
no corrections in code fields, cannot change a harness run: the harness never sets the flag); the TEST figures the fix-up moved are restated in place and marked
(fix-up), all others are identical to the last digit (checked by running `c6cde0a` again). **Baseline**: the frozen engine `809a0e3`. To make the new running-text tasks comparable, the baseline engine was
run again with the current harness on TEST and DEV; its word-level numbers match `baseline_current.json` in every group of every task (0
differences), so the rows below that exist in section 8 are the frozen numbers. All figures are the TEST split, percent with 95 % intervals
(document-level bootstrap) unless a table says otherwise; "paired" differences are item-by-item (section 2). † = fewer than 30 effective
documents.

### R19.1 Summary

| | before (`809a0e3`) | after (fix-up) | paired difference |
|---|---|---|---|
| typos, 3 % per character: corrected to gold | 30.8 [28.6, 32.8] | 50.7 [48.7, 52.9] | +19.9 pp [+17.7, +22.3] |
| ... changed to a WRONG word | 17.2 [15.5, 18.7] | 1.6 [1.1, 2.2] | -15.6 pp [-17.1, -13.8] |
| real misspellings, edit distance 1: corrected / wrong word | 7.9 [6.3, 9.7] / 27.0 [24.3, 29.9] | 46.2 [43.1, 49.4] / 2.2 [1.4, 3.3] | +38.4 pp [+35.1, +42.0] / -24.8 pp [-27.7, -22.0] |
| 90 curated common misspellings: corrected / wrong word | 16.7 [10.4, 25.7] / 17.8 [11.2, 26.9] | 65.6 [55.3, 74.6] / 0.0 [0.0, 4.1] | +48.9 pp [+38.9, +60.0] |
| **FALSE POSITIVE**: a correct word changed to another spelling | 0.38 [0.30, 0.47] | **0.09 [0.05, 0.15]** | -0.29 pp [-0.37, -0.21] |
| contractions typed without the apostrophe: restored to gold (fix-up: 92.2 before it, R19.13) | 83.4 [81.1, 85.7] | 85.2 [83.1, 87.4] | +1.8 pp [+0.5, +3.2] |
| lower-case pronoun I (`i`, `i'm`, `i'll` ...) capitalised | 91.8 [88.9, 94.6] | 99.8 [99.5, 100.0] | +8.0 pp [+5.5, +10.9] |
| proper nouns capitalised when typed in lower case (fix-up) | 9.7 [7.3, 12.8] | 23.8 [19.7, 29.2] | +14.7 pp [+11.8, +18.3] |
| texts typed exactly as written that come out unchanged (fix-up) | 89.5 [88.0, 91.3] | 92.2 [90.9, 93.6] | +2.7 pp [+1.8, +3.5] |

Acceptance: the false-positive rate is lower (0.09 against 0.38) and the fix rate is higher in every slice and at every error rate; latency,
assets and heap are inside the budgets (R19.9). Three rows got worse and are reported where they belong: adjacent-key substitutions are
fixed less often than by the old engine (R19.4), false capitals rose by 0.1 point (R19.7), and six "i'd ..." phrases lose one keystroke of
KSR because the engine now correctly writes `I'd` (R19.7). The review fix-up (R19.13) bought precision with recall on one more row: missing
apostrophes were restored 92.2 % of the time before it and 85.2 % after (the old engine: 83.4 %), because `its` is no longer rewritten at a
sentence start or after "if", "when", "think" ... (a possessive `its` is always typed without an apostrophe, so a writer who left it out of "it's" is
outnumbered by one who is simply right); the false "apostrophe inserted" and re-cased rates fell with it. Real-word typos (22 % of the typo sets) are still not fixed; that needs context
the n-gram round provides (R19.10).

### R19.2 What changed

* **Candidate generation and ranking (`Autocorrect.kt`).** A noisy-channel corrector replaces "best edit distance, then frequency". Every dictionary word
  within a budget of weighted edit cost is a candidate; the dictionary is walked once as an implicit trie over a sorted index with a dynamic-programming row
  per depth and pruning. Edit costs are in nats and say how likely a thumb makes the slip: neighbouring key 2.0 (+0.3 on a diagonal), swapped pair 2.2,
  missing letter 2.5 (a dropped copy of a double letter 2.0), extra key 4.0 (a doubled letter 2.2), vowel for vowel 3.5, any other substitution 5.0, and 1.5 more
  for any edit on the first letter. The prior is `ln(rank + 20)` over the frequency order of the dictionary, with a 1.5-nat bonus for a word that follows the previous word in
  the bigram table (read through the existing `NativeSuggest.bigramFollowers`, no change to that file).
* **Confidence gate.** The best candidate is applied only if its share of the probability mass, against the next two candidates AND against "the user meant the
  word as typed" (15.5 nats, +1 for words of up to four letters, +2 more for three), reaches 0.90 (balanced) or 0.65 (aggressive, with a wider budget of 7.0
  nats instead of 5.5). That last competitor is what stops names, slang and code from being "fixed". A **clear-cut slip** (the best candidate is one cheap
  key-level edit, at most 2.35 nats, and no other candidate is within 0.9 nats of edit cost) needs only 0.70. Gentle strength still means the typo maps and the
  apostrophe rules only; the dictionary-membership guard (`come`/`cone`, `leaving`/`waving`) is unchanged.
* **Guard rails.** Never touched: a word on the never-correct list, a fix the user reverted this session (and, via the existing learner, repeatedly), a vernacular or
  second-language word, a word glued to a URL, e-mail, `@handle`, `#tag`, number, path or hyphen (`WordCtx.joined`; since the fix-up the casing table, Microslop and `i'm` obey it too, and `*` no longer counts as glue), a word in mixed case (`iPhone`), a capitalised word
  in the middle of a sentence (a name), an ALL-CAPS word (only unambiguous contractions), a letter-elongated word (`soooo`), a chat-register word (`chat_words_en.txt`).
  Shape is preserved (`Teh` to `The`, `RECIEVE` to `RECEIVE`); an exact-map key of fewer than four letters is not applied to a shouted or mid-sentence capitalised word (`CNA`, `NAD`, `Nad`; fix-up).
  Password and incognito fields were already shut out by the private-mode and never-learn return in
  `onWordFinalised`; **code apps were not, and are now** (`NativeTypingEngine.onFieldStart(..., code)`, passed by the service from `isCodeApp`; no typo fix, apostrophe,
  re-casing or `i'm` capitalisation there), and since the fix-up neither are **e-mail, web-address and search-filter fields** (`rawText`, from the field's input type).
* **Apostrophes and contractions (`ContractionPolicy.kt`).** The old context-free tables rewrote `ill` in "i feel ill" and ignored the never-correct list. Now: `dont`, `im`, `thats`,
  `cant`, `youre` ... (stems that are not words, or are 98 % contractions) are rewritten wherever they stand; `ill` is `I'll` unless the word before it announces the adjective
  (a form of "be", also contracted ("I'm ill"), a linking verb, "very", "not", an -ly adverb, a determiner; "so" only when a form of "be" stands before the "so": 97.9 % precision, 99.1 % reach on the TRAIN counts before the fix-up's additions);
  `lets`, `id`, `shed`, `wed` only after a previous word (or the sentence start) for which the contraction is the reading in at least 88 % of edited text (`shed` and `wed` not at a sentence start);
  `its` only after fourteen words that cannot also open a noun phrase (`maybe`, `say`, `no`, `course`, `fact` ...), not at a sentence start; `were`, `well` and `hell` never. The word lists come from counts on the TRAIN split
  (`mine_contractions.py`). `i'm`, `i'll`, `i've`, `i'd` typed in lower case get the capital. Output uses the same typographic apostrophe as the rest of the engine.
* **Typo map, text-speak.** `typo_map_en.txt` has 66 hand-written entries (about 1.5 KB). It is filtered mechanically (`build_typo_map.py`): no dictionary word, nothing already built in, and **nothing that occurs in the public
  misspelling lists the benchmark scores or in the curated set** (the 419-line first draft lost 71 % of its lines to that rule, which is why the draft is not committed:
  its overlap with the CC BY-SA list is exactly what the rule removes). A consequence: the map cannot be measured by this benchmark by construction. Text-speak is never expanded (`thnx` left the built-in table; there is no setting to expand it in this build, and none was added). The 44
  chat-register words people type on purpose that the dictionary lacks (`chat_words_en.txt`: `thnx`, `tmrw`, `omw`, `gtg`, `l8r`, `gr8`, `ttyl` ...) and the ones the dictionary contains (`lol`, `idk`, `brb`, `omg`, `wanna`)
  are not edit-corrected either, and since the fix-up they are not re-cased either (`lol`, `omg`, `brb`, `thx`, `np`, `tbh`, `imo`, `wtf`, `ttyl` left the casing table). 121 loan words, foreign
  greetings, dishes, names and tool names (`loan_words_en.txt`: `paneer`, `appetit`, `jaxon`, `jupyter` ...) are shielded the same way (fix-up, R19.13). A vowel-dropped abbreviation that is on neither list (`knw`, `frm`, `girlfrnd`, `mrng`) cannot be told from a slip and is corrected when the correction is unambiguous; that is most of
  the 0.09 % false-positive rate, and why the list is a list (R19.5, R19.10).
* **Capitalisation.** `casing_en.txt` grew from 351 to 1,088 entries (7.6 KB to 24.1 KB; 1,148 and 24.8 KB before the fix-up removed 50 ordinary words and corpus artefacts from the mined block and 10 chat initialisms from the hand-written one) with 747 entries mined from running text of the TRAIN split (`mine_casing.py`): a word is
  in when it is capitalised in the middle of a sentence at least 90 % of the time (95 % and 20 occurrences if the dictionary ranks it in its top 60,000), in at least three distinct non-Tatoeba
  documents, with one canonical spelling that carries 70 % of the capitalised uses. Words that are mostly ordinary words (`will`, `mark`, `rose`, `may`, `march`) fail that test and stay on
  the context-dependent list; `microsoft` is excluded (it belongs to the Microslop setting). The table holds words and their capitalisation, nothing else. Licences of the corpora the counts
  came from are in section 3.

### R19.3 How it was tuned, and what was read when

* **Tuning data.** Every cost, threshold and word list was fitted on sets drawn from the **TRAIN** split with the benchmark's own noise model and word-event rules
  (`make_tuning_sets.py`: 15,954 typo items at 1, 3 and 6 % per character, 110,138 word events of correct text). Fits were done at a held false-positive rate: for each setting
  the typed-as-meant cost was re-solved so that the false-positive rate stayed fixed, and settings were compared on fix rate and wrong-word rate at that rate (`lab/run_lab.sh grid -Dmatch=...`).
  The unseen-domain sources (DailyDialog, EmpatheticDialogues) have no TRAIN text and were in no tuning set.
* **DEV** was read at checkpoints, pooled over slices (several full DEV runs). That is where the adjacent-key gap (R19.4) was first seen (paired -12.0 pp [-14.1, -10.2] in the third DEV run, before any TEST run).
  **TEST** was run at four engine versions (`8fbfb79`, `ec3d9f0`, `fe1d8ed`, `f11c162`); the results of the third were never opened, the others were read, the paired comparisons included.
  One decision followed a TEST reading and must be discounted accordingly: the `ill` rule was inverted after the paired comparison on the new missing-apostrophe task showed the `ll` family 15 points
  below the old engine. Its content comes from the TRAIN counts and DEV agrees (`ll` family 79.1 to 83.6 % on DEV, old to new engine), but that TEST row is not independent evidence.
  The clear-cut-slip rule answered the DEV gap; the omission cost (3.2 to 2.5) was chosen on the TRAIN-derived sets and checked on DEV. Nothing else was chosen after looking at TEST.
* **The review fix-up (R19.13)** used the TRAIN counts again (`mine_contractions.py`) for the contraction lists and nothing from DEV or TEST to choose a number or a word. The reviewer's examples came from replays of typed text, a few from TEST
  units. DEV was read after each change; TEST was run once for the fix-up engine and, for the paired columns, once more for `c6cde0a` and for the frozen baseline (deterministic re-runs). Nothing was changed after the TEST reading.
* **Disjoint lists.** The typo map and the chat-word list were written without the reporting lists and filtered against them; the casing and contraction lists are counts from TRAIN. The hand-curated
  sets (curated misspellings, contraction look-alikes, casing entities and traps) were not used to choose anything, so they are reported as held-out checklists, with the caveat of section 12 about their size.

### R19.4 Fix rate and wrong-word rate by typo type (TEST, 3 error rates pooled: 6,000 typos)

The typo files hold one word typed after "so ". The first block groups every typo by what the noise model did; it includes the real-word typos (22 %), which no single-word corrector can fix. The second block
repeats the groups without them. "Paired" is the difference in corrected rate over the same items under both engines.

| typo type | n | old corrected | new corrected | paired difference | old wrong word | new wrong word |
|---|---|---|---|---|---|---|
| all | 6000 | 32.9 [31.7, 34.0] | 52.6 [51.3, 54.0] | +19.7 pp [+18.4, +21.0] | 16.8 [15.8, 17.7] | 1.7 [1.3, 2.0] |
| adjacent-key substitution | 2156 | 68.4 [66.5, 70.4] | 61.5 [59.6, 63.7] | **-6.9 pp [-8.7, -5.2]** | 2.8 [2.2, 3.5] | 0.6 [0.3, 0.9] |
| swapped pair (transposition) | 701 | 18.5 [15.5, 21.4] | 70.9 [67.5, 74.2] | +52.4 pp [+48.2, +56.3] | 22.7 [19.4, 25.7] | 0.9 [0.3, 1.6] |
| missing letter | 1605 | 2.7 [1.9, 3.5] | 24.8 [22.8, 27.1] | +22.1 pp [+20.2, +24.5] | 24.5 [22.3, 26.9] | 2.9 [2.1, 3.7] |
| extra neighbouring key | 522 | 28.0 [24.4, 31.6] | 69.5 [65.4, 73.7] | +41.6 pp [+37.1, +46.5] | 25.9 [22.0, 29.6] | 1.0 [0.2, 1.9] |
| doubled letter | 553 | 23.1 [19.7, 26.9] | 79.9 [75.4, 83.8] | +56.8 pp [+52.0, +61.0] | 30.2 [26.5, 34.0] | 0.7 [0.2, 1.5] |
| dropped copy of a double letter | 10 | 10.0 [1.8, 40.4] | 60.0 [31.3, 83.2] | +50.0 pp [+20.0, +80.0] | 40.0 [16.8, 68.7] | 0.0 [0.0, 27.8] |
| several slips | 453 | 11.5 [8.4, 14.8] | 27.2 [23.1, 31.5] | +15.7 pp [+11.6, +20.0] | 19.4 [15.6, 23.1] | 5.7 [3.9, 7.7] |
| typed form is a real word | 1299 | 2.0 [1.3, 2.8] | 1.8 [1.1, 2.5] | -0.2 pp [-0.5, +0.0] | 1.5 [0.9, 2.3] | 3.7 [2.7, 4.8] |
| **without real-word typos:** all | 4701 | 41.4 [39.9, 42.9] | 66.6 [65.2, 68.2] | +25.2 pp [+23.6, +27.0] | 21.0 [19.8, 22.2] | 1.1 [0.8, 1.4] |
| ... adjacent-key substitution | 1785 | 82.4 [80.6, 84.3] | 74.3 [72.4, 76.0] | **-8.1 pp [-10.1, -5.9]** | 3.2 [2.4, 4.0] | 0.2 [0.1, 0.5] |
| ... swapped pair | 627 | 17.2 [14.2, 20.0] | 75.8 [72.3, 79.0] | +58.5 pp [+54.4, +62.6] | 25.2 [21.4, 28.3] | 0.3 [0.0, 0.9] |
| ... missing letter | 850 | 5.1 [3.7, 6.5] | 46.8 [43.4, 50.5] | +41.8 pp [+38.4, +45.3] | 44.7 [41.4, 48.2] | 1.6 [0.9, 2.5] |
| ... extra neighbouring key | 490 | 29.8 [25.7, 33.9] | 74.1 [70.2, 78.0] | +44.3 pp [+39.4, +49.4] | 27.3 [23.4, 31.2] | 0.6 [0.0, 1.4] |
| ... doubled letter | 527 | 24.3 [20.7, 27.8] | 83.9 [80.2, 87.3] | +59.6 pp [+54.8, +63.7] | 31.7 [27.7, 35.6] | 0.8 [0.2, 1.7] |
| ... several slips | 416 | 12.5 [9.3, 16.1] | 29.6 [25.3, 34.0] | +17.1 pp [+12.5, +21.7] | 20.9 [16.7, 25.3] | 5.8 [3.6, 8.0] |

Reading it. Transpositions and doubled letters, the two classes the old engine barely handled (18 and 23 %), are now fixed three quarters of the time or better; omissions rose from 5 to 47 % (non-word
typos); the wrong-word rate fell in every class, from 17 to 2 % overall. **Adjacent-key substitutions are the one class that got worse** (82.4 to 74.3 % of the non-word cases, -8.1 pp), and it is the
largest class (38 % of the non-word typos). The old engine took the most frequent dictionary word within one edit (or a multi-slip pattern) without asking whether the typed word could be what the user meant, which is why it got these right, and it paid for it elsewhere
(17 % of all typos turned into a wrong word, 0.38 % of correct words changed). The new gate asks for evidence that the typed word is not what the user meant: where a rival candidate or the "typed as meant" term takes
mass, the fix is withheld. The clear-cut-slip rule (R19.2) brought this class from 67 % to 75 % on the TRAIN-derived sets and took the TEST gap from -12.1 pp [-14.0, -10.1] (engine `8fbfb79`, before the rule) to
-6.9 pp [-8.7, -5.2] (real-word typos included); closing it fully costs false positives: on the TRAIN-derived sets the 3 % file gives 52.6 % fixed at a false-positive rate of 0.12 % (this release)
and 58.4 % at 0.20 % (R19.5), and this release stays at the first.

After the fix-up the real-word row's wrong-word rate is 46 of 1,299 (3.5 %) instead of 48 (3.7 %), because the casing table lost 60 entries; every other row of this table is unchanged to the last digit.

### R19.5 Where the gate sits: calibration and the false-positive trade

TRAIN-derived sets, balanced strength before the clear-cut rule, top candidate of every non-word typo and every correct-text word event the channel would act on, binned by its posterior `p`
(typos right, typos wrong, correct words that would be changed):

| p | typos right | typos wrong | precision | correct words changed |
|---|---|---|---|---|
| 0.95 to 1.00 | 6,195 | 64 | 99.0 % | 81 |
| 0.90 to 0.95 | 1,362 | 61 | 95.7 % | 44 |
| 0.85 to 0.90 | 739 | 64 | 92.0 % | 63 |
| 0.80 to 0.85 | 525 | 83 | 86.3 % | 29 |
| 0.75 to 0.80 | 372 | 94 | 79.8 % | 29 |
| 0.70 to 0.75 | 281 | 90 | 75.7 % | 28 |
| 0.65 to 0.70 | 244 | 114 | 68.2 % | 36 |

`p` is calibrated to within about three points, so the threshold is a straight choice of operating point. With the typed-as-meant cost re-solved at each threshold, the TRAIN-derived 3 % file gives
(fixed / wrong word, false-positive rate of correct words): threshold 0.90: 46.0 / 0.8 at 0.100 %; 0.85: 51.3 / 1.1 at 0.13 %; 0.80: 54.6 / 1.5 at 0.16 %; 0.75: 58.4 / 2.3 at 0.20 %; the old engine sits at about 0.4 %.
The shipped balanced setting (0.90, with 0.70 for clear-cut slips, omission cost 2.5) gives 52.6 / 0.9 at 0.119 %: the clear-cut rule bought +4.2 points of fix rate for +0.012 points of false positives, where lowering the
global threshold from 0.90 to 0.85 buys +5.3 for +0.03, because the rule applies only where nothing competes. Of the 26 "false positives" the corrector alone produces on TEST, 20 turn a misspelling that is in the source text (`definitly`, `befor`, `girlfrnd`, `londn`,
`palce`, `somone` ...) into the word the writer meant, and 6 change a correct or text-speak word (`mrng` twice, `Blacko`, `Goodo`, `soliton`, `indentions`): the benchmark counts a corrected typo in the gold text as a false
positive, so the 0.09 % is an upper bound on harm, roughly 0.02 % of word events is real.

Strengths on TEST, corrector alone (one typed word after "so ", the same event definitions as the harness; the balanced row agrees with the harness within a point):

| strength | 1 % typos fixed / wrong | 3 % | 6 % | real misspellings (ed 1) fixed / wrong | FP of correct words |
|---|---|---|---|---|---|
| gentle (maps and apostrophes only) | 1.0 / 0.1 | 1.2 / 0.1 | 1.1 / 0.3 | 0.1 / 0.4 | 0.000 % |
| balanced (default) | 56.0 / 0.8 | 50.7 / 1.0 | 50.9 / 1.3 | 46.2 / 1.7 | 0.090 % |
| aggressive | 64.9 / 2.4 | 60.4 / 3.8 | 60.5 / 3.1 | 61.1 / 4.3 | 0.211 % |
| old engine, balanced | 35.9 / 17.5 | 30.8 / 17.2 | 32.0 / 15.8 | 7.9 / 27.0 | 0.38 % |

### R19.6 Against SymSpell and Norvig (point estimates, same files, same lexicon with TRAIN frequencies)

`ac_baselines.py` runs the two references on the files the Kotlin harness reads. They replace any word that is not in the lexicon with their top suggestion and never consult the context, a name list or a threshold, so they
sit at a different operating point: more fixes, many more wrong ones, and a false-positive rate seven to ten times the new engine's.

| corrector | 1 % fixed / wrong | 3 % | 6 % | real misspellings (all) fixed / wrong | curated 90 fixed / wrong | FP of correct words | running text (3 %) fixed / wrong / FP |
|---|---|---|---|---|---|---|---|
| SymSpell, edit distance 1 | 66.7 / 8.9 | 61.7 / 10.8 | 58.6 / 10.4 | 27.0 / 20.4 | 61.1 / 10.0 | 0.653 % | 62.3 / 10.0 / 0.581 % |
| SymSpell, edit distance 2 | 68.2 / 9.8 | 64.9 / 12.6 | 63.9 / 12.9 | 36.4 / 35.8 | 64.4 / 12.2 | 0.957 % | 64.7 / 11.5 / 0.833 % |
| Norvig | 68.2 / 9.8 | 65.0 / 12.5 | 63.9 / 12.9 | 36.6 / 35.6 | 64.4 / 12.2 | 0.957 % | 64.7 / 11.5 / 0.833 % |
| this engine, balanced (harness) | 56.0 / 1.4 | 50.7 / 1.6 | 51.0 / 2.0 | 19.4 / 4.1 | 65.6 / 0.0 | 0.09 % | 47.7 / 1.1 / 0.07 % |
| this engine, aggressive (corrector alone) | 64.9 / 2.4 | 60.4 / 3.8 | 60.5 / 3.1 | 28.8 / 10.0 | 72.2 / 2.2 | 0.211 % | n/a |

The aggressive setting reaches SymSpell's fix rate at a third of its wrong-word rate and a third of its false-positive rate. The balanced default gives up 10 points of fixes on synthetic typos for
a false-positive rate one seventh of SymSpell's and a wrong-word rate one seventh of theirs; on the curated misspellings it already fixes as many (65.6 against 61.1 to 64.4 %) with none changed to a wrong word.
(The reference rows are point estimates from the same files; the engine's intervals are in R19.8.)

### R19.7 Missing apostrophes, capitalisation, and the guard rails

**Missing apostrophes** (`make_noapos_text.py`: held-out edited text, every contraction of a closed list typed without its apostrophe, 1,054 contractions in 869 test units; the false-positive side
is the "apostrophe inserted" column of R19.8):

| group | n | restored: old | restored: new (fix-up) | paired difference | changed to something else |
|---|---|---|---|---|---|
| all | 1054 | 83.4 [81.1, 85.7] | 85.2 [83.1, 87.4] | +1.8 pp [+0.5, +3.2] | 0.0 / 0.0 |
| conv | 477 | 87.4 [84.4, 90.6] | 89.3 [86.4, 92.2] | +1.9 pp [+0.2, +3.6] | 0.0 |
| formal † | 199 | 80.9 [75.3, 87.8] | 79.9 [74.3, 85.6] | -1.0 pp [-7.4, +1.8] | 0.0 |
| unseen | 378 | 79.6 [75.6, 83.2] | 82.8 [79.1, 86.2] | +3.2 pp [+1.3, +5.3] | 0.0 |
| `n't` forms (don't, can't ...) | 369 | 99.7 [99.3, 100.0] | 99.7 [99.3, 100.0] | +0.0 pp | 0.0 |
| `I'm` | 167 | 100.0 [97.8, 100.0] | 99.4 [98.1, 100.0] | -0.6 pp [-1.9, +0.0] | 0.0 |
| `'ve` | 64 | 100.0 [94.3, 100.0] | 100.0 [94.3, 100.0] | +0.0 pp | 0.0 |
| `'ll` (I'll, he'll, we'll ...) | 78 | 79.5 [69.0, 88.5] | 76.9 [67.1, 86.1] | -2.6 pp [-11.6, +6.7] | 0.0 |
| `'d` (I'd, we'd, she'd ...) | 38 | 13.2 [2.6, 26.8] | 65.8 [50.0, 80.6] | +52.6 pp [+35.9, +70.3] | 0.0 |
| `'re` (we're, you're ...) | 50 | 76.0 [63.3, 87.8] | 76.0 [63.3, 87.8] | +0.0 pp | 0.0 |
| `'s` (it's, that's, let's ...) | 288 | 60.8 [55.3, 66.9] | 61.5 [55.9, 67.1] | +0.7 pp [-2.0, +2.7] | 0.0 |
| the stem is an ordinary word (its, ill, cant, id, wont, lets, were, well) | 287 | 41.8 [35.7, 48.4] | 47.7 [42.2, 53.6] | +5.9 pp [+1.2, +10.3] | 0.0 |
| the stem is not a word (dont, im, thats ...) | 767 | 99.0 [98.2, 99.6] | 99.2 [98.6, 99.7] | +0.3 pp [-0.3, +0.8] | 0.0 |

Nothing is changed to something other than the gold contraction (Wilson upper bound 0.4 %). Before the fix-up the same table read 92.2 [90.6, 93.7] overall, `'s` 85.8 % and ordinary-word stems 73.5 %; the difference is the `its` rule (R19.13): this file types every
contraction without its apostrophe, which is exactly the writer for whom a sentence-initial `Its` is a slip, while the false-"apostrophe inserted" rates (R19.8) are measured on text typed as written. What is left is by design:
`were`/`we're`, `well`/`we'll` and `hell`/`he'll` are never rewritten, `its` is restored only after fourteen words (`maybe`, `say`, `no`, `course`, `fact` ...), `id` and `lets` after their trigger lists. Of 17 contraction look-alike rows in
the curated set all 17 now stay as written (76.5 to 100 % [81.6, 100.0]; 16 of 17 before the fix-up, the failure being the sentence-initial possessive "Its roof is red", which became "It's roof is red").

**Capitalisation.** Lower-case pronoun I 91.8 to 99.8 %: the old engine capitalised the lone `i` but not `i'm`, `i'll` mid-sentence. Proper nouns 9.7 to 23.8 % [19.7, 29.2] (fix-up; 22.3 before it: words followed by a comma are capitalised now); the recall ceiling is the long tail (given names and places
nobody has seen three times), not a threshold: recall plateaued near a quarter however the mining thresholds were set. Sentence starts are unchanged (95.1 %); acronyms 7.8 to 10.0 % (n = 140, interval [4.4, 19.2]).
The cost is **false capitals, 0.3 to 0.4 %** [0.3, 0.6] (paired +0.1 pp [+0.01, +0.12], significant, DEV the same). The first version of this paragraph counted the table's entries standing in lower case in the middle of a sentence (71 times, 55 under the old table)
against 563 times capitalised (246 before); those counts were for the table before the fix-up pruned it and were not recomputed. The extra false capitals are mostly SMS authors writing `tv`, `boston`, `ipad` in lower case on purpose
(the chat initialisms `lol`, `omg`, `thx` left the table in the fix-up, so they are no longer among them). Curated casing entities 75.4 to 95.1 %
(58 of 61; the three misses are `liam`, `atm`, `vpn`), traps (`will`, `mark`, `apple`, `may`) 14 of 14, text-speak 21 of 21 (20 of 21 before the fix-up: `thx` became `THX`).

**Guard rails** (unit-tested in `AutocorrectTest`, `ContractionPolicyTest`, `NativeTypingEngineTest`; most are not measurable by this benchmark, which types ordinary text in ordinary fields):

| guard | where | status |
|---|---|---|
| password, incognito, never-learn fields | `onWordFinalised` returns before any correction | unchanged, tested |
| code apps (terminal, IDE) | `codeField` gate, new | new, tested |
| e-mail, web-address and search-filter fields | `rawTextField` gate (`HorizKeebService.isRawTextInputType` -> `onFieldStart(..., rawText)`) | new in the fix-up, tested |
| never-correct list, also for apostrophe fixes | `Autocorrect.isProtected` | extended (the old contraction table ignored it), tested |
| a fix the user reverted | session list + learner; undo on backspace | unchanged, tested for apostrophe fixes |
| URLs, e-mail, `@`, `#`, numbers, paths, hyphenated parts | `WordCtx.joined`, for the typo path AND (fix-up) the casing table, Microslop and `i'm` | new, tested through the real view and engine (`BoardCorrectionPathTest`); no spelling change in 261 URL / number / handle chunks (old: 3.1 %), re-cased 0.77 % [0.00, 2.06] (old 1.53 %). Not covered: the first label before a dot, see R19.13 |
| names and acronyms | shape veto in `Autocorrect`, since the fix-up also for the exact maps' keys of fewer than four letters (`CNA`, `NAD`, `Nad`) | names 4.4 % to 0.0 % [0.0, 0.7], acronyms 25.0 % to 0.0 % [0.0, 8.8] changed |
| shape (Capitalised, ALL-CAPS) kept | `applyCorrection` | unchanged, tested |
| text-speak | never expanded, never re-cased (fix-up: the chat initialisms left the casing table); the 44 words of `chat_words_en.txt` (and the dictionary's own `lol`, `idk` ...) are not corrected; unlisted vowel-dropped forms can be | tested (the engine test fails if `thx` becomes `THX`); 21 of 21 curated rows |
| non-English text | second-language words are shielded when a second language is set; 121 loan words and foreign names are shielded (`loan_words_en.txt`, fix-up); otherwise unknown words must clear the typed-as-meant term | not measured by the corpora (they are English); probed by hand in R19.13: 4 of 96 held-out unknown loan words and names changed at balanced strength |

### R19.8 Full tables (TEST, old engine against new)

Synthetic typos, "so " + one word. Per slice, edit distance and whether the typed form is a word.

| | group | n | corrected: old | corrected: new | wrong word: old | wrong word: new |
|---|---|---|---|---|---|---|
| 1 % | all | 2000 | 35.9 [33.8, 37.9] | 56.0 [53.7, 58.2] | 17.5 [15.8, 19.1] | 1.2 [0.8, 1.7] |
| | conv | 702 | 34.8 [31.0, 38.3] | 55.1 [51.3, 58.7] | 17.8 [15.1, 20.6] | 1.4 [0.6, 2.4] |
| | formal † | 812 | 35.6 [32.7, 38.6] | 56.3 [52.5, 60.4] | 18.3 [16.2, 20.8] | 0.9 [0.3, 1.4] |
| | unseen | 486 | 37.9 [33.7, 42.1] | 56.8 [52.7, 61.2] | 15.6 [12.6, 18.8] | 1.6 [0.6, 3.0] |
| | typed form not a word | 1567 | 45.1 [43.0, 47.4] | 70.9 [68.5, 73.2] | 22.0 [20.0, 23.9] | 0.8 [0.4, 1.3] |
| | typed form is a real word | 433 | 2.3 [1.1, 3.9] | 2.1 [0.8, 3.7] | 1.4 [0.4, 2.6] | 2.8 [1.4, 4.3] |
| 3 % | all | 2000 | 30.8 [28.6, 32.8] | 50.7 [48.7, 52.9] | 17.2 [15.5, 18.7] | 1.6 [1.1, 2.2] |
| | conv | 692 | 28.5 [25.4, 31.8] | 49.3 [45.7, 53.0] | 17.5 [14.5, 20.4] | 1.6 [0.7, 2.5] |
| | formal † | 859 | 32.4 [28.6, 35.8] | 52.0 [49.2, 55.7] | 17.5 [15.0, 19.9] | 1.6 [0.9, 2.5] |
| | unseen | 449 | 31.4 [27.3, 35.5] | 50.6 [45.6, 54.9] | 16.0 [12.6, 19.7] | 1.6 [0.5, 2.7] |
| | typed form not a word | 1568 | 38.8 [36.1, 41.2] | 64.3 [62.0, 66.6] | 21.6 [19.5, 23.6] | 1.1 [0.7, 1.6] |
| | typed form is a real word | 432 | 1.9 [0.7, 3.3] | 1.6 [0.5, 2.9] | 1.2 [0.2, 2.3] | 3.5 [1.6, 5.3] |
| 6 % | all | 2000 | 32.0 [29.8, 34.2] | 51.0 [48.8, 53.0] | 15.8 [14.1, 17.4] | 2.0 [1.4, 2.6] |
| | conv | 676 | 33.3 [30.0, 37.0] | 49.1 [45.4, 52.6] | 15.7 [13.0, 18.4] | 2.4 [1.3, 3.6] |
| | formal † | 834 | 31.8 [28.0, 35.4] | 53.7 [50.9, 57.1] | 16.2 [13.6, 18.5] | 1.7 [0.9, 2.5] |
| | unseen | 490 | 30.8 [26.6, 35.0] | 49.0 [44.8, 53.4] | 15.1 [12.1, 18.4] | 2.0 [0.8, 3.4] |
| | typed form not a word | 1566 | 40.4 [37.7, 43.3] | 64.7 [62.3, 67.0] | 19.5 [17.7, 21.5] | 1.3 [0.8, 1.9] |
| | typed form is a real word | 434 | 1.8 [0.7, 3.3] | 1.6 [0.5, 2.9] | 2.1 [0.8, 3.5] | 4.4 [2.6, 6.6] |

The real-word row's wrong-word rate went UP (1.2 to 3.5 % at 3 %; 46 of 1,299 real-word typos over the three files, 48 before the fix-up pruned the casing table). The channel does not touch a dictionary word; these are the capitalisation table and the
contraction rules acting on a word that happens to be a typo of another (counts below from before the fix-up): about 40 are names or acronyms typed in lower case (`ben` for `been` becomes `Ben`, `tim` for `time` becomes `Tim`, `ar` for `are` becomes `AR`, `ave`, `ai`, `eta`, `kong`)
and 9 are contractions (`ill` for `will`, `id` for `did`, `youd` for `your`, `wasnt`, `hows`). It is the other face of the proper-noun gain (R19.7), and the reason a real-word typo is "changed to a wrong word" more often than before.

Real public misspellings and curated misspellings:

| group | n | corrected: old | corrected: new | wrong word: old | wrong word: new |
|---|---|---|---|---|---|
| all (88 % Birkbeck) | 2500 | 3.7 [3.0, 4.5] | 19.4 [17.9, 21.0] | 22.9 [21.3, 24.6] | 4.1 [3.4, 5.0] |
| edit distance 1 | 967 | 7.9 [6.3, 9.7] | 46.2 [43.1, 49.4] | 27.0 [24.3, 29.9] | 2.2 [1.4, 3.3] |
| edit distance 2 | 565 | 2.7 [1.6, 4.3] | 6.5 [4.8, 8.9] | 20.2 [17.1, 23.7] | 5.0 [3.5, 7.1] |
| edit distance 3+ | 968 | 0.1 [0.0, 0.6] | 0.0 [0.0, 0.4] | 20.5 [18.0, 23.1] | 5.6 [4.3, 7.2] |
| Wikipedia list (adult slips) | 255 | 8.2 [5.4, 12.3] | 56.9 [50.7, 62.8] | 17.6 [13.5, 22.8] | 0.8 [0.2, 2.8] |
| Birkbeck (children's errors) | 2211 | 3.1 [2.4, 3.9] | 15.1 [13.6, 16.6] | 23.3 [21.6, 25.1] | 4.4 [3.6, 5.3] |
| 90 curated common misspellings | 90 | 16.7 [10.4, 25.7] | 65.6 [55.3, 74.6] | 17.8 [11.2, 26.9] | 0.0 [0.0, 4.1] |

Of the 31 curated misspellings still not fixed, 13 are words the dictionary itself contains (its tail holds `calender`, `comming`, `grammer`, `remeber`, `suprise`, `truely` ...): a dictionary word is never edit-corrected, by the guard
rail that stops `come` becoming `cone`. The other 18 are phonetic or multi-letter slips (`restaraunt`, `curiousity`, `tyrany`, `desparate`, `excersize`) that are past the balanced budget or too ambiguous. A tail-of-dictionary rule was tried (R19.10) and did not help.

Running text with typos in it (`make_noisy_text.py`: held-out edited text, every word of three letters or more corrupted at 3 % per character, typed whole; 2,928 typos in 1,600 units):

| group | n | corrected: old | corrected: new (fix-up) | paired difference | wrong word: old | wrong word: new |
|---|---|---|---|---|---|---|
| all | 2928 | 30.5 [28.6, 32.5] | 49.7 [47.9, 51.8] | +19.2 pp [+17.3, +21.1] | 15.6 [14.3, 17.0] | 1.1 [0.7, 1.4] |
| conv | 1371 | 30.4 [28.1, 32.9] | 50.0 [47.4, 52.5] | +19.5 pp [+16.9, +22.2] | 15.8 [13.9, 17.7] | 1.1 [0.6, 1.7] |
| formal † | 869 | 28.4 [25.4, 33.1] | 48.1 [45.5, 51.8] | +19.7 pp [+15.6, +22.3] | 15.2 [13.1, 18.1] | 0.8 [0.3, 1.4] |
| unseen | 688 | 33.3 [30.1, 36.7] | 51.3 [47.6, 54.7] | +18.0 pp [+14.2, +21.8] | 15.7 [13.2, 18.2] | 1.5 [0.6, 2.4] |
| edit distance 1 | 2763 | 31.9 [29.7, 34.0] | 51.0 [49.2, 52.9] | +19.1 pp [+16.9, +21.0] | 15.1 [14.0, 16.4] | 0.7 [0.4, 1.0] |
| edit distance 2 | 161 | 6.8 [3.4, 10.5] | 29.2 [22.0, 37.6] | +22.4 pp [+14.8, +30.1] | 23.6 [17.4, 30.1] | 7.5 [3.8, 11.7] |

The context (previous word, a second typo next to the first, a sentence start) costs about 1 point of fix rate against the isolated words (50.7 to 49.7; 3 points, 47.7, before the fix-up: a typo in a word followed by a comma was never fixed) and nothing in the wrong-word rate. The correct words around those typos:
spelling changed 0.37 [0.27, 0.47] to 0.07 [0.03, 0.13] %.

False positives, correct words typed as written (28,930 word events):

| group | n | spelling changed: old | spelling changed: new (fix-up) | apostrophe inserted: old | apostrophe inserted: new (fix-up) |
|---|---|---|---|---|---|
| all | 28930 | 0.38 [0.30, 0.47] | 0.09 [0.05, 0.15] | 0.20 [0.13, 0.29] | 0.19 [0.13, 0.27] |
| conv | 13057 | 0.54 [0.39, 0.72] | 0.15 [0.07, 0.26] | 0.28 [0.17, 0.39] | 0.26 [0.17, 0.38] |
| formal † | 9280 | 0.32 [0.21, 0.45] | 0.04 [0.01, 0.10] | 0.01 [0.00, 0.04] | 0.01 [0.00, 0.04] |
| unseen | 6593 | 0.12 [0.05, 0.22] | 0.03 [0.00, 0.08] | 0.32 [0.15, 0.51] | 0.32 [0.15, 0.51] |
| dictionary words, top 5,000 | 23973 | 0.00 [0.00, 0.02] | 0.00 [0.00, 0.02] | 0.20 [0.14, 0.28] | 0.20 [0.14, 0.28] |
| dictionary words, rarer | 2619 | 0.00 [0.00, 0.15] | 0.00 [0.00, 0.15] | 0.38 [0.14, 0.68] | 0.31 [0.11, 0.55] |
| unknown lower-case (slang, rare words, typos in the source) | 1487 | 4.51 [3.48, 5.67] | 1.75 [0.99, 2.71] | 0.00 [0.00, 0.26] | 0.00 [0.00, 0.26] |
| names (capitalised, unknown) | 550 | 4.36 [2.25, 6.43] | 0.00 [0.00, 0.69] | 0.00 [0.00, 0.69] | 0.00 [0.00, 0.69] |
| ALL-CAPS acronyms | 40 | 25.00 [11.11, 44.12] | 0.00 [0.00, 8.76] | 0.00 [0.00, 8.76] | 0.00 [0.00, 8.76] |
| URL / number / handle chunks | 261 | 3.07 [0.37, 7.12] | 0.00 [0.00, 1.45] | 0.00 [0.00, 1.45] | 0.00 [0.00, 1.45] |

The "apostrophe inserted" column (a correct plain word that gets an apostrophe) is 0.20 for the old engine and 0.19 % [0.13, 0.27] now (paired -0.01 pp [-0.03, +0.01]); it was 0.26 % [0.19, 0.35] before the fix-up, whose paired change is -0.07 pp [-0.10, -0.04]. On edited text (formal) it is 0.01 % for both; in the conversational slice it is
SMS and chat text where the author wrote `dont` or `thats` without the apostrophe, i.e. mostly restorations the writer would want (the listing of the extra insertions on DEV, before the fix-up, was `Its`, `Thats`, `Dont`, `dont`, `cant`; `Its` is gone). Hyphenated words and code tokens
are covered by the URL / number / handle row (0 of 261) and by the joined-token tests, not by a separate slice; non-English words are not measured (R19.7).

Whole texts typed exactly as written, left unchanged: 89.5 [88.0, 91.3] to 92.2 [90.9, 93.6] % (conv 88.3 to 91.3, formal 88.8 to 92.7 †, unseen 92.5 to 93.5); 91.1 before the fix-up.

Curated sets (test halves; small, read them as checklists): contractions restored 35 of 35 (100 %) as before; look-alikes left alone 13 of 17 to 17 of 17 (76.5 to 100 % [81.6, 100.0]; 16 of 17 before the fix-up); lone `i` / `I'm` 14 of 16 to 16 of 16;
casing entities 46 of 61 to 58 of 61; casing traps 14 of 14 as before; text-speak 20 of 21 to 21 of 21 (the `thx` to `THX` casing is gone).

DEV, for the record (same engine, same code, now the fix-up; the baseline is the re-run baseline engine). The DEV split is the one that was looked at while building, so these are not independent of the choices, but they show the TEST numbers are not a lucky draw:

| row | old | new |
|---|---|---|
| typos 1 % corrected / wrong | 35.8 [33.6, 37.9] / 14.6 [13.0, 16.1] | 55.6 [53.4, 57.7] / 1.1 [0.6, 1.5] |
| typos 3 % corrected / wrong | 32.4 [30.5, 34.4] / 16.2 [14.7, 17.9] | 54.0 [51.7, 56.7] / 1.7 [1.2, 2.3] |
| typos 6 % corrected / wrong | 33.6 [31.6, 35.5] / 16.4 [14.9, 17.9] | 51.8 [49.7, 54.0] / 1.8 [1.1, 2.4] |
| real misspellings corrected / wrong | 3.4 [2.7, 4.1] / 21.8 [20.3, 23.5] | 19.5 [18.0, 21.1] / 3.6 [3.0, 4.4] |
| FP, spelling changed | 0.30 [0.22, 0.40] | 0.09 [0.05, 0.14] |
| missing apostrophes restored | 83.8 [81.3, 86.3] | 86.9 [84.4, 89.4] (93.2 before the fix-up) |
| running text typos corrected / wrong | 31.7 [30.1, 33.5] / 16.0 [14.7, 17.3] | 51.7 [49.3, 54.3] / 1.0 [0.6, 1.4] |
| pronoun I / proper nouns / false capitals | 95.1 / 7.1 / 0.4 | 99.8 / 23.9 / 0.5 |

### R19.9 Budgets

| | before | after | budget | |
|---|---|---|---|---|
| letter key p95 (JVM) | 1.04 ms (frozen run), 1.09 ms and 1.13 ms (re-runs) | 1.16 ms; fix-up 1.07 ms | <= 1.5x | 1.12x / 1.07x; fix-up 1.03x / 0.95x |
| word-boundary key p95 (JVM) | 0.060 ms, 0.061 ms, 0.066 ms | 0.068 ms; fix-up 0.071 ms | <= 1.5x | 1.14x / 1.12x; fix-up 1.18x / 1.08x |
| word-boundary key p99 (JVM) | 3.06 ms, 3.97 ms, 4.09 ms | 0.127 ms; fix-up 0.140 ms | | the old tail was the dictionary scan on unknown words |
| assets | 1,172,055 bytes | 1,191,483 bytes (+19,428: `casing_en.txt` +17,196, `typo_map_en.txt` 1,539, `chat_words_en.txt` 693); fix-up 1,192,423 (+20,368: `casing_en.txt` +16,476, plus `loan_words_en.txt` 1,660) | +1 MB | +20 KB |
| retained heap of the loaded tables (JVM) | 23.3 MB | 23.9 MB; fix-up 23.9 MB | +6 MB | +0.6 MB |

Latency is desktop-JVM wall time on a machine shared with other jobs (section 12): the same code measured 0.0656 to 0.0682 ms and 1.05 to 1.16 ms across three runs, and the cold-load figures varied from 149 to 243 ms warm, so read the ratios as
"no worse than about 15 %", not as a speed-up. The noisy-channel scan visits a trie of about 2,200 nodes per unknown word with a pruned row per node (the corrector alone: p50 0.5 ms, p95 0.9 ms, p99 1 to 2 ms per unknown-word query on this machine; most words never reach it).

### R19.10 What did NOT help, and what is still wrong

Tried on the TRAIN-derived sets at a fixed false-positive rate and dropped, so nobody repeats them:

* **A looser threshold everywhere.** It buys fixes at a price the calibration table (R19.5) shows plainly: +5.8 points (52.6 to 58.4 %) for 1.7 times the false positives (0.12 to 0.20 %). It is an operating point, not an improvement, and is what the aggressive strength is for.
* **A plausibility term for the typed word** (letter n-gram probability of the typed string, to tell "looks like a rare English word" from "looks like a slip"). The first sign was wrong and hurt; with the sign fixed the gain was negligible.
* **A penalty for vowel-less tokens** (`knw`, `frm`, `shld`: text-speak skeletons). It removes some false positives but at matched false-positive rate the fix rate fell (49.8 against 50.5 %); the text-speak shield stays the chat-word list.
* **Treating the dictionary's tail as misspellings** (the dictionary holds `adress`, `begining` ...): it did not improve the fix rate at a fixed false-positive rate.
* **A bigram check for words that are in the dictionary** (real-word typos) and four further terms in the posterior (previous word unknown, sentence start, a sharper prior, a name-likeness cost): none improved the fix rate at a fixed false-positive rate.
* **A higher vowel-confusion cost.** +0.7 points on the synthetic typos, -2.2 on the real misspellings (children's phonetic errors are vowel confusions); rejected, since the synthetic noise model is invented. A lower omission cost (2.5 instead of 3.2) was kept:
  omissions +6 points, other classes within one, DEV and real misspellings agree.
* **One-at-a-time sweeps of every other number** (substitution, swap, extra-key, first-letter, prior shape, budget, short-word terms, clear-cut parameters) around the defaults at a matched false-positive rate: all within noise or worse
  once the omission cost was lowered. The defaults sit at a local optimum of the TRAIN-derived sets.

Still wrong or unmeasured:

* **Real-word typos** (22 % of the typo sets: `from` typed as `form`) are fixed 1.8 % of the time and changed to a wrong word 3.7 % (not by the channel: by the casing table and the contraction rules, R19.8). They need a language model of the previous words, which is the other round's n-gram work; the hook (`followersOf`) is in.
* **Adjacent-key substitutions** remain 8 points below the old engine on non-word typos (R19.4); **omissions** are fixed 47 % of the time because `tme` could be `time`, `the` or `me`.
* **Dictionary-tail misspellings** (`calender`, `comming`, `grammer`) are protected by the dictionary-membership guard and not corrected. A cleaned dictionary would fix them; that is a data task.
* **Proper nouns** reach 22 %: the long tail of names is not in a 25 KB table. A bigger table is a licence question and a size question; the mined list is words that are capitalised nearly every time they occur in permissive-licence text.
* **`its`, `id`, `lets`** are restored after trigger words only (`its`: fourteen words, 61 % of the `'s` family restored), `were`, `well` and `hell` never. Before the fix-up the possessive "Its roof" at a sentence start became "It's"; the price of not doing that is the 7-point drop of R19.13.
* **British spellings** such as `hypnotise` can be "corrected" to the US form when the dictionary lacks them; seen once in the TRAIN-derived false positives.
* **The typo map cannot be measured here**: it is disjoint from every list the benchmark scores, on purpose. Its 66 entries are checked by unit tests only.
* **Non-English text and code** are not part of the corpora; they are protected by shields and unit tests, not by a measurement.
* **`ContractionRules`** (`NativeSuggest.kt`) is dead code now: nothing calls it. It was left for the owner of that file to delete.

### R19.11 Tests: what changed and why

* `AutocorrectTest` (rewritten around `fixFor`): the `bestCorrection` and `multiAdjFix` tests were removed with their code (the weighted search subsumes both; a three-slip word such as `qttqched` is now past every budget on purpose);
  `pxozle` -> `people` became `wethar` -> `weather` for the balanced/aggressive contrast (two non-adjacent substitutions cost 10 nats, more than the aggressive budget); `waving` -> `saving` is now corrected at balanced; the `TYPO` table test pins 31
  entries and no apostrophe forms and no `thnx`; the aggressive thin-fixture row for `cone` now offers `c'mon` (6.5 nats, no rival, after the omission cost went to 2.5). New: channel ranking, the bigram hook, shape / joined / elongation / protected /
  `extraTypos`, `WordCtx.parse`, ALL-CAPS contractions, the clear-cut-slip bar. What is still pinned unchanged: the strength settings, the typo map beating everything but the shields, the dictionary-membership guard, the never-correct list,
  the session list, the second-language shield, `applyDict`, `editDistCap`, `isAdjSub`, `wordRank`, `fatFingerFix`, the CSV helpers.
* `NativeTypingEngineTest`: "id is deliberately left uncorrected" was replaced (`id` is `I'd` at a sentence start and stays a noun after "user"); new: the never-correct list blocks an apostrophe fix, reverting one teaches it, `ill` / `lets` / `its` by
  context, shape kept, a mid-sentence typo fixed but a capitalised name not, handles and numbers untouched, elongation, text-speak, the typo-map asset, `i'm` capitalisation with either apostrophe, mined names, **code fields left alone**.
* `ContractionPolicyTest` (new): the three stem kinds, the `ill` inversion, ALL-CAPS, `i'm` capitalisation, asset sanity. `ContractionRulesTest` is untouched (the old object still compiles).
* `PredictionBenchmarkTest`: two new tasks (`noisy_typos`, `noapos_restore`) and tables, the asset sizes of the new files. Python: `tests/test_round19.py` (generators, miner selection rules, baseline scorer); 81 tests in all.

* The review fix-up changed or added tests too; which old pins moved and why is listed in R19.13.

### R19.12 Reproduce

```sh
python3 scripts/prediction_bench/make_noisy_text.py  --sets $BENCH_CACHE/derived/sets --split test      # and --split dev
python3 scripts/prediction_bench/make_noapos_text.py --sets $BENCH_CACHE/derived/sets --split test      # and --split dev
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionBenchmarkTest -Dbench=1 -Dbench.data=$BENCH_CACHE/derived/sets -Dbench.split=test
python3 scripts/prediction_bench/compare_to_baseline.py clackpad/app/build/prediction-bench/metrics.json
python3 scripts/prediction_bench/ac_breakdown.py --new clackpad/app/build/prediction-bench/per_item.jsonl.gz \
    --old scripts/prediction_bench/baseline_current_items.jsonl.gz --sets $BENCH_CACHE/derived/sets --split test      # R19.4
python3 scripts/prediction_bench/ac_baselines.py --cache $BENCH_CACHE --split test                                    # R19.6 (needs symspellpy)
# tuning loop on the TRAIN-derived sets (make_tuning_sets.py), about 20 s per run, no Android build:
BENCH_CACHE=$BENCH_CACHE scripts/prediction_bench/lab/run_lab.sh grid -Dmatch=0.12 "-Dgrid=thetaBalanced=0.8,0.9"
```

For the paired columns of R19.13, run `PredictionBenchmarkTest` on both engines with `-Dbench.out=<dir>` (it writes `metrics.json` and `per_item.jsonl.gz`) and pass `compare_to_baseline.py <new metrics.json> --baseline <old metrics.json> --new-items <new per_item.jsonl.gz> --baseline-items <old per_item.jsonl.gz>`.
The frozen engine's rows for the two round-19 tasks come from a copy of a `809a0e3` checkout with the harness files (`PredictionBench*.kt`, the smoke resources, the `bench.*` forwarding in `app/build.gradle.kts`) copied over it.

The noisy-text and no-apostrophe files are not committed (derived from the corpora, like the other typo files); `PredictionBenchmarkTest` skips those two tasks when the file is absent, so the committed excerpts and the CI smoke still run. The baseline numbers of the two new tasks
come from running the frozen engine `809a0e3` with this harness (the file `baseline_current*.json` predates the tasks and was not regenerated).

### R19.13 Review fix-up (adversarial review of `c6cde0a`)

A reviewer replayed typed text through the production view and engine and found three major and six minor problems. The majors and the cheap minors are fixed in the commits after `c6cde0a`; this section says what changed, what it cost and what was
left. "Before" is `c6cde0a` run again on the same files (deterministic: its TEST rows equal R19.1 to R19.8 as first written to the last digit), "after" is the fix-up; TEST unless stated. How it was read: R19.3.

#### What was wrong, and what was done

| finding | change | pinned by |
|---|---|---|
| **major**: the casing table, Microslop and lower-case `i'm` ignored `WordCtx.joined`, so `#sarah`, `@mike_k`, `mike@work.com`, `/home/john/docs`, `u/mike`, `john2024`, `t.co/abc` were re-cased; e-mail and URL fields were not gated at all | `onWordFinalised` parses the context for all three paths and skips a glued token; `onFieldStart(..., rawText)` (set by `HorizKeebService.isRawTextInputType` for e-mail, web e-mail, URI and filter input types) leaves a field exactly as typed, like a code app; `*` (markdown bold) no longer glues (`*i'm sorry*` flipped a DEV item) | `NativeTypingEngineTest` (glued tokens, raw field, `i'm` glued), `BoardCorrectionPathTest` (13 token shapes through the real view), `HorizKeebServiceAdaptiveInputModeTest`, `AutocorrectTest.parseMarksTokens...` |
| **major**: a word followed by a comma was never corrected, re-cased or given its apostrophe: the board adds a space after the comma before it reports the word, so the field ended ", " and `applyCorrection` dropped the fix | the engine takes ", " as the breaker when the field ends that way (`WordCtx.parse` and `applyCorrection` see the pair); chip revert and backspace revert know the pair (`tailAfter`) | `BoardCorrectionPathTest` (`hi sarah,how are you` -> `Hi Sarah, how are you`, `no i dont,but ok`, revert from the chip and from backspace), `NativeTypingEngineTest` (field states with the auto-space), `AutocorrectTest.parseSeesThrough...` |
| **major**: `ill` after `I'm`, `you're`, `isn't`, `not` ... became `I'll` ("I'm ill" -> "I'm I'll") | the previous word may be a contracted or apostrophe-less "be" (`i'm`, `im`, `you're`, `youre`, `she's`, `isnt` ...), `not`, `really`, `still`, `pretty`, `bit`, `taken`, `stay` ...; "so" is the adjective only when a form of "be" or a linking verb stands before it (new `WordCtx.prev2`: "she was so ill", "I'm so ill"); "text me so ill know" stays `I'll` (TRAIN: "so I'll" 38, "so ill" 1) | `ContractionPolicyTest` (two new tests), `NativeTypingEngineTest`, `AutocorrectTest.parseReadsTheTwoWordsBefore...` |
| minor: ordinary words capitalised from the mined table (`victor`, `dame`, `grande`, `mesa`, `cole`, `sigma`, `soundproofing` ...), junk entries (`scr`, `hfs`, `matic`, `slm`, `huf`, `bhk` ...) | hand review of the 747 mined entries: 50 removed (ordinary nouns and verbs, SEO and corpus artefacts); names that are also surnames or places (`lee`, `ross`, `cooper`, `eden`) stay | `NativeTypingEngineTest`, `ContractionPolicyTest.the shipped assets...` |
| minor: trigger-word misfires (`hell yeah`, `Wed 5pm`, `Shed some light`, `if its owner`, `when its wings`, `I think its leg`) | `hell` is never rewritten; `shed`, `wed` not at a sentence start; `its` only after `maybe`, `say`, `no`, `sometimes`, `today`, `course`, `fact`, `yeah`, `case`, `guess`, `afraid`, `oh`, `actually`, `hey` (>= 93 % in the TRAIN counts and not a word that can open a noun phrase), not at a sentence start. Why: below | `ContractionPolicyTest`, `NativeTypingEngineTest` |
| minor: exact typo-map hits bypassed the name / ALL-CAPS shield (`so CNA said` -> `CAN`, `Nad said hi` -> `And`) and Settings over-claimed | a map key of fewer than four letters is not applied to an ALL-CAPS or mid-sentence capitalised word (longer ones, `RECIEVE`, still are); the Settings text now says "Names, acronyms, web addresses, e-mail addresses and valid words are left alone." | `AutocorrectTest`, `NativeTypingEngineTest` |
| minor: text-speak force-capitalised (`thx` -> `THX`, `lol` -> `LOL`, `brb`, `ttyl`, `np`, `tbh`, `imo`, `wtf`, `omg`) | those ten chat initialisms left `casing_en.txt` (`asap`, `fyi`, `btw`, `eta`, `rsvp` stay: they are written in capitals outside chat too); the engine test no longer accepts a case change | `NativeTypingEngineTest.text-speak...` (fails if `thx` becomes `THX`), curated text-speak 21 of 21 |
| minor: loan words and foreign names turned into English (`paneer` -> `pander`, `bon appetit` -> `appetite`, `jaxon` -> `jason`, `jupyter` -> `jupiter`) | `loan_words_en.txt`, 121 words, shielded like the chat words; filtered against the dictionary and against every public misspelling list and curated misspelling the benchmark scores. Only a list: see below | `NativeTypingEngineTest`, asset test |
| minor: tests could not fail on the paths that mattered (no auto-space after a comma, `joined` only tested in `fixFor`, the text-speak test accepted `THX`) | `BoardCorrectionPathTest` drives the production `NativeKeyboardView` and `NativeTypingEngine` key by key; the engine tests hold the board's real field state. Mutation check: with the comma tail, the glued-token flag, the raw-field gate and the short-key veto each disabled, 12 of the new tests fail | |

#### What it cost and gained (TEST, paired, fix-up against `c6cde0a`)

| row | before | after | paired difference |
|---|---|---|---|
| missing apostrophes restored, all | 92.2 [90.6, 93.7] | 85.2 [83.1, 87.4] | **-7.0 pp [-8.6, -5.5]** |
| ... the `'s` family (it's, that's, let's) | 85.8 | 61.5 | **-24.3 pp [-29.9, -19.8]** |
| ... `'ll` / `'d` | 79.5 / 71.1 | 76.9 / 65.8 | -2.6 pp [-6.1, +0.0] / -5.3 pp [-13.2, +0.0] |
| correct words that get an apostrophe | 0.26 [0.19, 0.35] | 0.19 [0.13, 0.27] | -0.07 pp [-0.10, -0.04] |
| correct words re-cased | 0.20 | 0.16 | -0.05 pp [-0.08, -0.02] |
| correct words changed to another spelling | 0.09 [0.05, 0.14] | 0.09 [0.05, 0.15] | +0.00 pp [+0.00, +0.01] |
| running-text typos corrected (3 %, 2,928 typos) | 47.7 [45.6, 49.8] | 49.7 [47.9, 51.8] | +2.0 pp [+1.3, +2.7] |
| ... changed to a wrong word | 1.06 | 1.09 | +0.03 pp [+0.00, +0.11] |
| proper nouns capitalised | 22.3 | 23.8 | +1.5 pp [+0.5, +2.6] |
| false capitals | 0.44 | 0.41 | -0.03 pp [-0.05, -0.01] |
| texts typed exactly that come out unchanged | 91.1 | 92.2 | +1.1 pp [+0.7, +1.6] |
| curated look-alikes left alone / text-speak kept | 16 of 17 / 20 of 21 | 17 of 17 / 21 of 21 | |
| isolated typos, real misspellings, pronoun I, sentence starts, all KSR rows | | | identical (+0.00 pp), except the 1 % real-word row, 3.2 to 2.8 % wrong |

DEV agrees: restored 93.2 to 86.9 % (paired -6.5 pp [-8.5, -4.6]), running-text typos +2.0 pp [+1.4, +2.6], proper nouns +2.4 pp [+0.7, +4.0], exact texts +0.7 pp [+0.2, +1.1], apostrophe false positives -0.04 pp [-0.07, -0.02].
Against the frozen baseline the engine is still ahead on every row of R19.1 (restored +1.8 pp [+0.5, +3.2], no longer +8.8), and the budgets of R19.9 hold.

**Why `its` lost recall, and why that is the right trade.** The trigger lists came from counts in edited text, where the apostrophe was written. A keyboard sees the token after the writer left it out, and a possessive `its` is always typed without one, so
P(contraction | typed `its`, previous word) is lower than the edited-text share: a writer who drops the apostrophe from half of their `it's` turns a 95 % share into about 90 %, from a fifth of them into 80 %. The reviewer found the same in TEST text:
4 of 15 sentence-initial `Its` rewrites were possessives ("Its spelling caused ...", "Its answer ..."). The cost of a wrong rewrite is a visible mistake plus a reverted fix that then blocks the word for good; the cost of a missed one is an apostrophe the writer
left out. The brief asked for conservatism with `its`. The 7-point drop is a file in which every contraction is typed without its apostrophe: of the 74 restorations it loses, 70 are `its`. `hell` (he said hell yeah, I think hell is hot) has no trigger left for the same reason.

**Loan words and foreign names (probe, not a benchmark).** Of 123 words of my own list that the dictionary lacks, the balanced channel changed 18 before the shield (`paneer`, `arepa`, `jaxon`, `appetit`, `jupyter`, `schon` ...) and 1 after (`mude`, left out on purpose: a plausible typo of `mute`).
The shield is a list, so it protects those words and no others: on a second list of 96 unlisted loan words and names (Dutch, Polish, Irish, Persian, Japanese, Turkish ...) the balanced channel changes 4 (4.2 %: `kacper`, `lieke`, `parisa`, `thijs`) and the aggressive strength 13. The benchmark has no
such slice (its corpora are English); adding one needs a licence-clean multilingual name list and is not done.

**Tests changed on purpose.** `all-caps typed word stays all-caps` (`TEH` -> `THE` became `RECIEVE` -> `RECEIVE`) and `AutocorrectTest.anAllCapsWordIsAnAcronym...` (the pin `fixFor("teh", ALL_CAPS) == "the"` became `recieve` -> `receive`): a three-letter shouted key is an acronym more often than a slip.
`lets and its follow the same context rule` (`i think its` -> `it's` became unchanged; `maybe its` is the new positive), `lets its hell id shed wed follow their own trigger lists` (rewritten for the new lists), `text-speak is neither expanded nor corrected` (exact equality, ten more words),
`the shipped assets parse...` (loan words, removed entries). `WordCtx` gained `prev2`; `parseMarksTokensThatAreNotWords` no longer has `*`. The sentence-initial possessive stays "Its roof".

#### Not done, and where the review is only partly right

* **Adjacent-key substitutions** are still below the old engine on non-word typos (R19.4). Round 22 (R22.3) took the gap apart instead of tuning it: 4.8 % of the synthetic slips are between keys that are not neighbours on the shipped boards (the generator draws a staggered phone layout, the boards are aligned grids with a split bottom row / a split landscape layout), 19 % are on the first letter (real typing: about 7 %), and every parameter that buys the class back at a fixed false-positive rate pays for it in omissions, swaps or extra keys. A widened adjacency table gained +1.6 pp on the class but lost 0.5 pp on omissions (interval excluding zero), which the rule does not allow, and it fits the generator's layout, not the keys. Nothing was changed.
* **The first label before a dot.** `sarah.jones@company.com` (typed in a prose field) becomes `Sarah.jones@company.com`, and `microsoft.com` still becomes `Microslop.com`: at the moment the dot closes the word the engine cannot tell "I saw sarah." from "sarah.jones@". E-mail and URL fields are
  covered by the input-type gate and everything after the first token by `joined`. An undo on the next keystroke or a deferred fix were considered and rejected as too invasive for the view's commit path.
* **"she was so ill"** is fixed through `prev2`, but `so ill` after any other word is `I'll` on purpose (38 to 1 in the TRAIN counts); the reviewer's cases with a "be" before the "so" are covered, "text me so ill" is not an adjective.
* **`lee` and `ross`** (the reviewer's "false capitals") are names more often than not (`the Ross Ice Shelf` is correct); they stay. `cooper`, `eden`, `sierra` likewise. The table remains a 747-entry mined list reviewed by hand once; some ordinary words will still slip through.
* **The WebView keyboard** (`native_keyboard=false`, still selectable) keeps the old JavaScript autocorrect. Round 22 (R22.4) audited it against this list: `ill` and `lets` no longer rewrite without context (the two stems that turned "I feel ill" and "she lets the dog out" into contractions) and `thnx` is no longer expanded, pinned by `tests/contraction-context.test.js`; the noisy channel, `its` / `id` / `shed` / `wed`, the casing table and the field gating (code, e-mail, URL, filter) are native-only on purpose.
* **Replays that type a space after a comma** (`hi sarah, how are you`) produce two spaces: the board has already added one. That is the replay, not the keyboard, and is unchanged from the baseline.

## Round 22 results — the typing and prediction loose ends

Item D of round 22 took the "not done" lists of the round-19 reports (R19.8, R19.10, R19.13). Five small typing items were fixed with tests and renders;
the four known prediction misses were then worked one at a time with this benchmark as the guard, under the rule: **a change ships only if the DEV and
TEST numbers of its target group improve, the false-positive rate on correctly typed words does not rise by more than 0.01 pp, and no group gets worse
by more than its interval; otherwise it is reverted and written up as tried and rejected.** All four were measured; one (the WebView port) shipped
because it is outside what this benchmark can see, the other three were reverted. The engine numbers are therefore **identical to the last digit** before
and after (R22.2). Engine commits: baseline `ee9937b` (head of `claude/dict-landing-langs-btfix`), shipped `1b4ebc3`, review fix-up on top of `19903b0` (R22.1 lists what it changed).

- [R22.1 The five typing items](#r221-the-five-typing-items)
- [R22.2 Before and after](#r222-before-and-after)
- [R22.3 The prediction misses, one at a time](#r223-the-prediction-misses-one-at-a-time)
- [R22.4 The WebView keyboard](#r224-the-webview-keyboard)
- [R22.5 What was not verified](#r225-what-was-not-verified)
- [R22.6 Reproducing it](#r226-reproducing-it)

### R22.1 The five typing items

| item | what was found on this head | change | pinned by |
|---|---|---|---|
| (1) `im` -> `I'm` "not applied where the field asks for no capitals" | In a plain field with no cap flag `im` already gave `so I’m` (the contraction rules never read the field's request). Two fields did not get it. (a) The form typed WITH its apostrophe: the board splits a word at the apostrophe it types (long press, symbols layer), so `i'm` reaches the engine as `i` then `m`; where the field asked for no capitals the lone `i` is left as typed (a capitalisation) and nothing ever looked at the suffix. (b) **The launcher "Search apps" box of the recording**: `TYPE_TEXT_FLAG_NO_SUGGESTIONS`, no cap flag. It is a never-learn field, and `onWordFinalised` returned at once for every never-learn field, so `im`, `i'm`, `ill` and `dont` all stayed as typed there, on both boards. The first version of this fix only did (a) and left (b) "by contract"; the review showed (b) was the one field the report could be about. | (a) the suffix (`m`, `ll`, `ve`, `d`) is read as the token it closes (`NativeTypingEngine.loneIBeforeApostrophe`), the field's request not asked. (b) a field that is never-learn ONLY because of the no-suggestions flag (not a password, not incognito, not an app the user marked never-learn: `HorizKeebService.isNoSuggestionsOnlyField`, passed as `onFieldStart(noSuggestionsOnly = true)`) runs the contraction rules alone: `Autocorrect.contractionFor` (the same shields as `fixFor`, no typo map, no noisy channel), no casing table, no Microslop, nothing observed by the vernacular learner. A typo, a slip, `usa`, a name are left as typed there; password and incognito fields and a never-learn app still get nothing. The Auto-capitalise switch no longer holds `i'm` back (it never held `im` back): a contraction fix is not a capitalisation, the switch keeps the lone `i` and the sentence capital. Glued tokens (`@i'm`, `bi'm`), the never-correct list, code and address fields still stop it | `NativeTypingEngineTest` (11 round-22 tests, 2 round-19 ones changed), `AutocorrectTest` (2), `HorizKeebServiceFieldStartTest` (3 new tests: 18 cases on both boards, and password / incognito / never-learn-app scenarios; the contraction test extended); **mutation checked**: switching the exemption off fails 2 of the engine tests |
| (2) portrait `populateInputView` seeding untested | `onStartInputView` seeds the board through one of two paths: the reuse branch (`nv.onFieldStart`, the only one the existing tests reached) or, when the board is rebuilt (a number field swaps the QWERTY board for the numeric keypad and back), `activateNativeKeyboard()` with its own `onFieldStart(realFieldBefore(), fieldCapsRequest(...))` | tests only: number field -> text field of every type, with the text before the caret and a caps lock | 3 tests; **mutation checked**: seeding `FieldCaps.DEFAULT` on that path fails all three |
| (3) glide and `CAP_CHARACTERS` | a glided word got its first letter capital only (`Hello`) where the keys type `HELLO`; the completions of the strip stayed mixed case (`Hel, Hello, Help`) and a tapped one committed `Hello ` after the keys typed `HEL` | `FieldCaps.glideCase` / `capitalisesEveryLetter`; the alternatives row shows and types the same (`GlideAlternatives.allCaps`). A caps LOCK now gives all capitals too: the boards call a new `onGlide(..., capsOn, capsLocked)` overload whose default hands on to the old five-argument form, so the test fakes of 14 classes did not change. The completions are cased the same way (`NativeTypingEngine.candidates(allCaps)`, the typed-word entry of the strip, the AI next-word entry; `typesAllCaps()` on both boards: lock, or a `CAP_CHARACTERS` field with the switch on) | `FieldCapsTest` (2), `NativeTypingEngineTest` (5), `HorizKeebServiceFieldStartTest` (3 tests on both boards: glide under the lock, CAP_CHARACTERS completions and a tapped one, the lock's completions and the plain field) |
| (4) `FEATURES.md` | the "Correction & prediction" block still described the pre-round-19 engine in six lines | rewritten to the behaviour, without benchmark numbers (strengths, context apostrophes, what is left alone, field-driven capitals, which switch owns what, the n-gram model, the WebView split). The first rewrite said the acronym table and Microslop "follow" Auto-capitalise: they do not, they have their own switches (`fix_casing`, `microslop`) | |
| (5) primary chip ink | `StripChipMath.colors` already used `AccentInk.onAccent`, whose floor is the 3:1 of an icon; a chip label is small text (4.5:1). Violet kept white at 3.27:1 | `AccentInk.onAccentSmallText`: white, else near-black `#0B0B10`, else black; the pressed fill never goes below 4.5:1 for a dark ink (`StripChipMath.pressedFill`), the ink never flips under a finger. The "noted" chip (the as-typed word the user kept) is a faint green tint under a label of the same hue: any more tint under a finger (the old 0x5C) took its label under 4.5:1, so its fill moves only 0x38 -> 0x40 and **the press is an outline** in the label's ink (`StripChipMath.pressRing`, 2 du, 3:1 or better against the board on both tones); every other style darkens, tints or lightens by far more. The primary chip's ink and pressed fill are kept per accent (`StripChipMath`), not searched for on every draw, and `onAccentSmallText` allocates nothing | `StripChipContrastTest` (12): every preset, pressed or not, light and dark board, the whole RGB cube, the quiet chips on both board tones, a press is visible for every style, the ring's contrast, the per-accent memo |

Primary chip, white against near-black on each accent preset (the label on the accent fill):

| preset | white (before) | near-black (after) |
|---|---|---|
| violet `#8E7BFF` | 3.27 | **6.01** (the only preset whose ink changed) |
| blue `#5AA0FF` | 2.66 | 7.39 (was already near-black, 3:1 rule) |
| green `#36C58F` | 2.20 | 8.92 (same) |
| pink `#FF7AB6` | 2.41 | 8.14 (same) |
| amber `#FFA43D` | 1.98 | 9.94 (same) |

Renders (phone density, 405 dp xxhdpi and 288 dpi, portrait on a dark and a light board and landscape): `app/build/device-parity/r22d_strip_accent_{before,after}_*.png`, one contact sheet per board, a row per preset and a column per state (as typed / fixed pair, Complete, glide alternatives, phone chip, typed word). Looked at one by one; the violet row is the only one that changes. The PRESSED states are in `r22d_strip_pressed_*.png` (fix, as typed, noted, noted pressed, Complete, glide pick; a row per preset), written by `DeviceParityStripPressedRenderTest` and its landscape twin.

### R22.2 Before and after

`PredictionBenchmarkTest`, DEV and TEST, run on the baseline and on the shipped head. **All 4,076 DEV cells and all 4,053 TEST cells of `metrics.json` are equal** (the paired comparison of every row is +0.00 pp [+0.00, +0.00]). The five typing changes act on
paths the harness does not reach (a typed apostrophe in a field that asked for no capitals, a no-suggestions field, a glide in a `CAP_CHARACTERS` field or under the caps lock, the casing of a completion in those, a rebuilt portrait board, the colour of a chip); the harness types into a sentence-capitals field with the board's own lone-`i` fix running. **Re-run on the review fix-up head** (the no-suggestions exemption, `Autocorrect.contractionFor` factored out of `fixFor`, the Auto-capitalise switch no longer gating `i'm`, the casing of completions): DEV and TEST `metrics.json` again equal to the baseline in every quality cell; only wall time, the engine label and the cost block (latency, heap, cold load: this machine runs other builds) differ. The rows below are the target groups of this round and the guards (percent):

| row | DEV before | DEV after | TEST before | TEST after |
|---|---|---|---|---|
| next word at a sentence start, top-1 | 13.04 | 13.04 | 13.98 | 13.98 |
| next word at a sentence start, top-3 | 22.35 | 22.35 | 21.34 | 21.34 |
| next word at a sentence start, top-8 | 32.26 | 32.26 | 31.09 | 31.09 |
| ... conv | 22.75 | 22.75 | 20.27 | 20.27 |
| ... unseen (dialogue corpora) | 20.62 | 20.62 | 26.32 | 26.32 |
| ... formal | 23.74 | 23.74 | 15.93 | 15.93 |
| prefix, 1 letter, nothing before it, top-3 | 29.89 | 29.89 | 29.09 | 29.09 |
| prefix, 2 letters, nothing before it, top-3 | 50.77 | 50.77 | 49.75 | 49.75 |
| prefix, 3 letters, nothing before it, top-3 | 72.38 | 72.38 | 71.34 | 71.34 |
| next word top-3, all | 30.55 | 30.55 | 30.20 | 30.20 |
| prefix, 1 letter, 1 previous word, top-3 | 54.40 | 54.40 | 54.34 | 54.34 |
| prefix, 2 letters, 1 previous word, top-3 | 68.63 | 68.63 | 68.35 | 68.35 |
| typos 1%: corrected to gold | 56.00 | 56.00 | 56.10 | 56.10 |
| typos 3%: corrected to gold | 54.10 | 54.10 | 50.65 | 50.65 |
| typos 6%: corrected to gold | 51.75 | 51.75 | 51.00 | 51.00 |
| typos 3%, not a word: corrected | 69.92 | 69.92 | 64.16 | 64.16 |
| typos 3%: changed to a WRONG word | 1.70 | 1.70 | 1.60 | 1.60 |
| noisy running text 3%: corrected | 51.98 | 51.98 | 50.34 | 50.34 |
| noisy running text 3%: wrong word | 1.06 | 1.06 | 1.09 | 1.09 |
| real misspellings, ed 1: corrected | 50.50 | 50.50 | 46.23 | 46.23 |
| curated misspellings: corrected | 62.00 | 62.00 | 65.56 | 65.56 |
| **FALSE POSITIVE: spelling changed** | 0.09 | 0.09 | 0.10 | 0.10 |
| FALSE POSITIVE: apostrophe inserted | 0.14 | 0.14 | 0.19 | 0.19 |
| FALSE POSITIVE: re-cased | 0.16 | 0.16 | 0.16 | 0.16 |
| texts typed exactly: unchanged | 92.08 | 92.08 | 92.17 | 92.17 |
| missing apostrophes restored | 86.90 | 86.90 | 85.20 | 85.20 |
| capitalisation: pronoun I | 99.82 | 99.82 | 99.84 | 99.84 |
| capitalisation: sentence starts | 96.07 | 96.07 | 95.17 | 95.17 |
| KSR strict, all | 41.28 | 41.28 | 40.71 | 40.71 |
| hand-written phrases KSR | 46.73 | 46.73 | 46.73 | 46.73 |
| top-1000 phrases KSR | 54.14 | 54.14 | 54.14 | 54.14 |

(Bold: the false-positive row the rule guards. The "nothing before it" prefix rows score every item with its context cut to an empty field, see R22.3.)

### R22.3 The prediction misses, one at a time

Each change was built or prototyped, run on DEV (TEST only to confirm a DEV result that looked promising, never to choose), and compared with `scripts/prediction_bench/r22_compare.py` (paired, document-level bootstrap). The n-gram asset was not retuned and no new `ngram_en.bin` was built: none of the four needed one.

**1. Chat openers at a sentence start. Tried, rejected.** At a sentence start `Hey`, `Hi`, `Ok`, `Thanks` rank far down (R19.8): the model is trained on prose and assistant prompts. The candidate: 29 chat openers written down BEFORE anything was measured (`hey hi hello thanks thank ok okay yes yeah yep no nope sorry sure please hmm oh well great cool wow haha lol awesome nice congrats good sounds happy`),
each scoring `+12` units (one nat) better, and entering the candidate pool, when the context is exactly the sentence-start token; no other context touched, nothing in the asset changed. Built in `NgramModel.kt` and mirrored in `ngram_runtime.py` (the Kotlin and Python lists agreed on the group below to the last digit).

| | sentence-start items (the natural population: the first word of a sentence) | the rest, at an empty field |
|---|---|---|
| next word, empty prefix, top-1/3/5/8 | unchanged at +6 and +12; a bigger bonus loses: +18 top-5 27.1 -> 24.1, +24 top-3 22.3 -> 17.4, +36 top-1 13.0 -> 0.4 | |
| 1 letter typed, top-3 (DEV, Python reference) | 46.6 -> 48.1 (+22 / -12 of 697; message start only: 21 / 8, sign test p = 0.024; conv 4 / 2, unseen 17 / 3, formal 0 / 3) | 27.8 -> 26.8 (+13 / -74 of 5,703) |
| TEST, message start only | 15 / 5 (p = 0.041; conv 6 / 0, unseen 9 / 1, formal 0 / 4) | |

The Kotlin benchmark, DEV, paired against the baseline, the guard group "1 letter, nothing before it" (every item scored with its context cut to an empty field, 6,400 of them): **-0.80 pp [-1.19, -0.34]** (conv -0.47 [-0.85, -0.06], formal -1.56 [-2.07, -0.61], unseen -0.69 [-1.57, +0.19]), 2 letters -0.36 [-0.62, -0.06], 3 letters +0.08 [-0.14, +0.32]; the next-word rows +0.00; KSR all -0.01, hand-written phrases +0.24 [-0.07, +0.57]; false positives +0.00.
**Why it was reverted:** a prior strong enough to help the first word of a message (about 10 % of the items, +1.4 pp, p about 0.1 over all sentence starts) costs the other 90 % of what is typed into an empty field (a search query, a name, any word) 1 pp, and a guard group got worse by more than its interval. The gain is in the dialogue corpora (the unseen slice: DailyDialog and EmpatheticDialogues open with `Hello` and `Hi`), not in SMS, OASST or HH-RLHF (conv 4 vs 2 items). R19.8 was right not to build it.

**2. `how a` -> `are`, and the mis-correction of a valid first word. Measured, no defect found.** `about` outranks `are` after `how` because the corpora say so, and they disagree with each other (lines containing "how are" / "how about", TRAIN): SMS 30 / 6, OASST 50 / 44, HH-RLHF 47 / **133**, C4 40 / 56, Tatoeba 100 / 70, Gutenberg 54 / 8. In the benchmark's own held-out text the word after `how` is `do` (13 of 53 on DEV, 12 of 70 on TEST), `to`, `can`, `much`, `many`; `are` is 2 of 53 and 2 of 70, `about` 0 and 2. Putting `are` first would be an override with no item that rewards it. The "mis-correction of a valid first word" is not a corrector defect either: of the 22 real-word typos the balanced corrector changes to another word in the TRAIN-derived typo files (1, 3 and 6 %;
lab, `-Dverbose=1 -Dwrongreal=1`), 21 are the apostrophe stems typed as the slip of a real word (`im` for `him`, `ill` for `will`, `ive` for `give`, `id` for `did`, `youd` for `your`, `itll` for `till`, `wasnt` for `want`): `im` and `ill` ARE contractions, the two readings cannot be told apart from the word alone, and the rules put the contraction first on purpose (R19.2). Nothing changed.

**3. The adjacent-key substitution gap. Diagnosed; every change tried, rejected.** The class is 74.8 % (non-word, DEV) against 82.4 % for the old engine (R19.4). What the TRAIN-derived 1, 3 and 6 % files say (4,737 non-word single adjacent-key slips, balanced strength; the lab reproduces the benchmark's numbers):

| slips | n | fixed |
|---|---|---|
| between keys the engine's table calls neighbours, not the first letter | 3,771 | 80.8 % |
| ... on the first letter | 737 | 50.3 % |
| between keys the table does NOT call neighbours, not the first letter | 194 | 41.2 % |
| ... on the first letter | 35 | 0 % |

Two things stand out. **(a) The generator and the boards use different layouts.** `typos.py` draws the slip from a staggered phone QWERTY (nearer key likelier); the shipped portrait board is an aligned grid (a, q and z share a column) whose bottom row is split by the spacebar (`z x c v` ... `b n m`), the landscape board is two blocks; the engine's `DEFAULT_KEY_ADJ` is the portrait board's table (row 3 measured from the real key rectangles). 4.8 % of the synthetic slips are between keys that are neighbours only in the generator's layout (`n`/`h`, `m`/`j`, `b`/`v`, `d`/`z`, `c`/`g`, `h`/`v`, `g`/`b`: 16 ordered pairs) and are fixed 0 to 41 % of the time. **(b) 19 % of the class is on the first letter** (uniform positions; real typing is nearer 7 %), where the first-letter surcharge `pen0 = 1.5` puts a fix out of reach 50 % of the time; `pen0` was fitted on these sets.

What was tried (lab, TRAIN-derived sets, the unchanged false-positive rate of 0.119 % held fixed by re-fitting `kOov`; the numbers are fix rate / wrong-word rate, percent):

| variant | sub_adj | transpose | omit | insert_adj | multi | 3 % file, all |
|---|---|---|---|---|---|---|
| shipped | 74.0 | 74.4 | 48.0 | 74.7 | 31.2 | 52.9 |
| first-letter surcharge of a neighbour-key substitution alone 1.0 (others 1.5) | 73.5 | 73.0 | 46.7 | 72.3 | 29.0 | 51.9 |
| ... 0.75 | 73.8 | 73.0 | 46.8 | 73.7 | 31.5 | 52.3 |
| ... 0.5 | 74.2 | 73.0 | 47.4 | 73.6 | 34.3 | 52.7 |
| ... 0.0 | **76.3** | 72.5 | 45.5 | 72.0 | 35.0 | 52.7 |
| adjacency table widened by the generator's 16 pairs | **75.7** | 74.1 | 47.1 | 74.6 | 32.0 | **53.4** |

The surcharge is a transfer between classes (+2.3 on the one, -2.5 on omissions, -2.2 on extra keys, nothing on the whole file): the "local optimum" of R19.10 holds. The widened table is the only variant that gains: on the real benchmark, DEV, paired against the baseline, non-word adjacent-key slips 74.8 -> 76.4 (**+1.6 pp [+0.8, +2.5]**), all non-word typos +0.5 [+0.2, +0.9], noisy running text +0.55 [+0.17, +0.95], false positives +0.00, wrong word -0.10 [-0.34, +0.10]; omissions -0.5 [-1.1, -0.1], swaps -0.3 [-0.9, 0.0]. **It fails the DEV rule on its own terms:** omissions -0.5 pp [-1.1, -0.1] is a regression whose interval excludes zero (and swaps -0.3 [-0.9, 0.0] touches it), and "no group gets worse by more than its interval" does not allow that; TEST was not run, as a DEV failure ends the candidate. Independently of the rule, the change is wrong for a second reason: every pair it adds is two or more columns apart on the shipped boards (the engine would price a slip between `c` and `g` like one between `c` and `d`), so what it buys is a better match to the generator's layout, not to the keys a thumb can mis-hit; the benchmark cannot tell the two apart, and it would make the real portrait board slightly worse. Not built, because nothing here can validate a better one: per-board adjacency (portrait grid, landscape split; the engine hands one table to both today, so `t`/`y` and `g`/`h`, across the landscape split, count as neighbours there) and a generator that draws from the board's layout. Changing the generator invalidates the frozen baselines, so that is a separate piece of work, not a judgement over this result.
Of the slips that remain unfixed in the class, most sit at a posterior of 0.5 to 0.9 with a rival within a few nats (`afe` -> `are` 0.87 against `age`, `sorty` -> `sorry` 0.78 against `sort`, `jey` -> `hey` 0.36); `hwllo` -> `hello` is fixed (0.86, one clear-cut slip). The calibration of R19.5 says a fix at those posteriors is right about 70 to 90 % of the time: a different operating point, which is what the aggressive strength is for.

**4. The WebView keyboard path.** Ported where a node test can pin it (R22.4).

Tried and rejected, in one place (so nobody repeats them):

| variant | result |
|---|---|
| chat-opener prior at a sentence start (29 words, +12 units, in the pool) | R22.3.1: first letter at an empty field -0.80 pp [-1.19, -0.34] on DEV; +1.4 pp on the sentence starts it was meant for (p about 0.1); next word unchanged |
| the same at +18 / +24 / +36 | the next-word list loses its function words: top-5 27.1 -> 24.1, top-3 22.3 -> 17.4, top-1 13.0 -> 0.4 |
| `are` before `about` after `how` | no item rewards it: `are` follows `how` in 2 of 53 DEV and 2 of 70 TEST targets, the corpora split from 5:1 for to 1:3 against |
| first-letter surcharge for a neighbour-key substitution alone (1.0, 0.75, 0.5, 0.0) | the class moves +2.3 at 0.0 and omissions / extra keys lose as much; the whole file does not move |
| widening `DEFAULT_KEY_ADJ` by the 16 pairs of the generator's layout | DEV +1.6 pp [+0.8, +2.5] on the class, FP +0.00, but omissions -0.5 [-1.1, -0.1]: fails the rule (a regression outside its interval); and it fits the generator's layout, not the board |
| a prior-dominance rule for the clear-cut bar (a winner whose rival is 2+ nats behind in TOTAL cost) | not run: the posterior already contains the gap (`p` is calibrated to 3 points, R19.5), so it only moves the operating point |

### R22.4 The WebView keyboard

`native_keyboard=false` is still selectable and runs `keyboard.html`'s own JavaScript corrector. Audited against the native rules: its context-free typo map rewrote `ill` to `I’ll` and `lets` to `let’s` wherever they stood ("I feel ill", "she lets the dog out", "I'm ill" -> "I'm I'll") and expanded the text-speak `thnx`. **Ported** (`ContractionPolicy.fixFor`'s rules for exactly those two stems, plus the removal of `thnx`): `ill` is the contraction unless the word before it announces the adjective (a form of "be", also contracted, a linking verb, a degree word, an -ly adverb, a determiner; "so" only after a form of "be"), `lets` only at a sentence start and after `so`, `now`, `but`, `ok`, `on`; with no context to read (`correctionFor(w)`) both stay as typed. The context comes from `typedBuffer`. Pinned by `tests/contraction-context.test.js` (8 tests; two mutants killed: always-rewrite for `ill`, always-rewrite for `lets`; the 101 node tests pass).
**Native-only on purpose**: the noisy channel (the JavaScript corrector still takes the most frequent word within one edit when it looks like a slip), `its` / `id` / `shed` / `wed` and `were` / `well` / `hell`, the casing table and Microslop, the `i'm` capital, the glided word's casing, the no-correction gate for code apps and e-mail / web-address / filter fields, and the 4.5:1 chip ink (the WebView draws its own chips in CSS). The WebView is a fallback; none of these can be pinned by the headless node harness without a bridge, and its false-positive rate was not measured (the benchmark drives the native engine only).

### R22.5 What was not verified

- **No device.** Every render is Robolectric's software canvas at 405 dp xxhdpi / 288 dpi; the chip colours and ink are measured exactly, but real glyph rendering, haptics and the IME's real `EditorInfo` flow are not. The typing tests drive real taps through the real service on both boards.
- **Which field the `im` report was about** was not established from the recording itself (it is not in the repository); the repository's own tests name the launcher "Search apps" box as `TYPE_TEXT_FLAG_NO_SUGGESTIONS`, so both that box and the typed-apostrophe form are fixed (R22.1). Whether Android's `NO_SUGGESTIONS` contract is stretched by restoring an apostrophe there is a product reading: the flag is read as "no word suggestions", and a contraction is spelling, not a suggestion; the exemption is one flag (`onFieldStart(noSuggestionsOnly)`) if the owner reads it the other way.
- **The pressed state of the chips** is covered by arithmetic (`StripChipContrastTest`) and by the contact sheets `r22d_strip_pressed_*.png` (Robolectric's software canvas, a press set the way `onStripDown` sets it, not a finger on glass).
- **The per-frame cost of the chip paint** was not profiled; it was removed by construction (no allocation in `onAccentSmallText`, the ink and pressed fill kept per accent), not measured.
- **On the light boards** the ordinary candidates sit on the case's fade and the far ones are dimmed by the magnifier's opacity falloff (`they`, `them`, `that`, `this` in the contact sheet): not measured, not changed.
- **The generator's layout** (R22.3.3) is a finding, not a fix: the owner should decide whether the benchmark's noise model follows the boards.

### R22.6 Reproducing it

```sh
# baseline and shipped head, DEV and TEST (about 100 s each; data as in section 2)
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionBenchmarkTest -Dbench=1 -Dbench.data=$BENCH_CACHE/derived/sets \
    -Dbench.split=dev -Dbench.out=/tmp/r22/base_dev -Dbench.commit=ee9937b
python3 scripts/prediction_bench/r22_compare.py /tmp/r22/base_dev /tmp/r22/final_dev --set openers   # or --set autocorrect, --md
# the autocorrect lab (about 20 s, no Android build)
BENCH_CACHE=$BENCH_CACHE scripts/prediction_bench/lab/run_lab.sh grid -Dmatch=0.119                       # TRAIN-derived sets, FP held fixed
BENCH_CACHE=$BENCH_CACHE scripts/prediction_bench/lab/run_lab.sh grid -Dmisses=sub_adj -Dmisscap=1000     # the missed slips with their candidates
BENCH_CACHE=$BENCH_CACHE scripts/prediction_bench/lab/run_lab.sh grid -Dadj=union -Dmatch=0.119           # the widened adjacency table
BENCH_CACHE=$BENCH_CACHE scripts/prediction_bench/lab/run_lab.sh probe -Dwords="hwllo,sorty,afe"
# the WebView rules
node scripts/extract_logic.mjs && node --test tests/*.test.js
# the typing tests, the contrast test, the renders
./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.StripChipContrastTest --tests xyz.mdhv.clackpad.HorizKeebServiceFieldStartTest \
    --tests xyz.mdhv.clackpad.NativeTypingEngineTest --tests xyz.mdhv.clackpad.FieldCapsTest
./gradlew :app:testDebugUnitTest --tests 'xyz.mdhv.clackpad.DeviceParityStripAccent*' --tests 'xyz.mdhv.clackpad.DeviceParityStripPressed*' -Dskinparity=1
```

## Appendix A: full output of the frozen test run

Pasted verbatim from `scripts/prediction_bench/baseline_current.json`'s companion `metrics.md` (test split, engine
`809a0e3586`). The corresponding dev-split output is in `baseline_current_dev.json`.

mode `full`, split `test`, 161.483357 s wall. Values are percentages with a 95% interval in brackets: a document-level bootstrap (KSR: of sum(saved)/sum(plain)), or a Wilson interval for 0/1 metrics at 0% / 100% and for sets where every item is its own document. † = fewer than 30 effective documents (Kish), so the bootstrap interval is too narrow. n is items.

### Next word (empty prefix, natural context of up to 3 previous words)

| group | n | top-1 | top-3 | top-5 | top-8 | MRR@8 | top-3 exact case |
|---|---|---|---|---|---|---|---|
| all | 9600 | 5.4% [5.0, 5.9] | 11.6% [11.0, 12.2] | 14.9% [14.2, 15.5] | 18.4% [17.7, 19.2] | 9.2% [8.8, 9.7] | 10.8% [10.2, 11.4] |
| conv | 4800 | 5.2% [4.6, 5.9] | 11.4% [10.6, 12.3] | 14.8% [13.8, 15.8] | 18.3% [17.2, 19.5] | 9.1% [8.4, 9.8] | 10.6% [9.8, 11.5] |
| formal | 2400 | 5.2% [4.4, 6.1] † | 12.2% [11.0, 13.4] † | 14.8% [13.4, 15.9] † | 18.8% [17.1, 20.0] † | 9.3% [8.3, 10.1] † | 11.3% [10.1, 12.4] † |
| unseen | 2400 | 6.0% [5.0, 7.0] | 11.3% [10.1, 12.6] | 15.2% [13.7, 16.6] | 18.3% [16.8, 19.8] | 9.6% [8.5, 10.6] | 10.8% [9.6, 12.1] |

### Next word by number of previous words (same targets, context truncated)

| group | n | top-1 | top-3 | top-5 | MRR@8 |
|---|---|---|---|---|---|
| sweep n=1 (all slices) | 7103 | 5.1% [4.6, 5.6] | 11.7% [10.9, 12.4] | 15.0% [14.2, 15.8] | 9.1% [8.6, 9.7] |
| sweep n=2 (all slices) | 7103 | 5.1% [4.6, 5.6] | 11.7% [10.9, 12.4] | 15.0% [14.2, 15.8] | 9.1% [8.6, 9.7] |
| sweep n=3 (all slices) | 7103 | 5.1% [4.6, 5.6] | 11.7% [10.9, 12.4] | 15.0% [14.2, 15.8] | 9.1% [8.6, 9.7] |

### Next word by target kind (all slices)

| group | n | top-1 | top-3 | MRR@8 |
|---|---|---|---|---|
| plain | 8699 | 5.9% [5.4, 6.4] | 12.6% [11.9, 13.2] | 10.0% [9.5, 10.6] |
| contraction | 247 | 0.0% [0.0, 1.5] | 0.0% [0.0, 1.5] | 0.0% [0.0, 1.5] |
| pronoun_I | 294 | 0.0% [0.0, 1.3] | 3.1% [1.1, 5.2] | 1.0% [0.4, 1.7] |
| cap_mid | 360 | 2.2% [0.8, 3.9] | 3.1% [1.4, 5.0] | 2.6% [1.2, 4.3] |
| sentence start | 1087 | 2.9% [1.7, 3.9] | 5.1% [3.5, 6.5] | 4.3% [3.1, 5.5] |
| not sentence start | 8513 | 5.7% [5.3, 6.3] | 12.4% [11.8, 13.1] | 9.9% [9.4, 10.4] |
| gold in dictionary | 8905 | 5.5% [5.0, 6.0] | 11.3% [10.6, 11.9] | 9.2% [8.6, 9.6] |
| gold NOT in dictionary | 695 | 4.2% [2.7, 5.8] | 15.4% [12.8, 18.1] | 10.2% [8.4, 12.0] |

### Prefix completion after 1 typed letter(s) (all slices; nprev = previous words known)

| group | n | top-1 | top-3 (engine list) | top-3 (visible strip, typed word first) | top-3 exact case |
|---|---|---|---|---|---|
| nprev=0 | 6400 | 20.0% [18.9, 21.1] | 37.9% [36.6, 39.1] | 30.7% [29.5, 31.9] | 37.7% [36.4, 38.9] |
| nprev=1 | 5856 | 20.7% [19.6, 21.7] | 38.6% [37.3, 39.7] | 31.6% [30.4, 32.8] | 38.4% [37.1, 39.5] |
| nprev=2 | 5306 | 20.7% [19.5, 21.9] | 38.3% [36.9, 39.5] | 31.3% [30.0, 32.5] | 38.1% [36.7, 39.3] |

### Prefix completion after 2 typed letter(s) (all slices; nprev = previous words known)

| group | n | top-1 | top-3 (engine list) | top-3 (visible strip, typed word first) | top-3 exact case |
|---|---|---|---|---|---|
| nprev=0 | 5226 | 32.9% [31.6, 34.1] | 53.7% [52.3, 55.1] | 44.9% [43.4, 46.2] | 53.4% [52.1, 54.8] |
| nprev=1 | 4784 | 32.5% [31.1, 33.9] | 53.6% [52.1, 55.1] | 44.6% [43.1, 46.3] | 53.3% [51.9, 54.8] |
| nprev=2 | 4325 | 31.9% [30.4, 33.2] | 52.9% [51.3, 54.4] | 43.8% [42.1, 45.2] | 52.5% [51.0, 54.1] |

### Prefix completion after 3 typed letter(s) (all slices; nprev = previous words known)

| group | n | top-1 | top-3 (engine list) | top-3 (visible strip, typed word first) | top-3 exact case |
|---|---|---|---|---|---|
| nprev=0 | 3733 | 48.5% [46.7, 50.1] | 71.0% [69.4, 72.6] | 63.3% [61.6, 64.9] | 70.7% [69.2, 72.3] |
| nprev=1 | 3467 | 48.5% [46.6, 50.5] | 70.9% [69.3, 72.5] | 63.3% [61.6, 64.9] | 70.6% [69.0, 72.2] |
| nprev=2 | 3152 | 47.7% [45.9, 49.8] | 70.5% [68.8, 72.4] | 62.8% [60.9, 64.6] | 70.2% [68.4, 72.0] |

### Prefix completion, top-3 by slice (1 letter, 1 previous word)

| group | n | top-3 | visible strip top-3 |
|---|---|---|---|
| all | 5856 | 38.6% [37.3, 39.7] | 31.6% [30.4, 32.8] |
| conv | 2896 | 38.1% [36.3, 39.9] | 31.0% [29.2, 32.5] |
| formal | 1488 | 36.3% [31.8, 38.5] † | 30.3% [26.7, 32.5] † |
| unseen | 1472 | 41.7% [39.3, 44.2] | 34.2% [31.7, 36.6] |

### Keystroke saving rate (3 visible suggestions)

Strict and lenient are run on the same units; the last column is the paired per-unit difference with its own interval.

| group | n units | KSR strict (exact case) | KSR lenient (case-insensitive) | lenient minus strict |
|---|---|---|---|---|
| all | 1200 | 30.3% [29.7, 30.9] | 30.7% [30.1, 31.4] | +0.4 pp [0.3, 0.6] |
| conv | 600 | 29.5% [28.6, 30.3] | 30.2% [29.4, 30.9] | +0.7 pp [0.5, 1.0] |
| formal | 300 | 30.5% [29.3, 32.6] † | 30.8% [29.6, 32.9] † | +0.3 pp [0.2, 0.4] |
| unseen | 300 | 31.5% [30.6, 32.3] | 31.7% [30.8, 32.5] | +0.2 pp [0.1, 0.3] |

### Typing with suggestions: behaviour per word

| group | n | suggestion taps per word | autocorrect undos per word | final text == gold | keys saved per word |
|---|---|---|---|---|---|
| all | 1200 | 0.82 [0.81, 0.82] | 0.01 [0.01, 0.02] | 98.3% [97.5, 99.0] | 1.53 [1.49, 1.57] |
| conv | 600 | 0.80 [0.78, 0.81] | 0.02 [0.01, 0.02] | 97.8% [96.6, 99.0] | 1.48 [1.43, 1.54] |
| formal | 300 | 0.84 [0.83, 0.85] † | 0.01 [0.00, 0.02] † | 100.0% [98.7, 100.0] | 1.64 [1.56, 1.80] † |
| unseen | 300 | 0.82 [0.81, 0.84] | 0.01 [0.00, 0.02] | 97.7% [95.7, 99.0] | 1.50 [1.44, 1.56] |

### Autocorrect on synthetic typos, per-char error rate 1%

| group | n | corrected to gold | left as typed | changed to wrong word | gold in visible strip |
|---|---|---|---|---|---|
| all | 2000 | 35.9% [33.8, 37.9] | 46.7% [44.5, 48.8] | 17.5% [15.8, 19.1] | 34.1% [32.0, 36.3] |
| conv | 702 | 34.8% [31.0, 38.3] | 47.4% [43.6, 51.3] | 17.8% [15.1, 20.6] | 34.8% [31.4, 38.1] |
| formal | 812 | 35.6% [32.7, 38.6] † | 46.1% [42.9, 49.3] † | 18.3% [16.2, 20.8] † | 33.0% [30.0, 36.6] † |
| unseen | 486 | 37.9% [33.7, 42.1] | 46.5% [41.7, 51.1] | 15.6% [12.6, 18.8] | 35.0% [31.0, 39.5] |
| ed:1 | 1959 | 36.1% [34.0, 38.2] | 46.6% [44.3, 48.8] | 17.3% [15.6, 19.0] | 34.8% [32.9, 36.9] |
| ed:2 | 41 | 22.0% [10.0, 35.7] | 51.2% [35.7, 66.7] | 26.8% [14.3, 41.9] | 0.0% [0.0, 8.6] |
| typed form is a real word | 433 | 2.3% [1.1, 3.9] | 96.3% [94.3, 97.9] | 1.4% [0.4, 2.6] | 16.9% [13.8, 20.4] |
| typed form not a word | 1567 | 45.1% [43.0, 47.4] | 32.9% [30.7, 35.3] | 22.0% [20.0, 23.9] | 38.9% [36.6, 41.3] |
| gold not in dictionary | 34 | 0.0% [0.0, 10.2] | 82.4% [71.0, 93.8] † | 17.6% [6.3, 29.0] † | 0.0% [0.0, 10.2] |

### Autocorrect on synthetic typos, per-char error rate 3%

| group | n | corrected to gold | left as typed | changed to wrong word | gold in visible strip |
|---|---|---|---|---|---|
| all | 2000 | 30.8% [28.6, 32.8] | 52.1% [49.7, 54.6] | 17.2% [15.5, 18.7] | 32.3% [29.6, 34.7] |
| conv | 692 | 28.5% [25.4, 31.8] | 54.0% [50.4, 58.0] | 17.5% [14.5, 20.4] | 30.3% [27.0, 33.7] |
| formal | 859 | 32.4% [28.6, 35.8] † | 50.2% [46.6, 54.6] † | 17.5% [15.0, 19.9] † | 33.3% [28.4, 37.2] † |
| unseen | 449 | 31.4% [27.3, 35.5] | 52.6% [47.7, 56.9] | 16.0% [12.6, 19.7] | 33.2% [28.7, 37.4] |
| ed:1 | 1861 | 32.5% [30.0, 34.8] | 50.5% [48.0, 53.0] | 17.0% [15.4, 18.6] | 34.6% [32.0, 37.2] |
| ed:2 | 135 | 8.1% [3.9, 13.4] | 73.3% [66.2, 80.9] | 18.5% [11.8, 24.7] | 0.7% [0.0, 2.4] |
| ed:3+ | 4 | 0.0% [0.0, 49.0] | 75.0% [30.1, 95.4] | 25.0% [4.6, 69.9] | 0.0% [0.0, 49.0] |
| typed form is a real word | 432 | 1.9% [0.7, 3.3] | 97.0% [95.1, 98.6] | 1.2% [0.2, 2.3] | 18.8% [14.4, 23.1] |
| typed form not a word | 1568 | 38.8% [36.1, 41.2] | 39.7% [37.3, 42.4] | 21.6% [19.5, 23.6] | 36.0% [33.2, 38.5] |
| gold not in dictionary | 50 | 0.0% [0.0, 7.1] | 76.0% [62.3, 87.8] | 24.0% [12.2, 37.7] | 0.0% [0.0, 7.1] |

### Autocorrect on synthetic typos, per-char error rate 6%

| group | n | corrected to gold | left as typed | changed to wrong word | gold in visible strip |
|---|---|---|---|---|---|
| all | 2000 | 32.1% [29.8, 34.2] | 52.2% [50.0, 54.4] | 15.8% [14.1, 17.4] | 30.5% [28.5, 32.4] |
| conv | 676 | 33.3% [30.0, 37.0] | 51.0% [47.3, 54.7] | 15.7% [13.0, 18.4] | 32.2% [28.8, 35.9] |
| formal | 834 | 31.8% [28.0, 35.4] † | 52.0% [48.9, 55.8] † | 16.2% [13.6, 18.5] † | 30.0% [26.8, 32.9] † |
| unseen | 490 | 30.8% [26.6, 35.0] | 54.1% [49.7, 58.5] | 15.1% [12.1, 18.4] | 29.0% [25.1, 32.9] |
| ed:1 | 1753 | 35.1% [32.9, 37.6] | 49.6% [47.3, 51.7] | 15.3% [13.7, 16.9] | 34.7% [32.7, 37.2] |
| ed:2 | 224 | 11.6% [7.6, 16.4] | 67.9% [62.0, 73.5] | 20.5% [14.9, 25.9] | 0.4% [0.0, 1.4] |
| ed:3+ | 23 | 0.0% [0.0, 14.3] | 100.0% [85.7, 100.0] | 0.0% [0.0, 14.3] | 0.0% [0.0, 14.3] |
| typed form is a real word | 434 | 1.8% [0.7, 3.3] | 96.1% [94.2, 97.9] | 2.1% [0.8, 3.5] | 15.9% [12.5, 19.4] |
| typed form not a word | 1566 | 40.4% [37.7, 43.3] | 40.0% [37.4, 42.3] | 19.5% [17.7, 21.5] | 34.5% [32.0, 37.1] |
| gold not in dictionary | 43 | 0.0% [0.0, 8.2] | 86.0% [74.4, 95.5] † | 14.0% [4.5, 25.6] † | 0.0% [0.0, 8.2] |

### Autocorrect on real public misspellings (eval-only lists)

| group | n | corrected to gold | left as typed | changed to wrong word | gold in visible strip |
|---|---|---|---|---|---|
| all | 2500 | 3.7% [3.0, 4.5] | 73.4% [71.6, 75.1] | 22.9% [21.3, 24.6] | 3.8% [3.2, 4.7] |
| wikipedia | 255 | 8.2% [5.4, 12.3] | 74.1% [68.4, 79.1] | 17.6% [13.5, 22.8] | 5.9% [3.6, 9.5] |
| birkbeck | 2211 | 3.1% [2.4, 3.9] | 73.6% [71.8, 75.4] | 23.3% [21.6, 25.1] | 3.5% [2.8, 4.4] |
| aspell | 34 | 8.8% [3.0, 23.0] | 52.9% [36.7, 68.5] | 38.2% [23.9, 55.0] | 8.8% [3.0, 23.0] |
| ed:1 | 967 | 7.9% [6.3, 9.7] | 65.1% [62.1, 68.1] | 27.0% [24.3, 29.9] | 9.1% [7.4, 11.1] |
| ed:2 | 565 | 2.7% [1.6, 4.3] | 77.2% [73.5, 80.4] | 20.2% [17.1, 23.7] | 0.9% [0.4, 2.1] |
| ed:3+ | 968 | 0.1% [0.0, 0.6] | 79.4% [76.8, 81.9] | 20.5% [18.0, 23.1] | 0.3% [0.1, 0.9] |
| typed form is a real word | 359 | 0.0% [0.0, 1.1] | 98.3% [96.4, 99.2] | 1.7% [0.8, 3.6] | 8.1% [5.7, 11.4] |

### Autocorrect on curated common misspellings

| group | n | corrected to gold | left as typed | changed to wrong word |
|---|---|---|---|---|
| all | 90 | 16.7% [10.4, 25.7] | 65.6% [55.3, 74.6] | 17.8% [11.2, 26.9] |

### FALSE POSITIVES: correct words typed as written (spelling changes), by word type

| group | n | spelling changed | apostrophe inserted | re-cased |
|---|---|---|---|---|
| all | 28930 | 0.4% [0.3, 0.5] | 0.2% [0.1, 0.3] | 0.5% [0.4, 0.6] |
| conv | 13057 | 0.5% [0.4, 0.7] | 0.3% [0.2, 0.4] | 0.5% [0.4, 0.7] |
| formal | 9280 | 0.3% [0.2, 0.4] † | 0.0% [0.0, 0.0] † | 0.4% [0.3, 0.7] † |
| unseen | 6593 | 0.1% [0.0, 0.2] | 0.3% [0.2, 0.5] | 0.4% [0.2, 0.6] |
| dict_top5k | 23973 | 0.00% [0.00, 0.02] | 0.2% [0.1, 0.3] | 0.4% [0.3, 0.5] |
| dict_rare | 2619 | 0.0% [0.0, 0.1] | 0.4% [0.1, 0.7] | 0.9% [0.5, 1.4] |
| oov_lower | 1487 | 4.5% [3.5, 5.7] | 0.0% [0.0, 0.3] | 0.0% [0.0, 0.3] |
| oov_name | 550 | 4.4% [2.3, 6.4] | 0.0% [0.0, 0.7] | 0.2% [0.0, 0.6] |
| oov_acronym | 40 | 25.0% [11.1, 44.1] † | 0.0% [0.0, 8.8] | 0.0% [0.0, 8.8] |
| url_number_handle | 261 | 3.1% [0.4, 7.1] | 0.0% [0.0, 1.5] | 1.5% [0.4, 2.7] |

### Whole text typed exactly as written: output equals gold

| group | n | units unchanged |
|---|---|---|
| all | 2400 | 89.5% [88.0, 91.3] |
| conv | 1200 | 88.3% [86.3, 90.1] |
| formal | 600 | 88.8% [85.2, 94.8] † |
| unseen | 600 | 92.5% [90.4, 94.7] |

### Capitalisation when the user types in lower case (autocap + casing table)

| group | n | rate |
|---|---|---|
| sentence_start_capital | 1685 | 95.1% [91.3, 98.2] |
| pronoun_I | 636 | 91.8% [88.9, 94.6] |
| proper_noun_capital | 703 | 9.7% [7.3, 12.8] |
| acronym_exact | 141 | 7.8% [3.2, 16.5] † |
| false_capital_on_lowercase | 15845 | 0.3% [0.2, 0.5] |

### Curated: contractions_restore

| group | n | exact output | right ignoring case |
|---|---|---|---|
| all | 35 | 100.0% [90.1, 100.0] | 100.0% [90.1, 100.0] |

### Curated: contractions_trap

| group | n | exact output | right ignoring case |
|---|---|---|---|
| all | 17 | 76.5% [52.7, 90.4] | 76.5% [52.7, 90.4] |

### Curated: lone_i

| group | n | exact output | right ignoring case |
|---|---|---|---|
| all | 16 | 87.5% [64.0, 96.5] | 100.0% [80.6, 100.0] |

### Curated: casing_entities

| group | n | exact output | right ignoring case |
|---|---|---|---|
| all | 61 | 75.4% [63.3, 84.5] | 100.0% [94.1, 100.0] |
| day | 2 | 100.0% [34.2, 100.0] | 100.0% [34.2, 100.0] |
| month | 5 | 100.0% [56.6, 100.0] | 100.0% [56.6, 100.0] |
| place | 15 | 93.3% [70.2, 98.8] | 100.0% [79.6, 100.0] |
| name | 9 | 0.0% [0.0, 29.9] | 100.0% [70.1, 100.0] |
| brand | 10 | 90.0% [59.6, 98.2] | 100.0% [72.2, 100.0] |
| acronym | 14 | 85.7% [60.1, 96.0] | 100.0% [78.5, 100.0] |
| lang | 6 | 66.7% [30.0, 90.3] | 100.0% [61.0, 100.0] |

### Curated: casing_traps

| group | n | exact output | right ignoring case |
|---|---|---|---|
| all | 14 | 100.0% [78.5, 100.0] | 100.0% [78.5, 100.0] |

### Curated: text-speak left alone

| group | n | kept or acceptable | no harm (ignoring case) |
|---|---|---|---|
| all | 21 | 95.2% [77.3, 99.2] | 100.0% [84.5, 100.0] |

### Top 1,000 data-driven phrases (train split), typed with suggestions

1000 phrases; mean 14.83 keystrokes plain, 9.39 with suggestions: KSR 36.7% [35.8, 37.5]

### Hand-written everyday messaging phrases, typed with suggestions

202 phrases; mean 14.60 keystrokes plain, 9.01 with suggestions: KSR 38.3% [36.4, 40.3]

### Cost (JVM, not device)

| key class | n | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|
| letter_key | 155190 | 0.065349 | 1.038329 | 1.280606 |
| word_boundary_key | 38963 | 0.013024 | 0.059836 | 3.057048 |
| all_keys | 194153 | 0.027632 | 0.973537 | 1.289366 |

- cold load, first engine in the JVM: 2657.010651 ms; tables released, JIT warm: 95.367638 ms
- retained heap of the loaded tables: 23.33532 MB
- asset bytes: {"dict_full_en.txt":1041323,"bigrams_en.txt":123134,"casing_en.txt":7598,"total_bytes":1172055}

Autocorrect changes on correct text (spelling/apostrophe), most frequent per slice, are in metrics.json under `autocorrect_changes_on_correct_text`.

