import Foundation

/// Decoding of imported text files. Kotlin source: NoteImport.kt.
public enum NoteImport {
    public static let maxBytes = NoteStore.maxBytes
    private static let sniff = 8192
    static let textExtensions: Set<String> = ["txt", "md", "markdown", "mdown", "mkd", "text", "log"]
    static let tooLarge = "That file is larger than 2 MB, which is more than a note can hold."

    public enum Result: Equatable { case ok(String), refused(String) }

    /// UTType identifiers for the document picker (Android: text/*, octet-stream, x-markdown).
    public static let pickerContentTypes = ["public.plain-text", "net.daringfireball.markdown", "public.text", "public.data"]

    public static func extension_(_ name: String?) -> String {
        guard let name, let dot = name.lastIndex(of: ".") else { return "" }
        return String(name[name.index(after: dot)...]).lowercased()
    }

    public static func isTextLike(_ name: String?, _ mime: String?) -> Bool {
        let m = (mime ?? "").lowercased()
        if m.hasPrefix("text/") || m == "application/x-markdown" || m == "text/markdown" { return true }
        if m.isEmpty || m == "application/octet-stream" { return textExtensions.contains(extension_(name)) }
        return false
    }

    public static func read(_ url: URL) -> Result {
        guard let h = try? FileHandle(forReadingFrom: url) else { return .refused("Could not open that file.") }
        defer { try? h.close() }
        guard let data = try? h.read(upToCount: maxBytes + 1) ?? Data() else { return .refused("Could not read that file.") }
        if data.count > maxBytes { return .refused(tooLarge) }
        return decode([UInt8](data))
    }

    public static func decode(_ bytes: [UInt8]) -> Result {
        if bytes.count > maxBytes { return .refused(tooLarge) }
        if bytes.isEmpty { return .ok("") }
        var text: String
        if bytes.count >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
            text = utf16(Array(bytes[2...]), bigEndian: true)
        } else if bytes.count >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
            text = utf16(Array(bytes[2...]), bigEndian: false)
        } else {
            for i in 0..<min(bytes.count, sniff) where bytes[i] == 0 { return .refused("That does not look like a text file.") }
            let start = bytes.count >= 3 && bytes[0] == 0xEF && bytes[1] == 0xBB && bytes[2] == 0xBF ? 3 : 0
            guard let s = String(validatingUTF8Bytes: bytes[start...]) else { return .refused("That file is not UTF-8 text.") }
            text = s
        }
        text = DataChars.dropBOM(text)
        return .ok(normalizeNewlines(text))
    }

    static func normalizeNewlines(_ s: String) -> String {
        var out = String.UnicodeScalarView()
        var prevCR = false
        for u in s.unicodeScalars {
            if u == "\r" { out.append("\n"); prevCR = true; continue }
            if u == "\n" && prevCR { prevCR = false; continue }
            prevCR = false
            out.append(u)
        }
        return String(out)
    }

    private static func utf16(_ b: [UInt8], bigEndian: Bool) -> String {
        var units: [UInt16] = []
        units.reserveCapacity(b.count / 2)
        var i = 0
        while i + 1 < b.count {
            units.append(bigEndian ? UInt16(b[i]) << 8 | UInt16(b[i + 1]) : UInt16(b[i + 1]) << 8 | UInt16(b[i]))
            i += 2
        }
        if i < b.count { units.append(0xFFFD) }
        return String(decoding: units, as: UTF16.self)
    }

    public static func titleFor(_ displayName: String?) -> String {
        let t = displayName.map { DataChars.trim($0) } ?? ""
        return t.isEmpty ? "Imported file" : t
    }

    public static func exportName(_ note: Note) -> String {
        let t = note.title
        var base = t
        if textExtensions.contains(extension_(t)), let dot = t.lastIndex(of: ".") { base = String(t[..<dot]) }
        return NoteFormat.slug(base) + ".md"
    }
}

