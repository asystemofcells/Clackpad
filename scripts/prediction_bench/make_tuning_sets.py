#!/usr/bin/env python3
"""Tuning sets for the autocorrect optimisation, built from the TRAIN split ONLY.

    python3 scripts/prediction_bench/make_tuning_sets.py --cache $BENCH_CACHE [--units-per-source 1500] [--per-rate 6000]

Why: the DEV split is small (2,000 synthetic typos per rate, 1,300 unknown lower-case words in running text) and the
more parameters a corrector has, the faster a tuner overfits it. These sets have the SAME format as sets/<split>/ and
are produced with the SAME noise model and word-event extraction, but from documents that the hash split assigned to
train, so fitting costs, thresholds and lexicons on them leaves dev (and test) untouched. Nothing here reads dev, test
or an eval-only source.

Writes <cache>/derived/tune/train/{<source>.units.jsonl, typos_r01|r03|r06.jsonl}. Units are sampled per source in
hash-rank order (the same deterministic ranking the benchmark uses), the typo tokens are drawn from those units.
"""

import argparse
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import typos  # noqa: E402
from common import DEFAULT_CACHE, load_app_dictionary, unit_rank, write_jsonl  # noqa: E402

SLICE = {"sms_uci": "conv", "oasst1": "conv", "hh_rlhf_helpful": "conv", "tatoeba_eng": "conv", "c4_en": "formal", "gutenberg": "formal"}


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", default=str(DEFAULT_CACHE))
    ap.add_argument("--units-per-source", type=int, default=1500)
    ap.add_argument("--per-rate", type=int, default=6000)
    args = ap.parse_args(argv)
    cache = Path(args.cache)
    out = cache / "derived" / "tune" / "train"
    out.mkdir(parents=True, exist_ok=True)

    per_source = defaultdict(list)
    with open(cache / "derived" / "train_units.tsv", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t", 2)
            if len(parts) != 3 or parts[0] not in SLICE:
                continue
            source, doc, text = parts
            per_source[source].append((unit_rank("tune-unit", source, doc, text), doc, text))

    words = load_app_dictionary()
    app_rank = {}
    for i, w in enumerate(words):
        app_rank.setdefault(w, i)

    pool = []
    for source in sorted(per_source):
        rows = sorted(per_source[source])[: args.units_per_source]
        urows = []
        for i, (_, doc, text) in enumerate(rows):
            urows.append({"id": f"{source}:train:{i}", "slice": SLICE[source], "src": source, "doc": doc, "text": text})
        write_jsonl(out / f"{source}.units.jsonl", urows)
        pool.extend(urows)
        print(f"{source}: {len(urows)} units")
    for rate, rows in typos.make_typo_sets(pool, app_rank, split="train", per_rate=args.per_rate).items():
        write_jsonl(out / f"typos_{rate}.jsonl", rows)
        print(f"typos_{rate}: {len(rows)} items")


if __name__ == "__main__":
    main()
