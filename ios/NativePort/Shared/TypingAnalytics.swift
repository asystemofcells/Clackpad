import Foundation

struct AnalyticsSettings: Codable, Equatable {
    var enabled = false
    var remembersWords = false
    var suggestFrequentWords = false
    var generation = UUID()
    var wordGeneration = UUID()
}

struct TypingAnalytics: Codable {
    enum Metric: String, Codable, CaseIterable {
        case words, sessions, characters, activeMilliseconds, bestBurst, corrections, reversals
        case suggestions, savedKeys, emojiUses, shortcuts, lookups
        case word, mistake, revertedMistake, lookup, language, profile, emoji, shortcut, learnedWord

        var containsWords: Bool {
            switch self {
            case .word, .mistake, .revertedMistake, .lookup, .learnedWord, .emoji, .shortcut: return true
            default: return false
            }
        }
    }

    struct Day: Codable {
        var metrics: [Metric: [String: Int]] = [:]
        subscript(_ metric: Metric) -> Int { metrics[metric]?[""] ?? 0 }

        var speed: Double? {
            guard self[.characters] >= 20, self[.activeMilliseconds] >= 15_000 else { return nil }
            return Double(self[.characters]) * 12_000 / Double(self[.activeMilliseconds])
        }
    }

    struct TestRun: Codable, Identifiable {
        var id = UUID()
        var date = Date()
        var kind: String
        var netWPM: Double
        var accuracy: Double
        var seconds: TimeInterval
        var score: Int?
    }

    struct Rank: Identifiable {
        var id: String { label }
        let label: String
        let count: Int
    }

    var generation: UUID
    var wordGeneration: UUID
    private(set) var days: [Date: Day] = [:]
    private(set) var tests: [TestRun] = []
    private(set) var older: Day?
    private var lastRollupDay: Date?

    init(settings: AnalyticsSettings) {
        generation = settings.generation
        wordGeneration = settings.wordGeneration
    }

    mutating func apply(_ settings: AnalyticsSettings) {
        if generation != settings.generation { self = Self(settings: settings) }
        if wordGeneration != settings.wordGeneration {
            for day in Array(days.keys) {
                let retained = days[day]?.metrics.filter { !$0.key.containsWords } ?? [:]
                days[day]?.metrics = retained
            }
            let retained = older?.metrics.filter { !$0.key.containsWords }
            older?.metrics = retained ?? [:]
            wordGeneration = settings.wordGeneration
        }
    }

    mutating func add(_ metric: Metric, _ amount: Int = 1, label: String = "", at date: Date = Date()) {
        guard !metric.containsWords || !label.isEmpty else { return }
        let key = Calendar.current.startOfDay(for: date)
        rollUp(before: key)
        var day = days[key] ?? Day()
        Self.add(metric, amount, label: label, to: &day, capacity: metric.containsWords ? 150 : 100)
        days[key] = day
    }

    private static func add(_ metric: Metric, _ amount: Int, label: String, to day: inout Day, capacity: Int) {
        var entries = day.metrics[metric] ?? [:]
        if entries[label] == nil {
            if entries.count >= capacity { return }
        }
        let previous = entries[label] ?? 0
        let value = metric == .bestBurst ? max(previous, amount) : max(0, previous + amount)
        entries[label] = value == 0 ? nil : value
        day.metrics[metric] = entries
    }

    private mutating func rollUp(before day: Date) {
        guard lastRollupDay != day else { return }
        lastRollupDay = day
        let cutoff = Calendar.current.date(byAdding: .day, value: -89, to: day) ?? day
        let expired = days.keys.filter { $0 < cutoff }
        guard !expired.isEmpty else { return }
        var archive = older ?? Day()
        for date in expired.sorted() {
            guard let bucket = days.removeValue(forKey: date) else { continue }
            for (metric, labels) in bucket.metrics {
                for (label, count) in labels {
                    Self.add(metric, count, label: label, to: &archive, capacity: metric.containsWords ? 1_000 : 250)
                }
            }
        }
        older = archive
    }