extension String {
    /// Strict UTF-8 decode (nil on malformed input), like a REPORTing CharsetDecoder.
    init?<C: Collection>(validatingUTF8Bytes bytes: C) where C.Element == UInt8 {
        var it = bytes.makeIterator()
        var dec = UTF8()
        var scalars = String.UnicodeScalarView()
        loop: while true {
            switch dec.decode(&it) {
            case .scalarValue(let u): scalars.append(u)
            case .emptyInput: break loop
            case .error: return nil
            }
        }
        self = String(scalars)
    }
}

/// Import a file or plain text as a note. Kotlin source: NoteImporter.kt.
public enum NoteImporter {
    public enum Outcome: Equatable { case imported(Note, existing: Bool), refused(String) }

    /// Imports a local file URL (the app resolves security-scoped access first).
    /// The note's `source` is the URL string, so importing the same file twice returns the first note.
    public static func importURL(_ url: URL, mime: String? = nil, store: NoteStore = .shared) -> Outcome {
        let key = url.absoluteString
        if let n = store.list().first(where: { $0.source == key }) { return .imported(n, existing: true) }
        let name = url.lastPathComponent
        if !NoteImport.isTextLike(name, mime) { return .refused("That does not look like a text or Markdown file.") }
        switch NoteImport.read(url) {
        case .refused(let r): return .refused(r)
        case .ok(let text):
            do {
                guard let note = try store.create(text, meta: [NoteFormat.keyTitle: NoteImport.titleFor(name), NoteFormat.keySource: key],
                                                  metaOrder: [NoteFormat.keyTitle, NoteFormat.keySource]) else {
                    return .refused("That file is too large for a note.")
                }
                return .imported(note, existing: false)
            } catch {
                return .refused("There is not enough free space to save that.")
            }
        }
    }

    public static func importText(_ text: String, store: NoteStore = .shared) -> Outcome {
        let clean = JotCapture.normalize(text)
        if clean.isEmpty { return .refused("Nothing to save.") }
        do {
            guard let note = try store.create(clean) else { return .refused("That text is too large for a note.") }
            return .imported(note, existing: false)
        } catch {
            return .refused("There is not enough free space to save that.")
        }
    }

    /// Writes an edited note back to the file it came from; returns an error message or nil.
    public static func writeBack(_ url: URL, _ text: String) -> String? {
        do { try Data(text.utf8).write(to: url, options: .atomic); return nil } catch { return "Could not write to the original file." }
    }
}

/// Import an Obsidian vault or Logseq graph. Kotlin source: NoteVaultImport.kt.
public enum NoteVaultImport {
    public struct Parsed: Equatable {
        public let body: String
        public let meta: [String: String]
        public let created: Int64?
        public let modified: Int64?
    }
    public static let maxFiles = 5000
    public static let maxTotalBytes: Int64 = 64 * 1024 * 1024
    private static let maxFmLines = 200
    private static let extensions: Set<String> = ["md", "markdown", "txt"]
    private static let prop = DataText.regex("^([A-Za-z][\\w-]*):: ?(.*)$")
    private static let tagOk = DataText.regex("[\\p{L}\\p{N}_-]+")
    private static let fmItem = DataText.regex("^\\s+-\\s+(.*)$")

    public static func isNoteFile(_ path: String) -> Bool {
        let parts = path.components(separatedBy: "/")
        if parts.contains(where: { $0 == ".." || ($0.hasPrefix(".") && $0.count > 1) }) { return false }
        return extensions.contains(NoteImport.extension_(parts.last))
    }

    public static func stem(_ path: String) -> String {
        let n = path.components(separatedBy: "/").last ?? path
        if extensions.contains(NoteImport.extension_(n)), let dot = n.lastIndex(of: ".") { return String(n[..<dot]) }
        return n
    }

    private static func trimQuotes(_ s: String) -> String { s.trimmingCharacters(in: CharacterSet(charactersIn: "\"'")) }

