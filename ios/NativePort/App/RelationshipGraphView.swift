import SwiftUI

struct GraphNeighbor: Identifiable {
    let id: String
    let title: String
    let kind: Kind

    enum Kind: String {
        case related = "Related", synonym = "Synonym", antonym = "Antonym"
        case outgoing = "Linked note", incoming = "Backlink", stub = "Unwritten note", tag = "Shared tag"

        var color: Color {
            switch self {
            case .related, .outgoing: return Color(red: 0.56, green: 0.48, blue: 1)
            case .synonym, .incoming: return .cyan
            case .antonym, .stub: return .orange
            case .tag: return .mint
            }
        }
    }
}

struct RelationshipGraphView: View {
    let title: String
    let neighbors: [GraphNeighbor]
    let select: (GraphNeighbor) -> Void

    var body: some View {
        GeometryReader { geometry in
            let count = min(8, neighbors.count)
            let width = geometry.size.width
            let height = geometry.size.height
            let center = CGPoint(x: width / 2, y: height / 2)
            let positions = (0..<count).map { index -> CGPoint in
                let angle = -Double.pi / 2 + Double(index) * 2 * .pi / Double(count)
                return CGPoint(x: center.x + max(0, width / 2 - 61) * cos(angle),
                               y: center.y + max(0, height / 2 - 28) * sin(angle))
            }
            ZStack {
                Canvas { context, _ in
                    for (index, position) in positions.enumerated() {
                        var path = Path()
                        path.move(to: center)
                        path.addLine(to: position)
                        let neighbor = neighbors[index]
                        context.stroke(path, with: .color(neighbor.kind.color.opacity(0.65)),
                                       style: StrokeStyle(lineWidth: 1.5, dash: neighbor.kind == .stub ? [4, 4] : []))
                    }
                }
                .accessibilityHidden(true)
                Text(title)
                    .font(.system(.body, design: .monospaced).weight(.semibold))
                    .lineLimit(2)
                    .frame(width: 114, height: 48)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
                    .position(center)
                ForEach(Array(positions.enumerated()), id: \.offset) { index, position in
                    let neighbor = neighbors[index]
                    Button { select(neighbor) } label: {
                        Text(neighbor.title)
                            .font(.caption.weight(.medium))
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .frame(width: 94, height: 42)
                            .padding(.horizontal, 4)
                            .foregroundStyle(.primary)
                            .background(.regularMaterial, in: Capsule())
                            .overlay(Capsule().stroke(neighbor.kind.color, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .position(position)
                    .accessibilityHint(neighbor.kind.rawValue)
                }
            }
        }
        .frame(height: 270)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Relationship graph")
    }
}

struct DictionaryGraphScreen: View {
    let initialWord: String
    var language = DictionaryLanguage.english
    @State private var current = ""
    @State private var entry: DictionaryEntry?

    var body: some View {
        List {
            if let entry {
                let links = neighbors(entry)
                if !links.isEmpty {
                    RelationshipGraphView(title: entry.headword, neighbors: links) { current = $0.title }
                }
                if let meaning = entry.senses.first {
                    Text(meaning.definition)
                }
                ForEach(links) { neighbor in
                    Button { current = neighbor.title } label: {
                        HStack {
                            Text(neighbor.title)
                            Spacer()
                            Text(neighbor.kind.rawValue).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                Text(language.credit).font(.footnote).foregroundStyle(.secondary)
            } else {
                Text("No relationships found.").foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Word Graph")
        .task { if current.isEmpty { current = initialWord } }
        .task(id: current) {
            guard !current.isEmpty, let directory = Bundle.main.resourceURL else { return }
            let word = current
            let selected = language
            let related = await Task.detached(priority: .userInitiated) {
                selected.lookup(word, at: directory)
            }.value
            guard !Task.isCancelled else { return }
            entry = related
        }
    }

    private func neighbors(_ entry: DictionaryEntry) -> [GraphNeighbor] {
        var seen: Set<String> = [entry.headword.lowercased()]
        var output: [GraphNeighbor] = []
        for sense in entry.senses {
            for (words, kind) in [(sense.synonyms, GraphNeighbor.Kind.synonym),
                                  (sense.antonyms, .antonym), (sense.related, .related)] {
                for word in words where seen.insert(word.lowercased()).inserted {
                    output.append(GraphNeighbor(id: word.lowercased(), title: word, kind: kind))
                }
            }
        }
        return output
    }
}
