import Foundation
import XCTest
@testable import ClackpadCore

/// Port of ExtensionActionsTest.kt.
final class ExtensionActionsTests: XCTestCase {
    private var env: EK.FakeEnv!
    private var runner: ActionRunner!
    private let typed = ExtGestureContext(blocked: false, typed: "Buy milk\nand eggs & #bread", selection: "milk")
    private let utc = TimeZone(identifier: "UTC")!

    override func setUp() { env = EK.FakeEnv(); runner = ActionRunner(env: env) }

    private func refused(_ r: ActionResult, _ why: ExtRefusal, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(.refused(why), r, file: file, line: line)
    }

    /// A one-action extension parsed with every permission, then narrowed to `perms`.
    private func ext(_ action: String, _ perms: [String] = [], config: String = "[]", values: [String: String] = [:]) -> ExtensionRegistry.Live {
        let all = ["typed:read", "clipboard", "folder:write", "uri:https", "uri:obsidian", "uri:mailto"]
        let m = EK.obj("""
        {"schema":"clackpad-extension/1","id":"com.example.t","name":"T","version":"1.0.0","author":"A","description":"d","minClackpad":1,
          "permissions":\(DJWriter.write(EK.strs(all))),"config":\(config),"contributes":{"action":[\(action)]}}
        """)
        let live = EK.live(m, config: values)
        return ExtensionRegistry.Live(extId: live.extId, status: live.status, manifest: EK.withPermissions(live.manifest, perms), config: live.config, themes: [])
    }

    func testUriEscaping() {
        XCTAssertEqual("a%20b%26c%3Dd%23e%2Ff%3Fg%25h", ExtTemplateEngine.uriEncode("a b&c=d#e/f?g%h"))
        XCTAssertEqual("%C3%A9%E2%82%AC%F0%9F%98%80", ExtTemplateEngine.uriEncode("é€😀"))
        XCTAssertEqual("A-z_0.9~", ExtTemplateEngine.uriEncode("A-z_0.9~"))
    }

    func testFilenameEscaping() {
        XCTAssertEqual("a b c", ExtTemplateEngine.fileName("a/b\\c"))
        XCTAssertEqual("x y", ExtTemplateEngine.fileName("x:*?\"<>|y"))
        XCTAssertEqual("hidden", ExtTemplateEngine.fileName("...hidden"))
        XCTAssertEqual("", ExtTemplateEngine.fileName("///"))
        XCTAssertEqual(80, ExtTemplateEngine.fileName(String(repeating: "a", count: 200)).utf16.count)
        XCTAssertEqual("one two", ExtTemplateEngine.fileName("one\n\t two"))
    }

    func testOnePassNoRecursion() {
        XCTAssertEqual("[{{b}}]", ExtTemplateEngine.expand("[{{a}}]", .TEXT) { $0 == "a" ? "{{b}}" : "SHOULD NOT" })
        XCTAssertEqual("[]", ExtTemplateEngine.expand("[{{ unknown }}]", .TEXT) { _ in nil })
        XCTAssertEqual("x{y}z", ExtTemplateEngine.expand("x{{ v }}z", .TEXT) { _ in "{y}" })
    }

