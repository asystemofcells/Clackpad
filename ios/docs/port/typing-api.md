# typing — public API (ClackpadCore/Typing + ClackpadCore/Lexicon)

Owner: typing agent. Everything here is Foundation-only and tested on Linux
(`Tests/ClackpadCoreTests/Typing/`). Kotlin source named per type.

## NativeTypingEngine (Typing/NativeTypingEngine*.swift) — `NativeTypingEngine.kt` + the typing half of `NativeKeyboardView.commit`

The engine owns the "board-side" word bookkeeping Android kept in the view (prefix,
lead-cap, 16-char tail mirror, the word after the caret) AND the engine proper.
The controller forwards `BoardEvent`s and implements `EngineHost` over
`textDocumentProxy`; it never edits text for typing keys itself.

```swift
public final class NativeTypingEngine {
    public init(resources: Resources = .shared, host: EngineHost)
    public func applyPrefs(_ p: Prefs)                       // every field start (and after settings change)
    public func onFieldStart(_ field: FieldInfo, neverLearnApp: Bool = false,
                             forceIncognitoApp: Bool = false, codeApp: Bool = false)
    public func onCaretMovedExternally()                     // selection moved by the user / host app
    // keys
    public func onChar(_ ch: String)                         // keycap text, already shifted. autocap is the board's
                                                             // shift state: ask shouldAutoCap() after every event
    public func onBackspace()
    public func onBackspaceRepeat(_ count: Int)              // scrub / held delete
    public func onSpace()
    public func onEnter()                                    // list continue / auto-indent, else commits "\n"
    public func fixLoneI()                                   // BoardEvent.fixLoneI
    public func onGlide(points: [BoardPoint], keyCenters: [String: BoardPoint],
                        keyWidth: Double? = nil, capsOn: Bool = false, capsLocked: Bool = false)
    public func onSuggestionPicked(word: String, replacing: String)
    public func onMidWordSuggestionPicked(word: String, before: Int, after: Int)
    public func onPendingChoiceTap(keepTyped: Bool)
    public func onGlideAlternativeTap(_ word: String)
    public func smartPaste(_ text: String)                   // commits SmartPaste.clean(text) (pref smart_paste)
    // state for the board
    public func shouldAutoCap() -> Bool                      // FieldCaps.wants(autocap, field request, tail)
    public func typesAllCaps(capsLocked: Bool) -> Bool
    public var onAutoCapChanged: ((Bool) -> Void)?           // fired whenever the tail re-arms/disarms autocap
    public var onSmartAction: ((SmartActionDetector.Match?) -> Void)?   // strip action chip (smart_chips)
    public var onTypingBoundary: ((String) -> Void)?         // tail after each word boundary (auto-translate hook)
    public var analytics: TypingAnalytics?                   // wire to AnalyticsCollector in the controller
    public private(set) var pendingChoice: PendingChoice?
    public private(set) var glideAlternatives: GlideAlternatives?
    public var currentPrefix: String { get }                 // lower-case word being typed
    public var currentTail: String { get }
    public func refreshSuggestions()                         // recompute the strip now
    // vernacular / language
    public func toggleVernPauseHere() -> Bool
    public func applyLangSwitch(_ lang2: String)
    public static func decideLangSwitch(currentLang2: String, lastLang2: String) -> LangSwitchDecision
    public static let LANG2_CODES: [String]; public static let LANG_NAMES: [String: String]
    public func flushAndSave()                               // call from viewWillDisappear / textDidChange-out
    public let vern: NativeVernacular; public let autocorrect: Autocorrect
    // lower-level Android entry points (also public, used by tests)
    public func onWordFinalised(_ word: String, breaker: String)
    public func onSpaceKey(prefix: String, tail: String) -> Bool
    public func onEnterKey() -> Bool; public func onCalcTrigger() -> Bool
    public func handleAutoPairKey(_ ch: Character, textBefore: String) -> Bool
    public func onBackspaceIntercept() -> Bool
    public func candidates(prefix: String, leadCap: Bool, allCaps: Bool = false, right: String = "",
                           onResult: @escaping ([String]) -> Void)
    public func onGlide(visited: [String], path: [GlidePoint], centers: [Character: GlidePoint],
                        keyWidth: Double, capsOn: Bool = false, capsLocked: Bool = false)
    // test seams: now (ms clock), schedule (delayed main work)
    public var now: () -> Double; public var schedule: (Double, @escaping () -> Void) -> Void
}

public protocol TypingAnalytics: AnyObject {   // all optional no-ops by default
    func wordTyped(_ word: String, lang: String)
    func spellingFix(from: String, to: String, reverted: Bool)
    func wordReverted(from: String, to: String)
    func suggestionTaken(_ word: String, typedPrefixLen: Int)
    func snippet(_ key: String)
}
```

