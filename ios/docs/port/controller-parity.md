# controller parity log (HorizKeebService.kt and its helpers to iOS)

Status: ported = same behaviour; adapted = same intent, different mechanism; impossible = iOS does not allow it.
Nothing here has been run on a device or simulator. Kit code was checked with `swiftc -parse` and reviewed by hand.
The UIKit-free logic in `ClackpadCore/Controller` has 21 Linux tests.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Keyboard lifecycle (create / start input / finish / config change) | HorizKeebService onCreate, onStartInputView, onFinishInputView, onConfigurationChanged | adapted | `KeyboardViewController` forwards to `KeyboardController`. A new field is detected from `documentIdentifier` or changed traits in `textDidChange`. |
| FieldInfo from the editor | onStartInputView EditorInfo parsing, isSensitiveField, isRawTextInputType | adapted | `FieldInfoBuilder` reads the `UITextDocumentProxy` traits. Secure entry and one-time-code / password content types count as private. |
| Host app identity (per-app privacy, app profiles, code-mode apps, never-learn apps) | AppPrivacyRules, SmartActionApps, currentPackage | impossible | iOS never tells a keyboard which app hosts it. `hostApp` is "" and per-app rules are inert. |
| BoardEvent dispatch | nativeListener (~5330-5760) | ported | `KeyboardController+Events.handle` covers every case. |
| Self-edit vs external caret move | lastSelfEditMs, onUpdateSelection | adapted | `ProxyEditor` uses selfEditDepth plus a 0.25 s window, because the timing of `selectionDidChange` is undocumented. |
| Text edits (EditOp) | InputConnection deleteSurroundingText / commitText | adapted | `ProxyEditor` uses `deleteBackward` × n, `insertText` and `adjustTextPosition`. Forward deletes move the caret first. Caret offsets are converted to UTF-16 (unverified). |
| Cursor pad / arrows / home / end / page keys | hostMoveCursor, fn keys | adapted | Computed from the visible context and done with `adjustTextPosition`. The proxy truncates context, so vertical moves and Home/End are approximate. |
| F1-F12, Esc, raw key codes | sendDownUpKeyEvents | impossible | A keyboard can only insert text. A flash explains this. |
| Text selection (select all, select drag/word, pad click, shift+arrows) | hostSelect*, Shizuku | impossible | The proxy has no selection API. A flash explains this. |
| Undo / redo | ctrl+z / ctrl+y key events | impossible | There is no undo manager access from a keyboard. |
| Ctrl copy / cut / paste | performCtrlAction | adapted | Uses `UIPasteboard` (Full Access). Cut deletes the selection by inserting "". Paste goes through `engine.smartPaste`. |
| Ctrl combos and user bindings | KbConfig ctrl maps | ported | `CtrlComboMap` (Core, tested). |
| Multi-finger gestures | performGestureAction, gest_* prefs | ported | `GestureBindings` (Core, tested). |
| Volume gesture | AudioManager | impossible | Keyboards cannot change the volume. |
| Backspace scrub / restore | scrub delete | ported | `ProxyEditor.scrub` with a restore stack (tested). |
| Haptics | Haptics, KeypadHaptics, doVibrate | adapted | Uses `UIImpactFeedbackGenerator` styles and intensity, which needs Full Access. Custom waveforms are approximated by timed impacts. |
| Key sounds | playKeySound, res/raw/snd_* | adapted | `playInputClick` without Full Access. Built-in sounds play the bundled `snd_*.wav` (lead: add them to the extension resources), with a synthesized fallback. Custom sounds come from `AppGroup/sounds`. |
| Speech echo | TextToSpeech | ported | `AVSpeechSynthesizer`. Skipped in private fields. |
| Clipboard history capture | ClipboardManager listener, pushClip | adapted | Polls `changeCount` every 1 s while visible (Full Access) into `ClipStore`. The first read may show the iOS paste prompt. |
| Smart paste | SmartPaste / cleanPasteText | ported | Done by the typing engine (`engine.smartPaste`). |
| Smart action chips (call / mail / map / calendar) | SmartActionDetector, SmartActionApps | adapted | Detection is typing's. `SmartActionLinks` builds tel:/mailto:/maps/calshow URLs, opened through the responder chain (unofficial, may fail). There are no app-launch chips. |
| Open the containing app (`clackpad://`) | startActivity | adapted | `URLOpener` walks the responder chain to `openURL:options:completionHandler:` without `UIApplication.shared`. Returns false if that fails. |
| Battery level in caps-lock indicator | BatteryManager | ported | `BatteryMonitor` (UIDevice). |
| Perpetual keyboard-on | perpetual_on foreground service | impossible | iOS owns the keyboard's lifetime. The pref is ignored. |
| Floating keyboard window | float window | impossible | Extensions cannot draw outside their input view. The float tab flashes an explanation. |
| Shizuku mouse / system pointer | Shizuku | impossible | There is no system access. |
| Height (portrait / landscape / iPad) | applyWindowGeometry, relayoutDockedHeight | adapted | Uses a height constraint from `board.preferredHeight`, capped at 55% of the screen in portrait and 62% in landscape. |
| One-handed mode | setOneHanded / cycleOneHand | ported | Prefs go to the board. |
| Tools panel open / close / quick pull / held tokens | openToolsTab, handleNativeToolsToken | ported | Uses `ToolsPanelView` over the board. |
| Define on held suggestion | suggestion long-press | adapted | Opens the `define` tab. Passing the word needs `open(tab:argument:)` (contract request). |
| Second language toggle | toggle_second_lang | ported | `NativeTypingEngine.decideLangSwitch` and the lang2 prefs. |
| Vernacular pause here | pause_vernacular | adapted | Calls `toggleVernPauseHere`, which iOS has no per-app scope for (always global). |
| Proofread ("Fix typos") chip | doProofread, probeProofread | ported | `ProofreadBridge` calls typing's `VernacularGuard`. Skipped in private and raw-text fields. |
| AI rewrite / complete / predict | AiEngine, RemoteAi | adapted | `AIService` routes to Apple FoundationModels (iOS 26), then to the user's own key (OpenAI-compatible / Anthropic / Gemini, Full Access). Pro-gated through `ProStatus`. |
| On-device LLM (MediaPipe) | LocalModelAi | impossible | Replaced by Apple FoundationModels where available. |
| Translation | TranslateEngine | adapted | Order: BYO key, then Apple Translation (iOS 26, installed languages only), then FoundationModels. |
| Translate as you type | AutoTranslateBoundary, applyAutoTranslation | ported | On-device only. Re-reads the field before swapping (`AutoTranslate.swap`, tested). Pro-gated. Never runs in private fields. |
| BYO key storage | SecretPrefs | adapted | `SecretStore` uses the Keychain with the App Group access group and falls back to the pref. |
| Network indicator | NetworkIndicator | adapted | `AIService.onNetworkActivity` exists, but BoardState has no field for it (contract request). |
| Analytics hooks | AnalyticsCollector call sites | ported | `AnalyticsHooks`. Off by default, never in private fields, with an anonymous host bucket. |
| Typed-text recovery | RecoveryBuffer wiring (P8.1) | ported | Ledger hooks wired as tools-api.md specifies. |
| Macro recording | MacroRecorder hooks | ported | commitText / deleteBack / moveCursor. |
| Prefs reload | SharedPreferences listener | adapted | Reloads on `Prefs.didChange`, `viewWillAppear` and the Darwin notification `com.asoc.clackpad.prefs`. The app must post it. |
| Memory trim | onTrimMemory | adapted | `didReceiveMemoryWarning` drops the tools panel and stops sounds. |
| Image insert (GIF / sticker) | commitContent | adapted | Copied to the pasteboard only. Keyboards cannot insert rich content. |
| KeyboardHealth / PostMortem / InputLatencyProbe / NetworkAudit / CrashLoopGuard | diagnostics | impossible / not ported | These rely on process-level hooks a keyboard extension does not get. Left for the app if wanted. |
| Globe key | n/a | ported | `state.needsGlobe = needsInputModeSwitchKey`, and the globe key calls `advanceToNextInputMode`. |
