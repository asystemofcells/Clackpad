import Foundation

/// Autocorrect — a Swift port of Clackpad's Android `Autocorrect.kt`, which is
/// itself a port of the original `keyboard.html` JS autocorrect core (TYPO /
/// editDistCap / bestCorrection / fatFingerFix / multiAdjFix / correctionFor).
/// This file mirrors that Kotlin implementation function-for-function so the
/// three platforms agree on what gets corrected and why.
///
/// Pure logic, no UIKit/Foundation-beyond-basics, no I/O, no clock: every
/// input (the dictionary, its frequency order, the key-adjacency table) is
/// injected, so this is trivially unit-testable and has nothing OS-specific
/// to break.
public final class Autocorrect {
    /// A candidate correction: the word, its edit distance, whether the
    /// single differing key was an adjacent one, and the target's frequency
    /// rank (lower = more common).
    public struct Correction {
        public let word: String
        public let ed: Int
        public let adj: Bool
        public let rank: Int
    }

    /// `wordRank()`'s "not in the dictionary" sentinel.
    public static let missingRank = 1_000_000_000

    /// Keyboard adjacency: for each key, the keys physically next to it on a
    /// standard QWERTY layout. Matches Android's `DEFAULT_KEY_ADJ` exactly.
    public static let defaultKeyAdjacency: [Character: String] = [
        "q": "was", "w": "qeasd", "e": "wrsdf", "r": "etdfg",
        "t": "ryfgh", "y": "tughj", "u": "yihjk", "i": "uojkl",
        "o": "ipkl", "p": "ol",
        "a": "qwszx", "s": "qweadzxc", "d": "wersfxcv", "f": "ertdgcv",
        "g": "rtyfhv", "h": "tyugjb", "j": "yuihkbn", "k": "uiojlbnm",
        "l": "iopknm",
        "z": "asx", "x": "asdzc", "c": "sdfxv", "v": "dfgc",
        "b": "hjkn", "n": "jklbm", "m": "kln",
    ]

    /// The known-typo map. Insertion order doesn't matter in Swift's
    /// `Dictionary` the way it did in Kotlin's `LinkedHashMap` (JS object key
    /// order); `typoKeys` below is a separately-maintained ordered list so
    /// `bestCorrection`'s contraction-stem scan stays deterministic.
    ///
    /// The apostrophe is U+2019 RIGHT SINGLE QUOTATION MARK ('), matching the
    /// Android/JS convention — not ASCII '.
    public static let typo: [String: String] = [
        "teh": "the", "adn": "and", "hte": "the", "taht": "that",
        "wnat": "want", "wiht": "with",
        "recieve": "receive", "seperate": "separate",
        "definately": "definitely", "occured": "occurred",
        "untill": "until", "becuase": "because", "freind": "friend",
        "thier": "their", "alot": "a lot",
        "tommorow": "tomorrow", "wich": "which", "youre": "you’re",
        "dont": "don’t", "cant": "can’t",
        "wont": "won’t", "im": "I’m", "ive": "I’ve",
        "ill": "I’ll", "doesnt": "doesn’t", "didnt": "didn’t",
        "isnt": "isn’t", "wasnt": "wasn’t", "couldnt": "couldn’t",
        "shouldnt": "shouldn’t", "wouldnt": "wouldn’t",
        "thats": "that’s", "whats": "what’s", "lets": "let’s",
        "gonna": "gonna", "realy": "really",
        "becasue": "because", "beleive": "believe", "wierd": "weird",
        "agian": "again", "thnx": "thanks",
        "youll": "you’ll", "youve": "you’ve", "youd": "you’d",
        "theyre": "they’re", "theyll": "they’ll",
        "theyve": "they’ve", "theyd": "they’d",
        "weve": "we’ve", "hes": "he’s", "shes": "she’s",
        "havent": "haven’t", "hasnt": "hasn’t", "hadnt": "hadn’t",
        "arent": "aren’t", "werent": "weren’t",
        "mustnt": "mustn’t", "theres": "there’s",
        "heres": "here’s", "wheres": "where’s",
        "couldve": "could’ve", "shouldve": "should’ve",
        "wouldve": "would’ve", "mightve": "might’ve",
        "mustve": "must’ve",
        "aint": "ain’t", "oclock": "o’clock", "yall": "y’all",
        "cmon": "c’mon", "whove": "who’ve", "whos": "who’s",
        "hows": "how’s",
        "ans": "and", "nad": "and", "tge": "the", "thw": "the",
        "jsut": "just", "waht": "what", "cna": "can",
        "nto": "not", "yuo": "you",
    ]

