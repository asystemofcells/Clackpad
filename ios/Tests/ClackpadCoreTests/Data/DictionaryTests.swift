import Foundation
import XCTest
@testable import ClackpadCore

/// Port of DefineLookupTest.kt, DefineMathTest.kt, DictShardIndexTest.kt, DictMergeTest.kt (core cases),
/// DictAssetsTest.kt and the dictionary half of DictEntryRendererTest.kt, against the real assets.
final class DictionaryTests: XCTestCase {
    static let lookup = DefineLookup(resources: DT.resources)
    var lk: DefineLookup { DictionaryTests.lookup }

    func testLightResolvesRealEntry() {
        let r = lk.query("light", epoch: 1)
        XCTAssertEqual("light", r.asked); XCTAssertEqual(1, r.epoch)
        XCTAssertNotNil(r.entry)
        XCTAssertFalse(r.entry!.senses.isEmpty)
        for s in r.entry!.senses { XCTAssertFalse(DataChars.trim(s.gloss).isEmpty) }
        XCTAssertEqual("light", lk.query("  LIGHT  ").asked)
        XCTAssertNotNil(lk.query("  LIGHT  ").entry)
    }
    func testUnknownWordIsNil() {
        let r = lk.query("zzznotarealword99")
        XCTAssertNil(r.entry); XCTAssertEqual("", r.reading)
        XCTAssertNil(lk.lookup("zzznotarealword99"))
    }
    func testFunctionWord() {
        let r = lk.query("The")
        XCTAssertEqual("the", r.asked); XCTAssertEqual("the", r.entry?.word)
        XCTAssertTrue(r.functionWord); XCTAssertTrue(r.suggestions.isEmpty)
        XCTAssertEqual(r.entry!.senses.count, r.ownSenses)
        let light = lk.query("light")
        XCTAssertFalse(light.functionWord); XCTAssertEqual(0, light.ownSenses)
        XCTAssertFalse(lk.worthRecording("the", lang: "en")); XCTAssertTrue(lk.worthRecording("the", lang: "de"))
    }
    func testCoreWordCredits() {
        let r = lk.query("Came")
        XCTAssertEqual("come", r.entry?.word)
        XCTAssertFalse(r.functionWord)
        XCTAssertTrue((1..<r.entry!.senses.count).contains(r.ownSenses))
        XCTAssertEqual("Clackpad · WordNet 3.0 · Princeton University", DictText.creditLine(r.lang, ownSenses: r.ownSenses, senseCount: r.entry!.senses.count))
    }
    func testInflectionsArePeeled() {
        XCTAssertEqual("wrangle", lk.lookup("wrangled")?.word)
        XCTAssertEqual("big", lk.lookup("biggest")?.word)
        XCTAssertEqual("study", lk.lookup("studies")?.word)
        XCTAssertTrue(Dict.candidates("running").contains("run"))
        XCTAssertTrue(Dict.candidates("hoped").contains("hope"))
        XCTAssertTrue(Dict.candidates("tried").contains("try"))
        XCTAssertEqual(["boxes", "box", "boxe"], Dict.candidates("boxes"))
    }
    func testDidYouMean() {
        let r = lk.query("happpy")
        XCTAssertNil(r.entry)
        XCTAssertEqual("happy", r.suggestions.first)
        XCTAssertLessThanOrEqual(r.suggestions.count, DefineLookup.maxSuggestions)
        XCTAssertEqual(r.suggestions.count, Set(r.suggestions.map { lk.lookup($0)!.word }).count)
        XCTAssertEqual("the", lk.query("teh").suggestions.first)
        XCTAssertTrue(lk.query("zzznichtswort", lang: "de").suggestions.isEmpty)
        let blank = lk.query("   ", epoch: 7)
        XCTAssertEqual("", blank.asked); XCTAssertNil(blank.entry); XCTAssertEqual(7, blank.epoch)
    }
    func testMultiLangPacksAbsentDegradeToNil() {
        let m = MultiLangDict(resources: DT.resources)
        XCTAssertNil(m.lookup("Haus", lang: "de"))
        XCTAssertEqual("", m.reading("家", lang: "ja"))
        XCTAssertEqual("light", m.lookup("light", lang: "en")?.word)
        XCTAssertEqual("JMdict · EDRDG · CC BY-SA 4.0", MultiLangDict.sourceLine("ja"))
        XCTAssertEqual("Wiktionary via Wiktextract · CC BY-SA 4.0", MultiLangDict.sourceLine("fr"))
        XCTAssertEqual("English", MultiLangDict.langFor("xx").english)
        let e = MultiLangDict.parse("Haus", "n\u{1F}house\u{1F}home\u{1F}\u{1F}haʊs\u{1E}n\u{1F}\u{1F}")
        XCTAssertEqual(1, e.senses.count); XCTAssertEqual(["home"], e.senses[0].syn)
    }
    func testShardIndex() {
        let idx = DictShardIndex.parse(Array("b\tB\nc\tC\r\na\tA\n\nd\n".utf8))
        XCTAssertEqual(4, idx.size)
        XCTAssertEqual("A", idx.find("a")); XCTAssertEqual("C", idx.find("c")); XCTAssertEqual("", idx.find("d"))
        XCTAssertNil(idx.find("e")); XCTAssertNil(idx.find(""))
        XCTAssertEqual(["a", "b", "c", "d"], idx.keys())
        XCTAssertNil(DictShardIndex.empty.find("a"))
        let real = DictShardIndex.parse([UInt8](DT.resources.data("defs/w.txt")!))
        XCTAssertNotNil(real.find("wabash"))
    }
    func testPayloadParsing() {
        let e = Dict.parsePayload("x", "n\u{1F}a gloss\u{1F}s1,s2\u{1F}a1\u{1F}ex1\u{2}ex2\u{1F}r1\u{1E}v\u{1F}\u{1F}x")
        XCTAssertEqual(1, e.senses.count)
        XCTAssertEqual(DefineSense(pos: "n", gloss: "a gloss", syn: ["s1", "s2"], ant: ["a1"], examples: ["ex1", "ex2"], related: ["r1"]), e.senses[0])
        XCTAssertEqual("don't", Dict.normalize("Don’t!"))
        XCTAssertEqual("x-ray", Dict.normalize(" X-Ray 2 "))
    }
    func testMerge() {
        let own = [DefineSense(pos: "v", gloss: "move toward", syn: ["approach"])]
        let wn = [DefineSense(pos: "v", gloss: "move toward, travel toward something", syn: ["approach", "near"], ant: ["go"]),
                  DefineSense(pos: "v", gloss: "Name of something", syn: []),
                  DefineSense(pos: "n", gloss: "a different thing entirely", syn: ["other"])]
        let m = DictMerge.merge("come", own, wn)
        XCTAssertEqual(2, m.count)
        XCTAssertEqual(["approach"], m[0].syn); XCTAssertEqual(["go"], m[0].ant)
        XCTAssertEqual("n", m[1].pos)
        let many = (0..<20).map { DefineSense(pos: "n", gloss: "g\($0)") }
        XCTAssertEqual(DictMerge.maxPerPos, DictMerge.cap(many).count)
        XCTAssertTrue(DictMerge.isNameOrAbbreviation("ai", DefineSense(pos: "n", gloss: "x", syn: ["artificial intelligence"])))
    }
    func testDictText() {
        XCTAssertEqual("adjective", DictText.posName("s")); XCTAssertEqual("auxiliary verb", DictText.posName("aux-v"))
        XCTAssertEqual("phrasal verb", DictText.posName("phrasal_verb"))
        XCTAssertEqual("I'm", DictText.displayHeadword("i'm")); XCTAssertEqual("ice", DictText.displayHeadword("ice"))
        XCTAssertEqual("from came", DictText.fromLine("came", "come")); XCTAssertEqual("", DictText.fromLine("Come", "come"))
        XCTAssertEqual("don’t", DictText.shownHeadword("don’t", "don't"))
        let st = DictText.styledGloss("a lamp (“turn on the light”)")
        XCTAssertEqual("a lamp: “turn on the light”", st.text)
        XCTAssertEqual(NSRange(location: 8, length: 19), st.italic)
        XCTAssertEqual("a lamp", DictText.bareGloss("a lamp (“turn on the light”)"))
        let ex = DictText.styledGloss("brightness", examples: ["the light faded", "light years"])
        XCTAssertEqual("brightness: “the light faded”; “light years”", ex.text)
        XCTAssertEqual(["a"], DictText.shownExamples(String(repeating: "x", count: 120), ["a", "b"]))
        XCTAssertEqual("Definitions: Clackpad", DictText.creditLine("en", ownSenses: 3, senseCount: 3))
        XCTAssertEqual("WordNet 3.0 · Princeton University", DictText.creditLine("en", ownSenses: 0, senseCount: 3))
        XCTAssertEqual(0xFFFFFFFF, DictText.lighten(0xFF000000, 1)); XCTAssertEqual(0x80123456, DictText.withAlpha(0xFF123456, 0x80))
        XCTAssertEqual(["noun", "verb"], DictText.groupByPos([DefineSense(pos: "n", gloss: "a"), DefineSense(pos: "v", gloss: "b"), DefineSense(pos: "n", gloss: "c")]).map(\.0))
    }
    func testDefineMath() {
        XCTAssertEqual("word", DefineMath.lastWordToken("a word"))
        XCTAssertEqual("don't", DefineMath.lastWordToken("I don't"))
        XCTAssertEqual("abc", DefineMath.lastWordToken("x 'abc'"))
        XCTAssertEqual("日本語", DefineMath.lastWordToken("abc日本語"))
        XCTAssertEqual("café", DefineMath.lastWordToken("le café"))
        XCTAssertEqual("", DefineMath.lastWordToken("hi "))
        XCTAssertEqual(1, DefineMath.osaDistance("teh", "the", cap: 2))
        XCTAssertEqual(2, DefineMath.osaDistance("abcd", "abdc ", cap: 2))
        XCTAssertEqual(3, DefineMath.osaDistance("a", "abcdef", cap: 2))
        XCTAssertEqual(0, DefineMath.osaDistance("same", "same", cap: 2))
        let p = DefineMath.swapPlan("I am Happy", expect: "Happy", synonym: "glad")
        XCTAssertEqual(5, p?.0); XCTAssertEqual("Glad", p?.1)
        XCTAssertNil(DefineMath.swapPlan("I am", expect: "happy", synonym: "glad"))
        XCTAssertEqual(["cat", "cot", "catalog"], DefineMath.didYouMeanCandidates("cst", ["cat", "cot", "cart", "cst"], ["Catalog", "cst"]))
        XCTAssertEqual(["cart", "carts", "cat"], DefineMath.didYouMeanCandidates("cartt", ["cart", "cat"], ["carts"]).sorted())
    }
    func testWordOfDayIsDeterministic() {
        let a = WordOfDay.pick(epochDay: 20_000, resources: DT.resources)
        XCTAssertNotNil(a)
        XCTAssertEqual(a, WordOfDay.pick(epochDay: 20_000, resources: DT.resources))
        XCTAssertTrue(a!.word.count >= 4)
        var r = DataJavaRandom(seed: 42)
        XCTAssertEqual(0, r.nextInt(10))   // new java.util.Random(42).nextInt(10) == 0
        XCTAssertEqual(3, r.nextInt(10))   // second draw == 3
    }
}

