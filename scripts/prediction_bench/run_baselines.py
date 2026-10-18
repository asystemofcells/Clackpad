#!/usr/bin/env python3
"""Score the Python baselines on the SAME item files the Kotlin harness reads.

    python3 scripts/prediction_bench/run_baselines.py --cache $BENCH_CACHE --split test \
        [--data <sets dir>] [--out DIR] [--engine-metrics build/prediction-bench/metrics.json] [--skip-norvig]

Baselines (see baselines.py): app_freq_only (frequency-ordered prefix completion, the shipped
algorithm without its bigram table), app_python (a port of the shipped non-personalised path,
cross-checked against the Kotlin engine with --check-dump), kn_trigram (interpolated
Kneser-Ney trigram trained on the train split), symspell_d1 / symspell_d2 / norvig (autocorrect).
Writes baselines_<split>.json and baselines_<split>.md and, when the Kotlin metrics.json is given,
a side-by-side comparison table. ~10 minutes with --skip-norvig off.
"""

import argparse
import json
import re
import sys
import time
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import baselines  # noqa: E402
import metrics as M  # noqa: E402
import ngrams  # noqa: E402
from common import DEFAULT_CACHE, WORD_RE, load_app_dictionary, pct1, read_jsonl  # noqa: E402

SLICES = ("conv", "formal", "unseen")


class Task:
    """Observations for one task; same grouping scheme as the Kotlin Task class."""

    def __init__(self, metrics, ratios=()):
        """ratios: (name, numerator column, denominator column) triples, each a ratio of sums over the group
        with its own cluster-bootstrap interval (KSR = sum(saved) / sum(plain))."""
        self.metrics = metrics
        self.ratios = list(ratios)
        self.recs = []

    def add(self, doc, slc, src, tags, *v, pooled=True):
        """pooled=False: the record joins only its tag groups (not all / slice / src). Used for records that
        re-ask the same target under another condition (context sweep, typed letters), exactly like the
        Kotlin Task.addTagged: pooling them would weight some targets several times."""
        self.recs.append((doc, slc, src, tags, v, pooled))

    def summarize(self, iters=1000):
        groups = {}
        for i, (doc, slc, src, tags, v, pooled) in enumerate(self.recs):
            keys = ["all", f"slice:{slc}", f"src:{src}"] if pooled else []
            for t in tags:
                keys += [t, f"slice:{slc}|{t}"]
            for k in keys:
                groups.setdefault(k, []).append(i)
        out = {}
        for k in sorted(groups):
            idx = groups[k]
            docs = [self.recs[i][0] for i in idx]
            g = {"n": len(idx), "docs": len(set(docs)), "eff_docs": round(M.effective_docs(docs), 1)}
            wilson_cols = []
            for mi, name in enumerate(self.metrics):
                vals = [self.recs[i][4][mi] for i in idx]
                v, lo, hi, _, _, w = M.mean_ci(docs, vals, iters)
                g[name] = {"v": round(v, 6), "lo": round(lo, 6), "hi": round(hi, 6)}
                if w:
                    wilson_cols.append(name)
            for name, ni, di in self.ratios:
                num = [self.recs[i][4][ni] for i in idx]
                den = [self.recs[i][4][di] for i in idx]
                v, lo, hi, _, _ = M.cluster_bootstrap_ratio(docs, num, den, iters)
                g[name] = {"v": round(v, 6), "lo": round(lo, 6), "hi": round(hi, 6)}
            if wilson_cols:
                g["wilson"] = wilson_cols
            out[k] = g
        return {"metrics": self.metrics, "groups": out}


def load_dir(data: Path, split: str):
    d = data / split
    rd = lambda pat: [r for f in sorted(d.glob(pat)) for r in read_jsonl(f)]  # noqa: E731
    return {
        "units": {f.name.split(".")[0]: list(read_jsonl(f)) for f in sorted(d.glob("*.units.jsonl"))},
        "nextword": [list(read_jsonl(f)) for f in sorted(d.glob("*.nextword.jsonl"))],
        "prefix": [list(read_jsonl(f)) for f in sorted(d.glob("*.prefix.jsonl"))],
        "typos": {r: list(read_jsonl(d / f"typos_{r}.jsonl")) for r in ("r01", "r03", "r06") if (d / f"typos_{r}.jsonl").exists()},
        "misspell_real": list(read_jsonl(d / "misspell_real.jsonl")) if (d / "misspell_real.jsonl").exists() else [],
        "misspell_curated": list(read_jsonl(d / "curated_misspell_curated.jsonl")) if (d / "curated_misspell_curated.jsonl").exists() else [],
    }


