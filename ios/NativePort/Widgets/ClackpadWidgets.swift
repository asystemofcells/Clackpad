import SwiftUI
import WidgetKit

@main
struct ClackpadWidgets: WidgetBundle {
    var body: some Widget {
        ClackpadWidget<CombinedWidget>()
        ClackpadWidget<DailyWordWidget>()
        ClackpadWidget<DueWidget>()
        ClackpadWidget<ProgressWidget>()
        ClackpadWidget<LookupWidget>()
    }
}

private enum WidgetMode: String {
    case combined, word, due, boxes, lookup

    var title: String {
        switch self {
        case .combined: return "Review & Word of the Day"
        case .word: return "Word of the Day"
        case .due: return "Due Cards"
        case .boxes: return "Review Progress"
        case .lookup: return "Look Up"
        }
    }
}

private protocol WidgetVariant { static var mode: WidgetMode { get } }
private enum CombinedWidget: WidgetVariant { static let mode = WidgetMode.combined }
private enum DailyWordWidget: WidgetVariant { static let mode = WidgetMode.word }
private enum DueWidget: WidgetVariant { static let mode = WidgetMode.due }
private enum ProgressWidget: WidgetVariant { static let mode = WidgetMode.boxes }
private enum LookupWidget: WidgetVariant { static let mode = WidgetMode.lookup }

private struct ClackpadWidget<Variant: WidgetVariant>: Widget {
    var body: some WidgetConfiguration {
        let mode = Variant.mode
        return StaticConfiguration(kind: "Clackpad." + mode.rawValue, provider: ClackpadTimeline(mode: mode)) { entry in
            ClackpadWidgetView(mode: mode, entry: entry)
        }
        .configurationDisplayName(mode.title)
        .description("Clackpad dictionary and Wordbook")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

private struct ClackpadEntry: TimelineEntry {
    let date: Date
    let today: DictionaryEntry?
    let cards: [WidgetDeckSnapshot.Card]

    var dueCount: Int { cards.prefix { $0.due <= date }.count }
}

private struct ClackpadTimeline: TimelineProvider {
    let mode: WidgetMode

    func placeholder(in context: Context) -> ClackpadEntry {
        ClackpadEntry(date: Date(), today: nil, cards: [])
    }

    func getSnapshot(in context: Context, completion: @escaping (ClackpadEntry) -> Void) {
        if context.isPreview {
            completion(ClackpadEntry(date: Date(), today: DictionaryEntry(headword: "ocean", senses: [
                .init(partOfSpeech: "Noun", definition: "A large body of salt water.",
                      synonyms: [], antonyms: [], examples: [], related: [])
            ]), cards: []))
        } else {
            completion(entry(at: Date(), cards: WidgetDeckSnapshot.load().cards))
        }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<ClackpadEntry>) -> Void) {
        let now = Date()
        let cards = WidgetDeckSnapshot.load().cards.sorted { $0.due < $1.due }
        let midnight = Calendar.current.startOfDay(for: now)
        let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: midnight) ?? now.addingTimeInterval(86_400)
        let nextDue = cards.first { $0.due > now }?.due ?? tomorrow
        completion(Timeline(entries: [entry(at: now, cards: cards)], policy: .after(min(tomorrow, nextDue))))
    }

    private func entry(at date: Date, cards: [WidgetDeckSnapshot.Card]) -> ClackpadEntry {
        let word = mode == .word || mode == .combined || mode == .lookup ? WordOfDay.pick(date) : nil
        return ClackpadEntry(date: date, today: word, cards: cards)
    }
}

