import Foundation

// The UI-free half of the home-screen widgets. Port of WidgetModels.kt (WidgetPrivacy, WidgetDeck, WidgetTime,
// WidgetWordCard). WidgetSizing/WidgetBreakpoints are not ported: WidgetKit hands each widget a fixed family
// (small / medium / large) instead of a free dp size, so the family IS the layout choice.

/// One Wordbook card as the widgets see it (Wordbook.Entry's word, Leitner box and due time).
struct WidgetCard: Equatable {
    let word: String
    let box: Int
    /// Epoch milliseconds.
    let dueAt: Int64
}

/// One sense as the word card shows it.
struct WidgetSense: Equatable {
    let pos: String
    let gloss: String
    let syn: [String]
    let ant: [String]
}

/// What may appear on a home screen. The Wordbook travels through config import (untrusted text), so a widget shows a
/// word only while it still looks like a dictionary headword; anything else is withheld and counted.
enum WidgetPrivacy {
    private static let headwordPattern = "^[a-z][a-z'.\\-]{0,31}$"

    static func headword(_ raw: String) -> String? {
        let w = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return w.range(of: headwordPattern, options: .regularExpression) != nil ? w : nil
    }
}

/// Counts across the whole Wordbook; `boxCounts` is indexed box-1.
struct DeckSummary: Equatable {
    let total: Int
    let dueCount: Int
    let boxCounts: [Int]
    /// Earliest due time still in the future (epoch ms), or nil when nothing is waiting.
    let nextDueAt: Int64?
    var topBox: Int { boxCounts.count }
    var topBoxCount: Int { boxCounts.last ?? 0 }
}

struct DeckRow: Equatable {
    let word: String
    let box: Int
    let dueAt: Int64
    let due: Bool
}

struct DeckRows: Equatable {
    let rows: [DeckRow]
    let withheld: Int
}

/// The review face of the original widget: the most overdue card; `word` nil when withheld.
struct ReviewFace: Equatable {
    let word: String?
    let box: Int
    let dueCount: Int
}

enum WidgetDeck {
    /// Wordbook.BOX_COUNT.
    static let boxCount = 5
    /// Wordbook.intervalDays (box 1 daily, then every 3, 7, 14, 30 days).
    static let boxDays = [1, 3, 7, 14, 30]

    static func summary(_ entries: [WidgetCard], now: Int64, boxes: Int = boxCount) -> DeckSummary {
        var counts = Array(repeating: 0, count: boxes)
        var due = 0
        var next: Int64? = nil
        for e in entries {
            counts[min(max(e.box, 1), boxes) - 1] += 1
            if e.dueAt <= now { due += 1 } else if next == nil || e.dueAt < next! { next = e.dueAt }
        }
        return DeckSummary(total: entries.count, dueCount: due, boxCounts: counts, nextDueAt: next)
    }

    /// Due cards first (most overdue first), then the ones coming up, soonest first. With `showWords` false every word
    /// is withheld and only counted.
    static func rows(_ entries: [WidgetCard], now: Int64, max: Int, boxes: Int = boxCount, showWords: Bool = true) -> DeckRows {
        let due = entries.filter { $0.dueAt <= now }.sorted { $0.dueAt < $1.dueAt }
        let later = entries.filter { $0.dueAt > now }.sorted { $0.dueAt < $1.dueAt }
        var out: [DeckRow] = []
        var withheld = 0
        for e in due + later {
            guard let w = showWords ? WidgetPrivacy.headword(e.word) : nil else { withheld += 1; continue }
            if out.count < max { out.append(DeckRow(word: w, box: min(Swift.max(e.box, 1), boxes), dueAt: e.dueAt, due: e.dueAt <= now)) }
        }
        return DeckRows(rows: out, withheld: withheld)
    }

    static func reviewFace(_ entries: [WidgetCard], now: Int64, boxes: Int = boxCount, showWords: Bool = true) -> ReviewFace? {
        let due = entries.filter { $0.dueAt <= now }
        guard let first = due.min(by: { $0.dueAt < $1.dueAt }) else { return nil }
        let word = showWords ? WidgetPrivacy.headword(first.word) : nil
        return ReviewFace(word: word, box: min(max(first.box, 1), boxes), dueCount: due.count)
    }
}

