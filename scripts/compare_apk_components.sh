#!/usr/bin/env bash
# Round 30 / D — proves two builds of the app (typically debug vs release, or release with and without
# -Pclackpad.minify=true) expose the SAME components and permissions, by diffing the merged manifests that
# `apkanalyzer manifest print` reads out of each APK.
#
# Usage:  scripts/compare_apk_components.sh <a.apk> <b.apk>
# Needs:  the Android SDK's cmdline-tools (apkanalyzer); ANDROID_HOME or ANDROID_SDK_ROOT, or the default
#         /home/user/android-sdk. Exit 0 = identical component/permission lists, 1 = they differ.
#
# What is compared (everything else, such as the .debug applicationId suffix, debuggable and the
# build-type metadata, legitimately differs and is deliberately NOT compared):
#   uses-permission names, activity / activity-alias / service / receiver / provider names (after
#   normalising the applicationId prefix), each component's android:exported, and every intent-filter action.
set -euo pipefail

if [ $# -ne 2 ]; then echo "usage: $0 <a.apk> <b.apk>" >&2; exit 2; fi

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/home/user/android-sdk}}"
apkanalyzer="$sdk/cmdline-tools/latest/bin/apkanalyzer"
[ -x "$apkanalyzer" ] || { echo "compare_apk_components: apkanalyzer not found at $apkanalyzer" >&2; exit 2; }

summarise() {
  "$apkanalyzer" manifest print "$1" 2>/dev/null | python3 -I -c '
import re, sys
import xml.etree.ElementTree as ET
A = "{http://schemas.android.com/apk/res/android}"
# apkanalyzer prints attribute values unescaped (a label like "Analytics & Trends"), which is not well-formed XML.
text = re.sub(r"&(?!(amp|lt|gt|quot|apos|#[0-9]+);)", "&amp;", sys.stdin.read())
root = ET.fromstring(text)
pkg = re.sub(r"\.debug$", "", root.get("package", ""))   # the debug build type adds an applicationId suffix; components keep the namespace
def norm(s): return re.sub(re.escape(pkg) + r"(\.debug)?", "<pkg>", s or "") if pkg else (s or "")
out = []
for p in root.findall("uses-permission"): out.append("permission " + norm(p.get(A + "name")))
app = root.find("application")
for tag in ("activity", "activity-alias", "service", "receiver", "provider"):
    for c in app.findall(tag):
        n = norm(c.get(A + "name"))
        out.append("%s %s exported=%s permission=%s" % (tag, n, c.get(A + "exported"), c.get(A + "permission")))
        for f in c.findall("intent-filter"):
            for a in f.findall("action"): out.append("  filter %s %s" % (n, a.get(A + "name")))
print("\n".join(sorted(out)))
'
}

a="$(summarise "$1")"
b="$(summarise "$2")"
if [ "$a" = "$b" ]; then
  echo "compare_apk_components: OK — $(echo "$a" | grep -c .) manifest entries identical in both APKs."
  exit 0
fi
echo "compare_apk_components: DIFFERENT component / permission lists:" >&2
diff <(echo "$a") <(echo "$b") >&2 || true
exit 1