    public static func parseMarkdown(_ path: String, _ rawText: String) -> Parsed {
        var text = NoteImport.normalizeNewlines(DataChars.dropBOM(rawText))
        var created: Int64? = nil
        var modified: Int64? = nil
        var title: String? = nil
        var tags: [String] = []
        func addTags(_ v: String) {
            let parts = v.split(whereSeparator: { $0 == "," || $0 == " " || $0 == "\t" || $0 == "[" || $0 == "]" })
            for p in parts {
                var t = DataChars.trim(String(p))
                if t.hasPrefix("#") { t.removeFirst() }
                if t.isEmpty { continue }
                let clean = t.replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: " ", with: "-")
                if DataText.matches(tagOk, clean), clean.unicodeScalars.contains(where: { DataChars.isLetter($0) }) {
                    let l = clean.lowercased()
                    if !tags.contains(l) { tags.append(l) }
                }
            }
        }
        if let (props, rest) = frontMatter(text) {
            for (k, v) in props {
                switch k.lowercased() {
                case "created", "date", "created_at", "date created": created = created ?? parseDate(v.first)
                case "modified", "updated", "updated_at", "date modified": modified = modified ?? parseDate(v.first)
                case "tags", "tag": v.forEach(addTags)
                case "title":
                    if let f = v.first { let t = trimQuotes(DataChars.trim(f)); title = t.isEmpty ? nil : t } else { title = nil }
                default: break
                }
            }
            text = rest
        } else {
            let lines = DataChars.splitLines(text)
            var n = 0
            while n < lines.count && DataText.matches(prop, lines[n]) { n += 1 }
            if n > 0 {
                for i in 0..<n {
                    let m = DataText.first(prop, lines[i])!
                    let v = DataText.group(m, 2, lines[i]) ?? ""
                    switch (DataText.group(m, 1, lines[i]) ?? "").lowercased() {
                    case "created", "date": created = created ?? parseDate(v)
                    case "modified", "updated": modified = modified ?? parseDate(v)
                    case "tags": addTags(v.replacingOccurrences(of: "[[", with: " ").replacingOccurrences(of: "]]", with: " "))
                    case "title": let t = DataChars.trim(v); title = t.isEmpty ? nil : t
                    default: break
                    }
                }
                text = Array(lines.dropFirst(n).drop(while: { DataChars.trim($0).isEmpty })).joined(separator: "\n")
            }
        }
        var body = text.hasPrefix("\n") ? String(text.dropFirst()) : text
        let have = Set(NoteText.tags(body))
        let missing = tags.filter { !have.contains($0) }
        if !missing.isEmpty {
            var trimmed = body
            while trimmed.hasSuffix("\n") { trimmed.removeLast() }
            body = trimmed + (DataChars.trim(body).isEmpty ? "" : "\n\n") + missing.map { "#" + $0 }.joined(separator: " ") + "\n"
        }
        let name = DataChars.trim(stem(path))
        var meta: [String: String] = [:]
        let wanted = title ?? ((!name.isEmpty && NoteText.title(body).caseInsensitiveCompare(name) != .orderedSame) ? name : nil)
        if let w = wanted { meta[NoteFormat.keyTitle] = w }
        return Parsed(body: body, meta: meta, created: created, modified: modified)
    }

    private static func frontMatter(_ text: String) -> ([(String, [String])], String)? {
        guard text.hasPrefix("---\n") else { return nil }
        let lines = DataChars.splitLines(text)
        let upper = min(maxFmLines, lines.count)
        guard upper > 1, let close = (1..<upper).first(where: { let t = DataChars.trimEnd(lines[$0]); return t == "---" || t == "..." }) else { return nil }
        var props: [(String, [String])] = []
        for i in 1..<close {
            let line = lines[i]
            if DataChars.trim(line).isEmpty { continue }
            if let m = DataText.first(fmItem, line) {
                if !props.isEmpty { props[props.count - 1].1.append(trimQuotes(DataChars.trim(DataText.group(m, 1, line) ?? ""))) }
                continue
            }
            guard let colon = line.firstIndex(of: ":"), colon != line.startIndex, line.first != " " else { continue }
            let v = trimQuotes(DataChars.trim(String(line[line.index(after: colon)...])))
            props.append((DataChars.trim(String(line[..<colon])), v.isEmpty ? [] : [v]))
        }
        var rest = Array(lines.dropFirst(close + 1))
        if let f = rest.first, f.isEmpty { rest.removeFirst() }
        return (props, rest.joined(separator: "\n"))
    }

    private static let dateRe = DataText.regex(
        "^(\\d+)-(\\d{1,2})-(\\d{1,2})(?:([T ])(\\d{1,2}):(\\d{1,2})(?::(\\d{1,2})(?:\\.(\\d{1,3}))?)?([+-]\\d{2}:\\d{2})?)?$")

    /// Same accepted shapes as the Android SimpleDateFormat list (UTC unless an offset is given).
    public static func parseDate(_ raw: String?) -> Int64? {
        guard let raw else { return nil }
        let s = trimQuotes(DataChars.trim(raw))
        if s.isEmpty { return nil }
        let z = s.hasSuffix("Z") ? String(s.dropLast()) + "+00:00" : s
        guard let m = DataText.first(dateRe, z) else { return nil }
        func g(_ i: Int) -> String? { DataText.group(m, i, z) }
        let sep = g(4), sec = g(7), ms = g(8), zone = g(9)
        let shapeOk: Bool
        switch (sep, sec != nil, ms != nil, zone != nil) {
        case (nil, false, false, false): shapeOk = true                 // yyyy-MM-dd
        case ("T"?, true, false, true), ("T"?, true, true, true): shapeOk = true
        case ("T"?, true, false, false), ("T"?, false, false, false): shapeOk = true
        case (" "?, true, false, false), (" "?, false, false, false): shapeOk = true
        default: shapeOk = false
        }
        guard shapeOk, let y = Int64(g(1)!), let mo = Int64(g(2)!), let d = Int64(g(3)!) else { return nil }
        let hh = Int64(g(5) ?? "0") ?? 0, mi = Int64(g(6) ?? "0") ?? 0, ss = Int64(sec ?? "0") ?? 0, msv = Int64(ms ?? "0") ?? 0
        guard (1...12).contains(mo), d >= 1, d <= daysIn(y, mo), hh < 24, mi < 60, ss < 60 else { return nil }
        var off: Int64 = 0
        if let zone {
            let sign: Int64 = zone.hasPrefix("-") ? -1 : 1
            let zh = Int64(zone.dropFirst().prefix(2))!, zm = Int64(zone.suffix(2))!
            guard zh <= 23, zm <= 59 else { return nil }
            off = sign * (zh * 3600 + zm * 60) * 1000
        }
        let days = daysFromCivil(y, mo, d)
        return days * 86_400_000 + hh * 3_600_000 + mi * 60_000 + ss * 1000 + msv - off
    }
    private static func daysIn(_ y: Int64, _ m: Int64) -> Int64 {
        switch m {
        case 2: return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0 ? 29 : 28
        case 4, 6, 9, 11: return 30
        default: return 31
        }
    }
    static func daysFromCivil(_ y0: Int64, _ m: Int64, _ d: Int64) -> Int64 {
        let y = m <= 2 ? y0 - 1 : y0
        let era = (y >= 0 ? y : y - 399) / 400
        let yoe = y - era * 400
        let doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    public struct Entry: Equatable {
        public let path: String
        public let result: NoteImport.Result
        public init(path: String, result: NoteImport.Result) { self.path = path; self.result = result }
    }

    public static func readZip(_ data: Data) throws -> [Entry] {
        let zip = try DataZipReader(data)
        var out: [Entry] = []
        var total: Int64 = 0
        for e in zip.entries {
            if out.count >= maxFiles { break }
            let path = e.name.replacingOccurrences(of: "\\", with: "/")
            if e.isDirectory || !isNoteFile(path) { continue }
            var tooBig = false
            var bytes: [UInt8] = []
            do { bytes = try zip.read(e, limit: NoteImport.maxBytes) } catch DataInflateError.tooLarge { tooBig = true }
            total += Int64(tooBig ? NoteImport.maxBytes + 1 : bytes.count)
            if total > maxTotalBytes { break }
            out.append(Entry(path: path, result: tooBig ? .refused("too large") : NoteImport.decode(bytes)))
        }
        return out
    }

    public struct Summary: Equatable { public let imported: Int, skipped: Int }

    public static func importAll(_ store: NoteStore, _ files: [Entry]) -> Summary {
        var existing = Set(store.list().map { [$0.displayTitle, DataChars.trim($0.body)] })
        var imported = 0, skipped = 0
        var parsed: [(String, Parsed)] = []
        for f in files {
            if case .ok(let text) = f.result { parsed.append((f.path, parseMarkdown(f.path, text))) } else { skipped += 1 }
        }
        parsed.sort { a, b in
            let ca = a.1.created ?? Int64.max, cb = b.1.created ?? Int64.max
            return ca != cb ? ca < cb : DataSort.javaLess(a.0, b.0)
        }
        for (_, p) in parsed {
            let title = p.meta[NoteFormat.keyTitle] ?? NoteText.title(p.body)
            if !existing.insert([title.isEmpty ? "Untitled" : title, DataChars.trim(p.body)]).inserted { skipped += 1; continue }
            if (try? store.create(p.body, meta: p.meta, createdAt: p.created, modifiedAt: p.modified)) != nil { imported += 1 } else { skipped += 1 }
        }
        return Summary(imported: imported, skipped: skipped)
    }
}

