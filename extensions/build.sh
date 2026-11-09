#!/usr/bin/env bash
# Validate, pack and regenerate the catalog index.
#   ./build.sh                 validate each extension, write dist/*.cpx and index.json
#   ./build.sh --check         change nothing; fail if dist/ or index.json is stale (use in CI)
#   ./build.sh --vendor-sdk    copy the SDK from a Clackpad checkout into ./sdk (for a standalone clackpad-extensions repo)
#                              CLACKPAD=/path/to/Clackpad ./build.sh --vendor-sdk
set -euo pipefail
cd "$(dirname "$0")"
if [ "${1:-}" = "--vendor-sdk" ]; then
  from="${CLACKPAD:-..}/clackpad/extensions-sdk"
  [ -f "$from/validate.mjs" ] || { echo "Clackpad SDK not found at $from (set CLACKPAD=/path/to/Clackpad)" >&2; exit 2; }
  mkdir -p sdk/schemas
  cp "$from/validate.mjs" "$from/validate-core.mjs" "$from/pack.mjs" "$from/zip-core.mjs" "$from/create.mjs" sdk/
  cp -r "$from/templates" sdk/
  cp "$from"/schemas/*.json sdk/schemas/
  echo "vendored the SDK into ./sdk"
  exit 0
fi
exec node tools/build.mjs "$@"
