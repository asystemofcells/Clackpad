import Foundation

enum DictionaryLanguage: String, Codable, CaseIterable, Identifiable {
    case english = "en", german = "de", french = "fr", italian = "it", spanish = "es"
    case japanese = "ja", korean = "ko", chinese = "zh", arabic = "ar"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .english: return "English"
        case .german: return "Deutsch"
        case .french: return "Français"
        case .italian: return "Italiano"
        case .spanish: return "Español"
        case .japanese: return "日本語"
        case .korean: return "한국어"
        case .chinese: return "中文"
        case .arabic: return "العربية"
        }
    }

    var credit: String {
        switch self {
        case .english: return "WordNet 3.0 · Princeton University"
        case .japanese: return "JMdict and KANJIDIC2 · EDRDG · CC BY-SA 4.0"
        case .chinese: return "CC-CEDICT · MDBG · CC BY-SA 4.0"
        default: return "Wiktionary via Wiktextract · CC BY-SA 4.0"
        }
    }

    static func bundled(at root: URL?) -> [Self] {
        guard let root else { return [.english] }
        return allCases.filter {
            $0 == .english || FileManager.default.fileExists(atPath: $0.corpus(at: root).appendingPathComponent("index.json").path)
        }
    }

    func lookup(_ query: String, at root: URL) -> DictionaryEntry? {
        if self == .english {
            return DictionaryEntry.lookup(query, at: root.appendingPathComponent("defs"))
        }
        let directory = corpus(at: root)
        guard let bounds = Self.bounds(in: directory) else { return nil }
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let capital = trimmed.prefix(1).uppercased() + trimmed.dropFirst()
        for word in [trimmed, trimmed.lowercased(), capital] where !word.isEmpty {
            guard let entry = Self.payload(word, directory: directory, bounds: bounds) else { continue }
            if entry.hasPrefix("=") {
                let target = String(entry.dropFirst())
                guard let resolved = Self.payload(target, directory: directory, bounds: bounds),
                      !resolved.hasPrefix("=") else { continue }
                return Self.parse(target, resolved)
            }
            return Self.parse(word, entry)
        }
        return nil
    }

    private struct Index: Decodable { let bounds: [String] }

    struct StrokeDiagram: Identifiable, Equatable {
        var id: String { character }
        let character: String
        let paths: [String]
    }

    func diagrams(for word: String, at root: URL) -> [StrokeDiagram] {
        guard self == .japanese || self == .chinese else { return [] }
        let directory = root.appendingPathComponent("mldict/stroke")
        guard let bounds = Self.bounds(in: directory) else { return [] }
        let characters = word.unicodeScalars.filter {
            (0x3400...0x4DBF).contains($0.value) || (0x4E00...0x9FFF).contains($0.value)
                || (0xF900...0xFAFF).contains($0.value)
        }
        var seen = Set<String>()
        return characters.prefix(4).compactMap {
            let character = String($0)
            guard seen.insert(character).inserted else { return nil }
            let paths = Self.payload(character, directory: directory, bounds: bounds)?
                .split(separator: "\u{1f}").map(String.init) ?? []
            return StrokeDiagram(character: character, paths: paths)
        }
    }

    private func corpus(at root: URL) -> URL {
        root.appendingPathComponent("mldict").appendingPathComponent(rawValue)
    }

    private static func bounds(in directory: URL) -> [String]? {
        guard let data = try? Data(contentsOf: directory.appendingPathComponent("index.json")),
              let index = try? JSONDecoder().decode(Index.self, from: data), !index.bounds.isEmpty else { return nil }
        return index.bounds
    }

    private static func payload(_ word: String, directory: URL, bounds: [String]) -> String? {
        var left = 0
        var right = bounds.count
        while left < right {
            let mid = (left + right) / 2
            if word.utf16.lexicographicallyPrecedes(bounds[mid].utf16) { right = mid }
            else { left = mid + 1 }
        }
        guard left > 0 else { return nil }
        let file = directory.appendingPathComponent(String(format: "s%02d.txt", left - 1))
        guard let data = try? String(contentsOf: file, encoding: .utf8) else { return nil }
        let prefix = word + "\t"
        return data.split(separator: "\n").first(where: { $0.hasPrefix(prefix) })
            .map { String($0.dropFirst(prefix.count)) }
    }

    private static func parse(_ word: String, _ payload: String) -> DictionaryEntry? {
        let senses = payload.split(separator: "\u{1e}").compactMap { record -> DictionaryEntry.Sense? in
            let fields = record.split(separator: "\u{1f}", omittingEmptySubsequences: false).map(String.init)
            guard fields.count >= 2, !fields[1].isEmpty else { return nil }
            func list(_ index: Int) -> [String] {
                guard fields.indices.contains(index) else { return [] }
                return fields[index].split(separator: ",").map(String.init)
            }
            let reading = fields.count > 4 && !fields[4].isEmpty ? fields[4] : nil
            return DictionaryEntry.Sense(partOfSpeech: DictionaryEntry.partOfSpeech(fields[0]), definition: fields[1],
                                         synonyms: list(2), antonyms: list(3), examples: [], related: [], reading: reading)
        }
        return senses.isEmpty ? nil : DictionaryEntry(headword: word, senses: senses)
    }
}
