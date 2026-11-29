import Foundation

struct KeyboardActivity: Codable {
    struct Day: Codable {
        var characters = 0
        var words = 0
        var activeSeconds: TimeInterval = 0

        var wordsPerMinute: Int? {
            guard characters >= 20, activeSeconds >= 15 else { return nil }
            return Int((Double(characters) * 12 / activeSeconds).rounded())
        }
    }

    private(set) var days: [Date: Day] = [:]
    private var lastKeyTime: TimeInterval?

    private enum CodingKeys: String, CodingKey { case days }

    mutating func key(_ delta: Int, wallTime: Date = Date(), uptime: TimeInterval = ProcessInfo.processInfo.systemUptime) {
        let today = Calendar.current.startOfDay(for: wallTime)
        var day = days[today] ?? Day()
        if let lastKeyTime {
            let elapsed = uptime - lastKeyTime
            if (0...2).contains(elapsed) { day.activeSeconds += elapsed }
        }
        lastKeyTime = uptime
        day.characters = max(0, day.characters + delta)
        days[today] = day
        if days.count > 90 {
            days = days.filter { $0.key >= today.addingTimeInterval(-89 * 86_400) }
        }
    }

    mutating func recordWord(at date: Date = Date()) {
        let day = Calendar.current.startOfDay(for: date)
        days[day, default: Day()].words += 1
    }

    mutating func breakSession() { lastKeyTime = nil }

    var summary: [Day] {
        let today = Calendar.current.startOfDay(for: Date())
        return (0..<7).map { offset in
            let date = Calendar.current.date(byAdding: .day, value: -offset, to: today) ?? today
            return days[date] ?? Day()
        }
    }
}
