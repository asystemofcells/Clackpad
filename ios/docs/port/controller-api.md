# controller API note (agent: controller)

Owner paths: `Sources/ClackpadKit/Controller/`, `Sources/ClackpadKit/Services/`,
`Sources/ClackpadCore/Controller/` (UIKit-free helpers, Linux-tested), `KeyboardExtension/`.

## Fixed names

| Name | Where | What |
|---|---|---|
| `public final class KeyboardController` | Kit/Controller | The keyboard brain. Owns `ClackpadBoardView()`, `ToolsPanelView(host:prefs:)`, `NativeTypingEngine(resources:host:)`. Implements `EngineHost` + `ToolsHost`. |
| `AIService.shared` | Kit/Services | Rewrite / complete / next-word / translate routing (Apple on-device model, BYO key, Apple Translation). |
| `ProStatus.isUnlocked` | Core/Controller | `Prefs.shared.bool("pro_unlocked", false)`. |
| `SecretStore` | Kit/Services | BYO endpoint/key + Tenor key, Keychain (access group = the App Group id), falls back to the pref. **app-settings: write `byo_key`, `byo_endpoint`, `tenor_key` through `SecretStore.set(_:_:)`, not Prefs.** |
| `KeyboardRootView` | Kit/Controller | Board + tools-panel overlay, owns the height constraint. |
| `ClackpadInputView` | Kit/Controller | `UIInputView` subclass adopting `UIInputViewAudioFeedback` (needed for `UIDevice.playInputClick()`). |

## KeyboardController (used only by KeyboardExtension/KeyboardViewController)

```swift
let c = KeyboardController(viewController: self /* UIInputViewController */, prefs: Prefs.shared, resources: Resources.shared)
c.install(in: view)          // adds KeyboardRootView, height constraint
c.viewWillAppear(); c.viewDidAppear(); c.viewWillDisappear()
c.textWillChange(); c.textDidChange(); c.selectionDidChange()
c.viewWillTransition(to: size); c.traitCollectionDidChange()
c.didReceiveMemoryWarning()
```

## Conventions the board can rely on (BoardEvent handling)

- `.char(s)`: the engine's full key path. If `ctrlHeld` the board sends `.ctrlCombo` instead.
  After a char, a `.once` shift drops to `.off` and autocap (`engine.shouldAutoCap()`) may re-arm it.
  The controller owns `BoardState.shift` from then on; the board reports user taps with `.shiftChanged`.
- `.space`, `.enter`, `.backspace`, `.backspaceScrub(words:)` (positive deletes words, negative restores
  what this scrub deleted), `.fixLoneI` (delete 1, insert "I" as one edit).
- `.fnKey`: arrows/home/end/pgup/pgdn move the caret with `adjustTextPosition` (pgup/pgdn = 10 lines),
  `tab` inserts "\t", `esc` closes the tools panel / query band, f1..f12 are impossible on iOS (flash).
- `.cursorMove(dx:dy:)`: dx characters, dy lines (line moves keep the column using the visible context).
- `.selectStart`/`.selectDrag`/`.selectionDragEnd`/`.selectWordTap`/`.cursorClick`: iOS keyboards cannot
  set a selection; these flash "Select in the app" once per session (see parity).
- `.token(t)`: tab ids open the tools panel on that tab (`clip emoji gif ai xform macro sticker voice
  sign pwgen define hand recover float jot fn vern symbols`); `"tools"` reopens the last tab;
  `"sym"`/`"punct"` toggle the symbols layer; `"pad"` toggles numpad; `"emoji"` opens the Emoji tab;
  `"settings"` opens the app; `"hide"`/`"collapse"` dismiss; `"globe"` next keyboard;
  `"complete"` = AI Complete chip tap; `"proofread"` = proofread chip tap;
  `"action:<label>"` = a smart-action chip tap (`Call`, `Email`, `Maps`, `Calendar`, `Copy`).
- `.tokenHeld("tools")` opens the Float tab; `.tokenHeld("jot")` saves the field as a note.
- `.quickPullPicked(token,value)`: clip/emoji/sym/punct insert `value` (pasted text), fn → `.fnKey(value)`,
  hand → one-hand multiplier `value` ("0","2","3","4").
