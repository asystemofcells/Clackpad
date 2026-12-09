import XCTest
@testable import ClackpadCore

/// Port of AutocorrectTest.kt (fixture dictionary, no assets).
final class AutocorrectTests: XCTestCase {
    let fixture = ["the", "and", "that", "you", "not", "with", "have", "this", "from", "people",
                   "come", "word", "help", "weather", "attached", "situation", "leaving", "talk",
                   "tall", "cone", "waving", "saving", "would", "things", "hot", "attend"]
    var thinFixture: [String] { fixture.filter { !["come", "cone", "leaving", "waving"].contains($0) } }
    let packs = ["tech": ["api", "app", "async", "await", "backend"]]
    let mid = WordCtx(shape: WordCtx.LOWER, sentenceStart: false, prev: "so")
    var ac: Autocorrect!

    override func setUp() {
        super.setUp()
        ac = withDict(fixture, "balanced")
    }

    private func withDict(_ words: [String], _ strength: String) -> Autocorrect {
        let a = Autocorrect()
        a.baseWords = words
        a.packSource = packs
        a.acStrength = strength
        a.applyDict()
        return a
    }

    func testTypoMapAlwaysWinsRegardlessOfStrength() {
        ac.acStrength = "gentle"; XCTAssertEqual(ac.correctionFor("teh"), "the")
        ac.acStrength = "aggressive"; XCTAssertEqual(ac.correctionFor("teh"), "the")
    }
    func testGentleHasNoEditDistanceCorrection() { ac.acStrength = "gentle"; XCTAssertNil(ac.correctionFor("andd")) }
    func testBalancedConfidentSingleEditFix() { XCTAssertEqual(ac.correctionFor("andd"), "and") }

    func testAClearCutSlipClearsALowerBar() {
        func build(_ thetaUnique: Float) -> Autocorrect {
            var p = AcParams(); p.thetaBalanced = 1.1; p.thetaUnique = thetaUnique
            let a = Autocorrect(params: p)
            a.baseWords = ["tall", "talk", "the"]; a.acStrength = "balanced"; a.applyDict()
            return a
        }
        let off = build(0), on = build(0.5)
        XCTAssertNil(off.fixFor("talj", ctx: mid))
        XCTAssertEqual(on.fixFor("talj", ctx: mid), "talk")
        XCTAssertNil(on.fixFor("tali", ctx: mid))
        XCTAssertNil(on.fixFor("tajk", ctx: mid))
        XCTAssertNil(on.fixFor("ralk", ctx: mid))
    }

