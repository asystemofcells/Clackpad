"""Paired comparison of two glide-bench runs (GlideBenchTest), item by item.

Usage:
    python3 scripts/glide_bench/compare.py OLD.per_item.jsonl.gz NEW.per_item.jsonl.gz

Both files hold the record shape of scripts/prediction_bench/paired.py:
[task, key, doc, slice, src, pooled, [tags], [top1, top3, top4, rr, recall, captured]].
The same item key in both runs is the same word, context and trace (the bench is seeded), so the
difference is bootstrapped over words (the "doc" field) with paired.paired_delta.
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "prediction_bench"))
import paired  # noqa: E402

COLS = ["top1", "top3", "top4", "mrr", "recall"]
GROUPS = ["all", "slice:natural", "slice:stratified", "slice:ambiguous",
          "freq:1-1k", "freq:1k-10k", "freq:10k-50k", "freq:dict-only",
          "len:2", "len:3", "len:4-5", "len:6-8", "len:9+", "double", "mark"]


def main(old_path, new_path):
    old, new = paired.load_items(old_path), paired.load_items(new_path)
    for task in sorted(set(old) & set(new)):
        print(f"## {task}")
        print("| group | " + " | ".join(f"d {c} (95% CI)" for c in COLS) + " | n |")
        print("|---|" + "---:|" * (len(COLS) + 1))
        for g in GROUPS:
            cells, n = [], 0
            for ci, _ in enumerate(COLS):
                r = paired.paired_delta(old[task], new[task], g, ci)
                if r is None:
                    cells.append("-")
                    continue
                v, lo, hi, n, _, _ = r
                cells.append(f"{100 * v:+.1f} ({100 * lo:+.1f}..{100 * hi:+.1f})")
            if n:
                print(f"| {g} | " + " | ".join(cells) + f" | {n} |")
        print()


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
