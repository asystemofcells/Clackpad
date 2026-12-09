import Foundation

/// The native corrector — port of `Autocorrect.kt` (round 19: noisy channel, strengths,
/// shields, `WordCtx` shape rules). See that file's header for the order of the steps:
/// shields → user rules → apostrophes ([ContractionPolicy]) → exact typo maps → (gentle stops)
/// → dictionary / length / chat-register / elongation / name gates → noisy channel.
///
/// Strings are handled as UTF-16 code units wherever Kotlin indexed `Char`s, so lengths,
/// sorting (the lexicographic trie index) and the per-letter costs match Android exactly.
///
/// Not thread-safe (scratch rows are instance state): used from the engine's single
/// background queue, like Android's suggest thread.
public final class Autocorrect {
    // MARK: injected configuration (CFG.*)

    /// "gentle" | "balanced" | "aggressive". Empty = balanced.
    public var acStrength: String = "balanced"
    /// Comma-separated pack names, resolved through `packSource`.
    public var dictPacks: String = ""
    /// Comma-separated personal words (lower-cased on apply).
    public var userWords: String = ""
    /// Comma-separated words autocorrect must never touch.
    public var noCorrect: String = ""

    /// The dictionary, in frequency order (most common first). Order IS the rank.
    public var baseWords: [String] = [] { didSet { baseVersion &+= 1 } }
    private var baseVersion = 0
    /// pack name -> words.
    public var packSource: [String: [String]] = [:]
    /// vernPromoted(): words the user typed often enough to own.
    public var vernacularWords: [String] = []
    /// `!vernAppOff()`.
    public var vernacularActive = true
    /// Words valid in the active second language.
    public var secondLanguageWords: Set<String> = []
    /// The user's own rules (UserCorrections): lower-case typo -> fix, before everything else.
    public var userRules: [String: String] = [:]
    /// Curated typo -> fix pairs from `typo_map_en.txt`.
    public var extraTypos: [String: String] = [:]
    /// Chat-register words, loan words and foreign names: never edit-corrected.
    public var protectedWords: Set<String> = []
    /// Bigram followers of a previous word (strongest first), for the channel's context bonus.
    public var followersOf: ((String) -> [String])?
    /// Fixes the user explicitly reverted this session. Not cleared by `applyDict`.
    public var sessionNoCorrect: Set<String> = []

    // MARK: derived state

    private var activeWordsStore: [String] = []
    private var activeSet: Set<String> = []
    private var activeRank: [String: Int]?
    private var noCorrectSet: Set<String> = []
    private var wordByLen: [Int: [String]] = [:]
    /// Bumped whenever `applyDict` replaces the active list (callers cache against it).
    public private(set) var activeVersion = 0

    private let keyAdj: [Character: String]
    private let params: AcParams

    public init(keyAdjacency: [Character: String] = Autocorrect.DEFAULT_KEY_ADJ, params: AcParams = AcParams()) {
        self.keyAdj = keyAdjacency
        self.params = params
        rowsCap = Autocorrect.MAX_WORD + params.maxLenDiff + 4
        rowStride = Autocorrect.MAX_WORD + 2
        rowsBuf = UnsafeMutablePointer<Double>.allocate(capacity: rowsCap * rowStride)
        rowsBuf.initialize(repeating: 0, count: rowsCap * rowStride)
        linBuf = UnsafeMutablePointer<Double>.allocate(capacity: 3 * rowStride)
        linBuf.initialize(repeating: 0, count: 3 * rowStride)
        buildChannelTables()
    }

    deinit {
        rowsBuf.deallocate()
        linBuf.deallocate()
    }

    /// The active dictionary in frequency order.
    public func activeWords() -> [String] { activeWordsStore }
    /// Pre-port name for `activeWords()`.
    public func words() -> [String] { activeWordsStore }
    /// Membership mirror of `activeWords()`.
    public func wordSet() -> Set<String> { activeSet }
    /// NO_CORRECT, as rebuilt by the last `applyDict`.
    public func noCorrectWords() -> Set<String> { noCorrectSet }

    /// True when `lowerWord` must not be changed by ANY correction path.
    public func isProtected(_ lowerWord: String) -> Bool {
        noCorrectSet.contains(lowerWord) || sessionNoCorrect.contains(lowerWord) || secondLanguageWords.contains(lowerWord)
    }

