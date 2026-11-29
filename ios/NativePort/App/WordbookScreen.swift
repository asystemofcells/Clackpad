import Combine
import SwiftUI
import WidgetKit

struct WordbookCard: Codable, Identifiable {
    let word: String
    let added: Date
    var schedule: ReviewSchedule
    private var dictionaryLanguage: DictionaryLanguage?
    var language: DictionaryLanguage { dictionaryLanguage ?? .english }
    var id: String { language == .english ? word : language.rawValue + ":" + word }

    init(word: String, added: Date, schedule: ReviewSchedule, language: DictionaryLanguage = .english) {
        self.word = word
        self.added = added
        self.schedule = schedule
        dictionaryLanguage = language
    }
}

@MainActor
final class Wordbook: ObservableObject {
    @Published private(set) var cards: [WordbookCard] = []
    @Published private(set) var failed = false
    @Published private(set) var widgetsShowWords = UserDefaults.standard.bool(forKey: "wordbookWidgetWords")
    private let folder: URL
    private var opened = false

    init() {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["CLACKPAD_TEST_WORDBOOK"],
           let id = UUID(uuidString: value) {
            folder = FileManager.default.temporaryDirectory.appendingPathComponent("Wordbook-" + id.uuidString)
            return
        }
        #endif
        folder = support.appendingPathComponent("Wordbook", isDirectory: true)
    }

    func load() {
        guard !opened else { return }
        opened = true
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let items = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
            cards = items.filter { $0.pathExtension == "json" }.compactMap { file in
                guard let data = try? Data(contentsOf: file) else { return nil }
                return try? JSONDecoder().decode(WordbookCard.self, from: data)
            }.sorted { $0.added > $1.added }
            publishWidgets()
        } catch {
            failed = true
            opened = false
        }
    }

    func record(_ word: String, language: DictionaryLanguage = .english, at date: Date = Date()) {
        load()
        guard opened, !cards.contains(where: { $0.word == word && $0.language == language }),
              cards.count < 20_000 else { return }
        write(WordbookCard(word: word, added: date, schedule: ReviewSchedule(due: date), language: language))
    }

    func grade(_ card: WordbookCard, as grade: ReviewGrade, at date: Date) -> WordbookCard? {
        var next = card
        next.schedule = ReviewScheduler.grade(card.schedule, as: grade, at: date)
        return write(next) ? next : nil
    }

    func remove(_ card: WordbookCard) {
        do {
            try FileManager.default.removeItem(at: url(card.id))
            cards.removeAll { $0.id == card.id }
            publishWidgets()
        } catch {
            failed = true
        }
    }

    func showWidgetWords(_ showing: Bool) {
        widgetsShowWords = showing
        UserDefaults.standard.set(showing, forKey: "wordbookWidgetWords")
        publishWidgets()
    }

    func due(at date: Date) -> [WordbookCard] {
        var fresh = 0
        var review = 0
        return cards.filter { $0.schedule.due <= date }.sorted { $0.schedule.due < $1.schedule.due }.filter {
            if $0.schedule.lastReview == nil {
                fresh += 1
                return fresh <= 20
            }
            review += 1
            return review <= 200
        }
    }

    @discardableResult
    private func write(_ card: WordbookCard) -> Bool {
        do {
            try JSONEncoder().encode(card).write(to: url(card.id), options: .atomic)
            if let index = cards.firstIndex(where: { $0.id == card.id }) {
                cards[index] = card
            } else {
                cards.insert(card, at: 0)
            }
            failed = false
            publishWidgets()
            return true
        } catch {
            failed = true
            return false
        }
    }

    private func publishWidgets() {
        guard folder.lastPathComponent == "Wordbook" else { return }
        let cards = cards.sorted { $0.schedule.due < $1.schedule.due }.map { card in
            let stability = card.schedule.stability ?? 0
            let box = 1 + [2.0, 7, 21, 60].filter { stability >= $0 }.count
            let word = widgetsShowWords && card.word.allSatisfy({ "abcdefghijklmnopqrstuvwxyz'-".contains($0) })
                ? card.word : nil
            return WidgetDeckSnapshot.Card(word: word, due: card.schedule.due, box: box)
        }
        if (try? WidgetDeckSnapshot(cards: cards).save()) != nil {
            WidgetCenter.shared.reloadAllTimelines()
        }
    }

    private func url(_ word: String) -> URL {
        let filename = Data(word.utf8).base64EncodedString().replacingOccurrences(of: "/", with: "_")
        return folder.appendingPathComponent(filename).appendingPathExtension("json")
    }
}

struct WordbookScreen: View {
    @EnvironmentObject private var wordbook: Wordbook
    @State private var query = ""

