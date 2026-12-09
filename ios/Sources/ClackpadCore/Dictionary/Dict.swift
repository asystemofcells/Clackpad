import Foundation

/// One dictionary sense. Kotlin source: Dict.kt (`DictSense`).
public struct DefineSense: Equatable {
    public var pos: String
    public var gloss: String
    public var syn: [String]
    public var ant: [String]
    public var examples: [String]
    public var related: [String]
    public init(pos: String, gloss: String, syn: [String] = [], ant: [String] = [], examples: [String] = [], related: [String] = []) {
        self.pos = pos; self.gloss = gloss; self.syn = syn; self.ant = ant; self.examples = examples; self.related = related
    }
}

/// A looked-up headword with its senses. Kotlin source: Dict.kt (`DictEntry`).
public struct DefineEntry: Equatable {
    public let word: String
    public let senses: [DefineSense]
    public init(word: String, senses: [DefineSense]) { self.word = word; self.senses = senses }
}

/// Sorted `key\tpayload` rows searched by byte-level binary search.
/// Kotlin source: DictShardIndex.kt.
public final class DictShardIndex {
    private let bytes: [UInt8]
    private let starts: [Int]
    private init(_ bytes: [UInt8], _ starts: [Int]) { self.bytes = bytes; self.starts = starts }

    public static let empty = DictShardIndex([], [])
    public var size: Int { starts.count }

    public static func parse(_ bytes: [UInt8]) -> DictShardIndex {
        var starts: [Int] = []
        var atStart = true
        for (i, b) in bytes.enumerated() {
            if atStart && b != 0x0A { starts.append(i); atStart = false }
            if b == 0x0A { atStart = true }
        }
        let index = DictShardIndex(bytes, starts)
        return index.isSorted() ? index : index.sorted()
    }

    public func find(_ key: String) -> String? {
        if starts.isEmpty || key.isEmpty { return nil }
        let k = Array(key.utf8)
        var lo = 0, hi = starts.count - 1
        while lo <= hi {
            let mid = (lo + hi) >> 1
            let c = compareKey(k, starts[mid])
            if c == 0 { return payload(starts[mid]) }
            if c < 0 { hi = mid - 1 } else { lo = mid + 1 }
        }
        return nil
    }

    public func keys() -> [String] { starts.map { String(decoding: bytes[$0..<tabAt($0)], as: UTF8.self) } }

    private func byteOrEnd(_ i: Int) -> UInt8 { i < bytes.count ? bytes[i] : 0x0A }
    private func compareKey(_ k: [UInt8], _ lineStart: Int) -> Int {
        var i = 0
        while true {
            let b = byteOrEnd(lineStart + i)
            let atEnd = b == 0x09 || b == 0x0A
            if i == k.count { return atEnd ? 0 : -1 }
            if atEnd { return 1 }
            if k[i] != b { return k[i] < b ? -1 : 1 }
            i += 1
        }
    }
    private func tabAt(_ s: Int) -> Int {
        var i = s
        while i < bytes.count && bytes[i] != 0x09 && bytes[i] != 0x0A { i += 1 }
        return i
    }
    private func payload(_ s: Int) -> String {
        let tab = tabAt(s)
        if tab >= bytes.count || bytes[tab] != 0x09 { return "" }
        var end = tab + 1
        while end < bytes.count && bytes[end] != 0x0A { end += 1 }
        if end > tab + 1 && bytes[end - 1] == 0x0D { end -= 1 }
        return String(decoding: bytes[(tab + 1)..<end], as: UTF8.self)
    }
    private func compareRows(_ a: Int, _ b: Int) -> Int {
        var i = 0
        while true {
            let x = byteOrEnd(a + i), y = byteOrEnd(b + i)
            let xe = x == 0x09 || x == 0x0A, ye = y == 0x09 || y == 0x0A
            if xe && ye { return 0 }
            if xe { return -1 }
            if ye { return 1 }
            if x != y { return x < y ? -1 : 1 }
            i += 1
        }
    }
    private func isSorted() -> Bool {
        for i in stride(from: 1, to: starts.count, by: 1) where compareRows(starts[i - 1], starts[i]) > 0 { return false }
        return true
    }
    private func sorted() -> DictShardIndex { DictShardIndex(bytes, starts.sorted { compareRows($0, $1) < 0 }) }
}

