import Foundation
import XCTest
@testable import ClackpadCore

/// Port of NoteCanvasTest.kt, NoteVaultImportTest.kt, NoteImportTest.kt (decode/name rules) and JotCapture rules.
final class NoteCanvasTests: XCTestCase {
    func card(_ id: String, _ x: Float, _ y: Float, z: Int = 0, style: CardStyle = .postit) -> CanvasCard {
        CanvasCard(id: id, x: x, y: y, w: style.w, h: style.h, style: style, color: 0, z: z)
    }
    func testHitTest() {
        let cards = [card("a", 0, 0, z: 1), card("b", 100, 100, z: 2), card("c", 400, 0, z: 0)]
        XCTAssertEqual("b", CanvasMath.hitTest(cards, 120, 120)?.id)
        XCTAssertEqual("a", CanvasMath.hitTest(cards, 10, 10)?.id)
        XCTAssertNil(CanvasMath.hitTest(cards, 300, 300))
        var h = card("h", 0, 0); h.hidden = true
        XCTAssertNil(CanvasMath.hitTest([h], 10, 10))
        XCTAssertEqual("z", CanvasMath.hitTest([card("a", 0, 0, z: 3), card("z", 0, 0, z: 3)], 5, 5)?.id)
    }
    func testZoomAboutAndClamp() {
        let cam = CanvasCamera(tx: 30, ty: 50, zoom: 1)
        let wx = CanvasMath.toWorldX(cam, 2, 300), wy = CanvasMath.toWorldY(cam, 2, 400)
        let z = CanvasMath.zoomAbout(cam, 2, 300, 400, 2.5)
        XCTAssertEqual(2.5, z.zoom)
        XCTAssertEqual(300, CanvasMath.toScreenX(z, 2, wx), accuracy: 0.01)
        XCTAssertEqual(400, CanvasMath.toScreenY(z, 2, wy), accuracy: 0.01)
        XCTAssertEqual(3, CanvasMath.zoomAbout(CanvasCamera(), 1, 0, 0, 99).zoom)
        XCTAssertEqual(0.25, CanvasMath.zoomAbout(CanvasCamera(), 1, 0, 0, 0.001).zoom)
    }
    func testFitAll() {
        let cards = [card("a", 0, 0), card("b", 1000, 600)]
        let cam = CanvasMath.fitAll(cards, 1, 400, 800)
        for c in cards {
            XCTAssertTrue(CanvasMath.toScreenX(cam, 1, c.x) >= 0 && CanvasMath.toScreenX(cam, 1, c.right) <= 400)
            XCTAssertTrue(CanvasMath.toScreenY(cam, 1, c.y) >= 0 && CanvasMath.toScreenY(cam, 1, c.bottom) <= 800)
        }
        XCTAssertEqual(200, (CanvasMath.toScreenX(cam, 1, 0) + CanvasMath.toScreenX(cam, 1, 1150)) / 2, accuracy: 0.5)
        XCTAssertEqual(1.25, CanvasMath.fitAll([card("a", 0, 0)], 1, 1000, 1000).zoom)
        let e = CanvasMath.fitAll([], 1, 400, 800)
        XCTAssertEqual(200, e.tx); XCTAssertEqual(400, e.ty)
    }
    func testAutoPlace() {
        let placed = CanvasMath.autoPlace([], ["a", "b", "c", "d", "e"])
        XCTAssertEqual([0, 190, 380, 570, 0], placed.map(\.x))
        XCTAssertEqual([0, 0, 0, 0, 190], placed.map(\.y))
        XCTAssertEqual(placed, CanvasMath.autoPlace([], ["a", "b", "c", "d", "e"]))
        XCTAssertEqual(190, CanvasMath.autoPlace([card("x", 0, 0)], ["n"])[0].x)
        XCTAssertEqual([0, 1, 2, 3, 4], placed.map(\.z))
    }
    func testVisibilityTiltHex() {
        let vis: [Float] = [0, 0, 400, 800]
        XCTAssertTrue(CanvasMath.isVisible(card("a", 380, 100), vis))
        XCTAssertFalse(CanvasMath.isVisible(card("b", 500, 100), vis))
        XCTAssertFalse(CanvasMath.isVisible(card("c", 0, 900), vis))
        XCTAssertEqual(CanvasMath.tilt("abc"), CanvasMath.tilt("abc"))
        for id in ["a", "bb", "ccc", "20261001-090000-x"] { XCTAssertTrue(abs(CanvasMath.tilt(id)) <= 1.8 + 1e-4) }
        // "a".hashCode() == 97 -> 97 % 5 = 2 -> (2 - 2) * 0.9 = 0; "bb" = 3136 -> 1 -> -0.9
        XCTAssertEqual(0, CanvasMath.tilt("a")); XCTAssertEqual(-0.9, CanvasMath.tilt("bb"), accuracy: 1e-6)
        XCTAssertEqual(0xFFFFE680, CanvasPalette.parseHex("#ffe680"))
        XCTAssertEqual(0xFFAABBCC, CanvasPalette.parseHex("abc"))
        XCTAssertNil(CanvasPalette.parseHex("#12345")); XCTAssertNil(CanvasPalette.parseHex("zzzzzz"))
        XCTAssertEqual("#FFE680", CanvasPalette.hex(0xFFFFE680))
        XCTAssertEqual(0xFF1E1B16, CanvasPalette.autoInk(CanvasPalette.cream))
        XCTAssertEqual(0xFFF2F2F2, CanvasPalette.autoInk(0xFF202020))
    }
    func testJsonRoundTripAndBadInput() {
        var a = card("a", 12.5, -40, z: 3); a.color = 0xFFFFB3C7
        var b = card("b", 1, 2, z: 1, style: .page); b.hidden = true
        let st = CanvasState(cards: ["a": a, "b": b], config: CanvasConfig(bg: .dots, pageColor: 0xFFFFFFFF, ink: 0xFF1F3A8A),
                             camera: CanvasCamera(tx: 10, ty: -5, zoom: 1.5))
        let text = CanvasJson.write(st)
        XCTAssertEqual(st, CanvasJson.parse(text))
        XCTAssertTrue(text.contains("\"version\": 1"))
        XCTAssertNil(CanvasJson.parse("not json"))
        let odd = CanvasJson.parse("{\"cards\":[{\"id\":\"x\",\"x\":1e9,\"y\":0},{\"id\":\"y\",\"x\":1,\"y\":2,\"w\":1,\"h\":99999},{\"x\":1}],\"zoom\":50}")!
        XCTAssertNil(odd.cards["x"])
        XCTAssertEqual(40, odd.cards["y"]?.w); XCTAssertEqual(2000, odd.cards["y"]?.h)
        XCTAssertEqual(3, odd.camera.zoom)
    }
    func testStoreKeepsCanvasAndParksBadFile() throws {
        let dir = DT.tempDir("canvas"); defer { try? FileManager.default.removeItem(at: dir) }
        let s = NoteStore(dir: dir)
        XCTAssertEqual(CanvasState(), s.loadCanvas())
        let st = CanvasState(cards: ["a": card("a", 5, 6)])
        s.saveCanvas(st)
        XCTAssertEqual(st, s.loadCanvas())
        DT.write(dir.appendingPathComponent(".canvas.json"), "{broken")
        XCTAssertEqual(CanvasState(), s.loadCanvas())
        XCTAssertTrue(DT.exists(dir.appendingPathComponent(".canvas.json.bad")))
    }
    func testReconcilePlacesNewNotesAndPendingAt() {
        func n(_ id: String, _ t: Int64) -> Note { Note(id: id, body: "# \(id)", created: t, modified: t) }
        let notes = [n("a", 1), n("b", 2), n("c", 3)]
        let (s1, changed) = CanvasReconcile.apply(CanvasState(), notes)
        XCTAssertTrue(changed)
        XCTAssertEqual(3, s1.cards.count)
        XCTAssertFalse(CanvasReconcile.apply(s1, notes).1)
        let (s2, _) = CanvasReconcile.apply(s1, notes + [n("d", 4)], pendingAt: (500, 500))
        XCTAssertEqual(425, s2.cards["d"]?.x)
        let links = CanvasLinks.compute([Note(id: "a", body: "# A\n[[B]] #t", created: 1, modified: 1),
                                         Note(id: "b", body: "# B\n#t", created: 2, modified: 2),
                                         Note(id: "c", body: "# C\n#t", created: 3, modified: 3)])
        XCTAssertTrue(links.contains(CanvasLink(a: "a", b: "b", kind: .link)))
        XCTAssertTrue(links.contains(CanvasLink(a: "b", b: "c", kind: .tag)))
        XCTAssertFalse(links.contains(CanvasLink(a: "a", b: "b", kind: .tag)))
    }
}

