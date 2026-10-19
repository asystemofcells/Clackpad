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
    pertainym, hypernyms, derivationally related forms; single words only, and an
    "-er"/"-ing" variant of the word itself is not a neighbour) so Similar never has to
    be empty; a word with nothing at all to compare is built again with the wordier
    related words (multi-word hypernyms, hyponyms),
  * inflected forms ("keys", "went", "better", "wrangled") stored as `=lemma`
    aliases, resolved with WordNet's own morphy rules + exception lists. WordNet also
    lists many forms as words of their own ("hands" is guardianship in a divorce case,
    "banks" the botanist, "needs" an adverb), and a headword like that would shadow the
    word the reader means, so:
      - a regular plural or third-person form whose base is at least twice as used (SemCor
        tag counts) is only an alias of the base ("hands" = hand, "eyes" = eye, "banks" =
        bank), unless it is a word in its own right ("pants", "glasses", "thanks",
        "physics", "means": OWN_WORD_FORMS and the "-ics" disciplines);
      - a form whose base is used more than it, but not twice as much, keeps its entry and
        LEADS with "plural of service" (related = the base) so the base is a tap away;
      - a weak participle or comparative ("running", "tried", "bigger", "taken") is only an
        alias of its base word, while "left", "thought", "building" and "longer" keep their
        entry and end with a line saying which word they are also a form of;
  * every word of the typing dictionary that WordNet knows resolves: an inflection whose
    base is rare ("keystrokes" -> keystroke, "sideburns", "megabytes") ships the base too,
    and only WordNet's drug-slang lists ("street names for heroin") are dropped, not the
    drugs ("opiate", "morphine"),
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
# an -ing noun whose plural ranks above this in the typing list is a noun in use ("feelings" is
# 1958th, "thinkings" 100036th)
PLURAL_RANK = 20000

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


# Where WordNet glues an example straight onto the definition (no `; `): after a colon, a
# comma, a semicolon without the space, or a closing bracket.
GLUED_EXAMPLE = re.compile(r'(?:[;:,]\s*|(?<=\))\s+)(?=")')
ONLY_QUOTES = re.compile(r'(?:"[^"]+"\s*;?\s*)+')


def split_gloss(gloss: str):
    """WordNet glosses read `definition; "example"; "example"`. A few are glued
    (`definition:"example"`, `(label) "example"`) and two have a lost opening quote
    (`close in; darkness enclosed him"`); a quoted TERM inside the definition
    (`in the phrase "the call of duty"`) stays where it is."""
    gloss = gloss.strip()
    m = re.search(r';\s+"', gloss)
    if not m:
        for g in GLUED_EXAMPLE.finditer(gloss):
            if ONLY_QUOTES.fullmatch(gloss[g.end():]):
                m = g
                break
    if not m:
        if gloss.startswith('"'):
            return "", [tidy(e) for e in re.findall(r'"([^"]+)"', gloss)]
        if gloss.endswith('"') and gloss.count('"') % 2 == 1 and ";" in gloss:
            head, _, tail = gloss.rpartition(";")
            return clip(tidy(head.strip()), MAX_GLOSS_LEN), [e for e in [tidy(tail.rstrip('"'))] if e]
        return clip(tidy(gloss.rstrip(" ;")), MAX_GLOSS_LEN), []
    defn = clip(tidy(gloss[:m.start()].strip().rstrip(";:,")), MAX_GLOSS_LEN)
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


# senses that read as noise under an everyday word: WordNet's drug-slang lists ("street
# names for heroin" under "snow", "big H"), which only restate a slang vocabulary, and "a
# kilogram of a narcotic drug" under "key". The drugs themselves ("opiate", "morphine",
# "methadone") are ordinary dictionary words and stay.
JUNK_GLOSS = re.compile(r"\bstreet names? for\b|^a kilogram of a narcotic drug", re.I)


