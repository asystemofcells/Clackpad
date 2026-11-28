"""The n-gram model builder (scripts/build_ngrams.py) and its Python reference runtime (ngram_runtime.py) on a toy
corpus: tokenisation, the licence gate, smoothing arithmetic, pruning limits, the file format round trip and
determinism. Fast (a few seconds): no benchmark cache is needed."""

import hashlib
import json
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
    tables, _ = B.count_orders(prep.ev, P.weights, P.N, prep.M, prep.drop)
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


class CleaningTest(unittest.TestCase):
    """HTML entities, placeholders, tags and URLs of the corpora must not become words (review fix-up)."""

    def words(self, text, source=None):
        return [w for k, w in B.tokens_of(B.clean_unit(text, source)) if k == "w"]

    def test_entities_are_decoded_not_tokenised(self):
        self.assertEqual(self.words("Me &amp; you"), ["me", "you"])
        self.assertEqual(self.words("don&apos;t go"), ["don't", "go"])
        self.assertEqual(self.words("say &quot;hi&quot;&nbsp;now"), ["say", "hi", "now"])
        self.assertEqual(self.words("Service Center amp; Phone"), ["service", "center", "phone"])

    def test_sms_placeholders(self):
        # <#> stands for a number in the SMS collection: a number token, not the words lt / gt
        self.assertEqual([k for k, _ in B.tokens_of(B.clean_unit("call &lt;#&gt; mins", "sms_uci"))], ["w", "n", "w"])
        self.assertEqual(self.words("refilled by INR &lt;DECIMAL&gt; today"), ["refilled", "by", "inr", "today"])
        self.assertEqual(self.words("find out @ &lt;URL&gt; now"), ["find", "out", "now"])

    def test_urls_emails_and_tags_end_the_sentence_and_leave_no_words(self):
        for text in ("see http://example.com/a?b=c now", "visit www.example.org now", "mail john.smith@gmail.com now", "a <p>b</p> now"):
            kinds = [k for k, _ in B.tokens_of(B.clean_unit(text))]
            self.assertIn("s", kinds, text)
            self.assertTrue(set(self.words(text)) <= {"see", "now", "visit", "mail", "a", "b"}, text)

    def test_a_title_keeps_the_name_in_the_sentence(self):
        self.assertEqual([k for k, _ in B.tokens_of(B.clean_unit("Then Mr. Elton came. He left."))],
                         ["w", "w", "w", "w", "s", "w", "w", "s"])
        # but not a lower-case word after a stop
        self.assertIn("s", [k for k, _ in B.tokens_of(B.clean_unit("see Dr. he said"))])

    def test_the_assistant_is_not_addressed_in_the_assistant_corpora(self):
        self.assertNotIn("assistant", self.words("Hey Assistant, do you know", "hh_rlhf_helpful"))
        self.assertNotIn("open", self.words("Hello Open Assistant, hi", "oasst1"))
        # other sources keep the word (a teaching assistant is a thing)
        self.assertIn("assistant", self.words("my teaching assistant", "c4_en"))


class NamesTest(unittest.TestCase):
    """A name that only the novels and the translation exercises know is not taught by them (review fix-up)."""

    def units(self):
        narrative = ["Then Tom said that Tom was late.", "Tom and Mary left.", "I saw Tom again."] * 40
        chat = ["I think you are right.", "See you at five.", "Monday works for me.", "Tom called me."] * 40
        u = {s: list(chat) for s in B.SHIP_SOURCES}
        for s in B.NARRATIVE_SOURCES:
            u[s] = list(narrative)
        return u

    def test_names_are_found_from_capitalisation_and_i_is_not_one(self):
        u = self.units()
        P = small_params()
        counts = B.capital_counts(u)
        names = B.name_words(B.capital_forms(counts, P.name_min_count, P.cap_min_ratio))
        self.assertIn("tom", names)
        self.assertIn("mary", names)
        self.assertNotIn("i", names)
        self.assertNotIn("i'm", names)
        self.assertNotIn("then", names)

    def test_a_narrative_source_does_not_teach_a_name_but_still_teaches_the_rest(self):
        u = self.units()
        with_drop = B.prepare(u, DICT, small_params())
        without = B.prepare(u, DICT, small_params(drop_narrative_names=False))
        self.assertIn("tom", with_drop.names)
        p_with = float(with_drop.p1[with_drop.wid["tom"]])
        p_without = float(without.p1[without.wid["tom"]])
        self.assertLess(p_with, 0.75 * p_without, "Tom must be less likely when two of six sources stop teaching it")
        self.assertGreater(with_drop.wid["tom"], without.wid["tom"], "... and rank lower in the unigram order")
        # the words around it are still counted from those sources: "late" appears only in the narrative text
        self.assertGreater(float(with_drop.p1[with_drop.wid["late"]]), 0.0)
        self.assertLess(with_drop.wid["late"], without.M)

    def test_the_drop_masks_cover_exactly_the_narrative_sources(self):
        u = self.units()
        prep = B.prepare(u, DICT, small_params())
        self.assertEqual(set(prep.drop), set(B.NARRATIVE_SOURCES))
        mask = prep.drop["gutenberg"]
        self.assertTrue(mask[prep.wid["tom"]])
        self.assertFalse(mask[prep.wid["you"]])
        self.assertFalse(mask[prep.M + B.BOS_OFF])

    def test_windows_ending_in_a_dropped_word_are_left_out_at_every_order(self):
        M = 10
        BOS = M + B.BOS_OFF
        E = np.array([BOS, 1, 2, 3, BOS, 1, 2, 4], dtype=np.int32)
        drop = np.zeros(M + 4, dtype=bool)
        drop[3] = True
        self.assertEqual(len(B.window_codes(E, 1, M)), 6)
        self.assertEqual(len(B.window_codes(E, 1, M, drop)), 5)      # the one target 3
        self.assertEqual(len(B.window_codes(E, 2, M)), 6)            # (BOS 1) (1 2) (2 3) (BOS 1) (1 2) (2 4)
        self.assertEqual(len(B.window_codes(E, 2, M, drop)), 5)
        self.assertEqual(len(B.window_codes(E, 3, M)), 4)
        self.assertEqual(len(B.window_codes(E, 3, M, drop)), 3)