/// Export/import file plumbing for the app (zip, folder tree). Kotlin source: NoteExportIo.kt
/// (Storage Access Framework calls adapted to file URLs from UIDocumentPicker).
public enum NoteExportIo {
    private static let maxDepth = 8

    public enum ImportResult: Equatable { case done(NoteVaultImport.Summary), nothing, failed(String) }

    public static func files(_ format: NoteExport.Format, store: NoteStore = .shared) -> [NoteExport.ExportFile] {
        let notes = store.list()
        return NoteExport.export(format, notes, canvas: CanvasReconcile.apply(store.loadCanvas(), notes).0)
    }

    public static func zipName(_ format: NoteExport.Format) -> String {
        switch format {
        case .obsidian: return "Clackpad-obsidian-vault.zip"
        case .logseq: return "Clackpad-logseq-graph.zip"
        case .markdown: return "Clackpad-notes.zip"
        }
    }

    /// Writes the zip to a temp file for sharing; returns its URL.
    public static func shareFile(_ format: NoteExport.Format, _ files: [NoteExport.ExportFile]) -> URL? {
        let dir = AppGroup.directory(.cache).appendingPathComponent("exports", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let f = dir.appendingPathComponent(zipName(format))
        return (try? NoteExport.zip(files).write(to: f, options: .atomic)) != nil ? f : nil
    }

    /// Writes files under `root`, replacing same-named files. Returns how many were written.
    @discardableResult
    public static func writeTree(_ root: URL, _ files: [NoteExport.ExportFile]) -> Int {
        var written = 0
        for f in files {
            let url = root.appendingPathComponent(f.path)
            do {
                try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                try Data(f.bytes).write(to: url, options: .atomic)
                written += 1
            } catch { continue }
        }
        return written
    }

    public static func importZip(_ data: Data, store: NoteStore = .shared) -> ImportResult {
        do {
            let entries = try NoteVaultImport.readZip(data)
            return entries.isEmpty ? .nothing : .done(NoteVaultImport.importAll(store, entries))
        } catch {
            return .failed("read")
        }
    }

    public static func importTree(_ root: URL, store: NoteStore = .shared) -> ImportResult {
        var out: [NoteVaultImport.Entry] = []
        var total: Int64 = 0
        var stop = false
        func walk(_ dir: URL, _ prefix: String, _ depth: Int) {
            if depth > maxDepth || out.count >= NoteVaultImport.maxFiles || stop { return }
            let names = ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).sorted(by: DataSort.javaLess)
            for name in names {
                if stop { return }
                if name.hasPrefix(".") { continue }
                let url = dir.appendingPathComponent(name)
                let path = prefix + name
                if DataFiles.isDir(url) { walk(url, path + "/", depth + 1); continue }
                if !NoteVaultImport.isNoteFile(path) || out.count >= NoteVaultImport.maxFiles { continue }
                let size = DataFiles.size(url)
                if size > Int64(NoteImport.maxBytes) { out.append(.init(path: path, result: .refused("too large"))); continue }
                total += size
                if total > NoteVaultImport.maxTotalBytes { stop = true; return }
                out.append(.init(path: path, result: NoteImport.read(url)))
            }
        }
        walk(root, "", 0)
        return out.isEmpty ? .nothing : .done(NoteVaultImport.importAll(store, out))
    }
}