    func testInsertText() {
        let e = ext(#"{"id":"a","type":"insertText","template":"{{typed}} | {{config.who}} | {{date}} {{time}}"}"#, ["typed:read"],
                    config: #"[{"key":"who","type":"text","label":"W","default":"me"}]"#)
        XCTAssertEqual(.done, runner.run(e, actionId: "a", params: [:], gesture: typed))
        XCTAssertEqual(["Buy milk\nand eggs & #bread | me | 2026-01-01 00:00"], env.inserted)
    }

    func testTypedWithoutPermission() {
        refused(runner.run(ext(#"{"id":"a","type":"insertText","template":"{{typed}}"}"#), actionId: "a", params: [:], gesture: typed), .NO_PERMISSION)
        XCTAssertTrue(env.inserted.isEmpty)
    }

    func testNothingTyped() {
        let e = ext(#"{"id":"a","type":"insertText","template":"x{{typed}}"}"#, ["typed:read"])
        refused(runner.run(e, actionId: "a", params: [:], gesture: ExtGestureContext(blocked: false, typed: "  ", selection: nil)), .NOTHING_TYPED)
        refused(runner.run(e, actionId: "a", params: [:], gesture: .NONE), .NOTHING_TYPED)
    }

    func testClipboard() {
        let e = ext(#"{"id":"c","type":"copyToClipboard","template":"<{{clipboard}}>"}"#, ["clipboard"])
        XCTAssertEqual(.done, runner.run(e, actionId: "c", params: [:], gesture: .NONE))
        XCTAssertEqual(["<clip-text>"], env.copied)
        refused(runner.run(ext(#"{"id":"c","type":"copyToClipboard","template":"<{{clipboard}}>"}"#), actionId: "c", params: [:], gesture: .NONE), .NO_PERMISSION)
    }

    func testShare() {
        let e = ext(#"{"id":"s","type":"share","template":"{{selection}}","subject":"Re {{title}}"}"#, ["typed:read"])
        XCTAssertEqual(.done, runner.run(e, actionId: "s", params: [:], gesture: typed))
        XCTAssertEqual(1, env.shared.count); XCTAssertEqual("milk", env.shared[0].0); XCTAssertEqual("Re Buy milk", env.shared[0].1)
    }

    func testClipboardTemplateStaysLiteral() {
        env.clip = "{{typed}} {{config.who}}"
        _ = runner.run(ext(#"{"id":"i","type":"insertText","template":"{{clipboard}}"}"#, ["clipboard"]), actionId: "i", params: [:], gesture: .NONE)
        XCTAssertEqual(["{{typed}} {{config.who}}"], env.inserted)
    }

    func testOpenUriEncodes() {
        let e = ext(#"{"id":"o","type":"openUri","uriTemplate":"obsidian://new?vault={{config.vault}}&name={{title}}&content={{typed}}"}"#,
                    ["typed:read", "uri:obsidian"], config: #"[{"key":"vault","type":"text","label":"V","default":"My Vault"}]"#)
        XCTAssertEqual(.done, runner.run(e, actionId: "o", params: [:], gesture: ExtGestureContext(blocked: false, typed: "Plan & go #1\nline two=x", selection: nil)))
        XCTAssertEqual(["obsidian://new?vault=My%20Vault&name=Plan%20%26%20go%20%231&content=Plan%20%26%20go%20%231%0Aline%20two%3Dx"], env.uris)
    }

    func testOpenUriTitleFromCaller() {
        _ = runner.run(ext(#"{"id":"o","type":"openUri","uriTemplate":"https://example.com/?t={{title}}"}"#, ["uri:https"]), actionId: "o", params: ["title": "A B"], gesture: .NONE)
        XCTAssertEqual(["https://example.com/?t=A%20B"], env.uris)
    }

    func testOpenUriRefusesBadSchemes() {
        refused(runner.run(ext(#"{"id":"o","type":"openUri","uriTemplate":"mailto:a@b.c"}"#), actionId: "o", params: [:], gesture: .NONE), .BAD_URI)
        for bad in ["javascript:alert(1)", "file:///etc/passwd", "intent://x#Intent;end", "content://x/y", "tel:123"] {
            let m = ExtensionManifest(id: "com.example.min", name: "M", version: "1.0.0", author: "A", homepage: nil, license: nil, description: "d", minClackpad: 1,
                                      icon: nil, permissions: ["uri:https"], config: [], i18n: [:], themes: [], toolsTabs: [],
                                      actions: [.openUri(id: "o", label: "o", quick: false, uriTemplate: bad)], suggestionSurfaces: [])
            refused(runner.run(ExtensionRegistry.Live(extId: "com.example.min", status: "x", manifest: m, config: [:], themes: []), actionId: "o", params: [:], gesture: .NONE), .BAD_URI)
        }
        XCTAssertTrue(env.uris.isEmpty)
    }

    func testOpenUriTooLong() {
        let e = ext(#"{"id":"o","type":"openUri","uriTemplate":"https://e.com/?q={{typed}}"}"#, ["typed:read", "uri:https"])
        refused(runner.run(e, actionId: "o", params: [:], gesture: ExtGestureContext(blocked: false, typed: String(repeating: "é", count: 2000), selection: nil)), .TOO_LONG)
    }

    func testSideEffectFailure() {
        env.ok = false
        XCTAssertEqual(.failed, runner.run(ext(#"{"id":"o","type":"openUri","uriTemplate":"https://e.com"}"#, ["uri:https"]), actionId: "o", params: [:], gesture: .NONE))
    }

    private let folderCfg = #"[{"key":"dir","type":"folder","label":"D"}]"#

    func testSaveToFolder() {
        let e = ext(##"{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{date}} {{title}}.md","template":"# {{title}}\n\n{{typed}}\n","mode":"append"}"##,
                    ["typed:read", "folder:write"], config: folderCfg, values: ["dir": "content://tree/vault"])
        XCTAssertEqual(.done, runner.run(e, actionId: "s", params: [:], gesture: ExtGestureContext(blocked: false, typed: "Trip: a/b?\nbody", selection: nil)))
        let s = env.saves.first!
        XCTAssertEqual("content://tree/vault", s.folder); XCTAssertTrue(s.append)
        XCTAssertTrue(s.name.hasSuffix("Trip a b.md") && !s.name.contains("/") && !s.name.contains(":"), s.name)
        XCTAssertEqual("# Trip: a/b?\n\nTrip: a/b?\nbody\n", s.content)
    }

    func testSaveToFolderNoFolderOrPermission() {
        refused(runner.run(ext(#"{"id":"s","type":"saveToFolder","folder":"dir","template":"x"}"#, ["folder:write"], config: folderCfg), actionId: "s", params: [:], gesture: .NONE), .NO_FOLDER)
        refused(runner.run(ext(#"{"id":"s","type":"saveToFolder","folder":"dir","template":"x"}"#, [], config: folderCfg, values: ["dir": "content://t"]),
                           actionId: "s", params: [:], gesture: .NONE), .NO_PERMISSION)
    }

    func testFolderNeverExposed() {
        _ = runner.run(ext(#"{"id":"i","type":"insertText","template":"[{{config.dir}}]"}"#, [], config: folderCfg, values: ["dir": "content://secret"]), actionId: "i", params: [:], gesture: .NONE)
        XCTAssertEqual(["[]"], env.inserted)
    }

    func testPrivacyGate() {
        let e = ext(#"{"id":"o","type":"openUri","uriTemplate":"https://e.com/?q={{typed}}"}"#, ["typed:read", "uri:https"])
        refused(runner.run(e, actionId: "o", params: [:], gesture: .BLOCKED), .PRIVATE_FIELD)
        refused(runner.run(e, actionId: "o", params: [:], gesture: ExtGestureContext(blocked: true, typed: "secret", selection: "secret")), .PRIVATE_FIELD)
        XCTAssertTrue(env.uris.isEmpty)
        refused(runner.run(ext(#"{"id":"i","type":"insertText","template":"{{selection}}"}"#, ["typed:read"]), actionId: "i", params: [:], gesture: .BLOCKED), .PRIVATE_FIELD)
        refused(runner.run(ext(#"{"id":"i","type":"insertText","template":"{{clipboard}}"}"#, ["clipboard"]), actionId: "i", params: [:], gesture: .BLOCKED), .PRIVATE_FIELD)
        XCTAssertTrue(env.inserted.isEmpty)
    }

    func testBlockedFieldAllowsNonPrivateAction() {
        XCTAssertEqual(.done, runner.run(ext(#"{"id":"i","type":"insertText","template":"fixed {{date}}"}"#), actionId: "i", params: [:], gesture: .BLOCKED))
    }

    func testTitleNeverLeaksInBlockedField() {
        _ = runner.run(ext(#"{"id":"c","type":"copyToClipboard","template":"{{title}}"}"#, ["clipboard", "typed:read"]), actionId: "c", params: [:],
                       gesture: ExtGestureContext(blocked: true, typed: "SECRET TITLE", selection: nil))
        XCTAssertTrue(env.copied[0].hasPrefix("Note ")); XCTAssertFalse(env.copied[0].contains("SECRET"))
    }

    func testUnknownActionAndPage() {
        let e = ext(#"{"id":"p","type":"launchExtensionPage","page":"pages/a.html"}"#)
        refused(runner.run(e, actionId: "zzz", params: [:], gesture: .NONE), .UNKNOWN_ACTION)
        XCTAssertEqual(.done, runner.run(e, actionId: "p", params: [:], gesture: .NONE))
        XCTAssertEqual("com.example.t", env.pages[0].0); XCTAssertEqual("pages/a.html", env.pages[0].1)
    }

    func testParamsFromCaller() {
        _ = runner.run(ext(#"{"id":"i","type":"insertText","template":"{{param.x}}-{{param.y}}"}"#), actionId: "i", params: ["x": "1"], gesture: .NONE)
        XCTAssertEqual(["1-"], env.inserted)
    }

    func testTitleOf() {
        XCTAssertEqual("Hello", ActionRunner.titleOf("\n\n# Hello\nrest", now: 0, zone: utc))
        XCTAssertEqual(60, ActionRunner.titleOf(String(repeating: "x", count: 100), now: 0, zone: utc).count)
        XCTAssertEqual("Note 1970-01-01 00-00", ActionRunner.titleOf("  ", now: 0, zone: utc))
    }

    func testOutputOverCap() {
        let e = ext(#"{"id":"i","type":"insertText","template":"{{typed}}{{typed}}{{typed}}"}"#, ["typed:read"])
        refused(runner.run(e, actionId: "i", params: [:], gesture: ExtGestureContext(blocked: false, typed: String(repeating: "x", count: 60_000), selection: nil)), .TOO_LONG)
    }

    private let modeCfg = """
    [{"key":"dir","type":"folder","label":"D"},{"key":"mode","type":"choice","label":"M","default":"new","options":[{"value":"new","label":"New"},{"value":"daily","label":"Daily"}]},
    {"key":"fm","type":"toggle","label":"F","default":true},{"key":"tags","type":"text","label":"T","default":""},{"key":"nm","type":"text","label":"N","default":"{{date}} {{title}}","template":true}]
    """

    func testSections() {
        let a = #"{"id":"i","type":"insertText","template":"{{#config.fm}}F{{/config.fm}}|{{^config.fm}}notF{{/config.fm}}|{{#config.mode=new}}N{{/config.mode=new}}{{#config.mode=daily}}D{{/config.mode=daily}}|{{#config.tags}}[{{config.tags}}]{{/config.tags}}|{{typed}}"}"#
        _ = runner.run(ext(a, ["typed:read"], config: modeCfg, values: ["tags": "x, y"]), actionId: "i", params: [:],
                       gesture: ExtGestureContext(blocked: false, typed: "{{#config.fm}}hi{{/config.fm}}", selection: nil))
        XCTAssertEqual(["F||N|[x, y]|{{#config.fm}}hi{{/config.fm}}"], env.inserted)
        env.inserted = []
        _ = runner.run(ext(a, ["typed:read"], config: modeCfg, values: ["fm": "false", "mode": "daily", "tags": ""]), actionId: "i", params: [:], gesture: typed)
        XCTAssertEqual(["|notF|D||Buy milk\nand eggs & #bread"], env.inserted)
        env.inserted = []
        let nested = #"{"id":"i","type":"insertText","template":"{{#config.fm}}a{{#config.mode=daily}}b{{/config.mode=daily}}c{{/config.fm}}d"}"#
        _ = runner.run(ext(nested, [], config: modeCfg, values: ["mode": "daily"]), actionId: "i", params: [:], gesture: typed)
        _ = runner.run(ext(nested, [], config: modeCfg), actionId: "i", params: [:], gesture: typed)
        _ = runner.run(ext(nested, [], config: modeCfg, values: ["fm": "false", "mode": "daily"]), actionId: "i", params: [:], gesture: typed)
        XCTAssertEqual(["abcd", "acd", "d"], env.inserted)
    }

    func testOptionTemplate() {
        let a = #"{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{config.nm}}.md","template":"{{typed}}"}"#
        _ = runner.run(ext(a, ["typed:read", "folder:write"], config: modeCfg, values: ["dir": "content://x/tree/t"]), actionId: "s", params: [:], gesture: typed)
        XCTAssertEqual("2026-01-01 Buy milk.md", env.saves.first?.name)
        env.saves = []
        _ = runner.run(ext(a, ["typed:read", "folder:write"], config: modeCfg, values: ["dir": "content://x/tree/t", "nm": "{{typed}}{{clipboard}}{{config.tags}}z"]),
                       actionId: "s", params: [:], gesture: typed)
        XCTAssertEqual("z.md", env.saves.first?.name)
        let m = EK.parse(EK.obj(#"{"schema":"clackpad-extension/1","id":"com.example.t","name":"T","version":"1.0.0","author":"A","description":"d","minClackpad":1,"config":\#(modeCfg),"contributes":{}}"#)).manifest!
        XCTAssertTrue(ExtensionStore(root: DT.tempDir("x"), prefs: MemoryExtPrefs()).fits(m.field("nm")!, "{{date}} x"))
    }

    func testAppendFollowsOption() {
        let a = #"{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{title}}.md","template":"{{typed}}","appendWhen":{"config":"mode","in":["daily"]}}"#
        _ = runner.run(ext(a, ["typed:read", "folder:write"], config: modeCfg, values: ["dir": "content://x/tree/t"]), actionId: "s", params: [:], gesture: typed)
        _ = runner.run(ext(a, ["typed:read", "folder:write"], config: modeCfg, values: ["dir": "content://x/tree/t", "mode": "daily"]), actionId: "s", params: [:], gesture: typed)
        XCTAssertEqual([false, true], env.saves.map(\.append))
        XCTAssertEqual(String(repeating: "x", count: 77) + ".md", ExtTemplateEngine.fileName(String(repeating: "x", count: 200) + ".md"))
        XCTAssertEqual("a b c d", ExtTemplateEngine.fileName("a[b]c#d"))
        XCTAssertEqual("a b", ExtTemplateEngine.fileName("a^b"))
    }

    func testTitleFromClipboard() {
        env.clip = "# Heading line\nbody"
        let a = #"{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{title}}.md","template":"{{clipboard}}"}"#
        _ = runner.run(ext(a, ["clipboard", "folder:write"], config: modeCfg, values: ["dir": "content://x/tree/t"]), actionId: "s", params: [:], gesture: .NONE)
        XCTAssertEqual("Heading line.md", env.saves.first?.name)
    }

    func testOpenSettingsInPrivateField() {
        XCTAssertEqual(.done, runner.run(ext(#"{"id":"o","type":"openSettings"}"#), actionId: "o", params: [:], gesture: .BLOCKED))
    }

    // iOS folder writer (file URLs).
    func testFolderWriterCreateAppendUnique() {
        let d = DT.tempDir("fw")
        XCTAssertTrue(ExtensionFolderWriter.write(folderValue: d.absoluteString, fileName: "a.md", content: "one", append: false))
        XCTAssertTrue(ExtensionFolderWriter.write(folderValue: d.absoluteString, fileName: "a.md", content: "two", append: false))
        XCTAssertTrue(ExtensionFolderWriter.write(folderValue: d.absoluteString, fileName: "a.md", content: "three", append: true))
        XCTAssertEqual("one\n\nthree", DT.read(d.appendingPathComponent("a.md")))
        XCTAssertEqual("two", DT.read(d.appendingPathComponent("a (2).md")))
        XCTAssertFalse(ExtensionFolderWriter.write(folderValue: "content://x/tree/t", fileName: "a.md", content: "x", append: false))
        XCTAssertEqual(Array("x\n\nb".utf8), ExtensionFolderWriter.appended(Array("x\n".utf8), "b"))
        XCTAssertEqual("n (3).md", ExtensionFolderWriter.uniqueName("n.md", ["n.md", "n (2).md"]))
        XCTAssertEqual("README (2)", ExtensionFolderWriter.uniqueName("README", ["README"]))
    }
}
