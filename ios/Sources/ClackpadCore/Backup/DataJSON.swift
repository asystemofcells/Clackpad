import Foundation

/// Ordered JSON value used by the data layer (notes canvas, analytics export, extensions,
/// themes, settings backup). Port of the parts of `org.json` the Kotlin sources rely on:
/// key order is kept, integers and doubles are distinct, and the `opt*` accessors coerce
/// the same way `JSONObject.optString/optInt/optBoolean/optDouble` do.
/// Kotlin source: org.json (Android framework), used throughout.
public indirect enum DJValue: Equatable {
    case null
    case bool(Bool)
    case int(Int64)
    case double(Double)
    case string(String)
    case array([DJValue])
    case object(DJObject)

    public var objectValue: DJObject? { if case .object(let o) = self { return o }; return nil }
    public var arrayValue: [DJValue]? { if case .array(let a) = self { return a }; return nil }
    public var stringValue: String? { if case .string(let s) = self { return s }; return nil }
    public var boolValue: Bool? { if case .bool(let b) = self { return b }; return nil }
    public var isNull: Bool { if case .null = self { return true }; return false }
    public var isNumber: Bool {
        switch self { case .int, .double: return true; default: return false }
    }
    /// Number as Double (ints widened).
    public var doubleValue: Double? {
        switch self {
        case .int(let i): return Double(i)
        case .double(let d): return d
        default: return nil
        }
    }
    /// Number as Int64 (doubles truncated like `Number.longValue()`).
    public var int64Value: Int64? {
        switch self {
        case .int(let i): return i
        case .double(let d):
            guard d.isFinite else { return nil }
            if d >= 9.2e18 { return Int64.max }
            if d <= -9.2e18 { return Int64.min }
            return Int64(d)
        default: return nil
        }
    }

    /// `Object.toString()` as org.json would print a value inside `optString`.
    public var coercedString: String {
        switch self {
        case .null: return "null"
        case .bool(let b): return b ? "true" : "false"
        case .int(let i): return String(i)
        case .double(let d): return DJWriter.number(d)
        case .string(let s): return s
        case .array, .object: return DJWriter.write(self)
        }
    }
}

/// Ordered JSON object (insertion order preserved; a repeated `put` keeps the first slot).
public struct DJObject: Equatable {
    public private(set) var keys: [String] = []
    private var map: [String: DJValue] = [:]

    public init() {}
    public init(_ pairs: [(String, DJValue)]) { for (k, v) in pairs { self[k] = v } }

    public var count: Int { keys.count }
    public var isEmpty: Bool { keys.isEmpty }
    public func has(_ key: String) -> Bool { map[key] != nil }
    public var entries: [(String, DJValue)] { keys.map { ($0, map[$0]!) } }

    public subscript(key: String) -> DJValue? {
        get { map[key] }
        set {
            if let v = newValue {
                if map[key] == nil { keys.append(key) }
                map[key] = v
            } else if map.removeValue(forKey: key) != nil {
                keys.removeAll { $0 == key }
            }
        }
    }

    public mutating func put(_ key: String, _ v: String) { self[key] = .string(v) }
    public mutating func put(_ key: String, _ v: Int) { self[key] = .int(Int64(v)) }
    public mutating func put(_ key: String, _ v: Int64) { self[key] = .int(v) }
    public mutating func put(_ key: String, _ v: Double) { self[key] = .double(v) }
    public mutating func put(_ key: String, _ v: Bool) { self[key] = .bool(v) }
    public mutating func put(_ key: String, _ v: DJObject) { self[key] = .object(v) }
    public mutating func put(_ key: String, _ v: [DJValue]) { self[key] = .array(v) }

    // MARK: org.json opt* semantics

    public func optString(_ key: String, _ def: String = "") -> String {
        guard let v = map[key], !v.isNull else { return def }
        return v.coercedString
    }
    /// The value only when it is a JSON string (stricter than optString).
    public func string(_ key: String) -> String? { map[key]?.stringValue }
    public func optObject(_ key: String) -> DJObject? { map[key]?.objectValue }
    public func optArray(_ key: String) -> [DJValue]? { map[key]?.arrayValue }

