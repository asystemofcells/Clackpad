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

    def test_an_example_glued_to_the_definition_is_still_an_example(self):
        # WordNet sometimes omits the "; " before the quote
        self.assertEqual(b.split_gloss('strong and sharp;"the pungent taste of radishes"'),
                         ("strong and sharp", ["the pungent taste of radishes"]))
        self.assertEqual(b.split_gloss('undergo passive experience of:"We felt the effects of inflation"'),
                         ("undergo passive experience of", ["We felt the effects of inflation"]))
        self.assertEqual(b.split_gloss('to begin moving, "As the thunder started the children began to stir"'),
                         ("to begin moving", ["As the thunder started the children began to stir"]))
        self.assertEqual(b.split_gloss('being present (at meeting or event etc.) "attendant members"'),
                         ("being present (at meeting or event etc.)", ["attendant members"]))
        # a lost opening quote: the text after the last semicolon is the example
        self.assertEqual(b.split_gloss('close in; darkness enclosed him"'), ("close in", ["darkness enclosed him"]))

    def test_a_quoted_term_inside_the_definition_stays_there(self):
        g = 'a demand especially in the phrase "the call of duty"'
        self.assertEqual(b.split_gloss(g), (g, []))
        g = '(usually expressed as "on behalf of" rather than "in behalf of")'
        self.assertEqual(b.split_gloss(g), (g, []))

    def test_only_drug_slang_lists_are_junk(self):
        self.assertTrue(b.JUNK_GLOSS.search("street names for heroin"))
        self.assertTrue(b.JUNK_GLOSS.search("street name for lysergic acid diethylamide"))
        self.assertTrue(b.JUNK_GLOSS.search("a kilogram of a narcotic drug"))
        # opiate, morphine, methadone, "spacey" are ordinary dictionary words
        for g in ("a narcotic drug that contains opium or an opium derivative",
                  "an alkaloid narcotic drug extracted from opium",
                  "stupefied by (or as if by) some narcotic drug"):
            self.assertFalse(b.JUNK_GLOSS.search(g), g)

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


class PluralTests(unittest.TestCase):
    lemmas = {"n": {"hand", "box", "wolf", "knife", "city", "chairman", "as", "mane", "man", "key"},
              "v": {"need", "carry", "key", "discus"}, "a": set(), "r": set()}
    exc = defaultdict(dict)
    cnt = {("need", "v"): 300, ("hand", "n"): 250, ("key", "n"): 20, ("key", "v"): 1}

    def test_regular_s_forms(self):
        for form, lem in (("hands", "hand"), ("boxes", "box"), ("wolves", "wolf"), ("knives", "knife"),
                          ("cities", "city"), ("chairmen", "chairman"), ("needs", "need"), ("carries", "carry")):
            self.assertTrue(b.regular_s_form(form, lem), (form, lem))
        for form, lem in (("mice", "mouse"), ("handed", "hand"), ("hand", "hand"), ("hands", "handy")):
            self.assertFalse(b.regular_s_form(form, lem), (form, lem))

    def test_base_of_a_plural_or_third_person_form(self):
        pool = {"hand", "need", "key", "mane", "man", "as", "discus"}
        self.assertEqual(b.s_form_base("hands", pool, self.lemmas, self.exc, self.cnt), ("hand", "n"))
        self.assertEqual(b.s_form_base("needs", pool, self.lemmas, self.exc, self.cnt), ("need", "v"))
        # the commoner part of speech wins ("keys": noun 20 tags, verb 1)
        self.assertEqual(b.s_form_base("keys", pool, self.lemmas, self.exc, self.cnt), ("key", "n"))
        # "manes" is the plural of "mane", not of "man" (the first detachment rule that lands wins)
        self.assertEqual(b.s_form_base("manes", pool, self.lemmas, self.exc, self.cnt)[0], "mane")
        # "ass" is not the plural of "as", "discuss" not of "discus"; a base must be 3+ letters
        self.assertIsNone(b.s_form_base("ass", pool, self.lemmas, self.exc, self.cnt))
        self.assertIsNone(b.s_form_base("discuss", pool, self.lemmas, self.exc, self.cnt))
        self.assertIsNone(b.s_form_base("hand", pool, self.lemmas, self.exc, self.cnt))
        # a base that does not ship is no base
        self.assertIsNone(b.s_form_base("hands", {"need"}, self.lemmas, self.exc, self.cnt))

    def test_the_line_that_leads_a_plural_back_to_its_base(self):
        n = b.s_form_sense("hands", "hand", "n")
        v = b.s_form_sense("needs", "need", "v")
        self.assertEqual((n.gloss, n.rel, v.gloss, v.rel), ("plural of hand", ["hand"], "third-person singular of need", ["need"]))

    def test_plurals_that_are_words_in_their_own_right(self):
        for w in ("pants", "scissors", "glasses", "thanks", "physics", "ethics", "statistics"):
            self.assertTrue(b.own_word(w), w)
        for w in ("hands", "eyes", "works", "words", "banks"):
            self.assertFalse(b.own_word(w), w)

    def test_a_comparative_line_needs_the_adjective_to_be_the_used_word(self):
        lemmas = {"n": {"butcher"}, "v": set(), "a": {"fast", "butch", "long"}, "r": set()}
        exc = defaultdict(dict)
        cnt = {("fast", "a"): 90, ("butch", "a"): 0, ("butcher", "n"): 12, ("long", "a"): 100, ("longer", "r"): 5}
        keep = {"fast", "butch", "long"}
        self.assertEqual([s.gloss for s in b.inflection_senses("faster", keep, lemmas, exc, cnt)], ["comparative of fast"])
        self.assertEqual([s.gloss for s in b.inflection_senses("longer", keep, lemmas, exc, cnt)], ["comparative of long"])
        self.assertEqual(b.inflection_senses("butcher", keep, lemmas, exc, cnt), [])


