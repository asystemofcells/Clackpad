#!/usr/bin/env python3
"""Mine words that are (almost) always capitalised mid-sentence from the TRAIN split, for assets/casing_en.txt.

    python3 scripts/prediction_bench/mine_casing.py --cache $BENCH_CACHE --out casing_mined.tsv [--min-count 8] [--min-ratio 0.9]

Why: the hand-written casing table (351 entries) had no given names and few places or brands, so only 9.7 % of the
proper nouns of the test split came out capitalised when typed in lower case (docs/PREDICTION_BENCHMARK.md, F7). A
word belongs in the table when, in running text, it is capitalised in the middle of a sentence nearly every time,
i.e. when typing it in lower case is a slip. "will", "mark", "rose", "may", "march" fail that test by themselves (they
are ordinary words most of the time) and so stay out of the "always" list; the existing "context" entries cover them.

Rules (all counted on TRAIN units from the modern, edited sources only: oasst1, HH-RLHF, Tatoeba, C4. SMS is typed
lower case on purpose and Project Gutenberg's 19th-century capitalisation ("God", "Nature") would pollute the counts):
  - a token is a run of ASCII letters, optionally with a possessive 's; contractions (n't 's 're 'll 've 'd 'm) are skipped;
  - only MID-SENTENCE tokens count (not the first token of a unit, not the first token after . ! ? or a newline);
  - units that are mostly upper case are skipped (shouting would turn every word into an acronym);
  - for each lower-cased word: n_cap = mid-sentence occurrences with a capital letter, n_low = fully lower-case ones;
    the word is mined when n_cap >= min-count and n_cap / (n_cap + n_low) >= min-ratio;
  - the canonical spelling is the most frequent cased surface form and must carry at least 70 % of the capitalised
    occurrences (otherwise the word is ambiguous: "mcdonald" / "McDonald" / "Mcdonald");
  - the capitalised form must occur in at least 3 distinct DOCUMENTS of the sources other than Tatoeba (a name that one
    web page repeats forty times, or that only one Tatoeba contributor uses, is a corpus artefact; Tatoeba still counts
    towards the ratio);
  - words the bundled dictionary ranks inside its top 60,000 are ordinary words more often than a small corpus can show
    (a lower-case "zebra" is rare in 4 M words of chat, not rare in English), so they must clear a higher bar: at least
    20 capitalised occurrences and a ratio of 0.95 ("john" 1,512 to 3 does; "zebra" with 8 to 0 does not);
  - words of fewer than 3 letters, words in CasingRules.NEVER_RECASE, "microsoft" (the Microslop feature's own word)
    and words already in the hand-written table are skipped (the table's own entry wins).

Output: tab-separated `typed<TAB>Canonical<TAB>always<TAB>n_cap<TAB>n_low`, sorted by n_cap descending.
"""

import argparse
import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from common import DEFAULT_CACHE, load_app_dictionary  # noqa: E402

SOURCES = {"oasst1", "hh_rlhf_helpful", "tatoeba_eng", "c4_en"}
NEVER_RECASE = set("of and but or nor in on at to a an the is as it its".split())
# Words the hand-written table leaves out ON PURPOSE: "microsoft" is the Microslop feature's own word (NativeTypingEngine);
# capitalising it would turn that feature's off switch into a no-op.
EXCLUDE = {"microsoft"}
TOKEN = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*|[.!?]+|\n")
CONTRACTION_TAIL = re.compile(r"['’](t|s|re|ll|ve|d|m)$", re.I)


class Stats:
    """Counts over the TRAIN split (the expensive pass, done once)."""

    def __init__(self):
        self.cap = Counter()
        self.low = Counter()
        self.forms = defaultdict(Counter)
        self.docs_cap = defaultdict(set)
        self.rank = {}


