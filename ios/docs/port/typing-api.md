# typing — public API (ClackpadCore/Typing + ClackpadCore/Lexicon)

Owner: typing agent. Everything here is Foundation-only and tested on Linux
(`Tests/ClackpadCoreTests/Typing/`, 356 tests including the two older top-level casing and
contraction test files). Each type's doc comment names its Kotlin source. Nothing here has
run on a device.

## NativeTypingEngine (Typing/NativeTypingEngine.swift)

Kotlin sources: `NativeTypingEngine.kt`, plus the typing bookkeeping of `NativeKeyboardView`
(`commit`, `fireKey`, `fixLoneI`, prefix/tail mirror, auto-space after a comma, autocap from the
tail), plus the edits `HorizKeebService`'s listener made for typing keys.

On iOS the engine owns the word state Android kept in the view: the prefix, lead capital,
16-char tail mirror, the word fragment after the caret, and the last word. The controller
forwards board events, implements `EngineHost` over `textDocumentProxy`, and does not edit
text for typing keys itself.

```swift
public final class NativeTypingEngine {
    public init(resources: Resources = .shared, host: EngineHost,          // host is held weakly
                vernacularBlob: JSONBlobFile? = nil, correctionsBlob: JSONBlobFile? = nil)
    public func applyPrefs(_ p: Prefs)                     // every field start and after a settings change
    public func onFieldStart(_ field: FieldInfo, neverLearnApp: Bool = false,
                             forceIncognitoApp: Bool = false, codeApp: Bool = false)
    public func onFieldStart(pkg: String, neverLearn: Bool, priv: Bool, capsRequest: Int = FieldCaps.DEFAULT,
                             code: Bool = false, rawText: Bool = false, noSuggestionsOnly: Bool = false)  // Android shape
    public func onCaretMovedExternally()                   // re-seeds the word around the caret
    // board keys
    public func onChar(_ ch: String)                       // letter key text, already shifted
    public func onSymbol(_ ch: String)                     // symbol-layer key (an apostrophe here breaks the word)
    public func onSpace()
    public func onEnter()                                  // list continue / auto-indent, else "\n"
    public func onBackspace()                              // auto-pair delete, glide/correction revert, else 1 char
    public func fixLoneI()
    @discardableResult
    public func onGlide(points: [BoardPoint], keyCenters: [String: BoardPoint], keyWidth: Double? = nil,
                        capsOn: Bool = false, capsLocked: Bool = false) -> Bool   // false: not a glide, treat as a tap
    public func onSuggestionPicked(word: String, replacing: String)
    public func onMidWordSuggestionPicked(word: String, before: Int, after: Int)
    public func onPendingChoiceTap(keepTyped: Bool)
    public func onGlideAlternativeTap(_ word: String)
    public func paste(_ text: String)                      // SmartPasteText.clean when pref smart_paste is on
    public func smartPaste(_ text: String)                 // alias of paste (the controller calls this)
    // state for the board / controller
    public func shouldAutoCap() -> Bool
    public func typesAllCaps(capsLocked: Bool) -> Bool
    public func refreshSuggestions()
    public var onAutoCapChanged: ((Bool) -> Void)?
    public var onSmartAction: ((SmartActionDetector.Match?) -> Void)?   // strip action chip (smart_chips)
    public var smartChipDismissedText: String
    public var onTypingBoundary: ((String) -> Void)?       // tail after each word boundary (auto-translate hook)
    public weak var analytics: TypingAnalytics?
    public var analyticsBoost: ((String, Int) -> [String])?
    public var capsLocked: Bool
    public private(set) var pendingChoice: PendingChoice?
    public private(set) var glideAlternatives: GlideAlternatives?
    public private(set) var currentPrefix, currentTail, rightFragment, lastWord: String
    public private(set) var prefixLeadCap: Bool, epoch: Int
    // vernacular / language
    public func toggleVernPauseHere() -> Bool              // always false on iOS (no host app id)
    public func applyLangSwitch(_ lang2: String)           // also writes prefs lang2 / lang2_last
    public static func decideLangSwitch(currentLang2: String, lastLang2: String) -> LangSwitchDecision
    public static let LANG2_CODES: [String]; public static let LANG_NAMES: [String: String]
    public func flushAndSave()                             // call when the keyboard goes away
    public func release()
    public let vern: NativeVernacular; public let autocorrect: Autocorrect
    // lower-level Android entry points (public; used by tests)
    public func onWordFinalised(_ word: String, breaker: String)
    public func onCharTyped(_ ch: String); public func bumpEpoch(); public func onOrdinaryBackspace()
    public func onSpaceKey(prefix: String, tail: String) -> Bool
    public func onPlainSpaceCommitted(_ tail: String)
    public func onEnterKey() -> Bool; public func onCalcTrigger() -> Bool
    public func handleAutoPairKey(_ ch: Character, textBefore: String) -> Bool
    public func onBackspaceIntercept() -> Bool
    public func candidates(prefix: String, leadCap: Bool, allCaps: Bool = false, right: String = "",
                           onResult: @escaping ([String]) -> Void)
    public func onGlide(visited: [String], path: [GlidePoint], centers: [(Character, GlidePoint)],
                        keyWidth: Double, capsOn: Bool = false, capsLocked: Bool = false)
    // test seams
    public var now: () -> Double                           // ms clock
    public var schedule: (Double, @escaping () -> Void) -> Void   // delayed main-thread work
}

public protocol TypingAnalytics: AnyObject {   // every method has a no-op default
    func wordTyped(_ word: String, lang: String)
    func spellingFix(from: String, to: String, reverted: Bool)
    func wordReverted(from: String, to: String)
    func suggestionTaken(_ word: String, typedPrefixLen: Int)
    func snippet(_ key: String)
}
```

