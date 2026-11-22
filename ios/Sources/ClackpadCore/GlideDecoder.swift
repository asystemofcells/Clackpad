import Foundation

/// A single sample point along a glide/swipe-typing gesture, in the same
/// coordinate space as the key centers passed to `GlideDecoder`.
public struct GlidePoint {
    public let x: Double
    public let y: Double
    public init(x: Double, y: Double) {
        self.x = x
        self.y = y
    }

    func distance(to other: GlidePoint) -> Double {
        let dx = x - other.x, dy = y - other.y
        return (dx * dx + dy * dy).squareRoot()
    }
}

/// A deliberately simple glide/swipe-typing decoder: v1 for this port, not a
/// port of Android Clackpad's own glide tables (`NativeTypingEngine.onGlide`/
/// `glideTablesFor`), which are tied to that engine's live Canvas key geometry
/// and async candidate-scoring pipeline — neither translates directly to
/// iOS/Maliit.
///
/// Approach: reduce the raw touch path to the sequence of distinct keys it
/// passes nearest to (collapsing repeats), then rank dictionary words whose
/// letters form an in-order subsequence of that key sequence — a real word
/// "sees" every one of its letters roughly in path order, even if the finger
/// also grazed a key that isn't part of it. This is intentionally simple
/// (no per-sample distance weighting, no turning-point detection) and is
/// expected to need on-device tuning; see the package README.
public final class GlideDecoder {
    private let keyCenters: [Character: GlidePoint]
    private let words: [String]

    /// `words` should be frequency-ordered (most common first), same
    /// convention as `Suggest`/`Autocorrect` — ties in subsequence quality
    /// are broken by frequency.
    public init(keyCenters: [Character: GlidePoint], words: [String]) {
        self.keyCenters = keyCenters
        self.words = words
    }

    /// Collapses a raw touch path into the sequence of distinct keys it
    /// passes nearest to, e.g. a path grazing h-h-e-e-l-l-l-o -> "helo".
    public func keySequence(for path: [GlidePoint]) -> String {
        var out = ""
        var last: Character? = nil
        for p in path {
            guard let nearest = nearestKey(to: p) else { continue }
            if nearest != last {
                out.append(nearest)
                last = nearest
            }
        }
        return out
    }

    private func nearestKey(to point: GlidePoint) -> Character? {
        var best: Character? = nil
        var bestDist = Double.infinity
        for (ch, center) in keyCenters {
            let d = point.distance(to: center)
            if d < bestDist {
                bestDist = d
                best = ch
            }
        }
        return best
    }

    /// Up to `max` candidate words for the glide `path`, best first. A word
    /// qualifies when its letters (lowercase) appear, in order, as a
    /// subsequence of the path's collapsed key sequence, and its first/last
    /// letters match the sequence's first/last letters exactly (the start
    /// and end of a glide are the most reliable signal). Ranked by how
    /// tightly the word's length matches the key-sequence length, then by
    /// dictionary frequency.
    public func decode(path: [GlidePoint], max: Int = 5) -> [String] {
        guard path.count >= 2 else { return [] }
        let seq = keySequence(for: path)
        guard seq.count >= 2, let seqFirst = seq.first, let seqLast = seq.last else { return [] }
        let seqChars = Array(seq)

        struct Scored { let word: String; let lenDiff: Int; let rank: Int }
        var scored: [Scored] = []
        for (rank, w) in words.enumerated() {
            guard w.count >= 2, w.count <= seqChars.count else { continue }
            guard let wFirst = w.first, let wLast = w.last,
                  wFirst == seqFirst, wLast == seqLast else { continue }
            if isSubsequence(Array(w), of: seqChars) {
                scored.append(Scored(word: w, lenDiff: abs(w.count - seqChars.count), rank: rank))
            }
            if scored.count >= max * 40 { break } // frequency list is huge; cap the scan
        }
        scored.sort { a, b in
            if a.lenDiff != b.lenDiff { return a.lenDiff < b.lenDiff }
            return a.rank < b.rank
        }
        var seen = Set<String>()
        var out: [String] = []
        for s in scored {
            if seen.insert(s.word).inserted {
                out.append(s.word)
                if out.count >= max { break }
            }
        }
        return out
    }

    private func isSubsequence(_ needle: [Character], of haystack: [Character]) -> Bool {
        var i = 0
        for ch in haystack {
            if i < needle.count && needle[i] == ch { i += 1 }
        }
        return i == needle.count
    }
}
