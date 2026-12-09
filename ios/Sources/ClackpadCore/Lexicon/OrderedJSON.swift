import Foundation

/// A small insertion-ordered JSON object with reference semantics: the Swift stand-in for
/// Android's `org.json.JSONObject`, which the vernacular / user-corrections / never-correct
/// stores are written against (Kotlin: VernacularStore.kt, UserCorrections.kt,
/// NeverCorrectStats.kt). Key order is preserved on parse and on write, exactly like
/// Android's LinkedHashMap-backed JSONObject, so a store round-trips byte-compatibly
/// (`toString()` is compact, like org.json).
///
/// Values are `Int`, `Double`, `Bool`, `String`, `NSNull`, `OrderedJSONObject` or `OrderedJSONArray`.
public final class OrderedJSONObject {
    public private(set) var keys: [String] = []
    private var map: [String: Any] = [:]

    public init() {}

    /// Parses a JSON object; throws `OrderedJSONError` on malformed input or a non-object root.
    public convenience init(string: String) throws {
        self.init()
        var p = OrderedJSONParser(string)
        let v = try p.parseDocument()
        guard let o = v as? OrderedJSONObject else { throw OrderedJSONError.notAnObject }
        self.keys = o.keys
        self.map = o.map
    }

    /// Parses, or returns an empty object (Android `runCatching { JSONObject(s) }.getOrDefault(JSONObject())`).
    public static func parseOrEmpty(_ s: String?) -> OrderedJSONObject {
        guard let s, let o = try? OrderedJSONObject(string: s) else { return OrderedJSONObject() }
        return o
    }

    public var length: Int { keys.count }
    public func has(_ key: String) -> Bool { map[key] != nil }
    public func opt(_ key: String) -> Any? { map[key] }
    public func optJSONObject(_ key: String) -> OrderedJSONObject? { map[key] as? OrderedJSONObject }
    public func optJSONArray(_ key: String) -> OrderedJSONArray? { map[key] as? OrderedJSONArray }

    /// org.json `optInt`: a number is truncated, a numeric string parsed, anything else is `def`.
    public func optInt(_ key: String, _ def: Int = 0) -> Int { OrderedJSON.toInt(map[key]) ?? def }
    public func optString(_ key: String, _ def: String = "") -> String {
        guard let v = map[key], !(v is NSNull) else { return def }
        return OrderedJSON.stringValue(v)
    }

    /// Sets `key` (keeps its position when it already exists, appends otherwise). A nil value removes it.
    @discardableResult
    public func put(_ key: String, _ value: Any?) -> OrderedJSONObject {
        guard let value else { remove(key); return self }
        if map[key] == nil { keys.append(key) }
        map[key] = value
        return self
    }

    @discardableResult
    public func remove(_ key: String) -> Any? {
        guard let old = map.removeValue(forKey: key) else { return nil }
        if let i = keys.firstIndex(of: key) { keys.remove(at: i) }
        return old
    }

    public func toString() -> String {
        var out = ""
        OrderedJSON.write(self, into: &out)
        return out
    }

    /// Deep copy.
    public func copy() -> OrderedJSONObject { OrderedJSONObject.parseOrEmpty(toString()) }
}

/// Ordered JSON array (org.json `JSONArray`).
public final class OrderedJSONArray {
    public private(set) var values: [Any] = []
    public init() {}
    public init(_ values: [Any]) { self.values = values }
    public var length: Int { values.count }
    public func opt(_ i: Int) -> Any? { i >= 0 && i < values.count ? values[i] : nil }
    public func optString(_ i: Int, _ def: String = "") -> String {
        guard let v = opt(i), !(v is NSNull) else { return def }
        return OrderedJSON.stringValue(v)
    }
    @discardableResult public func put(_ v: Any) -> OrderedJSONArray { values.append(v); return self }

    /// Parses a JSON array; throws on malformed input or a non-array root.
    public convenience init(string: String) throws {
        var p = OrderedJSONParser(string)
        let v = try p.parseDocument()
        guard let a = v as? OrderedJSONArray else { throw OrderedJSONError.notAnArray }
        self.init(a.values)
    }

    public func toString() -> String {
        var out = ""
        OrderedJSON.write(self, into: &out)
        return out
    }
}

public enum OrderedJSONError: Error { case syntax(Int), notAnObject, notAnArray }

enum OrderedJSON {
    static func toInt(_ v: Any?) -> Int? {
        switch v {
        case let i as Int: return i
        case let d as Double: return d.isFinite ? Int(d) : nil
        case let s as String: return Double(s.trimmingCharacters(in: .whitespaces)).flatMap { $0.isFinite ? Int($0) : nil }
        default: return nil
        }
    }

    static func stringValue(_ v: Any) -> String {
        switch v {
        case let s as String: return s
        case let i as Int: return String(i)
        case let d as Double: return numberString(d)
        case let b as Bool: return b ? "true" : "false"
        case let o as OrderedJSONObject: return o.toString()
        case let a as OrderedJSONArray: return a.toString()
        default: return "null"
        }
    }

    static func numberString(_ d: Double) -> String {
        if d.isFinite, d == d.rounded(), abs(d) < 1e15 { return String(Int64(d)) }
        return String(d)
    }

