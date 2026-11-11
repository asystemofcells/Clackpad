"""Corpus adapters: raw downloads -> (doc_id, [text blocks]) and then typeable
evaluation/training UNITS.

A unit is one thing a user could plausibly send from a keyboard: a short message
or a single sentence, normalised to the printable ASCII a QWERTY phone board
emits (see common.normalise_unit). Documents are the split granularity (a
message, a message tree, a conversation, a web page, a book); units never cross
documents, so splitting by document keeps a conversation or a book from
straddling train and test.
"""

import bz2
import gzip
import json
import re
import zipfile
from pathlib import Path

from common import (
    normalise_unit,
    split_sentences,
    stable_hash,
    SPLIT_SALT,
    word_tokens,
)

MAX_UNIT_CHARS = 160


def _pq():
    try:
        import pyarrow.parquet as pq  # noqa: WPS433
    except ImportError as e:  # pragma: no cover
        raise SystemExit("pyarrow is required to read the parquet corpora: pip install pyarrow") from e
    return pq


# ---------------------------------------------------------------------------
# Unit extraction
# ---------------------------------------------------------------------------
def units_from_text(text: str, max_chars: int = MAX_UNIT_CHARS, max_units: int = 10_000):
    """Split a raw text block into typeable units. A line short enough to be a
    message stays whole (so internal sentence boundaries are kept for the
    autocap tests); longer lines are split into sentences."""
    out = []
    for para in re.split(r"[\r\n]+", text):
        para = para.strip()
        if not para:
            continue
        cands = [para] if len(para) <= max_chars else split_sentences(para)
        for c in cands:
            n = normalise_unit(c)
            if n is None or len(n) > max_chars or len(n) < 2:
                continue
            toks = word_tokens(n)
            if not toks or any(len(t) > 24 for t in toks):
                continue
            letters = sum(ch.isalpha() for ch in n)
            if letters < 0.6 * len(n):  # tables, code, numeric junk
                continue
            out.append(n)
            if len(out) >= max_units:
                return out
    return out


# ---------------------------------------------------------------------------
# Adapters. Each yields (doc_id: str, blocks: list[str]).
# ---------------------------------------------------------------------------
def iter_sms_uci(raw: Path):
    z = zipfile.ZipFile(raw / "sms" / "smsspamcollection.zip")
    for i, line in enumerate(z.read("SMSSpamCollection").decode("utf-8", "replace").splitlines()):
        if "\t" not in line:
            continue
        label, text = line.split("\t", 1)
        if label != "ham":  # spam is promotional text, not conversation
            continue
        yield f"sms{i}", [text]


def iter_oasst1(raw: Path):
    pq = _pq()
    seen = set()
    for name in ("train", "validation"):
        tbl = pq.read_table(raw / "oasst1" / f"{name}.parquet", columns=["message_id", "message_tree_id", "text", "role", "lang", "deleted"])
        cols = tbl.to_pydict()
        for i in range(tbl.num_rows):
            if cols["role"][i] != "prompter" or cols["lang"][i] != "en" or cols["deleted"][i]:
                continue
            mid = cols["message_id"][i]
            if mid in seen:
                continue
            seen.add(mid)
            # The split unit is the whole message TREE so a reply chain never
            # straddles splits; the doc id used for the split is the tree id.
            yield cols["message_tree_id"][i], [cols["text"][i]]


_HH_TURN = re.compile(r"\n\n(Human|Assistant): ")


def iter_hh_rlhf(raw: Path):
    seen_turns = set()
    for name in ("helpful-base-train", "helpful-base-test"):
        with gzip.open(raw / "hh_rlhf" / f"{name}.jsonl.gz", "rt", encoding="utf-8") as f:
            for line in f:
                chosen = json.loads(line)["chosen"]
                parts = _HH_TURN.split("\n\n" + chosen.lstrip("\n"))
                # parts = ['', 'Human', text, 'Assistant', text, ...]
                humans = [parts[i + 1].strip() for i in range(1, len(parts) - 1, 2) if parts[i] == "Human"]
                if not humans:
                    continue
                doc = f"hh{stable_hash('hh', humans[0]):016x}"
                fresh = []
                for h in humans:
                    k = stable_hash("hhturn", h)
                    if k in seen_turns:
                        continue
                    seen_turns.add(k)
                    fresh.append(h)
                if fresh:
                    yield doc, fresh


