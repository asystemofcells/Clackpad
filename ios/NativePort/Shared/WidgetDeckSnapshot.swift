import Foundation

struct WidgetDeckSnapshot: Codable {
    struct Card: Codable {
        let word: String?
        let due: Date
        let box: Int
    }

    let cards: [Card]
    static let empty = WidgetDeckSnapshot(cards: [])
    static let group = "group.xyz.mdhv.clackpad.ios"

    static func load() -> Self {
        guard let url = url(), let data = try? Data(contentsOf: url),
              let snapshot = try? JSONDecoder().decode(Self.self, from: data) else { return .empty }
        return snapshot
    }

    func save() throws {
        guard let url = Self.url() else { throw CocoaError(.fileNoSuchFile) }
        try JSONEncoder().encode(self).write(to: url, options: .atomic)
    }

    private static func url() -> URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)?
            .appendingPathComponent("WordbookWidget.json")
    }
}
