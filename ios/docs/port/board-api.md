# Board API (owner: board agent)

The board is `ClackpadBoardView` (ClackpadKit/Board). It conforms to `BoardSurface`
(ClackpadKit/Contracts/Surfaces.swift). It draws the Android native board (NativeKeyboardView,
NativeLandscapeKeyboardView, NativeFunctionRow, NativeTrackpad, KeycapPainter, CasePainter)
with Core Graphics. It never edits text: it sends `BoardEvent`s and draws `BoardState`.

## Public types

ClackpadKit/Board:

| Type | What |
|---|---|
| `ClackpadBoardView: UIView, BoardSurface` | `public init()`; `onEvent`, `render(_:)`, `reloadConfig(_:)`, `preferredHeight(forWidth:landscape:)`, `isPreview` |
| `ClackpadBoardView.quickPullItemsProvider: ((String) -> [String])?` | Optional extra hook (not in the protocol). Gives the items for a quick-pull token (`clip`, `emoji`, `sym`, `punct`, `fn`, `hand`). When it is nil the board uses `QuickRecents` (prefs `quick_recent_<token>`) and its own built-in lists. |
| `BoardSkinRenderer` | Draws a `SkinFill`, a `CaseRecipe` or a `KeycapRecipe` into a CGContext. The settings app can use it for style previews. |

ClackpadCore/Layout (Foundation only; Linux-tested). The app can use these too, for example in settings pickers:

| Type | Android source |
|---|---|
| `PortraitLayout`, `PortraitGeometry(Input)` | PortraitGeometry.kt |
| `PortraitKeyPlan` | PortraitKeyPlan.kt |
| `LandportLayout`, `LandportGeometry`, `LandportKeymapPlan`, `LandportLayers`, `LandportQuickRow`, `LandportKatli` | LandportGeometry.kt and friends |
| `KeymapModel`, `LayerState` | KeymapModel.kt, LayerState.kt |
| `KeyLayouts`, `FnKeys` | KeyLayouts.kt, NativeKeyboardView SYM_ROWS/SYM_VAR/NUM_STRIP |
| `FunctionRowModel` | NativeFunctionRow.kt, KbConfig row items |
| `GestureClassifier`, `GestureAdapter`, `GestureConfig`, `GestureSlot` | GestureClassifier.kt |
| `SpacebarPullDetector`, `SpaceBarFxMath` | SpacebarPullDetector.kt, SpaceBarFxMath.kt |
| `ScrubDeleteMath`, `DeleteRepeat`, `ShiftMachine`, `ModifierMachine`, `AltGestureMath`, `TrackpadGesture` | ScrubDeleteMath.kt; NativeKeyboardView / NativeTrackpad state machines |
| `CapGeometry`, `TrackpadMath`, `QuickPullMath`, `QuickRecents`, `RowGestureMath`, `StripChipMath`, `StripActionHit` | the Kotlin files with the same names |
| `KeyLightFxMath`, `ChinDotMatrixMath`, `ChinTipMath` | the Kotlin files with the same names |
| `NumpadGeometry`, `NumpadPolicy`, `SearchModeMath`, `FretSuggestionModel` | the Kotlin files with the same names |
| `SkinTokens`, `CaseTokens`, `FretTokens`, `SkinFill`, `CaseRecipe`, `KeycapRecipe` | SkinTokens.kt, CasePainter.kt, KeycapPainter.kt (recipes as data) |
| `BoardConfig(prefs:)` | KbConfig.kt (every board pref, Android keys and defaults) |
| `LRect`, `BoardColor` | RectF; AccentInk.kt plus colour helpers |

## Events per gesture

