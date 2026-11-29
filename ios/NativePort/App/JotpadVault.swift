import Foundation

enum JotpadVault {
    enum Format: String, CaseIterable {
        case markdown = "Plain Markdown"
        case obsidian = "Obsidian"
        case logseq = "Logseq"
    }

    struct Note {
        let title: String
        let body: String
        let created: Date?
        let modified: Date?
    }

    private static let wiki = try! NSRegularExpression(pattern: #"\[\[([^\[\]\n|]+)(?:\|([^\[\]\n]+))?\]\]"#)
    private static let tag = try! NSRegularExpression(pattern: #"^[\p{L}\p{N}_-]{1,40}$"#)
    private static let blockedFilenameCharacters = CharacterSet(charactersIn: "\\/:*?\"<>|#^[]").union(.controlCharacters)

    static func read(_ url: URL) throws -> [Note] {
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .isRegularFileKey, .isSymbolicLinkKey]
        if try url.resourceValues(forKeys: keys).isDirectory != true {
            let bytes = try readFile(url, limit: VaultArchive.totalLimit + 4 * 1_024 * 1_024)
            return importNotes(try VaultArchive.decode(bytes))
        }
        guard let files = FileManager.default.enumerator(at: url, includingPropertiesForKeys: Array(keys),
                                                         options: [.skipsHiddenFiles, .skipsPackageDescendants]) else {
            throw CocoaError(.fileReadNoSuchFile)
        }
        var entries: [VaultArchive.Entry] = []
        var total = 0
        for case let file as URL in files {
            let path = String(file.path.dropFirst(url.path.count + (url.path.hasSuffix("/") ? 0 : 1)))
            let values = try file.resourceValues(forKeys: keys)
            if values.isSymbolicLink == true {
                files.skipDescendants()
                continue
            }
            guard values.isRegularFile == true, VaultArchive.isNotePath(path) else { continue }
            guard entries.count < VaultArchive.entryLimit else { throw VaultArchive.Failure.limits }
            let bytes = try readFile(file, limit: min(VaultArchive.fileLimit, VaultArchive.totalLimit - total))
            total += bytes.count
            entries.append(VaultArchive.Entry(path: path, contents: bytes))
        }
        return importNotes(entries.sorted { $0.path < $1.path })
    }

    private static func readFile(_ url: URL, limit: Int) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let data = try handle.read(upToCount: limit + 1) ?? Data()
        guard data.count <= limit else { throw VaultArchive.Failure.limits }
        return data
    }

    static func export(_ notes: [JotpadNote], placements: [String: JotpadPlacement], as format: Format) throws -> Data {
        let ordered = notes.sorted { ($0.created, $0.id) < ($1.created, $1.id) }
        var names = Set<String>()
        var files: [String: String] = [:]
        var targets: [String: String] = [:]
        for note in ordered {
            let base = filename(note.title)
            var candidate = base
            var suffix = 2
            while !names.insert(candidate.lowercased()).inserted {
                candidate = base + " \(suffix)"
                suffix += 1
            }
            files[note.id] = candidate
            let key = JotpadText.key(note.title)
            if targets[key] == nil { targets[key] = note.id }
        }

        let iso = ISO8601DateFormatter()
        var journals: [String: [String]] = [:]
        var entries: [VaultArchive.Entry] = []
        for note in ordered {
            guard let name = files[note.id] else { continue }
            let body = rewrite(note.markdown, names: files, targets: targets, format: format)
            let made = iso.string(from: note.created)
            let changed = iso.string(from: note.modified)
            let tags = note.tags
            let path: String
            let text: String
            switch format {
            case .markdown:
                path = name + ".md"
                text = body
            case .obsidian:
                path = name + ".md"
                let tagsYAML = tags.isEmpty ? "" : "tags:\n" + tags.map { "  - " + $0 + "\n" }.joined()
                text = "---\ncreated: \(made)\nmodified: \(changed)\n\(tagsYAML)---\n" + body
            case .logseq:
                path = "pages/" + name + ".md"
                let tagsProperty = tags.isEmpty ? "" : "tags:: " + tags.map { "[[" + $0 + "]]" }.joined(separator: ", ") + "\n"
                text = "created:: \(made)\nmodified:: \(changed)\n" + tagsProperty + "\n" + logseqBlocks(body)
                journals[String(made.prefix(10)).replacingOccurrences(of: "-", with: "_"), default: []].append(name)
            }
            entries.append(VaultArchive.Entry(path: path, contents: Data(text.utf8)))
        }
        if format == .obsidian {
            let canvas = try canvasJSON(ordered, files: files, targets: targets, placements: placements)
            entries.append(VaultArchive.Entry(path: "Clackpad.canvas", contents: canvas))
        }
        if format == .logseq {
            for day in journals.keys.sorted() {
                let body = "clackpad-index:: true\n" + journals[day, default: []].map { "- [[\($0)]]\n" }.joined()
                entries.append(VaultArchive.Entry(path: "journals/" + day + ".md", contents: Data(body.utf8)))
            }
        }
        return try VaultArchive.encode(entries)
    }

