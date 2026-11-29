import SwiftUI
import UniformTypeIdentifiers

struct AnalyticsDocument: FileDocument {
    let bytes: Data
    let type: UTType

    static let readableContentTypes: [UTType] = [.json, .commaSeparatedText]

    init(bytes: Data, type: UTType) {
        self.bytes = bytes
        self.type = type
    }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        bytes = data
        type = configuration.contentType
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: bytes)
    }

    private struct Row: Codable {
        let day: String
        let metric: String
        let label: String
        let count: Int
    }

    private struct Report: Codable {
        var schemaVersion = 1
        var generated = Date()
        let rangeDays: Int
        let containsWords: Bool
        let totals: [String: Int]
        let counters: [Row]
        let tests: [TypingAnalytics.TestRun]
    }

    static func json(_ data: [TypingAnalytics], range: Int) throws -> Data {
        let totals = data.flatMap { $0.inRange(range) }.reduce(into: [String: Int]()) { result, day in
            for (metric, values) in day.metrics {
                if let count = values[""] { result[metric.rawValue, default: 0] += count }
            }
        }
        let counters = rows(data)
        let wordMetrics = Set(TypingAnalytics.Metric.allCases.filter(\.containsWords).map(\.rawValue))
        let report = Report(rangeDays: range, containsWords: counters.contains { wordMetrics.contains($0.metric) },
                            totals: totals, counters: counters, tests: data.flatMap(\.tests))
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        return try encoder.encode(report)
    }

    static func csv(_ data: [TypingAnalytics]) -> Data {
        let header = ["Day", "Metric", "Label", "Count", "WPM", "Accuracy", "Seconds", "Score"]
        let counters = rows(data).map { [$0.day, $0.metric, $0.label, String($0.count), "", "", "", ""] }
        let tests = data.flatMap(\.tests).map { test in
            [test.date.ISO8601Format(), "test", test.kind, "", String(test.netWPM),
             String(test.accuracy), String(test.seconds), test.score.map(String.init) ?? ""]
        }
        return Data(("\u{feff}" + ([header] + counters + tests).map { row in
            row.map(csvField).joined(separator: ",")
        }.joined(separator: "\r\n") + "\r\n").utf8)
    }

    private static func csvField(_ value: String) -> String {
        let safe = value.first.map { "=+-@\r\n\t".contains($0) } == true ? "'" + value : value
        return "\"" + safe.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }

    private static func rows(_ snapshots: [TypingAnalytics]) -> [Row] {
        let format = DateFormatter()
        format.calendar = Calendar(identifier: .gregorian)
        format.locale = Locale(identifier: "en_US_POSIX")
        format.dateFormat = "yyyy-MM-dd"
        var output: [Row] = []
        for snapshot in snapshots {
            var entries = snapshot.days.map { (format.string(from: $0.key), $0.value) }
            if let older = snapshot.older { entries.append(("older", older)) }
            for (dateString, day) in entries {
                for (metric, values) in day.metrics {
                    for (label, count) in values {
                        output.append(Row(day: dateString, metric: metric.rawValue, label: label, count: count))
                    }
                }
            }
        }
        return output.sorted { ($0.day, $0.metric, $0.label) < ($1.day, $1.metric, $1.label) }
    }
}
