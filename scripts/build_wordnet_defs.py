#!/usr/bin/env python3
"""build_wordnet_defs.py -- rebuild clackpad/app/src/main/assets/defs/<a-z>.txt from FULL Princeton WordNet 3.0.

WHY: the shards shipped through round 19 kept at most THREE senses per word, nouns
first, with no examples and synonyms for only a minority of words. "key" opened on
three odd noun senses (no verb, no adjective, nothing about keyboards or music) and
its Similar tab said "No synonyms or opposites on record". This script keeps what a
phone dictionary needs and nothing more:

  * every common sense of a word, grouped by part of speech, most frequent sense
    first (WordNet lists a lemma's synsets in frequency order -- index.<pos>); the
    noun leads unless SemCor tag counts show another part of speech is what the word
    is used as ("run" opens on its verbs, "key" on its nouns, then verb, adjective),
  * capped at MAX_PER_POS senses per part of speech and MAX_TOTAL per word, taken
    round-robin so a rare third POS is not starved by a 41-sense verb,
  * each sense's gloss and (up to two) example sentences,
  * synonyms = every other lemma of the sense's synset (single words first, then by
    SemCor count),
  * antonyms = WordNet's lexical antonym pointers, direct and through satellite
    adjectives (a satellite inherits its head's antonym),
  * for a sense with fewer than three synonyms, a short "related" list (similar-to,
    pertainym, hypernyms, derivationally related forms, hyponyms) so Similar never
    has to be empty,
  * inflected forms ("keys", "went", "better", "wrangled") stored as `=lemma`
    aliases, resolved with WordNet's own morphy rules + exception lists. A form
    WordNet also lists as a word of its own keeps its entry and ends with a line
    saying which verb it also is ("left": "past tense or past participle of leave");
    a weak participle or comparative ("running", "tried", "bigger", "taken") is only
    an alias of its base word,
  * the WordNet licence copied verbatim next to the data (WORDNET-LICENSE.txt).

WHICH WORDS: every key of assets/dict_full_en.txt (the 118,708-word typing list) that
is a WordNet lemma or an inflection of one, plus every WordNet lemma that is a single
word (no space), at most 20 characters, has a non-zero SemCor count, and is not
proper-noun-only.

FORMAT (unchanged from the old shards for the first four fields, so every existing
reader -- Dict.kt, GraphActivity's JS, keyboard.html -- still parses it; the new
fields are appended and old readers ignore them):

    word TAB sense RS sense RS ...          one line per headword, sorted by word
    word TAB =lemma                         an inflected form: one alias hop
    sense = pos US gloss US syn US ant US examples US related
    syn / ant / related = comma-separated lemma names (spaces kept, no commas)
    examples            = STX-separated sentences (U+0002)
    RS = U+001E, US = U+001F, STX = U+0002; trailing empty fields are dropped.
    pos is n | v | adj | adv.

SOURCE: Princeton WordNet 3.0 (licence: assets/defs/WORDNET-LICENSE.txt, copied
verbatim from the distribution; shown in the sheet footer and in NOTICE.md). The data
is fetched at BUILD time only -- the app never touches the network -- from the PyPI
sdist `wn==0.0.23`, which bundles the unmodified WordNet 3.0 `dict/` files; the
sdist's sha256 is pinned below and checked before anything is read.

USAGE (from the repo root):

    # one-off: download + verify + unpack the WordNet 3.0 database files
    python3 -I scripts/build_wordnet_defs.py --fetch /tmp/wordnet30
    # build the shards
    python3 -I scripts/build_wordnet_defs.py --wordnet-dir /tmp/wordnet30/wordnet-3.0
    # same, plus a printed sample of a few built entries
    python3 -I scripts/build_wordnet_defs.py --wordnet-dir ... --report

Deterministic: no randomness, no clocks; re-running on the same input is
byte-identical. Downloaded data is untrusted input and is only ever parsed as text.
"""
import argparse
import hashlib
import io
import os
import re
import sys
import tarfile
import urllib.request
from collections import defaultdict
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS = REPO_ROOT / "clackpad" / "app" / "src" / "main" / "assets"
DEFS_DIR = ASSETS / "defs"
FREQ_FILE = ASSETS / "dict_full_en.txt"

