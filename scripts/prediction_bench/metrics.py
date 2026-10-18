"""Metric code for the Python baselines. A line-for-line twin of
clackpad/app/src/test/kotlin/xyz/mdhv/clackpad/PredictionBenchMetrics.kt (same
definitions, same user model), so a baseline and the shipped engine are scored by
the same rules. Both are unit-tested on toy cases with hand-computed answers
(tests/test_metrics.py here, PredictionBenchMetricsTest.kt there); the toy cases are
mirrored by hand, so a change to a definition has to be made, and its test updated,
in both places.
"""

import math
import random
import re

import numpy as np

WORD_RE = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")


def norm(s: str) -> str:
    return s.lower().replace("’", "'")


def rank_of(gold: str, ranked, exact_case: bool = False) -> int:
    """1-based rank of gold in ranked (case/apostrophe-insensitive unless exact_case), 0 if absent."""
    g = gold.replace("’", "'") if exact_case else norm(gold)
    for i, c in enumerate(ranked):
        cc = c.replace("’", "'") if exact_case else norm(c)
        if cc == g:
            return i + 1
    return 0


def hit_at(rank: int, k: int) -> float:
    return 1.0 if 1 <= rank <= k else 0.0


def reciprocal_rank(rank: int, cutoff: int) -> float:
    return 1.0 / rank if 1 <= rank <= cutoff else 0.0


def ksr(keys: int, plain_keys: int) -> float:
    return 0.0 if plain_keys <= 0 else 1.0 - keys / plain_keys


def percentile(sample, p: float):
    """Nearest-rank percentile of an unsorted sample, p in 0..100."""
    if not len(sample):
        return 0
    s = sorted(sample)
    rank = min(max(math.ceil(p / 100.0 * len(s)), 1), len(s))
    return s[rank - 1]


def cluster_bootstrap_ratio(docs, num, den, iters: int = 1000, seed: int = 20260101):
    """Document-level percentile bootstrap of sum(num)/sum(den). With den == 1 it is a mean.
    Returns (value, lo, hi, n_items, n_docs)."""
    if not len(docs):
        return (float("nan"),) * 3 + (0, 0)
    index = {}
    for d in docs:
        index.setdefault(d, len(index))
    nd = len(index)
    sn = np.zeros(nd)
    sd = np.zeros(nd)
    for d, a, b in zip(docs, num, den):
        j = index[d]
        sn[j] += a
        sd[j] += b
    point = sn.sum() / sd.sum()
    if nd == 1:
        return (point, point, point, len(docs), 1)
    rng = np.random.default_rng(seed)
    draws = rng.integers(0, nd, size=(iters, nd))
    a = sn[draws].sum(axis=1)
    c = sd[draws].sum(axis=1)
    with np.errstate(invalid="ignore", divide="ignore"):
        stats = a / c
    stats = np.sort(stats[~np.isnan(stats)])
    if not len(stats):
        return (point, float("nan"), float("nan"), len(docs), nd)
    lo = stats[int((len(stats) - 1) * 0.025)]
    hi = stats[math.ceil((len(stats) - 1) * 0.975)]
    return (float(point), float(lo), float(hi), len(docs), nd)


def cluster_bootstrap_mean(docs, values, iters: int = 1000, seed: int = 20260101):
    return cluster_bootstrap_ratio(docs, values, [1.0] * len(values), iters, seed)


def word_spans(text: str):
    return [(m.start(), m.end()) for m in WORD_RE.finditer(text)]


def truncate_ctx(ctx: str, n: int) -> str:
    """Keep only the last n words of ctx (and the raw text between them); n == 0 -> ''."""
    if n <= 0:
        return ""
    spans = word_spans(ctx)
    if len(spans) <= n:
        return ctx
    return ctx[spans[len(spans) - n][0]:]


class Surface:
    """What run_ksr needs from a typing surface (twin of PredictionBenchMetrics.Surface)."""

    comma_auto_space = False

    def type_char(self, c: str, idx: int):  # pragma: no cover - interface
        raise NotImplementedError

    def strip(self):  # pragma: no cover
        raise NotImplementedError

    def tap(self, index: int):  # pragma: no cover
        raise NotImplementedError

    def backspace(self):  # pragma: no cover
        raise NotImplementedError

    def text(self) -> str:  # pragma: no cover
        raise NotImplementedError


def run_ksr(text: str, surface: Surface, k: int = 3, strict: bool = True):
    """Twin of PredictionBenchMetrics.runKsr: see its KDoc for the user model. Returns a dict with
    keys, plain_keys, words, taps, undos, final_ok."""
    spans = word_spans(text)
    n = len(text)
    keys = taps = undos = 0

    def same(a, b):
        return a.replace("’", "'") == b if strict else norm(a) == norm(b)

    def settle(at):
        nonlocal keys, undos
        expected = text[: at + 1]
        if same(surface.text(), expected):
            return
        surface.backspace(); keys += 1; undos += 1
        t = surface.text()
        if not same(t, expected) and same(t, text[:at]):
            surface.type_char(text[at], at); keys += 1

    i = 0
    si = 0
    while i < n:
        while si < len(spans) and spans[si][0] < i:
            si += 1
        span = spans[si] if si < len(spans) and spans[si][0] == i else None
        if span is None:
            c = text[i]
            surface.type_char(c, i); keys += 1
            if surface.comma_auto_space and c == "," and i + 1 < n and text[i + 1] == " " and surface.text().endswith(", "):
                i += 1
            if not (c.isalpha() or c == "'"):
                settle(i)
            i += 1
            continue
        gold = text[span[0]:span[1]]
        typed = 0
        tapped = False
        while True:
            if typed < len(gold):
                hit = next((j for j, w in enumerate(surface.strip()[:k]) if same(w, gold)), -1)
                if hit >= 0:
                    surface.tap(hit); keys += 1; taps += 1; tapped = True
                    break
            else:
                break
            surface.type_char(gold[typed], span[0] + typed); keys += 1; typed += 1
        i = span[1]
        if tapped:
            if i < n and text[i] == " ":
                i += 1
            elif i < n:
                surface.backspace(); keys += 1
    final_ok = same(surface.text().rstrip(), text)
    plain = n - len(re.findall(", ", text)) if surface.comma_auto_space else n
    return {"keys": keys, "plain_keys": plain, "words": len(spans), "taps": taps, "undos": undos, "final_ok": final_ok}
