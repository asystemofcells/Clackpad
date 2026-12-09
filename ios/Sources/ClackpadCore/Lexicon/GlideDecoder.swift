import Foundation

/// A point of a glide path or a key centre (`GlidePoint`, GlideDecoder.kt).
public struct GlidePoint: Equatable, Hashable, Sendable {
    public let x: Double
    public let y: Double
    public init(x: Double, y: Double) { self.x = x; self.y = y }
    public init(_ x: Double, _ y: Double) { self.x = x; self.y = y }
}

/// One scored glide candidate (lower score = better).
public struct ScoredGlideWord: Equatable {
    public let word: String
    public let score: Double
    public init(_ word: String, _ score: Double) { self.word = word; self.score = score }
}

/// Geometry helpers of the glide decoder (`GlideGeometry`, GlideDecoder.kt): V8's `Math.hypot`
/// (Kahan-summed), polyline resampling and the dictionary indexes.
public enum GlideGeometry {
    /// V8's `Math.hypot(x, y)`, bit-for-bit (Kahan summation of the scaled squares).
    public static func jsHypot(_ x: Double, _ y: Double) -> Double {
        var oneArgIsNaN = false
        var maxv = 0.0, ax = 0.0, ay = 0.0
        if x.isNaN { oneArgIsNaN = true } else { ax = abs(x); if ax > maxv { maxv = ax } }
        if y.isNaN { oneArgIsNaN = true } else { ay = abs(y); if ay > maxv { maxv = ay } }
        if maxv == .infinity { return .infinity }
        if oneArgIsNaN { return .nan }
        if maxv == 0 { return 0 }
        var sum = 0.0, compensation = 0.0
        var n = ax / maxv
        var summand = n * n - compensation
        var preliminary = sum + summand
        compensation = (preliminary - sum) - summand
        sum = preliminary
        n = ay / maxv
        summand = n * n - compensation
        preliminary = sum + summand
        compensation = (preliminary - sum) - summand
        sum = preliminary
        return sum.squareRoot() * maxv
    }

    public static func pathLength(_ pts: [GlidePoint]) -> Double {
        var d = 0.0
        if pts.count > 1 { for i in 1..<pts.count { d += jsHypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y) } }
        return d
    }

    /// `resamplePoly(pts, n)`: `n` points evenly spaced along the polyline.
    public static func resamplePoly(_ pts: [GlidePoint], _ n: Int) -> [GlidePoint] {
        let copies = max(n, 0)
        if pts.isEmpty { return [] }
        if pts.count == 1 { return Array(repeating: pts[0], count: copies) }
        var d = [Double](repeating: 0, count: pts.count)
        var tot = 0.0
        for i in 1..<pts.count {
            tot += jsHypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            d[i] = tot
        }
        if tot == 0 { return Array(repeating: pts[0], count: copies) }
        var out = [GlidePoint]()
        out.reserveCapacity(copies)
        var j = 0
        if n > 0 {
            for i in 0..<n {
                let t = tot * Double(i) / Double(n - 1)
                while j < pts.count - 2 && d[j + 1] < t { j += 1 }
                let segRaw = d[j + 1] - d[j]
                let seg = (segRaw == 0 || segRaw.isNaN) ? 1.0 : segRaw
                let f = (t - d[j]) / seg
                out.append(GlidePoint(x: pts[j].x + (pts[j + 1].x - pts[j].x) * f, y: pts[j].y + (pts[j + 1].y - pts[j].y) * f))
            }
        }
        return out
    }

    /// Words of 2+ code units bucketed by first+last code unit, in input order.
    public static func buildEndFirstLastIndex(_ words: [String]) -> [String: [String]] {
        var idx: [String: [String]] = [:]
        for w in words {
            let u = Array(w.utf16)
            if u.count >= 2 {
                let key = String(decoding: [u[0], u[u.count - 1]], as: UTF16.self)
                idx[key, default: []].append(w)
            }
        }
        return idx
    }

    /// word -> first index.
    public static func buildWordRank(_ words: [String]) -> [String: Int] {
        var m: [String: Int] = [:]
        m.reserveCapacity(words.count * 2)
        for (i, w) in words.enumerated() where m[w] == nil { m[w] = i }
        return m
    }
}