/// Merges curated (Clackpad) senses with WordNet senses. Kotlin source: DictMerge.kt.
enum DictMerge {
    static let maxPerPos = 6
    static let maxTotal = 12

    static func merge(_ headword: String, _ curated: [DefineSense], _ wordNet: [DefineSense]) -> [DefineSense] {
        if curated.isEmpty { return cap(wordNet) }
        var out = curated
        for s in wordNet {
            if isNameOrAbbreviation(headword, s) { continue }
            if let same = out.firstIndex(where: { isDuplicate($0, s) }) {
                if same < curated.count { out[same] = enrich(out[same], s) }
                continue
            }
            if out.count >= maxTotal { continue }
            let pos = DictText.posName(s.pos)
            if out.filter({ DictText.posName($0.pos) == pos }).count >= maxPerPos { continue }
            out.append(s)
        }
        return out
    }

    static func enrich(_ own: DefineSense, _ wn: DefineSense) -> DefineSense {
        var s = own
        if s.syn.isEmpty { s.syn = wn.syn }
        if s.ant.isEmpty { s.ant = wn.ant }
        if s.related.isEmpty { s.related = wn.related }
        if s.examples.isEmpty { s.examples = DictText.hasEmbeddedExample(own.gloss) ? [] : wn.examples }
        return s
    }

    static func cap(_ senses: [DefineSense]) -> [DefineSense] {
        var perPos: [String: Int] = [:]
        var out: [DefineSense] = []
        for s in senses {
            if out.count >= maxTotal { break }
            let p = DictText.posName(s.pos)
            let n = perPos[p] ?? 0
            if n >= maxPerPos { continue }
            perPos[p] = n + 1
            out.append(s)
        }
        return out
    }

    private static func isUpper(_ c: Character) -> Bool { c.isUppercase }
    static func isNameOrAbbreviation(_ word: String, _ s: DefineSense) -> Bool {
        if s.gloss.contains(where: isUpper) { return true }
        let short = word.utf16.count <= 4
        return s.syn.contains { syn in
            syn.contains(where: { $0.isUppercase || ($0.isNumber && $0.isASCII) })
                || (short && !syn.contains(" ") && syn.utf16.count > word.utf16.count && syn.hasPrefix(word))
                || (short && syn.contains(" ") && syn.split(separator: " ", omittingEmptySubsequences: false).map { String($0.prefix(1)) }.joined() == word)
        }
    }

    static func isDuplicate(_ a: DefineSense, _ b: DefineSense) -> Bool {
        if DictText.posName(a.pos) != DictText.posName(b.pos) { return false }
        return shareSynonym(a, b) || shareAntonym(a, b) || similarGloss(a.gloss, b.gloss)
            || glossIsSynonym(a, b) || glossIsSynonym(b, a) || restatesInflection(a, b) || restatesInflection(b, a)
    }