final class NoteImportTests: XCTestCase {
    func ok(_ r: NoteImport.Result) -> String? { if case .ok(let s) = r { return s }; return nil }
    func testDecode() {
        XCTAssertEqual("a\nb\nc", ok(NoteImport.decode(Array("a\r\nb\rc".utf8))))
        XCTAssertEqual("hé", ok(NoteImport.decode([0xEF, 0xBB, 0xBF] + Array("hé".utf8))))
        XCTAssertEqual("hi", ok(NoteImport.decode([0xFE, 0xFF, 0, 0x68, 0, 0x69])))
        XCTAssertEqual("hi", ok(NoteImport.decode([0xFF, 0xFE, 0x68, 0, 0x69, 0])))
        XCTAssertEqual(.refused("That does not look like a text file."), NoteImport.decode([0x41, 0, 0x42]))
        XCTAssertEqual(.refused("That file is not UTF-8 text."), NoteImport.decode([0x41, 0xC3, 0x28]))
        XCTAssertEqual(.refused("That file is larger than 2 MB, which is more than a note can hold."),
                       NoteImport.decode([UInt8](repeating: 0x61, count: NoteImport.maxBytes + 1)))
        XCTAssertEqual("", ok(NoteImport.decode([])))
    }
    func testTextLikeAndNames() {
        XCTAssertTrue(NoteImport.isTextLike("a.bin", "text/plain"))
        XCTAssertTrue(NoteImport.isTextLike("notes.MD", nil))
        XCTAssertTrue(NoteImport.isTextLike("x.log", "application/octet-stream"))
        XCTAssertFalse(NoteImport.isTextLike("pic.png", "image/png"))
        XCTAssertFalse(NoteImport.isTextLike("pic.png", nil))
        XCTAssertEqual("Imported file", NoteImport.titleFor("  "))
        XCTAssertEqual("ideas.md", NoteImport.titleFor(" ideas.md "))
        XCTAssertEqual("ideas.md", NoteImport.exportName(Note(id: "x", body: "", created: 0, modified: 0, meta: ["title": "ideas.txt"])))
    }
    func testImporterTextAndUrlDedup() throws {
        let root = DT.tempDir("imp"); defer { try? FileManager.default.removeItem(at: root) }
        let store = NoteStore(dir: root.appendingPathComponent("notes"))
        XCTAssertEqual(.refused("Nothing to save."), NoteImporter.importText("  \r\n ", store: store))
        guard case .imported(let n, false) = NoteImporter.importText(" hello\r\nworld ", store: store) else { return XCTFail() }
        XCTAssertEqual("hello\nworld", n.body)
        let f = root.appendingPathComponent("list.md"); DT.write(f, "milk\neggs")
        guard case .imported(let a, false) = NoteImporter.importURL(f, store: store) else { return XCTFail() }
        XCTAssertEqual("list.md", a.title); XCTAssertEqual(f.absoluteString, a.source)
        guard case .imported(let b, true) = NoteImporter.importURL(f, store: store) else { return XCTFail() }
        XCTAssertEqual(a.id, b.id)
        let png = root.appendingPathComponent("p.png"); DT.write(png, "x")
        XCTAssertEqual(.refused("That does not look like a text or Markdown file."), NoteImporter.importURL(png, store: store))
        XCTAssertNil(NoteImporter.writeBack(f, "new"))
        XCTAssertEqual("new", DT.read(f))
    }
    func testJotCapture() throws {
        XCTAssertTrue(JotCapture.blocked(privateMode: false, neverLearnField: false, sensitiveField: true))
        XCTAssertFalse(JotCapture.blocked(privateMode: false, neverLearnField: false, sensitiveField: false))
        XCTAssertEqual("sel", JotCapture.pickText(selected: " sel ", before: "a", after: "b"))
        XCTAssertEqual("ab", JotCapture.pickText(selected: "  ", before: "a", after: "b"))
        let long = Note(id: "x", body: "# " + String(repeating: "word ", count: 20), created: 0, modified: 0)
        XCTAssertTrue(JotCapture.confirmTitle(long).hasSuffix("…"))
        XCTAssertLessThanOrEqual(JotCapture.confirmTitle(long).count, 29)
        let root = DT.tempDir("jot"); defer { try? FileManager.default.removeItem(at: root) }
        let store = NoteStore(dir: root)
        var secure = FieldInfo(); secure.secure = true
        XCTAssertEqual(.blocked, JotCapture.capture(selected: "pw", before: nil, after: nil, field: secure, store: store))
        XCTAssertTrue(store.list().isEmpty)
        XCTAssertEqual(.empty, JotCapture.capture(selected: nil, before: " ", after: "", field: FieldInfo(), store: store))
        guard case .saved(_, let title, _) = JotCapture.capture(selected: nil, before: "Buy milk", after: "", field: FieldInfo(), store: store) else { return XCTFail() }
        XCTAssertEqual("Buy milk", title)
    }
    func testJotStripLayoutShrinksToFit() {
        let wide = JotStripMath.layout(["Save note", "Cancel"], band: DataRect(0, 0, 400, 60), duPerDp: 1) { Float($0.count * 8) }
        XCTAssertEqual(2, wide.rects.count)
        XCTAssertEqual(8, wide.rects[0].left)
        XCTAssertEqual(48, wide.rects[0].height)
        XCTAssertEqual(14, wide.fontDu)
        let tight = JotStripMath.layout(["Save note to Jotpad", "Open", "Cancel"], band: DataRect(0, 0, 200, 60), duPerDp: 1) { Float($0.count * 8) }
        XCTAssertLessThan(tight.fontDu, 14)
        XCTAssertEqual(JotStripMath.hitBox(DataRect(0, 10, 10, 30), 1).top, -14)
        XCTAssertTrue(JotStripMath.isPrimary("Save note")); XCTAssertFalse(JotStripMath.isPrimary("Cancel"))
    }
}

