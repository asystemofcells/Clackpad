import SwiftUI

struct DictionaryScreen: View {
    @EnvironmentObject private var wordbook: Wordbook
    @FocusState private var searchFocused: Bool
    private let focusSearch: Bool
    @State private var query = ""
    @State private var submitted = ""
    @State private var entry: DictionaryEntry?
    @State private var diagrams: [DictionaryLanguage.StrokeDiagram] = []
    @State private var isLoading = false
    @State private var language: DictionaryLanguage

    init(initialWord: String = "", focusSearch: Bool = false, language: DictionaryLanguage = .english) {
        self.focusSearch = focusSearch
        _query = State(initialValue: initialWord)
        _submitted = State(initialValue: initialWord)
        _language = State(initialValue: language)
    }

    var body: some View {
        List {
            Section {
                let corpora = DictionaryLanguage.bundled(at: Bundle.main.resourceURL)
                if corpora.count > 1 {
                    Picker("Dictionary language", selection: $language) {
                        ForEach(corpora) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.menu)
                    .accessibilityIdentifier("dictionary.language")
                }
                TextField("Look up a word", text: $query)
                    .focused($searchFocused)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .onSubmit(lookUp)
                Button("Look up", action: lookUp)
                    .disabled(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            if isLoading {
                ProgressView()
            } else if let entry {
                Section(entry.headword) {
                    NavigationLink(destination: DictionaryGraphScreen(initialWord: entry.headword, language: language)) {
                        Label("Word Graph", systemImage: "point.3.connected.trianglepath.dotted")
                    }
                    ForEach(Array(entry.senses.enumerated()), id: \.offset) { _, sense in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(sense.partOfSpeech).font(.caption).foregroundStyle(.secondary)
                            if let reading = sense.reading { Text(reading).font(.caption).foregroundStyle(.secondary) }
                            Text(sense.definition)
                            if !sense.examples.isEmpty {
                                Text(sense.examples.joined(separator: "\n")).italic()
                            }
                            links(sense.synonyms, label: "Synonyms")
                            links(sense.antonyms, label: "Antonyms")
                            if sense.synonyms.isEmpty { links(sense.related, label: "Related") }
                        }
                        .padding(.vertical, 4)
                    }
                }
                if !diagrams.isEmpty {
                    Section("Stroke order") { DictionaryStrokeView(diagrams: diagrams) }
                }
            } else if !submitted.isEmpty {
                Text("No definition found for “\(submitted)”.").foregroundStyle(.secondary)
            }

            Section {
                NavigationLink(destination: WordbookScreen()) {
                    Label("Wordbook", systemImage: "text.book.closed")
                }
                Text(language.credit).font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Dictionary & Thesaurus")
        .task { if focusSearch { searchFocused = true } }
        .task(id: language.rawValue + "\n" + submitted) {
            guard !submitted.isEmpty, let resource = Bundle.main.resourceURL else { return }
            let word = submitted
            let selected = language
            isLoading = true
            let value = await Task.detached(priority: .userInitiated) {
                let entry = selected.lookup(word, at: resource)
                return (entry, entry.map { selected.diagrams(for: $0.headword, at: resource) } ?? [])
            }.value
            guard !Task.isCancelled else { return }
            (entry, diagrams) = value
            if let entry {
                wordbook.record(entry.headword, language: selected)
                AnalyticsStorage.recordLookup(entry.headword)
            }
            isLoading = false
        }
    }

    private func lookUp() {
        submitted = query
        searchFocused = false
    }

    @ViewBuilder
    private func links(_ words: [String], label: String) -> some View {
        if !words.isEmpty {
            Text(label).font(.caption).foregroundStyle(.secondary)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(Array(words.enumerated()), id: \.offset) { _, word in
                        Button(word) {
                            query = word
                            submitted = word
                        }
                        .buttonStyle(.borderless)
                    }
                }
            }
        }
    }
}
