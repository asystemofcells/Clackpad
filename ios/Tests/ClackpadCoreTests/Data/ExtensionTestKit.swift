import Foundation
import XCTest
@testable import ClackpadCore

/// Port of ExtTestKit.kt: a rich valid manifest, zips (well formed and hostile), a fake action environment.
enum EK {
    static var PNG: [UInt8] {
        let f = DT.repoRoot.appendingPathComponent("clackpad/extensions-sdk/templates/hello/icon.png")
        if let d = try? Data(contentsOf: f) { return [UInt8](d) }
        return [0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 0]
    }

    static let fullText = """
    {
      "schema":"clackpad-extension/1","id":"com.example.full","name":"Full","version":"1.2.3-beta.1","author":"Ann",
      "homepage":"https://example.com","license":"MIT","description":"Everything at once","minClackpad":10,"icon":"icon.png",
      "permissions":["typed:read","clipboard","notes:write","folder:write","uri:obsidian","uri:https","net:api.example.com","suggestions:surface"],
      "config":[
        {"key":"vault","type":"text","label":"Vault","default":"Main","maxLength":40},
        {"key":"dir","type":"folder","label":"Vault folder"},
        {"key":"on","type":"toggle","label":"On","default":true},
        {"key":"mode","type":"choice","label":"Mode","default":"a","options":[{"value":"a","label":"A"},{"value":"b","label":"B"}]},
        {"key":"size","type":"number","label":"Size","default":3,"min":1,"max":5},
        {"key":"tint","type":"color","label":"Tint","default":"#336699"}
      ],
      "contributes":{
        "theme":[{"file":"themes/dusk.json"}],
        "settingsPage":{"title":"More","fields":[{"key":"extra","type":"text","label":"Extra"}]},
        "action":[
          {"id":"ins","type":"insertText","label":"Insert","template":"[{{typed}}] {{config.vault}} {{date}}","quick":true},
          {"id":"obs","type":"openUri","label":"Obsidian","uriTemplate":"obsidian://new?vault={{config.vault}}&name={{title}}&content={{typed}}"},
          {"id":"save","type":"saveToFolder","folder":"dir","fileName":"{{title}}.md","template":"{{typed}}\\n","mode":"append"},
          {"id":"shr","type":"share","template":"{{selection}}","subject":"From {{config.vault}}"},
          {"id":"cpy","type":"copyToClipboard","template":"{{clipboard}} {{param.x}}"},
          {"id":"pg","type":"launchExtensionPage","page":"pages/a.html"}
        ],
        "toolsTab":[{"id":"t","title":"Full","icon":"F","ui":[
          {"type":"text","text":"Hi","style":"title"},
          {"type":"button","label":"Go","action":"ins","primary":true},
          {"type":"row","children":[{"type":"button","label":"A","action":"obs"},{"type":"button","label":"B","action":"save"}]},
          {"type":"list","items":[{"label":"One","action":"shr"},{"label":"Two","action":"cpy","params":{"x":"2"}}]},
          {"type":"field","config":"vault","label":"Vault"},
          {"type":"divider"}
        ]}],
        "suggestionSurface":[{"surface":"frets","fontSize":12,"colorRole":"accent","maxCandidates":3,"placement":[0,1],"gesture":"both","showOnLandscape":false,"acceptSource":"host"}]
      },
      "i18n":{"es":{"name":"Completa","description":"Todo a la vez"}}
    }
    """
    static func full() -> DJObject { obj(fullText) }

    static func minimal(id: String = "com.example.min", version: String = "1.0.0", perms: [String] = []) -> DJObject {
        obj("""
        {"schema":"clackpad-extension/1","id":"\(id)","name":"Min","version":"\(version)","author":"A","description":"d","minClackpad":1,
        "permissions":\(DJWriter.write(.array(perms.map { .string($0) }))),
        "contributes":{"action":[{"id":"hi","type":"insertText","template":"hi"}],"toolsTab":[{"id":"t","title":"Min","icon":"M","ui":[{"type":"button","label":"Hi","action":"hi"}]}]}}
        """)
    }

    static func obj(_ s: String) -> DJObject { try! DJParser.object(s) }
    static func json(_ s: String) -> DJValue { try! DJParser.parse(s) }
    static func strs(_ a: [String]) -> DJValue { .array(a.map { .string($0) }) }
    static func parse(_ o: DJObject, host: Int = 100) -> ManifestResult { ExtensionManifestParser.parse(DJWriter.write(o), hostVersion: host) }