SDIST_URL = "https://files.pythonhosted.org/packages/source/w/wn/wn-0.0.23.tar.gz"
SDIST_SHA256 = "eee5b09a346600d2e33d6e69113a530283bbb422f04f9af6b277f2ca4ad514bd"
SDIST_PREFIX = "wn-0.0.23/wn/data/wordnet-3.0/"

MAX_PER_POS = 6
MAX_TOTAL = 12
MAX_SYN = 10
MAX_REL = 5
MAX_EXAMPLES = 2
MAX_EXAMPLE_LEN = 140
MAX_LEMMA_LEN = 20

RS, US, ES = "\x1e", "\x1f", "\x02"
POS_FILES = {"n": "noun", "v": "verb", "a": "adj", "r": "adv"}
POS_CODE = {"n": "n", "v": "v", "a": "adj", "r": "adv"}
POS_ORDER = {"n": 0, "v": 1, "a": 2, "r": 3}
SS_DIGIT_POS = {"1": "n", "2": "v", "3": "a", "4": "r", "5": "a"}
MARKER = re.compile(r"\((?:a|p|ip)\)$")


# ── fetching ─────────────────────────────────────────────────────────────────
def fetch(dest: Path) -> Path:
    """Download the pinned sdist, verify its hash, unpack ONLY the WordNet 3.0 files."""
    dest.mkdir(parents=True, exist_ok=True)
    print(f"downloading {SDIST_URL}", file=sys.stderr)
    with urllib.request.urlopen(SDIST_URL, timeout=120) as r:
        blob = r.read()
    digest = hashlib.sha256(blob).hexdigest()
    if digest != SDIST_SHA256:
        sys.exit(f"sha256 mismatch: got {digest}, expected {SDIST_SHA256}")
    out = dest / "wordnet-3.0"
    out.mkdir(exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(blob), mode="r:gz") as tf:
        for m in tf.getmembers():
            if not m.isfile() or not m.name.startswith(SDIST_PREFIX):
                continue
            name = m.name[len(SDIST_PREFIX):]
            if "/" in name or ".." in name:
                continue
            (out / name).write_bytes(tf.extractfile(m).read())
    print(f"unpacked to {out}", file=sys.stderr)
    return out


# ── parsing ──────────────────────────────────────────────────────────────────
class Synset:
    __slots__ = ("pos", "ss_type", "offset", "words", "ptrs", "defn", "examples")

    def __init__(self, pos, ss_type, offset, words, ptrs, defn, examples):
        self.pos, self.ss_type, self.offset = pos, ss_type, offset
        self.words, self.ptrs, self.defn, self.examples = words, ptrs, defn, examples


MAX_GLOSS_LEN = 220


def tidy(text: str) -> str:
    """WordNet's TeX-style quoting (``x'' and `x') as typographic quotes; one space."""
    text = re.sub(r"``\s*(.+?)\s*''", "“\\1”", text)
    text = re.sub(r"`([^`']+)'", "‘\\1’", text)
    return re.sub(r"\s+", " ", text).strip()


def clip(text: str, limit: int) -> str:
    if len(text) <= limit:
        return text
    cut = text[:limit].rsplit(" ", 1)[0].rstrip(" ,;:(")
    return cut + "…"


def split_gloss(gloss: str):
    """WordNet glosses read `definition; "example"; "example"`."""
    gloss = gloss.strip()
    m = re.search(r';\s+"', gloss)
    if not m:
        if gloss.startswith('"'):
            return "", [tidy(e) for e in re.findall(r'"([^"]+)"', gloss)]
        return clip(tidy(gloss.rstrip(" ;")), MAX_GLOSS_LEN), []
    defn = clip(tidy(gloss[:m.start()].strip().rstrip(";")), MAX_GLOSS_LEN)
    examples = [tidy(e) for e in re.findall(r'"([^"]+)"', gloss[m.start():])]
    return defn, [e for e in examples if e]


