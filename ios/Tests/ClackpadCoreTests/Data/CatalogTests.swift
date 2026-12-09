import Foundation
import XCTest
@testable import ClackpadCore

/// Port of CatalogClientTest.kt.
final class CatalogClientTests: XCTestCase {
    private let pkgBytes = EK.packageBytes(EK.minimal(id: "com.example.min", version: "1.0.0", perms: ["clipboard"]))
    private var sha: String { DataSHA256.hex(pkgBytes) }

    private func entry(id: String = "com.example.min", version: String = "1.0.0", sha: String? = nil, status: String = "fan-made",
                       perms: [String] = ["clipboard"], url: String = "https://example.com/min.cpx") -> DJObject {
        DJObject([("id", .string(id)), ("name", .string("Min")), ("version", .string(version)), ("author", .string("A")), ("description", .string("d")),
                  ("permissions", EK.strs(perms)), ("package", .string(url)), ("sha256", .string(sha ?? self.sha)), ("status", .string(status)),
                  ("noncommercial", .bool(true))])
    }
    private func catalog(_ e: [DJObject]) -> String {
        DJWriter.write(DJObject([("schema", .string("clackpad-catalog/1")), ("extensions", .array(e.map { .object($0) }))]))
    }
    private func ok(_ r: CatalogResult, file: StaticString = #filePath, line: UInt = #line) -> ([CatalogEntry], Int) {
        guard case .ok(let e, let s) = r else { XCTFail("not ok: \(r)", file: file, line: line); return ([], 0) }
        return (e, s)
    }

    private final class FakeTransport: ExtTransport {
        let routes: [String: TransportResult]
        var requested: [String] = []
        var lastMax = 0
        init(_ routes: [String: TransportResult]) { self.routes = routes }
        func get(_ url: String, maxBytes: Int, onProgress: @escaping (Int64) -> Void) -> TransportResult {
            requested.append(url); lastMax = maxBytes
            let r = routes[url] ?? .failure(.HTTP, httpCode: 404)
            if case .ok(let b) = r, b.count > maxBytes { return .failure(.TOO_LARGE, httpCode: 0) }
            return r
        }
    }

    func testParsesAndSkips() {
        let (e, skipped) = ok(CatalogClient.parse(catalog([entry(), entry(id: "com.example.two", status: "official"),
            entry(id: "bad id"), entry(id: "com.example.three", perms: ["root"]), entry(id: "com.example.four", url: "http://insecure.example/x.cpx"),
            entry(id: "com.example.five", sha: "abc"), entry(id: "com.example.six", status: "verified"), entry()]), hostVersion: 100))
        XCTAssertEqual(["com.example.min", "com.example.two"], e.map(\.id))
        XCTAssertEqual(6, skipped)
        XCTAssertTrue(e[0].noncommercial); XCTAssertEqual("official", e[1].status)
    }

    func testNewerClackpadSkipped() {
        var e = entry(); e["minClackpad"] = .int(999)
        XCTAssertEqual(0, ok(CatalogClient.parse(catalog([e]), hostVersion: 100)).0.count)
        let url = ExtensionStore.DEFAULT_CATALOG_URL
        let c = CatalogClient(transport: FakeTransport([url: .ok(Array(catalog([entry(), { var x = entry(id: "com.example.new"); x["minClackpad"] = .int(999); return x }()]).utf8))]), hostVersion: 100)
        XCTAssertEqual(["com.example.min"], ok(c.fetch(url)).0.map(\.id))
    }

