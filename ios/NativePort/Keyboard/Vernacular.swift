import Foundation

enum LearningScope: String, CaseIterable {
    case general = "General", work = "Work", personal = "Personal"
}

struct LearnedPhrases {
    private static let limit = 2_000
    private(set) var counts: [String: Int]

    init(counts: [String: Int] = [:]) {
        self.counts = Self.bounded(counts.filter { entry in
            let parts = entry.key.split(separator: " ")
            return parts.count == 2 && parts.allSatisfy { Vernacular.accepts(String($0)) }
                && (1...999).contains(entry.value)
        })
    }

    mutating func observe(_ first: String, _ second: String) {
        guard Vernacular.accepts(first), Vernacular.accepts(second) else { return }
        let key = first + " " + second
        counts[key] = min((counts[key] ?? 0) + 1, 999)
        if counts.count > Self.limit { counts = Self.bounded(counts) }
    }

    func continuations(after first: String, prefix: String, fallback: Self, limit: Int) -> [String] {
        let start = first + " "
        let possible = Set(counts.keys).union(fallback.counts.keys)
        return possible.compactMap { key -> (word: String, score: Int)? in
            guard key.hasPrefix(start) else { return nil }
            let tail = String(key.dropFirst(start.count))
            let personal = counts[key] ?? 0
            let general = fallback.counts[key] ?? 0
            guard max(personal, general) >= 3, tail.hasPrefix(prefix), tail != prefix else { return nil }
            return (tail, personal * 3 + general)
        }.sorted { $0.score == $1.score ? $0.word < $1.word : $0.score > $1.score }
            .prefix(limit).map(\.word)
    }

    private static func bounded(_ source: [String: Int]) -> [String: Int] {
        guard source.count > limit else { return source }
        return Dictionary(uniqueKeysWithValues: source.map { ($0.key, $0.value) }.sorted {
            $0.1 == $1.1 ? $0.0 < $1.0 : $0.1 > $1.1
        }.prefix(limit))
    }
}

struct Vernacular {
    private static let threshold = 3
    private static let capacity = 1_200
    private(set) var counts: [String: Int]

    init(counts: [String: Int] = [:]) {
        self.counts = Dictionary(uniqueKeysWithValues: counts.filter {
            Self.accepts($0.key) && (1...999).contains($0.value)
        }.sorted { $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value }
            .prefix(Self.capacity).map { ($0.key, $0.value) })
    }

    static func accepts(_ word: String) -> Bool {
        let ascii = word.utf8
        guard (2...24).contains(ascii.count), let first = ascii.first, (97...122).contains(first),
              let last = ascii.last, (97...122).contains(last) else { return false }
        return ascii.allSatisfy { (97...122).contains($0) || $0 == 39 }
    }

    mutating func observe(_ word: String, dictionary: Set<String>, weight: Int = 1) {
        guard Self.accepts(word), !dictionary.contains(word) || counts[word] != nil else { return }
        counts[word] = min(999, (counts[word] ?? 0) + weight)
        if counts.count > Self.capacity {
            self = Self(counts: counts)
        }
    }

    func protects(_ word: String) -> Bool { (counts[word] ?? 0) >= Self.threshold }

    func completions(for prefix: String, limit: Int) -> [String] {
        let lower = prefix.lowercased()
        return counts.filter { $0.value >= Self.threshold && $0.key.count > lower.count && $0.key.hasPrefix(lower) }
            .sorted { $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value }
            .prefix(limit).map { $0.key }
    }

    var learnedCount: Int { counts.values.filter { $0 >= Self.threshold }.count }
}
