#!/usr/bin/env python3
"""Offline unit tests for scripts/build_wordnet_defs.py (no WordNet data needed).

    python3 -I scripts/test_build_wordnet_defs.py

The end-to-end check of the data itself lives in the app's unit tests
(DictWordNetDataTest), which read the shipped shards.
"""
import importlib.util

import os
import sys
import unittest
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("build_wordnet_defs", os.path.join(HERE, "build_wordnet_defs.py"))
b = importlib.util.module_from_spec(spec)
sys.modules["build_wordnet_defs"] = b
spec.loader.exec_module(b)


def sense(pos, gloss="g", **kw):
    return b.Sense(pos=pos, gloss=gloss, syn=kw.get("syn", []), ant=kw.get("ant", []), examples=kw.get("examples", []),
                   rel=kw.get("rel", []), proper=False, count=0, rank=0)


class GlossTests(unittest.TestCase):
    def test_definition_and_examples_are_split(self):
        d, ex = b.split_gloss('move fast by using one\'s feet; "run to the store"; "the children ran"')
        self.assertEqual(d, "move fast by using one's feet")
        self.assertEqual(ex, ["run to the store", "the children ran"])

    def test_a_gloss_with_no_example(self):
        self.assertEqual(b.split_gloss("a small thing ;  ")[0], "a small thing")
        self.assertEqual(b.split_gloss("a small thing")[1], [])

    def test_a_semicolon_inside_the_definition_is_kept(self):
        d, ex = b.split_gloss('feeling cheerful and glad; full of joy; "a happy child"')
        self.assertEqual(d, "feeling cheerful and glad; full of joy")
        self.assertEqual(ex, ["a happy child"])

    def test_tex_quotes_become_typographic(self):
        self.assertEqual(b.tidy("(comparative of `bad') worse"), "(comparative of ‘bad’) worse")
        self.assertEqual(b.tidy("``x''"), "“x”")

    def test_long_glosses_are_clipped_at_a_word(self):
        out = b.clip("word " * 100, 50)
        self.assertTrue(out.endswith("…"))
        self.assertLessEqual(len(out), 51)
        self.assertNotIn("  ", out)


class OrderTests(unittest.TestCase):
    def test_noun_leads_unless_another_part_of_speech_clearly_does(self):
        per_pos = {"n": [sense("n")], "v": [sense("v")], "a": [sense("a")]}
        # key: a noun first, then verb, adjective even though the adjective is commoner than the verb
        self.assertEqual(b.order_pos(per_pos, {"n": 21, "v": 1, "a": 8}), ["n", "v", "a"])
        # bat: a few more verb tags than noun tags is noise, not usage
        self.assertEqual(b.order_pos({"n": [1], "v": [1]}, {"n": 3, "v": 13}), ["n", "v"])
        # run: a verb first, then the noun
        self.assertEqual(b.order_pos({"n": [sense("n")], "v": [sense("v")]}, {"n": 29, "v": 268}), ["v", "n"])
        # well: an adverb first, then n, v, a
        self.assertEqual(b.order_pos({"n": [1], "v": [1], "a": [1], "r": [1]}, {"n": 9, "v": 3, "a": 10, "r": 139}), ["r", "n", "v", "a"])
        # good: an adjective, then the noun
        self.assertEqual(b.order_pos({"n": [1], "a": [1], "r": [1]}, {"n": 26, "a": 256, "r": 13}), ["a", "n", "r"])
        # light: the adjective is common but not three times the noun
        self.assertEqual(b.order_pos({"n": [1], "v": [1], "a": [1]}, {"n": 117, "v": 27, "a": 45}), ["n", "v", "a"])
        # no noun at all: the commonest part of speech, then conventional order
        self.assertEqual(b.order_pos({"a": [1], "r": [1]}, {"a": 120, "r": 2}), ["a", "r"])
        self.assertEqual(b.order_pos({"a": [1], "n": [1]}, {}), ["n", "a"])

    def test_caps_are_per_pos_and_total_and_a_rare_pos_keeps_its_first_sense(self):
        per_pos = {"v": [sense("v", f"v{i}") for i in range(41)], "n": [sense("n", f"n{i}") for i in range(16)],
                   "a": [sense("a", "adj0")]}
        picked = b.pick_senses(per_pos, {"v": 268, "n": 29, "a": 1})
        self.assertEqual(len(picked), b.MAX_TOTAL)
        self.assertEqual([s.pos for s in picked if s.pos == "a"], ["a"])
        self.assertLessEqual(sum(1 for s in picked if s.pos == "v"), b.MAX_PER_POS)
        # block order restored: verbs, then nouns, then the adjective
        order = [s.pos for s in picked]
        self.assertEqual(order, sorted(order, key=lambda p: "vna".index(p)))
        # the leading senses of each block are the most frequent ones
        self.assertEqual(picked[0].gloss, "v0")

    def test_encoding_drops_trailing_empty_fields(self):
        s = sense("n", "a gloss", syn=["a", "b c"])
        self.assertEqual(b.encode_sense(s), "n\x1fa gloss\x1fa,b c")
        s = sense("v", "g", ant=["x"], examples=["e1", "e2"], rel=["r"])
        self.assertEqual(b.encode_sense(s), "v\x1fg\x1f\x1fx\x1fe1\x02e2\x1fr")


