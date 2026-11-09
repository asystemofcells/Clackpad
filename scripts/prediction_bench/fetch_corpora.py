#!/usr/bin/env python3
"""Download the benchmark corpora into the cache and print a licence ledger.

    python3 scripts/prediction_bench/fetch_corpora.py --cache $BENCH_CACHE [--only sms_uci,tatoeba_eng]

Raw text is only ever written under --cache (never inside the repo, never
committed). TLS verification is always on (the session proxy CA is picked up
from SSL_CERT_FILE / the system store).

SOURCE SELECTION RULE (enforced by the `use` field, read by make_splits.py):
  * `ship`      public domain / CC0 / CC-BY / ODC-By / Apache-2.0 / MIT, with the
                attribution recorded below. May feed train-split statistics that
                end up in shipped assets.
  * `eval-only` non-commercial, share-alike or unclear licence. May only be used
                as held-out evaluation material; flagged "eval-only, never feeds
                shipped data" and never read when building train-split lists.
`commit` says whether short excerpts (the held-out test sets) may be committed to
the repo: only where the licence clearly allows redistribution with attribution.

Every entry records the exact URL, the revision/ETag the server reported, byte
size, sha256, retrieval date and a snippet from the licence page/dataset card
(`licence_evidence`) so a reviewer can see where the licence claim came from.
"""

import argparse
import bz2
import datetime
import gzip
import hashlib
import io
import json
import re
import sys
import time
import urllib.error
import urllib.request
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import DEFAULT_CACHE  # noqa: E402

UA = {"User-Agent": "clackpad-prediction-bench/1 (offline benchmark fetch; contact: repo owner)"}
HF = "https://huggingface.co/datasets"

# Gutenberg ebook ids: public domain in the US (pre-1929 publications). A mix of
# eras/styles; the hash split (make_splits.py) decides which books are test.
GUTENBERG_IDS = [
    1342, 11, 84, 98, 1661, 2701, 74, 76, 345, 174, 215, 244, 2591, 55, 16, 514, 120, 1400, 158, 161,
    219, 1260, 768, 36, 35, 730, 1952, 1232, 2554, 205, 1727, 3207, 1998, 5200, 829, 2814, 46, 140, 1399, 2600,
]

