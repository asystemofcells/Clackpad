import SwiftUI
import UIKit

/// The shared "word graph" screen, drawn natively.
///
/// Android hosts the `word-graph` library page (shared-libraries/word-graph/assets/graph.html + vendored AntV G6) in a
/// WebView for three screens: Notes ▸ Graph (NotesGraphActivity.kt / NotesGraphPage.kt), Analytics ▸ Word graph
/// (AnalyticsGraphActivity.kt / AnalyticsGraph.kt) and Dictionary ▸ Map (GraphActivity.kt / DictionaryGraphPage.kt).
/// That page lives in a git submodule that is not part of this repository's checkout and is not bundled by
/// ios/project.yml, so the iOS port draws the same model with SwiftUI `Canvas` and a small force layout instead:
/// the same node kinds and shapes (note = blue circle, stub = green triangle, hub = amber diamond, typo = pink
/// ellipse), the same edge kinds (grey arrow, green dashed, amber arrow), the page's controls (search box that matches
/// exact then substring labels, 1 hop / 2 hops / All), and the tapped-node panel with its "Open" button.
struct WordGraphModel {
    enum Shape { case circle, triangle, diamond, ellipse }
    enum EdgeStyle { case arrow, dashed, amberArrow }

    struct Node: Identifiable {
        let id: Int
        var label: String
        var shape: Shape
        var color: Color
        /// 1...9 (log-scaled frequency tier on the Analytics graph; 3 elsewhere).
        var tier: Int = 3
        /// The busiest words get a gold ring (AnalyticsGraphPage).
        var ring = false
        /// What the panel says under the label (a note excerpt, "Typed 142 times", a gloss).
        var detail = ""
        /// The panel button's label, or nil when the node has nothing to open (a tag hub).
        var openLabel: String? = nil
    }

    struct Edge { let a: Int; let b: Int; let style: EdgeStyle }

    var nodes: [Node]
    var edges: [Edge]

    var isEmpty: Bool { nodes.isEmpty }

    /// The page's `WORDS.get(w) || __notesFuzzy(w)`: exact (case-insensitive) label first, then substring.
    func find(_ query: String) -> [Int] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return [] }
        let exact = nodes.filter { $0.label.lowercased() == q }.map(\.id)
        if !exact.isEmpty { return exact }
        return nodes.filter { $0.label.lowercased().contains(q) }.map(\.id)
    }

    /// The ego network of `seeds` within `hops` (`egoNetwork` in graph.html); NODE_CAP 120 applies to growth only.
    func ego(_ seeds: [Int], hops: Int, cap: Int = 120) -> Set<Int> {
        var keep = Set(seeds)
        var frontier = Set(seeds)
        var adj: [Int: [Int]] = [:]
        for e in edges { adj[e.a, default: []].append(e.b); adj[e.b, default: []].append(e.a) }
        for _ in 0..<max(0, hops) {
            var next = Set<Int>()
            for n in frontier { for m in adj[n] ?? [] where !keep.contains(m) { next.insert(m) } }
            for m in next.sorted() { if keep.count - seeds.count >= cap { break }; keep.insert(m) }
            frontier = next
        }
        return keep
    }
}

