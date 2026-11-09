#!/usr/bin/env python3
"""Markdown tables for docs/PREDICTION_BENCHMARK.md "Round 19 results — next word": the frozen baseline of the
engine at 809a0e3586 against a new run, per slice, with 95 % intervals of both levels and a PAIRED interval of
the difference (the same items, differenced and bootstrapped over documents, see paired.py).

    python3 scripts/prediction_bench/round19_tables.py <new metrics.json> [--baseline <baseline json>] [--slices conv,formal,unseen,all]

The baseline defaults to the split of the new run (baseline_current_dev.json / baseline_current.json) and its
per-item file sits next to it; the new run's per_item.jsonl.gz sits next to its metrics.json. A dagger marks a
group with fewer than 30 effective documents (the formal slice), whose intervals are too narrow.
"""

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import paired  # noqa: E402

FEW = 30.0


def grp(d, task, group):
    return d["tasks"].get(task, {}).get("groups", {}).get(group)


def lvl(g, m, pct=True):
    if g is None or m not in g or g[m].get("v") is None:
        return "n/a"
    x = g[m]
    f = 100.0 if pct else 1.0
    dag = " †" if g.get("eff_docs", 99) < FEW else ""
    return f"{x['v'] * f:.1f} [{x['lo'] * f:.1f}, {x['hi'] * f:.1f}]{dag}"


class Report:
    def __init__(self, new, old, new_items, old_items):
        self.new, self.old, self.ni, self.oi = new, old, new_items, old_items

    def delta(self, task, group, metric, den=None):
        if not (self.ni and self.oi and task in self.ni and task in self.oi):
            return "n/a"
        cols = self.new["tasks"][task]["metrics"]
        pr = paired.paired_delta(self.oi[task], self.ni[task], group, cols.index(metric), den_column=None if den is None else cols.index(den))
        if pr is None:
            return "n/a"
        return f"{pr[0] * 100:+.1f} [{pr[1] * 100:+.1f}, {pr[2] * 100:+.1f}]"

    def row(self, label, task, group, metric, ratio=None, num=None, den=None):
        o, n = grp(self.old, task, group), grp(self.new, task, group)
        if ratio:
            return (f"| {label} | {lvl(o, ratio)} | {lvl(n, ratio)} | {self.delta(task, group, num, den)} |")
        return (f"| {label} | {lvl(o, metric)} | {lvl(n, metric)} | {self.delta(task, group, metric)} |")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("new", type=Path)
    ap.add_argument("--baseline", type=Path, default=None)
    ap.add_argument("--slices", default="conv,formal,unseen,all")
    a = ap.parse_args()
    new = json.loads(a.new.read_text())
    split = new["meta"]["split"]
    base = a.baseline or HERE / ("baseline_current.json" if split == "test" else "baseline_current_dev.json")
    old = json.loads(base.read_text())
    ni = paired.load_items(a.new.with_name("per_item.jsonl.gz")) if a.new.with_name("per_item.jsonl.gz").exists() else None
    oi = paired.load_items(base.with_name(base.stem + "_items.jsonl.gz")) if base.with_name(base.stem + "_items.jsonl.gz").exists() else None
    rep = Report(new, old, ni, oi)
    print(f"split `{split}`, engine `{new['meta'].get('engine_commit')}` against `{old['meta'].get('engine_commit', '')[:10]}`; percent, 95 % interval of each level; "
          f"last column = new minus old in points with a paired document-level 95 % interval; † = fewer than 30 effective documents\n")
    for sl in a.slices.split(","):
        g = "all" if sl == "all" else f"slice:{sl}"
        n = grp(new, "next_word", g)["n"]
        print(f"#### {sl} (next-word targets: {n})\n")
        print("| metric | current engine | Round 19 | difference (paired) |")
        print("|---|---|---|---|")
        for lab, m in (("next word top-1", "top1"), ("next word top-3", "top3"), ("next word top-5", "top5"), ("next word MRR@8", "mrr8")):
            print(rep.row(lab, "next_word", g, m))
        print(rep.row("next word top-3, exact case", "next_word", g, "top3_exact_case"))
        for j in (1, 2, 3):
            pg = "j=%d|nprev=1" % j if sl == "all" else f"slice:{sl}|j=%d|nprev=1" % j
            print(rep.row(f"prefix, {j} letter(s), 1 previous word: top-3, engine list", "prefix_completion", pg, "top3"))
            print(rep.row(f"prefix, {j} letter(s), 1 previous word: top-3, visible strip", "prefix_completion", pg, "strip_top3"))
        print(rep.row("KSR strict (3 visible suggestions)", "ksr", g, None, ratio="ksr", num="saved", den="plain"))
        print(rep.row("KSR lenient (case-insensitive)", "ksr", g, None, ratio="ksr_lenient", num="saved_lenient", den="plain"))
        print()
    print("#### kinds of next-word target (conv + formal pooled by slice)\n")
    print("| target kind | slice | current engine top-3 | Round 19 top-3 | exact-case top-3 now |")
    print("|---|---|---|---|---|")
    for tag in ("kind:pronoun_I", "kind:contraction", "kind:cap_mid", "sentence_start:true", "in_dict:false"):
        for sl in ("conv", "formal", "unseen"):
            if sl not in a.slices.split(","):
                continue
            k = f"slice:{sl}|{tag}"
            o, n = grp(old, "next_word", k), grp(new, "next_word", k)
            if o and n:
                print(f"| {tag} | {sl} (n={n['n']}) | {lvl(o, 'top3')} | {lvl(n, 'top3')} | {lvl(n, 'top3_exact_case')} |")
    print("\n#### phrases typed with the suggestions\n")
    print("| list | current engine KSR | Round 19 KSR | difference (paired) |")
    print("|---|---|---|---|")
    for lab, task in (("top-1,000 phrases from the TRAIN split (in-sample for the n-gram model)", "phrases_top1000"),
                      ("202 hand-written everyday phrases (never used for tuning)", "phrases_curated")):
        o, n = grp(old, task, "all"), grp(new, task, "all")
        if o and n:
            print(f"| {lab} | {lvl(o, 'ksr')} | {lvl(n, 'ksr')} | {rep.delta(task, 'all', 'saved', 'plain')} |")
    print("\n#### cost (JVM, not a device)\n")
    oc, nc = old["cost"], new["cost"]
    print("| | current engine | Round 19 |")
    print("|---|---|---|")
    for k in ("letter_key", "word_boundary_key", "all_keys"):
        o, n = oc["latency"][k], nc["latency"][k]
        print(f"| {k.replace('_', ' ')} p50 / p95 / p99 ms | {o['p50_ms']:.3f} / {o['p95_ms']:.3f} / {o['p99_ms']:.3f} | {n['p50_ms']:.3f} / {n['p95_ms']:.3f} / {n['p99_ms']:.3f} |")
    print(f"| retained heap of the loaded tables, MB | {oc['retained_heap_mb']:.1f} | {nc['retained_heap_mb']:.1f} |")
    print(f"| cold load, first engine in the JVM / warm JIT, ms | {oc['cold_load_first_in_jvm_ms']:.0f} / {oc['cold_load_tables_released_warm_jit_ms']:.0f} | {nc['cold_load_first_in_jvm_ms']:.0f} / {nc['cold_load_tables_released_warm_jit_ms']:.0f} |")
    print(f"| asset bytes | {oc['asset_bytes']['total_bytes']:,} | {nc['asset_bytes']['total_bytes']:,} |")


if __name__ == "__main__":
    main()