SOURCES = [
    {
        "id": "sms_uci",
        "name": "SMS Spam Collection (UCI), ham+spam text",
        "slice": "conv",
        "files": [{"url": "https://archive.ics.uci.edu/static/public/228/sms+spam+collection.zip", "dest": "sms/smsspamcollection.zip"}],
        "licence": "CC BY 4.0",
        "use": "ship",
        "commit": True,
        "attribution": "Almeida, T.A. and Hidalgo, J.M.G. (2011). SMS Spam Collection. UCI Machine Learning Repository. doi:10.24432/C5CC84. CC BY 4.0.",
        "evidence_url": "https://archive.ics.uci.edu/dataset/228/sms+spam+collection",
        "evidence_re": r"licensed under a[^<]{0,80}Creative Commons Attribution 4\.0[^<]{0,40}",
    },
    {
        "id": "oasst1",
        "name": "OpenAssistant oasst1 (prompter messages, English)",
        "slice": "conv",
        "files": [
            {"url": f"{HF}/OpenAssistant/oasst1/resolve/main/data/train-00000-of-00001-b42a775f407cee45.parquet", "dest": "oasst1/train.parquet"},
            {"url": f"{HF}/OpenAssistant/oasst1/resolve/main/data/validation-00000-of-00001-134b8fd0c89408b6.parquet", "dest": "oasst1/validation.parquet"},
        ],
        "hf_repo": "OpenAssistant/oasst1",
        "licence": "Apache-2.0",
        "use": "ship",
        "commit": True,
        "attribution": "OpenAssistant Conversations Dataset (OASST1), LAION/OpenAssistant contributors, Apache-2.0. https://huggingface.co/datasets/OpenAssistant/oasst1",
        "evidence_url": f"{HF}/OpenAssistant/oasst1/resolve/main/README.md",
        "evidence_re": r"license:\s*apache-2\.0",
    },
    {
        "id": "hh_rlhf_helpful",
        "name": "Anthropic HH-RLHF helpful-base (HUMAN turns only)",
        "slice": "conv",
        "files": [
            {"url": f"{HF}/Anthropic/hh-rlhf/resolve/main/helpful-base/train.jsonl.gz", "dest": "hh_rlhf/helpful-base-train.jsonl.gz"},
            {"url": f"{HF}/Anthropic/hh-rlhf/resolve/main/helpful-base/test.jsonl.gz", "dest": "hh_rlhf/helpful-base-test.jsonl.gz"},
        ],
        "hf_repo": "Anthropic/hh-rlhf",
        "licence": "MIT",
        "use": "ship",
        "commit": True,
        "attribution": "Bai et al. (2022), Anthropic HH-RLHF dataset, MIT licence. https://huggingface.co/datasets/Anthropic/hh-rlhf (only the crowd-worker 'Human:' turns are used).",
        "evidence_url": f"{HF}/Anthropic/hh-rlhf/resolve/main/README.md",
        "evidence_re": r"license:\s*mit",
    },
    {
        "id": "tatoeba_eng",
        "name": "Tatoeba English sentences",
        "slice": "conv",
        "files": [{"url": "https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2", "dest": "tatoeba/eng_sentences.tsv.bz2"}],
        "licence": "CC BY 2.0 FR (a CC0 subset exists; this file is the full per-language export)",
        "use": "ship",
        "commit": True,
        "attribution": "Tatoeba contributors, https://tatoeba.org, CC BY 2.0 FR.",
        "evidence_url": "https://tatoeba.org/en/terms_of_use",
        "evidence_re": r"default Creative Commons Attribution 2\.0 France license[^.]{0,60}",
    },
    {
        "id": "c4_en",
        "name": "allenai/c4 en, shard 00000 (first ~24 MB compressed only)",
        "slice": "formal",
        "files": [{"url": f"{HF}/allenai/c4/resolve/main/en/c4-train.00000-of-01024.json.gz", "dest": "c4/c4-en-00000-prefix.jsonl", "partial_bytes": 24_000_000, "kind": "gz-prefix"}],
        "hf_repo": "allenai/c4",
        "licence": "ODC-By 1.0 (dataset); underlying pages carry their own copyright",
        "use": "ship",
        "commit": False,  # web-page text: not redistributed in the repo even though the dataset licence is ODC-By
        "attribution": "C4 (Raffel et al. 2020), hosted by AI2 as allenai/c4, ODC-By 1.0, derived from Common Crawl.",
        "evidence_url": f"{HF}/allenai/c4/resolve/main/README.md",
        "evidence_re": r"license:\s*\n?\s*-?\s*odc-by",
    },
    {
        "id": "gutenberg",
        "name": f"Project Gutenberg, {len(GUTENBERG_IDS)} public-domain books",
        "slice": "formal",
        "files": [
            {"url": f"https://www.gutenberg.org/cache/epub/{i}/pg{i}.txt", "dest": f"gutenberg/pg{i}.txt"} for i in GUTENBERG_IDS
        ],
        "licence": "Public domain (US)",
        "use": "ship",
        "commit": True,
        "attribution": "Project Gutenberg ebooks (public domain in the USA); Gutenberg boilerplate stripped.",
        "evidence_url": "https://www.gutenberg.org/policy/permission.html",
        "evidence_re": r"[^.]{0,120}public domain[^.]{0,120}",
    },
    {
        "id": "dailydialog",
        "name": "DailyDialog (ConvLab mirror of li2017dailydialog)",
        "slice": "unseen",
        "files": [{"url": f"{HF}/ConvLab/dailydialog/resolve/main/data.zip", "dest": "dailydialog/data.zip"}],
        "hf_repo": "ConvLab/dailydialog",
        "licence": "CC BY-NC-SA 4.0",
        "use": "eval-only",
        "commit": False,
        "attribution": "Li et al. (2017), DailyDialog, IJCNLP. CC BY-NC-SA 4.0. EVAL-ONLY, never feeds shipped data.",
        "evidence_url": f"{HF}/ConvLab/dailydialog/resolve/main/README.md",
        "evidence_re": r"license:\s*cc-by-nc-sa-4\.0",
    },
    {
        "id": "empathetic",
        "name": "EmpatheticDialogues (Estwld parquet mirror, train+valid+test)",
        "slice": "unseen",
        "files": [
            {"url": f"{HF}/Estwld/empathetic_dialogues_llm/resolve/main/data/train-00000-of-00001.parquet", "dest": "empathetic/train.parquet"},
            {"url": f"{HF}/Estwld/empathetic_dialogues_llm/resolve/main/data/test-00000-of-00001.parquet", "dest": "empathetic/test.parquet"},
        ],
        "hf_repo": "Estwld/empathetic_dialogues_llm",
        "licence": "CC BY-NC 4.0 upstream (Rashkin et al. 2019; the mirror's card says Apache-2.0, which contradicts the upstream licence, so the stricter one is assumed)",
        "use": "eval-only",
        "commit": False,
        "attribution": "Rashkin et al. (2019), Towards Empathetic Open-domain Conversation Models, ACL. CC BY-NC 4.0. EVAL-ONLY, never feeds shipped data.",
        "evidence_url": f"{HF}/Estwld/empathetic_dialogues_llm/resolve/main/README.md",
        "evidence_re": r"license:\s*apache-2\.0",
    },
    {
        "id": "wiki_misspellings",
        "name": "Wikipedia: Lists of common misspellings / For machines",
        "slice": "misspellings",
        "files": [{"url": "https://en.wikipedia.org/w/index.php?title=Wikipedia:Lists_of_common_misspellings/For_machines&action=raw", "dest": "misspellings/wikipedia_for_machines.txt"}],
        "licence": "CC BY-SA 4.0 (share-alike)",
        "use": "eval-only",
        "commit": False,
        "attribution": "Wikipedia contributors, 'Lists of common misspellings/For machines', CC BY-SA 4.0. EVAL-ONLY, never feeds shipped data.",
        "evidence_url": "https://en.wikipedia.org/wiki/Wikipedia:Copyrights",
        "evidence_re": r"Creative Commons Attribution-ShareAlike[^.]{0,80}",
    },
    {
        "id": "birkbeck",
        "name": "Birkbeck spelling-error corpus (R. Mitton; the 'birkbeck' amalgamation is served as missp.dat) + aspell.dat",
        "slice": "misspellings",
        "files": [
            {"url": "https://www.dcs.bbk.ac.uk/~ROGER/missp.dat", "dest": "misspellings/birkbeck_missp.dat"},
            {"url": "https://www.dcs.bbk.ac.uk/~ROGER/aspell.dat", "dest": "misspellings/aspell.dat"},
        ],
        "licence": "unclear (no licence stated on the host page; originates from the Oxford Text Archive) -> treated as eval-only",
        "use": "eval-only",
        "commit": False,
        "attribution": "Mitton, R., Birkbeck spelling error corpus (Oxford Text Archive); Atkinson's aspell test set. Licence not stated. EVAL-ONLY, never feeds shipped data.",
        "evidence_url": "https://www.dcs.bbk.ac.uk/~ROGER/corpora.html",
        "evidence_re": r"The birkbeck file contains[^.]{0,120}",
    },
]


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def http_get(url: str, headers=None, timeout=120):
    req = urllib.request.Request(url, headers={**UA, **(headers or {})})
    return urllib.request.urlopen(req, timeout=timeout)


