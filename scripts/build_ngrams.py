#!/usr/bin/env python3
"""build_ngrams.py — round 19: the shipped conversational n-gram model.

WHAT IT BUILDS
  clackpad/app/src/main/assets/ngram_en.bin  — compact, quantised statistics (NO raw text):
    * unigram scores (and the prefix-completion scan order) for the top words of the dictionary,
    * bigram / trigram / 4-gram continuations for the contexts that matter, pruned by information gain,
    * a sentence-start distribution (the "<s>" context), a comma context and a number context,
    * capitalisation forms (I, I'm, Monday, English ...), derived from how the TRAIN text capitalises words.
  NativeSuggest (Kotlin) loads it lazily and NgramModel.kt ranks candidates from it. The file format and the
  scoring recursion are specified in docs/PREDICTION_BENCHMARK.md ("Round 19 results") and mirrored by
  scripts/prediction_bench/ngram_runtime.py (the Python reference used to tune on the DEV split).

WHERE THE STATISTICS COME FROM (licence ledger: docs/PREDICTION_BENCHMARK.md section 3)
  Only the TRAIN split of the permissively licensed sources: sms_uci (CC BY 4.0), oasst1 (Apache-2.0),
  hh_rlhf_helpful (MIT), tatoeba_eng (CC BY 2.0 FR), c4_en (ODC-By 1.0), gutenberg (public domain). The input is
  <cache>/derived/train_units.tsv written by scripts/prediction_bench/make_splits.py: "source<TAB>doc<TAB>text",
  document-level train split, dev/test never in it. The eval-only sources (dailydialog, empathetic, the
  misspelling lists) are REFUSED here by name; a source that is not on the SHIP list is refused too. Attribution:
  scripts/prediction_bench/testsets/NOTICE.md and NOTICE.md. Raw text is read from the cache outside the repo and
  is never written anywhere; only counts-derived statistics leave this script.

DETERMINISM
  No randomness, no clocks, no network. Every sort is on (value, id) with a total order, every dictionary
  iteration is over a sorted key list. The same train_units.tsv + dict_full_en.txt + casing_en.txt + parameters
  produce a byte-identical ngram_en.bin on the same numpy/Python build (`--verify` rebuilds and compares the
  sha256). Float arithmetic is float64 numpy; quantisation rounds half-to-even on float64 values, so a different
  libm could in principle move a value across a rounding boundary: the recorded sha256 is for the reference build.

USAGE
  python3 scripts/build_ngrams.py --cache $BENCH_CACHE            # builds the asset, prints a size report
  python3 scripts/build_ngrams.py --cache $BENCH_CACHE --verify    # builds twice, checks byte equality
"""

import argparse
import hashlib
import html
import os
import re
import struct
import sys
import time
from collections import defaultdict
from pathlib import Path

import numpy as np

REPO = Path(__file__).resolve().parent.parent
ASSETS = REPO / "clackpad" / "app" / "src" / "main" / "assets"

# --------------------------------------------------------------------------------------------------------
# Licence gate: the ONLY sources that may feed shipped statistics. Anything else is refused.
# --------------------------------------------------------------------------------------------------------
SHIP_SOURCES = ("sms_uci", "oasst1", "hh_rlhf_helpful", "tatoeba_eng", "c4_en", "gutenberg")
EVAL_ONLY_SOURCES = ("dailydialog", "empathetic", "wiki_misspellings", "birkbeck")

# Sources whose cast of capitalised names is a property of the corpus, not of anybody's typing: Tatoeba's
# translation exercises are about "Tom" and "Mary", the Gutenberg novels about Darcy, Rochester and Zarathustra.
# Their contribution to a NAME is left out (see `capital_forms`, `Prepared.drop`); every other word they teach is kept.
NARRATIVE_SOURCES = ("tatoeba_eng", "gutenberg")
# Sources in which an assistant is being addressed ("Hey Assistant, ...", "Hello Open Assistant"): the addressee's
# name is not something one writes to a friend.
ASSISTANT_SOURCES = ("oasst1", "hh_rlhf_helpful")