    /// Rebuild the active dictionary (base + personal words + promoted vernacular + packs) and NO_CORRECT.
    public func applyDict() {
        let packs = Autocorrect.splitCsv(dictPacks)
        let mine = Autocorrect.splitCsv(userWords).map { $0.lowercased() }
        let base = baseWords
        var seen = Set(base)
        var extra: [String] = []
        for w in mine where seen.insert(w).inserted { extra.append(w) }
        let vernOn = vernacularActive
        if vernOn { for w in vernacularWords where seen.insert(w).inserted { extra.append(w) } }
        for p in packs { for w in packSource[p] ?? [] where seen.insert(w).inserted { extra.append(w) } }
        activeWordsStore = extra.isEmpty ? base : base + extra
        activeSet = Set(activeWordsStore)
        activeRank = nil
        activeVersion &+= 1
        var nc = Set(Autocorrect.splitCsv(noCorrect).map { $0.lowercased() })
        buildWordIndexes()
        buildSortedIndex()
        if vernOn { nc.formUnion(vernacularWords) }
        noCorrectSet = nc
    }

    /// Pre-port convenience: set `baseWords` (+ extra words as personal words) and apply.
    public func setDictionary(baseWords: [String], extraWords: [String] = []) {
        self.baseWords = baseWords
        self.userWords = extraWords.joined(separator: ",")
        applyDict()
    }

    private func buildWordIndexes() {
        var byLen: [Int: [String]] = [:]
        for w in activeWordsStore where !w.isEmpty { byLen[w.utf16.count, default: []].append(w) }
        wordByLen = byLen
    }

    /// Frequency rank (lower = more common); `MISSING_RANK` if unknown. First occurrence wins.
    public func wordRank(_ w: String) -> Int {
        if activeRank == nil {
            var rank: [String: Int] = [:]
            rank.reserveCapacity(activeWordsStore.count * 2)
            for (i, x) in activeWordsStore.enumerated() where rank[x] == nil { rank[x] = i }
            activeRank = rank
        }
        return activeRank?[w] ?? Autocorrect.MISSING_RANK
    }

    /// Same length, exactly one code unit differs AND that swap is an adjacent key.
    public func isAdjSub(_ a: String, _ b: String) -> Bool {
        let au = Array(a.utf16), bu = Array(b.utf16)
        guard au.count == bu.count else { return false }
        var diff = -1
        for i in au.indices where au[i] != bu[i] {
            if diff >= 0 { return false }
            diff = i
        }
        guard diff >= 0, let ca = Autocorrect.char(au[diff]), let cb = Autocorrect.char(bu[diff]) else { return false }
        return (keyAdj[ca] ?? "").contains(cb)
    }

    /// Nearest real word reachable by a single adjacent-key slip (frequency-ordered).
    public func fatFingerFix(_ w: String) -> String? {
        guard let bucket = wordByLen[w.utf16.count] else { return nil }
        for x in bucket where isAdjSub(w, x) { return x }
        return nil
    }

    // MARK: the noisy channel

    private static func ix(_ c: UInt16) -> Int { (c >= 97 && c <= 122) ? Int(c) - 97 : 26 }
    private static func char(_ u: UInt16) -> Character? { Unicode.Scalar(u).map { Character($0) } }

    private var adjacent = [Bool](repeating: false, count: 27 * 27)
    private var subCost = [Float](repeating: 0, count: 27 * 27)

    private func buildChannelTables() {
        var rowOf: [Character: Int] = [:]
        for (r, row) in Autocorrect.QWERTY_ROWS.enumerated() { for c in row { rowOf[c] = r } }
        let letters = Array("abcdefghijklmnopqrstuvwxyz")
        for a in letters {
            for b in keyAdj[a] ?? "" {
                guard let bv = b.asciiValue, bv >= 97, bv <= 122, let av = a.asciiValue else { continue }
                adjacent[Autocorrect.ix(UInt16(av)) * 27 + Autocorrect.ix(UInt16(bv))] = true
            }
        }
        let vowels: Set<Character> = ["a", "e", "i", "o", "u", "y"]
        for a in 0...26 {
            for b in 0...26 {
                let v: Float
                if a == b {
                    v = 0
                } else if a < 26, b < 26, adjacent[a * 27 + b] {
                    let ca = letters[a], cb = letters[b]
                    let diag = rowOf[ca] != nil && rowOf[cb] != nil && rowOf[ca] != rowOf[cb]
                    v = params.cAdj + (diag ? params.cAdjDiag : 0)
                } else if a < 26, b < 26, vowels.contains(letters[a]), vowels.contains(letters[b]) {
                    v = params.cVowel
                } else {
                    v = params.cSub
                }
                subCost[a * 27 + b] = v
            }
        }
    }

