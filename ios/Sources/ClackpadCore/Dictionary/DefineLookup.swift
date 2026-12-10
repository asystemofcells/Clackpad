import Foundation

/// Define-panel lookups (English WordNet or a bilingual pack) with "did you mean" suggestions.
/// Kotlin source: DefineLookup.kt. Android ran lookups on a worker thread and posted to the
/// main looper; here `query` is synchronous and `lookupAsync` does the hop with GCD.
public final class DefineLookup {
    public struct Query: Equatable {
        public let asked: String
        public let lang: String
        public let epoch: Int
        public let entry: DefineEntry?
        public let reading: String
        public let suggestions: [String]
        public let functionWord: Bool
        public let ownSenses: Int
    }
    public static let maxSuggestions = 5

    public let resources: Resources
    public let dict: Dict
    public let multi: MultiLangDict
    private let queue = DispatchQueue(label: "DefineLookup")
    private let lock = NSLock()
    private var wordList: [String]?

    public init(resources: Resources = .shared) {
        self.resources = resources
        self.dict = Dict.shared(resources)
        self.multi = MultiLangDict(resources: resources)
    }

    /// Fixed cross-area entry point: English lookup with inflection peeling.
    public func lookup(_ word: String) -> DefineEntry? { dict.lookup(word) }

    public func lookup(_ word: String, lang: String) -> DefineEntry? {
        lang == MultiLangDict.english ? dict.lookup(word) : multi.lookup(word, lang: lang)
    }

    public func query(_ rawQuery: String, lang: String = MultiLangDict.english, epoch: Int = 0) -> Query {
        let trimmed = DataChars.trim(rawQuery)
        let q = lang == MultiLangDict.english ? trimmed.lowercased() : trimmed
        if q.isEmpty { return Query(asked: "", lang: lang, epoch: epoch, entry: nil, reading: "", suggestions: [], functionWord: false, ownSenses: 0) }
        let entry = lookup(q, lang: lang)
        let reading = entry.map { multi.reading($0.word, lang: lang) } ?? ""
        let suggestions = entry == nil && lang == MultiLangDict.english ? didYouMean(q) : []
        let english = entry != nil && lang == MultiLangDict.english
        let functionWord = english && dict.isFunctionWord(q)
        let own = english ? min(dict.ownSenseCount(entry!.word), entry!.senses.count) : 0
        return Query(asked: q, lang: lang, epoch: epoch, entry: entry, reading: reading, suggestions: suggestions,
                     functionWord: functionWord, ownSenses: own)
    }

    /// Runs `query` off the main thread and calls back on the main queue.
    public func lookupAsync(_ rawQuery: String, lang: String, epoch: Int, callback: @escaping (Query) -> Void) {
        queue.async {
            let r = self.query(rawQuery, lang: lang, epoch: epoch)
            DispatchQueue.main.async { callback(r) }
        }
    }

    /// Frequency-ordered English word list (`dict_full_en.txt`), standing in for
    /// `NativeSuggest.words` (typing-owned) on Android.
    func words() -> [String] {
        lock.lock(); defer { lock.unlock() }
        if let w = wordList { return w }
        let w = (resources.text("dict_full_en.txt") ?? "").split(separator: "\n").map { String($0.split(separator: "\t").first ?? "") }
        wordList = w
        return w
    }

    /// Prefix completions in frequency order (Android: `NativeSuggest.suggest(q, 8)`).
    func completions(_ q: String, _ limit: Int) -> [String] {
        var out: [String] = []
        for w in words() where w.hasPrefix(q) && w != q {
            out.append(w)
            if out.count >= limit { break }
        }
        return out
    }

    /// Prefix matches that are real dictionary headwords, for the strip search band
    /// (HorizKeebService.dictHeadwords): the whole query first when it defines, then frequency-ordered
    /// completions that have an entry. Blocking (asset reads): call off the main thread.
    public func headwords(_ query: String, limit: Int = 24) -> [String] {
        let lower = DataChars.trim(query).lowercased()
        guard !lower.isEmpty, limit > 0 else { return [] }
        var out: [String] = []
        if dict.lookup(lower) != nil { out.append(lower) }
        for w in completions(lower, limit * 2) {
            if out.count >= limit { break }
            let cand = w.lowercased()
            if out.contains(cand) { continue }
            if dict.lookup(cand) != nil { out.append(cand) }
        }
        return out
    }

