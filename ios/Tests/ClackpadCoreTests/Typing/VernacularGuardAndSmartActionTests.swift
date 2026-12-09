import XCTest
@testable import ClackpadCore

/// Port of VernacularGuardTest.kt.
final class VernacularGuardTests: XCTestCase {
    private func attestedIgnoringPunctuation(_ attested: String...) -> (String) -> Bool {
        let set = Set(attested)
        let strip = try! NSRegularExpression(pattern: "^[^A-Za-z0-9_]+|[^A-Za-z0-9_]+$")
        return { raw in
            let words = raw.components(separatedBy: " ").map { w -> String in
                strip.stringByReplacingMatches(in: w, range: NSRange(w.startIndex..., in: w), withTemplate: "")
            }
            return (1...2).contains(words.count) && set.contains(words.joined(separator: " "))
        }
    }
    private func dp(_ t: String, _ a: @escaping (String) -> Bool, code: Bool = false) -> String {
        VernacularGuard.deterministicProofread(t, isAttestedPair: a, codeMode: code)
    }
    private func guardAI(_ i: String, _ o: String, _ v: @escaping (String) -> Bool) -> String {
        VernacularGuard.aiVernacularGuard(i, o, isVern: v)
    }

    func testAnUnattestedDoubledWordCollapses() { XCTAssertEqual(dp("I said the the thing") { _ in false }, "I said the thing") }
    func testAnAttestedPairSurvives() {
        XCTAssertEqual(dp("I found different different things") { $0 == "different" }, "I found different different things")
    }
    func testMixedText() {
        XCTAssertEqual(dp("the the different different cat") { $0 == "different" }, "The different different cat")
    }
    func testOtherRulesAreUnaffected() {
        let n: (String) -> Bool = { _ in false }
        XCTAssertEqual(dp("hello   world", n), "Hello world")
        XCTAssertEqual(dp("hello , world !", n), "Hello, world!")
        XCTAssertEqual(dp("hello world. this is a test.", n), "Hello world. This is a test.")
    }
    func testCapitalisationIsSkippedInCodeMode() {
        XCTAssertEqual(dp("foo.bar different different", { _ in true }, code: true), "foo.bar different different")
    }
    func testIdenticalPassesThrough() {
        let t = "nothing changed here"
        XCTAssertEqual(guardAI(t, t) { _ in false }, t)
    }
    func testAModelRemovalOfAnAttestedWordIsReverted() {
        let i = "I am deadass tired today"
        XCTAssertEqual(guardAI(i, "I am tired today") { $0 == "deadass" }, i)
    }
    func testAModelRewriteOfAnAttestedPairRevertsTheSpan() {
        let i = "I saw different different birds today"
        XCTAssertEqual(guardAI(i, "I saw several distinct birds today") { $0 == "different different" }, i)
    }
    func testAnUnrelatedFixIsKept() {
        XCTAssertEqual(guardAI("I recieve packages often", "I receive packages often") { _ in false }, "I receive packages often")
    }
    func testAPureInsertionIsAccepted() {
        XCTAssertEqual(guardAI("going store", "going to the store") { _ in false }, "going to the store")
    }
    func testAnAmbiguousHunkFavoursTheUser() {
        XCTAssertEqual(guardAI("I finna bred it", "I bread it") { $0 == "finna" }, "I finna bred it")
    }
    func testEmptyInputOrOutput() {
        XCTAssertEqual(guardAI("", "hello") { _ in false }, "hello")
        XCTAssertEqual(guardAI("hello", "") { _ in false }, "")
    }
    func testIndependentHunks() {
        XCTAssertEqual(guardAI("I recieve it lowkey often", "I receive it often") { $0 == "lowkey" }, "I receive it lowkey often")
    }
    func testAttestedWordBeforePunctuation() {
        let i = "I am deadass. tired today"
        XCTAssertEqual(guardAI(i, "I am tired today", attestedIgnoringPunctuation("deadass")), i)
    }
    func testMultiLineWhitespaceIsKept() {
        let o = "Hi team,\n\nI receive the file today.\nThanks!"
        XCTAssertEqual(guardAI("Hi team,\n\nI recieve the file today.\nThanks!", o) { _ in false }, o)
        let i = "Hi team,\n\nI am deadass tired\ntoday."
        XCTAssertEqual(guardAI(i, "Hi team,\n\nI am tired\ntoday.") { $0 == "deadass" }, i)
    }
}

