#!/usr/bin/env python3
"""SymSpell (d1, d2) and Norvig on the autocorrect item files, as point estimates, for the Round 19 write-up.

    python3 scripts/prediction_bench/ac_baselines.py --cache $BENCH_CACHE --split dev [--data DIR] [--out out.json]

The same references run_baselines.py scores (the app's own 118,708-word lexicon with TRAIN frequencies; a word that is
not in the lexicon is replaced by the corrector's top suggestion, a word in it is never touched; no casing, no names list,
no strength setting) on the same files the Kotlin harness reads, WITHOUT the 15-minute n-gram models. Reported:
  - word-level typos (typos_r01/r03/r06, misspell_real, curated_misspell_curated): corrected / left / changed to a wrong word;
  - false positives: the share of word events of the correct running text (first 300 units per source, the harness's own
    definition of an event) whose spelling the corrector changed;
  - noisy running text (noisy_03.jsonl, if present): corrected typos and changed correct words.
Point estimates only; the intervals of the shipped engine come from the Kotlin harness.
"""

import argparse
import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import baselines  # noqa: E402
import ngrams  # noqa: E402
from common import DEFAULT_CACHE, WORD_RE, load_app_dictionary, read_jsonl  # noqa: E402

TOKEN = re.compile(r"[A-Za-z']+")


def events(text):
    """(word, breaker_index) for every run of letters/apostrophes, as the harness's typing produces them."""
    full = text + " "
    return [(m.group(0), m.end()) for m in TOKEN.finditer(full)]


def word_level(corr, rows):
    n = fixed = wrong = 0
    by_ed = defaultdict(lambda: [0, 0, 0])
    for r in rows:
        typed, gold = r["typed"], r["gold"]
        out = corr(typed) if typed.isalpha() and len(typed) >= 2 else typed
        n += 1
        f = out == gold
        w = (not f) and out != typed
        fixed += f
        wrong += w
        k = "ed1" if r.get("ed", 1) <= 1 else "ed2" if r["ed"] == 2 else "ed3+"
        b = by_ed[k]
        b[0] += 1
        b[1] += f
        b[2] += w
    return {"n": n, "fixed": 100 * fixed / max(n, 1), "wrong": 100 * wrong / max(n, 1),
            "by_ed": {k: [v[0], 100 * v[1] / v[0], 100 * v[2] / v[0]] for k, v in by_ed.items()}}


def false_positives(corr, lex, units_dir, cap=300):
    n = sp = 0
    for f in sorted(units_dir.glob("*.units.jsonl")):
        for i, u in enumerate(read_jsonl(f)):
            if i >= cap:
                break
            for w, _ in events(u["text"]):
                n += 1
                lw = w.lower()
                if not lw.isalpha() or len(lw) < 2 or lw in lex:
                    continue
                if corr(lw) != lw:
                    sp += 1
    return {"events": n, "spelling_changed": sp, "fp_percent": 100 * sp / max(n, 1)}


def noisy(corr, lex, path):
    typos = fixed = wrong = cn = cfp = 0
    for u in read_jsonl(path):
        starts = {e[1]: e for e in u["edits"]}
        for m in TOKEN.finditer(u["typed"] + " "):
            w = m.group(0)
            lw = w.lower()
            out = lw
            if lw.isalpha() and len(lw) >= 2 and lw not in lex:
                out = corr(lw)
            if m.start() in starts and False:
                pass
            edit = next((e for e in u["edits"] if e[0] == m.start()), None)
            if edit is not None:
                typos += 1
                if out == edit[2].lower():
                    fixed += 1
                elif out != lw:
                    wrong += 1
            elif lw.isalpha() and len(lw) >= 2:
                cn += 1
                if out != lw:
                    cfp += 1
    return {"typos": typos, "fixed": 100 * fixed / max(typos, 1), "wrong": 100 * wrong / max(typos, 1),
            "correct_words": cn, "fp_percent": 100 * cfp / max(cn, 1)}


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--data", type=Path, default=None)
    ap.add_argument("--split", default="dev")
    ap.add_argument("--out", type=Path, default=None)
    args = ap.parse_args(argv)
    base = (args.data or args.cache / "derived" / "sets") / args.split
    words = load_app_dictionary()
    lex_set = set(words)
    counts = Counter()
    for _s, _d, text in ngrams.iter_train(args.cache):
        for m in WORD_RE.finditer(text):
            counts[m.group(0).lower()] += 1
    lex = baselines.lexicon_counts(counts, words)
    correctors = {
        "symspell_d1": baselines.SymSpellCorrector(lex, 1),
        "symspell_d2": baselines.SymSpellCorrector(lex, 2),
        "norvig": baselines.NorvigCorrector(lex),
    }
    result = {}
    for name, c in correctors.items():
        cache_c = {}

        def corr(w, c=c, cache_c=cache_c):
            if w in lex_set:
                return w
            if w not in cache_c:
                cache_c[w] = c(w)
            return cache_c[w]

        res = {}
        for f in ("typos_r01", "typos_r03", "typos_r06", "misspell_real", "curated_misspell_curated"):
            p = base / f"{f}.jsonl"
            if p.exists():
                res[f] = word_level(corr, read_jsonl(p))
        res["false_positives"] = false_positives(corr, lex_set, base)
        p = base / "noisy_03.jsonl"
        if p.exists():
            res["noisy_03"] = noisy(corr, lex_set, p)
        result[name] = res
        print(f"== {name}")
        for k, v in res.items():
            if "fixed" in v:
                print(f"   {k:28s} n={v['n'] if 'n' in v else v['typos']:5d} fixed {v['fixed']:5.1f}%  wrong {v['wrong']:5.1f}%" + (f"   correct-word FP {v['fp_percent']:.3f}%" if "fp_percent" in v else ""))
            else:
                print(f"   {k:28s} FP {v['fp_percent']:.3f}% of {v['events']} events")
    if args.out:
        args.out.write_text(json.dumps(result, indent=1))


if __name__ == "__main__":
    main()
