"""The n-gram model builder (scripts/build_ngrams.py) and its Python reference runtime (ngram_runtime.py) on a toy
corpus: tokenisation, the licence gate, smoothing arithmetic, pruning limits, the file format round trip and
determinism. Fast (a few seconds): no benchmark cache is needed."""

import sys
import tempfile
import unittest
import zlib
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1]))   # scripts/
sys.path.insert(0, str(HERE.parent))       # scripts/prediction_bench/

import build_ngrams as B  # noqa: E402
import ngram_runtime as R  # noqa: E402

DICT = B.read_dictionary()
DICT_CRC = zlib.crc32((B.ASSETS / "dict_full_en.txt").read_bytes())


def toy_units():
    """Six sources (the builder wants all of them); 'thank you very much' is the dominant phrase."""
    base = (["Thank you very much.", "Thank you so much!", "Thank you for the help.", "Good morning, how are you?",
             "I love you, and I am happy.", "Let me know what you think.", "See you at 5 pm.", "Don't forget the milk."] * 12)
    return {s: list(base) for s in B.SHIP_SOURCES}


def small_params(**kw):
    p = B.Params(M=500, theta={2: 0.0, 3: 0.0, 4: 0.0}, K={2: 50, 3: 20, 4: 10}, ctx_gain={2: 0.0, 3: 0.0, 4: 0.0},
                 D={2: 0.5, 3: 0.5, 4: 0.5}, cap_min_count=3, cap_min_ratio=0.9)
    for k, v in kw.items():
        setattr(p, k, v)
    return p


def build_toy(**kw):
    P = small_params(**kw)
    units = toy_units()
    prep = B.prepare(units, DICT, P)
    tables, _ = B.count_orders(prep.ev, P.weights, P.N, prep.M)
    data, sparse, q1, cases = B.finish(prep, tables, P, units, DICT, DICT_CRC)
    return P, prep, tables, data, sparse, q1, cases


class TokenisationTest(unittest.TestCase):
    def kinds(self, text):
        return [(k, w) for k, w in B.tokens_of(text)]

    def test_words_numbers_commas_and_stops(self):
        self.assertEqual(
            self.kinds("Hey, don't go. It's 5.30pm!"),
            [("w", "hey"), ("c", None), ("w", "don't"), ("w", "go"), ("s", None), ("w", "it's"), ("n", None), ("w", "pm"), ("s", None)],
        )

    def test_runs_of_stops_are_one_and_other_punctuation_is_transparent(self):
        self.assertEqual(self.kinds("what?!... (really) \"yes\" - ok"),
                         [("w", "what"), ("s", None), ("w", "really"), ("w", "yes"), ("w", "ok")])

    def test_numbers_with_separators_are_one_token(self):
        self.assertEqual(self.kinds("1,000.50 and 3"), [("n", None), ("w", "and"), ("n", None)])


class LicenceGateTest(unittest.TestCase):
    def write(self, source):
        d = tempfile.mkdtemp()
        (Path(d) / "derived").mkdir()
        (Path(d) / "derived" / "train_units.tsv").write_text(f"{source}\tdoc1\tHello there.\n", encoding="utf-8")
        return Path(d)

    def test_eval_only_sources_are_refused_by_name(self):
        for src in B.EVAL_ONLY_SOURCES:
            with self.assertRaises(SystemExit, msg=src):
                B.read_train(self.write(src))

    def test_unknown_sources_are_refused_too(self):
        with self.assertRaises(SystemExit):
            B.read_train(self.write("some_scraped_forum"))

    def test_ship_sources_are_accepted(self):
        for src in B.SHIP_SOURCES:
            self.assertEqual(B.read_train(self.write(src))[src], ["Hello there."])

    def test_the_ship_list_matches_the_ledger(self):
        # the licence ledger in docs/PREDICTION_BENCHMARK.md section 3 marks exactly these as 'ship'
        self.assertEqual(set(B.SHIP_SOURCES), {"sms_uci", "oasst1", "hh_rlhf_helpful", "tatoeba_eng", "c4_en", "gutenberg"})
        self.assertFalse(set(B.SHIP_SOURCES) & set(B.EVAL_ONLY_SOURCES))