# ---------------------------------------------------------------------------
# tasks (twins of the Kotlin ones)
# ---------------------------------------------------------------------------
def task_next_word(model, per_source_items, cap):
    t = Task(["top1", "top3", "top5", "top8", "mrr8"])
    for items in per_source_items:
        for o in items[:cap]:
            i = o["i"]
            nat = min(i, 3)
            tags0 = [f"ctx:n={nat}", f"kind:{o['kind']}", f"sentence_start:{str(o['sb']).lower()}", f"in_dict:{str(o['in_dict']).lower()}"]

            def rec(n, tags, pooled):
                ranked = model.candidates(M.truncate_ctx(o["ctx"], n), "", False)[:8]
                rk = M.rank_of(o["gold"], ranked)
                t.add(o["doc"], o["slice"], o["src"], tags, M.hit_at(rk, 1), M.hit_at(rk, 3), M.hit_at(rk, 5), M.hit_at(rk, 8), M.reciprocal_rank(rk, 8), pooled=pooled)

            rec(nat, tags0, True)
            if i >= 3:
                for n in (1, 2, 3):
                    rec(n, [f"sweep:n={n}"], False)
    return t


def displayed_strip(cands, prefix, lead_cap):
    """The strip as NativeKeyboardView.setSuggestions builds it: the typed word first, unless the best
    candidate already is it."""
    capped = cands[:12]
    if not prefix:
        return capped
    verbatim = prefix.lower()
    if lead_cap:
        verbatim = verbatim[:1].upper() + verbatim[1:]
    if capped and capped[0].lower() == verbatim.lower():
        return capped
    return ([verbatim] + capped)[:12]


def task_prefix(model, per_source_items, cap):
    t = Task(["top1", "top3", "strip_top3", "mrr12"])
    for items in per_source_items:
        for o in items[:cap]:
            gold, i = o["gold"], o["i"]
            lead_cap = gold[:1].isupper()
            for n_prev in range(3):
                if n_prev > i:
                    continue
                ctx = M.truncate_ctx(o["ctx"], n_prev)
                for j in range(1, 4):
                    if j >= len(gold):
                        break
                    prefix = gold[:j]
                    ranked = model.candidates(ctx, prefix.lower(), lead_cap)
                    rk = M.rank_of(gold, ranked)
                    rs = M.rank_of(gold, displayed_strip(ranked, prefix, lead_cap))
                    t.add(o["doc"], o["slice"], o["src"], [f"j={j}|nprev={n_prev}", f"j={j}|nprev={n_prev}|in_dict={str(o['in_dict']).lower()}"],
                          M.hit_at(rk, 1), M.hit_at(rk, 3), M.hit_at(rs, 3), M.reciprocal_rank(rk, 12), pooled=False)
    return t


class ModelSurface(M.Surface):
    """A typing surface driven by a pure predictor (no autocorrect): the board's strip logic (typed word
    first, auto-space after a comma, tap = delete prefix + word + space) around model.candidates."""

    comma_auto_space = True

    def __init__(self, model):
        self.model = model
        self.field = ""
        self.prefix = ""

    def type_char(self, c, idx):
        self.field += c
        if c.isalpha() or c == "'":
            self.prefix += c
        else:
            self.prefix = ""
        if c == ",":
            self.field += " "

    def strip(self):
        lead_cap = self.prefix[:1].isupper()
        before = self.field[: len(self.field) - len(self.prefix)]
        cands = self.model.candidates(before, self.prefix.lower(), lead_cap)
        return displayed_strip(cands, self.prefix, lead_cap)

    def tap(self, index):
        word = self.strip()[index]
        self.field = self.field[: len(self.field) - len(self.prefix)] + word + " "
        self.prefix = ""

    def backspace(self):
        self.field = self.field[:-1]
        if self.prefix:
            self.prefix = self.prefix[:-1]

    def text(self):
        return self.field


def pick_units(units_by_src, per_source):
    out = []
    for src in sorted(units_by_src):
        out.extend(units_by_src[src][:per_source])
    return out