/// Shape-matching glide (swipe) decoder (`GlideDecoder.kt`, the port of keyboard.html's
/// `glideDecode`): candidates whose ends are on or next to the first/last visited key, that
/// cover >= 60% of the visited keys in order, scored by the mean distance between the
/// resampled glide and the word's ideal key-to-key polyline, plus frequency, coverage, end
/// and length terms. Lower is better.
public final class GlideDecoder {
    private let keyCenters: () -> [(Character, GlidePoint)]

    /// Key width in the centres' units (distances are normalised by it).
    public var keyWidth: Double = 100.0
    public var activeWords: [String] = []
    public var baseWords: [String] = []
    /// Second-language words, always scanned.
    public var words2: [String] = []
    /// `buildEndFirstLastIndex(activeWords)`; when set the decoder scans only the buckets.
    public var wordIndex: [String: [String]]?
    /// `buildWordRank(activeWords)`; when set, frequency comes from the rank.
    public var wordRank: [String: Int]?

    /// `keyCenters` is read on every decode, in its order (Kotlin's LinkedHashMap order).
    public init(keyCenters: @escaping () -> [(Character, GlidePoint)]) { self.keyCenters = keyCenters }

    public convenience init(centers: [(Character, GlidePoint)]) { self.init(keyCenters: { centers }) }

    /// Pre-port convenience: an unordered map (sorted by key for determinism) and a word list.
    public convenience init(keyCenters: [Character: GlidePoint], words: [String]) {
        let ordered = keyCenters.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
        self.init(keyCenters: { ordered })
        activeWords = words
    }

    public func decode(_ visited: [String], _ glidePath: [GlidePoint]) -> [String] {
        Array(scoreCandidates(visited, glidePath).prefix(GlideDecoder.MAX_RESULTS)).map { $0.word }
    }

