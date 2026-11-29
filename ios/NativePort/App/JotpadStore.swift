import Combine
import Foundation

struct JotpadNote: Identifiable {
    let id: String
    let created: Date
    let modified: Date
    let markdown: String
    let importedTitle: String?

    var title: String { importedTitle ?? JotpadText.title(markdown) ?? "Untitled" }
    var snippet: String { JotpadText.snippet(markdown) }
    var tags: [String] { JotpadText.tags(markdown) }
    var links: [String] { JotpadText.links(markdown) }
}

enum JotpadText {
    private static let heading = try! NSRegularExpression(pattern: #"^#{1,6}\s+"#)
    private static let inlineCode = try! NSRegularExpression(pattern: #"`+[^`]+`+"#)
    private static let wiki = try! NSRegularExpression(pattern: #"\[\[([^\[\]\n]+)\]\]"#)
    private static let hashtag = try! NSRegularExpression(pattern: #"(?:^|[\s(\[{"'])(#([\p{L}\p{N}_-]+))"#)

    static func title(_ body: String) -> String? {
        titleLine(body).map { String($0.text.prefix(80)).trimmingCharacters(in: .whitespaces) }
    }

    static func key(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ").lowercased()
    }

    static func snippet(_ body: String) -> String {
        let lines = body.components(separatedBy: "\n")
        guard let title = titleLine(body) else { return "" }
        let words = lines.dropFirst(title.index + 1).joined(separator: " ").split(whereSeparator: \.isWhitespace)
        let text = words.joined(separator: " ")
        return text.count <= 140 ? text : String(text.prefix(140)) + "…"
    }

    static func links(_ body: String) -> [String] {
        var seen: Set<String> = []
        return captures(wiki, in: withoutCode(body), at: 1).compactMap { capture in
            let title = capture.components(separatedBy: "|")[0]
                .split(whereSeparator: \.isWhitespace).joined(separator: " ")
            guard !title.isEmpty, title.count <= 120, seen.insert(key(title)).inserted else { return nil }
            return title
        }
    }

    static func tags(_ body: String) -> [String] {
        var seen: Set<String> = []
        let text = replacing(wiki, in: withoutCode(body), with: " ")
        return captures(hashtag, in: text, at: 2).compactMap { tag in
            guard tag.count <= 40, tag.contains(where: \.isLetter),
                  seen.insert(tag.lowercased()).inserted else { return nil }
            return tag.lowercased()
        }
    }

    private static func titleLine(_ body: String) -> (index: Int, text: String)? {
        for (index, line) in body.components(separatedBy: "\n").enumerated() {
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            let text = replacing(heading, in: trimmed, with: "").trimmingCharacters(in: .whitespaces)
            if !text.isEmpty, !text.allSatisfy({ $0 == "#" }) { return (index, text) }
        }
        return nil
    }

    private static func withoutCode(_ body: String) -> String {
        var fenced = false
        return body.components(separatedBy: "\n").map { line in
            if line.trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                fenced.toggle()
                return ""
            }
            return fenced ? "" : replacing(inlineCode, in: line, with: " ")
        }.joined(separator: "\n")
    }

    private static func replacing(_ expression: NSRegularExpression, in text: String, with replacement: String) -> String {
        expression.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: replacement)
    }

    private static func captures(_ expression: NSRegularExpression, in text: String, at group: Int) -> [String] {
        expression.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap {
            Range($0.range(at: group), in: text).map { String(text[$0]) }
        }
    }
}

struct JotpadPlacement: Codable {
    var x: Double
    var y: Double
    var color: Int = 0
    var isPage = false
    var hidden = false
}

@MainActor
final class JotpadStore: ObservableObject {
    private let folder: URL
    private let files = FileManager.default
    private let stamp: DateFormatter
    private static let limit = 2 * 1_024 * 1_024
    @Published private(set) var notes: [JotpadNote] = []
    @Published private(set) var placements: [String: JotpadPlacement] = [:]
    @Published var error: String?

    init() {
        folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Jotpad", isDirectory: true)
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyyMMdd-HHmmss"
        stamp = formatter
    }

    private var trash: URL { folder.appendingPathComponent(".trash", isDirectory: true) }
    private var layoutFile: URL { folder.appendingPathComponent(".canvas.json") }

    func load() {
        do {
            try files.createDirectory(at: trash, withIntermediateDirectories: true)
            collectSharedNotes()
            refresh()
            if let data = try? Data(contentsOf: layoutFile),
               let saved = try? JSONDecoder().decode([String: JotpadPlacement].self, from: data) {
                placements = saved.filter {
                    $0.value.x.isFinite && $0.value.y.isFinite && (0...20_000).contains($0.value.x)
                        && (0...20_000).contains($0.value.y)
                }
            }
            let cutoff = Date().addingTimeInterval(-7 * 86_400)
            for entry in try files.contentsOfDirectory(at: trash, includingPropertiesForKeys: [.contentModificationDateKey]) {
                if let date = try? entry.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate,
                   date < cutoff { try? files.removeItem(at: entry) }
            }
        } catch {
            self.error = error.localizedDescription
        }
    }

    func save(_ body: String, editing: JotpadNote?, importedTitle: String? = nil) -> Bool {
        do {
            let proposedTitle = editing?.importedTitle ?? importedTitle
            let title = proposedTitle.map { $0.components(separatedBy: .newlines).joined(separator: " ") }
            let data = Data((title.map { "---\ntitle: \($0)\n---\n\n" } ?? "").appending(body).utf8)
            guard data.count <= Self.limit else { throw NoteError.tooLarge }
            try files.createDirectory(at: folder, withIntermediateDirectories: true)
            let id = editing?.id ?? newID(for: title ?? JotpadText.title(body) ?? "untitled")
            try data.write(to: noteURL(id), options: .atomic)
            refresh()
            return true
        } catch {
            self.error = error.localizedDescription
            return false
        }
    }

    @discardableResult
    func remove(_ note: JotpadNote) -> Bool {
        do {
            try files.createDirectory(at: trash, withIntermediateDirectories: true)
            let destination = trash.appendingPathComponent(note.id + ".md")
            try files.moveItem(at: noteURL(note.id), to: destination)
            try? files.setAttributes([.modificationDate: Date()], ofItemAtPath: destination.path)
            refresh()
            return true
        } catch {
            self.error = error.localizedDescription
            return false
        }
    }

    func restore(_ note: JotpadNote) {
        do {
            try files.moveItem(at: trash.appendingPathComponent(note.id + ".md"), to: noteURL(note.id))
            refresh()
        } catch {
            self.error = error.localizedDescription
        }
    }

    func importFile(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do {
            let file = try FileHandle(forReadingFrom: url)
            defer { try? file.close() }
            let data = try file.read(upToCount: Self.limit + 1) ?? Data()
            guard data.count <= Self.limit else { throw NoteError.tooLarge }
            guard let body = JotpadVault.decodeText(data) else { throw NoteError.invalidText }
            _ = save(body, editing: nil, importedTitle: url.lastPathComponent)
        } catch {
            self.error = error.localizedDescription
        }
    }

    func importVault(_ url: URL) async -> Int? {
        do {
            let incoming = try await Task.detached(priority: .userInitiated) {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                return try JotpadVault.read(url)
            }.value
            var seen = Set(notes.map { VaultIdentity(title: JotpadText.key($0.title),
                                                     body: $0.markdown.trimmingCharacters(in: .newlines)) })
            var inserted = 0
            defer { refresh() }
            for note in incoming {
                let identity = VaultIdentity(title: JotpadText.key(note.title), body: note.body)
                guard seen.insert(identity).inserted else { continue }
                let data = Data(note.body.utf8)
                guard data.count <= Self.limit else { throw NoteError.tooLarge }
                let id = newID(for: note.title, created: note.created ?? Date())
                let file = noteURL(id)
                try data.write(to: file, options: .atomic)
                if let modified = note.modified {
                    try files.setAttributes([.modificationDate: modified], ofItemAtPath: file.path)
                }
                inserted += 1
            }
            return inserted
        } catch {
            self.error = error.localizedDescription
            return nil
        }
    }

    private struct VaultIdentity: Hashable {
        let title: String
        let body: String
    }

    func updatePlacement(_ placement: JotpadPlacement, for note: JotpadNote) {
        var updated = placements
        updated[note.id] = placement
        savePlacements(updated)
    }

    func showAllCards() {
        var updated = placements
        for id in updated.keys { updated[id]?.hidden = false }
        savePlacements(updated)
    }

    private func savePlacements(_ updated: [String: JotpadPlacement]) {
        do {
            try JSONEncoder().encode(updated).write(to: layoutFile, options: .atomic)
            placements = updated
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func noteURL(_ id: String) -> URL { folder.appendingPathComponent(id + ".md") }

    private func collectSharedNotes() {
        for input in JotpadInboxItem.pending {
            do {
                let handle = try FileHandle(forReadingFrom: input)
                defer { try? handle.close() }
                let maxEnvelope = 6 * JotpadInboxItem.maxBytes
                guard let data = try handle.read(upToCount: maxEnvelope + 1), data.count <= maxEnvelope else { continue }
                let item = try JSONDecoder().decode(JotpadInboxItem.self, from: data)
                guard item.text.utf8.count <= JotpadInboxItem.maxBytes else { continue }
                let id = stamp.string(from: item.received) + "-share-" + item.id.uuidString.lowercased()
                let url = noteURL(id)
                if !files.fileExists(atPath: url.path) {
                    try Data(item.text.utf8).write(to: url, options: .atomic)
                }
                try files.removeItem(at: input)
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func newID(for title: String, created: Date = Date()) -> String {
        let words = title.lowercased().split { !$0.isLetter && !$0.isNumber }
        let slug = String(words.joined(separator: "-").prefix(40))
        let base = stamp.string(from: created) + "-" + (slug.isEmpty ? "untitled" : slug)
        var id = base
        var suffix = 2
        while files.fileExists(atPath: noteURL(id).path) || files.fileExists(atPath: trash.appendingPathComponent(id + ".md").path) {
            id = base + "-\(suffix)"
            suffix += 1
        }
        return id
    }

    private func refresh() {
        let urls = (try? files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil, options: .skipsHiddenFiles)) ?? []
        notes = urls.filter { $0.pathExtension == "md" }.compactMap { url in
            let id = url.deletingPathExtension().lastPathComponent
            guard let date = stamp.date(from: String(id.prefix(15))),
                  let contents = try? String(contentsOf: url, encoding: .utf8) else { return nil }
            let modified = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? date
            let header = contents.components(separatedBy: "\n")
            if header.count >= 4, header[0] == "---", header[1].hasPrefix("title: "),
               header[2] == "---", header[3].isEmpty {
                return JotpadNote(id: id, created: date, modified: modified, markdown: header.dropFirst(4).joined(separator: "\n"),
                                  importedTitle: String(header[1].dropFirst(7)))
            }
            return JotpadNote(id: id, created: date, modified: modified, markdown: contents, importedTitle: nil)
        }.sorted { ($0.created, $0.id) > ($1.created, $1.id) }
    }

    private enum NoteError: LocalizedError {
        case tooLarge, invalidText
        var errorDescription: String? {
            switch self {
            case .tooLarge: return "The note exceeds 2 MB."
            case .invalidText: return "Choose a UTF-8 or UTF-16 text file."
            }
        }
    }
}
