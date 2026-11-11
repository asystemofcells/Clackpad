#!/usr/bin/env bash
# Round 30 / D — instrumentation-free proof that an R8 build kept everything the app reaches by name.
#
# Build first (R8 is off by default for release; the property turns it on):
#   cd clackpad && ./gradlew :app:assembleRelease -Pclackpad.minify=true
# Then:
#   scripts/check_r8_release.sh
#
# It reads app/build/outputs/mapping/release/{mapping.txt,usage.txt} (R8's original -> renamed table, and the list of
# everything it REMOVED) and fails if any class or member that is looked up by NAME at runtime was renamed or removed:
#   * every component / Application class in AndroidManifest.xml, by exact name;
#   * every @JavascriptInterface method name in the app sources (the WebView bridges call them by name);
#   * the Shizuku user service + AIDL stub, and the JNI class with its native methods;
# and that AGP produced no missing_rules.txt (a class R8 had to guess about).
# mapping.txt only lists members that were renamed or carry line info, so "kept under its own name" is the absence of a
# differing mapping; "not removed" is the absence from usage.txt. This is the JVM-side companion to ProguardRulesTest
# (which pins the rules); this one proves the rules worked on a real build.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
app="$repo_root/clackpad/app"
out="$app/build/outputs/mapping/release"
mapping="$out/mapping.txt"
usage="$out/usage.txt"
missing_rules="$out/missing_rules.txt"
src="$app/src/main/kotlin/xyz/mdhv/clackpad"
fail=0

if [ ! -s "$mapping" ]; then
  echo "check_r8_release: no mapping.txt at $mapping — build with -Pclackpad.minify=true first" >&2
  exit 2
fi
[ -f "$usage" ] || : > "$usage"

re_escape() { printf '%s' "$1" | sed -E 's/[][\.$^*+?(){}|]/\\&/g'; }

# class: kept under its own name, and not removed.
check_class_kept() {
  local cls="$1" esc got
  esc="$(re_escape "$cls")"
  got="$({ grep -E "^$esc -> " "$mapping" || true; } | head -1 | sed -E 's/.* -> (.*):$/\1/')"
  if [ -z "$got" ]; then echo "  MISSING (stripped): $cls" >&2; fail=1
  elif [ "$got" != "$cls" ]; then echo "  RENAMED: $cls -> $got" >&2; fail=1
  fi
}

# method name: no mapping line renames a method of that name to something else, and usage.txt (what R8 removed) has no
# such method in a class whose name contains $2 (a substring such as "Bridge" or "LlamaCppEngine").
check_method_kept() {
  local m="$1" scope="$2" bad gone
  # Looked up ONLY inside classes whose original name matches the regex $scope (the bridge classes, or the JNI class):
  # another class may well have a method of the same name that R8 legitimately renamed.
  bad="$(awk -v m="$m" -v scope="$scope" '
        /^[^ #]/ { cur = $1; next }
        cur ~ scope && match($0, "^[[:space:]]+([0-9]+:[0-9]+:)?[^ ]+ " m "\\(") {
          n = split($0, parts, " -> "); target = parts[n]
          if (target == m) same[cur]++; else { other[cur]++; first[cur] = target }
        }
        END { for (c in other) if (!(c in same)) { print c ": " m " -> " first[c]; exit } }' "$mapping")"
  # (a line mapping the method's text to another name is an INLINED copy of its body; only "never kept under its own name" is a rename)
  if [ -n "$bad" ]; then echo "  RENAMED method: $bad" >&2; fail=1; fi
  gone="$(awk -v m="$m" -v scope="$scope" '
        /^[^ #]/ { cur = $1; next }
        cur ~ scope && $0 ~ ("^[[:space:]]+[^ ]+ " m "\\(") { print cur ": " m; exit }' "$usage")"
  if [ -n "$gone" ]; then echo "  REMOVED method: $gone" >&2; fail=1; fi
}

echo "check_r8_release: manifest components"
count=0
while IFS= read -r name; do
  simple="${name#.}"
  # Aliases and library components have no class of ours to check.
  grep -rqE "class[[:space:]]+$simple\b" "$src" || continue
  count=$((count + 1))
  check_class_kept "xyz.mdhv.clackpad.$simple"
done < <(grep -oE 'android:name="\.[A-Za-z]+"' "$app/src/main/AndroidManifest.xml" | sed -E 's/android:name="(.*)"/\1/' | sort -u)
echo "  checked $count manifest classes"
for c in 'xyz.mdhv.clackpad.ShizukuInputService' 'xyz.mdhv.clackpad.IShizukuInput' 'xyz.mdhv.clackpad.IShizukuInput$Stub' 'xyz.mdhv.clackpad.llama.LlamaCppEngine'; do
  check_class_kept "$c"
done

echo "check_r8_release: @JavascriptInterface method names"
# The annotation sits on the line before the `fun` (or on the same line).
names="$(grep -rhE -A1 '@JavascriptInterface' "$src" | grep -oE 'fun +[A-Za-z0-9_]+' | awk '{print $2}' | sort -u)"
count=0
for m in $names; do
  count=$((count + 1))
  check_method_kept "$m" "Bridge|ExtensionPageActivity[$]onCreate"
done
echo "  checked $count bridge method names"

echo "check_r8_release: JNI native methods"
for n in nativeInit nativeLoad nativePrepare nativeProcessSystemPrompt nativeProcessUserPrompt nativeGenerateNextToken nativeUnload; do
  check_method_kept "$n" "LlamaCppEngine"
done

if [ -s "$missing_rules" ]; then
  echo "check_r8_release: R8 reported classes it could not find (add -dontwarn only after reading why):" >&2
  cat "$missing_rules" >&2; fail=1
fi

if [ "$fail" -ne 0 ]; then echo "check_r8_release: FAILED" >&2; exit 1; fi
echo "check_r8_release: OK"
