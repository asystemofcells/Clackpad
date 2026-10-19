"""Shared helpers for the Clackpad prediction / autocorrect benchmark.

Everything here is pure stdlib so the benchmark can be reproduced anywhere.
Nothing in this module touches the network or the cache.
"""

import hashlib
import json
import os
import re
import unicodedata
from decimal import ROUND_HALF_UP, Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
APP_ASSETS = REPO / "clackpad" / "app" / "src" / "main" / "assets"
BENCH_DIR = Path(__file__).resolve().parent

# The cache holds raw corpora and everything derived from them. It is NEVER
# inside the repo (raw text must not be committed).
DEFAULT_CACHE = Path(
    os.environ.get("PREDICTION_BENCH_CACHE", str(Path.home() / ".cache" / "clackpad-prediction-bench"))
)

def pct1(x) -> str:
    """A fraction as a percentage with one decimal, rounded HALF-UP on the shortest decimal form of the
    double, which is what Kotlin's "%.1f".format does, so tables rendered in Python and in Kotlin agree
    digit for digit (Python's own format rounds the exact binary value and can differ in the last digit)."""
    return str(Decimal(repr(float(x) * 100.0)).quantize(Decimal("0.1"), rounding=ROUND_HALF_UP))


# ---------------------------------------------------------------------------
# Split protocol
# ---------------------------------------------------------------------------
# Splits are decided per DOCUMENT (a message, a conversation, a web page, a
# book) from a salted hash, so they are stable across machines, row orders and
# re-downloads, and independent of any tuning. The salt is fixed here and must
# not be changed after the first published numbers (changing it reshuffles the
# test set).
SPLIT_SALT = "clackpad-pred-bench-v1"
SPLIT_TRAIN, SPLIT_DEV, SPLIT_TEST = "train", "dev", "test"
# Percent of the hash space: [0,80) train, [80,90) dev, [90,100) test.
_DEV_LO, _TEST_LO = 80, 90


def stable_hash(*parts: str) -> int:
    """64-bit stable hash of the joined parts (sha1; never Python's hash())."""
    h = hashlib.sha1("\x1f".join(parts).encode("utf-8")).digest()
    return int.from_bytes(h[:8], "big")


def split_of(source: str, doc_id: str) -> str:
    b = stable_hash(SPLIT_SALT, "split", source, doc_id) % 100
    if b < _DEV_LO:
        return SPLIT_TRAIN
    if b < _TEST_LO:
        return SPLIT_DEV
    return SPLIT_TEST


def gold_split_of(gold: str) -> str:
    """dev / test half (50/50) of a misspelling pair, decided by the GOLD word alone.

    Real misspelling lists hold several misspellings of the same target (Birkbeck: about six per word), so a
    split by (typed, gold) pair puts most test pairs on a gold word that also occurs in dev, and a tuner who
    adds per-word entries on dev is then rewarded on test. Hashing the gold word sends every misspelling of a
    word, from every list (public and hand-curated), to the same side."""
    return SPLIT_DEV if stable_hash(SPLIT_SALT, "misspell-gold-split", gold) % 100 < 50 else SPLIT_TEST


def unit_rank(salt: str, *parts: str) -> int:
    """Deterministic pseudo-random rank used to sample evaluation units."""
    return stable_hash(SPLIT_SALT, salt, *parts)


# ---------------------------------------------------------------------------
# Text normalisation and tokenisation (shared by every task and baseline)
# ---------------------------------------------------------------------------
_TYPO_MAP = {
    "‘": "'", "’": "'", "‚": "'", "‛": "'", "′": "'", "´": "'", "`": "'",
    "“": '"', "”": '"', "„": '"', "″": '"',
    "–": "-", "—": "-", "−": "-", "‐": "-", "‑": "-",
    "…": "...", " ": " ", " ": " ", " ": " ", " ": " ", " ": " ", " ": " ",
    "​": "", "﻿": "", "­": "",
}
_TYPO_TRANS = str.maketrans({k: v for k, v in _TYPO_MAP.items()})
_WS_RE = re.compile(r"\s+")


