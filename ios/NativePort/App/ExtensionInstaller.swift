import Foundation

enum ExtensionInstaller {
    private struct Manifest: Decodable {
        struct Config: Decodable {
            let key: String
            let type: String
            let label: String?
            let defaultValue: String?
            let maxLength: Int?

            private enum CodingKeys: String, CodingKey {
                case key, type, label, maxLength
                case defaultValue = "default"
            }

            init(from decoder: Decoder) throws {
                let fields = try decoder.container(keyedBy: CodingKeys.self)
                key = try fields.decode(String.self, forKey: .key)
                type = try fields.decode(String.self, forKey: .type)
                label = try fields.decodeIfPresent(String.self, forKey: .label)
                maxLength = try fields.decodeIfPresent(Int.self, forKey: .maxLength)
                defaultValue = try? fields.decode(String.self, forKey: .defaultValue)
            }
        }

        struct Contribution: Decodable {
            struct Action: Decodable {
                let id: String
                let type: String
                let label: String?
                let template: String?
            }
            let action: [Action]?
        }

        let schema: String
        let id: String
        let name: String
        let version: String
        let description: String
        let author: String
        let permissions: [String]?
        let config: [Config]?
        let contributes: Contribution
    }

    static func package(at url: URL) throws -> KeyboardExtension {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let limit = 5 * 1024 * 1024
        let data = try handle.read(upToCount: limit + 1) ?? Data()
        guard data.count <= limit else { throw Failure.invalidPackage }
        let entries = try VaultArchive.decode(data, including: { $0 == "extension.json" },
                                              maximumEntries: 200, maximumEntryBytes: 65_536)
        guard let manifest = entries.first else { throw Failure.invalidPackage }
        return try parse(manifest.contents)
    }

    static func parse(_ data: Data) throws -> KeyboardExtension {
        guard data.count <= 65_536, let manifest = try? JSONDecoder().decode(Manifest.self, from: data),
              manifest.schema == "clackpad-extension/1",
              manifest.id.count <= 64,
              matches(manifest.id, #"^[a-z][a-z0-9-]*(\.[a-z][a-z0-9-]*)+$"#),
              validLabel(manifest.name, max: 40), validLabel(manifest.author, max: 60),
              validLabel(manifest.description, max: 140), manifest.version.count <= 64,
              matches(manifest.version, #"^[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?$"#),
              (manifest.config?.count ?? 0) <= 24, (manifest.contributes.action?.count ?? 0) <= 32 else {
            throw Failure.invalidPackage
        }
        guard manifest.permissions?.isEmpty != false else { throw Failure.permissions }

        var ids: Set<String> = []
        let fields = (manifest.config ?? []).compactMap { field -> KeyboardExtension.Field? in
            guard field.type == "text", matches(field.key, #"^[a-zA-Z][A-Za-z0-9_-]{0,31}$"#),
                  ids.insert(field.key).inserted else { return nil }
            let maximum = min(200, max(1, field.maxLength ?? 200))
            let initial = String((field.defaultValue ?? "").prefix(maximum))
            let label = field.label ?? field.key
            guard validLabel(label, max: 40) else { return nil }
            return KeyboardExtension.Field(id: field.key, label: label, defaultValue: initial,
                                           maximumLength: maximum, value: initial)
        }
        let keys = Set(fields.map(\.id))
        ids = []
        let actions = (manifest.contributes.action ?? []).compactMap { action -> KeyboardExtension.Action? in
            guard action.type == "insertText", matches(action.id, #"^[a-z][A-Za-z0-9_-]{0,31}$"#),
                  ids.insert(action.id).inserted, let template = action.template, (1...4_096).contains(template.utf8.count),
                  !template.contains("\0"), KeyboardExtension.Action.includesOnlyKnownTokens(template, keys: keys) else { return nil }
            let label = action.label ?? action.id
            guard validLabel(label, max: 40) else { return nil }
            return KeyboardExtension.Action(id: action.id, label: label, template: template)
        }
        guard !actions.isEmpty else { throw Failure.noCompatibleAction }
        return KeyboardExtension(id: manifest.id, name: manifest.name, version: manifest.version,
                                 description: manifest.description, enabled: false, fields: fields, actions: actions)
    }

    private static func matches(_ string: String, _ pattern: String) -> Bool {
        string.range(of: pattern, options: .regularExpression) != nil
    }

    private static func validLabel(_ label: String, max: Int) -> Bool {
        (1...max).contains(label.count) && !label.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains)
    }

    private enum Failure: LocalizedError {
        case invalidPackage, permissions, noCompatibleAction
        var errorDescription: String? {
            switch self {
            case .invalidPackage: return "Choose a valid Clackpad .cpx file."
            case .permissions: return "This package requests permissions outside iOS text actions."
            case .noCompatibleAction: return "This package has no compatible text actions."
            }
        }
    }
}
