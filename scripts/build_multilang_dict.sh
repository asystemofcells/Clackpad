#!/usr/bin/env bash
# Rebuilds the bundled multilingual dictionary + stroke-order assets that live in
# the Shared-Libraries-asoc submodule (multilang-dict/assets/mldict/).
#
# Like scripts/refresh_model_catalogue.sh, this is an EXPLICIT, HUMAN-RUN action.
# It is not wired into CI, not called by any Gradle task, and never runs on a
# user's device. Clackpad's "No new network egress. Ever." rule governs the
# shipped app; every byte this script downloads is converted, committed, and
# shipped inside the APK, so the app itself still never touches the network.
#
# Usage:
#   ./scripts/build_multilang_dict.sh [--cache DIR] [--out DIR] [--skip-fetch]
#
#   --cache DIR   where upstream downloads are kept (default: build/mldict-cache)
#                 Re-runs reuse whatever is already there; delete it to force a
#                 genuine refresh from upstream.
#   --out DIR     where assets are written
#                 (default: shared-libraries/multilang-dict/assets/mldict)
#   --skip-fetch  convert only, fail if the cache is missing something.
#   --with-wordlists
#                 also emit mldict/words/<lang>.txt frequency word lists.
#                 OFF BY DEFAULT and deliberately so: nothing consumes them yet.
#                 The second-language suggestion path (CFG.lang2) reads
#                 assets/dicts/lang_<code>.json, not these, so shipping them
#                 today would add ~3.1 MB of compressed dead weight to the APK.
#                 They are generated on request because the generator is the
#                 hard part and dropping a real list in at that existing path is
#                 then a data-only change -- but flipping the suggestion corpus
#                 from a curated ~40-word stub to a 100k OpenSubtitles list
#                 changes autocorrect behaviour for existing users, which is a
#                 product call, not a data-pipeline one.
#
# After running: `git -C shared-libraries status` and review the diff, then
# commit the submodule and bump the pointer in this repo. manifest.json records
# the source URL, retrieval date and SHA256 of every upstream artifact, so a
# later reader can tell exactly which snapshot shipped -- same provenance idea as
# models_catalogue.json's "_clackpad*" fields.
#
# ── Sources and licences (see NOTICE.md for the full texts) ──────────────────
#   JMdict_e      EDRDG            CC BY-SA 4.0   Japanese definitions
#   KANJIDIC2     EDRDG            CC BY-SA 4.0   kanji metadata (readings/meanings)
#   CC-CEDICT     MDBG             CC BY-SA 4.0   Chinese definitions
#   KanjiVG       Ulrich Apel      CC BY-SA 3.0   stroke-order paths
#   Kaikki        Wiktextract      CC BY-SA 4.0   de/fr/it/es/ko/ar definitions
#   FrequencyWords hermitdave      MIT            per-language word lists
#
# NOT bundled, deliberately -- see NOTICE.md's "Rejected sources" section:
#   makemeahanzi graphics.txt  Arphic Public License  (Chinese stroke order)
#   makemeahanzi dictionary.txt LGPL-3.0
#   FreeDict deu-eng / ara-eng  GPL-2.0-or-later
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cache="$repo_root/build/mldict-cache"
out="$repo_root/shared-libraries/multilang-dict/assets/mldict"
skip_fetch=0
with_wordlists=0

while [ $# -gt 0 ]; do
  case "$1" in
    --cache) cache="$2"; shift 2 ;;
    --out) out="$2"; shift 2 ;;
    --skip-fetch) skip_fetch=1; shift ;;
    --with-wordlists) with_wordlists=1; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

mkdir -p "$cache" "$out"
conv="$repo_root/scripts/multilang_dict.mjs"

# Kaikki language-name -> our language code. Wiktextract publishes one file per
# language under its English name, which is why this mapping has to exist.
KAIKKI_LANGS="German:de French:fr Italian:it Spanish:es Korean:ko Arabic:ar"
# Frequency lists we ship as word lists AND use as the size gate for Kaikki.
FREQ_LANGS="de fr it es ko ar zh_cn"

# ── fetch ────────────────────────────────────────────────────────────────────
# Everything lands in $cache keyed by filename; an existing non-empty file is
# reused so an interrupted run resumes cheaply instead of re-pulling gigabytes.
fetch() {  # fetch <url> <dest-filename>
  local url="$1" dest="$cache/$2"
  if [ -s "$dest" ]; then echo "  cached  $2"; return 0; fi
  if [ "$skip_fetch" = 1 ]; then echo "missing from cache: $2" >&2; exit 1; fi
  echo "  fetch   $2"
  curl -fsS --retry 4 --retry-delay 2 -o "$dest.part" "$url"
  mv "$dest.part" "$dest"
}

