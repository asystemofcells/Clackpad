import Foundation

struct ClipboardShelf: Codable {
    struct Clip: Codable, Identifiable {
        let id: UUID
        let text: String
        let created: Date
        var pinned: Bool
    }

    enum Expiry: String, Codable, CaseIterable {
        case oneHour = "1 hour", oneDay = "24 hours", oneWeek = "7 days", never = "Never"

        var interval: TimeInterval? {
            switch self {
            case .oneHour: return 3_600
            case .oneDay: return 86_400
            case .oneWeek: return 604_800
            case .never: return nil
            }
        }
    }

    static let maxLength = 16_384
    private static let maxItems = 50
    var clips: [Clip] = []
    var expiry = Expiry.oneDay

    mutating func add(_ text: String, at date: Date = Date()) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              text.utf8.count <= Self.maxLength else { return }
        prune(at: date)
        let duplicate = clips.first { $0.text == text }
        clips.removeAll { $0.text == text }
        clips.insert(Clip(id: duplicate?.id ?? UUID(), text: text, created: date, pinned: duplicate?.pinned ?? false), at: 0)
        if clips.count > Self.maxItems, let index = clips.lastIndex(where: { !$0.pinned }) {
            clips.remove(at: index)
        }
    }

    mutating func prune(at date: Date = Date()) {
        if let interval = expiry.interval {
            clips.removeAll { !$0.pinned && date.timeIntervalSince($0.created) >= interval }
        }
    }

    static func load() -> Self {
        guard let url = file(), let data = try? Data(contentsOf: url), data.count < 4 * 1024 * 1024,
              var shelf = try? JSONDecoder().decode(Self.self, from: data) else { return Self() }
        shelf.prune()
        return shelf
    }

    func save() throws {
        guard let url = Self.file() else { throw CocoaError(.fileNoSuchFile) }
        try JSONEncoder().encode(self).write(to: url, options: .atomic)
    }

    private static func file() -> URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.xyz.mdhv.clackpad.ios")?
            .appendingPathComponent("ClipboardShelf.json")
    }
}
