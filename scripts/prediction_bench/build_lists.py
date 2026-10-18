#!/usr/bin/env python3
"""Curated "top used" lists built from the TRAIN split only.

    python3 scripts/prediction_bench/build_lists.py --cache $BENCH_CACHE [--out-dir DIR]

Outputs (default <cache>/derived/sets/lists/):
  top_words_5000.tsv     word, weighted frequency (per million units), raw count
  top_bigrams_2000.tsv   "w1 w2"
  top_trigrams_2000.tsv  "w1 w2 w3"
  phrases_top.txt        1,000 short phrases / sentences, one per line
  phrases_top.tsv        the same with weighted frequency and raw count
  lists_manifest.json    sources, weights, counts, sha256

WEIGHTING. Each source contributes its per-unit relative frequency times a fixed
weight (ngrams.SOURCE_WEIGHT: the four conversational sources 0.15 each, C4 web text
0.30, Gutenberg 0.10), so Tatoeba's two million artificial sentences or C4's long
pages cannot drown the messages. Lists are therefore "what people write", biased
towards conversation, not a raw corpus count.

PHRASES are ranked over the CONVERSATIONAL sources only (SMS, oasst1 prompter turns,
HH-RLHF human turns, Tatoeba). A candidate is a 2-6 word chunk between punctuation:
the whole chunk if it has 2-6 words, otherwise its first and its last 3-6 words
(openings like "let me know ..." and endings like "... on my way"). Chunks that end
in a determiner/preposition/conjunction/auxiliary are dropped (they are fragments,
not things people send). Sorted by weighted frequency, ties by text. No test or dev
text is read; only train_units.tsv.
"""

import argparse
import hashlib
import json
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import ngrams  # noqa: E402
from common import DEFAULT_CACHE  # noqa: E402

BAD_END = set(
    "the a an of to and or in on at for with by my your his her our their is are was were be been am that this if but as so than "
    "from into about over under up out off not no can will would could should may might must do does did has have had".split()
)
BAD_PHRASE_START = set("and or but so if as".split())


def words_extractor(text):
    out = []
    for seg in ngrams.segments(text):
        out.extend(seg)
    return out


def bigrams_extractor(text):
    out = []
    for seg in ngrams.segments(text):
        out.extend(f"{a} {b}" for a, b in zip(seg, seg[1:]))
    return out


def trigrams_extractor(text):
    out = []
    for seg in ngrams.segments(text):
        out.extend(f"{a} {b} {c}" for a, b, c in zip(seg, seg[1:], seg[2:]))
    return out


def phrase_extractor(text):
    out = []
    for seg in ngrams.segments(text):
        n = len(seg)
        if n < 2:
            continue
        if n <= 6:
            cands = [seg]
        else:
            cands = []
            for k in range(3, 7):
                cands.append(seg[:k])
                cands.append(seg[-k:])
        for c in cands:
            if c[-1] in BAD_END or c[0] in BAD_PHRASE_START:
                continue
            out.append(" ".join(c))
    return out


def write_tsv(path: Path, rows, header):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\t".join(header) + "\n")
        for r in rows:
            f.write("\t".join(str(x) for x in r) + "\n")


def top(weighted, raw, n, min_raw=1):
    items = [(k, w) for k, w in weighted.items() if raw[k] >= min_raw]
    items.sort(key=lambda kv: (-kv[1], kv[0]))
    return [(k, round(w, 3), raw[k]) for k, w in items[:n]]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--out-dir", type=Path, default=None)
    ap.add_argument("--commit-dir", type=Path, default=None, help="also copy the lists to <dir>/lists (aggregate counts only; redistributable)")
    args = ap.parse_args(argv)
    cache = args.cache.resolve()
    out = (args.out_dir or (cache / "derived" / "sets" / "lists")).resolve()
    manifest = {"weights": ngrams.SOURCE_WEIGHT, "conv_sources": ngrams.CONV_SOURCES, "files": {}}

    w, r, _ = ngrams.weighted_counts(cache, words_extractor)
    rows = top(w, r, 5000, min_raw=2)
    write_tsv(out / "top_words_5000.tsv", rows, ["word", "weighted_per_million_units", "raw_count"])
    manifest["vocabulary_size_seen"] = len(r)

    w, r, _ = ngrams.weighted_counts(cache, bigrams_extractor)
    write_tsv(out / "top_bigrams_2000.tsv", top(w, r, 2000, min_raw=3), ["bigram", "weighted_per_million_units", "raw_count"])
    del w, r
    w, r, _ = ngrams.weighted_counts(cache, trigrams_extractor)
    write_tsv(out / "top_trigrams_2000.tsv", top(w, r, 2000, min_raw=3), ["trigram", "weighted_per_million_units", "raw_count"])
    del w, r

    w, r, per_source = ngrams.weighted_counts(cache, phrase_extractor, sources=ngrams.CONV_SOURCES)
    # weights above were applied by SOURCE_WEIGHT for all sources; with conv-only they are equal (0.15 each).
    # (1) a phrase must be common in at least TWO conversational sources: templated prompts that one
    #     dataset repeats hundreds of times ("i like to host guests ...") and dataset artefacts
    #     ("tom and mary") never qualify.
    spread = {k: sum(1 for c in per_source.values() if c.get(k, 0) >= 2) for k in r}
    cand = top({k: v for k, v in w.items() if spread[k] >= 2}, r, 5000, min_raw=4)
    # (2) drop a phrase that is a contiguous part of a longer kept phrase that accounts for >= 70% of
    #     its occurrences ("can you give" when "can you give me" is nearly always what follows)
    padded = [(" " + p + " ", n) for p, _, n in cand]
    ph = []
    for i, (p, wt, n) in enumerate(cand):
        pp = padded[i][0]
        if any(len(q) > len(pp) and pp in q and nq >= 0.7 * n for q, nq in padded):
            continue
        ph.append((p, wt, n))
        if len(ph) == 1000:
            break
    write_tsv(out / "phrases_top.tsv", ph, ["phrase", "weighted_per_million_units", "raw_count"])
    (out / "phrases_top.txt").write_text("\n".join(p for p, _, _ in ph) + "\n", encoding="utf-8")

    for p in sorted(out.glob("*")):
        if p.name == "lists_manifest.json":
            continue
        manifest["files"][p.name] = {"bytes": p.stat().st_size, "sha256": hashlib.sha256(p.read_bytes()).hexdigest()}
    (out / "lists_manifest.json").write_text(json.dumps(manifest, indent=1, sort_keys=True))
    print(f"[lists] wrote {out}")
    if args.commit_dir:
        dest = args.commit_dir.resolve() / "lists"
        dest.mkdir(parents=True, exist_ok=True)
        for p in sorted(out.glob("*")):
            (dest / p.name).write_bytes(p.read_bytes())
        print(f"[lists] copied to {dest}")
    print("first phrases:", ", ".join(p for p, _, _ in ph[:25]))


if __name__ == "__main__":
    main()
