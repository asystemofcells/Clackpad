import Foundation

struct KeyboardExtension: Codable, Identifiable {
    struct Action: Codable, Identifiable {
        let id: String
        let label: String
        let template: String

        func render(values: [String: String], date: Date = Date()) -> String? {
            let matches = Self.token.matches(in: template, range: NSRange(template.startIndex..., in: template))
            let expanded = NSMutableString(string: template)
            for match in matches.reversed() {
                guard let range = Range(match.range(at: 1), in: template) else { return nil }
                let key = String(template[range])
                let substitution: String?
                switch key {
                case "date": substitution = date.formatted(.iso8601.year().month().day())
                case "time": substitution = date.formatted(date: .omitted, time: .shortened)
                case let field where field.hasPrefix("config."):
                    substitution = values[String(field.dropFirst(7))]
                default: return nil
                }
                guard let substitution else { return nil }
                expanded.replaceCharacters(in: match.range, with: substitution)
            }
            let result = expanded as String
            guard !result.isEmpty, result.utf8.count <= 16_384 else { return nil }
            return result
        }

        private static let token = try! NSRegularExpression(pattern: #"\{\{\s*([A-Za-z.][A-Za-z0-9._-]*)\s*\}\}"#)

        static func includesOnlyKnownTokens(_ template: String, keys: Set<String>) -> Bool {
            let range = NSRange(template.startIndex..., in: template)
            let matches = token.matches(in: template, range: range)
            if token.stringByReplacingMatches(in: template, range: range, withTemplate: "").contains("{{") { return false }
            return matches.allSatisfy { match in
                guard let range = Range(match.range(at: 1), in: template) else { return false }
                let key = String(template[range])
                return key == "date" || key == "time" || (key.hasPrefix("config.") && keys.contains(String(key.dropFirst(7))))
            }
        }
    }

    struct Field: Codable, Identifiable {
        let id: String
        let label: String
        let defaultValue: String
        let maximumLength: Int
        var value: String
    }

    let id: String
    let name: String
    let version: String
    let description: String
    var enabled: Bool
    var fields: [Field]
    let actions: [Action]

    var values: [String: String] {
        Dictionary(fields.map { ($0.id, $0.value) }, uniquingKeysWith: { first, _ in first })
    }

    static func load() -> [Self] {
        guard let url = storage, let data = try? Data(contentsOf: url), data.count <= 1_024 * 1_024,
              let extensions = try? JSONDecoder().decode([Self].self, from: data) else { return [] }
        return Array(extensions.prefix(32))
    }

    static func save(_ items: [Self]) throws {
        guard let url = storage else { throw CocoaError(.fileNoSuchFile) }
        let data = try JSONEncoder().encode(items)
        guard items.count <= 32, data.count <= 1_024 * 1_024 else { throw CocoaError(.fileWriteOutOfSpace) }
        try data.write(to: url, options: .atomic)
    }

    private static var storage: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.xyz.mdhv.clackpad.ios")?
            .appendingPathComponent("InstalledKeyboardExtensions.json")
    }
}