# --------------------------------------------------------------------------------------------------------
# Tokenisation. This is a SPECIFICATION shared by this script, the Python reference runtime and
# NgramModel.kt (which has a unit test pinning the same vectors).
#   word    [A-Za-z]+('[A-Za-z]+)*   lower-cased, ASCII apostrophe (the board and the corpus normalisation emit ')
#   number  [0-9]+([.,][0-9]+)*      one token <num>
#   comma   ,                        one token <comma>
#   stop    [.!?]+                   sentence end: the next token starts a new sentence (<s>)
#   anything else (quotes, brackets, colons, dashes, emoji, newlines inside a unit) is transparent.
# A newline in the live field also starts a new sentence (the runtime handles it before tokenising).
# --------------------------------------------------------------------------------------------------------
TOKEN_RE = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*|[0-9]+(?:[.,][0-9]+)*|[.!?]+|,")
WORD_ONLY_RE = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")

# special token ids are M, M+1, M+2, M+3 for a model with M words
SPECIALS = ("<s>", "<comma>", "<num>", "<unk>")
MAX_WORDS = 65000          # ids must stay below 65532 (16 bits, four specials on top)


# --------------------------------------------------------------------------------------------------------
# Text cleaning before tokenisation. The corpora carry HTML-escaped text (`&amp;`, `&lt;#&gt;`, `don&apos;t`),
# placeholders (`<#>` for a number in the SMS collection, `<DECIMAL>`, `<TIME>`, `<URL>`, `<EMAIL>`), markup tags
# (`<p>`, `</script>`) and URLs. Tokenised as they stand they teach the model the "words" amp, lt, gt, apos, url,
# decimal and p. So: entities are decoded first; a number placeholder becomes a number; a URL, an e-mail address, any
# other <tag> and any other placeholder end the sentence (a window must not run across the gap they leave).
# --------------------------------------------------------------------------------------------------------
NUM_PLACEHOLDER_RE = re.compile(r"<(?:#|DECIMAL|TIME)>")
BREAK_RE = re.compile(r"https?://\S+|www\.\S+|[\w.+-]+@[\w-]+\.[\w.-]+|</?[A-Za-z!?][^<>\s]{0,30}>|<[A-Z_]{2,20}>")
# an entity whose ampersand was lost on the way ("Service Center amp; Phone")
ENTITY_FRAGMENT_RE = re.compile(r"(?<=\s)(?:amp|lt|gt|quot|apos|nbsp);")
ASSISTANT_RE = re.compile(r"\b(?:open[ -])?assistant\b", re.IGNORECASE)
# "Mr. Elton", "Dr. Watson": the stop after a title is not a sentence end (without this every name that follows a
# title looks sentence-initial, which hides it from the capitalisation statistics and teaches <s> -> Elton)
TITLE_DOT_RE = re.compile(r"\b(Mr|Mrs|Ms|Dr|Prof|Capt|Col|Gen|Gov|Lt|Sgt|Rev|Hon|Mme|Mlle)\.(?=\s+[A-Z])")


def clean_unit(text, source=None):
    """One training unit, ready for `tokens_of`. Pure function of (text, source): no state, no locale."""
    t = html.unescape(text)
    t = ENTITY_FRAGMENT_RE.sub(" ", t)
    t = TITLE_DOT_RE.sub(r"\1", t)
    t = NUM_PLACEHOLDER_RE.sub(" 0 ", t)
    t = BREAK_RE.sub(" . ", t)
    if source in ASSISTANT_SOURCES:
        t = ASSISTANT_RE.sub(" . ", t)
    return t


def tokens_of(text):
    """Yield ('w', lowercase word) / ('n',) / ('c',) / ('s',) events for one text."""
    for m in TOKEN_RE.finditer(text):
        t = m.group(0)
        c = t[0]
        if c.isalpha():
            yield ("w", t.lower())
        elif c.isdigit():
            yield ("n", None)
        elif c == ",":
            yield ("c", None)
        else:
            yield ("s", None)


def read_dictionary():
    words = []
    with open(ASSETS / "dict_full_en.txt", "r", encoding="utf-8") as f:
        for line in f:
            w = line.strip()
            if w:
                words.append(w)
    return words


def read_train(cache: Path):
    """{source: [cleaned unit text, ...]} in file order, refusing anything that is not a ship source."""
    path = cache / "derived" / "train_units.tsv"
    out = defaultdict(list)
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t", 2)
            if len(parts) != 3:
                continue
            src = parts[0]
            if src in EVAL_ONLY_SOURCES:
                raise SystemExit(f"refusing eval-only source {src!r} in the training input")
            if src not in SHIP_SOURCES:
                raise SystemExit(f"refusing source {src!r}: not on the SHIP list {SHIP_SOURCES}")
            out[src].append(clean_unit(parts[2], src))
    return out