Threading: dictionary work runs in `host.background {}` and edits in `host.main {}`, the same
contract as Android. Results carry an epoch, so a result that arrives after more typing is
dropped. Host rules:
- `textBeforeCursor` may be truncated.
- `EditOp` lengths count Characters.
- Nothing is read, corrected or learned while `FieldInfo.isPrivate`.

The engine pushes `setWordState` after its own edits, such as a correction, a snippet or a
pick. It does not push it on every letter; read `currentPrefix` and `currentTail` instead.

## Lexicon (Lexicon/*.swift)

**Autocorrect** (Autocorrect.kt)
- Instance: `fixFor(_:ctx:allowEdit:)`, `contractionFor(_:ctx:)`, `correctionFor`,
  `candidatesFor(_:budget:keep:prev:)`, `fatFingerFix`, `isAdjSub`, `wordRank`, `applyDict()`,
  `activeWords()`, `wordSet()`, `noCorrectWords()`, `isProtected`.
- Settable inputs: `baseWords`, `packSource`, `userWords`, `noCorrect`, `dictPacks`,
  `acStrength`, `vernacularWords`, `vernacularActive`, `secondLanguageWords`, `userRules`,
  `extraTypos`, `protectedWords`, `followersOf`, `sessionNoCorrect`.
- Statics: `TYPO`, `DEFAULT_KEY_ADJ`, `MISSING_RANK`, `editDistCap`, `jsTrim`, `splitCsv`,
  `parseTypoMap`, `parseWordList`.
- Related types: `AcParams`, and `WordCtx` with `parse(_ before:_ word:_ breaker:)`.

**Contraction and casing rules**
- `ContractionPolicy`: `fixFor(_:prev:sentenceStart:prev2:)`, `fixForAllCaps`, `capitaliseI`,
  `ALWAYS`, `STEMS`.
- `ContractionRules`: the legacy map.
- `CasingRules`: `casingFixFor(_:prevWordSignal:)`, `microslopFor`, `isEligibleShape`,
  `parseTable`, `NEVER_RECASE`.

**NgramModel** reads `ngram_en.bin` byte-exactly against `DictBytes` (`dict_full_en.txt`).
- Statics: `parse(_:dictionary:)`.
- Instance: `contextOf(_:atFieldStart:)`, `rank(_:_:_:)`, `knows`, `hasBigram`, `idOf`, `text`,
  `word`, `caseKind`, `bos`, `comma`, `num`.

