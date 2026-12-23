#!/bin/bash
cd "$(dirname "$0")/.."; source Config/identifiers.conf; M=$CLACKPAD_MAC_INPUT_MODE_ID; I=$CLACKPAD_MAC_INPUT_ID
OUT=$PWD/build/e2e; mkdir -p $OUT; T=/tmp/tis; swiftc -O scripts/tis.swift -o $T
eval "$(awk '/^press_allow\(\)/{f=1} f{print} /^listed\(\)/{exit}' scripts/e2e.sh)"
show() { echo "== $1"; $T list clackpad; $T current; listed && echo "listed in prefs" || echo "not in prefs"; }
show "before"
build/Clackpad.app/Contents/MacOS/Clackpad --turn-on > "$OUT/turn-on.txt" 2>/dev/null & on=$!
sleep 3; show "installed, not yet allowed"
for i in 1 2 3 4 5 6 7 8; do a=$(press_allow 2>&1); [[ $a == PRESSED* ]] && { echo pressed at $i; break; }; sleep 1.5; done
sleep 4; show "after Allow"
log show --last 12s --style compact --predicate 'process == "KeyboardSettings" OR process == "Clackpad" OR process CONTAINS "TextInput" OR process CONTAINS "imk" OR process == "tccd"' | grep -v "CloudSettings\|siri\|AutomaticTerm\|cameracapture" | cut -c1-300 | tail -70
kill $on
ps ax -o pid,command | grep -i "textinput\|imklaunch\|PressAndHold\|Clackpad" | grep -v grep | head
echo "== prefs"; defaults read com.apple.HIToolbox; ls -la ~/Library/Preferences/com.apple.HIToolbox* /Library/Preferences/com.apple.HIToolbox* ~/Library/Preferences/ByHost 2>/dev/null | head; defaults read com.apple.inputsources 2>/dev/null
killall imklaunchagent TextInputMenuAgent TextInputSwitcher 2>/dev/null; sleep 2; show "agents restarted"
defaults write com.apple.HIToolbox AppleEnabledInputSources -array-add "<dict><key>Bundle ID</key><string>$I</string><key>InputSourceKind</key><string>Keyboard Input Method</string></dict>" "<dict><key>Bundle ID</key><string>$I</string><key>Input Mode</key><string>$M</string><key>InputSourceKind</key><string>Input Mode</string></dict>"; sleep 1
show "written to prefs"; $T select $M; sleep 2; show "selected"
defaults write com.apple.inputsources AppleEnabledThirdPartyInputSources -array "<dict><key>Bundle ID</key><string>$I</string><key>InputSourceKind</key><string>Keyboard Input Method</string></dict>" "<dict><key>Bundle ID</key><string>$I</string><key>Input Mode</key><string>$M</string><key>InputSourceKind</key><string>Input Mode</string></dict>"; sleep 1
show "third-party prefs"; $T select $M; sleep 2; show "selected"
$T enable $M; sleep 5; press_allow | head -2; sleep 3; show "enabled by another tool"; $T select $M; sleep 2; show "selected"
pgrep -fl ClackpadKeyboard
sudo cp -R "$HOME/Library/Input Methods/Clackpad Keyboard.app" "/Library/Input Methods/"; $T register "/Library/Input Methods/Clackpad Keyboard.app"; show "in /Library"
$T enable $M; sleep 5; press_allow | head -2; sleep 3; $T select $M; sleep 2; show "selected"
screencapture -x "$OUT/diag.png"; defaults read com.apple.HIToolbox; defaults read com.apple.inputsources
exit 1
