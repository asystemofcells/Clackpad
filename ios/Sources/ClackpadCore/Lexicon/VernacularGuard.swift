import Foundation

/// Keeps learned vernacular out of AI rewrites and drives the deterministic proofreader
/// (`VernacularGuard.kt`): a word-level LCS diff of input vs output where every hunk that
/// deletes a learned word (or a learned two-word phrase) is reverted to the input's words.
public enum VernacularGuard {
    public enum DiffOpType: Equatable { case SAME, DEL, INS }

    public struct DiffOp: Equatable {
        public let type: DiffOpType
        public let a: String?
        public let b: String?
        public init(_ type: DiffOpType, a: String? = nil, b: String? = nil) { self.type = type; self.a = a; self.b = b }
    }

    public static func diffWords(_ a: [String], _ b: [String]) -> [DiffOp] {
        let n = a.count, m = b.count
        var dp = [[Int]](repeating: [Int](repeating: 0, count: m + 1), count: n + 1)
        if n > 0 && m > 0 {
            for i in stride(from: n - 1, through: 0, by: -1) {
                for j in stride(from: m - 1, through: 0, by: -1) {
                    dp[i][j] = a[i] == b[j] ? dp[i + 1][j + 1] + 1 : max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        var ops: [DiffOp] = []
        var i = 0, j = 0
        while i < n && j < m {
            if a[i] == b[j] { ops.append(DiffOp(.SAME, a: a[i], b: b[j])); i += 1; j += 1 }
            else if dp[i + 1][j] >= dp[i][j + 1] { ops.append(DiffOp(.DEL, a: a[i])); i += 1 }
            else { ops.append(DiffOp(.INS, b: b[j])); j += 1 }
        }
        while i < n { ops.append(DiffOp(.DEL, a: a[i])); i += 1 }
        while j < m { ops.append(DiffOp(.INS, b: b[j])); j += 1 }
        return ops
    }

    public struct TokenizedWs: Equatable {
        public let words: [String]
        public let gaps: [String]
    }

    /// Java `\s`: [ \t\n\x0B\f\r].
    static func jsp(_ c: UInt16) -> Bool { c == 0x20 || (c >= 0x09 && c <= 0x0D) }

    /// `(\s*)(\S+)` repeated: words and the whitespace before each, plus the trailing gap.
    public static func tokenizeWs(_ s: String) -> TokenizedWs {
        let u = Array(s.utf16)
        var words: [String] = [], gaps: [String] = []
        var i = 0, lastEnd = 0
        while i < u.count {
            let gs = i
            while i < u.count && jsp(u[i]) { i += 1 }
            if i >= u.count { break }
            let ws = i
            while i < u.count && !jsp(u[i]) { i += 1 }
            gaps.append(String(decoding: u[gs..<ws], as: UTF16.self))
            words.append(String(decoding: u[ws..<i], as: UTF16.self))
            lastEnd = i
        }
        gaps.append(String(decoding: u[lastEnd...], as: UTF16.self))
        return TokenizedWs(words: words, gaps: gaps)
    }

    public static func aiVernacularGuard(_ input: String, _ output: String, isVern: (String) -> Bool) -> String {
        if input.isEmpty || output.isEmpty || input == output { return output }
        let aTok = tokenizeWs(input), bTok = tokenizeWs(output)
        let a = aTok.words, b = bTok.words
        if a.isEmpty || b.isEmpty { return output }
        let ops = diffWords(a, b)
        var outTokens: [(fromInput: Bool, idx: Int)] = []
        var aPos = 0, bPos = 0, hunkStart = -1
        var hunkDel: [String] = [], hunkDelIdx: [Int] = [], hunkIns: [String] = [], hunkInsIdx: [Int] = []
        func wordAt(_ list: [String], _ idx: Int) -> String { (idx >= 0 && idx < list.count) ? list[idx] : "" }
        func flush() {
            if hunkDel.isEmpty && hunkIns.isEmpty { return }
            var revert = false
            if !hunkDel.isEmpty {
                let prevWord = wordAt(a, hunkStart - 1)
                let nextWord = wordAt(a, hunkStart + hunkDel.count)
                var k = 0
                while k < hunkDel.count && !revert {
                    let w = hunkDel[k]
                    revert = isVern(w) ||
                        (k == 0 && !prevWord.isEmpty && isVern("\(prevWord) \(w)")) ||
                        (k == hunkDel.count - 1 && !nextWord.isEmpty && isVern("\(w) \(nextWord)")) ||
                        (k < hunkDel.count - 1 && isVern("\(w) \(hunkDel[k + 1])"))
                    k += 1
                }
            }
            if revert { for i in hunkDelIdx { outTokens.append((true, i)) } } else { for i in hunkInsIdx { outTokens.append((false, i)) } }
            hunkDel.removeAll(); hunkIns.removeAll(); hunkDelIdx.removeAll(); hunkInsIdx.removeAll(); hunkStart = -1
        }
        for op in ops {
            switch op.type {
            case .SAME: flush(); outTokens.append((false, bPos)); aPos += 1; bPos += 1
            case .DEL:
                if hunkStart < 0 { hunkStart = aPos }
                hunkDel.append(op.a!); hunkDelIdx.append(aPos); aPos += 1
            case .INS:
                if hunkStart < 0 { hunkStart = aPos }
                hunkIns.append(op.b!); hunkInsIdx.append(bPos); bPos += 1
            }
        }
        flush()
        guard let last = outTokens.last else { return output }
        var sb = ""
        for t in outTokens {
            let tok = t.fromInput ? aTok : bTok
            sb += tok.gaps[t.idx] + tok.words[t.idx]
        }
        sb += (last.fromInput ? aTok : bTok).gaps[last.idx + 1]
        return sb
    }

    private static let REPEATED_WORD_RE = try! NSRegularExpression(pattern: "\\b([A-Za-z0-9_]+)([ \\t]+)\\1\\b", options: [.caseInsensitive])
    private static let MULTI_SPACE_RE = try! NSRegularExpression(pattern: "[ \\t]{2,}")
    private static let SPACE_BEFORE_PUNCT_RE = try! NSRegularExpression(pattern: "[ \\t]+([,.;:!?])")
    private static let SENTENCE_START_RE = try! NSRegularExpression(pattern: "(^[ \\t\\n\\x0B\\f\\r]*|[.!?][ \\t\\n\\x0B\\f\\r]+)([a-z])")

    /// Regex replace with a per-match transform (Kotlin `Regex.replace(input) { m -> }`).
    static func replace(_ re: NSRegularExpression, _ s: String, _ f: (NSTextCheckingResult, NSString) -> String) -> String {
        let ns = s as NSString
        var out = ""
        var last = 0
        for m in re.matches(in: s, range: NSRange(location: 0, length: ns.length)) {
            out += ns.substring(with: NSRange(location: last, length: m.range.location - last))
            out += f(m, ns)
            last = m.range.location + m.range.length
        }
        out += ns.substring(from: last)
        return out
    }

    static func group(_ m: NSTextCheckingResult, _ ns: NSString, _ i: Int) -> String {
        let r = m.range(at: i)
        return r.location == NSNotFound ? "" : ns.substring(with: r)
    }

    public static func deterministicProofread(_ text: String, isAttestedPair: (String) -> Bool,
                                              codeMode: Bool = false, capitalise: Bool = true) -> String {
        if text.isEmpty { return text }
        var out = replace(MULTI_SPACE_RE, text) { _, _ in " " }
        var prev: String
        repeat {
            prev = out
            out = replace(REPEATED_WORD_RE, out) { m, ns in
                let word = group(m, ns, 1)
                return isAttestedPair(word) ? ns.substring(with: m.range) : word
            }
        } while out != prev
        out = replace(SPACE_BEFORE_PUNCT_RE, out) { m, ns in group(m, ns, 1) }
        if !codeMode && capitalise {
            out = replace(SENTENCE_START_RE, out) { m, ns in group(m, ns, 1) + group(m, ns, 2).uppercased() }
        }
        return out
    }

    public static let PROBE_TAIL = 60

    public static func proofreadWouldChange(_ recent: String, atFieldStart: Bool, isAttestedPair: (String) -> Bool,
                                            codeMode: Bool = false, capitalise: Bool = true) -> Bool {
        if recent.utf16.allSatisfy({ TextUnits.isWhitespace($0) }) { return false }
        var u = Array(recent.utf16)
        var fromStart = atFieldStart
        if u.count > PROBE_TAIL {
            u = Array(u[(u.count - PROBE_TAIL)...])
            fromStart = false
        }
        var text = String(decoding: u, as: UTF16.self)
        if !fromStart {
            guard let cut = u.firstIndex(where: { TextUnits.isWhitespace($0) }) else { return false }
            text = "A" + String(decoding: u[cut...], as: UTF16.self)
        }
        return deterministicProofread(text, isAttestedPair: isAttestedPair, codeMode: codeMode, capitalise: capitalise) != text
    }
}
