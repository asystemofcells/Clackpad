import WidgetKit
import SwiftUI

/// Clackpad's five home-screen widgets (docs/widgets.md). Port of ClackpadWidgetProvider.kt, WordOfDayWidgetProvider.kt,
/// DueDeckWidgetProvider.kt, LeitnerBoxesWidgetProvider.kt, LookupPadWidgetProvider.kt and ClackpadWidgets.kt.
///
/// iOS differences, forced by WidgetKit:
///  - Sizes are the three system families (small / medium / large), which are the three Android layouts.
///  - "Pushed, not polled": the app calls `WidgetCenter.shared.reloadAllTimelines()` after every Wordbook write and
///    config import (Android `ClackpadWidgets.refreshAll`); each timeline asks to be redrawn at the next boundary
///    (local midnight or the next card falling due, `WidgetTime.nextRefreshAt`) — the WidgetRefreshReceiver alarm.
///    WidgetKit budgets reloads, so the redraw lands "soon after" the boundary, not to the minute.
///  - Taps open the app through `clackpad://` links (widgetURL / Link): a widget cannot start a screen directly.
///  - Data comes from the App Group the app and keyboard share (the Wordbook) and the bundled WordNet shards.
@main
struct ClackpadWidgetsBundle: WidgetBundle {
    var body: some Widget {
        ReviewAndWordWidget()
        WordOfDayWidget()
        DueDeckWidget()
        LeitnerBoxesWidget()
        LookupPadWidget()
    }
}

// MARK: - Look

enum WidgetPalette {
    static func ground(_ scheme: ColorScheme) -> Color { scheme == .dark ? Color(hex: 0x101018) : Color(hex: 0xF6F4FF) }
    static func ink(_ scheme: ColorScheme) -> Color { scheme == .dark ? Color(hex: 0xF2F2F2) : Color(hex: 0x15131D) }
    static func sub(_ scheme: ColorScheme) -> Color { scheme == .dark ? Color(hex: 0xA3A3B5) : Color(hex: 0x55536A) }
    static func accent(_ scheme: ColorScheme) -> Color { scheme == .dark ? Color(hex: 0x8E7BFF) : Color(hex: 0x5B45E0) }
    static func pad(_ scheme: ColorScheme) -> Color { scheme == .dark ? Color(hex: 0x1B1830) : Color(hex: 0xE7E3FA) }
}

extension Color {
    init(hex: UInt32) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: 1)
    }
}

/// The monospace upper-case label every card starts with ("REVIEW · 3 DUE").
struct WidgetLabel: View {
    let text: String
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Text(text.uppercased())
            .font(.system(size: 11, weight: .semibold, design: .monospaced))
            .foregroundColor(WidgetPalette.accent(scheme))
            .lineLimit(1)
    }
}

extension View {
    /// The card ground: iOS 17 requires `containerBackground`; earlier systems take a plain background.
    func widgetGround() -> some View { modifier(WidgetGround()) }
}

private struct WidgetGround: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    func body(content: Content) -> some View {
        if #available(iOSApplicationExtension 17.0, *) {
            content.containerBackground(for: .widget) { WidgetPalette.ground(scheme) }
        } else {
            content.padding().background(WidgetPalette.ground(scheme))
        }
    }
}

enum WidgetText {
    static func time(_ ms: Int64) -> String {
        let f = DateFormatter(); f.timeStyle = .short; f.dateStyle = .none
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }
    static func asOf(_ ms: Int64) -> String { "as of \(time(ms))" }
    static func today(_ ms: Int64) -> String {
        let f = DateFormatter(); f.setLocalizedDateFormatFromTemplate("EEEdMMM")
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }
    static func pos(_ p: String) -> String {
        switch p { case "n": return "noun"; case "v": return "verb"; case "adj", "a", "s": return "adjective"; case "adv", "r": return "adverb"; default: return p }
    }
    static func sense(_ s: WidgetSense) -> String { "\(pos(s.pos)) · \(s.gloss)" }
    static func dueLabel(_ label: DueLabel, dueAt: Int64) -> String {
        switch label {
        case .due: return "due"
        case .today: return time(dueAt)
        case .tomorrow: return "tomorrow"
        case .thisWeek(let d): let f = DateFormatter(); f.setLocalizedDateFormatFromTemplate("EEE"); return f.string(from: d)
        case .later(let d): let f = DateFormatter(); f.setLocalizedDateFormatFromTemplate("dMMM"); return f.string(from: d)
        }
    }
    static func plural(_ n: Int, _ one: String, _ other: String) -> String { n == 1 ? one.replacingOccurrences(of: "%d", with: "\(n)") : other.replacingOccurrences(of: "%d", with: "\(n)") }
}