Threading: dictionary work runs in `host.background {}`, edits in `host.main {}` (same
contract as Android). Host rules: `textBeforeCursor` may be truncated (iOS); EditOp
lengths count Characters. Nothing is read, corrected or learned when `FieldInfo.isPrivate`.

## Lexicon (Lexicon/*.swift)

- `Autocorrect` (Autocorrect.kt): `fixFor(_:ctx:allowEdit:)`, `contractionFor`, `correctionFor`,
  `candidatesFor`, `fatFingerFix`, `applyDict()`, `wordSet()`, `activeWords()`, `isProtected`,
  `sessionNoCorrect`, `userRules`, `extraTypos`, `protectedWords`, statics `TYPO`, `DEFAULT_KEY_ADJ`,
  `editDistCap`, `splitCsv`, `parseTypoMap`. `AcParams`, `WordCtx` (`parse(before:word:breaker:)`).
- `ContractionPolicy` (fixFor, fixForAllCaps, capitaliseI, ALWAYS, STEMS), `ContractionRules` (legacy map).
- `CasingRules` (casingFixFor, microslopFor, isEligibleShape, parseTable).
- `NgramModel` (parse, contextOf, rank, knows, idOf, text, caseKind) — reads `ngram_en.bin` byte-exact.
- `NativeSuggest` — `NativeSuggest.shared(resources)` → `words()`, `ngramModel()`, `suggest(prefix:max:inputs:)`,
  `bigramFollowers`, `REST`, `matchCase`, `userWords(_ prefs:)`.
- `GlideDecoder`, `GlideGeometry`, `GlidePoint`, `ScoredGlideWord`, `GlideCommitText`.
- `DictAssets.pack(resources, name)` / `.lang(resources, code)`.
- `NativeVernacular` (stateful learner), `VernacularStore` (CRUD over the `learned_words` JSON, Android shape:
  `{"_offApps":[...],"_pairs":{"en":{"a b":3}},"en":{"word":3},"en@pkg":{...}}`):
  `VernacularStore.shared` → `load() / save(_:)`, `words`, `pairs`, `purgeWord`, `purgePair`, `clearAllPairs`,
  `forgetAll()`, `exportJSON() -> String`, `mergeImport(_ json: String) throws`, `isPaused`, `togglePause`.
  File: `AppGroup.directory(.vernacular)/learned_words.json`. A `learned_words` pref (e.g. restored from an
  Android `.clackpad.json`) is migrated into the file on first load.
- `UserCorrections` (rules JSON `{"teh":"the"}`): `clean`, `pair`, `parse`, `toJson`, `sanitize`, `check`, `with`,
  `without`, `load()/save(_:)` (file `AppGroup.directory(.corrections)/user_corrections.json`; the
  `user_corrections` pref is migrated in), `neverWords(prefs)`, `addNever(prefs, w)`, `removeNever(prefs, w)`.
- `NeverCorrectStats` (`no_correct_stats` pref JSON), `VernacularGuard` (aiVernacularGuard, deterministicProofread,
  proofreadWouldChange), `LangGuess`.

## Typing helpers (Typing/*.swift)

`FieldCaps` (request(for: FieldInfo), wants, fixesLoneI, glideCase, ...), `WordPrefixRules`, `AutoPair`,
`CodeMode`, `SmartActionDetector` (detect, uri, matchSelectedPhone, appLaunchChips), `AutoTranslateBoundary`,
`ScrubDeleteMath`, `SafeMathEval`, `SmartPaste.clean(_:)`, `KeyboardLayout` (unchanged, moved).
