"""Split protocol, normalisation, typo noise model and the curated sets."""

import hashlib
import random
import sys
import tempfile
import unittest
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import common  # noqa: E402
import curated  # noqa: E402
import typos  # noqa: E402


class Formatting(unittest.TestCase):
    def test_pct1_rounds_half_up_like_kotlin(self):
        # 0.3205 * 100 is 32.05 in shortest-repr terms; Python's own '%.1f' would give 32.0 (binary value 32.04999..),
        # Kotlin's "%.1f".format gives 32.1, and the doc shows tables from both sides
        self.assertEqual(common.pct1(0.3205), "32.1")
        self.assertEqual(common.pct1(0.0), "0.0")
        self.assertEqual(common.pct1(1.0), "100.0")
        self.assertEqual(common.pct1(0.1157), "11.6")
        self.assertEqual(common.pct1(0.5), "50.0")


class Splits(unittest.TestCase):
    def test_split_is_the_documented_hash(self):
        # recomputed here from the protocol text: sha1("salt\x1fsplit\x1fsource\x1fdoc")[:8] % 100
        for source, doc in [("sms_uci", "sms1"), ("oasst1", "abc"), ("tatoeba_eng", "tt42"), ("c4_en", "http://x.test/a")]:
            h = hashlib.sha1("\x1f".join([common.SPLIT_SALT, "split", source, doc]).encode()).digest()
            b = int.from_bytes(h[:8], "big") % 100
            want = "train" if b < 80 else ("dev" if b < 90 else "test")
            self.assertEqual(common.split_of(source, doc), want)

    def test_golden_values_pin_the_salt_and_the_algorithm(self):
        # If this fails the test set has been reshuffled: do not "fix" the numbers, find out why.
        got = "".join({"train": "t", "dev": "d", "test": "T"}[common.split_of("sms_uci", f"sms{i}")] for i in range(40))
        self.assertEqual(got, GOLDEN_SMS_SPLITS)

    def test_proportions(self):
        c = Counter(common.split_of("x", f"doc{i}") for i in range(20000))
        self.assertAlmostEqual(c["train"] / 20000, 0.8, delta=0.02)
        self.assertAlmostEqual(c["dev"] / 20000, 0.1, delta=0.015)
        self.assertAlmostEqual(c["test"] / 20000, 0.1, delta=0.015)

    def test_independent_of_order_and_process(self):
        a = [common.split_of("s", f"d{i}") for i in range(100)]
        b = [common.split_of("s", f"d{i}") for i in reversed(range(100))][::-1]
        self.assertEqual(a, b)


# split of sms_uci/sms0 .. sms39 (t=train, d=dev, T=test), computed once and frozen
GOLDEN_SMS_SPLITS = "tttdtttttttdtttttTtttttttdttttdttttttttd"


class Normalise(unittest.TestCase):
    def test_typographic_punctuation_becomes_ascii(self):
        self.assertEqual(common.normalise_unit("It’s “fine”…"), "It's \"fine\"...")

    def test_non_ascii_text_is_rejected(self):
        self.assertIsNone(common.normalise_unit("café"))
        self.assertIsNone(common.normalise_unit("hello \U0001F600"))
        self.assertIsNone(common.normalise_unit("   "))

    def test_words_keep_inner_apostrophes(self):
        self.assertEqual(common.word_tokens("I'm sure it's o'clock, don't!"), ["I'm", "sure", "it's", "o'clock", "don't"])


class QwertyGeometry(unittest.TestCase):
    def test_neighbours_are_symmetric_and_local(self):
        n = common.qwerty_neighbours(1.5)
        for a, ns in n.items():
            for b in ns:
                self.assertIn(a, n[b])
        self.assertIn("w", n["q"])
        self.assertIn("a", n["q"])
        self.assertNotIn("p", n["q"])
        self.assertNotIn("s", n["q"])          # two columns away on the stagger: 1.80 key widths
        # m sits directly under k on the phone layout: n (1.0), k (1.0), and j, l on the diagonals (1.41)
        self.assertEqual(set(n["m"]), {"n", "k", "j", "l"})


