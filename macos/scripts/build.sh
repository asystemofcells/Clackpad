#!/bin/bash
# Builds build/Clackpad.app (the settings app, carrying the input method) and, with --dmg, a disk image.
#
#   scripts/build.sh                 this Mac's processor only
#   ARCHS="arm64 x86_64" scripts/build.sh --dmg
#
# Signing: ad-hoc unless SIGN_ID names a Developer ID certificate in the keychain. An ad-hoc build runs
# on the Mac that built it; other Macs refuse it until the owner overrides (see README.md).
set -euo pipefail
cd "$(dirname "$0")/.."
source Config/identifiers.conf
ASSETS=../clackpad/app/src/main/assets
SIGN_ID="${SIGN_ID:--}"
flags=(-c release)
for a in ${ARCHS:-$(uname -m)}; do flags+=(--arch "$a"); done

swift build "${flags[@]}" --product ClackpadInput
swift build "${flags[@]}" --product ClackpadMacApp
bin=$(swift build "${flags[@]}" --show-bin-path)

rm -rf build && mkdir -p build
APP="build/Clackpad.app"
KEYS="$APP/Contents/SharedSupport/Clackpad Keyboard.app"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/licences" "$KEYS/Contents/MacOS" "$KEYS/Contents/Resources/en.lproj" "$KEYS/Contents/Resources/licences"
cp "$bin/ClackpadMacApp" "$APP/Contents/MacOS/Clackpad"
cp "$bin/ClackpadInput" "$KEYS/Contents/MacOS/ClackpadKeyboard"

plist() {
  sed -e "s/@APP_ID@/$CLACKPAD_MAC_APP_ID/g" -e "s/@INPUT_ID@/$CLACKPAD_MAC_INPUT_ID/g" -e "s/@INPUT_MODE_ID@/$CLACKPAD_MAC_INPUT_MODE_ID/g" \
      -e "s/@SHARED_ID@/$CLACKPAD_MAC_SHARED_ID/g" -e "s/@VERSION@/$CLACKPAD_MAC_VERSION/g" -e "s/@BUILD@/$CLACKPAD_MAC_BUILD/g" "$1" > "$2"
  plutil -lint "$2" >/dev/null
}
plist Resources/App-Info.plist "$APP/Contents/Info.plist"
plist Resources/Input-Info.plist "$KEYS/Contents/Info.plist"
printf '"CFBundleDisplayName" = "Clackpad";\n"CFBundleName" = "Clackpad";\n"%s" = "Clackpad";\n' "$CLACKPAD_MAC_INPUT_MODE_ID" > "$KEYS/Contents/Resources/en.lproj/InfoPlist.strings"

swift scripts/icon.swift ../ios/App/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png build/AppIcon.iconset
iconutil -c icns build/AppIcon.iconset -o "$APP/Contents/Resources/AppIcon.icns"
rm -rf build/AppIcon.iconset
cp "$APP/Contents/Resources/AppIcon.icns" Resources/MenuIcon.pdf "$KEYS/Contents/Resources/"

# The word lists the phones ship, in place of copies in this folder.
for f in dict_full_en.txt casing_en.txt typo_map_en.txt chat_words_en.txt loan_words_en.txt ngram_en.bin; do cp "$ASSETS/$f" "$KEYS/Contents/Resources/"; done
for f in wordfreq.txt ngram-corpora.txt; do cp "$ASSETS/licences/$f" "$APP/Contents/Resources/licences/"; cp "$ASSETS/licences/$f" "$KEYS/Contents/Resources/licences/"; done

sign=(codesign --force --options runtime --sign "$SIGN_ID")
[ "$SIGN_ID" = "-" ] && sign+=(--timestamp=none) || sign+=(--timestamp)
"${sign[@]}" "$KEYS"
"${sign[@]}" "$APP"
codesign --verify --deep --strict "$APP"

if [ "${1:-}" = "--dmg" ]; then
  suffix=""; [ "$SIGN_ID" = "-" ] && suffix="-unsigned"
  mkdir build/dmg && cp -R "$APP" build/dmg/ && ln -s /Applications build/dmg/Applications
  hdiutil create -quiet -volname "Clackpad" -srcfolder build/dmg -format UDZO "build/Clackpad-$CLACKPAD_MAC_VERSION$suffix.dmg"
  rm -rf build/dmg
fi
ls -la build
