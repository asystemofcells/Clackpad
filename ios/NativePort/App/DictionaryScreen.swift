import SwiftUI

struct DictionaryScreen: View {
    @EnvironmentObject private var wordbook: Wordbook
    @FocusState private var searchFocused: Bool
    private let focusSearch: Bool
    @State private var query = ""
    @State private var submitted = ""
    @State private var entry: DictionaryEntry?
    @State private var isLoading = false

    init(initialWord: String = "", focusSearch: Bool = false) {
        self.focusSearch = focusSearch
        _query = State(initialValue: initialWord)
        _submitted = State(initialValue: initialWord)
    }

    var body: some View {
        List {
            Section {
                TextField("Look up a word", text: $query)
                    .focused($searchFocused)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .onSubmit { submitted = query }
                Button("Look up") { submitted = query }
                    .disabled(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            if isLoading {
                ProgressView()
            } else if let entry {
                Section(entry.headword) {
                    NavigationLink(destination: DictionaryGraphScreen(initialWord: entry.headword)) {
                        Label("Word Graph", systemImage: "point.3.connected.trianglepath.dotted")
                    }
                    ForEach(Array(entry.senses.enumerated()), id: \.offset) { _, sense in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(sense.partOfSpeech).font(.caption).foregroundStyle(.secondary)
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
            } else if !submitted.isEmpty {
                Text("No definition found for “\(submitted)”.").foregroundStyle(.secondary)
            }

            Section {
                NavigationLink(destination: WordbookScreen()) {
                    Label("Wordbook", systemImage: "text.book.closed")
                }
                Text("WordNet 3.0").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Dictionary & Thesaurus")
        .task { if focusSearch { searchFocused = true } }
        .task(id: submitted) {
            guard !submitted.isEmpty, let resource = Bundle.main.resourceURL else { return }
            let word = submitted
            isLoading = true
            let value = await Task.detached(priority: .userInitiated) {
                DictionaryEntry.lookup(word, at: resource.appendingPathComponent("defs"))
            }.value
            guard !Task.isCancelled else { return }
            entry = value
            if let value { wordbook.record(value.headword) }
            isLoading = false
        }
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