/// Kotlin source: NoteLinkChips.kt (`LinkChip`).
public struct LinkChip: Equatable {
    public let label: String
    public let desc: String
    public let stub: Bool
    public let noteId: String?
    public let stubTitle: String?
}

/// Kotlin source: NoteLinkChips.kt (`LinkChips`).
public enum LinkChips {
    public static func build(_ index: NoteIndex, _ note: Note) -> [LinkChip] {
        var chips: [LinkChip] = []
        for t in index.outgoing(note) {
            chips.append(LinkChip(label: "→ " + t.title, desc: "Links to \(t.title)", stub: t.note == nil,
                                  noteId: t.note?.id, stubTitle: t.note == nil ? t.title : nil))
        }
        for n in index.incoming(note) {
            chips.append(LinkChip(label: "← " + n.displayTitle, desc: "Linked from \(n.displayTitle)", stub: false, noteId: n.id, stubTitle: nil))
        }
        return chips
    }
}

/// Kotlin source: NoteLinkChips.kt (`ChangeGate`).
public final class ChangeGate {
    private var last = Int64.min
    public init() {}
    public func changed(_ stamp: Int64) -> Bool {
        if stamp == last { return false }
        last = stamp
        return true
    }
}

/// Kotlin source: JotCapture.kt (`JotOutcome`).
public enum JotOutcome: Equatable {
    case saved(noteId: String, title: String, cleared: Bool)
    case empty, blocked, failed, unavailable
}

