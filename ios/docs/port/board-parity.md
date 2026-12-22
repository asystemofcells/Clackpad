# Board parity log

"Ported" means the iOS behaviour follows the Kotlin source; the geometry and maths are unit-tested on Linux. Nothing here has been checked on a device.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Portrait split board, design units, 58% height guard | NativeKeyboardView.kt, PortraitGeometry | ported | `PortraitGeometry`, `PortraitKeyPlan` (Core) |
| Keymaps / custom grid / layers | KeymapModel.kt, keymap-spec | ported | Fixture cases.json passes; a lone surrogate becomes a blank cell |
| Number / punct / adaptive / symbol rows | NativeKeyboardView.kt | adapted | Adaptive mode is numeric or letters only: iOS gives no host bundle id, so code apps cannot be detected |
| Symbol layers (sym, sym2) | NativeKeyboardView.kt | ported | Shift on the symbols layer sends `.layerChanged` |
| Function row tiles | NativeFunctionRow.kt, FunctionRowModel | ported | Tap sends `.token`, hold sends `.tokenHeld` |
| Suggestion strip, pending-choice chips, glide alternatives, action chips | SuggestionStrip / StripChipMath | adapted | Strip magnification, scrolling and the Define/Similar actions are simplified; the search strip (queryMode) is ported separately below |
| Fret bars / colourways | CasePainter.kt | ported | Fret-drawn suggestions are ported for portrait (plate and text looks, tap, flick-up from the key row); landscape frets are not. Words come from `BoardState.suggestions`; the controller must supply them |
| Long-press alt popup (400 ms), swipe/doubletap/off alt gestures | NativeKeyboardView.kt, AltGestureMath | ported | |
| Glide trail and glide event | NativeKeyboardView.kt | ported | CAShapeLayer trail; fades out |
| Swipe-to-delete / backspace scrub | ScrubDeleteMath.kt | adapted | Sends repeated `.backspace`; `.backspaceScrub(words:)` is not used |
| Backspace repeat | NativeKeyboardView.kt | ported | 360 ms, then 145 ms down to 26 ms |
| Spacebar pull in 4 directions with slide-aside well | NativeKeyboardView.kt | ported | `.spacePull(left/right/up/down)` |
| 2/3-finger gestures, pinch | GestureClassifier | ported | Continuous slots send one event per step |
| One-handed mode, rails | NativeKeyboardView.kt | ported | Rail tap cycles hand width, rail hold flips the side |
| Key height, row gap, cap size | PortraitGeometry | ported | |
| Landscape console and linear | NativeLandscapeKeyboardView.kt, LandportGeometry/Plan | adapted | Geometry ported exactly; landscape strip simplified. The quick row is drawn and scrollable (tokens emitted as `.token`, long-press as `.tokenHeld`), and the Android landscape key-height cap (70% of screen) is applied |
| 7 key styles, 4 legend styles | KeycapPainter.kt | adapted | Recipes are data in Core and are drawn with Core Graphics; blurred inset bands are approximated with gradient fades |
| Glyph effects (gradient, shimmer, glow) | KeycapPainter.kt | adapted | Gradient and shimmer are approximated |
| Case colourways | CasePainter.kt | ported | |
| Trackpad / orb / trackball, bloom | NativeTrackpad.kt, TrackpadMath | ported | |
| Joystick | NativeTrackpad.kt | ported | |
| Quick-pull overlay | QuickPullMath.kt | ported | Items come from `quickPullItemsProvider` or `QuickRecents` |
| Chin dot matrix, tips | NativeKeyboardView.kt | adapted | Chin skins (metal, fret, bundled photo, colour) and emoji stickers (`chin_bg`, `chin_stickers`) are ported. Custom-image skins need a file the extension can read. The tip text is now "Open the Clackpad app for settings" |
| Key lighting fx | BoardFxMath | ported | Stopped by Reduce Motion |
| Spacebar fx | BoardFxMath | adapted | The fire and scene effects fall back to glow |
| Caps LED / battery lamp | NativeKeyboardView.kt | ported | Uses UIDevice battery monitoring and `BoardState.batteryLevel` |
| Numpad | NumpadGeometry, NumpadPolicy | ported | |
| Edit overlay | EditOverlay | adapted | Pad hold opens a board-side overlay (arrows with hold-repeat, word/line/doc jumps, select, delete, undo/redo, clip strip, Done). It emits `.cursorMove`, `.fnKey`, `.selectDrag`, `.ctrlCombo` and `edit:*` tokens. The controller now handles every `edit:*` token (`KeyboardController+Search.swift`, `EditCommand`): caret moves and deletes work, Note saves to Notes, and the select tokens flash that iOS keyboards cannot select; undo and redo flash their once-per-session note. Sensitive-clip masking is not ported |
| Skins | CasePainter / KeycapPainter | adapted | Inset blur becomes a gradient |
| Payment-app detection | NativeKeyboardView.kt | impossible | iOS gives no host bundle id |
| Shizuku clicks / selection | Shizuku integration | impossible | iOS has no equivalent; the controller flashes a message |
| VoiceOver labels | — | adapted | Every key, tile and chip is a UIAccessibilityElement |
| Reduce Motion | reduced_motion pref | ported | Also honours `UIAccessibility.isReduceMotionEnabled` |
| isPreview | — | ported | Events are suppressed while `isPreview` is true |
| Search band (queryMode) | SuggestionStrip / NativeKeyboardView | adapted | Query readout, close box and result pills/Jot cells are drawn and scroll. The board reads `BoardState.queryMode/queryText/queryPlaceholder/queryResults` and emits `.token("search:close")` and `.token("search:pick:<i>")`; `KeyboardController+Search.swift` now populates these and handles the tokens (typed keys and backspace edit the query buffer, not the field) |
