#!/usr/bin/env python3
"""SUPERSEDED in round 19 by scripts/build_ngrams.py (a conversational n-gram model built from the benchmark's
permissively licensed TRAIN split). The table this script writes is no longer shipped: it is kept only as
scripts/prediction_bench/legacy/bigrams_en.txt, the data of the engine the benchmark froze at commit 809a0e3586,
and OUT_FILE below points there so that re-running this script cannot put it back into the app.

build_bigrams.py — round7/item1: NativeSuggest's empty-prefix ("REST")
branch never had ANY next-word signal beyond a hardcoded 8-word starter list
and the user's own learned pairs (which take dozens of repeats to promote) —
see NativeSuggest.kt's REST doc and the bug report this closes. This script
builds a compact, fully OFFLINE, deterministic English bigram model so a
FRESH INSTALL (zero learned vernacular) still predicts a sensible next word.

SOURCE TEXT (both already bundled in the repo, read-only, never modified):
  1. clackpad/app/src/main/assets/defs/<a-z>.txt — the WordNet-derived gloss
     shards DictionaryActivity.parsePayload() already reads on-device. Each
     line is `word\tsense\x1esense...`, sense = `pos\x1fgloss\x1fsyn\x1fant`
     (DictionaryActivity.kt:116-130). Only the gloss field is prose; this
     script ignores pos/synonyms/antonyms/alias lines (payload=="=lemma")
     entirely. Glosses give broad vocabulary coverage but are DEFINITIONAL
     text ("a genus of...", "relating to...") — they essentially never
     contain ordinary conversational phrasing.
  2. A small SEED_PHRASES list below — hand-picked, ultra-common English
     continuations (thank YOU, good MORNING, how ARE, ...) that no
     dictionary-gloss corpus contains but that a next-word predictor is
     useless without. These are plain English sentences, tokenized through
     the EXACT same pipeline as the gloss corpus below (no special-casing) —
     the only thing hand-authored is which sentences to feed in, same as
     picking which files to mine.
Both sources are combined into one token stream, per-sentence (bigrams never
cross a gloss/seed-sentence boundary), and counted the same way.

HEAD SELECTION: the ~4000 most frequent English words per the bundled,
already-frequency-ordered assets/dict_full_en.txt (the same corpus
NativeSuggest's own base scan uses) — not by in-corpus frequency, since the
gloss corpus's own word distribution is skewed toward dictionary-definition
vocabulary, not everyday usage.

OUTPUT: assets/bigrams_en.txt, one line per head word that has at least one
follower: `head\tf1 f2 f3 ...` (space-separated, up to 6, strongest first),
lower-case letters only. Loaded lazily by NativeSuggest.ensureBigramsLoaded
(same lazy-on-first-use pattern as the main dictionary).

Deterministic: no randomness, no network, stable sort order (count desc,
then alphabetical to break ties) — re-running produces a byte-identical file
as long as the source assets don't change.

Usage: python3 scripts/build_bigrams.py
"""
import re
import sys
from collections import Counter
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS = REPO_ROOT / "clackpad" / "app" / "src" / "main" / "assets"
DEFS_DIR = ASSETS / "defs"
FREQ_FILE = ASSETS / "dict_full_en.txt"
OUT_FILE = REPO_ROOT / "scripts" / "prediction_bench" / "legacy" / "bigrams_en.txt"

HEAD_COUNT = 4000
MAX_FOLLOWERS = 6
MAX_BYTES = 300 * 1024

TOKEN_RE = re.compile(r"[a-z]+")