private struct ClackpadWidgetView: View {
    let mode: WidgetMode
    let entry: ClackpadEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if #available(iOS 17, *) {
            content.containerBackground(Color(red: 0.08, green: 0.07, blue: 0.12), for: .widget)
        } else {
            content.padding().background(Color(red: 0.08, green: 0.07, blue: 0.12))
        }
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(mode.title.uppercased())
                .font(.system(.caption2, design: .monospaced).weight(.semibold))
                .foregroundStyle(Color(red: 0.74, green: 0.67, blue: 1))
            switch mode {
            case .combined where entry.dueCount > 0:
                Text(entry.cards.first?.word ?? "A card is due").font(.title2.bold()).lineLimit(2)
                Text("\(entry.dueCount) due").font(.caption)
            case .combined, .word:
                Text(entry.today?.headword ?? "Dictionary").font(.title2.bold()).lineLimit(2)
                if family != .systemSmall, let sense = entry.today?.senses.first {
                    Text(sense.definition).font(.caption).lineLimit(family == .systemLarge ? 7 : 2)
                }
                Text(entry.date, style: .date).font(.caption2)
            case .due:
                Text("\(entry.dueCount) due now").font(.title2.bold())
                if family != .systemSmall {
                    ForEach(Array(entry.cards.prefix(family == .systemLarge ? 5 : 3).enumerated()), id: \.offset) { _, card in
                        HStack {
                            Text(card.word ?? "Card").lineLimit(1)
                            Spacer()
                            Text(card.due <= entry.date ? "Due" : card.due.formatted(date: .abbreviated, time: .shortened))
                        }.font(.caption)
                    }
                } else if entry.cards.isEmpty {
                    Text("No cards yet").font(.caption)
                }
            case .boxes:
                Text("\(entry.cards.count) cards").font(.title2.bold())
                let counts = (1...5).map { box in entry.cards.filter { $0.box == box }.count }
                HStack(alignment: .center, spacing: 6) {
                    ForEach(counts.indices, id: \.self) { index in
                        VStack(spacing: 3) {
                            Text("\(counts[index])").font(.caption.monospacedDigit())
                            Capsule().fill(Color(red: 0.56, green: 0.48, blue: 1))
                                .frame(height: counts[index] == 0 ? 2 : 3 + 15 * CGFloat(counts[index]) / CGFloat(max(1, counts.max() ?? 1)))
                            Text("\(index + 1)").font(.caption2)
                        }
                        .accessibilityLabel("Box \(index + 1)")
                        .accessibilityValue("\(counts[index]) cards")
                    }
                }
            case .lookup:
                Label("Dictionary", systemImage: "magnifyingglass")
                    .font(.headline)
                if family != .systemSmall {
                    Link("Review", destination: route("review"))
                    Link("Wordbook", destination: route("wordbook"))
                    Link("Word Graph", destination: route("graph", word: entry.today?.headword))
                    if family == .systemLarge {
                        Link("Culture", destination: route("culture"))
                        Link("Studio", destination: route("studio"))
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .foregroundStyle(.white)
        .widgetURL(destination)
    }

    private var destination: URL {
        switch mode {
        case .due, .boxes: return route(entry.dueCount == 0 ? "wordbook" : "review")
        case .combined where entry.dueCount > 0: return route("review")
        case .combined, .word: return route("dictionary", word: entry.today?.headword)
        case .lookup: return route("dictionary")
        }
    }

    private func route(_ target: String, word: String? = nil) -> URL {
        var route = URLComponents()
        route.scheme = "clackpad-ios"
        route.host = target
        if let word { route.queryItems = [URLQueryItem(name: "word", value: word)] }
        return route.url!
    }
}

private enum WordOfDay {
    static func pick(_ date: Date) -> DictionaryEntry? {
        guard let bundle = Bundle.main.resourceURL,
              let content = try? String(contentsOf: bundle.appendingPathComponent("dict_full_en.txt"), encoding: .utf8)
        else { return nil }
        let band = Array(content.split(separator: "\n").dropFirst(5_000).prefix(35_000))
        guard !band.isEmpty else { return nil }
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        let epochDay = Int64((utc.date(from: parts) ?? date).timeIntervalSince1970 / 86_400)
        let start = androidIndex(seed: epochDay, count: band.count)
        for index in 0..<band.count {
            let word = band[(start + index) % band.count]
            guard word.count >= 4, word.utf8.allSatisfy({ (97...122).contains($0) }) else { continue }
            if let entry = DictionaryEntry.lookup(String(word), at: bundle.appendingPathComponent("defs")) {
                return entry
            }
        }
        return nil
    }

    // Java Random(seed).nextInt(bound), so the Android and iOS widgets start
    // at the same corpus position on the same local calendar day.
    private static func androidIndex(seed: Int64, count: Int) -> Int {
        let multiplier: UInt64 = 0x5deece66d
        let mask: UInt64 = (1 << 48) - 1
        var state = (UInt64(bitPattern: seed) ^ multiplier) & mask
        while true {
            state = (state &* multiplier &+ 11) & mask
            let bits = Int(state >> 17)
            if count & (count - 1) == 0 { return (count * bits) >> 31 }
            let index = bits % count
            if bits - index + count - 1 < 1 << 31 { return index }
        }
    }
}
