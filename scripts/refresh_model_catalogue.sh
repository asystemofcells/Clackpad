#!/usr/bin/env bash
# Manual refresh note for bb-keyboard/app/src/main/assets/models_catalogue.json
# (model-catalogue coverflow, docs/ARCHITECTURE_NOTES.md's "Model catalogue"
# section).
#
# Clackpad's models_catalogue.json is a bundled, OFFLINE snapshot of Nooz's
# ai-catalogue/models.json (https://github.com/mbaliga/nooz). It is never
# fetched over the network by the app itself -- "no new network egress" is a
# hard rule, and Nooz's own README.md's "Consumer contract" agrees: a
# catalogue refresh must be an explicit, human-reviewed action, never
# automatic/background. This script is that explicit action; it is NOT run
# by CI, NOT run by any Gradle task, and NOT run automatically -- a human
# runs it by hand, then reviews the diff before committing.
#
# Usage:
#   ./scripts/refresh_model_catalogue.sh /path/to/local/nooz/checkout
#
# What it does:
#   1. Copies <checkout>/ai-catalogue/models.json's "schemaVersion",
#      "lastUpdated", "_note", and "models" fields verbatim into
#      bb-keyboard/app/src/main/assets/models_catalogue.json.
#   2. Refreshes the "_clackpad*"-prefixed provenance fields (source repo +
#      commit, fetch date) -- these are Clackpad-added metadata, not part of
#      Nooz's schema; consumers of the raw schema should treat any
#      "_"-prefixed field as opaque, same convention Nooz's own CI-internal
#      "_lastProbeStatus" field uses (see ai-catalogue/README.md).
#   3. Does NOT touch anything else in the repo. In particular it does NOT
#      change which entries ModelCatalogue.kt shows as coverflow tiles (that
#      filter -- kind==LLM_GGUF, policySafe==true, downloadUrl!=null -- lives
#      in Kotlin, not in this data file) and does NOT change the fit-verdict
#      thresholds in ModelFitVerdict.kt (those are Clackpad's own numbers,
#      not sourced from Nooz -- see ARCHITECTURE_NOTES for why).
#
# After running: read the diff. If Nooz has added a genuine ".task"-format
# entry (MediaPipe LLM Inference bundle) since the last refresh, that entry
# will automatically start showing as a real one-click download in the
# coverflow (ModelCatalogueEntry.taskCompatible checks the file extension,
# not a hardcoded id list) -- worth calling out in the commit message. Any
# other new entry keeps behaving like today's: an honest "not usable by
# Clackpad yet" tile.
set -euo pipefail

if [ "${1:-}" = "" ]; then
  echo "usage: $0 /path/to/local/nooz/checkout" >&2
  exit 1
fi
nooz_checkout="$1"
src="$nooz_checkout/ai-catalogue/models.json"
if [ ! -f "$src" ]; then
  echo "refresh_model_catalogue: $src not found -- is this really a nooz checkout?" >&2
  exit 1
fi

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
dest="$repo_root/bb-keyboard/app/src/main/assets/models_catalogue.json"

commit="$(cd "$nooz_checkout" && git rev-parse HEAD 2>/dev/null || echo unknown)"
branch="$(cd "$nooz_checkout" && git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown)"
fetched_at="$(date -u +%Y-%m-%d)"

python3 - "$src" "$dest" "$commit" "$branch" "$fetched_at" <<'PYEOF'
import json, sys
src, dest, commit, branch, fetched_at = sys.argv[1:6]
with open(src, encoding="utf-8") as f:
    upstream = json.load(f)
out = {
    "schemaVersion": upstream["schemaVersion"],
    "lastUpdated": upstream["lastUpdated"],
    "_clackpadSource": f"https://github.com/mbaliga/nooz, path ai-catalogue/models.json, branch {branch}, commit {commit}",
    "_clackpadFetchedAt": fetched_at,
    "_clackpadRefreshNote": (
        "This is an offline, bundled snapshot -- Clackpad NEVER fetches this "
        "catalogue over the network (see docs/ARCHITECTURE_NOTES.md's \"Model "
        "catalogue\" section and the hard 'no new network egress' rule). To "
        "pull a newer copy from a local Nooz checkout, run "
        "scripts/refresh_model_catalogue.sh <path-to-nooz-checkout> and "
        "review the diff by hand before committing -- this file is never "
        "auto-refreshed by CI or by the app itself."
    ),
    "_clackpadUsageNote": (
        "Every field below is copied verbatim from Nooz's ai-catalogue (see "
        "its own README.md 'Honesty rules' -- never fabricate a "
        "downloadUrl/sha256, a null field means unknown). ModelCatalogue.kt "
        "(Clackpad) filters this list down to what it actually offers as "
        "one-click tiles: kind==LLM_GGUF (Clackpad's local-model feature is "
        "text rewrite/complete only), policySafe==true (official/licensed "
        "releases only), and downloadUrl != null. Of those, Clackpad "
        "separately computes per-entry format compatibility with its own "
        "MediaPipe LlmInference runtime (needs a '.task' bundle) -- see "
        "ARCHITECTURE_NOTES for why every entry may be honestly marked "
        "'not usable by Clackpad yet'."
    ),
    "_note": upstream.get("_note", ""),
    "models": upstream["models"],
}
with open(dest, "w", encoding="utf-8") as f:
    json.dump(out, f, indent=2, ensure_ascii=False)
    f.write("\n")
print(f"refresh_model_catalogue: wrote {dest} ({len(out['models'])} entries, commit {commit[:12]})")
PYEOF
