import Foundation

/// One Markdown note. Kotlin source: Note.kt (`Note`).
public struct Note: Equatable, Hashable {
    public let id: String
    public let body: String
    /// Milliseconds since the epoch (Android `Long`).
    public let created: Int64
    public let modified: Int64
    public let meta: [String: String]
    /// Order the meta keys were written in (front matter is order-preserving on Android).
    public let metaOrder: [String]

    public init(id: String, body: String, created: Int64, modified: Int64, meta: [String: String] = [:], metaOrder: [String]? = nil) {
        self.id = id
        self.body = body
        self.created = created
        self.modified = modified
        self.meta = meta
        self.metaOrder = metaOrder ?? NoteFormat.keyOrder.filter { meta[$0] != nil } + meta.keys.filter { !NoteFormat.keyOrder.contains($0) }.sorted()
    }

    public var title: String {
        if let t = meta[NoteFormat.keyTitle], !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return t }
        return NoteText.title(body)
    }
    public var displayTitle: String { title.isEmpty ? "Untitled" : title }
    public var source: String? { meta[NoteFormat.keySource].flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 } }
    public var from: String? { meta[NoteFormat.keyFrom].flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 } }
    public var tags: [String] { NoteText.tags(body) }
    public var links: [String] { NoteText.links(body) }
    public var snippet: String { NoteText.snippet(body) }

    public static func == (a: Note, b: Note) -> Bool {
        a.id == b.id && a.body == b.body && a.created == b.created && a.modified == b.modified && a.meta == b.meta
    }
    public func hash(into h: inout Hasher) { h.combine(id); h.combine(body); h.combine(created); h.combine(modified) }
}

/// On-disk note format: optional small front-matter block, then the Markdown body.
/// Kotlin source: Note.kt (`NoteFormat`).
public enum NoteFormat {
    public static let ext = ".md"
    public static let keyTitle = "title"
    public static let keySource = "source"
    public static let keyFrom = "from"
    static let keyOrder = [keyTitle, keySource, keyFrom]
    private static let keys: Set<String> = [keyTitle, keySource, keyFrom]
    private static let fence = "---"
    private static let maxFmLines = 6

    private static func stamp() -> DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyyMMdd-HHmmss"
        f.isLenient = false
        return f
    }

    public static func idFor(_ createdMs: Int64, body: String, titleHint: String? = nil) -> String {
        let hint = titleHint.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
        return stamp().string(from: Date(timeIntervalSince1970: Double(createdMs) / 1000)) + "-" + slug(hint ?? NoteText.title(body))
    }

    public static func slug(_ title: String) -> String {
        var sb = ""
        var count = 0
        var dash = true
        for u in title.lowercased().unicodeScalars {
            if DataChars.isLetterOrDigit(u) {
                sb.unicodeScalars.append(u); count += 1; dash = false
            } else if !dash {
                sb += "-"; count += 1; dash = true
            }
            if count >= 40 { break }
        }
        let s = sb.trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        return s.isEmpty ? "note" : s
    }

    public static func createdFromId(_ id: String) -> Int64? {
        let u = Array(id.utf16)
        guard u.count >= 15, u[8] == UInt16(UInt8(ascii: "-")) else { return nil }
        let head = String(decoding: u[0..<15], as: UTF16.self)
        guard head.allSatisfy({ $0.isASCII && ($0.isNumber || $0 == "-") }),
              let d = stamp().date(from: head) else { return nil }
        return Int64((d.timeIntervalSince1970 * 1000).rounded())
    }

    /// `meta` entries are written in `order` (unknown or blank keys are dropped).
    public static func serialize(_ body: String, meta: [String: String], order: [String]? = nil) -> String {
        let ord = order ?? keyOrder
        let kept = ord.filter { keys.contains($0) && !(meta[$0]?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true) }
        if kept.isEmpty {
            let bare = DataChars.dropBOM(body)
            if DataChars.startsWith(bare, fence + "\n") || DataChars.startsWith(bare, fence + "\r\n") {
                return fence + "\n" + fence + "\n\n" + body
            }
            return body
        }
        var sb = fence + "\n"
        for k in kept {
            let v = meta[k]!.replacingOccurrences(of: "\n", with: " ").replacingOccurrences(of: "\r", with: " ")
            sb += k + ": " + v.trimmingCharacters(in: .whitespacesAndNewlines) + "\n"
        }
        sb += fence + "\n\n" + body
        return sb
    }

    /// Returns (meta, metaOrder, body).
    public static func parse(_ text: String) -> (meta: [String: String], order: [String], body: String) {
        let t = DataChars.dropBOM(text)
        guard DataChars.startsWith(t, fence + "\n") || DataChars.startsWith(t, fence + "\r\n") else { return ([:], [], t) }
        let lines = DataChars.splitLines(t)
        let upper = min(maxFmLines, lines.count - 1)
        guard upper >= 1, let close = (1...upper).first(where: { DataChars.trimEnd(lines[$0]) == fence }) else { return ([:], [], t) }
        var meta: [String: String] = [:]
        var order: [String] = []
        for i in 1..<close {
            let line = DataChars.trimEndCR(lines[i])
            guard let colon = line.firstIndex(of: ":"), colon != line.startIndex else { return ([:], [], t) }
            let k = line[..<colon].trimmingCharacters(in: .whitespacesAndNewlines)
            guard keys.contains(k) else { return ([:], [], t) }
            if meta[k] == nil { order.append(k) }
            meta[k] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespacesAndNewlines)
        }
        var rest = Array(lines.dropFirst(close + 1))
        if let f = rest.first, DataChars.trimEndCR(f).isEmpty { rest.removeFirst() }
        return (meta, order, rest.joined(separator: "\n"))
    }
}