    /// Stems of the contraction map, in the same order as the Kotlin
    /// `LinkedHashMap`'s insertion order (which mirrors the original JS
    /// object literal). Kept as an explicit list since Swift dictionaries
    /// don't preserve insertion order.
    public static let typoKeys: [String] = [
        "teh", "adn", "hte", "taht", "wnat", "wiht",
        "recieve", "seperate", "definately", "occured",
        "untill", "becuase", "freind", "thier", "alot",
        "tommorow", "wich", "youre", "dont", "cant",
        "wont", "im", "ive", "ill", "doesnt", "didnt",
        "isnt", "wasnt", "couldnt", "shouldnt", "wouldnt",
        "thats", "whats", "lets", "gonna", "realy",
        "becasue", "beleive", "wierd", "agian", "thnx",
        "youll", "youve", "youd", "theyre", "theyll",
        "theyve", "theyd", "weve", "hes", "shes",
        "havent", "hasnt", "hadnt", "arent", "werent",
        "mustnt", "theres", "heres", "wheres",
        "couldve", "shouldve", "wouldve", "mightve", "mustve",
        "aint", "oclock", "yall", "cmon", "whove", "whos", "hows",
        "ans", "nad", "tge", "thw", "jsut", "waht", "cna", "nto", "yuo",
    ]

    private let keyAdj: [Character: String]

    /// `CFG.acStrength`: "gentle" | "balanced" | "aggressive". Empty = balanced.
    public var acStrength: String = "balanced"

    /// Curated typo -> fix pairs from `typo_map_en.txt` (see `parseTypoMap`),
    /// consulted right after `typo`, exact match, at every strength. Mirrors
    /// Kotlin `Autocorrect.extraTypos`.
    public var extraTypos: [String: String] = [:]

    /// Parse the `typo_map_en.txt` asset: `typo<TAB>fix`, `#` comments and
    /// blank lines skipped. Same rules as Kotlin `loadTypoMap`.
    public static func parseTypoMap(_ text: String) -> [String: String] {
        var m: [String: String] = [:]
        text.enumerateLines { raw, _ in
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty || line.hasPrefix("#") { return }
            guard let tab = line.firstIndex(of: "\t"), tab != line.startIndex else { return }
            let typo = line[..<tab].trimmingCharacters(in: .whitespaces)
            let fix = line[line.index(after: tab)...].trimmingCharacters(in: .whitespaces)
            if !typo.isEmpty && !fix.isEmpty && typo != fix { m[typo] = fix }
        }
        return m
    }

    /// Personal exception list: words autocorrect must never touch.
    public var noCorrectWords: Set<String> = []

    /// Words the user already reverted this session — same lifetime as the
    /// Kotlin `sessionNoCorrect` set (not cleared by `applyDict`).
    public var sessionNoCorrect: Set<String> = []

    /// Words valid in the active second language — never "corrected" away.
    public var secondLanguageWords: Set<String> = []

    private var activeWords: [String] = []
    private var activeSet: Set<String> = []
    private var activeRank: [String: Int]? = nil
    private var wordByLen: [Int: [String]] = [:]

    public init(keyAdjacency: [Character: String] = Autocorrect.defaultKeyAdjacency) {
        self.keyAdj = keyAdjacency
    }

