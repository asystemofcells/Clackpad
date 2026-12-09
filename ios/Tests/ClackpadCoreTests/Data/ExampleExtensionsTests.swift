import Foundation
import XCTest
@testable import ClackpadCore

/// Port of ExampleExtensionsTest.kt (data parts; the Robolectric renders are not ported): the committed `.cpx`
/// packages in the repo's `extensions/dist` load, install, register, and write exactly what Android writes.
final class ExampleExtensionsTests: XCTestCase {
    private let frets = "dev.asystemofcells.frets.raised"
    private let obsidian = "dev.asystemofcells.sendto.obsidian"
    private let vaultUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FMyVault"
    private let host = Int(Int32.max)
    private var repo: URL { DT.repoRoot.appendingPathComponent("extensions") }
    private var root: URL!
    private var store: ExtensionStore!

    override func setUp() {
        root = DT.tempDir("examples")
        ThemeSinks.current = NoOpThemeSink()
        ExtensionRegistry.resetForTest()
        store = ExtensionStore(root: root, prefs: MemoryExtPrefs(), hostVersion: host)
    }
    override func tearDown() { ThemeSinks.current = RegistryThemeSink(); ExtensionRegistry.resetForTest(); try? FileManager.default.removeItem(at: root) }

    private func cpx(_ id: String) -> [UInt8] {
        let d = repo.appendingPathComponent("dist")
        let f = DT.names(d).first { $0.hasPrefix("\(id)-") && $0.hasSuffix(".cpx") }!
        return [UInt8](try! Data(contentsOf: d.appendingPathComponent(f)))
    }
    private func pkg(_ id: String) -> ExtensionPackage { EK.readOk(cpx(id), host: host) }
    private func reload() { ExtensionRegistry.resetForTest(); ExtensionRegistry.setSource(FileSnapshotSource(store.snapshotPath())); ExtensionRegistry.refreshIfChanged() }
    @discardableResult
    private func install(_ id: String, enable: Bool = true) -> InstallOutcome {
        let o = store.install(pkg(id), source: .catalog, status: id == frets ? "fan-made" : "community")
        if enable { store.setEnabled(id, on: true) }
        reload()
        return o
    }

    func testPackagesLoadAndContributeOnlyWhenEnabled() {
        for id in [frets, obsidian] {
            guard case .installed = install(id, enable: false) else { XCTFail(id); continue }
            XCTAssertFalse(store.get(id)!.record.enabled)
        }
        XCTAssertNil(ExtensionRegistry.surfaceFor("frets")); XCTAssertTrue(ExtensionRegistry.toolsTabs().isEmpty)
        store.setEnabled(frets, on: true); store.setEnabled(obsidian, on: true); reload()
        XCTAssertEqual(frets, ExtensionRegistry.surfaceFor("frets")?.extId)
        XCTAssertEqual(["ext:\(obsidian):main"], ExtensionRegistry.toolsTabs().map(\.navId))
        XCTAssertEqual(["sendTyped", "sendClipboard", "openInObsidian", "connect"], ExtensionRegistry.actions().filter { $0.extId == obsidian }.map(\.spec.id))
    }

    func testLicenceAndNoticeAndNoThirdPartyMarks() {
        for id in [frets, obsidian] {
            let p = pkg(id)
            XCTAssertTrue(Set(p.files.keys).isSuperset(of: ["extension.json", "icon.png", "LICENSE", "NOTICE.md", "README.md", "CHANGELOG.md"]))
            XCTAssertEqual("MIT", p.manifest.license)
            let notice = String(decoding: p.files["NOTICE.md"]!, as: UTF8.self).lowercased()
            XCTAssertTrue(notice.contains("not affiliated")); XCTAssertTrue(notice.contains("trademarks"))
            for (name, bytes) in p.files where name.hasSuffix(".md") || name.hasSuffix(".json") || name == "LICENSE" {
                let t = String(decoding: bytes, as: UTF8.self).lowercased()
                for mark in ["blackberry", "research in motion", "rim "] { XCTAssertFalse(t.contains(mark), "\(id)/\(name) mentions \(mark)") }
            }
        }
        XCTAssertTrue(pkg(frets).manifest.description.contains("inspired by"))
    }

