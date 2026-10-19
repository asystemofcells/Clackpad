#!/usr/bin/env python3
"""Prove that NgramModel.kt + the engine's candidate pipeline agree with the Python reference runtime
(ngram_runtime.py) item by item.

    # 1. run the Kotlin benchmark with -Dbench.dump=1 (it writes dump_nextword.jsonl and dump_prefix.jsonl
    #    next to metrics.json: every candidate list the real engine produced)
    # 2. compare:
    python3 scripts/prediction_bench/check_ngram_port.py --dump <metrics dir> --data $BENCH_CACHE/derived/sets --split dev

The Kotlin lists are what the strip is built from, so they are cased (sentence starts, I, names, acronyms) and, for
a typed word the dictionary does not know, may start with the fat-finger fix `closest`. The comparison is therefore
case-insensitive (and treats the casing table's `Wi-Fi` as `wifi`) and accepts "engine list minus its first entry == reference list". For an empty prefix after a
context the model never saw, the engine keeps the old REST starter list; the reference does the same here.
Exit code 1 on any mismatch.
"""

import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import build_ngrams as B  # noqa: E402
import ngram_runtime as R  # noqa: E402
from common import APP_ASSETS, load_app_dictionary, read_jsonl  # noqa: E402
from metrics import truncate_ctx  # noqa: E402

REST = ["the", "and", "you", "that", "have", "for", "with", "this"]   # NativeSuggest.REST


def knows(model, ctx):
    L = len(ctx)
    if L >= 1 and model.context(2, ctx[-1]) is not None:
        return True
    if L >= 2 and model.context(3, (ctx[-2] << 16) | ctx[-1]) is not None:
        return True
    if L >= 3 and model.context(4, (ctx[-3] << 32) | (ctx[-2] << 16) | ctx[-1]) is not None:
        return True
    return False


def norm(lst):
    """Case-insensitive; the casing table's one respelling (wifi -> Wi-Fi) compares equal to the dictionary word."""
    return [w.lower().replace("’", "'").replace("wi-fi", "wifi") for w in lst]


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--dump", required=True)
    ap.add_argument("--data", required=True)
    ap.add_argument("--split", default="dev")
    ap.add_argument("--asset", default=str(APP_ASSETS / "ngram_en.bin"))
    ap.add_argument("--max-print", type=int, default=15)
    a = ap.parse_args(argv)
    dic = load_app_dictionary()
    model = R.NgramModel(Path(a.asset).read_bytes(), dic)
    items = {}
    for f in sorted((Path(a.data) / a.split).glob("*.nextword.jsonl")):
        for o in read_jsonl(f):
            items[o["id"]] = o
    for f in sorted((Path(a.data) / a.split).glob("*.prefix.jsonl")):
        for o in read_jsonl(f):
            items.setdefault(o["id"], o)

    bad = total = 0
    for line in open(Path(a.dump) / "dump_nextword.jsonl", encoding="utf-8"):
        d = json.loads(line)
        o = items[d["id"]]
        ctx = model.context_from_events(model.events(truncate_ctx(o["ctx"], d["n"])))
        want = model.rank(ctx, "", 8) if knows(model, ctx) else list(REST)
        got = norm(d["list"])
        total += 1
        if got != want:
            bad += 1
            if bad <= a.max_print:
                print("NEXT MISMATCH", d["id"], repr(truncate_ctx(o["ctx"], d["n"])), "\n   engine", got, "\n   python", want)
    nw_total, nw_bad = total, bad
    bad = total = 0
    for line in open(Path(a.dump) / "dump_prefix.jsonl", encoding="utf-8"):
        d = json.loads(line)
        o = items[d["id"]]
        ctx = model.context_from_events(model.events(truncate_ctx(o["ctx"], d["nprev"])))
        prefix = o["gold"][: d["j"]].lower()
        want = model.rank(ctx, prefix, 12)
        got = norm(d["list"])
        total += 1
        if got != want and got[1:] != want[: len(got) - 1]:
            bad += 1
            if bad <= a.max_print:
                print("PREFIX MISMATCH", d["id"], repr(truncate_ctx(o["ctx"], d["nprev"])), repr(prefix), "\n   engine", got, "\n   python", want)
    print(f"next word: {nw_total - nw_bad}/{nw_total} lists identical; prefix: {total - bad}/{total} identical (closest-prefixed lists accepted)")
    return 1 if (nw_bad or bad) else 0


if __name__ == "__main__":
    sys.exit(main())
