#!/usr/bin/env python3
"""OPTIONAL upper bound: next-word top-k from a small open language model (distilgpt2).

    pip install onnxruntime tokenizers      # no torch needed
    python3 scripts/prediction_bench/lm_baseline.py --cache $BENCH_CACHE --split test --limit 2000

Skips cleanly (exit 0, says why) when onnxruntime/tokenizers are missing or the model cannot be
downloaded. The model is distilgpt2 (distilbert/distilgpt2 on Hugging Face, Apache-2.0) in the ONNX
export published as Xenova/distilgpt2 (onnx/decoder_model.onnx, fp32, 329 MB, downloaded into the
cache, never committed). It is a SANITY CEILING for what a small neural LM can do on these items,
not a candidate for the keyboard (82 M parameters).

HOW A WORD-LEVEL TOP-K IS READ FROM A SUBWORD MODEL (cheap, and biased in the LM's favour: documented):
  one forward pass per context gives the next-TOKEN distribution. A candidate word is a GPT-2 token of
  the form " word" (leading space, letters only, or no space at the start of a text) that is a complete
  word in the app's 118k dictionary; its probability is the token's probability. Words that need
  several GPT-2 tokens cannot be proposed, so the numbers are reported two ways:
    all_targets          every target counts, multi-token gold words are misses (a LOWER bound on the LM)
    single_token_targets only targets whose gold word is one GPT-2 token (an UPPER bound: these are the
                          common words; the share of targets they cover is reported)
Context is the whole sentence so far (not only 3 words), prefixed with <|endoftext|>. Capitalisation
is not scored: candidates are merged case-insensitively. The sample is the FIRST --limit next-word
targets (in file order, per source) so the run is reproducible.
"""

import argparse
import json
import re
import sys
import urllib.request
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from common import DEFAULT_CACHE, load_app_dictionary, read_jsonl  # noqa: E402

BASE = "https://huggingface.co"
MODEL_FILE = ("Xenova/distilgpt2", "onnx/decoder_model.onnx")
TOK_FILE = ("openai-community/gpt2", "tokenizer.json")   # GPT-2 BPE (MIT); identical vocabulary to distilgpt2


