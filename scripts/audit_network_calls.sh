#!/usr/bin/env bash
# CLACKPAD_BUILD_PLAN.md P2.5 — static allowlist guard against new network
# egress appearing unnoticed.
#
# "No new network egress. Ever." is Clackpad's core differentiator (see
# docs/data-safety.md, docs/privacy.md). This script greps the whole Kotlin
# source tree for network-capable API usage and FAILS (non-zero exit) if any
# match falls in a file that isn't on the small, explicitly-justified
# allowlist below. It does not try to be clever about intent — a new match in
# a new (or previously-clean) file is always a failure, even if the new code
# is itself privacy-safe; the allowlist must be edited by hand, in the same
# commit, with a comment explaining why the new call site is legitimate. That
# repo-history trail is the point.
#
# This is a *static* guard (source text only, no build/run required) — the
# runtime companion is `NetworkAudit.kt`'s debug-only logging at each of
# these same call sites (CLACKPAD_BUILD_PLAN.md P2.5 step 4/5).
#
# Usage:
#   ./scripts/audit_network_calls.sh
#   (also documented in README.md's "JS logic tests" section)
#
# Exit code 0  = every match is on the allowlist (or there were no matches).
# Exit code 1  = at least one match is NOT on the allowlist — printed with
#                exact file:line so it's obvious what to look at.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
kt_root="$repo_root/clackpad/app/src/main/kotlin"

if [ ! -d "$kt_root" ]; then
  echo "audit_network_calls: Kotlin source tree not found at $kt_root" >&2
  exit 1
fi

# HEALTH-RECOVERY H3 — :crash-recovery is now COMPILED INTO THE APP (see
# clackpad/settings.gradle.kts), so its sources ship to users and must be under
# the same guard. Scanning only clackpad/app/src/main/kotlin would have left a
# hole in "No new network egress. Ever." the moment that module was added: the
# module promises zero egress (its whole design is a local file plus an
# ACTION_SEND hand-off), and this is what keeps that promise checkable rather
# than merely stated.
#
# Missing directory = a checkout without submodules. Warn loudly rather than
# fail: this script is a static guard people run by hand, and it must not go red
# for a reason that has nothing to do with network calls. The build itself
# already refuses to configure without the submodule.
scan_roots=("$kt_root")
cr_root="$repo_root/shared-libraries/crash-recovery/src/main"
if [ -d "$cr_root" ]; then
  scan_roots+=("$cr_root")
else
  echo "audit_network_calls: WARNING — shared-libraries/crash-recovery is not checked out;" >&2
  echo "  its sources ship in the APK but were NOT scanned. Run: git submodule update --init" >&2
fi

# Network-capable API surface to watch for. Deliberately broad — better to
# catch something that turns out to be fine (and needs an allowlist comment)
# than to miss a real new egress path. Extend this list if a new HTTP/socket
# library or API shape is ever introduced.
pattern='HttpURLConnection|HttpsURLConnection|\.openConnection\(|\.openStream\(|OkHttpClient|Retrofit\.Builder|com\.android\.volley|java\.net\.Socket|DatagramSocket|\bURLConnection\b|DownloadManager|ServerSocket|WebSocket'

