#!/usr/bin/env python3
"""Fix rate by typo type: the per-operation table of the Round 19 write-up.

    python3 scripts/prediction_bench/ac_breakdown.py --new build/prediction-bench/per_item.jsonl.gz \
        --old scripts/prediction_bench/baseline_current_items.jsonl.gz --sets $BENCH_CACHE/derived/sets --split test

Pools the three synthetic typo files (1 %, 3 %, 6 % per character) and groups every item by what the noise model did
to the word: a single adjacent-key substitution, a swap, an omission, an extra neighbouring key, a doubled letter, a
dropped copy of a double letter, or several of those ("multi"); plus "the typed form is itself a dictionary word" (a
real-word error nothing here can fix without context). The classes above contain those real-word items (22 % of the
sample); the "non-word:" rows repeat each class without them. For each group the old and the new engine's corrected /
changed-to-a-wrong-word rates with a document-level bootstrap interval, and the PAIRED difference in corrected rate
with its own interval (the same items under both engines). Optionally the noisy-running-text task by edit distance.
"""

import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import metrics as M  # noqa: E402
import paired  # noqa: E402


def op_class(ops):
    if len(ops) == 1:
        return ops[0]
    return "multi"


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--new", type=Path, required=True)
    ap.add_argument("--old", type=Path, required=True)
    ap.add_argument("--sets", type=Path, required=True)
    ap.add_argument("--split", default="test")
    ap.add_argument("--json", type=Path, default=None)
    args = ap.parse_args(argv)
    meta = {}
    for r in ("r01", "r03", "r06"):
        p = args.sets / args.split / f"typos_{r}.jsonl"
        for line in p.read_text(encoding="utf-8").splitlines():
            if line.strip():
                o = json.loads(line)
                meta[o["id"]] = o
    new, old = paired.load_items(args.new), paired.load_items(args.old)
    out = {}
    print("| typo type | n | old corrected | new corrected | paired difference | old wrong word | new wrong word |")
    print("|---|---|---|---|---|---|---|")
    groups = defaultdict(list)  # class -> keys
    for r in ("r01", "r03", "r06"):
        for rec in new.get(f"typos_{r}", []):
            if not rec[4]:
                continue
            o = meta.get(rec[0])
            if o is None:
                continue
            groups["all"].append((r, rec[0]))
            groups[op_class(o["ops"])].append((r, rec[0]))
            if o["typed_in_dict"]:
                groups["typed form is a real word"].append((r, rec[0]))
            else:
                # the same classes without the real-word items: what a corrector that sees one word can fix at all
                groups["non-word: all"].append((r, rec[0]))
                groups["non-word: " + op_class(o["ops"])].append((r, rec[0]))
    order = ["all", "sub_adj", "transpose", "omit", "insert_adj", "double", "missed_double", "multi", "typed form is a real word",
             "non-word: all", "non-word: sub_adj", "non-word: transpose", "non-word: omit", "non-word: insert_adj", "non-word: double",
             "non-word: missed_double", "non-word: multi"]

    def column(recs, keyset, col):
        docs, vals = [], []
        for rec in recs:
            if rec[0] in keyset and rec[4]:
                docs.append(rec[1])
                vals.append(rec[6][col])
        return M.mean_ci(docs, vals)

    for g in order:
        keys = groups.get(g, [])
        if not keys:
            continue
        row = {}
        cells = []
        for col, name in ((0, "corrected"), (2, "wrong")):
            for label, items in (("old", old), ("new", new)):
                docs, vals = [], []
                for r in ("r01", "r03", "r06"):
                    ks = {k for rr, k in keys if rr == r}
                    for rec in items.get(f"typos_{r}", []):
                        if rec[0] in ks and rec[4]:
                            docs.append(rec[1])
                            vals.append(rec[6][col])
                v, lo, hi, n, nd, _ = M.mean_ci(docs, vals)
                row[f"{label}_{name}"] = (v, lo, hi, n)
        # paired difference in corrected rate, pooled over the three files
        docs, diff = [], []
        for r in ("r01", "r03", "r06"):
            ks = {k for rr, k in keys if rr == r}
            a = {rec[0]: rec for rec in old.get(f"typos_{r}", []) if rec[4] and rec[0] in ks}
            for rec in new.get(f"typos_{r}", []):
                if rec[4] and rec[0] in ks and rec[0] in a:
                    docs.append(rec[1])
                    diff.append(rec[6][0] - a[rec[0]][6][0])
        dv, dlo, dhi, dn, dnd = M.cluster_bootstrap_mean(docs, diff)

        def f(t):
            return f"{100 * t[0]:.1f} [{100 * t[1]:.1f}, {100 * t[2]:.1f}]"

        n = row["new_corrected"][3]
        print(f"| {g} | {n} | {f(row['old_corrected'])} | {f(row['new_corrected'])} | {100 * dv:+.1f} pp [{100 * dlo:+.1f}, {100 * dhi:+.1f}] | {f(row['old_wrong'])} | {f(row['new_wrong'])} |")
        out[g] = {"n": n, **{k: list(v[:3]) for k, v in row.items()}, "paired_delta": [dv, dlo, dhi]}
    out["running_text"] = running_text(new, old)
    if args.json:
        args.json.write_text(json.dumps(out, indent=1))


