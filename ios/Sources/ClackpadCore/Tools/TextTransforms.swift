import Foundation

/// The Transform tab's 17 deterministic text operations. Ports `TextTransforms.kt`
/// function for function (itself a port of keyboard.html's `TRANSFORMS`).
public enum TextTransforms {
    public struct Transform {
        public let id: String
        public let label: String
        public let fn: (String) throws -> String
    }

    public struct TransformError: Error { public let reason: String }

    // MARK: case

    /// `xformWords`: split on camelCase boundaries, whitespace, `_`, `-`.
    public static func words(_ t: String) -> [String] {
        let spaced = replace(t, "([a-z0-9])([A-Z])", "$1 $2")
        return split(spaced, "[\\s_-]+").filter { !$0.isEmpty }
    }

    public static func camel(_ t: String) -> String {
        words(t).map { $0.lowercased() }.enumerated().map { $0.offset == 0 ? $0.element : capFirst($0.element) }.joined()
    }
    public static func pascal(_ t: String) -> String { words(t).map { capFirst($0.lowercased()) }.joined() }
    public static func snake(_ t: String) -> String { words(t).map { $0.lowercased() }.joined(separator: "_") }
    public static func kebab(_ t: String) -> String { words(t).map { $0.lowercased() }.joined(separator: "-") }

    /// `xformTitle`: each `\w\S*` run -> first char upper, rest lower.
    public static func title(_ t: String) -> String {
        guard let re = try? NSRegularExpression(pattern: "\\w\\S*") else { return t }
        let ns = t as NSString
        var out = ""
        var last = 0
        for m in re.matches(in: t, range: NSRange(location: 0, length: ns.length)) {
            out += ns.substring(with: NSRange(location: last, length: m.range.location - last))
            let w = ns.substring(with: m.range)
            out += String(w.prefix(1)).uppercased() + String(w.dropFirst()).lowercased()
            last = m.range.location + m.range.length
        }
        out += ns.substring(from: last)
        return out
    }

    // MARK: lines

