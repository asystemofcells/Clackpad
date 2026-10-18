#!/usr/bin/env python3
"""Compare a new benchmark run with the frozen baseline of the shipped engine.

    python3 scripts/prediction_bench/compare_to_baseline.py <new metrics.json> [--baseline scripts/prediction_bench/baseline_current.json]

Prints the headline metrics, the baseline value, the new value and the difference in percentage
points, and marks a change `SIGNIFICANT` when the two 95% document-level bootstrap intervals do not
overlap (a conservative test: overlap does not prove equality). Use the DEV baseline
(baseline_current_dev.json) while tuning and the TEST baseline only for the final check; the test
split must never steer a tuning decision. Lower is better for the rows marked (lower is better).
"""

import argparse
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent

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
RATIO_ROWS = [
    ("KSR strict, all", "ksr", "all"),
    ("KSR strict, conv", "ksr", "slice:conv"),
    ("KSR strict, formal", "ksr", "slice:formal"),
    ("KSR strict, unseen", "ksr", "slice:unseen"),
    ("top-1000 phrases KSR", "phrases_top1000", "all"),
    ("hand-written phrases KSR", "phrases_curated", "all"),
]


def cell(d, task, group, metric):
    try:
        return d["tasks"][task]["groups"][group][metric]
    except KeyError:
        return None


def ratio(d, task, group):
    try:
        g = d["tasks"][task]["groups"][group]
        return g["saved"]["v"] / g["plain"]["v"]
    except (KeyError, ZeroDivisionError):
        return None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("new", type=Path)
    ap.add_argument("--baseline", type=Path, default=HERE / "baseline_current.json")
    a = ap.parse_args()
    new, old = json.loads(a.new.read_text()), json.loads(a.baseline.read_text())
    if new["meta"]["split"] != old["meta"]["split"]:
        print(f"WARNING: comparing split {new['meta']['split']} with a baseline of split {old['meta']['split']}")
    print(f"baseline: {a.baseline.name} (engine {old['meta'].get('engine_commit', '?')[:10]}, split {old['meta']['split']})")
    print(f"new:      {a.new} (engine {new['meta'].get('engine_commit', '?')[:10]})\n")
    print(f"{'metric':<62}{'baseline':>10}{'new':>10}{'delta pp':>10}  note")
    for label, task, group, metric, lower in ROWS:
        o, n = cell(old, task, group, metric), cell(new, task, group, metric)
        if o is None or n is None or o["v"] is None or n["v"] is None:
            continue
        d = (n["v"] - o["v"]) * 100
        sig = n["lo"] > o["hi"] or n["hi"] < o["lo"]
        better = (d < 0) if lower else (d > 0)
        note = ("SIGNIFICANT " + ("improvement" if better else "regression")) if sig else ""
        print(f"{label:<62}{o['v']*100:>9.1f}%{n['v']*100:>9.1f}%{d:>+10.1f}  {note}")
    for label, task, group in RATIO_ROWS:
        o, n = ratio(old, task, group), ratio(new, task, group)
        if o is None or n is None:
            continue
        print(f"{label:<62}{o*100:>9.1f}%{n*100:>9.1f}%{(n-o)*100:>+10.1f}")
    for k in ("letter_key", "word_boundary_key"):
        o = old["cost"]["latency"][k]["p99_ms"]; n = new["cost"]["latency"][k]["p99_ms"]
        print(f"{'latency p99 ms, ' + k + ' (JVM, noisy)':<62}{o:>10.2f}{n:>10.2f}")
    print(f"{'retained heap MB (JVM)':<62}{old['cost']['retained_heap_mb']:>10.1f}{new['cost']['retained_heap_mb']:>10.1f}")


if __name__ == "__main__":
    main()