    static func write(_ v: Any, into out: inout String) {
        switch v {
        case let o as OrderedJSONObject:
            out += "{"
            var first = true
            for k in o.keys {
                guard let val = o.opt(k) else { continue }
                if !first { out += "," }
                first = false
                quote(k, into: &out)
                out += ":"
                write(val, into: &out)
            }
            out += "}"
        case let a as OrderedJSONArray:
            out += "["
            for (i, val) in a.values.enumerated() {
                if i > 0 { out += "," }
                write(val, into: &out)
            }
            out += "]"
        case let s as String: quote(s, into: &out)
        case let b as Bool: out += b ? "true" : "false"
        case let i as Int: out += String(i)
        case let d as Double: out += numberString(d)
        case let n as NSNumber: out += n.stringValue
        default: out += "null"
        }
    }

    /// org.json (Android) quoting: escapes `"`, `\`, `/` and control characters.
    static func quote(_ s: String, into out: inout String) {
        out += "\""
        for u in s.unicodeScalars {
            switch u {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "/": out += "\\/"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            case "\u{08}": out += "\\b"
            case "\u{0C}": out += "\\f"
            default:
                if u.value < 0x20 {
                    out += String(format: "\\u%04x", u.value)
                } else {
                    out.unicodeScalars.append(u)
                }
            }
        }
        out += "\""
    }
}

/// Recursive-descent JSON parser over UTF-16 units (keeps object key order).
struct OrderedJSONParser {
    private let s: [UInt16]
    private var i = 0
    init(_ text: String) { s = Array(text.utf16) }

    mutating func parseDocument() throws -> Any {
        skipWs()
        let v = try parseValue()
        skipWs()
        if i != s.count { throw OrderedJSONError.syntax(i) }
        return v
    }

    private mutating func skipWs() {
        while i < s.count, s[i] == 0x20 || s[i] == 0x0A || s[i] == 0x0D || s[i] == 0x09 { i += 1 }
    }

    private mutating func parseValue() throws -> Any {
        guard i < s.count else { throw OrderedJSONError.syntax(i) }
        switch s[i] {
        case 0x7B: return try parseObject()
        case 0x5B: return try parseArray()
        case 0x22: return try parseString()
        case 0x74: try expect("true"); return true
        case 0x66: try expect("false"); return false
        case 0x6E: try expect("null"); return NSNull()
        default: return try parseNumber()
        }
    }

    private mutating func expect(_ word: String) throws {
        for u in word.utf16 {
            guard i < s.count, s[i] == u else { throw OrderedJSONError.syntax(i) }
            i += 1
        }
    }

    private mutating func parseObject() throws -> OrderedJSONObject {
        let o = OrderedJSONObject()
        i += 1
        skipWs()
        if i < s.count, s[i] == 0x7D { i += 1; return o }
        while true {
            skipWs()
            guard i < s.count, s[i] == 0x22 else { throw OrderedJSONError.syntax(i) }
            let k = try parseString()
            skipWs()
            guard i < s.count, s[i] == 0x3A else { throw OrderedJSONError.syntax(i) }
            i += 1
            skipWs()
            let v = try parseValue()
            o.put(k, v)
            skipWs()
            guard i < s.count else { throw OrderedJSONError.syntax(i) }
            if s[i] == 0x2C { i += 1; continue }
            if s[i] == 0x7D { i += 1; return o }
            throw OrderedJSONError.syntax(i)
        }
    }

    private mutating func parseArray() throws -> OrderedJSONArray {
        let a = OrderedJSONArray()
        i += 1
        skipWs()
        if i < s.count, s[i] == 0x5D { i += 1; return a }
        while true {
            skipWs()
            a.put(try parseValue())
            skipWs()
            guard i < s.count else { throw OrderedJSONError.syntax(i) }
            if s[i] == 0x2C { i += 1; continue }
            if s[i] == 0x5D { i += 1; return a }
            throw OrderedJSONError.syntax(i)
        }
    }

    private mutating func parseString() throws -> String {
        i += 1
        var units: [UInt16] = []
        while i < s.count {
            let c = s[i]
            if c == 0x22 { i += 1; return String(decoding: units, as: UTF16.self) }
            if c == 0x5C {
                i += 1
                guard i < s.count else { break }
                let e = s[i]
                switch e {
                case 0x22, 0x5C, 0x2F: units.append(e)
                case 0x62: units.append(0x08)
                case 0x66: units.append(0x0C)
                case 0x6E: units.append(0x0A)
                case 0x72: units.append(0x0D)
                case 0x74: units.append(0x09)
                case 0x75:
                    guard i + 4 < s.count else { throw OrderedJSONError.syntax(i) }
                    var v: UInt16 = 0
                    for k in 1...4 {
                        let h = s[i + k]
                        let d: UInt16
                        switch h {
                        case 0x30...0x39: d = h - 0x30
                        case 0x41...0x46: d = h - 0x41 + 10
                        case 0x61...0x66: d = h - 0x61 + 10
                        default: throw OrderedJSONError.syntax(i)
                        }
                        v = v &* 16 &+ d
                    }
                    units.append(v)
                    i += 4
                default: throw OrderedJSONError.syntax(i)
                }
                i += 1
                continue
            }
            units.append(c)
            i += 1
        }
        throw OrderedJSONError.syntax(i)
    }

    private mutating func parseNumber() throws -> Any {
        let start = i
        while i < s.count {
            let c = s[i]
            if (c >= 0x30 && c <= 0x39) || c == 0x2D || c == 0x2B || c == 0x2E || c == 0x65 || c == 0x45 { i += 1 } else { break }
        }
        guard i > start else { throw OrderedJSONError.syntax(i) }
        let text = String(decoding: s[start..<i], as: UTF16.self)
        if let n = Int(text) { return n }
        if let d = Double(text) { return d }
        throw OrderedJSONError.syntax(start)
    }
}
