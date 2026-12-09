"""Python reference runtime for assets/ngram_en.bin (the round-19 n-gram model).

This is the executable specification of what NgramModel.kt does: it parses the file written by
scripts/build_ngrams.py and ranks candidates with the SAME integer arithmetic, so the DEV split can be scored
in seconds while tuning and so a Kotlin run can be checked against it item by item
(`check_ngram_port.py`). Scores are integers in units of 1/unit nats (unit = 12): a stored entry scores -q, an
absent word scores bow + (score at the next lower order), and the unigram scores -q1[id].

  rank(ctx, prefix, max_out)   ctx = ids of the (up to 3) previous tokens, oldest first, cut at <s> / <unk>
                               by `context_from_events`; prefix = lower-case letters typed so far ('' = REST)
"""

import math
import re
import struct
import sys
import zlib
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import build_ngrams as B  # noqa: E402  (token spec shared with the builder)

DANGLING_STOP_RE = re.compile(r"[.!?]+[\"')\]]?\Z")
REST_POOL = 32          # top-of-unigram words always scored for the empty prefix
REST_BIGRAM = 64        # strongest bigram followers scored for the empty prefix
SCAN_MATCHES = 24       # prefix matches taken from the unigram scan order
KEY_BYTES = B.KEY_BYTES