    private static let inflectionLine = DataText.regex("^(comparative|superlative|plural|past tense|present participle|third-person singular)\\b.* of (\\S+)$")
    static func restatesInflection(_ line: DefineSense, _ other: DefineSense) -> Bool {
        guard let m = DataText.first(inflectionLine, line.gloss) else { return false }
        let kind = DataText.group(m, 1, line.gloss) ?? "", target = DataText.group(m, 2, line.gloss) ?? ""
        let g = other.gloss.lowercased()
        return g.contains(kind) && (g.contains("of ‘\(target)’") || g.contains("of \(target)"))
    }
    static func shareAntonym(_ a: DefineSense, _ b: DefineSense) -> Bool {
        if a.ant.isEmpty || b.ant.isEmpty { return false }
        let sa = Set(a.ant.map { $0.lowercased() })
        return b.ant.contains { sa.contains($0.lowercased()) }
    }
    static func glossIsSynonym(_ a: DefineSense, _ b: DefineSense) -> Bool {
        let tb = contentWords(b.gloss)
        if tb.isEmpty || tb.count > 2 || a.syn.isEmpty { return false }
        return a.syn.contains { syn in
            let ts = contentWords(syn)
            return !ts.isEmpty && tb.allSatisfy { t in ts.contains { sameStem($0, t) } }
        }
    }
    static func shareSynonym(_ a: DefineSense, _ b: DefineSense) -> Bool {
        if a.syn.isEmpty || b.syn.isEmpty { return false }
        let sa = Set(a.syn.map { $0.lowercased() })
        return b.syn.contains { sa.contains($0.lowercased()) }
    }
    static func similarGloss(_ a: String, _ b: String) -> Bool {
        let ta = contentWords(a), tb = contentWords(b)
        if ta.isEmpty || tb.isEmpty { return false }
        let shared = ta.filter { x in tb.contains { sameStem(x, $0) } }.count
        let smaller = min(ta.count, tb.count)
        return smaller == 1 ? shared == 1 && ta.count <= 2 && tb.count <= 3 : shared >= 2 && shared * 2 >= smaller
    }
    private static func sameStem(_ x: String, _ y: String) -> Bool {
        x == y || (min(x.count, y.count) >= 3 && (x.hasPrefix(y) || y.hasPrefix(x)))
    }
    private static let stop: Set<String> = [
        "the", "and", "for", "with", "that", "from", "into", "onto", "its", "his", "her", "their", "your", "you",
        "they", "them", "she", "who", "whom", "whose", "which", "what", "when", "while", "where", "how", "has",
        "have", "had", "been", "are", "was", "were", "not", "than", "then", "this", "these", "those", "any", "each",
        "other", "such", "can", "may", "does", "also", "very", "more", "most", "used", "use", "esp", "especially",
        "usually", "often", "something", "someone", "somebody", "anything", "one", "ones", "way", "thing", "things",
        "being", "make", "made", "makes", "etc",
    ]
    private static let parens = DataText.regex("\\([^)]*\\)")
    private static let words = DataText.regex("[a-z]+")
    static func contentWords(_ gloss: String) -> Set<String> {
        let text = DataText.replace(parens, gloss.lowercased(), " ")
        var out = Set<String>()
        for m in DataText.all(words, text) {
            let w = (text as NSString).substring(with: m.range)
            if w.count < 3 || stop.contains(w) { continue }
            out.insert(stem(w))
        }
        return out
    }
    private static func stem(_ w: String) -> String {
        if w.count > 5 && w.hasSuffix("ing") { return String(w.dropLast(3)) }
        if w.count > 4 && w.hasSuffix("ies") { return String(w.dropLast(3)) + "y" }
        if w.count > 4 && w.hasSuffix("ed") { return String(w.dropLast(2)) }
        if w.count > 4 && w.hasSuffix("es") { return String(w.dropLast(2)) }
        if w.count > 3 && w.hasSuffix("s") && !w.hasSuffix("ss") { return String(w.dropLast(1)) }
        return w
    }
}

/// English dictionary over the WordNet shards in `defs/<letter>.txt` plus the curated
/// `function_words.txt` / `core_words.txt` supplements. Kotlin source: Dict.kt (`Dict`).
public final class Dict {
    private static let maxShards = 3
    public let resources: Resources
    private let lock = NSLock()
    private var cache: [(Character, DictShardIndex)] = []
    private var functionWordsMap: [String: String]?
    private var coreWordsMap: [String: String]?

    public init(resources: Resources = .shared) { self.resources = resources }

    nonisolated(unsafe) private static var instances: [String: Dict] = [:]
    private static let instancesLock = NSLock()
    /// One shared instance per resource root (keeps the shard cache warm across lookups).
    public static func shared(_ resources: Resources = .shared) -> Dict {
        instancesLock.lock(); defer { instancesLock.unlock() }
        let key = resources.baseURL.path
        if let d = instances[key] { return d }
        let d = Dict(resources: resources)
        instances[key] = d
        return d
    }

