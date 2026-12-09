import Foundation
import XCTest
@testable import ClackpadCore

/// Port of NoteGraphTest.kt and NoteExportTest.kt.
final class NoteGraphTests: XCTestCase {
    var seq: Int64 = 0
    func note(_ body: String, _ meta: [String: String] = [:], id: String? = nil) -> Note {
        seq += 1
        let t: Int64 = 1_700_000_000_000 + seq * 60_000
        return Note(id: id ?? String(format: "n%03d", seq), body: body, created: t, modified: t, meta: meta)
    }
    func graph(_ n: Note...) -> NoteGraph { NoteGraph.build(n) }
    func edgeSet(_ g: NoteGraph) -> Set<String> { Set(g.edges.map { "\(g.nodes[$0.a].label)|\($0.rel.code)|\(g.nodes[$0.b].label)" }) }

    func testWikiLinkIsDirectedEdge() {
        let g = graph(note("# A\nsee [[B]]"), note("# B\nbody"))
        XCTAssertEqual(["A|h|B"], edgeSet(g))
        XCTAssertEqual(2, g.nodes.count)
        XCTAssertTrue(g.nodes.allSatisfy { $0.kind == .note })
    }
    func testLinkMatchingIgnoresCaseAndSpacing() {
        let g = graph(note("# A\n[[ the   b note ]]"), note("# The B Note"))
        XCTAssertEqual(1, g.edges.count); XCTAssertEqual(.link, g.edges[0].rel)
    }
    func testLinkToMissingTitleMakesStub() {
        let g = graph(note("# A\n[[Ghost]] and [[ghost]]"), note("# C\n[[Ghost]]"))
        let stubs = g.nodes.filter { $0.kind == .stub }
        XCTAssertEqual(1, stubs.count)
        XCTAssertEqual("Ghost", stubs[0].label); XCTAssertNil(stubs[0].noteId)
        XCTAssertTrue(stubs[0].excerpt.hasPrefix("Not written yet"))
        XCTAssertEqual(["A|h|Ghost", "C|h|Ghost"], edgeSet(g))
    }
    func testSharedTagMakesHub() {
        let g = graph(note("# A\n#idea"), note("# B\n#IDEA"), note("# C\n#solo"))
        let hubs = g.nodes.filter { $0.kind == .tag }
        XCTAssertEqual(1, hubs.count)
        XCTAssertEqual("#idea", hubs[0].label)
        XCTAssertEqual(["A|s|#idea", "B|s|#idea"], edgeSet(g))
        XCTAssertFalse(g.nodes.contains { $0.label == "#solo" })
        XCTAssertTrue(hubs[0].excerpt.hasPrefix("2 notes tagged #idea"))
    }
    func testSplitFromEdge() {
        let parent = note("# Parent\nlong text")
        let child = note("# Child\npiece", ["from": parent.id])
        XCTAssertEqual(["Child|m|Parent"], edgeSet(graph(parent, child)))
        XCTAssertTrue(graph(note("# Child", ["from": "gone"])).edges.isEmpty)
    }
    func testSelfLinkAndDuplicates() {
        XCTAssertTrue(graph(note("# A\n[[A]]")).edges.isEmpty)
        XCTAssertEqual(1, graph(note("# A\n[[B]] [[B]]"), note("# B")).edges.count)
    }
    func testSameTitleUniqueLabelsLinkResolvesToOldest() {
        let g = graph(note("# Same\none"), note("# Same\ntwo"), note("# C\n[[same]]"))
        XCTAssertEqual(["Same", "Same (2)", "C"], g.nodes.map(\.label))
        XCTAssertEqual(["C|h|Same"], edgeSet(g))
    }
    func testNoteTitledLikeHubDoesNotCollide() {
        let labels = graph(note("# #idea"), note("# A\n#idea"), note("# B\n#idea")).nodes.map { $0.label.lowercased() }
        XCTAssertEqual(labels.count, Set(labels).count)
    }
    func testUntitled() { XCTAssertEqual(["Untitled", "Untitled (2)"], graph(note("   "), note("\n")).nodes.map(\.label)) }
    func testDeterministic() {
        let notes = [note("# A\n[[B]] #t"), note("# B\n#t [[Ghost]]"), note("# C\n#t")]
        let x = NotesGraphData(NoteGraph.build(notes)), y = NotesGraphData(NoteGraph.build(notes.reversed()))
        XCTAssertEqual(x.nodesTsv, y.nodesTsv); XCTAssertEqual(x.edgesTsv, y.edgesTsv); XCTAssertEqual(x.wordsTsv, y.wordsTsv)
    }
    func testNodeIdIsPosition() {
        let g = graph(note("# A\n[[B]]"), note("# B"), note("# C\n[[Ghost]]"))
        for (i, n) in g.nodes.enumerated() { XCTAssertEqual(i, n.index) }
        XCTAssertEqual(["A", "B", "C", "Ghost"], g.nodes.map(\.label))
    }
    func sample() -> [Note] {
        [note("# Alpha\n[[Beta]] [[Ghost]] #topic"), note("# Beta\n#topic body"), note("# 2025 plans\n[[Alpha]]"),
         note("# Émile's note\n#topic"), note("# 日本語\nx"), note("# Tabby\ttitle\nwith\ttab", id: "tabby")]
    }
    func testTsvsParseAndEveryIdResolves() {
        let d = NotesGraphData(NoteGraph.build(sample()))
        let lines = d.nodesTsv.split(separator: "\n").map(String.init)
        XCTAssertEqual(d.graph.nodes.count, lines.count)
        let lemmas = lines.map { String($0.split(separator: "\t", omittingEmptySubsequences: false)[0]) }
        for l in lines { XCTAssertEqual(1, l.filter { $0 == "\t" }.count) }
        for e in d.edgesTsv.split(separator: "\n") {
            XCTAssertTrue(DT.matches("[0-9a-z]+,[hsm],[0-9a-z]+", String(e)))
            let p = e.split(separator: ",")
            XCTAssertTrue(Int(p[0], radix: 36)! < lemmas.count && Int(p[2], radix: 36)! < lemmas.count)
        }
        var words: [String: [Int]] = [:]
        for l in d.wordsTsv.split(separator: "\n") {
            let p = l.split(separator: "\t", omittingEmptySubsequences: false)
            words[String(p[0])] = p[1].split(separator: ",").map { Int($0, radix: 36)! }
        }
        for n in d.graph.nodes { XCTAssertEqual([n.index], words[n.label.lowercased()]) }
        XCTAssertTrue(d.nodesTsv.hasSuffix("\n") && d.edgesTsv.hasSuffix("\n"))
    }
    func testControlCharactersFlattened() {
        let nasty = note("# A\tB\u{1E}C\u{1F}D\nE\nbody\twith\ttabs\u{1F} and\u{1E}control", id: "nasty")
        let d = NotesGraphData(NoteGraph.build([nasty]))
        XCTAssertFalse(d.graph.nodes[0].label.unicodeScalars.contains { $0 == "\t" || $0 == "\n" || $0 == "\u{1E}" || $0 == "\u{1F}" })
        let shard = d.glossShard("a")
        XCTAssertEqual(1, shard.split(separator: "\n").count)
        let payload = String(shard.dropLast()).components(separatedBy: "\t").dropFirst().joined(separator: "\t")
        XCTAssertEqual(1, payload.unicodeScalars.filter { $0 == "\u{1F}" }.count)
        XCTAssertFalse(payload.unicodeScalars.contains("\u{1E}"))
    }
    func testGlossShardsKeyedByFirstLetter() {
        let d = NotesGraphData(NoteGraph.build(sample()))
        XCTAssertTrue(d.glossShard("a").hasPrefix("alpha\tn\u{1F}"))
        XCTAssertTrue(d.glossShard("_").contains("2025 plans\t"))
        XCTAssertEqual("", d.glossShard("q"))
    }
    func testLinkChips() {
        let a = note("# A\n[[B]] [[Ghost]]"), b = note("# B\n[[A]]")
        let idx = NoteIndex([a, b])
        let chips = LinkChips.build(idx, a)
        XCTAssertEqual(["→ B", "→ Ghost", "← B"], chips.map(\.label))
        XCTAssertEqual("Links to Ghost", chips[1].desc); XCTAssertTrue(chips[1].stub); XCTAssertEqual("Ghost", chips[1].stubTitle)
        XCTAssertEqual("Linked from B", chips[2].desc); XCTAssertEqual(b.id, chips[2].noteId)
        let gate = ChangeGate()
        XCTAssertTrue(gate.changed(1)); XCTAssertFalse(gate.changed(1)); XCTAssertTrue(gate.changed(2))
    }
}