    /// The active dictionary in frequency order.
    public func words() -> [String] { activeWords }

    /// Membership mirror of `words()`.
    public func wordSet() -> Set<String> { activeSet }

    /// Rebuild the active dictionary/index from `baseWords` (already in
    /// frequency order) plus any extra words (user words, promoted
    /// vernacular, enabled packs — the caller has already merged/ordered
    /// these exactly like Android's `applyDict()` does).
    public func setDictionary(baseWords: [String], extraWords: [String] = []) {
        var seen = Set(baseWords)
        var extra: [String] = []
        for w in extraWords where !seen.contains(w) {
            seen.insert(w)
            extra.append(w)
        }
        activeWords = extra.isEmpty ? baseWords : baseWords + extra
        activeSet = Set(activeWords)
        activeRank = nil
        var byLen: [Int: [String]] = [:]
        for w in activeWords where !w.isEmpty {
            byLen[w.count, default: []].append(w)
        }
        wordByLen = byLen
    }

    /// Frequency rank (lower = more common); `Autocorrect.missingRank` if unknown.
    public func wordRank(_ w: String) -> Int {
        if activeRank == nil {
            var rank: [String: Int] = [:]
            rank.reserveCapacity(activeWords.count * 2)
            for (i, x) in activeWords.enumerated() where rank[x] == nil {
                rank[x] = i
            }
            activeRank = rank
        }
        return activeRank?[w] ?? Autocorrect.missingRank
    }

    /// Same length, exactly one char differs AND that swap is an adjacent key.
    public func isAdjSub(_ a: String, _ b: String) -> Bool {
        let ac = Array(a), bc = Array(b)
        guard ac.count == bc.count else { return false }
        var diff = -1
        for i in ac.indices where ac[i] != bc[i] {
            if diff >= 0 { return false }
            diff = i
        }
        guard diff >= 0 else { return false }
        return (keyAdj[ac[diff]] ?? "").contains(bc[diff])
    }

    /// Nearest real word reachable by a single adjacent-key slip.
    public func fatFingerFix(_ w: String) -> String? {
        guard let bucket = wordByLen[w.count] else { return nil }
        for x in bucket where isAdjSub(w, x) { return x }
        return nil
    }

    /// Best dictionary correction for `w` within `maxd` edits, ranked by
    /// (edits, frequency); an adjacent-key substitution counts as half an
    /// edit so plausible fat-finger slips beat coincidental same-distance words.
    public func bestCorrection(_ w: String, maxd: Int) -> Correction? {
        var best: Correction? = nil
        var bestScore = Double.infinity
        let lo = w.count - maxd
        let hi = w.count + maxd
        if lo <= hi {
            for len in lo...hi {
                guard len >= 0, let bucket = wordByLen[len] else { continue }
                for x in bucket {
                    if x.count < 2 || x == w { continue }
                    let ed = Autocorrect.editDistanceCapped(w, x, maxd: maxd)
                    if ed > maxd { continue }
                    let adj = isAdjSub(w, x)
                    let i = wordRank(x)
                    let score = (Double(ed) - (adj ? 0.5 : 0.0)) * 1e6 + Double(i)
                    if score < bestScore {
                        bestScore = score
                        best = Correction(word: x, ed: ed, adj: adj, rank: i)
                    }
                }
            }
        }
        // Contraction stems: a 1-edit adjacent slip resolves to the apostrophe form.
        for k in Autocorrect.typoKeys {
            if k.count < 3 || k == w || abs(k.count - w.count) > maxd { continue }
            let ed = Autocorrect.editDistanceCapped(w, k, maxd: maxd)
            if ed > maxd { continue }
            let adj = isAdjSub(w, k)
            let score = (Double(ed) - (adj ? 0.5 : 0.0)) * 1e6 + Double(Autocorrect.missingRank)
            if score < bestScore {
                bestScore = score
                best = Correction(word: Autocorrect.typo[k]!, ed: ed, adj: adj, rank: Autocorrect.missingRank)
            }
        }
        return best
    }