class MorphyTests(unittest.TestCase):
    lemmas = {"n": {"key", "box", "wolf", "child"}, "v": {"carry", "stop", "key", "see"}, "a": {"big", "happy"}, "r": set()}
    exc = defaultdict(dict, {"n": {"children": ["child"]}, "v": {"saw": ["see"], "stopped": ["stop"]}, "a": {"bigger": ["big"]}, "r": {}})

    def test_regular_rules(self):
        self.assertEqual(b.morphy("keys", "n", self.lemmas, self.exc), ["key"])
        self.assertEqual(b.morphy("boxes", "n", self.lemmas, self.exc), ["box"])
        self.assertEqual(b.morphy("carries", "v", self.lemmas, self.exc), ["carry"])
        self.assertEqual(b.morphy("keying", "v", self.lemmas, self.exc), ["key"])

    def test_exceptions_win(self):
        self.assertEqual(b.morphy("children", "n", self.lemmas, self.exc), ["child"])
        self.assertEqual(b.morphy("saw", "v", self.lemmas, self.exc), ["see"])
        self.assertEqual(b.morphy("bigger", "a", self.lemmas, self.exc), ["big"])

    def test_no_stem_no_answer(self):
        self.assertEqual(b.morphy("zzz", "n", self.lemmas, self.exc), [])

    def test_regular_inflection_shapes(self):
        for form, lem in (("tried", "try"), ("stopped", "stop"), ("hoping", "hope"), ("walked", "walk"), ("stopping", "stop")):
            self.assertTrue(b.regular_inflection(form, lem), (form, lem))
        for form, lem in (("left", "leave"), ("thought", "think"), ("saw", "see")):
            self.assertFalse(b.regular_inflection(form, lem), (form, lem))
        self.assertTrue(b.regular_degree("bigger", "big"))
        self.assertTrue(b.regular_degree("happiest", "happy"))

    def test_inflection_senses(self):
        keep = {"see", "leave", "run", "key"}
        lemmas = {"n": set(), "v": {"see", "leave", "run", "key"}, "a": set(), "r": set()}
        exc = defaultdict(dict, {"v": {"left": ["leave"], "running": ["run"]}})
        out = b.inflection_senses("left", keep, lemmas, exc)
        self.assertEqual([(s.pos, s.gloss, s.rel) for s in out], [("v", "past tense or past participle of leave", ["leave"])])
        out = b.inflection_senses("running", keep, lemmas, exc)
        self.assertEqual(out[0].gloss, "present participle of run")
        self.assertEqual(b.inflection_senses("key", keep, lemmas, exc), [])


if __name__ == "__main__":
    unittest.main()
