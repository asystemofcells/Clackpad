import Foundation
import XCTest
@testable import ClackpadCore

/// Port of ExtensionPackageTest.kt.
final class ExtensionPackageTests: XCTestCase {
    private func rejected(_ bytes: [UInt8], _ fragments: String..., file: StaticString = #filePath, line: UInt = #line) {
        guard case .rejected(let issues) = ExtensionPackageReader.read(bytes, hostVersion: 100) else { return XCTFail("expected rejection", file: file, line: line) }
        let text = issues.map(\.description).joined(separator: " | ")
        for f in fragments { XCTAssertTrue(text.contains(f), "'\(f)' not in: \(text)", file: file, line: line) }
    }
    private let good = EK.packageBytes()

    func testGoodPackage() {
        let pkg = EK.readOk(good)
        XCTAssertEqual("com.example.full", pkg.manifest.id)
        XCTAssertEqual(DataSHA256.hex(good), pkg.sha256)
        XCTAssertTrue(Set(pkg.files.keys).isSuperset(of: ["extension.json", "icon.png", "themes/dusk.json", "pages/a.html"]))
    }

    func testSdkStarterPacks() {
        let dir = DT.repoRoot.appendingPathComponent("clackpad/extensions-sdk/templates/hello")
        var files: [(String, [UInt8])] = []
        let en = FileManager.default.enumerator(at: dir, includingPropertiesForKeys: nil)!
        for case let u as URL in en where DataFiles.isFile(u) {
            files.append((String(u.standardizedFileURL.path.dropFirst(dir.standardizedFileURL.path.count + 1)), [UInt8](try! Data(contentsOf: u))))
        }
        XCTAssertEqual("com.example.hello", EK.readOk(EK.zip(files)).manifest.id)
    }

    func testNotZipTooBigEmpty() {
        rejected(Array("hello".utf8), "not a zip")
        rejected([UInt8](repeating: 0, count: 100), "not a zip")
        rejected([UInt8](repeating: 0, count: ExtensionLimits.PACKAGE_MAX_BYTES + 1), "larger than 5 MB")
        rejected(EK.rawZip([]), "empty")
    }

    func testTooManyEntries() {
        rejected(EK.zip((0...ExtensionLimits.MAX_ENTRIES).map { ("f\($0).txt", [1]) }), "more than 200 entries")
    }

    func testZipBombByDeclaredSize() {
        let zeros = [UInt8](repeating: 0, count: 5 * 1024 * 1024)
        let bytes = EK.zip([("extension.json", Array(DJWriter.write(EK.full()).utf8)), ("a.bin", zeros), ("b.bin", zeros), ("c.bin", zeros), ("d.bin", zeros)])
        XCTAssertLessThan(bytes.count, 200_000, "fixture should be small")
        rejected(bytes, "more than 16 MB")
    }

    func testOneEntryOver5MB() {
        rejected(EK.zip([("extension.json", [0, 0]), ("big.txt", [UInt8](repeating: 0, count: 6 * 1024 * 1024))]), "larger than 5 MB unpacked")
    }

    func testLyingHeader() {
        rejected(EK.rawZip([EK.RawEntry("extension.json", [UInt8](repeating: 0, count: 1024 * 1024), declaredSize: 10, deflate: true)]), "more than its declared size")
    }

    func testTraversalAndUnsafeNames() {
        for name in ["../evil.txt", "a/../../evil.txt", "/abs.txt", "C:/x.txt", "a\\b.txt", "a/./b.txt", "a//b.txt", String(repeating: "x", count: 200) + ".txt", "tab\tname.txt"] {
            guard case .rejected(let issues) = ExtensionPackageReader.read(EK.rawZip([EK.RawEntry(name, [1])]), hostVersion: 100) else { XCTFail(name); continue }
            let t = issues.map(\.description).joined(separator: ", ")
            XCTAssertTrue(["safe relative path", "traversal", "longer than", "empty segment"].contains { t.contains($0) }, t)
        }
    }