final class NoteExportTests: XCTestCase {
    func note(_ id: String, _ body: String, _ plus: Int64 = 0, _ meta: [String: String] = [:]) -> Note {
        let c = NoteFormat.createdFromId(id)!
        return Note(id: id, body: body, created: c, modified: c + plus, meta: meta)
    }
    lazy var a = note("20261001-090000-lisbon-trip", "# Lisbon trip\nSee [[Packing: list]] and [[Nowhere]]. #travel\n", 3_600_000)
    lazy var b = note("20261001-120000-packing-list", "# Packing: list\nPassport. #travel #gear\n\n- charger\n- adapter\n")
    lazy var c = note("20261002-080000-lisbon-trip-2", "# Lisbon trip\nsecond, with `[[Packing: list]]` in code and [[lisbon TRIP|the first]]\n```\n[[Packing: list]]\n```\n")
    var notes: [Note] { [c, a, b] }
    func byPath(_ f: [NoteExport.ExportFile]) -> [String: String] { Dictionary(f.map { ($0.path, $0.text) }, uniquingKeysWith: { x, _ in x }) }

    func testSanitizeAndAssignNames() {
        XCTAssertEqual("Packing list", NoteExport.sanitizeName("Packing: list"))
        XCTAssertEqual("a b c d", NoteExport.sanitizeName("a/b\\c|d"))
        XCTAssertEqual("tag note", NoteExport.sanitizeName("#tag [note]^"))
        XCTAssertEqual("ideas", NoteExport.sanitizeName("ideas.md"))
        XCTAssertEqual("v1.2", NoteExport.sanitizeName("v1.2"))
        XCTAssertEqual("Untitled", NoteExport.sanitizeName("???"))
        XCTAssertEqual("Untitled", NoteExport.sanitizeName("..."))
        XCTAssertEqual("con_", NoteExport.sanitizeName("con"))
        XCTAssertEqual(100, NoteExport.sanitizeName(String(repeating: "x", count: 300)).utf16.count)
        XCTAssertEqual(99, NoteExport.sanitizeName(String(repeating: "a", count: 99) + "😀").utf16.count)
        let names = NoteExport.assignNames(notes)
        XCTAssertEqual("Lisbon trip", names[a.id]); XCTAssertEqual("Lisbon trip 2", names[c.id]); XCTAssertEqual("Packing list", names[b.id])
        let x = note("20261001-090000-x", "# Hello"), y = note("20261001-090001-y", "# hello"), z = note("20261001-090002-z", "# HELLO 2")
        let clash = NoteExport.assignNames([x, y, z])
        XCTAssertEqual(["Hello", "hello 2", "HELLO 2 2"], [clash[x.id]!, clash[y.id]!, clash[z.id]!])
    }
    func testConvertLinks() {
        let idx = NoteIndex(notes), names = NoteExport.assignNames(notes)
        XCTAssertEqual("See [[Packing list|Packing: list]] and [[Nowhere]]. #travel\n",
                       NoteExport.convertLinks("See [[Packing: list]] and [[Nowhere]]. #travel\n", index: idx, names: names))
        let out = NoteExport.convertLinks(c.body, index: idx, names: names)
        XCTAssertTrue(out.contains("`[[Packing: list]]` in code"), out)
        XCTAssertTrue(out.contains("[[lisbon TRIP|the first]]"), out)
        XCTAssertTrue(out.hasSuffix("```\n[[Packing: list]]\n```\n"), out)
        let p = note("20261001-120000-x", "# Packing list")
        XCTAssertEqual("[[packing list]]", NoteExport.convertLinks("[[packing list]]", index: NoteIndex([p]), names: [p.id: "Packing list"]))
    }
    func testObsidianByteForByte() {
        let f = byPath(NoteExport.obsidian(notes))
        XCTAssertEqual("---\ncreated: 2026-10-01T09:00:00Z\nmodified: 2026-10-01T10:00:00Z\ntags:\n  - travel\n---\n"
            + "# Lisbon trip\nSee [[Packing list|Packing: list]] and [[Nowhere]]. #travel\n", f["Lisbon trip.md"])
        XCTAssertEqual("---\ncreated: 2026-10-01T12:00:00Z\nmodified: 2026-10-01T12:00:00Z\ntags:\n  - travel\n  - gear\n---\n"
            + "# Packing: list\nPassport. #travel #gear\n\n- charger\n- adapter\n", f["Packing list.md"])
        XCTAssertEqual(["Lisbon trip.md", "Packing list.md", "Lisbon trip 2.md", "Clackpad.canvas"], NoteExport.obsidian(notes).map(\.path))
    }
    func testJsonCanvasAutoPlaced() {
        let text = byPath(NoteExport.obsidian(notes))["Clackpad.canvas"]!
        XCTAssertEqual("{\n\t\"nodes\":[\n"
            + "\t\t{\"id\":\"20261001-090000-lisbon-trip\",\"type\":\"file\",\"file\":\"Lisbon trip.md\",\"x\":0,\"y\":0,\"width\":150,\"height\":150,\"color\":\"#FFE680\"},\n"
            + "\t\t{\"id\":\"20261001-120000-packing-list\",\"type\":\"file\",\"file\":\"Packing list.md\",\"x\":190,\"y\":0,\"width\":150,\"height\":150,\"color\":\"#FFE680\"},\n"
            + "\t\t{\"id\":\"20261002-080000-lisbon-trip-2\",\"type\":\"file\",\"file\":\"Lisbon trip 2.md\",\"x\":380,\"y\":0,\"width\":150,\"height\":150,\"color\":\"#FFE680\"}\n"
            + "\t],\n\t\"edges\":[\n"
            + "\t\t{\"id\":\"e1\",\"fromNode\":\"20261001-090000-lisbon-trip\",\"fromSide\":\"right\",\"toNode\":\"20261001-120000-packing-list\",\"toSide\":\"left\",\"toEnd\":\"arrow\"},\n"
            + "\t\t{\"id\":\"e2\",\"fromNode\":\"20261002-080000-lisbon-trip-2\",\"fromSide\":\"left\",\"toNode\":\"20261001-090000-lisbon-trip\",\"toSide\":\"right\",\"toEnd\":\"arrow\"}\n"
            + "\t]\n}\n", text)
    }
    func testJsonCanvasUsesSavedBoard() {
        let st = CanvasState(cards: [
            a.id: CanvasCard(id: a.id, x: 10.4, y: -20.6, w: 150, h: 150, style: .postit, color: 0xFFB8F0B0, z: 2),
            b.id: CanvasCard(id: b.id, x: 300, y: 40, w: 200, h: 250, style: .page, color: 0, z: 1),
            c.id: CanvasCard(id: c.id, x: 0, y: 0, w: 150, h: 150, style: .postit, color: 0, z: 3, hidden: true),
        ], config: CanvasConfig(pageColor: 0xFFFFFFFF))
        XCTAssertEqual("{\n\t\"nodes\":[\n"
            + "\t\t{\"id\":\"20261001-120000-packing-list\",\"type\":\"file\",\"file\":\"Packing list.md\",\"x\":300,\"y\":40,\"width\":200,\"height\":250,\"color\":\"#FFFFFF\"},\n"
            + "\t\t{\"id\":\"20261001-090000-lisbon-trip\",\"type\":\"file\",\"file\":\"Lisbon trip.md\",\"x\":10,\"y\":-21,\"width\":150,\"height\":150,\"color\":\"#B8F0B0\"}\n"
            + "\t],\n\t\"edges\":[\n"
            + "\t\t{\"id\":\"e1\",\"fromNode\":\"20261001-090000-lisbon-trip\",\"fromSide\":\"right\",\"toNode\":\"20261001-120000-packing-list\",\"toSide\":\"left\",\"toEnd\":\"arrow\"}\n"
            + "\t]\n}\n", byPath(NoteExport.obsidian(notes, canvas: st))["Clackpad.canvas"])
    }
    func testEmptyCanvasAndEscaping() throws {
        XCTAssertEqual("{\n\t\"nodes\":[],\n\t\"edges\":[]\n}\n", NoteExport.jsonCanvas([], names: [:], canvas: CanvasState()))
        let odd = note("20261001-090000-q", "# He said \"hi\"\\\n")
        let text = NoteExport.jsonCanvas([odd], names: NoteExport.assignNames([odd]), canvas: CanvasState())
        XCTAssertTrue(text.contains("\"file\":\"He said hi.md\""), text)
        XCTAssertEqual(1, try DJParser.object(text).optArray("nodes")?.count)
    }
    func testLogseq() {
        let f = byPath(NoteExport.logseq(notes))
        XCTAssertEqual("created:: 2026-10-01T12:00:00Z\nmodified:: 2026-10-01T12:00:00Z\ntags:: [[travel]], [[gear]]\n\n"
            + "- # Packing: list\n  Passport. #travel #gear\n- charger\n- adapter\n", f["pages/Packing list.md"])
        XCTAssertEqual("created:: 2026-10-01T09:00:00Z\nmodified:: 2026-10-01T10:00:00Z\ntags:: [[travel]]\n\n"
            + "- # Lisbon trip\n  See [Packing: list]([[Packing list]]) and [[Nowhere]]. #travel\n", f["pages/Lisbon trip.md"])
        XCTAssertEqual("created:: 2026-10-02T08:00:00Z\nmodified:: 2026-10-02T08:00:00Z\n\n"
            + "- # Lisbon trip\n  second, with `[[Packing: list]]` in code and [the first]([[Lisbon trip]])\n- ```\n  [[Packing: list]]\n  ```\n", f["pages/Lisbon trip 2.md"])
        XCTAssertEqual("- [[Lisbon trip]]\n- [[Packing list]]\n", f["journals/2026_10_01.md"])
        XCTAssertEqual(["pages/Lisbon trip.md", "pages/Packing list.md", "pages/Lisbon trip 2.md", "journals/2026_10_01.md", "journals/2026_10_02.md"],
                       NoteExport.logseq(notes).map(\.path))
    }
    func testLogseqBlocks() {
        XCTAssertEqual(["- one\n  two", "- three"], NoteExport.logseqBlocks("one\ntwo\n\nthree\n"))
        XCTAssertEqual(["- a", "- b"], NoteExport.logseqBlocks("- a\n* b\n"))
        XCTAssertEqual(["- intro", "- ```kt\n  val x = 1\n\n  val y = 2\n  ```", "- after"], NoteExport.logseqBlocks("intro\n```kt\nval x = 1\n\nval y = 2\n```\nafter\n"))
        XCTAssertEqual([], NoteExport.logseqBlocks("\n\n"))
    }
    func testZipRoundTripsThroughReaderAndVaultImport() throws {
        let files = NoteExport.markdown(notes)
        let zipData = NoteExport.zip(files)
        XCTAssertEqual(zipData, NoteExport.zip(files), "deterministic")
        let r = try DataZipReader(zipData)
        XCTAssertEqual(files.map(\.path), r.entries.map(\.name))
        for (f, e) in zip(files, r.entries) { XCTAssertEqual(f.bytes, try r.read(e)) }
        let root = DT.tempDir("vault"); defer { try? FileManager.default.removeItem(at: root) }
        let store = NoteStore(dir: root)
        guard case .done(let s) = NoteExportIo.importZip(zipData, store: store) else { return XCTFail() }
        XCTAssertEqual(3, s.imported)
        XCTAssertEqual(Set(["Lisbon trip 2", "Lisbon trip", "Packing list"]), Set(store.list().map(\.title)))
        guard case .done(let again) = NoteExportIo.importZip(zipData, store: store) else { return XCTFail() }
        XCTAssertEqual(0, again.imported); XCTAssertEqual(3, again.skipped)
        XCTAssertEqual("Clackpad-obsidian-vault.zip", NoteExportIo.zipName(.obsidian))
    }
}