    public func optBoolean(_ key: String, _ def: Bool = false) -> Bool {
        switch map[key] {
        case .bool(let b): return b
        case .string(let s):
            if s.lowercased() == "true" { return true }
            if s.lowercased() == "false" { return false }
            return def
        default: return def
        }
    }
    public func optDouble(_ key: String, _ def: Double = .nan) -> Double {
        switch map[key] {
        case .int(let i): return Double(i)
        case .double(let d): return d
        case .string(let s): return Double(s.trimmingCharacters(in: .whitespaces)) ?? def
        default: return def
        }
    }
    public func optLong(_ key: String, _ def: Int64 = 0) -> Int64 {
        switch map[key] {
        case .int(let i): return i
        case .double(let d): return DJValue.double(d).int64Value ?? def
        case .string(let s):
            let t = s.trimmingCharacters(in: .whitespaces)
            if let i = Int64(t) { return i }
            if let d = Double(t) { return DJValue.double(d).int64Value ?? def }
            return def
        default: return def
        }
    }
    public func optInt(_ key: String, _ def: Int = 0) -> Int {
        switch map[key] {
        case .int(let i): return Int(Int32(truncatingIfNeeded: i))
        case .double(let d):
            guard d.isFinite else { return def }
            return Int(Int32(truncatingIfNeeded: DJValue.double(d).int64Value ?? 0))
        case .string(let s):
            let t = s.trimmingCharacters(in: .whitespaces)
            if let i = Int64(t) { return Int(Int32(truncatingIfNeeded: i)) }
            if let d = Double(t), d.isFinite { return Int(Int32(truncatingIfNeeded: Int64(d))) }
            return def
        default: return def
        }
    }
}

public enum DJError: Error, Equatable, CustomStringConvertible {
    case syntax(String, Int)
    case tooDeep
    public var description: String {
        switch self {
        case .syntax(let m, let at): return "\(m) at character \(at)"
        case .tooDeep: return "JSON nested too deeply"
        }
    }
}

/// Strict JSON parser (RFC 8259) that keeps object key order. A repeated key keeps its first
/// position and takes the last value, as Android's `org.json` (LinkedHashMap.put) does.
public enum DJParser {
    public static let maxDepth = 64

    public static func parse(_ text: String) throws -> DJValue {
        var p = Impl(Array(text.utf8))
        p.skipWS()
        let v = try p.value(0)
        p.skipWS()
        if p.i != p.b.count { throw DJError.syntax("Trailing characters", p.i) }
        return v
    }
    public static func parse(_ data: Data) throws -> DJValue {
        var bytes = [UInt8](data)
        if bytes.starts(with: [0xEF, 0xBB, 0xBF]) { bytes.removeFirst(3) }
        var p = Impl(bytes)
        p.skipWS()
        let v = try p.value(0)
        p.skipWS()
        if p.i != p.b.count { throw DJError.syntax("Trailing characters", p.i) }
        return v
    }
    public static func object(_ text: String) throws -> DJObject {
        guard case .object(let o) = try parse(text) else { throw DJError.syntax("A JSONObject text must begin with '{'", 0) }
        return o
    }
    public static func object(_ data: Data) throws -> DJObject {
        guard case .object(let o) = try parse(data) else { throw DJError.syntax("A JSONObject text must begin with '{'", 0) }
        return o
    }
    public static func array(_ text: String) throws -> [DJValue] {
        guard case .array(let a) = try parse(text) else { throw DJError.syntax("A JSONArray text must start with '['", 0) }
        return a
    }

    struct Impl {
        let b: [UInt8]
        var i = 0
        init(_ b: [UInt8]) { self.b = b }

        mutating func skipWS() {
            while i < b.count, b[i] == 0x20 || b[i] == 0x09 || b[i] == 0x0A || b[i] == 0x0D { i += 1 }
        }
        func err(_ m: String) -> DJError { .syntax(m, i) }

