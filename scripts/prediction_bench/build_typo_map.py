#!/usr/bin/env python3
"""Filter a hand-written draft typo map ("typo fix" per line) into assets/typo_map_en.txt.

    python3 build_typo_map.py DRAFT DICT CACHE OUT Autocorrect.kt

The draft itself is not committed: 71 % of the 419 lines the first draft held also occur in the public lists the benchmark
scores (Wikipedia, Birkbeck, aspell), which are CC BY-SA / unlicensed and eval-only here, and rule 3 below removes exactly those.

Hard rules, applied mechanically (the draft is written from memory; this keeps it honest):
  1. the typo must NOT be a dictionary word (the dictionary-membership guard is never overridden);
  2. the typo must not already be in Autocorrect.TYPO;
  3. DISJOINT FROM THE REPORTING LISTS: the typo must not occur in any public misspelling list the benchmark scores
     (Wikipedia "Lists of common misspellings", Birkbeck, aspell) nor in the hand-curated misspelling set, in either
     half. The lists are read ONLY to exclude entries, nothing is copied from them;
  4. the fix must be a dictionary word (or a short phrase of dictionary words) or contain the curly apostrophe.
"""
import json
import sys
from pathlib import Path

draft, dict_path, cache, out, typo_kt = sys.argv[1:6]
dictionary = set(Path(dict_path).read_text().split())
raw = Path(cache) / "raw" / "misspellings"
banned = set()
for name in ("wikipedia_for_machines.txt",):
    for line in (raw / name).read_text(encoding="utf-8", errors="replace").splitlines():
        if "->" in line:
            banned.add(line.split("->", 1)[0].strip().lower())
for name in ("birkbeck_missp.dat", "aspell.dat"):
    for line in (raw / name).read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip()
        if line and not line.startswith("$"):
            banned.add(line.lower())
sets = Path(cache) / "derived" / "sets"
for sp in ("dev", "test"):
    for line in (sets / sp / "curated_misspell_curated.jsonl").read_text().splitlines():
        if line.strip():
            banned.add(json.loads(line)["typed"].lower())
import re
builtin = set(re.findall(r'"([a-z]+)" to "', Path(typo_kt).read_text(encoding="utf-8")))
seen = {}
dropped = {"dictionary": 0, "builtin": 0, "reporting": 0, "badfix": 0, "dup": 0, "self": 0}
for line in Path(draft).read_text(encoding="utf-8").splitlines():
    parts = line.split(" ", 1)
    if len(parts) != 2:
        continue
    typo, fix = parts[0].strip().lower(), parts[1].strip()
    if typo == fix:
        dropped["self"] += 1
    elif typo in dictionary:
        dropped["dictionary"] += 1
    elif typo in builtin:
        dropped["builtin"] += 1
    elif typo in banned:
        dropped["reporting"] += 1
    elif not all(w in dictionary for w in fix.replace("’", "'").split()) and "’" not in fix:
        dropped["badfix"] += 1
    elif typo in seen:
        dropped["dup"] += 1
    else:
        seen[typo] = fix
rows = sorted(seen.items())
with open(out, "w", encoding="utf-8", newline="\n") as f:
    f.write("# Common misspellings -> the word meant. Exact matches only, applied at every strength like Autocorrect.TYPO (see Autocorrect.fixFor).\n")
    f.write("# Hand-written; NO entry comes from, or occurs in, any public misspelling list or in the benchmark's curated\n")
    f.write("# misspelling set (scripts/prediction_bench/build_typo_map.py enforces that mechanically). No text-speak (thx, pls, u),\n")
    f.write("# no word that is itself in dict_full_en.txt. Format: typo<TAB>fix.\n")
    for t, fx in rows:
        f.write(f"{t}\t{fx}\n")
print(len(rows), "entries;", dropped, "of", sum(dropped.values()) + len(rows), "draft lines")