class NgramModel:
    def __init__(self, data: bytes, dict_words, check_dict=True):
        self.data = data
        d = memoryview(data)
        magic, ver, _flags = struct.unpack_from("<4sHH", d, 0)
        if magic != B.MAGIC or ver != B.VERSION:
            raise ValueError("not an ngram_en.bin")
        (self.M, self.dict_count, self.dict_crc, n_extras, n_case) = struct.unpack_from("<IIIII", d, 8)
        counts = struct.unpack_from("<IIIIII", d, 28)
        self.unit = d[52]
        self.n_ctx = {2: counts[0], 3: counts[2], 4: counts[4]}
        self.n_ent = {2: counts[1], 3: counts[3], 4: counts[5]}
        if check_dict and self.dict_count != len(dict_words):
            raise ValueError("dictionary size mismatch")
        pos = 64
        M = self.M
        self.q1 = np.frombuffer(data, dtype=np.uint8, count=M, offset=pos).astype(np.int32)
        pos += M
        raw = np.frombuffer(data, dtype=np.uint8, count=3 * M, offset=pos).reshape(M, 3).astype(np.int64)
        self.dict_idx = raw[:, 0] | (raw[:, 1] << 8) | (raw[:, 2] << 16)
        pos += 3 * M
        extras = []
        for _ in range(n_extras):
            ln = data[pos]
            extras.append(data[pos + 1: pos + 1 + ln].decode("ascii"))
            pos += 1 + ln
        self.extras = extras
        self.words = [dict_words[i] if i < self.dict_count else extras[i - self.dict_count] for i in self.dict_idx]
        self.wid = {w: i for i, w in enumerate(self.words)}
        self.case = {}
        for _ in range(n_case):
            i, k = struct.unpack_from("<HB", d, pos)
            self.case[i] = k
            pos += 3
        self.orders = {}
        for n in (2, 3, 4):
            nc, ne = self.n_ctx[n], self.n_ent[n]
            kb = KEY_BYTES[n]
            kraw = np.frombuffer(data, dtype=np.uint8, count=nc * kb, offset=pos).reshape(nc, kb).astype(np.uint64)
            keys = np.zeros(nc, dtype=np.uint64)
            for sh in range(kb):
                keys |= kraw[:, sh] << np.uint64(8 * sh)
            pos += nc * kb
            cb = B.CNT_BYTES[n]
            cnt = np.frombuffer(data, dtype='<u%d' % cb, count=nc, offset=pos).astype(np.int64)
            pos += nc * cb
            bow = np.frombuffer(data, dtype=np.int8, count=nc, offset=pos).astype(np.int32)
            pos += nc
            ws = np.frombuffer(data, dtype="<u2", count=ne, offset=pos).astype(np.int64)
            pos += 2 * ne
            q = np.frombuffer(data, dtype=np.uint8, count=ne, offset=pos).astype(np.int32)
            pos += ne
            off = np.concatenate([[0], np.cumsum(cnt)])
            self.orders[n] = (keys, off, bow, ws, q)
        if pos != len(data):
            raise ValueError(f"trailing bytes: parsed {pos} of {len(data)}")
        self.BOS, self.COMMA, self.NUM, self.UNK = M, M + 1, M + 2, M + 3
        self._ctx_cache = {}
        self._scan_cache = {}
        mset = set(self.words)
        self.tail_words = [w for w in dict_words if w not in mset]
        self._tail_cache = {}

    # ---- lookups ------------------------------------------------------------------------------------
    def context(self, n, key):
        ck = (n, key)
        got = self._ctx_cache.get(ck, 0)
        if got != 0:
            return got
        keys, off, bow, ws, q = self.orders[n]
        i = int(np.searchsorted(keys, np.uint64(key)))
        if i < len(keys) and int(keys[i]) == key:
            a, b = int(off[i]), int(off[i + 1])
            got = (int(bow[i]), dict(zip(ws[a:b].tolist(), q[a:b].tolist())), ws[a:b].tolist())
        else:
            got = None
        self._ctx_cache[ck] = got
        return got

    def scan(self, prefix):
        got = self._scan_cache.get(prefix)
        if got is None:
            got = []
            n = len(prefix)
            for i, w in enumerate(self.words):
                if len(w) > n and w.startswith(prefix):
                    got.append(i)
                    if len(got) >= SCAN_MATCHES:
                        break
            self._scan_cache[prefix] = got
        return got

    def tail(self, prefix, k=12):
        got = self._tail_cache.get(prefix)
        if got is None:
            got = []
            n = len(prefix)
            for w in self.tail_words:
                if len(w) > n and w.startswith(prefix):
                    got.append(w)
                    if len(got) >= k:
                        break
            self._tail_cache[prefix] = got
        return got

    # ---- context from text ----------------------------------------------------------------------------
    def events(self, text, at_field_start=True):
        """Token events of the text before the caret. The curly apostrophes the board inserts are folded to ',
        a newline is a sentence end, and the start of the field (at_field_start) is a sentence start."""
        text = text.replace("\u2019", "'").replace("\u2018", "'").replace("\r", "\n").replace("\n", " . ")
        # a stop with nothing after it (at most one closing quote or bracket) is not a sentence end yet: the board
        # arms its capitalisation on terminal punctuation FOLLOWED BY whitespace (www., john@gmail., "It works.")
        text = DANGLING_STOP_RE.sub("", text, count=1)
        ev = [self.BOS] if at_field_start else []
        for kind, w in B.tokens_of(text):
            if kind == "w":
                ev.append(self.wid.get(w, self.UNK))
            elif kind == "n":
                ev.append(self.NUM)
            elif kind == "c":
                ev.append(self.COMMA)
            elif not ev or ev[-1] != self.BOS:
                ev.append(self.BOS)
        return ev

    def context_from_events(self, ev, maxlen=3):
        out = []
        for t in reversed(ev):
            if t == self.UNK:
                break
            out.append(t)
            if t == self.BOS or len(out) >= maxlen:
                break
        return list(reversed(out))

    # ---- ranking --------------------------------------------------------------------------------------
    def rank(self, ctx, prefix, max_out, exclude_repeat=True):
        return [self.words[w] if isinstance(w, int) else w for w in self.rank_ids(ctx, prefix, max_out, exclude_repeat)]

    len_bonus = 0.0          # experiment hook (see the dev notes): bonus = round(unit * lambda * ln(saved keys))
    cache_bonus = 0
    # A bigram head with at least RICH_MIN stored followers is "rich": it names enough words to fill a strip, so a word
    # it does not store at all (no order stores it) may not outscore the weakest one it does ("the" -> "and" is backoff
    # arithmetic, not evidence). In "pen" mode (experiments only) the unstored words lose a flat unstored_pen instead.
    rich_min = 8
    unstored_mode = "cap"
    unstored_pen = 0
    # A word may follow itself only when the bigram stores that pair at least this strongly (-ln p <= 5 nats):
    # "bye bye" (q 15), "ha ha", "hey hey" yes; "the the" (q 70, typos in the web text), "no no", "very very" no.
    repeat_max_q = 60

    # ---- single-word costs (NgramModel.kt unigramCost / cost / costs, used by the glide beam decoder) ------
    def unigram_cost(self, w):
        """-ln p(w) in 1/unit nats, the stored unigram byte (NgramModel.unigramCost)."""
        return int(self.q1[w])

    def cost(self, ctx, w):
        """The cost (-score, 1/unit nats, lower is better) of model id w after ctx: the same backoff recursion and
        rich-head floor rank_ids() scores with (NgramModel.cost)."""
        if w < 0 or w >= self.M:
            return 2 ** 31 - 1
        ents = []
        L = len(ctx)
        if L >= 1:
            ents.append((2, self.context(2, ctx[-1])))
        if L >= 2:
            ents.append((3, self.context(3, (ctx[-2] << 16) | ctx[-1])))
        if L >= 3:
            ents.append((4, self.context(4, (ctx[-3] << 32) | (ctx[-2] << 16) | ctx[-1])))
        e2_ = ents[0][1] if ents and ents[0][0] == 2 else None
        rich = e2_ is not None and len(e2_[2]) >= self.rich_min
        floor2 = -(e2_[1][e2_[2][-1]]) - 1 if rich else 0
        s = -int(self.q1[w])
        for _n, e in ents:
            if e is None:
                continue
            v = e[1].get(w)
            if v is not None:
                s = -v
            else:
                s = e[0] + s
                if _n == 2 and rich:
                    s = min(s, floor2)
        return -s

    def rank_ids(self, ctx, prefix, max_out, exclude_repeat=True, recent=None):
        """Like rank() but model words are returned as ids (ints) and dictionary-tail words as strings."""
        ents = []
        L = len(ctx)
        if L >= 1:
            ents.append((2, self.context(2, ctx[-1])))
        if L >= 2:
            ents.append((3, self.context(3, (ctx[-2] << 16) | ctx[-1])))
        if L >= 3:
            ents.append((4, self.context(4, (ctx[-3] << 32) | (ctx[-2] << 16) | ctx[-1])))
        pool = {}
        n = len(prefix)
        words = self.words
        for _n, e in ents[::-1]:
            if e is None:
                continue
            lst = e[2][:REST_BIGRAM] if (n == 0 and _n == 2) else e[2]
            for w in lst:
                if n == 0 or (len(words[w]) > n and words[w].startswith(prefix)):
                    pool[w] = None
        if n == 0:
            for w in range(min(REST_POOL, self.M)):
                pool[w] = None
        else:
            for w in self.scan(prefix):
                pool[w] = None
        scored = []
        e2_ = ents[0][1] if ents and ents[0][0] == 2 else None
        rich = e2_ is not None and len(e2_[2]) >= self.rich_min and self.unstored_mode != "none"
        floor2 = -(e2_[1][e2_[2][-1]]) - 1 if rich else 0
        for w in pool:
            s = -int(self.q1[w])
            for _n, e in ents:
                if e is None:
                    continue
                v = e[1].get(w)
                if v is not None:
                    s = -v
                else:
                    s = e[0] + s
                    if _n == 2 and rich:
                        s = min(s, floor2) if self.unstored_mode == "cap" else s - self.unstored_pen
            if self.len_bonus:
                saved = len(words[w]) - n
                s += int(round(self.unit * self.len_bonus * math.log(max(saved, 1))))
            if recent and w in recent:
                s += self.cache_bonus
            scored.append((-s, w))
        scored.sort()
        prev = ctx[-1] if ctx else -1
        out = []
        e2 = ents[0][1] if ents else None
        for _s, w in scored:
            if exclude_repeat and w == prev and not (e2 is not None and e2[1].get(w, 10 ** 6) <= self.repeat_max_q):
                continue
            out.append(w)
            if len(out) >= max_out:
                break
        if n > 0 and len(out) < max_out:
            for w in self.tail(prefix, max_out):
                if w not in out:
                    out.append(w)
                if len(out) >= max_out:
                    break
        return out
