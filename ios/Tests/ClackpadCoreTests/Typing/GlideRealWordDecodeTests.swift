import XCTest
@testable import ClackpadCore

/// Adapted from GlideRealWordDecodeTest.kt: the Kotlin test measures the Android view's key
/// rects; here the board is a plain staggered QWERTY grid (key pitch 100, row offsets 0 / 0.5 /
/// 1.5 keys, row pitch 140), and the dictionary is the real `dict_full_en.txt`.
final class GlideRealWordDecodeTests: XCTestCase {
    nonisolated(unsafe) static var dec: GlideDecoder?
    static let centers: [(Character, GlidePoint)] = {
        var c: [(Character, GlidePoint)] = []
        for (r, (row, off)) in [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)].enumerated() {
            for (i, ch) in row.enumerated() { c.append((ch, GlidePoint((Double(i) + off) * 100 + 50, Double(r) * 140 + 70))) }
        }
        return c
    }()
    static let words = ["the", "and", "you", "have", "that", "this", "with", "hello", "please", "thanks",
                        "people", "because", "something", "tomorrow", "water", "keyboard", "coffee", "screenshots", "morning", "question"]

    private func decoder() -> GlideDecoder {
        if let d = Self.dec { return d }
        let dict = NativeSuggest.forResources(Resources.forTests()).words()
        XCTAssertGreaterThan(dict.count, 100_000)
        let d = GlideDecoder(centers: Self.centers)
        d.keyWidth = 100
        d.activeWords = dict
        d.baseWords = dict
        d.wordIndex = GlideGeometry.buildEndFirstLastIndex(dict)
        d.wordRank = GlideGeometry.buildWordRank(dict)
        Self.dec = d
        return d
    }
    private func visited(_ w: String) -> [String] {
        var out: [String] = []
        for c in w { let s = String(c); if out.last != s { out.append(s) } }
        return out
    }
    private func sampled(_ w: String, _ per: Int, _ wobble: Double) -> [GlidePoint] {
        let m = Dictionary(uniqueKeysWithValues: Self.centers)
        let letters = w.map { m[$0]! }
        var pts: [GlidePoint] = []
        var t = 0.0
        for i in 0..<(letters.count - 1) {
            let a = letters[i], c = letters[i + 1]
            let dx = c.x - a.x, dy = c.y - a.y
            let len = (dx * dx + dy * dy).squareRoot()
            let nx = len > 0 ? -dy / len : 0, ny = len > 0 ? dx / len : 0
            for s in 0..<per {
                let f = Double(s) / Double(per)
                let wv = wobble == 0 ? 0 : sin(t * 1.7) * wobble * 100
                pts.append(GlidePoint(a.x + dx * f + nx * wv, a.y + dy * f + ny * wv))
                t += 1
            }
        }
        pts.append(letters.last!)
        return pts
    }
    private func assertDecodes(_ per: Int, _ wobble: Double) {
        let d = decoder()
        var misses: [String] = []
        for w in Self.words {
            let c = d.decode(visited(w), sampled(w, per, wobble))
            if c.first != w { misses.append("\(w) -> \(c)") }
        }
        XCTAssertTrue(misses.isEmpty, "\(misses)")
    }

    func testEveryTableWordDecodesOnACleanStroke() { assertDecodes(12, 0) }
    func testEveryTableWordDecodesOnANoisyStroke() { assertDecodes(12, 0.25) }
}
