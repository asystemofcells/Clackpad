"""Metric code on toy cases with hand-computed answers. Mirrors
PredictionBenchMetricsTest.kt: the same cases, the same arithmetic."""

import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import metrics as M  # noqa: E402


class RankMetrics(unittest.TestCase):
    def test_rank_of(self):
        lst = ["the", "and", "don't", "you"]
        self.assertEqual(M.rank_of("The", lst), 1)
        self.assertEqual(M.rank_of("don’t", lst), 3)       # curly apostrophe folded
        self.assertEqual(M.rank_of("cat", lst), 0)
        self.assertEqual(M.rank_of("I", ["i", "am"], exact_case=True), 0)
        self.assertEqual(M.rank_of("i", ["i", "am"], exact_case=True), 1)

    def test_hit_rates_and_mrr(self):
        ranks = [1, 0, 3, 2]
        self.assertAlmostEqual(sum(M.hit_at(r, 1) for r in ranks) / 4, 0.25)      # only rank 1
        self.assertAlmostEqual(sum(M.hit_at(r, 3) for r in ranks) / 4, 0.75)      # ranks 1, 3, 2
        # MRR@8 = (1 + 0 + 1/3 + 1/2) / 4
        self.assertAlmostEqual(sum(M.reciprocal_rank(r, 8) for r in ranks) / 4, (1 + 1 / 3 + 0.5) / 4)
        # cut at 2 entries the rank-3 hit no longer counts: (1 + 0 + 0 + 1/2) / 4 = 0.375
        self.assertAlmostEqual(sum(M.reciprocal_rank(r, 2) for r in ranks) / 4, 0.375)

    def test_ksr(self):
        self.assertAlmostEqual(M.ksr(7, 10), 0.3)
        self.assertAlmostEqual(M.ksr(10, 10), 0.0)
        self.assertAlmostEqual(M.ksr(11, 10), -0.1)
        self.assertEqual(M.ksr(0, 0), 0.0)

    def test_percentile_nearest_rank(self):
        s = [5, 1, 4, 2, 3]
        self.assertEqual(M.percentile(s, 50), 3)   # ceil(0.5*5) = 3rd smallest
        self.assertEqual(M.percentile(s, 95), 5)   # ceil(4.75) = 5th
        self.assertEqual(M.percentile(s, 0), 1)
        self.assertEqual(M.percentile([], 50), 0)
        self.assertEqual(s, [5, 1, 4, 2, 3])        # input untouched


class Bootstrap(unittest.TestCase):
    def test_constant(self):
        v, lo, hi, n, d = M.cluster_bootstrap_mean(["a", "a", "b", "c"], [1.0] * 4)
        self.assertEqual((v, lo, hi, n, d), (1.0, 1.0, 1.0, 4, 3))

    def test_two_documents_interval_is_exactly_zero_to_one(self):
        # docs a=[1,1], b=[0,0]: (a,a)=1, (a,b)=(b,a)=0.5, (b,b)=0 with probabilities 1/4, 1/2, 1/4
        v, lo, hi, _, _ = M.cluster_bootstrap_mean(["a", "a", "b", "b"], [1.0, 1.0, 0.0, 0.0])
        self.assertAlmostEqual(v, 0.5)
        self.assertEqual((lo, hi), (0.0, 1.0))

    def test_ratio_is_sum_over_sum(self):
        v, *_ = M.cluster_bootstrap_ratio(["a", "b"], [1.0, 2.0], [2.0, 2.0])
        self.assertAlmostEqual(v, 0.75)

    def test_deterministic_and_degenerate(self):
        docs = [f"d{i % 8}" for i in range(40)]
        vals = [1.0 if i % 3 == 0 else 0.0 for i in range(40)]
        self.assertEqual(M.cluster_bootstrap_mean(docs, vals), M.cluster_bootstrap_mean(docs, vals))
        one = M.cluster_bootstrap_mean(["x", "x"], [1.0, 0.0])
        self.assertEqual(one[:3], (0.5, 0.5, 0.5))
        self.assertTrue(math.isnan(M.cluster_bootstrap_mean([], [])[0]))


class Context(unittest.TestCase):
    def test_truncate_ctx(self):
        self.assertEqual(M.truncate_ctx("how are you doing ", 2), "you doing ")
        self.assertEqual(M.truncate_ctx("how are you doing ", 0), "")
        self.assertEqual(M.truncate_ctx("Hi, how are you ", 3), "how are you ")
        self.assertEqual(M.truncate_ctx("Hi, how ", 5), "Hi, how ")
        self.assertEqual(M.truncate_ctx("please don't stop ", 2), "don't stop ")


class Toy(M.Surface):
    """Dictionary order = rank. strip = first three words extending the typed prefix."""

    DICT = ["the", "that", "cat", "car", "cart"]

    def __init__(self, autocorrect=False, comma_auto_space=False):
        self.field = ""
        self.prefix = ""
        self.last_from = None
        self.autocorrect = autocorrect
        self.comma_auto_space = comma_auto_space

    def type_char(self, c, idx):
        self.field += c
        if c.isalpha():
            self.prefix += c
        else:
            if self.autocorrect and c == " " and self.prefix == "teh":
                self.field = self.field[:-4] + "the "
                self.last_from = "teh"
            self.prefix = ""
            if self.comma_auto_space and c == ",":
                self.field += " "

    def strip(self):
        return [w for w in self.DICT if len(w) > len(self.prefix) and w.startswith(self.prefix)][:3]

    def tap(self, index):
        w = self.strip()[index]
        self.field = self.field[: len(self.field) - len(self.prefix)] + w + " "
        self.prefix = ""

    def backspace(self):
        if self.last_from and self.field.endswith("the "):
            self.field = self.field[:-4] + self.last_from + " "
            self.last_from = None
            return
        self.field = self.field[:-1]
        if self.prefix:
            self.prefix = self.prefix[:-1]

    def text(self):
        return self.field


class KsrUserModel(unittest.TestCase):
    def test_two_taps_for_the_cat(self):
        r = M.run_ksr("the cat", Toy())
        self.assertEqual((r["keys"], r["plain_keys"], r["taps"], r["undos"]), (2, 7, 2, 0))
        self.assertTrue(r["final_ok"])

    def test_cart_needs_a_letter_with_three_slots_and_gains_nothing_with_one(self):
        self.assertEqual(M.run_ksr("cart", Toy(), k=3)["keys"], 2)
        self.assertEqual(M.run_ksr("cart", Toy(), k=1)["keys"], 4)

    def test_punctuation_after_a_tap_costs_a_backspace(self):
        r = M.run_ksr("cat.", Toy())
        self.assertEqual((r["keys"], r["plain_keys"]), (3, 4))
        self.assertTrue(r["final_ok"])
        self.assertAlmostEqual(M.ksr(r["keys"], r["plain_keys"]), 0.25)

    def test_unwanted_autocorrect_costs_one_undo(self):
        r = M.run_ksr("teh x", Toy(autocorrect=True))
        self.assertEqual((r["undos"], r["keys"]), (1, 6))
        self.assertTrue(r["final_ok"])

    def test_comma_auto_space(self):
        r = M.run_ksr("a, b", Toy(comma_auto_space=True))
        self.assertEqual((r["keys"], r["plain_keys"]), (3, 3))
        self.assertTrue(r["final_ok"])


if __name__ == "__main__":
    unittest.main()
