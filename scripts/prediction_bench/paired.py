"""Paired comparison of two benchmark runs, item by item.

Both runs score the exact same items, so the right test for "did this change help" is a paired one: take
each item's outcome under the new engine minus its outcome under the old engine, and bootstrap the mean of
those differences over DOCUMENTS. The interval of a difference is far tighter than the two intervals of the
levels, because the item-to-item variation (easy and hard words) cancels. Comparing the two levels'
intervals instead (non-overlap) is conservative: with slice intervals of about +/-0.6 points it needs a gap
of over 1.2 points, so a real +0.5 point gain is called "not significant".

`per_item.jsonl.gz` is written by PredictionBenchmarkTest next to metrics.json: one JSON array per line,
[task, key, doc, slice, src, pooled, [tags], [values]]. The key identifies the observation (same item, same
condition) across runs. The group a record belongs to follows the Kotlin Task.summarize rule.
"""

import gzip
import json
from pathlib import Path

import metrics as M


def load_items(path):
    """-> {task: [(key, doc, slice, src, pooled, tags, values), ...]}"""
    out = {}
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            task, key, doc, slc, src, pooled, tags, vals = json.loads(line)
            out.setdefault(task, []).append((key, doc, slc, src, bool(pooled), tags, vals))
    return out


def in_group(rec, group: str) -> bool:
    """Does the record belong to this group key ("all", "slice:conv", "src:sms_uci", a tag, "slice:conv|tag")?"""
    _, _, slc, src, pooled, tags, _ = rec
    if pooled and group in ("all", f"slice:{slc}", f"src:{src}"):
        return True
    return any(group == t or group == f"slice:{slc}|{t}" for t in tags)


def group_map(recs, group: str):
    """{key: (doc, values)} of the records of a group. A key that occurs twice keeps the first occurrence."""
    out = {}
    for r in recs:
        if in_group(r, group):
            out.setdefault(r[0], (r[1], r[6]))
    return out


def paired_delta(old_recs, new_recs, group: str, column: int, den_column=None, iters: int = 1000):
    """Paired difference new - old of a mean (or, with den_column, of a ratio of sums) over the items the two
    runs share. Returns (delta, lo, hi, n_paired, n_old_only, n_new_only) or None when nothing is shared.
    For a ratio the numerators are differenced and the denominator is the new run's (identical in both runs
    for KSR: it is the plain keystroke count of the same text)."""
    a, b = group_map(old_recs, group), group_map(new_recs, group)
    common = [k for k in b if k in a]
    if not common:
        return None
    docs = [b[k][0] for k in common]
    num = [b[k][1][column] - a[k][1][column] for k in common]
    den = [b[k][1][den_column] for k in common] if den_column is not None else [1.0] * len(common)
    v, lo, hi, _, _ = M.cluster_bootstrap_ratio(docs, num, den, iters)
    return v, lo, hi, len(common), len(a) - len(common), len(b) - len(common)
