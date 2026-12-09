import Foundation

/// Export notes as an Obsidian vault, a Logseq graph or plain Markdown.
/// Kotlin source: NoteExport.kt.
public enum NoteExport {
    public enum Format: CaseIterable { case obsidian, logseq, markdown }

    public struct ExportFile: Equatable {
        public let path: String
        public let bytes: [UInt8]
        public init(path: String, bytes: [UInt8]) { self.path = path; self.bytes = bytes }
        public init(path: String, text: String) { self.path = path; self.bytes = Array(text.utf8) }
        public var text: String { String(decoding: bytes, as: UTF8.self) }
    }

    public static let canvasFile = "Clackpad.canvas"
    private static let nameMax = 100
    private static let ws = DataText.regex("\\s+")
    private static let illegal = DataText.regex("[\\\\/:*?\"<>|#^\\[\\]\\u0000-\\u001F]")
    private static let reserved = DataText.regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])")
    private static let inlineCode = DataText.regex("`[^`\\n]*`")
    private static let listItem = DataText.regex("^\\s*[-*+]\\s+(.*)$")
    private static let textExt: Set<String> = ["md", "markdown", "txt", "text"]

    public static func export(_ format: Format, _ notes: [Note], canvas: CanvasState = CanvasState()) -> [ExportFile] {
        switch format {
        case .obsidian: return obsidian(notes, canvas: canvas)
        case .logseq: return logseq(notes)
        case .markdown: return markdown(notes)
        }
    }

    static func oldestFirst(_ notes: [Note]) -> [Note] {
        notes.sorted { $0.created != $1.created ? $0.created < $1.created : $0.id < $1.id }
    }

    public static func sanitizeName(_ raw: String) -> String {
        var s = DataChars.trim(raw) as NSString
        let dot = s.range(of: ".", options: .backwards).location
        if dot != NSNotFound, dot > 0, textExt.contains(s.substring(from: dot + 1).lowercased()) { s = s.substring(to: dot) as NSString }
        var t = DataChars.trim(DataText.replace(ws, DataText.replace(illegal, s as String, " "), " "))
        t = t.trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        if DataText.len(t) > nameMax {
            let u = Array(t.utf16)
            var end = nameMax
            if UTF16.isLeadSurrogate(u[end - 1]) { end -= 1 }
            t = DataChars.trim(String(decoding: u[0..<end], as: UTF16.self)).trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        }
        if t.isEmpty { t = "Untitled" }
        if DataText.matches(reserved, t) { t += "_" }
        return t
    }

    /// Note id -> unique file name (oldest note keeps the plain name; later ones get " 2", " 3").
    public static func assignNames(_ notes: [Note]) -> [String: String] {
        var used = Set<String>()
        var out: [String: String] = [:]
        var next: [String: Int] = [:]
        for n in oldestFirst(notes) {
            let base = sanitizeName(n.displayTitle)
            var name = base
            let key = base.lowercased()
            var i = next[key] ?? 2
            while !used.insert(name.lowercased()).inserted { name = "\(base) \(i)"; i += 1 }
            next[key] = i
            out[n.id] = name
        }
        return out
    }

    public static func convertLinks(_ body: String, index: NoteIndex, names: [String: String], logseq: Bool = false) -> String {
        func fix(_ m: NSTextCheckingResult, _ s: String) -> String {
            let whole = (s as NSString).substring(with: m.range)
            let inner = DataText.group(m, 1, s) ?? ""
            let parts = inner.components(separatedBy: "|")
            let target = DataText.replace(ws, DataChars.trim(parts[0]), " ")
            if target.isEmpty { return whole }
            let name = index.resolve(target).flatMap { names[$0.id] }
            var alias: String? = nil
            if parts.count > 1 {
                let a = DataChars.trim(parts.dropFirst().joined(separator: "|"))
                alias = a.isEmpty ? nil : a
            }
            if logseq {
                let page = name ?? target
                let label = alias ?? (target.caseInsensitiveCompare(page) == .orderedSame ? nil : target)
                return (label == nil || label == page) ? "[[\(page)]]" : "[\(label!)]([[\(page)]])"
            }
            guard let name, name.caseInsensitiveCompare(target) != .orderedSame else { return whole }
            if alias == nil { return "[[\(name)|\(target)]]" }
            return alias == name ? "[[\(name)]]" : "[[\(name)|\(alias!)]]"
        }
        func linkReplace(_ seg: String) -> String { DataText.replace(NoteText.linkRe, seg) { fix($0, seg) } }
        var out = ""
        var inFence = false
        for (i, line) in DataChars.splitLines(body).enumerated() {
            if i > 0 { out += "\n" }
            if DataChars.startsWith(DataChars.trimStart(line), "```") { inFence.toggle(); out += line; continue }
            if inFence { out += line; continue }
            let ns = line as NSString
            var last = 0
            for code in DataText.all(inlineCode, line) {
                out += linkReplace(ns.substring(with: NSRange(location: last, length: code.range.location - last)))
                out += ns.substring(with: code.range)
                last = code.range.location + code.range.length
            }
            out += linkReplace(ns.substring(from: last))
        }
        return out
    }

    private static func utcFormatter(_ pattern: String) -> DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = pattern
        return f
    }
    public static func isoUtc(_ ms: Int64) -> String {
        utcFormatter("yyyy-MM-dd'T'HH:mm:ss'Z'").string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }
    private static func journalName(_ ms: Int64) -> String {
        utcFormatter("yyyy_MM_dd").string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }
    private static func endWithNewline(_ s: String) -> String { s.isEmpty || DataChars.endsWith(s, "\n") ? s : s + "\n" }

    public static func frontMatter(_ n: Note) -> String {
        var s = "---\n"
        s += "created: " + isoUtc(n.created) + "\n"
        s += "modified: " + isoUtc(n.modified) + "\n"
        let tags = n.tags
        if !tags.isEmpty {
            s += "tags:\n"
            for t in tags { s += "  - " + t + "\n" }
        }
        return s + "---\n"
    }

    public static func obsidian(_ notes: [Note], canvas: CanvasState = CanvasState()) -> [ExportFile] {
        let index = NoteIndex(notes)
        let names = assignNames(notes)
        var out = oldestFirst(notes).map {
            ExportFile(path: names[$0.id]! + ".md", text: frontMatter($0) + endWithNewline(convertLinks($0.body, index: index, names: names)))
        }
        out.append(ExportFile(path: canvasFile, text: jsonCanvas(notes, names: names, canvas: canvas, index: index)))
        return out
    }

    private static func jstr(_ s: String) -> String {
        var sb = "\""
        for u in s.unicodeScalars {
            switch u {
            case "\"": sb += "\\\""
            case "\\": sb += "\\\\"
            case "\n": sb += "\\n"
            case "\r": sb += "\\r"
            case "\t": sb += "\\t"
            default:
                if u.value < 0x20 || u.value == 0x2028 || u.value == 0x2029 { sb += String(format: "\\u%04x", u.value) }
                else { sb.unicodeScalars.append(u) }
            }
        }
        return sb + "\""
    }
    private static func cardColor(_ c: CanvasCard, _ cfg: CanvasConfig) -> String {
        let argb = c.color != 0 ? c.color : (c.style == .page ? cfg.pageColor : CanvasPalette.postit[0])
        return CanvasPalette.hex(argb)
    }
    /// Java `Math.round(float)`.
    static func jround(_ f: Float) -> Int { Int((f + 0.5).rounded(.down)) }

    public static func jsonCanvas(_ notes: [Note], names: [String: String], canvas: CanvasState, index: NoteIndex? = nil) -> String {
        let idx = index ?? NoteIndex(notes)
        let cards = CanvasReconcile.apply(canvas, notes).0.cards.values.filter { !$0.hidden }
            .sorted { $0.z != $1.z ? $0.z < $1.z : $0.id < $1.id }
        var byId: [String: CanvasCard] = [:]
        for c in cards { byId[c.id] = c }
        let nodes: [String] = cards.compactMap { c in
            guard let name = names[c.id] else { return nil }
            return "{\"id\":\(jstr(c.id)),\"type\":\"file\",\"file\":\(jstr(name + ".md")),\"x\":\(jround(c.x)),\"y\":\(jround(c.y)),"
                + "\"width\":\(jround(c.w)),\"height\":\(jround(c.h)),\"color\":\(jstr(cardColor(c, canvas.config)))}"
        }
        var edges: [String] = []
        var seen = Set<String>()
        for n in oldestFirst(notes) {
            guard let from = byId[n.id] else { continue }
            for t in idx.outgoing(n) {
                guard let target = t.note, let to = byId[target.id] else { continue }
                if !seen.insert(n.id + "\u{0}" + target.id).inserted { continue }
                let dx = to.centerX - from.centerX, dy = to.centerY - from.centerY
                let (fs, ts): (String, String) = abs(dx) >= abs(dy)
                    ? (dx >= 0 ? ("right", "left") : ("left", "right"))
                    : (dy >= 0 ? ("bottom", "top") : ("top", "bottom"))
                edges.append("{\"id\":\"e\(edges.count + 1)\",\"fromNode\":\(jstr(n.id)),\"fromSide\":\"\(fs)\","
                    + "\"toNode\":\(jstr(target.id)),\"toSide\":\"\(ts)\",\"toEnd\":\"arrow\"}")
            }
        }
        func arr(_ items: [String]) -> String { items.isEmpty ? "[]" : "[\n\t\t" + items.joined(separator: ",\n\t\t") + "\n\t]" }
        return "{\n\t\"nodes\":\(arr(nodes)),\n\t\"edges\":\(arr(edges))\n}\n"
    }

    public static func logseqBlocks(_ body: String) -> [String] {
        var blocks: [String] = []
        var para: [String] = []
        var inFence = false
        func isBlank(_ s: String) -> Bool { DataChars.trim(s).isEmpty }
        func flush() {
            if para.isEmpty { return }
            let lines = para; para.removeAll()
            let isFence = DataChars.startsWith(DataChars.trimStart(lines[0]), "```")
            let items: [String?] = lines.map { l in DataText.first(listItem, l).flatMap { DataText.group($0, 1, l) } }
            if !isFence && items.allSatisfy({ $0 != nil }) {
                for it in items { blocks.append("- " + DataChars.trimEnd(it!)) }
                return
            }
            var sb = "- " + DataChars.trim(lines[0])
            for l in lines.dropFirst() { sb += "\n" + (isBlank(l) ? "" : "  " + DataChars.trimEnd(l)) }
            blocks.append(sb)
        }
        for raw in DataChars.splitLines(body) {
            let line = DataChars.trimEndCR(raw)
            if DataChars.startsWith(DataChars.trimStart(line), "```") {
                if !inFence { flush() }
                para.append(line)
                inFence.toggle()
                if !inFence { flush() }
                continue
            }
            if inFence { para.append(line); continue }
            if isBlank(line) { flush() } else { para.append(line) }
        }
        flush()
        return blocks
    }

    public static func logseq(_ notes: [Note]) -> [ExportFile] {
        let index = NoteIndex(notes)
        let names = assignNames(notes)
        let ordered = oldestFirst(notes)
        var out: [ExportFile] = []
        for n in ordered {
            var sb = "created:: " + isoUtc(n.created) + "\n"
            sb += "modified:: " + isoUtc(n.modified) + "\n"
            let tags = n.tags
            if !tags.isEmpty { sb += "tags:: " + tags.map { "[[\($0)]]" }.joined(separator: ", ") + "\n" }
            let blocks = logseqBlocks(convertLinks(n.body, index: index, names: names, logseq: true))
            if !blocks.isEmpty { sb += "\n" + blocks.joined(separator: "\n") + "\n" }
            out.append(ExportFile(path: "pages/" + names[n.id]! + ".md", text: sb))
        }
        var byDay: [String: [Note]] = [:]
        for n in ordered { byDay[journalName(n.created), default: []].append(n) }
        for day in byDay.keys.sorted() {
            out.append(ExportFile(path: "journals/\(day).md", text: byDay[day]!.map { "- [[\(names[$0.id]!)]]\n" }.joined()))
        }
        return out
    }

    public static func markdown(_ notes: [Note]) -> [ExportFile] {
        let index = NoteIndex(notes)
        let names = assignNames(notes)
        return oldestFirst(notes).map { ExportFile(path: names[$0.id]! + ".md", text: endWithNewline(convertLinks($0.body, index: index, names: names))) }
    }

    /// Deterministic stored zip (same bytes as Android for the same files).
    public static func zip(_ files: [ExportFile]) -> Data {
        precondition(files.count < 65535, "too many files")
        return DataZipWriter.stored(files.map { ($0.path, $0.bytes) })
    }
}