        mutating func value(_ depth: Int) throws -> DJValue {
            guard depth <= DJParser.maxDepth else { throw DJError.tooDeep }
            guard i < b.count else { throw err("Unexpected end") }
            switch b[i] {
            case UInt8(ascii: "{"): return .object(try object(depth))
            case UInt8(ascii: "["): return .array(try array(depth))
            case UInt8(ascii: "\""): return .string(try string())
            case UInt8(ascii: "t"): try lit("true"); return .bool(true)
            case UInt8(ascii: "f"): try lit("false"); return .bool(false)
            case UInt8(ascii: "n"): try lit("null"); return .null
            default: return try number()
            }
        }
        mutating func lit(_ s: String) throws {
            let u = Array(s.utf8)
            guard i + u.count <= b.count, Array(b[i..<i + u.count]) == u else { throw err("Bad literal") }
            i += u.count
        }
        mutating func object(_ depth: Int) throws -> DJObject {
            i += 1
            var o = DJObject()
            skipWS()
            if i < b.count, b[i] == UInt8(ascii: "}") { i += 1; return o }
            while true {
                skipWS()
                guard i < b.count, b[i] == UInt8(ascii: "\"") else { throw err("Expected key") }
                let k = try string()
                skipWS()
                guard i < b.count, b[i] == UInt8(ascii: ":") else { throw err("Expected ':'") }
                i += 1
                skipWS()
                let v = try value(depth + 1)
                o[k] = v
                skipWS()
                guard i < b.count else { throw err("Unterminated object") }
                if b[i] == UInt8(ascii: ",") { i += 1; continue }
                if b[i] == UInt8(ascii: "}") { i += 1; return o }
                throw err("Expected ',' or '}'")
            }
        }
        mutating func array(_ depth: Int) throws -> [DJValue] {
            i += 1
            var a: [DJValue] = []
            skipWS()
            if i < b.count, b[i] == UInt8(ascii: "]") { i += 1; return a }
            while true {
                skipWS()
                a.append(try value(depth + 1))
                skipWS()
                guard i < b.count else { throw err("Unterminated array") }
                if b[i] == UInt8(ascii: ",") { i += 1; continue }
                if b[i] == UInt8(ascii: "]") { i += 1; return a }
                throw err("Expected ',' or ']'")
            }
        }
        mutating func hex4() throws -> UInt16 {
            guard i + 4 <= b.count else { throw err("Bad escape") }
            var v: UInt16 = 0
            for _ in 0..<4 {
                let c = b[i]; i += 1
                let d: UInt16
                switch c {
                case 0x30...0x39: d = UInt16(c - 0x30)
                case 0x41...0x46: d = UInt16(c - 0x41 + 10)
                case 0x61...0x66: d = UInt16(c - 0x61 + 10)
                default: throw err("Bad hex")
                }
                v = v << 4 | d
            }
            return v
        }
        mutating func string() throws -> String {
            i += 1
            var units: [UInt16] = []
            var raw: [UInt8] = []
            func flush() {
                if !raw.isEmpty { units.append(contentsOf: String(decoding: raw, as: UTF8.self).utf16); raw.removeAll() }
            }
            while true {
                guard i < b.count else { throw err("Unterminated string") }
                let c = b[i]
                if c == UInt8(ascii: "\"") { i += 1; break }
                if c < 0x20 { throw err("Control character in string") }
                if c == UInt8(ascii: "\\") {
                    flush()
                    i += 1
                    guard i < b.count else { throw err("Bad escape") }
                    let e = b[i]; i += 1
                    switch e {
                    case UInt8(ascii: "\""): units.append(0x22)
                    case UInt8(ascii: "\\"): units.append(0x5C)
                    case UInt8(ascii: "/"): units.append(0x2F)
                    case UInt8(ascii: "b"): units.append(0x08)
                    case UInt8(ascii: "f"): units.append(0x0C)
                    case UInt8(ascii: "n"): units.append(0x0A)
                    case UInt8(ascii: "r"): units.append(0x0D)
                    case UInt8(ascii: "t"): units.append(0x09)
                    case UInt8(ascii: "u"): units.append(try hex4())
                    default: throw err("Bad escape")
                    }
                } else {
                    raw.append(c); i += 1
                }
            }
            flush()
            return String(decoding: units, as: UTF16.self)
        }
        mutating func number() throws -> DJValue {
            let start = i
            if i < b.count, b[i] == UInt8(ascii: "-") { i += 1 }
            var isInt = true
            guard i < b.count, (0x30...0x39).contains(b[i]) else { throw err("Unexpected character") }
            if b[i] == 0x30 { i += 1 } else { while i < b.count, (0x30...0x39).contains(b[i]) { i += 1 } }
            if i < b.count, b[i] == UInt8(ascii: ".") {
                isInt = false; i += 1
                guard i < b.count, (0x30...0x39).contains(b[i]) else { throw err("Bad number") }
                while i < b.count, (0x30...0x39).contains(b[i]) { i += 1 }
            }
            if i < b.count, b[i] == UInt8(ascii: "e") || b[i] == UInt8(ascii: "E") {
                isInt = false; i += 1
                if i < b.count, b[i] == UInt8(ascii: "+") || b[i] == UInt8(ascii: "-") { i += 1 }
                guard i < b.count, (0x30...0x39).contains(b[i]) else { throw err("Bad number") }
                while i < b.count, (0x30...0x39).contains(b[i]) { i += 1 }
            }
            let s = String(decoding: b[start..<i], as: UTF8.self)
            if isInt, let v = Int64(s) { return .int(v) }
            guard let d = Double(s) else { throw err("Bad number") }
            return .double(d)
        }
    }
}

