#!/usr/bin/env bash
# The permissions that actually ship are the app's own plus what its libraries merge in. docs/privacy.md, docs/data-safety.md
# and docs/SECURITY.md describe exactly the list below; a new entry means those documents have to change in the same commit.
# Usage (after a release build): scripts/check_release_permissions.sh [path/to/merged/AndroidManifest.xml]
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
manifest="${1:-$(find "$root/clackpad/app/build/intermediates/merged_manifest/release" -name AndroidManifest.xml 2>/dev/null | head -n1)}"
[ -n "$manifest" ] && [ -f "$manifest" ] || { echo "check_release_permissions: no merged release manifest; build :app:bundleRelease first" >&2; exit 1; }

expected="$(sort <<'LIST'
android.permission.ACCESS_NETWORK_STATE
android.permission.FOREGROUND_SERVICE
android.permission.INTERNET
android.permission.POST_NOTIFICATIONS
android.permission.RECEIVE_BOOT_COMPLETED
android.permission.RECORD_AUDIO
android.permission.VIBRATE
android.permission.WAKE_LOCK
com.android.vending.BILLING
com.google.android.apps.aicore.service.BIND_SERVICE
moe.shizuku.manager.permission.API_V23
xyz.mdhv.clackpad.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
LIST
)"
actual="$(tr '\n' ' ' < "$manifest" | grep -oE '<uses-permission[^>]*>' | grep -oE 'android:name="[^"]+"' | cut -d'"' -f2 | sort -u)"
echo "Permissions in the release manifest:"; echo "$actual" | sed 's/^/  /'
echo "Library services in the release manifest (what can run or upload without the user opening the app):"
tr '\n' ' ' < "$manifest" | grep -oE '<service[^>]*>' | grep -oE 'android:name="[^"]+"' | cut -d'"' -f2 | sort -u | sed 's/^/  /'
diff <(echo "$expected") <(echo "$actual") || { echo "check_release_permissions: the shipped permissions differ from the documented list (< documented, > shipped)" >&2; exit 1; }
