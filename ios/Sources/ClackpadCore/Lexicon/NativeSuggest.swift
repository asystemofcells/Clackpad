import Foundation

/// Prefix completion over `dict_full_en.txt` plus the layering of personal words, learned
/// vernacular, bigram leads and the second language (`NativeSuggest.kt`). Kotlin's `object`
/// with a `Context` becomes a class bound to a `Resources`; `shared` uses `Resources.shared`.
public final class NativeSuggest {
    private static let ASSET = "dict_full_en.txt"
    private static let NGRAM_ASSET = "ngram_en.bin"

    nonisolated(unsafe) public static var shared = NativeSuggest(resources: Resources.shared)

    private let resources: Resources
    private let lock = NSRecursiveLock()
    private var dict: DictBytes?
    private var attempted = false
    private var wordsList: [String]?
    private var ngram: NgramModel?
    private var ngramAttempted = false

    /// Times `suggest` scanned the whole dictionary (tests).
    public internal(set) var dictionaryScans = 0

    public init(resources: Resources) { self.resources = resources }

    nonisolated(unsafe) private static var byBase: [String: NativeSuggest] = [:]
    private static let byBaseLock = NSLock()

    /// One shared instance per resource folder (the dictionary is loaded once per process).
    public static func forResources(_ r: Resources) -> NativeSuggest {
        if r === Resources.shared { return shared }
        byBaseLock.lock(); defer { byBaseLock.unlock() }
        if let s = byBase[r.baseURL.path] { return s }
        let s = NativeSuggest(resources: r)
        byBase[r.baseURL.path] = s
        return s
    }

    public var isReady: Bool { lock.lock(); defer { lock.unlock() }; return dict != nil }

    /// The empty-prefix fallback row.
    public static let REST = ["the", "and", "you", "that", "have", "for", "with", "this"]

    /// What the engine layers over the dictionary scan (`NativeSuggest.Inputs`).
    public struct Inputs {
        public var userWords: [String]
        public var pairLeads: [String]
        public var promoted: [String]
        public var lang2: [String]
        public var closest: String?
        public var rest: Bool
        public var bigramLeads: [String]
        public var modelComplete: Bool
        public init(userWords: [String] = [], pairLeads: [String] = [], promoted: [String] = [], lang2: [String] = [],
                    closest: String? = nil, rest: Bool = false, bigramLeads: [String] = [], modelComplete: Bool = false) {
            self.userWords = userWords; self.pairLeads = pairLeads; self.promoted = promoted; self.lang2 = lang2
            self.closest = closest; self.rest = rest; self.bigramLeads = bigramLeads; self.modelComplete = modelComplete
        }
    }

    @discardableResult
    public func ensureLoaded() -> Bool {
        lock.lock(); defer { lock.unlock() }
        if dict != nil { return true }
        if attempted { return false }
        attempted = true
        guard let data = resources.data(NativeSuggest.ASSET) else { return false }
        dict = DictBytes([UInt8](data))
        return true
    }

    public func release() {
        lock.lock(); defer { lock.unlock() }
        dict = nil; attempted = false; wordsList = nil; ngram = nil; ngramAttempted = false
    }

    /// The whole dictionary, frequency order.
    public func words() -> [String] {
        lock.lock(); defer { lock.unlock() }
        if let w = wordsList { return w }
        guard ensureLoaded(), let d = dict else { wordsList = []; return [] }
        var out = [String]()
        out.reserveCapacity(d.size)
        for i in 0..<d.size { out.append(d.word(i)) }
        wordsList = out
        return out
    }

    /// The dictionary bytes (shared with the n-gram model).
    public func dictionary() -> DictBytes? {
        lock.lock(); defer { lock.unlock() }
        return ensureLoaded() ? dict : nil
    }

    public func ngramModel() -> NgramModel? {
        lock.lock(); defer { lock.unlock() }
        if let n = ngram { return n }
        if ngramAttempted { return nil }
        if !ensureLoaded() { return nil }
        ngramAttempted = true
        guard let d = dict, let bytes = resources.data(NativeSuggest.NGRAM_ASSET) else { return nil }
        ngram = NgramModel.parse([UInt8](bytes), dictionary: d)
        return ngram
    }

    /// The strongest followers of `prevWord` in the bigram table.
    public func bigramFollowers(_ prevWord: String, max: Int = 6) -> [String] {
        if prevWord.isEmpty || max <= 0 { return [] }
        guard let m = ngramModel() else { return [] }
        let id = m.idOf(prevWord)
        if id < 0 { return [] }
        return m.rank([id], "", max).map { m.text($0) }
    }

    private static func eqIC(_ a: String, _ b: String) -> Bool {
        a.utf16.count == b.utf16.count && (a == b || a.lowercased() == b.lowercased() || a.uppercased() == b.uppercased())
    }