/// JSON writer. `indent == 0` writes compact output like `JSONObject.toString()`;
/// `indent > 0` matches `toString(indent)` (`"key": value`, one entry per line).
public enum DJWriter {
    public static func write(_ v: DJValue, indent: Int = 0) -> String {
        var out = ""
        emit(v, indent, 0, &out)
        return out
    }
    public static func write(_ o: DJObject, indent: Int = 0) -> String { write(.object(o), indent: indent) }

    /// org.json `numberToString` for doubles: integral values print without ".0".
    public static func number(_ d: Double) -> String {
        guard d.isFinite else { return "null" }
        if d == d.rounded(), abs(d) < 1e15 { return String(Int64(d)) }
        return "\(d)"
    }

    /// org.json `JSONObject.quote`.
    public static func quote(_ s: String) -> String {
        var out = "\""
        var prev: Character = " "
        for ch in s {
            switch ch {
            case "\\", "\"": out.append("\\"); out.append(ch)
            case "/": if prev == "<" { out.append("\\") }; out.append(ch)
            case "\u{08}": out += "\\b"
            case "\t": out += "\\t"
            case "\n": out += "\\n"
            case "\u{0C}": out += "\\f"
            case "\r": out += "\\r"
            default:
                let scalars = ch.unicodeScalars
                if scalars.count == 1, let u = scalars.first,
                   u.value < 0x20 || (0x80..<0xA0).contains(u.value) || (0x2000..<0x2100).contains(u.value) {
                    out += String(format: "\\u%04x", u.value)
                } else {
                    out.append(ch)
                }
            }
            prev = ch
        }
        out += "\""
        return out
    }

    private static func emit(_ v: DJValue, _ indent: Int, _ level: Int, _ out: inout String) {
        switch v {
        case .null: out += "null"
        case .bool(let b): out += b ? "true" : "false"
        case .int(let i): out += String(i)
        case .double(let d): out += number(d)
        case .string(let s): out += quote(s)
        case .array(let a):
            if a.isEmpty { out += "[]"; return }
            out += "["
            for (n, e) in a.enumerated() {
                if n > 0 { out += "," }
                if indent > 0 { out += "\n" + String(repeating: " ", count: (level + 1) * indent) }
                emit(e, indent, level + 1, &out)
            }
            if indent > 0 { out += "\n" + String(repeating: " ", count: level * indent) }
            out += "]"
        case .object(let o):
            if o.isEmpty { out += "{}"; return }
            out += "{"
            for (n, (k, e)) in o.entries.enumerated() {
                if n > 0 { out += "," }
                if indent > 0 { out += "\n" + String(repeating: " ", count: (level + 1) * indent) }
                out += quote(k)
                out += indent > 0 ? ": " : ":"
                emit(e, indent, level + 1, &out)
            }
            if indent > 0 { out += "\n" + String(repeating: " ", count: level * indent) }
            out += "}"
        }
    }
}
