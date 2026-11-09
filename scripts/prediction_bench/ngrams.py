"""Train-split reading and n-gram counting shared by build_lists.py and the
baselines. Only the TRAIN split is ever read here (train_units.tsv is written by
make_splits.py and contains nothing from dev/test or from eval-only sources).
"""

import re
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

from common import WORD_RE

# relative weight of each source when building "top used" lists (a conversational
# bias: messages dominate, web text and books top up the long tail)
SOURCE_WEIGHT = {
    "sms_uci": 0.15,
    "oasst1": 0.15,
    "hh_rlhf_helpful": 0.15,
    "tatoeba_eng": 0.15,
    "c4_en": 0.30,
    "gutenberg": 0.10,
}
CONV_SOURCES = ("sms_uci", "oasst1", "hh_rlhf_helpful", "tatoeba_eng")

_TOKEN_OR_BREAK = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*|[.!?]+|[,;:\-()\[\]\"]+")


def iter_train(cache: Path, sources=None):
    """Yield (source, doc, text) from <cache>/derived/train_units.tsv."""
    path = cache / "derived" / "train_units.tsv"
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t", 2)
            if len(parts) != 3:
                continue
            if sources is None or parts[0] in sources:
                yield parts[0], parts[1], parts[2]


def segments(text: str):
    """Lower-cased word lists split at ANY punctuation (so an n-gram never spans a comma,
    a quote or a sentence end). Used for phrase / bigram / trigram lists."""
    seg, out = [], []
    for m in _TOKEN_OR_BREAK.finditer(text):
        t = m.group(0)
        if t[0].isalpha():
            seg.append(t.lower())
        else:
            if seg:
                out.append(seg)
                seg = []
    if seg:
        out.append(seg)
    return out


def sentences(text: str):
    """Lower-cased word lists split ONLY at sentence-final punctuation (.!?). Commas are
    transparent, as they are to a typist's context window. Used by the n-gram model."""
    sent, out = [], []
    for m in _TOKEN_OR_BREAK.finditer(text):
        t = m.group(0)
        if t[0].isalpha():
            sent.append(t.lower())
        elif t[0] in ".!?":
            if sent:
                out.append(sent)
                sent = []
    if sent:
        out.append(sent)
    return out


def weighted_counts(cache: Path, extractor, sources=None):
    """Per-source Counter of whatever `extractor(text)` yields, normalised to a
    weighted frequency (per million units of that source) and summed with SOURCE_WEIGHT.
    Returns (weighted: dict[key]->float, raw: Counter[key]->int, per_source: dict[src]->Counter)."""
    counts = defaultdict(Counter)
    units = Counter()
    current = None
    for src, _doc, text in iter_train(cache, sources):
        if src != current:
            # train_units.tsv is written source by source: once a source is done, drop its
            # singletons (they can never reach a top list and dominate the memory)
            if current is not None:
                counts[current] = Counter({k: v for k, v in counts[current].items() if v > 1})
            current = src
        units[src] += 1
        counts[src].update(extractor(text))
    if current is not None:
        counts[current] = Counter({k: v for k, v in counts[current].items() if v > 1})
    weighted = defaultdict(float)
    raw = Counter()
    for src, c in counts.items():
        w = SOURCE_WEIGHT.get(src, 0.0)
        n = max(units[src], 1)
        for k, v in c.items():
            weighted[k] += w * v / n * 1e6
            raw[k] += v
    return weighted, raw, counts


# ---------------------------------------------------------------------------
# numpy-coded n-gram counting for the Kneser-Ney baseline
# ---------------------------------------------------------------------------
def build_vocab(cache: Path, max_words: int = 40000, min_count: int = 2):
    """Vocabulary = the most frequent train words (raw counts over the whole mixture)."""
    c = Counter()
    for _src, _doc, text in iter_train(cache):
        for m in WORD_RE.finditer(text):
            c[m.group(0).lower()] += 1
    words = [w for w, n in c.most_common(max_words) if n >= min_count]
    return words, c


def encode_corpus(cache: Path, vocab: dict, unk: int, bos: int, eos: int):
    """Return three int32 arrays: unigram ids, and (for bigram/trigram counting) the sentence-padded
    id stream with a -1 separator between sentences. Padding: each sentence is [bos, bos, w1..wn, eos]."""
    stream = []
    for _src, _doc, text in iter_train(cache):
        for sent in sentences(text):
            stream.append(bos); stream.append(bos)
            for w in sent:
                stream.append(vocab.get(w, unk))
            stream.append(eos)
    return np.asarray(stream, dtype=np.int32)