/// The next redraw: local midnight or the next card falling due.
func widgetPolicy(now: Int64, dueTimes: [Int64]) -> TimelineReloadPolicy {
    let at = WidgetTime.nextRefreshAt(now: now, dueTimes: dueTimes)
    return .after(Date(timeIntervalSince1970: Double(at) / 1000))
}

func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

// MARK: - 1. Review & Word of the Day (`card`, ClackpadWidgetProvider)

struct CardEntry: TimelineEntry {
    enum Face {
        case review(ReviewFace)
        case word(WordCard)
        case error
    }
    let date: Date
    let face: Face
    let asOf: Int64
}

struct ReviewAndWordProvider: TimelineProvider {
    func placeholder(in context: Context) -> CardEntry { CardEntry(date: Date(), face: .word(WidgetSamples.word), asOf: nowMs()) }
    func getSnapshot(in context: Context, completion: @escaping (CardEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : load())
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<CardEntry>) -> Void) {
        let e = load()
        completion(Timeline(entries: [e], policy: widgetPolicy(now: e.asOf, dueTimes: WidgetData.dueTimes())))
    }

    /// A due card wins; else the word of the day. The lenient Wordbook read is deliberate: an unreadable Wordbook has no
    /// due card, so this falls through to the word of the day, which claims nothing about the Wordbook.
    private func load() -> CardEntry {
        let now = nowMs()
        let cards = (try? WidgetData.cards()) ?? []
        if let face = WidgetDeck.reviewFace(cards, now: now, showWords: !WidgetData.wordsHidden()) {
            return CardEntry(date: Date(), face: .review(face), asOf: now)
        }
        if let card = WidgetData.wordOfDay() { return CardEntry(date: Date(), face: .word(card), asOf: now) }
        return CardEntry(date: Date(), face: .error, asOf: now)
    }
}

struct ReviewAndWordWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ClackpadReviewAndWord", provider: ReviewAndWordProvider()) { entry in
            CardWidgetView(entry: entry, swapsToReview: true)
        }
        .configurationDisplayName("Clackpad: Review & Word of the Day")
        .description("Shows a due flashcard to review, or a new word of the day when nothing's due. Tap to open.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

// MARK: - 2. Word of the Day (`card`, WordOfDayWidgetProvider)

struct WordOfDayProvider: TimelineProvider {
    func placeholder(in context: Context) -> CardEntry { CardEntry(date: Date(), face: .word(WidgetSamples.word), asOf: nowMs()) }
    func getSnapshot(in context: Context, completion: @escaping (CardEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : load())
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<CardEntry>) -> Void) {
        let e = load()
        // Only midnight matters to this one.
        completion(Timeline(entries: [e], policy: widgetPolicy(now: e.asOf, dueTimes: [])))
    }
    private func load() -> CardEntry {
        let now = nowMs()
        if let card = WidgetData.wordOfDay() { return CardEntry(date: Date(), face: .word(card), asOf: now) }
        return CardEntry(date: Date(), face: .error, asOf: now)
    }
}