/// Quick "jot this field into a note" helpers. Kotlin source: JotCapture.kt.
public enum JotCapture {
    public static let fieldReadMax = 100_000
    public static let prefClearField = "jot_clear_field"
    public static let jotBufferMax = 2000

    /// Private mode, a never-learn field or a sensitive field blocks capture (FieldInfo.isPrivate).
    public static func blocked(privateMode: Bool, neverLearnField: Bool, sensitiveField: Bool) -> Bool {
        privateMode || neverLearnField || sensitiveField
    }
    public static func blocked(_ field: FieldInfo, privateMode: Bool = false, neverLearnField: Bool = false) -> Bool {
        blocked(privateMode: privateMode, neverLearnField: neverLearnField, sensitiveField: field.isPrivate)
    }

    public static func pickText(selected: String?, before: String?, after: String?) -> String {
        let sel = selected ?? ""
        let raw = DataChars.trim(sel).isEmpty ? (before ?? "") + (after ?? "") : sel
        return normalize(raw)
    }

    public static func normalize(_ text: String) -> String { DataChars.trim(NoteImport.normalizeNewlines(text)) }

    public static func confirmTitle(_ note: Note, max: Int = 28) -> String {
        let t = note.displayTitle
        return DataText.len(t) <= max ? t : DataChars.trimEnd(DataText.take(t, max)) + "…"
    }

