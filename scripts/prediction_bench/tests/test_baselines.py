"""Baselines: the Kneser-Ney trigram against hand-computed probabilities and a naive
independent implementation, and the Python port of the shipped suggestion path."""

import sys
import unittest
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import baselines  # noqa: E402

SENTS = [["a", "b", "c"], ["a", "b", "c"], ["a", "b", "d"], ["x", "b", "c"]]
WORDS = ["a", "b", "c", "d", "x"]


def build():
    idx = {w: i for i, w in enumerate(WORDS)}
    unk, bos, eos = len(WORDS), len(WORDS) + 1, len(WORDS) + 2
    kn = baselines.KNTrigram(baselines.encode_sentences(SENTS, idx, unk, bos, eos), WORDS, unk, bos, eos)
    return kn, idx, bos, eos


def naive_kn(sents, words):
    """A direct dict implementation of interpolated Kneser-Ney (trigram, bigram, unigram continuation)."""
    BOS, EOS = "<s>", "</s>"
    c3 = Counter()
    for s in sents:
        seq = [BOS, BOS] + s + [EOS]
        for i in range(2, len(seq)):
            c3[(seq[i - 2], seq[i - 1], seq[i])] += 1
    n1 = sum(1 for v in c3.values() if v == 1)
    n2 = sum(1 for v in c3.values() if v == 2)
    d3 = n1 / (n1 + 2 * n2)
    cont2 = Counter()                      # N1+(. v w)
    for (u, v, w) in c3:
        cont2[(v, w)] += 1
    m1 = sum(1 for v in cont2.values() if v == 1)
    m2 = sum(1 for v in cont2.values() if v == 2)
    d2 = m1 / (m1 + 2 * m2)
    cont1 = Counter()                      # N1+(. w)
    for (v, w) in cont2:
        cont1[w] += 1
    tot1 = sum(cont1.values())
    tri_ctx = defaultdict(list)
    for (u, v, w), c in c3.items():
        tri_ctx[(u, v)].append((w, c))
    bi_ctx = defaultdict(list)
    for (v, w), c in cont2.items():
        bi_ctx[v].append((w, c))

    def p1(w):
        return cont1[w] / tot1

    def p2(w, v):
        if v not in bi_ctx:
            return p1(w)
        tot = sum(c for _, c in bi_ctx[v])
        return max(cont2[(v, w)] - d2, 0) / tot + d2 * len(bi_ctx[v]) / tot * p1(w)

    def p3(w, u, v):
        if (u, v) not in tri_ctx:
            return p2(w, v)
        tot = sum(c for _, c in tri_ctx[(u, v)])
        return max(c3[(u, v, w)] - d3, 0) / tot + d3 * len(tri_ctx[(u, v)]) / tot * p2(w, v)

    return p3


class KneserNey(unittest.TestCase):
    def test_discounts(self):
        kn, *_ = build()
        # trigram types with count 1: (a b d) (b d </s>) (<s> <s> x) (<s> x b) (x b c) = 5; count 2: (a b c) = 1
        self.assertAlmostEqual(kn.d3, 5 / 7)
        # bigram continuation counts: (b c) = 2, seven others = 1
        self.assertAlmostEqual(kn.d2, 7 / 9)

    def test_hand_computed_probabilities(self):
        kn, idx, bos, eos = build()
        a, b, c, d = idx["a"], idx["b"], idx["c"], idx["d"]
        # P(c | a b) = (2 - 5/7)/3 + (5/7 * 2/3) * P2(c|b),  P2(c|b) = 17/36   ->  247/378
        self.assertAlmostEqual(kn.prob(a, b, c), 247 / 378, places=12)
        # P(d | a b) = (1 - 5/7)/3 + (10/21) * P2(d|b),      P2(d|b) = 5/36    ->  61/378
        self.assertAlmostEqual(kn.prob(a, b, d), 61 / 378, places=12)
        # P(a | a b): never seen after "a b": (10/21) * P2(a|b) = (10/21) * (14/27 * 1/8) -> 5/162
        self.assertAlmostEqual(kn.prob(a, b, a), 5 / 162, places=12)
        # unigram continuation: P1(c) = N1+(. c) / N1+(. .) = 1/8
        self.assertAlmostEqual(kn.p1(c), 1 / 8)

    def test_matches_a_naive_independent_implementation(self):
        kn, idx, bos, eos = build()
        p3 = naive_kn(SENTS, WORDS)
        names = {bos: "<s>", eos: "</s>"}
        names.update({i: w for w, i in idx.items()})
        for u in [bos, idx["a"], idx["b"], idx["x"], idx["c"]]:
            for v in [bos, idx["a"], idx["b"], idx["x"], idx["c"], idx["d"]]:
                for w in list(idx.values()) + [eos]:
                    self.assertAlmostEqual(kn.prob(u, v, w), p3(names[w], names[u], names[v]), places=12, msg=(u, v, w))

    def test_distribution_sums_to_about_one(self):
        kn, idx, bos, eos = build()
        total = sum(kn.prob(idx["a"], idx["b"], w) for w in list(idx.values()) + [eos])
        self.assertAlmostEqual(total, 1.0, places=9)

    def test_ranking_is_by_probability_and_prefix_filters(self):
        kn, idx, bos, eos = build()
        top = kn.scores(idx["a"], idx["b"], "", 3)
        self.assertEqual([kn.words[i] for i in top[:2]], ["c", "d"])       # 0.653 > 0.161
        # with a prefix only words that extend it are offered; here only 'c' starts with c
        self.assertEqual([kn.words[i] for i in kn.scores(idx["a"], idx["b"], "c", 3)], [])   # 'c' is not longer than prefix 'c'

    def test_text_context(self):
        kn, idx, bos, eos = build()
        self.assertEqual(kn.ctx_ids("a b ")[0:2], (idx["a"], idx["b"]))
        self.assertEqual(kn.ctx_ids("a b. "), (bos, bos))                   # a sentence end resets the context
        self.assertEqual(kn.ctx_ids(""), (bos, bos))