def build_sense(lemma, pos, offset, rank, synsets, counts, relaxed=False):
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
            return not ("," in n or (" " in n and not relaxed) or n.lower() == lemma.lower()
                        or (n != n.lower() and not proper) or n in syn or n in ant)

        def best_name(t):
            """The most used lemma of synset t (SemCor count), first on ties."""
            best = max(range(len(t.words)), key=lambda i: (counts.get((t.words[i].lower(), t.pos, t.offset), 0), -i))
            return clean_name(t.words[best])

        def pointed(sym_set, limit, lexical=False, drop_variants=False):
            got = []
            for sym, tpos, toff, src, tgt in ss.ptrs:
                if sym not in sym_set or (lexical and src != me + 1):
                    continue
                t = synsets.get((tpos, toff))
                if t is None:
                    continue
                n = clean_name(t.words[tgt - 1]) if (lexical and 0 < tgt <= len(t.words)) else best_name(t)
                stem = lemma.lower()[:-1] if lemma.lower().endswith("e") and len(lemma) > 3 else lemma.lower()
                if drop_variants and (n.lower().startswith(stem) or stem.startswith(n.lower())):
                    continue       # "driver", "driving", "islander": the same word with an ending, not a neighbour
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
            rel += [n for _c, _i, n in sim if ok(n)][:4]
        # a pertainym ("greatly" -> great) leads: it IS the related word for an adverb. Then
        # the broader word (hypernym: "key" -> device) and the derivationally related forms
        # ("run" -> runner). Only single words: "barrier island" and "bacteria order" are
        # not a word to swap in.
        for group, limit, lex in (((chr(92),), 1, True), (("@", "@i"), 2, False), (("+",), 2, True)):
            if len(rel) >= 3:
                break          # enough to be useful; further groups only add noise
            for n in pointed(group, limit, lex, drop_variants=group == ("+",)):
                if n not in rel:
                    rel.append(n)
        # A narrower word (hyponym) is the last resort and only for a noun: for a verb it is a
        # troponym ("go" -> "sober up"), for a noun it is usually a technical term. A word
        # with nothing at all to compare is built a second time `relaxed` (see compute):
        # multi-word hypernyms ("source of illumination") and hyponyms of any part of speech.
        if not rel and (pos == "n" or relaxed):
            rel += pointed(("~", "~i"), 1, False)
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


def inflection_senses(word, keep, lemmas_by_pos, exc, per_pos_cnt=None):
    """"running" is the noun and adjective WordNet lists, and also the participle of
    "run"; "left" is an adjective and also the past of "leave". A dictionary says so, so
    the entry ends with a one-line sense for each such base word: irregular forms from
    WordNet's exception lists, participles (-ing/-ed) of verbs the word is not itself a
    lemma of, and a regular comparative or superlative ("longer", "faster") whose
    adjective is used at least as much as the form is (given `per_pos_cnt`; without it
    the form must itself be an adjective lemma, as before)."""
    out = []
    for pos in ("v", "n", "a"):
        irregular = word in exc[pos]
        participle = pos == "v" and word not in lemmas_by_pos["v"] and (word.endswith("ing") or word.endswith("ed"))
        degree = pos == "a" and word.endswith(("er", "est")) and (per_pos_cnt is not None or word in lemmas_by_pos["a"])
        if not (irregular or participle or degree):
            continue
        for lem in morphy(word, pos, lemmas_by_pos, exc):
            if lem == word or lem not in keep:
                continue
            if degree and not irregular and not regular_degree(word, lem):
                continue
            if degree and not irregular and per_pos_cnt is not None:
                own = sum(per_pos_cnt.get((word, p), 0) for p in "nvar")
                if per_pos_cnt.get((lem, "a"), 0) == 0 or per_pos_cnt[(lem, "a")] < own:
                    continue      # "butcher" is not the comparative of "butch"
            out.append(Sense(pos=pos, gloss=inflection_gloss(word, pos, lem), syn=[], ant=[],
                             examples=[], rel=[lem], proper=False, count=0, rank=99))
            break
    return out


def regular_s_form(form: str, lemma: str) -> bool:
    """form is the regular plural / third-person singular of lemma (key/keys, box/boxes,
    carry/carries, wolf/wolves, chairman/chairmen)."""
    if form in (lemma + "s", lemma + "es"):
        return True
    if lemma.endswith("y") and form == lemma[:-1] + "ies":
        return True
    if lemma.endswith("f") and form == lemma[:-1] + "ves":
        return True
    if lemma.endswith("fe") and form == lemma[:-2] + "ves":
        return True
    return lemma.endswith("man") and form == lemma[:-3] + "men"