class NoiseModel(unittest.TestCase):
    def test_zero_rate_changes_nothing(self):
        rng = random.Random(1)
        self.assertEqual(typos.corrupt("keyboard", 0.0, rng), ("keyboard", []))

    def test_deterministic_for_a_seed(self):
        a = typos.corrupt("beautiful", 0.3, random.Random(7))
        b = typos.corrupt("beautiful", 0.3, random.Random(7))
        self.assertEqual(a, b)

    def test_substitutions_are_physically_adjacent_keys(self):
        n = typos.NEIGH
        rng = random.Random(3)
        for _ in range(400):
            c = rng.choice("qwertyuiopasdfghjklzxcvbnm")
            sub = typos._neighbour(c, rng)
            self.assertIn(sub, n[c])

    def test_operation_mix_follows_the_documented_weights(self):
        rng = random.Random(11)
        counts = Counter()
        for _ in range(60000):
            counts[typos._pick_op(rng)] += 1
        total = sum(counts.values())
        for name, w in typos.OPS:
            self.assertAlmostEqual(counts[name] / total, w, delta=0.01, msg=name)

    def test_expected_errors_scale_with_rate(self):
        rng = random.Random(5)
        for p in (0.01, 0.03, 0.06):
            words = ["information"] * 20000
            changed = sum(1 for w in words if typos.corrupt(w, p, rng)[0] != w)
            expected = 1 - (1 - p) ** len("information")   # at least one error event (some events cancel out, so allow slack)
            self.assertAlmostEqual(changed / len(words), expected, delta=0.03)

    def test_each_operation_does_what_it_says(self):
        rng = random.Random(0)
        # force one op by rate=1 on a 1-letter-trigger word and inspect shapes
        seen = set()
        for seed in range(400):
            typed, ops = typos.corrupt("letter", 1.0 / 6, random.Random(seed))
            if len(ops) == 1:
                seen.add(ops[0])
                if ops[0] == "omit":
                    self.assertEqual(len(typed), 5)
                if ops[0] in ("insert_adj", "double"):
                    self.assertEqual(len(typed), 7)
                if ops[0] == "transpose":
                    self.assertEqual(sorted(typed), sorted("letter"))
                if ops[0] == "missed_double":
                    self.assertEqual(typed, "leter")
        self.assertEqual(seen, {"sub_adj", "transpose", "omit", "insert_adj", "double", "missed_double"})

    def test_osa_distance(self):
        self.assertEqual(typos.osa_distance("teh", "the"), 1)       # one transposition
        self.assertEqual(typos.osa_distance("kitten", "sitting"), 3)
        self.assertEqual(typos.osa_distance("", "abc"), 3)
        self.assertEqual(typos.osa_distance("same", "same"), 0)


class MisspellingSplit(unittest.TestCase):
    """A word's misspellings must never straddle dev and test (a tuner adding per-word entries on dev would
    be rewarded on test), and no pair may be scored in both the public and the curated set."""

    def _raw(self, tmp):
        golds = [f"word{chr(97 + i)}{chr(97 + j)}" for i in range(6) for j in range(10)]
        lines = [f"{g[:-1]}{c}->{g}" for g in golds for c in "xyz"]
        (Path(tmp) / "wikipedia_for_machines.txt").write_text("\n".join(lines) + "\n")
        return golds

    def test_gold_words_are_disjoint_between_dev_and_test(self):
        with tempfile.TemporaryDirectory() as tmp:
            golds = self._raw(tmp)
            dev = typos.make_real_misspelling_set(Path(tmp), {}, "dev", per_split=10_000)
            test = typos.make_real_misspelling_set(Path(tmp), {}, "test", per_split=10_000)
        gd, gt = {r["gold"] for r in dev}, {r["gold"] for r in test}
        self.assertFalse(gd & gt)
        self.assertEqual(gd | gt, set(golds))
        self.assertEqual(len(dev) + len(test), 3 * len(golds))
        self.assertTrue(gd and gt)

    def test_pairs_in_the_exclude_set_are_dropped_from_the_public_pool(self):
        with tempfile.TemporaryDirectory() as tmp:
            golds = self._raw(tmp)
            g = golds[0]
            half = common.gold_split_of(g)
            other = "test" if half == "dev" else "dev"
            gone = (g[:-1] + "x", g)
            rows = typos.make_real_misspelling_set(Path(tmp), {}, half, per_split=10_000, exclude={gone})
            self.assertNotIn(gone, {(r["typed"], r["gold"]) for r in rows})
            self.assertIn((g[:-1] + "y", g), {(r["typed"], r["gold"]) for r in rows})
            self.assertFalse([r for r in typos.make_real_misspelling_set(Path(tmp), {}, other, per_split=10_000) if r["gold"] == g])

    def test_curated_and_public_sets_split_by_the_same_function(self):
        for sp in ("dev", "test"):
            for r in curated.make_curated_sets(sp)["misspell_curated"]:
                self.assertEqual(common.gold_split_of(r["gold"]), sp, r)
        # one gold word, one side: every curated misspelling of a word is on the same half
        side = {}
        for sp in ("dev", "test"):
            for r in curated.make_curated_sets(sp)["misspell_curated"]:
                self.assertEqual(side.setdefault(r["gold"], sp), sp)

    def test_curated_pairs_helper_matches_the_rows(self):
        rows = {(r["typed"], r["gold"]) for sp in ("dev", "test") for r in curated.make_curated_sets(sp)["misspell_curated"]}
        self.assertEqual(rows, set(curated.curated_misspelling_pairs()))