class TaskPooling(unittest.TestCase):
    """Records that re-ask the same target (context sweep, typed letters) must not enter the pooled rows."""

    def test_unpooled_records_only_join_their_tag_groups(self):
        import run_baselines as R
        t = R.Task(["top1"])
        t.add("d1", "conv", "sms", ["ctx:n=1"], 1.0)                       # pooled
        t.add("d1", "conv", "sms", ["sweep:n=2"], 0.0, pooled=False)       # same target again, unpooled
        t.add("d2", "formal", "c4", ["ctx:n=1"], 0.0)                      # pooled
        g = t.summarize(iters=50)["groups"]
        self.assertEqual(g["all"]["n"], 2)
        self.assertAlmostEqual(g["all"]["top1"]["v"], 0.5)
        self.assertEqual(g["slice:conv"]["n"], 1)
        self.assertEqual(g["sweep:n=2"]["n"], 1)
        self.assertNotIn("slice:conv|sweep:n=2", ["all"])
        self.assertEqual(g["slice:conv|sweep:n=2"]["n"], 1)


class NorvigDeterminism(unittest.TestCase):
    """Equally frequent candidates used to be ordered by set iteration, i.e. by hash randomisation."""

    def test_ties_break_alphabetically(self):
        c = baselines.NorvigCorrector({"cut": 5, "cot": 5, "cat": 5, "cit": 5, "cats": 1})
        self.assertEqual(c("cxt"), "cat")

    def test_same_answer_under_different_hash_seeds(self):
        import os
        import subprocess
        code = ("import sys; sys.path.insert(0, %r); import baselines; "
                "c = baselines.NorvigCorrector({'cut': 5, 'cot': 5, 'cat': 5, 'cit': 5, 'bat': 5}); print(c('cxt'), c('bzt'))"
                % str(Path(__file__).resolve().parents[1]))
        outs = {subprocess.run([sys.executable, "-c", code], env={**os.environ, "PYTHONHASHSEED": str(seed)},
                               capture_output=True, text=True, check=True).stdout for seed in (1, 2, 3, 4)}
        self.assertEqual(len(outs), 1, outs)


