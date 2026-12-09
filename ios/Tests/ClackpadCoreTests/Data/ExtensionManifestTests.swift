import Foundation
import XCTest
@testable import ClackpadCore

/// Port of ExtensionManifestTest.kt.
final class ExtensionManifestTests: XCTestCase {
    private func mutate(_ f: (inout DJObject) -> Void) -> ManifestResult { var o = EK.full(); f(&o); return EK.parse(o) }

    private func rejected(_ r: ManifestResult, _ fragments: String..., file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertFalse(r.ok, "expected rejection", file: file, line: line)
        XCTAssertNil(r.manifest, file: file, line: line)
        let text = r.issues.map(\.description).joined(separator: " | ")
        for f in fragments { XCTAssertTrue(text.contains(f), "'\(f)' not in: \(text)", file: file, line: line) }
    }
    private let act0: [Any] = ["contributes", "action", 0, "template"]

    func testGoldenManifest() {
        let r = EK.parse(EK.full())
        XCTAssertTrue(r.ok, "\(r.issues)")
        let m = r.manifest!
        XCTAssertEqual("com.example.full", m.id)
        XCTAssertEqual(8, m.permissions.count)
        XCTAssertEqual(7, m.config.count)
        XCTAssertEqual(6, m.actions.count)
        XCTAssertEqual(1, m.toolsTabs.count)
        XCTAssertEqual(1, m.suggestionSurfaces.count)
        XCTAssertEqual([0, 1], m.suggestionSurfaces[0].placement)
        XCTAssertEqual("both", m.suggestionSurfaces[0].gesture)
        XCTAssertEqual(1, m.themes.count)
        XCTAssertEqual("Completa", m.displayName("es-MX"))
        XCTAssertEqual("Full", m.displayName("fr"))
        XCTAssertEqual(["icon.png", "themes/dusk.json", "pages/a.html"], m.referencedFiles)
    }

    func testSdkHelloStarter() throws {
        let f = DT.repoRoot.appendingPathComponent("clackpad/extensions-sdk/templates/hello/extension.json")
        let r = ExtensionManifestParser.parse(DT.read(f), hostVersion: 100)
        XCTAssertTrue(r.ok, "\(r.issues) at \(f.path)")
    }

    func testMinimal() { XCTAssertTrue(EK.parse(EK.minimal()).ok) }

    func testNotJsonAndOversize() {
        rejected(ExtensionManifestParser.parse("{nope"), "not valid JSON")
        rejected(ExtensionManifestParser.parse(String(repeating: "x", count: 300_000)), "larger than 256 KB")
        rejected(ExtensionManifestParser.parse("[]"), "not valid JSON")
    }

    func testIdentityFields() {
        rejected(mutate { EK.set(&$0, ["schema"], .string("clackpad-extension/2")) }, "schema")
        rejected(mutate { EK.set(&$0, ["schema"], nil) }, "schema: is required")
        for bad in ["Hello", "hello", "com.Example.x", "com..x", ".com.x", "com.x.", "com.ex ample.x", "1com.x", "com.x/y", String(repeating: "a", count: 70) + ".b"] {
            rejected(mutate { EK.set(&$0, ["id"], .string(bad)) }, "id")
        }
        for bad in ["1", "1.0", "1.0.0.0", "01.0.0", "v1.0.0", "1.0.0+build5", "1.0.0-", "", "latest"] {
            rejected(mutate { EK.set(&$0, ["version"], .string(bad)) }, "version")
        }
        rejected(mutate { EK.set(&$0, ["name"], .string(String(repeating: "x", count: 41))) }, "name: longer than 40")
        rejected(mutate { EK.set(&$0, ["name"], .string("   ")) }, "name")
        rejected(mutate { EK.set(&$0, ["description"], .string(String(repeating: "x", count: 141))) }, "description")
        rejected(mutate { EK.set(&$0, ["author"], .int(5)) }, "author: must be a string")
        rejected(mutate { EK.set(&$0, ["homepage"], .string("http://example.com")) }, "https")
        rejected(mutate { EK.set(&$0, ["name"], .string("a\u{1}b")) }, "control characters")
        rejected(mutate { EK.set(&$0, ["extra"], .int(1)) }, "extra: unknown key")
    }

