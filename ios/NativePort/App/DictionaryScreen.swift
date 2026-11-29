import SwiftUI

struct DictionaryScreen: View {
    @State private var query = ""
    @State private var submitted = ""
    @State private var entry: DictionaryEntry?
    @State private var isLoading = false

    var body: some View {
        List {
            Section {
                TextField("Look up a word", text: $query)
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
                Text("WordNet 3.0").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Dictionary & Thesaurus")
        .task(id: submitted) {
            guard !submitted.isEmpty, let resource = Bundle.main.resourceURL else { return }
            let word = submitted
            isLoading = true
            let value = await Task.detached(priority: .userInitiated) {
                DictionaryEntry.lookup(word, at: resource.appendingPathComponent("defs"))
            }.value
            guard !Task.isCancelled else { return }
            entry = value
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