    private func shard(_ letter: Character) -> DictShardIndex {
        lock.lock(); defer { lock.unlock() }
        if let i = cache.firstIndex(where: { $0.0 == letter }) {
            let m = cache.remove(at: i)
            cache.append(m)
            return m.1
        }
        let m = resources.data("defs/\(letter).txt").map { DictShardIndex.parse([UInt8]($0)) } ?? .empty
        cache.append((letter, m))
        while cache.count > Dict.maxShards { cache.removeFirst() }
        return m
    }

    public func release() { lock.lock(); cache.removeAll(); lock.unlock() }

    func rawRow(_ word: String) -> String? {
        guard let letter = word.first, ("a"..."z").contains(letter) else { return nil }
        return shard(letter).find(word)
    }

    /// Inflection peeling: wrangled→wrangle, biggest→big, studies→study.
    static func candidates(_ w: String) -> [String] {
        var out = [w]
        func add(_ x: String) { if x.count > 2 && !out.contains(x) { out.append(x) } }
        let c = Array(w)
        func drop(_ n: Int) -> String { String(c.dropLast(min(n, c.count))) }
        func ends(_ s: String) -> Bool { w.hasSuffix(s) }
        func doubled(_ suffixLen: Int) -> Bool {
            c.count >= suffixLen + 2 && c[c.count - suffixLen - 1] == c[c.count - suffixLen - 2] && c[c.count - suffixLen - 1] != "\n"
        }
        if ends("ies") { add(drop(3) + "y") }
        if ["ches", "shes", "sses", "xes", "zes"].contains(where: ends) { add(drop(2)) }
        if ends("es") { add(drop(2)) }
        if ends("s") && !ends("ss") { add(drop(1)) }
        if ends("ing") {
            add(drop(3)); add(drop(3) + "e")
            if doubled(3) { add(drop(4)) }
        }
        if ends("ed") {
            add(drop(2)); add(drop(1))
            if doubled(2) { add(drop(3)) }
        }
        if ends("ied") { add(drop(3) + "y") }
        if ends("ly") { add(drop(2)) }
        if ends("er") || ends("est") {
            let stem = ends("est") ? drop(3) : drop(2)
            add(stem); add(stem + "e")
        }
        return out
    }

    static func parsePayload(_ word: String, _ payload: String) -> DefineEntry {
        func list(_ s: String, _ sep: Character) -> [String] { s.split(separator: sep).map(String.init) }
        let senses: [DefineSense] = payload.split(separator: "\u{1E}", omittingEmptySubsequences: false).compactMap { sn in
            let f = sn.split(separator: "\u{1F}", omittingEmptySubsequences: false).map(String.init)
            func at(_ i: Int) -> String { i < f.count ? f[i] : "" }
            let gloss = at(1)
            if gloss.isEmpty { return nil }
            return DefineSense(pos: at(0), gloss: gloss, syn: list(at(2), ","), ant: list(at(3), ","),
                               examples: list(at(4), "\u{2}"), related: list(at(5), ","))
        }
        return DefineEntry(word: word, senses: senses)
    }

    private func readSupplement(_ path: String) -> [String: String] {
        guard let text = resources.text(path) else { return [:] }
        var out: [String: String] = [:]
        for line in text.split(separator: "\n") {
            if let t = line.firstIndex(of: "\t"), t != line.startIndex {
                out[String(line[..<t])] = String(line[line.index(after: t)...])
            }
        }
        return out
    }
    private func functionWords() -> [String: String] {
        lock.lock(); defer { lock.unlock() }
        if let f = functionWordsMap { return f }
        let f = readSupplement("defs/function_words.txt"); functionWordsMap = f; return f
    }
    private func coreWords() -> [String: String] {
        lock.lock(); defer { lock.unlock() }
        if let c = coreWordsMap { return c }
        let c = readSupplement("defs/core_words.txt"); coreWordsMap = c; return c
    }