def task_ksr(model, units, strict=True):
    t = Task(["saved", "plain"], ratios=[("ksr", 0, 1)])
    for u in units:
        s = ModelSurface(model)
        r = M.run_ksr(u["text"], s, 3, strict)
        t.add(u["doc"], u["slice"], u["src"], [], float(r["plain_keys"] - r["keys"]), float(r["plain_keys"]))
    return t


def eval_word(corrector, typed, gold):
    out = corrector(typed)
    out_n = M.norm(out)
    fixed = out_n == M.norm(gold)
    unchanged = out == typed
    return (1.0 if fixed else 0.0, 1.0 if unchanged else 0.0, 1.0 if (not fixed and not unchanged) else 0.0)


def bucket_ed(ed):
    return "ed:1" if ed <= 1 else ("ed:2" if ed == 2 else "ed:3+")


def task_typos(corrector, rows, main_tag):
    t = Task(["fixed", "unchanged", "harmful"])
    for o in rows:
        f, u, h = eval_word(corrector, o["typed"], o["gold"])
        tags = [main_tag]
        if "ed" in o:   # the curated list carries no edit-distance / dictionary annotations
            tags += [bucket_ed(o["ed"]), f"typed_in_dict:{str(o['typed_in_dict']).lower()}", f"gold_in_dict:{str(o['gold_in_dict']).lower()}"]
        t.add(o.get("doc") or o["id"], o.get("slice", "misspellings"), o.get("src", "list"), tags, f, u, h)
    return t


_SPECIAL = re.compile(r"[0-9@#/_=:\\]|\w\.\w")


def fp_category(text, start, end, word, app_rank):
    """Twin of PredictionBenchmarkTest.fpCategory."""
    lo = text.rfind(" ", 0, max(end, 1))
    lo = 0 if lo < 0 else lo + 1
    hi = text.find(" ", end)
    hi = len(text) if hi < 0 else hi
    if _SPECIAL.search(text[lo:max(hi, lo)]):
        return "url_number_handle"
    r = app_rank.get(word)
    if r is not None:
        return "dict_top5k" if r < 5000 else "dict_rare"
    raw = text[start:end]
    sentence_start = start == 0 or re.search(r"[.!?]\s*$", text[:start]) is not None
    if len(raw) > 1 and raw == raw.upper():
        return "oov_acronym"
    if raw[:1].isupper() and not sentence_start:
        return "oov_name"
    return "oov_lower"


def task_fp(corrector, units, app_rank):
    t = Task(["spelling_change"])
    for u in units:
        text = u["text"]
        for m in WORD_RE.finditer(text):
            w = m.group(0)
            lower = w.lower()
            cat = fp_category(text, m.start(), m.end(), lower, app_rank)
            changed = 0.0
            if re.fullmatch(r"[a-z]+", lower) and len(lower) >= 2:
                out = corrector(lower)
                changed = 1.0 if M.norm(out) != lower else 0.0
            t.add(u["doc"], u["slice"], u["src"], [f"cat:{cat}"], changed)
    return t