def load_synsets(wn: Path):
    synsets = {}
    for pos, fname in POS_FILES.items():
        with open(wn / f"data.{fname}", encoding="utf-8") as fh:
            for line in fh:
                if line.startswith("  "):
                    continue
                head, _, gloss = line.partition("|")
                f = head.split()
                offset, ss_type = f[0], f[2]
                n = int(f[3], 16)
                words = []
                i = 4
                for _ in range(n):
                    words.append(MARKER.sub("", f[i]))
                    i += 2
                p_cnt = int(f[i])
                i += 1
                ptrs = []
                for _ in range(p_cnt):
                    sym, toff, tpos, st = f[i], f[i + 1], f[i + 2], f[i + 3]
                    ptrs.append((sym, "a" if tpos == "s" else tpos, toff, int(st[:2], 16), int(st[2:], 16)))
                    i += 4
                defn, examples = split_gloss(gloss)
                synsets[(pos, offset)] = Synset(pos, ss_type, offset, words, ptrs, defn, examples)
    return synsets


def load_index(wn: Path):
    """lemma -> {pos: [synset offsets in frequency order]}"""
    idx = defaultdict(dict)
    for pos, fname in POS_FILES.items():
        with open(wn / f"index.{fname}", encoding="utf-8") as fh:
            for line in fh:
                if line.startswith("  "):
                    continue
                f = line.split()
                lemma, p_cnt = f[0], int(f[3])
                sense_cnt = int(f[4 + p_cnt])
                idx[lemma][pos] = f[6 + p_cnt:6 + p_cnt + sense_cnt]
    return idx


def load_counts(wn: Path):
    """(lemma, pos, offset) -> SemCor tag count; (lemma, pos) -> sum."""
    per_sense = {}
    per_pos = defaultdict(int)
    with open(wn / "index.sense", encoding="utf-8") as fh:
        for line in fh:
            key, offset, _num, cnt = line.split()
            lemma, _, rest = key.partition("%")
            pos = SS_DIGIT_POS[rest[0]]
            c = int(cnt)
            per_sense[(lemma, pos, offset)] = c
            per_pos[(lemma, pos)] += c
    return per_sense, per_pos


def load_exceptions(wn: Path):
    exc = defaultdict(dict)
    for pos, fname in POS_FILES.items():
        with open(wn / f"{fname}.exc", encoding="utf-8") as fh:
            for line in fh:
                f = line.split()
                if len(f) >= 2:
                    exc[pos][f[0]] = f[1:]
    return exc


# ── morphy (WordNet's own detachment rules) ──────────────────────────────────
RULES = {
    "n": [("s", ""), ("ses", "s"), ("ves", "f"), ("xes", "x"), ("zes", "z"), ("ches", "ch"),
          ("shes", "sh"), ("men", "man"), ("ies", "y")],
    "v": [("s", ""), ("ies", "y"), ("es", "e"), ("es", ""), ("ed", "e"), ("ed", ""),
          ("ing", "e"), ("ing", "")],
    "a": [("er", ""), ("est", ""), ("er", "e"), ("est", "e")],
    "r": [],
}


def morphy(word: str, pos: str, lemmas_by_pos, exc):
    """Every WordNet lemma `word` could be an inflection of, in `pos`."""
    if word in exc[pos]:
        return [l for l in exc[pos][word] if l in lemmas_by_pos[pos]]
    out = []
    for suf, rep in RULES[pos]:
        if word.endswith(suf) and len(word) > len(suf):
            cand = word[: -len(suf)] + rep
            if cand in lemmas_by_pos[pos] and cand not in out:
                out.append(cand)
    return out


# ── building entries ─────────────────────────────────────────────────────────
class Sense:
    __slots__ = ("pos", "gloss", "syn", "ant", "examples", "rel", "proper", "count", "rank")

    def __init__(self, **kw):
        for k in self.__slots__:
            setattr(self, k, kw.get(k))


def clean_name(w: str) -> str:
    return w.replace("_", " ")


