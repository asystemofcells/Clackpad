import Foundation

/// The layers keymap (`keymap_v1` pref, schema `clackpad-keymap/1`). Port of KeymapModel.kt:
/// strict parse with repairs, canonical re-serialisation and layer resolution.
public enum KeymapModel {
    public static let schema = "clackpad-keymap/1"
    public static let prefKey = "keymap_v1"
    public static let prefOn = "keymap_on"
    public static let maxLayers = 8
    public static let maxRows = 8
    public static let maxCols = 12
    public static let maxChars = 32768
    public static let maxName = 40
    public static let maxUnknownCell = 64
    public static let maxExtras = 16
    public static let maxExtraChars = 4096
    static let maxExtraDepth = 6
    public static let maxLayerName = 24
    static let maxDepth = 64

    public static let tokens = ["space", "bksp", "enter", "shift", "tools", "sym", "ctrl", "alt"]
    public static let puncTokenOrder = ["comma", "period", "question", "exclaim", "apostrophe", "colon", "semicolon", "hyphen", "at", "hash"]
    public static let puncTokens: [String: String] = [
        "comma": ",", "period": ".", "question": "?", "exclaim": "!", "apostrophe": "'",
        "colon": ":", "semicolon": ";", "hyphen": "-", "at": "@", "hash": "#",
    ]
    public static let layerOps = ["mo", "tg", "to", "osl"]

    public enum Action: Equatable, Sendable {
        case blank, none, trans
        case letter(Character)
        case literal(String)
        case token(String)
        case switchLayer(op: String, id: String)
        case unknown(String)
    }

    public struct LayerDef: Equatable, Sendable {
        public var id: String
        public var name: String
        public var rows: [[Action]]?
        public var extras: [(String, JSON)]
        public static func == (a: LayerDef, b: LayerDef) -> Bool {
            a.id == b.id && a.name == b.name && a.rows == b.rows && a.extras.map { $0.0 } == b.extras.map { $0.0 }
        }
    }
    public struct Keymap: Equatable, Sendable {
        public var name: String
        public var layers: [LayerDef]
        public var extras: [(String, JSON)]
        public static func == (a: Keymap, b: Keymap) -> Bool { a.name == b.name && a.layers == b.layers }
    }
    public struct Result {
        public let ok: Bool
        public let error: String?
        public let keymap: Keymap?
        public let repairs: Int
        public let unknown: Int
        public let dropped: Int
        public let canonical: String?
    }
    static func fail(_ code: String) -> Result { Result(ok: false, error: code, keymap: nil, repairs: 0, unknown: 0, dropped: 0, canonical: nil) }

    public static func isBadCodePoint(_ cp: UInt32) -> Bool {
        cp <= 0x20 || (0x7F...0xA0).contains(cp) || cp == 0xAD || (0x2000...0x200F).contains(cp) || cp == 0x2028 ||
            cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000 || cp == 0xFEFF || cp == 0xFFFF || (0xD800...0xDFFF).contains(cp)
    }

    static func matchLayerId(_ s: String) -> Bool {
        let u = Array(s.unicodeScalars)
        guard (1...16).contains(u.count), ("a"..."z").contains(Character(u[0])) else { return false }
        return u.dropFirst().allSatisfy { c in ("a"..."z").contains(Character(c)) || ("0"..."9").contains(Character(c)) || c == "_" || c == "-" }
    }