ASSET = B.ASSETS / "ngram_en.bin"
PROV = B.REPO / "scripts" / "ngram_en.provenance.json"


@unittest.skipUnless(ASSET.exists(), "no shipped asset")
class ShippedAssetTest(unittest.TestCase):
    """Properties of the model that is actually in the APK (read through the Python reference runtime)."""

    @classmethod
    def setUpClass(cls):
        cls.m = R.NgramModel(ASSET.read_bytes(), DICT)

    def next(self, text, n=8):
        m = self.m
        return m.rank(m.context_from_events(m.events(text)), "", n)

    def complete(self, text, prefix, n=12):
        m = self.m
        return m.rank(m.context_from_events(m.events(text)), prefix, n)

    def test_the_asset_is_the_one_the_provenance_file_describes(self):
        prov = json.loads(PROV.read_text())
        data = ASSET.read_bytes()
        self.assertEqual(hashlib.sha256(data).hexdigest(), prov["sha256"])
        self.assertEqual(len(data), prov["bytes"])
        self.assertEqual(prov["dict_crc32"], DICT_CRC)
        self.assertLess(len(data), 3_000_000)

    def test_no_markup_artefact_is_a_top_follower_of_any_context_that_names_a_strip(self):
        m = self.m
        banned = {m.wid[w] for w in ("amp", "lt", "gt", "quot", "nbsp", "apos", "decimal") if w in m.wid}
        for n in (2, 3, 4):
            keys, off, bow, ws, q = m.orders[n]
            for i in range(len(keys)):
                a, b = int(off[i]), int(off[i + 1])
                size = b - a
                top = ws[a:min(b, a + (5 if n == 2 else 3))].tolist()     # ("bi" -> "amp", bi-amp, sits at 8 of 8)
                if (n == 2 and size >= 8) or (n > 2 and size >= 5):
                    self.assertFalse(banned & set(top), (n, int(keys[i]), [m.words[x] for x in top]))

    def test_no_corpus_name_leads_the_unigram_order(self):
        m = self.m
        for w in ("tom", "mary", "darcy", "zarathustra", "rochester", "elton", "brownlow", "elinor", "dashwood"):
            if w in m.wid:
                self.assertGreater(m.wid[w], 1500, w)
        # and short prefixes complete to ordinary words
        for p in ("t", "to", "d", "da", "z", "ro", "el", "br"):
            names = {"tom", "mary", "darcy", "zarathustra", "rochester", "elton", "brownlow", "elinor", "dashwood", "tobias", "bruno"}
            self.assertFalse(names & set(self.complete("", p)[:5]), p)
        self.assertNotIn("tom", self.next(""))

    def test_a_determiner_is_followed_by_what_follows_it(self):
        function = {"and", "to", "of", "is", "for", "that", "in", "a"}
        for c in ("the ", "I saw the ", "of the ", "your ", "their ", "her ", "my ", "our "):
            self.assertFalse(function & set(self.next(c)[:5]), (c, self.next(c)))
        for p in ("t", "a", "o"):
            self.assertFalse((function | {"the"}) & set(self.complete("I saw the ", p)[:5]), p)

    def test_a_word_follows_itself_only_when_stored_strongly(self):
        self.assertIn("bye", self.next("bye "))
        self.assertNotIn("the", self.next("the "))
        self.assertNotIn("the", self.complete("the ", "t"))

    def test_a_stop_with_nothing_after_it_is_not_a_sentence_end(self):
        m = self.m
        bos = m.BOS
        self.assertEqual(m.context_from_events(m.events("It works.")), [bos, m.wid["it"], m.wid["works"]])
        self.assertEqual(m.context_from_events(m.events("go to www.")), [m.wid["go"], m.wid["to"], m.wid["www"]])
        self.assertEqual(m.context_from_events(m.events("It works. ")), [bos])
        self.assertEqual(m.context_from_events(m.events('He said "go."')), m.context_from_events(m.events("He said go")))
        self.assertEqual(m.context_from_events(m.events("Ok. hi")), [bos, m.wid["hi"]])


if __name__ == "__main__":
    unittest.main()