def fetch(repo, path, dest: Path):
    if dest.exists() and dest.stat().st_size > 0:
        return
    dest.parent.mkdir(parents=True, exist_ok=True)
    url = f"{BASE}/{repo}/resolve/main/{path}"
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "clackpad-bench"}), timeout=300) as r, open(dest, "wb") as f:
        while True:
            chunk = r.read(1 << 20)
            if not chunk:
                break
            f.write(chunk)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--data", type=Path, default=None)
    ap.add_argument("--split", default="test")
    ap.add_argument("--limit", type=int, default=2000)
    ap.add_argument("--out", type=Path, default=None)
    args = ap.parse_args(argv)
    try:
        import numpy as np
        import onnxruntime as ort
        from tokenizers import Tokenizer
    except ImportError as e:
        print(f"[lm] SKIPPED: {e}. pip install onnxruntime tokenizers to run the optional LM upper bound.")
        return 0
    cache = args.cache.resolve()
    data = (args.data or cache / "derived" / "sets").resolve()
    try:
        fetch(*MODEL_FILE, cache / "raw" / "lm" / "distilgpt2_decoder_model.onnx")
        fetch(*TOK_FILE, cache / "raw" / "lm" / "gpt2_tokenizer.json")
    except Exception as e:  # noqa: BLE001
        print(f"[lm] SKIPPED: could not download the model ({e}).")
        return 0
    tok = Tokenizer.from_file(str(cache / "raw" / "lm" / "gpt2_tokenizer.json"))
    sess = ort.InferenceSession(str(cache / "raw" / "lm" / "distilgpt2_decoder_model.onnx"), providers=["CPUExecutionProvider"])
    app_words = set(load_app_dictionary())
    vocab = tok.get_vocab()
    # candidate tokens: "Ġword" (space-led) and bare "word" (text start), letters only, a complete dictionary word
    spaced, bare = [], []
    for t, i in vocab.items():
        if t.startswith("Ġ") and re.fullmatch(r"[A-Za-z]+", t[1:]) and t[1:].lower() in app_words:
            spaced.append((i, t[1:].lower()))
        elif re.fullmatch(r"[A-Za-z]+", t) and t.lower() in app_words:
            bare.append((i, t.lower()))
    sp_ids = np.array([i for i, _ in spaced]); sp_words = [w for _, w in spaced]
    br_ids = np.array([i for i, _ in bare]); br_words = [w for _, w in bare]
    single_token_words = {w for _, w in spaced}

    d = data / args.split
    units = {}
    for f in sorted(d.glob("*.units.jsonl")):
        for u in read_jsonl(f):
            units[u["id"]] = u["text"]
    items = []
    for f in sorted(d.glob("*.nextword.jsonl")):
        items.extend(list(read_jsonl(f))[: max(1, args.limit // max(1, len(list(d.glob("*.nextword.jsonl")))))])
    from metrics import hit_at, reciprocal_rank  # noqa: E402

    stats = defaultdict(lambda: [0, 0.0, 0.0, 0.0, 0.0])   # key -> [n, top1, top3, top5, mrr8]
    EOT = vocab.get("<|endoftext|>", 50256)
    batch, meta = [], []

    def flush():
        if not batch:
            return
        L = max(len(b) for b in batch)
        ids = np.full((len(batch), L), EOT, dtype=np.int64)
        mask = np.zeros((len(batch), L), dtype=np.int64)
        for r, b in enumerate(batch):                      # left-pad so the last position is the prediction point
            ids[r, L - len(b):] = b
            mask[r, L - len(b):] = 1
        logits = sess.run(None, {"input_ids": ids, "attention_mask": mask})[0][:, -1, :]
        for r, (o, start_of_text) in enumerate(meta):
            lg = logits[r]
            cand_ids, cand_words = (br_ids, br_words) if start_of_text else (sp_ids, sp_words)
            lp = lg[cand_ids]
            top = np.argsort(-lp)[:12]
            seen, ranked = set(), []
            for j in top:
                w = cand_words[j]
                if w not in seen:
                    seen.add(w); ranked.append(w)
            gold = o["gold"].lower()
            rk = ranked.index(gold) + 1 if gold in ranked[:8] else 0
            for key in ("all_targets", "single_token_targets" if gold in single_token_words else None):
                if key is None:
                    continue
                s = stats[key]
                s[0] += 1; s[1] += hit_at(rk, 1); s[2] += hit_at(rk, 3); s[3] += hit_at(rk, 5); s[4] += reciprocal_rank(rk, 8)
        batch.clear(); meta.clear()

    for o in items:
        uid, _, idx = o["id"].rpartition("#")
        text = units[uid]
        # the full sentence so far = the unit text before the target word
        spans = [m for m in re.finditer(r"[A-Za-z]+(?:'[A-Za-z]+)*", text)]
        start = spans[int(idx)].start()
        prefix = text[:start].rstrip()
        ids = [EOT] + tok.encode(prefix).ids[-48:] if prefix else [EOT]
        batch.append(ids); meta.append((o, not prefix))
        if len(batch) == 16:
            flush()
    flush()
    res = {}
    for k, (n, t1, t3, t5, mrr) in stats.items():
        res[k] = {"n": n, "top1": t1 / n, "top3": t3 / n, "top5": t5 / n, "mrr8": mrr / n}
    res["single_token_share_of_targets"] = stats["single_token_targets"][0] / max(1, stats["all_targets"][0])
    res["model"] = "distilgpt2 fp32 ONNX (Xenova/distilgpt2 onnx/decoder_model.onnx)"
    out = (args.out or cache / "derived" / "baselines")
    out.mkdir(parents=True, exist_ok=True)
    (out / f"lm_{args.split}.json").write_text(json.dumps(res, indent=1))
    print(json.dumps(res, indent=1))
    return 0


if __name__ == "__main__":
    sys.exit(main())
