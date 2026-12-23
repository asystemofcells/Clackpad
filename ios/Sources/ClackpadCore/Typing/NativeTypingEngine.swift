import Foundation

/// Analytics sink for the engine (AnalyticsCollector's typing calls). All methods optional.
public protocol TypingAnalytics: AnyObject {
    func wordTyped(_ word: String, lang: String)
    func spellingFix(from: String, to: String, reverted: Bool)
    func wordReverted(from: String, to: String)
    func suggestionTaken(_ word: String, typedPrefixLen: Int)
    func snippet(_ key: String)
}

public extension TypingAnalytics {
    func wordTyped(_ word: String, lang: String) {}
    func spellingFix(from: String, to: String, reverted: Bool) {}
    func wordReverted(from: String, to: String) {}
    func suggestionTaken(_ word: String, typedPrefixLen: Int) {}
    func snippet(_ key: String) {}
}

/// The native typing engine: port of `NativeTypingEngine.kt` (autocorrect + revert, casing,
/// contractions, vernacular, double-space period, snippets, list continue / auto-indent, inline
/// calculator, glide commit and alternatives, suggestions with the n-gram model) PLUS the typing
/// half of `NativeKeyboardView.commit` / `fireKey` / `acceptSuggestion` (the word prefix, lead
/// cap, 16-char tail mirror, the word after the caret, fixLoneI, auto-space after a comma,
/// autocap) and the `HorizKeebService` listener edits. On Android those three lived in the view,
/// the service and the engine; on iOS the controller just forwards board events here.
///
/// Lengths in `EditOp`s and `textBeforeCursor(n)` count Characters (contract), where Android
/// counted UTF-16 units.
public final class NativeTypingEngine {
    // MARK: companion

    public struct LangSwitchDecision: Equatable {
        public let newLang2: String?
        public let flashMessage: String
    }

    public static let LANG2_CODES = TypingConstants.LANG2_CODES
    public static let LANG_NAMES = TypingConstants.LANG_NAMES

    public static func decideLangSwitch(currentLang2: String, lastLang2: String) -> LangSwitchDecision {
        let cur = currentLang2.isEmpty ? "off" : currentLang2
        if cur != "off" { return LangSwitchDecision(newLang2: "off", flashMessage: "Suggestions: English only") }
        let next = lastLang2
        guard !next.isEmpty, let name = LANG_NAMES[next] else {
            return LangSwitchDecision(newLang2: nil, flashMessage: "Pick a second language in Clackpad Config")
        }
        return LangSwitchDecision(newLang2: next, flashMessage: "Suggestions: English + \(name)")
    }

    static let CTX_WINDOW = 64
    static let REVERT_WINDOW_MS = 4000.0
    static let NOTED_CLEAR_MS = 900.0
    static let DBLSP_TAIL = 12
    static let POST_EDIT_TAIL_READ = 24
    static let CONTEXT_READ = 100
    /// NativeKeyboardView.TAIL_MAX
    public static let TAIL_MAX = 16
    static let MID_WORD_READ = 32
    static let PAIR_TRIGGER_CHARS: Set<Character> = ["(", ")", "[", "]", "{", "}", "\""]
    static let MID_I_SUFFIX: Set<String> = ["m", "ll", "ve", "d"]
    static let I_CONTRACTION_SUFFIX: Set<String> = ["m", "ll", "ve", "d"]
    static let GLIDE_MAX_SAMPLES = 2048
    static let GLIDE_INTERP_STEP = 0.33
    static let GLIDE_MAX_INTERP = 64
    static let GLIDE_SNAP_RADIUS = 1.1

    // MARK: collaborators

    private weak var weakHost: EngineHost?
    var host: EngineHost { weakHost ?? NullEngineHost.shared }
    let resources: Resources
    let suggest: NativeSuggest
    let correctionsBlob: JSONBlobFile

    public let autocorrect = Autocorrect()
    public let vern: NativeVernacular
    private lazy var casingRules = CasingRules(table: CasingRules.parseTable(resources.text("casing_en.txt") ?? ""))
    private var casingPrevSignal = false

    public weak var analytics: TypingAnalytics?
    /// AnalyticsBoost.matches(prefix, n) when the user opted in to boosting their frequent words.
    public var analyticsBoost: ((String, Int) -> [String])?
    /// Fired after every word boundary with the board tail (the auto-translate hook).
    public var onTypingBoundary: ((String) -> Void)?
    /// Fired whenever the tail re-arms / disarms sentence autocap.
    public var onAutoCapChanged: ((Bool) -> Void)?
    /// The smart-action chip for the text before the caret (nil = none); while one shows the strip has no words.
    public var onSmartAction: ((SmartActionDetector.Match?) -> Void)?
    /// The text of a chip the user dismissed (not offered again).
    public var smartChipDismissedText = ""
    /// Caps lock on the board (completions are shown in capitals).
    public var capsLocked = false