# Hand-picked conversational continuations no WordNet gloss contains. Each
# entry is one plain-English sentence/phrase; tokenized and counted through
# the same per-sentence bigram pass as every gloss below, so a head word
# already well-covered by the gloss corpus simply gets these mixed in
# alongside its mined followers rather than replacing them. Deliberately
# short and generic — this is a bootstrap for the single most common next
# word after each of these heads, not a phrasebook.
SEED_PHRASES = [
    "thank you very much",
    "thank you so much",
    "thanks for your help",
    "thanks a lot",
    "good morning everyone",
    "good afternoon everyone",
    "good evening everyone",
    "good night sleep well",
    "good luck with that",
    "good job on that",
    "how are you doing",
    "how is it going",
    "how do you do",
    "how much does it cost",
    "how many do you need",
    "nice to meet you",
    "nice job on that",
    "see you later",
    "see you soon",
    "see you tomorrow",
    "talk to you later",
    "talk to you soon",
    "let me know if you need anything",
    "let us know soon",
    "take care of yourself",
    "of course i will",
    "no problem at all",
    "no worries at all",
    "i am so sorry",
    "i am not sure",
    "i am so happy",
    "i am going to the store",
    "i think so too",
    "i want to know",
    "i love you so much",
    "i need to go",
    "i will be there soon",
    "you are welcome",
    "you are right",
    "you are so kind",
    "you can do it",
    "you have to try",
    "we are here now",
    "we need to talk",
    "we should go now",
    "we have to leave",
    "they are here now",
    "they have arrived safely",
    "what is your name",
    "what do you think",
    "what time is it",
    "what are you doing",
    "where are you now",
    "where is it located",
    "when are you coming",
    "when is it due",
    "can you help me",
    "can i ask you something",
    "just wanted to say hello",
    "just in case you need it",
    "sounds good to me",
    "sounds great to me",
    "best regards and thanks",
    "kind regards and thanks",
    "looking forward to seeing you",
    "happy birthday to you",
    "happy new year everyone",
    "merry christmas to you",
    "excuse me please",
    "sorry for the delay",
    "sorry about that",
    "please let me know",
    "please find attached",
    "by the way thanks",
    "on my way now",
    "have a great day",
    "have a good one",
    "miss you so much",
    "love you too",
    "same to you",
    "long time no see",
]


def gloss_sentences():
    """Yield each gloss's raw text as one sentence, from every defs shard."""
    if not DEFS_DIR.is_dir():
        print(f"warning: {DEFS_DIR} not found, skipping gloss corpus", file=sys.stderr)
        return
    for path in sorted(DEFS_DIR.glob("*.txt")):
        with path.open("r", encoding="utf-8") as fh:
            for line in fh:
                line = line.rstrip("\n")
                tab = line.find("\t")
                if tab < 0:
                    continue
                payload = line[tab + 1:]
                if payload.startswith("="):
                    continue  # alias line, no glosses of its own
                for sense in payload.split(""):
                    fields = sense.split("")
                    if len(fields) < 2:
                        continue
                    gloss = fields[1]
                    if gloss:
                        yield gloss


def tokenize(sentence):
    return TOKEN_RE.findall(sentence.lower())


def load_frequency_heads(limit):
    heads = []
    with FREQ_FILE.open("r", encoding="utf-8") as fh:
        for line in fh:
            w = line.strip().lower()
            if w and TOKEN_RE.fullmatch(w):
                heads.append(w)
                if len(heads) >= limit:
                    break
    return heads


def main():
    counts = {}  # head -> Counter(follower -> n)

    def add_sentence(sentence):
        tokens = tokenize(sentence)
        for i in range(len(tokens) - 1):
            a, b = tokens[i], tokens[i + 1]
            if a == b:
                continue  # "the the" — a sentence-boundary artifact, not a real bigram
            counts.setdefault(a, Counter())[b] += 1

    seed_order = {}  # head -> ordered list of seed followers (first-seen order)
    for phrase in SEED_PHRASES:
        add_sentence(phrase)
        toks = tokenize(phrase)
        for i in range(len(toks) - 1):
            a, b = toks[i], toks[i + 1]
            if a == b:
                continue
            seed_order.setdefault(a, [])
            if b not in seed_order[a]:
                seed_order[a].append(b)

    n_glosses = 0
    for gloss in gloss_sentences():
        add_sentence(gloss)
        n_glosses += 1

    heads = load_frequency_heads(HEAD_COUNT)

    lines = []
    for head in heads:
        seeded = [w for w in seed_order.get(head, []) if w != head]
        mined_counter = counts.get(head)
        mined = []
        if mined_counter:
            mined = [
                w for w, _ in sorted(
                    mined_counter.items(),
                    key=lambda kv: (-kv[1], kv[0]),
                )
                if w != head and w not in seeded
            ]
        followers = (seeded + mined)[:MAX_FOLLOWERS]
        if followers:
            lines.append(f"{head}\t{' '.join(followers)}")

    out_text = "\n".join(lines) + "\n"
    out_bytes = out_text.encode("utf-8")
    OUT_FILE.write_text(out_text, encoding="utf-8")

    print(f"glosses read: {n_glosses}")
    print(f"heads with followers: {len(lines)} / {len(heads)} candidates")
    print(f"wrote {OUT_FILE} ({len(out_bytes)} bytes)")
    if len(out_bytes) > MAX_BYTES:
        print(f"WARNING: output exceeds the {MAX_BYTES} byte target", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