# --------------------------------------------------------------------------------------------------------
# Model parameters. Everything that influences the output byte for byte is here, and is recorded in the
# provenance block of the docs. The DEFAULTS are the values tuned on the DEV split (see docs).
# --------------------------------------------------------------------------------------------------------
class Params:
    def __init__(self, **kw):
        self.M = 50000                       # words in the model (ids 0..M-1, sorted by unigram score)
        self.N = 4                           # highest n-gram order
        # relative per-token weight of each source when counts are pooled
        self.weights = {"sms_uci": 3.0, "oasst1": 2.0, "hh_rlhf_helpful": 2.0, "tatoeba_eng": 0.5,
                        "c4_en": 1.0, "gutenberg": 1.0}
        self.D = {2: 1.0, 3: 1.0, 4: 1.0}    # absolute discount per order (weighted-count units)
        self.uni_mix = 0.5                   # unigram = cont^a * raw^(1-a), a = uni_mix
        # pruning: keep an entry when its likelihood gain (count * ln(p / backoff estimate)) >= theta,
        # at most K per context, and only keep a context whose summed gain >= ctx_gain
        self.theta = {2: 0.6, 3: 10.2, 4: 20.3}
        self.K = {2: 1000, 3: 40, 4: 12}
        self.ctx_gain = {2: 0.0, 3: 12.2, 4: 24.4}
        self.unit = 12.0                     # quantisation: 1/unit nat per step
        self.cap_min_count = 15              # capitalisation forms: min mid-sentence occurrences
        self.cap_min_ratio = 0.9             # ... and min share of them that are capitalised
        self.drop_narrative_names = True     # names count only where they come from a non-narrative source
        self.name_min_count = 3              # ... a name: at least this many capitalised mid-sentence uses, 90 % of them
        for k, v in kw.items():
            if not hasattr(self, k):
                raise TypeError(k)
            setattr(self, k, v)


ID_BITS = 16
BOS_OFF, COMMA_OFF, NUM_OFF, UNK_OFF = 0, 1, 2, 3     # special id = M + offset


def mask_bits(n_tokens):
    return np.uint64((1 << (ID_BITS * n_tokens)) - 1)


# --------------------------------------------------------------------------------------------------------
# Stage 1: vocabulary and encoded event streams
# --------------------------------------------------------------------------------------------------------
def encode_units(units, wid, M):
    """Event stream for a list of unit texts: int32 ids, <s> at every unit and after every sentence end."""
    BOS, COMMA, NUM, UNK = M + BOS_OFF, M + COMMA_OFF, M + NUM_OFF, M + UNK_OFF
    out = []
    for u in units:
        out.append(BOS)
        last_bos = True
        for kind, w in tokens_of(u):
            if kind == "w":
                out.append(wid.get(w, UNK)); last_bos = False
            elif kind == "n":
                out.append(NUM); last_bos = False
            elif kind == "c":
                out.append(COMMA); last_bos = False
            elif not last_bos:
                out.append(BOS); last_bos = True
    return np.asarray(out, dtype=np.int32)


def provisional_vocab(units_by_src, weights, dict_words, M, names=frozenset()):
    """Top-M words of (dictionary + 'a' + 'i') by weighted raw frequency; ties by the word itself. A NAME
    (`capital_forms`) is not counted where it comes from a narrative source."""
    allowed = set(dict_words) | {"a", "i"}
    cnt = defaultdict(float)
    for src in SHIP_SOURCES:
        wt = weights.get(src, 0.0)
        if wt <= 0:
            continue
        skip = names if src in NARRATIVE_SOURCES else ()
        for u in units_by_src[src]:
            for kind, w in tokens_of(u):
                if kind == "w" and w in allowed and w not in skip:
                    cnt[w] += wt
    ranked = sorted(cnt.items(), key=lambda kv: (-kv[1], kv[0]))
    return [w for w, _ in ranked[:M]]