    func testSymlinks() { rejected(EK.rawZip([EK.RawEntry("link", Array("/etc/passwd".utf8), unixMode: 0xA1FF)]), "symbolic link") }

    func testNativeCode() {
        for n in ["classes.dex", "lib/arm64/x.so", "a.apk", "x.jar", "Foo.class", "x.DEX", "libx.so.1", "a.dex.txt"] {
            rejected(EK.packageBytes(extra: [(n, [0, 0, 0, 0])]), "forbidden file type")
        }
        rejected(EK.packageBytes(extra: [("notes.txt", [0x7F, 0x45, 0x4C, 0x46, 2])]), "native or Dalvik")
        rejected(EK.packageBytes(extra: [("notes.txt", Array("dex\n035\u{0}".utf8))]), "native or Dalvik")
        rejected(EK.packageBytes(extra: [("inner.dat", EK.zip([("a", [1])]))]), "native or Dalvik")
    }

    func testDuplicateNames() { rejected(EK.rawZip([EK.RawEntry("a.txt", [1]), EK.RawEntry("A.TXT", [1])]), "appears twice") }

    func testManifestProblems() {
        rejected(EK.zip([("readme.txt", [1])]), "extension.json is missing")
        rejected(EK.zip([("extension.json", Array("{bad".utf8))]), "not valid JSON")
        rejected(EK.zip([("sub/extension.json", Array(DJWriter.write(EK.full()).utf8))]), "extension.json is missing")
        var m = EK.full(); EK.set(&m, ["minClackpad"], .int(999))
        rejected(EK.packageBytes(m), "needs Clackpad build 999")
    }