/// Port of WordbookStatsTest.kt / WordbookMigrationTest.kt and the store behaviour (FSRS deck on a JSON file).
final class WordbookTests: XCTestCase {
    var dir: URL!
    var now: Int64 = 1_790_000_000_000
    var prefs: Prefs!
    override func setUp() { dir = DT.tempDir("wb"); prefs = Prefs(store: InMemoryPrefStore()); now = 1_790_000_000_000 }
    override func tearDown() { try? FileManager.default.removeItem(at: dir) }
    func book() -> Wordbook { Wordbook(dir: dir, prefs: prefs, clock: { [unowned self] in self.now }, zone: { TimeZone(identifier: "UTC")! }, scheduler: Fsrs(enableFuzzing: false)) }

    func testRecordGradeAndLimits() {
        let wb = book()
        wb.recordLookup("alpha"); now += 1; wb.recordLookup("beta"); now += 1; wb.recordLookup("  ")
        XCTAssertEqual(2, wb.size)
        XCTAssertEqual(["beta", "alpha"], wb.loadEntries().map(\.word))
        XCTAssertEqual(2, wb.dueCount())
        XCTAssertEqual("beta", wb.nextDue()?.word)
        XCTAssertNotNil(wb.grade("beta", .good))
        XCTAssertEqual(1, wb.find("beta")?.reps)
        XCTAssertEqual(1, wb.doneToday().0); XCTAssertEqual(1, wb.doneToday().1)
        prefs.set(Wordbook.keyNewLimit, "1")
        XCTAssertEqual(0, wb.remainingToday().0)
        XCTAssertEqual(0, wb.dueEntries().filter { $0.isNew }.count)
        prefs.set(Wordbook.keyNewLimit, "0")
        XCTAssertEqual(Int.max, wb.remainingToday().0)
        XCTAssertEqual(1, book().find("beta")?.reps, "persisted and re-read")
        wb.recordLookup("beta", lang: "de")
        XCTAssertEqual("de", wb.find("beta")?.lang)
        XCTAssertNil(wb.grade("missing", .good))
        wb.removeWord("alpha"); XCTAssertNil(wb.find("alpha"))
        wb.clear(); XCTAssertEqual(0, wb.size)
    }
    func testLapsesAndLearnedCount() {
        let wb = book()
        wb.recordLookup("w")
        wb.grade("w", .easy)
        XCTAssertEqual(.review, wb.find("w")?.card.state)
        now += 30 * Fsrs.dayMs
        wb.grade("w", .again)
        XCTAssertEqual(1, wb.find("w")?.lapses)
        XCTAssertEqual(0, wb.learnedCount)
        XCTAssertEqual(4, wb.projections("w").count)
        XCTAssertEqual([1, 2, 7, 21, 60], (1...5).map { Wordbook.intervalDays($0) })
        XCTAssertEqual(1, Wordbook.Entry(word: "x", addedAt: 0, card: FsrsCard(stability: 1.9)).box)
        XCTAssertEqual(5, Wordbook.Entry(word: "x", addedAt: 0, card: FsrsCard(stability: 60)).box)
    }
    func testFormatInterval() {
        XCTAssertEqual("<1m", Wordbook.formatInterval(59_000))
        XCTAssertEqual("10m", Wordbook.formatInterval(600_000))
        XCTAssertEqual("2h", Wordbook.formatInterval(7_200_000))
        XCTAssertEqual("3d", Wordbook.formatInterval(3 * Fsrs.dayMs))
        XCTAssertEqual("2.0mo", Wordbook.formatInterval(61 * Fsrs.dayMs))
        XCTAssertEqual("1.0y", Wordbook.formatInterval(366 * Fsrs.dayMs))
    }
    func testLegacyPrefMigration() {
        prefs.set("wordbook", "[{\"w\":\"old\",\"t\":5,\"b\":3,\"d\":1000000000},{\"w\":\"fresh\",\"t\":6},{\"w\":\" \"}]")
        let wb = book()
        XCTAssertEqual(2, wb.size)
        XCTAssertEqual(.review, wb.find("old")?.card.state)
        XCTAssertEqual(7, wb.find("old")?.card.stability)
        XCTAssertTrue(wb.find("fresh")!.isNew)
        XCTAssertEqual(5, wb.find("old")?.addedAt)
        XCTAssertEqual(2, wb.rows().count)
    }
    func testCorruptFileIsParkedWithNotice() throws {
        DT.write(dir.appendingPathComponent("wordbook.json"), "{not json")
        let wb = book()
        XCTAssertEqual(0, wb.size)
        XCTAssertTrue(DT.exists(dir.appendingPathComponent("wordbook.json.bad")))
        XCTAssertTrue(wb.takeRecoveryNotice()); XCTAssertFalse(wb.takeRecoveryNotice())
        wb.recordLookup("after"); XCTAssertEqual(1, book().size)
    }
    func testCapacityPrunesOldestNeverGraded() {
        let wb = book()
        wb.capacityLimit = 50
        wb.recordLookup("keep"); wb.grade("keep", .good)
        for i in 0..<50 { now += 1; wb.recordLookup("w\(i)") }
        XCTAssertEqual(50, wb.size)
        XCTAssertEqual(20_000, Wordbook.capacity)
        XCTAssertNotNil(wb.find("keep")); XCTAssertNil(wb.find("w0"))
    }
}

