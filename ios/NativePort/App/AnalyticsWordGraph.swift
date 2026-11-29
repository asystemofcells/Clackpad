import SwiftUI

struct AnalyticsWordGraph: View {
    let words: [TypingAnalytics.Rank]
    let repairs: [TypingAnalytics.Rank]
    let learned: [TypingAnalytics.Rank]
    @State private var selected = "Your words"

    private var corrections: [(from: String, to: String, count: Int)] {
        repairs.prefix(25).compactMap { entry in
            let split = entry.label.components(separatedBy: " → ")
            return split.count == 2 ? (split[0], split[1], entry.count) : nil
        }
    }

    var body: some View {
        List {
            if words.isEmpty, corrections.isEmpty, learned.isEmpty {
                Text("Turn on Remember which words and type to populate this graph.").foregroundStyle(.secondary)
            } else {
                Section {
                    RelationshipGraphView(title: selected, neighbors: neighbors) { selected = $0.title }
                    if selected != "Your words" {
                        if let rank = words.first(where: { $0.label == selected }) { Text("Typed \(rank.count) times") }
                        let related = corrections.filter { $0.from == selected || $0.to == selected }
                        ForEach(Array(related.enumerated()), id: \.offset) { _, repair in
                            Text("\(repair.from) → \(repair.to) · \(repair.count)")
                        }
                        NavigationLink("Look up in Dictionary", destination: DictionaryScreen(initialWord: selected))
                        Button("Back to your words") { selected = "Your words" }
                    }
                }
                Section("Most-used words") {
                    ForEach(words.prefix(60)) { word in
                        Button(word.label + " · " + word.count.formatted()) { selected = word.label }
                    }
                }
            }
        }
        .navigationTitle("Analytics Word Graph")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var neighbors: [GraphNeighbor] {
        var values: [(String, GraphNeighbor.Kind)] = []
        if selected == "Your words" {
            values = learned.prefix(4).map { ($0.label, .synonym) } + words.prefix(8).map { ($0.label, .related) }
            values += corrections.prefix(4).map { ($0.from, .stub) }
        } else {
            values = corrections.compactMap { correction in
                if correction.from == selected { return (correction.to, .related) }
                if correction.to == selected { return (correction.from, .stub) }
                return nil
            }
            values.append(("Your words", .related))
        }
        var seen = Set<String>()
        return values.filter { seen.insert($0.0).inserted }.prefix(8).map { value in
            GraphNeighbor(id: value.0, title: value.0, kind: value.1)
        }
    }
}