    // ---- the search: a walk over the dictionary as an implicit trie --------------------------------

    /// Base words sorted by spelling (UTF-16 order, like Kotlin's String.compareTo); entries index `baseWords`.
    private var sortedBase: [Int] = []
    private var baseUnits: [[UInt16]] = []
    private var sortedForVersion = -1

    private func buildSortedIndex() {
        if sortedForVersion == baseVersion { return }
        let base = baseWords
        let units = base.map { Array($0.utf16) }
        let order = base.indices.sorted { a, b in
            let x = units[a], y = units[b]
            let n = min(x.count, y.count)
            var k = 0
            while k < n {
                if x[k] != y[k] { return x[k] < y[k] }
                k += 1
            }
            if x.count != y.count { return x.count < y.count }
            return a < b
        }
        baseUnits = units
        sortedBase = order
        sortedForVersion = baseVersion
    }

    private let rowsCap: Int
    private let rowStride: Int
    private let rowsBuf: UnsafeMutablePointer<Double>
    private let linBuf: UnsafeMutablePointer<Double>

    /// Cost of the typed letter at `k` being an EXTRA key press.
    private func insCost(_ a: [UInt16], _ k: Int) -> Double {
        let ch = a[k]
        let prev: UInt16 = k > 0 ? a[k - 1] : 0
        let next: UInt16 = k + 1 < a.count ? a[k + 1] : 0
        if ch == prev || ch == next { return Double(params.cInsDup) }
        let i = Autocorrect.ix(ch)
        if i < 26, (prev != 0 && adjacent[i * 27 + Autocorrect.ix(prev)]) || (next != 0 && adjacent[i * 27 + Autocorrect.ix(next)]) {
            return Double(params.cInsAdj)
        }
        return Double(params.cIns)
    }

    /// One row of the weighted Damerau-Levenshtein (OSA) table; returns the row minimum.
    private func step(_ a: [UInt16], _ la: Int, _ insC: [Double], _ r2: UnsafeMutablePointer<Double>?, _ r1: UnsafeMutablePointer<Double>,
                      _ out: UnsafeMutablePointer<Double>, _ c: UInt16, _ cPrev: UInt16, _ j: Int) -> Double {
        let pen0 = Double(params.pen0)
        let om = (j > 1 && cPrev == c ? Double(params.cOmDup) : Double(params.cOm)) + (j == 1 ? pen0 : 0.0)
        out[0] = r1[0] + om
        var rowMin = out[0]
        let ic = Autocorrect.ix(c)
        if la >= 1 {
            for i in 1...la {
                let ai = a[i - 1]
                var v = ai == c ? r1[i - 1] : r1[i - 1] + Double(subCost[Autocorrect.ix(ai) * 27 + ic]) + ((i == 1 && j == 1) ? pen0 : 0.0)
                let omv = r1[i] + om
                if omv < v { v = omv }
                let insv = out[i - 1] + insC[i - 1] + (i == 1 ? pen0 : 0.0)
                if insv < v { v = insv }
                if let r2, i > 1, ai == cPrev, a[i - 2] == c {
                    let t = r2[i - 2] + Double(params.cTr) + ((i == 2 && j == 2) ? pen0 : 0.0)
                    if t < v { v = t }
                }
                out[i] = v
                if v < rowMin { rowMin = v }
            }
        }
        return rowMin
    }

    /// One scored candidate.
    public struct Scored: Equatable {
        public let word: String
        public let out: String
        public let edit: Double
        public let total: Double
    }

    private final class Query {
        let a: [UInt16]
        let la: Int
        let budget: Double
        let keep: Int
        let follow: [String]?
        let insC: [Double]
        var best: [Scored] = []
        var path: [UInt16]
        let maxDepth: Int
        var nodes = 0
        init(a: [UInt16], budget: Double, keep: Int, follow: [String]?, insC: [Double], maxLenDiff: Int) {
            self.a = a; la = a.count; self.budget = budget; self.keep = keep; self.follow = follow; self.insC = insC
            path = [UInt16](repeating: 0, count: Autocorrect.MAX_WORD + maxLenDiff + 4)
            maxDepth = a.count + maxLenDiff
        }
    }

    private func row0(_ q: Query, _ r: UnsafeMutablePointer<Double>) {
        let pen0 = Double(params.pen0)
        r[0] = 0
        if q.la >= 1 { for i in 1...q.la { r[i] = r[i - 1] + q.insC[i - 1] + (i == 1 ? pen0 : 0.0) } }
    }