# --------------------------------------------------------------------------------------------------------
# Stage 2: counting. Windows of order n end at a word target; the n-1 older tokens are context. A window
# never crosses a sentence start: <s> may only be its OLDEST token. <unk> may only be the oldest token too
# (so that continuation counts of lower orders stay complete); windows whose context holds <unk> are
# dropped when the tables are stored.
# --------------------------------------------------------------------------------------------------------
def window_codes(E, n, M, drop=None):
    """Codes of the windows of order n. `drop` (bool per id, optional) lists target words that must not be
    counted from this stream: a window whose TARGET is one of them is left out, at every order alike (so the
    continuation counts of the lower orders stay consistent)."""
    BOS, UNK = M + BOS_OFF, M + UNK_OFF
    N = len(E)
    idx = np.arange(N, dtype=np.int64)
    lastbos = np.maximum.accumulate(np.where(E == BOS, idx, -1))
    pos = idx - lastbos
    valid = (E < M) & (pos >= n - 1) & (idx >= n - 1)
    if drop is not None:
        valid &= ~drop[E]
    if n >= 3:
        cu = np.concatenate([[0], np.cumsum((E == UNK).astype(np.int64))])
        lo = np.clip(idx - n + 2, 0, N)
        valid &= (cu[idx] - cu[lo]) == 0
    t = idx[valid]
    code = np.zeros(len(t), dtype=np.uint64)
    for k in range(n):
        code |= E[t - k].astype(np.uint64) << np.uint64(ID_BITS * k)
    return code


def count_orders(ev, weights, N, M, drop=None):
    """Per order n: (codes, vals). vals are weighted raw counts for the top order and weighted
    continuation counts (distinct left extensions, per source) below it; n-grams that start at <s> cannot be
    extended and keep their raw counts."""
    BOS = M + BOS_OFF
    uniq = {}
    for src, E in ev.items():
        d = {}
        dr = drop.get(src) if drop else None
        for n in range(1, N + 1):
            u, c = np.unique(window_codes(E, n, M, dr), return_counts=True)
            d[n] = (u, c.astype(np.float64))
        uniq[src] = d
    raw1 = np.zeros(M, dtype=np.float64)
    for src in sorted(ev):
        u, raw = uniq[src][1]
        raw1[(u & np.uint64(0xFFFF)).astype(np.int64)] += raw * weights.get(src, 0.0)
    tables = {}
    for n in range(1, N + 1):
        allc, allv = [], []
        for src in sorted(ev):
            w = weights.get(src, 0.0)
            if w <= 0:
                continue
            u, raw = uniq[src][n]
            if n == N:
                val = raw
            else:
                u2, _ = uniq[src][n + 1]
                gu, gc = np.unique(u2 & mask_bits(n), return_counts=True)
                pos = np.clip(np.searchsorted(gu, u), 0, max(len(gu) - 1, 0))
                hit = (gu[pos] == u) if len(gu) else np.zeros(len(u), bool)
                cont = np.where(hit, gc[pos], 0).astype(np.float64)
                oldest = (u >> np.uint64(ID_BITS * (n - 1))) & np.uint64(0xFFFF)
                val = np.where(oldest == BOS, raw, cont)
            allc.append(u); allv.append(val * w)
        c = np.concatenate(allc); v = np.concatenate(allv)
        u, inv = np.unique(c, return_inverse=True)
        s = np.bincount(inv, weights=v, minlength=len(u))
        keep = s > 0
        tables[n] = (u[keep], s[keep])
    return tables, raw1


def unigram_order(ev, weights, M, uni_mix, drop=None):
    """Pass A (provisional ids): weighted raw and continuation counts -> unigram score -> final id order."""
    uniq = {}
    raw1 = np.zeros(M)
    cc1 = np.zeros(M)
    for src in sorted(ev):
        wt = weights.get(src, 0.0)
        if wt <= 0:
            continue
        E = ev[src]
        dr = drop.get(src) if drop else None
        u1, c1 = np.unique(window_codes(E, 1, M, dr), return_counts=True)
        raw1[u1.astype(np.int64)] += c1 * wt
        u2 = np.unique(window_codes(E, 2, M, dr))
        gu, gc = np.unique(u2 & mask_bits(1), return_counts=True)
        cc1[gu.astype(np.int64)] += gc * wt
    return unigram_probs(raw1, cc1, uni_mix)


