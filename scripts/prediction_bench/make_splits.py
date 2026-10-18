#!/usr/bin/env python3
"""Deterministic document-level train / dev / test splits and the evaluation
item files the Kotlin harness and the Python baselines both consume.

    python3 scripts/prediction_bench/make_splits.py --cache $BENCH_CACHE [--commit-dir scripts/prediction_bench/testsets]

PROTOCOL (see docs/PREDICTION_BENCHMARK.md)
  * The split of a document is a pure function of (salt, source, document id):
    sha1 -> 0..99; [0,80) train, [80,90) dev, [90,100) test. No randomness, no
    dependence on file order or on any model. The salt is frozen in common.py.
  * Train feeds statistics (top lists, the n-gram baseline) and, later, shipped
    data. Dev is for tuning and may be read freely. Test is never read while
    tuning; the frozen baseline numbers for the shipped engine come from it.
  * The "unseen-domain" slice comes ONLY from sources that are never part of
    train (DailyDialog, EmpatheticDialogues; both non-commercial, so they are
    eval-only by licence too). For those sources the hash buckets are
    [0,50) dev, [50,100) test, because nothing is trained on them.
  * Test units that also occur verbatim (case-insensitive) in train are kept but
    flagged `dup_train` and counted in the manifest: exact repetition of short
    messages ("ok", "thank you") is real, but readers must be able to see it.

OUTPUT (under <cache>/derived/):
  train_units.tsv                      source <TAB> doc <TAB> text   (never committed)
  sets/<split>/<source>.units.jsonl    typeable units, hash-rank order
  sets/<split>/<source>.nextword.jsonl next-word targets
  sets/<split>/<source>.prefix.jsonl   prefix-completion targets
  sets/<split>/typos_r{01,03,06}.jsonl synthetic typos at 1/3/6 % per-char rate
  sets/<split>/misspell_real.jsonl     public real misspellings (eval-only sources); split by GOLD word, without the curated pairs
  sets/<split>/curated_*.jsonl         hand-curated behaviour sets
  manifest.json                        counts and sha256 of every file
With --commit-dir the files whose source licence permits redistribution
(`commit_ok` in the ledger) are copied there (test and dev), everything else is
regenerated from the cache by this script.
"""

import argparse
import hashlib
import json
import shutil
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import corpora  # noqa: E402
import curated  # noqa: E402
import phrases_curated  # noqa: E402
import typos  # noqa: E402
from common import (  # noqa: E402
    DEFAULT_CACHE,
    SPLIT_DEV,
    SPLIT_TEST,
    SPLIT_TRAIN,
    load_app_dictionary,
    read_jsonl,
    split_of,
    stable_hash,
    unit_rank,
    word_tokens,
    words_with_spans,
    write_jsonl,
)

# how many next-word / prefix targets per source and split
NW_CAP = 1200
PX_CAP = 800
EVAL_ONLY_SOURCES = {"dailydialog", "empathetic"}


def eval_only_split(source: str, doc: str) -> str:
    return SPLIT_DEV if stable_hash("clackpad-pred-bench-v1", "split-eo", source, doc) % 100 < 50 else SPLIT_TEST


def ship_flags(cache: Path):
    ledger = json.loads((cache / "ledger.json").read_text())
    return {e["id"]: e for e in ledger}


def build_units(cache: Path, ledger, only=None):
    raw = cache / "raw"
    derived = cache / "derived"
    derived.mkdir(parents=True, exist_ok=True)
    train_path = derived / "train_units.tsv"
    held = {SPLIT_DEV: defaultdict(list), SPLIT_TEST: defaultdict(list)}
    train_texts_lc = defaultdict(set)  # source -> lowercase unit texts (for dup flagging)
    stats = defaultdict(lambda: defaultdict(int))
    with open(train_path, "w", encoding="utf-8", newline="\n") as tf:
        for source, (adapter, slc, ship) in corpora.SOURCES.items():
            if only and source not in only:
                continue
            if source not in ledger or not ledger[source].get("ok"):
                print(f"[splits] skipping {source}: not fetched")
                continue
            print(f"[splits] reading {source} ...", flush=True)
            keep = corpora.TRAIN_KEEP.get(source, 0.0)
            for doc, blocks in adapter(raw):
                sp = eval_only_split(source, doc) if source in EVAL_ONLY_SOURCES else split_of(source, doc)
                stats[source]["docs_" + sp] += 0  # ensure key
                units = []
                for b in blocks:
                    units.extend(corpora.units_from_text(b, max_units=30 if source == "c4_en" else 10_000))
                if not units:
                    continue
                if sp == SPLIT_TRAIN:
                    if source in EVAL_ONLY_SOURCES:
                        raise AssertionError("eval-only source landed in train")
                    if stable_hash("train-keep", source, doc) % 10_000 >= keep * 10_000:
                        continue
                    for u in units:
                        tf.write(f"{source}\t{doc}\t{u}\n")
                        train_texts_lc[source].add(u.lower())
                        stats[source]["train_units"] += 1
                        stats[source]["train_words"] += len(word_tokens(u))
                    stats[source]["docs_train"] += 1
                else:
                    for u in units:
                        held[sp][source].append((unit_rank("unit", source, doc, u), doc, u))
                    stats[source]["docs_" + sp] += 1
    selected = {}
    for sp in (SPLIT_DEV, SPLIT_TEST):
        selected[sp] = {}
        for source, rows in held[sp].items():
            rows.sort()
            seen = set()
            out = []
            for _, doc, u in rows:
                key = u.lower()
                if key in seen:
                    continue
                seen.add(key)
                out.append((doc, u))
                if len(out) >= corpora.EVAL_UNIT_CAP[source]:
                    break
            selected[sp][source] = out
    return selected, train_texts_lc, stats