    public func suggest(_ prefix: String, max: Int = 12, inputs: Inputs = Inputs()) -> [String] {
        if max <= 0 { return [] }
        if prefix.isEmpty {
            if !inputs.rest { return [] }
            var out = OrderedSet()
            out.addAll(inputs.pairLeads)
            let room = Swift.max(max - out.count - inputs.promoted.count, 0)
            var shown = 0
            for w in inputs.bigramLeads {
                if shown >= room { break }
                if out.add(w) { shown += 1 }
            }
            out.addAll(inputs.promoted)
            out.addAll(inputs.bigramLeads)
            out.addAll(NativeSuggest.REST)
            return Array(out.items.prefix(max))
        }
        let lower = prefix.lowercased()
        let lowerLen = lower.utf16.count
        var lead = OrderedSet()
        lead.addAll(inputs.pairLeads)
        lead.addAll(inputs.promoted)
        var base = [String]()
        func offerBase(_ w: String) {
            if lead.items.contains(where: { NativeSuggest.eqIC($0, w) }) { return }
            if base.contains(where: { NativeSuggest.eqIC($0, w) }) { return }
            base.append(NativeSuggest.matchCase(prefix, w))
        }
        for w in inputs.userWords {
            if lead.count + base.count >= max { break }
            if w.utf16.count > lowerLen && w.lowercased().hasPrefix(lower) { offerBase(w) }
        }
        for w in inputs.bigramLeads {
            if lead.count + base.count >= max { break }
            if w.utf16.count > lowerLen && w.lowercased().hasPrefix(lower) { offerBase(w) }
        }
        if lead.count + base.count < max && !inputs.modelComplete, let d = dictionary() {
            dictionaryScans += 1
            let lu = Array(lower.utf16)
            if !lu.contains(where: { $0 > 127 }) {
                let pb = lu.map { UInt8($0) }
                let pn = pb.count
                var i = 0
                let n = d.size
                while i < n && lead.count + base.count < max {
                    let s = d.st[i], e = d.en[i]
                    if e - s > pn {
                        var ok = true
                        for j in 0..<pn where d.lowerByte(s + j) != pb[j] { ok = false; break }
                        if ok { offerBase(d.word(i)) }
                    }
                    i += 1
                }
            }
        }
        var out: [String] = lead.items + base
        if !inputs.lang2.isEmpty {
            let xx = inputs.lang2.filter { x in
                x.utf16.count > lowerLen && x.lowercased().hasPrefix(lower) && !NativeSuggest.eqIC(x, prefix) &&
                    !lead.items.contains(where: { NativeSuggest.eqIC($0, x) })
            }
            var inter = [String]()
            for i in 0..<Swift.max(out.count, xx.count) {
                if i < out.count { inter.append(out[i]) }
                if i < xx.count { inter.append(xx[i]) }
            }
            out = inter
        }
        if let c = inputs.closest, !out.contains(where: { NativeSuggest.eqIC($0, c) }) { out = [c] + out }
        return Array(out.prefix(max))
    }

    /// Kotlin `matchCase`: capitalise the first letter when the typed prefix starts upper-case.
    public static func matchCase(_ typed: String, _ word: String) -> String {
        guard let f = typed.first, f.isUppercase, let w0 = word.first else { return word }
        return String(w0).uppercased() + word.dropFirst()
    }

    /// The `user_words` pref split into words (`NativeSuggest.userWords`).
    public static func userWords(_ p: Prefs) -> [String] {
        let raw = p.string("user_words", "")
        if raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return [] }
        return splitUserWords(raw)
    }

    /// Every token of `[^\p{L}\p{Nd}'\-]+`-split text (no length filter, no cap).
    static func splitUserWordsAll(_ raw: String) -> [String] {
        var out = [String]()
        var cur = ""
        for u in raw.unicodeScalars {
            switch u.properties.generalCategory {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber:
                cur.unicodeScalars.append(u)
            default:
                if u == "'" || u == "-" { cur.unicodeScalars.append(u) } else if !cur.isEmpty { out.append(cur); cur = "" }
            }
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }

    static func splitUserWords(_ raw: String) -> [String] {
        var out = [String]()
        var cur = ""
        func flush() { if cur.utf16.count > 1 { out.append(cur) }; cur = "" }
        for u in raw.unicodeScalars {
            let cat = u.properties.generalCategory
            let keep: Bool
            switch cat {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber: keep = true
            default: keep = u == "'" || u == "-"
            }
            if keep { cur.unicodeScalars.append(u) } else if !cur.isEmpty { flush() } else { cur = "" }
            if out.count >= 500 { break }
        }
        if out.count < 500 { flush() }
        return Array(out.prefix(500))
    }
}

/// Insertion-ordered set of strings (Kotlin `LinkedHashSet<String>`).
struct OrderedSet {
    private(set) var items: [String] = []
    private var seen = Set<String>()
    var count: Int { items.count }
    @discardableResult mutating func add(_ s: String) -> Bool {
        if seen.insert(s).inserted { items.append(s); return true }
        return false
    }
    mutating func addAll<S: Sequence>(_ s: S) where S.Element == String { for x in s { add(x) } }
    func contains(_ s: String) -> Bool { seen.contains(s) }
}