    /// Saves the picked text as a note (the keyboard's Jot action).
    public static func capture(selected: String?, before: String?, after: String?, field: FieldInfo,
                               privateMode: Bool = false, neverLearnField: Bool = false,
                               clearField: Bool = false, store: NoteStore = .shared) -> JotOutcome {
        if blocked(field, privateMode: privateMode, neverLearnField: neverLearnField) { return .blocked }
        let text = pickText(selected: selected, before: before, after: after)
        if text.isEmpty { return .empty }
        guard let note = (try? store.create(text)) ?? nil else { return .failed }
        return .saved(noteId: note.id, title: confirmTitle(note), cleared: clearField)
    }
}

/// Layout of the jot confirmation strip buttons. Kotlin source: JotStripMath.kt.
public enum JotStripMath {
    public static let minHDp: Float = 44, hDp: Float = 48, minWDp: Float = 72, padDp: Float = 14, gapDp: Float = 10
    public static let fontDp: Float = 14, edgeDp: Float = 8, minGapDp: Float = 4, minPadDp: Float = 8
    public static let minWFloorDp: Float = 44, minFontScale: Float = 0.7

    public struct Layout {
        public let rects: [DataRect]
        public let fontDu: Float, gapDu: Float, edgeDu: Float, padDu: Float
        public var totalWidth: Float { rects.isEmpty ? 0 : Float(rects.last!.right - rects.first!.left) + 2 * edgeDu }
    }

    public static func buttonWidth(_ textW: Float, _ duPerDp: Float) -> Float { max(minWDp * duPerDp, textW + 2 * padDp * duPerDp) }

    public static func layout(_ labels: [String], band: DataRect, duPerDp: Float, textW: (String) -> Float) -> Layout {
        let edge = edgeDp * duPerDp
        let h = min(hDp * duPerDp, Float(band.height))
        let top = Float(band.top) + (Float(band.height) - h) / 2
        let raw = labels.map(textW)
        let avail = Float(band.width) - 2 * edge
        func widths(_ minW: Float, _ pad: Float, _ fs: Float) -> [Float] { raw.map { max(minW, $0 * fs + 2 * pad) } }
        func fits(_ ws: [Float], _ gap: Float) -> Bool { ws.reduce(0, +) + gap * Float(max(0, ws.count - 1)) <= avail + 0.001 }
        var gap = gapDp * duPerDp, pad = padDp * duPerDp, minW = minWDp * duPerDp, fs: Float = 1
        var ws = widths(minW, pad, fs)
        if !fits(ws, gap) {
            var dp = gapDp
            while dp > minGapDp && !fits(ws, gap) { dp -= 1; gap = max(dp, minGapDp) * duPerDp }
            dp = padDp
            while dp > minPadDp && !fits(ws, gap) { dp -= 1; pad = max(dp, minPadDp) * duPerDp; ws = widths(minW, pad, fs) }
            dp = minWDp
            while dp > minWFloorDp && !fits(ws, gap) { dp -= 4; minW = max(dp, minWFloorDp) * duPerDp; ws = widths(minW, pad, fs) }
            while fs > minFontScale && !fits(ws, gap) { fs = max(fs - 0.05, minFontScale); ws = widths(minW, pad, fs) }
        }
        var x = Float(band.left) + edge
        var out: [DataRect] = []
        for w in ws {
            out.append(DataRect(Double(x), Double(top), Double(x + w), Double(top + h)))
            x += w + gap
        }
        return Layout(rects: out, fontDu: fontDp * duPerDp * fs, gapDu: gap, edgeDu: edge, padDu: pad)
    }

    public static func hitBox(_ r: DataRect, _ duPerDp: Float) -> DataRect {
        let need = Double(minHDp * duPerDp) - r.height
        return need <= 0 ? r : DataRect(r.left, r.top - need, r.right, r.bottom)
    }

    public static func isPrimary(_ label: String) -> Bool { label.hasPrefix("Save") }
}