    public func scoreCandidates(_ visited: [String], _ glidePath: [GlidePoint]) -> [ScoredGlideWord] {
        if visited.count < 2 || glidePath.count < 2 { return [] }
        var centers: [String: GlidePoint] = [:]
        var order: [String] = []
        for (c, p) in keyCenters() {
            let k = String(c)
            if centers[k] == nil { order.append(k) }
            centers[k] = p
        }
        let gp = GlideGeometry.resamplePoly(glidePath, GlideDecoder.N)
        let glideLen = GlideGeometry.pathLength(glidePath)
        let start = visited[0].lowercased()
        let end = visited[visited.count - 1].lowercased()
        let seq = Array(visited.map { $0.lowercased() }.joined().utf16)
        let kw = keyWidth

        func near(_ a: String, _ b: String) -> Bool {
            guard let ca = centers[a], let cb = centers[b] else { return false }
            return GlideGeometry.jsHypot(ca.x - cb.x, ca.y - cb.y) <= kw * 1.0
        }
        let startLetters = order.filter { $0 == start || near($0, start) }
        let endLetters = order.filter { $0 == end || near($0, end) }

        var scored: [ScoredGlideWord] = []
        let idx = wordIndex
        var seenW = Set<String>()
        let ranks = wordRank
        let maxLen = visited.count + 4

        func scoreWord(_ w: String) {
            if !seenW.insert(w).inserted { return }
            let wl = w.utf16.count
            if wl < 2 || wl > maxLen { return }
            if let ranks, wl <= 3, GlideDecoder.FREQ_RANK[w] == nil {
                if wl == 2 {
                    if !GlideDecoder.SHORT_WORDS_2.contains(w) { return }
                } else {
                    guard let r = ranks[w], r < GlideDecoder.SHORT3_MAX_RANK else { return }
                }
            }
            let s = GlideDecoder.stripGlideMarks(w)
            let su = Array(s.utf16)
            if su.count < 2 { return }
            let f = String(decoding: [su[0]], as: UTF16.self)
            let l = String(decoding: [su[su.count - 1]], as: UTF16.self)
            if f != start && !near(f, start) { return }
            if l != end && !near(l, end) { return }

            var cov: [UInt16] = []
            for c in su where cov.isEmpty || cov[cov.count - 1] != c { cov.append(c) }
            var vi = 0, m = 0
            for c in cov {
                while vi < seq.count && seq[vi] != c { vi += 1 }
                if vi < seq.count { m += 1; vi += 1 }
            }
            let cover = Double(m) / Double(cov.count)
            if cover < GlideDecoder.MIN_COVERAGE { return }

            var ideal: [GlidePoint] = []
            ideal.reserveCapacity(su.count)
            for sc in s.unicodeScalars {
                guard let c = centers[String(sc)] else { return }
                ideal.append(c)
            }
            if ideal.count < 2 { return }
            let idealLen = GlideGeometry.pathLength(ideal)
            if idealLen > 0 && glideLen < idealLen * GlideDecoder.MIN_LENGTH_RATIO { return }
            let ip = GlideGeometry.resamplePoly(ideal, GlideDecoder.N)
            var cost = 0.0
            for q in 0..<GlideDecoder.N { cost += GlideGeometry.jsHypot(gp[q].x - ip[q].x, gp[q].y - ip[q].y) }
            cost /= (Double(GlideDecoder.N) * kw)
            if cost > GlideDecoder.MAX_SHAPE_COST { return }

            let freq: Double
            if let curated = GlideDecoder.FREQ_RANK[w] {
                freq = Double(curated) / Double(GlideDecoder.FREQ_RANK.count)
            } else if let ranks {
                if let r = ranks[w] {
                    let t = log(1.0 + Double(r)) / log(1.0 + GlideDecoder.DICT_RANK_HORIZON)
                    freq = GlideDecoder.DICT_FREQ_FLOOR + (1.0 - GlideDecoder.DICT_FREQ_FLOOR) * min(max(t, 0.0), 1.0)
                } else {
                    freq = GlideDecoder.NEUTRAL_FREQ
                }
            } else {
                freq = GlideDecoder.NEUTRAL_FREQ
            }
            let endsPenalty = (f == start ? 0.0 : GlideDecoder.ENDS_PENALTY) + (l == end ? 0.0 : GlideDecoder.ENDS_PENALTY)
            let lenMismatch = idealLen > 0 ? abs(log((glideLen + 1) / (idealLen + 1))) : 0.0
            let base = cost + freq * GlideDecoder.FREQ_WEIGHT - cover * GlideDecoder.COVER_WEIGHT + endsPenalty +
                lenMismatch * GlideDecoder.LEN_MISMATCH_WEIGHT
            scored.append(ScoredGlideWord(w, su.count != wl ? base + GlideDecoder.MARK_WORD_PENALTY : base))
        }

        if let idx {
            for sl in startLetters { for el in endLetters { if let bucket = idx[sl + el] { for w in bucket { scoreWord(w) } } } }
        } else {
            let dict = activeWords.isEmpty ? baseWords : activeWords
            for w in dict { scoreWord(w) }
        }
        for w in words2 { scoreWord(w) }
        return GlideDecoder.stableSortByScore(scored)
    }

    static func stripGlideMarks(_ w: String) -> String {
        let u = w.utf16
        if !u.contains(where: { $0 == 0x27 || $0 == 0x2019 || $0 == 0x2D }) { return w }
        return String(decoding: u.filter { $0 != 0x27 && $0 != 0x2019 && $0 != 0x2D }, as: UTF16.self)
    }