def normalise_unit(s: str):
    """Map typographic punctuation to the ASCII a phone keyboard emits and
    collapse whitespace. Returns None if anything outside printable ASCII is
    left (accents, emoji, other scripts): the benchmark is English/ASCII only
    and a unit we cannot type on the QWERTY board must not be scored."""
    s = s.translate(_TYPO_TRANS)
    s = unicodedata.normalize("NFC", s)
    s = _WS_RE.sub(" ", s).strip()
    if not s:
        return None
    for ch in s:
        o = ord(ch)
        if o < 32 or o > 126:
            return None
    return s


# A "word" for every task: letters, with inner apostrophes kept so that
# contractions (don't, I'm, o'clock) are one token.
WORD_RE = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")
SENT_END_RE = re.compile(r"[.!?]+[\"')\]]*$")


def words_with_spans(text: str):
    return [(m.start(), m.end(), m.group(0)) for m in WORD_RE.finditer(text)]


def word_tokens(text: str):
    return [m.group(0) for m in WORD_RE.finditer(text)]


def split_sentences(text: str):
    """Conservative sentence splitter used for long documents (web pages,
    books). Messages are already one unit."""
    text = _WS_RE.sub(" ", text).strip()
    if not text:
        return []
    parts = re.split(r"(?<=[.!?])[\"')\]]*\s+(?=[A-Z\"'(])", text)
    return [p.strip() for p in parts if p.strip()]


def read_jsonl(path):
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                yield json.loads(line)


def write_jsonl(path, rows):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    n = 0
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=True, separators=(",", ":")) + "\n")
            n += 1
    return n


def load_app_dictionary():
    """The bundled dict_full_en.txt: 118,708 words in frequency order. This is
    exactly the list NativeSuggest scans, so it is the ground truth for what
    the on-device engine can ever predict."""
    words = []
    with open(APP_ASSETS / "dict_full_en.txt", "r", encoding="utf-8") as f:
        for line in f:
            w = line.strip()
            if w:
                words.append(w)
    return words


def load_app_bigrams():
    """The ROUND-7 bigram table of the engine the benchmark froze (commit 809a0e3586), head -> followers
    (strongest first). Since round 19 the app no longer ships it (assets/ngram_en.bin replaced it); the file
    lives in legacy/ so that the Python port of the frozen engine (baselines.AppModel) still reproduces it."""
    out = {}
    with open(BENCH_DIR / "legacy" / "bigrams_en.txt", "r", encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if "\t" not in line:
                continue
            head, rest = line.split("\t", 1)
            fol = [x for x in rest.split(" ") if x]
            if head and fol:
                out[head] = fol
    return out


# ---------------------------------------------------------------------------
# QWERTY geometry (used by the typo generator). Coordinates are key centres in
# key-widths; row stagger matches a standard phone/desktop QWERTY.
# ---------------------------------------------------------------------------
QWERTY_ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
QWERTY_ROW_OFFSET = [0.0, 0.5, 1.5]  # horizontal stagger of each row, in key widths


def qwerty_xy():
    pos = {}
    for r, row in enumerate(QWERTY_ROWS):
        for c, ch in enumerate(row):
            pos[ch] = (c + QWERTY_ROW_OFFSET[r], float(r))
    return pos


def qwerty_neighbours(max_dist: float = 1.5):
    """Keys physically near each key on the real phone QWERTY layout, nearest
    first: centre distance <= max_dist key widths. With the row stagger above
    this admits the left/right neighbours (1.0) and the diagonal keys in the
    adjacent rows (1.12-1.41) but not keys two columns away (>= 1.8)."""
    pos = qwerty_xy()
    out = {}
    for a, (ax, ay) in pos.items():
        ns = []
        for b, (bx, by) in pos.items():
            if a == b:
                continue
            d = ((ax - bx) ** 2 + (ay - by) ** 2) ** 0.5
            if d <= max_dist:
                ns.append((d, b))
        ns.sort()
        out[a] = [b for _, b in ns]
    return out
