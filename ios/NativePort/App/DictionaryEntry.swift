import Foundation

struct DictionaryEntry {
    struct Sense {
        let partOfSpeech: String
        let definition: String
        let synonyms: [String]
        let antonyms: [String]
        let examples: [String]
        let related: [String]
    }

    let headword: String
    let senses: [Sense]

    static func lookup(_ query: String, at directory: URL) -> Self? {
        let word = query.lowercased().replacingOccurrences(of: "’", with: "'")
            .filter { "abcdefghijklmnopqrstuvwxyz'-".contains($0) }
        guard let first = word.first, first.isASCII, first.isLetter else { return nil }
        let supplemental = row(word, in: "function_words", at: directory)
            ?? row(word, in: "core_words", at: directory)
        let original = row(word, in: String(first), at: directory)
        if let supplemental {
            return entry(word, payloads: [supplemental, original].compactMap { $0 })
        }
        guard let original else { return nil }
        if original.hasPrefix("="), let aliasFirst = original.dropFirst().first, aliasFirst.isLetter {
            let alias = String(original.dropFirst())
            let core = row(alias, in: "core_words", at: directory)
            let base = row(alias, in: String(aliasFirst), at: directory)
            return entry(alias, payloads: [core, base].compactMap { $0 })
        }
        return entry(word, payloads: [original])
    }

    private static func row(_ word: String, in shard: String, at directory: URL) -> String? {
        let url = directory.appendingPathComponent(shard).appendingPathExtension("txt")
        guard let source = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        let prefix = word + "\t"
        return source.split(separator: "\n").first(where: { $0.hasPrefix(prefix) })
            .map { String($0.dropFirst(prefix.count)) }
    }

    private static func entry(_ word: String, payloads: [String]) -> Self? {
        let partsOfSpeech = ["n": "Noun", "v": "Verb", "a": "Adjective",
                             "adj": "Adjective", "s": "Adjective", "r": "Adverb", "adv": "Adverb"]
        let senses = payloads.flatMap { $0.split(separator: "\u{001e}") }.compactMap { record -> Sense? in
            let fields = record.split(separator: "\u{001f}", omittingEmptySubsequences: false)
            guard fields.count >= 2, !fields[1].isEmpty else { return nil }
            func list(_ index: Int, separator: Character = ",") -> [String] {
                guard fields.indices.contains(index) else { return [] }
                return fields[index].split(separator: separator).map(String.init)
            }
            let part = String(fields[0])
            return Sense(partOfSpeech: partsOfSpeech[part] ?? part, definition: String(fields[1]),
                         synonyms: list(2), antonyms: list(3), examples: list(4, separator: "\u{0002}"),
                         related: list(5))
        }
        return senses.isEmpty ? nil : Self(headword: word, senses: senses)
    }
}
