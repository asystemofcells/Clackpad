import Foundation

/// Word-completion suggestions over the bundled frequency-ordered dictionary
/// (`dict_full_en.txt`, ~119k English words, most common first). Because the
/// list is frequency-ordered, a straight top-to-bottom prefix scan already
/// yields the best matches first, so the scan early-exits after `max` hits.
///
/// A simplified Swift port of the core scan in Android's `NativeSuggest`
/// (the bigram/vernacular/pair-lead layers are out of scope for this initial
/// "core typing" port — see that file's own doc for what those add).
public final class Suggest {
    /// The at-rest starter list, shown when nothing has been typed yet.
    public static let rest: [String] = ["the", "and", "you", "that", "have", "for", "with", "this"]

    private let words: [String]

    public init(words: [String]) {
        self.words = words
    }

    /// Loads the bundled dictionary as an array of words in file order
    /// (already frequency-sorted). Call once off the main thread; the file
    /// is ~1MB / 119k lines.
    public static func loadWords(from url: URL) throws -> [String] {
        let text = try String(contentsOf: url, encoding: .utf8)
        return text.split(separator: "\n", omittingEmptySubsequences: true)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    /// Up to `max` candidates for `prefix`. Empty `prefix` returns `rest`
    /// (capped at `max`) if `includeRest` is true, else empty.
    public func suggest(prefix: String, max: Int = 12, includeRest: Bool = false, closest: String? = nil) -> [String] {
        guard max > 0 else { return [] }
        if prefix.isEmpty {
            guard includeRest else { return [] }
            return Array(Suggest.rest.prefix(max))
        }
        let lower = prefix.lowercased()
        var out: [String] = []
        for w in words {
            if out.count >= max { break }
            guard w.count > lower.count, w.lowercased().hasPrefix(lower) else { continue }
            if out.contains(where: { $0.caseInsensitiveCompare(w) == .orderedSame }) { continue }
            out.append(Suggest.matchCase(typed: prefix, word: w))
        }
        if let closest, !out.contains(where: { $0.caseInsensitiveCompare(closest) == .orderedSame }) {
            out.insert(closest, at: 0)
        }
        return Array(out.prefix(max))
    }

    /// "Lond" + "london" -> "London"; "lond" + "london" -> "london".
    public static func matchCase(typed: String, word: String) -> String {
        guard let first = typed.first, first.isUppercase else { return word }
        guard let wordFirst = word.first else { return word }
        return String(wordFirst).uppercased() + word.dropFirst()
    }
}