    private func offer(_ q: Query, _ word: String, _ out: String, _ d: Double, _ rank: Int) {
        let prior = Double(params.gamma) * log(Double(Float(rank) + params.r0))
        var t = d + prior
        if let f = q.follow, f.contains(word) { t -= Double(params.bigramBonus) }
        if q.best.count == q.keep, t >= q.best[q.keep - 1].total { return }
        let s = Scored(word: word, out: out, edit: d, total: t)
        var k = q.best.count
        q.best.append(s)
        while k > 0, q.best[k - 1].total > t { q.best[k] = q.best[k - 1]; k -= 1 }
        q.best[k] = s
        if q.best.count > q.keep { q.best.removeLast() }
    }

    /// Edit cost of the whole of `x` (a word outside the sorted index), or INF over budget.
    private func linear(_ q: Query, _ x: [UInt16]) -> Double {
        let lb = x.count
        if lb > q.maxDepth || lb > Autocorrect.MAX_WORD { return Autocorrect.INF }
        let rows = [linBuf, linBuf + rowStride, linBuf + 2 * rowStride]
        var i2 = -1
        var i1 = 0
        row0(q, rows[0])
        if lb >= 1 {
            for j in 1...lb {
                let outIdx = (0...2).first { $0 != i1 && $0 != i2 }!
                let m = step(q.a, q.la, q.insC, i2 >= 0 ? rows[i2] : nil, rows[i1], rows[outIdx], x[j - 1], j > 1 ? x[j - 2] : 0, j)
                if m > q.budget { return Autocorrect.INF }
                i2 = i1; i1 = outIdx
            }
        }
        return rows[i1][q.la]
    }

    private func row(_ depth: Int) -> UnsafeMutablePointer<Double> { rowsBuf + depth * rowStride }

    private func dfs(_ q: Query, _ lo: Int, _ hi: Int, _ depth: Int) {
        let words = baseUnits
        let sorted = sortedBase
        var i = lo
        let w0 = words[sorted[lo]]
        if w0.count == depth {
            if depth >= 2 {
                let d = row(depth)[q.la]
                if d <= q.budget {
                    let idx = sorted[lo]
                    let s = baseWords[idx]
                    if wordRank(s) == idx { offer(q, s, s, d, idx) }
                }
            }
            i = lo + 1
        }
        if depth >= q.maxDepth { return }
        while i < hi {
            let ch = words[sorted[i]][depth]
            var a0 = i + 1
            var b0 = hi
            while a0 < b0 {
                let mid = (a0 + b0) >> 1
                if words[sorted[mid]][depth] > ch { b0 = mid } else { a0 = mid + 1 }
            }
            let j = a0
            q.path[depth] = ch
            q.nodes += 1
            let m = step(q.a, q.la, q.insC, depth >= 1 ? row(depth - 1) : nil, row(depth), row(depth + 1), ch, depth >= 1 ? q.path[depth - 1] : 0, depth + 1)
            if m <= q.budget { dfs(q, i, j, depth + 1) }
            i = j
        }
    }

    /// Trie nodes visited by the last `candidatesFor` call.
    public private(set) var lastNodes = 0

    private func firstLetterPlausible(_ w: [UInt16], _ x: [UInt16]) -> Bool {
        let w0 = w[0], x0 = x[0]
        if w0 == x0 { return true }
        if adjacent[Autocorrect.ix(w0) * 27 + Autocorrect.ix(x0)] { return true }
        if w.count > 1, x0 == w[1] { return true }
        if x.count > 1, w0 == x[1] { return true }
        return false
    }