    public static func parseCell(_ s: String) -> Action? {
        if s.isEmpty { return .blank }
        if s == "none" { return Action.none }
        if s == "trans" { return .trans }
        if tokens.contains(s) || puncTokens[s] != nil { return .token(s) }
        if let colon = s.firstIndex(of: ":") {
            let op = String(s[..<colon]), rest = String(s[s.index(after: colon)...])
            if layerOps.contains(op) && matchLayerId(rest) { return .switchLayer(op: op, id: rest) }
            let opOk = (2...6).contains(op.count) && op.unicodeScalars.allSatisfy { ("a"..."z").contains(Character($0)) }
            if opOk && !rest.isEmpty {
                if layerOps.contains(op) { return nil }
                if s.utf16.count > maxUnknownCell || s.unicodeScalars.contains(where: { isBadCodePoint($0.value) }) { return nil }
                return .unknown(s)
            }
        }
        let scalars = Array(s.unicodeScalars)
        if scalars.count == 1 {
            let cp = scalars[0].value
            if isBadCodePoint(cp) { return nil }
            if (65...90).contains(cp) { return .letter(Character(scalars[0])) }
            return .literal(s)
        }
        return nil
    }

    public static func cellString(_ a: Action) -> String {
        switch a {
        case .blank: return ""
        case .none: return "none"
        case .trans: return "trans"
        case .letter(let c): return String(c)
        case .literal(let t): return t
        case .token(let n): return n
        case .switchLayer(let op, let id): return "\(op):\(id)"
        case .unknown(let t): return t
        }
    }

    public static func parse(_ raw: String) -> Result {
        if raw.utf16.count > maxChars { return fail("too_large") }
        guard let v = try? JSON.parse(raw) else { return fail("not_json") }
        guard case .object(let root) = v else { return fail("not_json") }
        return check(root)
    }

    private static func value(_ o: [(String, JSON)], _ k: String) -> JSON? { o.first { $0.0 == k }?.1 }

    private static func check(_ root: [(String, JSON)]) -> Result {
        guard case .string(schema)? = value(root, "schema") else { return fail("schema") }
        var name = ""
        if let nv = value(root, "name") {
            if case .null = nv { name = "" } else if case .string(let s) = nv { name = s } else { return fail("name") }
        }
        if name.utf16.count > maxName { return fail("name") }
        guard case .array(let layersV)? = value(root, "layers") else { return fail("layers_count") }
        if layersV.count < 1 || layersV.count > maxLayers { return fail("layers_count") }
        var dropped = 0
        let topExtras = collectExtras(root, ["schema", "name", "layers"]) { dropped += 1 }
        struct Draft { let id: String; let name: String; let rows: [[JSON]]?; let extras: [(String, JSON)] }
        var drafts: [Draft] = []
        var ids = Set<String>()
        for (i, lv) in layersV.enumerated() {
            guard case .object(let l) = lv else { return fail("layer_shape") }
            guard case .string(let id)? = value(l, "id"), matchLayerId(id) else { return fail("layer_id") }
            if !ids.insert(id).inserted { return fail("layer_dup") }
            var lname = ""
            if let ln = value(l, "name") {
                if case .null = ln { lname = "" } else if case .string(let s) = ln { lname = s } else { return fail("layer_name") }
            }
            if lname.utf16.count > maxLayerName { return fail("layer_name") }
            let rowsV = value(l, "rows")
            if rowsV == nil || rowsV == .null {
                if i != 0 { return fail("rows_required") }
                drafts.append(Draft(id: id, name: lname, rows: nil, extras: collectExtras(l, ["id", "name", "rows"]) { dropped += 1 }))
            } else {
                guard case .array(let rl)? = rowsV, (1...maxRows).contains(rl.count) else { return fail("rows_shape") }
                var rows: [[JSON]] = []
                for r in rl {
                    guard case .array(let rr) = r, (1...maxCols).contains(rr.count) else { return fail("rows_shape") }
                    rows.append(rr)
                }
                drafts.append(Draft(id: id, name: lname, rows: rows, extras: collectExtras(l, ["id", "name", "rows"]) { dropped += 1 }))
            }
        }
        var repairs = 0, unknown = 0
        var layers: [LayerDef] = []
        for d in drafts {
            let rows: [[Action]]? = d.rows?.map { row in
                row.map { cell -> Action in
                    var a: Action?
                    if case .string(let s) = cell { a = parseCell(s) }
                    var bad = a == nil
                    if case .switchLayer(let op, let id)? = a, !ids.contains(id) || (id == d.id && op != "tg") { bad = true }
                    if bad { repairs += 1; return .blank }
                    if case .unknown = a! { unknown += 1 }
                    return a!
                }
            }
            layers.append(LayerDef(id: d.id, name: d.name, rows: rows, extras: d.extras))
        }
        if let homeRows = layers[0].rows {
            var seen = Set<Character>()
            for row in homeRows { for a in row { if case .letter(let c) = a, !seen.insert(c).inserted { return fail("base_letters_dup") } } }
            if seen.count != 26 { return fail("base_letters_missing") }
        }
        var sticky = Set<String>()
        for l in layers { l.rows?.forEach { $0.forEach { a in if case .switchLayer(let op, let id) = a, op == "to" || op == "tg" { sticky.insert(id) } } } }
        for (i, l) in layers.enumerated() where i != 0 && sticky.contains(l.id) {
            let exit = (l.rows ?? []).contains { row in row.contains { a in
                if case .switchLayer(let op, let id) = a { return op == "to" || (op == "tg" && id == l.id) }
                return false
            } }
            if !exit { return fail("no_exit") }
        }
        let km = Keymap(name: name, layers: layers, extras: topExtras)
        return Result(ok: true, error: nil, keymap: km, repairs: repairs, unknown: unknown, dropped: dropped, canonical: toJson(km))
    }