**NativeSuggest** is one instance per resource bundle: `NativeSuggest.forResources(r)`, or
`.shared`.
- Instance: `words()`, `dictionary()`, `ngramModel()`, `bigramFollowers`,
  `suggest(_:max:inputs:)`, `dictionaryScans`.
- Statics: `REST`, `matchCase`, `userWords(_ prefs:)`.
- Related type: `Inputs`.

**Glide**
- `GlideDecoder(centers: [(Character, GlidePoint)])`, also `init(keyCenters:)` taking a closure.
- `decode(_:_:)` and `scoreCandidates`.
- Settable inputs: `activeWords`, `baseWords`, `words2`, `wordIndex`, `wordRank`, `keyWidth`.
- Related types: `GlideGeometry`, `GlidePoint`, `ScoredGlideWord`, and `GlideCommitText`
  (`needsLeadSpace`, `needsTrailSpace`, `withUserRule(_:rules:shielded:)`).

**Dictionary assets**
- `DictAssets.pack(name, resources?)` and `DictAssets.lang(code, resources?)`.
- They read `dicts/pack_*.json` and `dicts/lang_*.json`.

**Storage**
- `JSONBlobFile`: a file-backed JSON string, cached by modification date.
  - `.vernacular(prefs:)` stores `AppGroup.directory(.vernacular)/learned_words.json`.
  - `.corrections(prefs:)` stores `AppGroup.directory(.corrections)/user_corrections.json`.
  - A legacy `learned_words` or `user_corrections` pref (for example, restored from an Android
    `.clackpad.json` backup) is moved into the file and then removed.
- `NativeVernacular(blob:exec:schedule:)` is the stateful learner.
- `VernacularStore` is static CRUD over the learned-words JSON, in Android's shape:
  `{"_offApps":[...],"_pairs":{"en":{"a b":3}},"en":{"word":3},"en@pkg":{...}}`.
  - Functions that take a store: `bucket`, `putBucket`, `pairBucket`, `putPairBucket`,
    `promotedWords`, `words`, `wordsForApp`, `pairs`, `purgeWord`, `purgePair`,
    `clearAllPairs`, `offApps`, `isPaused`, `togglePause`, `resumeApp`,
    `isAttestedReduplication`.
  - Functions that take a blob: `load`, `save`, `list`, `forget`, `forgetAll`, `exportJSON`,
    `mergeImport`, `extractLearnedWordsBlob`.

**User corrections**
- `UserCorrections`: `clean`, `pair`, `parse` (returns `OrderedRules`), `toJson`, `sanitize`,
  `isCanonical`, `check`, `with`, `without`, `load(blob)`, `save(blob, rules)`.
- The never-correct list: `neverWords(prefs)`, `addNever(prefs, w)`, `removeNever(prefs, w)`.

**Other**
- `NeverCorrectStats`: the `no_correct_stats` pref.
- `VernacularGuard`: `aiVernacularGuard`, `deterministicProofread`, `proofreadWouldChange`,
  `diffWords`, `tokenizeWs`.
- `LangGuess`: `of`, `script`, `label`.
- `OrderedJSONObject` and `OrderedJSONArray`: insertion-ordered JSON with the
  `org.json` `toString` shape.

## Typing helpers (Typing/*.swift)

- `FieldCaps`: `request(for: FieldInfo)`, `wants`, `rearmsMidWord`, `fixesLoneI`,
  `capitalisesEveryLetter`, `glideCase`, and the `CAP_*` constants (Android's bit values).
- `WordPrefixRules`, `AutoPair`, `CodeMode`, `SafeMathEval`, `TypingConstants`.
- `SmartActionDetector`: `detect`, `uri`, `matchSelectedPhone`, `appLaunchChips`.
- `SmartPasteText`: `clean` and `stripTrackingParams`.
- `KeyboardLayout`: moved here unchanged.
- `ScrubDeleteMath` is the board agent's (`Layout/BoardMachines.swift`); the typing copy was
  removed.