    mutating func finish(_ test: TestRun) {
        tests.append(test)
        if tests.count > 500 { tests.removeFirst(tests.count - 500) }
    }

    func inRange(_ count: Int, before date: Date = Date()) -> [Day] {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: date)
        return (0..<count).reversed().map { offset in
            let day = calendar.date(byAdding: .day, value: -offset, to: today) ?? today
            return days[day] ?? Day()
        }
    }

    static func rank(_ metric: Metric, in days: [Day], except: Set<String> = []) -> [Rank] {
        var counts: [String: Int] = [:]
        for day in days {
            for (label, count) in day.metrics[metric] ?? [:] where !label.isEmpty && !except.contains(label) {
                counts[label, default: 0] += count
            }
        }
        return counts.map { Rank(label: $0.key, count: $0.value) }
            .sorted { $0.count == $1.count ? $0.label < $1.label : $0.count > $1.count }
    }

    static func vocabulary(_ words: [Rank], prefix: String) -> [String] {
        let lower = prefix.lowercased()
        return words.lazy.filter { $0.count >= 5 && $0.label.count >= 3 && $0.label != lower && $0.label.hasPrefix(lower) }
            .prefix(3).map(\.label)
    }

    static let commonWords: Set<String> = ["a", "an", "and", "are", "as", "at", "be", "but", "by", "for",
        "from", "had", "has", "have", "he", "i", "in", "is", "it", "my", "of", "on", "or", "she",
        "that", "the", "their", "they", "this", "to", "was", "we", "were", "with", "you", "your"]

    static func word(_ text: String) -> String? {
        let value = text.lowercased()
        guard (1...32).contains(value.count), value.first?.isLetter == true, value.last?.isLetter == true,
              value.allSatisfy({ $0.isLetter || $0 == "'" || $0 == "’" || $0 == "-" }) else { return nil }
        return value
    }
}

enum AnalyticsStorage {
    enum File: String {
        case settings = "Settings.json", keyboard = "Keyboard.json", companion = "Companion.json", insights = "Insights.json"
    }

    static func settings() -> AnalyticsSettings? { read(.settings) }
    static func snoozedInsights() -> [String: Date] { read(.insights) ?? [:] }

    static func snapshot(_ file: File, settings: AnalyticsSettings) -> TypingAnalytics {
        var data: TypingAnalytics = read(file) ?? TypingAnalytics(settings: settings)
        data.apply(settings)
        return data
    }

    static func write<Value: Encodable>(_ value: Value, to file: File) throws {
        guard let url = url(file) else { throw CocoaError(.fileNoSuchFile) }
        var directory = url.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var attributes = URLResourceValues()
        attributes.isExcludedFromBackup = true
        try? directory.setResourceValues(attributes)
        try JSONEncoder().encode(value).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    static func erase(_ file: File) {
        if let url = url(file) { try? FileManager.default.removeItem(at: url) }
    }

    static func recordTest(_ test: TypingAnalytics.TestRun) {
        guard let settings = settings(), settings.enabled else { return }
        var report = snapshot(.companion, settings: settings)
        report.finish(test)
        try? write(report, to: .companion)
    }

    @MainActor private static var recentLookups: [String: Date] = [:]

    @MainActor static func recordLookup(_ text: String) {
        guard let settings = settings(), settings.enabled else { return }
        let now = Date()
        let term = TypingAnalytics.word(text)
        if let term {
            recentLookups = recentLookups.filter { now.timeIntervalSince($0.value) < 30 }
            if recentLookups[term] != nil { return }
            recentLookups[term] = now
        }
        var report = snapshot(.companion, settings: settings)
        report.add(.lookups)
        if settings.remembersWords, let term { report.add(.lookup, label: term) }
        try? write(report, to: .companion)
    }

    private static func read<Value: Decodable>(_ file: File) -> Value? {
        guard let url = url(file), let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Value.self, from: data)
    }

    private static func url(_ file: File) -> URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.xyz.mdhv.clackpad.ios")?
            .appendingPathComponent("TypingAnalytics", isDirectory: true).appendingPathComponent(file.rawValue)
    }
}