/// When a card comes up, as a calendar fact rather than a countdown, so the label stays true between redraws.
enum DueLabel: Equatable {
    case due
    case today(Date)
    case tomorrow
    case thisWeek(Date)
    case later(Date)
}

enum WidgetTime {
    /// Redraws land a second after the boundary, so a card is already due (and the date rolled) when the widget reads.
    static let boundarySlackMs: Int64 = 1_000

    static func dueLabel(now: Int64, dueAt: Int64, calendar: Calendar = .current) -> DueLabel {
        if dueAt <= now { return .due }
        let nowDate = Date(timeIntervalSince1970: Double(now) / 1000)
        let at = Date(timeIntervalSince1970: Double(dueAt) / 1000)
        let today = calendar.startOfDay(for: nowDate)
        let day = calendar.startOfDay(for: at)
        let days = calendar.dateComponents([.day], from: today, to: day).day ?? 0
        switch days {
        case 0: return .today(at)
        case 1: return .tomorrow
        case 2..<7: return .thisWeek(at)
        default: return .later(at)
        }
    }

    /// The next moment any widget's content changes on its own: local midnight (word of the day) or the next card
    /// falling due, whichever comes first (plus the slack).
    static func nextRefreshAt(now: Int64, dueTimes: [Int64], calendar: Calendar = .current) -> Int64 {
        let nowDate = Date(timeIntervalSince1970: Double(now) / 1000)
        let tomorrow = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: nowDate)) ?? nowDate.addingTimeInterval(86_400)
        let midnight = Int64(tomorrow.timeIntervalSince1970 * 1000)
        let nextDue = dueTimes.filter { $0 > now }.min()
        let boundary = (nextDue != nil && nextDue! < midnight) ? nextDue! : midnight
        return boundary + boundarySlackMs
    }
}

/// The word-of-the-day card: the first few senses plus the "also" and "opposite" words.
struct WordCard: Equatable {
    let word: String
    let senses: [WidgetSense]
    let also: [String]
    let opposite: [String]

    static func from(word: String, senses: [WidgetSense], maxSenses: Int = 3, maxAlso: Int = 6, maxOpposite: Int = 3) -> WordCard {
        let head = word.lowercased()
        func related(_ pick: (WidgetSense) -> [String], _ max: Int) -> [String] {
            var seen = Set<String>()
            var out: [String] = []
            for s in senses {
                for raw in pick(s) {
                    let w = raw.replacingOccurrences(of: "_", with: " ").trimmingCharacters(in: .whitespaces)
                    let key = w.lowercased()
                    if w.isEmpty || key == head || seen.contains(key) { continue }
                    seen.insert(key)
                    out.append(w)
                    if out.count >= max { return out }
                }
            }
            return out
        }
        return WordCard(word: word, senses: Array(senses.prefix(maxSenses)),
                        also: related({ $0.syn }, maxAlso), opposite: related({ $0.ant }, maxOpposite))
    }
}

/// Where a widget tap lands: the app's own screens through its `clackpad://` URL scheme (Android: explicit
/// PendingIntents into the activities; ClackpadWidgets.Tap).
enum WidgetLink {
    static func review() -> URL { URL(string: "clackpad://review")! }
    static func lookUp(_ word: String) -> URL { url("dictionary", ["word": word]) }
    static func search() -> URL { url("dictionary", ["focus": "search"]) }
    static func wordbook() -> URL { URL(string: "clackpad://wordbook")! }
    static func graph(_ word: String?) -> URL { word.map { url("graph", ["word": $0]) } ?? URL(string: "clackpad://graph")! }
    static func typing() -> URL { URL(string: "clackpad://typing")! }
    static func culture() -> URL { URL(string: "clackpad://culture")! }
    static func keyboard() -> URL { URL(string: "clackpad://settings")! }

    private static func url(_ host: String, _ q: [String: String]) -> URL {
        var c = URLComponents()
        c.scheme = "clackpad"; c.host = host
        c.queryItems = q.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        return c.url ?? URL(string: "clackpad://\(host)")!
    }
}
