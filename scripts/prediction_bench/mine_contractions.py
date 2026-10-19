#!/usr/bin/env python3
"""P(contraction | stem, previous word) from the TRAIN split, for ContractionPolicy's context lists.

    python3 scripts/prediction_bench/mine_contractions.py --cache $BENCH_CACHE [--out contraction_counts.json] [--min-n 7] [--min-p 0.88]

A keyboard that sees `ill` has to decide between the adjective and I'll. Edited text answers that by counting: in text
where the apostrophe was written, how often is the token "I'll" and how often "ill", GIVEN the word before it ("^" is
the start of a sentence)? Positives are the apostrophe forms (I'll, let's, it's, he'll, I'd, she'd, we'd ...), negatives the
plain words. Only edited sources are read (oasst1, HH-RLHF, Tatoeba, C4): SMS typists drop the apostrophe on purpose, so
their text cannot be labelled. Only the TRAIN split is read. The printout lists, for each stem, the previous words that
reach P >= --min-p with at least --min-n occurrences: those are the candidates for ContractionPolicy.CONTEXTUAL (a human
removes first names and counting artefacts; the shipped lists say which).
"""

import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from common import DEFAULT_CACHE  # noqa: E402

SOURCES = {"oasst1", "hh_rlhf_helpful", "tatoeba_eng", "c4_en"}
# stem -> (apostrophe form as a regex over the lower-cased token, the plain word)
PAIRS = {
    "ill": (r"i['’]ll", "ill"),
    "lets": (r"let['’]s", "lets"),
    "its": (r"it['’]s", "its"),
    "were": (r"we['’]re", "were"),
    "well": (r"we['’]ll", "well"),
    "hell": (r"he['’]ll", "hell"),
    "id": (r"i['’]d", "id"),
    "wont": (r"won['’]t", "wont"),
    "cant": (r"can['’]t", "cant"),
    "shed": (r"she['’]d", "shed"),
    "wed": (r"we['’]d", "wed"),
    "shell": (r"she['’]ll", "shell"),
    "youre": (r"you['’]re", "youre"),
    "ive": (r"i['’]ve", "ive"),
}
TOKEN = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*|[.!?]+|[,;:\-()\[\]\"]+")


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", default=str(DEFAULT_CACHE))
    ap.add_argument("--out", default=None)
    ap.add_argument("--min-n", type=int, default=7)
    ap.add_argument("--min-p", type=float, default=0.88)
    args = ap.parse_args(argv)
    pos = {k: Counter() for k in PAIRS}
    neg = {k: Counter() for k in PAIRS}
    with open(Path(args.cache) / "derived" / "train_units.tsv", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t", 2)
            if len(parts) != 3 or parts[0] not in SOURCES:
                continue
            prev = "^"
            for m in TOKEN.finditer(parts[2]):
                t = m.group(0)
                if not t[0].isalpha():
                    if t[0] in ".!?":
                        prev = "^"
                    continue
                tl = t.lower()
                for stem, (cre, plain) in PAIRS.items():
                    if re.fullmatch(cre, tl):
                        pos[stem][prev] += 1
                    elif tl == plain:
                        neg[stem][prev] += 1
                prev = tl
    out = {}
    for stem in PAIRS:
        tp, tn = sum(pos[stem].values()), sum(neg[stem].values())
        rows = []
        for c in set(pos[stem]) | set(neg[stem]):
            p, n = pos[stem][c], neg[stem][c]
            if p + n >= args.min_n and p / (p + n) >= args.min_p:
                rows.append((c, p, n))
        rows.sort(key=lambda r: -r[1])
        print(f"{stem}: {tp} contractions, {tn} plain words; trigger candidates: " + " ".join(f"{c}({p}:{n})" for c, p, n in rows))
        out[stem] = {"pos": dict(pos[stem]), "neg": dict(neg[stem])}
    if args.out:
        Path(args.out).write_text(json.dumps(out))


if __name__ == "__main__":
    main()