class Intervals(unittest.TestCase):
    """KSR carries its own interval, boundary proportions get a Wilson interval, thin clusters are flagged."""

    def test_ksr_ratio_has_an_interval_over_documents(self):
        import run_baselines as R
        t = R.Task(["saved", "plain"], ratios=[("ksr", 0, 1)])
        # doc a: 2 of 10 keys saved twice; doc b: 4 of 10; doc c: 0 of 20  ->  KSR = (2 + 2 + 4 + 0) / (10 + 10 + 10 + 20) = 0.16
        for doc, saved, plain in (("a", 2.0, 10.0), ("a", 2.0, 10.0), ("b", 4.0, 10.0), ("c", 0.0, 20.0)):
            t.add(doc, "conv", "sms", [], saved, plain)
        g = t.summarize(iters=200)["groups"]["all"]
        self.assertAlmostEqual(g["ksr"]["v"], 8 / 50)
        self.assertLess(g["ksr"]["lo"], g["ksr"]["v"])
        self.assertGreater(g["ksr"]["hi"], g["ksr"]["v"])
        self.assertEqual(g["docs"], 3)

    def test_zero_events_get_a_wilson_bound_not_a_point(self):
        import run_baselines as R
        t = R.Task(["changed"])
        for i in range(300):
            t.add(f"d{i % 7}", "conv", "sms", [], 0.0)
        g = t.summarize(iters=50)["groups"]["all"]
        self.assertEqual(g["changed"]["v"], 0.0)
        self.assertEqual(g["changed"]["lo"], 0.0)
        self.assertAlmostEqual(g["changed"]["hi"], 1.959964 ** 2 / (300 + 1.959964 ** 2), places=5)
        self.assertEqual(g["wilson"], ["changed"])

    def test_effective_documents_and_the_dagger(self):
        import run_baselines as R
        t = R.Task(["hit"])
        for i in range(60):
            t.add("one-long-book", "formal", "gutenberg", [], float(i % 2))     # 60 items in one document ...
        for i in range(5):
            t.add(f"w{i}", "formal", "gutenberg", [], 1.0)                      # ... and 5 singletons
        g = t.summarize(iters=50)["groups"]["all"]
        self.assertAlmostEqual(g["eff_docs"], 65 ** 2 / (60 ** 2 + 5), places=1)
        self.assertLess(g["eff_docs"], R.FEW_CLUSTERS)
        self.assertTrue(R._p(g, "hit").endswith("†"))


class AppPort(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = baselines.AppModel()
        cls.freq = baselines.AppModel(use_bigrams=False, closest=False)

    def test_prev_word_matches_the_engine_rule(self):
        pw = baselines.AppModel.prev_word
        self.assertEqual(pw("see you "), "you")
        self.assertEqual(pw("Hello, "), "hello")
        self.assertEqual(pw(""), "")
        self.assertEqual(pw("don't "), "t")           # the apostrophe splits the letter run: a real engine quirk
        self.assertEqual(pw("12345 "), "")

    def test_rest_state(self):
        self.assertEqual(self.freq.candidates("", ""), baselines.REST)
        out = self.app.candidates("thank ", "")
        self.assertEqual(len(out), 8)
        self.assertEqual(len(set(out)), 8)

    def test_prefix_scan_is_frequency_ordered_and_longer_than_the_prefix(self):
        out = self.freq.candidates("", "th")
        self.assertEqual(out[0], "the")
        self.assertTrue(all(w.startswith("th") and len(w) > 2 for w in out))
        self.assertLessEqual(len(out), 12)
        ranks = [self.app.words.index(w) for w in out]
        self.assertEqual(ranks, sorted(ranks))

    def test_with_a_prefix_typed_the_shipped_engine_keys_the_bigram_on_the_prefix_itself(self):
        # ctx_bug reproduces NativeTypingEngine.candidates: the "previous word" is read from the text
        # before the cursor INCLUDING the half-typed word, so the context before it is ignored.
        shipped, intended = self.app, baselines.AppModel(ctx_bug=False)
        self.assertEqual(shipped.candidates("see you ", "t"), shipped.candidates("", "t"))
        self.assertEqual(shipped.candidates("see you ", ""), intended.candidates("see you ", ""))   # empty prefix: same
        self.assertEqual(intended.prev_word("see you "), "you")
        self.assertEqual(shipped.prev_word("see you " + "t"), "t")

    def test_fat_finger_chip_only_for_unknown_prefixes_of_three_or_more(self):
        key_adj = baselines.parse_key_adj()
        self.assertEqual(key_adj["q"], "was")
        self.assertEqual(key_adj["z"], "asx")
        known = self.app.candidates("", "the")          # "the" is a word: no chip, plain frequency scan
        self.assertTrue(all(w.startswith("the") and len(w) > 3 for w in known))
        unknown = self.app.candidates("", "thw")        # "thw" is not a word: the closest same-length word is offered first
        self.assertEqual(unknown[0], self.app.fat_finger_fix("thw"))
        self.assertTrue(self.app.is_adj_sub("thw", unknown[0]))
        short = self.app.candidates("", "zq")           # two letters: no chip even for a non-word
        self.assertTrue(all(w.startswith("zq") for w in short))


if __name__ == "__main__":
    unittest.main()