    private static func isExtraKey(_ k: String) -> Bool {
        let u = Array(k.unicodeScalars)
        guard (1...32).contains(u.count) else { return false }
        func alpha(_ c: Unicode.Scalar) -> Bool { ("a"..."z").contains(Character(c)) || ("A"..."Z").contains(Character(c)) || c == "_" }
        guard alpha(u[0]) else { return false }
        return u.dropFirst().allSatisfy { alpha($0) || ("0"..."9").contains(Character($0)) || $0 == "-" }
    }

    private static func collectExtras(_ obj: [(String, JSON)], _ known: Set<String>, _ onDrop: () -> Void) -> [(String, JSON)] {
        var out: [(String, JSON)] = []
        for (k, v) in obj where !known.contains(k) {
            if !isExtraKey(k) || k == "__proto__" || out.count >= maxExtras || !extraOk(v, 0) || v.serialized().utf16.count > maxExtraChars {
                onDrop(); continue
            }
            out.append((k, v))
        }
        return out
    }

    private static func extraOk(_ v: JSON, _ depth: Int) -> Bool {
        if depth > maxExtraDepth { return false }
        switch v {
        case .null, .bool, .string: return true
        case .number(let d): return d == d.rounded() && abs(d) < 1e15
        case .array(let a): return a.allSatisfy { extraOk($0, depth + 1) }
        case .object(let o):
            return o.allSatisfy { (k, x) in !(k.allSatisfy { $0.isASCII && $0.isNumber } && !k.isEmpty) && k != "__proto__" && extraOk(x, depth + 1) }
        }
    }

    public static func toJson(_ km: Keymap) -> String {
        let layers: [JSON] = km.layers.map { l in
            var m: [(String, JSON)] = [("id", .string(l.id))]
            if !l.name.isEmpty { m.append(("name", .string(l.name))) }
            if let rows = l.rows {
                m.append(("rows", .array(rows.map { .array($0.map { .string(cellString($0)) }) })))
            } else {
                m.append(("rows", .null))
            }
            m.append(contentsOf: l.extras)
            return .object(m)
        }
        var root: [(String, JSON)] = [("schema", .string(schema))]
        if !km.name.isEmpty { root.append(("name", .string(km.name))) }
        root.append(("layers", .array(layers)))
        root.append(contentsOf: km.extras)
        return JSON.object(root).serialized()
    }

    public static func indexOf(_ km: Keymap, _ id: String) -> Int { km.layers.firstIndex { $0.id == id } ?? -1 }