class CountingTest(unittest.TestCase):
    def test_windows_never_cross_a_sentence_start(self):
        M = 10
        BOS = M + B.BOS_OFF
        E = np.array([BOS, 1, 2, BOS, 3, 4, 5], dtype=np.int32)
        codes = B.window_codes(E, 3, M)
        got = sorted(int(c) for c in codes)
        # (BOS,1,2) is a window; (1,2,BOS) and (2,BOS,3) are not; (BOS,3,4) and (3,4,5) are
        want = sorted(int(a) << 32 | int(b) << 16 | int(c) for a, b, c in [(BOS, 1, 2), (BOS, 3, 4), (3, 4, 5)])
        self.assertEqual(got, want)

    def test_targets_are_words_only(self):
        M = 10
        E = np.array([M, 1, M + 1, 2, M + 2], dtype=np.int32)    # <s> 1 <comma> 2 <num>
        self.assertEqual(len(B.window_codes(E, 1, M)), 2)         # only the two words are targets


class SmoothingTest(unittest.TestCase):
    def test_interpolated_kn_is_a_distribution(self):
        P, prep, tables, data, sparse, q1, cases = build_toy()
        kn = B.kneser_ney(tables, prep.p1, P)
        t = kn[2]
        # for every context: sum over stored entries of p_n + gamma * (1 - sum of the lower-order p of those entries) == 1
        ctx = t.codes >> np.uint64(16)
        for c in np.unique(ctx)[:50]:
            m = ctx == c
            self.assertAlmostEqual(float(t.p[m].sum() + t.gam_entry[m][0] * (1.0 - t.plow[m].sum())), 1.0, places=9)

    def test_unigram_probabilities_sum_to_one_and_ids_are_ranks(self):
        P, prep, *_ = build_toy()
        self.assertAlmostEqual(float(prep.p1.sum()), 1.0, places=9)
        self.assertTrue((np.diff(prep.p1) <= 1e-15).all(), "ids must be sorted by unigram probability, descending")


class FormatRoundTripTest(unittest.TestCase):
    def test_the_reference_runtime_reads_what_the_builder_wrote(self):
        P, prep, tables, data, sparse, q1, cases = build_toy()
        self.assertEqual(len(data), B.estimate_size(sparse, prep.M, extras=[w for w in prep.words if w not in set(DICT)], n_case=len(cases)))
        m = R.NgramModel(data, DICT)
        self.assertEqual(m.words, prep.words)
        self.assertEqual(m.M, prep.M)
        for n in (2, 3, 4):
            self.assertEqual(m.n_ctx[n], len(sparse[n].keys))
            self.assertEqual(m.n_ent[n], len(sparse[n].ws))

    def test_a_context_predicts_what_followed_it(self):
        P, prep, tables, data, sparse, q1, cases = build_toy()
        m = R.NgramModel(data, DICT)
        ctx = m.context_from_events(m.events("thank you "))
        out = m.rank(ctx, "", 8)
        self.assertIn(out[0], ("very", "so", "for"))
        self.assertEqual(m.rank(m.context_from_events(m.events("let me ")), "", 3)[0], "know")
        self.assertEqual(m.rank(m.context_from_events(m.events("good ")), "m", 5)[0], "morning")

    def test_pruning_limits_are_respected(self):
        P, prep, tables, data, sparse, q1, cases = build_toy(K={2: 3, 3: 2, 4: 1})
        for n, cap in ((2, 3), (3, 2), (4, 1)):
            self.assertLessEqual(int(sparse[n].cnt.max()), cap)
        self.assertTrue((np.diff(sparse[2].keys.astype(np.int64)) > 0).all(), "context keys must be ascending")

    def test_unigram_scores_are_monotone_and_entries_are_strongest_first(self):
        P, prep, tables, data, sparse, q1, cases = build_toy()
        self.assertTrue((np.diff(q1.astype(int)) >= 0).all())
        sp = sparse[2]
        off = np.concatenate([[0], np.cumsum(sp.cnt)])
        for i in range(min(len(sp.keys), 100)):
            qs = sp.q[off[i]:off[i + 1]].astype(int)
            self.assertTrue((np.diff(qs) >= 0).all())

    def test_the_build_is_deterministic(self):
        a = build_toy()[3]
        b = build_toy()[3]
        self.assertEqual(a, b)

    def test_a_dictionary_it_was_not_built_for_is_rejected(self):
        data = build_toy()[3]
        with self.assertRaises(ValueError):
            R.NgramModel(data, DICT[:-1])

    def test_capitalisation_forms_follow_the_text(self):
        P = small_params()
        units = {s: ["I think Tom said I am late.", "Then I saw Tom again.", "Tom and I left."] * 10 for s in B.SHIP_SOURCES}
        prep = B.prepare(units, DICT, P)
        cases = B.casing_forms(units, prep.wid, P)
        self.assertEqual(cases.get(prep.wid["i"]), 1)
        self.assertEqual(cases.get(prep.wid["tom"]), 1)
        self.assertNotIn(prep.wid["then"], cases)    # only ever sentence-initial here: no evidence either way


if __name__ == "__main__":
    unittest.main()