    public static func trim(_ t: String) -> String {
        var s = replace(t, "(?m)[ \\t]+$", "")
        s = replace(s, "(?m)^[ \\t]+", "")
        s = replace(s, "\\n{3,}", "\n\n")
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// `t.split('\n').sort().join('\n')`, UTF-16 code-unit order like JS/Kotlin.
    public static func sortLines(_ t: String) -> String {
        t.components(separatedBy: "\n").sorted { $0.utf16.lexicographicallyPrecedes($1.utf16) }.joined(separator: "\n")
    }
    public static func dedupeLines(_ t: String) -> String {
        var seen = Set<String>()
        return t.components(separatedBy: "\n").filter { seen.insert($0).inserted }.joined(separator: "\n")
    }
    public static func joinLines(_ t: String) -> String {
        t.components(separatedBy: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: " ")
    }

    // MARK: encode / decode

    private static let unreserved: Set<UInt8> = {
        var s = Set<UInt8>()
        for c in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()".utf8 { s.insert(c) }
        return s
    }()

    /// Byte-level `encodeURIComponent`.
    public static func uriEncodeComponent(_ s: String) -> String {
        var out = ""
        for b in s.utf8 {
            if unreserved.contains(b) { out.append(Character(UnicodeScalar(b))) }
            else { out += String(format: "%%%02X", b) }
        }
        return out
    }

    /// Byte-level `decodeURIComponent`: `+` stays `+`; a malformed escape throws.
    public static func uriDecodeComponent(_ s: String) throws -> String {
        var out = ""
        var buf: [UInt8] = []
        func flush() { if !buf.isEmpty { out += String(decoding: buf, as: UTF8.self); buf.removeAll() } }
        let chars = Array(s)
        var i = 0
        while i < chars.count {
            if chars[i] == "%" {
                guard i + 2 < chars.count else { throw TransformError(reason: "truncated escape") }
                guard let v = UInt8(String(chars[i + 1...i + 2]), radix: 16) else { throw TransformError(reason: "bad escape") }
                buf.append(v); i += 3
            } else {
                flush(); out.append(chars[i]); i += 1
            }
        }
        flush()
        return out
    }

    public static func base64Encode(_ t: String) -> String { Data(t.utf8).base64EncodedString() }

    public static func base64Decode(_ t: String) throws -> String {
        guard let d = Data(base64Encoded: t) else { throw TransformError(reason: "not base64") }
        return String(decoding: d, as: UTF8.self)
    }

    /// `JSON.stringify(JSON.parse(t), null, 2)`, objects/arrays only (as Android). Keys sorted,
    /// matching what Android's org.json prints.
    public static func jsonPrettyPrint(_ t: String) throws -> String {
        let trimmed = t.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("{") || trimmed.hasPrefix("[") else { throw TransformError(reason: "not a JSON object/array") }
        let obj = try JSONSerialization.jsonObject(with: Data(trimmed.utf8))
        var opts: JSONSerialization.WritingOptions = [.prettyPrinted, .sortedKeys]
        if #available(macOS 10.15, iOS 13.0, *) { opts.insert(.withoutEscapingSlashes) }
        let data = try JSONSerialization.data(withJSONObject: obj, options: opts)
        // Foundation prints `"key" : value`; JS / org.json print `"key": value`.
        return replace(String(decoding: data, as: UTF8.self), "(?m)^(\\s*\"(?:[^\"\\\\]|\\\\.)*\") : ", "$1: ")
    }

    // MARK: table

    public static let all: [Transform] = [
        Transform(id: "upper", label: "UPPERCASE") { $0.uppercased() },
        Transform(id: "lower", label: "lowercase") { $0.lowercased() },
        Transform(id: "title", label: "Title Case", fn: title),
        Transform(id: "camel", label: "camelCase", fn: camel),
        Transform(id: "pascal", label: "PascalCase", fn: pascal),
        Transform(id: "snake", label: "snake_case", fn: snake),
        Transform(id: "kebab", label: "kebab-case", fn: kebab),
        Transform(id: "constant", label: "CONSTANT_CASE") { snake($0).uppercased() },
        Transform(id: "trim", label: "Trim whitespace", fn: trim),
        Transform(id: "sortlines", label: "Sort lines", fn: sortLines),
        Transform(id: "dedupe", label: "Dedupe lines", fn: dedupeLines),
        Transform(id: "joinlines", label: "Join lines", fn: joinLines),
        Transform(id: "urlenc", label: "URL encode", fn: uriEncodeComponent),
        Transform(id: "urldec", label: "URL decode", fn: uriDecodeComponent),
        Transform(id: "b64enc", label: "Base64 encode", fn: base64Encode),
        Transform(id: "b64dec", label: "Base64 decode", fn: base64Decode),
        Transform(id: "jsonfmt", label: "JSON pretty-print", fn: jsonPrettyPrint),
    ]

    public static let groups: [(name: String, ids: [String])] = [
        ("Case", ["upper", "lower", "title", "camel", "pascal", "snake", "kebab", "constant"]),
        ("Lines", ["trim", "sortlines", "dedupe", "joinlines"]),
        ("Encode / Decode", ["urlenc", "urldec", "b64enc", "b64dec", "jsonfmt"]),
    ]

    public static func transform(_ id: String) -> Transform? { all.first { $0.id == id } }

    /// Runs `id` on `text`; a throwing transform returns `text` unchanged; unknown id -> nil.
    public static func apply(_ id: String, _ text: String) -> String? {
        guard let t = transform(id) else { return nil }
        return (try? t.fn(text)) ?? text
    }

    // MARK: helpers

    private static func capFirst(_ s: String) -> String { s.prefix(1).uppercased() + s.dropFirst() }

    static func replace(_ s: String, _ pattern: String, _ template: String) -> String {
        guard let re = try? NSRegularExpression(pattern: pattern) else { return s }
        return re.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length), withTemplate: template)
    }

    static func split(_ s: String, _ pattern: String) -> [String] {
        guard let re = try? NSRegularExpression(pattern: pattern) else { return [s] }
        let ns = s as NSString
        var out: [String] = []
        var last = 0
        for m in re.matches(in: s, range: NSRange(location: 0, length: ns.length)) {
            out.append(ns.substring(with: NSRange(location: last, length: m.range.location - last)))
            last = m.range.location + m.range.length
        }
        out.append(ns.substring(from: last))
        return out
    }
}