@unittest.skipUnless(os.environ.get("WORDNET_DIR"), "set WORDNET_DIR to the unpacked WordNet 3.0 dict/ to run the data checks")
class BuiltDataTests(unittest.TestCase):
    """Builds the shards from real WordNet into a temp dir and checks what the reviewers broke
    once: the commonest plural and third-person forms alias to their base, the words WordNet
    knows all resolve, and opiate/morphine are ordinary words."""

    @classmethod
    def setUpClass(cls):
        cls.r = b.compute(__import__("pathlib").Path(os.environ["WORDNET_DIR"]))

    def resolves(self, w):
        r = self.r
        if w in r.keep:
            return w
        return r.aliases.get(w)

    def test_common_plurals_land_on_their_base(self):
        for form, base in (("hands", "hand"), ("eyes", "eye"), ("needs", "need"), ("works", "work"), ("words", "word"),
                           ("shoes", "shoe"), ("banks", "bank"), ("parks", "park"), ("keys", "key"), ("times", "time"),
                           ("flies", "fly"), ("cards", "card"), ("bars", "bar"), ("wings", "wing"), ("tears", "tear"),
                           ("roses", "rose"), ("sightings", "sight")):
            self.assertEqual(self.resolves(form), base, form)

    def test_plurals_that_are_their_own_word_keep_an_entry(self):
        for w in ("pants", "glasses", "scissors", "thanks", "physics", "mars", "means"):
            self.assertIn(w, self.r.keep, w)

    def test_every_typing_word_wordnet_knows_resolves(self):
        r = self.r
        missing = []
        for w in r.freq_words:
            if len(w) < 3 or self.resolves(w):
                continue
            known = w in r.index or any(b.morphy(w, p, r.lemmas_by_pos, r.exc) for p in "nvar")
            if known:
                missing.append(w)
        # only junk remains: plurals of single letters ("vs"), truncated nonsense ("mer", "kest")
        self.assertLess(len(missing), 60, missing[:40])
        for w in ("opiate", "opiates", "morphine", "methadone", "keystrokes", "megabytes", "breadcrumbs", "sideburns"):
            self.assertIsNotNone(self.resolves(w), w)


if __name__ == "__main__":
    unittest.main()
