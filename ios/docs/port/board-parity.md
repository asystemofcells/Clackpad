# Board parity log

"Ported" means the iOS behaviour follows the Kotlin source; the geometry and maths are unit-tested on Linux. Nothing here has been checked on a device.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Portrait split board, design units, 58% height guard | NativeKeyboardView.kt, PortraitGeometry | ported | `PortraitGeometry`, `PortraitKeyPlan` (Core) |
| Keymaps / custom grid / layers | KeymapModel.kt, keymap-spec | ported | Fixture cases.json passes; a lone surrogate becomes a blank cell |
| Number / punct / adaptive / symbol rows | NativeKeyboardView.kt | adapted | Adaptive mode is numeric or letters only: iOS gives no host bundle id, so code apps cannot be detected |
| Symbol layers (sym, sym2) | NativeKeyboardView.kt | ported | Shift on the symbols layer sends `.layerChanged` |
| Function row tiles | NativeFunctionRow.kt, FunctionRowModel | ported | Tap sends `.token`, hold sends `.tokenHeld` |
| Suggestion strip, pending-choice chips, glide alternatives, action chips | SuggestionStrip / StripChipMath | adapted | Strip magnification, scrolling and the Define/Similar actions are simplified; the search strip (queryMode) is not drawn |
| Fret bars / colourways | CasePainter.kt | ported | Fret suggestions are not drawn on the frets |
| Long-press alt popup (400 ms), swipe/doubletap/off alt gestures | NativeKeyboardView.kt, AltGestureMath | ported | |
| Glide trail and glide event | NativeKeyboardView.kt | ported | CAShapeLayer trail; fades out |
| Swipe-to-delete / backspace scrub | ScrubDeleteMath.kt | adapted | Sends repeated `.backspace`; `.backspaceScrub(words:)` is not used |
| Backspace repeat | NativeKeyboardView.kt | ported | 360 ms, then 145 ms down to 26 ms |
| Spacebar pull in 4 directions with slide-aside well | NativeKeyboardView.kt | ported | `.spacePull(left/right/up/down)` |
| 2/3-finger gestures, pinch | GestureClassifier | ported | Continuous slots send one event per step |
| One-handed mode, rails | NativeKeyboardView.kt | ported | Rail tap cycles hand width, rail hold flips the side |
| Key height, row gap, cap size | PortraitGeometry | ported | |
| Landscape console and linear | NativeLandscapeKeyboardView.kt, LandportGeometry/Plan | adapted | Geometry ported exactly; landscape strip simplified; quick row not drawn |
| 7 key styles, 4 legend styles | KeycapPainter.kt | adapted | Recipes are data in Core and are drawn with Core Graphics; blurred inset bands are approximated with gradient fades |
| Glyph effects (gradient, shimmer, glow) | KeycapPainter.kt | adapted | Gradient and shimmer are approximated |
| Case colourways | CasePainter.kt | ported | |
| Trackpad / orb / trackball, bloom | NativeTrackpad.kt, TrackpadMath | ported | |
| Joystick | NativeTrackpad.kt | ported | |
| Quick-pull overlay | QuickPullMath.kt | ported | Items come from `quickPullItemsProvider` or `QuickRecents` |
| Chin dot matrix, tips | NativeKeyboardView.kt | adapted | Chin skins and stickers are not ported. The tip text is now "Open the Clackpad app for settings" |
| Key lighting fx | BoardFxMath | ported | Stopped by Reduce Motion |
| Spacebar fx | BoardFxMath | adapted | The fire and scene effects fall back to glow |
| Caps LED / battery lamp | NativeKeyboardView.kt | ported | Uses UIDevice battery monitoring and `BoardState.batteryLevel` |
| Numpad | NumpadGeometry, NumpadPolicy | ported | |
| Edit overlay | EditOverlay | impossible (here) | Not ported in the board. Pad hold sends `.tokenHeld("pad")` for the controller to handle |
| Skins | CasePainter / KeycapPainter | adapted | Inset blur becomes a gradient |
| Payment-app detection | NativeKeyboardView.kt | impossible | iOS gives no host bundle id |
| Shizuku clicks / selection | Shizuku integration | impossible | iOS has no equivalent; the controller flashes a message |
| VoiceOver labels | — | adapted | Every key, tile and chip is a UIAccessibilityElement |
| Reduce Motion | reduced_motion pref | ported | Also honours `UIAccessibility.isReduceMotionEnabled` |
| isPreview | — | ported | Events are suppressed while `isPreview` is true |
