"""Python baselines, so the shipped engine can be compared with what is achievable.

  AppModel      a faithful Python port of the shipped, non-personalised suggestion path
                (NativeSuggest.suggest + NativeTypingEngine.buildCandidates): frequency-
                ordered dictionary scan, the 6-follower bigram table, the REST starter
                list and the fat-finger "closest" chip. With use_bigrams=False it is the
                "frequency-only prefix completion" baseline. Its output is checked against
                the Kotlin engine item by item (see run_baselines.py --check-dump).
  KNTrigram     interpolated Kneser-Ney trigram language model trained on the same TRAIN
                split ("what a small on-device n-gram can do"); numpy-backed.
  SymSpellCorrector / NorvigCorrector
                autocorrect baselines (symspellpy, MIT; Norvig's corrector), both over the
                app's own 118,708-word lexicon with train-split frequencies.
  OPTIONAL upper bound (distilgpt2) lives in lm_baseline.py and is skipped cleanly when
  torch/transformers are not installed.
"""

import re
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

from common import APP_ASSETS, WORD_RE, load_app_bigrams, load_app_dictionary

REST = ["the", "and", "you", "that", "have", "for", "with", "this"]  # NativeSuggest.REST


# ---------------------------------------------------------------------------
# The shipped engine, ported
# ---------------------------------------------------------------------------
def parse_key_adj():
    """Autocorrect.DEFAULT_KEY_ADJ, read from the Kotlin source so there is one source of truth."""
    src = (Path(__file__).resolve().parents[2] / "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/Autocorrect.kt").read_text(encoding="utf-8")
    block = src[src.index("val DEFAULT_KEY_ADJ"):]
    block = block[: block.index(")\n")]
    return {m.group(1): m.group(2) for m in re.finditer(r"'(\w)' to \"(\w+)\"", block)}


class AppModel:
    def __init__(self, use_bigrams: bool = True, closest: bool = True, ctx_bug: bool = True):
        self.words = load_app_dictionary()
        self.wordset = set(self.words)
        self.bigrams = load_app_bigrams()
        self.use_bigrams = use_bigrams
        self.closest = closest
        # NativeTypingEngine.candidates reads the "previous word" from the text before the cursor
        # INCLUDING the half-typed word, so with a prefix typed the bigram lookup is keyed on the
        # prefix itself ("th"), not on the word before it. ctx_bug=True reproduces that (it is what
        # ships); ctx_bug=False uses the real previous word, i.e. what the code's own comments intend.
        self.ctx_bug = ctx_bug
        self.key_adj = parse_key_adj()
        self.by_len = defaultdict(list)
        for w in self.words:
            self.by_len[len(w)].append(w)
        self._pref = {}

    # NativeTypingEngine.prevWordFromField over textBeforeCursor(24)
    @staticmethod
    def prev_word(ctx: str) -> str:
        before = ctx[-24:]
        end = len(before)
        while end > 0 and not (before[end - 1].isascii() and before[end - 1].isalpha()):
            end -= 1
        start = end
        while start > 0 and before[start - 1].isascii() and before[start - 1].isalpha():
            start -= 1
        return before[start:end].lower() if end > start else ""

    def is_adj_sub(self, a: str, b: str) -> bool:
        if len(a) != len(b):
            return False
        diff = -1
        for i in range(len(a)):
            if a[i] != b[i]:
                if diff >= 0:
                    return False
                diff = i
        if diff < 0:
            return False
        return b[diff] in self.key_adj.get(a[diff], "")

    def fat_finger_fix(self, w: str):
        for x in self.by_len.get(len(w), ()):
            if self.is_adj_sub(w, x):
                return x
        return None

    def _scan(self, prefix: str):
        """First 18 dictionary words longer than prefix that start with it (frequency order), cached:
        the engine stops after 12 and at most 6 of them can be bigram duplicates."""
        got = self._pref.get(prefix)
        if got is None:
            got = []
            n = len(prefix)
            for w in self.words:
                if len(w) > n and w.startswith(prefix):
                    got.append(w)
                    if len(got) >= 18:
                        break
            self._pref[prefix] = got
        return got

    def candidates(self, ctx: str, prefix: str, lead_cap: bool = False):
        lower = prefix.lower()
        prev = self.prev_word(ctx + prefix if self.ctx_bug else ctx)
        followers = self.bigrams.get(prev, [])[:6] if (self.use_bigrams and prev) else []
        if not lower:
            out = []
            for w in followers + REST:
                if w not in out:
                    out.append(w)
            return out[:8]
        base = []

        def offer(w):
            if any(b.lower() == w.lower() for b in base):
                return
            base.append(w)

        for w in followers:
            if len(base) >= 12:
                break
            if len(w) > len(lower) and w.lower().startswith(lower):
                offer(w)
        for w in self._scan(lower):
            if len(base) >= 12:
                break
            offer(w)
        out = base
        if self.closest and len(lower) >= 3 and lower not in self.wordset:
            c = self.fat_finger_fix(lower)
            if c is not None and not any(x.lower() == c.lower() for x in out):
                out = [c] + out
        out = out[:12]
        if lead_cap:
            out = [o[:1].upper() + o[1:] for o in out]
        return out


