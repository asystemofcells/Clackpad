"""Round 19 tools: noisy running text, apostrophe-stripped text, the casing miner's selection rules, the baseline scorer's word-level metrics."""

import sys
import unittest
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import ac_baselines  # noqa: E402
import make_noapos_text  # noqa: E402
import make_noisy_text  # noqa: E402
import mine_casing  # noqa: E402


class NoisyText(unittest.TestCase):
    TEXT = "Please send the report to Alice by 5pm, NASA says http://example.com/page is down."

    def test_edits_describe_the_typed_text(self):
        typed, edits = make_noisy_text.noisy(self.TEXT, 0.25, "dev", "u1")
        self.assertTrue(edits, "a 25 % per-character rate must corrupt something in 14 words")
        for start, end, gold, tw, ed in edits:
            self.assertEqual(typed[start:end], tw)
            self.assertNotEqual(tw.lower(), gold.lower())
            self.assertGreaterEqual(ed, 1)
        # what is not an edit is untouched: put the golds back and the original comes out
        out = typed
        for start, end, gold, tw, ed in sorted(edits, reverse=True):
            out = out[:start] + gold + out[end:]
        self.assertEqual(out, self.TEXT)

    def test_deterministic_and_seeded_per_unit(self):
        a = make_noisy_text.noisy(self.TEXT, 0.25, "dev", "u1")
        self.assertEqual(a, make_noisy_text.noisy(self.TEXT, 0.25, "dev", "u1"))
        self.assertNotEqual(a, make_noisy_text.noisy(self.TEXT, 0.25, "dev", "u2"))
        self.assertNotEqual(a, make_noisy_text.noisy(self.TEXT, 0.25, "test", "u1"))

    def test_all_caps_numbers_urls_and_short_words_are_left_alone(self):
        typed, edits = make_noisy_text.noisy(self.TEXT, 0.9, "dev", "u3")
        golds = {e[2] for e in edits}
        self.assertNotIn("NASA", golds)
        self.assertNotIn("by", golds)          # two letters
        self.assertIn("5pm", typed)            # not a plain alphabetic word
        self.assertTrue(typed.endswith("."))   # punctuation survives (the words around it may not)
        self.assertIn("://", typed)

    def test_capitalised_words_keep_their_capital(self):
        for seed in range(40):
            typed, edits = make_noisy_text.noisy("Alice Brown met Carol Davies", 0.5, "dev", f"c{seed}")
            for start, end, gold, tw, ed in edits:
                self.assertEqual(tw[0].isupper(), gold[0].isupper())


class NoApostropheText(unittest.TestCase):
    TEXT = "I'm sure it's fine, but they don't know that we'll go; its roof is red and she said we're late. DON'T SHOUT. John's car, o'clock."

    def test_edits_describe_the_typed_text_and_put_the_original_back(self):
        typed, edits = make_noapos_text.strip_text(self.TEXT)
        golds = [e[2] for e in edits]
        self.assertEqual(golds, ["I'm", "it's", "don't", "we'll", "we're"])
        out = typed
        for start, end, gold, tw, fam, ordinary in sorted(edits, reverse=True):
            self.assertEqual(typed[start:end], tw)
            self.assertEqual(tw, gold.replace("'", ""))
            out = out[:start] + gold + out[end:]
        self.assertEqual(out, self.TEXT)

    def test_families_and_ordinary_word_stems(self):
        _, edits = make_noapos_text.strip_text(self.TEXT)
        by = {e[2]: (e[4], e[5]) for e in edits}
        self.assertEqual(by["I'm"], ("im", 0))
        self.assertEqual(by["don't"], ("nt", 0))
        self.assertEqual(by["it's"], ("s", 1))      # "its" is an ordinary word
        self.assertEqual(by["we'll"], ("ll", 1))    # "well" too
        self.assertEqual(by["we're"], ("re", 1))    # "were" too

    def test_possessives_all_caps_and_other_apostrophes_are_untouched(self):
        typed, _ = make_noapos_text.strip_text(self.TEXT)
        self.assertIn("DON'T SHOUT", typed)
        self.assertIn("John's car", typed)
        self.assertIn("o'clock", typed)
        self.assertIn("its roof", typed)


class CasingMinerSelection(unittest.TestCase):
    def stats(self):
        st = mine_casing.Stats()
        st.rank = {"zebra": 20000, "john": 400}
        for w, nc, nl, docs in [
            ("john", 1500, 3, 50),       # common name: clears the higher bar
            ("zebra", 8, 0, 8),          # ordinary noun with too few sightings for a word the dictionary ranks high
            ("ziri", 400, 0, 0),         # one Tatoeba contributor: no document outside Tatoeba
            ("denver", 58, 2, 9),        # rare in the dictionary, plenty of evidence
            ("rose", 40, 400, 20),       # an ordinary word most of the time
            ("microsoft", 199, 0, 30),   # the Microslop feature's word
            ("the", 900, 0, 50),         # closed class
            ("ab", 50, 0, 10),           # too short
        ]:
            st.cap[w] = nc
            st.low[w] = nl
            st.forms[w][w.capitalize()] = nc
            st.docs_cap[w] = {("c4_en", f"d{i}") for i in range(docs)}
        return st

    def test_select_applies_the_documented_rules(self):
        rows = {w for w, *_ in mine_casing.select(self.stats(), existing=set())}
        self.assertEqual(rows, {"john", "denver"})

    def test_existing_entries_win(self):
        rows = {w for w, *_ in mine_casing.select(self.stats(), existing={"john"})}
        self.assertEqual(rows, {"denver"})

    def test_an_ambiguous_canonical_form_is_dropped(self):
        st = self.stats()
        st.forms["denver"].clear()
        st.forms["denver"].update({"Denver": 30, "DENVER": 28})
        rows = {w for w, *_ in mine_casing.select(st, existing=set())}
        self.assertNotIn("denver", rows)


class BaselineScorer(unittest.TestCase):
    def test_word_level_counts_fixed_left_and_wrong(self):
        rows = [
            {"typed": "teh", "gold": "the", "ed": 1},
            {"typed": "wrd", "gold": "word", "ed": 1},
            {"typed": "cmputer", "gold": "computer", "ed": 1},
            {"typed": "zzzz", "gold": "jazz", "ed": 3},
        ]
        fixes = {"teh": "the", "wrd": "wad", "zzzz": "zzzz"}
        r = ac_baselines.word_level(lambda w: fixes.get(w, w), rows)
        self.assertEqual(r["n"], 4)
        self.assertAlmostEqual(r["fixed"], 25.0)
        self.assertAlmostEqual(r["wrong"], 25.0)
        self.assertEqual(r["by_ed"]["ed1"][0], 3)
        self.assertEqual(r["by_ed"]["ed3+"][0], 1)


if __name__ == "__main__":
    unittest.main()