struct WordOfDayWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ClackpadWordOfDay", provider: WordOfDayProvider()) { entry in
            CardWidgetView(entry: entry, swapsToReview: false)
        }
        .configurationDisplayName("Clackpad: Word of the Day")
        .description("Today's word from the on-device dictionary, with its meanings and related words. A new word at midnight.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct CardWidgetView: View {
    let entry: CardEntry
    let swapsToReview: Bool
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        content.widgetGround()
    }

    @ViewBuilder private var content: some View {
        switch entry.face {
        case .review(let f): review(f).widgetURL(WidgetLink.review())
        case .word(let w): word(w).widgetURL(WidgetLink.lookUp(w.word))
        case .error: error.widgetURL(WidgetLink.search())
        }
    }

    private func review(_ f: ReviewFace) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if family == .systemSmall {
                WidgetLabel(text: "Review · \(f.dueCount) due")
            } else {
                HStack { WidgetLabel(text: "Review"); Spacer(); WidgetLabel(text: "\(f.dueCount) due") }
            }
            Text(f.word ?? "A card is due")
                .font(.system(size: f.word == nil ? 18 : 26, weight: .bold))
                .foregroundColor(WidgetPalette.ink(scheme))
                .lineLimit(1).minimumScaleFactor(0.6)
            if family != .systemSmall {
                Text("Tap to recall it in Review · \(WidgetText.asOf(entry.asOf))")
                    .font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(2)
            }
            if family == .systemLarge {
                Text("Box \(f.box) of \(WidgetDeck.boxCount) · \(WidgetText.asOf(entry.asOf))")
                    .font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme))
                Spacer()
                HStack(spacing: 8) {
                    WidgetPad(title: "Review", systemImage: "rectangle.stack", url: WidgetLink.review())
                    WidgetPad(title: "Wordbook", systemImage: "book", url: WidgetLink.wordbook())
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
    }

    private func word(_ w: WordCard) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            if family == .systemSmall {
                WidgetLabel(text: "Word of the day")
            } else {
                HStack { WidgetLabel(text: "Word of the day"); Spacer(); WidgetLabel(text: WidgetText.today(entry.asOf)) }
            }
            Text(w.word)
                .font(.system(size: 26, weight: .bold, design: .serif))
                .foregroundColor(WidgetPalette.ink(scheme))
                .lineLimit(1).minimumScaleFactor(0.6)
            if family != .systemSmall, let s = w.senses.first {
                Text(WidgetText.sense(s)).font(.system(size: 14)).foregroundColor(WidgetPalette.ink(scheme).opacity(0.85))
                    .lineLimit(family == .systemLarge ? 3 : 2)
            }
            if family == .systemLarge {
                if w.senses.count > 1 {
                    Text(WidgetText.sense(w.senses[1])).font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(2)
                }
                if !w.also.isEmpty {
                    Text("also: " + w.also.joined(separator: ", ")).font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(2)
                } else if !w.opposite.isEmpty {
                    Text("opposite: " + w.opposite.joined(separator: ", ")).font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(2)
                }
                Spacer()
                HStack(spacing: 8) {
                    WidgetPad(title: "Look up", systemImage: "magnifyingglass", url: WidgetLink.lookUp(w.word))
                    WidgetPad(title: "Word graph", systemImage: "point.3.connected.trianglepath.dotted", url: WidgetLink.graph(w.word))
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    private var error: some View {
        VStack(alignment: .leading, spacing: 6) {
            WidgetLabel(text: "Word of the day")
            Text("Not loaded").font(.system(size: 16, weight: .semibold)).foregroundColor(WidgetPalette.ink(scheme))
            if family != .systemSmall {
                Text("Today's word couldn't be loaded. Tap to open the dictionary.")
                    .font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

/// A tappable pad (Look Up widget, large card buttons): icon over label, at least 44pt tall.
struct WidgetPad: View {
    let title: String
    let systemImage: String
    let url: URL
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        Link(destination: url) {
            VStack(spacing: 3) {
                Image(systemName: systemImage).font(.system(size: 15, weight: .semibold))
                Text(title).font(.system(size: 12, weight: .medium)).lineLimit(1).minimumScaleFactor(0.8)
            }
            .foregroundColor(WidgetPalette.ink(scheme))
            .frame(maxWidth: .infinity, minHeight: 48)
            .background(RoundedRectangle(cornerRadius: 12).fill(WidgetPalette.pad(scheme)))
        }
        .accessibilityLabel(title)
    }
}

// MARK: - 3. Due Cards (`list`, DueDeckWidgetProvider)

struct DeckEntry: TimelineEntry {
    let date: Date
    let asOf: Int64
    let summary: DeckSummary?
    let rows: DeckRows?
    let wordsHidden: Bool
    var failed: Bool { summary == nil }
}

struct DueDeckProvider: TimelineProvider {
    func placeholder(in context: Context) -> DeckEntry { WidgetSamples.deck }
    func getSnapshot(in context: Context, completion: @escaping (DeckEntry) -> Void) {
        completion(context.isPreview ? WidgetSamples.deck : load())
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<DeckEntry>) -> Void) {
        let e = load()
        completion(Timeline(entries: [e], policy: widgetPolicy(now: e.asOf, dueTimes: WidgetData.dueTimes())))
    }
    /// The strict read: a Wordbook that cannot be read is the error face, not "No cards yet".
    private func load() -> DeckEntry {
        let now = nowMs()
        let hidden = WidgetData.wordsHidden()
        guard let cards = try? WidgetData.cards() else {
            return DeckEntry(date: Date(), asOf: now, summary: nil, rows: nil, wordsHidden: hidden)
        }
        return DeckEntry(date: Date(), asOf: now, summary: WidgetDeck.summary(cards, now: now),
                         rows: WidgetDeck.rows(cards, now: now, max: 5, showWords: !hidden), wordsHidden: hidden)
    }
}

struct DueDeckWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ClackpadDueDeck", provider: DueDeckProvider()) { entry in
            DueDeckView(entry: entry)
        }
        .configurationDisplayName("Clackpad: Due Cards")
        .description("Which Wordbook cards are due for review, and when the next ones come up.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct DueDeckView: View {
    let entry: DeckEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .widgetURL((entry.summary?.dueCount ?? 0) > 0 ? WidgetLink.review() : WidgetLink.wordbook())
            .widgetGround()
    }

    @ViewBuilder private var content: some View {
        if let s = entry.summary, let rows = entry.rows {
            if s.total == 0 {
                VStack(alignment: .leading, spacing: 6) {
                    WidgetLabel(text: "Due cards")
                    Text("No cards yet").font(.system(size: 16, weight: .semibold)).foregroundColor(WidgetPalette.ink(scheme))
                    if family != .systemSmall {
                        Text("Look up a word in the Dictionary and it joins your deck.")
                            .font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
                    }
                    Spacer(minLength: 0)
                }
            } else if family == .systemSmall {
                VStack(alignment: .leading, spacing: 4) {
                    WidgetLabel(text: "Due cards")
                    Spacer(minLength: 0)
                    Text("\(s.dueCount)").font(.system(size: 40, weight: .bold, design: .monospaced))
                        .foregroundColor(WidgetPalette.ink(scheme))
                    Text("due now").font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
                    Text(s.dueCount > 0 ? "Tap to review" : (s.nextDueAt.map { "Next: " + WidgetText.dueLabel(WidgetTime.dueLabel(now: entry.asOf, dueAt: $0), dueAt: $0) } ?? "Nothing due"))
                        .font(.system(size: 12)).foregroundColor(WidgetPalette.accent(scheme)).lineLimit(1)
                }
            } else {
                list(s, rows)
            }
        } else {
            VStack(alignment: .leading, spacing: 6) {
                WidgetLabel(text: "Due cards")
                Text("Couldn't read your Wordbook. Tap to open the Dictionary.")
                    .font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
                Spacer(minLength: 0)
            }
        }
    }

    private func list(_ s: DeckSummary, _ rows: DeckRows) -> some View {
        let max = family == .systemLarge ? 5 : 3
        return VStack(alignment: .leading, spacing: 4) {
            HStack {
                WidgetLabel(text: "Due cards")
                Spacer()
                WidgetLabel(text: s.dueCount > 0 ? "\(s.dueCount) due" : "Nothing due")
            }
            if entry.wordsHidden {
                Text("Words are hidden on the home screen. Change it in Settings › Privacy.")
                    .font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(3)
            } else {
                ForEach(Array(rows.rows.prefix(max).enumerated()), id: \.offset) { _, r in
                    HStack(spacing: 8) {
                        Text(r.due ? "●" : "○").font(.system(size: 12)).foregroundColor(WidgetPalette.accent(scheme))
                            .accessibilityLabel(r.due ? "due" : "coming up")
                        Text(r.word).font(.system(size: 15, weight: .semibold)).foregroundColor(WidgetPalette.ink(scheme)).lineLimit(1)
                        Spacer()
                        Text(r.due ? "due · Box \(r.box)" : WidgetText.dueLabel(WidgetTime.dueLabel(now: entry.asOf, dueAt: r.dueAt), dueAt: r.dueAt))
                            .font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(1)
                    }
                    .frame(minHeight: 22)
                }
                if rows.withheld > 0 {
                    Text(WidgetText.plural(rows.withheld, "%d word not shown", "%d words not shown"))
                        .font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme))
                }
            }
            Spacer(minLength: 0)
            Text(family == .systemLarge
                 ? WidgetText.plural(s.total, "%d card in your Wordbook", "%d cards in your Wordbook") + " · " + WidgetText.asOf(entry.asOf)
                 : WidgetText.asOf(entry.asOf))
                .font(.system(size: 11)).foregroundColor(WidgetPalette.sub(scheme)).lineLimit(1)
        }
    }
}