    func testNotACatalog() {
        func unavailable(_ r: CatalogResult) -> Bool { if case .unavailable = r { return true }; return false }
        XCTAssertTrue(unavailable(CatalogClient.parse("<html>404</html>")))
        XCTAssertTrue(unavailable(CatalogClient.parse(#"{"schema":"clackpad-catalog/9","extensions":[]}"#)))
        XCTAssertTrue(unavailable(CatalogClient.parse(#"{"schema":"clackpad-catalog/1"}"#)))
        XCTAssertEqual(0, ok(CatalogClient.parse(#"{"schema":"clackpad-catalog/1","extensions":[]}"#)).0.count)
    }

    func testCapsEntries() {
        let (e, s) = ok(CatalogClient.parse(catalog((0..<520).map { entry(id: "com.example.e\($0)") })))
        XCTAssertEqual(500, e.count); XCTAssertEqual(20, s)
    }

    func testFetchStates() {
        let url = ExtensionStore.DEFAULT_CATALOG_URL
        func kind(_ r: CatalogResult) -> String { switch r { case .ok: return "ok"; case .offline: return "offline"; case .unavailable: return "unavailable" } }
        XCTAssertEqual("ok", kind(CatalogClient(transport: FakeTransport([url: .ok(Array(catalog([entry()]).utf8))])).fetch(url)))
        XCTAssertEqual("unavailable", kind(CatalogClient(transport: FakeTransport([:])).fetch(url)))
        XCTAssertEqual("unavailable", kind(CatalogClient(transport: FakeTransport([url: .ok(Array("garbage".utf8))])).fetch(url)))
        XCTAssertEqual("offline", kind(CatalogClient(transport: FakeTransport([:]), isOnline: { false }).fetch(url)))
        XCTAssertEqual("unavailable", kind(CatalogClient(transport: FakeTransport([url: .failure(.NO_NETWORK, httpCode: 0)]), isOnline: { true }).fetch(url)))
        // Adapted: with no connectivity probe (the iOS default), "no network" from URLSession means Offline.
        XCTAssertEqual("offline", kind(CatalogClient(transport: FakeTransport([url: .failure(.NO_NETWORK, httpCode: 0)])).fetch(url)))
        let t = FakeTransport([:])
        XCTAssertEqual("unavailable", kind(CatalogClient(transport: t).fetch("http://insecure.example/index.json")))
        XCTAssertTrue(t.requested.isEmpty)
        let t2 = FakeTransport([:])
        _ = CatalogClient(transport: t2, isOnline: { false }).fetch(url)
        XCTAssertTrue(t2.requested.isEmpty)
    }

    func testDownloadVerifiesHash() {
        let e = ok(CatalogClient.parse(catalog([entry()]))).0[0]
        guard case .ok(let pkg) = CatalogClient(transport: FakeTransport([e.packageUrl: .ok(pkgBytes)])).download(e) else { return XCTFail() }
        XCTAssertEqual("com.example.min", pkg.manifest.id); XCTAssertEqual(sha, pkg.sha256)
        var tampered = pkgBytes; tampered[tampered.count / 2] &+= 1
        guard case .hashMismatch = CatalogClient(transport: FakeTransport([e.packageUrl: .ok(tampered)])).download(e) else { return XCTFail() }
        guard case .failed = CatalogClient(transport: FakeTransport([:])).download(e) else { return XCTFail() }
    }

    func testEntryMismatch() {
        for bytes in [EK.packageBytes(EK.minimal(id: "com.example.other", perms: ["clipboard"])),
                      EK.packageBytes(EK.minimal(id: "com.example.min", perms: ["clipboard", "typed:read"])),
                      EK.packageBytes(EK.minimal(id: "com.example.min", version: "2.0.0", perms: ["clipboard"]))] {
            let e = ok(CatalogClient.parse(catalog([entry(sha: DataSHA256.hex(bytes))]))).0[0]
            guard case .entryMismatch = CatalogClient(transport: FakeTransport([e.packageUrl: .ok(bytes)])).download(e) else { XCTFail(); continue }
        }
    }

    func testHostilePackageRejected() {
        let evil = EK.packageBytes(extra: [("classes.dex", [0, 0, 0, 0])])
        let e = ok(CatalogClient.parse(catalog([entry(id: "com.example.full", sha: DataSHA256.hex(evil))]))).0[0]
        guard case .rejected = CatalogClient(transport: FakeTransport([e.packageUrl: .ok(evil)])).download(e) else { return XCTFail() }
    }

    func testSizeCapPassed() {
        let t = FakeTransport([:])
        _ = CatalogClient(transport: t).downloadLink("https://example.com/x.cpx")
        XCTAssertEqual(5 * 1024 * 1024, t.lastMax)
    }

    func testLinkInstall() {
        let c = CatalogClient(transport: FakeTransport(["https://example.com/min.cpx": .ok(pkgBytes)]))
        guard case .ok = c.downloadLink("https://example.com/min.cpx") else { return XCTFail() }
        for bad in ["http://example.com/min.cpx", "ftp://example.com/min.cpx", "https://user:pw@example.com/min.cpx"] {
            guard case .failed = c.downloadLink(bad) else { XCTFail(bad); continue }
        }
        guard case .failed(.NO_NETWORK) = CatalogClient(transport: FakeTransport([:]), isOnline: { false }).downloadLink("https://example.com/min.cpx") else { return XCTFail() }
    }

    func testEffectiveStatus() {
        XCTAssertEqual("official", CatalogClient.effectiveStatus(ExtensionStore.DEFAULT_CATALOG_URL, "official"))
        XCTAssertEqual("community", CatalogClient.effectiveStatus("https://elsewhere.example/index.json", "official"))
        XCTAssertEqual("fan-made", CatalogClient.effectiveStatus("https://elsewhere.example/index.json", "fan-made"))
    }

    func testVersionOrdering() {
        XCTAssertTrue(CatalogClient.isNewer("1.0.1", "1.0.0")); XCTAssertTrue(CatalogClient.isNewer("2.0.0", "1.9.9")); XCTAssertTrue(CatalogClient.isNewer("1.10.0", "1.9.0"))
        XCTAssertFalse(CatalogClient.isNewer("1.0.0", "1.0.0")); XCTAssertFalse(CatalogClient.isNewer("0.9.9", "1.0.0"))
        XCTAssertTrue(CatalogClient.isNewer("1.0.0", "1.0.0-beta.1")); XCTAssertFalse(CatalogClient.isNewer("1.0.0-beta.1", "1.0.0"))
    }

    func testHttpClientRules() {
        XCTAssertNotNil(ExtensionHttp.parseHttps("https://example.com/a.cpx"))
        for bad in ["http://example.com", "https://", "https://u:p@example.com", "file:///x", "https://a b.com", "javascript:1", "https://example.com/" + String(repeating: "x", count: 2100)] {
            XCTAssertNil(ExtensionHttp.parseHttps(bad), bad)
        }
    }

    private func parseOne(_ extra: [(String, DJValue)]) -> CatalogEntry {
        var e = entry(); for (k, v) in extra { e[k] = v }
        return ok(CatalogClient.parse(catalog([e]))).0[0]
    }

    func testOptionalFields() {
        let c = parseOne([("category", .string("typing")), ("tags", EK.strs(["suggestions", "frets"])), ("size", .int(6893))])
        XCTAssertEqual("typing", c.category); XCTAssertEqual(["suggestions", "frets"], c.tags); XCTAssertEqual(6893, c.sizeBytes)
        for cat in CatalogBrowse.CATEGORIES { XCTAssertEqual(cat, parseOne([("category", .string(cat))]).category) }
        let old = parseOne([])
        XCTAssertNil(old.category); XCTAssertEqual([], old.tags); XCTAssertNil(old.sizeBytes); XCTAssertNil(old.iconUrl)
    }

    func testBadOptionalFieldsDropped() {
        XCTAssertNil(parseOne([("category", .string("games"))]).category)
        XCTAssertNil(parseOne([("category", .string("Typing"))]).category)
        XCTAssertNil(parseOne([("category", .int(5))]).category)
        XCTAssertNil(parseOne([("size", .int(-1))]).sizeBytes)
        XCTAssertNil(parseOne([("size", .string("6893"))]).sizeBytes)
        XCTAssertNil(parseOne([("size", .double(1.5))]).sizeBytes)
        XCTAssertNil(parseOne([("size", .int(5_000_000_000))]).sizeBytes)
        XCTAssertEqual(0, parseOne([("size", .int(0))]).sizeBytes)
        XCTAssertEqual([], parseOne([("tags", .string("notanarray"))]).tags)
    }

    func testTagRules() {
        let t: DJValue = .array([.string("ok"), .string(""), .string("   "), .string(String(repeating: "x", count: 25)), .string("bad\ntag"), .string("tab\there"),
                                 .string("Ok"), .int(7), .string("a"), .string("b"), .string("c"), .string("d"), .string("e"), .string("f")])
        XCTAssertEqual(["ok", "a", "b", "c", "d"], parseOne([("tags", t)]).tags)
        XCTAssertEqual([String(repeating: "x", count: 24)], parseOne([("tags", EK.strs([String(repeating: "x", count: 24), String(repeating: "x", count: 25)]))]).tags)
    }

    func testIconUrl() {
        XCTAssertNil(parseOne([("icon", .string("http://example.com/i.png"))]).iconUrl)
        XCTAssertEqual("https://example.com/i.png", parseOne([("icon", .string("https://example.com/i.png"))]).iconUrl)
    }
}

/// Port of CatalogBrowseTest.kt.
final class CatalogBrowseTests: XCTestCase {
    private func e(_ id: String, _ name: String, _ desc: String = "does a thing", _ cat: String? = nil, _ tags: [String] = []) -> CatalogEntry {
        CatalogEntry(id: id, name: name, version: "1.0.0", author: "A", description: desc, permissions: [], packageUrl: "https://example.com/\(id).cpx",
                     sha256: String(repeating: "0", count: 64), status: "community", category: cat, tags: tags)
    }
    private lazy var all = [
        e("a.one", "Raised frets", "Predicted words on the fret bars", "typing", ["suggestions", "Hardware-Feel"]),
        e("a.two", "Send to Obsidian", "Notes into your vault", "productivity", ["notes"]),
        e("a.three", "Midnight", "A dark theme", "appearance"),
        e("a.four", "Plain"),
    ]
    private func ids(_ q: String, _ c: String? = nil, _ up: (CatalogEntry) -> Bool = { _ in false }) -> [String] {
        CatalogBrowse.visible(all, query: q, category: c, hasUpdate: up).map(\.id)
    }

    func testSearch() {
        XCTAssertEqual(["a.one"], ids("FRETS")); XCTAssertEqual(["a.two"], ids("vault")); XCTAssertEqual(["a.one"], ids("hardware-feel"))
        XCTAssertEqual(["a.two"], ids("  notes  ")); XCTAssertEqual([], ids("zzz"))
        XCTAssertEqual(["a.one"], ids("fret suggestions")); XCTAssertEqual([], ids("fret vault"))
        XCTAssertEqual(4, ids("").count); XCTAssertEqual(4, ids("   ").count)
    }

    func testCategory() {
        XCTAssertEqual(["a.three"], ids("", "appearance")); XCTAssertEqual([], ids("vault", "typing"))
        XCTAssertEqual(["a.two"], ids("vault", "productivity")); XCTAssertEqual([], ids("", "developer"))
        XCTAssertEqual(["typing", "productivity", "appearance"], CatalogBrowse.categoriesPresent(all))
        XCTAssertTrue(CatalogBrowse.categoriesPresent([e("a.x", "X")]).isEmpty)
    }

    func testUpdatesFirst() {
        XCTAssertEqual(["a.three", "a.four", "a.one", "a.two"], ids("", nil) { $0.id == "a.three" || $0.id == "a.four" })
    }

    func testHumanSizes() {
        XCTAssertEqual("0 B", CatalogBrowse.humanSize(0)); XCTAssertEqual("812 B", CatalogBrowse.humanSize(812))
        XCTAssertEqual("6.7 KB", CatalogBrowse.humanSize(6893)); XCTAssertEqual("1.5 MB", CatalogBrowse.humanSize(1572864))
        XCTAssertFalse(CatalogBrowse.humanSize(1023).contains("KB"))
    }
}