    public func didYouMean(_ query: String) -> [String] {
        let q = query.lowercased()
        if q.count < 2 || q.unicodeScalars.contains(where: { !("a"..."z").contains($0) && $0 != "'" && $0 != "-" }) { return [] }
        var out: [String] = []
        var heads = Set<String>()
        for cand in DefineMath.didYouMeanCandidates(q, words(), completions(q, 8)).prefix(12) {
            if out.count >= DefineLookup.maxSuggestions { break }
            guard let e = dict.lookup(cand) else { continue }
            if heads.insert(e.word).inserted { out.append(cand) }
        }
        return out
    }

    /// Records a looked-up word in the Wordbook unless it is an English function word.
    public func record(_ word: String, lang: String = MultiLangDict.english, wordbook: Wordbook = .shared) {
        if worthRecording(word, lang: lang) { wordbook.recordLookup(word, lang: lang) }
    }
    public func recordAsync(_ word: String, lang: String = MultiLangDict.english, wordbook: Wordbook = .shared) {
        queue.async { self.record(word, lang: lang, wordbook: wordbook) }
    }

    public func worthRecording(_ word: String, lang: String) -> Bool {
        lang != MultiLangDict.english || !dict.isFunctionWord(word)
    }
}

/// Word-under-caret and suggestion maths. Kotlin source: DefineMath.kt.
public enum DefineMath {
    private static func isConnector(_ c: Unicode.Scalar) -> Bool { c == "'" || c == "’" || c == "-" }
    private static func isMark(_ c: Unicode.Scalar) -> Bool {
        let t = c.properties.generalCategory
        return t == .nonspacingMark || t == .spacingMark
    }

    /// Script buckets standing in for `Character.UnicodeScript` (common / inherited / others by block).
    static func script(_ u: Unicode.Scalar) -> String {
        let v = u.value
        if u.properties.generalCategory == .nonspacingMark || u.properties.generalCategory == .enclosingMark {
            if (0x0300...0x036F).contains(v) || (0x1AB0...0x1AFF).contains(v) || (0x1DC0...0x1DFF).contains(v) || (0x20D0...0x20FF).contains(v) || (0xFE20...0xFE2F).contains(v) { return "inherited" }
        }
        switch v {
        case 0x0041...0x005A, 0x0061...0x007A, 0x00AA, 0x00BA, 0x00C0...0x024F, 0x1E00...0x1EFF, 0x2C60...0x2C7F, 0xA720...0xA7FF, 0xFF21...0xFF3A, 0xFF41...0xFF5A: return "latin"
        case 0x0370...0x03FF, 0x1F00...0x1FFF: return "greek"
        case 0x0400...0x052F: return "cyrillic"
        case 0x0530...0x058F: return "armenian"
        case 0x0590...0x05FF: return "hebrew"
        case 0x0600...0x06FF, 0x0750...0x077F, 0x08A0...0x08FF, 0xFB50...0xFDFF, 0xFE70...0xFEFF: return "arabic"
        case 0x0900...0x097F: return "devanagari"
        case 0x0980...0x09FF: return "bengali"
        case 0x0A00...0x0A7F: return "gurmukhi"
        case 0x0A80...0x0AFF: return "gujarati"
        case 0x0B80...0x0BFF: return "tamil"
        case 0x0C00...0x0C7F: return "telugu"
        case 0x0C80...0x0CFF: return "kannada"
        case 0x0D00...0x0D7F: return "malayalam"
        case 0x0E00...0x0E7F: return "thai"
        case 0x10A0...0x10FF: return "georgian"
        case 0x1100...0x11FF, 0x3130...0x318F, 0xAC00...0xD7AF: return "hangul"
        case 0x3040...0x309F: return u == "\u{30FC}" ? "common" : "hiragana"
        case 0x30A0...0x30FF, 0x31F0...0x31FF, 0xFF66...0xFF9D: return v == 0x30FC ? "common" : "katakana"
        case 0x3400...0x4DBF, 0x4E00...0x9FFF, 0xF900...0xFAFF, 0x20000...0x2FFFF: return "han"
        default: return "common"
        }
    }

