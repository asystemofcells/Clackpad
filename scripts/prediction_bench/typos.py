"""Seeded typo generator with a documented noise model, plus the public real
misspelling lists.

NOISE MODEL (synthetic typos)
-----------------------------
For each character of a word, independently with probability p (the per-character
error rate: 1 %, 3 % or 6 %) one error operation is applied at that position.
The operation is drawn from a fixed distribution (weights below). A word of L
letters therefore receives about p*L errors; at p = 1 % almost every corrupted
word has exactly one error, at 6 % a quarter of the corrupted words have two or
more.

    sub_adj        0.35  replace the key with a physically adjacent key on the
                         phone QWERTY layout (geometry in common.qwerty_neighbours;
                         the nearer the key the likelier, weight 1/d^2)
    transpose      0.15  swap this character with the next one (teh, wnat)
    omit           0.20  drop the character (wrd)
    insert_adj     0.10  an extra adjacent-key character after this one (wordd -> worfd)
    double         0.10  the character is typed twice (woorld)
    missed_double  0.10  a doubled letter loses one copy (letter -> leter); when
                         there is no double here this falls back to `omit`

Words are drawn token-by-token (so frequent words are drawn proportionally often)
from the held-out split's own units, corrupted with a PRNG seeded from
(split, rate, unit id, token index) - reproducible and independent of draw order -
and kept only if the corruption changed the word. The first letter is corrupted
like any other (humans do slip there less often; this makes the set slightly
harder than real typing, which is stated in the docs).

The noise model is NOT derived from, and does not read, the engine's own
adjacency table (Autocorrect.DEFAULT_KEY_ADJ), so the engine is not graded on a
model of its own assumptions.
"""

import random
import re
from pathlib import Path

from common import gold_split_of, qwerty_neighbours, stable_hash, unit_rank, words_with_spans

NEIGH = qwerty_neighbours(1.5)
# distance table for weighting
from common import qwerty_xy  # noqa: E402

_POS = qwerty_xy()

OPS = [
    ("sub_adj", 0.35),
    ("transpose", 0.15),
    ("omit", 0.20),
    ("insert_adj", 0.10),
    ("double", 0.10),
    ("missed_double", 0.10),
]
RATES = {"r01": 0.01, "r03": 0.03, "r06": 0.06}
TYPOS_PER_RATE = 2000


def _neighbour(c: str, rng: random.Random) -> str:
    ns = NEIGH.get(c)
    if not ns:
        return c
    ax, ay = _POS[c]
    ws = []
    for b in ns:
        bx, by = _POS[b]
        d2 = (ax - bx) ** 2 + (ay - by) ** 2
        ws.append(1.0 / d2)
    return rng.choices(ns, weights=ws, k=1)[0]


def _pick_op(rng: random.Random) -> str:
    r = rng.random()
    acc = 0.0
    for name, w in OPS:
        acc += w
        if r < acc:
            return name
    return OPS[-1][0]


def corrupt(word: str, p: float, rng: random.Random):
    """Apply the noise model; returns (typed, [ops])."""
    chars = list(word)
    out, ops = [], []
    i = 0
    n = len(chars)
    while i < n:
        c = chars[i]
        if rng.random() < p and c in NEIGH:
            op = _pick_op(rng)
            if op == "transpose" and not (i + 1 < n and chars[i + 1] != c):
                op = "sub_adj"
            if op == "missed_double" and not (i + 1 < n and chars[i + 1] == c):
                op = "omit"
            if op == "omit" and n <= 2:
                op = "sub_adj"
            if op == "sub_adj":
                out.append(_neighbour(c, rng)); i += 1
            elif op == "transpose":
                out.append(chars[i + 1]); out.append(c); i += 2
            elif op == "omit":
                i += 1
            elif op == "insert_adj":
                out.append(c); out.append(_neighbour(c, rng)); i += 1
            elif op == "double":
                out.append(c); out.append(c); i += 1
            elif op == "missed_double":
                out.append(c); i += 2
            ops.append(op)
        else:
            out.append(c); i += 1
    return "".join(out), ops