    public func isFunctionWord(_ raw: String) -> Bool { functionWords()[Dict.normalize(raw)] != nil }

    public func ownSenseCount(_ headword: String) -> Int {
        guard let p = functionWords()[headword] ?? coreWords()[headword] else { return 0 }
        return Dict.parsePayload(headword, p).senses.count
    }

    static func normalize(_ raw: String) -> String {
        String(raw.lowercased().replacingOccurrences(of: "’", with: "'").unicodeScalars
            .filter { ("a"..."z").contains($0) || $0 == "'" || $0 == "-" }.map(Character.init))
    }

    private func wordNetSenses(_ headword: String) -> [DefineSense] {
        if headword.count < 2 { return [] }
        guard let p = rawRow(headword), !p.hasPrefix("=") else { return [] }
        return Dict.parsePayload(headword, p).senses
    }
    private func supplemented(_ headword: String, _ payload: String) -> DefineEntry {
        DefineEntry(word: headword, senses: DictMerge.merge(headword, Dict.parsePayload(headword, payload).senses, wordNetSenses(headword)))
    }

    public func lookup(_ raw: String) -> DefineEntry? {
        let w = Dict.normalize(raw)
        if let fw = functionWords()[w] { return supplemented(w, fw) }
        if w.count < 2 { return nil }
        let core = coreWords()
        for c in Dict.candidates(w) {
            if let p = core[c] { return supplemented(c, p) }
            guard let p = rawRow(c) else { continue }
            if p.hasPrefix("=") {
                let lem = String(p.dropFirst())
                if let cp = core[lem] { return supplemented(lem, cp) }
                if let p2 = rawRow(lem), !p2.hasPrefix("=") { return Dict.parsePayload(lem, p2) }
                continue
            }
            return Dict.parsePayload(c, p)
        }
        return nil
    }
}

/// Bilingual dictionaries under `mldict/<lang>/` (index.json bounds + sNN.txt shards).
/// The Android app downloads/ships these packs separately; the repository's assets do not
/// contain them, so lookups return nil until the pack is present. Kotlin source: MultiLangDict.kt.
public final class MultiLangDict {
    public struct Lang: Equatable { public let code: String, english: String, native: String }
    public static let english = "en"
    public static let langs: [Lang] = [
        Lang(code: english, english: "English", native: "English"),
        Lang(code: "de", english: "German", native: "Deutsch"),
        Lang(code: "fr", english: "French", native: "Français"),
        Lang(code: "it", english: "Italian", native: "Italiano"),
        Lang(code: "es", english: "Spanish", native: "Español"),
        Lang(code: "ja", english: "Japanese", native: "日本語"),
        Lang(code: "ko", english: "Korean", native: "한국어"),
        Lang(code: "zh", english: "Chinese", native: "中文"),
        Lang(code: "ar", english: "Arabic", native: "العربية"),
    ]
    public static let assetDirs: Set<String> = Set(langs.map(\.code).filter { $0 != english }).union(["stroke", "words"])
    public static func langFor(_ code: String?) -> Lang { langs.first { $0.code == code } ?? langs[0] }
    public static let strokeViewBox = 109
    public static let strokeSource = "Stroke order: KanjiVG · Ulrich Apel · CC BY-SA 3.0"
    public static func hasThesaurus(_ lang: String) -> Bool { lang == english }
    public static func sourceLine(_ lang: String) -> String {
        switch lang {
        case english: return "WordNet 3.0 · Princeton University"
        case "ja": return "JMdict · EDRDG · CC BY-SA 4.0"
        case "zh": return "CC-CEDICT · MDBG · CC BY-SA 4.0"
        default: return "Wiktionary via Wiktextract · CC BY-SA 4.0"
        }
    }

    public let resources: Resources
    private let dict: Dict
    private let lock = NSLock()
    private var indexes: [String: [String]] = [:]
    private var cache: [(String, [String: String])] = []

    public init(resources: Resources = .shared) { self.resources = resources; self.dict = Dict.shared(resources) }