    func testBalancedWideEditOnlyAggressive() {
        XCTAssertNil(ac.correctionFor("wethar"))
        ac.acStrength = "aggressive"
        XCTAssertEqual(ac.correctionFor("wethar"), "weather")
        XCTAssertNil(ac.correctionFor("pxozle"))
    }
    func testNoCorrectOverridesTheTypoMap() {
        ac.acStrength = "gentle"; ac.noCorrect = "teh"; ac.applyDict()
        XCTAssertNil(ac.correctionFor("teh"))
    }
    func testShortWordsAreNeverEditCorrected() {
        ac.acStrength = "aggressive"
        for w in ["", "a", "th", "tg", "nd"] { XCTAssertNil(ac.correctionFor(w), w) }
        XCTAssertNil(ac.correctionFor("nda"))
        XCTAssertNil(ac.correctionFor("the"))
    }
    func testDictionaryMembershipGuards() {
        for s in ["gentle", "balanced", "aggressive"] {
            let a = withDict(fixture, s)
            for w in ["come", "cone", "leaving", "waving", "talk", "tall"] { XCTAssertNil(a.correctionFor(w), "\(s) \(w)") }
        }
        let b = withDict(thinFixture, "balanced")
        XCTAssertEqual(b.correctionFor("waving"), "saving")
        for w in ["leaving", "come", "cone", "talk", "tall"] { XCTAssertNil(b.correctionFor(w), w) }
        let g = withDict(thinFixture, "aggressive")
        XCTAssertEqual(g.correctionFor("waving"), "saving")
        XCTAssertNil(g.correctionFor("leaving")); XCTAssertNil(g.correctionFor("come"))
        XCTAssertEqual(g.correctionFor("cone"), "c\u{2019}mon")
        XCTAssertNil(g.correctionFor("talk")); XCTAssertNil(g.correctionFor("tall"))
    }
    func testGentleCorrectsOnlyExactKeysAndApostropheRules() {
        let a = withDict(fixture, "gentle")
        XCTAssertEqual(a.correctionFor("teh"), "the")
        XCTAssertEqual(a.correctionFor("dont"), "don\u{2019}t")
        XCTAssertEqual(a.correctionFor("youre"), "you\u{2019}re")
        for w in ["andd", "pxozle", "nda", "the", "wprd", "situqtiok", "leaving", "come", "talk", "tall", "cone", "waving",
                  "peoplr", "helpp", "weathee", "doednt", "havemt", "wasbt", "coudlnt"] {
            XCTAssertNil(a.correctionFor(w), w)
        }
    }
    func testBalancedSweep() {
        let a = withDict(fixture, "balanced")
        let e = [("teh", "the"), ("andd", "and"), ("wprd", "word"), ("peoplr", "people"), ("helpp", "help"), ("weathee", "weather"),
                 ("westher", "weather"), ("wexther", "weather"), ("pople", "people"), ("wuold", "would"), ("thingz", "things"),
                 ("situqtiok", "situation")]
        for (t, f) in e { XCTAssertEqual(a.correctionFor(t), f, t) }
        for w in ["qttqched", "wethar", "pxozle", "nda", "the"] { XCTAssertNil(a.correctionFor(w), w) }
    }
    func testAggressiveSweep() {
        let a = withDict(fixture, "aggressive")
        let e = [("teh", "the"), ("andd", "and"), ("wprd", "word"), ("peoplr", "people"), ("helpp", "help"), ("weathee", "weather"),
                 ("situqtiok", "situation"), ("wethar", "weather")]
        for (t, f) in e { XCTAssertEqual(a.correctionFor(t), f, t) }
        for w in ["pxozle", "nda", "the"] { XCTAssertNil(a.correctionFor(w), w) }
    }
    func testEmptyStrengthFallsBackToBalanced() {
        let a = withDict(fixture, "")
        XCTAssertEqual(a.correctionFor("andd"), "and")
        XCTAssertNil(a.correctionFor("wethar"))
    }
    func testMisspeltContractionStems() {
        let a = withDict(fixture, "balanced")
        XCTAssertEqual(a.correctionFor("doednt"), "doesn\u{2019}t")
        XCTAssertEqual(a.correctionFor("havemt"), "haven\u{2019}t")
        XCTAssertEqual(a.correctionFor("wasbt"), "wasn\u{2019}t")
        XCTAssertEqual(a.correctionFor("coudlnt"), "couldn\u{2019}t")
    }
    func testCandidatesAreRankedByEditCostPlusPrior() {
        XCTAssertEqual(ac.candidatesFor("andd", budget: 7, keep: 3)[0].word, "and")
        let adj = ac.candidatesFor("wprd", budget: 7, keep: 1)[0]
        XCTAssertEqual(adj.word, "word"); XCTAssertEqual(adj.edit, 2.0, accuracy: 1e-6)
        XCTAssertEqual(ac.candidatesFor("wuold", budget: 7, keep: 1)[0].edit, 2.2, accuracy: 1e-6)
        XCTAssertEqual(ac.candidatesFor("thw", budget: 7, keep: 2)[0].word, "the")
    }
    func testAFirstLetterEditCostsMore() {
        let first = ac.candidatesFor("wprd", budget: 7, keep: 1)[0].edit
        let fl = ac.candidatesFor("eord", budget: 7, keep: 1).first { $0.word == "word" }
        XCTAssertEqual(first, 2.0, accuracy: 1e-6)
        XCTAssertNotNil(fl)
        XCTAssertGreaterThan(fl!.edit, first + 1.0)
    }
    func testTheBigramHookBreaksATie() {
        let a = withDict(["the", "tall", "tell", "ball", "bell"], "balanced")
        XCTAssertEqual(a.candidatesFor("tsll", budget: 7, keep: 2).count, 2)
        a.followersOf = { $0 == "so" ? ["tell"] : [] }
        XCTAssertEqual(a.candidatesFor("tsll", budget: 7, keep: 2, prev: "so")[0].word, "tell")
    }
    func testTheSearchFindsAppendedWords() {
        ac.userWords = "zorbify"; ac.applyDict()
        XCTAssertEqual(ac.correctionFor("zorbigy"), "zorbify")
    }
    func testTheSortedIndexIsRebuiltWhenTheBaseListChanges() {
        XCTAssertEqual(ac.correctionFor("peoplr"), "people")
        ac.baseWords = ["table", "chair"]; ac.applyDict()
        XCTAssertEqual(ac.correctionFor("tablr"), "table")
        XCTAssertNil(ac.correctionFor("peoplr"))
    }
    func testShapes() {
        XCTAssertNil(ac.fixFor("peoplr", ctx: WordCtx(shape: WordCtx.CAPITALISED, sentenceStart: false, prev: "met")))
        XCTAssertEqual(ac.fixFor("peoplr", ctx: mid), "people")
        XCTAssertEqual(ac.fixFor("peoplr", ctx: WordCtx(shape: WordCtx.CAPITALISED, sentenceStart: true)), "people")
        XCTAssertNil(ac.fixFor("peoplr", ctx: WordCtx(shape: WordCtx.ALL_CAPS)))
        XCTAssertNil(ac.fixFor("peoplr", ctx: WordCtx(shape: WordCtx.MIXED)))
        XCTAssertEqual(ac.fixFor("recieve", ctx: WordCtx(shape: WordCtx.ALL_CAPS)), "receive")
    }
    func testShortMapKeysAreAcronymsWhenShoutedOrCapitalisedMidSentence() {
        for k in ["cna", "nad", "teh", "adn", "nto", "yuo"] {
            XCTAssertNil(ac.fixFor(k, ctx: WordCtx(shape: WordCtx.ALL_CAPS)), k)
            XCTAssertNil(ac.fixFor(k, ctx: WordCtx(shape: WordCtx.CAPITALISED, prev: "so")), k)
        }
        XCTAssertEqual(ac.fixFor("nad", ctx: WordCtx(shape: WordCtx.CAPITALISED, sentenceStart: true)), "and")
        XCTAssertEqual(ac.fixFor("nad", ctx: WordCtx(prev: "so")), "and")
        XCTAssertEqual(ac.fixFor("cna", ctx: .NONE), "can")
        XCTAssertEqual(ac.fixFor("recieve", ctx: WordCtx(shape: WordCtx.CAPITALISED, prev: "to")), "receive")
        XCTAssertEqual(ac.fixFor("definately", ctx: WordCtx(shape: WordCtx.ALL_CAPS)), "definitely")
    }
    func testGluedWordsAreLeftAlone() {
        XCTAssertNil(ac.fixFor("peoplr", ctx: WordCtx(joined: true)))
        XCTAssertNil(ac.fixFor("teh", ctx: WordCtx(joined: true)))
    }
    func testElongationIsEmphasis() {
        XCTAssertNil(ac.correctionFor("peopleee"))
        XCTAssertNil(ac.correctionFor("helppp"))
        XCTAssertEqual(ac.correctionFor("helpp"), "help")
    }
    func testProtectedWords() {
        XCTAssertEqual(ac.correctionFor("andd"), "and")
        ac.protectedWords = ["andd"]
        XCTAssertNil(ac.correctionFor("andd"))
    }
    func testExtraTypos() {
        ac.extraTypos = ["anythign": "anything"]; ac.acStrength = "gentle"
        XCTAssertEqual(ac.correctionFor("anythign"), "anything")
        ac.noCorrect = "anythign"; ac.applyDict()
        XCTAssertNil(ac.correctionFor("anythign"))
    }
    func testContractionRulesHonourContext() {
        ac.baseWords = fixture + ["ill"]; ac.applyDict()
        XCTAssertEqual(ac.fixFor("ill", ctx: WordCtx(sentenceStart: true)), "I\u{2019}ll")
        XCTAssertEqual(ac.fixFor("ill", ctx: WordCtx(prev: "and")), "I\u{2019}ll")
        XCTAssertNil(ac.fixFor("ill", ctx: WordCtx(prev: "feel")))
        XCTAssertNil(ac.fixFor("ill", ctx: WordCtx()))
        XCTAssertNil(ac.fixFor("ill", ctx: WordCtx(shape: WordCtx.ALL_CAPS, sentenceStart: true)))
        XCTAssertNil(ac.fixFor("im", ctx: WordCtx(shape: WordCtx.ALL_CAPS, sentenceStart: true)))
        XCTAssertEqual(ac.fixFor("dont", ctx: WordCtx(shape: WordCtx.ALL_CAPS)), "don\u{2019}t")
    }
    func testNeverCorrectBlocksApostropheFixes() {
        ac.noCorrect = "dont"; ac.applyDict()
        XCTAssertNil(ac.correctionFor("dont"))
        ac.sessionNoCorrect.insert("cant")
        XCTAssertNil(ac.correctionFor("cant"))
        XCTAssertEqual(ac.correctionFor("wont"), "won\u{2019}t")
    }
    func testParseReadsShapeAndContext() {
        let a = WordCtx.parse("hello there ill ", "ill", " ")!
        XCTAssertEqual(a.shape, WordCtx.LOWER); XCTAssertEqual(a.prev, "there"); XCTAssertFalse(a.sentenceStart); XCTAssertFalse(a.joined)
        let b = WordCtx.parse("See you. Ill ", "ill", " ")!
        XCTAssertEqual(b.shape, WordCtx.CAPITALISED); XCTAssertTrue(b.sentenceStart); XCTAssertEqual(b.prev, "")
        XCTAssertEqual(WordCtx.parse("it is NASA ", "nasa", " ")!.shape, WordCtx.ALL_CAPS)
        XCTAssertEqual(WordCtx.parse("an iPhone ", "iphone", " ")!.shape, WordCtx.MIXED)
        for s in ["ill ", "line one\nill ", "\"Stop.\" ill "] { XCTAssertTrue(WordCtx.parse(s, "ill", " ")!.sentenceStart, s) }
    }
    func testParseMarksTokensThatAreNotWords() {
        let joined: [(String, String, String)] = [("mail me at john@example ", "example", " "), ("see www.example.", "example", "."),
                                                  ("#peoplr ", "peoplr", " "), ("model x2peoplr ", "peoplr", " "), ("peoplr2", "peoplr", "2"),
                                                  ("well-peoplr ", "peoplr", " "), ("a/peoplr ", "peoplr", " ")]
        for (t, w, b) in joined { XCTAssertTrue(WordCtx.parse(t, w, b)!.joined, t) }
        for (t, w, b) in [("it is *peoplr ", "peoplr", " "), ("it is *peoplr*", "peoplr", "*"), ("hello peoplr,", "peoplr", ",")] {
            XCTAssertFalse(WordCtx.parse(t, w, b)!.joined, t)
        }
    }
    func testParseReadsTheTwoWordsBefore() {
        let a = WordCtx.parse("she was so ill ", "ill", " ")!
        XCTAssertEqual(a.prev, "so"); XCTAssertEqual(a.prev2, "was")
        let b = WordCtx.parse("Ok. So ill ", "ill", " ")!
        XCTAssertEqual(b.prev, "so"); XCTAssertEqual(b.prev2, "")
        let c = WordCtx.parse("im so, ill ", "ill", " ")!
        XCTAssertEqual(c.prev, "so"); XCTAssertEqual(c.prev2, "im")
        XCTAssertEqual(WordCtx.parse("2 so ill ", "ill", " ")!.prev2, "")
        XCTAssertEqual(WordCtx.parse("so ill ", "ill", " ")!.prev2, "")
    }
    func testParseSeesThroughTheCommaAutoSpace() {
        let a = WordCtx.parse("hello there ill, ", "ill", ", ")!
        XCTAssertEqual(a.prev, "there"); XCTAssertFalse(a.joined); XCTAssertFalse(a.sentenceStart)
        let b = WordCtx.parse("See you. Ill, ", "ill", ", ")!
        XCTAssertTrue(b.sentenceStart); XCTAssertEqual(b.shape, WordCtx.CAPITALISED)
        XCTAssertTrue(WordCtx.parse("#peoplr, ", "peoplr", ", ")!.joined)
        XCTAssertNil(WordCtx.parse("hello peoplr ", "peoplr", ", "))
    }
    func testParseReturnsNilWhenTheFieldDoesNotEndWithTheWord() {
        XCTAssertNil(WordCtx.parse("something else ", "ill", " "))
        XCTAssertNil(WordCtx.parse("ill", "ill", " "))
        XCTAssertNil(WordCtx.parse("", "ill", " "))
    }
    func testEditDistCap() {
        let e: [(String, String, Int, Int)] = [("kitten", "sitting", 3, 3), ("kitten", "sitting", 2, 3), ("abc", "abc", 0, 0), ("abc", "abd", 1, 1),
                                               ("abc", "abcd", 1, 1), ("abcd", "abc", 1, 1), ("a", "", 1, 1), ("", "", 0, 0), ("flaw", "lawn", 2, 2),
                                               ("flaw", "lawn", 1, 2), ("teh", "the", 2, 2), ("aaaa", "bbbb", 2, 3)]
        for (a, b, m, r) in e { XCTAssertEqual(Autocorrect.editDistCap(a, b, m), r, "\(a) \(b) \(m)") }
    }
    func testIsAdjSub() {
        for (a, b) in [("wprd", "word"), ("qord", "word"), ("worx", "word"), ("wodd", "word"), ("come", "cone")] { XCTAssertTrue(ac.isAdjSub(a, b), a) }
        for (a, b) in [("word", "word"), ("zord", "word"), ("abc", "abcd"), ("leaving", "waving")] { XCTAssertFalse(ac.isAdjSub(a, b), a) }
    }
    func testIsAdjSubUsesTheInjectedTable() {
        let flat = Autocorrect(keyAdjacency: [:])
        flat.baseWords = fixture; flat.acStrength = "balanced"; flat.applyDict()
        XCTAssertFalse(flat.isAdjSub("wprd", "word"))
        XCTAssertNil(flat.fatFingerFix("wprd"))
        XCTAssertEqual(flat.candidatesFor("wprd", budget: 7, keep: 1)[0].edit, 5.0, accuracy: 1e-6)
        XCTAssertEqual(ac.candidatesFor("wprd", budget: 7, keep: 1)[0].edit, 2.0, accuracy: 1e-6)
    }
    func testWordRankAndFatFinger() {
        XCTAssertEqual(ac.wordRank("the"), 0); XCTAssertEqual(ac.wordRank("people"), 9); XCTAssertEqual(ac.wordRank("attend"), 25)
        XCTAssertEqual(ac.wordRank("nope"), Autocorrect.MISSING_RANK)
        XCTAssertEqual(ac.fatFingerFix("wprd"), "word")
        XCTAssertEqual(ac.fatFingerFix("peoplr"), "people")
        XCTAssertNil(ac.fatFingerFix("helpp"))
    }
    func testApplyDictAppendsPersonalWordsThenPacks() {
        ac.userWords = "Zorb , flurb"; ac.noCorrect = "Andd"; ac.dictPacks = "tech"; ac.applyDict()
        XCTAssertEqual(Array(ac.activeWords().dropFirst(fixture.count)), ["zorb", "flurb", "api", "app", "async", "await", "backend"])
        XCTAssertEqual(ac.noCorrectWords(), ["andd"])
        XCTAssertEqual(ac.wordRank("zorb"), 26); XCTAssertEqual(ac.wordRank("backend"), 32)
        XCTAssertNil(ac.correctionFor("andd")); XCTAssertNil(ac.correctionFor("zorb"))
        XCTAssertEqual(ac.correctionFor("asyng"), "async")
    }
    func testPackWordsOnlyWhenEnabled() {
        XCTAssertNil(ac.correctionFor("asyng"))
        ac.acStrength = "aggressive"
        XCTAssertNil(ac.correctionFor("asyng"))
    }
    func testPersonalWordsAreLowerCasedAndNeverDuplicateTheBase() {
        ac.userWords = "the, ZORB"; ac.applyDict()
        XCTAssertEqual(Array(ac.activeWords().dropFirst(fixture.count)), ["zorb"])
        XCTAssertEqual(ac.wordRank("the"), 0)
    }
    func testPromotedVernacular() {
        ac.vernacularWords = ["finna"]; ac.vernacularActive = true; ac.applyDict()
        XCTAssertEqual(Array(ac.activeWords().dropFirst(fixture.count)), ["finna"])
        XCTAssertTrue(ac.noCorrectWords().contains("finna"))
        XCTAssertNil(ac.correctionFor("finna"))
        ac.vernacularActive = false; ac.applyDict()
        XCTAssertTrue(ac.activeWords().dropFirst(fixture.count).isEmpty)
        XCTAssertFalse(ac.noCorrectWords().contains("finna"))
    }
    func testSessionNoCorrect() {
        XCTAssertEqual(ac.correctionFor("andd"), "and")
        ac.sessionNoCorrect.insert("andd"); XCTAssertNil(ac.correctionFor("andd"))
        ac.sessionNoCorrect.remove("andd"); XCTAssertEqual(ac.correctionFor("andd"), "and")
        ac.sessionNoCorrect.insert("andd"); ac.applyDict(); XCTAssertNil(ac.correctionFor("andd"))
    }
    func testSecondLanguageWordsAreNeverTouched() {
        ac.acStrength = "aggressive"
        XCTAssertEqual(ac.correctionFor("teh"), "the")
        ac.secondLanguageWords = ["teh", "pxozle", "peoplr"]
        XCTAssertNil(ac.correctionFor("teh")); XCTAssertNil(ac.correctionFor("peoplr"))
        XCTAssertTrue(ac.isProtected("teh"))
    }
    func testCsvParsing() {
        XCTAssertEqual(Autocorrect.splitCsv(" a , , b ,"), ["a", "b"])
        XCTAssertEqual(Autocorrect.splitCsv(""), [])
        XCTAssertEqual(Autocorrect.splitCsv("  , ,"), [])
        XCTAssertEqual(Autocorrect.jsTrim("  \u{FEFF} x   "), "x")
        XCTAssertEqual(Autocorrect.splitCsv(" a ,\u{FEFF}b\u{3000}"), ["a", "b"])
        XCTAssertEqual(Autocorrect.splitCsv(" x "), ["x"])
    }
    func testTypoMapHoldsOnlyRealTypos() {
        XCTAssertEqual(Autocorrect.TYPO.count, 31)
        XCTAssertEqual(Autocorrect.TYPO["teh"], "the"); XCTAssertEqual(Autocorrect.TYPO["alot"], "a lot"); XCTAssertEqual(Autocorrect.TYPO["yuo"], "you")
        XCTAssertTrue(Autocorrect.TYPO.values.allSatisfy { !$0.contains("\u{2019}") })
        XCTAssertNil(Autocorrect.TYPO["thnx"]); XCTAssertNil(Autocorrect.TYPO["dont"])
        XCTAssertEqual(ContractionPolicy.ALWAYS["dont"], "don\u{2019}t")
    }
    func testContractionFor() {
        XCTAssertEqual(ac.contractionFor("im"), "I\u{2019}m")
        XCTAssertEqual(ac.contractionFor("dont"), "don\u{2019}t")
        XCTAssertEqual(ac.contractionFor("ill", ctx: WordCtx(prev: "and")), "I\u{2019}ll")
        XCTAssertNil(ac.contractionFor("ill", ctx: WordCtx(prev: "feel")))
        XCTAssertNil(ac.contractionFor("lets", ctx: WordCtx(prev: "she")))
        XCTAssertNil(ac.contractionFor("teh")); XCTAssertNil(ac.contractionFor("peoplr"))
        XCTAssertEqual(ac.fixFor("teh"), "the")
        XCTAssertEqual(ac.fixFor("peoplr", ctx: mid), "people")
    }
    func testContractionForKeepsTheShields() {
        XCTAssertNil(ac.contractionFor("im", ctx: WordCtx(joined: true)))
        XCTAssertNil(ac.contractionFor("im", ctx: WordCtx(shape: WordCtx.MIXED)))
        XCTAssertNil(ac.contractionFor("im", ctx: WordCtx(shape: WordCtx.ALL_CAPS)))
        XCTAssertEqual(ac.contractionFor("dont", ctx: WordCtx(shape: WordCtx.ALL_CAPS)), "don\u{2019}t")
        let a = withDict(fixture, "balanced")
        a.noCorrect = "dont"; a.applyDict()
        XCTAssertNil(a.contractionFor("dont"))
        a.sessionNoCorrect.insert("im")
        XCTAssertNil(a.contractionFor("im"))
        for stem in ContractionPolicy.STEMS { XCTAssertEqual(ac.contractionFor(stem), ContractionPolicy.fixFor(stem), stem) }
    }
    func testDefaultKeyAdjacencyMatchesTheDerivedQwertyTable() {
        let js = "q=was|w=qeasd|e=wrsdf|r=etdfg|t=ryfgh|y=tughj|u=yihjk|i=uojkl|o=ipkl|p=ol|a=qwszx|s=qweadzxc|d=wersfxcv|f=ertdgcv|g=rtyfhv|h=tyugjb|" +
            "j=yuihkbn|k=uiojlbnm|l=iopknm|z=asx|x=asdzc|c=sdfxv|v=dfgc|b=hjkn|n=jklbm|m=kln"
        var want: [Character: String] = [:]
        for p in js.split(separator: "|") { let kv = p.split(separator: "="); want[kv[0].first!] = String(kv[1]) }
        XCTAssertEqual(Autocorrect.DEFAULT_KEY_ADJ, want)
    }
    func testUserRulesBeatEverythingAtEveryStrength() {
        ac.userRules = ["teh": "tha", "wethar": "storm"]
        XCTAssertEqual(ac.fixFor("teh", ctx: mid), "tha")
        XCTAssertEqual(ac.fixFor("wethar", ctx: mid), "storm")
        XCTAssertEqual(withDict(fixture, "balanced").fixFor("teh", ctx: mid), "the")
        for s in ["gentle", "balanced", "aggressive"] {
            let a = withDict(fixture, s); a.userRules = ["wethar": "storm"]
            XCTAssertEqual(a.fixFor("wethar", ctx: mid), "storm", s)
        }
    }
    func testUserRulesKeepTheShields() {
        ac.userRules = ["teh": "tha"]
        ac.noCorrect = "teh"; ac.applyDict(); XCTAssertNil(ac.fixFor("teh", ctx: mid))
        ac.noCorrect = ""; ac.applyDict(); XCTAssertEqual(ac.fixFor("teh", ctx: mid), "tha")
        ac.sessionNoCorrect.insert("teh"); XCTAssertNil(ac.fixFor("teh", ctx: mid))
        ac.sessionNoCorrect.removeAll()
        XCTAssertNil(ac.fixFor("teh", ctx: WordCtx(joined: true)))
        XCTAssertNil(ac.fixFor("teh", ctx: WordCtx(shape: WordCtx.MIXED)))
        XCTAssertNil(ac.contractionFor("teh", ctx: mid))
    }
    func testUserRulesIgnoreTheNameAndAcronymShapes() {
        ac.userRules = ["teh": "tha"]
        XCTAssertEqual(ac.fixFor("teh", ctx: WordCtx(shape: WordCtx.CAPITALISED, prev: "met")), "tha")
        XCTAssertEqual(ac.fixFor("teh", ctx: WordCtx(shape: WordCtx.ALL_CAPS)), "tha")
    }
}