    /// Every candidate within `budget` of `w`, best first (at most `keep`), scored as edit cost + prior.
    public func candidatesFor(_ w: String, budget: Double, keep: Int = 4, prev: String = "") -> [Scored] {
        let a = Array(w.utf16)
        let n = a.count
        if n < 2 || n > Autocorrect.MAX_WORD { return [] }
        if sortedForVersion != baseVersion { buildSortedIndex() }
        let follow = prev.isEmpty ? nil : followersOf?(prev)
        let insC = (0..<n).map { insCost(a, $0) }
        let q = Query(a: a, budget: budget, keep: keep, follow: follow, insC: insC, maxLenDiff: params.maxLenDiff)
        if !sortedBase.isEmpty {
            row0(q, row(0))
            dfs(q, 0, sortedBase.count, 0)
        }
        if activeWordsStore.count > baseWords.count {
            for k in baseWords.count..<activeWordsStore.count {
                let x = activeWordsStore[k]
                let xu = Array(x.utf16)
                if xu.count < 2 || !firstLetterPlausible(a, xu) { continue }
                let d = linear(q, xu)
                if d <= budget, wordRank(x) == k { offer(q, x, x, d, k) }
            }
        }
        for stem in ContractionPolicy.STEMS {
            let su = Array(stem.utf16)
            if su.count < 3 || abs(su.count - n) > params.maxLenDiff || !firstLetterPlausible(a, su) { continue }
            let d = linear(q, su)
            if d <= budget, d > 0 { offer(q, stem, ContractionPolicy.ALWAYS[stem]!, d, params.stemRank) }
        }
        lastNodes = q.nodes
        return q.best
    }

    /// The channel's decision for an unknown, edit-correctable word, or nil.
    private func channel(_ w: String, _ ctx: WordCtx, _ aggressive: Bool) -> String? {
        let n = w.utf16.count
        let budget = aggressive ? params.budgetAggressive : params.budget
        let cands = candidatesFor(w, budget: Double(budget), keep: 3, prev: ctx.prev)
        if cands.isEmpty { return nil }
        let t1 = cands[0].total
        var kOov = Double(params.kOov)
        if n <= 4 { kOov += Double(params.kShort) }
        if n == 3 { kOov += Double(params.kLen3) }
        var denom = 1.0 + exp(t1 - kOov)
        for i in 1..<cands.count { denom += exp(t1 - cands[i].total) }
        let p = 1.0 / denom
        var theta = aggressive ? params.thetaAggressive : params.thetaBalanced
        let uniqueBar = Double(params.uniqueEdit + params.uniqueGap)
        if params.thetaUnique > 0, theta > params.thetaUnique, cands[0].edit <= Double(params.uniqueEdit),
           !(1..<cands.count).contains(where: { cands[$0].edit <= uniqueBar }) {
            theta = params.thetaUnique
        }
        return p >= Double(theta) ? cands[0].out : nil
    }

    /// Decide the auto-correction for the word just typed. `w` is lower-case letters.
    public func fixFor(_ w: String, ctx: WordCtx = .NONE, allowEdit: Bool = true) -> String? {
        if isProtected(w) { return nil }
        if ctx.joined || ctx.shape == WordCtx.MIXED { return nil }
        if let r = userRules[w] { return r }
        if let c = contractionOf(w, ctx) { return c }
        let nameOrAcronym = ctx.shape == WordCtx.ALL_CAPS || (ctx.shape == WordCtx.CAPITALISED && !ctx.sentenceStart)
        if nameOrAcronym, w.utf16.count < Autocorrect.MAP_MIN_SHAPED { return nil }
        if let t = Autocorrect.TYPO[w] { return t }
        if let t = extraTypos[w] { return t }
        let strength = acStrength.isEmpty ? "balanced" : acStrength
        if strength == "gentle" || !allowEdit { return nil }
        if w.utf16.count < params.minLen || wordSet().contains(w) || protectedWords.contains(w) || Autocorrect.hasElongation(w) { return nil }
        if nameOrAcronym { return nil }
        return channel(w, ctx, strength == "aggressive")
    }

    private func contractionOf(_ w: String, _ ctx: WordCtx) -> String? {
        ctx.shape == WordCtx.ALL_CAPS ? ContractionPolicy.fixForAllCaps(w)
            : ContractionPolicy.fixFor(w, prev: ctx.prev, sentenceStart: ctx.sentenceStart, prev2: ctx.prev2)
    }

    /// Just the contraction half of `fixFor` (a field that asked for no suggestions).
    public func contractionFor(_ w: String, ctx: WordCtx = .NONE) -> String? {
        if isProtected(w) { return nil }
        if ctx.joined || ctx.shape == WordCtx.MIXED { return nil }
        return contractionOf(w, ctx)
    }

    /// Three or more of the same letter in a row: emphasis, not a slip.
    static func hasElongation(_ w: String) -> Bool {
        let u = Array(w.utf16)
        if u.count < 3 { return false }
        for i in 2..<u.count where u[i] == u[i - 1] && u[i] == u[i - 2] { return true }
        return false
    }

    /// `fixFor` with nothing known about the surroundings.
    public func correctionFor(_ w: String) -> String? { fixFor(w, ctx: .NONE) }

    // MARK: statics