def s_form_base(word, pool, lemmas_by_pos, exc, per_pos_cnt):
    """(lemma, pos) when `word` is the regular plural of a noun or third-person singular of
    a verb that is in `pool` -- the first of WordNet's detachment rules that lands on a
    lemma wins within a part of speech ("manes" is the plural of "mane", not of "man"), the
    part of speech WordNet tags more often wins between them. Irregular forms are not
    this function's business."""
    best = None
    if word.endswith("ss"):
        return None            # "ass" is not the plural of "as", "discuss" not of "discus"
    for pos in ("n", "v"):
        if word in exc[pos]:
            continue
        for lem in morphy(word, pos, lemmas_by_pos, exc):
            if lem != word and len(lem) >= 3 and lem in pool and regular_s_form(word, lem):
                key = (per_pos_cnt.get((lem, pos), 0), -POS_ORDER[pos])
                if best is None or key > best[0]:
                    best = (key, lem, pos)
                break
    return (best[1], best[2]) if best else None


def s_form_sense(word, lem, pos):
    """"plural of hand" / "third-person singular of need" -- the line that lets a reader of
    an entry that is also a plural reach the base word (its `related` is the base)."""
    gloss = f"third-person singular of {lem}" if pos == "v" else f"plural of {lem}"
    return Sense(pos=pos, gloss=gloss, syn=[], ant=[], examples=[], rel=[lem], proper=False, count=0, rank=99)


# Plurals that are words in their own right: the singular is a different word, or there is
# none ("pants" is not "pant"), so typing one must not land on the singular's entry even
# though the singular is the more used word.
OWN_WORD_FORMS = frozenset((
    "pants shorts trousers jeans scissors glasses goggles tongs pliers tweezers shears slacks briefs "
    "clothes thanks headquarters blues savings means"
).split())


def own_word(form: str) -> bool:
    """A plural that is a word in its own right: the list above, and the "-ics" disciplines
    (physics, ethics, graphics, statistics, tactics) whose singular means something else."""
    return form in OWN_WORD_FORMS or form.endswith("ics")