    func testIndexListsBothWithRealHashes() {
        guard case .ok(let entries, let skipped) = CatalogClient.parse(DT.read(repo.appendingPathComponent("index.json")), hostVersion: host) else { return XCTFail() }
        XCTAssertEqual(0, skipped)
        XCTAssertEqual([frets, obsidian].sorted(), entries.map(\.id))
        for e in entries {
            let bytes = cpx(e.id)
            XCTAssertEqual(DataSHA256.hex(bytes), e.sha256, e.id)
            XCTAssertTrue(e.noncommercial)
            let m = EK.readOk(bytes, host: host).manifest
            XCTAssertEqual(m.version, e.version); XCTAssertEqual(Set(m.permissions), Set(e.permissions))
            XCTAssertTrue(e.packageUrl.hasPrefix("https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/dist/"))
        }
        XCTAssertEqual("fan-made", entries.first { $0.id == frets }?.status)
    }

    func testFretsSurfaceFollowsOptions() {
        install(frets)
        func eff() -> SuggestionSurfaceSpec { reload(); return ExtensionRegistry.surfaceFor("frets")!.spec.resolved(ExtensionRegistry.live(frets)!.config) }
        let d = eff()
        XCTAssertEqual(3, d.maxCandidates); XCTAssertEqual("both", d.gesture); XCTAssertEqual("above-next-letter", d.layout); XCTAssertTrue(d.keepStrip)
        XCTAssertEqual(12, d.fontSizeSp); XCTAssertEqual("text", d.colorRole); XCTAssertTrue(d.showOnLandscape); XCTAssertEqual("host", d.acceptSource)
        XCTAssertEqual("plate", d.look)
        XCTAssertTrue(store.setConfig(frets, key: "look", value: "text")); XCTAssertEqual("text", eff().look)
        XCTAssertFalse(store.setConfig(frets, key: "look", value: "neon")); XCTAssertTrue(store.setConfig(frets, key: "look", value: "plate"))
        for (k, v) in [("count", "5"), ("gesture", "flick-up"), ("placement", "even"), ("keepStrip", "false"), ("fontSize", "15"), ("colorRole", "accent"), ("landscape", "false")] {
            XCTAssertTrue(store.setConfig(frets, key: k, value: v), "\(k)=\(v)")
        }
        let e = eff()
        XCTAssertEqual(5, e.maxCandidates); XCTAssertEqual("flick-up", e.gesture); XCTAssertEqual("even", e.layout); XCTAssertFalse(e.keepStrip)
        XCTAssertEqual(15, e.fontSizeSp); XCTAssertEqual("accent", e.colorRole); XCTAssertFalse(e.showOnLandscape)
        for (k, v) in [("count", "0"), ("count", "6"), ("gesture", "shake"), ("placement", "diagonal"), ("fontSize", "7"), ("fontSize", "19"), ("keepStrip", "maybe")] {
            XCTAssertFalse(store.setConfig(frets, key: k, value: v), "\(k)=\(v) must be refused")
        }
        XCTAssertEqual(["suggestions:surface"], store.get(frets)!.manifest.permissions)
    }

    /// An in-memory vault with the same create / append / unique-name rules as ExtensionFolderWriter.
    private final class FakeVault: ExtActionEnv {
        let env = EK.FakeEnv()
        var files: [(String, [UInt8])] = []
        func clipboardText() -> String? { env.clipboardText() }
        func insertText(_ text: String) -> Bool { false }
        func openUri(_ uri: String) -> Bool { env.openUri(uri) }
        func share(_ text: String, subject: String) -> Bool { false }
        func copy(_ text: String) -> Bool { false }
        func launchPage(extId: String, page: String) -> Bool { false }
        func nowMillis() -> Int64 { env.now }
        var timeZone: TimeZone { TimeZone(identifier: "UTC")! }
        func saveToFolder(_ folderValue: String, fileName: String, content: String, append: Bool) -> Bool {
            if append, let i = files.firstIndex(where: { $0.0 == fileName }) { files[i].1 = ExtensionFolderWriter.appended(files[i].1, content) }
            else { files.append((ExtensionFolderWriter.uniqueName(fileName, Set(files.map(\.0))), Array(content.utf8))) }
            return true
        }
        func text(_ n: String) -> String? { files.first { $0.0 == n }.map { String(decoding: $0.1, as: UTF8.self) } }
        var names: [String] { files.map(\.0) }
    }

    private func send(_ v: FakeVault, _ action: String, _ text: String?, _ g: ExtGestureContext? = nil) -> ActionResult {
        reload()
        return ActionRunner(env: v).run(ExtensionRegistry.live(obsidian)!, actionId: action, params: [:], gesture: g ?? ExtGestureContext(blocked: false, typed: text, selection: nil))
    }
    private func setup(_ opts: (String, String)...) -> FakeVault {
        if store.get(obsidian) != nil { store.uninstall(obsidian) }
        install(obsidian)
        XCTAssertTrue(store.setConfig(obsidian, key: "dir", value: vaultUri))
        for (k, v) in opts { XCTAssertTrue(store.setConfig(obsidian, key: k, value: v), "\(k)=\(v)") }
        return FakeVault()
    }