    public static let MISSING_RANK = 1_000_000_000
    /// Pre-port name.
    public static let missingRank = MISSING_RANK
    public static let MAP_MIN_SHAPED = 4
    public static let MAX_WORD = 40
    private static let INF = 1e9
    private static let QWERTY_ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]

    /// Levenshtein distance capped at `maxd` (returns maxd+1 if over).
    public static func editDistCap(_ a: String, _ b: String, _ maxd: Int) -> Int {
        let au = Array(a.utf16), bu = Array(b.utf16)
        let la = au.count, lb = bu.count
        if abs(la - lb) > maxd { return maxd + 1 }
        var prev = Array(0...lb)
        if la >= 1 {
            for i in 1...la {
                var cur = [Int](repeating: 0, count: lb + 1)
                cur[0] = i
                var best = i
                let ca = au[i - 1]
                if lb >= 1 {
                    for j in 1...lb {
                        let cost = ca == bu[j - 1] ? 0 : 1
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
        }
        return prev[lb] <= maxd ? prev[lb] : maxd + 1
    }

    /// Pre-port name for `editDistCap`.
    public static func editDistanceCapped(_ a: String, _ b: String, maxd: Int) -> Int { editDistCap(a, b, maxd) }

    private static func isJsSpace(_ c: Unicode.Scalar) -> Bool {
        switch c.value {
        case 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF: return true
        default: return c.value >= 0x2000 && c.value <= 0x200A
        }
    }

    /// JS `s.trim()`.
    public static func jsTrim(_ s: String) -> String {
        let sc = Array(s.unicodeScalars)
        var start = 0, end = sc.count
        while start < end, isJsSpace(sc[start]) { start += 1 }
        while end > start, isJsSpace(sc[end - 1]) { end -= 1 }
        var out = String.UnicodeScalarView()
        out.append(contentsOf: sc[start..<end])
        return String(out)
    }

    /// JS `(s||'').split(',').map(t=>t.trim()).filter(Boolean)`.
    public static func splitCsv(_ s: String) -> [String] {
        s.split(separator: ",", omittingEmptySubsequences: false).map { jsTrim(String($0)) }.filter { !$0.isEmpty }
    }

    /// Parse `typo_map_en.txt`: `typo<TAB>fix`, `#` comments (NativeTypingEngine.loadTypoMap).
    public static func parseTypoMap(_ text: String) -> [String: String] {
        var m: [String: String] = [:]
        for raw in text.components(separatedBy: "\n") {
            let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.isEmpty || line.hasPrefix("#") { continue }
            guard let tab = line.firstIndex(of: "\t"), tab != line.startIndex else { continue }
            let typo = line[..<tab].trimmingCharacters(in: .whitespaces)
            let fix = line[line.index(after: tab)...].trimmingCharacters(in: .whitespaces)
            if !typo.isEmpty, !fix.isEmpty, typo != fix { m[typo] = fix }
        }
        return m
    }

    /// A one-word-per-line asset (`#` comments), lower-cased (NativeTypingEngine.loadWordList).
    public static func parseWordList(_ text: String) -> Set<String> {
        var out = Set<String>()
        for raw in text.components(separatedBy: "\n") {
            let w = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if !w.isEmpty, !w.hasPrefix("#") { out.insert(w) }
        }
        return out
    }

    /// The built-in known-typo map (exact matches only).
    public static let TYPO: [String: String] = [
        "teh": "the", "adn": "and", "hte": "the", "taht": "that",
        "wnat": "want", "wiht": "with",
        "recieve": "receive", "seperate": "separate",
        "definately": "definitely", "occured": "occurred",
        "untill": "until", "becuase": "because", "freind": "friend",
        "thier": "their", "alot": "a lot",
        "tommorow": "tomorrow", "wich": "which",
        "gonna": "gonna", "realy": "really",
        "becasue": "because", "beleive": "believe", "wierd": "weird",
        "agian": "again",
        "nad": "and", "tge": "the", "thw": "the",
        "jsut": "just", "waht": "what", "cna": "can",
        "nto": "not", "yuo": "you",
    ]
    /// `TYPO`'s keys in Kotlin's LinkedHashMap order.
    public static let TYPO_KEYS: [String] = [
        "teh", "adn", "hte", "taht", "wnat", "wiht", "recieve", "seperate", "definately", "occured",
        "untill", "becuase", "freind", "thier", "alot", "tommorow", "wich", "gonna", "realy",
        "becasue", "beleive", "wierd", "agian", "nad", "tge", "thw", "jsut", "waht", "cna", "nto", "yuo",
    ]

    /// keyboard.html's deriveKeyAdjacency() for the default QWERTY geometry.
    public static let DEFAULT_KEY_ADJ: [Character: String] = [
        "q": "was", "w": "qeasd", "e": "wrsdf", "r": "etdfg",
        "t": "ryfgh", "y": "tughj", "u": "yihjk", "i": "uojkl",
        "o": "ipkl", "p": "ol",
        "a": "qwszx", "s": "qweadzxc", "d": "wersfxcv", "f": "ertdgcv",
        "g": "rtyfhv", "h": "tyugjb", "j": "yuihkbn", "k": "uiojlbnm",
        "l": "iopknm",
        "z": "asx", "x": "asdzc", "c": "sdfxv", "v": "dfgc",
        "b": "hjkn", "n": "jklbm", "m": "kln",
    ]
    /// Pre-port name.
    public static let defaultKeyAdjacency = DEFAULT_KEY_ADJ
}

/// The tunable numbers of the noisy channel (`AcParams`, Autocorrect.kt). Costs in nats.
public struct AcParams {
    public var cAdj: Float = 2.0
    public var cAdjDiag: Float = 0.3
    public var cVowel: Float = 3.5
    public var cSub: Float = 5.0
    public var cTr: Float = 2.2
    public var cOm: Float = 2.5
    public var cOmDup: Float = 2.0
    public var cIns: Float = 4.0
    public var cInsDup: Float = 2.2
    public var cInsAdj: Float = 3.0
    public var pen0: Float = 1.5
    public var gamma: Float = 1.0
    public var r0: Float = 20
    public var budget: Float = 5.5
    public var budgetAggressive: Float = 7.0
    public var maxLenDiff: Int = 2
    public var kOov: Float = 15.5
    public var kShort: Float = 1.0
    public var minLen: Int = 3
    public var kLen3: Float = 2.0
    public var thetaBalanced: Float = 0.9
    public var thetaAggressive: Float = 0.65
    public var thetaUnique: Float = 0.70
    public var uniqueEdit: Float = 2.35
    public var uniqueGap: Float = 0.9
    public var bigramBonus: Float = 1.5
    public var stemRank: Int = 150
    public init() {}
}

/// What is known about the word being closed beyond its lower-case letters (`WordCtx`, Autocorrect.kt).
public struct WordCtx: Equatable {
    public var shape: Int = WordCtx.LOWER
    public var sentenceStart = false
    /// Lower-case previous word of the same sentence ("" if none or unknown).
    public var prev = ""
    /// The word is glued to a URL / e-mail / handle / number / hyphenated compound.
    public var joined = false
    /// Lower-case word before `prev` in the same sentence.
    public var prev2 = ""

    public init(shape: Int = WordCtx.LOWER, sentenceStart: Bool = false, prev: String = "", joined: Bool = false, prev2: String = "") {
        self.shape = shape; self.sentenceStart = sentenceStart; self.prev = prev; self.joined = joined; self.prev2 = prev2
    }

    public static let LOWER = 0
    public static let CAPITALISED = 1
    public static let ALL_CAPS = 2
    public static let MIXED = 3
    public static let NONE = WordCtx()

    private static let JOIN_BEFORE: Set<UInt16> = Set("@#/\\_-.:+=&%$~^|<>`".utf16)
    private static let JOIN_AFTER: Set<UInt16> = Set("@#/\\_-+=&%$~^|<>`".utf16)

    static func shapeOf(_ orig: String) -> Int {
        let letters = String(orig.filter { $0.isLetter })
        if letters.isEmpty { return LOWER }
        if letters == letters.lowercased() { return LOWER }
        if letters.count > 1, letters == letters.uppercased() { return ALL_CAPS }
        let rest = String(letters.dropFirst())
        return (letters.first!.isUppercase && rest == rest.lowercased()) ? CAPITALISED : MIXED
    }

    /// `before` is the text before the caret, ending with `word` (as typed) and then `breaker`.
    /// nil when it does not (the field changed underneath us).
    public static func parse(_ before: String, _ word: String, _ breaker: String) -> WordCtx? {
        let b = Array(before.utf16), w = Array(word.utf16), br = Array(breaker.utf16)
        let end = b.count - br.count
        let start = end - w.count
        if start < 0 || end < 0 { return nil }
        for k in 0..<br.count where b[end + k] != br[k] { return nil }
        for k in 0..<w.count where !TextUnits.equalIgnoringCase(b[start + k], w[k]) { return nil }
        let orig = String(decoding: b[start..<end], as: UTF16.self)
        let pre = Array(b[0..<start])
        let bc = br.first
        let joined = (!pre.isEmpty && (JOIN_BEFORE.contains(pre.last!) || TextUnits.isDigit(pre.last!))) ||
            (bc != nil && (JOIN_AFTER.contains(bc!) || TextUnits.isDigit(bc!)))
        var t = pre.count
        while t > 0, pre[t - 1] == 0x20 || pre[t - 1] == 0x09 || pre[t - 1] == 0xA0 { t -= 1 }
        let sentenceStart: Bool
        if t == 0 { sentenceStart = true }
        else if pre[t - 1] == 0x0A { sentenceStart = true }
        else if TextUnits.isTerminal(pre[t - 1]) { sentenceStart = true }
        else if "\"')]}".utf16.contains(pre[t - 1]), t >= 2, TextUnits.isTerminal(pre[t - 2]) { sentenceStart = true }
        else { sentenceStart = false }
        var prev = "", prev2 = ""
        if !sentenceStart {
            let (w1, start1) = wordEndingBefore(pre, t)
            prev = w1
            if !w1.isEmpty { prev2 = wordEndingBefore(pre, start1).0 }
        }
        return WordCtx(shape: shapeOf(orig), sentenceStart: sentenceStart, prev: prev, joined: joined, prev2: prev2)
    }

    private static func wordEndingBefore(_ s: [UInt16], _ end: Int) -> (String, Int) {
        var j = end
        var sawDigit = false
        while j > 0, !TextUnits.isWordChar(s[j - 1]) {
            let c = s[j - 1]
            if TextUnits.isDigit(c) { sawDigit = true }
            if c == 0x2E || c == 0x21 || c == 0x3F || c == 0x0A { return ("", j) }
            j -= 1
        }
        var i = j
        while i > 0, TextUnits.isWordChar(s[i - 1]) { i -= 1 }
        if j > i, !sawDigit {
            return (String(decoding: s[i..<j], as: UTF16.self).lowercased().replacingOccurrences(of: "’", with: "'"), i)
        }
        return ("", i)
    }
}

/// UTF-16 code-unit character classes mirroring Kotlin's `Char` predicates.
enum TextUnits {
    static func scalar(_ u: UInt16) -> Unicode.Scalar? { Unicode.Scalar(u) }
    static func isLetter(_ u: UInt16) -> Bool {
        guard let s = scalar(u) else { return false }
        switch s.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: return true
        default: return false
        }
    }
    static func isDigit(_ u: UInt16) -> Bool { scalar(u)?.properties.numericType == .decimal }
    static func isLetterOrDigit(_ u: UInt16) -> Bool { isLetter(u) || isDigit(u) }
    /// Kotlin `Char.isWhitespace()` (Java isWhitespace || isSpaceChar).
    static func isWhitespace(_ u: UInt16) -> Bool {
        if (u >= 0x09 && u <= 0x0D) || (u >= 0x1C && u <= 0x1F) { return true }
        guard let s = scalar(u) else { return false }
        switch s.properties.generalCategory {
        case .spaceSeparator, .lineSeparator, .paragraphSeparator: return true
        default: return false
        }
    }
    static func isUpper(_ u: UInt16) -> Bool { scalar(u)?.properties.isUppercase ?? false }
    static func isTerminal(_ u: UInt16) -> Bool { u == 0x2E || u == 0x21 || u == 0x3F }
    static func isWordChar(_ u: UInt16) -> Bool { isLetter(u) || u == 0x27 || u == 0x2019 }
    static func equalIgnoringCase(_ a: UInt16, _ b: UInt16) -> Bool {
        if a == b { return true }
        guard let sa = scalar(a), let sb = scalar(b) else { return false }
        let x = String(sa), y = String(sb)
        return x.uppercased() == y.uppercased() || x.lowercased() == y.lowercased()
    }
}

extension Autocorrect {
    /// Kotlin `String.trim()`: strips leading/trailing `Char.isWhitespace()` code units.
    public static func kotlinTrim(_ s: String) -> String {
        let u = Array(s.utf16)
        var a = 0, b = u.count
        while a < b && TextUnits.isWhitespace(u[a]) { a += 1 }
        while b > a && TextUnits.isWhitespace(u[b - 1]) { b -= 1 }
        return String(decoding: u[a..<b], as: UTF16.self)
    }
}
