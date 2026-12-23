#!/bin/bash
# End to end on a real Mac session: installs build/Clackpad.app's input method the way the app does,
# chooses it as the input source, and types into another app's fields with synthetic key presses that go
# through the whole macOS text system. Needs a logged-in desktop and permission to send keys (CI has both).
set -uo pipefail
cd "$(dirname "$0")/.."
OUT="${OUT:-build/e2e}"; mkdir -p "$OUT"; OUT=$(cd "$OUT" && pwd)
fails=0
: > /tmp/clackpad-trace.txt
# Nothing here may hang: a command that takes too long is stopped.
limit() { perl -e 'alarm shift; exec @ARGV' "$@"; }

say() { echo "--- $*"; }
key() { limit 10 osascript -e "tell application \"System Events\" to key code $1 ${2:-}"; }
type_() { limit 20 osascript -e "tell application \"System Events\" to keystroke \"$1\""; }
# A fast typist: about 170 words a minute.
typist() { limit 40 osascript -e "tell application \"System Events\" to repeat with c in characters of \"$1\"
keystroke c
delay 0.07
end repeat"; }
state() { python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d[sys.argv[2]])' "$OUT/state.json" "$1"; }
n=0
tell() { n=$((n + 1)); echo "$n $1" > "$OUT/command.txt"; sleep 0.4; }
expect() { # name field wanted
  local got; for _ in 1 2 3 4 5 6 7 8 9 10; do got=$(state "$2"); [ "$got" = "$3" ] && break; sleep 0.2; done
  if [ "$got" = "$3" ]; then echo "PASS  $1: \"$got\""; else echo "FAIL  $1: got \"$got\", wanted \"$3\""; fails=$((fails + 1)); fi
}
picture() { screencapture -x -R180,120,700,640 "$OUT/$1.png" 2>/dev/null || true; }
# The arrow key tells the input method what clicking into another field would: the caret has moved.
fresh() { tell clear; tell "$1"; key 123; }

say "Install, add and choose the input method, as the Turn on button does"
[ -d build/Clackpad.app ] || { echo "FAIL  build/Clackpad.app is missing: run scripts/build.sh"; exit 1; }
swiftc -O scripts/click.swift -o "$OUT/click"
build/Clackpad.app/Contents/MacOS/Clackpad --turn-on > "$OUT/turn-on.txt" 2>/dev/null & on=$!
# macOS opens System Settings and asks whether to allow the input method. That is the person's decision, so
# this only answers on CI's throwaway machine, with a mouse click on Allow, as a person would. Nothing here
# or in the app touches the list macOS keeps of what was allowed.
allow() { osascript <<'P'
tell application "System Events" to tell process "System Settings"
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
end tell
P
}
[ "${GITHUB_ACTIONS:-}" = true ] || echo "Press Allow in System Settings, both times."
for _ in $(seq 40); do
  kill -0 $on 2>/dev/null || break
  if [ "${GITHUB_ACTIONS:-}" = true ]; then
    at=$(allow 2>/dev/null); if [[ $at =~ ^[0-9]+\ [0-9]+$ ]]; then sleep 1; "$OUT/click" $at; [ -f "$OUT/allow.png" ] || screencapture -x "$OUT/allow.png"; fi
  fi
  sleep 1.5
done
wait $on; echo "turn-on exit: $?"; cat "$OUT/turn-on.txt"
defaults read com.apple.inputsources AppleEnabledThirdPartyInputSources
osascript -e 'quit app "System Settings"'
ls "$HOME/Library/Input Methods"

say "Start a plain text app"
bin=$(swift build -c release --show-bin-path)
H="$OUT/Letters.app"; rm -rf "$H"; mkdir -p "$H/Contents/MacOS"
cp "$bin/ClackpadE2EHost" "$H/Contents/MacOS/Letters"
cat > "$H/Contents/Info.plist" <<P
<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>CFBundleIdentifier</key><string>com.asoc.clackpad.letters</string><key>CFBundleExecutable</key><string>Letters</string><key>CFBundlePackageType</key><string>APPL</string><key>CFBundleName</key><string>Letters</string><key>NSHighResolutionCapable</key><true/></dict></plist>
P
codesign --force --sign - "$H"
echo "0 none" > "$OUT/command.txt"
open -n "$H" --args "$OUT/command.txt" "$OUT/state.json"
for _ in $(seq 40); do [ -f "$OUT/state.json" ] && break; sleep 0.5; done
sleep 2
cat "$OUT/state.json"; echo
tell text
echo "input source seen by the app: $(state source)"
source Config/identifiers.conf
if [ "$(state source)" != "$CLACKPAD_MAC_INPUT_MODE_ID" ]; then
  tell "source $CLACKPAD_MAC_INPUT_MODE_ID"; sleep 1.5
  echo "chosen from the front app instead: status $(state picked), now $(state source)"
fi
pgrep -fl ClackpadKeyboard || echo "input method process not running yet"

say "Wait for the dictionaries"
ready=0
for _ in $(seq 25); do
  fresh text; type_ "I saw teh "; sleep 0.6
  if [ "$(state text)" = "I saw the " ]; then ready=1; break; fi
done
echo "after warm up: \"$(state text)\""
[ $ready = 1 ] || { echo "FAIL  the input method never corrected anything"; pgrep -fl ClackpadKeyboard; log show --last 4m --style compact --predicate '(process == "ClackpadKeyboard" OR eventMessage CONTAINS "inputmethod.clackpad" OR eventMessage CONTAINS "Clackpad Keyboard") AND NOT process BEGINSWITH "ne"' | cut -c1-400 | tail -60; picture not-working; exit 1; }

say "Cocoa text view"
fresh text; type_ "I saw teh "; expect "correction at the space bar" text "I saw the "; picture strip-fixed
key 51; expect "Backspace puts the word back" text "I saw teh"
type_ " again "; expect "and leaves it" text "I saw teh again "
fresh text; type_ "they dont know and i cant say "; expect "contractions and capitals" text "They don't know and I can't say "
fresh text; type_ "see www.recieve.com and me@recieve.org "; expect "addresses stay" text "See www.recieve.com and me@recieve.org "
fresh text; type_ "The quick brown fox jumps over the lazy dog while nobody minds. "; expect "nothing lost or doubled" text "The quick brown fox jumps over the lazy dog while nobody minds. "
fresh text; type_ "I will see you tomor"; sleep 0.8; picture strip-words
key 18 "using control down"; expect "Control-1 takes the first word" text "I will see you tomorrow"
fresh text; type_ "one two"; key 0 "using command down"; type_ "x"; expect "Command-A still selects" text "x"
fresh text; type_ "caf"; key 14 "using option down"; type_ "e"; expect "dead keys still compose" text "café"
fresh text; type_ "I saw recieve "; expect "before undo" text "I saw receive "; key 6 "using command down"; sleep 0.3; echo "after Command-Z: \"$(state text)\""

say "Tools panel"
fresh text; type_ "hi "; key 8 "using {control down, option down}"; sleep 0.6; type_ "rocket"; sleep 0.5; picture tools
key 36; expect "emoji picked in the panel lands in the field" text "Hi 🚀"
key 8 "using {control down, option down}"; sleep 0.4; key 53; type_ "ok"; expect "Escape closes it and typing goes on" text "Hi 🚀ok"

say "Password field"
fresh secret; sleep 0.3; echo "secure input: $(state secure), source: $(state source)"
type_ "teh dont "; expect "password untouched" secret "teh dont "

say "Web page (WebKit)"
# "teh" was put back above, so it is never corrected again: other typos from here.
fresh web; sleep 0.5; type_ "I saw a cat and they do not mind it one bit "; expect "a burst arrives whole and in order" web "I saw a cat and they do not mind it one bit "
fresh web; sleep 0.5; typist "I stayed becuase they dont mind "; expect "text area in a web view" web "I stayed because they don't mind "
key 51; expect "Backspace there is an ordinary Backspace after a right word" web "I stayed because they don't mind"
typist " wierd "; expect "another" web "I stayed because they don't mind weird "; key 51; expect "Backspace puts the word back" web "I stayed because they don't mind wierd"
key 8 "using {control down, option down}"; sleep 0.6; typist "rocket"; sleep 0.3; key 36; expect "the tools panel in a web view" web "I stayed because they don't mind wierd🚀"

if [ -d "/Applications/Google Chrome.app" ] && [ "${CHROME:-1}" = 1 ]; then
  say "Google Chrome"
  mkdir -p "$OUT/web"
  # The page puts what its fields hold in the window title, which is read below.
  cat > "$OUT/web/index.html" <<'P'
<!doctype html><title>t</title><textarea id=t autofocus spellcheck=false style="width:600px;height:200px"></textarea>
<div id=e contenteditable style="width:600px;height:80px"></div>
<script>setInterval(()=>{document.title='<'+t.value+'|'+e.innerText.replace(/\u00a0/g,' ')+'>'},100);onkeydown=k=>{if(k.key==='F6')e.focus()}</script>
P
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" --user-data-dir="$OUT/chrome" --use-mock-keychain --no-first-run --no-default-browser-check --disable-search-engine-choice-screen --window-position=150,100 --window-size=900,600 "file://$OUT/web/index.html" > /dev/null 2>&1 &
  title() { limit 10 osascript -e 'tell application "System Events" to get name of window 1 of process "Google Chrome"' 2>/dev/null | sed -n 's/^\(<.*>\).*/\1/p'; }
  for _ in $(seq 40); do [ -n "$(title)" ] && break; sleep 0.5; done
  if [ -z "$(title)" ]; then
    echo "NOTE  Chrome didn't open the page: not checked"
  else
    sleep 2
    limit 10 osascript -e 'tell application "System Events" to set frontmost of process "Google Chrome" to true'; sleep 1
    chrome() { local got; for _ in 1 2 3 4 5; do got=$(title); [ "$got" = "$2" ] && break; sleep 0.4; done
      if [ "$got" = "$2" ]; then echo "PASS  $1: \"$got\""; else echo "FAIL  $1: got \"$got\", wanted \"$2\""; fails=$((fails + 1)); fi; }
    typist "I stayed becuase they dont mind "; chrome "Chrome text area" "<I stayed because they don't mind |>"
    screencapture -x "$OUT/chrome.png"
    typist "tomor"; sleep 0.6; screencapture -x "$OUT/chrome-strip.png"; key 18 "using control down"; chrome "Control-1 in Chrome" "<I stayed because they don't mind tomorrow|>"
    type_ " and a burst of quite ordinary words "; chrome "a burst arrives whole and in order" "<I stayed because they don't mind tomorrow and a burst of quite ordinary words |>"
    key 8 "using {control down, option down}"; sleep 0.8; typist "rocket"; sleep 0.4; key 125; screencapture -x "$OUT/chrome-tools.png"; key 36; sleep 0.6
    chrome "the tools panel in Chrome: Return picks and does not reach the page" "<I stayed because they don't mind tomorrow and a burst of quite ordinary words 🚀|>"
    typist " rocket"; key 8 "using {control down, option down}"; sleep 0.8; typist "xx"; key 53; key 53; sleep 0.5; typist " go"
    chrome "Escape closes it and typing goes on" "<I stayed because they don't mind tomorrow and a burst of quite ordinary words 🚀 rocket go|>"
    key 97; sleep 0.5; typist "we can recieve "; chrome "Chrome editable area" "<I stayed because they don't mind tomorrow and a burst of quite ordinary words 🚀 rocket go|we can receive >"
    key 51; chrome "Backspace there puts the word back" "<I stayed because they don't mind tomorrow and a burst of quite ordinary words 🚀 rocket go|we can recieve>"
  fi
  screencapture -x "$OUT/chrome2.png"
  pkill -f "user-data-dir=$OUT/chrome"
fi

echo TRACE; tail -60 /tmp/clackpad-trace.txt
say "Settings app, first run"
osascript -e 'tell application "System Events" to set frontmost of (first process whose name is "Letters") to true' || true
open -n build/Clackpad.app; sleep 4; screencapture -x "$OUT/settings.png"
pkill -f "Clackpad.app/Contents/MacOS/Clackpad$"

say "Remove"
build/Clackpad.app/Contents/MacOS/Clackpad --remove
[ -e "$HOME/Library/Input Methods/Clackpad Keyboard.app" ] && { echo "FAIL  still installed"; fails=$((fails + 1)); }
pkill Letters
echo "failures: $fails"
exit $((fails > 0))