def collect(cache: Path) -> Stats:
    st = Stats()
    for i, w in enumerate(load_app_dictionary()):
        st.rank.setdefault(w, i)
    with open(cache / "derived" / "train_units.tsv", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t", 2)
            if len(parts) != 3 or parts[0] not in SOURCES:
                continue
            text = parts[2]
            letters = [c for c in text if c.isalpha()]
            if not letters or sum(c.isupper() for c in letters) > 0.7 * len(letters):
                continue
            start = True
            for m in TOKEN.finditer(text):
                t = m.group(0)
                if t[0] in ".!?\n":
                    start = True
                    continue
                if not t[0].isalpha():
                    continue
                base = t
                mt = CONTRACTION_TAIL.search(t)
                if mt:
                    if mt.group(1).lower() == "s":
                        base = t[: mt.start()]  # possessive: John's -> John
                    else:
                        start = False
                        continue
                if "'" in base or "\u2019" in base:
                    start = False
                    continue
                if start:
                    start = False
                    continue
                lw = base.lower()
                if base == lw:
                    st.low[lw] += 1
                else:
                    st.cap[lw] += 1
                    st.forms[lw][base] += 1
                    if parts[0] != "tatoeba_eng":
                        st.docs_cap[lw].add((parts[0], parts[1]))
    return st


def select(st: Stats, existing: set, min_count=8, min_ratio=0.9, min_docs=3, common_count=20, common_ratio=0.95, common_rank=60000):
    rows = []
    for w, nc in st.cap.items():
        if len(w) < 3 or w in NEVER_RECASE or w in EXCLUDE or w in existing:
            continue
        nl = st.low.get(w, 0)
        common = st.rank.get(w, 10**9) < common_rank
        if nc < (max(min_count, common_count) if common else min_count) or nc / (nc + nl) < (max(min_ratio, common_ratio) if common else min_ratio):
            continue
        if len(st.docs_cap[w]) < min_docs:
            continue
        top, topn = st.forms[w].most_common(1)[0]
        if topn < 0.7 * nc:
            continue
        rows.append((w, top, nc, nl))
    rows.sort(key=lambda r: (-r[2], r[0]))
    return rows


def load_existing(path: str) -> set:
    existing = set()
    p = Path(path)
    if p.exists():
        for line in p.read_text(encoding="utf-8").splitlines():
            if line.strip() and not line.startswith("#") and "\t" in line:
                existing.add(line.split("\t")[0].strip().lower())
    return existing


def dev_score(rows, hand_always: dict, dev_dir: Path):
    """On the DEV units: of the capitalised mid-sentence tokens, how many are covered by hand table + mined rows (recall);
    of the lower-case mid-sentence tokens, how many would be wrongly capitalised (false capitals)."""
    table = dict(hand_always)
    for w, top, _, _ in rows:
        table[w] = top
    cap_total = cap_hit = low_total = low_hit = 0
    for f in sorted(dev_dir.glob("*.units.jsonl")):
        if f.name.startswith(("sms_uci", "gutenberg")):
            continue
        for line in f.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            text = json.loads(line)["text"]
            start = True
            for m in TOKEN.finditer(text):
                t = m.group(0)
                if t[0] in ".!?\n":
                    start = True
                    continue
                if not t[0].isalpha() or "'" in t:
                    start = False
                    continue
                if start:
                    start = False
                    continue
                lw = t.lower()
                if t != lw and not t.isupper():
                    cap_total += 1
                    cap_hit += lw in table
                elif t == lw:
                    low_total += 1
                    low_hit += lw in table
    return cap_hit, cap_total, low_hit, low_total


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", default=str(DEFAULT_CACHE))
    ap.add_argument("--out", default=None)
    ap.add_argument("--min-count", type=int, default=8)
    ap.add_argument("--min-ratio", type=float, default=0.9)
    ap.add_argument("--min-docs", type=int, default=3)
    ap.add_argument("--common-count", type=int, default=20)
    ap.add_argument("--common-ratio", type=float, default=0.95)
    ap.add_argument("--existing", default="clackpad/app/src/main/assets/casing_en.txt")
    ap.add_argument("--sweep-dev", default=None, help="<sets>/dev: print recall / false capitals on DEV for a grid of thresholds")
    args = ap.parse_args(argv)
    existing = load_existing(args.existing)
    st = collect(Path(args.cache))
    if args.sweep_dev:
        hand = {}
        for line in Path(args.existing).read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) == 3 and parts[2].strip() == "always" and not line.startswith("#"):
                hand[parts[0]] = parts[1]
        print("min_count min_ratio min_docs common_count common_ratio | words | dev recall (capitalised tokens covered) | dev false capitals (lower-case tokens hit)")
        for mc in (3, 5, 8, 15):
            for mr in (0.8, 0.9, 0.95):
                for md in (2, 3):
                    for cc, cr in ((20, 0.95), (60, 0.98)):
                        rows = select(st, existing, mc, mr, md, cc, cr)
                        ch, ct, lh, lt = dev_score(rows, hand, Path(args.sweep_dev))
                        print(f"{mc:3d} {mr:.2f} {md} {cc:3d} {cr:.2f} | {len(rows):5d} | {100*ch/ct:5.1f}% ({ch}/{ct}) | {100*lh/lt:.3f}% ({lh}/{lt})")
        return
    rows = select(st, existing, args.min_count, args.min_ratio, args.min_docs, args.common_count, args.common_ratio)
    if args.out:
        with open(args.out, "w", encoding="utf-8", newline="\n") as f:
            for w, top, nc, nl in rows:
                f.write(f"{w}\t{top}\talways\t{nc}\t{nl}\n")
    print(f"{len(rows)} words mined (min-count {args.min_count}, min-ratio {args.min_ratio}, min-docs {args.min_docs})")


if __name__ == "__main__":
    main()