    static func importNotes(_ entries: [VaultArchive.Entry]) -> [Note] {
        return entries.compactMap { entry in
            guard let text = decodeText(entry.contents) else { return nil }
            let journal = entry.path.hasPrefix("journals/")
            if journal, text.hasPrefix("clackpad-index:: true\n") { return nil }
            var lines = text.components(separatedBy: "\n")
            var fields: [String: String] = [:]
            var tags: [String] = []
            if lines.first == "---", let close = lines.dropFirst().prefix(100).firstIndex(of: "---") {
                var tagList = false
                for line in lines[1..<close] {
                    let trimmed = line.trimmingCharacters(in: .whitespaces)
                    if tagList, trimmed.hasPrefix("- ") {
                        tags.append(String(trimmed.dropFirst(2)))
                    } else {
                        tagList = false
                        let pieces = line.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
                        if pieces.count == 2 {
                            let key = pieces[0].lowercased()
                            fields[key] = String(pieces[1])
                            tagList = key == "tags" || key == "tag"
                        }
                    }
                }
                lines.removeFirst(close + 1)
            } else if journal || entry.path.hasPrefix("pages/") {
                while let line = lines.first, let separator = line.range(of: "::") {
                    fields[String(line[..<separator.lowerBound]).lowercased()] = String(line[separator.upperBound...])
                    lines.removeFirst()
                }
                lines = lines.map { line in
                    if line.hasPrefix("- ") || line.hasPrefix("  ") { return String(line.dropFirst(2)) }
                    return line
                }
            }
            let basename = ((entry.path as NSString).lastPathComponent as NSString).deletingPathExtension
            let title = value(fields["title"]) ?? basename
            guard !title.isEmpty else { return nil }
            var body = lines.joined(separator: "\n").trimmingCharacters(in: .newlines)
            if JotpadText.key(JotpadText.title(body) ?? "") != JotpadText.key(title) {
                body = "# " + title + "\n\n" + body
            }
            if let field = fields["tags"] ?? fields["tag"] {
                tags += field.components(separatedBy: ",")
            }
            var known = Set(JotpadText.tags(body))
            let added = tags.compactMap { raw -> String? in
                guard let tagText = value(raw)?.trimmingCharacters(in: CharacterSet(charactersIn: "#[] \"'")),
                      tagText.contains(where: \.isLetter),
                      tag.firstMatch(in: tagText, range: NSRange(tagText.startIndex..., in: tagText)) != nil,
                      known.insert(tagText.lowercased()).inserted else { return nil }
                return "#" + tagText.lowercased()
            }
            if !added.isEmpty { body += "\n\n" + added.joined(separator: " ") }
            return Note(title: title, body: body,
                        created: date(fields["created"] ?? fields["date"]),
                        modified: date(fields["modified"] ?? fields["updated"]))
        }
    }

    static func decodeText(_ data: Data) -> String? {
        let hasWideBOM = data.starts(with: [0xff, 0xfe]) || data.starts(with: [0xfe, 0xff])
        guard let text = String(data: data, encoding: hasWideBOM ? .utf16 : .utf8), !text.contains("\0") else { return nil }
        return String(text.drop(while: { $0 == "\u{feff}" })).replacingOccurrences(of: "\r\n", with: "\n")
    }