# ---------------------------------------------------------------------------
# Interpolated Kneser-Ney trigram (numpy)
# ---------------------------------------------------------------------------
def encode_sentences(sentences, index: dict, unk: int, bos: int, eos: int) -> np.ndarray:
    """Padded id stream: each sentence becomes [bos, bos, w1..wn, eos] (same layout as ngrams.encode_corpus)."""
    out = []
    for sent in sentences:
        out += [bos, bos] + [index.get(w, unk) for w in sent] + [eos]
    return np.asarray(out, dtype=np.int32)


class KNTrigram:
    def __init__(self, stream: np.ndarray, words, unk: int, bos: int, eos: int):
        self.words = list(words)
        self.n = len(self.words) + 3
        self.unk, self.bos, self.eos = unk, bos, eos
        self.index = {w: i for i, w in enumerate(self.words)}
        n = self.n
        s = stream.astype(np.int64)
        i = np.arange(2, len(s))
        valid = s[i] != bos
        i = i[valid]
        codes3 = (s[i - 2] * n + s[i - 1]) * n + s[i]
        self.t_codes, self.t_counts = np.unique(codes3, return_counts=True)
        n1 = int((self.t_counts == 1).sum())
        n2 = int((self.t_counts == 2).sum())
        self.d3 = n1 / (n1 + 2 * n2) if n1 + n2 else 0.5
        ctx = self.t_codes // n
        self.c_codes, c_start, c_types = np.unique(ctx, return_index=True, return_counts=True)
        self.c_start, self.c_types = c_start, c_types
        self.c_total = np.add.reduceat(self.t_counts, c_start)
        t_v = (self.t_codes // n) % n
        t_w = self.t_codes % n
        bg = t_v * n + t_w
        self.b_codes, self.b_cont = np.unique(bg, return_counts=True)
        m1 = int((self.b_cont == 1).sum())
        m2 = int((self.b_cont == 2).sum())
        self.d2 = m1 / (m1 + 2 * m2) if m1 + m2 else 0.5
        b_v = self.b_codes // n
        self.v_codes, v_start, v_types = np.unique(b_v, return_index=True, return_counts=True)
        self.v_start, self.v_types = v_start, v_types
        self.v_total = np.add.reduceat(self.b_cont, v_start)
        self.uni_cont = np.bincount(self.b_codes % n, minlength=n).astype(np.float64)
        self.uni_total = float(self.uni_cont.sum())
        # global backoff pool: the most likely continuation words
        order = np.argsort(-self.uni_cont[: len(self.words)], kind="stable")
        self.top_words = [int(x) for x in order[:200] if self.uni_cont[x] > 0]
        # prefix -> top-50 words by unigram continuation (prefix lengths 1..8)
        self.prefix_top = defaultdict(list)
        for wid in (int(x) for x in order):
            if self.uni_cont[wid] <= 0:
                break
            w = self.words[wid]
            for L in range(1, min(len(w), 8) + 1):
                lst = self.prefix_top[w[:L]]
                if len(lst) < 50:
                    lst.append(wid)

    # ---- probabilities ----
    def p1(self, w: int) -> float:
        return self.uni_cont[w] / self.uni_total

    def _bg_range(self, v: int):
        j = np.searchsorted(self.v_codes, v)
        if j >= len(self.v_codes) or self.v_codes[j] != v:
            return None
        lo = self.v_start[j]
        hi = lo + self.v_types[j]
        return j, lo, hi

    def p2_table(self, v: int):
        """dict w -> P2(w|v) for every w observed after v, plus the interpolation weight."""
        r = self._bg_range(v)
        if r is None:
            return {}, 0.0
        j, lo, hi = r
        ws = self.b_codes[lo:hi] % self.n
        cont = self.b_cont[lo:hi]
        tot = float(self.v_total[j])
        lam = self.d2 * self.v_types[j] / tot
        return {int(w): max(float(c) - self.d2, 0.0) / tot for w, c in zip(ws, cont)}, lam

    def p2(self, w: int, v: int, table=None) -> float:
        tab, lam = table if table is not None else self.p2_table(v)
        if lam == 0.0 and not tab:
            return self.p1(w)
        return tab.get(w, 0.0) + lam * self.p1(w)

    def prob(self, u: int, v: int, w: int) -> float:
        """Interpolated Kneser-Ney P(w | u, v) (used by the tests; `scores` ranks with the same formula)."""
        n = self.n
        tab2, lam2 = self.p2_table(v)
        p2 = (tab2.get(w, 0.0) + lam2 * self.p1(w)) if (tab2 or lam2) else self.p1(w)
        ctx = u * n + v
        j = np.searchsorted(self.c_codes, ctx)
        if j >= len(self.c_codes) or self.c_codes[j] != ctx:
            return p2
        lo = self.c_start[j]
        hi = lo + self.c_types[j]
        ws = self.t_codes[lo:hi] % n
        cs = self.t_counts[lo:hi]
        tot3 = float(self.c_total[j])
        lam3 = self.d3 * self.c_types[j] / tot3
        hit = cs[ws == w]
        c3 = float(hit[0]) if len(hit) else 0.0
        return max(c3 - self.d3, 0.0) / tot3 + lam3 * p2

    def scores(self, u: int, v: int, prefix: str, k: int):
        """Top-k word ids for the context (u, v), restricted to words with the given prefix."""
        n = self.n
        tab2, lam2 = self.p2_table(v)
        ctx = u * n + v
        j = np.searchsorted(self.c_codes, ctx)
        tri = {}
        lam3 = 0.0
        tot3 = 0.0
        if j < len(self.c_codes) and self.c_codes[j] == ctx:
            lo = self.c_start[j]
            hi = lo + self.c_types[j]
            ws = self.t_codes[lo:hi] % n
            cs = self.t_counts[lo:hi]
            tot3 = float(self.c_total[j])
            lam3 = self.d3 * self.c_types[j] / tot3
            tri = {int(w): max(float(c) - self.d3, 0.0) / tot3 for w, c in zip(ws, cs)}
        pool = set(tri) | set(tab2)
        if prefix:
            pool = {w for w in pool if w < len(self.words) and self.words[w].startswith(prefix) and len(self.words[w]) > len(prefix)}
            pool |= {w for w in self.prefix_top.get(prefix[:8], []) if self.words[w].startswith(prefix) and len(self.words[w]) > len(prefix)}
        else:
            pool = {w for w in pool if w < len(self.words)}
            pool |= set(self.top_words)
        scored = []
        for w in pool:
            p2 = tab2.get(w, 0.0) + lam2 * self.p1(w) if (tab2 or lam2) else self.p1(w)
            p3 = (tri.get(w, 0.0) + lam3 * p2) if tot3 else p2
            scored.append((-p3, w))
        scored.sort()
        return [w for _, w in scored[:k]]

    # ---- text interface ----
    def ctx_ids(self, ctx: str):
        ids = []
        for m in re.finditer(r"[A-Za-z]+(?:'[A-Za-z]+)*|[.!?]+", ctx):
            t = m.group(0)
            if t[0].isalpha():
                ids.append(self.index.get(t.lower(), self.unk))
            else:
                ids = []
        seq = [self.bos, self.bos] + ids
        return seq[-2], seq[-1]

    def candidates(self, ctx: str, prefix: str, lead_cap: bool = False, k: int = 12):
        u, v = self.ctx_ids(ctx)
        out = [self.words[w] for w in self.scores(u, v, prefix.lower(), k)]
        if lead_cap:
            out = [o[:1].upper() + o[1:] for o in out]
        return out


# ---------------------------------------------------------------------------
# Autocorrect baselines
# ---------------------------------------------------------------------------
def lexicon_counts(train_counts: Counter, words):
    """The app's lexicon with train-split frequencies (+1 so every word is known)."""
    return {w: train_counts.get(w, 0) + 1 for w in words}


class SymSpellCorrector:
    def __init__(self, counts: dict, max_distance: int = 2):
        from symspellpy import SymSpell, Verbosity

        self.Verbosity = Verbosity
        self.max_distance = max_distance
        self.sym = SymSpell(max_dictionary_edit_distance=max_distance, prefix_length=7)
        for w, c in counts.items():
            self.sym.create_dictionary_entry(w, c)

    def __call__(self, word: str) -> str:
        r = self.sym.lookup(word, self.Verbosity.TOP, max_edit_distance=self.max_distance, include_unknown=True)
        return r[0].term if r else word


class NorvigCorrector:
    LETTERS = "abcdefghijklmnopqrstuvwxyz"

    def __init__(self, counts: dict):
        self.counts = counts
        self.total = float(sum(counts.values()))

    def p(self, w):
        return self.counts.get(w, 0) / self.total

    def known(self, ws):
        return {w for w in ws if w in self.counts}

    def edits1(self, w):
        L = self.LETTERS
        splits = [(w[:i], w[i:]) for i in range(len(w) + 1)]
        deletes = [a + b[1:] for a, b in splits if b]
        transposes = [a + b[1] + b[0] + b[2:] for a, b in splits if len(b) > 1]
        replaces = [a + c + b[1:] for a, b in splits if b for c in L]
        inserts = [a + c + b for a, b in splits for c in L]
        return set(deletes + transposes + replaces + inserts)

    def edits2(self, w):
        return {e2 for e1 in self.edits1(w) for e2 in self.edits1(e1)}

    def __call__(self, word: str) -> str:
        if word in self.counts:
            return word
        c = self.known(self.edits1(word)) or self.known(self.edits2(word)) or {word}
        # sorted: `max` keeps the first of equally frequent candidates, and a set's iteration order changes
        # from run to run (hash randomisation), which made tied corrections, and so a few intervals, irreproducible
        return max(sorted(c), key=self.p)
