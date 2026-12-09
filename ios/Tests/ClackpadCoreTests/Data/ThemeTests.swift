import Foundation
import XCTest
@testable import ClackpadCore

/// Port of ThemePackTest.kt.
final class ThemePackTests: XCTestCase {
    private func pack(_ body: String = "", id: String = "t1") -> String {
        #"{"format":"clackpad-theme/1","id":"\#(id)","name":"T"\#(body.isEmpty ? "" : "," + body)}"#
    }
    private func ok(_ json: String, file: StaticString = #filePath, line: UInt = #line) -> ThemePack {
        let r = ThemePack.parse(json); XCTAssertTrue(r.ok, "\(r.errors)", file: file, line: line); return r.pack!
    }
    private func rejected(_ json: String, file: StaticString = #filePath, line: UInt = #line) -> [String] {
        let r = ThemePack.parse(json); XCTAssertFalse(r.ok, "expected rejection", file: file, line: line); return r.errors
    }
    private func zip(_ e: [(String, [UInt8])]) -> [UInt8] { EK.zip(e) }
    private let png: [UInt8] = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0]

    func testMinimal() { let p = ok(pack()); XCTAssertEqual("t1", p.id); XCTAssertTrue(p.toPrefOverrides().isEmpty) }

    func testFormat() {
        XCTAssertTrue(rejected(#"{"id":"abc","name":"x"}"#).first!.contains("unsupported format"))
        XCTAssertTrue(rejected(#"{"format":"clackpad-theme/2","id":"abc","name":"x"}"#).first!.contains("unsupported format"))
        XCTAssertEqual(["not valid JSON"], rejected("{nope"))
    }

    func testIdAndName() {
        XCTAssertTrue(rejected(pack(id: "Bad Id")).contains { $0.hasPrefix("id:") })
        XCTAssertTrue(rejected(pack(id: "a")).contains { $0.hasPrefix("id:") })
        XCTAssertTrue(rejected(#"{"format":"clackpad-theme/1","name":"x"}"#).contains { $0.hasPrefix("id:") })
        XCTAssertTrue(rejected(#"{"format":"clackpad-theme/1","id":"abc","name":"\#(String(repeating: "n", count: 41))"}"#).contains { $0.hasPrefix("name:") })
        _ = ok(pack(id: "a.b_c-1"))
    }

    func testUnknownKeysWarn() {
        let r = ThemePack.parse(pack(##""zzz":1,"palette":{"accent":"#8E7BFF","sparkle":"#fff"}"##))
        XCTAssertTrue(r.ok)
        XCTAssertTrue(r.warnings.contains("unknown key 'zzz' ignored"))
        XCTAssertTrue(r.warnings.contains("unknown key 'palette.sparkle' ignored"))
    }

    func testColourSyntaxes() {
        XCTAssertEqual(0xFF112233, ThemeColor.parse("#123")); XCTAssertEqual(0xFF112233, ThemeColor.parse("#112233"))
        XCTAssertEqual(0x80112233, ThemeColor.parse("#11223380")); XCTAssertEqual(0x80112233, ThemeColor.parse("rgba(17, 34, 51, 0.5)"))
        XCTAssertEqual(0xFF112233, ThemeColor.parse("rgb(17,34,51)"))
        for bad in ["red", "#12", "rgb(300,0,0)", "url(http://x)"] { XCTAssertNil(ThemeColor.parse(bad), bad) }
        XCTAssertTrue(rejected(pack(#""palette":{"accent":"chartreuse"}"#)).first!.contains("palette.accent"))
    }

    func testKeyStyles() {
        XCTAssertEqual("stone", ok(pack(#""keys":{"style":"stone"}"#)).keys.style)
        XCTAssertTrue(rejected(pack(#""keys":{"style":"neon"}"#)).first!.hasPrefix("keys.style"))
        XCTAssertTrue(rejected(pack(#""keys":{"colorway":"pink"}"#)).first!.hasPrefix("keys.colorway"))
        XCTAssertTrue(rejected(pack(#""keys":{"fret":"red"}"#)).first!.hasPrefix("keys.fret"))
        XCTAssertTrue(rejected(pack(#""keys":{"style":{"type":"parametric","form":"flat","radius":17}}"#)).first!.hasPrefix("keys.style.radius"))
        XCTAssertTrue(rejected(pack(#""keys":{"style":{"type":"parametric","form":"flat","radius":-1}}"#)).first!.hasPrefix("keys.style.radius"))
        XCTAssertTrue(rejected(pack(#""keys":{"style":{"type":"parametric","form":"flat","radius":4,"depth":1.5}}"#)).first!.hasPrefix("keys.style.depth"))
        XCTAssertTrue(rejected(pack(#""keys":{"style":{"type":"parametric","form":"blob","radius":4}}"#)).contains { $0.hasPrefix("keys.style.form") })
        XCTAssertTrue(rejected(pack(#""keys":{"style":{"type":"parametric","form":"flat"}}"#)).contains { $0.hasPrefix("keys.style.radius") })
    }

    func testQuantise() {
        func style(_ form: String, _ r: Float, depth: Float = 0, bevel: Float = 0) -> String {
            ThemeLimits.quantise(ThemePack.Parametric(form: form, radius: r, depth: depth, bevel: bevel))
        }
        XCTAssertEqual("sharp", style("flat", 0)); XCTAssertEqual("sharp", style("flat", 3)); XCTAssertEqual("soft", style("flat", 8))
        XCTAssertEqual("jelly", style("raised", 12, depth: 0.8)); XCTAssertEqual("angled", style("raised", 2, bevel: 0.9))
        XCTAssertEqual("soft", style("raised", 6, depth: 0.2))
        XCTAssertEqual("sharp", ok(pack(#""keys":{"style":{"type":"parametric","form":"flat","radius":0}}"#)).toPrefOverrides()["key_style"] as? String)
    }

    func testContrastCorrection() {
        let r = ThemePack.parse(pack(##""palette":{"surface":"#202020","ink":"#303030"}"##))
        XCTAssertTrue(r.ok)
        XCTAssertTrue(r.warnings.first { $0.hasPrefix("palette.ink") }!.contains("auto-corrected"))
        XCTAssertGreaterThanOrEqual(AccentInk.contrast(r.pack!.palette.ink!, r.pack!.palette.surface!), 4.5)
        let g = ThemePack.parse(pack(##""palette":{"surface":"#121212","ink":"#ECE8E4"}"##))
        XCTAssertEqual([], g.warnings); XCTAssertEqual(0xFFECE8E4, g.pack!.palette.ink)
        let t = ThemePack.parse(pack(##""palette":{"surface":"#121212","ink":"rgba(255,255,255,0.18)"}"##))
        XCTAssertTrue(t.warnings.contains { $0.hasPrefix("palette.ink") })
        XCTAssertGreaterThanOrEqual(AccentInk.contrast(t.pack!.palette.ink!, 0xFF121212), 4.5)
        let l = ThemePack.parse(pack(##""keys":{"style":"chalk"},"palette":{"ink":"#F2F2F2"}"##))
        XCTAssertTrue(l.warnings.contains { $0.hasPrefix("legend ink") })
        XCTAssertGreaterThanOrEqual(AccentInk.contrast(l.pack!.palette.ink!, 0xFFF5F3ED), 3.0)
        XCTAssertEqual([], ThemePack.parse(pack(##""keys":{"style":"soft"},"palette":{"ink":"#F2F2F2"}"##)).warnings)
        let a = ThemePack.parse(pack(##""palette":{"accent":"#8E7BFF","accent-ink":"#9A8CFF"}"##))
        XCTAssertTrue(a.warnings.contains { $0.hasPrefix("palette.accent-ink") })
        XCTAssertGreaterThanOrEqual(AccentInk.contrast(a.pack!.palette.accentInk!, 0xFF8E7BFF), 3.0)
    }

    func testOverrideKeys() {
        let p = ok(pack(##"""
            "palette":{"accent":"#FF7AB6","ink":"#E9E4FF","surface":"#101018","danger":"#FF5C5C","success":"#54E0B0","warning":"#FFA43D"},
            "keys":{"style":"candy","colorway":"silver","fret":"gold","legend":"blank","roles":{"alt":"#CFE8FF","modifiers":"#3DA5FF","cursor":"#BFF3C8"}},
            "board":{"texture":"leather"},
            "motion":{"finish":"radiant","tint":"#C7EF9E","reduce":true}
            """##))
        let o = p.toPrefOverrides()
        func s(_ k: String) -> String? { o[k] as? String }
        XCTAssertEqual("#FF7AB6", s("glow_color")); XCTAssertEqual("#FF7AB6", s("glide_color"))
        XCTAssertEqual("#E9E4FF", s("primary_color")); XCTAssertEqual("#CFE8FF", s("alt_color"))
        XCTAssertEqual("#3DA5FF", s("caps_color")); XCTAssertEqual("#BFF3C8", s("cursor_color"))
        XCTAssertEqual("#FF5C5C", s("batt_low_color")); XCTAssertEqual("#FFA43D", s("batt_mid_color")); XCTAssertEqual("#54E0B0", s("batt_high_color"))
        XCTAssertEqual("candy", s("key_style")); XCTAssertEqual("silver", s("colorway")); XCTAssertEqual("gold", s("fret_colorway")); XCTAssertEqual("blank", s("legend_style"))
        XCTAssertEqual("leather", s("chin_bg"))
        XCTAssertEqual("pulse", s("space_anim")); XCTAssertEqual("breathing", s("key_light_effect")); XCTAssertEqual("#C7EF9E", s("key_light_color"))
        XCTAssertEqual(true, o["reduced_motion"] as? Bool)
        for (k, v) in o { XCTAssertTrue(v is String || v is Bool, k) }
    }

    func testSurfaceChin() {
        XCTAssertEqual("#101018", ok(pack(##""palette":{"surface":"#101018"}"##)).toPrefOverrides()["chin_bg"] as? String)
        XCTAssertEqual("#334455", ok(pack(##""palette":{"surface":"#101018"},"board":{"color":"#334455"}"##)).toPrefOverrides()["chin_bg"] as? String)
    }

    func testMotion() {
        let o = ok(pack(#""motion":{"finish":"reflective","reduce":false}"#)).toPrefOverrides()
        XCTAssertEqual("none", o["space_anim"] as? String); XCTAssertEqual("none", o["key_light_effect"] as? String)
        XCTAssertNil(o["reduced_motion"])
        XCTAssertTrue(rejected(pack(#""motion":{"finish":"molten"}"#)).first!.hasPrefix("motion.finish"))
        XCTAssertTrue(rejected(pack(#""motion":{"calm-ms":99999}"#)).first!.hasPrefix("motion.calm-ms"))
        XCTAssertTrue(rejected(pack(#""motion":{"reduce":"yes"}"#)).first!.hasPrefix("motion.reduce"))
    }

    func testTypeAndStrings() {
        XCTAssertEqual("mono", ok(pack(#""type":{"family":"mono"}"#)).type.family)
        XCTAssertTrue(rejected(pack(#""type":{"family":"Comic Sans"}"#)).first!.hasPrefix("type.family"))
        XCTAssertTrue(rejected(pack().replacingOccurrences(of: "\"name\":\"T\"", with: "\"name\":\"a\\u0007b\"")).contains { $0.hasPrefix("name:") })
        XCTAssertTrue(rejected(#"{"format":"clackpad-theme/1","id":"abc","name":"x","description":"\#(String(repeating: "d", count: 141))"}"#).contains { $0.hasPrefix("description") })
        XCTAssertTrue(rejected(pack(#""description":"x""#) + String(repeating: " ", count: ThemeLimits.MAX_JSON_BYTES)).first!.contains("larger"))
    }

    func testBundles() {
        XCTAssertTrue(ThemeParser.parseBundle(Array(pack().utf8)).ok)
        let r = ThemeParser.parseBundle(zip([("theme.json", Array(pack(#""board":{"image":"images/chin.png"}"#).utf8)), ("images/chin.png", png)]))
        XCTAssertTrue(r.ok, "\(r.errors)")
        XCTAssertTrue((r.pack!.toPrefOverrides()["chin_bg"] as! String).hasPrefix("url(data:image/png;base64,"))
    }

    func testImageLimits() {
        let j = Array(pack(#""board":{"image":"images/chin.png"}"#).utf8)
        XCTAssertTrue(ThemeParser.parseBundle(zip([("theme.json", j), ("images/chin.png", png + [UInt8](repeating: 0, count: ThemeLimits.MAX_IMAGE_BYTES))])).errors.first!.contains("larger"))
        XCTAssertTrue(ThemeParser.parseBundle(zip([("theme.json", j), ("images/chin.png", png + [UInt8](repeating: 0, count: ThemeLimits.MAX_IMAGE_BYTES - png.count))])).ok)
        XCTAssertTrue(ThemeParser.parseBundle(zip([("theme.json", j), ("images/chin.png", Array("hello world, not png".utf8))])).errors.first!.contains("PNG/JPEG/WebP"))
        XCTAssertTrue(ThemeParser.parseBundle(zip([("theme.json", j)])).errors.first!.contains("not in the bundle"))
        for bad in ["http://evil/x.png", "../x.png", "/etc/passwd", "images/../x.png", "file:///x.png", "data:image/png;base64,AAAA"] {
            let e = rejected(pack(#""board":{"image":"\#(bad)"}"#))
            XCTAssertTrue(e.count == 1 && e[0].hasPrefix("board.image"), bad)
        }
    }

    func testZipHardening() {
        let j = Array(pack().utf8)
        let r = ThemeParser.parseBundle(zip([("theme.json", j), ("../../evil.sh", Array("x".utf8))]))
        XCTAssertTrue(r.ok); XCTAssertTrue(r.warnings.contains { $0.contains("ignored") })
        let many = (1...(ThemeLimits.MAX_ZIP_ENTRIES + 1)).map { ("f\($0).txt", [UInt8(1)]) } + [("theme.json", j)]
        XCTAssertTrue(ThemeParser.parseBundle(zip(many)).errors.first!.contains("too many files"))
        XCTAssertTrue(ThemeParser.parseBundle(zip([("readme.txt", [1])])).errors.first!.contains("theme.json missing"))
        let bomb = zip([("theme.json", [UInt8](repeating: 0x20, count: 5_000_000))])
        XCTAssertLessThan(bomb.count, ThemeLimits.MAX_BUNDLE_BYTES)
        XCTAssertTrue(ThemeParser.parseBundle(bomb).errors.first!.contains("larger"))
        XCTAssertTrue(ThemeParser.parseBundle([UInt8](repeating: 0, count: ThemeLimits.MAX_BUNDLE_BYTES + 1)).errors.first!.contains("larger"))
        XCTAssertFalse(ThemeParser.parseBundle(Array(zip([("theme.json", j)]).prefix(20))).ok)
    }

    func testDataOnlyAndSwatch() {
        let r = ThemePack.parse(pack(#""script":"alert(1)","palette":{"accent":"javascript:alert(1)"}"#))
        XCTAssertFalse(r.ok); XCTAssertTrue(r.errors.count == 1 && r.errors[0].hasPrefix("palette.accent"))
        _ = ok(pack()).swatchColor()
        XCTAssertEqual(0xFFFF7AB6, ok(pack(##""palette":{"accent":"#FF7AB6"}"##)).swatchColor())
    }
}

/// Port of ThemeRegistryTest.kt.
final class ThemeRegistryTests: XCTestCase {
    private var dir: URL!
    private var made: [String] = []
    override func setUp() { dir = DT.tempDir("themes"); made = [] }
    override func tearDown() {
        for m in made { _ = ThemeRegistry.unregister(m) }
        _ = ThemeRegistry.unregisterOwner("ext.one"); _ = ThemeRegistry.unregisterOwner("ext.two")
        try? FileManager.default.removeItem(at: dir)
    }
    private func json(_ id: String, _ extra: String = "") -> String {
        #"{"format":"clackpad-theme/1","id":"\#(id)","name":"N \#(id)"\#(extra.isEmpty ? "" : "," + extra)}"#
    }
    private func parsed(_ id: String, _ extra: String = "") -> ThemePack { ThemePack.parse(json(id, extra)).pack! }
    private func strMap(_ o: [String: Any]) -> [String: String] { o.compactMapValues { $0 as? String } }

    func testBuiltins() {
        XCTAssertEqual(["default", "stone", "candy", "chalk"], ThemeRegistry.all().filter { $0.source == .builtin }.map(\.pack.id))
        XCTAssertTrue(ThemeRegistry.get("default")!.overrides.isEmpty)
        XCTAssertEqual(["key_style": "stone", "colorway": "black"], strMap(ThemeRegistry.get("stone")!.overrides))
        XCTAssertEqual(["key_style": "candy", "colorway": "silver"], strMap(ThemeRegistry.get("candy")!.overrides))
        XCTAssertEqual(["key_style": "chalk"], strMap(ThemeRegistry.get("chalk")!.overrides))
        for e in ThemeRegistry.all() { if let s = e.overrides["key_style"] as? String { XCTAssertTrue(ThemeLimits.KEY_STYLES.contains(s)) } }
    }

    func testRegisterOwnership() {
        let v0 = ThemeRegistry.version
        XCTAssertTrue(ThemeRegistry.register(parsed("ext-a"), source: .extension, owner: "ext.one")); made.append("ext-a")
        XCTAssertGreaterThan(ThemeRegistry.version, v0)
        XCTAssertTrue(ThemeRegistry.register(parsed("ext-a", ##""palette":{"accent":"#FF7AB6"}"##), source: .extension, owner: "ext.one"))
        XCTAssertEqual(0xFFFF7AB6, ThemeRegistry.get("ext-a")!.pack.palette.accent)
        XCTAssertFalse(ThemeRegistry.register(parsed("ext-a"), source: .extension, owner: "ext.two"))
        XCTAssertFalse(ThemeRegistry.register(parsed("ext-a"), source: .imported))
        XCTAssertFalse(ThemeRegistry.register(parsed("stone"), source: .extension, owner: "ext.one"))
        XCTAssertFalse(ThemeRegistry.unregister("stone"))
        XCTAssertEqual(.builtin, ThemeRegistry.get("stone")!.source)
    }

    func testUnregisterOwner() {
        _ = ThemeRegistry.register(parsed("ext-b"), source: .extension, owner: "ext.one")
        _ = ThemeRegistry.register(parsed("ext-c"), source: .extension, owner: "ext.one")
        _ = ThemeRegistry.register(parsed("ext-d"), source: .extension, owner: "ext.two"); made.append("ext-d")
        XCTAssertEqual(2, ThemeRegistry.unregisterOwner("ext.one"))
        XCTAssertNil(ThemeRegistry.get("ext-b")); XCTAssertNotNil(ThemeRegistry.get("ext-d"))
    }

    func testStoreLifecycle() {
        let store = ThemeStore(dir: dir)
        let r = store.install(Array(json("mine", ##""palette":{"accent":"#36C58F"}"##).utf8))
        XCTAssertTrue(r.ok, "\(r.errors)"); made.append("mine")
        XCTAssertTrue(DT.exists(dir.appendingPathComponent("mine.cptheme")))
        XCTAssertEqual(.imported, ThemeRegistry.get("mine")!.source)
        _ = ThemeRegistry.unregister("mine")
        XCTAssertNil(ThemeRegistry.get("mine"))
        XCTAssertEqual(1, ThemeStore(dir: dir).loadAll())
        XCTAssertEqual("#36C58F", ThemeRegistry.get("mine")!.overrides["glow_color"] as? String)
        XCTAssertTrue(store.uninstall("mine"))
        XCTAssertFalse(DT.exists(dir.appendingPathComponent("mine.cptheme")))
        XCTAssertNil(ThemeRegistry.get("mine"))
    }

    func testStoreRejects() {
        let store = ThemeStore(dir: dir)
        XCTAssertFalse(store.install(Array("{nope".utf8)).ok)
        XCTAssertFalse(store.install(Array(json("stone").utf8)).ok)
        XCTAssertFalse(store.install(Array(json("x1", #""keys":{"style":"neon"}"#).utf8)).ok)
        XCTAssertFalse(store.install(Array(json("e1").utf8), source: .builtin).ok)
        XCTAssertEqual(0, DT.names(dir).count)
    }

    func testExtensionInstallsInMemory() {
        let r = ThemeStore(dir: dir).install(Array(json("ext-e").utf8), source: .extension, owner: "ext.one"); made.append("ext-e")
        XCTAssertTrue(r.ok); XCTAssertEqual(0, DT.names(dir).count)
        XCTAssertEqual("ext.one", ThemeRegistry.get("ext-e")!.owner)
    }

    func testInstalledCap() {
        let store = ThemeStore(dir: dir)
        for i in 0..<ThemeStore.MAX_INSTALLED { XCTAssertTrue(store.install(Array(json("cap\(i)").utf8)).ok); made.append("cap\(i)") }
        XCTAssertFalse(store.install(Array(json("capx").utf8)).ok)
        XCTAssertTrue(store.install(Array(json("cap0").utf8)).ok)
    }

    func testCorruptFileSkipped() {
        DT.write(dir.appendingPathComponent("junk.cptheme"), "not a theme")
        XCTAssertEqual(0, ThemeStore(dir: dir).loadAll())
    }

    func testThemeApplyAndExtensionSync() {
        let root = DT.tempDir("apply")
        let prefs = Prefs(store: InMemoryPrefStore())
        prefs.set(ThemeStore.ACTIVE_KEY, "stone")
        XCTAssertEqual("stone", ThemeApply.overrides(prefs, themesDir: dir, extensionsRoot: root)["key_style"] as? String)
        prefs.set(ThemeStore.ACTIVE_KEY, "default")
        XCTAssertTrue(ThemeApply.overrides(prefs, themesDir: dir, extensionsRoot: root).isEmpty)
        // An enabled extension's theme reaches the keyboard through the snapshot.
        ThemeSinks.current = NoOpThemeSink()
        defer { ThemeSinks.current = RegistryThemeSink(); ExtensionRegistry.resetForTest(); ExtensionThemes.resetForTest(); _ = ThemeRegistry.unregisterOwner("com.example.full") }
        let store = ExtensionStore(root: root, prefs: MemoryExtPrefs(), hostVersion: 100)
        _ = store.install(EK.readOk(EK.packageBytes()), source: .sideload, status: "sideloaded")
        store.setEnabled("com.example.full", on: true)
        ExtensionRegistry.resetForTest(); ExtensionThemes.resetForTest()
        XCTAssertNil(ThemeRegistry.get("dusk"))
        prefs.set(ThemeStore.ACTIVE_KEY, "dusk")
        XCTAssertEqual("#FFA43D", ThemeApply.overrides(prefs, themesDir: dir, extensionsRoot: root)["glow_color"] as? String)
        XCTAssertEqual("com.example.full", ThemeRegistry.get("dusk")?.owner)
    }
}

/// Port of AccentInkTest.kt.
final class AccentInkTests: XCTestCase {
    private let white: UInt32 = 0xFFFFFFFF
    private let presets: [(String, UInt32)] = [("violet", 0xFF8E7BFF), ("blue", 0xFF5AA0FF), ("green", 0xFF36C58F), ("pink", 0xFFFF7AB6), ("amber", 0xFFFFA43D)]

    func testWhiteUnder3() {
        XCTAssertEqual(["blue", "green", "pink", "amber"], presets.filter { AccentInk.contrast(white, $0.1) < 3.0 }.map(\.0))
        XCTAssertEqual(1.98, AccentInk.contrast(white, 0xFFFFA43D), accuracy: 0.01)
        XCTAssertEqual(2.66, AccentInk.contrast(white, 0xFF5AA0FF), accuracy: 0.01)
    }
    func testPresetsGetInk() {
        for (n, a) in presets { XCTAssertGreaterThanOrEqual(AccentInk.contrast(AccentInk.onAccent(a), a), 3.0, n) }
        XCTAssertEqual(white, AccentInk.onAccent(0xFF8E7BFF))
        for d: UInt32 in [0xFF4A154B, 0xFF5865F2, 0xFF000000, 0xFF1E1E2A] { XCTAssertEqual(white, AccentInk.onAccent(d)) }
        for n in ["blue", "green", "pink", "amber"] { XCTAssertEqual(AccentInk.NEAR_BLACK, AccentInk.onAccent(presets.first { $0.0 == n }!.1), n) }
        for l: UInt32 in [0xFF39FF14, 0xFFF9A825, 0xFFFFFFFF] { XCTAssertEqual(AccentInk.NEAR_BLACK, AccentInk.onAccent(l)) }
    }
    func testCubeSweep() {
        let steps: [UInt32] = [0, 32, 64, 96, 128, 160, 192, 224, 255]
        for r in steps { for g in steps { for b in steps {
            let a = 0xFF000000 | (r << 16) | (g << 8) | b
            XCTAssertGreaterThanOrEqual(AccentInk.contrast(AccentInk.onAccent(a), a), 3.0)
        } } }
    }
}

/// Port of ThemeDtcgTest.kt (reads Hyle's token files and the shipped samples from the Android tree).
final class ThemeDtcgTests: XCTestCase {
    private var tokens: String {
        var merged = DJObject()
        for f in ["color", "control", "dimension", "motion", "shadow", "typography"] {
            let o = try! DJParser.object(DT.read(DT.repoRoot.appendingPathComponent("clackpad/app/src/test/resources/hyle-tokens/\(f).json")))
            for (k, v) in o.entries { merged[k] = v }
        }
        return DJWriter.write(merged)
    }
    private func catalog(_ rel: String) -> URL { DT.repoRoot.appendingPathComponent("clackpad/extensions-catalog/themes/\(rel)") }

    func testHyleRadiant() {
        let r = ThemePack.fromDtcg(tokens, DT.read(catalog("mappings/hyle-radiant.mapping.json")))
        XCTAssertTrue(r.ok, "\(r.errors)"); XCTAssertEqual([], r.warnings)
        let p = r.pack!
        XCTAssertEqual("hyle-radiant", p.id)
        XCTAssertEqual(0xFF121212, p.palette.surface); XCTAssertEqual(0xFFECE8E4, p.palette.ink)
        XCTAssertEqual(0xFF8E7BFF, p.palette.accent); XCTAssertEqual(0xFFE5564B, p.palette.danger)
        XCTAssertEqual(0xFFC7EF9E, p.motion.tint); XCTAssertEqual("radiant", p.motion.finish); XCTAssertEqual(300, p.motion.calmMs)
        XCTAssertEqual("sans", p.type.family)
        XCTAssertEqual(ThemePack.Parametric(form: "raised", radius: 8, depth: 0.25, bevel: 0), p.keys.parametric)
        XCTAssertEqual("soft", p.resolvedKeyStyle())
        XCTAssertFalse(p.toPrefOverrides().values.contains { ($0 as? String)?.hasPrefix("rgba") == true })
    }

    func testHyleReflective() {
        let r = ThemePack.fromDtcg(tokens, DT.read(catalog("mappings/hyle-reflective.mapping.json")))
        XCTAssertTrue(r.ok, "\(r.errors)"); XCTAssertEqual([], r.warnings)
        let p = r.pack!
        XCTAssertEqual(0xFF212128, p.palette.surface); XCTAssertEqual(0xFFDDDBD6, p.palette.ink)
        XCTAssertEqual("mono", p.type.family); XCTAssertEqual("sharp", p.resolvedKeyStyle())
        let o = p.toPrefOverrides()
        XCTAssertEqual("none", o["space_anim"] as? String); XCTAssertEqual("none", o["key_light_effect"] as? String)
    }

    func testAliasesAndCycles() {
        let doc = ##"{"a":{"$value":"{b}","$type":"color"},"b":{"$value":"{a}","$type":"color"},"c":{"$value":"{d}","$type":"color"},"d":{"$value":"#102030","$type":"color"}}"##
        let r = ThemePack.fromDtcg(doc, #"{"meta":{"id":"cyc","name":"C"},"map":{"palette.accent":"c","palette.ink":"a"}}"#)
        XCTAssertTrue(r.ok); XCTAssertEqual(0xFF102030, r.pack!.palette.accent)
        XCTAssertEqual(1, r.warnings.filter { $0.contains("could not be converted") }.count)
    }

    func testMissingTokensAndBadPacks() {
        let r = ThemePack.fromDtcg(tokens, #"{"meta":{"id":"gap","name":"G"},"map":{"palette.accent":"color.nope"}}"#)
        XCTAssertTrue(r.ok); XCTAssertTrue(r.warnings.count == 1 && r.warnings[0].contains("not found"))
        let b = ThemePack.fromDtcg(tokens, #"{"meta":{"id":"big","name":"B"},"map":{"keys.style.radius":"radius.full"}}"#)
        XCTAssertFalse(b.ok); XCTAssertTrue(b.errors.count == 1 && b.errors[0].hasPrefix("keys.style.radius"))
        XCTAssertFalse(ThemePack.fromDtcg("nope", "{}").ok); XCTAssertFalse(ThemePack.fromDtcg("{}", "nope").ok)
    }

    func testShippedSamplesMatch() throws {
        for n in ["radiant", "reflective"] {
            let shipped = ThemeParser.parseBundle([UInt8](try Data(contentsOf: catalog("hyle-\(n).cptheme"))))
            XCTAssertTrue(shipped.ok, "\(n): \(shipped.errors)")
            XCTAssertEqual(shipped.pack, ThemePack.fromDtcg(tokens, DT.read(catalog("mappings/hyle-\(n).mapping.json"))).pack, n)
        }
    }
}