# ---------------------------------------------------------------------------
def build_kn(cache: Path, max_words=40000):
    words, _ = ngrams.build_vocab(cache, max_words=max_words)
    n = len(words)
    vocab = {w: i for i, w in enumerate(words)}
    unk, bos, eos = n, n + 1, n + 2
    stream = ngrams.encode_corpus(cache, vocab, unk, bos, eos)
    return baselines.KNTrigram(stream, words, unk, bos, eos), len(stream)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--data", type=Path, default=None, help="sets dir (default <cache>/derived/sets)")
    ap.add_argument("--split", default="test")
    ap.add_argument("--out", type=Path, default=None)
    ap.add_argument("--engine-metrics", type=Path, default=None)
    ap.add_argument("--skip-norvig", action="store_true")
    ap.add_argument("--scale", type=float, default=1.0)
    ap.add_argument("--smoke", action="store_true", help="tiny run for CI")
    args = ap.parse_args(argv)
    cache = args.cache.resolve()
    data = (args.data or (cache / "derived" / "sets")).resolve()
    out_dir = (args.out or (cache / "derived" / "baselines")).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    sc = 0.02 if args.smoke else args.scale
    ds = load_dir(data, args.split)
    app_words = load_app_dictionary()
    app_rank = {}
    for i, w in enumerate(app_words):
        app_rank.setdefault(w, i)

    t0 = time.time()
    models = {
        "app_freq_only": baselines.AppModel(use_bigrams=False, closest=False),
        "app_python": baselines.AppModel(),
        # the shipped algorithm with its own stated intent: the bigram lookup keyed on the real previous word
        "app_python_ctxfix": baselines.AppModel(ctx_bug=False),
    }
    kn, n_tok = build_kn(cache, 4000 if args.smoke else 40000)
    models["kn_trigram"] = kn
    print(f"[baselines] KN trigram: {n_tok} tokens, {len(kn.t_codes)} trigram types, d3={kn.d3:.3f} d2={kn.d2:.3f} ({time.time()-t0:.0f}s)", flush=True)

    result = {"split": args.split, "tasks": {}, "meta": {"kn_train_tokens": int(n_tok), "kn_trigram_types": int(len(kn.t_codes))}}
    nw_cap, px_cap = max(1, int(1200 * sc)), max(1, int(800 * sc))
    for name, m in models.items():
        result["tasks"][f"next_word/{name}"] = task_next_word(m, ds["nextword"], nw_cap).summarize()
        result["tasks"][f"prefix_completion/{name}"] = task_prefix(m, ds["prefix"], px_cap).summarize()
        print(f"[baselines] next-word/prefix done for {name} ({time.time()-t0:.0f}s)", flush=True)
    units = pick_units(ds["units"], max(1, int(150 * sc)))
    for name in ("app_freq_only", "app_python", "app_python_ctxfix", "kn_trigram"):
        result["tasks"][f"ksr/{name}"] = task_ksr(models[name], units, True).summarize()
        print(f"[baselines] KSR done for {name} ({time.time()-t0:.0f}s)", flush=True)

    # autocorrect baselines over the app's own lexicon with train frequencies
    counts_src = Counter()
    for _s, _d, text in ngrams.iter_train(cache):
        for m in WORD_RE.finditer(text):
            counts_src[m.group(0).lower()] += 1
    lex = baselines.lexicon_counts(counts_src, app_words)
    correctors = {"symspell_d1": baselines.SymSpellCorrector(lex, 1), "symspell_d2": baselines.SymSpellCorrector(lex, 2)}
    if not args.skip_norvig:
        correctors["norvig"] = baselines.NorvigCorrector(lex)
    fp_units = pick_units(ds["units"], max(1, int(300 * sc)))
    for name, c in correctors.items():
        for rate, rows in ds["typos"].items():
            result["tasks"][f"typos_{rate}/{name}"] = task_typos(c, rows[: max(1, int(2000 * sc))], f"rate:{rate}").summarize()
        result["tasks"][f"misspellings_real/{name}"] = task_typos(c, ds["misspell_real"][: max(1, int(2500 * sc))], "list:real").summarize()
        result["tasks"][f"misspellings_curated/{name}"] = task_typos(c, ds["misspell_curated"], "list:curated").summarize()
        result["tasks"][f"autocorrect_false_positive/{name}"] = task_fp(c, fp_units, app_rank).summarize()
        print(f"[baselines] autocorrect done for {name} ({time.time()-t0:.0f}s)", flush=True)

    result["meta"]["wall_seconds"] = round(time.time() - t0, 1)
    jp = out_dir / f"baselines_{args.split}.json"
    jp.write_text(json.dumps(result, indent=1))
    md = render_markdown(result, json.loads(args.engine_metrics.read_text()) if args.engine_metrics else None)
    (out_dir / f"baselines_{args.split}.md").write_text(md)
    print(md)
    print(f"[baselines] wrote {jp}")


def _g(res, task, key):
    return res.get("tasks", {}).get(task, {}).get("groups", {}).get(key)


FEW_CLUSTERS = 30   # a cluster-bootstrap interval over fewer effective documents than this is marked with a dagger


def _p(g, m):
    if not g or m not in g:
        return "n/a"
    x = g[m]
    wilson = m in g.get("wilson", ())
    dagger = " †" if g.get("eff_docs", FEW_CLUSTERS) < FEW_CLUSTERS and not wilson else ""
    if wilson and pct1(x["lo"]) == pct1(x["hi"]):   # a Wilson bound at 0 % / 100 % of thousands of items: show the hundredths
        return f"{x['v'] * 100:.2f} [{x['lo'] * 100:.2f}, {x['hi'] * 100:.2f}]"
    return f"{pct1(x['v'])} [{pct1(x['lo'])}, {pct1(x['hi'])}]{dagger}"