def unigram_probs(raw1, cc1, uni_mix):
    """p1 ~ cont^a * raw^(1-a), normalised over the vocabulary (words never seen get the floor)."""
    a = uni_mix
    with np.errstate(divide="ignore"):
        lg = a * np.log(np.maximum(cc1, 1e-12)) + (1 - a) * np.log(np.maximum(raw1, 1e-12))
    lg -= lg.max()
    p = np.exp(lg)
    return p / p.sum()


def remap_events(ev, perm):
    return {src: perm[E] for src, E in ev.items()}


# --------------------------------------------------------------------------------------------------------
# Stage 3: interpolated Kneser-Ney with one absolute discount per order
#   p_n(w|h) = max(c(hw) - D_n, 0) / c(h) + gamma(h) p_{n-1}(w|h'),   gamma(h) = sum_w min(c(hw), D_n) / c(h)
# (c are weighted raw counts at the top order, weighted continuation counts below). The unigram p_1 is
# `unigram_probs`.
# --------------------------------------------------------------------------------------------------------
class OrderTable:
    pass


def kneser_ney(tables, p1, P):
    out = {}
    prev = None
    M = P.M
    for n in range(2, P.N + 1):
        codes, val = tables[n]
        ctx = codes >> np.uint64(ID_BITS)
        uc, start, inv = np.unique(ctx, return_index=True, return_inverse=True)
        T = np.bincount(inv, weights=val)
        d = P.D[n]
        disc = np.minimum(val, d)
        gam = np.bincount(inv, weights=disc) / T
        w = (codes & np.uint64(0xFFFF)).astype(np.int64)
        if n == 2:
            plow = p1[w]
        else:
            lcodes, lp = prev
            lc = codes & mask_bits(n - 1)
            pos = np.searchsorted(lcodes, lc)
            pos = np.clip(pos, 0, len(lcodes) - 1)
            if not (lcodes[pos] == lc).all():
                raise RuntimeError("lower-order entry missing")
            plow = lp[pos]
        p = (val - disc) / T[inv] + gam[inv] * plow
        t = OrderTable()
        t.codes, t.val, t.p, t.plow, t.gam_entry, t.inv, t.uc = codes, val, p, plow, gam[inv], inv, uc
        out[n] = t
        prev = (codes, p)
    return out


# --------------------------------------------------------------------------------------------------------
# Stage 4: prune by likelihood gain, cap per context, quantise
# --------------------------------------------------------------------------------------------------------
class Sparse:
    """One stored order: sorted context keys, entry count per context, backoff weight per context,
    entries (word id, quantised ln p) strongest first inside each context."""
    pass


def prune_quantise(t, n, P, M):
    UNK = M + UNK_OFF
    codes, val, p, plow, gam_e = t.codes, t.val, t.p, t.plow, t.gam_entry
    q_back = gam_e * plow
    with np.errstate(divide="ignore", invalid="ignore"):
        gain = np.where(p > q_back, val * np.log(p / q_back), 0.0)
    ctx = codes >> np.uint64(ID_BITS)
    # contexts holding <unk> are unusable at run time
    bad = np.zeros(len(codes), dtype=bool)
    for k in range(n - 1):
        bad |= ((ctx >> np.uint64(ID_BITS * k)) & np.uint64(0xFFFF)) == np.uint64(UNK)
    sel = (gain >= P.theta[n]) & ~bad
    idx = np.nonzero(sel)[0]
    # within a context: strongest p first (ties: lower word id first), then cap
    order = np.lexsort(((codes[idx] & np.uint64(0xFFFF)).astype(np.int64), -p[idx], ctx[idx]))
    idx = idx[order]
    c = ctx[idx]
    first = np.ones(len(idx), dtype=bool)
    first[1:] = c[1:] != c[:-1]
    grp = np.cumsum(first) - 1
    gstart = np.nonzero(first)[0]
    rank = np.arange(len(idx)) - gstart[grp]
    keepk = rank < P.K[n]
    idx, c, grp = idx[keepk], c[keepk], grp[keepk]
    # context-level minimum summed gain
    if P.ctx_gain[n] > 0 and len(idx):
        ug, inv = np.unique(c, return_inverse=True)
        gsum = np.bincount(inv, weights=gain[idx])
        okc = gsum[inv] >= P.ctx_gain[n]
        idx, c = idx[okc], c[okc]
    # sort contexts ascending by key (stable keeps the within-context order)
    ordc = np.argsort(c, kind="stable")
    idx, c = idx[ordc], c[ordc]
    keys, cstart, cnt = np.unique(c, return_index=True, return_counts=True)
    pe, ple = p[idx], plow[idx]
    sum_p = np.add.reduceat(pe, cstart) if len(idx) else np.zeros(0)
    sum_pl = np.add.reduceat(ple, cstart) if len(idx) else np.zeros(0)
    with np.errstate(divide="ignore", invalid="ignore"):
        bow = np.log(np.maximum(1.0 - sum_p, 1e-9) / np.maximum(1.0 - sum_pl, 1e-9))
    s = Sparse()
    s.n = n
    s.keys = keys
    s.cnt = cnt
    if (cnt >= (1 << (8 * CNT_BYTES[n]))).any():
        raise RuntimeError("context with too many entries for its count field")
    s.bow = np.clip(np.rint(bow * P.unit), -128, 127).astype(np.int8)
    s.ws = (codes[idx] & np.uint64(0xFFFF)).astype(np.uint16)
    s.q = np.clip(np.rint(-np.log(np.minimum(pe, 1.0)) * P.unit), 0, 255).astype(np.uint8)
    return s