/// Character helpers with Kotlin/Java semantics (UTF-16 `Char` classification).
enum DataChars {
    /// `Char.isLetterOrDigit()` on a single UTF-16 unit: supplementary scalars count as neither.
    static func isLetterOrDigit(_ u: Unicode.Scalar) -> Bool {
        guard u.value <= 0xFFFF else { return false }
        return isLetter(u) || u.properties.generalCategory == .decimalNumber
    }
    static func isLetter(_ u: Unicode.Scalar) -> Bool {
        guard u.value <= 0xFFFF else { return false }
        switch u.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: return true
        default: return false
        }
    }
    static func dropBOM(_ s: String) -> String {
        s.unicodeScalars.first == "\u{FEFF}" ? String(s.unicodeScalars.dropFirst()) : s
    }
    static func startsWith(_ s: String, _ p: String) -> Bool { s.unicodeScalars.starts(with: p.unicodeScalars) }
    static func endsWith(_ s: String, _ p: String) -> Bool {
        let a = Array(s.unicodeScalars), b = Array(p.unicodeScalars)
        return a.count >= b.count && Array(a[(a.count - b.count)...]) == b
    }
    /// Kotlin `split('\n')` (scalar-level, so "\r\n" keeps its "\r").
    static func splitLines(_ s: String) -> [String] {
        s.unicodeScalars.split(separator: "\n", omittingEmptySubsequences: false).map { String(String.UnicodeScalarView($0)) }
    }
    static func trimEndCR(_ s: String) -> String {
        var v = s.unicodeScalars
        while v.last == "\r" { v.removeLast() }
        return String(v)
    }
    /// Kotlin `trimEnd()` (whitespace).
    static func trimEnd(_ s: String) -> String {
        var v = s.unicodeScalars
        while let l = v.last, l.properties.isWhitespace || l == "\u{1C}" || l == "\u{1D}" || l == "\u{1E}" || l == "\u{1F}" { v.removeLast() }
        return String(v)
    }
    static func trimStart(_ s: String) -> String {
        var v = Substring(s).unicodeScalars
        while let f = v.first, f.properties.isWhitespace { v.removeFirst() }
        return String(v)
    }
    static func trim(_ s: String) -> String { trimEnd(trimStart(s)) }
}

/// Body helpers: title, wiki links, tags, snippet, highlight marks.
/// Kotlin source: NoteText.kt.
public enum NoteText {
    public static let titleMax = 80
    public static let linkMax = 120
    public static let tagMax = 40

    private static let ws = DataText.regex("\\s+")
    private static let headingRe = DataText.regex("^#{1,6}\\s+")
    private static let inlineCode = DataText.regex("`[^`\\n]*`")
    static let linkRe = DataText.regex("\\[\\[([^\\[\\]\\n]{1,200})]]")
    static let tagRe = DataText.regex("(?<![^\\s(\\[{\"'“‘])#([\\p{L}\\p{N}_-]+)")

    private static func heading(_ line: String) -> String {
        let t = DataChars.trim(line)
        if !t.isEmpty && t.allSatisfy({ $0 == "#" }) { return "" }
        var s = t
        if let m = DataText.first(headingRe, t) { s = (t as NSString).replacingCharacters(in: m.range, with: "") }
        return DataChars.trim(s)
    }
    private static func titleLine(_ lines: [String]) -> Int { lines.firstIndex { !heading($0).isEmpty } ?? -1 }

    public static func title(_ body: String) -> String {
        let lines = DataChars.splitLines(body)
        let i = titleLine(lines)
        if i < 0 { return "" }
        let t = heading(lines[i])
        return DataText.len(t) <= titleMax ? t : DataChars.trimEnd(DataText.take(t, titleMax))
    }

    public static func titleKey(_ title: String) -> String {
        DataText.replace(ws, DataChars.trim(title), " ").lowercased()
    }

    static func withoutCode(_ body: String) -> String {
        var out = ""
        var inFence = false
        for line in DataChars.splitLines(body) {
            if DataChars.startsWith(DataChars.trimStart(line), "```") { inFence.toggle(); out += "\n"; continue }
            if inFence { out += "\n"; continue }
            out += DataText.replace(inlineCode, line, " ") + "\n"
        }
        return out
    }