    func testNewNotePerSend() {
        let v = setup()
        XCTAssertEqual(.done, send(v, "sendTyped", "Buy milk\nand eggs"))
        XCTAssertEqual("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\ntags: [clackpad]\n---\n\nBuy milk\nand eggs\n", v.text("Buy milk.md"))
        XCTAssertEqual(.done, send(v, "sendTyped", "Buy milk\nagain"))
        XCTAssertEqual(["Buy milk.md", "Buy milk (2).md"], v.names)
        XCTAssertTrue(v.text("Buy milk (2).md")!.hasSuffix("\n---\n\nBuy milk\nagain\n"))
    }

    func testFrontmatterTagsAndNameTemplate() {
        let v = setup(("frontmatter", "false"))
        _ = send(v, "sendTyped", "Plain note")
        XCTAssertEqual("Plain note\n", v.text("Plain note.md"))
        let w = setup(("frontmatter", "true"), ("tags", "inbox, idea"), ("nameNew", "{{date}} {{title}}"))
        _ = send(w, "sendTyped", "# Heading: [[link]] #tag?\nbody")
        XCTAssertEqual("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\ntags: [inbox, idea]\n---\n\n# Heading: [[link]] #tag?\nbody\n", w.text("2026-01-01 Heading link tag.md"))
        let x = setup(("tags", ""))
        _ = send(x, "sendTyped", "No tags")
        XCTAssertEqual("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\n---\n\nNo tags\n", x.text("No tags.md"))
    }

    func testDailyNote() {
        let v = setup(("mode", "daily"))
        _ = send(v, "sendTyped", "first thought")
        v.env.now += 7 * 60_000
        _ = send(v, "sendTyped", "second\nthought")
        XCTAssertEqual(["2026-01-01.md"], v.names)
        XCTAssertEqual("## 00:00\n\nfirst thought\n\n## 00:07\n\nsecond\nthought\n", v.text("2026-01-01.md"))
        v.env.now += 86_400_000
        _ = send(v, "sendTyped", "next day")
        XCTAssertEqual("## 00:07\n\nnext day\n", v.text("2026-01-02.md"))
    }

    func testOneNote() {
        let v = setup(("mode", "one"))
        v.files.append(("Clackpad inbox.md", Array("# Inbox".utf8)))
        _ = send(v, "sendTyped", "alpha")
        v.env.now += 3 * 3_600_000 + 5 * 60_000
        _ = send(v, "sendClipboard", nil, .NONE)
        XCTAssertEqual(["Clackpad inbox.md"], v.names)
        XCTAssertEqual("# Inbox\n\n## 00:00\n\nalpha\n\n## 03:05\n\nclip-text\n", v.text("Clackpad inbox.md"))
        let w = setup(("mode", "one"), ("nameOne", "Inbox/{{date}} log"))
        _ = send(w, "sendTyped", "x")
        XCTAssertEqual(["Inbox 2026-01-01 log.md"], w.names)
    }

    func testSendClipboard() {
        let v = setup()
        v.env.clip = "Copied from a web page\nsecond line"
        XCTAssertEqual(.done, send(v, "sendClipboard", nil, .NONE))
        XCTAssertEqual("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\ntags: [clackpad]\n---\n\nCopied from a web page\nsecond line\n", v.text("Copied from a web page.md"))
    }

    func testPasswordFieldBlocks() {
        let v = setup()
        XCTAssertEqual(.refused(.PRIVATE_FIELD), send(v, "sendTyped", "secret", .BLOCKED))
        XCTAssertEqual(.refused(.PRIVATE_FIELD), send(v, "sendClipboard", nil, .BLOCKED))
        XCTAssertTrue(v.files.isEmpty)
        XCTAssertEqual(.refused(.PRIVATE_FIELD), send(v, "sendTyped", "x", ExtGestureContext(blocked: true, typed: "leak", selection: "leak")))
        XCTAssertEqual(.refused(.NOTHING_TYPED), send(v, "sendTyped", "  "))
        store.setConfig(obsidian, key: "dir", value: nil)
        XCTAssertEqual(.refused(.NO_FOLDER), send(v, "sendTyped", "hello"))
        XCTAssertTrue(v.files.isEmpty)
    }
}