    public static func lastWordToken(_ textBeforeCursor: String) -> String {
        let scalars = Array(textBeforeCursor.unicodeScalars)
        var i = scalars.count
        var current: String? = nil
        while i > 0 {
            let c = scalars[i - 1]
            if isConnector(c) { i -= 1; continue }
            if DataChars.isLetter(c) || (c.value > 0xFFFF && c.properties.isAlphabetic) || isMark(c) {
                let cs = script(c)
                let commonish = cs == "common" || cs == "inherited"
                if current == nil { current = cs }
                else if current == "common" && !commonish { current = cs }
                else if !commonish && cs != current { break }
                i -= 1
                continue
            }
            break
        }
        let tail = String(String.UnicodeScalarView(scalars[i...]))
        return tail.trimmingCharacters(in: CharacterSet(charactersIn: "'’-"))
    }

    /// (chars to delete, replacement) when the text ends with `expect`; keeps a leading capital.
    public static func swapPlan(_ textBeforeCursor: String, expect: String, synonym: String) -> (Int, String)? {
        if expect.isEmpty || !textBeforeCursor.hasSuffix(expect) { return nil }
        let cased = (expect.first?.isUppercase ?? false) ? synonym.prefix(1).uppercased() + synonym.dropFirst() : synonym
        return (expect.utf16.count, cased)
    }

    public static func osaDistance(_ a0: String, _ b0: String, cap: Int) -> Int {
        let a = Array(a0.utf16), b = Array(b0.utf16)
        if abs(a.count - b.count) > cap { return cap + 1 }
        var prev2 = [Int](repeating: 0, count: b.count + 1)
        var prev = Array(0...b.count)
        if a.isEmpty { return prev[b.count] <= cap ? prev[b.count] : cap + 1 }
        for i in 1...a.count {
            var cur = [Int](repeating: 0, count: b.count + 1)
            cur[0] = i
            var rowMin = i
            if !b.isEmpty {
                for j in 1...b.count {
                    let cost = a[i - 1] == b[j - 1] ? 0 : 1
                    var v = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                    if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] { v = min(v, prev2[j - 2] + 1) }
                    cur[j] = v
                    if v < rowMin { rowMin = v }
                }
            }
            if rowMin > cap { return cap + 1 }
            prev2 = prev
            prev = cur
        }
        return prev[b.count] <= cap ? prev[b.count] : cap + 1
    }

    public static func didYouMeanCandidates(_ query: String, _ words: [String], _ completions: [String], perBand: Int = 8) -> [String] {
        let q = query.lowercased()
        if q.isEmpty { return [] }
        var near: [String] = [], far: [String] = []
        for w in words {
            if near.count >= perBand && far.count >= perBand { break }
            if w.utf16.count < 2 || w == q { continue }
            switch osaDistance(q, w, cap: 2) {
            case 1: if near.count < perBand { near.append(w) }
            case 2: if far.count < perBand && q.utf16.count > 3 { far.append(w) }
            default: break
            }
        }
        var out: [String] = []
        var seen = Set<String>()
        func add(_ s: String) { if seen.insert(s).inserted { out.append(s) } }
        near.forEach(add)
        completions.map { $0.lowercased() }.filter { $0 != q }.prefix(perBand).forEach(add)
        far.forEach(add)
        return out
    }
}

/// Text model of the define sheet (headword, part-of-speech names, glosses, credits);
/// drawing stays in the board/app views. Kotlin source: DictEntryRenderer.kt (companion).
public enum DictText {
    public static let noCloseSynonyms = "No close synonyms \u{2014} related:"
    public static let nothingToCompare = "Nothing to compare."
    public static let examplesShort = 120
    public static let defineSynMax = 4
    public static let similarSynMax = 6
    public static let defaultAccent: UInt32 = 0xFF8E7BFF
    public static let colExample: UInt32 = 0xFFB4B0C2