    public static func links(_ body: String) -> [String] {
        var order: [String] = []
        var seen: [String: String] = [:]
        let text = withoutCode(body)
        for m in DataText.all(linkRe, text) {
            let inner = DataText.group(m, 1, text) ?? ""
            let before = inner.components(separatedBy: "|").first ?? inner
            let target = DataText.replace(ws, DataChars.trim(before), " ")
            if target.isEmpty || DataText.len(target) > linkMax { continue }
            let k = titleKey(target)
            if seen[k] == nil { seen[k] = target; order.append(k) }
        }
        return order.map { seen[$0]! }
    }

    static func tagOk(_ tag: String) -> Bool {
        DataText.len(tag) <= tagMax && tag.unicodeScalars.contains(where: { DataChars.isLetter($0) })
    }

    public static func tags(_ body: String) -> [String] {
        let text = DataText.replace(linkRe, withoutCode(body), " ")
        var out: [String] = []
        var seen = Set<String>()
        for m in DataText.all(tagRe, text) {
            let tag = DataText.group(m, 1, text) ?? ""
            guard tagOk(tag) else { continue }
            let l = tag.lowercased()
            if seen.insert(l).inserted { out.append(l) }
        }
        return out
    }

    public static func snippet(_ body: String, max: Int = 140) -> String {
        let lines = DataChars.splitLines(body)
        let ti = titleLine(lines)
        var sb = ""
        for (i, raw) in lines.enumerated() {
            if i <= ti { continue }
            let t = DataChars.trim(raw)
            if t.isEmpty { continue }
            if !sb.isEmpty { sb += " " }
            sb += t
            if DataText.len(sb) > max { break }
        }
        let s = DataText.replace(ws, sb, " ")
        return DataText.len(s) <= max ? s : DataChars.trimEnd(DataText.take(s, max)) + "…"
    }

    /// Highlight range in UTF-16 offsets.
    public struct Mark: Equatable {
        public let start: Int, end: Int, isLink: Bool
        public init(start: Int, end: Int, isLink: Bool) { self.start = start; self.end = end; self.isLink = isLink }
    }

    public static func marks(_ text: String) -> [Mark] {
        var out: [Mark] = []
        var links: [NSRange] = []
        for m in DataText.all(linkRe, text) {
            out.append(Mark(start: m.range.location, end: m.range.location + m.range.length, isLink: true))
            links.append(m.range)
        }
        var li = 0
        for m in DataText.all(tagRe, text) {
            let tag = DataText.group(m, 1, text) ?? ""
            guard tagOk(tag) else { continue }
            let start = m.range.location
            while li < links.count, links[li].location + links[li].length - 1 < start { li += 1 }
            if li < links.count, start >= links[li].location, start < links[li].location + links[li].length { continue }
            out.append(Mark(start: start, end: start + m.range.length, isLink: false))
        }
        return out.sorted { $0.start < $1.start }
    }
}

/// Groups notes by local day for the list. Kotlin source: NoteDays.kt.
public enum NoteDays {
    public struct Group: Equatable {
        public let label: String
        public let notes: [Note]
    }

    public static func group(_ notes: [Note], now: Int64 = DataClock.nowMs(), zone: TimeZone = .current,
                             locale: Locale = .current) -> [Group] {
        let fmt = DateFormatter()
        fmt.locale = locale
        fmt.timeZone = zone
        fmt.dateFormat = "EEE, d MMM yyyy"
        let today = dayNumber(now, zone)
        var order: [Int] = []
        var groups: [Int: [Note]] = [:]
        for n in notes.sorted(by: { $0.created != $1.created ? $0.created > $1.created : $0.id > $1.id }) {
            let d = dayNumber(n.created, zone)
            if groups[d] == nil { order.append(d) }
            groups[d, default: []].append(n)
        }
        return order.map { day in
            let list = groups[day]!
            let label: String
            switch today - day {
            case 0: label = "Today"
            case 1: label = "Yesterday"
            default: label = fmt.string(from: Date(timeIntervalSince1970: Double(list[0].created) / 1000))
            }
            return Group(label: label, notes: list)
        }
    }

    public static func dayNumber(_ ms: Int64, _ zone: TimeZone) -> Int {
        let off = Int64(zone.secondsFromGMT(for: Date(timeIntervalSince1970: Double(ms) / 1000))) * 1000
        return Int(DataClock.floorDiv(ms + off, 86_400_000))
    }

    public static func stamp(_ ms: Int64, now: Int64 = DataClock.nowMs(), zone: TimeZone = .current, locale: Locale = .current) -> String {
        let same = dayNumber(ms, zone) == dayNumber(now, zone)
        let f = DateFormatter()
        f.locale = locale
        f.timeZone = zone
        f.dateFormat = same ? "HH:mm" : "d MMM"
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }
}

/// Wall clock in epoch milliseconds plus Java integer helpers.
public enum DataClock {
    public static func nowMs() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded(.down)) }
    public static func floorDiv(_ a: Int64, _ b: Int64) -> Int64 {
        let q = a / b
        return (a % b != 0 && ((a < 0) != (b < 0))) ? q - 1 : q
    }
    public static func floorMod(_ a: Int64, _ b: Int64) -> Int64 { a - floorDiv(a, b) * b }
}
