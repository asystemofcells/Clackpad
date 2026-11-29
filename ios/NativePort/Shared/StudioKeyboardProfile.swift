import Foundation

struct StudioKeyboardProfile: Codable, Equatable {
    let layout: String?
    let primaryColor: String?
    let accentColor: String?
    let cursorStyle: String?
    let cursorSensitivity: Double?
    let suggestions: Bool?
    let autocapitalization: Bool?
    let autocorrection: Bool?
    let correctionStrength: String?
    let doubleSpace: Bool?
    let autoPair: Bool?

    private static let groupIdentifier = "group.xyz.mdhv.clackpad.ios"

    private enum CodingKeys: String, CodingKey {
        case layout
        case primaryColor = "primary_color"
        case accentColor = "glow_color"
        case cursorStyle = "port_cursor"
        case cursorSensitivity = "pad_sens"
        case suggestions = "sugg_row"
        case autocapitalization = "autocap_on"
        case autocorrection = "autocorrect_on"
        case correctionStrength = "ac_strength"
        case doubleSpace = "dblspace_on"
        case autoPair = "auto_pair"
    }

    private struct ProfileUnavailable: Error {}

    static func load() -> Self? {
        guard let url = sharedURL(),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: data)
    }

    func save() throws {
        guard let url = Self.sharedURL() else { throw ProfileUnavailable() }
        try JSONEncoder().encode(self).write(to: url, options: .atomic)
    }

    private static func sharedURL() -> URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: groupIdentifier)?
            .appendingPathComponent("StudioKeyboardProfile.json", isDirectory: false)
    }
}
