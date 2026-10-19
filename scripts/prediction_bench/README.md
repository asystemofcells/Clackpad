# Prediction / autocorrect benchmark: scripts

Full write-up (purpose, licence ledger, split protocol, metric definitions, results, limitations,
commercial-keyboard comparison): [`docs/PREDICTION_BENCHMARK.md`](../../docs/PREDICTION_BENCHMARK.md).

Python 3, standard library plus `numpy`, `pyarrow` (parquet corpora), `symspellpy` (MIT), and for the
optional LM ceiling `onnxruntime` + `tokenizers`. Raw corpora live only in the cache directory
(outside the repo, never committed).

| script | what it does |
|---|---|
| `fetch_corpora.py` | downloads the corpora into the cache and prints the licence ledger |
| `make_splits.py` | deterministic document-level train/dev/test splits, evaluation items, typo sets, curated sets; `--commit-dir` copies the redistributable test sets to `testsets/`, `--smoke-dir` writes the CI sample |
| `build_lists.py` | top 5,000 words / 2,000 bigrams / 2,000 trigrams / 1,000 phrases from the TRAIN split |
| `run_baselines.py` | frequency-only, shipped-engine port, Kneser-Ney trigram, SymSpell, Norvig on the same items |
| `lm_baseline.py` | optional distilgpt2 (ONNX) next-word ceiling; skips cleanly without `onnxruntime` |
| `check_port.py` | proves the Python port of the shipped engine equals the Kotlin engine item by item |
| `compare_to_baseline.py`, `paired.py` | compares a new run with the frozen baseline: a PAIRED per-item test (needs the `per_item.jsonl.gz` the Kotlin run writes), or the conservative interval-overlap test without it |
| `ngram_runtime.py`, `check_ngram_port.py` | round 19: the Python reference of the shipped n-gram model (`assets/ngram_en.bin`, built by `scripts/build_ngrams.py`), and the item-by-item check that the Kotlin engine's candidate lists equal it |
| `round19_tables.py` | renders the "Round 19 results" tables (levels, paired differences) from a `metrics.json` |
| `legacy/bigrams_en.txt` | the round-7 bigram table of the frozen baseline engine (no longer shipped); `baselines.AppModel` still reads it |
| `typos.py`, `curated.py`, `phrases_curated.py` | the noise model and the hand-written sets |
| `metrics.py`, `common.py`, `corpora.py`, `ngrams.py`, `baselines.py` | shared code |
| `tests/` | `python3 -m unittest discover -s scripts/prediction_bench/tests` |
| `testsets/` | committed held-out excerpts (redistributable licences only), curated sets, lists, `NOTICE.md` |
| `baseline_current.json`, `baseline_current_dev.json` | FROZEN metrics of the shipped engine (test / dev), see the doc |
| `baseline_current_items.jsonl.gz`, `baseline_current_dev_items.jsonl.gz` | the same runs' per-item outcomes (ids and 0/1 values, no text), the baseline side of the paired test |

The Kotlin side is `clackpad/app/src/test/kotlin/xyz/mdhv/clackpad/PredictionBenchmarkTest.kt`
(+ `PredictionBenchKeyboard`, `PredictionBenchMetrics`, and their unit tests).