    func testReferencedFiles() {
        let m = EK.full()
        rejected(EK.zip([("extension.json", Array(DJWriter.write(m).utf8))]), "referenced by the manifest")
        rejected(EK.packageBytes(m, extra: [("icon.png", Array("not a png at all".utf8))]), "not a PNG")
        rejected(EK.packageBytes(m, extra: [("icon.png", EK.PNG + [UInt8](repeating: 0, count: 70_000))]), "larger than 64 KB")
        rejected(EK.packageBytes(m, extra: [("themes/dusk.json", Array(#"{"format":"nope"}"#.utf8))]), "clackpad-theme/1")
    }

    func testDirectoriesAllowed() {
        let pkg = EK.readOk(good)
        let bytes = EK.rawZip([EK.RawEntry("pages/", [], unixMode: 0x41ED)] + pkg.fileOrder.map { EK.RawEntry($0, pkg.files[$0]!) })
        XCTAssertEqual("com.example.full", EK.readOk(bytes).manifest.id)
    }

    func testNameRules() {
        XCTAssertNil(ExtensionPackageReader.nameProblem("pages/a.html", isDir: false))
        XCTAssertNotNil(ExtensionPackageReader.nameProblem("../a", isDir: false))
        XCTAssertTrue(try DJParser.object(Data(EK.readOk(good).files["extension.json"]!)).has("contributes"))
    }
}

/// Port of ExtensionStoreTest.kt.
final class ExtensionStoreTests: XCTestCase {
    private final class RecordingSink: ThemeSink {
        var calls: [String] = []
        func register(extId: String, packJson: String) { calls.append("reg:\(extId)") }
        func unregister(extId: String) { calls.append("unreg:\(extId)") }
    }
    private var root: URL!
    private var prefs: MemoryExtPrefs!
    private var released: [String] = []
    private var store: ExtensionStore!
    private var clock: Int64 = 1000
    private let sink = RecordingSink()

    override func setUp() {
        root = DT.tempDir("ext"); prefs = MemoryExtPrefs(); released = []; sink.calls = []
        ThemeSinks.current = sink
        store = ExtensionStore(root: root.appendingPathComponent("extensions"), prefs: prefs, releaseGrant: { [unowned self] in self.released.append($0) },
                               hostVersion: 100, clock: { [unowned self] in self.clock += 1; return self.clock })
    }
    override func tearDown() { ThemeSinks.current = RegistryThemeSink(); try? FileManager.default.removeItem(at: root) }

    @discardableResult
    private func installFull(_ status: String = "fan-made", _ source: ExtSource = .catalog) -> InstallOutcome {
        store.install(EK.readOk(EK.packageBytes()), source: source, status: status)
    }
    private func snapshot() -> DJObject { try! DJParser.object(DT.read(root.appendingPathComponent("extensions/snapshot.json"))) }
    private func extCount() -> Int { snapshot().optArray("ext")!.count }
    private func minPkg(_ v: String, _ perms: [String] = [], extra: [(String, [UInt8])] = []) -> ExtensionPackage {
        EK.readOk(EK.packageBytes(EK.minimal(version: v, perms: perms), extra: extra))
    }

    func testInstallFailsWhenRegistryCannotBeSaved() throws {
        try FileManager.default.createDirectory(at: root.appendingPathComponent("extensions/registry.json.tmp"), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("extensions/registry.json"), withIntermediateDirectories: true)
        guard case .failed = installFull() else { return XCTFail() }
        XCTAssertFalse(DT.exists(root.appendingPathComponent("extensions/com.example.full")))
    }

    func testInstallsDisabled() {
        guard case .installed(let id, _, let kept) = installFull() else { return XCTFail() }
        XCTAssertEqual("com.example.full", id); XCTAssertFalse(kept)
        let e = store.get("com.example.full")!
        XCTAssertFalse(e.record.enabled); XCTAssertEqual("fan-made", e.record.status); XCTAssertEqual(.catalog, e.record.source)
        XCTAssertTrue(DataFiles.isFile(root.appendingPathComponent("extensions/com.example.full/pages/a.html")))
        XCTAssertNotNil(e.iconFile)
        XCTAssertEqual(0, extCount())
        XCTAssertFalse(DT.names(root.appendingPathComponent("extensions")).contains { $0.hasPrefix(".stage") || $0.hasSuffix(".tmp") })
    }

    func testEnableDisableSnapshot() {
        installFull()
        store.setEnabled("com.example.full", on: true)
        let ext = snapshot().optArray("ext")!
        XCTAssertEqual(1, ext.count)
        let e0 = ext[0].objectValue!
        XCTAssertEqual("com.example.full", e0.string("id"))
        XCTAssertEqual("Main", e0.optObject("config")!.string("vault"))
        XCTAssertEqual(1, e0.optArray("themes")!.count)
        XCTAssertTrue(sink.calls.contains("reg:com.example.full"))
        store.setEnabled("com.example.full", on: false)
        XCTAssertEqual(0, extCount())
        XCTAssertEqual("unreg:com.example.full", sink.calls.last)
    }

    func testSafeMode() {
        installFull(); store.setEnabled("com.example.full", on: true)
        store.setSafeMode(true)
        XCTAssertTrue(snapshot().optBoolean("safe")); XCTAssertEqual(0, extCount())
        XCTAssertTrue(store.get("com.example.full")!.record.enabled)
        XCTAssertTrue(store.safeMode)
        store.setSafeMode(false)
        XCTAssertEqual(1, extCount())
    }

    func testUpdateKeepsEnabledOnlyWithoutNewPermissions() {
        _ = store.install(minPkg("1.0.0", ["typed:read"]), source: .catalog, status: "community")
        store.setEnabled("com.example.min", on: true)
        guard case .installed(_, let rv, let kept) = store.install(minPkg("1.1.0", ["typed:read"]), source: .catalog, status: "community") else { return XCTFail() }
        XCTAssertTrue(kept); XCTAssertEqual("1.0.0", rv); XCTAssertTrue(store.get("com.example.min")!.record.enabled)
        guard case .installed(_, _, let kept2) = store.install(minPkg("1.2.0", ["typed:read", "clipboard"]), source: .catalog, status: "community") else { return XCTFail() }
        XCTAssertFalse(kept2)
        let r = store.get("com.example.min")!.record
        XCTAssertFalse(r.enabled); XCTAssertEqual("1.2.0", r.version); XCTAssertEqual("update asks for new permissions", r.disabledReason)
    }

    func testUpdateReplacesOldFiles() {
        _ = store.install(minPkg("1.0.0", extra: [("old.txt", [1])]), source: .sideload, status: "sideloaded")
        _ = store.install(minPkg("2.0.0", extra: [("new.txt", [1])]), source: .sideload, status: "sideloaded")
        XCTAssertFalse(DT.exists(root.appendingPathComponent("extensions/com.example.min/old.txt")))
        XCTAssertTrue(DT.exists(root.appendingPathComponent("extensions/com.example.min/new.txt")))
    }

    func testUninstall() {
        installFull(); store.setEnabled("com.example.full", on: true)
        XCTAssertTrue(store.setConfig("com.example.full", key: "dir", value: "content://com.android.externalstorage.documents/tree/primary%3AVault"))
        XCTAssertTrue(store.setConfig("com.example.full", key: "vault", value: "Mine"))
        prefs.put("ext.other.x", "keep")
        store.uninstall("com.example.full")
        XCTAssertNil(store.get("com.example.full")); XCTAssertFalse(DT.exists(root.appendingPathComponent("extensions/com.example.full")))
        XCTAssertEqual(["ext.other.x"], Array(prefs.map.keys))
        XCTAssertEqual(["content://com.android.externalstorage.documents/tree/primary%3AVault"], released)
        XCTAssertEqual(0, extCount())
        XCTAssertEqual("unreg:com.example.full", sink.calls.last)
    }

    func testRepeatedFailures() {
        installFull(); store.setEnabled("com.example.full", on: true)
        for _ in 0..<(ExtensionStore.FAILURE_LIMIT - 1) { store.recordFailure("com.example.full", reason: "boom") }
        XCTAssertTrue(store.get("com.example.full")!.record.enabled)
        store.recordSuccess("com.example.full")
        XCTAssertEqual(0, store.get("com.example.full")!.record.failures)
        for _ in 0..<ExtensionStore.FAILURE_LIMIT { store.recordFailure("com.example.full", reason: "boom") }
        let r = store.get("com.example.full")!.record
        XCTAssertFalse(r.enabled); XCTAssertTrue(r.disabledReason!.contains("repeated errors")); XCTAssertEqual(0, extCount())
        store.setEnabled("com.example.full", on: true)
        XCTAssertTrue(store.get("com.example.full")!.record.enabled); XCTAssertNil(store.get("com.example.full")!.record.disabledReason)
    }

    func testConfigValidation() {
        installFull(); let id = "com.example.full"
        XCTAssertTrue(store.setConfig(id, key: "on", value: "false")); XCTAssertFalse(store.setConfig(id, key: "on", value: "maybe"))
        XCTAssertTrue(store.setConfig(id, key: "mode", value: "b")); XCTAssertFalse(store.setConfig(id, key: "mode", value: "z"))
        XCTAssertTrue(store.setConfig(id, key: "size", value: "4.5")); XCTAssertFalse(store.setConfig(id, key: "size", value: "9"))
        XCTAssertFalse(store.setConfig(id, key: "size", value: "abc")); XCTAssertFalse(store.setConfig(id, key: "size", value: "NaN"))
        XCTAssertTrue(store.setConfig(id, key: "tint", value: "#aabbcc")); XCTAssertFalse(store.setConfig(id, key: "tint", value: "blue"))
        XCTAssertFalse(store.setConfig(id, key: "vault", value: String(repeating: "x", count: 41)))
        // Adapted: iOS folders are file:// URLs or bookmarks; anything else is still refused.
        XCTAssertFalse(store.setConfig(id, key: "dir", value: "/sdcard")); XCTAssertFalse(store.setConfig(id, key: "dir", value: "https://x"))
        XCTAssertTrue(store.setConfig(id, key: "dir", value: "file:///private/var/Vault"))
        XCTAssertFalse(store.setConfig(id, key: "nope", value: "1"))
        XCTAssertFalse(store.setConfig("not.installed", key: "a", value: "1"))
        let c = store.config(id)
        XCTAssertEqual("false", c["on"]); XCTAssertEqual("b", c["mode"]); XCTAssertEqual("4.5", c["size"]); XCTAssertEqual("Main", c["vault"])
    }

    func testReplacingFolderReleasesOldGrant() {
        installFull(); let id = "com.example.full"
        store.setConfig(id, key: "dir", value: "content://a/tree/1"); store.setConfig(id, key: "dir", value: "content://a/tree/2")
        XCTAssertEqual(["content://a/tree/1"], released)
        store.setConfig(id, key: "dir", value: "content://a/tree/2")
        XCTAssertEqual(1, released.count)
    }

    func testConfigChangeRefreshesSnapshot() {
        installFull(); store.setEnabled("com.example.full", on: true)
        store.setConfig("com.example.full", key: "vault", value: "Other")
        XCTAssertEqual("Other", snapshot().optArray("ext")![0].objectValue!.optObject("config")!.string("vault"))
    }

    func testCorruptRegistry() {
        installFull()
        DT.write(root.appendingPathComponent("extensions/registry.json"), "{ torn")
        XCTAssertTrue(store.list().isEmpty)
        installFull()
        XCTAssertEqual(1, store.list().count)
    }

    func testCatalogUrl() {
        XCTAssertEqual(ExtensionStore.DEFAULT_CATALOG_URL, store.catalogUrl())
        store.setCatalogUrl("  https://asystemofcells.dev/index.json ")
        XCTAssertEqual("https://asystemofcells.dev/index.json", store.catalogUrl())
        store.setCatalogUrl(nil); XCTAssertEqual(ExtensionStore.DEFAULT_CATALOG_URL, store.catalogUrl())
    }

    func testHostileEntryNeverEscapes() {
        let pkg = EK.readOk(EK.packageBytes())
        var files = pkg.files; files["../../escape.txt"] = [1]
        let evil = ExtensionPackage(pkg.manifest, files, pkg.fileOrder + ["../../escape.txt"], pkg.sha256, pkg.sizeBytes)
        guard case .failed = store.install(evil, source: .sideload, status: "sideloaded") else { return XCTFail() }
        XCTAssertFalse(DT.exists(root.appendingPathComponent("escape.txt"))); XCTAssertFalse(DT.exists(root.deletingLastPathComponent().appendingPathComponent("escape.txt")))
        XCTAssertNil(store.get("com.example.full"))
    }

    func testRecoverCleansInterruptedInstall() throws {
        installFull()
        let ext = root.appendingPathComponent("extensions")
        try FileManager.default.createDirectory(at: ext.appendingPathComponent(".stage-com.example.full"), withIntermediateDirectories: true)
        DT.write(ext.appendingPathComponent("x.tmp"), "t")
        XCTAssertGreaterThanOrEqual(store.recover(), 2)
        XCTAssertFalse(DT.names(ext).contains { $0.hasPrefix(".stage") || $0.hasSuffix(".tmp") })
        XCTAssertNotNil(store.get("com.example.full"))
    }

    func testRegistryReadsSnapshot() {
        installFull(); store.setEnabled("com.example.full", on: true)
        ExtensionRegistry.resetForTest()
        ExtensionRegistry.setSource(FileSnapshotSource(store.snapshotPath()))
        ExtensionRegistry.refreshIfChanged()
        XCTAssertEqual(["com.example.full"], ExtensionRegistry.enabled().map(\.extId))
        XCTAssertEqual(1, ExtensionRegistry.toolsTabs().count)
        XCTAssertEqual("ext:com.example.full:t", ExtensionRegistry.toolsTabs()[0].navId)
        XCTAssertEqual(6, ExtensionRegistry.actions().count)
        XCTAssertEqual(1, ExtensionRegistry.themes().count)
        XCTAssertNotNil(ExtensionRegistry.surfaceFor("frets"))
        ExtensionRegistry.resetForTest()
    }
}
