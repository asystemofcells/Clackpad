#!/usr/bin/env python3
"""Round 22 / D: one run against another on the groups the round-22 changes target, plus the guards.

    python3 scripts/prediction_bench/r22_compare.py <old run dir> <new run dir> [--set openers|autocorrect|all] [--md]

A run dir holds what `PredictionBenchmarkTest -Dbench.out=<dir>` writes: metrics.json and per_item.jsonl.gz. The difference of
each row is PAIRED (the same items under both engines, document-level bootstrap, paired.py), so its interval is much tighter than
the two levels' intervals. A row is flagged `+` / `-` when that interval excludes 0 (in the direction that is better / worse for
the row). The shipping rule of docs/PREDICTION_BENCHMARK.md (R22): the target rows must improve on DEV and TEST, the
false-positive rows must not rise by more than 0.01 pp, and no row may get worse by more than its interval.
"""

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import paired  # noqa: E402

# (set, label, task, group, metric, lower_is_better)
ROWS = [
    # ---- chat openers: a sentence start, with nothing and with a first letter typed ----
    ("openers", "next word at a sentence start, top-1", "next_word", "sentence_start:true", "top1", False),
    ("openers", "next word at a sentence start, top-3", "next_word", "sentence_start:true", "top3", False),
    ("openers", "next word at a sentence start, top-8", "next_word", "sentence_start:true", "top8", False),
    ("openers", "  ... conv", "next_word", "slice:conv|sentence_start:true", "top3", False),
    ("openers", "  ... unseen (dialogue corpora)", "next_word", "slice:unseen|sentence_start:true", "top3", False),
    ("openers", "  ... formal", "next_word", "slice:formal|sentence_start:true", "top3", False),
    ("openers", "prefix, 1 letter, nothing before it, top-3", "prefix_completion", "j=1|nprev=0", "top3", False),
    ("openers", "  ... conv", "prefix_completion", "slice:conv|j=1|nprev=0", "top3", False),
    ("openers", "  ... unseen", "prefix_completion", "slice:unseen|j=1|nprev=0", "top3", False),
    ("openers", "  ... formal", "prefix_completion", "slice:formal|j=1|nprev=0", "top3", False),
    ("openers", "prefix, 2 letters, nothing before it, top-3", "prefix_completion", "j=2|nprev=0", "top3", False),
    ("openers", "prefix, 3 letters, nothing before it, top-3", "prefix_completion", "j=3|nprev=0", "top3", False),
    # ---- guards: every other next-word / prefix / KSR row ----
    ("guard", "next word top-3, all", "next_word", "all", "top3", False),
    ("guard", "next word top-3, not a sentence start", "next_word", "sentence_start:false", "top3", False),
    ("guard", "prefix, 1 letter, 1 previous word, top-3", "prefix_completion", "j=1|nprev=1", "top3", False),
    ("guard", "prefix, 2 letters, 1 previous word, top-3", "prefix_completion", "j=2|nprev=1", "top3", False),
    ("guard", "prefix, 1 letter, visible strip, 1 previous word", "prefix_completion", "j=1|nprev=1", "strip_top3", False),
    # ---- autocorrect ----
    ("autocorrect", "typos 1%: corrected to gold", "typos_r01", "all", "fixed", False),
    ("autocorrect", "typos 3%: corrected to gold", "typos_r03", "all", "fixed", False),
    ("autocorrect", "typos 6%: corrected to gold", "typos_r06", "all", "fixed", False),
    ("autocorrect", "typos 3%, not a word: corrected", "typos_r03", "typed_in_dict:false", "fixed", False),
    ("autocorrect", "typos 3%: changed to a WRONG word", "typos_r03", "all", "harmful", True),
    ("autocorrect", "typos 1%: changed to a WRONG word", "typos_r01", "all", "harmful", True),
    ("autocorrect", "typos 6%: changed to a WRONG word", "typos_r06", "all", "harmful", True),
    ("autocorrect", "noisy running text 3%: corrected", "noisy_typos", "all", "fixed", False),
    ("autocorrect", "noisy running text 3%: wrong word", "noisy_typos", "all", "harmful", True),
    ("autocorrect", "real misspellings, ed 1: corrected", "misspellings_real", "ed:1", "fixed", False),
    ("autocorrect", "real misspellings, ed 1: wrong word", "misspellings_real", "ed:1", "harmful", True),
    ("autocorrect", "curated misspellings: corrected", "misspellings_curated", "all", "fixed", False),
    # ---- false positives and the rest of the guard rails (always printed) ----
    ("fp", "FALSE POSITIVE: spelling changed", "autocorrect_false_positive", "all", "spelling_change", True),
    ("fp", "FALSE POSITIVE: apostrophe inserted", "autocorrect_false_positive", "all", "apostrophe_change", True),
    ("fp", "FALSE POSITIVE: re-cased", "autocorrect_false_positive", "all", "casing_change", True),
    ("fp", "FALSE POSITIVE: unknown lower-case words", "autocorrect_false_positive", "cat:oov_lower", "spelling_change", True),
    ("fp", "texts typed exactly: unchanged", "plain_typing_exact", "all", "final_text_equals_gold", False),
    ("fp", "missing apostrophes restored", "noapos_restore", "all", "restored", False),
    ("fp", "capitalisation: pronoun I", "capitalisation", "cat:pronoun_I", "value", False),
    ("fp", "capitalisation: sentence starts", "capitalisation", "cat:sentence_start_capital", "value", False),
    ("fp", "capitalisation: false capitals", "capitalisation", "cat:false_capital_on_lowercase", "value", True),
]
RATIOS = [
    ("fp", "KSR strict, all", "ksr", "all", "saved", "plain"),
    ("fp", "KSR strict, conv", "ksr", "slice:conv", "saved", "plain"),
    ("fp", "hand-written phrases KSR", "phrases_curated", "all", "saved", "plain"),
    ("fp", "top-1000 phrases KSR", "phrases_top1000", "all", "saved", "plain"),
]