    /// Wall clock in milliseconds (test seam).
    public var now: () -> Double = { Date().timeIntervalSince1970 * 1000 }
    /// Run `block` on the main thread after `ms` milliseconds (test seam).
    public var schedule: (Double, @escaping () -> Void) -> Void = { ms, block in
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(Int(ms)), execute: block)
    }

    // MARK: prefs-derived state

    public private(set) var autocorrectOn = true
    public private(set) var acStrength = "balanced"
    public private(set) var dictPacks = ""
    public private(set) var userWords = ""
    public private(set) var noCorrect = ""
    private var userCorrectionsRaw: String?
    public private(set) var autocap = true
    public private(set) var fieldCapsRequest = FieldCaps.DEFAULT
    public private(set) var dblSpaceOn = true
    public private(set) var autoPairOn = true
    public private(set) var speechEcho = "off"
    public private(set) var swipeAcross = "glide"
    public private(set) var lang2 = "off"
    public private(set) var privateMode = false
    public private(set) var neverLearnField = false
    public private(set) var contractionsOnlyField = false
    public private(set) var codeField = false
    public private(set) var rawTextField = false
    private var verbatimField: Bool { codeField || rawTextField }
    public private(set) var inlineCalcOn = true
    public private(set) var listContinueOn = true
    public private(set) var autoIndentOn = true
    public private(set) var fixCasingOn = true
    public private(set) var microslopOn = true
    private var smartChipsOn = true
    private var smartPasteOn = true
    private var snippets: [(k: String, v: String)] = []
    private var currentPkg = ""
    private var prefsRef: Prefs?

    // MARK: engine state

    public private(set) var epoch = 0
    struct LastAc: Equatable { let from: String; let to: String; let atMs: Double; let atEpoch: Int }
    private var lastAc: LastAc?
    private var acCommaTail = false
    private var lastFixWasTypo = false
    public private(set) var pendingChoice: PendingChoice?
    private var dblSpaceMark: String?
    public private(set) var glideAlternatives: GlideAlternatives?

    private var baseWordsLoaded = false
    private var dictDirty = true
    private struct DictInputsSignature: Equatable {
        let acStrength: String, dictPacks: String, userWords: String, noCorrect: String, lang2: String
        let vernacularOn: Bool, vernacularPairsOn: Bool
    }
    private var lastDictInputs: DictInputsSignature?
    private let dictLock = NSRecursiveLock()
    private var packCache: [String: [String]] = [:]
    private var lang2Cache: [String: [String]] = [:]
    private var lang2Loaded: String?
    private var lang2Words: [String] = []
    private var analyticsPersonal: Set<String> = []
    private var analyticsLang2Only: Set<String> = []

    // glide
    private var lastGlideOut = ""
    private var lastGlideTrail = " "
    private var glideChainStart = 0
    private var glideChainEnd = -1
    private struct GlideUndo { let word: String; let lead: String; let epoch: Int }
    private var glideUndo: GlideUndo?
    private var glideDeleted = false
    private var glideDeletedEpoch = 0
    private var glideTables: (list: Int, index: [String: [String]], rank: [String: Int])?

    // board mirror (NativeKeyboardView)
    public private(set) var currentPrefix = ""
    public private(set) var prefixLeadCap = false
    public private(set) var currentTail = ""
    public private(set) var rightFragment = ""
    public private(set) var lastWord = ""
    private var lastAutoCap: Bool?
    private var suggestGen = 0

    /// `vernacularBlob` / `correctionsBlob` default to the App Group files.
    public init(resources: Resources = .shared, host: EngineHost,
                vernacularBlob: JSONBlobFile? = nil, correctionsBlob: JSONBlobFile? = nil) {
        self.resources = resources
        self.weakHost = host
        self.suggest = NativeSuggest.forResources(resources)
        self.correctionsBlob = correctionsBlob ?? .corrections()
        let h = host
        self.vern = NativeVernacular(blob: vernacularBlob ?? .vernacular(), exec: { [weak h] block in
            if let h { h.background(block) } else { block() }
        })
    }

    // MARK: prefs and field

    public func applyPrefs(_ p: Prefs) {
        autocorrectOn = p.bool("autocorrect_on", true)
        acStrength = p.string("ac_strength", "balanced")
        userWords = p.string("user_words", "")
        noCorrect = p.string("no_correct", "")
        if p.contains(UserCorrections.KEY) && p.optionalString(UserCorrections.KEY) == nil { p.remove(UserCorrections.KEY) }
        let rawRules = correctionsBlob.read("")
        if rawRules != userCorrectionsRaw {
            userCorrectionsRaw = rawRules
            autocorrect.userRules = UserCorrections.parse(rawRules).dictionary
        }
        dictPacks = [p.bool("dict_tech", false) ? "tech" : nil, p.bool("dict_slang", false) ? "slang" : nil,
                     p.bool("dict_names", false) ? "names" : nil].compactMap { $0 }.joined(separator: ",")
        autocap = p.bool("autocap_on", true)
        dblSpaceOn = p.bool("dblspace_on", true)
        autoPairOn = p.bool("auto_pair", true)
        speechEcho = p.string("speech_echo", "off")
        swipeAcross = p.string("swipe_across", "glide")
        lang2 = p.string("lang2", "off")
        vern.enabled = p.bool("vernacular_on", true)
        vern.pairsEnabled = p.bool("vernacular_pairs_on", true)
        inlineCalcOn = p.bool("inline_calc", true)
        listContinueOn = p.bool("list_continue", true)
        autoIndentOn = p.bool("auto_indent", true)
        fixCasingOn = p.bool("fix_casing", true)
        microslopOn = p.bool("microslop", true)
        smartChipsOn = p.bool("smart_chips", true)
        smartPasteOn = p.bool("smart_paste", true)
        snippets = NativeTypingEngine.parseSnippets(p.string("snippets", ""))
        prefsRef = p
        let sig = DictInputsSignature(acStrength: acStrength, dictPacks: dictPacks, userWords: userWords, noCorrect: noCorrect,
                                      lang2: lang2, vernacularOn: vern.enabled, vernacularPairsOn: vern.pairsEnabled)
        if sig != lastDictInputs {
            dictDirty = true
            lastDictInputs = sig
        }
    }

    /// Android's `onFieldStart(pkg, neverLearn, priv, capsRequest, code, rawText, noSuggestionsOnly)`.
    public func onFieldStart(pkg: String, neverLearn: Bool, priv: Bool, capsRequest: Int = FieldCaps.DEFAULT, code: Bool = false,
                             rawText: Bool = false, noSuggestionsOnly: Bool = false) {
        fieldCapsRequest = capsRequest & FieldCaps.MASK
        currentPkg = pkg
        neverLearnField = neverLearn
        privateMode = priv
        contractionsOnlyField = noSuggestionsOnly && neverLearn && !priv
        codeField = code
        rawTextField = rawText
        lastAc = nil
        dblSpaceMark = nil
        casingPrevSignal = false
        invalidateInFlight()
        let newLang = lang2 != "off" ? lang2 : "en"
        if baseWordsLoaded {
            host.background { [self] in
                vern.flushAndSave()
                vern.lang = newLang
                vern.app = pkg
                vern.sensitive = neverLearn
                vern.rebind()
            }
        } else {
            vern.lang = newLang
            vern.app = pkg
            vern.sensitive = neverLearn
        }
    }

    /// iOS field start: derives Android's flags from `FieldInfo` (hostApp is "" on iOS: one
    /// bucket for every app), then resyncs the board mirror from the text before the caret.
    /// `neverLearnApp` / `forceIncognitoApp` / `codeApp` are the per-app privacy rules.
    public func onFieldStart(_ field: FieldInfo, neverLearnApp: Bool = false, forceIncognitoApp: Bool = false, codeApp: Bool = false) {
        let priv = field.isPrivate || forceIncognitoApp
        let neverLearn = priv || field.noSuggestions || neverLearnApp
        onFieldStart(pkg: field.hostApp, neverLearn: neverLearn, priv: priv, capsRequest: FieldCaps.request(for: field),
                     code: codeApp, rawText: field.isRawText, noSuggestionsOnly: field.noSuggestions && !neverLearnApp)
        let before = priv ? "" : host.textBeforeCursor(80)
        resetBoard(before: before)
    }

    /// The caret moved without us (tap in the text, the host app edited the field).
    public func onCaretMovedExternally() {
        lastAc = nil
        dblSpaceMark = nil
        invalidateInFlight()
        let before = privateMode ? "" : host.textBeforeCursor(80)
        resetBoard(before: before)
    }

    /// NativeKeyboardView.onCursorMovedExternally + HorizKeebService.seedWordAroundCaret.
    private func resetBoard(before: String) {
        currentPrefix = ""
        rightFragment = ""
        prefixLeadCap = false
        currentTail = TypingText.takeLast(before, NativeTypingEngine.TAIL_MAX)
        autoCapFromTail()
        onPrefixChanged("")
        seedWordAroundCaret(before)
    }

    private func seedWordAroundCaret(_ before: String) {
        guard let l = before.utf16.last, WordPrefixRules.isWordChar(l) else { return }
        if privateMode || neverLearnField { return }
        let right = WordPrefixRules.rightWordOf(host.textAfterCursor(NativeTypingEngine.MID_WORD_READ))
        if right.isEmpty { return }
        let left = WordPrefixRules.leftWordOf(before)
        if left.isEmpty { return }
        currentPrefix = left.lowercased()
        prefixLeadCap = TypingText.firstIsUpper(left)
        lastWord = currentPrefix
        rightFragment = right
        onPrefixChanged(currentPrefix)
    }

    public func toggleVernPauseHere() -> Bool {
        ensureEngine()
        return vern.togglePauseHere()
    }

    public func onCharTyped(_ ch: String) { invalidateInFlight() }
    public func bumpEpoch() { invalidateInFlight() }
    public func onOrdinaryBackspace() { dblSpaceMark = nil }

    private func invalidateInFlight() {
        epoch += 1
        clearPendingChoice(notify: true)
        clearGlideAlternatives(notify: true)
    }

    private func clearPendingChoice(notify: Bool) {
        if pendingChoice == nil { return }
        pendingChoice = nil
        if notify { host.setPendingChoice(nil) }
    }

    // MARK: dictionary

    func ensureEngine() {
        dictLock.lock(); defer { dictLock.unlock() }
        if baseWordsLoaded && !dictDirty { return }
        if !baseWordsLoaded {
            autocorrect.baseWords = suggest.words()
            autocorrect.extraTypos = Autocorrect.parseTypoMap(resources.text("typo_map_en.txt") ?? "")
            autocorrect.protectedWords = Autocorrect.parseWordList(resources.text("chat_words_en.txt") ?? "")
                .union(Autocorrect.parseWordList(resources.text("loan_words_en.txt") ?? ""))
            let s = suggest
            autocorrect.followersOf = { prev in s.bigramFollowers(prev) }
            vern.load()
            baseWordsLoaded = true
        }
        if dictDirty {
            dictDirty = false
            autocorrect.acStrength = acStrength
            autocorrect.dictPacks = dictPacks
            autocorrect.userWords = userWords
            autocorrect.noCorrect = noCorrect
            autocorrect.packSource = loadPacks(dictPacks)
            syncLang2()
            autocorrect.vernacularWords = vern.promoted()
            autocorrect.vernacularActive = !vern.appOff()
            autocorrect.applyDict()
            vern.wordSet = autocorrect.wordSet()
            refreshAnalyticsSets()
        }
    }

    private func syncLang2() {
        if lang2 == lang2Loaded { return }
        let code = lang2
        let words: [String]
        if code == "off" || !NativeTypingEngine.LANG2_CODES.contains(code) {
            words = []
        } else if let c = lang2Cache[code] {
            words = c
        } else {
            words = NativeTypingEngine.jsonWordArray(resources.text("dicts/lang_\(code).json"))
            lang2Cache[code] = words
        }
        lang2Words = words
        autocorrect.secondLanguageWords = Set(words)
        lang2Loaded = code
    }

    static func jsonWordArray(_ text: String?) -> [String] {
        guard let text, let arr = try? OrderedJSONArray(string: text) else { return [] }
        return (0..<arr.length).map { arr.optString($0, "") }.filter { !$0.isEmpty }
    }

    private func loadPacks(_ csv: String) -> [String: [String]] {
        for n in Autocorrect.splitCsv(csv) where packCache[n] == nil {
            packCache[n] = NativeTypingEngine.jsonWordArray(resources.text("dicts/pack_\(n).json"))
        }
        return packCache
    }

    public func applyLangSwitch(_ newLang2: String) {
        ensureEngine()
        dictLock.lock(); defer { dictLock.unlock() }
        vern.flushAndSave()
        lang2 = newLang2
        vern.lang = newLang2 != "off" ? newLang2 : "en"
        vern.rebind()
        syncLang2()
        refreshAnalyticsSets()
        autocorrect.vernacularWords = vern.promoted()
        autocorrect.vernacularActive = !vern.appOff()
        autocorrect.applyDict()
        vern.wordSet = autocorrect.wordSet()
        if let p = prefsRef {
            p.set("lang2", newLang2)
            if newLang2 != "off" { p.set("lang2_last", newLang2) }
            lastDictInputs = DictInputsSignature(acStrength: acStrength, dictPacks: dictPacks, userWords: userWords, noCorrect: noCorrect,
                                                 lang2: lang2, vernacularOn: vern.enabled, vernacularPairsOn: vern.pairsEnabled)
        }
    }

    private func applyVernPromotion(_ obs: NativeVernacular.Observation) {
        guard obs.learned, let w = obs.promotedNow else { return }
        dictLock.lock()
        autocorrect.vernacularWords = vern.promoted()
        autocorrect.vernacularActive = !vern.appOff()
        autocorrect.applyDict()
        vern.wordSet = autocorrect.wordSet()
        dictLock.unlock()
        host.main { [self] in host.flash("Learned \u{201C}\(w)\u{201D}") }
    }

    // MARK: analytics

    private func refreshAnalyticsSets() {
        var personal = Set(autocorrect.vernacularWords)
        for w in NativeSuggest.splitUserWordsAll(userWords) where !w.isEmpty { personal.insert(w.lowercased()) }
        analyticsPersonal = personal
        let l2 = autocorrect.secondLanguageWords
        if l2.isEmpty { analyticsLang2Only = [] } else {
            var overlap = Set<String>()
            for w in autocorrect.baseWords where l2.contains(w) { overlap.insert(w) }
            analyticsLang2Only = l2.subtracting(overlap)
        }
    }

    private func analyticsLang(_ word: String) -> String {
        LangGuess.of(word, isEnglish: { [self] in autocorrect.wordSet().contains($0) && !analyticsPersonal.contains($0) && !analyticsLang2Only.contains($0) },
                     lang2: lang2, isLang2: { [self] in analyticsLang2Only.contains($0) })
    }

    private func analyticsWord(_ word: String) {
        guard let a = analytics else { return }
        a.wordTyped(word, lang: analyticsLang(word))
    }

    private func noteRevert(_ from: String, _ to: String) {
        if !lastFixWasTypo { return }
        analytics?.spellingFix(from: from.lowercased(), to: to.lowercased(), reverted: true)
        analytics?.wordReverted(from: from.lowercased(), to: to.lowercased())
    }

    public func analyticsSuggestionPicked(_ word: String, typedPrefixLen: Int) {
        analytics?.suggestionTaken(word, typedPrefixLen: typedPrefixLen)
        let w = Autocorrect.kotlinTrim(word).lowercased()
        if !w.isEmpty { analyticsWord(w) }
    }

    // MARK: word boundary: corrections

    private enum FixKind { case typo, casing, microslop }

    static func isSimpleLower(_ w: String) -> Bool { !w.isEmpty && w.utf16.allSatisfy { $0 >= 97 && $0 <= 122 } }
    /// `^i['’](m|ll|ve|d)$`
    static func isLowerIContraction(_ w: String) -> Bool { ContractionPolicy.capitaliseI(w) != nil && w.hasPrefix("i") }

    public func onWordFinalised(_ word: String, breaker: String) {
        clearPendingChoice(notify: true)
        clearGlideAlternatives(notify: true)
        if speechEcho == "word" { host.speak(word) }
        if privateMode || (neverLearnField && !contractionsOnlyField) { return }
        let contractionsOnly = neverLearnField
        let wl = word.utf16.count
        let eligibleForCorrection = autocorrectOn && !verbatimField && wl >= 2 && NativeTypingEngine.isSimpleLower(word)
        let eligibleForCasing = !verbatimField && !contractionsOnly && wl >= 2 && NativeTypingEngine.isSimpleLower(word)
        let lowerIContraction = !verbatimField && NativeTypingEngine.isLowerIContraction(word)
        let iSuffixMayFire = !verbatimField && NativeTypingEngine.I_CONTRACTION_SUFFIX.contains(word)
        let myEpoch = epoch
        let casingMayFire = eligibleForCasing && (fixCasingOn || microslopOn)
        let before = (eligibleForCorrection || casingMayFire || lowerIContraction || iSuffixMayFire) ? host.textBeforeCursor(NativeTypingEngine.CTX_WINDOW) : ""
        let tail = (breaker == "," && before.hasSuffix(", ")) ? ", " : breaker
        let splitI = iSuffixMayFire ? loneIBeforeApostrophe(before, word, tail) : nil
        let token = splitI.map { $0 + word } ?? word
        let expectSuffix = token + tail
        let wordCtx: WordCtx? = before.isEmpty ? nil : WordCtx.parse(before, token, tail)
        let gluedToken = wordCtx?.joined == true
        host.background { [self] in
            ensureEngine()
            var fix: String?
            var kind = FixKind.typo
            let casingBlocked = eligibleForCasing && (autocorrect.noCorrectWords().contains(word) || autocorrect.sessionNoCorrect.contains(word))
            let casingOk = eligibleForCasing && !casingBlocked && !gluedToken
            if casingOk && microslopOn, let m = casingRules.microslopFor(word) { fix = m; kind = .microslop }
            if fix == nil && casingOk && fixCasingOn, let c = casingRules.casingFixFor(word, prevWordSignal: casingPrevSignal) { fix = c; kind = .casing }
            if casingOk { casingPrevSignal = casingRules.isCasingEntry(word) }
            if fix == nil && (lowerIContraction || splitI != nil) && !gluedToken && !autocorrect.isProtected(token),
               let c = ContractionPolicy.capitaliseI(token) { fix = c; kind = .casing }
            if fix == nil && eligibleForCorrection {
                if contractionsOnly { fix = autocorrect.contractionFor(word, ctx: wordCtx ?? .NONE) }
                else if let wc = wordCtx { fix = autocorrect.fixFor(word, ctx: wc) }
                else { fix = autocorrect.fixFor(word, ctx: .NONE, allowEdit: false) }
                if fix == word { fix = nil }
            }
            guard let f = fix, !f.isEmpty else {
                if !contractionsOnly {
                    analyticsWord(word)
                    applyVernPromotion(vern.observe(word))
                }
                return
            }
            host.main { [self] in applyCorrection(myEpoch, word, tail, expectSuffix, f, kind) }
        }
    }

    private func loneIBeforeApostrophe(_ before: String, _ suffix: String, _ tail: String) -> String? {
        let b = Array(before.utf16)
        let end = b.count - tail.utf16.count - suffix.utf16.count
        if end < 2 { return nil }
        let ap = b[end - 1]
        if (ap != 0x27 && ap != 0x2019) || b[end - 2] != 0x69 { return nil }
        if end >= 3 {
            let c = b[end - 3]
            if TextUnits.isLetterOrDigit(c) || c == 0x27 || c == 0x2019 { return nil }
        }
        return String(decoding: b[(end - 2)..<end], as: UTF16.self)
    }

    private func applyCorrection(_ myEpoch: Int, _ word: String, _ breaker: String, _ expectSuffix: String, _ fix: String, _ kind: FixKind) {
        if myEpoch != epoch { analyticsWord(word); return }
        let probe = host.textBeforeCursor(expectSuffix.count)
        if !TypingText.eqIgnoreCase(probe, expectSuffix) { analyticsWord(word); return }
        let orig = TypingText.dropLast(probe, breaker.count)
        if kind == .casing && !CasingRules.isEligibleShape(orig) { analyticsWord(word); return }
        let allCap = orig.utf16.count > 1 && orig == orig.uppercased()
        let leadCap = TypingText.firstIsUpper(orig)
        let out: String
        switch kind {
        case .casing, .microslop: out = fix
        case .typo: out = allCap ? fix.uppercased() : (leadCap ? TypingText.capFirst(fix) : fix)
        }
        if out == orig { analyticsWord(word); return }
        lastFixWasTypo = kind == .typo
        if lastFixWasTypo { analytics?.spellingFix(from: orig.lowercased(), to: out.lowercased(), reverted: false) }
        analyticsWord(out.lowercased())
        host.apply([.replace(before: expectSuffix.count, text: out + breaker)])
        host.feedback("autocorrect")
        setWordState(prefix: "", tail: out + breaker)
        if breaker == " " { dblSpaceMark = TypingText.takeLast(out + breaker, NativeTypingEngine.DBLSP_TAIL) }
        lastAc = LastAc(from: orig, to: out, atMs: now(), atEpoch: epoch)
        acCommaTail = breaker == ", "
        let choice = PendingChoice(from: orig, to: out)
        pendingChoice = choice
        host.setPendingChoice(choice)
        clearGlideAlternatives(notify: true)
    }

    public func onPendingChoiceTap(keepTyped: Bool) {
        guard let pc = pendingChoice else { return }
        if !keepTyped {
            clearPendingChoice(notify: true)
            host.feedback("suggest")
            return
        }
        revertChoice(pc)
    }

    private func tailAfter(_ to: String) -> String? {
        let probe = host.textBeforeCursor(to.count + 2)
        if acCommaTail && probe.hasSuffix(to + ", ") { return ", " }
        if probe.hasSuffix(to + " ") { return " " }
        if probe == to { return "" }
        return nil
    }

    private func revertChoice(_ pc: PendingChoice) {
        guard let tail = tailAfter(pc.to) else {
            clearPendingChoice(notify: true)
            return
        }
        let removeLen = pc.to.count + tail.count
        let restore = pc.from + tail
        host.apply([.replace(before: removeLen, text: restore)])
        let w = pc.from.lowercased()
        autocorrect.sessionNoCorrect.insert(w)
        host.addNeverCorrectWord(w)
        host.feedback("del")
        setWordState(prefix: tail.isEmpty ? w : "", tail: restore)
        epoch += 1
        noteRevert(pc.from, pc.to)
        var noted = pc
        noted.picked = true
        pendingChoice = noted
        host.setPendingChoice(noted)
        schedule(NativeTypingEngine.NOTED_CLEAR_MS) { [weak self] in
            guard let self, let cur = self.pendingChoice else { return }
            if cur.picked && cur.to == noted.to && cur.from == noted.from {
                self.pendingChoice = nil
                self.host.setPendingChoice(nil)
            }
        }
        observeRevertedWordHard(w)
    }

    /// The host put a corrected word back in the document itself (macOS restores the exact text it
    /// replaced). Learns from it exactly as `onPendingChoiceTap(keepTyped: true)` does.
    public func learnReverted(from: String, to: String) {
        let w = from.lowercased()
        autocorrect.sessionNoCorrect.insert(w)
        host.addNeverCorrectWord(w)
        clearPendingChoice(notify: true)
        lastAc = nil
        epoch += 1
        noteRevert(from, to)
        observeRevertedWordHard(w)
    }

    private func observeRevertedWordHard(_ word: String) {
        host.background { [self] in
            ensureEngine()
            let obs1 = vern.observe(word, trackPair: true)
            let obs2 = vern.observe(word, trackPair: false)
            applyVernPromotion(obs2.promotedNow != nil ? obs2 : obs1)
        }
    }

    // MARK: backspace

    public func onBackspaceIntercept() -> Bool {
        if let pc = pendingChoice {
            if tailAfter(pc.to) != nil {
                revertChoice(pc)
                return true
            }
            clearPendingChoice(notify: true)
        }
        if let gu = glideUndo, gu.epoch == epoch, lastGlideTrail == " ", lastGlideOut == gu.word {
            let len = gu.lead.count + gu.word.count + 1
            if host.textBeforeCursor(len) == "\(gu.lead)\(gu.word) " {
                host.apply([.replace(before: len, text: "")])
                host.feedback("del")
                setWordState(prefix: "", tail: host.textBeforeCursor(NativeTypingEngine.POST_EDIT_TAIL_READ))
                dblSpaceMark = nil
                glideUndo = nil
                epoch += 1
                glideDeletedEpoch = epoch
                if let alts = glideAlternatives {
                    glideDeleted = true
                    host.setGlideAlternatives(alts)
                }
                return true
            }
        }
        if autoPairOn {
            let before = host.textBeforeCursor(1)
            let after = host.textAfterCursor(1)
            if AutoPair.shouldBackspaceRemoveEmptyPair(true, before, after) {
                host.apply([.deleteAround(before: 1, after: 1)])
                host.feedback("del")
                setWordState(prefix: "", tail: host.textBeforeCursor(NativeTypingEngine.POST_EDIT_TAIL_READ))
                epoch += 1
                return true
            }
        }
        guard let la = lastAc else { return false }
        if now() - la.atMs > NativeTypingEngine.REVERT_WINDOW_MS { lastAc = nil; return false }
        if la.atEpoch != epoch { lastAc = nil; return false }
        let probe = host.textBeforeCursor(la.to.count + 1)
        let consumesBreaker = probe.count == la.to.count + 1 && probe.hasPrefix(la.to)
        let exact = probe == la.to
        if !consumesBreaker && !exact { return false }
        let removeLen = consumesBreaker ? la.to.count + 1 : la.to.count
        host.apply([.replace(before: removeLen, text: la.from)])
        let w = la.from.lowercased()
        autocorrect.sessionNoCorrect.insert(w)
        host.addNeverCorrectWord(w)
        host.feedback("del")
        host.flash("Restored \u{201C}\(la.from)\u{201D}")
        setWordState(prefix: w, tail: la.from)
        lastAc = nil
        epoch += 1
        noteRevert(la.from, la.to)
        observeRevertedWordHard(w)
        return true
    }

    // MARK: keys handled by the engine (auto-pair, space, enter, calc)

    public func handleAutoPairKey(_ ch: Character, textBefore: String) -> Bool {
        if !autoPairOn { return false }
        let after = host.textAfterCursor(1)
        let result = AutoPair.autoPairHandle(ch, true, textBefore, after)
        if !result.consumed { return false }
        var ops: [EditOp] = []
        if let t = result.commitText { ops.append(.commit(t)) }
        if let m = result.moveCursorBy { ops.append(.moveCaret(m)) }
        host.apply(ops)
        invalidateInFlight()
        return true
    }

    static func parseSnippets(_ raw: String) -> [(k: String, v: String)] {
        if TypingText.isBlank(raw) { return [] }
        var out: [(k: String, v: String)] = []
        for line in raw.components(separatedBy: "\n").flatMap({ $0.components(separatedBy: "\r") }) {
            let u = Array(line.utf16)
            guard let i = u.firstIndex(of: 0x3D), i > 0 else { continue }
            let k = Autocorrect.kotlinTrim(String(decoding: u[..<i], as: UTF16.self))
            let v = Autocorrect.kotlinTrim(String(decoding: u[(i + 1)...], as: UTF16.self))
            if !k.isEmpty && !v.isEmpty { out.append((k, v)) }
        }
        return out
    }

    private func matchSnippet(_ buf: String) -> (k: String, v: String)? {
        let b = Array(buf.utf16)
        for s in snippets where buf.hasSuffix(s.k) {
            let beforeIdx = b.count - s.k.utf16.count - 1
            let ok: Bool
            if beforeIdx < 0 { ok = true } else {
                let c = b[beforeIdx]
                ok = VernacularGuard.jsp(c) || ".,;:!?(".utf16.contains(c) || s.k.hasPrefix("/") || s.k.hasPrefix("@")
            }
            if ok { return s }
        }
        return nil
    }

    private func expandSnippetValue(_ v: String) -> String {
        var out = v
        if out.contains("{date}") {
            let f = DateFormatter(); f.dateStyle = .short; f.timeStyle = .none
            out = out.replacingOccurrences(of: "{date}", with: f.string(from: Date()))
        }
        if out.contains("{time}") {
            let f = DateFormatter(); f.dateStyle = .none; f.timeStyle = .short
            out = out.replacingOccurrences(of: "{time}", with: f.string(from: Date()))
        }
        if out.contains("{clipboard}") { out = out.replacingOccurrences(of: "{clipboard}", with: host.clipboardTop() ?? "") }
        return out
    }

    /// Space pressed: snippet expansion, else the double-space period. True when handled.
    public func onSpaceKey(prefix: String, tail: String) -> Bool {
        clearPendingChoice(notify: true)
        if let snip = matchSnippet(tail) { applySnippet(snip, tail); return true }
        if !prefix.isEmpty { return false }
        if verbatimField { return false }
        guard dblSpaceOn, let mark = dblSpaceMark, mark == TypingText.takeLast(tail, NativeTypingEngine.DBLSP_TAIL) else { return false }
        var dsSrc = host.textBeforeCursor(2)
        if dsSrc.isEmpty { dsSrc = TypingText.takeLast(tail, 2) }
        if !NativeTypingEngine.doubleSpaceMatch(dsSrc) { return false }
        host.apply([.replace(before: 1, text: ". ")])
        host.feedback("action")
        let base = (tail.utf16.last.map { TextUnits.isWhitespace($0) } ?? false) ? tail : dsSrc
        setWordState(prefix: "", tail: TypingText.takeLast(TypingText.trimEnd(base) + ". ", NativeTypingEngine.POST_EDIT_TAIL_READ))
        dblSpaceMark = nil
        epoch += 1
        return true
    }

    /// `[^\s.!?]\s$` somewhere (Java `\s`).
    static func doubleSpaceMatch(_ s: String) -> Bool {
        let u = Array(s.utf16)
        guard u.count >= 2, VernacularGuard.jsp(u[u.count - 1]) else { return false }
        let c = u[u.count - 2]
        return !VernacularGuard.jsp(c) && c != 0x2E && c != 0x21 && c != 0x3F
    }

    public func onPlainSpaceCommitted(_ tail: String) {
        if dblSpaceOn { dblSpaceMark = TypingText.takeLast(tail, NativeTypingEngine.DBLSP_TAIL) }
    }

    private func applySnippet(_ snip: (k: String, v: String), _ tail: String) {
        let expanded = expandSnippetValue(snip.v)
        let cursorRange = expanded.range(of: "{cursor}")
        let finalText = cursorRange != nil ? expanded.replacingOccurrences(of: "{cursor}", with: "") : expanded
        let cursorAt = cursorRange.map { expanded.distance(from: expanded.startIndex, to: $0.lowerBound) }
        var ops: [EditOp] = [.replace(before: snip.k.count, text: finalText + " ")]
        if let c = cursorAt {
            let afterLen = (finalText.count - c) + 1
            if afterLen != 0 { ops.append(.moveCaret(-afterLen)) }
        }
        host.apply(ops)
        host.feedback("action")
        analytics?.snippet(snip.k)
        let newTailSuffix = cursorAt.map { String(finalText.prefix($0)) } ?? (finalText + " ")
        setWordState(prefix: "", tail: TypingText.takeLast(TypingText.dropLast(tail, snip.k.count) + newTailSuffix, NativeTypingEngine.POST_EDIT_TAIL_READ))
        dblSpaceMark = nil
        epoch += 1
    }

    private static let LIST_BULLET_RE = try! NSRegularExpression(pattern: "^([ \\t\\n\\x0B\\f\\r]*)([-*•])([ \\t\\n\\x0B\\f\\r]+)(.*)$")
    private static let LIST_NUM_RE = try! NSRegularExpression(pattern: "^([ \\t\\n\\x0B\\f\\r]*)([0-9]+)([.)])([ \\t\\n\\x0B\\f\\r]+)(.*)$")

    /// Enter pressed: list continuation / auto-indent. True when handled.
    public func onEnterKey() -> Bool {
        if !listContinueOn && !autoIndentOn { return false }
        clearPendingChoice(notify: true)
        let before = host.textBeforeCursor(220)
        let line: String = before.range(of: "\n", options: .backwards).map { String(before[$0.upperBound...]) } ?? before
        let ns = line as NSString
        let full = NSRange(location: 0, length: ns.length)
        if listContinueOn {
            if let m = NativeTypingEngine.LIST_BULLET_RE.firstMatch(in: line, range: full) {
                let g = (0...4).map { VernacularGuard.group(m, ns, $0) }
                applyListContinue(markerLen: (g[1] + g[2] + g[3]).count, rest: g[4], marker: "\(g[1])\(g[2]) ")
                return true
            }
            if let m = NativeTypingEngine.LIST_NUM_RE.firstMatch(in: line, range: full) {
                let g = (0...5).map { VernacularGuard.group(m, ns, $0) }
                let next = (Int(g[2]) ?? 0) + 1
                applyListContinue(markerLen: (g[1] + g[2] + g[3] + g[4]).count, rest: g[5], marker: "\(g[1])\(next)\(g[3]) ")
                return true
            }
        }
        if autoIndentOn {
            var indent = String(decoding: line.utf16.prefix { VernacularGuard.jsp($0) }, as: UTF16.self)
            let lastCh = TypingText.trimEnd(line).last
            if lastCh == "{" || lastCh == "[" || lastCh == "(" { indent += "  " }
            if !indent.isEmpty {
                host.apply([.commit("\n" + indent)])
                setWordState(prefix: "", tail: indent)
                epoch += 1
                return true
            }
        }
        return false
    }

    private func applyListContinue(markerLen: Int, rest: String, marker: String) {
        if TypingText.isBlank(rest) {
            host.apply([.deleteAround(before: markerLen, after: 0)])
            setWordState(prefix: "", tail: host.textBeforeCursor(NativeTypingEngine.POST_EDIT_TAIL_READ))
        } else {
            host.apply([.commit("\n" + marker)])
            setWordState(prefix: "", tail: marker)
        }
        epoch += 1
    }

    private static let UNIT_CONVERT_RE = try! NSRegularExpression(pattern: "^(-?[0-9.]+)[ \\t\\n\\x0B\\f\\r]*([a-zA-Z]+)[ \\t\\n\\x0B\\f\\r]+to[ \\t\\n\\x0B\\f\\r]+([a-zA-Z]+)$", options: [.caseInsensitive])
    private static let CALC_UNITS: [String: (String, Double)] = [
        "km": ("mi", 0.621371), "mi": ("km", 1.609344),
        "kg": ("lb", 2.20462), "lb": ("kg", 0.453592),
        "m": ("ft", 3.28084), "ft": ("m", 0.3048),
        "cm": ("in", 0.393701), "in": ("cm", 2.54),
        "l": ("gal", 0.264172), "gal": ("l", 3.78541),
    ]

    /// "=" typed: inline calculator / unit conversion over the expression before it.
    public func onCalcTrigger() -> Bool {
        if !inlineCalcOn { return false }
        let before = host.textBeforeCursor(41)
        if !before.hasSuffix("=") { return false }
        let withoutEq = String(before.dropLast())
        let lineTail = withoutEq.range(of: "\n", options: .backwards).map { String(withoutEq[$0.upperBound...]) } ?? withoutEq
        let raw = String(lineTail.suffix(40))
        if raw.isEmpty { return false }
        let expr = Autocorrect.kotlinTrim(raw)
        if expr.isEmpty { return false }
        guard let result = NativeTypingEngine.tryUnitConvert(expr) ?? NativeTypingEngine.tryMathEval(expr) else { return false }
        host.apply([.replace(before: raw.count + 1, text: result + " ")])
        host.feedback("action")
        setWordState(prefix: "", tail: TypingText.takeLast(result + " ", NativeTypingEngine.POST_EDIT_TAIL_READ))
        epoch += 1
        return true
    }

    static func javaRound(_ x: Double) -> Double { (x + 0.5).rounded(.down) }

    static func tryUnitConvert(_ expr: String) -> String? {
        let ns = expr as NSString
        guard let m = UNIT_CONVERT_RE.firstMatch(in: expr, range: NSRange(location: 0, length: ns.length)),
              let v = JavaDouble.parse(VernacularGuard.group(m, ns, 1)) else { return nil }
        let from = VernacularGuard.group(m, ns, 2).lowercased()
        let to = VernacularGuard.group(m, ns, 3).lowercased()
        if from == "c" && to == "f" { return String(format: "%.1f°F", v * 9 / 5 + 32) }
        if from == "f" && to == "c" { return String(format: "%.1f°C", (v - 32) * 5 / 9) }
        guard let u = CALC_UNITS[from], u.0 == to else { return nil }
        let out = javaRound(v * u.1 * 100) / 100.0
        return jsNumberToString(out) + " " + to
    }

    static func tryMathEval(_ expr: String) -> String? {
        let u = Array(expr.utf16)
        let whitelisted = !u.isEmpty && u.allSatisfy { TextUnits.isDigit($0) || "+-*/().".utf16.contains($0) || VernacularGuard.jsp($0) }
        if !whitelisted || !u.contains(where: { TextUnits.isDigit($0) }) { return nil }
        guard let result = SafeMathEval.eval(expr), !result.isNaN, !result.isInfinite else { return nil }
        return jsNumberToString(javaRound(result * 1e6) / 1e6)
    }

    static func jsNumberToString(_ d: Double) -> String {
        let s = JavaDouble.toString(d)
        return s.hasSuffix(".0") ? String(s.dropLast(2)) : s
    }

    // MARK: the board keys (NativeKeyboardView.commit / fireKey)

    /// A character key (already shifted by the board). Runs the full Android key path:
    /// fixLoneI, auto-pair, commit, auto-space after a comma, word finalising (autocorrect,
    /// casing, contractions, vernacular), suggestions, autocap and the inline calculator.
    public func onChar(_ ch: String) {
        guard let u0 = ch.utf16.first else { return }
        let breaksWord = !TextUnits.isLetter(u0) && u0 != 0x27
        let digit = TextUnits.isDigit(u0)
        commitKey(ch, breaksWord: breaksWord, digit: digit)
    }

    /// A symbol key (`fireKey` SYM/ADAPTIVE: an apostrophe here breaks the word).
    public func onSymbol(_ ch: String) {
        guard let u0 = ch.utf16.first else { return }
        commitKey(ch, breaksWord: !TextUnits.isLetterOrDigit(u0), digit: TextUnits.isDigit(u0))
    }

    private func listenerOnChar(_ ch: String) {
        host.apply([.commit(ch)])
        onCharTyped(ch)
    }

    func commitKey(_ ch: String, breaksWord: Bool, digit: Bool) {
        if currentPrefix.isEmpty { rightFragment = "" }
        let midWord = !rightFragment.isEmpty && !currentPrefix.isEmpty
        let midApostrophe = midWord && (ch == "'" || ch == "\u{2019}")
        let closesWord = (breaksWord || digit) && !midApostrophe
        if midApostrophe && currentPrefix == "i" && NativeTypingEngine.MID_I_SUFFIX.contains(rightFragment.lowercased()) {
            fixLoneIIfNeeded()
            if currentPrefix == "I" { currentPrefix = "i"; prefixLeadCap = true }
        } else if closesWord && !midWord {
            fixLoneIIfNeeded()
        }
        let autoPaired = ch.count == 1 && NativeTypingEngine.PAIR_TRIGGER_CHARS.contains(ch.first!) &&
            handleAutoPairKey(ch.first!, textBefore: currentTail)
        if !autoPaired { listenerOnChar(ch) }
        currentTail = TypingText.takeLast(currentTail + ch, NativeTypingEngine.TAIL_MAX)
        if !autoPaired && ch == "," && !currentTail.hasSuffix(", ") {
            listenerOnChar(" ")
            currentTail = TypingText.takeLast(currentTail + " ", NativeTypingEngine.TAIL_MAX)
        }
        if closesWord {
            if !currentPrefix.isEmpty {
                let p = currentPrefix
                lastWord = p
                currentPrefix = ""; prefixLeadCap = false
                rightFragment = ""
                if !midWord { onWordFinalised(p, breaker: ch) }
                onPrefixChanged("")
            }
            onTypingBoundary?(currentTail)
            autoCapFromTail()
        } else {
            if currentPrefix.isEmpty && (ch.first?.isUppercase ?? false) { prefixLeadCap = true }
            currentPrefix = WordPrefixRules.append(currentPrefix, ch)
            lastWord = currentPrefix
            onPrefixChanged(currentPrefix)
            if FieldCaps.rearmsMidWord(fieldCapsRequest) { autoCapFromTail() }
        }
        if !autoPaired && ch == "=" { _ = onCalcTrigger() }
    }

    /// NativeKeyboardView.fixLoneI: the word being closed is a lone "i".
    private func fixLoneIIfNeeded() {
        if !FieldCaps.fixesLoneI(autocap, fieldCapsRequest) || currentPrefix != "i" { return }
        fixLoneI()
    }

    /// Replace the "i" before the caret with "I" (one edit) — `onFixLoneI`.
    public func fixLoneI() {
        host.apply([.replace(before: 1, text: "I")])
        onCharTyped("I")
        if !currentTail.isEmpty { currentTail = TypingText.dropLast(currentTail, 1) + "I" }
        if currentPrefix == "i" { currentPrefix = "I" }
    }

    public func onSpace() {
        if !onSpaceKey(prefix: currentPrefix, tail: currentTail) {
            commitKey(" ", breaksWord: true, digit: false)
            onPlainSpaceCommitted(currentTail)
        }
    }

    public func onEnter() {
        if onEnterKey() { return }
        fixLoneIIfNeeded()
        host.apply([.commit("\n")])
        bumpEpoch()
        if !currentPrefix.isEmpty {
            let p = currentPrefix
            lastWord = p
            currentPrefix = ""
            onWordFinalised(p, breaker: "\n")
        }
        currentPrefix = ""; prefixLeadCap = false; currentTail = "\n"; rightFragment = ""
        onTypingBoundary?(currentTail)
        autoCapFromTail()
        onPrefixChanged("")
    }

    public func onBackspace() {
        if onBackspaceIntercept() { return }
        host.apply([.replace(before: 1, text: "")])
        bumpEpoch()
        onOrdinaryBackspace()
        if !currentPrefix.isEmpty {
            currentPrefix = String(currentPrefix.dropLast())
            if !currentPrefix.isEmpty { lastWord = currentPrefix } else { prefixLeadCap = false; rightFragment = "" }
            onPrefixChanged(currentPrefix)
        }
        if !currentTail.isEmpty { currentTail = String(currentTail.dropLast()) }
        autoCapFromTail()
    }

    /// A strip suggestion tapped (`acceptSuggestion` + the service's edit). `replacing` is the
    /// board's prefix; the engine's own prefix is used when it has one.
    public func onSuggestionPicked(word: String, replacing: String) {
        host.feedback("suggest")
        if !rightFragment.isEmpty && !currentPrefix.isEmpty {
            let before = currentPrefix.count, after = rightFragment.count
            onMidWordSuggestionPicked(word: word, before: before, after: after)
            lastWord = currentPrefix
            currentTail = TypingText.takeLast(TypingText.dropLast(currentTail, before) + word, NativeTypingEngine.TAIL_MAX)
            currentPrefix = ""; prefixLeadCap = false; rightFragment = ""
            onTypingBoundary?(currentTail)
            autoCapFromTail()
            onPrefixChanged("")
            return
        }
        let rep = currentPrefix.isEmpty ? replacing : currentPrefix
        var ops: [EditOp] = []
        if !rep.isEmpty { ops.append(.replace(before: rep.count, text: "")) }
        ops.append(.commit(word + " "))
        host.apply(ops)
        bumpEpoch()
        analyticsSuggestionPicked(word, typedPrefixLen: rep.utf16.count)
        if !rep.isEmpty { lastWord = rep.lowercased() }
        currentTail = TypingText.takeLast(TypingText.dropLast(currentTail, rep.count) + word + " ", NativeTypingEngine.TAIL_MAX)
        currentPrefix = ""; prefixLeadCap = false
        onTypingBoundary?(currentTail)
        autoCapFromTail()
        onPrefixChanged("")
    }

    /// The service half of a mid-word pick: replace `before` + `after` word characters around the caret.
    public func onMidWordSuggestionPicked(word: String, before: Int, after: Int) {
        let left = host.textBeforeCursor(before)
        let right = host.textAfterCursor(after)
        let leftOk = left.count >= before && TypingText.takeLast(left, before).utf16.allSatisfy { WordPrefixRules.isWordChar($0) }
        let rightOk = right.count >= after && String(right.prefix(after)).utf16.allSatisfy { WordPrefixRules.isWordChar($0) }
        if !leftOk || !rightOk { bumpEpoch(); return }
        host.apply([.deleteAround(before: before, after: after), .commit(word)])
        bumpEpoch()
        analyticsSuggestionPicked(word, typedPrefixLen: before)
    }

    /// The name the controller calls (typing-api.md): same as `paste(_:)`.
    public func smartPaste(_ text: String) { paste(text) }

    /// Paste through smart-paste clean-up (pref `smart_paste`, Ctrl+V / the clipboard tab).
    public func paste(_ text: String) {
        let t = SmartPasteText.clean(text, enabled: smartPasteOn)
        if t.isEmpty { return }
        host.apply([.commit(t)])
        bumpEpoch()
        let before = privateMode ? "" : host.textBeforeCursor(80)
        resetBoard(before: before)
    }

    // MARK: board state

    /// NativeKeyboardView.setWordState: the engine (or an edit it made) says what the word and tail are now.
    func setWordState(prefix: String, tail: String) {
        currentPrefix = prefix
        prefixLeadCap = false
        currentTail = TypingText.takeLast(tail, NativeTypingEngine.TAIL_MAX)
        if !prefix.isEmpty { lastWord = prefix }
        host.setWordState(prefix: prefix, tail: tail)
        onTypingBoundary?(currentTail)
        autoCapFromTail()
        onPrefixChanged(prefix)
    }

    /// Whether the next letter should be a capital (the board arms a one-shot shift).
    public func shouldAutoCap() -> Bool { FieldCaps.wants(autocap, fieldCapsRequest, currentTail) }

    public func typesAllCaps(capsLocked: Bool) -> Bool { capsLocked || FieldCaps.capitalisesEveryLetter(autocap, fieldCapsRequest) }

    private func autoCapFromTail() {
        let want = shouldAutoCap()
        if want != lastAutoCap {
            lastAutoCap = want
            onAutoCapChanged?(want)
        }
    }

    /// Recompute the strip for the current word now.
    public func refreshSuggestions() { onPrefixChanged(currentPrefix) }

    /// HorizKeebService.onPrefixChanged: privacy gate, smart-action chip, then candidates.
    private func onPrefixChanged(_ prefix: String) {
        suggestGen += 1
        let gen = suggestGen
        if privateMode || neverLearnField {
            host.setSuggestions([])
            onSmartAction?(nil)
            return
        }
        if smartChipsOn && !codeField && pendingChoice == nil && glideAlternatives == nil {
            let before = host.textBeforeCursor(200)
            if let m = SmartActionDetector.detect(before, smartChipsOn: true, dismissed: smartChipDismissedText) {
                onSmartAction?(m)
                return
            }
        }
        onSmartAction?(nil)
        candidates(prefix: prefix, leadCap: prefixLeadCap, allCaps: typesAllCaps(capsLocked: capsLocked), right: rightFragment) { [weak self] out in
            guard let self, gen == self.suggestGen else { return }
            self.host.setSuggestions(out)
        }
    }

    // MARK: suggestions

    public func candidates(prefix: String, leadCap: Bool, allCaps: Bool = false, right: String = "", onResult: @escaping ([String]) -> Void) {
        let p = prefsRef
        if !right.isEmpty && !prefix.isEmpty {
            let before = host.textBeforeCursor(NativeTypingEngine.CONTEXT_READ)
            let leftRaw = before.count >= prefix.count ? TypingText.takeLast(before, prefix.count) : prefix
            let ctxText = NativeTypingEngine.stripTypedPrefix(before, prefix)
            let atFieldStart = before.count < NativeTypingEngine.CONTEXT_READ
            host.background { [self] in
                ensureEngine()
                let out = midWordCandidates(leftRaw, right, p, ctxText, atFieldStart, leadCap, allCaps)
                host.main { onResult(out) }
            }
            return
        }
        let aiOn = (p?.bool("ai_predict", true) ?? true) && prefix.isEmpty && !privateMode && !neverLearnField
        let before = host.textBeforeCursor(NativeTypingEngine.CONTEXT_READ)
        let atFieldStart = before.count < NativeTypingEngine.CONTEXT_READ
        let ctxText = NativeTypingEngine.stripTypedPrefix(before, prefix)
        host.onProofreadProbe(recent: ctxText, atFieldStart: atFieldStart)
        let prevWord = NativeTypingEngine.prevWordFromField(ctxText)
        let sentenceStart = prefix.isEmpty && NativeTypingEngine.isSentenceStart(ctxText, atFieldStart)
        host.background { [self] in
            ensureEngine()
            let out = buildCandidates(prefix.lowercased(), p, prevWord, ctxText, atFieldStart)
            let cased = NativeTypingEngine.recase(out, leadCap, allCaps)
            host.main { onResult(cased) }
            if !aiOn { return }
            host.main { [self] in
                host.aiPredict(prefix: prefix) { [self] predicted in
                    guard let pr = predicted else { return }
                    let word = Autocorrect.kotlinTrim(pr).lowercased()
                    if word.isEmpty || !word.utf16.allSatisfy({ TextUnits.isLetter($0) }) { return }
                    if cased.contains(where: { TypingText.eqIgnoreCase($0, word) }) { return }
                    let lead = FieldCaps.glideCase(word, leadCap || sentenceStart, allCaps)
                    var seen = Set<String>()
                    let augmented = Array(([lead] + cased).filter { seen.insert($0).inserted }.prefix(12))
                    host.main { onResult(augmented) }
                }
            }
        }
    }

    private func midWordCandidates(_ leftRaw: String, _ right: String, _ p: Prefs?, _ ctxText: String, _ atFieldStart: Bool,
                                   _ leadCap: Bool, _ allCaps: Bool) -> [String] {
        let tokenRaw = leftRaw + right
        let lower = tokenRaw.lowercased()
        var out = OrderedSet()
        if !verbatimField && !autocorrect.isProtected(lower.replacingOccurrences(of: "\u{2019}", with: "'")) {
            if let c = ContractionPolicy.capitaliseI(lower) { out.add(c) }
            if out.count == 0 && autocorrectOn && lower.utf16.count >= 2 && NativeTypingEngine.isSimpleLower(lower) {
                let wctx = WordCtx.parse(ctxText + tokenRaw, tokenRaw, "") ?? .NONE
                if let f = autocorrect.fixFor(lower, ctx: wctx), f != lower {
                    if allCaps || (tokenRaw.utf16.count > 1 && tokenRaw == tokenRaw.uppercased()) { out.add(f.uppercased()) }
                    else if TypingText.firstIsUpper(tokenRaw) { out.add(TypingText.capFirst(f)) }
                    else { out.add(f) }
                }
            }
        }
        out.addAll(NativeTypingEngine.recase(buildCandidates(lower, p, NativeTypingEngine.prevWordFromField(ctxText), ctxText, atFieldStart), leadCap, allCaps))
        return Array(out.items.filter { $0 != tokenRaw }.prefix(12))
    }

    static func recase(_ out: [String], _ leadCap: Bool, _ allCaps: Bool = false) -> [String] {
        if allCaps { return out.map { $0.uppercased() } }
        if leadCap { return out.map { TypingText.capFirst($0) } }
        return out
    }

    private func buildCandidates(_ w: String, _ p: Prefs?, _ prevWord: String, _ ctxText: String, _ atFieldStart: Bool) -> [String] {
        let model = suggest.ngramModel()
        let context = model?.contextOf(ctxText, atFieldStart: atFieldStart)
        if w.isEmpty {
            let own = vern.appOff() ? [] : Array(vern.promoted().prefix(2))
            let pairLeads = vern.pairContinuationsRest(prevWord)
            var modelLeads: [String] = []
            if let model, let context, model.knows(context) { modelLeads = modelWords(model, context, "", 8) }
            let rest = suggest.suggest("", max: 8, inputs: NativeSuggest.Inputs(pairLeads: pairLeads, promoted: own, rest: true, bigramLeads: modelLeads))
            return NativeTypingEngine.isSentenceStart(ctxText, atFieldStart) ? rest.map { TypingText.capFirst($0) } : rest
        }
        let userWordsList = p.map { NativeSuggest.userWords($0) } ?? []
        let pairLeads = vern.pairContinuations(prevWord, w, max: 2)
        var modelLeads: [String] = []
        if let model, let context { modelLeads = modelWords(model, context, w, 12) }
        let promotedOwn = vern.appOff() ? [] : Array(vern.promoted().filter { $0 != w && $0.hasPrefix(w) }.prefix(3))
        var promotedMatches = promotedOwn
        if let boost = analyticsBoost {
            var seen = Set<String>()
            promotedMatches = Array((promotedOwn + boost(w, 3)).filter { seen.insert($0).inserted }.prefix(3))
        }
        var closest: String?
        if w.utf16.count >= 3 && !autocorrect.wordSet().contains(w) && !autocorrect.secondLanguageWords.contains(w) {
            closest = autocorrect.fatFingerFix(w)
        }
        let inputs = NativeSuggest.Inputs(userWords: userWordsList, pairLeads: pairLeads, promoted: promotedMatches, lang2: lang2Words,
                                          closest: closest, rest: false, bigramLeads: modelLeads,
                                          modelComplete: model != nil && modelLeads.count < 12)
        return suggest.suggest(w, max: 12, inputs: inputs)
    }

    static func isSentenceStart(_ ctxText: String, _ atFieldStart: Bool) -> Bool {
        if atFieldStart && TypingText.isBlank(ctxText) { return true }
        if !ctxText.isEmpty && WordPrefixRules.sentenceStartArmed(ctxText) { return true }
        let trailing = ctxText.utf16.reversed().prefix { TextUnits.isWhitespace($0) }
        return trailing.contains { $0 == 0x0A || $0 == 0x0D }
    }

    private func modelWords(_ model: NgramModel, _ context: [Int], _ prefix: String, _ max: Int) -> [String] {
        model.rank(context, prefix, max).map { code in
            let word = model.text(code)
            if let canonical = casingRules.casingFixFor(word, prevWordSignal: false) {
                return canonical.lowercased().hasPrefix(prefix) ? canonical : word
            }
            if code >= 0 && model.caseKind(code) == 1 { return TypingText.capFirst(word) }
            return word
        }
    }

    static func stripTypedPrefix(_ before: String, _ prefix: String) -> String {
        if prefix.isEmpty { return before }
        let b = Array(before.utf16)
        let n = prefix.utf16.count
        if b.count >= n {
            let tail = String(decoding: b[(b.count - n)...], as: UTF16.self)
                .replacingOccurrences(of: "\u{2019}", with: "'").replacingOccurrences(of: "\u{2018}", with: "'")
            if TypingText.eqIgnoreCase(tail, prefix) { return String(decoding: b[..<(b.count - n)], as: UTF16.self) }
        }
        var end = b.count
        while end > 0 && (TextUnits.isLetter(b[end - 1]) || b[end - 1] == 0x27 || b[end - 1] == 0x2019) { end -= 1 }
        return String(decoding: b[..<end], as: UTF16.self)
    }

    static func prevWordFromField(_ before: String) -> String {
        let b = Array(before.utf16)
        func isAsciiLetter(_ c: UInt16) -> Bool { (c >= 97 && c <= 122) || (c >= 65 && c <= 90) }
        func isApos(_ c: UInt16) -> Bool { c == 0x27 || c == 0x2019 || c == 0x2018 }
        var end = b.count
        while end > 0 && !isAsciiLetter(b[end - 1]) { end -= 1 }
        var start = end
        while start > 0 && (isAsciiLetter(b[start - 1]) || (isApos(b[start - 1]) && start > 1 && isAsciiLetter(b[start - 2]))) { start -= 1 }
        if end <= start { return "" }
        return String(decoding: b[start..<end], as: UTF16.self).lowercased()
            .replacingOccurrences(of: "\u{2019}", with: "'").replacingOccurrences(of: "\u{2018}", with: "'")
    }

    // MARK: glide

    /// The board's glide: `points` in board coordinates, `keyCenters` letter -> centre. Derives the
    /// visited-key sequence like NativeKeyboardView.glideSample/noteGlideVisit and applies its
    /// deliberateness gate. Returns false when the stroke is not a glide (the board treats it as a tap).
    @discardableResult
    public func onGlide(points: [BoardPoint], keyCenters: [String: BoardPoint], keyWidth: Double? = nil,
                        capsOn: Bool = false, capsLocked: Bool = false) -> Bool {
        var letters: [(c: Character, p: GlidePoint)] = []
        for (k, v) in keyCenters {
            guard k.count == 1, let ch = k.lowercased().first, ch.isLetter else { continue }
            letters.append((c: ch, p: GlidePoint(x: v.x, y: v.y)))
        }
        letters.sort { (a: (c: Character, p: GlidePoint), b: (c: Character, p: GlidePoint)) -> Bool in
            if abs(a.p.y - b.p.y) > 1 { return a.p.y < b.p.y }
            return a.p.x < b.p.x
        }
        if letters.count < 2 || points.count < 2 { return false }
        let keyW = keyWidth ?? NativeTypingEngine.estimateKeyWidth(letters.map { $0.p })
        let path = points.prefix(NativeTypingEngine.GLIDE_MAX_SAMPLES).map { GlidePoint(x: $0.x, y: $0.y) }
        let visited = NativeTypingEngine.visitedKeys(path: path, letters: letters, keyW: keyW)
        if visited.count < 2 || path.count < 2 { return false }
        var len = 0.0
        for i in 1..<path.count { len += hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y) }
        if !(len >= keyW * 0.9 || visited.count >= 3) { return false }
        onGlide(visited: visited, path: path, centers: letters.map { ($0.c, $0.p) }, keyWidth: keyW, capsOn: capsOn, capsLocked: capsLocked)
        return true
    }

    /// Median distance from each key centre to its nearest neighbour (the key pitch).
    static func estimateKeyWidth(_ pts: [GlidePoint]) -> Double {
        var ds: [Double] = []
        for (i, a) in pts.enumerated() {
            var best = Double.infinity
            for (j, b) in pts.enumerated() where i != j { best = min(best, hypot(a.x - b.x, a.y - b.y)) }
            if best.isFinite && best > 0 { ds.append(best) }
        }
        if ds.isEmpty { return 100 }
        ds.sort()
        return ds[ds.count / 2]
    }

    static func visitedKeys(path: [GlidePoint], letters: [(c: Character, p: GlidePoint)], keyW: Double) -> [String] {
        var visited: [String] = []
        func note(_ x: Double, _ y: Double) {
            var best = -1
            var bestD = Double.greatestFiniteMagnitude
            for (i, l) in letters.enumerated() {
                let d = hypot(x - l.p.x, y - l.p.y)
                if d < bestD { bestD = d; best = i }
            }
            if best < 0 || bestD >= keyW * GLIDE_SNAP_RADIUS { return }
            let label = String(letters[best].c)
            if visited.last != label { visited.append(label) }
        }
        var prev: GlidePoint?
        for pt in path {
            guard let pv = prev else { note(pt.x, pt.y); prev = pt; continue }
            let dx = pt.x - pv.x, dy = pt.y - pv.y
            let dist = hypot(dx, dy)
            let step = max(keyW * GLIDE_INTERP_STEP, 1.0)
            let steps = min(max(Int((dist / step).rounded(.up)), 1), GLIDE_MAX_INTERP)
            for s in 1...steps {
                let f = Double(s) / Double(steps)
                note(pv.x + dx * f, pv.y + dy * f)
            }
            prev = pt
        }
        return visited
    }

    /// Android's engine entry point: decode `visited` + `path` and commit the best word.
    public func onGlide(visited: [String], path: [GlidePoint], centers: [(Character, GlidePoint)], keyWidth: Double,
                        capsOn: Bool = false, capsLocked: Bool = false) {
        let myEpoch = epoch
        host.background { [self] in
            ensureEngine()
            let active = autocorrect.activeWords()
            let tables = glideTablesFor(active)
            let decoder = GlideDecoder(centers: centers)
            decoder.keyWidth = keyWidth
            decoder.activeWords = active
            decoder.baseWords = active
            decoder.wordIndex = tables.index
            decoder.wordRank = tables.rank
            let cands = decoder.decode(visited, path)
            guard let best = cands.first else { return }
            host.main { [self] in commitGlide(myEpoch, best, capsOn, cands, capsLocked) }
        }
    }

    private func glideTablesFor(_ active: [String]) -> (index: [String: [String]], rank: [String: Int]) {
        let v = autocorrect.activeVersion
        if let t = glideTables, t.list == v { return (t.index, t.rank) }
        let built = (list: v, index: GlideGeometry.buildEndFirstLastIndex(active), rank: GlideGeometry.buildWordRank(active))
        glideTables = built
        return (built.index, built.rank)
    }

    private func commitGlide(_ myEpoch: Int, _ word: String, _ capsOn: Bool, _ allCands: [String], _ capsLocked: Bool) {
        let chained = epoch == glideChainEnd && myEpoch >= glideChainStart && myEpoch <= glideChainEnd
        if myEpoch != epoch && !chained { return }
        if epoch != glideChainEnd { glideChainStart = epoch }
        let before = host.textBeforeCursor(NativeTypingEngine.POST_EDIT_TAIL_READ)
        let cands = (autocorrectOn && !verbatimField)
            ? GlideCommitText.withUserRule(allCands, rules: autocorrect.userRules, shielded: { [self] in autocorrect.isProtected($0) })
            : allCands
        let best = cands.first ?? word
        let cap = capsOn || FieldCaps.wants(autocap, fieldCapsRequest, before)
        let allCaps = capsLocked || FieldCaps.capitalisesEveryLetter(autocap, fieldCapsRequest)
        let out = FieldCaps.glideCase(best, cap, allCaps)
        let lead = GlideCommitText.needsLeadSpace(before) ? " " : ""
        let trail = GlideCommitText.needsTrailSpace(host.textAfterCursor(1)) ? " " : ""
        host.apply([.commit(lead + out + trail)])
        analyticsWord(out.lowercased())
        host.feedback("swipe")
        setWordState(prefix: "", tail: out + trail)
        dblSpaceMark = nil
        lastGlideOut = out
        lastGlideTrail = trail
        glideDeleted = false
        epoch += 1
        glideChainEnd = epoch
        glideUndo = trail.isEmpty ? nil : GlideUndo(word: out, lead: lead, epoch: epoch)
        clearPendingChoice(notify: true)
        let alts = cands.count > 1 ? GlideAlternatives(cands: Array(cands.prefix(4)), cap: cap, allCaps: allCaps) : nil
        glideAlternatives = alts
        host.setGlideAlternatives(alts)
        if alts != nil { onPrefixChanged(currentPrefix) }
    }

    private func clearGlideAlternatives(notify: Bool) {
        glideDeleted = false
        if glideAlternatives == nil { return }
        glideAlternatives = nil
        if notify { host.setGlideAlternatives(nil) }
    }

    public func onGlideAlternativeTap(_ word: String) {
        guard let alts = glideAlternatives else { return }
        let wasDeleted = glideDeleted
        let deletedEpoch = glideDeletedEpoch
        clearGlideAlternatives(notify: true)
        if wasDeleted {
            if epoch != deletedEpoch { return }
            let typed = alts.cased(word)
            let lead = GlideCommitText.needsLeadSpace(host.textBeforeCursor(NativeTypingEngine.POST_EDIT_TAIL_READ)) ? " " : ""
            host.apply([.commit(lead + typed + lastGlideTrail)])
            host.feedback("swipe")
            setWordState(prefix: "", tail: typed + lastGlideTrail)
            dblSpaceMark = nil
            lastGlideOut = typed
            epoch += 1
            return
        }
        if word == alts.cands.first {
            host.feedback("suggest")
            return
        }
        let out = lastGlideOut
        if out.isEmpty { return }
        let trail = lastGlideTrail
        let probe = host.textBeforeCursor(out.count + trail.count)
        if probe != out + trail { return }
        let newOut = alts.cased(word)
        host.apply([.replace(before: out.count + trail.count, text: newOut + trail)])
        host.feedback("swipe")
        setWordState(prefix: "", tail: newOut + trail)
        dblSpaceMark = nil
        lastGlideOut = newOut
        epoch += 1
    }

    // MARK: lifecycle

    public func flushAndSave() {
        if baseWordsLoaded { vern.flushAndSave() }
    }

    public func release() { packCache.removeAll() }

    // MARK: test seams

    func lastAcForTest() -> LastAc? { lastAc }
    func dblSpaceMarkForTest() -> String? { dblSpaceMark }
    func dictDirtyForTest() -> Bool { dictDirty }
    func primeGlideAlternativesForTest(_ alts: GlideAlternatives, committedOut: String) {
        glideAlternatives = alts
        lastGlideOut = committedOut
    }
}

/// Host used when the real one has gone away (the engine never crashes on a dead controller).
final class NullEngineHost: EngineHost {
    nonisolated(unsafe) static let shared = NullEngineHost()
    func textBeforeCursor(_ n: Int) -> String { "" }
    func textAfterCursor(_ n: Int) -> String { "" }
    func apply(_ ops: [EditOp]) {}
    func setPendingChoice(_ c: PendingChoice?) {}
    func setWordState(prefix: String, tail: String) {}
    func setSuggestions(_ words: [String]) {}
    func flash(_ msg: String) {}
    func feedback(_ type: String) {}
    func speak(_ text: String) {}
    func addNeverCorrectWord(_ w: String) {}
    func background(_ block: @escaping () -> Void) {}
    func main(_ block: @escaping () -> Void) {}
}
