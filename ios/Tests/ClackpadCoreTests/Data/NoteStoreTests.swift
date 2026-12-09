import Foundation
import XCTest
@testable import ClackpadCore

/// Port of NoteStoreTest.kt: round trips, atomic writes, crash cleanup, order, trash, limits.
final class NoteStoreTests: XCTestCase {
    var root: URL!
    var now: Int64 = 1_792_000_000_000
    override func setUp() { root = DT.tempDir("notes"); now = 1_792_000_000_000 }
    override func tearDown() { try? FileManager.default.removeItem(at: root) }
    var dir: URL { root.appendingPathComponent("notes") }
    func store() -> NoteStore { NoteStore(dir: dir, clock: { [unowned self] in self.now }) }

    func testCreateThenGetRoundTripsTheExactText() throws {
        let s = store()
        let body = "# Idea\n\nline two with unicode: café 日本語 🙂\n#tag [[Other]]"
        let n = try s.create(body)!
        XCTAssertEqual(body, s.get(n.id)!.body)
        XCTAssertEqual("Idea", n.title)
        XCTAssertEqual(["tag"], n.tags)
        XCTAssertEqual(["Other"], n.links)
    }
    func testFileOnDiskIsPlainMarkdownNamedById() throws {
        let s = store()
        let n = try s.create("# Hello\nbody")!
        let f = dir.appendingPathComponent(n.id + ".md")
        XCTAssertTrue(DT.exists(f))
        XCTAssertEqual("# Hello\nbody", DT.read(f))
        XCTAssertTrue(DT.matches("\\d{8}-\\d{6}-hello", n.id), n.id)
    }
    func testUpdateReplacesBodyAndKeepsMeta() throws {
        let s = store()
        let n = try s.create("a", meta: ["title": "keep.md", "source": "content://x"])!
        let u = try s.update(n.id, body: "b")!
        XCTAssertEqual("b", u.body); XCTAssertEqual("keep.md", u.title); XCTAssertEqual("content://x", u.source)
        XCTAssertEqual("keep.md", s.get(n.id)!.title)
        XCTAssertTrue(DT.read(dir.appendingPathComponent(n.id + ".md")).hasPrefix("---\ntitle: keep.md\nsource: content://x\n---\n\nb"))
    }
    func testUpdateOfMissingNoteIsNil() throws { XCTAssertNil(try store().update("nope", body: "x")) }
    func testNoTempFileLeftBehind() throws {
        let s = store()
        let n = try s.create("x")!
        try s.update(n.id, body: "y")
        XCTAssertFalse(DT.names(dir).contains { $0.hasSuffix(".tmp") })
    }
    func testHalfWrittenTempNextToRealNoteIsDiscarded() throws {
        let s = store()
        let n = try s.create("original")!
        DT.write(dir.appendingPathComponent(n.id + ".md.tmp"), "orig")
        let again = NoteStore(dir: dir, clock: { 0 })
        XCTAssertEqual(1, again.recover())
        XCTAssertEqual("original", again.get(n.id)!.body)
        XCTAssertFalse(DT.names(dir).contains { $0.hasSuffix(".tmp") })
    }
    func testOrphanTempOfNewNoteIsPromoted() {
        DT.write(dir.appendingPathComponent("20260101-000000-new.md.tmp"), "typed before the crash")
        let s = store()
        XCTAssertEqual(1, s.recover())
        XCTAssertEqual("typed before the crash", s.get("20260101-000000-new")!.body)
    }
    func testListIsNewestFirst() throws {
        let s = store()
        let a = try s.create("first")!
        now += 61_000; let b = try s.create("second")!
        now += 61_000; let c = try s.create("third")!
        XCTAssertEqual([c.id, b.id, a.id], s.list().map(\.id))
    }
    func testSameSecondNotesGetDistinctIds() throws {
        let s = store()
        let a = try s.create("same")!, b = try s.create("same")!, c = try s.create("same")!
        XCTAssertEqual(3, Set([a.id, b.id, c.id]).count)
        XCTAssertEqual(3, s.list().count)
    }
    func testDeleteMovesToTrashAndRestoreBringsItBack() throws {
        let s = store()
        let n = try s.create("keep me\n#t")!
        let gone = s.delete(n.id)!
        XCTAssertNil(s.get(n.id)); XCTAssertTrue(s.list().isEmpty)
        XCTAssertTrue(DT.exists(dir.appendingPathComponent(".trash/\(n.id).md")))
        let back = s.restore(gone)!
        XCTAssertEqual("keep me\n#t", back.body); XCTAssertEqual(n.id, back.id)
        XCTAssertEqual(1, s.list().count)
    }
    func testRestoreFallsBackToRewriting() throws {
        let s = store()
        let n = try s.create("text")!
        let gone = s.delete(n.id)!
        try FileManager.default.removeItem(at: dir.appendingPathComponent(".trash/\(n.id).md"))
        XCTAssertEqual("text", s.restore(gone)!.body)
    }
    func testRestoreFromTrashAndPeekTrash() throws {
        let s = store()
        let n = try s.create("x")!
        s.delete(n.id)
        XCTAssertEqual("x", s.peekTrash(n.id)!.body)
        XCTAssertNil(s.get(n.id))
        XCTAssertEqual("x", s.restoreFromTrash(n.id)!.body)
        XCTAssertNotNil(s.get(n.id))
        XCTAssertNil(s.restoreFromTrash("missing"))
    }
    func testOldTrashIsPurged() throws {
        let s = store()
        let n = try s.create("old")!
        s.delete(n.id)
        now += NoteStore.trashKeepMs + 1000
        XCTAssertEqual(1, s.purgeTrash())
        XCTAssertNil(s.peekTrash(n.id))
    }
    func testHostileIdsAreSafeNoOps() throws {
        let s = store()
        XCTAssertNil(s.delete("nope"))
        XCTAssertNil(s.delete("../etc/passwd"))
        XCTAssertNil(s.get("../x")); XCTAssertNil(try s.update("a/b", body: "x")); XCTAssertNil(s.get(".trash"))
    }
    func testDuplicateTitlesAllowed() throws {
        let s = store()
        try s.create("# Same\none"); try s.create("# Same\ntwo")
        XCTAssertEqual(["Same", "Same"], s.list().map(\.title))
    }
    func testNoteOverSizeLimitIsRefused() throws {
        let s = store()
        XCTAssertNil(try s.create(String(repeating: "x", count: NoteStore.maxBytes + 1)))
        let n = try s.create("small")!
        XCTAssertNil(try s.update(n.id, body: String(repeating: "y", count: NoteStore.maxBytes + 1)))
        XCTAssertEqual("small", s.get(n.id)!.body)
    }
    func testNonNoteFilesIgnored() throws {
        let s = store()
        try s.create("real")
        DT.write(dir.appendingPathComponent("readme.txt"), "x"); DT.write(dir.appendingPathComponent(".hidden.md"), "x")
        XCTAssertEqual(1, s.list().count)
    }
    func testHandDroppedFileIsListed() {
        let s = store()
        DT.write(dir.appendingPathComponent("dropped.md"), "# Dropped in\nfrom a file manager")
        let n = s.list()
        XCTAssertEqual(1, n.count)
        XCTAssertEqual("Dropped in", n[0].title); XCTAssertEqual("dropped", n[0].id)
    }
    func testSearch() throws {
        let s = store()
        try s.create("# Groceries\nmilk and EGGS #home")
        try s.create("# Work\nship the build #work")
        XCTAssertEqual(1, s.search("eggs").count)
        XCTAssertEqual(1, s.search("milk groceries").count)
        XCTAssertEqual(0, s.search("milk work").count)
        XCTAssertEqual(1, s.search("#hom").count)
        XCTAssertEqual(0, s.search("#milk").count)
        XCTAssertEqual(2, s.search("   ").count)
    }
    func testConcurrentCreatesAndUpdates() {
        let s = store()
        let lock = NSLock()
        var ids: [String] = []
        DispatchQueue.concurrentPerform(iterations: 40) { i in
            let n = try! s.create("note \(i)")!
            lock.lock(); ids.append(n.id); lock.unlock()
            _ = try? s.update(n.id, body: "note \(i) updated")
        }
        XCTAssertEqual(40, Set(ids).count)
        let all = s.list()
        XCTAssertEqual(40, all.count)
        XCTAssertTrue(all.allSatisfy { $0.body.hasSuffix("updated") })
        XCTAssertFalse(DT.names(dir).contains { $0.hasSuffix(".tmp") })
    }
    func testTwoStoresOnSameFolderShareNotes() throws {
        let a = store(), b = store()
        let n = try a.create("shared")!
        XCTAssertEqual("shared", b.get(n.id)!.body)
        XCTAssertNotEqual(0, b.list().count)
    }
    func testSharedUsesAppGroupNotesFolder() throws {
        AppGroup.rootOverride = root
        defer { AppGroup.rootOverride = nil; NoteStore.shared = NoteStore(dir: root) }
        let n = try NoteStore.shared.save(body: "# Shared\nx")!
        XCTAssertTrue(DT.exists(root.appendingPathComponent("notes/\(n.id).md")))
        XCTAssertEqual("Shared", NoteStore.shared.load(n.id)?.title)
        XCTAssertEqual("y", try NoteStore.shared.save(id: n.id, body: "y")?.body)
    }
    func testDiskFullLeavesOldTextAndNoTemp() throws {
        let s = store()
        let n = try s.create("safe")!
        DataFiles.writeHook = { url, data in
            try Data(data.prefix(2)).write(to: url)
            throw CocoaError(.fileWriteOutOfSpace)
        }
        defer { DataFiles.writeHook = nil }
        XCTAssertThrowsError(try s.update(n.id, body: "new text"))
        XCTAssertThrowsError(try s.create("another"))
        DataFiles.writeHook = nil
        XCTAssertEqual("safe", s.get(n.id)!.body)
        XCTAssertFalse(DT.names(dir).contains { $0.hasSuffix(".tmp") })
        XCTAssertEqual(1, s.list().count)
    }
}