final class NoteVaultImportTests: XCTestCase {
    func testObsidianFrontMatter() {
        let p = NoteVaultImport.parseMarkdown("Trips/Lisbon trip.md",
            "---\ncreated: 2026-10-01T09:00:00Z\nmodified: 2026-10-02\ntags:\n  - travel\n  - plans/2026\naliases: [x]\n---\n# Lisbon trip\nSee [[Packing list]]. #travel\n")
        XCTAssertEqual("# Lisbon trip\nSee [[Packing list]]. #travel\n\n#plans-2026\n", p.body)
        XCTAssertEqual(NoteFormat.createdFromId("20261001-090000-x"), p.created)
        XCTAssertEqual(NoteFormat.createdFromId("20261002-000000-x"), p.modified)
        XCTAssertTrue(p.meta.isEmpty)
    }
    func testFileNameBecomesTitle() {
        let p = NoteVaultImport.parseMarkdown("Packing list.md", "Passport, charger.\n")
        XCTAssertEqual("Packing list", p.meta["title"])
        XCTAssertEqual("Passport, charger.\n", p.body)
        XCTAssertEqual("Packing list", Note(id: "id", body: p.body, created: 0, modified: 0, meta: p.meta).title)
    }
    func testFlowListsAndTitleKey() {
        XCTAssertEqual("a b\n\n#one #two\n", NoteVaultImport.parseMarkdown("n.md", "---\ntags: [one, two]\n---\na b\n").body)
        XCTAssertTrue(NoteVaultImport.parseMarkdown("n.md", "---\ntags: one, #two\n---\nx\n").body.hasSuffix("#one #two\n"))
        XCTAssertEqual("Custom", NoteVaultImport.parseMarkdown("n.md", "---\ntitle: \"Custom\"\n---\nx\n").meta["title"])
    }
    func testUnclosedFrontMatterAndStrictDates() {
        let txt = "---\ncreated: 2026-10-01\nno end here\n"
        XCTAssertEqual(txt, NoteVaultImport.parseMarkdown("n.md", txt).body)
        XCTAssertNil(NoteVaultImport.parseDate("yesterday"))
        XCTAssertNil(NoteVaultImport.parseDate("2026-13-45"))
        XCTAssertEqual(NoteFormat.createdFromId("20261001-093000-x"), NoteVaultImport.parseDate("2026-10-01 09:30"))
        XCTAssertEqual(NoteFormat.createdFromId("20261001-090000-x"), NoteVaultImport.parseDate("2026-10-01T10:00:00+01:00"))
        XCTAssertEqual(NoteFormat.createdFromId("20261001-090000-x").map { $0 + 250 }, NoteVaultImport.parseDate("2026-10-01T09:00:00.250Z"))
    }
    func testLogseqProperties() {
        let p = NoteVaultImport.parseMarkdown("pages/Packing list.md",
            "created:: 2026-10-01T12:00:00Z\ntags:: [[travel]], [[gear]]\n\n- # Packing list\n  Passport.\n")
        XCTAssertEqual("- # Packing list\n  Passport.\n\n#travel #gear\n", p.body)
        XCTAssertEqual(NoteFormat.createdFromId("20261001-120000-x"), p.created)
    }
    func testIsNoteFile() {
        XCTAssertTrue(NoteVaultImport.isNoteFile("a/b.md")); XCTAssertTrue(NoteVaultImport.isNoteFile("x.TXT"))
        XCTAssertFalse(NoteVaultImport.isNoteFile(".obsidian/app.json")); XCTAssertFalse(NoteVaultImport.isNoteFile(".trash/x.md"))
        XCTAssertFalse(NoteVaultImport.isNoteFile("../evil.md")); XCTAssertFalse(NoteVaultImport.isNoteFile("a/pic.png"))
        XCTAssertFalse(NoteVaultImport.isNoteFile("Clackpad.canvas"))
    }
    func testZipReadingSkipsJunkAndRefusesBinaries() throws {
        let big = [UInt8](repeating: 0x61, count: NoteImport.maxBytes + 10)
        let zip = DataZipWriter.stored([("ok.md", Array("hi".utf8)), (".obsidian/x.json", [1]), ("bin.md", [0x41, 0, 0x42]),
                                        ("huge.md", big), ("pic.png", [1, 2]), ("dir/two.md", Array("two".utf8))])
        let entries = try NoteVaultImport.readZip(zip)
        XCTAssertEqual(["ok.md", "bin.md", "huge.md", "dir/two.md"], entries.map(\.path))
        XCTAssertEqual(.ok("hi"), entries[0].result)
        if case .ok = entries[1].result { XCTFail() }
        if case .ok = entries[2].result { XCTFail() }
        XCTAssertThrowsError(try NoteVaultImport.readZip(Data([1, 2, 3, 4])))
    }
    func testObsidianExportImportsBack() throws {
        let root = DT.tempDir("vault2"); defer { try? FileManager.default.removeItem(at: root) }
        let s1 = NoteStore(dir: root.appendingPathComponent("src"))
        let a = try s1.create("# Lisbon trip\nSee [[Packing: list]]. #travel\n", createdAt: 1_790_000_000_000)!
        let b = try s1.create("# Packing: list\nPassport. #travel #gear\n", createdAt: 1_790_100_000_000)!
        let zip = NoteExport.zip(NoteExport.obsidian(s1.list()))
        let s2 = NoteStore(dir: root.appendingPathComponent("dst"))
        XCTAssertEqual(2, NoteVaultImport.importAll(s2, try NoteVaultImport.readZip(zip)).imported)
        let got = s2.list().sorted { $0.created < $1.created }
        XCTAssertEqual([a.created / 1000 * 1000, b.created / 1000 * 1000], got.map(\.created))
        XCTAssertEqual("Lisbon trip", got[0].displayTitle)
        XCTAssertEqual("Packing list", got[1].displayTitle)
        XCTAssertEqual(got[1].id, NoteIndex(got).resolve(got[0].links[0])?.id)
        XCTAssertEqual(["travel"], got[0].tags)
        XCTAssertEqual(["travel", "gear"], got[1].tags)
        XCTAssertEqual(0, NoteVaultImport.importAll(s2, try NoteVaultImport.readZip(zip)).imported)
        let tree = root.appendingPathComponent("tree")
        XCTAssertEqual(4, NoteExportIo.writeTree(tree, NoteExport.logseq(s1.list())))
        let s3 = NoteStore(dir: root.appendingPathComponent("dst3"))
        guard case .done(let sum) = NoteExportIo.importTree(tree, store: s3) else { return XCTFail() }
        XCTAssertEqual(4, sum.imported)
    }
}