    /// Multi-slip fat-finger: same length, 2-3 substitutions where the slips
    /// are adjacent-key presses.
    public func multiAdjFix(_ w: String) -> String? {
        if w.count < 5 { return nil }
        let wc = Array(w)
        let maxSlips = wc.count >= 8 ? 3 : 2
        var loose: String? = nil
        for x in activeWords {
            let xc = Array(x)
            if xc.count != wc.count { continue }
            var diffs = 0
            var adj = 0
            var ok = true
            for i in wc.indices {
                if wc[i] != xc[i] {
                    diffs += 1
                    if diffs > maxSlips { ok = false; break }
                    if (keyAdj[wc[i]] ?? "").contains(xc[i]) { adj += 1 }
                }
            }
            if !ok || diffs < 2 { continue }
            if adj == diffs { return x }
            if loose == nil, wc.count >= 7, adj >= diffs - 1, wordRank(x) < 3000 { loose = x }
        }
        return loose
    }

    /// Decide the auto-correction for the word just typed, honouring
    /// `acStrength`. Returns the replacement string or nil.
    ///
    ///   gentle      — known-typo map only (safest)
    ///   balanced    — + a single confident edit (close, common, or a fat-finger slip)
    ///   aggressive  — + two-edit fixes toward reasonably common words
    public func correctionFor(_ w: String) -> String? {
        if noCorrectWords.contains(w) { return nil }
        if sessionNoCorrect.contains(w) { return nil }
        if secondLanguageWords.contains(w) { return nil }
        if let fixed = Autocorrect.typo[w] { return fixed }
        if let fixed = extraTypos[w] { return fixed }
        let strength = acStrength.isEmpty ? "balanced" : acStrength
        if strength == "gentle" { return nil }
        if w.count < 4 || wordSet().contains(w) { return nil }
        let maxd = (strength == "aggressive" && w.count >= 6) ? 2 : 1
        guard let c = bestCorrection(w, maxd: maxd) else { return multiAdjFix(w) }
        if strength == "balanced" {
            if c.ed == 1 && (c.adj || c.rank < 280) { return c.word }
            return multiAdjFix(w)
        }
        // aggressive
        if c.ed == 1 { return c.word }
        if c.ed == 2 && c.rank < 360 { return c.word }
        return multiAdjFix(w)
    }

    /// Levenshtein distance between `a` and `b`, capped at `maxd` (returns
    /// `maxd + 1` if over). Banded DP with a per-row early exit.
    public static func editDistanceCapped(_ a: String, _ b: String, maxd: Int) -> Int {
        let ac = Array(a), bc = Array(b)
        let la = ac.count, lb = bc.count
        if abs(la - lb) > maxd { return maxd + 1 }
        if la == 0 { return lb <= maxd ? lb : maxd + 1 }
        var prev = Array(0...lb)
        for i in 1...la {
            var cur = [Int](repeating: 0, count: lb + 1)
            cur[0] = i
            var best = i
            let ca = ac[i - 1]
            if lb > 0 {
                for j in 1...lb {
                    let cost = ca == bc[j - 1] ? 0 : 1
                    var v = prev[j - 1] + cost
                    let del = prev[j] + 1
                    let ins = cur[j - 1] + 1
                    if del < v { v = del }
                    if ins < v { v = ins }
                    cur[j] = v
                    if v < best { best = v }
                }
            }
            if best > maxd { return maxd + 1 }
            prev = cur
        }
        return prev[lb] <= maxd ? prev[lb] : maxd + 1
    }

    /// `(s || "").split(",").map(trim).filter(nonEmpty)` — used for parsing
    /// comma-joined preference strings (user words, no-correct list, ...).
    public static func splitCsv(_ s: String) -> [String] {
        s.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    }
}
