# Settings help audit (the "help diet")

Request: *remove all the help texts; keep them only where the option is not self-explanatory (the glide
trail colour and length are obvious), for about 5% of the options, and only behind an (i) icon.*

This document is the inventory, the decision for each piece of help, and the guard that keeps it that
way. The guard is `SettingsHelpGuardTest`; the renders are `DeviceParitySettingsHelpDietRenderTest`.

## 1. Result in numbers

| | Before | After |
|---|---:|---:|
| Interactive options in Settings (toggles, pickers, sliders, editors, tile rows; counted at runtime via `OPTION_TAG`, free and Pro builds alike) | 173 | 173 |
| Help texts attached to an option or header (call-site count, see table A) | 176 | **7** |
| Other explanatory prose (captions, blurbs, empty-state how-tos, tooltips, other screens; table B) | about 40 strings (32 rows) | **0** (state lines stay, see below) |
| Help (i) icons on the page (estimated from call sites) | roughly 150, each expanding inline prose | **7** (+ 4 licence-notice (i) in About, which are legal text) |
| Always-visible grey/blue help lines (estimated from call sites) | roughly 60 | **0** |
| Kept help as a share of options | every toggle and most pickers had one | **4.05%** (7 / 173), limit 5% |

Per section after the diet (options / help (i)): setup 1/0, keys 40/2, appearance 41/1, trackpad 10/0,
gestures 10/0, typing 29/1, feedback 18/0, gifs 2/0, ai 9/1, privacy 2/2, advanced 10/0, about 1/0.

Headroom: one more help (i) (the Analytics consent entry being added in parallel) makes it 8 / 174 = 4.6%.
A ninth would cross 5%, so adding help beyond that means taking one away.

## 2. What is kept, and why (the only 7)

Each shows up as an (i) with a 48dp touch target and the content description "About <option>". Tapping it
opens a dialog with at most two short sentences. The text never sits on the page.

| (i) on | Text | Why it earns one |
|---|---|---|
| Keys & Layout > **Auto-reduce motion in Battery Saver** | Applies Reduce motion whenever Android's Battery Saver is on. Turn this off to keep full animations regardless. | An automatic rule that is ON by default and changes behaviour with no user action. |
| Keys & Layout > **Custom Grid** | Every letter must be placed exactly once, or the board falls back to Staggered. Space, Enter, Backspace and Shift are movable too; any you leave out go to their default spot. | A wrong guess silently reverts the whole layout. |
| Appearance > **Trackpad Row** | Hold and drag a tile to reorder it; drag it up into the tray to remove it. Up to 4 tiles fit on each side of the trackpad. | Editing is by drag gestures nothing on screen suggests, and the limit is silent. |
| Typing > **Learn my vernacular** | A word you type 3 times stops being autocorrected; nothing is learned in password fields, incognito tabs or private apps. Learned words are included in Settings backups. | The learning threshold and the privacy edges, including that backups carry what you typed. |
| AI > **Bring Your Own AI** | Off by default. Text goes only to your own endpoint, only when you tap an AI action, and your key stays on this device. | Remote-endpoint and API-key privacy. |
| Privacy > **Text recovery** | Keeps your last 5 deleted typed texts in memory only, hidden until tapped, and clears them when the keyboard restarts. Password and incognito fields are never captured. | Retention and privacy of typed-then-deleted text (the Recovery layer). |
| Privacy > **Per-app rules** | Never learn: nothing you type in that app is added to your vernacular. Incognito also blocks clipboard capture, AI context and voice dictation there. | Never-learn and incognito are different, and a wrong guess leaves something on. |

Considered and dropped (fixed with a better label instead of help): *Translate As You Type* (its options are
now "Each sentence · on-device" / "Each paragraph · on-device", so the privacy fact is in the label),
*Clipboard* (renamed "Clipboard history"; its "Off" tile kept everything, so it is now "Keep until cleared"),
*Click Buttons* ("Mouse clicks (needs Shizuku)"), *Light shows* ("Light mode"), *Microslop mode*
("Microsoft → Microslop"). The user's other examples (Trackpad Row vs Tools-nav dedupe, Analytics consent)
do not exist as a Settings option in this tree (no dedupe rule is exposed), or are being added by another
branch; the guard's `KEPT_HELP` map is the one place to add them.

## 3. The (i) pattern

