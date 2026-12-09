import XCTest
@testable import ClackpadCore

/// Port of NativeVernacularTest.kt. The blob is a file under the per-test App Group root; the
/// debounce timer is a FakeScheduler instead of the Robolectric main looper.
final class NativeVernacularTests: TypingTestCase {
    var sched: FakeScheduler!
    var vern: NativeVernacular!

    private func newBlob(_ name: String = UUID().uuidString) -> JSONBlobFile {
        JSONBlobFile(url: tempRoot.appendingPathComponent("\(name).json"))
    }
    private func newVern(_ blob: JSONBlobFile? = nil, exec: @escaping (@escaping () -> Void) -> Void = { $0() }) -> NativeVernacular {
        let v = NativeVernacular(blob: blob ?? newBlob(), exec: exec, schedule: { [sched] ms, b in sched!.schedule(Double(ms), b) })
        v.load()
        return v
    }

    override func setUp() {
        super.setUp()
        sched = FakeScheduler()
        vern = newVern()
    }

    func testAWordIsPromotedAtExactlyVernPromote() {
        for _ in 0..<(NativeVernacular.VERN_PROMOTE - 1) { vern.observe("zibblequonk") }
        XCTAssertTrue(vern.promoted().isEmpty)
        XCTAssertEqual(vern.observe("zibblequonk").promotedNow, "zibblequonk")
        XCTAssertTrue(vern.promoted().contains("zibblequonk"))
    }
    func testADictionaryWordIsNotLearned() {
        vern.wordSet = ["hello"]
        XCTAssertFalse(vern.observe("hello").learned)
        XCTAssertTrue(vern.promoted().isEmpty)
    }
    func testDisabledBlocksLearning() {
        vern.enabled = false
        for _ in 0..<5 { vern.observe("zibblequonk") }
        XCTAssertTrue(vern.promoted().isEmpty)
    }
    func testAHeavilyObservedWordSurvives() {
        for _ in 0..<1005 { vern.observe("clackpad") }
        XCTAssertTrue(vern.promoted().contains("clackpad"))
    }
    func testTheFirstWordFormsNoPair() {
        vern.observe("different")
        XCTAssertEqual(vern.lastWord, "different")
        XCTAssertTrue(vern.pairContinuations("different", "d").isEmpty)
    }
    func testPairContinuationAfterPairPromote() {
        for _ in 0..<NativeVernacular.PAIR_PROMOTE { vern.observe("keep") }
        XCTAssertTrue(vern.pairContinuations("keep", "k").isEmpty)
        vern.observe("keep")
        XCTAssertEqual(vern.pairContinuations("keep", "k"), ["keep"])
    }
    func testReduplicationOfAKnownWordIsTrackedAsAPair() {
        vern.wordSet = ["different"]
        for _ in 0...NativeVernacular.PAIR_PROMOTE { vern.observe("different") }
        XCTAssertTrue(vern.promoted().isEmpty)
        XCTAssertTrue(vern.attested("different different"))
    }
    private func formPair(_ a: String, _ b: String, _ times: Int) {
        vern.observe(a)
        for _ in 0..<times { vern.observe(b); vern.observe(a) }
    }
    func testPairContinuationsRest() {
        vern.observe("different")
        XCTAssertTrue(vern.pairContinuationsRest("different").isEmpty)
        formPair("good", "morning", NativeVernacular.PAIR_PROMOTE - 1)
        XCTAssertTrue(vern.pairContinuationsRest("good").isEmpty)
        vern.observe("morning"); vern.observe("good")
        XCTAssertEqual(vern.pairContinuationsRest("good"), ["morning"])
    }
    func testPairContinuationsRestListsAppFollowersFirst() {
        formPair("good", "zzzlang", NativeVernacular.PAIR_PROMOTE)
        vern.app = "com.example.a"
        formPair("good", "zzzapp", NativeVernacular.PAIR_PROMOTE)
        XCTAssertEqual(vern.pairContinuationsRest("good"), ["zzzapp", "zzzlang"])
    }
    func testAttested() {
        for _ in 0...NativeVernacular.PAIR_PROMOTE { vern.observe("different") }
        XCTAssertTrue(vern.attested("different different"))
        XCTAssertFalse(vern.attested("the the"))
        XCTAssertFalse(vern.attested(""))
        XCTAssertFalse(vern.attested("one two three"))
        XCTAssertTrue(vern.attested("different different."))
        XCTAssertTrue(vern.attested("different, different"))
    }
    func testAttestedStripsPunctuation() {
        for _ in 0..<NativeVernacular.VERN_PROMOTE { vern.observe("deadass") }
        for s in ["deadass", "deadass.", "deadass,", "\"deadass\"", "deadass!"] { XCTAssertTrue(vern.attested(s), s) }
    }
    func testDisabledResetsTheChain() {
        vern.enabled = false
        vern.observe("different"); vern.observe("different")
        XCTAssertEqual(vern.lastWord, "")
        XCTAssertFalse(vern.attested("different different"))
    }
    func testPairsOffBlocksOnlyPairs() {
        vern.pairsEnabled = false
        for _ in 0..<NativeVernacular.VERN_PROMOTE { vern.observe("zibblequonk") }
        XCTAssertTrue(vern.promoted().contains("zibblequonk"))
        XCTAssertFalse(vern.attested("zibblequonk zibblequonk"))
    }
    func testSensitiveBlocksLearningAndResetsTheChain() {
        vern.observe("different")
        vern.sensitive = true
        XCTAssertEqual(vern.lastWord, "")
        vern.observe("different")
        XCTAssertFalse(vern.attested("different different"))
        vern.sensitive = false
        vern.observe("different"); vern.observe("different")
        XCTAssertFalse(vern.attested("different different"))
    }
    func testAPausedAppBlocksLearning() {
        vern.app = "com.example.formal"
        XCTAssertTrue(vern.togglePauseHere())
        XCTAssertTrue(vern.appOff())
        vern.observe("different"); vern.observe("different")
        XCTAssertFalse(vern.attested("different different"))
    }
    /// iOS: hostApp is "" for every field, so there is nothing to pause.
    func testTogglePauseHereIsANoOpWithoutAnApp() {
        vern.app = ""
        XCTAssertFalse(vern.togglePauseHere())
        XCTAssertFalse(vern.appOff())
    }
    func testTogglePausePersistsSynchronously() {
        let blob = newBlob()
        let v = newVern(blob)
        v.app = "com.example.formal"
        XCTAssertFalse(VernacularStore.isPaused(blob, "com.example.formal"))
        XCTAssertTrue(v.togglePauseHere())
        XCTAssertTrue(VernacularStore.isPaused(blob, "com.example.formal"))
        XCTAssertFalse(v.togglePauseHere())
        XCTAssertFalse(VernacularStore.isPaused(blob, "com.example.formal"))
    }
    func testTogglePauseIsNotClobberedByALaterFlush() {
        let blob = newBlob()
        let v = newVern(blob)
        v.app = "com.example.formal"
        v.togglePauseHere(); v.togglePauseHere()
        v.app = "com.example.other"
        v.observe("hello")
        v.app = "com.example.formal"
        v.togglePauseHere()
        XCTAssertTrue(VernacularStore.isPaused(blob, "com.example.formal"))
        v.app = "com.example.other"
        v.flushAndSave()
        XCTAssertTrue(VernacularStore.isPaused(blob, "com.example.formal"))
    }
    func testSwitchingAppsResetsTheChain() {
        vern.app = "com.example.a"; vern.observe("different")
        vern.app = "com.example.b"; vern.observe("different")
        XCTAssertFalse(vern.attested("different different"))
    }
    func testTrackPairFalseDoesNotFabricateASelfPair() {
        vern.observe("hello")
        vern.observe("teh", trackPair: false); vern.observe("teh", trackPair: false)
        XCTAssertFalse(vern.attested("teh teh"))
        XCTAssertEqual(vern.lastWord, "hello")
    }
    func testEvictionKeepsTheStrongestPair() {
        for _ in 0..<51 { vern.observe("keep") }
        XCTAssertTrue(vern.attested("keep keep"))
        vern.sensitive = true; vern.sensitive = false
        for i in 0...700 { vern.observe("w\(i)") }
        XCTAssertTrue(vern.attested("keep keep"))
        XCTAssertFalse(vern.attested("w0 w1"))
    }
    func testFlushAndSaveEvictsTheWeakestPastTheCap() throws {
        let blob = newBlob()
        let v = newVern(blob)
        for _ in 0..<500 { v.observe("survivor") }
        for i in 0..<20000 { v.observe("filler\(i)") }
        v.flushAndSave()
        let json = blob.read("{}")
        XCTAssertLessThanOrEqual(json.utf16.count, 131_072)
        XCTAssertTrue(json.contains("survivor"))
    }
    func testANeverLoadedEngineWritesWhatItHolds() throws {
        let blob = newBlob()
        blob.write(#"{"en":{"precious":999}}"#)
        let v = NativeVernacular(blob: blob, schedule: { _, _ in })
        v.flushAndSave()
        XCTAssertFalse(try String(contentsOf: blob.url, encoding: .utf8).contains("precious"))
    }
    func testTheDebouncedSaveRunsThroughExec() {
        let blob = newBlob()
        var execCalls = 0
        let v = newVern(blob, exec: { b in execCalls += 1; b() })
        v.observe("survivor")
        XCTAssertEqual(execCalls, 0)
        XCTAssertEqual(sched.pending.first?.0, Double(NativeVernacular.SAVE_DEBOUNCE_MS))
        sched.runAll()
        XCTAssertEqual(execCalls, 1)
        XCTAssertTrue(blob.read("").contains("survivor"))
    }
    func testARebindFlushesFirst() {
        let blob = newBlob()
        let v = newVern(blob)
        for _ in 0..<NativeVernacular.VERN_PROMOTE { v.observe("zibblequonk") }
        v.flushAndSave()
        v.app = "com.example.other"
        v.rebind()
        XCTAssertTrue(v.promoted().contains("zibblequonk"))
        XCTAssertTrue(newVern(blob).promoted().contains("zibblequonk"))
    }
}
