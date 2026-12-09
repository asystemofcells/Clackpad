import XCTest
@testable import ClackpadCore

/// Port of NativeSuggestTest.kt against the real assets (an instance per Resources, not a
/// Kotlin `object`).
final class NativeSuggestTests: XCTestCase {
    let ns = NativeSuggest.forResources(Resources.forTests())
    typealias In = NativeSuggest.Inputs

    private func s(_ p: String, _ max: Int, _ i: In = In()) -> [String] { ns.suggest(p, max: max, inputs: i) }
    private func langHi() -> [String] {
        let arr = try! OrderedJSONArray(string: Resources.forTests().text("dicts/lang_hi.json")!)
        return (0..<arr.length).map { arr.optString($0) }.filter { !$0.isEmpty }
    }

    func testUpToMaxForACommonPrefix() {
        let out = s("th", 12)
        XCTAssertEqual(out.count, 12)
        for w in out { XCTAssertTrue(w.count > 2 && w.lowercased().hasPrefix("th"), w) }
    }
    func testLeadOrder() {
        let out = s("th", 6, In(pairLeads: ["think"], promoted: ["think", "those"]))
        XCTAssertEqual(out[0], "think"); XCTAssertEqual(out[1], "those")
        XCTAssertEqual(out.filter { $0.lowercased() == "think" }.count, 1)
        XCTAssertEqual(out.count, 6)
    }
    func testClosestIsPrepended() {
        let out = s("th", 5, In(closest: "teh"))
        XCTAssertEqual(out[0], "teh"); XCTAssertEqual(out.count, 5)
        let first = s("th", 1)[0]
        XCTAssertEqual(s("th", 3, In(closest: first)).filter { $0.lowercased() == first.lowercased() }.count, 1)
    }
    func testUserWordsLead() { XCTAssertEqual(s("th", 4, In(userWords: ["thermionic"]))[0], "thermionic") }
    func testEmptyPrefix() {
        XCTAssertTrue(s("", 8).isEmpty)
        let out = s("", 8, In(promoted: ["the"], rest: true))
        XCTAssertEqual(out[0], "the")
        XCTAssertEqual(out.filter { $0 == "the" }.count, 1)
        XCTAssertEqual(out.count, NativeSuggest.REST.count)
        XCTAssertEqual(NativeSuggest.REST, ["the", "and", "you", "that", "have", "for", "with", "this"])
    }
    func testLang2Interleaves() {
        let out = s("th", 4, In(lang2: ["thoralla", "thoribbon"]))
        XCTAssertEqual(out[1], "thoralla"); XCTAssertEqual(out[3], "thoribbon")
        XCTAssertEqual(s("na", 3, In(lang2: langHi())), ["name", "nahi", "national"])
        let led = s("na", 4, In(promoted: ["nahi"], lang2: langHi()))
        XCTAssertEqual(led.filter { $0.lowercased() == "nahi" }.count, 1)
        XCTAssertEqual(led[0], "nahi")
    }
    func testMaxZero() { XCTAssertTrue(s("th", 0).isEmpty) }
    func testBigramLeads() {
        let leads = ns.bigramFollowers("thank")
        XCTAssertFalse(leads.isEmpty)
        XCTAssertEqual(s("", 8, In(rest: true, bigramLeads: leads))[0], "you")
        XCTAssertEqual(s("y", 6, In(bigramLeads: leads))[0], "you")
        let none = ns.bigramFollowers("zibblequonk")
        XCTAssertTrue(none.isEmpty)
        XCTAssertEqual(s("", 8, In(rest: true, bigramLeads: none)), NativeSuggest.REST)
    }
    func testAPairOutranksTheBigramFollower() {
        XCTAssertEqual(Array(s("", 8, In(pairLeads: ["morning"], rest: true, bigramLeads: ["thing"])).prefix(2)), ["morning", "thing"])
    }
    func testPromotedKeepTheirPlace() {
        let model = (1...8).map { "m\($0)" }
        XCTAssertEqual(s("", 8, In(promoted: ["own1", "own2"], rest: true, bigramLeads: model)),
                       ["m1", "m2", "m3", "m4", "m5", "m6", "own1", "own2"])
        XCTAssertEqual(s("", 8, In(pairLeads: ["pair"], promoted: ["own1"], rest: true, bigramLeads: model)),
                       ["pair", "m1", "m2", "m3", "m4", "m5", "m6", "own1"])
    }
    func testACompleteModelListSuppressesTheScan() {
        let s0 = ns.dictionaryScans
        let topped = s("th", 5, In(bigramLeads: ["thx"]))
        XCTAssertEqual(topped[0], "thx"); XCTAssertEqual(topped.count, 5)
        let s1 = ns.dictionaryScans
        XCTAssertEqual(s1, s0 + 1)
        XCTAssertEqual(s("th", 5, In(bigramLeads: ["thx"], modelComplete: true)), ["thx"])
        XCTAssertEqual(ns.dictionaryScans, s1)
    }
    func testTheShippedModelLoads() {
        let m = ns.ngramModel()
        XCTAssertNotNil(m)
        XCTAssertTrue((20_000...65_000).contains(m!.wordCount))
        XCTAssertTrue((0...3).contains(m!.idOf("the")))
        XCTAssertTrue(m!.idOf("thanks") >= 0)
        XCTAssertEqual(m!.idOf("zibblequonk"), -1)
        let c = m!.contextOf("thank you ", atFieldStart: true)
        XCTAssertEqual(m!.rank(c, "", 8), m!.rank(c, "", 8))
    }
    func testMatchCase() {
        XCTAssertEqual(NativeSuggest.matchCase("Th", "the"), "The")
        XCTAssertEqual(NativeSuggest.matchCase("th", "the"), "the")
    }
}