| Gesture | BoardEvent(s) |
|---|---|
| Tap a letter, digit or symbol | `.feedback("key")`, then `.char(s)`, already cased by shift. While ctrl is armed the board sends `.char`; the controller turns it into `.ctrlCombo`. |
| Tap backspace | `.feedback("del")` on touch-down; `.backspace` on release (only if it did not scrub or repeat) |
| Hold backspace | `.backspace` after 360 ms, then repeats from 145 ms down to 26 ms (−9 ms per repeat, at most 300) |
| Drag left from backspace (`swipe_across` ≠ off) | one `.backspace` per scrub step (Android scrub deletes character by character; `.backspaceScrub` is not used) |
| Enter | `.feedback("enter")`, `.enter` |
| Space tap | `.feedback("space")`, `.space` |
| Space pull (release ≥ 28 du sideways or ≥ 34 du up/down) | `.spacePull("right")` gives `,`; `"left"` gives `.`; `"up"` pauses vernacular; `"down"` switches the second language |
| Long-press a letter (`long_press_ms`, default 400) with an alt | popup; on release `.char(alt)`. `alt_gesture` = `swipe`: an upward flick sends the alt. `doubletap`: a second tap within `dbl_tap_ms` sends `.backspace` then `.char(alt)`. `off`: no alt. |
| Glide across letters (`swipe_across` = glide; path ≥ 0.9 key width or 3+ letters) | `.glide(points:keyCenters:)` in board points; the key centres are lowercase letters |
| Shift tap / double tap / hold | `.shiftChanged(.once / .locked / .off)` |
| Ctrl / alt (function row) | `.modifier("ctrl"\|"alt", true/false)` |
| Sym key / `sym` row token | `.token("sym")`. On the symbols layer, shift sends `.layerChanged(.symbols2)` and back to `.symbols`. |
| Function-row tile tap / hold | `.token(t)` / `.tokenHeld(t)`; `pad` toggles the numpad via `.token("pad")`; holding `pad` sends `.tokenHeld("pad")` (Android opens the edit overlay; iOS leaves that to the controller). The word-left tile sends `.fnKey("home")` and cursor-left sends `.cursorMove(dx:-1, dy:0)`, because the contract has no word-left key. |
| Function-row drag down on a quick-pull token | `.quickPullPicked(token:value:)`. For `hand` the value is "0", "2", "3" or "4" (`one_hand_mult`). |
| Function-row long-press then drag (reorder) | `.rowOrderChanged(newItems)` |
| Suggestion chip tap / hold | `.suggestionPicked(word:replacing: wordPrefix)` / `.suggestionHeld(word:)` |
| Pending-choice chips | `.pendingChoiceTap(keepTyped: Bool)` |
| Glide-alternative chips | `.glideAlternativePicked(word)` |
| Smart action chips | `.token("action:<label>")` |
| Fret suggestion tap or flick-up | `.suggestionPicked(word:replacing:)` |
| Number strip (symbols layer) | `.char(digit)` |
| Trackpad / orb drag | `.cursorMove(dx:dy:)` (characters / lines) |
| Trackpad tap / double tap / hold-drag | `.cursorClick(secondary:false)` / `.selectWordTap` / `.selectStart`, `.selectDrag`, `.selectionDragEnd` |
| Two or three fingers on the keys | `.gesture("2up"\|"2down"\|"2left"\|"2right"\|"pinchIn"\|"pinchOut"\|"3up"\|"3down")`. A one-shot slot sends it once. A continuous slot (volume, wordjump) sends it once per step, and the direction is in the name. |
| One-hand rail tap | `.quickPullPicked(token: "hand", value: next)`, cycling 0→2→3→4→0 |
| One-hand rail hold | `.oneHanded("left"\|"right")` (flips the side) |
| Globe key (only when `state.needsGlobe`) | `.nextKeyboard` |
| Numpad keys | `.char(d)`, `.backspace` |
| Landscape mode toggle / click box | `.token("landport_mode_next")`, `.cursorClick(secondary:)` |

`isPreview == true`: the board draws and animates presses but sends no events.

## Prefs read (Android keys, Android defaults)

`BoardConfig(prefs:)` reads:

- Look: colorway, fret_colorway, key_style, legend_style, cap_size, primary_color, primary_effect, alt_color, alt_effect, glow_color, glyph_bright, caps_on_keys, os7_sym, mod_tint, icon_glow, rails_on, rail_shape, state_glyphs.
- Layout: layout, layout_geometry, custom_grid, layout_geometry_before_custom, keymap_on, keymap_v1, fret_h, row_gap, key_h, sugg_row, sugg_size, one_hand_mult, one_hand_side, one_hand_gesture, pad_gap_top, pad_gap_bottom, adaptive_row, sym_row, punc_row.
- Chin and caps light: chin_on, chin_h, chin_mode, chin_text, chin_hints, caps_bar, caps_mode, caps_color, batt_high_color, batt_mid_color, batt_low_color, batt_high, batt_low.
- Landscape: land_layout, land_split.
- Function row: row_items (migrated from strip_order), row_quick_gestures, quick_pull_fx.
- Trackpad: port_cursor, trackpad_mode, trackpad_colorway, trackball_chrome, trackball_color, trackball_lively, pad_tint, cursor_color, pad_sens, pad_accel, pad_select_gestures, pad_bloom, pad_bloom_size, pad_corner_pct, pad_shape, holo_tpad_discreet, joy_style.
- Behaviour: long_press_ms, dbl_tap_ms, popup_on, alt_gesture, glide_color, glide_len, swipe_across, reduced_motion, space_anim, key_light_effect, key_light_color, multi_gestures, gest_2up, gest_2down, gest_2left, gest_2right, gest_pinch_in, gest_pinch_out, gest_3up, gest_3down, ctrl_combos, numpad_scope, numpad_style.
- Quick pull: quick_recent_<token>. The board writes this, but never in private fields.

Reduce Motion: `UIAccessibility.isReduceMotionEnabled` or `reduced_motion` stops the space fx, key-light fx, chin marquee and tips, and pad bloom.

`BoardSkinRenderer` and `KeycapImageCache` (ClackpadKit/Board) are public so the settings app can draw skin previews. Each cache holds at most 160 cap images.