    func testMinClackpad() {
        rejected(mutate { EK.set(&$0, ["minClackpad"], .int(0)) }, "minClackpad")
        rejected(mutate { EK.set(&$0, ["minClackpad"], .string("10")) }, "minClackpad")
        rejected(mutate { EK.set(&$0, ["minClackpad"], .int(999)) }, "needs Clackpad build 999")
        rejected(mutate { EK.set(&$0, ["minClackpad"], nil) }, "minClackpad: is required")
    }

    func testIconPath() {
        for bad in ["../icon.png", "/icon.png", "a\\b.png", "icon.jpg", "a//b.png", "./icon.png", "c:/x.png"] {
            rejected(mutate { EK.set(&$0, ["icon"], .string(bad)) }, "icon")
        }
    }

    func testPermissions() {
        func perms(_ v: DJValue) -> ManifestResult { mutate { EK.set(&$0, ["permissions"], v) } }
        rejected(perms(EK.strs(["typed:read", "root"])), "unknown permission \"root\"")
        rejected(perms(EK.strs(["uri:file"])), "unknown permission")
        rejected(perms(EK.strs(["uri:"])), "unknown permission")
        rejected(perms(EK.strs(["net:*.example.com"])), "plain host")
        rejected(perms(EK.strs(["net:http://x.com"])), "plain host")
        rejected(perms(EK.strs(["typed:read", "typed:read"])), "duplicate")
        rejected(perms(EK.strs((1...17).map { "net:h\($0).example.com" })), "more than 16")
        rejected(perms(EK.strs((1...9).map { "net:h\($0).example.com" } + ["typed:read"])), "net hosts")
        rejected(perms(.string("typed:read")), "permissions: must be an array")
        rejected(perms(.array([.int(5)])), "must be a string")
    }

    func testContributesShape() {
        rejected(mutate { EK.set(&$0, ["contributes"], nil) }, "contributes")
        rejected(mutate { EK.set(&$0, ["contributes", "widget"], .array([])) }, "contributes.widget: unknown key")
        var m = EK.minimal(); EK.set(&m, ["contributes"], .object(DJObject()))
        rejected(EK.parse(m), "declares nothing")
    }

    func testTemplatesAndPermissionDerivation() {
        var m = EK.minimal()
        EK.set(&m, act0, .string("got {{typed}}")); rejected(EK.parse(m), "typed:read")
        EK.set(&m, act0, .string("{{clipboard}}")); rejected(EK.parse(m), "clipboard")
        EK.set(&m, act0, .string("{{selection}}")); rejected(EK.parse(m), "typed:read")
        for bad in ["{{nope}}", "{{ config.x }}", "{{", "}}", "{{typed", "{{config.Bad}}", "{{config.}}", "{{param}}", "{{a b}}"] {
            rejected(mutate { EK.set(&$0, act0, .string(bad)) })
        }
        rejected(mutate { EK.set(&$0, act0, .string("{{config.missing}}")) }, "config field that does not exist")
        rejected(mutate { EK.set(&$0, act0, .string(String(repeating: "x", count: 4001))) }, "longer than 4000")
    }

