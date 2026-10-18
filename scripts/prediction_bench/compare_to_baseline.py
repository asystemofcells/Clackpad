#!/usr/bin/env python3
"""Compare a new benchmark run with the frozen baseline of the shipped engine.

    python3 scripts/prediction_bench/compare_to_baseline.py <new metrics.json> [--baseline scripts/prediction_bench/baseline_current.json]
        [--new-items <new per_item.jsonl.gz>] [--baseline-items <baseline_current_items.jsonl.gz>] [--unpaired]

Prints the headline metrics, the baseline value, the new value and the difference in percentage points.

PAIRED TEST (default when both per-item files are present: `per_item.jsonl.gz` next to the new metrics.json,
`baseline_current_items.jsonl.gz` next to the baseline). Both runs score the same items, so the difference of
each item's outcome is bootstrapped over documents (paired.py). The interval of the difference is tight; a
change is marked `SIGNIFICANT` when that interval excludes 0. This detects a real +0.3 point gain that two
overlapping level intervals would hide.

UNPAIRED FALLBACK (no per-item files, or --unpaired): a change is marked `SIGNIFICANT` when the two 95%
intervals of the LEVELS do not overlap. That is conservative (a gap of about twice the interval half-width
is needed) and says nothing about a difference smaller than that.

Use the DEV baseline (baseline_current_dev.json) while tuning and the TEST baseline only for the final
check; the test split must never steer a tuning decision. Lower is better for the rows marked (lower is better).
"""

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import paired  # noqa: E402

# (label, task, group, metric, lower_is_better)
ROWS = [
    ("next word top-1 (all)", "next_word", "all", "top1", False),
    ("next word top-3 (all)", "next_word", "all", "top3", False),
    ("next word top-3 (conv)", "next_word", "slice:conv", "top3", False),
    ("next word top-3 (formal)", "next_word", "slice:formal", "top3", False),
    ("next word top-3 (unseen)", "next_word", "slice:unseen", "top3", False),
    ("next word MRR@8 (all)", "next_word", "all", "mrr8", False),
    ("next word top-3, contraction targets", "next_word", "kind:contraction", "top3", False),
    ("prefix 1 letter, top-3, 1 prev word", "prefix_completion", "j=1|nprev=1", "top3", False),
    ("prefix 2 letters, top-3, 1 prev word", "prefix_completion", "j=2|nprev=1", "top3", False),
    ("prefix 3 letters, top-3, 1 prev word", "prefix_completion", "j=3|nprev=1", "top3", False),
    ("prefix 1 letter, VISIBLE strip top-3", "prefix_completion", "j=1|nprev=1", "strip_top3", False),
    ("typos 3%: corrected to gold", "typos_r03", "all", "fixed", False),
    ("typos 3%: changed to a wrong word (lower is better)", "typos_r03", "all", "harmful", True),
    ("typos 3%, real-word typos: corrected", "typos_r03", "typed_in_dict:true", "fixed", False),
    ("real public misspellings: corrected", "misspellings_real", "all", "fixed", False),
    ("real public misspellings: wrong word (lower is better)", "misspellings_real", "all", "harmful", True),
    ("real misspellings, edit distance 1: corrected (the comparable row)", "misspellings_real", "ed:1", "fixed", False),
    ("real misspellings, edit distance 1: wrong word (lower is better)", "misspellings_real", "ed:1", "harmful", True),
    ("real misspellings, Wikipedia list: corrected", "misspellings_real", "list:wikipedia", "fixed", False),
    ("FALSE POSITIVE spelling change, all words (lower is better)", "autocorrect_false_positive", "all", "spelling_change", True),
    ("FALSE POSITIVE, unknown lower-case words (lower is better)", "autocorrect_false_positive", "cat:oov_lower", "spelling_change", True),
    ("FALSE POSITIVE, names (lower is better)", "autocorrect_false_positive", "cat:oov_name", "spelling_change", True),
    ("FALSE POSITIVE, acronyms (lower is better)", "autocorrect_false_positive", "cat:oov_acronym", "spelling_change", True),
    ("text typed exactly: output unchanged", "plain_typing_exact", "all", "final_text_equals_gold", False),
    ("capitalisation: sentence starts", "capitalisation", "cat:sentence_start_capital", "value", False),
    ("capitalisation: pronoun I", "capitalisation", "cat:pronoun_I", "value", False),
    ("capitalisation: proper nouns", "capitalisation", "cat:proper_noun_capital", "value", False),
    ("capitalisation: acronyms", "capitalisation", "cat:acronym_exact", "value", False),
    ("capitalisation: false capitals (lower is better)", "capitalisation", "cat:false_capital_on_lowercase", "value", True),
    ("curated: contractions restored", "curated_contractions_restore", "all", "exact", False),
    ("curated: contraction look-alikes left alone", "curated_contractions_trap", "all", "exact", False),
    ("curated: lone i / I'm", "curated_lone_i", "all", "exact", False),
    ("curated: casing entities", "curated_casing_entities", "all", "exact", False),
    ("curated: casing traps", "curated_casing_traps", "all", "exact", False),
    ("curated: text-speak kept or acceptable", "curated_textspeak", "all", "kept_or_acceptable", False),
    ("curated: common misspellings corrected", "misspellings_curated", "all", "fixed", False),
]
# (label, task, group, ratio name, numerator column, denominator column): KSR = sum(saved) / sum(plain)
RATIO_ROWS = [
    ("KSR strict, all", "ksr", "all", "ksr", "saved", "plain"),
    ("KSR strict, conv", "ksr", "slice:conv", "ksr", "saved", "plain"),
    ("KSR strict, formal", "ksr", "slice:formal", "ksr", "saved", "plain"),
    ("KSR strict, unseen", "ksr", "slice:unseen", "ksr", "saved", "plain"),
    ("KSR lenient (case-insensitive), all", "ksr", "all", "ksr_lenient", "saved_lenient", "plain"),
    ("top-1000 phrases KSR", "phrases_top1000", "all", "ksr", "saved", "plain"),
    ("hand-written phrases KSR", "phrases_curated", "all", "ksr", "saved", "plain"),
]