/// Port of SmartActionDetectorTest.kt.
final class SmartActionDetectorTests: XCTestCase {
    private func d(_ t: String, _ dismissed: String = "") -> SmartActionDetector.Match? {
        SmartActionDetector.detect(t, smartChipsOn: true, dismissed: dismissed)
    }

    func testGates() {
        XCTAssertNil(SmartActionDetector.detect("call me at 555-123-4567", smartChipsOn: false, dismissed: ""))
        XCTAssertNil(d("   "))
        XCTAssertNil(d("just some ordinary words here"))
    }
    func testPhone() {
        let m = d("call me at (555) 123-4567 ok")
        XCTAssertEqual(m?.type, "phone"); XCTAssertEqual(m?.label, "Call"); XCTAssertEqual(m?.text, "(555) 123-4567")
        XCTAssertEqual(SmartActionDetector.uri(m!), "tel:5551234567")
    }
    func testEmail() {
        let m = d("reach me at jane.doe@example.com thanks")
        XCTAssertEqual(m?.type, "email"); XCTAssertEqual(m?.text, "jane.doe@example.com")
        XCTAssertEqual(SmartActionDetector.uri(m!), "mailto:jane.doe@example.com")
    }
    func testDates() {
        let m = d("see you 3/4/2026 at noon")
        XCTAssertEqual(m?.type, "date"); XCTAssertEqual(m?.text, "3/4/2026")
        XCTAssertEqual(SmartActionDetector.uri(m!), "content://com.android.calendar/time/")
        let n = d("let's meet Jan 5th, 2027")
        XCTAssertEqual(n?.type, "date"); XCTAssertEqual(n?.text, "Jan 5th, 2027")
    }
    func testAddress() {
        let m = d("come to 221 Baker Street please")
        XCTAssertEqual(m?.type, "address"); XCTAssertEqual(m?.text, "221 Baker Street")
        XCTAssertEqual(SmartActionDetector.uri(m!), "geo:0,0?q=221%20Baker%20Street")
    }
    func testDismissal() {
        XCTAssertNil(d("call 555-123-4567", "555-123-4567"))
        XCTAssertEqual(d("call 555-123-4567", "555-999-0000")?.text, "555-123-4567")
        XCTAssertEqual(d("ring 555-123-4567 re: the meeting")?.type, "phone")
        let m = d("call 555-123-4567 or email me@x.com", "555-123-4567")
        XCTAssertEqual(m?.type, "email"); XCTAssertEqual(m?.text, "me@x.com")
    }
    func testMatchSelectedPhone() {
        XCTAssertEqual(SmartActionDetector.matchSelectedPhone("+91-8817837644"), "+91-8817837644")
        XCTAssertEqual(SmartActionDetector.matchSelectedPhone("  (555) 123-4567  "), "(555) 123-4567")
        for s in ["call me at 555-123-4567 ok?", "", "   ", "just some words", "12345"] { XCTAssertNil(SmartActionDetector.matchSelectedPhone(s), s) }
    }
    func testAppLaunchChips() {
        let c = SmartActionDetector.appLaunchChips("+91-8817837644")
        func u(_ k: Character, _ cs: [SmartActionDetector.AppLaunchChip] = []) -> String? { (cs.isEmpty ? c : cs).first { $0.key == k }?.uri }
        XCTAssertEqual(u("p"), "tel:+918817837644")
        XCTAssertEqual(u("p"), SmartActionDetector.uri(SmartActionDetector.Match("phone", "Call", "+91-8817837644")))
        XCTAssertEqual(u("w"), "https://wa.me/918817837644")
        XCTAssertEqual(u("m"), "sms:+91-8817837644")
        XCTAssertEqual(u("t"), "https://t.me/+918817837644")
        XCTAssertEqual(u("s"), "https://signal.me/#p/+918817837644")
        let p = SmartActionDetector.appLaunchChips("(555) 123-4567")
        XCTAssertEqual(u("w", p), "https://wa.me/5551234567")
        XCTAssertEqual(u("t", p), "https://t.me/+5551234567")
        XCTAssertEqual(u("s", p), "https://signal.me/#p/+5551234567")
        XCTAssertEqual(u("m", p), "sms:(555) 123-4567")
        XCTAssertEqual(SmartActionDetector.appLaunchChips("555-123-4567").map { $0.key }, ["p", "w", "m", "t", "s"])
    }
    func testSmartPasteStripsTrackingParams() {
        XCTAssertEqual(SmartPasteText.clean("https://x.com/a?utm_source=t&id=3&fbclid=9"), "https://x.com/a?id=3")
    }
}