/// Port of LangTilesTest.kt (layout invariants), DriftModelTest.kt and WordRainMathTest.kt.
final class TilesAndMotionTests: XCTestCase {
    func testTilesAndGlyphs() {
        XCTAssertEqual(19, LangTiles.tiles.count)
        XCTAssertTrue(LangTiles.tiles.allSatisfy { $0.glyph != nil && !$0.glyph!.path.isEmpty })
        XCTAssertEqual("Jp", LangTiles.of("ja").label)
        XCTAssertEqual("Sw", LangTiles.of("sw").label); XCTAssertNil(LangTiles.of("sw").glyph)
        XCTAssertEqual([.move(1, -2), .line(3, 4), .quad(1, 2, 3, 4), .close], LangTiles.parsePath("M1 -2 L3 4 Q1 2 3 4 Z"))
        XCTAssertEqual("De", DictLangTiles.codeLabel("de"))
    }
    func testLayoutFitsOneRowAndWraps() {
        let one = LangTiles.layout(width: 400, count: 5, unit: 1)
        XCTAssertEqual(1, one.rows); XCTAssertEqual(5, one.tiles.count)
        XCTAssertTrue(one.tiles.allSatisfy { $0.left >= 0 && $0.right <= 400 })
        XCTAssertEqual(0, one.hits.first!.left); XCTAssertEqual(400, one.hits.last!.right)
        XCTAssertEqual(2, one.hitIndex(Float(one.tiles[2].centerX), 10))
        let wrap = LangTiles.layout(width: 200, count: 19, unit: 1)
        XCTAssertGreaterThan(wrap.rows, 1)
        XCTAssertEqual(Float(wrap.rows) * 48 + Float(wrap.rows - 1) * 4, wrap.height)
        let scroll = LangTiles.layout(width: 300, count: 19, unit: 1, scrollable: true)
        XCTAssertTrue(scroll.scrolls)
        XCTAssertEqual(scroll.contentWidth - 300, scroll.maxScrollX)
        let reveal = LangTiles.scrollToReveal(scroll, 18)
        XCTAssertEqual(scroll.maxScrollX, reveal)
        XCTAssertEqual(0, LangTiles.scrollToReveal(one, 2))
        XCTAssertEqual(0, LangTiles.layout(width: 100, count: 0, unit: 1).tiles.count)
    }
    func testDrift() {
        XCTAssertEqual(25, DriftModel.size(0)); XCTAssertEqual(66, DriftModel.size(1))
        XCTAssertLessThan(DriftModel.vx(0.5, 0.5), 0)
        XCTAssertEqual(0, DriftModel.vy(0.5, 0.5), accuracy: 1e-4)
        XCTAssertEqual(1, DriftModel.edgeAlpha(200, 200, 10, 10, 1000, 1000, 70, 40))
        XCTAssertEqual(0, DriftModel.edgeAlpha(-5, 200, 10, 10, 1000, 1000, 70, 40))
        XCTAssertTrue(DriftModel.offscreen(-100, 0, 50, 10, 500))
        let e = DriftEngagement()
        XCTAssertEqual(0, e.scale(0)); XCTAssertFalse(e.everEngaged())
        e.engage(1000, 1)
        XCTAssertEqual(1, e.scale(1000)); XCTAssertEqual(1, e.scale(10_000))
        XCTAssertTrue(e.isResting(1000 + 9000 + 1500))
        XCTAssertEqual(0.5, e.scale(1000 + 9000 + 750), accuracy: 1e-5)
        e.engage(20_000, 3)
        XCTAssertEqual(3, e.scale(20_000), accuracy: 1e-5)
        XCTAssertEqual(1 + 2 * Float(exp(-1.0)), e.scale(21_000), accuracy: 1e-4)
        XCTAssertEqual(6, e.multFor(10_000)); XCTAssertEqual(2, e.multFor(250))
    }
    func testWordRain() {
        XCTAssertEqual(3, WordRainMath.columnCount(0, 10)); XCTAssertEqual(10, WordRainMath.columnCount(100, 10))
        XCTAssertEqual(1, WordRainMath.trailAlpha(0, 4)); XCTAssertEqual(0.25, WordRainMath.trailAlpha(3, 4)); XCTAssertEqual(0, WordRainMath.trailAlpha(4, 4))
        XCTAssertTrue(WordRainMath.wrapped(200, 2, 10, 150)); XCTAssertFalse(WordRainMath.wrapped(160, 2, 10, 150))
        XCTAssertEqual(3, WordRainMath.clampSpeedMultiplier(1, 1000, 10)); XCTAssertEqual(0.25, WordRainMath.clampSpeedMultiplier(1, -1000, 10))
        XCTAssertEqual(1.5, WordRainMath.clampSpeedMultiplier(1, 5, 10)); XCTAssertEqual(3, WordRainMath.clampSpeedMultiplier(9, 5, 0))
    }
}