# senses that read as noise under an everyday word: drug-slang lists ("street names for ...")
JUNK_GLOSS = re.compile(r"\b(street names? for|narcotic drug)\b", re.I)


def build_sense(lemma, pos, offset, rank, synsets, counts):
    ss = synsets[(pos, offset)]
    if JUNK_GLOSS.search(ss.defn):
        return None
    names = [(w, w.lower()) for w in ss.words]
    positions = [i for i, (_, low) in enumerate(names) if low == lemma.lower().replace(" ", "_") or low == lemma]
    if not positions:
        return None
    me = positions[0]
    spelling = names[me][0]
    proper = spelling != spelling.lower()

    def target_names(tss, only_word=None):
        if only_word is not None:
            return [tss.words[only_word - 1]] if 0 < only_word <= len(tss.words) else []
        return list(tss.words)

    # synonyms: the other lemmas of the synset
    syns = []
    for i, (w, low) in enumerate(names):
        if i == me or low == lemma.lower():
            continue
        if "," in w or (w != w.lower() and not proper):
            continue
        c = counts.get((low, pos, offset), 0)
        syns.append((("_" in w), -c, i, clean_name(w)))
    syns.sort()
    syn = [s[3] for s in syns][:MAX_SYN]

    # antonyms: lexical pointers of THIS word; a satellite inherits its head's
    ant = []

    def add_ant(sset, word_no):
        for sym, tpos, toff, src, tgt in sset.ptrs:
            if sym != "!" or (word_no is not None and src != word_no):
                continue
            t = synsets.get((tpos, toff))
            if t is None:
                continue
            for w in target_names(t, tgt):
                n = clean_name(w)
                if n.lower() != lemma.lower() and n not in ant and "," not in n:
                    ant.append(n)

    add_ant(ss, me + 1)
    if not ant and ss.ss_type == "s":
        for sym, tpos, toff, _s, _t in ss.ptrs:
            if sym == "&":
                head = synsets.get((tpos, toff))
                if head is not None:
                    add_ant(head, None)
    ant = ant[:4]

    # related words, kept only for a sense with fewer than three synonyms: similar-to
    # (adjectives: a head's satellites, a satellite's head), hypernyms, derivationally
    # related forms, hyponyms. Similar shows them when a sense has little else.
    rel = []
    if len(syn) < 3:
        def ok(n):
            return not ("," in n or n.lower() == lemma.lower() or (n != n.lower() and not proper)
                        or n in syn or n in ant)

        def best_name(t):
            """The most used lemma of synset t (SemCor count), first on ties."""
            best = max(range(len(t.words)), key=lambda i: (counts.get((t.words[i].lower(), t.pos, t.offset), 0), -i))
            return clean_name(t.words[best])

        def pointed(sym_set, limit, lexical=False):
            got = []
            for sym, tpos, toff, src, tgt in ss.ptrs:
                if sym not in sym_set or (lexical and src != me + 1):
                    continue
                t = synsets.get((tpos, toff))
                if t is None:
                    continue
                n = clean_name(t.words[tgt - 1]) if (lexical and 0 < tgt <= len(t.words)) else best_name(t)
                if ok(n) and n not in got:
                    got.append(n)
            return got[:limit]

        if pos == "a":
            sim = []
            for sym, tpos, toff, _s, _t in ss.ptrs:
                if sym == "&" and (tpos, toff) in synsets:
                    t = synsets[(tpos, toff)]
                    sim.append((-counts.get((best_name(t).lower().replace(" ", "_"), "a", t.offset), 0), len(sim), best_name(t)))
            sim.sort()
            rel += [n for _c, _i, n in sim if ok(n) and " " not in n][:4]
        # a pertainym ("greatly" -> great) leads: it IS the related word for an adverb
        for group, limit, lex in (((chr(92),), 1, True), (("@", "@i"), 2, False), (("+",), 2, True), (("~", "~i"), 1, False)):
            if len(rel) >= 3:
                break          # enough to be useful; further groups only add noise
            for n in pointed(group, limit, lex):
                if n not in rel:
                    rel.append(n)
        rel = rel[:MAX_REL]

    exs = [e for e in ss.examples if len(e) <= MAX_EXAMPLE_LEN][:MAX_EXAMPLES]
    return Sense(pos=pos, gloss=ss.defn, syn=syn, ant=ant, examples=exs, rel=rel,
                 proper=proper, count=counts.get((lemma, pos, offset), 0), rank=rank)