def osa_distance(a: str, b: str) -> int:
    """Optimal string alignment distance (Levenshtein + adjacent transposition)."""
    la, lb = len(a), len(b)
    d = [[0] * (lb + 1) for _ in range(la + 1)]
    for i in range(la + 1):
        d[i][0] = i
    for j in range(lb + 1):
        d[0][j] = j
    for i in range(1, la + 1):
        for j in range(1, lb + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            d[i][j] = min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
    return d[la][lb]


_ALPHA3 = re.compile(r"^[A-Za-z]{3,}$")


def make_typo_sets(unit_rows, app_rank, split: str, per_rate: int = TYPOS_PER_RATE):
    """unit_rows: the split's unit dicts (id, slice, src, doc, text)."""
    # all candidate tokens, in deterministic rank order
    cands = []
    for u in unit_rows:
        for i, (s, e, w) in enumerate(words_with_spans(u["text"])):
            if _ALPHA3.match(w):
                cands.append((unit_rank("typo-tok", u["id"], str(i)), u, i, w))
    cands.sort(key=lambda t: t[0])
    out = {}
    for rate_name, p in RATES.items():
        rows = []
        for _, u, i, w in cands:
            rng = random.Random(stable_hash("typo", split, rate_name, u["id"], str(i)))
            lc = w.lower()
            typed, ops = corrupt(lc, p, rng)
            if typed == lc or len(typed) < 2:
                continue
            rows.append({
                "id": f"{rate_name}:{u['id']}#{i}", "rate": p, "slice": u["slice"], "src": u["src"], "doc": u["doc"],
                "gold": lc, "typed": typed, "ops": ops, "ed": osa_distance(typed, lc),
                "gold_in_dict": lc in app_rank, "gold_rank": app_rank.get(lc, -1),
                "typed_in_dict": typed in app_rank,
            })
            if len(rows) >= per_rate:
                break
        out[rate_name] = rows
    return out


# ---------------------------------------------------------------------------
# Real public misspelling lists (eval-only licences; see fetch_corpora.py)
# ---------------------------------------------------------------------------
_PLAIN = re.compile(r"^[a-z]{3,}$")
REAL_PER_SPLIT = 2500


def _parse_wikipedia(path: Path):
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip()
        if "->" not in line:
            continue
        typed, gold = line.split("->", 1)
        typed, gold = typed.strip().lower(), gold.split(",")[0].strip().lower()
        yield "wikipedia", typed, gold


def _parse_dollar(path: Path, src: str):
    gold = None
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip()
        if not line:
            continue
        if line.startswith("$"):
            gold = line[1:]
            # skip capitalised (proper-noun) targets: the lists keep their case
            if not gold.islower():
                gold = None
        elif gold:
            yield src, line.lower(), gold


def make_real_misspelling_set(raw_dir: Path, app_rank, split: str, per_split: int = REAL_PER_SPLIT, exclude=frozenset()):
    """The public real-misspelling pairs of one half.

    The split is by GOLD word (common.gold_split_of), the same function the hand-curated misspellings use,
    so no gold word occurs on both sides, in either set. `exclude` is a set of (typed, gold) pairs to drop from
    the pool (the hand-curated pairs, which are scored by their own task): a pair is never scored twice."""
    pairs = []
    wp = raw_dir / "wikipedia_for_machines.txt"
    if wp.exists():
        pairs.extend(_parse_wikipedia(wp))
    bb = raw_dir / "birkbeck_missp.dat"
    if bb.exists():
        pairs.extend(_parse_dollar(bb, "birkbeck"))
    asp = raw_dir / "aspell.dat"
    if asp.exists():
        pairs.extend(_parse_dollar(asp, "aspell"))
    seen = set()
    rows = []
    for src, typed, gold in pairs:
        if not (_PLAIN.match(typed) and _PLAIN.match(gold)) or typed == gold:
            continue
        if (typed, gold) in seen or (typed, gold) in exclude:
            continue
        seen.add((typed, gold))
        if gold_split_of(gold) != split:
            continue
        rows.append((unit_rank("misspell", src, typed, gold), {
            "id": f"{src}:{typed}>{gold}", "src": src, "typed": typed, "gold": gold,
            "ed": osa_distance(typed, gold), "gold_in_dict": gold in app_rank, "gold_rank": app_rank.get(gold, -1),
            "typed_in_dict": typed in app_rank,
        }))
    rows.sort(key=lambda t: t[0])
    return [r for _, r in rows[:per_split]]