# Every file below is a CONFIRMED, individually-justified legitimate network
# call site (or, for NetworkAudit.kt, a file that only *mentions* these APIs
# in comments/docs without calling them) — see docs/ARCHITECTURE_NOTES.md
# and docs/BRIDGE.md for the full audit this list was derived from.
#
#   RemoteAi.kt       — user opt-in "Bring Your Own AI" endpoint. Off by
#                        default; requires the user to flip byo_enabled AND
#                        enter their own endpoint + key in Settings. Fires an
#                        HttpURLConnection POST to that exact user-supplied
#                        endpoint, only when the user taps an AI action.
#   RemoteGif.kt      — user opt-in online GIF search, deliberately built to
#                        the same "bring your own" shape as RemoteAi.kt above:
#                        off by default, no key embedded in the app, and
#                        `enabled()` requires BOTH gif_online_enabled AND a
#                        user-supplied Tenor key before any request is made.
#                        Local/imported GIFs remain the default and need no
#                        network. Was missing from this list purely by
#                        oversight, not by judgement — it shipped after the
#                        list was written and the stale paths above meant the
#                        omission never surfaced.
#   SettingsActivity.kt — "Downloadable On-device Model" section. Off by
#                        default (localmodel_url starts blank); requires the
#                        user to paste a .task model URL AND tap "Download
#                        model". Uses android.app.DownloadManager to fetch
#                        that exact user-supplied URL once, into app-private
#                        storage; inference is 100% offline afterwards.
#   ExtensionHttp.kt   — Extensions (docs/EXTENSIONS.md). The ONE HTTP client for
#                        extensions, and the only extension code allowed on the
#                        network. Every request is a plain https GET fired by an
#                        explicit user action: opening Browse, Check for updates,
#                        a pasted install link, or a sandboxed page's fetch to a
#                        host the user-enabled extension declared as net:<host>.
#                        Never in the background, never on a timer. Redirects stay
#                        https (and on the declared hosts for pages), body capped
#                        (1 MB catalog/page fetch, 5 MB package), no cookies or
#                        credentials sent, host reported to NetworkAudit before
#                        each request. Package bytes are verified against the
#                        catalog's sha256 before anything is unpacked. Catalog
#                        icons (CatalogIcons.kt, which has no network API of its own)
#                        also go through it, only while Browse is open, only from the
#                        catalog source's own host, PNG, 64 KB cap.
#   NetworkAudit.kt    — P2.5's own debug-only audit-log object. Does NOT
#                        itself call any network API; it only *documents* the
#                        two sites above (and two ML Kit SDK-internal
#                        download paths) in comments, which is enough to trip
#                        this grep on the word "DownloadManager". No code
#                        path in this file opens a connection.
#   NetworkIndicator.kt — P2.5 second half's on-keyboard network-activity dot
#                        (window.setNetworkActive push). Same shape as
#                        NetworkAudit.kt above: its kdoc names
#                        "DownloadManager" while documenting which real call
#                        sites call NetworkIndicator.start()/stop() around
#                        them. No code path in this file opens a connection
#                        or touches any network API itself.
# Paths are matched as substrings against each hit's full path, so they must
# track the real package directory. They said com/clackpad/ime/ long after the
# package became xyz/mdhv/clackpad/ — so NOTHING matched, every allowlisted
# site reported as unallowlisted, and the guard failed on every run regardless
# of what changed. A guard that is always red is a guard nobody reads, which
# is the same as having none. Keep these in sync with the package.
#
# Paths are repo-relative (they used to be relative to the Kotlin source root;
# they were re-rooted when :crash-recovery joined the scan, since two scan roots
# cannot share one relative prefix).
allowlist=(
  "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/RemoteAi.kt"
  "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/RemoteGif.kt"
  "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/SettingsActivity.kt"
  "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/NetworkAudit.kt"
  "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/NetworkIndicator.kt"
  "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/ExtensionHttp.kt"
)

is_allowlisted() {
  local f="$1"
  for a in "${allowlist[@]}"; do
    [ "$f" = "$a" ] && return 0
  done
  return 1
}

matches="$(grep -rnE "$pattern" "${scan_roots[@]}" --include='*.kt' || true)"

fail=0
match_count=0
while IFS= read -r line; do
  [ -z "$line" ] && continue
  match_count=$((match_count + 1))
  abs_path="${line%%:*}"
  rel_path="${abs_path#"$repo_root"/}"
  if ! is_allowlisted "$rel_path"; then
    fail=1
    echo "audit_network_calls: UNALLOWLISTED network-capable call site: $line" >&2
  fi
done <<< "$matches"

if [ "$fail" -ne 0 ]; then
  echo "" >&2
  echo "audit_network_calls: FAILED — one or more network-capable API uses" >&2
  echo "were found outside the reviewed allowlist in scripts/audit_network_calls.sh." >&2
  echo "If this is a genuine new network call, it must be justified explicitly:" >&2
  echo "add the file to the allowlist array with a comment explaining why it's" >&2
  echo "safe (user opt-in, exact destination, etc.), update docs/ARCHITECTURE_NOTES.md" >&2
  echo "/ docs/BRIDGE.md, and wire it into NetworkAudit.kt's runtime logging." >&2
  echo "If this is NOT supposed to make network calls, remove the API usage instead." >&2
  exit 1
fi

echo "audit_network_calls: OK — $match_count network-capable call site(s) found, all allowlisted:"
for a in "${allowlist[@]}"; do echo "  - $a"; done
exit 0