def compute(wn: Path):
    """Everything the shards are made of, as a namespace: `entries` (lemma -> (senses,
    total SemCor count)), `keep` (the headwords), `aliases` (form -> headword)."""
    from types import SimpleNamespace
    synsets = load_synsets(wn)
    index = load_index(wn)
    per_sense_cnt, per_pos_cnt = load_counts(wn)
    exc = load_exceptions(wn)

    def total_count(lemma):
        return sum(per_pos_cnt.get((lemma, p), 0) for p in "nvar")

    lemmas_by_pos = {p: {l for l, d in index.items() if p in d} for p in POS_FILES}
    freq_words = [w.strip() for w in FREQ_FILE.read_text(encoding="utf-8").splitlines() if w.strip()]
    freq_set = set(freq_words)
    freq_rank = {w: i for i, w in enumerate(freq_words)}      # the typing list is in rank order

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
        if not any(x.syn or x.ant or x.rel for ss_ in built.values() for x in ss_):
            # nothing to compare at all: allow the rarer, wordier related words
            for pos, offsets in by_pos.items():
                redo = []
                for rank, off in enumerate(offsets):
                    s = build_sense(lemma, pos, off, rank, synsets, counts, relaxed=True)
                    if s is not None and s.gloss:
                        redo.append(s)
                built[pos] = redo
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

    def shape_ok(lemma):
        return ("_" not in lemma and len(lemma) <= MAX_LEMMA_LEN and lemma.isascii() and len(lemma) >= 2
                and re.fullmatch(r"[a-z0-9][a-z0-9'.\-]*", lemma) is not None)

    # which lemmas ship
    keep = set()
    for lemma, (senses, total) in entries.items():
        if not shape_ok(lemma):
            continue
        if lemma in freq_set:
            keep.add(lemma)
        elif total > 0 and lemma not in proper_only:
            keep.add(lemma)

    def base_in(word, pool):
        """The lemma of `pool` that `word` inflects to by WordNet's morphy rules: the first
        rule that lands on a lemma within a part of speech, the part of speech WordNet tags
        most often between them."""
        best = None
        for pos in "nvar":
            for lem in morphy(word, pos, lemmas_by_pos, exc):
                if lem != word and lem in pool:
                    key = (per_pos_cnt.get((lem, pos), 0), -POS_ORDER[pos])
                    if best is None or key > best[0]:
                        best = (key, lem)
                    break
        return best[1] if best else None

    # A word of the typing dictionary that is not a lemma but inflects to one ("keystrokes",
    # "breadcrumbs", "megabytes") must resolve, so its lemma ships even when it is rare and
    # not in the typing dictionary itself.
    shipping = {l for l in entries if shape_ok(l)}
    for w in freq_words:
        if w in keep or not re.fullmatch(r"[a-z][a-z'\-]*", w):
            continue
        lem = base_in(w, shipping)
        if lem:
            keep.add(lem)

    def noun_in_use(w):
        """The plural of noun `w` is a common typing word: it is a noun people use, whatever
        else it is a form of."""
        plurals = [w + "s", w + "es"] + ([w[:-1] + "ies"] if w.endswith("y") else [])
        return any(freq_rank.get(p, PLURAL_RANK) < PLURAL_RANK for p in plurals)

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
        if "n" in index[w] and noun_in_use(w):
            continue        # "feeling"/"feelings", "rose"/"roses", "clove"/"cloves": a noun in use, not just a verb form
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
    # and a regular plural or third-person form ("hands", "eyes", "needs", "works", "words",
    # "banks"): WordNet lists many of these as lemmas of their own (an idiom, a slang sense,
    # a surname) and they would shadow the word the reader means. When the base word is at
    # least twice as used as the form, the form is an alias of the base. Whatever is left
    # keeps its entry and says it is a plural (see below) -- a form the base is used more
    # than, first.
    s_base = {}
    for w in sorted(keep):
        if w in redirected:
            continue
        base = s_form_base(w, keep, lemmas_by_pos, exc, per_pos_cnt)
        if base is None:
            continue
        s_base[w] = base
        lem = base[0]
        cw, cl = total_count(w), total_count(lem)
        if not own_word(w) and cl > 0 and cl >= 2 * cw:
            redirected.add(w)
    keep -= redirected

    # aliases: dict_full_en words (and every irregular form) that are not lemmas
    # themselves but inflect to one
    aliases = {}

    def best_lemma(word):
        return base_in(word, keep)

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
    # the plural or inflection of a word that is itself an alias ("sightings" -> sighting ->
    # sight) is an alias of the final word, so the app never has to guess it by peeling
    # endings ("roses" would peel to "ros" before "rose")
    for w in freq_words:
        if w in keep or w in aliases or not re.fullmatch(r"[a-z][a-z'\-]*", w):
            continue
        mid = base_in(w, redirected)
        if mid is not None and mid in aliases and aliases[mid] in keep:
            aliases[w] = aliases[mid]
    # a redirected form must still resolve: if its base was itself redirected or nothing
    # else claims it, it stays a headword
    for w in sorted(redirected):
        if w not in aliases:
            keep.add(w)
            redirected.discard(w)

    # a one-line "inflection of" sense for words that are also forms of another word
    for lemma in sorted(keep):
        senses, total = entries[lemma]
        extra = inflection_senses(lemma, keep, lemmas_by_pos, exc, per_pos_cnt)
        lead = []
        base = s_form_base(lemma, keep, lemmas_by_pos, exc, per_pos_cnt)
        if base is not None and not own_word(lemma) and not any(e.rel == [base[0]] for e in extra):
            line = s_form_sense(lemma, base[0], base[1])
            if 0 < total_count(lemma) < total_count(base[0]):
                lead.append(line)           # the base word is the more used: say so first
            else:
                extra.append(line)
        if extra or lead:
            entries[lemma] = (lead + senses + extra, total)

    return SimpleNamespace(entries=entries, keep=keep, aliases=aliases, freq_words=freq_words,
                           index=index, per_pos_cnt=per_pos_cnt, exc=exc, lemmas_by_pos=lemmas_by_pos,
                           redirected=redirected)


def build(wn: Path, out_dir: Path, report: bool):
    r = compute(wn)
    entries, keep, aliases = r.entries, r.keep, r.aliases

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
        for w in ("key", "run", "happy", "big", "left", "light", "well", "saw", "hands", "glasses"):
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