    public static func resolve(_ km: Keymap, _ layerIndex: Int, _ row: Int, _ col: Int) -> Action {
        guard layerIndex >= 0, layerIndex < km.layers.count else { return .blank }
        guard let rows = km.layers[layerIndex].rows, row >= 0, row < rows.count, col >= 0, col < rows[row].count else { return .blank }
        let a = rows[row][col]
        if a != .trans { return a }
        if layerIndex == 0 { return .blank }
        guard let home = km.layers[0].rows, row < home.count, col < home[row].count else { return .blank }
        let h = home[row][col]
        return h == .trans ? .blank : h
    }

    /// Order-preserving minimal JSON (Kotlin `KeymapModel.MiniJson`).
    public indirect enum JSON: Equatable, Sendable {
        case null
        case bool(Bool)
        case number(Double)
        case string(String)
        case array([JSON])
        case object([(String, JSON)])

        public static func == (a: JSON, b: JSON) -> Bool {
            switch (a, b) {
            case (.null, .null): return true
            case (.bool(let x), .bool(let y)): return x == y
            case (.number(let x), .number(let y)): return x == y
            case (.string(let x), .string(let y)): return x == y
            case (.array(let x), .array(let y)): return x == y
            case (.object(let x), .object(let y)): return x.count == y.count && zip(x, y).allSatisfy { $0.0 == $1.0 && $0.1 == $1.1 }
            default: return false
            }
        }

        public struct Bad: Error {}

        public static func parse(_ s: String) throws -> JSON {
            var r = Reader(Array(s.utf16))
            r.ws()
            let v = try r.value(0)
            r.ws()
            if r.i != r.s.count { throw Bad() }
            return v
        }

        struct Reader {
            let s: [UInt16]
            var i = 0
            init(_ s: [UInt16]) { self.s = s }
            mutating func ws() { while i < s.count && (s[i] == 32 || s[i] == 9 || s[i] == 10 || s[i] == 13) { i += 1 } }
            func peek() throws -> UInt16 { if i < s.count { return s[i] }; throw Bad() }
            mutating func expect(_ c: UInt16) throws { if try peek() != c { throw Bad() }; i += 1 }
            mutating func value(_ depth: Int) throws -> JSON {
                if depth > KeymapModel.maxDepth { throw Bad() }
                switch try peek() {
                case 123: return try obj(depth)
                case 91: return try arr(depth)
                case 34: return .string(try str())
                case 116: try lit("true"); return .bool(true)
                case 102: try lit("false"); return .bool(false)
                case 110: try lit("null"); return .null
                default: return try num()
                }
            }
            mutating func lit(_ w: String) throws {
                let u = Array(w.utf16)
                if i + u.count > s.count || Array(s[i..<(i + u.count)]) != u { throw Bad() }
                i += u.count
            }
            func isDigit(_ c: UInt16) -> Bool { c >= 48 && c <= 57 }
            mutating func num() throws -> JSON {
                let st = i
                if i < s.count && s[i] == 45 { i += 1 }
                if i >= s.count { throw Bad() }
                if s[i] == 48 { i += 1 } else if s[i] >= 49 && s[i] <= 57 { while i < s.count && isDigit(s[i]) { i += 1 } } else { throw Bad() }
                if i < s.count && s[i] == 46 {
                    i += 1; let d = i
                    while i < s.count && isDigit(s[i]) { i += 1 }
                    if i == d { throw Bad() }
                }
                if i < s.count && (s[i] == 101 || s[i] == 69) {
                    i += 1
                    if i < s.count && (s[i] == 43 || s[i] == 45) { i += 1 }
                    let d = i
                    while i < s.count && isDigit(s[i]) { i += 1 }
                    if i == d { throw Bad() }
                }
                guard let str = String(utf16CodeUnits: Array(s[st..<i]), count: i - st) as String?, let d = Double(str) else { throw Bad() }
                return .number(d)
            }
            /// Swift strings cannot hold a lone surrogate (Kotlin's can), so one is
            /// replaced with U+FFFF, which `isBadCodePoint` rejects like the surrogate.
            static func markLoneSurrogates(_ u: [UInt16]) -> [UInt16] {
                var out = u
                var k = 0
                while k < out.count {
                    let c = out[k]
                    if c >= 0xD800 && c <= 0xDBFF, k + 1 < out.count, out[k + 1] >= 0xDC00 && out[k + 1] <= 0xDFFF { k += 2; continue }
                    if c >= 0xD800 && c <= 0xDFFF { out[k] = 0xFFFF }
                    k += 1
                }
                return out
            }
            mutating func str() throws -> String {
                try expect(34)
                var out: [UInt16] = []
                while true {
                    if i >= s.count { throw Bad() }
                    let c = s[i]; i += 1
                    if c == 34 { return String(decoding: Reader.markLoneSurrogates(out), as: UTF16.self) }
                    if c < 32 { throw Bad() }
                    if c == 92 {
                        if i >= s.count { throw Bad() }
                        let e = s[i]; i += 1
                        switch e {
                        case 34, 92, 47: out.append(e)
                        case 98: out.append(8)
                        case 102: out.append(12)
                        case 110: out.append(10)
                        case 114: out.append(13)
                        case 116: out.append(9)
                        case 117:
                            if i + 4 > s.count { throw Bad() }
                            guard let h = UInt16(String(decoding: s[i..<(i + 4)], as: UTF16.self), radix: 16) else { throw Bad() }
                            out.append(h); i += 4
                        default: throw Bad()
                        }
                    } else { out.append(c) }
                }
            }
            mutating func arr(_ depth: Int) throws -> JSON {
                try expect(91)
                var out: [JSON] = []
                ws()
                if try peek() == 93 { i += 1; return .array(out) }
                while true {
                    ws(); out.append(try value(depth + 1)); ws()
                    if try peek() == 44 { i += 1; continue }
                    try expect(93); return .array(out)
                }
            }
            mutating func obj(_ depth: Int) throws -> JSON {
                try expect(123)
                var out: [(String, JSON)] = []
                ws()
                if try peek() == 125 { i += 1; return .object(out) }
                while true {
                    ws(); let k = try str(); ws(); try expect(58); ws()
                    let v = try value(depth + 1)
                    if let idx = out.firstIndex(where: { $0.0 == k }) { out[idx].1 = v } else { out.append((k, v)) }
                    ws()
                    if try peek() == 44 { i += 1; continue }
                    try expect(125); return .object(out)
                }
            }
        }

        public func serialized() -> String {
            var sb = ""
            write(&sb)
            return sb
        }
        func write(_ sb: inout String) {
            switch self {
            case .null: sb += "null"
            case .bool(let b): sb += b ? "true" : "false"
            case .number(let d):
                if d == d.rounded() && abs(d) < 1e15 { sb += String(Int64(d)) } else { sb += String(d) }
            case .string(let s): JSON.quote(&sb, s)
            case .array(let a):
                sb += "["
                for (i, x) in a.enumerated() { if i > 0 { sb += "," }; x.write(&sb) }
                sb += "]"
            case .object(let o):
                sb += "{"
                for (i, kv) in o.enumerated() { if i > 0 { sb += "," }; JSON.quote(&sb, kv.0); sb += ":"; kv.1.write(&sb) }
                sb += "}"
            }
        }
        static func quote(_ sb: inout String, _ s: String) {
            sb += "\""
            for u in s.unicodeScalars {
                switch u {
                case "\"": sb += "\\\""
                case "\\": sb += "\\\\"
                case "\u{08}": sb += "\\b"
                case "\u{0C}": sb += "\\f"
                case "\n": sb += "\\n"
                case "\r": sb += "\\r"
                case "\t": sb += "\\t"
                default:
                    if u.value < 0x20 { sb += String(format: "\\u%04x", u.value) } else { sb.unicodeScalars.append(u) }
                }
            }
            sb += "\""
        }
    }
}