    var body: some View {
        List {
            Section {
                NavigationLink(destination: ReviewScreen()) {
                    Label("Review", systemImage: "rectangle.on.rectangle")
                }
                Text("\(wordbook.due(at: Date()).count) due").foregroundStyle(.secondary)
                Toggle("Show words in widgets", isOn: Binding(get: { wordbook.widgetsShowWords },
                                                                set: wordbook.showWidgetWords))
            }
            Section("Lookup history") {
                if wordbook.cards.isEmpty { Text("Look up a word to add it to your Wordbook.") }
                ForEach(wordbook.cards.filter { query.isEmpty || $0.word.localizedCaseInsensitiveContains(query) }) { card in
                    NavigationLink(destination: DictionaryScreen(initialWord: card.word, language: card.language)) {
                        HStack {
                            Text(card.word)
                            if card.language != .english {
                                Text(card.language.title).font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text(card.schedule.lastReview == nil ? "New" : card.schedule.due.formatted(date: .abbreviated, time: .omitted))
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .swipeActions {
                        Button(role: .destructive) { wordbook.remove(card) } label: { Label("Remove", systemImage: "trash") }
                    }
                }
            }
        }
        .searchable(text: $query, prompt: "Search Wordbook")
        .navigationTitle("Wordbook")
        .task { wordbook.load() }
    }
}

struct ReviewScreen: View {
    @EnvironmentObject private var wordbook: Wordbook
    @State private var queue: [WordbookCard] = []
    @State private var started = false
    @State private var revealed = false
    @State private var definition: DictionaryEntry?
    @State private var graded = 0
    @State private var shownAt = Date()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if let card = queue.first {
                    Text("\(queue.count) remaining")
                        .foregroundStyle(.secondary)
                    Text(card.word)
                        .font(.system(.largeTitle, design: .monospaced).weight(.semibold))
                    if revealed {
                        ForEach(Array((definition?.senses ?? []).prefix(3).enumerated()), id: \.offset) { _, sense in
                            VStack(alignment: .leading, spacing: 4) {
                                Text(sense.partOfSpeech).font(.caption).foregroundStyle(.secondary)
                                Text(sense.definition)
                                if let example = sense.examples.first { Text(example).italic() }
                            }
                        }
                        if definition != nil {
                            Text(card.language.credit).font(.footnote).foregroundStyle(.secondary)
                        }
                        if definition == nil { Text("No definition available.").foregroundStyle(.secondary) }
                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())]) {
                            ForEach(ReviewGrade.allCases, id: \.rawValue) { grade in
                                Button {
                                    apply(grade, to: card)
                                } label: {
                                    VStack(spacing: 4) {
                                        Text(grade.title).fontWeight(.semibold)
                                        Text(interval(grade, card: card)).font(.caption)
                                    }
                                    .frame(maxWidth: .infinity)
                                }
                                .buttonStyle(.bordered)
                                .accessibilityIdentifier("review." + grade.title)
                            }
                        }
                    } else {
                        Button("Reveal") { revealed = true }.buttonStyle(.borderedProminent)
                    }
                } else if started {
                    Text(graded == 0 ? "No cards due" : "Review complete")
                        .font(.system(.title2, design: .monospaced))
                    if graded > 0 { Text("\(graded) graded").foregroundStyle(.secondary) }
                } else {
                    ProgressView()
                }
                if wordbook.failed { Text("Wordbook changes couldn’t be saved.").foregroundStyle(.secondary) }
            }
            .frame(maxWidth: 600, alignment: .leading)
            .padding(20)
        }
        .navigationTitle("Review")
        .task {
            guard !started else { return }
            wordbook.load()
            queue = wordbook.due(at: Date())
            started = true
        }
        .task(id: queue.first?.id) {
            guard let card = queue.first, let directory = Bundle.main.resourceURL else { return }
            let found = await Task.detached { card.language.lookup(card.word, at: directory) }.value
            guard !Task.isCancelled else { return }
            definition = found
        }
    }

    private func interval(_ grade: ReviewGrade, card: WordbookCard) -> String {
        let projected = ReviewScheduler.grade(card.schedule, as: grade, at: shownAt, fuzz: false)
        let seconds = projected.due.timeIntervalSince(shownAt)
        return seconds >= 86_400 ? "\(Int(seconds / 86_400))d" : "\(Int(seconds / 60))m"
    }

    private func apply(_ grade: ReviewGrade, to card: WordbookCard) {
        let date = Date()
        guard let next = wordbook.grade(card, as: grade, at: date) else { return }
        queue.removeFirst()
        if next.schedule.due.timeIntervalSince(date) <= 20 * 60 { queue.append(next) }
        if queue.first?.id != card.id { definition = nil }
        revealed = false
        shownAt = date
        graded += 1
    }
}