def render_markdown(res, engine):
    """Side-by-side tables: the shipped engine (Kotlin metrics.json, if given) next to each baseline."""
    L = ["# Baselines vs the shipped engine", "",
         f"split `{res['split']}`. Percent with a 95% interval: document-level bootstrap (KSR: bootstrap of sum(saved)/sum(plain)); "
         "Wilson for 0/1 metrics at 0 % or 100 % and for sets where every item is its own document. † = fewer than "
         f"{FEW_CLUSTERS} effective documents (Kish), so the interval is too narrow.", ""]

    def eng(task, key):
        if engine is None:
            return None
        return engine["tasks"].get(task, {}).get("groups", {}).get(key)

    def table(title, task, metric, keys, models, engine_task=None, engine_metric=None, prefix_models=True):
        L.append(f"## {title}\n")
        L.append("| group | engine (shipped) | " + " | ".join(models) + " |")
        L.append("|---|---|" + "---|" * len(models))
        for label, key in keys:
            row = [label, _p(eng(engine_task or task, key), engine_metric or metric) if engine else "n/a"]
            for m in models:
                row.append(_p(_g(res, f"{task}/{m}", key), metric))
            L.append("| " + " | ".join(row) + " |")
        L.append("")

    sl = [("all", "all"), ("conv", "slice:conv"), ("formal", "slice:formal"), ("unseen", "slice:unseen")]
    nm = ["app_freq_only", "app_python", "app_python_ctxfix", "kn_trigram"]
    table("Next word, top-3 (natural context)", "next_word", "top3", sl, nm, "next_word")
    table("Next word, top-1", "next_word", "top1", sl, nm, "next_word")
    table("Next word, MRR@8", "next_word", "mrr8", sl, nm, "next_word")
    table("Next word, top-3 by words of context (same targets)", "next_word", "top3", [(f"n={n}", f"sweep:n={n}") for n in (1, 2, 3)], nm, "next_word")
    for j in (1, 2, 3):
        table(f"Prefix completion after {j} letter(s), top-3 (engine list)", "prefix_completion", "top3", [(f"nprev={p}", f"j={j}|nprev={p}") for p in range(3)], nm, "prefix_completion")
    table("Prefix completion, visible-strip top-3 (1 letter)", "prefix_completion", "strip_top3", [(f"nprev={p}", f"j=1|nprev={p}") for p in range(3)], nm, "prefix_completion")
    # KSR: a ratio of sums, with its own document-level interval
    L.append("## Keystroke saving rate (3 visible suggestions, strict case)\n")
    L.append("| group | engine (shipped) | " + " | ".join(nm) + " |")
    L.append("|---|---|" + "---|" * len(nm))
    for label, key in sl:
        row = [label, _p(eng("ksr", key), "ksr") if engine else "n/a"]
        for m in nm:
            row.append(_p(_g(res, f"ksr/{m}", key), "ksr"))
        L.append("| " + " | ".join(row) + " |")
    L.append("")
    cm = [m for m in ("symspell_d1", "symspell_d2", "norvig") if f"typos_r03/{m}" in res["tasks"]]
    for rate in ("r01", "r03", "r06"):
        for metric, title in (("fixed", "corrected to gold"), ("harmful", "changed to a wrong word")):
            table(f"Synthetic typos, {int(rate[1:])}% per character: {title}", f"typos_{rate}", metric, [("all", "all")] + [(k, k) for k in ("ed:1", "ed:2", "ed:3+", "typed_in_dict:true", "typed_in_dict:false")], cm, f"typos_{rate}")
    table("Real public misspellings: corrected to gold", "misspellings_real", "fixed", [("all", "all"), ("ed:1", "ed:1"), ("ed:2", "ed:2"), ("ed:3+", "ed:3+")], cm, "misspellings_real")
    table("Real public misspellings: changed to a wrong word", "misspellings_real", "harmful", [("all", "all")], cm, "misspellings_real")
    table("FALSE POSITIVES: correct words changed (spelling)", "autocorrect_false_positive", "spelling_change",
          sl + [(c, f"cat:{c}") for c in ("dict_top5k", "dict_rare", "oov_lower", "oov_name", "oov_acronym", "url_number_handle")], cm, "autocorrect_false_positive", "spelling_change")
    return "\n".join(L) + "\n"


if __name__ == "__main__":
    main()