def quantise_unigram(p1, P):
    return np.clip(np.rint(-np.log(np.maximum(p1, 1e-300)) * P.unit), 0, 255).astype(np.uint8)


# --------------------------------------------------------------------------------------------------------
# Capitalisation forms: a word whose mid-sentence occurrences in the TRAIN text are mostly capitalised
# (I, I'm, Monday, English, Tom ...) is suggested with a capital first letter. Words in casing_en.txt keep
# whatever CasingRules says at run time (acronyms, brands).
# --------------------------------------------------------------------------------------------------------
I_FORMS = ("i", "i'm", "i'll", "i've", "i'd")


def capital_counts(units_by_src):
    """(cap, low): per lower-case word, how often its mid-sentence occurrences in the TRAIN text are capitalised
    (cap) and written in lower case (low). The first word of a unit or of a sentence says nothing and is not
    counted. Any word of the text counts, not only the vocabulary."""
    cap = defaultdict(int)
    low = defaultdict(int)
    for src in SHIP_SOURCES:
        for u in units_by_src[src]:
            first = True
            for m in TOKEN_RE.finditer(u):
                t = m.group(0)
                c = t[0]
                if c.isalpha():
                    lw = t.lower()
                    if not first:
                        if t == lw:
                            low[lw] += 1
                        elif t[0].isupper() and (len(t) == 1 or t[1:] == t[1:].lower() or lw in ("i'm", "i'll", "i've", "i'd")):
                            cap[lw] += 1
                        elif t[0].isupper() and len(t) > 1 and t.split("'")[0] == "I":
                            cap[lw] += 1
                    first = False
                elif c.isdigit() or c == ",":
                    first = False
                else:
                    first = True
    return cap, low


def capital_forms(counts, min_count, min_ratio):
    """Lower-case words with at least `min_count` capitalised mid-sentence occurrences, at least `min_ratio` of
    all their mid-sentence occurrences: I, I'm, Monday, English, Tom, Darcy ..."""
    cap, low = counts
    return {w for w in sorted(cap) if cap[w] >= min_count and cap[w] / (cap[w] + low.get(w, 0)) >= min_ratio}


def casing_forms(units_by_src, wid, P, forms=None):
    """{model id: 1}: the capital forms (cap_min_count occurrences) that the model holds; they are suggested with a
    capital first letter."""
    if forms is None:
        forms = capital_forms(capital_counts(units_by_src), P.cap_min_count, P.cap_min_ratio)
    return {wid[w]: 1 for w in sorted(forms) if w in wid}


def name_words(forms):
    """The capitalised words that are names of something (everything but the pronoun I and its contractions)."""
    return {w for w in forms if w not in I_FORMS}