RUNNING = [
    # (task, title, [(row label, group key)], column of "wrong/harmful")
    ("noisy_typos", "Running text with typos (3 % per character): the typo word at its word boundary",
     [("all", "all"), ("conv", "slice:conv"), ("formal", "slice:formal"), ("unseen", "slice:unseen"), ("ed:1", "ed:1"), ("ed:2", "ed:2")], 2),
    ("noapos_restore", "Missing apostrophes (contractions typed without the apostrophe)",
     [("all", "all"), ("conv", "slice:conv"), ("formal", "slice:formal"), ("unseen", "slice:unseen")]
     + [(f"family {x}", f"family:{x}") for x in ("nt", "im", "ve", "ll", "d", "re", "s")]
     + [("stem is an ordinary word", "stem:ordinary-word"), ("stem is not a word", "stem:not-a-word")], 2),
]


def running_text(new, old):
    """The two running-text tasks: levels with a document-level interval for each engine and the paired difference."""
    out = {}
    for task, title, rows, wrong_col in RUNNING:
        if task not in new or task not in old:
            continue
        print()
        print(f"{title}")
        print()
        print("| group | n | old fixed | new fixed | paired difference | old wrong | new wrong |")
        print("|---|---|---|---|---|---|---|")
        for label, group in rows:
            def level(items, col):
                recs = [r for r in items[task] if paired.in_group(r, group)]
                if not recs:
                    return None
                return M.mean_ci([r[1] for r in recs], [r[6][col] for r in recs])

            o0, n0, o2, n2 = level(old, 0), level(new, 0), level(old, wrong_col), level(new, wrong_col)
            if n0 is None or o0 is None:
                continue
            pd = paired.paired_delta(old[task], new[task], group, 0)

            def f(t):
                return f"{100 * t[0]:.1f} [{100 * t[1]:.1f}, {100 * t[2]:.1f}]"

            delta = f"{100 * pd[0]:+.1f} pp [{100 * pd[1]:+.1f}, {100 * pd[2]:+.1f}]" if pd else "n/a"
            print(f"| {label} | {n0[3]} | {f(o0)} | {f(n0)} | {delta} | {f(o2)} | {f(n2)} |")
            out[f"{task}/{label}"] = {"n": n0[3], "old": list(o0[:3]), "new": list(n0[:3]), "paired_delta": list(pd[:3]) if pd else None,
                                      "old_wrong": list(o2[:3]), "new_wrong": list(n2[:3])}
    return out


if __name__ == "__main__":
    main()
