import Foundation

/// Data a word-graph page renders (nodes/edges/words TSV plus per-letter gloss shards).
/// Kotlin source: NotesGraphPage.kt (`WordGraphFeed`).
public protocol WordGraphFeed {
    var nodesTsv: String { get }
    var edgesTsv: String { get }
    var wordsTsv: String { get }
    func glossShard(_ letter: Character) -> String
}

/// Kotlin source: NoteGraph.kt (`NoteNodeKind`).
public enum NoteNodeKind: String { case note = "n", stub = "a", tag = "v"; public var pos: String { rawValue } }
/// Kotlin source: NoteGraph.kt (`NoteRel`).
public enum NoteRel: String { case link = "h", tag = "s", from = "m"; public var code: String { rawValue } }

/// Kotlin source: NoteGraph.kt (`NoteNode`).
public struct NoteNode: Equatable {
    public let index: Int
    public let kind: NoteNodeKind
    public let label: String
    public let noteId: String?
    public let excerpt: String
}
/// Kotlin source: NoteGraph.kt (`NoteEdge`).
public struct NoteEdge: Hashable { public let a: Int, b: Int, rel: NoteRel }

/// Title resolution and link lookups. Kotlin source: NoteGraph.kt (`NoteIndex`).
public final class NoteIndex {
    public let notes: [Note]
    private let byKey: [String: Note]
    private let byId: [String: Note]

    public init(_ notes: [Note]) {
        self.notes = notes
        var ids: [String: Note] = [:]
        for n in notes where ids[n.id] == nil { ids[n.id] = n }
        byId = ids
        var m: [String: Note] = [:]
        for n in notes.sorted(by: { $0.created != $1.created ? $0.created < $1.created : $0.id < $1.id }) {
            let key = NoteText.titleKey(n.displayTitle)
            if m[key] == nil { m[key] = n }
        }
        byKey = m
    }

    public func note(_ id: String) -> Note? { byId[id] }
    public func resolve(_ title: String) -> Note? { byKey[NoteText.titleKey(title)] }

    public struct Target: Equatable {
        public let title: String
        public let note: Note?
        public init(title: String, note: Note?) { self.title = title; self.note = note }
    }

    public func outgoing(_ note: Note) -> [Target] {
        var out: [Target] = []
        var seen = Set<String>()
        if let id = note.from, let p = byId[id], p.id != note.id, seen.insert(p.id).inserted {
            out.append(Target(title: p.displayTitle, note: p))
        }
        for t in note.links {
            let target = resolve(t)
            if target?.id == note.id { continue }
            let key = target?.id ?? ("stub:" + NoteText.titleKey(t))
            if seen.insert(key).inserted { out.append(Target(title: target?.displayTitle ?? t, note: target)) }
        }
        return out
    }

    public func incoming(_ note: Note) -> [Note] {
        notes.filter { other in
            other.id != note.id && (other.from == note.id || other.links.contains { resolve($0)?.id == note.id })
        }
    }
}

/// Notes as a graph: notes, stubs for unwritten link targets, tag hubs.
/// Kotlin source: NoteGraph.kt (`NoteGraph`).
public final class NoteGraph {
    public static let tagHubMin = 2
    private static let excerptMax = 280
    public let nodes: [NoteNode]
    public let edges: [NoteEdge]
    private init(nodes: [NoteNode], edges: [NoteEdge]) { self.nodes = nodes; self.edges = edges }

    public func node(_ index: Int) -> NoteNode? { index >= 0 && index < nodes.count ? nodes[index] : nil }
    public func nodeForNote(_ id: String) -> NoteNode? { nodes.first { $0.noteId == id } }
    public func nodeByLabel(_ label: String) -> NoteNode? {
        let l = DataChars.trim(label).lowercased()
        return nodes.first { $0.label.lowercased() == l }
    }