    func testActionTypes() {
        func act(_ j: String) -> ManifestResult { mutate { EK.set(&$0, ["contributes", "action", -1], EK.json(j)) } }
        rejected(act(#"{"id":"x","type":"runShell","template":"ls"}"#), "unknown action type")
        rejected(act(#"{"id":"ins","type":"insertText","template":"dup"}"#), "duplicate action id")
        rejected(act(#"{"id":"X","type":"insertText","template":"a"}"#), "id")
        rejected(act(#"{"id":"y","type":"insertText","template":"a","evil":1}"#), "unknown key")
        rejected(act(#"{"id":"y","type":"openUri","uriTemplate":"file:///etc/passwd"}"#), "literal scheme")
        rejected(act(#"{"id":"y","type":"openUri","uriTemplate":"javascript:alert(1)"}"#), "literal scheme")
        rejected(act(#"{"id":"y","type":"openUri","uriTemplate":"intent://x#Intent;end"}"#), "literal scheme")
        rejected(act(#"{"id":"y","type":"openUri","uriTemplate":"{{typed}}://x"}"#), "literal scheme")
        rejected(act(#"{"id":"y","type":"openUri","uriTemplate":"noscheme"}"#), "literal scheme")
        rejected(act(#"{"id":"y","type":"openUri","uriTemplate":"mailto:a@b.c"}"#), "uri:mailto")
        rejected(act(#"{"id":"y","type":"saveToFolder","folder":"vault","template":"x"}"#), "type folder")
        rejected(act(#"{"id":"y","type":"saveToFolder","folder":"dir","template":"x","mode":"overwrite"}"#), "append or create")
        rejected(act(#"{"id":"y","type":"launchExtensionPage","page":"../x.html"}"#), "safe relative path")
        rejected(act(#"{"id":"y","type":"launchExtensionPage","page":"p.txt"}"#), ".html")
        XCTAssertTrue(act(#"{"id":"y","type":"openUri","uriTemplate":"https://example.com/?q={{typed}}"}"#).ok)
    }

    func testPermissionsRequiredByActionType() {
        var m = EK.minimal()
        EK.set(&m, ["contributes", "action", -1], EK.json(#"{"id":"c","type":"copyToClipboard","template":"x"}"#))
        rejected(EK.parse(m), "copyToClipboard needs the \"clipboard\"")
        EK.set(&m, ["permissions"], EK.strs(["clipboard"]))
        XCTAssertTrue(EK.parse(m).ok, "\(EK.parse(m).issues)")
        var s = EK.minimal()
        EK.set(&s, ["config"], EK.json(#"[{"key":"d","type":"folder","label":"D"}]"#))
        EK.set(&s, ["contributes", "action", -1], EK.json(#"{"id":"s","type":"saveToFolder","folder":"d","template":"x"}"#))
        rejected(EK.parse(s), "folder:write")
    }

    func testConfigFields() {
        func cfg(_ j: String) -> ManifestResult { mutate { EK.set(&$0, ["config"], EK.json("[\(j)]")) } }
        rejected(cfg(#"{"key":"Bad","type":"text","label":"x"}"#), "key")
        rejected(cfg(#"{"key":"a","type":"slider","label":"x"}"#), "unknown field type")
        rejected(cfg(#"{"key":"a","type":"toggle","label":"x","default":"yes"}"#), "true or false")
        rejected(cfg(#"{"key":"a","type":"number","label":"x","default":9,"min":1,"max":5}"#), "outside min..max")
        rejected(cfg(#"{"key":"a","type":"number","label":"x","min":5,"max":1}"#), "greater than max")
        rejected(cfg(#"{"key":"a","type":"color","label":"x","default":"red"}"#), "#RRGGBB")
        rejected(cfg(#"{"key":"a","type":"choice","label":"x"}"#), "options")
        rejected(cfg(#"{"key":"a","type":"choice","label":"x","options":[{"value":"1","label":"1"}],"default":"2"}"#), "not one of the options")
        rejected(cfg(#"{"key":"a","type":"folder","label":"x","default":"content://x"}"#), "no default")
        rejected(cfg(#"{"key":"a","type":"text","label":"x","options":[]}"#), "only a choice")
        rejected(cfg(#"{"key":"a","type":"text","label":"x","maxLength":9999}"#), "1 to 500")
        rejected(cfg(#"{"key":"a","type":"text","label":"x"},{"key":"a","type":"text","label":"y"}"#), "duplicate config key")
        rejected(cfg((0...24).map { #"{"key":"k\#($0)","type":"text","label":"x"}"# }.joined(separator: ",")), "more than 24")
    }

    func testToolsTabUi() {
        func tab(_ ui: String) -> ManifestResult { mutate { EK.set(&$0, ["contributes", "toolsTab", 0, "ui"], EK.json(ui)) } }
        rejected(tab("[]"), "ui")
        rejected(tab(#"[{"type":"webview","url":"https://x"}]"#), "unknown UI element")
        rejected(tab(#"[{"type":"button","label":"x","action":"nope"}]"#), "unknown action")
        rejected(tab(#"[{"type":"field","config":"nope","label":"x"}]"#), "config field that does not exist")
        rejected(tab(#"[{"type":"row","children":[]}]"#), "1 to 3 buttons")
        rejected(tab(#"[{"type":"row","children":[{"type":"text","text":"x"}]}]"#), "only buttons")
        rejected(tab(#"[{"type":"list","items":[]}]"#), "list holds")
        rejected(tab(#"[{"type":"text","text":"x","style":"huge"}]"#), "title, body or caption")
        rejected(tab("[" + (0...60).map { _ in #"{"type":"divider"}"# }.joined(separator: ",") + "]"), "more than 60")
        rejected(tab(#"[{"type":"button","label":"x","action":"ins","params":{"Bad":"1"}}]"#), "param names")
        rejected(mutate { EK.set(&$0, ["contributes", "toolsTab", 0, "title"], .string("A very long tab title")) }, "title")
        rejected(mutate { EK.set(&$0, ["contributes", "toolsTab"], EK.json("[" + (0...4).map { #"{"id":"t\#($0)","title":"T","icon":"T","ui":[{"type":"divider"}]}"# }.joined(separator: ",") + "]")) }, "more than 4")
    }

    private func surf(_ j: String) -> ManifestResult { mutate { EK.set(&$0, ["contributes", "suggestionSurface"], EK.json("[\(j)]")) } }

    func testSuggestionSurface() {
        rejected(surf(#"{"surface":"keys"}"#), "only surface is")
        rejected(surf(#"{"surface":"frets","maxCandidates":6}"#), "1 to 5")
        rejected(surf(#"{"surface":"frets","fontSize":30}"#), "8 to 18")
        rejected(surf(#"{"surface":"frets","gesture":"shake"}"#), "tap, flick-up or both")
        rejected(surf(#"{"surface":"frets","placement":[3]}"#), "0, 1 or 2")
        rejected(surf(#"{"surface":"frets","placement":[1,1]}"#), "duplicate fret")
        rejected(surf(#"{"surface":"frets","colorRole":"red"}"#), "text, accent or dim")
        rejected(surf(#"{"surface":"frets","acceptSource":"extension"}"#), "keyboard supplies the candidates")
        var noPerm = EK.full()
        let perms = noPerm.optArray("permissions")!.compactMap(\.stringValue).filter { $0 != "suggestions:surface" }
        EK.set(&noPerm, ["permissions"], EK.strs(perms))
        rejected(EK.parse(noPerm), "suggestions:surface")
    }

    func testSuggestionSurfaceDefaults() {
        let s = surf(#"{"surface":"frets"}"#).manifest!.suggestionSurfaces[0]
        XCTAssertEqual(3, s.maxCandidates); XCTAssertEqual("tap", s.gesture); XCTAssertEqual([0, 1, 2], s.placement)
        XCTAssertTrue(s.showOnLandscape); XCTAssertEqual("host", s.acceptSource)
    }

    func testThemeContributions() {
        func th(_ j: String) -> ManifestResult { mutate { EK.set(&$0, ["contributes", "theme"], EK.json("[\(j)]")) } }
        rejected(th("{}"), "exactly one")
        rejected(th(#"{"file":"a.json","pack":{"format":"clackpad-theme/1"}}"#), "exactly one")
        rejected(th(#"{"file":"../a.json"}"#), "safe relative path")
        rejected(th(#"{"file":"a.txt"}"#), ".json")
        rejected(th(#"{"pack":{"format":"other"}}"#), "clackpad-theme/1")
        XCTAssertTrue(th(#"{"pack":{"format":"clackpad-theme/1","id":"xx","name":"X"}}"#).ok)
    }

    func testI18n() {
        rejected(mutate { EK.set(&$0, ["i18n"], EK.json(#"{"EN_us":{"name":"x"}}"#)) }, "locale tag")
        rejected(mutate { EK.set(&$0, ["i18n"], EK.json(#"{"es":{"title":"x"}}"#)) }, "unknown key")
        rejected(mutate { EK.set(&$0, ["i18n"], EK.json(#"{"es":{"name":"\#(String(repeating: "x", count: 41))"}}"#)) }, "longer than 40")
    }

    func testLookupHelpers() {
        let m = EK.parse(EK.full()).manifest!
        XCTAssertNotNil(m.action("obs")); XCTAssertNil(m.action("zzz")); XCTAssertNotNil(m.field("dir"))
        XCTAssertEqual("insertText", m.action("ins")!.typeName)
    }

    func testTemplateSections() {
        func act(_ t: String) -> ManifestResult { mutate { EK.set(&$0, act0, .string(t)) } }
        XCTAssertTrue(act("{{#config.on}}[{{typed}}]{{/config.on}}{{^config.mode=b}}x{{/config.mode=b}}").ok)
        rejected(act("{{#config.on}}never closed"), "never closed")
        rejected(act("{{/config.on}}"), "closes a section that is not open")
        rejected(act("{{#config.on}}x{{/config.vault}}"), "closes a section that is not open", "never closed")
        rejected(act("{{#typed}}x{{/typed}}"), "bad section")
        rejected(act("{{#config.nope}}x{{/config.nope}}"), "config field that does not exist")
    }

    func testOptionTemplates() {
        func fld(_ j: String) -> ManifestResult { mutate { EK.set(&$0, ["config", -1], EK.json(j)) } }
        XCTAssertTrue(fld(#"{"key":"nm","type":"text","label":"N","default":"{{date}} {{title}}","template":true}"#).ok)
        rejected(fld(#"{"key":"nm","type":"text","label":"N","default":"{{typed}}","template":true}"#), "not allowed in an option template")
        rejected(fld(#"{"key":"nm","type":"text","label":"N","default":"{{config.vault}}","template":true}"#), "not allowed in an option template")
        rejected(fld(#"{"key":"nm","type":"toggle","label":"N","template":true}"#), "only a text field can be a template")
        rejected(fld(#"{"key":"nm","type":"text","label":"N","template":"yes"}"#), "true or false")
        XCTAssertTrue(EK.parse(EK.full()).manifest!.config.allSatisfy { !$0.template })
    }

    func testAppendWhen() {
        func save(_ extra: String) -> ManifestResult {
            mutate { EK.set(&$0, ["contributes", "action", -1], EK.json(#"{"id":"s2","type":"saveToFolder","folder":"dir","template":"x",\#(extra)}"#)) }
        }
        let ok = save(#""appendWhen":{"config":"mode","in":["b"]}"#)
        XCTAssertTrue(ok.ok, "\(ok.issues)")
        guard case .saveToFolder(_, _, _, _, _, _, let append, let key, let appendIn)? = ok.manifest!.action("s2") else { return XCTFail() }
        XCTAssertEqual("mode", key); XCTAssertEqual(["b"], appendIn); XCTAssertFalse(append)
        rejected(save(#""appendWhen":{"config":"vault","in":["b"]}"#), "must name a choice option")
        rejected(save(#""appendWhen":{"config":"mode","in":["zz"]}"#), "is not an option of mode")
        rejected(save(#""mode":"append","appendWhen":{"config":"mode","in":["b"]}"#), "either mode or appendWhen")
        rejected(save(#""appendWhen":{"config":"mode"}"#), "1 to 24 option values")
    }

    func testOpenSettingsAndFieldEmpty() {
        let m = mutate {
            EK.set(&$0, ["contributes", "action", -1], EK.json(#"{"id":"conn","type":"openSettings","label":"Connect"}"#))
            EK.set(&$0, ["contributes", "toolsTab", 0, "ui", -1], EK.json(#"{"type":"field","config":"dir","label":"Vault","empty":"Not connected"}"#))
        }
        XCTAssertTrue(m.ok, "\(m.issues)")
        XCTAssertEqual("openSettings", m.manifest!.action("conn")!.typeName)
        guard case .field(_, _, let empty)? = m.manifest!.toolsTabs[0].ui.last else { return XCTFail() }
        XCTAssertEqual("Not connected", empty)
        rejected(mutate { EK.set(&$0, ["contributes", "action", -1], EK.json(#"{"id":"conn","type":"openSettings","template":"x"}"#)) }, "unknown key")
    }

    func testReplaceStrip() {
        XCTAssertTrue(surf(#"{"surface":"frets"}"#).manifest!.suggestionSurfaces[0].keepStrip)
        let a = surf(#"{"surface":"frets","replaceStrip":true}"#).manifest!.suggestionSurfaces[0]
        XCTAssertFalse(a.keepStrip); XCTAssertTrue(a.replaceStrip)
        let b = surf(#"{"surface":"frets","replaceStrip":false,"keepStrip":true}"#).manifest!.suggestionSurfaces[0]
        XCTAssertTrue(b.keepStrip); XCTAssertFalse(b.replaceStrip)
        rejected(surf(#"{"surface":"frets","replaceStrip":true,"keepStrip":true}"#), "contradicts keepStrip")
        rejected(surf(#"{"surface":"frets","replaceStrip":false,"keepStrip":false}"#), "contradicts keepStrip")
        rejected(surf(#"{"surface":"frets","replaceStrip":"yes"}"#), "true or false")
    }

    func testSurfaceLook() {
        XCTAssertEqual("plate", surf(#"{"surface":"frets"}"#).manifest!.suggestionSurfaces[0].look)
        XCTAssertEqual("text", surf(#"{"surface":"frets","look":"text"}"#).manifest!.suggestionSurfaces[0].look)
        rejected(surf(#"{"surface":"frets","look":"neon"}"#), "plate or text")
        rejected(surf(#"{"surface":"frets","look":1}"#), "must be a string")
        let s = SuggestionSurfaceSpec(surface: "frets", fontSizeSp: 12, colorRole: "text", maxCandidates: 3, placement: [0, 1, 2], gesture: "tap",
                                      showOnLandscape: true, acceptSource: "host", fromConfig: ["look": "lk"])
        XCTAssertEqual("text", s.resolved(["lk": "text"]).look)
        XCTAssertEqual("plate", s.resolved(["lk": "neon"]).look)
        XCTAssertEqual("plate", s.resolved([:]).look)
    }

    func testSurfaceFromConfig() {
        let r = surf(#"{"surface":"frets","layout":"above-next-letter","keepStrip":false,"fromConfig":{"maxCandidates":"size","keepStrip":"on"}}"#)
        XCTAssertTrue(r.ok, "\(r.issues)")
        let s = r.manifest!.suggestionSurfaces[0]
        XCTAssertEqual("above-next-letter", s.layout); XCTAssertFalse(s.keepStrip)
        let eff = s.resolved(["size": "5", "on": "true"])
        XCTAssertEqual(5, eff.maxCandidates); XCTAssertTrue(eff.keepStrip)
        XCTAssertEqual(3, s.resolved(["size": "99"]).maxCandidates)
        XCTAssertEqual(3, s.resolved([:]).maxCandidates)
        rejected(surf(#"{"surface":"frets","layout":"diagonal"}"#), "even or above-next-letter")
        rejected(surf(#"{"surface":"frets","keepStrip":"no"}"#), "true or false")
        rejected(surf(#"{"surface":"frets","fromConfig":{"surface":"size"}}"#), "cannot be driven")
        rejected(surf(#"{"surface":"frets","fromConfig":{"maxCandidates":"nope"}}"#), "does not exist")
        rejected(surf(#"{"surface":"frets","fromConfig":{"maxCandidates":"vault"}}"#), "needs a number option")
        rejected(surf(#"{"surface":"frets","fromConfig":{"gesture":"mode"}}"#), "not valid for gesture")
    }
}