// MARK: - 4. Leitner Boxes (`progress`, LeitnerBoxesWidgetProvider)

struct BoxesEntry: TimelineEntry {
    let date: Date
    let asOf: Int64
    let summary: DeckSummary?
}

struct LeitnerBoxesProvider: TimelineProvider {
    func placeholder(in context: Context) -> BoxesEntry { BoxesEntry(date: Date(), asOf: nowMs(), summary: WidgetSamples.deck.summary) }
    func getSnapshot(in context: Context, completion: @escaping (BoxesEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : load())
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<BoxesEntry>) -> Void) {
        let e = load()
        completion(Timeline(entries: [e], policy: widgetPolicy(now: e.asOf, dueTimes: WidgetData.dueTimes())))
    }
    private func load() -> BoxesEntry {
        let now = nowMs()
        guard let cards = try? WidgetData.cards() else { return BoxesEntry(date: Date(), asOf: now, summary: nil) }
        return BoxesEntry(date: Date(), asOf: now, summary: WidgetDeck.summary(cards, now: now))
    }
}

struct LeitnerBoxesWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ClackpadLeitnerBoxes", provider: LeitnerBoxesProvider()) { entry in
            LeitnerBoxesView(entry: entry)
        }
        .configurationDisplayName("Clackpad: Leitner Boxes")
        .description("How the words in your Wordbook are spread across the five review boxes.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct LeitnerBoxesView: View {
    let entry: BoxesEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .widgetURL((entry.summary?.dueCount ?? 0) > 0 ? WidgetLink.review() : WidgetLink.wordbook())
            .widgetGround()
    }

    @ViewBuilder private var content: some View {
        if let s = entry.summary {
            if s.total == 0 {
                VStack(alignment: .leading, spacing: 6) {
                    WidgetLabel(text: "Leitner boxes")
                    Text("No words yet").font(.system(size: 16, weight: .semibold)).foregroundColor(WidgetPalette.ink(scheme))
                    if family != .systemSmall {
                        Text("Look up a word in the Dictionary to start your first box.").font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
                    }
                    Spacer(minLength: 0)
                }
            } else {
                switch family {
                case .systemSmall: small(s)
                case .systemLarge: large(s)
                default: medium(s)
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 6) {
                WidgetLabel(text: "Leitner boxes")
                Text("Couldn't read your Wordbook. Tap to open the Dictionary.").font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
                Spacer(minLength: 0)
            }
        }
    }

    private func bar(_ value: Int, of total: Int) -> some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(WidgetPalette.pad(scheme))
                Capsule().fill(WidgetPalette.accent(scheme))
                    .frame(width: total > 0 ? max(4, g.size.width * CGFloat(value) / CGFloat(total)) : 0)
            }
        }
        .frame(height: 6)
    }

    private func small(_ s: DeckSummary) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            WidgetLabel(text: "Leitner boxes")
            Spacer(minLength: 0)
            Text("\(s.topBoxCount) of \(s.total)").font(.system(size: 26, weight: .bold, design: .monospaced)).foregroundColor(WidgetPalette.ink(scheme))
                .lineLimit(1).minimumScaleFactor(0.6)
            Text("in box \(s.topBox)").font(.system(size: 13)).foregroundColor(WidgetPalette.sub(scheme))
            bar(s.topBoxCount, of: s.total)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Box \(s.topBox): \(s.topBoxCount) of \(s.total) words")
    }

    private func medium(_ s: DeckSummary) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            WidgetLabel(text: "Leitner boxes")
            HStack(spacing: 0) {
                ForEach(0..<s.boxCounts.count, id: \.self) { i in
                    VStack(spacing: 2) {
                        Text("\(s.boxCounts[i])").font(.system(size: 18, weight: .bold, design: .monospaced))
                            .foregroundColor(WidgetPalette.ink(scheme)).lineLimit(1).minimumScaleFactor(0.6)
                        Text("Box \(i + 1)").font(.system(size: 11)).foregroundColor(WidgetPalette.sub(scheme))
                    }
                    .frame(maxWidth: .infinity)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Box \(i + 1): \(s.boxCounts[i]) of \(s.total) words")
                }
            }
            Spacer(minLength: 0)
            bar(s.topBoxCount, of: s.total)
            Text("\(s.topBoxCount) of \(s.total) in box \(s.topBox)").font(.system(size: 12)).foregroundColor(WidgetPalette.sub(scheme))
        }
    }

    private func large(_ s: DeckSummary) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            WidgetLabel(text: "Leitner boxes")
            ForEach(0..<s.boxCounts.count, id: \.self) { i in
                HStack(spacing: 8) {
                    let days = WidgetDeck.boxDays[min(i, WidgetDeck.boxDays.count - 1)]
                    Text("Box \(i + 1) · " + (days == 1 ? "daily" : "every \(days) days"))
                        .font(.system(size: 13)).foregroundColor(WidgetPalette.ink(scheme)).lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    bar(s.boxCounts[i], of: s.total).frame(maxWidth: 80)
                    Text("\(s.boxCounts[i])").font(.system(size: 13, weight: .bold, design: .monospaced))
                        .foregroundColor(WidgetPalette.ink(scheme)).frame(minWidth: 30, alignment: .trailing)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Box \(i + 1): \(s.boxCounts[i]) of \(s.total) words")
            }
            Spacer(minLength: 0)
            Text("\(s.dueCount) due now · \(WidgetText.asOf(entry.asOf))").font(.system(size: 11)).foregroundColor(WidgetPalette.sub(scheme))
        }
    }
}