def cell(d, task, group, metric):
    try:
        return d["tasks"][task]["groups"][group][metric]
    except KeyError:
        return None


def ratio_cell(d, task, group, name, num, den):
    """{v, lo, hi} of a ratio column, or just {v} (old files carried no interval) computed from the sums."""
    try:
        g = d["tasks"][task]["groups"][group]
    except KeyError:
        return None
    if name in g:
        return g[name]
    try:
        return {"v": g[num]["v"] / g[den]["v"], "lo": None, "hi": None}
    except (KeyError, ZeroDivisionError):
        return None


def verdict(delta_lo, delta_hi, lower_is_better):
    if delta_lo is None or delta_hi is None:
        return ""
    if delta_lo > 0 or delta_hi < 0:
        better = (delta_hi < 0) if lower_is_better else (delta_lo > 0)
        return "SIGNIFICANT " + ("improvement" if better else "regression")
    return ""


def unpaired_verdict(o, n, lower):
    """Level intervals {v, lo, hi}: significant only when they do not overlap."""
    if n["lo"] > o["hi"]:
        return "SIGNIFICANT " + ("regression" if lower else "improvement")
    if n["hi"] < o["lo"]:
        return "SIGNIFICANT " + ("improvement" if lower else "regression")
    return ""


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("new", type=Path)
    ap.add_argument("--baseline", type=Path, default=HERE / "baseline_current.json")
    ap.add_argument("--new-items", type=Path, default=None, help="per_item.jsonl.gz of the new run (default: next to the new metrics.json)")
    ap.add_argument("--baseline-items", type=Path, default=None, help="per-item file of the baseline (default: <baseline>_items.jsonl.gz)")
    ap.add_argument("--unpaired", action="store_true", help="compare the two runs' intervals instead of pairing items")
    a = ap.parse_args()
    new, old = json.loads(a.new.read_text()), json.loads(a.baseline.read_text())
    new_items_path = a.new_items or a.new.with_name("per_item.jsonl.gz")
    old_items_path = a.baseline_items or a.baseline.with_name(a.baseline.stem + "_items.jsonl.gz")
    use_pairs = not a.unpaired and new_items_path.exists() and old_items_path.exists()
    old_items = new_items = None
    if use_pairs:
        old_items, new_items = paired.load_items(old_items_path), paired.load_items(new_items_path)
    if new["meta"]["split"] != old["meta"]["split"]:
        print(f"WARNING: comparing split {new['meta']['split']} with a baseline of split {old['meta']['split']}")
    print(f"baseline: {a.baseline.name} (engine {old['meta'].get('engine_commit', '?')[:10]}, split {old['meta']['split']})")
    print(f"new:      {a.new} (engine {new['meta'].get('engine_commit', '?')[:10]})")
    if use_pairs:
        print("test:     PAIRED (per-item differences, document-level bootstrap; interval is for the difference, in points)\n")
    else:
        why = "--unpaired" if a.unpaired else f"missing {new_items_path.name if not new_items_path.exists() else old_items_path.name}"
        print(f"test:     UNPAIRED fallback ({why}): SIGNIFICANT only when the two levels' intervals do not overlap (conservative)\n")
    print(f"{'metric':<66}{'baseline':>9}{'new':>9}{'delta pp':>9}  {'95% CI of delta':<17}note")
    unmatched = 0
    for label, task, group, metric, lower in ROWS:
        o, n = cell(old, task, group, metric), cell(new, task, group, metric)
        if o is None or n is None or o["v"] is None or n["v"] is None:
            continue
        d = (n["v"] - o["v"]) * 100
        ci_txt, note = "", ""
        pr = None
        if use_pairs and task in old_items and task in new_items:
            col = new["tasks"][task]["metrics"].index(metric)
            pr = paired.paired_delta(old_items[task], new_items[task], group, col)
        if pr is not None:
            ci_txt = f"[{pr[1] * 100:+.2f}, {pr[2] * 100:+.2f}]"
            note = verdict(pr[1], pr[2], lower)
            unmatched += pr[4] + pr[5]
        else:
            note = unpaired_verdict(o, n, lower)
        print(f"{label:<66}{o['v']*100:>8.1f}%{n['v']*100:>8.1f}%{d:>+9.1f}  {ci_txt:<17}{note}")
    for label, task, group, name, num, den in RATIO_ROWS:
        o, n = ratio_cell(old, task, group, name, num, den), ratio_cell(new, task, group, name, num, den)
        if o is None or n is None:
            continue
        ci_txt, note = "", ""
        pr = None
        if use_pairs and task in old_items and task in new_items:
            cols = new["tasks"][task]["metrics"]
            pr = paired.paired_delta(old_items[task], new_items[task], group, cols.index(num), den_column=cols.index(den))
        if pr is not None:
            ci_txt = f"[{pr[1] * 100:+.2f}, {pr[2] * 100:+.2f}]"
            note = verdict(pr[1], pr[2], False)
            unmatched += pr[4] + pr[5]
        elif o.get("lo") is not None and n.get("lo") is not None:
            note = unpaired_verdict(o, n, False)
        print(f"{label:<66}{o['v']*100:>8.1f}%{n['v']*100:>8.1f}%{(n['v']-o['v'])*100:>+9.1f}  {ci_txt:<17}{note}")
    if unmatched:
        print(f"\n{unmatched} observations had no partner in the other run (an engine change that adds or removes events, e.g. word boundaries) and were left out of the paired test.")
    for k in ("letter_key", "word_boundary_key"):
        o = old["cost"]["latency"][k]["p99_ms"]; n = new["cost"]["latency"][k]["p99_ms"]
        print(f"{'latency p99 ms, ' + k + ' (JVM, noisy)':<66}{o:>9.2f}{n:>9.2f}")
    print(f"{'retained heap MB (JVM)':<66}{old['cost']['retained_heap_mb']:>9.1f}{new['cost']['retained_heap_mb']:>9.1f}")


if __name__ == "__main__":
    main()
