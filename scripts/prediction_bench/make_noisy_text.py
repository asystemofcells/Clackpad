#!/usr/bin/env python3
"""Running text with typos in it, for judging autocorrect IN CONTEXT.

    python3 scripts/prediction_bench/make_noisy_text.py --sets $BENCH_CACHE/derived/sets --split dev [--rate 0.03] [--per-source 150]
    python3 scripts/prediction_bench/make_noisy_text.py --sets $BENCH_CACHE/derived/tune --split train --per-source 400

The word-level typo sets type one wrong word after "so ". That cannot show what the previous word, a sentence start, a
capitalised name or a second typo next to the first do to a correction. Here a held-out unit is typed as a whole: every
word of 3 or more letters is corrupted independently with the benchmark's noise model (typos.corrupt, per-character
rate --rate, default 3 %), capitalised words keep their capital, ALL-CAPS words and everything that is not a plain
alphabetic word (numbers, URLs, punctuation) are left alone. Writes <sets>/<split>/noisy_<rate>.jsonl, one unit per row:

    {"id", "slice", "src", "doc", "gold": "<original text>", "typed": "<text with typos>",
     "edits": [[typed_start, typed_end, "<gold word>", "<typed word>", <OSA distance>], ...]}

Units are the first --per-source of each source in the order of the split's own units file, which is already the
deterministic hash order; the PRNG of a word is seeded from (split, rate, unit id, token index) exactly like the
word-level sets, so the file is reproducible. Nothing here reads another split.
"""

import argparse
import json
import random
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import typos  # noqa: E402
from common import stable_hash, words_with_spans, write_jsonl  # noqa: E402


def noisy(text: str, rate: float, split: str, unit_id: str):
    out = []
    edits = []
    last = 0
    for i, (s, e, w) in enumerate(words_with_spans(text)):
        out.append(text[last:s])
        last = e
        typed = w
        if len(w) >= 3 and w.isascii() and w.isalpha() and not (len(w) > 1 and w.isupper()):
            rng = random.Random(stable_hash("noisy", split, str(rate), unit_id, str(i)))
            lc = w.lower()
            t, ops = typos.corrupt(lc, rate, rng)
            if t != lc and len(t) >= 2:
                typed = t.capitalize() if w[0].isupper() else t
        start = sum(len(x) for x in out)
        out.append(typed)
        if typed != w:
            edits.append([start, start + len(typed), w, typed, typos.osa_distance(typed.lower(), w.lower())])
    out.append(text[last:])
    return "".join(out), edits


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--sets", required=True)
    ap.add_argument("--split", required=True)
    ap.add_argument("--rate", type=float, default=0.03)
    ap.add_argument("--per-source", type=int, default=150)
    args = ap.parse_args(argv)
    base = Path(args.sets) / args.split
    rows = []
    for f in sorted(base.glob("*.units.jsonl")):
        n = 0
        for line in f.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            u = json.loads(line)
            typed, edits = noisy(u["text"], args.rate, args.split, u["id"])
            if not edits:
                continue
            rows.append({"id": u["id"], "slice": u["slice"], "src": u["src"], "doc": u["doc"], "gold": u["text"], "typed": typed, "edits": edits})
            n += 1
            if n >= args.per_source:
                break
    name = f"noisy_{int(round(args.rate * 100)):02d}.jsonl"
    write_jsonl(base / name, rows)
    print(f"{base / name}: {len(rows)} units, {sum(len(r['edits']) for r in rows)} typos")


if __name__ == "__main__":
    main()
