import Foundation
import XCTest
@testable import ClackpadCore

/// Port of NoteTextTest.kt: Jotpad text grammar (NoteText) and on-disk shape (NoteFormat).
final class NoteTextTests: XCTestCase {
    func sub(_ s: String, _ a: Int, _ b: Int) -> String { (s as NSString).substring(with: NSRange(location: a, length: b - a)) }

    func testTitleIsFirstLineWithRealText() {
        XCTAssertEqual("Buy milk", NoteText.title("Buy milk\nand eggs"))
        XCTAssertEqual("Buy milk", NoteText.title("\n\n  Buy milk  \nlater"))
    }
    func testTitleDropsHeadingMarker() {
        XCTAssertEqual("Plan", NoteText.title("# Plan\nbody"))
        XCTAssertEqual("Plan", NoteText.title("### Plan"))
    }
    func testHashGluedToWordStaysInTitle() { XCTAssertEqual("#idea buy milk", NoteText.title("#idea buy milk")) }
    func testBlankAndHashOnlyNotesHaveNoTitle() {
        XCTAssertEqual("", NoteText.title(""))
        XCTAssertEqual("", NoteText.title("   \n\n"))
        XCTAssertEqual("", NoteText.title("###\n"))
    }
    func testLongTitleIsCapped() { XCTAssertEqual(NoteText.titleMax, NoteText.title(String(repeating: "x", count: 500)).count) }
    func testTitleKey() { XCTAssertEqual(NoteText.titleKey("My   Idea "), NoteText.titleKey("my idea")) }
    func testLinksInOrderDeduplicated() {
        XCTAssertEqual(["Alpha", "beta"], NoteText.links("see [[Alpha]] and [[beta]] and again [[ALPHA ]]"))
    }
    func testAliasIgnored() { XCTAssertEqual(["Alpha"], NoteText.links("[[Alpha|the first one]]")) }
    func testMalformedLinks() {
        XCTAssertTrue(NoteText.links("[[]] [[ ]] [single] [[unclosed").isEmpty)
        XCTAssertTrue(NoteText.links("[[a\nb]]").isEmpty)
    }
    func testUnicodeLinkTargets() {
        XCTAssertEqual(["日本語のノート", "Café Münster"], NoteText.links("[[日本語のノート]] x [[Café Münster]]"))
    }
    func testLinksInsideCodeIgnored() {
        XCTAssertEqual(["A"], NoteText.links("real [[A]]\n```\n[[Fenced]]\n```\nand `[[Inline]]` done"))
    }
    func testTagsLowercasedAndDeduplicated() { XCTAssertEqual(["idea", "to-do"], NoteText.tags("#Idea and #to-do and #IDEA")) }
    func testUnicodeTags() { XCTAssertEqual(["café", "日本語", "naïve_tag"], NoteText.tags("#café #日本語 (#naïve_tag)")) }
    func testNotTags() {
        XCTAssertTrue(NoteText.tags("C# and F# are languages").isEmpty)
        XCTAssertTrue(NoteText.tags("see https://example.com/page#anchor ok").isEmpty)
        XCTAssertTrue(NoteText.tags("issue #123 and #2024").isEmpty)
        XCTAssertTrue(NoteText.tags("# Heading with a space").isEmpty)
        XCTAssertTrue(NoteText.tags("price: 5#").isEmpty)
    }
    func testTagAfterBracketOrQuote() { XCTAssertEqual(["a", "b", "c"], NoteText.tags("(#a) \"#b\" [#c]")) }
    func testTagsInLinkOrCodeAreNotTags() {
        XCTAssertTrue(NoteText.tags("[[Title #notatag]]").isEmpty)
        XCTAssertEqual(["real"], NoteText.tags("#real\n```\n#fenced\n```\n`#inline`"))
    }
    func testOverlongTagIgnored() { XCTAssertTrue(NoteText.tags("#" + String(repeating: "a", count: NoteText.tagMax + 1)).isEmpty) }
    func testSnippet() {
        XCTAssertEqual("line two line three", NoteText.snippet("Title\nline two\n\nline three"))
        XCTAssertEqual("", NoteText.snippet("Title only"))
        let s = NoteText.snippet("T\n" + String(repeating: "word ", count: 100), max: 40)
        XCTAssertTrue(s.hasSuffix("…"))
        XCTAssertTrue(s.count <= 41)
    }
    func testMarks() {
        let text = "go [[Alpha]] and #beta"
        let m = NoteText.marks(text)
        XCTAssertEqual(2, m.count)
        XCTAssertEqual("[[Alpha]]", sub(text, m[0].start, m[0].end)); XCTAssertTrue(m[0].isLink)
        XCTAssertEqual("#beta", sub(text, m[1].start, m[1].end)); XCTAssertFalse(m[1].isLink)
    }
    func testBareNoteHasNoFrontMatter() {
        XCTAssertEqual("hello", NoteFormat.serialize("hello", meta: [:]))
        let p = NoteFormat.parse("hello")
        XCTAssertTrue(p.meta.isEmpty); XCTAssertEqual("hello", p.body)
    }
    func testMetaRoundTrips() {
        let meta = ["title": "ideas.md", "source": "content://x/y%20z", "from": "20260101-000000-a"]
        let text = NoteFormat.serialize("# Body\n\ntext", meta: meta)
        XCTAssertTrue(text.hasPrefix("---\n"))
        let p = NoteFormat.parse(text)
        XCTAssertEqual(meta, p.meta); XCTAssertEqual("# Body\n\ntext", p.body)
    }
    func testUnknownYamlKeysMeanNotOurs() {
        let jekyll = "---\nlayout: post\ntitle: Hi\n---\n\nbody"
        let p = NoteFormat.parse(jekyll)
        XCTAssertTrue(p.meta.isEmpty); XCTAssertEqual(jekyll, p.body)
    }
    func testBodyStartingWithFenceRoundTrips() {
        let body = "---\ntitle: mine\n---\n\ntext"
        let p = NoteFormat.parse(NoteFormat.serialize(body, meta: [:]))
        XCTAssertTrue(p.meta.isEmpty); XCTAssertEqual(body, p.body)
    }
    func testParseToleratesBomAndCrlf() {
        let p = NoteFormat.parse("\u{FEFF}---\r\ntitle: a.md\r\n---\r\n\r\nx")
        XCTAssertEqual("a.md", p.meta["title"]); XCTAssertEqual("x", p.body)
    }
    func testMetaCannotSmuggleNewline() {
        XCTAssertEqual("a b: c", NoteFormat.parse(NoteFormat.serialize("b", meta: ["source": "a\nb: c"])).meta["source"])
    }
    func testIdsAreUtcPlusSlug() {
        let ms: Int64 = 1_792_000_000_000
        let id = NoteFormat.idFor(ms, body: "# Hello, World!\nx")
        XCTAssertTrue(DT.matches("\\d{8}-\\d{6}-hello-world", id), id)
        XCTAssertEqual(ms / 1000, NoteFormat.createdFromId(id)! / 1000)
        XCTAssertNil(NoteFormat.createdFromId("not-a-note"))
    }
    func testSlug() {
        XCTAssertEqual("café-münster", NoteFormat.slug("Café Münster"))
        XCTAssertEqual("note", NoteFormat.slug("!!!"))
        XCTAssertTrue(NoteFormat.slug(String(repeating: "x", count: 200)).count <= 40)
    }
    func testTwoMegabyteNoteParsesInEveryShape() {
        let shapes = [
            String(repeating: "x", count: 2_000_000),
            String(repeating: "word #tag [[Link]] and `code` text\n", count: 60_000),
            String(repeating: "\n", count: 2_000_000),
            String(repeating: "[[", count: 500_000),
            String(repeating: "#", count: 1_000_000),
        ]
        for body in shapes {
            let t0 = Date()
            _ = NoteText.title(body); _ = NoteText.tags(body); _ = NoteText.links(body); _ = NoteText.snippet(body)
            let s = Date().timeIntervalSince(t0)
            XCTAssertTrue(s < 30, "a \(body.utf16.count)-char note took \(s) s")
        }
    }
}