    private static func value(_ string: String?) -> String? {
        guard let string else { return nil }
        let result = string.trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: "\"'")))
        return result.isEmpty ? nil : result
    }

    private static func date(_ raw: String?) -> Date? {
        guard let raw = value(raw) else { return nil }
        let iso = ISO8601DateFormatter()
        if let date = iso.date(from: raw) { return date }
        iso.formatOptions = [.withFullDate]
        return iso.date(from: raw)
    }

    private static func filename(_ title: String) -> String {
        let withoutExtension = title.replacingOccurrences(of: #"(?i)\.(markdown|md|txt)$"#, with: "", options: .regularExpression)
        let cleaned = withoutExtension.components(separatedBy: blockedFilenameCharacters).joined(separator: " ")
            .split(whereSeparator: \.isWhitespace).joined(separator: " ")
            .trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        let limited = String(cleaned.prefix(100))
        if limited.range(of: #"(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)"#, options: .regularExpression) != nil {
            return "_" + limited
        }
        return limited.isEmpty ? "Untitled" : limited
    }

    private static func rewrite(_ body: String, names: [String: String], targets: [String: String], format: Format) -> String {
        var fenced = false
        return body.components(separatedBy: "\n").map { line in
            if line.trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                fenced.toggle()
                return line
            }
            guard !fenced else { return line }
            let pieces = line.components(separatedBy: "`")
            return pieces.enumerated().map { index, source in
                guard index.isMultiple(of: 2) else { return source }
                let rewritten = NSMutableString(string: source)
                for match in wiki.matches(in: source, range: NSRange(source.startIndex..., in: source)).reversed() {
                    guard let target = Range(match.range(at: 1), in: source),
                          let id = targets[JotpadText.key(String(source[target]))], let name = names[id] else { continue }
                    let alias = Range(match.range(at: 2), in: source).map { String(source[$0]) }
                    let shown = alias ?? String(source[target])
                    if format == .logseq {
                        if name != shown { rewritten.replaceCharacters(in: match.range, with: "[\(shown)]([[\(name)]])") }
                    } else if name != source[target] {
                        rewritten.replaceCharacters(in: match.range, with: "[[\(name)|\(shown)]]")
                    }
                }
                return rewritten as String
            }.joined(separator: "`")
        }.joined(separator: "\n")
    }

    private static func logseqBlocks(_ body: String) -> String {
        var nextBlock = true
        var fenced = false
        var result: [String] = []
        for line in body.components(separatedBy: "\n") {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty, !fenced { nextBlock = true; continue }
            let list = !fenced && (trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") || trimmed.hasPrefix("+ "))
            if list {
                result.append("- " + trimmed.dropFirst(2))
            } else {
                result.append((nextBlock ? "- " : "  ") + line)
            }
            if trimmed.hasPrefix("```") { fenced.toggle() }
            nextBlock = list
        }
        return result.joined(separator: "\n") + "\n"
    }

    private static func canvasJSON(_ notes: [JotpadNote], files: [String: String], targets: [String: String],
                                   placements: [String: JotpadPlacement]) throws -> Data {
        var nodes: [[String: Any]] = []
        var edges: [[String: String]] = []
        let visible = Set(notes.filter { placements[$0.id]?.hidden != true }.map(\.id))
        for (index, note) in notes.enumerated() {
            guard visible.contains(note.id), let name = files[note.id] else { continue }
            let layout = placements[note.id] ?? JotpadPlacement(x: 105 + Double(index % 4) * 218,
                                                                y: 132 + Double(index / 4) * 264, color: index % 6)
            let width = layout.isPage ? 200 : 150
            let height = layout.isPage ? 250 : 150
            nodes.append(["id": note.id, "type": "file", "file": name + ".md",
                          "x": Int(layout.x) - width / 2, "y": Int(layout.y) - height / 2,
                          "width": width, "height": height, "color": String(1 + abs(layout.color % 6))])
            for title in note.links {
                guard let target = targets[JotpadText.key(title)], target != note.id, visible.contains(target) else { continue }
                edges.append(["id": "edge-" + String(edges.count), "fromNode": note.id, "toNode": target,
                              "fromSide": "right", "toSide": "left", "toEnd": "arrow"])
            }
        }
        return try JSONSerialization.data(withJSONObject: ["nodes": nodes, "edges": edges], options: [.sortedKeys])
    }
}