def order_pos(per_pos, pos_total):
    """The POS block order a dictionary would print. The noun leads unless another part
    of speech is clearly what the word is used as (SemCor tag count of at least 30 and at
    least three times the noun's: "run" is a verb, "well" an adverb, "good" an adjective,
    while "bat" and "key", whose few verb and adjective tags are noise, stay nouns). A word
    with no noun leads with its commonest part of speech. The rest follow in the
    conventional noun, verb, adjective, adverb order ("key": noun, verb, adjective)."""
    def count(p):
        return pos_total.get(p, 0)

    if "n" in per_pos:
        challengers = [p for p in per_pos if p != "n" and count(p) >= 30 and count(p) >= 3 * count("n")]
        primary = max(challengers, key=lambda p: (count(p), -POS_ORDER[p])) if challengers else "n"
    else:
        primary = min(per_pos, key=lambda p: (-count(p), POS_ORDER[p]))
    return [primary] + sorted((p for p in per_pos if p != primary), key=lambda p: POS_ORDER[p])


def pick_senses(per_pos, pos_total):
    """Round-robin over the POS blocks so a rare POS keeps its leading sense, then
    restore block order. Returns the final ordered list."""
    order = order_pos(per_pos, pos_total)
    take = {p: 0 for p in order}
    total = 0
    r = 0
    while total < MAX_TOTAL and r < MAX_PER_POS:
        progressed = False
        for p in order:
            if total >= MAX_TOTAL:
                break
            if take[p] <= r and take[p] < len(per_pos[p]):
                take[p] += 1
                total += 1
                progressed = True
        if not progressed:
            break
        r += 1
    out = []
    for p in order:
        out.extend(per_pos[p][:take[p]])
    return out


def encode_sense(s: Sense) -> str:
    fields = [POS_CODE[s.pos], s.gloss, ",".join(s.syn), ",".join(s.ant),
              ES.join(s.examples), ",".join(s.rel)]
    while fields and not fields[-1]:
        fields.pop()
    return US.join(fields)


def regular_inflection(form: str, lemma: str) -> bool:
    """form is lemma + -ing/-ed the regular way (hope/hoping, stop/stopped, try/tried)."""
    if form in (lemma + "ing", lemma + "ed", lemma + "d"):
        return True
    if lemma.endswith("e") and form == lemma[:-1] + "ing":
        return True
    if lemma.endswith("y") and form == lemma[:-1] + "ied":
        return True
    return form in (lemma + lemma[-1] + "ing", lemma + lemma[-1] + "ed")


def regular_degree(form: str, lemma: str) -> bool:
    """form is the regular comparative/superlative of adjective lemma (big/bigger, happy/happiest)."""
    if form in (lemma + "er", lemma + "est", lemma + "r", lemma + "st"):
        return True
    if lemma.endswith("y") and form in (lemma[:-1] + "ier", lemma[:-1] + "iest"):
        return True
    return form in (lemma + lemma[-1] + "er", lemma + lemma[-1] + "est")


def inflection_gloss(form: str, pos: str, lemma: str) -> str:
    if pos == "n":
        return f"plural of {lemma}"
    if pos == "v":
        if form.endswith("ing"):
            return f"present participle of {lemma}"
        if form.endswith("s") and not form.endswith("ss"):
            return f"third-person singular of {lemma}"
        return f"past tense or past participle of {lemma}"
    if form.endswith("est") or form.endswith("st"):
        return f"superlative of {lemma}"
    return f"comparative of {lemma}"