    /// Sets (nil removes) the value at a path of object keys (String) and array indexes (Int; -1 appends).
    static func set(_ o: inout DJObject, _ path: [Any], _ v: DJValue?) {
        o = setIn(.object(o), path[...], v).objectValue!
    }
    private static func setIn(_ cur: DJValue, _ p: ArraySlice<Any>, _ v: DJValue?) -> DJValue {
        let head = p.first!
        let rest = p.dropFirst()
        if let k = head as? String {
            var o = cur.objectValue!
            o[k] = rest.isEmpty ? v : setIn(o[k]!, rest, v)
            return .object(o)
        }
        let i = head as! Int
        var a = cur.arrayValue!
        if rest.isEmpty {
            if i == -1 { a.append(v!) } else if let v { a[i] = v } else { a.remove(at: i) }
        } else { a[i] = setIn(a[i], rest, v) }
        return .array(a)
    }

    /// A zip writer for tests (stored or fixed-Huffman deflate, lying sizes, unix modes). Port of `rawZip`.
    struct RawEntry {
        let name: String, data: [UInt8], declaredSize: Int?, unixMode: UInt32, deflate: Bool
        init(_ name: String, _ data: [UInt8], declaredSize: Int? = nil, unixMode: UInt32 = 0x81A4, deflate: Bool = false) {
            self.name = name; self.data = data; self.declaredSize = declaredSize; self.unixMode = unixMode; self.deflate = deflate
        }
    }

    static func rawZip(_ entries: [RawEntry]) -> [UInt8] {
        var out = [UInt8](), cd = [UInt8]()
        func le16(_ a: inout [UInt8], _ v: Int) { a.append(UInt8(v & 0xFF)); a.append(UInt8((v >> 8) & 0xFF)) }
        func le32(_ a: inout [UInt8], _ v: UInt32) { le16(&a, Int(v & 0xFFFF)); le16(&a, Int(v >> 16)) }
        for e in entries {
            let crc = DataCRC32.checksum(e.data)
            let stored = e.deflate ? deflateFixed(e.data) : e.data
            let name = Array(e.name.utf8)
            let offset = UInt32(out.count)
            let declared = UInt32(e.declaredSize ?? e.data.count)
            le32(&out, 0x04034b50); le16(&out, 20); le16(&out, 0x0800); le16(&out, e.deflate ? 8 : 0); le16(&out, 0); le16(&out, 0x21)
            le32(&out, crc); le32(&out, UInt32(stored.count)); le32(&out, declared); le16(&out, name.count); le16(&out, 0)
            out += name; out += stored
            le32(&cd, 0x02014b50); le16(&cd, (3 << 8) | 20); le16(&cd, 20); le16(&cd, 0x0800); le16(&cd, e.deflate ? 8 : 0); le16(&cd, 0); le16(&cd, 0x21)
            le32(&cd, crc); le32(&cd, UInt32(stored.count)); le32(&cd, declared); le16(&cd, name.count); le16(&cd, 0); le16(&cd, 0); le16(&cd, 0); le16(&cd, 0)
            le32(&cd, e.unixMode << 16); le32(&cd, offset); cd += name
        }
        let cdOff = UInt32(out.count)
        out += cd
        le32(&out, 0x06054b50); le16(&out, 0); le16(&out, 0); le16(&out, entries.count); le16(&out, entries.count); le32(&out, UInt32(cd.count)); le32(&out, cdOff); le16(&out, 0)
        return out
    }

    /// Kotlin `ZipOutputStream` stand-in: every entry deflated (runs compress, so zeros make a small bomb).
    static func zip(_ entries: [(String, [UInt8])]) -> [UInt8] { rawZip(entries.map { RawEntry($0.0, $0.1, deflate: true) }) }