# --------------------------------------------------------------------------------------------------------
# Stage 5: the file. Little-endian. See docs/PREDICTION_BENCHMARK.md "Round 19 results" for the prose.
#   header (64 bytes)  magic "CKNG", u16 version, u16 flags, u32 M, u32 dictCount, u32 dictCrc32,
#                      u32 nExtras, u32 nCase, (u32 contexts, u32 entries) for orders 2,3,4, u8 unit, pad
#   q1[M]      u8      unigram -ln p * unit, non-decreasing in id (id 0 is the most likely word)
#   dictIdx[M] u24     index of the word in dict_full_en.txt, or dictCount + k for the k-th extra word
#   extras             nExtras * (u8 length, ascii bytes)       ("a", "i": single letters the dictionary omits)
#   case       nCase * (u16 id, u8 kind)  sorted by id; kind 1 = capitalise the first letter
#   per order: keys (u16 | u32 | u48 packed, ascending), cnt u8[ctx], bow s8[ctx], ws u16[entries], q u8[entries]
#   context key = (older token << 16*(k-1)) | ... | most recent token; special tokens: M=<s>, M+1=<comma>, M+2=<num>
#   an entry's score is -q / unit nats (ln p); a context's bow is bow / unit nats added when a word is not stored
# --------------------------------------------------------------------------------------------------------
MAGIC = b"CKNG"
VERSION = 1
KEY_BYTES = {2: 2, 3: 4, 4: 6}
CNT_BYTES = {2: 2, 3: 1, 4: 1}       # entries per context: u16 for the bigram heads, u8 above


def pack_keys(keys, nbytes):
    arr = np.zeros((len(keys), nbytes), dtype=np.uint8)
    for sh in range(nbytes):
        arr[:, sh] = ((keys >> np.uint64(8 * sh)) & np.uint64(0xFF)).astype(np.uint8)
    return arr.tobytes()


def write_asset(P, words, dict_words, dict_crc, q1, case_kinds, sparse):
    didx = {w: i for i, w in enumerate(dict_words)}
    extras = []
    dict_idx = np.zeros(len(words), dtype=np.int64)
    for i, w in enumerate(words):
        if w in didx:
            dict_idx[i] = didx[w]
        else:
            if w not in extras:
                extras.append(w)
            dict_idx[i] = len(dict_words) + extras.index(w)
    hdr = bytearray()
    hdr += MAGIC + struct.pack("<HH", VERSION, 0)
    hdr += struct.pack("<IIIII", len(words), len(dict_words), dict_crc, len(extras), len(case_kinds))
    for n in (2, 3, 4):
        sp = sparse.get(n)
        hdr += struct.pack("<II", 0 if sp is None else len(sp.keys), 0 if sp is None else len(sp.ws))
    hdr += struct.pack("<B", int(P.unit)) + b"\0\0\0"
    hdr += b"\0" * (64 - len(hdr))
    out = bytearray(hdr)
    out += q1.tobytes()
    out += b"".join(int(v).to_bytes(3, "little") for v in dict_idx)
    for w in extras:
        out += bytes([len(w)]) + w.encode("ascii")
    for i in sorted(case_kinds):
        out += struct.pack("<HB", i, case_kinds[i])
    for n in (2, 3, 4):
        sp = sparse.get(n)
        if sp is None:
            continue
        out += pack_keys(sp.keys, KEY_BYTES[n])
        out += sp.cnt.astype('<u%d' % CNT_BYTES[n]).tobytes()
        out += sp.bow.tobytes()
        out += sp.ws.astype("<u2").tobytes()
        out += sp.q.tobytes()
    return bytes(out)


# --------------------------------------------------------------------------------------------------------
# The pipeline
# --------------------------------------------------------------------------------------------------------
class Prepared:
    pass


def drop_masks(names, wid, M):
    """{narrative source: bool mask over ids (and the four specials)} of the target words that source may not
    teach: the names (see NARRATIVE_SOURCES). Empty when `names` is."""
    mask = np.zeros(M + 4, dtype=bool)
    for w in names:
        if w in wid:
            mask[wid[w]] = True
    return {src: mask for src in NARRATIVE_SOURCES} if names else {}


def prepare(units_by_src, dict_words, P):
    counts = capital_counts(units_by_src)
    forms = capital_forms(counts, P.cap_min_count, P.cap_min_ratio)
    # names: a looser test than the display one, because a name that mostly starts sentences ("Bruno is ...") is
    # rarely seen in the middle of one
    names = name_words(capital_forms(counts, P.name_min_count, P.cap_min_ratio)) if P.drop_narrative_names else set()
    prov = provisional_vocab(units_by_src, P.weights, dict_words, P.M, names)
    wid0 = {w: i for i, w in enumerate(prov)}
    ev = {src: encode_units(units_by_src[src], wid0, len(prov)) for src in SHIP_SOURCES}
    M = len(prov)
    p1u = unigram_order(ev, P.weights, M, P.uni_mix, drop_masks(names, wid0, M))
    order = sorted(range(M), key=lambda i: (-p1u[i], i))
    perm = np.arange(M + 4, dtype=np.int32)
    for new, old in enumerate(order):
        perm[old] = new
    prep = Prepared()
    prep.M = M
    prep.words = [prov[i] for i in order]
    prep.wid = {w: i for i, w in enumerate(prep.words)}
    prep.ev = remap_events(ev, perm)
    prep.p1 = p1u[np.asarray(order)]
    prep.forms = forms
    prep.names = names
    prep.drop = drop_masks(names, prep.wid, M)
    return prep