def inflection_senses(word, keep, lemmas_by_pos, exc):
    """"running" is the noun and adjective WordNet lists, and also the participle of
    "run"; "left" is an adjective and also the past of "leave". A dictionary says so, so
    the entry ends with a one-line sense for each such base word: irregular forms from
    WordNet's exception lists, and participles (-ing/-ed) of verbs the word is not
    itself a lemma of."""
    out = []
    for pos in ("v", "n", "a"):
        irregular = word in exc[pos]
        participle = pos == "v" and word not in lemmas_by_pos["v"] and (word.endswith("ing") or word.endswith("ed"))
        degree = pos == "a" and word in lemmas_by_pos["a"] and word.endswith(("er", "est"))
        if not (irregular or participle or degree):
            continue
        for lem in morphy(word, pos, lemmas_by_pos, exc):
            if lem == word or lem not in keep:
                continue
            if degree and not irregular and not regular_degree(word, lem):
                continue
            out.append(Sense(pos=pos, gloss=inflection_gloss(word, pos, lem), syn=[], ant=[],
                             examples=[], rel=[lem], proper=False, count=0, rank=99))
            break
    return out


def build(wn: Path, out_dir: Path, report: bool):
    synsets = load_synsets(wn)
    index = load_index(wn)
    per_sense_cnt, per_pos_cnt = load_counts(wn)
    exc = load_exceptions(wn)

    def total_count(lemma):
        return sum(per_pos_cnt.get((lemma, p), 0) for p in "nvar")

    lemmas_by_pos = {p: {l for l, d in index.items() if p in d} for p in POS_FILES}
    freq_words = [w.strip() for w in FREQ_FILE.read_text(encoding="utf-8").splitlines() if w.strip()]
    freq_set = set(freq_words)

    # synset-level sense counts need the lowercased lemma as stored in index.sense
    counts = per_sense_cnt

    entries = {}
    proper_only = set()
    for lemma, by_pos in index.items():
        per_pos = {}
        pos_total = {}
        any_common = False
        built = {}
        for pos, offsets in by_pos.items():
            senses = []
            for rank, off in enumerate(offsets):
                s = build_sense(lemma, pos, off, rank, synsets, counts)
                if s is not None and s.gloss:
                    senses.append(s)
            built[pos] = senses
            if any(not s.proper for s in senses):
                any_common = True
        if not any_common:
            proper_only.add(lemma)
        for pos, senses in built.items():
            if any_common:
                senses = [s for s in senses if not s.proper]   # "Francis Scott Key" is not a sense of key
            if senses:
                per_pos[pos] = senses
                pos_total[pos] = per_pos_cnt.get((lemma, pos), 0)
        if per_pos:
            entries[lemma] = (pick_senses(per_pos, pos_total), sum(pos_total.values()))

    # which lemmas ship
    keep = set()
    for lemma, (senses, total) in entries.items():
        if "_" in lemma or len(lemma) > MAX_LEMMA_LEN or not lemma.isascii():
            continue
        if not re.fullmatch(r"[a-z0-9][a-z0-9'.\-]*", lemma):
            continue
        if lemma in freq_set:
            keep.add(lemma)
        elif total > 0 and lemma not in proper_only:
            keep.add(lemma)
    # a one-letter word is never a useful dictionary row
    keep = {l for l in keep if len(l) >= 2}

    # "tried", "accepted", "running", "taken": WordNet lists them as adjectives or nouns in
    # their own right, but a reader who types one almost always means the verb. When the
    # form's own SemCor count is small next to the verb's -- under a quarter for a regular
    # -ing/-ed form, under a tenth for an irregular one -- it is an alias of the verb, not
    # a headword. "amazing", "building", "broken", "thought" and "left" keep their own
    # entry (and end with a line saying which verb they are also a form of).
    redirected = set()
    for w in sorted(keep):
        if "v" in index[w]:
            continue
        irregular = w in exc["v"]
        if not irregular and not (w.endswith("ing") or w.endswith("ed")):
            continue
        for lem in morphy(w, "v", lemmas_by_pos, exc):
            if lem == w or lem not in keep:
                continue
            regular = regular_inflection(w, lem)
            if not (regular or irregular):
                continue
            if total_count(w) * (4 if regular else 10) < total_count(lem):
                redirected.add(w)
                break
    # likewise a comparative or superlative ("bigger", "happiest") that WordNet also lists
    for w in sorted(keep):
        if "a" in index[w] and w.endswith(("er", "est")):
            for lem in morphy(w, "a", lemmas_by_pos, exc):
                if lem != w and lem in keep and regular_degree(w, lem) and total_count(w) * 4 < total_count(lem):
                    redirected.add(w)
                    break
    keep -= redirected

    # aliases: dict_full_en words (and every irregular form) that are not lemmas
    # themselves but inflect to one
    aliases = {}

    def best_lemma(word):
        best = None
        for pos in ("n", "v", "a", "r"):
            for lem in morphy(word, pos, lemmas_by_pos, exc):
                if lem in keep and lem != word:
                    score = per_pos_cnt.get((lem, pos), 0)
                    key = (score, -POS_ORDER[pos])
                    if best is None or key > best[0]:
                        best = (key, lem)
        return best[1] if best else None

    for w in freq_words:
        if w in keep or "_" in w or not re.fullmatch(r"[a-z][a-z'\-]*", w):
            continue
        lem = best_lemma(w)
        if lem:
            aliases[w] = lem
    for pos in exc:
        for form, lems in exc[pos].items():
            if form in keep or form in aliases or not re.fullmatch(r"[a-z][a-z\-]*", form):
                continue
            lem = best_lemma(form)
            if lem:
                aliases[form] = lem

    # a one-line "inflection of" sense for words that are also forms of another word
    for lemma in keep:
        extra = inflection_senses(lemma, keep, lemmas_by_pos, exc)
        if extra:
            entries[lemma] = (entries[lemma][0] + extra, entries[lemma][1])

    # write shards
    out_dir.mkdir(parents=True, exist_ok=True)
    rows = defaultdict(list)
    for lemma in keep:
        senses = entries[lemma][0]
        rows[lemma[0]].append((lemma, RS.join(encode_sense(s) for s in senses)))
    for form, lem in aliases.items():
        rows[form[0]].append((form, "=" + lem))
    total_bytes = 0
    for letter in sorted(set("abcdefghijklmnopqrstuvwxyz")):
        lines = sorted(rows.get(letter, []), key=lambda r: r[0].encode("utf-8"))
        data = "".join(f"{w}\t{p}\n" for w, p in lines).encode("utf-8")
        (out_dir / f"{letter}.txt").write_bytes(data)
        total_bytes += len(data)
    licence = wn / "LICENSE"
    if licence.exists():
        (out_dir / "WORDNET-LICENSE.txt").write_bytes(licence.read_bytes())
    print(f"headwords={len(keep)} aliases={len(aliases)} shard_bytes={total_bytes}", file=sys.stderr)

    if report:
        for w in ("key", "run", "happy", "big", "left", "light", "well", "saw"):
            if w in keep:
                print(f"== {w}")
                for s in entries[w][0]:
                    print(f"  {s.pos:3} {s.gloss[:70]!r} syn={s.syn[:5]} ant={s.ant} rel={s.rel} ex={len(s.examples)}")
            elif w in aliases:
                print(f"== {w} -> {aliases[w]}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--fetch", metavar="DIR", help="download + verify + unpack WordNet 3.0 into DIR/wordnet-3.0 and exit")
    ap.add_argument("--wordnet-dir", metavar="DIR", help="directory holding data.noun, index.sense, ... (WordNet 3.0 dict/)")
    ap.add_argument("--out", metavar="DIR", default=str(DEFS_DIR), help="output directory (default: assets/defs)")
    ap.add_argument("--report", action="store_true", help="print a sample of the built entries")
    args = ap.parse_args()
    if args.fetch:
        fetch(Path(args.fetch))
        return
    if not args.wordnet_dir:
        ap.error("--wordnet-dir (or --fetch) is required")
    build(Path(args.wordnet_dir), Path(args.out), args.report)


if __name__ == "__main__":
    main()
