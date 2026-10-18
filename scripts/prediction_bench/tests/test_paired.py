"""Paired comparison of two runs (paired.py) and the comparison tool built on it."""

import gzip
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import metrics as M  # noqa: E402
import paired  # noqa: E402


def write_items(path, rows):
    with gzip.open(path, "wt", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r) + "\n")


def toy(old_fn, new_fn):
    """20 documents of 10 items; document d has a base rate that varies from 0 to 0.9, so the LEVEL
    intervals are wide while a change that adds one hit per document is exactly +10 points."""
    old, new = [], []
    for d in range(20):
        for j in range(10):
            key = f"t{d}#{j}"
            old.append(["toy", key, f"doc{d}", "conv", "sms", 1, ["cat:a"] if j % 2 else [], [old_fn(d, j)]])
            new.append(["toy", key, f"doc{d}", "conv", "sms", 1, ["cat:a"] if j % 2 else [], [new_fn(d, j)]])
    return old, new


class Paired(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def load(self, old_rows, new_rows):
        write_items(self.dir / "old.gz", old_rows)
        write_items(self.dir / "new.gz", new_rows)
        return paired.load_items(self.dir / "old.gz")["toy"], paired.load_items(self.dir / "new.gz")["toy"]

    def test_a_uniform_gain_is_significant_when_the_level_intervals_overlap(self):
        old_rows, new_rows = toy(lambda d, j: 1.0 if j < d % 10 else 0.0, lambda d, j: 1.0 if (j < d % 10 or j == 9) else 0.0)
        old, new = self.load(old_rows, new_rows)
        # old mean 0.45, new mean 0.55: the level intervals overlap ...
        docs = [r[1] for r in old]
        lo_old = M.mean_ci(docs, [r[6][0] for r in old])
        lo_new = M.mean_ci(docs, [r[6][0] for r in new])
        self.assertLess(lo_new[1], lo_old[2])
        # ... but the paired difference is exactly +0.10 in every document
        delta, lo, hi, n, only_old, only_new = paired.paired_delta(old, new, "all", 0)
        self.assertAlmostEqual(delta, 0.1)
        self.assertAlmostEqual(lo, 0.1)
        self.assertAlmostEqual(hi, 0.1)
        self.assertEqual((n, only_old, only_new), (200, 0, 0))

    def test_groups_follow_the_kotlin_rule(self):
        old_rows, new_rows = toy(lambda d, j: 0.0, lambda d, j: 1.0)
        old, new = self.load(old_rows, new_rows)
        self.assertEqual(paired.paired_delta(old, new, "cat:a", 0)[3], 100)               # odd items carry the tag
        self.assertEqual(paired.paired_delta(old, new, "slice:conv|cat:a", 0)[3], 100)
        self.assertEqual(paired.paired_delta(old, new, "src:sms", 0)[3], 200)
        self.assertIsNone(paired.paired_delta(old, new, "slice:formal", 0))
        # an unpooled record joins its tag groups only
        rec = ("k", "d", "conv", "sms", False, ["sweep:n=2"], [1.0])
        self.assertFalse(paired.in_group(rec, "all"))
        self.assertTrue(paired.in_group(rec, "sweep:n=2"))
        self.assertTrue(paired.in_group(rec, "slice:conv|sweep:n=2"))

    def test_unmatched_observations_are_counted_and_left_out(self):
        old_rows, new_rows = toy(lambda d, j: 0.0, lambda d, j: 1.0)
        new_rows = new_rows[:-3] + [["toy", "brand-new", "doc0", "conv", "sms", 1, [], [1.0]]]
        old, new = self.load(old_rows, new_rows)
        delta, _, _, n, only_old, only_new = paired.paired_delta(old, new, "all", 0)
        self.assertEqual((n, only_old, only_new), (197, 3, 1))
        self.assertAlmostEqual(delta, 1.0)

    def test_ratio_of_sums_for_ksr(self):
        # two units, plain keys 10 and 20; saved 2 -> 3 and 4 -> 4: ((3-2) + (4-4)) / (10 + 20) = 1/30
        old = [("a", "u1", "conv", "sms", True, [], [2.0, 10.0]), ("b", "u2", "conv", "sms", True, [], [4.0, 20.0])]
        new = [("a", "u1", "conv", "sms", True, [], [3.0, 10.0]), ("b", "u2", "conv", "sms", True, [], [4.0, 20.0])]
        delta, *_ = paired.paired_delta(old, new, "all", 0, den_column=1)
        self.assertAlmostEqual(delta, 1 / 30)


if __name__ == "__main__":
    unittest.main()