    private func index(_ lang: String) -> [String] {
        lock.lock(); defer { lock.unlock() }
        if let i = indexes[lang] { return i }
        var out: [String] = []
        if let raw = resources.text("mldict/\(lang)/index.json"), let o = try? DJParser.object(raw) {
            out = (o.optArray("bounds") ?? []).map { $0.coercedString }
        }
        indexes[lang] = out
        return out
    }
    private func shardFor(_ bounds: [String], _ word: String) -> Int {
        if bounds.isEmpty || DataSort.javaLess(word, bounds[0]) { return -1 }
        var lo = 0, hi = bounds.count - 1
        while lo < hi {
            let mid = (lo + hi + 1) / 2
            if !DataSort.javaLess(word, bounds[mid]) { lo = mid } else { hi = mid - 1 }
        }
        return lo
    }
    private func shard(_ lang: String, _ n: Int) -> [String: String] {
        let key = "\(lang)/\(n)"
        lock.lock()
        if let i = cache.firstIndex(where: { $0.0 == key }) { let m = cache.remove(at: i); cache.append(m); lock.unlock(); return m.1 }
        lock.unlock()
        var m: [String: String] = [:]
        if let text = resources.text("mldict/\(lang)/s" + String(format: "%02d", n) + ".txt") {
            for line in text.split(separator: "\n") {
                if let t = line.firstIndex(of: "\t"), t != line.startIndex { m[String(line[..<t])] = String(line[line.index(after: t)...]) }
            }
        }
        lock.lock()
        cache.append((key, m))
        while cache.count > 3 { cache.removeFirst() }
        lock.unlock()
        return m
    }
    private func rawPayload(_ lang: String, _ word: String) -> String? {
        let n = shardFor(index(lang), word)
        return n < 0 ? nil : shard(lang, n)[word]
    }

    public func lookup(_ raw: String, lang: String) -> DefineEntry? {
        if lang == MultiLangDict.english { return dict.lookup(raw) }
        let q = DataChars.trim(raw)
        if q.isEmpty { return nil }
        for cand in [q, q.lowercased(), q.prefix(1).uppercased() + q.dropFirst()] {
            guard var payload = rawPayload(lang, cand) else { continue }
            var head = cand
            if payload.hasPrefix("=") {
                let lemma = String(payload.dropFirst())
                guard let p = rawPayload(lang, lemma), !p.hasPrefix("=") else { continue }
                payload = p; head = lemma
            }
            return MultiLangDict.parse(head, payload)
        }
        return nil
    }

    public static func parse(_ word: String, _ payload: String) -> DefineEntry {
        let senses: [DefineSense] = payload.split(separator: "\u{1E}", omittingEmptySubsequences: false).compactMap { sn in
            let f = sn.split(separator: "\u{1F}", omittingEmptySubsequences: false).map(String.init)
            let gloss = f.count > 1 ? f[1] : ""
            if gloss.isEmpty { return nil }
            return DefineSense(pos: f[0], gloss: gloss,
                               syn: f.count > 2 ? f[2].split(separator: ",").map(String.init) : [],
                               ant: f.count > 3 ? f[3].split(separator: ",").map(String.init) : [])
        }
        return DefineEntry(word: word, senses: senses)
    }

    public func reading(_ word: String, lang: String) -> String {
        if lang == MultiLangDict.english { return "" }
        guard var p = rawPayload(lang, word) else { return "" }
        if p.hasPrefix("=") { guard let q = rawPayload(lang, String(p.dropFirst())) else { return "" }; p = q }
        let first = p.split(separator: "\u{1E}", omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let f = first.split(separator: "\u{1F}", omittingEmptySubsequences: false)
        return f.count > 4 ? String(f[4]) : ""
    }

    public func strokes(_ ch: String) -> [String]? {
        if ch.isEmpty { return nil }
        guard let p = rawPayload("stroke", ch) else { return nil }
        let paths = p.split(separator: "\u{1F}").map(String.init)
        return paths.isEmpty ? nil : paths
    }
}