// MARK: - 5. Look Up (`pads`, LookupPadWidgetProvider)

struct PadsEntry: TimelineEntry {
    let date: Date
    let word: String?
}

struct LookupPadProvider: TimelineProvider {
    func placeholder(in context: Context) -> PadsEntry { PadsEntry(date: Date(), word: "lucid") }
    func getSnapshot(in context: Context, completion: @escaping (PadsEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : PadsEntry(date: Date(), word: WidgetData.wordOfDayHeadword()))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<PadsEntry>) -> Void) {
        completion(Timeline(entries: [PadsEntry(date: Date(), word: WidgetData.wordOfDayHeadword())],
                            policy: widgetPolicy(now: nowMs(), dueTimes: [])))
    }
}

struct LookupPadWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ClackpadLookupPad", provider: LookupPadProvider()) { entry in
            LookupPadView(entry: entry)
        }
        .configurationDisplayName("Clackpad: Look Up")
        .description("Look up a word, or jump straight to Review, the Wordbook, the word graph, the typing test, the Culture game or the keyboard settings.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct LookupPadView: View {
    let entry: PadsEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(spacing: 8) {
            // A widget cannot hold a text field: the bar opens the Dictionary with its search focused.
            Link(destination: WidgetLink.search()) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                    Text("Look up a word…").lineLimit(1)
                    Spacer(minLength: 0)
                }
                .font(.system(size: 14))
                .foregroundColor(WidgetPalette.sub(scheme))
                .padding(.horizontal, 12)
                .frame(maxWidth: .infinity, minHeight: family == .systemSmall ? 60 : 44)
                .background(RoundedRectangle(cornerRadius: 14).fill(WidgetPalette.pad(scheme)))
            }
            .accessibilityLabel("Open the dictionary to look up a word")
            if family != .systemSmall {
                HStack(spacing: 8) {
                    WidgetPad(title: "Review", systemImage: "rectangle.stack", url: WidgetLink.review())
                    WidgetPad(title: "Wordbook", systemImage: "book", url: WidgetLink.wordbook())
                    WidgetPad(title: "Graph", systemImage: "point.3.connected.trianglepath.dotted", url: WidgetLink.graph(entry.word))
                }
            }
            if family == .systemLarge {
                HStack(spacing: 8) {
                    WidgetPad(title: "Typing", systemImage: "keyboard", url: WidgetLink.typing())
                    WidgetPad(title: "Culture", systemImage: "gamecontroller", url: WidgetLink.culture())
                    WidgetPad(title: "Keyboard", systemImage: "gearshape", url: WidgetLink.keyboard())
                }
            }
            Spacer(minLength: 0)
        }
        .widgetURL(WidgetLink.search())
        .widgetGround()
    }
}

// MARK: - Previews / placeholders

enum WidgetSamples {
    static let word = WordCard(word: "lucid",
                               senses: [WidgetSense(pos: "adj", gloss: "(of language) transparently clear", syn: ["limpid", "pellucid", "perspicuous"], ant: [])],
                               also: ["limpid", "pellucid", "perspicuous"], opposite: [])
    static var deck: DeckEntry {
        let now = nowMs()
        let cards = [WidgetCard(word: "ample", box: 2, dueAt: now - 60_000), WidgetCard(word: "lucid", box: 1, dueAt: now - 30_000),
                     WidgetCard(word: "tacit", box: 3, dueAt: now + 86_400_000), WidgetCard(word: "wane", box: 5, dueAt: now + 3 * 86_400_000)]
        return DeckEntry(date: Date(), asOf: now, summary: WidgetDeck.summary(cards, now: now),
                         rows: WidgetDeck.rows(cards, now: now, max: 5), wordsHidden: false)
    }
}