def cell(d, task, group, metric):
    try:
        return d["tasks"][task]["groups"][group][metric]
    except KeyError:
        return None


def ratio_value(d, task, group, num, den):
    try:
        g = d["tasks"][task]["groups"][group]
        return g[num]["v"] / g[den]["v"]
    except (KeyError, ZeroDivisionError):
        return None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("old", type=Path)
    ap.add_argument("new", type=Path)
    ap.add_argument("--set", default="all", help="openers | autocorrect | all (the guards and false positives are always printed)")
    ap.add_argument("--md", action="store_true", help="markdown table")
    a = ap.parse_args()
    old = json.loads((a.old / "metrics.json").read_text())
    new = json.loads((a.new / "metrics.json").read_text())
    oi, ni = paired.load_items(a.old / "per_item.jsonl.gz"), paired.load_items(a.new / "per_item.jsonl.gz")
    print(f"old {a.old} (split {old['meta']['split']}) vs new {a.new} (split {new['meta']['split']})")
    if a.md:
        print("\n| row | n | old | new | paired difference |\n|---|---|---|---|---|")
    else:
        print(f"\n{'row':<52}{'n':>6}{'old':>8}{'new':>8}{'delta pp':>9}  {'95% CI (paired)':<17}")
    for st, label, task, group, metric, lower in ROWS:
        if a.set != "all" and st not in (a.set, "guard", "fp"):
            continue
        if st == "guard" and a.set in ("autocorrect",) or (st == "autocorrect" and a.set == "openers") or (st == "openers" and a.set == "autocorrect"):
            continue
        o, n = cell(old, task, group, metric), cell(new, task, group, metric)
        if o is None or n is None or o.get("v") is None or n.get("v") is None:
            continue
        pr = None
        if task in oi and task in ni:
            pr = paired.paired_delta(oi[task], ni[task], group, new["tasks"][task]["metrics"].index(metric))
        nn = new["tasks"][task]["groups"][group].get("n", "")
        d = (n["v"] - o["v"]) * 100
        ci = f"[{pr[1] * 100:+.2f}, {pr[2] * 100:+.2f}]" if pr else ""
        flag = ""
        if pr and (pr[1] > 0 or pr[2] < 0):
            better = (pr[2] < 0) if lower else (pr[1] > 0)
            flag = " **better**" if better else " **WORSE**"
        if a.md:
            print(f"| {label.strip()} | {nn} | {o['v'] * 100:.2f} | {n['v'] * 100:.2f} | {d:+.2f} pp {ci}{flag} |")
        else:
            print(f"{label:<52}{nn:>6}{o['v'] * 100:>8.2f}{n['v'] * 100:>8.2f}{d:>+9.2f}  {ci:<17}{flag}")
    for st, label, task, group, num, den in RATIOS:
        o, n = ratio_value(old, task, group, num, den), ratio_value(new, task, group, num, den)
        if o is None or n is None:
            continue
        pr = None
        if task in oi and task in ni:
            cols = new["tasks"][task]["metrics"]
            pr = paired.paired_delta(oi[task], ni[task], group, cols.index(num), den_column=cols.index(den))
        ci = f"[{pr[1] * 100:+.2f}, {pr[2] * 100:+.2f}]" if pr else ""
        if a.md:
            print(f"| {label} | | {o * 100:.2f} | {n * 100:.2f} | {(n - o) * 100:+.2f} pp {ci} |")
        else:
            print(f"{label:<52}{'':>6}{o * 100:>8.2f}{n * 100:>8.2f}{(n - o) * 100:>+9.2f}  {ci:<17}")


if __name__ == "__main__":
    main()