/// A force layout (Fruchterman-Reingold with a pull to the centre, like DictionaryGraphPage's tightened layout),
/// computed once per shown subset, off the main thread.
enum WordGraphLayout {
    static func compute(nodes: [Int], edges: [WordGraphModel.Edge], seed: UInt64 = 0x9E3779B97F4A7C15) -> [Int: CGPoint] {
        let n = nodes.count
        guard n > 0 else { return [:] }
        if n == 1 { return [nodes[0]: .zero] }
        var rng = SplitMix(seed: seed &+ UInt64(n))
        let index = Dictionary(uniqueKeysWithValues: nodes.enumerated().map { ($1, $0) })
        let area = Double(max(n, 4)) * 9000
        let k = (area / Double(n)).squareRoot()
        var pos = (0..<n).map { _ in (rng.unit() * 2 - 1) * k * 2.5 }.enumerated().map { i, x -> (Double, Double) in
            (x, (Double(i % 7) - 3) * k * 0.6 + (rng.unit() * 2 - 1) * k * 2.5)
        }
        let links = edges.compactMap { e -> (Int, Int)? in
            guard let a = index[e.a], let b = index[e.b], a != b else { return nil }
            return (a, b)
        }
        var temp = k * 3
        let iterations = n > 200 ? 160 : 260
        for _ in 0..<iterations {
            var disp = Array(repeating: (0.0, 0.0), count: n)
            for i in 0..<n {
                for j in (i + 1)..<n {
                    var dx = pos[i].0 - pos[j].0, dy = pos[i].1 - pos[j].1
                    var d2 = dx * dx + dy * dy
                    if d2 < 0.01 { dx = rng.unit() - 0.5; dy = rng.unit() - 0.5; d2 = 0.01 }
                    let f = k * k / d2
                    disp[i].0 += dx * f; disp[i].1 += dy * f
                    disp[j].0 -= dx * f; disp[j].1 -= dy * f
                }
            }
            for (a, b) in links {
                let dx = pos[a].0 - pos[b].0, dy = pos[a].1 - pos[b].1
                let d = max((dx * dx + dy * dy).squareRoot(), 0.01)
                let f = d / k
                disp[a].0 -= dx * f; disp[a].1 -= dy * f
                disp[b].0 += dx * f; disp[b].1 += dy * f
            }
            for i in 0..<n {
                // gravity: keeps unconnected bubbles near the middle instead of flying off
                disp[i].0 -= pos[i].0 * 0.08; disp[i].1 -= pos[i].1 * 0.08
                let len = max((disp[i].0 * disp[i].0 + disp[i].1 * disp[i].1).squareRoot(), 0.01)
                let step = min(len, temp)
                pos[i].0 += disp[i].0 / len * step
                pos[i].1 += disp[i].1 / len * step
            }
            temp = max(temp * 0.965, k * 0.02)
        }
        var out: [Int: CGPoint] = [:]
        for (i, id) in nodes.enumerated() { out[id] = CGPoint(x: pos[i].0, y: pos[i].1) }
        return out
    }

    /// Deterministic PRNG so the same graph lands the same way each time it opens.
    struct SplitMix {
        var state: UInt64
        init(seed: UInt64) { state = seed }
        mutating func next() -> UInt64 {
            state &+= 0x9E3779B97F4A7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
            z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
            return z ^ (z >> 31)
        }
        mutating func unit() -> Double { Double(next() >> 11) / Double(1 << 53) }
    }
}

/// The graph screen body: toolbar (search, 1 hop, 2 hops, All), the canvas, and the tapped node's panel.
struct WordGraphView: View {
    let model: WordGraphModel
    /// Start on this label's ego network (`?word=`); nil starts on the whole graph (`?all=1`).
    var focus: String? = nil
    var searchPrompt = "Search"
    var emptyText = "Nothing to draw yet."
    /// The panel's button: hands the tapped node back to the host (`window.ClackpadNotes.open(id)` on Android).
    var onOpen: ((WordGraphModel.Node) -> Void)? = nil