def estimate_size(sparse, M, extras=("a", "i"), n_case=0):
    """Bytes of the file for these stored orders (exact for format v1)."""
    size = 64 + M + 3 * M + sum(1 + len(w) for w in extras) + 3 * n_case
    for n, sp in sparse.items():
        size += len(sp.keys) * (KEY_BYTES[n] + CNT_BYTES[n] + 1) + len(sp.ws) * 3
    return size


def finish(prep, tables, P, units_by_src, dict_words, dict_crc, kn=None):
    sparse = {}
    kn = kn or kneser_ney(tables, prep.p1, P)
    for n in range(2, P.N + 1):
        sparse[n] = prune_quantise(kn[n], n, P, prep.M)
    q1 = quantise_unigram(prep.p1, P)
    cases = casing_forms(units_by_src, prep.wid, P, getattr(prep, "forms", None))
    return write_asset(P, prep.words, dict_words, dict_crc, q1, cases, sparse), sparse, q1, cases


def build(cache, P):
    """Full pipeline: returns (bytes, report dict)."""
    import zlib
    t0 = time.time()
    units = read_train(cache)
    dict_words = read_dictionary()
    dict_crc = zlib.crc32((ASSETS / "dict_full_en.txt").read_bytes())
    prep = prepare(units, dict_words, P)
    tables, _raw1 = count_orders(prep.ev, P.weights, P.N, prep.M, prep.drop)
    data, sparse, q1, cases = finish(prep, tables, P, units, dict_words, dict_crc)
    report = {
        "bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "words": prep.M,
        "case_forms": len(cases),
        "orders": {str(n): {"contexts": int(len(sp.keys)), "entries": int(len(sp.ws))} for n, sp in sparse.items()},
        "train_units": {src: len(units[src]) for src in SHIP_SOURCES},
        "train_events": {src: int(len(prep.ev[src])) for src in SHIP_SOURCES},
        "dict_words": len(dict_words),
        "dict_crc32": dict_crc,
        "params": {
            "M": P.M, "N": P.N, "weights": P.weights, "D": {str(k): v for k, v in P.D.items()},
            "uni_mix": P.uni_mix, "theta": {str(k): v for k, v in P.theta.items()},
            "K": {str(k): v for k, v in P.K.items()}, "ctx_gain": {str(k): v for k, v in P.ctx_gain.items()},
            "unit": P.unit, "cap_min_count": P.cap_min_count, "cap_min_ratio": P.cap_min_ratio,
            "drop_narrative_names": P.drop_narrative_names, "name_min_count": P.name_min_count,
        },
        "names_left_out_of_narrative_sources": len(prep.names),
        "seconds": round(time.time() - t0, 1),
    }
    return data, report


def main(argv=None):
    import json
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--cache", required=True, help="benchmark cache (contains derived/train_units.tsv)")
    ap.add_argument("--out", default=str(ASSETS / "ngram_en.bin"))
    ap.add_argument("--provenance", default=str(REPO / "scripts" / "ngram_en.provenance.json"))
    ap.add_argument("--verify", action="store_true", help="build twice and require identical bytes")
    args = ap.parse_args(argv)
    P = Params()
    data, report = build(Path(args.cache), P)
    if args.verify:
        data2, report2 = build(Path(args.cache), P)
        if data2 != data:
            raise SystemExit("NOT DETERMINISTIC: two builds differ")
        print("verified: two builds are byte-identical")
    Path(args.out).write_bytes(data)
    Path(args.provenance).write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
    print(json.dumps(report, indent=2, sort_keys=True))
    if len(data) > 3_000_000:
        raise SystemExit(f"asset is {len(data)} bytes: over the 3,000,000 byte budget")


if __name__ == "__main__":
    main()
