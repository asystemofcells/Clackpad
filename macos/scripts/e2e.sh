#!/bin/bash
# End to end on a real Mac session: installs build/Clackpad.app's input method the way the app does,
# chooses it as the input source, and types into another app's fields with synthetic key presses that go
# through the whole macOS text system. Needs a logged-in desktop and permission to send keys (CI has both).
set -uo pipefail
cd "$(dirname "$0")/.."
OUT="${OUT:-build/e2e}"; mkdir -p "$OUT"; OUT=$(cd "$OUT" && pwd)
fails=0
# Nothing here may hang: a command that takes too long is stopped.
limit() { perl -e 'alarm shift; exec @ARGV' "$@"; }

say() { echo "--- $*"; }
key() { limit 10 osascript -e "tell application \"System Events\" to key code $1 ${2:-}"; }
type_() { limit 20 osascript -e "tell application \"System Events\" to keystroke \"$1\""; }
state() { python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d[sys.argv[2]])' "$OUT/state.json" "$1"; }
n=0
tell() { n=$((n + 1)); echo "$n $1" > "$OUT/command.txt"; sleep 0.4; }
expect() { # name field wanted
  local got; for _ in 1 2 3 4 5 6 7 8 9 10; do got=$(state "$2"); [ "$got" = "$3" ] && break; sleep 0.2; done
  if [ "$got" = "$3" ]; then echo "PASS  $1: \"$got\""; else echo "FAIL  $1: got \"$got\", wanted \"$3\""; fails=$((fails + 1)); fi
}
picture() { screencapture -x -R180,120,700,640 "$OUT/$1.png" 2>/dev/null || true; }
fresh() { tell clear; tell "$1"; }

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
fresh web; sleep 0.5; type_ "I saw teh cat and they dont mind "; expect "text area in a web view" web "I saw the cat and they don't mind "
key 51; expect "Backspace there is an ordinary Backspace after a right word" web "I saw the cat and they don't mind"

if [ -d "/Applications/Google Chrome.app" ] && [ "${CHROME:-1}" = 1 ]; then
  say "Google Chrome"
  mkdir -p "$OUT/web"
  cat > "$OUT/web/index.html" <<'P'
<!doctype html><title>t</title><textarea id=t autofocus spellcheck=false style="width:600px;height:200px"></textarea>
<div id=e contenteditable style="width:600px;height:80px"></div>
<script>let last='';setInterval(()=>{const v=JSON.stringify({t:t.value,e:e.innerText});if(v!==last){last=v;fetch('/v?'+encodeURIComponent(v))}},100);onkeydown=e=>{if(e.key==='F6')document.getElementById('e').focus()}</script>
P
  (cd "$OUT/web" && exec python3 -u -m http.server 8765 --bind 127.0.0.1) > "$OUT/web.log" 2>&1 &
  web=$!
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" --user-data-dir="$OUT/chrome" --use-mock-keychain --no-first-run --no-default-browser-check --disable-search-engine-choice-screen --window-position=150,100 --window-size=900,600 "http://127.0.0.1:8765/index.html" > /dev/null 2>&1 &
  chrome() { python3 - "$OUT/web.log" "$1" <<'P'
import json,re,sys,urllib.parse
v=re.findall(r"GET /v\?(\S+) ", open(sys.argv[1]).read())
print(json.loads(urllib.parse.unquote(v[-1]))[sys.argv[2]].replace("\u00a0"," ") if v else "")
P
}
  for _ in $(seq 40); do grep -q "GET /v" "$OUT/web.log" && break; sleep 0.5; done
  if ! grep -q "GET /v" "$OUT/web.log"; then echo "NOTE  Chrome didn't open the page: not checked"; screencapture -x "$OUT/chrome.png"; pkill -f "user-data-dir=$OUT/chrome"; kill $web; else
  sleep 3
  limit 10 osascript -e 'tell application "System Events" to set frontmost of (first process whose name is "Google Chrome") to true'; sleep 1
  for c in I " " s a w " " t e h " " c a t s " " t h e y " " d o n t " " m i n d " "; do type_ "$c"; done; sleep 0.8
  got=$(chrome t); if [ "$got" = "I saw the cats they don't mind " ]; then echo "PASS  Chrome text area: \"$got\""; else echo "FAIL  Chrome text area: \"$got\""; fails=$((fails + 1)); fi
  screencapture -x "$OUT/chrome.png"
  key 97; sleep 0.3; for c in w e " " t e h " "; do type_ "$c"; done; sleep 0.6; key 51; sleep 0.5
  got=$(chrome e); if [ "$got" = "we teh" ]; then echo "PASS  Chrome editable area, corrected then put back: \"$got\""; else echo "FAIL  Chrome editable area: \"$got\""; fails=$((fails + 1)); fi
  pkill -f "user-data-dir=$OUT/chrome"; kill $web
  fi
fi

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