if [ "$skip_fetch" = 0 ]; then
  echo "== fetching upstream sources =="
  fetch "https://www.edrdg.org/pub/Nihongo/JMdict_e.gz"                              JMdict_e.gz
  fetch "https://www.edrdg.org/kanjidic/kanjidic2.xml.gz"                            kanjidic2.xml.gz
  fetch "https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz" cedict.txt.gz
  for pair in $KAIKKI_LANGS; do
    fetch "https://kaikki.org/dictionary/${pair%%:*}/kaikki.org-dictionary-${pair%%:*}.jsonl" "kaikki-${pair##*:}.jsonl"
  done
  for l in $FREQ_LANGS; do
    fetch "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/$l/${l}_full.txt" "freq-$l.txt"
  done
  # KanjiVG ships its stroke data as a GitHub *release* asset, which is not
  # reachable from every build environment; the tagged repo carries the same
  # per-character SVGs, so clone that instead. Shallow: we only ever read the
  # working tree.
  if [ ! -d "$cache/kanjivg/.git" ]; then
    echo "  clone   kanjivg"
    git clone --depth 1 --quiet https://github.com/KanjiVG/kanjivg.git "$cache/kanjivg"
  else
    echo "  cached  kanjivg"
  fi
fi

# ── decompress ───────────────────────────────────────────────────────────────
for f in JMdict_e kanjidic2.xml cedict.txt; do
  [ -s "$cache/$f" ] || gunzip -kf "$cache/$f.gz"
done

# ── convert ──────────────────────────────────────────────────────────────────
echo "== converting =="
node "$conv" jmdict  "$cache/JMdict_e"    "$out/ja"
node "$conv" cedict  "$cache/cedict.txt"  "$out/zh" 4
node "$conv" kanjivg "$cache/kanjivg/kanji" "$out/stroke"
for pair in $KAIKKI_LANGS; do
  code="${pair##*:}"
  node --max-old-space-size=4096 "$conv" kaikki \
    "$cache/kaikki-$code.jsonl" "$code" "$out/$code" "$cache/freq-$code.txt" 200000
done

if [ "$with_wordlists" = 1 ]; then
  echo "== word lists =="
  mkdir -p "$out/words"
  for l in $FREQ_LANGS; do
    node "$conv" wordlist "$cache/freq-$l.txt" "$out/words/${l}.txt" 100000
  done
else
  echo "== word lists: skipped (pass --with-wordlists; see the header) =="
fi

# ── manifest ─────────────────────────────────────────────────────────────────
# Provenance for every upstream artifact: where it came from, when it was
# retrieved, and its SHA256, so a future refresh can prove what changed.
echo "== manifest =="
{
  echo '{'
  echo '  "_note": "Generated by scripts/build_multilang_dict.sh. Do not edit by hand.",'
  echo "  \"generated\": \"$(date -u +%Y-%m-%dT%H:%M:%SZ)\","
  echo '  "sources": ['
  first=1
  emit() {  # emit <name> <url> <license> <file>
    [ -s "$cache/$4" ] || return 0
    [ $first = 1 ] || echo '    },'
    first=0
    echo '    {'
    echo "      \"name\": \"$1\","
    echo "      \"url\": \"$2\","
    echo "      \"license\": \"$3\","
    echo "      \"bytes\": $(wc -c < "$cache/$4"),"
    echo "      \"sha256\": \"$(sha256sum "$cache/$4" | cut -d' ' -f1)\""
  }
  emit "JMdict_e"  "https://www.edrdg.org/pub/Nihongo/JMdict_e.gz"                              "CC BY-SA 4.0" JMdict_e.gz
  emit "KANJIDIC2" "https://www.edrdg.org/kanjidic/kanjidic2.xml.gz"                            "CC BY-SA 4.0" kanjidic2.xml.gz
  emit "CC-CEDICT" "https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz" "CC BY-SA 4.0" cedict.txt.gz
  for pair in $KAIKKI_LANGS; do
    emit "Kaikki-${pair%%:*}" "https://kaikki.org/dictionary/${pair%%:*}/kaikki.org-dictionary-${pair%%:*}.jsonl" "CC BY-SA 4.0" "kaikki-${pair##*:}.jsonl"
  done
  for l in $FREQ_LANGS; do
    emit "FrequencyWords-$l" "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/$l/${l}_full.txt" "MIT" "freq-$l.txt"
  done
  echo '    }'
  echo '  ],'
  echo "  \"kanjivg_commit\": \"$(git -C "$cache/kanjivg" rev-parse HEAD 2>/dev/null || echo unknown)\","
  echo '  "kanjivg_url": "https://github.com/KanjiVG/kanjivg",'
  echo '  "kanjivg_license": "CC BY-SA 3.0"'
  echo '}'
} > "$out/manifest.json"

echo
echo "== done =="
du -sh "$out"
echo "review: git -C shared-libraries status"
