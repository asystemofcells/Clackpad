#!/bin/bash
cd "$(dirname "$0")/.."; source Config/identifiers.conf; M=$CLACKPAD_MAC_INPUT_MODE_ID; I=$CLACKPAD_MAC_INPUT_ID
OUT=$PWD/build/e2e; mkdir -p $OUT; T=/tmp/tis; swiftc -O scripts/tis.swift -o $T
listed() { defaults read com.apple.HIToolbox AppleEnabledInputSources | grep -q "$M"; }
show() { echo "== $1"; $T list clackpad; $T current; listed && echo "listed in HIToolbox" || echo "not in HIToolbox"; defaults read com.apple.inputsources 2>&1 | head -20; }
# a real click in the middle of the Allow button
click_allow() { for i in $(seq 12); do
  p=$(osascript -e 'tell application "System Events" to tell process "System Settings"
    set frontmost to true
    if (count of sheets of window 1) is 0 then return ""
    repeat with b in buttons of sheet 1 of window 1
      if description of b is "Allow" or name of b is "Allow" then
        set {x, y} to position of b
        set {w, h} to size of b
        return ((x + w div 2) as text) & " " & ((y + h div 2) as text)
      end if
    end repeat
    return ""
  end tell' 2>&1); [[ $p =~ ^[0-9]+\ [0-9]+$ ]] && { sleep 1; $T click $p; return; }; sleep 1.5; done; echo "no Allow: $p"; }
since() { log show --last 15s --style compact --predicate 'process == "KeyboardSettings" OR process == "TextInputMenuAgent" OR process == "Clackpad" OR process == "imklaunchagent"' | grep -i "input\|enable\|clackpad\|alert\|error" | grep -v "siri\|AutomaticTerm\|cameracapture\|TISFileInt" | cut -c1-260 | tail -25; }
build/Clackpad.app/Contents/MacOS/Clackpad --turn-on > "$OUT/turn-on.txt" 2>/dev/null & on=$!
click_allow; sleep 1; screencapture -x $OUT/after-click.png; sleep 4; show "mode asked for, Allow clicked with the mouse"; since
kill $on; $T enable $I; click_allow; sleep 4; show "input method itself asked for, Allow clicked"; since
$T enable $M; click_allow; sleep 4; show "mode asked for again, Allow clicked"; $T select $M; sleep 2; $T current
osascript -e 'quit app "System Settings"'; sleep 3; show "System Settings closed"; $T select $M; sleep 2; $T current
exit 1