One helper, `SettingsActivity.infoIcon(about, text, d)`, used by the 3-argument `sectionHeader`, by `boolCar(info = ...)`
and by `carSelect(info = ...)` (which hangs it off the picker's title row). It is a 48dp target, tagged
`INFO_TAG`, described "About <option>", and opens an `AlertDialog`. The old inline-expanding (i) in headers,
toggles, sliders, `hintRow`, `carSelect.hintMore` is gone, and so is `hintRow` itself. `stepLink`'s licence notice
uses the same helper with `INFO_LEGAL_TAG` (legal text, outside the 5% budget). `sliderRow` / `floatSlider` /
`intSlider` no longer take a hint at all.

On a toggle row the (i) follows the label so every On/Off pill stays flush right; on a header it sits at the end of the title row.

## 4. Search

`SEARCH_INDEX` holds titles, section anchors and a bag of synonyms only, never help prose, so nothing in it
had to change for the diet and no help text is surfaced as a result. To keep removed-help concepts findable I
added synonyms: "battery saver power saving" on Reduce motion, and new entries for Keyboard layout (qwerty qwertz
azerty dvorak colemak), Grid geometry and custom grid, Floating keyboard, Clipboard history, Text recovery and
Per-app privacy rules (the Privacy section had no entries). The flash-to-header lookup after a search jump is now
a recursive find, because titled pickers nest their header one level deeper than the old two-level walk reached.

## 5. Guard (SettingsHelpGuardTest)

Builds all 12 sections for a free and a Pro user, and fails if:

- any non-input `TextView` reads as an explanatory paragraph (9+ words, sentence punctuation, or a 3+-word sentence ending in a full stop) outside `ALLOWED_PROSE` (licence attributions, state lines, purchase disclosure, one brand caption);
- the help (i) set differs from `KEPT_HELP` (per section, exact), or the licence (i) set differs from `LEGAL_NOTICES`;
- an (i) is under 48dp, has no "About ..." description, is not clickable, or its dialog is over two sentences / 230 characters;
- help (i) exceed 5% of `OPTION_TAG` rows.

It also pins the heuristic to twelve of the removed strings so it cannot quietly go blind.

## 6. Table A: help attached to an option or header (176)

Source: call sites in `SettingsActivity.kt` at the base commit (`64d3438`). "Help text (old)" is truncated; a `// more:` is the
second paragraph that sat behind a (i). Where an option's label was ambiguous without its help the label was renamed
(see section 2) rather than keeping the help.

| Section | Option / control | Kind | Help text (old) | Decision | Why |
|---|---|---|---|---|---|
| Get Set up | Quick theme | sectionHeader | Each theme sets colours, keycap shape, frets and rows together in one tap. Appearance and Keys & Layout let you fine-tune from there. | Remove | Header names the control group; the control is self-evident. |
| Keys & Layout | Row Spacing | intSlider | Space between the key rows (this style has no fret bars) | Remove | Slider name + value readout say it. |
| Keys & Layout | Reduce motion | boolCar | Stops board-lighting glow/shimmer, the trackball's colour cycle, the spacebar-adjacent CAPS/battery underglow pulse, the glide-typing trail, and the chin's rotating ti... | Remove | Name says it; the OS-setting overlap is not a decision the user must make. The auto Battery Saver rule keeps its (i). |
| Keys & Layout | Auto-reduce motion in Battery Saver | boolCar | When Android's Battery Saver is on, automatically apply the same reduced-motion effect as above — no need to find and flip it yourself. Turn this off to keep full anim... | KEEP behind (i) | The only help on the page that explains an automatic rule (it is ON by default and changes behaviour without being touched). 2 sentences. |
| Keys & Layout | Keyboard Layout | carSelect | QWERTZ (German) swaps Y and Z; AZERTY (French) uses the A-Z-E-R-T-Y row; Dvorak and Colemak are alternate layouts built for typing speed. On this keyboard's compact gr... | Remove | Layout names are the explanation (QWERTY, QWERTZ...). |
| Keys & Layout | Grid Geometry | carSelect | Staggered is the classic offset-row typewriter grid. Ortholinear lines the same letters up in straight, unstaggered columns (Planck-style). Custom Grid uses your own r... | Remove | Staggered / Ortholinear / Custom Grid are self-describing; the Custom Grid consequence lives on the Custom Grid (i). |
| Keys & Layout | Custom Grid | sectionHeader | This is the whole keyboard: the 26 letters AND Space, Enter, Backspace, Shift and the punctuation keys are keys you can move. Tap a key, then tap another cell to swap ... | KEEP behind (i) | A wrong guess has a visible consequence: an unplaced letter silently sends the whole board back to Staggered. |
| Keys & Layout | Uppercase keycaps | boolCar | Print letters in CAPITALS on the keys. Turn off for lowercase that shifts up only with Shift or Caps-Lock. | Remove | On/Off of an obviously named thing. |
| Keys & Layout | Action / Enter Key | carSelect | What the bottom-right key does and shows. Auto matches the field (a magnifier in search boxes, Send in chats, ⏎ in notes). Or force it to always Search, Go, Send, or R... | Remove | Options are named by what the key does (Auto, Search, Go, Send, Return). |
| Keys & Layout | Rail Edges | carSelect | When the side rails are on: keep the curved case shoulders, or square them off for a flat-edged look. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Keys & Layout | Alt Symbol Gesture (picker) | carSelect | How to type an alt symbol without the alt key. // more: Long Press is the default; Double-tap or Swipe frees long-press back up for a quick CAPS tap instead. Double-ta... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Keys & Layout | Long-press hold (ms) | intSlider | How long to hold a key before it fires its alt symbol instead of its letter. Raise this if ordinary taps sometimes misfire as long-presses. | Remove | Slider name + value readout say it. |
| Keys & Layout | Double-tap window (ms) | intSlider | Max gap between two taps to count as a double-tap. | Remove | Slider name + value readout say it. |
| Keys & Layout | Landscape Layout (picker) | carSelect | How the landscape trackpad and strip are arranged. // more: Centre Console groups the trackpad, strip and clicks in the middle. Linear lays everything in one row. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Keys & Layout | Console width | floatSlider | Narrower console gives the two key halves more room; wider gives the trackpad more. Rotate to landscape to feel it. | Remove | Slider name + value readout say it. |
| Keys & Layout | One-handed (picker) | carSelect | Which side one-handed mode shrinks the keyboard to. // more: Turn it on from the keyboard's one-handed icon; the rail shifts keys toward your thumb. Tap to cycle 2×/3×... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Keys & Layout | Floating keyboard | boolCar | Shows a small draggable keyboard window instead of the docked one — drag its top bar to move it, tap the chevron to dock it again. " + "Unavailable while TalkBack or t... | Remove | Label is exact; the TalkBack caveat is a rare edge. |
| Keys & Layout | Floating keyboard (picker) | carSelect | Large matches the normal docked key size. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Keys & Layout | Modifier Labels (picker) | carSelect | Plain text labels, or Mac control/option glyphs. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Keys & Layout | Ctrl Key Combos | sectionHeader | Pick which letter runs each command while ctrl is engaged. The mapped keys light up on the keyboard whenever ctrl is held, so the shortcuts are always visible. | Remove | The row of command + letter fields is the explanation. |
| Keys & Layout | Ctrl+Shift Shortcuts | sectionHeader | A second, independent tier above the plain Ctrl combos: pick a letter for each command and it only fires with BOTH ctrl and shift engaged, leaving that same letter's p... | Remove | Same editor, same reading; a blank field plainly means none. |
| Keys & Layout > Custom Grid | note | hintRow | Advanced: define your own key grid as JSON. // more: A JSON array of row strings — uppercase A-Z for a letter, space for a blank. All 26 letters must appear exactly on... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Appearance | Reduce motion | boolCar | Suppresses every decorative animation at once — spacebar glow/pulse/fire, mic pulse, chin marquee/breathing, board lighting, ctrl/caps pulses, glyph shimmer — while ty... | Remove | Name says it; the OS-setting overlap is not a decision the user must make. The auto Battery Saver rule keeps its (i). |
| Appearance | Keycap Shape | sectionHeader | Letter keys only: the cap silhouette and bevel. Watch it live below. | Remove | Header names the control group; the control is self-evident. |
| Appearance | Keycap size | floatSlider | How large each candy/jelly cap sits within its key. | Remove | Slider name + value readout say it. |
| Appearance | Keycap Legend | carSelect | What's printed on the letter keys. Blank removes the glyph entirely. Braille swaps it for the matching braille cell. Stealth keeps the letter but low-contrast, barely ... | Remove | Printed / Blank / Braille / Stealth are self-describing. |
| Appearance | Space Bar Animation | carSelect | An animated artisan look for the space bar cap. Glow/Pulse/Fire run continuously; Burst and Scene play a one-off animation each time you press space. | Remove | Option names are the explanation. |
| Appearance | Keys & Case Colour (picker) | carSelect | Themes the whole keyboard's case and key colours. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Horizontal Swipe | carSelect | What a sideways swipe across the keys does. Glide-type spells whole words (with the trail); Wipe-to-delete erases as you drag. They can't both be on. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Glide Trail (picker) | carSelect | Colour of the swipe/glide trail. // more: Tap the eyedropper for any colour. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Fret Colour (picker) | carSelect | The fret bars keep their own colour, not the keys'. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Quick-pull Reveal (picker) | carSelect | What a toolbar pull-down looks like. // more: Fog and Material tint the keys in your key colour; Glow is always white; Smoke is a dark haze instead. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Colour-Blind Preview | sectionHeader | Simulates the preview above under a form of colour blindness — a design aid for checking your theme, not a setting for daily typing (the real keyboard is never affected). | Remove | Option names (Deuteranopia...) say it; it only previews. |
| Appearance | Colour-Blind Preview (picker) | carSelect | Preview the keyboard under common colour-blindness types. // more: Deuteranopia and Protanopia (red-green) are the most common forms; Tritanopia (blue-yellow) is rarer. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Glyph effect | carSelect | A finish on the printed letters: Glow halo, two-tone Gradient, moving Shimmer, or a slow rainbow Colour-Shift (uses the glow colour). | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Ambient-light brightness | boolCar | Auto-adjusts glyph brightness from the light sensor: softer in the dark, brighter in daylight. | Remove | On/Off of an obviously named thing. |
| Appearance | Icons glow on tap | boolCar | Function-row icons stay dull and glow white when tapped or active, instead of turning violet. | Remove | On/Off of an obviously named thing. |
| Appearance | Board Lighting | sectionHeader | QMK/Planck-style whole-board lighting, separate from the glyph finishes above. | Remove | Header names the control group; the control is self-evident. |
| Appearance | Board Lighting (picker) | carSelect | Animated lighting effect across the whole board. // more: Breathing slowly pulses the whole board's brightness. Splash rings out from every key you press. Gradient was... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Board Lighting (picker) | carSelect | Tint colour for the board lighting effect above. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Tint modifier keys | boolCar | Function/modifier keys (shift, ctrl, backspace, enter, etc.) get a subtle brightness lift so they read as a distinct group from the letter keys. | Remove | On/Off of an obviously named thing. |
| Appearance | Trackpad Row | sectionHeader | Tap Edit to rearrange this row: drag a tile to move it, drag it up into the tray to remove it, or drag a tray tile down to add it. The trackpad stays centred, with up ... | KEEP behind (i) | Editing is by hold-and-drag and drag-to-tray, which nothing on screen suggests; the 4-per-side limit is silent. |
| Appearance | Alt Symbol Glyphs (picker) | carSelect | Colour of the small alt symbols in keycap corners. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Alt glyph effect | carSelect | The same finishes, applied to the alt corner symbols. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Glow / Accent Colour (picker) | carSelect | Secondary colour for suggestions, the orb and glows. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | App Profiles | sectionHeader | Give specific apps their own accent colour — recognised the same way code-aware mode already recognises IDE/terminal apps (by package name). | Remove | Header names the control group; the control is self-evident. |
| Appearance | note | hintRow | Tap a tile's dot to recolour it, ✕ to remove. // more: The first matching app's colour overrides Glow / Accent Colour above while that app is focused. The Settings pre... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Appearance | Suggestion row | boolCar | Off removes the word/emoji strip entirely; the keyboard gets shorter. Emoji and symbols stay reachable from the tools panel and the emoji key. | Remove | On/Off of an obviously named thing. |
| Appearance | Suggestion size | floatSlider | Scales the magnified word/emoji strip. | Remove | Slider name + value readout say it. |
| Appearance | Suggestion magnification | floatSlider | 0 keeps every suggestion the same size with a flat fade; higher values enlarge the centred word and curve the fade with it. Native keyboard only for now. | Remove | Slider name + value readout say it. |
| Appearance | Show CAPS indicator | boolCar | A soft-plastic LED tab under the spacebar that glows when caps-lock is on. | Remove | On/Off of an obviously named thing. |
| Appearance | Light shows | carSelect | Battery keeps the light on as a lamp: green when healthy, amber when middling, red when low; it pulses while charging. | Remove | Renamed "Light mode". |
| Appearance | Healthy colour | carSelect | Shown at or above the healthy threshold. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Healthy at or above | intSlider | Battery % from which the light glows the healthy colour. | Remove | Slider name + value readout say it. |
| Appearance | Middling colour | carSelect | Shown between the low and healthy thresholds. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Low colour | carSelect | Shown at or below the low threshold. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Low at or below | intSlider | Battery % from which the light glows the low colour; it pulses while charging. | Remove | Slider name + value readout say it. |
| Appearance | CAPS-lock Light (picker) | carSelect | Colour the CAPS light glows. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Chin discovery tips | boolCar | Occasional rotating tips flashed over the chin label (e.g. "Swipe the spacebar for , / ."). Turn off to keep the chin showing just its label, undisturbed. Only applies... | Remove | On/Off of an obviously named thing. |
| Appearance | Chin skin | carSelect | Match board keeps the chin the same colour as the rest of the keyboard; every other option gives it its own material or colour. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Appearance | Chin Display | carSelect | Swap the engraved chin for a live dot-matrix display: Text holds it steady, Marquee scrolls it, Clock shows the time, Word spells out what you type, Meter reacts to yo... | Remove | Option names (Text, Marquee, Clock, Word, Meter, EQ) are self-describing. |
| Appearance | Chin Decoration | sectionHeader | Tap an emoji to drop it on the chin, then arrange it right in the preview below: drag to move, drag the violet corner handle to resize & rotate, tap × to remove. | Remove | Header names the control group; the control is self-evident. |
| Typing > What Clackpad learned | note | hintRow | Learned words are included in Settings backups. // more: Clear them, or use "Export vernacular only" below with it unticked, before sharing a config file. | Moved into (i) | Its consequence (backups carry learned words) now lives in the "Learn my vernacular" (i). |
| Typing > What Clackpad learned | Paused in these apps | sectionHeader | Vernacular learning is off in these apps (spacebar pull-up, or a per-app toggle in the tools panel). Nothing new is learned there; already-learned words keep suggesting. | Remove | Header names the control group; the control is self-evident. |
| Typing > What Clackpad learned | Learned phrasing | sectionHeader | Two-word constructions you type enough that they lead suggestions and survive proofreading. | Remove | Header names the control group; the control is self-evident. |
| Typing > What Clackpad learned | Vernacular backup | sectionHeader | Separate from the full Settings export above: just your learned words, phrasing and paused apps. Importing here MERGES into what's already on this device (keeping the ... | Remove | Buttons are named "Export vernacular only" / "Import & merge vernacular". |
| Typing > Never Correct list | note | hintRow | How words land in your Never-Correct list. // more: Added manually, or automatically every time you revert an autocorrect fix back to your own spelling. The count is h... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Trackpad | Cursor Control (picker) | carSelect | What drives the on-screen text cursor. // more: Pad/Orb track your finger; Joystick is an analog stick: deflect to steer the caret, faster the further you push. "Off" ... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Trackpad | Discreet holo trackpad | boolCar | Fades the optical pad into the case — just faint grid lines and a barely-there rim, instead of the solid dark pad. Matches holo's background-free keys better. Doesn't ... | Remove | On/Off of an obviously named thing. |
| Trackpad | Precision Bloom (picker) | carSelect | What happens on the keyboard when the cursor engages. // more: Bloom a dot grid across the whole keyboard, or enlarge the pad with gridlines and keep the bloom inside it. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Trackpad | Space above the row | intSlider | Adds room between the suggestion strip and the trackpad row. | Remove | Slider name + value readout say it. |
| Trackpad | Space below the row | intSlider | Adds room between the trackpad row and the top key row. | Remove | Slider name + value readout say it. |
| Trackpad | Click Buttons (picker) | carSelect | What the landscape trackpad's click buttons do. // more: They only send real mouse clicks while Shizuku runs — without it, pick Copy/Paste instead so they still do som... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Trackpad | Sensitivity | floatSlider | if (isJoy) "How fast the caret travels at full stick deflection." else "How far the text cursor travels per drag. Higher = faster, less finger movement. | Remove | Slider name + value readout say it. |
| Trackpad | Acceleration | floatSlider | Extra speed-up for fast flicks. 0 = linear (every drag scales the same); higher ramps quick swipes further while keeping slow nudges precise. | Remove | Slider name + value readout say it. |
| Trackpad | Select gestures | boolCar | Double-tap-then-drag selects text (like click-and-drag). Double-tap selects the word; triple-tap acts like a right-click / long-press. | Remove | On/Off of an obviously named thing. |
| Trackpad | Lively trackball colour | boolCar | Continuously cycles the trackball hue instead of a static colour. | Remove | On/Off of an obviously named thing. |
| Trackpad | Trackpad shape | carSelect | Soft rounded corners, or a boxier, more square-cornered pad like the older look. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Trackpad | $noun Colour & Bezel | sectionHeader | Swipe LEFT/RIGHT to change the ${if (isOrb) "ball" else "pad"} colour, UP/DOWN to change the bezel. The centred one is your pick. | Remove | Header names the control group; the control is self-evident. |
| Gestures | note | hintRow | Multi-finger gestures work anywhere on the keys. // more: Turn one on, then tap its pill to pick what it does; Volume and Word jump respond continuously as you swipe, ... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Gestures | note | hintRow | Swipe the function row to narrow the keyboard one-handed. // more: Left-to-right narrows for right-hand reach, right-to-left for left-hand. Portrait only. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | Auto-capitalize sentences | boolCar | Capitalizes the first letter and letters after . ! ? | Remove | On/Off of an obviously named thing. |
| Typing | Double-space inserts period | boolCar | Tap space twice to end a sentence with “. ”. | Remove | On/Off of an obviously named thing. |
| Typing | Auto-replace spelling mistakes | boolCar | Corrects typos on space. The suggestion strip always shows both your typed word and the fix side by side afterward — tap either one (or just keep typing) to settle it.... | Remove | On/Off of an obviously named thing. |
| Typing | Fix acronyms & names | boolCar | Recognizes ~1,100 common acronyms, brands, places and first names you type in lowercase (or with just the first letter capitalized) and cases them properly — "usa"→"US... | Remove | On/Off of an obviously named thing. |
| Typing | Microslop mode | boolCar | "Microsoft" autocorrects to "Microslop", in any casing. A joke correction, not a typo fix — you can opt out here, and it's also offered during onboarding. | Remove | Renamed "Microsoft → Microslop" so the effect is the label. |
| Typing | Auto-close brackets | boolCar | Typing ( [ { drops in the matching closer; typing the closer when it's next steps over it. Backspacing an empty pair removes both at once. | Remove | On/Off of an obviously named thing. |
| Typing | Continue lists | boolCar | Enter inside a bullet/numbered list adds the next marker; an empty marker ends it. | Remove | On/Off of an obviously named thing. |
| Typing | Auto-indent | boolCar | Enter carries over the current line's leading whitespace, plus one extra level (2 spaces) if that line ends with an opening bracket ({, [, or (). Bracket/quote skip-ov... | Remove | On/Off of an obviously named thing. |
| Typing | Smart paste cleanup | boolCar | Auto-cleans pasted text: trims stray whitespace, turns smart quotes/dashes into plain ASCII, and strips tracking parameters (utm_*, fbclid, gclid…) from any URL. Appli... | Remove | On/Off of an obviously named thing. |
| Typing | Inline calculator | boolCar | Type a math expression or unit conversion ending in "=" — e.g. "24*7=" or "10km to mi=" — and it auto-replaces with the answer. Fully offline. Supports + − × ÷ and par... | Remove | On/Off of an obviously named thing. |
| Typing | note | hintRow | The spacebar pulls in 4 directions for quick actions. // more: RIGHT for a comma, LEFT for a period, DOWN to toggle the second suggestion language, UP to pause your ve... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | Correction strength | carSelect | Gentle fixes only known typos (teh becomes the) and missing apostrophes (dont becomes don\u2019t). Balanced adds confident fixes for slipped, swapped, doubled or dropp... | Remove | Gentle / Balanced / Aggressive is a universally understood scale. |
| Typing | Spoken Feedback | sectionHeader | On-device text-to-speech, nothing leaves your phone. This speaks what you're TYPING — the opposite direction of the Voice tab's dictation. | Remove | Header names the control group; the control is self-evident. |
| Typing | Spoken Feedback (picker) | carSelect | What voice typing echoes back as you speak. // more: Character speaks every letter, digit, punctuation mark and symbol as you type it. Word speaks each word once you f... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Typing | note | hintRow | Every key has a proper name for TalkBack. // more: Shift, Ctrl, Alt, Backspace, Enter and Space too — always the real character, even under braille or blank legend sty... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | Smart action chips | boolCar | When recent text looks like a phone number, email, date or street address, the suggestion row temporarily offers a one-tap action (Call, Email, Calendar, Maps) plus Co... | Remove | On/Off of an obviously named thing. |
| Typing | Extra Dictionaries | sectionHeader | Add specialist words to suggestions and spell-check. On-device only. | Remove | Header names the control group; the control is self-evident. |
| Typing | Tech & coding terms | boolCar | api, async, kotlin, webhook, endpoint… | Remove | On/Off of an obviously named thing. |
| Typing | Internet slang | boolCar | lol, tbh, lowkey, ngl, vibe… | Remove | On/Off of an obviously named thing. |
| Typing | Common names | boolCar | Stops everyday first names being autocorrected. | Remove | On/Off of an obviously named thing. |
| Typing | note | hintRow | Type a word 3 times and autocorrect stops fixing it. // more: Everything stays on this device — nothing is learned in password fields, incognito tabs, or apps you've m... | Moved into (i) | Threshold + privacy now live in the "Learn my vernacular" (i). |
| Typing | note | hintRow | The lexicon is kept per language and per app. // more: What you type most in an app leads its suggestions there. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | Learn my vernacular | boolCar | Off pauses learning everywhere; words already learned keep working. Tap a learned word below to forget it. | KEEP behind (i) | The learning threshold (3 times), what is never learned, and that backups include learned words are privacy semantics a user cannot guess. |
| Typing | Learn my phrasing | boolCar | Also learns two-word constructions you actually use — not grammar (no keyboard can model that), just the pairs you type enough that they lead your suggestions and surv... | Remove | On/Off of an obviously named thing. |
| Typing | Etched spacebar glyphs | boolCar | Pulling the spacebar already slides the cap aside to reveal each direction's glyph. " + "Turn this on to ALSO etch the language pair (EN\u00b7HI) and vernacular \u2731... | Remove | On/Off of an obviously named thing. |
| Typing | Personal Dictionary | sectionHeader | Your own words, one per line. They appear in suggestions and are never auto-corrected. On-device only. | Remove | Header names the control group; the control is self-evident. |
| Typing | Never Correct | sectionHeader | Words autocorrect must leave exactly as typed (they will not be suggested). Type a word and hit space to add it — tap the × on any chip to remove it. Words you revert ... | Remove | Header names the control group; the control is self-evident. |
| Typing | Local proofreading | boolCar | Offers a "Fix typos" chip at the right end of the suggestion strip, but only while the text you just typed has a repeated word, a doubled space, a stray space before p... | Remove | On/Off of an obviously named thing. |
| Typing | Adaptive touch calibration | boolCar | Learns small per-key tap-accuracy adjustments over time so borderline taps land on the key you meant. Bounded to a few pixels and never moves the visible keys. Calibra... | Remove | On/Off of an obviously named thing. |
| Typing | Second Language | sectionHeader | For code-mixed typing (Hinglish, Spanglish, Konglish, etc.) — pick the language you switch into mid-sentence. Suggestions interleave it with English, and autocorrect w... | Remove | Header names the control group; the control is self-evident. |
| Typing | note | hintRow | Everything behind the ⋯ tools panel button. // more: Voice, Stickers, Sign, Clipboard, GIFs, Symbols, AI, Transform and Macros. Voice needs microphone access, used onl... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | note | hintRow | Macros: Record, type your sequence, then Stop to save. // more: Close this panel first, then type or paste your sequence, reopen it, and tap Stop to name and save. Tap... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | Voice Input | carSelect | Tap to talk: tap the mic once to start, tap again to stop. Press & hold: hold the mic down to talk, like a walkie-talkie — let go to stop. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Typing | Tools Panel Nav (picker) | carSelect | How the tools panel's bottom bar labels its tabs. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Typing | Tools Panel Nav (picker) | carSelect | How the tools panel's tabs are arranged. // more: Horizontal Fixed: one row along the bottom with Done at the right — pick exactly 7 tabs below. Horizontal Scroll: eve... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Typing | note | hintRow | One per line: shortcut=expansion. Type it, then space. // more: Stored on-device only. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | note | hintRow | Variables: {date}, {time}, {clipboard}, {cursor}. // more: {date} and {time} insert the current date/time; {clipboard} inserts your most recent clipboard item. Add {cu... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Typing | note | hintRow | Code Mode auto-enables in IDE and terminal apps. // more: A code-symbol strip plus long-press variants — hold F for false, T for true, N for null. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Feedback | Key press popup | boolCar | Shows a floating bubble above each key when tapped. | Remove | On/Off of an obviously named thing. |
| Feedback | Haptics intensity | intSlider | Master strength · 0 = off · 10 = maximum. Scales every per-action buzz below. | Remove | Slider name + value readout say it. |
| Feedback | Haptic effect | sectionHeader | The FEEL of the buzz, not just its strength: each tile's waveform traces that effect's actual pulse shape. Auto is a plain graded pulse. Tap a tile to feel it right away. | Remove | Header names the control group; the control is self-evident. |
| Feedback | note | hintRow | Not every phone tells styles apart — tap Test to feel it. // more: Some motors map several styles to the same buzz. If a style feels wrong, copy the device report and ... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Feedback | Per-Action Haptics | sectionHeader | Tune each action's strength AND feel. 0 = silent; the master slider scales them all. "Follow" uses the global effect above; the chips play a preview as you pick. The t... | Remove | Header names the control group; the control is self-evident. |
| Feedback | Trackpad | intSlider | Engage tick only. Set to 0 for no trackpad vibration at all. | Remove | Slider name + value readout say it. |
| Feedback | Vibrate on autocorrect | boolCar | A small nudge whenever a word is auto-corrected on space. | Remove | On/Off of an obviously named thing. |
| Feedback | Custom Haptic (Workbench) | sectionHeader | Design an effect in the Haptics + Audio Workbench, export the waveform as JSON (name, timings, amplitudes), and import it here; pick "Custom" on any action above to us... | Remove | Header names the control group; the control is self-evident. |
| Feedback | Key Click Sound | sectionHeader | Tap a tile to choose; tap the play button to preview. Tap Custom (paperclip) to load your own short clip (under 500 KB), copied on-device. | Remove | Header names the control group; the control is self-evident. |
| GIFs and Stickers | note | hintRow | Your own GIF/sticker collection, kept on this device. // more: No search, no network, no third party. Add them from your gallery, then tap them on the keyboard's GIFs ... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| GIFs and Stickers | note | hintRow | Off by default: add a free Tenor key to search GIFs online. // more: Results are tagged "Online" so it's always clear which is which. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| GIFs and Stickers | Search GIFs online | boolCar | Requires a Tenor API key above. Nothing is sent anywhere until you switch this on. | Remove | On/Off of an obviously named thing. |
| AI | AI next-word predictions | boolCar | Augments suggestions with on-device AI when supported; falls back to the dictionary otherwise. | Remove | On/Off of an obviously named thing. |
| AI | Smart sentence complete | boolCar | Shows a “Complete” chip at the end of a sentence. | Remove | On/Off of an obviously named thing. |
| AI | note | hintRow | Three ways to power AI tools, all on-device by default. // more: Built-in Gemini Nano, your own API key, or a downloadable on-device model. On-device options never sen... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| AI | Inline Translation | sectionHeader | A Translate action in the AI tab detects the language of your recent text (or a BYO/local model if configured) and translates it to the language below — the same actio... | Remove | Language tiles + the Translate card say it. |
| AI | note | hintRow | The on-device translator downloads a model per language pair. // more: Used when BYO-AI and a local model are both off. Long-press a language above to download or dele... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| AI | Translate As You Type | sectionHeader | Instead of reaching for the Translate action, let Clackpad translate what you have just written the moment you finish it — type in your own language and watch each sen... | Remove | Options renamed "Each sentence · on-device" / "Each paragraph · on-device": the privacy fact is in the label. |
| AI | Translate As You Type (picker) | carSelect | How auto-translate times itself to your typing. // more: Each sentence swaps the text as soon as you finish one, which keeps you close to what you meant but gives the ... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| AI | Nooz Models | sectionHeader | Nooz (a companion app from the same maker) maintains a curated, live-checked list of on-device AI models that are actually free and actually downloadable. Cards here a... | Remove | Header names the control group; the control is self-evident. |
| AI | note | hintRow | A bundled, offline snapshot of Nooz's model catalogue. // more: github.com/mbaliga/nooz, ai-catalogue/models.json — nothing here is fetched over the network; the list ... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| AI | Bring Your Own AI | sectionHeader | Off by default. Enter your own OpenAI-compatible endpoint and key to power Rewrite and Complete on any device. Text is sent only to your endpoint, only when you tap an... | KEEP behind (i) | Remote-endpoint privacy: where text goes, when, and that the key stays on the device. |
| AI | Use my own AI endpoint | boolCar | Routes AI Rewrite & Complete to your endpoint instead of on-device. | Remove | On/Off of an obviously named thing. |
| AI | note | hintRow | Model ready (${sizeMb} MB, $runtimeLabel) — fully on-device. // more: No network at all once downloaded. Turn it on to power Rewrite & Complete locally. | Merged into status | Folded into the existing "Status: ready (N MB, runtime)" line. |
| AI | note | hintRow | Download a local LLM to run AI entirely on-device. // more: A MediaPipe .task bundle (e.g. Gemma) or llama.cpp .gguf file — see One-Click Models above for a curated li... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| AI | Use my downloaded model | boolCar | Routes AI Rewrite & Complete to the on-device model. (A configured BYO endpoint takes priority.) | Remove | On/Off of an obviously named thing. |
| buildNoozModelsSection | note | hintRow | Nooz isn't installed — install it to see this list. | Keep as status | State (Nooz missing); shortened to "Nooz isn't installed." |
| buildNoozModelsSection | note | hintRow | No free models listed right now — check back later. | Keep as status | Empty state. |
| Privacy | note | hintRow | Set per-app rules: never-learn, or full incognito. // more: Never learn from what you type there, or force full incognito (no clipboard capture, no AI context, no voic... | Moved into (i) | Never-learn vs incognito now lives in the "Per-app rules" (i). |
| Privacy | Clipboard | carSelect | Clipboard history auto-deletes items older than this ("Off" keeps them until you clear them). Card numbers and other sensitive-looking pastes are masked until you tap ... | Remove | Renamed "Clipboard history"; its "Off" tile was the trap (it kept everything), so it is now "Keep until cleared". Fixed by naming, not help. |
| Privacy | Text recovery | carSelect | Keeps a short, in-memory copy of text you typed and then deleted, so you can restore it from the Recovery tab. Only holds what you typed here — never pasted or autofil... | KEEP behind (i) | Retention and privacy of typed-then-deleted text (memory only, 5 entries, wiped on restart, never password/incognito). |
| Privacy | note | hintRow | Checks for known password-manager apps to suggest privacy rules. // more: Not banking apps — too many to keep current. Asks before adding any rule for an app it finds ... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Privacy > Network activity | note | hintRow | Clackpad only calls the network for BYO-AI or model downloads. // more: When you turn on Bring Your Own AI, paste a model URL, or download an on-device model (handwrit... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Privacy > Network activity | note | hintRow | This log only exists in debug builds — empty here is expected. | Keep as status | Release builds do not record the log; shortened to "Not recorded in release builds." |
| Privacy > Network activity | note | hintRow | My GIFs only shows GIFs already on this device: the ones you've imported and the starter set bundled with the app. // more: There's no GIF search or network call, so n... | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Advanced | Keep keyboard open | boolCar | Re-shows the keyboard if the system hides it for an incidental moment (like a brief focus blip) instead of letting it disappear. Only your own collapse (the trackpad r... | Remove | On/Off of an obviously named thing. |
| Advanced | Collapse keyboard preview | boolCar | Hides the live keyboard preview docked at the bottom of every screen, for when it's in the way. The chevron next to “LIVE PREVIEW” does the same thing. | Remove | On/Off of an obviously named thing. |
| Advanced | Auto-hide preview while scrolling | boolCar | Tucks the preview away the moment you scroll this list, and brings it back a beat after you stop — so it's never in the way while you're actually scrolling past it. | Remove | On/Off of an obviously named thing. |
| Advanced | Show live preview | boolCar | Turns the docked keyboard preview off entirely — not just collapsed, gone, along with the screen space and the extra WebView it costs. Restarts Clackpad Config to apply. | Remove | On/Off of an obviously named thing. |
| Advanced | Wordbook Review | sectionHeader | Words you look up in the Dictionary join your Wordbook and come back as flashcards, scheduled by FSRS-6 — the same spaced-repetition algorithm serious vocabulary learn... | Remove | Section is named for what it is; the algorithm is not a choice. |
| Advanced | New words per day | carSelect | How many words you've never reviewed before Review will introduce in a day. Every new word becomes a review you owe on every following day, so a small daily number is ... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Advanced | Reviews per day | carSelect | A ceiling on cards already due, so a week away doesn't greet you with a wall of hundreds. Anything over the limit simply waits for tomorrow — nothing is skipped or lost. | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Advanced | Dictionary landing effect | carSelect | The ambient word field behind the Dictionary app's landing screen. "Matrix" and "Matrix (green)" are vertical falling-word columns in the app's violet accent or the cl... | Remove | Option tiles are labelled; the picked name shows under the bar. |
| Advanced | note | hintRow | Saves all settings as a .json, or loads one back. // more: You can also open a saved Clackpad config from Files. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Advanced | Version History | sectionHeader | Clackpad checkpoints your settings each time you open Config, keeping the last 2 prior versions (3 total including now). Restoring replaces ALL current settings. | Remove | The restore rows name the time; Restore asks for confirmation. |
| Advanced | note | hintRow | No prior versions yet. // more: Checkpoints appear here the next time you open Config after changing something. | Keep as status | Empty state; one line, the (i) is removed. |
| Advanced | note | hintRow | A typing-survival game where the keyboard is the controller. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Advanced | Native keyboard | boolCar | On: the native Kotlin engine (default) — a keyboard drawn by Android itself, with " + "no web view anywhere in the loop. Off: the legacy WebView engine, kept for one "... | Remove | On/Off of an obviously named thing. |
| Advanced | note | hintRow | Timed on this device only — nothing is ever sent. // more: Reset clears it. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Advanced | Use simple keyboard | boolCar | Skip the full keyboard and always use the plain recovery keyboard. For troubleshooting. " + "Wins over the native keyboard above. | Remove | On/Off of an obviously named thing. |
| Advanced | note | hintRow | Every crash Clackpad recorded on this device. // more: Email one or all of them — nothing is ever sent without you tapping Email. | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |
| Advanced | DEBUG: break landscape keyboard | boolCar | Debug builds only. Forces the landscape keyboard build to throw, so the crash guards and the recovery keyboard can be exercised for real. | Remove | On/Off of an obviously named thing. |
| Advanced > Clackpad Pro | note | hintRow | Clackpad is free forever — Pro is a one-time optional unlock. // more: Every key, gesture, the trackpad and glide typing stay free. Pro supports development. | Keep as status | Purchase disclosure (commerce), shown once as a single line; the (i) paragraph is removed. |
| Advanced > Clackpad Pro | note | hintRow | This build doesn't include Play Billing yet. // more: Clackpad Pro isn't purchasable from here. The whole keyboard stays free either way. | Keep as status | State of this build (no store billing); single line, the (i) is removed. |
| About | note | hintRow | Metallic keycaps, a joystick, glide typing and on-device AI. // more: No keystrokes leave your device; nothing is collected, stored, or shared. | Remove | App tagline / privacy marketing; the Privacy policy link is right below. |
| About | note | hintRow | Follows the system language on this Android version. // more: Change it in Android Settings. | Keep as status | Stands in for a picker that does not exist on this Android version; one line. |
| carSelect | note | hintRow | hintText | Remove | Always-visible one-liner (+ (i) with a second paragraph); restates the label or the platform.  |

## 7. Table B: other explanatory prose (about 40 strings in 32 rows)

| Where | Text (old) | Decision | Why |
|---|---|---|---|
| Get Set up | "The tactile split keyboard: metallic keycaps, a joystick and optical trackpad ... Nothing you type ever leaves your phone." | Remove | Marketing blurb; duplicated by About and the privacy policy link. |
| Home / Dictionary card | "Look up any word - definitions, synonyms and antonyms, entirely on device." | Remove | The card is titled "Dictionary & Thesaurus". |
| Home / Notes row | "on this device only" suffix and its spoken description | Remove | The row is titled "Notes". |
| Custom Grid editor | "Swipe the grid sideways, or drag in the strip above, to reach every column." (+ TalkBack variant) | Remove | The grid visibly scrolls (fade, chevron, overview strip). |
| Custom Grid editor | Idle line "Tap a key to select it, then tap another cell to swap them. Tap an empty cell, then a key below, to place it." | Remove | Gesture is covered by the Custom Grid (i); the empty bar is now hidden so it leaves no gap. |
| Custom Grid editor | Selection prompts "Placing X - tap the cell where it goes.", "Empty cell selected - tap a key below ...", "Space selected (n cells wide) - tap another cell ...", "X selected - tap another cell to swap places." | Keep as state, shortened | State of the current selection: "Placing X", "Empty cell selected", "Space selected (n cells wide)", "X selected". |
| Custom Grid editor | "Space, Enter and Backspace are all in the grid." | Remove | A positive confirmation; "valid - 26/26 letters placed" already says the grid is fine. |
| Custom Grid editor | Amber note when a fixed key is left out ("Enter isn't in the grid, so the board puts it at the default spot - the default Space covers B, N. Place it below ...") | Keep as state, shortened | True right now and consequential; the trailing instruction is dropped. |
| Custom Grid editor | "Every key on the board. Tap one, then tap a cell ..." under SPECIAL KEYS | Remove | The chips show their own state. |
| Custom Grid editor | "Move any of these like the other keys ... Comma and full stop are also on the spacebar ..." under PUNCTUATION | Remove | Same gesture as every other key. |
| Custom Grid editor | "Fixed punctuation row - all ten keys in one row under the grid; it stays where it is." | Relabel | Now the toggle's label: "Punctuation row". |
| Custom Grid editor | "The number row and adaptive row (Extra Rows & Rails, below) are fixed rows too." | Remove | Extra Rows & Rails is on the same page. |
| Custom Grid editor | "Shift also lives on the Trackpad Row ..." / "Your Trackpad Row has no Shift tile ..." link line | Remove | The Shift chip already reads "Trackpad Row" or "not on board"; the Custom Grid (i) covers Shift. |
| Trackpad Row editor | "HOLD AND DRAG TO REARRANGE" and "TAP TO ADD OR REMOVE - OR HOLD AND DRAG INTO THE ROW, AND DRAG A ROW TILE UP HERE ..." | Moved into (i) | Now the Trackpad Row (i). |
| AI | Four feature-card descriptions ("Detects your language and translates it ...", "Rephrase, shorten, or formalize ...", "Corrects spelling and grammar ...", "Suggests how your sentence might continue.") | Remove | Card title + coloured state line say it; the state line (privacy-relevant, e.g. "sends text over the network") stays. |
| AI | "Checking device support..." / "Gemini Nano is available ... isn't available on this chipset ..." | Keep (state) | Device capability right now. |
| Typing > Second language / AI > Inline Translation | "A tick marks a language pack that is already downloaded; an arrow marks one that downloads (about 30 MB) ..." | Remove | The badge on each tile carries the state. |
| GIFs and Stickers | "No GIFs yet. Tap 'Add a GIF' to import one." / same for stickers | Shortened to "No GIFs yet" / "No stickers yet" | Empty state only; the button is right above. |
| Never Correct list screen | "Nothing here yet - add a word above, or revert an autocorrect fix while typing." | Shortened to "Nothing here yet." | Empty state. |
| What Clackpad learned screen | "Nothing learned yet - just keep typing the way you talk." (x2) | Shortened to "Nothing learned yet." | Empty state. |
| Live preview dock | Test field placeholder "Type here to feel it: colours, rows, auto-cap, double-space" | Shortened | "Type here to try the keyboard". |
| Models | Catalogue spoken description "Swipe or tap a model to see details." | Shortened | Spoken label is "Model catalogue, N models". |
| Advanced > Clackpad Pro | "Tap the card to flip it." | Remove | |
| Notes | "Notes live only on this device, as plain Markdown files ... never uploaded. Jot from any app ..." | Remove | Privacy is stated in the policy and About. |
| Notes / Notes graph | "No notes yet.\nTap + New to write one, or open the keyboard's Jot tab ..." / "... the graph grows by itself." | Shortened to "No notes yet." | Empty state. |
| Note editor | Placeholder "Jot something. [[Another note]] and #tags join the graph by themselves." | Shortened | "Jot something...". |
| Dictionary | "The dictionary covers ordinary English words - names, brands and slang won't be in it." | Remove | "No entry for X" is the whole message. |
| Dictionary | "Nothing looked up yet - search any English word above." | Shortened to "Nothing looked up yet." | Empty state. |
| Dictionary | Drift caption "The words drifting behind this screen include some you've looked up." / "...are just decorative..." | Remove (function deleted) | Decoration needs no caption. |
| Typing speed test | "Type the line below as fast and accurately as you can. The timer starts on your first keystroke." | Remove | The prompt line and the field are the task. |
| Crash history | "Every crash Clackpad has captured on this device. Nothing is ever sent anywhere unless you tap Email." | Remove | The Email buttons say what they do. |
| Crash history | "No crashes recorded. If Clackpad ever crashes, it'll show up here." | Shortened to "No crashes recorded." | Empty state. |

### Left alone on purpose (not help)

First-run tour copy (7 steps, size chooser, AI path chooser), the Farewell/exit survey and its consent line,
the microphone permission screen, licence attributions and notices in About (WordNet, FSRS, AntV G6, Inter,
EDRDG/CC corpora, n-gram corpora), the purchase disclosure line and perk list, the Tip Jar and "More from" cards,
confirmation dialogs ("Reset the grid?", "Remove the last row?", restore/delete), model-tile and download status
("Downloading 40%", "Not usable on this device ..."), the contrast readout, latency stats, "Status: ready (N MB,
runtime)", empty states ("No per-app rules yet.", "No model downloads logged."), "Not recorded in release builds.",
Review's "limit reached / nothing due" states, input placeholders that show an example format (snippets,
personal dictionary, API URL), and the brand caption on the Advanced gear card.

## 8. Where the removed information went

- Raw Custom Grid JSON format (the Advanced field's help): `docs/ARCHITECTURE_NOTES.md` section 18.
- Everything else was either restated by its label or is covered by a kept (i).