    public static let N = 24
    public static let MAX_RESULTS = 4
    public static let MIN_COVERAGE = 0.6
    public static let MIN_LENGTH_RATIO = 0.6
    public static let MAX_SHAPE_COST = 2.2
    public static let NEUTRAL_FREQ = 0.5
    public static let DICT_FREQ_FLOOR = 0.35
    public static let DICT_RANK_HORIZON = 60_000.0
    public static let SHORT3_MAX_RANK = 20_000
    public static let SHORT_WORDS_2: Set<String> = Set((
        "ad ah ai am an as at aw ax ay be bi by de do eh el em en er es ex fa go ha he hi ho id " +
            "if in is it la lo ma me mi mm mu my na ne no nu od of oh oi ok om on op or os ow ox " +
            "oy pa pe pi re sh si so ta ti to uh um un up us ut we xi ya ye yo za " +
            "mr dr ms mt st tv uk pm ie eg vs"
    ).split(separator: " ").map(String.init))
    public static let ENDS_PENALTY = 0.9
    public static let FREQ_WEIGHT = 0.6
    public static let COVER_WEIGHT = 0.55
    public static let LEN_MISMATCH_WEIGHT = 0.35
    public static let MARK_WORD_PENALTY = 0.06
    public static let FREQ_WORDS =
        "the be to of and a in that have it for not on with he as you do at this but his by " +
        "from they we say her she or an will my one all would there their what so up out " +
        "if about who get which go me when make can like time no just him know take people " +
        "into year your good some could them see other than then now look only come its " +
        "over think also back after use two how our work first well way even new want " +
        "because any these give day most us is are was were been has had did hi hey yeah " +
        "yes yep ok okay hello thanks thank please sorry lol why where when going really " +
        "thing things love need feel great right still much very too more said again " +
        "something everything nothing someone tomorrow today tonight sure maybe never always"
    /// word -> position in FREQ_WORDS (a repeated word keeps its LAST position, like LinkedHashMap.put).
    public static let FREQ_RANK: [String: Int] = {
        var m: [String: Int] = [:]
        for (i, w) in FREQ_WORDS.split(separator: " ", omittingEmptySubsequences: false).enumerated() { m[String(w)] = i }
        return m
    }()

    /// Bottom-up merge sort by score, stable (NaN compares equal).
    public static func stableSortByScore(_ input: [ScoredGlideWord]) -> [ScoredGlideWord] {
        let n = input.count
        if n < 2 { return input }
        var src = input, dst = input
        var width = 1
        while width < n {
            var i = 0
            while i < n {
                let mid = min(i + width, n), hi = min(i + 2 * width, n)
                var a = i, b = mid, o = i
                while a < mid && b < hi {
                    let d = src[a].score - src[b].score
                    let cmp = d.isNaN ? 0 : (d < 0 ? -1 : (d > 0 ? 1 : 0))
                    if cmp <= 0 { dst[o] = src[a]; a += 1 } else { dst[o] = src[b]; b += 1 }
                    o += 1
                }
                while a < mid { dst[o] = src[a]; a += 1; o += 1 }
                while b < hi { dst[o] = src[b]; b += 1; o += 1 }
                i += 2 * width
            }
            swap(&src, &dst)
            width *= 2
        }
        return src
    }
}

/// Spacing and user-rule helpers around a committed glide word (`GlideCommitText.kt`).
public enum GlideCommitText {
    private static let CLOSERS: Set<Character> = Set(".,;:!?)]}%…”’»\"")

    public static func needsLeadSpace(_ before: String) -> Bool {
        guard let u = before.utf16.last else { return false }
        return TextUnits.isLetterOrDigit(u)
    }

    public static func needsTrailSpace(_ after: String) -> Bool {
        guard let u = after.utf16.first else { return true }
        if TextUnits.isWhitespace(u) { return false }
        if let sc = Unicode.Scalar(u), CLOSERS.contains(Character(sc)) { return false }
        return true
    }

    /// A user rule for the top candidate goes first (unless shielded); duplicates removed.
    public static func withUserRule(_ cands: [String], rules: [String: String], shielded: (String) -> Bool) -> [String] {
        guard let top = cands.first else { return cands }
        let key = top.lowercased()
        if shielded(key) { return cands }
        guard let fix = rules[key], !fix.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, fix != top else { return cands }
        var seen = Set<String>()
        return ([fix] + cands).filter { seen.insert($0).inserted }
    }
}
