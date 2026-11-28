#!/usr/bin/env python3
"""Verify the Python port of the shipped suggestion path (baselines.AppModel) against the
Kotlin engine, item by item.

    # 1. run the Kotlin harness with -Dbench.dump=1 (writes dump_nextword.jsonl / dump_prefix.jsonl)
    # 2. python3 scripts/prediction_bench/check_port.py --dump <out dir> --data <sets dir> --split test --scale 0.25

The dump holds the candidate list the real NativeTypingEngine returned for every next-word
(empty prefix, n words of context) and prefix-completion (j typed letters, nprev words of
context) query. The port must reproduce every list exactly (same words, same order, same case).
Exit status 1 and a diff of the first mismatches when it does not. --scale must equal the
-Dbench.scale the dump was made with (the harness takes the first int(1200*scale) next-word and
int(800*scale) prefix items of every source file).
"""

import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import baselines  # noqa: E402
import metrics as M  # noqa: E402
from common import read_jsonl  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--dump", type=Path, required=True)
    ap.add_argument("--data", type=Path, required=True)
    ap.add_argument("--split", default="test")
    ap.add_argument("--scale", type=float, default=1.0)
    args = ap.parse_args(argv)

    model = baselines.AppModel()
    d = args.data / args.split
    nw_items, px_items = {}, {}
    for f in sorted(d.glob("*.nextword.jsonl")):
        for o in list(read_jsonl(f))[: max(1, int(1200 * args.scale))]:
            nw_items[o["id"]] = o
    for f in sorted(d.glob("*.prefix.jsonl")):
        for o in list(read_jsonl(f))[: max(1, int(800 * args.scale))]:
            px_items[o["id"]] = o

    bad = []
    n_nw = n_px = 0
    for row in read_jsonl(args.dump / "dump_nextword.jsonl"):
        o = nw_items[row["id"]]
        want = model.candidates(M.truncate_ctx(o["ctx"], row["n"]), "", False)[:8]
        n_nw += 1
        if want != row["list"]:
            bad.append(("next-word", row["id"], row["n"], row["list"], want))
    for row in read_jsonl(args.dump / "dump_prefix.jsonl"):
        o = px_items[row["id"]]
        gold = o["gold"]
        prefix = gold[: row["j"]]
        want = model.candidates(M.truncate_ctx(o["ctx"], row["nprev"]), prefix.lower(), gold[:1].isupper())
        n_px += 1
        if want != row["list"]:
            bad.append(("prefix", row["id"], (row["nprev"], row["j"], prefix), row["list"], want))
    print(f"checked {n_nw} next-word lists and {n_px} prefix lists: {len(bad)} mismatches")
    for kind, i, key, got, want in bad[:15]:
        print(f"  {kind} {i} {key}\n    kotlin: {got}\n    python: {want}")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
