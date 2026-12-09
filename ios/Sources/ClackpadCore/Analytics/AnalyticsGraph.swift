import Foundation

/// Node kinds of the "My Words" graph, with the part-of-speech code the graph page colours by.
/// Kotlin source: AnalyticsGraph.kt (`WordNodeKind`).
public enum WordNodeKind: String { case word = "n", personal = "a", typo = "r", hub = "v"; public var pos: String { rawValue } }
/// Kotlin source: AnalyticsGraph.kt (`WordRel`).
public enum WordRel: String { case fixed = "h", own = "s", kept = "m"; public var code: String { rawValue } }
/// Kotlin source: AnalyticsGraph.kt (`WordNode`).
public struct WordNode: Equatable {
    public let index: Int, kind: WordNodeKind, label: String, lookup: String?, count: Int64, tier: Int, excerpt: String
}
/// Kotlin source: AnalyticsGraph.kt (`WordEdge`).
public struct WordEdge: Hashable { public let a: Int, b: Int, rel: WordRel }

/// The user's top words, their typos and their own words as a graph. Kotlin source: AnalyticsGraph.kt (`AnalyticsWordGraph`).
public final class AnalyticsWordGraph {
    public static let MAX_WORDS = 60
    public static let MAX_TYPOS = 25
    public static let HUB_MIN = 2
    static let EXCERPT_MAX = 280
    public let nodes: [WordNode]
    public let edges: [WordEdge]
    private init(_ n: [WordNode], _ e: [WordEdge]) { nodes = n; edges = e }

    public func node(_ index: Int) -> WordNode? { nodes.indices.contains(index) ? nodes[index] : nil }
    public func nodeByLabel(_ label: String) -> WordNode? {
        let want = DataChars.trim(label).lowercased()
        return nodes.first { $0.label.lowercased() == want }
    }

    public static func tierOf(_ count: Int64, _ max: Int64) -> Int {
        if count <= 0 || max <= 0 { return 0 }
        let t = Int(WpmMath.jround(9.0 * log1p(Double(count)) / log1p(Double(max))))
        return Swift.min(9, Swift.max(1, t))
    }

    public static func build(_ words: [WordCount], _ mistakes: [MistakeStat]) -> AnalyticsWordGraph {
        let topWords = Array(words.filter { $0.count > 0 }.prefix(MAX_WORDS))
        let typos = Array(mistakes.filter { $0.applied + $0.reverted > 0 }.prefix(MAX_TYPOS))
        let max = Swift.max(topWords.map(\.count).max() ?? 0, typos.map { $0.applied + $0.reverted }.max() ?? 0, 1)
        var nodes: [WordNode] = []
        var used = Set<String>()
        func unique(_ raw: String) -> String {
            var base = clean(raw); if base.isEmpty { base = "?" }
            var label = base; var n = 2
            while !used.insert(label.lowercased()).inserted { label = "\(base) (\(n))"; n += 1 }
            return label
        }
        var wordNode: [String: Int] = [:]
        for w in topWords {
            let i = nodes.count
            let own = w.personal ? " One of your own words." : ""
            nodes.append(WordNode(index: i, kind: w.personal ? .personal : .word, label: unique(w.word), lookup: w.word, count: w.count,
                                  tier: tierOf(w.count, max), excerpt: excerpt("Typed \(w.count) times.\(own)")))
            wordNode[w.word.lowercased()] = i
        }
        var edges: [WordEdge] = []
        var edgeSet = Set<WordEdge>()
        func addEdge(_ e: WordEdge) { if edgeSet.insert(e).inserted { edges.append(e) } }
        for m in typos {
            let fixKey = m.fix.lowercased()
            let fixNode: Int
            if let f = wordNode[fixKey] { fixNode = f } else {
                fixNode = nodes.count
                nodes.append(WordNode(index: fixNode, kind: .word, label: unique(m.fix), lookup: m.fix, count: 0, tier: 1,
                                      excerpt: excerpt("The word autocorrect changes “\(m.typo)” to.")))
                wordNode[fixKey] = fixNode
            }
            let total = m.applied + m.reverted
            let i = nodes.count
            let text = "Autocorrect changed “\(m.typo)” to “\(m.fix)” \(m.applied) times." +
                (m.reverted > 0 ? " You put your own spelling back \(m.reverted) times." : "") +
                (m.keptPercent.map { " The fix stuck \($0)% of the time." } ?? "")
            nodes.append(WordNode(index: i, kind: .typo, label: unique(m.typo), lookup: m.fix, count: total, tier: tierOf(total, max), excerpt: excerpt(text)))
            addEdge(WordEdge(a: i, b: fixNode, rel: .fixed))
            if m.reverted > 0 { addEdge(WordEdge(a: i, b: fixNode, rel: .kept)) }
        }
        let own = nodes.filter { $0.kind == .personal }
        if own.count >= HUB_MIN {
            let i = nodes.count
            nodes.append(WordNode(index: i, kind: .hub, label: unique("your words"), lookup: nil, count: Int64(own.count), tier: 0,
                                  excerpt: excerpt("\(own.count) words that are yours: learned from your typing or added to your personal dictionary.")))
            for n in own { addEdge(WordEdge(a: n.index, b: i, rel: .own)) }
        }
        return AnalyticsWordGraph(nodes, edges)
    }

    static func clean(_ s: String) -> String { NoteGraph.clean(s) }
    private static func excerpt(_ s: String) -> String {
        let c = clean(s)
        return DataText.len(c) <= EXCERPT_MAX ? c : DataChars.trimEnd(DataText.take(c, EXCERPT_MAX)) + "…"
    }
}

/// The word graph in the TSV feed the graph page reads. Kotlin source: AnalyticsGraph.kt (`AnalyticsGraphData`).
/// (`AnalyticsGraphPage`, the HTML patch list, is not ported: the word-graph page asset is not in the repository.)
public final class AnalyticsGraphData: WordGraphFeed {
    public let graph: AnalyticsWordGraph
    public let nodesTsv: String
    public let edgesTsv: String
    public let wordsTsv: String
    private let shards: [Character: String]

    public init(_ graph: AnalyticsWordGraph) {
        self.graph = graph
        var n = ""
        for x in graph.nodes {
            n += x.label + "\t" + x.kind.pos
            if x.kind != .hub { n += String(x.tier) }
            n += "\n"
        }
        nodesTsv = n
        var e = ""
        for x in graph.edges { e += NotesGraphData.b36(x.a) + "," + x.rel.code + "," + NotesGraphData.b36(x.b) + "\n" }
        edgesTsv = e
        var byKey: [String: [Int]] = [:]
        for x in graph.nodes { byKey[x.label.lowercased(), default: []].append(x.index) }
        var w = ""
        for k in byKey.keys.sorted(by: DataSort.javaLess) { w += k + "\t" + byKey[k]!.map(NotesGraphData.b36).joined(separator: ",") + "\n" }
        wordsTsv = w
        var m: [Character: String] = [:]
        let sorted = graph.nodes.enumerated().sorted {
            let a = $0.element.label.lowercased(), b = $1.element.label.lowercased()
            return a != b ? DataSort.javaLess(a, b) : $0.offset < $1.offset
        }.map(\.element)
        for x in sorted {
            let key = x.label.lowercased()
            m[NotesGraphData.shardLetter(key), default: ""] += key + "\t" + "n\u{1F}" + x.excerpt + "\n"
        }
        shards = m
    }

    public func glossShard(_ letter: Character) -> String { shards[letter] ?? "" }
}
