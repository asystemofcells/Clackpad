# Typing parity log

"Ported" means the Swift code follows the Kotlin source line by line and the matching Kotlin
unit tests were ported to XCTest and pass on Linux. Nothing here has been checked on a device.
Tests are in `ios/Tests/ClackpadCoreTests/Typing/`: 483 tests (1,059 in the whole package), all passing in the full package
with `swift test`.

Engine tests ported: every case of NativeTypingEngineTest.kt that does not need Android views is now
in XCTest (the earlier port folded or skipped about half). The `EngineParity*Tests.swift` files hold the
second pass: corrections and reverts (`EngineParityCorrectionTests`), the candidate pipeline and AI
prediction (`EngineParityCandidatesTests`), glide pass, second language and My corrections in the engine
(`EngineParityGlideLangTests`), plus full ports of CasingRulesTest and ContractionRulesTest
(`EngineParityRulesTests`), and the Layout folder has full ports of KeyLayoutsTest, PortraitLayoutTest (the
hand-derived geometry vectors) and the rest of PortraitKeyPlanTest (`EngineParityLayoutTests`,
`EngineParityPortraitKeyPlanTests`). The Kotlin tests for NativeSuggest, GlideDecoder, Autocorrect, NativeVernacular,
VernacularStore, WordPrefixRules, FieldCaps, CodeMode and AutoPair were checked case by case against the
earlier Swift tests and are covered there (several Kotlin cases share one Swift test). Two adaptations:
the 4 s revert-window test moves the injectable `now` clock instead of sleeping, and the Kotlin
`SharedPreferences` fixtures become the engine's own `Prefs` store. No parity bugs were found in this pass.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Word finalising: dictionary autocorrect, strength gentle/balanced/aggressive, typo map, noisy-channel scoring | NativeTypingEngine.kt, Autocorrect.kt | ported | Float/Double mixing and the sorted-trie search match the Kotlin. AutocorrectTest is ported (49 cases). |
| Contraction restore (dont → don’t, context rules for ill, its, lets, id, shed, wed) | ContractionPolicy.kt, ContractionRules.kt | ported | ContractionPolicyTest is ported, including the shipped-asset checks. |
| Split "i 'm" and lone-i fixes | NativeTypingEngine.kt, NativeKeyboardView.fixLoneI | ported | The view's lone-i rule now lives in the engine (`fixLoneI`, `commitKey`). |
| Casing fixes and Microslop | CasingRules.kt | ported | `casing_en.txt` is read through Resources. |
| Pending-choice chip, revert on tap, revert on backspace, revert window, never-correct learning | NativeTypingEngine.kt | ported | The 4 s window and the 900 ms noted state go through the injectable `schedule` and `now`. |
| Staleness guards (epoch, text moved on) | NativeTypingEngine.kt | ported | |
| Private, never-learn, code, address and no-suggestion fields | NativeTypingEngine.onFieldStart | adapted | There is no host package on iOS (`hostApp` is ""). `FieldInfo.isPrivate` (secure entry) means nothing is read or learned. Code and address fields come from `FieldInfo.isRawText` / `codeApp`. |
| Field capitalisation request | FieldCaps.kt | adapted | `FieldCaps.request(for: FieldInfo)` maps UIKit's `autocapitalizationType` and keyboard type onto Android's CAP_* bits; the rest of FieldCaps is ported unchanged. |
| Board word bookkeeping: prefix, lead capital, 16-char tail, right fragment, auto-space after a comma, autocap from the tail | NativeKeyboardView.kt (commit, fireKey), WordPrefixRules | adapted | On Android this lived in the view. On iOS the engine owns it (`onChar`, `onSpace`, `onEnter`, `onBackspace`), so the controller stays thin. `setWordState` is not pushed on every letter. |
| Suggestion strip candidates: n-gram model, bigram leads, vernacular pairs, user words, lang2 interleave, REST list | NativeTypingEngine.candidates, NativeSuggest.kt, NgramModel.kt | ported | `ngram_en.bin` is parsed byte-exactly and checked against the dictionary CRC. NgramModelTest (25) and NativeSuggestTest are ported against the real assets. |
| AI next-word prediction in the strip | NativeTypingEngine.candidates | ported | Goes through `EngineHost.aiPredict`. The base list is posted first. |
| Smart action chips (Call, Email, Calendar, Maps) | SmartActionDetector.kt | ported | URIs keep Android's shapes; the controller maps them to iOS URLs. Named `SmartActionDetector` in Typing/. The controller has its own `SmartActionDetect`, which duplicates it. |
| Smart paste (tracking-parameter strip) | keyboard.html cleanPasteText | ported | `SmartPasteText.clean`, used by `paste()` / `smartPaste()`. |
| Auto-pair brackets and quotes, empty-pair backspace | AutoPair.kt | ported | AutoPairTest is ported. |
| Double space → full stop | NativeTypingEngine.onSpaceKey | ported | |
| Snippets with a {cursor} marker | NativeTypingEngine.onSpaceKey | ported | |
| Enter: list continue, numbered lists, auto-indent | NativeTypingEngine.onEnterKey | ported | |
| Inline calculator and unit conversion | NativeTypingEngine.onCalcTrigger, SafeMathEval | ported | The result format follows Java's `Double.toString` for the plain decimals the calculator produces; exotic exponents are approximated. |
| Glide typing: decoder, scoring, rank gates, apostrophe words, second-language pass | GlideDecoder.kt, GlideGeometry | ported | Scores are bit-exact with the JavaScript and Kotlin values (GlideDecoderTest, 29 cases). |
| Glide stroke capture: visited keys from raw points, deliberateness gate | NativeKeyboardView.glideSample / noteGlideVisit | adapted | The iOS board sends raw points (`onGlide(points:keyCenters:)`). The engine derives the visited keys by nearest centre with interpolation. Key width defaults to the median nearest-neighbour distance. Android's rect-based capture is not reproduced. |
| Glide real-word decode | GlideRealWordDecodeTest | adapted | Run on a synthetic staggered QWERTY grid instead of the measured Android view: all 20 words decode, clean and noisy. |
| Glide commit: lead/trail space, case, alternatives row, one-backspace undo, user rules | NativeTypingEngine.onGlide, GlideCommitText.kt | ported | |
| Vernacular learning (words and pairs, promotion, eviction, debounced save, per-app pause) | NativeVernacular.kt, VernacularStore.kt | adapted | Stored in `AppGroup.directory(.vernacular)/learned_words.json` in Android's JSON shape, with the legacy pref migrated in. Per-app buckets and pause keep their logic but never fire, because iOS gives no host bundle id (`hostApp` is ""). |
| AI proofread vernacular guard and deterministic proofread | VernacularGuard.kt | ported | Java regex classes are spelled out as ASCII. |
| My corrections (user rules), never-correct list and stats | UserCorrections.kt, NeverCorrectStats.kt | adapted | Rules are stored in `AppGroup.directory(.corrections)/user_corrections.json`; the legacy pref is migrated in. PrefSanitizer and the Settings CorrectionRows are not typing code (settings agent). |
| Second language (lang2) toggle, dictionary shield, interleave | NativeTypingEngine.applyLangSwitch, DictAssets.kt | ported | |
| Language guess for the Wordbook | LangGuess.kt | adapted | Script detection uses Unicode block ranges, because `Character.UnicodeScript` is not available in Foundation. |
| Dictionary packs (tech, slang, names) | DictAssets.kt | ported | |
| Speech echo | NativeTypingEngine | ported | Goes through `EngineHost.speak`. |
| Analytics hooks and boost | NativeTypingEngine (analytics calls) | ported | `TypingAnalytics` protocol; the controller wires it to `AnalyticsHooks`. |
| Backspace scrub maths | ScrubDeleteMath.kt | ported (board agent) | The typing copy was removed because it duplicated the board agent's. |
| Auto-translate boundary | AutoTranslateBoundary.kt | not in typing | Covered by the controller's `AutoTranslate`. The engine fires `onTypingBoundary`. |
| Multi-language dictionary merge | Dict.kt, DictMerge.kt, MultiLangDict.kt | not in typing | These are the define and dictionary data, owned by the data agent. |
| Code-mode keywords and symbols | CodeMode.kt | ported | |