    @State private var query = ""
    @State private var hops = 0           // 0 = All
    @State private var shown: Set<Int> = []
    @State private var seeds: Set<Int> = []
    @State private var layout: [Int: CGPoint] = [:]
    @State private var selected: Int? = nil
    @State private var offset: CGSize = .zero
    @State private var dragBase: CGSize = .zero
    @State private var scale: CGFloat = 1
    @State private var scaleBase: CGFloat = 1
    @State private var computing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 0) {
            toolbar
            ZStack(alignment: .bottom) {
                if model.isEmpty {
                    Text(emptyText).font(.system(size: 15)).foregroundColor(SectionsTheme.sub)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    GeometryReader { geo in
                        canvas(size: geo.size)
                    }
                    if computing { ProgressView().padding(.bottom, 24) }
                    if let s = selected, let node = model.nodes.first(where: { $0.id == s }) { panel(node) }
                }
            }
        }
        .background(Color(hex: 0x07060D).ignoresSafeArea())
        .task(id: model.nodes.count) { start() }
    }

    private var toolbar: some View {
        HStack(spacing: 6) {
            TextField(searchPrompt, text: $query)
                .textInputAutocapitalization(.never)
                .disableAutocorrection(true)
                .submitLabel(.search)
                .onSubmit { search() }
                .padding(.horizontal, 12).frame(minHeight: 40)
                .background(RoundedRectangle(cornerRadius: 20).fill(SectionsTheme.seg))
            hopButton("1 hop", 1)
            hopButton("2 hops", 2)
            hopButton("All", 0)
        }
        .padding(.horizontal, 12).padding(.vertical, 6)
    }

    private func hopButton(_ title: String, _ h: Int) -> some View {
        Button {
            hops = h
            if h == 0 { showAll() } else { renderSeeds(seeds.isEmpty ? Set(model.nodes.prefix(1).map(\.id)) : seeds) }
        } label: {
            Text(title).font(.system(size: 13, weight: hops == h ? .bold : .regular))
                .foregroundColor(hops == h ? SectionsTheme.fg : SectionsTheme.sub)
                .padding(.horizontal, 10).frame(minHeight: 40)
                .background(RoundedRectangle(cornerRadius: 20).fill(hops == h ? SectionsTheme.segSelected : SectionsTheme.seg))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(hops == h ? .isSelected : [])
    }

    private func canvas(size: CGSize) -> some View {
        let nodesById = Dictionary(uniqueKeysWithValues: model.nodes.map { ($0.id, $0) })
        let center = CGPoint(x: size.width / 2 + offset.width, y: size.height / 2 + offset.height)
        func screen(_ p: CGPoint) -> CGPoint { CGPoint(x: center.x + p.x * scale, y: center.y + p.y * scale) }
        return Canvas { ctx, _ in
            for e in model.edges where shown.contains(e.a) && shown.contains(e.b) {
                guard let pa = layout[e.a], let pb = layout[e.b] else { continue }
                let a = screen(pa), b = screen(pb)
                var path = Path(); path.move(to: a); path.addLine(to: b)
                switch e.style {
                case .dashed:
                    ctx.stroke(path, with: .color(SectionsTheme.green.opacity(0.55)), style: StrokeStyle(lineWidth: 1, dash: [4, 4]))
                case .arrow, .amberArrow:
                    let c = e.style == .arrow ? Color(hex: 0x8A8AA0) : SectionsTheme.amber
                    ctx.stroke(path, with: .color(c.opacity(0.7)), lineWidth: 1.2)
                    let r = nodeRadius(nodesById[e.b]) * scale
                    let ang = atan2(b.y - a.y, b.x - a.x)
                    let tip = CGPoint(x: b.x - cos(ang) * r, y: b.y - sin(ang) * r)
                    var head = Path()
                    head.move(to: tip)
                    head.addLine(to: CGPoint(x: tip.x - cos(ang - 0.4) * 8, y: tip.y - sin(ang - 0.4) * 8))
                    head.addLine(to: CGPoint(x: tip.x - cos(ang + 0.4) * 8, y: tip.y - sin(ang + 0.4) * 8))
                    head.closeSubpath()
                    ctx.fill(head, with: .color(c.opacity(0.8)))
                }
            }
            // Only the busiest labels are drawn until a node is picked (DictionaryGraphPage: ~14 labels).
            let labelled = Set(shown.compactMap { nodesById[$0] }.sorted { $0.tier > $1.tier }.prefix(shown.count > 40 ? 14 : shown.count).map(\.id))
            for id in shown.sorted() {
                guard let node = nodesById[id], let p = layout[id] else { continue }
                let c = screen(p)
                let r = nodeRadius(node) * scale
                let rect = CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)
                let path: Path
                switch node.shape {
                case .circle: path = Path(ellipseIn: rect)
                case .ellipse: path = Path(ellipseIn: rect.insetBy(dx: -r * 0.35, dy: r * 0.15))
                case .triangle:
                    var t = Path(); t.move(to: CGPoint(x: c.x, y: rect.minY))
                    t.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY)); t.addLine(to: CGPoint(x: rect.minX, y: rect.maxY)); t.closeSubpath()
                    path = t
                case .diamond:
                    var d = Path(); d.move(to: CGPoint(x: c.x, y: rect.minY)); d.addLine(to: CGPoint(x: rect.maxX, y: c.y))
                    d.addLine(to: CGPoint(x: c.x, y: rect.maxY)); d.addLine(to: CGPoint(x: rect.minX, y: c.y)); d.closeSubpath()
                    path = d
                }
                ctx.fill(path, with: .color(node.color.opacity(0.9)))
                if node.ring { ctx.stroke(Path(ellipseIn: rect.insetBy(dx: -3, dy: -3)), with: .color(Color(hex: 0xF6C453)), lineWidth: 2) }
                if seeds.contains(id) && seeds.count < 8 {
                    ctx.stroke(Path(ellipseIn: rect.insetBy(dx: -5, dy: -5)), with: .color(SectionsTheme.accent), lineWidth: 2.5)
                }
                if selected == id { ctx.stroke(Path(ellipseIn: rect.insetBy(dx: -4, dy: -4)), with: .color(.white), lineWidth: 2) }
                if labelled.contains(id) || selected == id || seeds.contains(id) {
                    ctx.draw(Text(node.label).font(.system(size: 11)).foregroundColor(SectionsTheme.fg),
                             at: CGPoint(x: c.x, y: c.y + r + 9), anchor: .center)
                }
            }
        }
        .contentShape(Rectangle())
        .gesture(
            DragGesture(minimumDistance: 4)
                .onChanged { v in offset = CGSize(width: dragBase.width + v.translation.width, height: dragBase.height + v.translation.height) }
                .onEnded { _ in dragBase = offset }
        )
        .simultaneousGesture(
            MagnificationGesture()
                .onChanged { s in scale = min(4, max(0.2, scaleBase * s)) }
                .onEnded { _ in scaleBase = scale }
        )
        .onTapGesture(coordinateSpace: .local) { pt in
            var best: (Int, CGFloat)? = nil
            for id in shown {
                guard let p = layout[id] else { continue }
                let s = screen(p)
                let d = hypot(s.x - pt.x, s.y - pt.y)
                let hit = max(22, nodeRadius(nodesById[id]) * scale + 8)
                if d <= hit, best == nil || d < best!.1 { best = (id, d) }
            }
            selected = best?.0
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Graph with \(shown.count) nodes")
        .accessibilityHint("Search a label to focus it; the panel below lists the selected node.")
    }

    private func nodeRadius(_ node: WordGraphModel.Node?) -> CGFloat {
        guard let node else { return 8 }
        return 5 + CGFloat(min(max(node.tier, 1), 9)) * 1.6
    }

    private func panel(_ node: WordGraphModel.Node) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(node.label).font(.system(size: 17, weight: .bold)).foregroundColor(SectionsTheme.fg).lineLimit(2)
                Spacer()
                Button { selected = nil } label: {
                    Image(systemName: "xmark").foregroundColor(SectionsTheme.sub).frame(width: 44, height: 44)
                }
                .accessibilityLabel("Close")
            }
            if !node.detail.isEmpty {
                ScrollView { Text(node.detail).font(.system(size: 14)).foregroundColor(SectionsTheme.sub)
                    .frame(maxWidth: .infinity, alignment: .leading) }
                    .frame(maxHeight: 140)
            }
            HStack {
                Button("Expand") { seeds = [node.id]; hops = max(hops, 1); renderSeeds([node.id]) }
                    .foregroundColor(SectionsTheme.accent).frame(minHeight: 44)
                Spacer()
                if let open = node.openLabel, let onOpen {
                    Button(open) { onOpen(node) }
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16).frame(minHeight: 44)
                        .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.accent))
                }
            }
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: 18).fill(SectionsTheme.card))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(SectionsTheme.border, lineWidth: 1))
        .padding(10)
    }

    // MARK: - what is shown

    private func start() {
        if let f = focus, !f.isEmpty {
            query = f
            let hits = model.find(f)
            if !hits.isEmpty { hops = 1; renderSeeds(Set(hits)); return }
        }
        showAll()
    }

    private func search() {
        let hits = model.find(query)
        guard !hits.isEmpty else { return }
        if hops == 0 { hops = 1 }
        renderSeeds(Set(hits))
    }

    private func showAll() {
        seeds = []
        relayout(Set(model.nodes.map(\.id)))
    }

    private func renderSeeds(_ s: Set<Int>) {
        seeds = s
        relayout(model.ego(Array(s), hops: max(hops, 1)))
    }

    private func relayout(_ ids: Set<Int>) {
        computing = true
        let edges = model.edges
        let list = ids.sorted()
        Task.detached(priority: .userInitiated) {
            let l = WordGraphLayout.compute(nodes: list, edges: edges)
            await MainActor.run {
                shown = ids
                layout = l
                offset = .zero; dragBase = .zero
                scale = 1; scaleBase = 1
                computing = false
            }
        }
    }
}