    public static func posName(_ code: String) -> String {
        switch code.lowercased() {
        case "n": return "noun"
        case "v": return "verb"
        case "adj", "a", "s": return "adjective"
        case "adv", "r": return "adverb"
        case "prep": return "preposition"
        case "pron", "pn": return "pronoun"
        case "conj": return "conjunction"
        case "det": return "determiner"
        case "intj", "int": return "interjection"
        case "num": return "number"
        case "prt": return "particle"
        case "pref": return "prefix"
        case "suf": return "suffix"
        case "exp": return "expression"
        case "ctr": return "counter"
        case "aux-v", "aux": return "auxiliary verb"
        case "postp": return "postposition"
        case "punct": return "punctuation"
        case "prep_phrase": return "prepositional phrase"
        default: return code.replacingOccurrences(of: "_", with: " ")
        }
    }

    public static func groupByPos(_ senses: [DefineSense]) -> [(String, [DefineSense])] {
        var order: [String] = []
        var groups: [String: [DefineSense]] = [:]
        for s in senses {
            let p = posName(s.pos)
            if groups[p] == nil { order.append(p) }
            groups[p, default: []].append(s)
        }
        return order.map { ($0, groups[$0]!) }
    }

    public static func displayHeadword(_ word: String) -> String {
        word == "i" || word.hasPrefix("i'") || word.hasPrefix("i’") ? "I" + word.dropFirst() : word
    }
    private static func sameWord(_ a: String, _ b: String) -> Bool {
        DataChars.trim(a).replacingOccurrences(of: "’", with: "'").lowercased() == DataChars.trim(b).replacingOccurrences(of: "’", with: "'").lowercased()
    }
    public static func fromLine(_ asked: String, _ headword: String) -> String {
        !asked.isEmpty && !sameWord(asked, headword) ? "from \(asked)" : ""
    }
    public static func shownHeadword(_ asked: String, _ headword: String) -> String {
        asked.contains("’") && headword.contains("'") && sameWord(asked, headword) ? headword.replacingOccurrences(of: "'", with: "’") : headword
    }
    public static func lighten(_ c: UInt32, _ t: Float) -> UInt32 {
        func ch(_ v: UInt32) -> UInt32 { UInt32(min(max((Float(v) + Float(255 - v) * t).rounded(), 0), 255)) }
        return 0xFF00_0000 | ch((c >> 16) & 255) << 16 | ch((c >> 8) & 255) << 8 | ch(c & 255)
    }
    public static func withAlpha(_ c: UInt32, _ a: UInt32) -> UInt32 { (c & 0x00FF_FFFF) | (a << 24) }

    private static let example = DataText.regex("\\s*\\((“[^()]*”)\\)")
    public static func bareGloss(_ gloss: String) -> String { DataText.replace(example, gloss, "") }
    public static func plainGloss(_ gloss: String) -> String { bareGloss(gloss) }
    public static func hasEmbeddedExample(_ gloss: String) -> Bool { DataText.contains(example, gloss) }

    /// Gloss text plus the UTF-16 range to set in italics (the example), if any.
    public struct Styled: Equatable { public let text: String; public let italic: NSRange? }

    public static func styledGloss(_ gloss: String, examples: [String] = []) -> Styled {
        if let m = DataText.first(example, gloss) {
            let ns = gloss as NSString
            let head = ns.substring(to: m.range.location) + ": "
            let ex = DataText.group(m, 1, gloss) ?? ""
            let text = head + ex + ns.substring(from: m.range.location + m.range.length)
            return Styled(text: text, italic: NSRange(location: DataText.len(head), length: DataText.len(ex)))
        }
        let shown = shownExamples(gloss, examples)
        if shown.isEmpty { return Styled(text: gloss, italic: nil) }
        let head = gloss + ": "
        let quoted = shown.map { "\u{201C}\($0)\u{201D}" }.joined(separator: "; ")
        return Styled(text: head + quoted, italic: NSRange(location: DataText.len(head), length: DataText.len(quoted)))
    }

    public static func shownExamples(_ gloss: String, _ examples: [String]) -> [String] {
        guard let first = examples.first else { return [] }
        if examples.count > 1, DataText.len(gloss) + DataText.len(first) + DataText.len(examples[1]) <= examplesShort { return [first, examples[1]] }
        return [first]
    }

    public static func creditLine(_ lang: String, ownSenses: Int, senseCount: Int) -> String {
        if ownSenses <= 0 { return MultiLangDict.sourceLine(lang) }
        if ownSenses >= senseCount { return "Definitions: Clackpad" }
        return "Clackpad · \(MultiLangDict.sourceLine(lang))"
    }
}