    public static func build(_ notes: [Note]) -> NoteGraph {
        let index = NoteIndex(notes)
        let ordered = notes.sorted { $0.created != $1.created ? $0.created < $1.created : $0.id < $1.id }
        var nodes: [NoteNode] = []
        var used = Set<String>()
        var nextSuffix: [String: Int] = [:]
        func unique(_ raw: String) -> String {
            var base = clean(raw)
            if base.isEmpty { base = "Untitled" }
            var label = base
            let key = base.lowercased()
            var n = nextSuffix[key] ?? 2
            while !used.insert(label.lowercased()).inserted { label = "\(base) (\(n))"; n += 1 }
            nextSuffix[key] = n
            return label
        }
        var noteNode: [String: Int] = [:]
        for n in ordered {
            let i = nodes.count
            let sn = n.snippet
            nodes.append(NoteNode(index: i, kind: .note, label: unique(n.displayTitle), noteId: n.id,
                                  excerpt: excerpt(sn.isEmpty ? n.displayTitle : sn)))
            noteNode[n.id] = i
        }
        var edges: [NoteEdge] = []
        var edgeSet = Set<NoteEdge>()
        func addEdge(_ e: NoteEdge) { if edgeSet.insert(e).inserted { edges.append(e) } }
        var stubKeys: [String: String] = [:]
        var stubFrom: [String: [String]] = [:]
        let linksOf = Dictionary(ordered.map { ($0.id, $0.links) }, uniquingKeysWith: { a, _ in a })
        for n in ordered {
            for t in linksOf[n.id]! where index.resolve(t) == nil {
                let key = NoteText.titleKey(t)
                if stubKeys[key] == nil { stubKeys[key] = t }
                stubFrom[key, default: []].append(n.displayTitle)
            }
        }
        var stubNode: [String: Int] = [:]
        for key in stubKeys.keys.sorted(by: DataSort.javaLess) {
            let i = nodes.count
            var seen = Set<String>()
            let by = (stubFrom[key] ?? []).filter { seen.insert($0).inserted }.prefix(5).joined(separator: ", ")
            nodes.append(NoteNode(index: i, kind: .stub, label: unique(stubKeys[key]!), noteId: nil,
                                  excerpt: excerpt("Not written yet. Linked from: \(by)")))
            stubNode[key] = i
        }
        for n in ordered {
            let from = noteNode[n.id]!
            for t in linksOf[n.id]! {
                let to: Int?
                if let target = index.resolve(t) { to = noteNode[target.id] } else { to = stubNode[NoteText.titleKey(t)] }
                if let to, to != from { addEdge(NoteEdge(a: from, b: to, rel: .link)) }
            }
            if let pid = n.from, let to = noteNode[pid], to != from { addEdge(NoteEdge(a: from, b: to, rel: .from)) }
        }
        var byTag: [String: [Note]] = [:]
        for n in ordered { for t in n.tags { byTag[t, default: []].append(n) } }
        for tag in byTag.keys.sorted(by: DataSort.javaLess) {
            let tagged = byTag[tag]!
            if tagged.count < tagHubMin { continue }
            let i = nodes.count
            let names = tagged.prefix(6).map(\.displayTitle).joined(separator: ", ")
            nodes.append(NoteNode(index: i, kind: .tag, label: unique("#" + tag), noteId: nil,
                                  excerpt: excerpt("\(tagged.count) notes tagged #\(tag): \(names)" + (tagged.count > 6 ? ", …" : ""))))
            for n in tagged { addEdge(NoteEdge(a: noteNode[n.id]!, b: i, rel: .tag)) }
        }
        return NoteGraph(nodes: nodes, edges: edges)
    }

    private static let cleanRe = DataText.regex("[\\t\\r\\n\\u001E\\u001F]+")
    private static let spacesRe = DataText.regex(" {2,}")
    static func clean(_ s: String) -> String {
        DataChars.trim(DataText.replace(spacesRe, DataText.replace(cleanRe, s, " "), " "))
    }
    private static func excerpt(_ s: String) -> String {
        let c = clean(s)
        return DataText.len(c) <= excerptMax ? c : DataChars.trimEnd(DataText.take(c, excerptMax)) + "…"
    }
}

/// Java/Kotlin ordering helpers.
enum DataSort {
    /// `String.compareTo` (UTF-16 code unit order), which differs from Swift's scalar order
    /// only for supplementary characters.
    static func javaLess(_ a: String, _ b: String) -> Bool {
        var ia = a.utf16.makeIterator(), ib = b.utf16.makeIterator()
        while true {
            switch (ia.next(), ib.next()) {
            case (nil, nil): return false
            case (nil, _): return true
            case (_, nil): return false
            case let (x?, y?): if x != y { return x < y }
            }
        }
    }
}

/// Notes graph serialised for the shared word-graph page. Kotlin source: NoteGraph.kt (`NotesGraphData`).
public final class NotesGraphData: WordGraphFeed {
    public let graph: NoteGraph
    public let nodesTsv: String
    public let edgesTsv: String
    public let wordsTsv: String
    private lazy var shards: [Character: String] = {
        var m: [Character: String] = [:]
        for n in graph.nodes.sorted(by: { DataSort.javaLess($0.label.lowercased(), $1.label.lowercased()) }) {
            let key = n.label.lowercased()
            m[NotesGraphData.shardLetter(key), default: ""] += key + "\t" + "n\u{1F}" + n.excerpt + "\n"
        }
        return m
    }()

    public init(_ graph: NoteGraph) {
        self.graph = graph
        nodesTsv = graph.nodes.map { $0.label + "\t" + $0.kind.pos + "\n" }.joined()
        edgesTsv = graph.edges.map { NotesGraphData.b36($0.a) + "," + $0.rel.code + "," + NotesGraphData.b36($0.b) + "\n" }.joined()
        var byKey: [String: [Int]] = [:]
        for n in graph.nodes { byKey[n.label.lowercased(), default: []].append(n.index) }
        wordsTsv = byKey.keys.sorted(by: DataSort.javaLess).map { k in
            k + "\t" + byKey[k]!.map { NotesGraphData.b36($0) }.joined(separator: ",") + "\n"
        }.joined()
    }

    public func glossShard(_ letter: Character) -> String { shards[letter] ?? "" }

    public static func b36(_ i: Int) -> String { String(i, radix: 36) }
    public static func shardLetter(_ lowerLabel: String) -> Character {
        guard let c = lowerLabel.unicodeScalars.first else { return "_" }
        return ("a"..."z").contains(c) ? Character(c) : "_"
    }
    public static func validShard(_ c: Character) -> Bool { ("a"..."z").contains(c) || c == "_" }
}