def make_items(source: str, slc: str, split: str, units, app_rank, dup_lc):
    """units: list[(doc, text)] in rank order. Returns (unit_rows, nextword_rows, prefix_rows)."""
    unit_rows, cand = [], []
    for ui, (doc, text) in enumerate(units):
        uid = f"{source}:{split}:{ui}"
        unit_rows.append({
            "id": uid, "src": source, "slice": slc, "doc": doc, "text": text,
            "dup_train": text.lower() in dup_lc,
        })
        spans = words_with_spans(text)
        for i, (s, e, w) in enumerate(spans):
            cand.append((unit_rank("tgt", uid, str(i)), uid, doc, text, spans, i))
    cand.sort(key=lambda t: t[0])

    def make_row(c, kind_salt):
        _, uid, doc, text, spans, i = c
        s, e, w = spans[i]
        lo = spans[max(0, i - 3)][0] if i > 0 else s
        ctx = text[lo:s]  # raw text from the start of the 3rd previous word up to the target
        lc = w.lower()
        prev_end = spans[i - 1][1] if i > 0 else 0
        sentence_start = i == 0 or any(ch in ".!?" for ch in text[prev_end:s])
        if "'" in w:
            kind = "contraction"
        elif w == "I":
            kind = "pronoun_I"
        elif w[0].isupper() and not sentence_start:
            kind = "cap_mid"
        else:
            kind = "plain"
        return {
            "id": f"{uid}#{i}", "src": source, "slice": slc, "doc": doc, "ctx": ctx, "gold": w,
            "i": i, "sb": bool(sentence_start), "kind": kind,
            "in_dict": lc in app_rank, "rank": app_rank.get(lc, -1),
        }

    nw = [make_row(c, "nw") for c in cand[:NW_CAP]]
    # prefix targets: independent sample (different salt), need length >= 2
    cand2 = sorted(cand, key=lambda c: unit_rank("px", c[1], str(c[5])))
    px = [make_row(c, "px") for c in cand2 if len(c[4][c[5]][2]) >= 2][:PX_CAP]
    return unit_rows, nw, px


SMOKE_SOURCES = ("sms_uci", "tatoeba_eng", "oasst1", "gutenberg")


def write_smoke(out: Path, sets_dir: Path, app_rank, test_units, ledger):
    """A tiny CI sample (~30 s through the harness): the first few rows of the redistributable
    test files, typos regenerated from just those units, and a few curated rows."""
    root = out / "test"
    if out.exists():
        shutil.rmtree(out)
    root.mkdir(parents=True)
    units_for_typos = []
    for source in SMOKE_SOURCES:
        if source not in ledger or not ledger[source]["commit_ok"]:
            continue
        for kind, n in (("units", 12), ("nextword", 24), ("prefix", 16)):
            rows = list(read_jsonl(sets_dir / "test" / f"{source}.{kind}.jsonl"))[:n]
            write_jsonl(root / f"{source}.{kind}.jsonl", rows)
            if kind == "units":
                units_for_typos.extend(rows)
    for rate, rows in typos.make_typo_sets(units_for_typos, app_rank, split="test", per_rate=12).items():
        write_jsonl(root / f"typos_{rate}.jsonl", rows)
    for p in sorted((sets_dir / "test").glob("curated_*.jsonl")):
        write_jsonl(root / p.name, list(read_jsonl(p))[:10])
    (root.parent / "lists").mkdir(exist_ok=True)
    (root.parent / "lists" / "phrases_curated.txt").write_text("\n".join(phrases_curated.PHRASES_CURATED[:25]) + "\n", encoding="utf-8")
    print(f"[splits] smoke sample written to {out}")


