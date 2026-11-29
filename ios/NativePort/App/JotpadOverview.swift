import SwiftUI

struct JotpadOverview: View {
    let notes: [JotpadNote]
    let select: (JotpadNote) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1

    var body: some View {
        let graph = Graph(notes: notes)
        let scale = max(0.25, min(2.5, zoom * pinch))
        NavigationView {
            GeometryReader { geometry in
                if graph.nodes.isEmpty {
                    Text("No notes to show")
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    let columns = max(2, min(9, Int(ceil(sqrt(Double(graph.nodes.count))))))
                    let rows = (graph.nodes.count + columns - 1) / columns
                    let cellWidth: CGFloat = 155
                    let cellHeight: CGFloat = 95
                    let width = CGFloat(columns) * cellWidth
                    let height = CGFloat(rows) * cellHeight
                    ScrollView([.horizontal, .vertical]) {
                        ZStack(alignment: .topLeading) {
                            Canvas { context, _ in
                                for edge in graph.edges {
                                    let start = position(edge.from, columns: columns)
                                    let end = position(edge.to, columns: columns)
                                    let curve = Path { path in
                                        path.move(to: start)
                                        path.addQuadCurve(to: end, control: CGPoint(x: (start.x + end.x) / 2, y: start.y - 32))
                                    }
                                    let ink = edge.sharedTag ? Color.mint : Color.indigo
                                    context.stroke(curve, with: .color(ink.opacity(0.65)),
                                                   style: StrokeStyle(lineWidth: 1.6, dash: edge.sharedTag ? [4, 4] : []))
                                }
                            }
                            .accessibilityHidden(true)
                            LazyVGrid(columns: Array(repeating: GridItem(.fixed(cellWidth), spacing: 0), count: columns),
                                      spacing: 0) {
                                ForEach(graph.nodes) { node in
                                    if let note = node.note {
                                        Button {
                                            select(note)
                                            dismiss()
                                        } label: { chip(node) }
                                        .buttonStyle(.plain)
                                        .frame(width: cellWidth, height: cellHeight)
                                    } else {
                                        chip(node).frame(width: cellWidth, height: cellHeight)
                                    }
                                }
                            }
                        }
                        .frame(width: width, height: height)
                        .scaleEffect(scale, anchor: .topLeading)
                        .frame(width: max(geometry.size.width, width * scale),
                               height: max(geometry.size.height, height * scale), alignment: .topLeading)
                    }
                    .simultaneousGesture(MagnificationGesture()
                        .updating($pinch) { value, state, _ in state = value }
                        .onEnded { zoom = max(0.25, min(2.5, zoom * $0)) })
                }
            }
            .navigationTitle("All Notes Graph")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        }
        .navigationViewStyle(.stack)
    }

    private func position(_ index: Int, columns: Int) -> CGPoint {
        CGPoint(x: (CGFloat(index % columns) + 0.5) * 155, y: (CGFloat(index / columns) + 0.5) * 95)
    }

    private func chip(_ node: Graph.Node) -> some View {
        Text(node.title)
            .font(.caption.weight(.semibold))
            .multilineTextAlignment(.center)
            .lineLimit(2)
            .frame(width: 122, height: 42)
            .background(.regularMaterial, in: Capsule())
            .overlay(Capsule().stroke(node.note == nil ? Color.mint : Color.indigo, lineWidth: 1.4))
    }

    private struct Graph {
        struct Node: Identifiable {
            let id: String
            let title: String
            let note: JotpadNote?
        }

        struct Edge {
            let from: Int
            let to: Int
            let sharedTag: Bool
        }

        let nodes: [Node]
        let edges: [Edge]

        init(notes: [JotpadNote]) {
            let ordered = notes.reversed()
            var nodes = ordered.map { Node(id: $0.id, title: $0.title, note: $0) }
            var targets: [String: Int] = [:]
            var tagGroups: [String: [Int]] = [:]
            var links: [Edge] = []
            for (index, item) in ordered.enumerated() {
                let key = JotpadText.key(item.title)
                if targets[key] == nil { targets[key] = index }
                for tag in item.tags { tagGroups[tag, default: []].append(index) }
            }
            for (index, item) in ordered.enumerated() {
                for title in item.links {
                    let key = JotpadText.key(title)
                    if let target = targets[key] {
                        if index != target { links.append(Edge(from: index, to: target, sharedTag: false)) }
                    } else {
                        let target = nodes.count
                        nodes.append(Node(id: "stub:" + key, title: title, note: nil))
                        targets[key] = target
                        links.append(Edge(from: index, to: target, sharedTag: false))
                    }
                }
            }
            for tag in tagGroups.keys.sorted() {
                guard let members = tagGroups[tag], members.count > 1 else { continue }
                let target = nodes.count
                nodes.append(Node(id: "tag:" + tag, title: "#" + tag, note: nil))
                links += members.map { Edge(from: $0, to: target, sharedTag: true) }
            }
            self.nodes = nodes
            edges = links
        }
    }
}
