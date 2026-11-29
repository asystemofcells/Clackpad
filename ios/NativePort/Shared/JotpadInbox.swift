import Foundation

struct JotpadInboxItem: Codable {
    let id: UUID
    let received: Date
    let text: String

    static let maxBytes = 2 * 1024 * 1024

    static func enqueue(_ text: String) throws {
        guard text.utf8.count <= maxBytes, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw CocoaError(.fileWriteInapplicableStringEncoding)
        }
        guard let directory else { throw CocoaError(.fileNoSuchFile) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let item = JotpadInboxItem(id: UUID(), received: Date(), text: text)
        try JSONEncoder().encode(item).write(to: directory.appendingPathComponent(item.id.uuidString + ".json"), options: .atomic)
    }

    static var pending: [URL] {
        guard let directory else { return [] }
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files.filter { $0.pathExtension == "json" }
    }

    private static var directory: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.xyz.mdhv.clackpad.ios.jotpad")?
            .appendingPathComponent("JotpadInbox", isDirectory: true)
    }
}