def fetch_text(url: str, timeout=60) -> str:
    with http_get(url, timeout=timeout) as r:
        return r.read().decode("utf-8", "replace")


def download(url: str, dest: Path, retries=3):
    dest.parent.mkdir(parents=True, exist_ok=True)
    last = None
    for attempt in range(retries):
        try:
            with http_get(url) as r:
                meta = {
                    "etag": r.headers.get("ETag"),
                    "last_modified": r.headers.get("Last-Modified"),
                    "content_length": r.headers.get("Content-Length"),
                }
                tmp = dest.with_suffix(dest.suffix + ".part")
                with open(tmp, "wb") as f:
                    while True:
                        chunk = r.read(1 << 20)
                        if not chunk:
                            break
                        f.write(chunk)
                tmp.replace(dest)
                return meta
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            last = e
            time.sleep(2 + attempt * 3)
    raise RuntimeError(f"download failed for {url}: {last}")


def download_gz_prefix(url: str, dest: Path, max_compressed: int):
    """Stream the first ~max_compressed bytes of a .json.gz shard and write the
    complete JSON lines decoded from that prefix (a truncated last line is
    dropped). Avoids pulling a 400 MB shard to the cache."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    d = zlib.decompressobj(16 + zlib.MAX_WBITS)
    got = 0
    buf = b""
    n_lines = 0
    with http_get(url) as r, open(dest, "wb") as out:
        meta = {"etag": r.headers.get("ETag"), "content_length": r.headers.get("Content-Length")}
        while got < max_compressed:
            chunk = r.read(1 << 20)
            if not chunk:
                break
            got += len(chunk)
            buf += d.decompress(chunk)
            cut = buf.rfind(b"\n")
            if cut >= 0:
                n_lines += buf.count(b"\n", 0, cut + 1)
                out.write(buf[: cut + 1])
                buf = buf[cut + 1 :]
    meta["compressed_bytes_read"] = got
    meta["json_lines"] = n_lines
    meta["note"] = f"first {got} compressed bytes of the shard, complete lines only"
    return meta


def hf_revision(repo: str):
    try:
        d = json.loads(fetch_text(f"https://huggingface.co/api/datasets/{repo}"))
        return d.get("sha"), [t for t in d.get("tags", []) if t.startswith("license:")]
    except Exception as e:  # noqa: BLE001
        return None, [f"api error: {e}"]


def licence_evidence(url: str, pattern: str):
    try:
        text = fetch_text(url)
    except Exception as e:  # noqa: BLE001
        return f"(could not fetch {url}: {e})"
    text = re.sub(r"<[^>]+>", " ", text)
    text = re.sub(r"\s+", " ", text)
    m = re.search(pattern, text, flags=re.I)
    if not m:
        return "(pattern not found on page; verify manually)"
    s = max(0, m.start() - 60)
    return text[s : m.end() + 60].strip()


def fetch_source(src: dict, cache: Path, force=False):
    raw = cache / "raw"
    entry = {
        "id": src["id"],
        "name": src["name"],
        "slice": src["slice"],
        "licence": src["licence"],
        "use": src["use"],
        "commit_ok": src["commit"],
        "attribution": src["attribution"],
        "licence_evidence_url": src["evidence_url"],
        "files": [],
        "retrieved": datetime.date.today().isoformat(),
    }
    if "hf_repo" in src:
        sha, tags = hf_revision(src["hf_repo"])
        entry["hf_repo"] = src["hf_repo"]
        entry["hf_revision"] = sha
        entry["hf_licence_tags"] = tags
    entry["licence_evidence"] = licence_evidence(src["evidence_url"], src["evidence_re"])
    if entry["licence_evidence"].startswith("(") and entry.get("hf_licence_tags"):
        entry["licence_evidence"] = "HF dataset tags: " + ", ".join(entry["hf_licence_tags"])
    for f in src["files"]:
        dest = raw / f["dest"]
        rec = {"url": f["url"], "dest": f["dest"]}
        try:
            if dest.exists() and not force:
                rec["note"] = "already cached"
            elif f.get("kind") == "gz-prefix":
                rec.update(download_gz_prefix(f["url"], dest, f["partial_bytes"]))
            else:
                rec.update(download(f["url"], dest))
            rec["bytes"] = dest.stat().st_size
            rec["sha256"] = sha256_file(dest)
        except Exception as e:  # noqa: BLE001
            rec["error"] = str(e)
        entry["files"].append(rec)
    entry["ok"] = all("error" not in x for x in entry["files"])
    entry["bytes"] = sum(x.get("bytes", 0) for x in entry["files"])
    return entry


def print_ledger(entries):
    print("\n=== LICENCE LEDGER ===")
    print("| id | licence | use | commit test excerpts | bytes | revision / etag | licence evidence |")
    print("|---|---|---|---|---|---|---|")
    for e in entries:
        rev = e.get("hf_revision") or next((f.get("etag") or f.get("last_modified") for f in e["files"] if f.get("etag") or f.get("last_modified")), "")
        use = "ship (train stats allowed)" if e["use"] == "ship" else "**eval-only, never feeds shipped data**"
        ev = (e.get("licence_evidence") or "").replace("|", "/")[:140]
        print(f"| {e['id']} | {e['licence']} | {use} | {'yes' if e['commit_ok'] else 'no'} | {e['bytes']} | {str(rev)[:24]} | {ev} |")
    print("\nAttribution strings:")
    for e in entries:
        print(f"- {e['id']}: {e['attribution']}")
    bad = [e["id"] for e in entries if not e["ok"]]
    if bad:
        print(f"\nWARNING: incomplete sources: {bad}")


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE, help="cache dir (outside the repo)")
    ap.add_argument("--only", default="", help="comma-separated source ids")
    ap.add_argument("--force", action="store_true", help="re-download even if cached")
    args = ap.parse_args(argv)
    cache = args.cache.resolve()
    here = Path(__file__).resolve().parents[2]
    if str(cache).startswith(str(here)):
        sys.exit(f"refusing to use a cache inside the repo: {cache}")
    only = {s for s in args.only.split(",") if s}
    entries = []
    for src in SOURCES:
        if only and src["id"] not in only:
            continue
        print(f"[fetch] {src['id']} ({src['licence']}) ...", flush=True)
        entries.append(fetch_source(src, cache, force=args.force))
    ledger_path = cache / "ledger.json"
    if only and ledger_path.exists():
        old = {e["id"]: e for e in json.loads(ledger_path.read_text())}
        old.update({e["id"]: e for e in entries})
        entries_all = [old[k] for k in old]
    else:
        entries_all = entries
    cache.mkdir(parents=True, exist_ok=True)
    ledger_path.write_text(json.dumps(entries_all, indent=1))
    print_ledger(entries_all)
    print(f"\nledger written to {ledger_path}")


if __name__ == "__main__":
    main()
