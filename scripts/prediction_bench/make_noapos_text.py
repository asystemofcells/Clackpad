#!/usr/bin/env python3
"""Running text with the apostrophes of its contractions typed away: the "missing apostrophe" class, in context.

    python3 scripts/prediction_bench/make_noapos_text.py --sets $BENCH_CACHE/derived/sets --split dev [--per-source 150]

Phone users type "dont", "im", "thats", "cant". A keyboard that restores the apostrophe has to leave the look-alikes
(its, ill, lets, hell, well, were ...) alone when the writer meant the plain word, and it only sees the word before.
Here a held-out unit of edited text is typed whole with the apostrophe removed from every contraction of the closed
list below (n't forms, I'm / I've / I'll / I'd, it's / that's / what's / there's / here's / who's / he's / she's /
how's / where's / let's, and the we / you / they / he / she / it + 're / 've / 'll / 'd forms). Every other word is
untouched, so the plain "its", "well", "were", "hell" of the same text are the false-positive chances. Writes
<sets>/<split>/noapos.jsonl, one unit per row:

    {"id", "slice", "src", "doc", "gold": "<original text>", "typed": "<text without the apostrophes>",
     "edits": [[typed_start, typed_end, "<gold contraction>", "<typed word>", "<family>", <1 if the typed word is also an ordinary word>], ...]}

family is one of nt (don't ...), im (I'm), ve (I've, you've ...), ll (I'll, we'll ...), d (I'd, we'd ...), re (we're,
you're, they're), s (it's, that's, let's ...). ALL-CAPS tokens are skipped (the engine treats them separately). Units
are the first --per-source of each source, in the split's own unit order, that hold at least one contraction. Nothing
here reads another split, and nothing is random.
"""

import argparse
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from common import write_jsonl  # noqa: E402

# the closed list; the capture is the whole token, the family is decided by its ending
CONTRACTION = re.compile(
    r"(?<![A-Za-z'])("
    r"[A-Za-z]+n't|"
    r"I'm|I've|I'll|I'd|"
    r"(?:it|that|what|there|here|who|he|she|how|where|let)'s|"
    r"(?:we|you|they)'(?:re|ve|ll|d)|"
    r"(?:he|she|it)'(?:ll|d)"
    r")(?![A-Za-z'])",
    re.IGNORECASE,
)

# typed forms that are also ordinary English words: a keyboard that always "restores" them would corrupt the plain word
ORDINARY = {"its", "ill", "lets", "hell", "id", "shed", "wed", "well", "were", "wont", "cant", "shell"}


def family(token: str) -> str:
    low = token.lower()
    if low.endswith("n't"):
        return "nt"
    if low == "i'm":
        return "im"
    if low.endswith("'ve"):
        return "ve"
    if low.endswith("'ll"):
        return "ll"
    if low.endswith("'d"):
        return "d"
    if low.endswith("'re"):
        return "re"
    return "s"


def strip_text(text: str):
    out = []
    edits = []
    last = 0
    for m in CONTRACTION.finditer(text):
        tok = m.group(1)
        if tok.isupper():
            continue
        out.append(text[last : m.start(1)])
        typed = tok.replace("'", "")
        start = sum(len(x) for x in out)
        out.append(typed)
        edits.append([start, start + len(typed), tok, typed, family(tok), 1 if typed.lower() in ORDINARY else 0])
        last = m.end(1)
    out.append(text[last:])
    return "".join(out), edits


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--sets", required=True)
    ap.add_argument("--split", required=True)
    ap.add_argument("--per-source", type=int, default=150)
    args = ap.parse_args(argv)
    base = Path(args.sets) / args.split
    rows = []
    for f in sorted(base.glob("*.units.jsonl")):
        n = 0
        for line in f.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            u = json.loads(line)
            typed, edits = strip_text(u["text"])
            if not edits:
                continue
            rows.append({"id": u["id"], "slice": u["slice"], "src": u["src"], "doc": u["doc"], "gold": u["text"], "typed": typed, "edits": edits})
            n += 1
            if n >= args.per_source:
                break
    path = base / "noapos.jsonl"
    write_jsonl(path, rows)
    print(f"{path}: {len(rows)} units, {sum(len(r['edits']) for r in rows)} contractions")


if __name__ == "__main__":
    main()