def sha256_of(path: Path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--commit-dir", type=Path, default=None, help="copy redistributable sets here")
    ap.add_argument("--smoke-dir", type=Path, default=None, help="write the tiny CI smoke sample here (redistributable sources only)")
    ap.add_argument("--only", default="", help="comma-separated source ids (debug)")
    args = ap.parse_args(argv)
    cache = args.cache.resolve()
    only = {s for s in args.only.split(",") if s}
    ledger = ship_flags(cache)
    app_dict = load_app_dictionary()
    app_rank = {}
    for i, w in enumerate(app_dict):
        app_rank.setdefault(w, i)

    selected, train_lc, stats = build_units(cache, ledger, only)
    sets_dir = cache / "derived" / "sets"
    for sub in ("dev", "test"):  # keep sets/lists (written by build_lists.py)
        if (sets_dir / sub).exists():
            shutil.rmtree(sets_dir / sub)
    manifest = {"salt": "clackpad-pred-bench-v1", "files": {}, "sources": {}}
    commit_files = []
    pool = {SPLIT_DEV: [], SPLIT_TEST: []}  # all units per split, for the typo/FP sets
    for sp in (SPLIT_DEV, SPLIT_TEST):
        for source, units in selected[sp].items():
            slc = corpora.SOURCES[source][1]
            dup_lc = train_lc.get(source, set())
            urows, nw, px = make_items(source, slc, sp, units, app_rank, dup_lc)
            base = sets_dir / sp
            for kind, rows in (("units", urows), ("nextword", nw), ("prefix", px)):
                p = base / f"{source}.{kind}.jsonl"
                write_jsonl(p, rows)
                manifest["files"][f"{sp}/{p.name}"] = {"rows": len(rows), "sha256": sha256_of(p)}
                if ledger[source]["commit_ok"]:
                    commit_files.append(p)
            pool[sp].extend(urows)
            manifest["sources"].setdefault(source, {})[sp] = {
                "units": len(urows),
                "dup_train_units": sum(1 for r in urows if r["dup_train"]),
                "nextword_targets": len(nw),
                "prefix_targets": len(px),
            }
    for source, st in stats.items():
        manifest["sources"].setdefault(source, {})["corpus_stats"] = dict(st)

    # ---- global behaviour sets (typos, real misspellings, curated) ------------
    for sp in (SPLIT_DEV, SPLIT_TEST):
        base = sets_dir / sp
        rows_by_rate = typos.make_typo_sets(pool[sp], app_rank, split=sp)
        for rate_name, rows in rows_by_rate.items():
            p = base / f"typos_{rate_name}.jsonl"
            write_jsonl(p, rows)
            manifest["files"][f"{sp}/{p.name}"] = {"rows": len(rows), "sha256": sha256_of(p)}
        real = typos.make_real_misspelling_set(cache / "raw" / "misspellings", app_rank, split=sp,
                                               exclude=set(curated.curated_misspelling_pairs()))
        p = base / "misspell_real.jsonl"
        write_jsonl(p, real)
        manifest["files"][f"{sp}/{p.name}"] = {"rows": len(real), "sha256": sha256_of(p)}
        for name, rows in curated.make_curated_sets(sp).items():
            p = base / f"curated_{name}.jsonl"
            write_jsonl(p, rows)
            manifest["files"][f"{sp}/{p.name}"] = {"rows": len(rows), "sha256": sha256_of(p)}
            commit_files.append(p)  # hand-written by us: always redistributable

    # Leakage guard for the misspelling sets: no gold word on both sides (real + curated pooled), no curated pair in the
    # public pool. A failure here means the "test is never touched while tuning" promise is broken: stop, do not publish.
    def _rows(sp, fname):
        return list(read_jsonl(sets_dir / sp / fname))

    mis = {sp: _rows(sp, "misspell_real.jsonl") + _rows(sp, "curated_misspell_curated.jsonl") for sp in (SPLIT_DEV, SPLIT_TEST)}
    shared_gold = {r["gold"] for r in mis[SPLIT_DEV]} & {r["gold"] for r in mis[SPLIT_TEST]}
    curated_pairs = set(curated.curated_misspelling_pairs())
    in_public = [r for sp in (SPLIT_DEV, SPLIT_TEST) for r in _rows(sp, "misspell_real.jsonl") if (r["typed"], r["gold"]) in curated_pairs]
    assert not shared_gold, f"gold words on both sides of the misspelling split: {sorted(shared_gold)[:10]}"
    assert not in_public, f"curated pairs also in the public misspelling pool: {in_public[:3]}"
    manifest["misspelling_leakage_check"] = {
        "gold_words_on_both_sides": len(shared_gold),
        "curated_pairs_in_public_pool": len(in_public),
        # the same misspelled string aimed at two different words (ambiguous typos): informational
        "typed_forms_on_both_sides": len({r["typed"] for r in mis[SPLIT_DEV]} & {r["typed"] for r in mis[SPLIT_TEST]}),
    }

    # hand-written everyday phrase list: lives next to the data-driven lists
    lists_dir = sets_dir / "lists"
    lists_dir.mkdir(parents=True, exist_ok=True)
    (lists_dir / "phrases_curated.txt").write_text("\n".join(phrases_curated.PHRASES_CURATED) + "\n", encoding="utf-8")

    (cache / "derived" / "manifest.json").write_text(json.dumps(manifest, indent=1, sort_keys=True))
    print(json.dumps(manifest["sources"], indent=1, sort_keys=True))
    print(f"[splits] wrote {len(manifest['files'])} files under {sets_dir}")

    if args.commit_dir:
        out = args.commit_dir.resolve()
        for sub_name in ("dev", "test"):
            if (out / sub_name).exists():
                shutil.rmtree(out / sub_name)
        sub = {}
        for p in commit_files:
            rel = p.relative_to(sets_dir)
            # Only the TEST split of the licensed corpora is committed (dev is for tuning and is
            # regenerated from the cache); the hand-written curated sets go in for both halves.
            if rel.parts[0] == "dev" and not rel.name.startswith("curated_"):
                continue
            dest = out / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(p, dest)
            sub[str(rel)] = manifest["files"][str(rel)]
        (out / "lists").mkdir(parents=True, exist_ok=True)
        shutil.copyfile(lists_dir / "phrases_curated.txt", out / "lists" / "phrases_curated.txt")
        (out / "MANIFEST.json").write_text(json.dumps({"salt": manifest["salt"], "files": sub}, indent=1, sort_keys=True))
        lines = [
            "# Notice: benchmark test data", "",
            "These files are small held-out excerpts used ONLY to evaluate the keyboard's prediction and autocorrect "
            "(see docs/PREDICTION_BENCHMARK.md). They are not part of the app and ship in no APK. Each `<source>.*.jsonl` file "
            "is text from the dataset named below, redistributed under that dataset's licence with the attribution given. "
            "Only datasets whose licence permits redistribution with attribution are included; non-commercial, share-alike "
            "and unclear-licence sources (DailyDialog, EmpatheticDialogues, Wikipedia misspelling list, Birkbeck corpus) and "
            "web-crawl text (C4) are NOT copied here and are regenerated from their original hosts by "
            "`scripts/prediction_bench/fetch_corpora.py` + `make_splits.py`.", "",
        ]
        for sid, e in ledger.items():
            if e["commit_ok"]:
                lines.append(f"- **{sid}** ({e['licence']}): {e['attribution']}")
        lines += [
            "",
            "`curated_*.jsonl` (except the misspelling file) and `lists/phrases_curated.txt`: written by hand for this repository "
            "(same licence as the repo).",
            "",
            "`curated_misspell_curated.jsonl` (typed -> gold word pairs): picked by hand from commonly cited misspellings, but "
            "most of the pairs also occur in public lists: 143 of 190 are verbatim entries of Wikipedia's "
            "\"Lists of common misspellings/For machines\" (Wikipedia contributors, https://en.wikipedia.org/wiki/Wikipedia:Lists_of_common_misspellings/For_machines, "
            "CC BY-SA 4.0), 149 are in the Birkbeck spelling-error corpus (R. Mitton; licence not stated) and 34 in the aspell test list. "
            "The pairs are facts, not prose, but this file is attributed to Wikipedia and distributed under CC BY-SA 4.0 "
            "(https://creativecommons.org/licenses/by-sa/4.0/); it is used for evaluation only and feeds no shipped data. The full "
            "Wikipedia, Birkbeck and aspell lists are NOT copied here.",
            "",
            "`lists/top_*.tsv`, `lists/phrases_top.*`: aggregate frequency counts computed from the train splits of the sources above.",
            "",
        ]
        (out / "NOTICE.md").write_text("\n".join(lines), encoding="utf-8")
        print(f"[splits] copied {len(sub)} redistributable files to {out}")

    if args.smoke_dir:
        write_smoke(args.smoke_dir.resolve(), sets_dir, app_rank, selected[SPLIT_TEST], ledger)


if __name__ == "__main__":
    main()