    /// Minimal deflate: one fixed-Huffman block, literals plus length-258/distance-1 matches for runs.
    static func deflateFixed(_ d: [UInt8]) -> [UInt8] {
        var out = [UInt8](), acc: UInt32 = 0, n: UInt32 = 0
        func bits(_ v: UInt32, _ c: UInt32) { acc |= v << n; n += c; while n >= 8 { out.append(UInt8(acc & 0xFF)); acc >>= 8; n -= 8 } }
        func huff(_ code: UInt32, _ len: UInt32) { var r: UInt32 = 0; for i in 0..<len { r |= ((code >> i) & 1) << (len - 1 - i) }; bits(r, len) }
        func lit(_ v: Int) {
            switch v {
            case 0...143: huff(UInt32(0x30 + v), 8)
            case 144...255: huff(UInt32(0x190 + v - 144), 9)
            case 256...279: huff(UInt32(v - 256), 7)
            default: huff(UInt32(0xC0 + v - 280), 8)
            }
        }
        bits(1, 1); bits(1, 2)
        var i = 0
        while i < d.count {
            if i > 0 && i + 258 <= d.count && d[i - 1] == d[i] {
                var same = true
                for j in i..<(i + 258) where d[j] != d[i - 1] { same = false; break }
                if same { lit(285); huff(0, 5); i += 258; continue }
            }
            lit(Int(d[i])); i += 1
        }
        lit(256)
        if n > 0 { out.append(UInt8(acc & 0xFF)) }
        return out
    }

    static func packageBytes(_ manifest: DJObject = full(), extra: [(String, [UInt8])] = []) -> [UInt8] {
        var files: [(String, [UInt8])] = [("extension.json", Array(DJWriter.write(manifest).utf8))]
        if let ic = manifest.string("icon") { files.append((ic, PNG)) }
        files.append(("themes/dusk.json", Array(##"{"format":"clackpad-theme/1","id":"dusk","name":"Dusk","palette":{"accent":"#FFA43D"}}"##.utf8)))
        files.append(("pages/a.html", Array("<!doctype html><html><head></head><body>a</body></html>".utf8)))
        for (k, v) in extra { if let i = files.firstIndex(where: { $0.0 == k }) { files[i].1 = v } else { files.append((k, v)) } }
        return zip(files)
    }

    static func readOk(_ bytes: [UInt8], host: Int = 100, file: StaticString = #filePath, line: UInt = #line) -> ExtensionPackage {
        switch ExtensionPackageReader.read(bytes, hostVersion: host) {
        case .ok(let p): return p
        case .rejected(let i): XCTFail("expected Ok: \(i)", file: file, line: line); fatalError()
        }
    }

    final class FakeEnv: ExtActionEnv {
        var clip: String? = "clip-text"
        var now: Int64 = 1_767_225_600_000   // 2026-01-01 00:00:00 UTC
        var inserted: [String] = [], uris: [String] = [], copied: [String] = []
        var shared: [(String, String)] = [], pages: [(String, String)] = [], settingsOpened: [String] = []
        struct Save { let folder: String, name: String, content: String, append: Bool }
        var saves: [Save] = []
        var ok = true
        func clipboardText() -> String? { clip }
        func insertText(_ text: String) -> Bool { inserted.append(text); return ok }
        func openUri(_ uri: String) -> Bool { uris.append(uri); return ok }
        func saveToFolder(_ folderValue: String, fileName: String, content: String, append: Bool) -> Bool {
            saves.append(Save(folder: folderValue, name: fileName, content: content, append: append)); return ok
        }
        func share(_ text: String, subject: String) -> Bool { shared.append((text, subject)); return ok }
        func copy(_ text: String) -> Bool { copied.append(text); return ok }
        func launchPage(extId: String, page: String) -> Bool { pages.append((extId, page)); return ok }
        func openSettings(extId: String) -> Bool { settingsOpened.append(extId); return ok }
        func nowMillis() -> Int64 { now }
        var timeZone: TimeZone { TimeZone(identifier: "UTC")! }
    }

    static func live(_ manifest: DJObject = full(), config: [String: String] = [:]) -> ExtensionRegistry.Live {
        guard let m = parse(manifest).manifest else { fatalError("bad fixture: \(parse(manifest).issues)") }
        var cfg: [String: String] = [:]
        for f in m.config { if let d = f.defaultValue { cfg[f.key] = d } }
        cfg.merge(config) { $1 }
        return ExtensionRegistry.Live(extId: m.id, status: "fan-made", manifest: m, config: cfg, themes: [])
    }

    static func withPermissions(_ m: ExtensionManifest, _ p: [String]) -> ExtensionManifest {
        ExtensionManifest(id: m.id, name: m.name, version: m.version, author: m.author, homepage: m.homepage, license: m.license,
                          description: m.description, minClackpad: m.minClackpad, icon: m.icon, permissions: p, config: m.config, i18n: m.i18n,
                          themes: m.themes, toolsTabs: m.toolsTabs, actions: m.actions, suggestionSurfaces: m.suggestionSurfaces)
    }
}