class Curated(unittest.TestCase):
    def test_no_casing_frame_starts_with_the_entity(self):
        """A row whose entity opens the sentence is passed by the board's auto-capitalisation, not by the casing
        table, and would inflate the casing score."""
        for cat, frames in curated._FRAMES.items():
            for f in frames:
                self.assertFalse(f.startswith("{x}"), (cat, f))

    def test_reference_text(self):
        self.assertEqual(curated.reference_text("i dont know", {"dont": "don't"}), "I don't know")
        self.assertEqual(curated.reference_text("see you monday. i'm there", {"monday": "Monday"}), "See you Monday. I'm there")
        self.assertEqual(curated.reference_text("what i'd do", {}), "What I'd do")
        self.assertEqual(curated.reference_text("im sorry", {"im": "I'm"}), "I'm sorry")
        self.assertEqual(curated.reference_text("ok. lol! yes", {}), "Ok. Lol! Yes")

    def test_textspeak_accepts_the_capital_form_of_an_initialism_only(self):
        self.assertEqual(curated.accept_variants(["lol that was funny"]), ["lol that was funny", "LOL that was funny"])
        self.assertEqual(curated.accept_variants(["thx for the help", "thanks for the help"]),
                         ["thx for the help", "thanks for the help"])  # thx is not an initialism: no variant
        rows = {r["typed"]: r for r in curated.make_curated_sets("dev")["textspeak"] + curated.make_curated_sets("test")["textspeak"]}
        self.assertIn("LOL that was funny", rows["lol that was funny"]["accept"])
        self.assertIn("2day was fun", rows["2day was fun"]["accept"])

    def test_a_leading_digit_consumes_the_sentence_capital(self):
        # "2day" must stay "2day", not "2Day"; the next sentence is capitalised again
        self.assertEqual(curated.reference_text("2day was fun", {}), "2day was fun")
        self.assertEqual(curated.reference_text("3 cats. then 4 dogs", {}), "3 cats. Then 4 dogs")

    def test_frames_do_not_hide_a_second_test_inside_the_row(self):
        """Casing, trap and lone-i rows must not contain a restorable contraction ("cant", "dont", "ill"
        used as a contraction ...): the engine would legitimately rewrite it and the row would fail for a
        reason that has nothing to do with what the row is meant to measure."""
        restorable = {t for typed, repl in curated.CONTRACTION_RESTORE for t in repl} - {"ill", "lets"}
        frames = [f for fr in curated._FRAMES.values() for f in fr]
        texts = frames + curated.CASING_TRAPS + [t for t, _ in curated.CONTRACTION_TRAP] + [t for t, _ in curated.LONE_I]
        for t in texts:
            self.assertFalse(restorable & set(t.lower().split()), t)

    def test_dev_test_halves_are_disjoint_and_complete(self):
        dev = curated.make_curated_sets("dev")
        test = curated.make_curated_sets("test")
        for name in dev:
            ids_dev = {r["id"] for r in dev[name]}
            ids_test = {r["id"] for r in test[name]}
            self.assertFalse(ids_dev & ids_test, name)
            self.assertGreater(len(ids_dev) + len(ids_test), 5)

    def test_every_row_has_what_the_harness_needs(self):
        for sp in ("dev", "test"):
            for name, rows in curated.make_curated_sets(sp).items():
                for r in rows:
                    self.assertIn("id", r)
                    if name == "misspell_curated":
                        self.assertTrue(r["typed"] != r["gold"])
                    elif name == "textspeak":
                        self.assertTrue(r["accept"])
                    else:
                        self.assertTrue(r["typed"] and r["expected"])


if __name__ == "__main__":
    unittest.main()