def iter_tatoeba_eng(raw: Path):
    with bz2.open(raw / "tatoeba" / "eng_sentences.tsv.bz2", "rt", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3 or parts[1] != "eng":
                continue
            yield f"tt{parts[0]}", [parts[2]]


def iter_c4_en(raw: Path, max_sentences_per_doc: int = 30):
    with open(raw / "c4" / "c4-en-00000-prefix.jsonl", "r", encoding="utf-8") as f:
        for line in f:
            d = json.loads(line)
            yield d["url"], [d["text"]]


_GUT_START = re.compile(r"\*\*\* ?START OF (THE|THIS) PROJECT GUTENBERG EBOOK[^\n]*\n", re.I)
_GUT_END = re.compile(r"\*\*\* ?END OF (THE|THIS) PROJECT GUTENBERG EBOOK", re.I)


def iter_gutenberg(raw: Path):
    for p in sorted((raw / "gutenberg").glob("pg*.txt")):
        text = p.read_text(encoding="utf-8", errors="replace")
        m = _GUT_START.search(text)
        if m:
            text = text[m.end():]
        e = _GUT_END.search(text)
        if e:
            text = text[: e.start()]
        text = text.replace("\r\n", "\n").replace("_", "")
        # Join hard-wrapped lines inside a paragraph (paragraphs are blank-line separated).
        paras = [re.sub(r"\s*\n\s*", " ", para).strip() for para in re.split(r"\n\s*\n", text)]
        paras = [x for x in paras if len(x) > 30 and not x.isupper()]
        yield p.stem, paras


def iter_dailydialog(raw: Path):
    z = zipfile.ZipFile(raw / "dailydialog" / "data.zip")
    for d in json.loads(z.read("data/dialogues.json")):
        yield d["dialogue_id"], [t["utterance"] for t in d["turns"]]


def iter_empathetic(raw: Path):
    pq = _pq()
    seen = set()
    for name in ("train", "test"):
        tbl = pq.read_table(raw / "empathetic" / f"{name}.parquet", columns=["conv_id", "conversations"])
        for conv_id, conv in zip(tbl.column("conv_id").to_pylist(), tbl.column("conversations").to_pylist()):
            if conv_id in seen:
                continue
            seen.add(conv_id)
            yield conv_id, [t["content"] for t in conv]


# source id -> (adapter, slice, ship?)
SOURCES = {
    "sms_uci": (iter_sms_uci, "conv", True),
    "oasst1": (iter_oasst1, "conv", True),
    "hh_rlhf_helpful": (iter_hh_rlhf, "conv", True),
    "tatoeba_eng": (iter_tatoeba_eng, "conv", True),
    "c4_en": (iter_c4_en, "formal", True),
    "gutenberg": (iter_gutenberg, "formal", True),
    "dailydialog": (iter_dailydialog, "unseen", False),
    "empathetic": (iter_empathetic, "unseen", False),
}

# Per-source cap on units kept per held-out split (dev and test each). Chosen so
# that every source contributes a comparable amount and a full run stays
# tractable; units are taken in hash-rank order, i.e. a random sample.
EVAL_UNIT_CAP = {
    "sms_uci": 500,
    "oasst1": 500,
    "hh_rlhf_helpful": 500,
    "tatoeba_eng": 500,
    "c4_en": 900,
    "gutenberg": 600,
    "dailydialog": 700,
    "empathetic": 700,
}
# Fraction of TRAIN docs kept per source (deterministic by doc hash) so that the
# huge sources do not drown the small conversational ones in the n-gram stats.
TRAIN_KEEP = {
    "sms_uci": 1.0,
    "oasst1": 1.0,
    "hh_rlhf_helpful": 1.0,
    "tatoeba_eng": 0.15,
    "c4_en": 1.0,
    "gutenberg": 1.0,
}
