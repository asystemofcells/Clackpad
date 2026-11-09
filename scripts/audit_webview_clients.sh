#!/usr/bin/env bash
# FIX-CRASHES F6b — static guard: every WebViewClient in this app must handle
# a dead renderer process.
#
# WHY THIS EXISTS. Clackpad's four WebViews (the keyboard, the Settings live
# preview, the word graph, the game) all share ONE renderer process: one app
# process, the same file:// origin, and no `android:process` anywhere in the
# manifest. WebViewClient.onRenderProcessGone's DEFAULT is to return false,
# whose documented consequence is that the framework kills the host app
# process. That process is also the IME's — so a renderer death in a screen
# that has nothing to do with typing used to cost the user their keyboard,
# mid-sentence, in another app entirely.
#
# The rule this enforces: any `object : WebViewClient()` must contain an
# `onRenderProcessGone` override. What that override DOES is a judgement call
# per screen (rebuild in place, close the screen, drop a preview) — this only
# checks that somebody made the call, and returns true rather than letting the
# framework take the process.
#
# Sibling of scripts/audit_network_calls.sh; same spirit, same style, and
# documented next to it in README.md.
#
# Usage:
#   ./scripts/audit_webview_clients.sh
#
# Exit 0 = every WebViewClient handles it.
# Exit 1 = at least one does not — printed with exact file:line.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
kt_root="$repo_root/clackpad/app/src/main/kotlin"

if [ ! -d "$kt_root" ]; then
  echo "audit_webview_clients: Kotlin source tree not found at $kt_root" >&2
  exit 1
fi

# Every `object : WebViewClient()` in the tree, as file:line.
matches="$(grep -rn --include=*.kt -E 'object[[:space:]]*:[[:space:]]*WebViewClient\(\)' "$kt_root" || true)"

if [ -z "$matches" ]; then
  echo "audit_webview_clients: no WebViewClient found — nothing to check."
  exit 0
fi

fail=0
checked=0
while IFS= read -r m; do
  [ -z "$m" ] && continue
  file="${m%%:*}"
  rest="${m#*:}"
  line="${rest%%:*}"
  checked=$((checked + 1))

  # Walk forward from the `object : WebViewClient() {` line, tracking brace
  # depth, and stop at the brace that closes the object expression. Only the
  # text inside that block counts — a sibling client's override in the same
  # file must not satisfy this one.
  body="$(awk -v start="$line" '
    NR < start { next }
    {
      line_text = $0
      # Strip // comments so a commented-out override never counts. line_text is
      # what gets PRINTED as well as what gets brace-counted -- a bare `print`
      # here emits $0 (comments and all) and silently turns this strip into a
      # no-op, which is exactly the bug this comment used to describe away.
      sub(/\/\/.*$/, "", line_text)
      n = gsub(/\{/, "{", line_text)
      m = gsub(/\}/, "}", line_text)
      if (!started) {
        if (n == 0) next          # opening brace is on a later line
        started = 1
        depth = n - m
        print line_text
        if (depth <= 0) exit
        next
      }
      print line_text
      depth += n - m
      if (depth <= 0) exit
    }
  ' "$file")"

  if ! printf '%s' "$body" | grep -q 'onRenderProcessGone'; then
    echo "audit_webview_clients: MISSING onRenderProcessGone override"
    echo "  $file:$line"
    fail=1
  fi
done <<< "$matches"

if [ "$fail" -ne 0 ]; then
  cat >&2 <<'MSG'

Every `object : WebViewClient()` must override onRenderProcessGone and return
true. Returning false (the default) lets the framework kill the whole app
process when the shared renderer dies — and that process is the IME's, so the
user loses their keyboard. See HorizKeebService.handleRendererGone for the
rebuild-in-place pattern, or GraphActivity/GameActivity for the close-the-
screen pattern.
MSG
  exit 1
fi

echo "audit_webview_clients: OK — $checked WebViewClient(s), all handle a dead renderer."
exit 0