- `.spacePull("left"|"right"|"up"|"down")`: "." / "," / pause vernacular / switch second language.
- `.gesture(slot)`: slot is `2up 2down 2left 2right pinchIn pinchOut 3up 3down`; the controller maps it
  through `gest_*` prefs (defaults volume/volume/wordjump/wordjump/none...). Action names
  (`undo redo copy paste cut selectall hidekb emoji tools onehand toggle_second_lang
  pause_vernacular wordjump`) are also accepted directly.
- `.modifier`, `.layerChanged`, `.oneHanded` (persists `one_hand_mult`/`one_hand_side`),
  `.rowOrderChanged` (persists `row_items`), `.nextKeyboard` (advanceToNextInputMode).

## BoardState fields the controller fills

suggestions, pendingChoice, glideAlternatives, wordPrefix/wordTail, flash, shift, layer, ctrl/altHeld,
returnKey/returnEnabled, field, actionChips (smart-action labels, plus "Complete" when the AI complete
chip applies and "Proofread" when the proofread chip applies), vernacularPaused, secondLanguage,
macroRecording, batteryLevel/charging (only when `caps_mode == "battery"`), hasFullAccess, needsGlobe.

## AIService (Kit/Services/AIService.swift)

```swift
AIService.shared.isSupported(prefs:) -> Bool
AIService.shared.rewrite(_ text: String, tone: String, completion: (Result<String, Error>) -> Void)  // tone: rephrase|shorten|formal|casual|elaborate|grammar
AIService.shared.complete(_ context: String, completion:)
AIService.shared.predictNextWord(context: String, completion: (String?) -> Void)
AIService.shared.translate(_ text: String, to lang: String, completion:)   // manual: BYO first, then Apple
AIService.shared.translateOnDevice(_ text: String, to lang: String, completion:) // auto-translate, never network
AIService.shared.testRemote(completion: (Result<String, Error>) -> Void)   // Settings "Test" button; writes byo_test_ok/byo_test_msg
AIService.shared.onDeviceModelStatus -> String // "available" | "notEnabled" | "notEligible" | "notReady" | "unsupportedOS"
```
Completions arrive on the main queue. Callers on the keyboard must pass `FieldInfo.isPrivate` fields
nothing (the controller enforces it for its own calls).

Pure request builders live in Core: `RemoteAIRequest` (`openAI`, `anthropic`, `gemini`; provider
picked from `byo_provider` pref or the endpoint host), `AIPrompts`.

## Single-file bridges to other agents' APIs

- `Kit/Services/ProofreadBridge.swift` is the only caller of typing's `VernacularGuard`
  (`deterministicProofread(_:isAttestedPair:codeMode:capitalise:)`,
  `proofreadWouldChange(_:atFieldStart:isAttestedPair:codeMode:capitalise:)`, labels mirror the Kotlin).
  The attested-pair predicate is `VernacularStore.isAttestedReduplication`.
- `Kit/Services/AnalyticsHooks.swift` (`AnalyticsHooks.shared`, also the engine's `TypingAnalytics`) is the only
  caller of data's `AnalyticsCollector.shared` (`onFieldStart(pkg:blocked:restarting:)`, `onKeyboardHidden()`,
  `onKey(nowUptimeMs:)`, `onBackspace(nowUptimeMs:)`, `used(key:)`, `wordTyped(word:lang:)`,
  `spellingFix(typo:fix:reverted:)`, `wordReverted(typed:fix:)`, `suggestionTaken(word:typedPrefixLen:)`,
  `snippet(key:)`, labels mirror the Kotlin). Gate: pref `analytics_on` (default false) and `!FieldInfo.isPrivate`.
  Host "package" is the constant `ios.host`.
- `RecoveryBuffer.shared`: `refresh(prefs:)` + `setScope("", isPrivate:)` + `captureFieldLeave()` on each field start,
  `noteAuthored` for typed chars/space, `noteBackwardLoss(1)` per backspace, `clearAuthored()` on scrub, paste and
  external caret moves, `captureFieldLeave()` in viewWillDisappear.
- `MacroRecorder.shared.record("commitText", .string(ch))` per typed key, `"deleteBack"`, `"moveCursor", .int(n)`.

## Extension entry point

`KeyboardExtension/KeyboardViewController.swift` is thin: `loadView` installs `ClackpadInputView(.keyboard)`;
`viewDidLoad` sets `Prefs.shared = Prefs(store: AppGroup.prefStore())`, `Resources.shared` (extension bundle),
builds `KeyboardController(viewController:prefs:resources:)` and calls `install(in: view)`; every lifecycle
override forwards. `KeyboardExtension/KeyboardView.swift` is deleted.
