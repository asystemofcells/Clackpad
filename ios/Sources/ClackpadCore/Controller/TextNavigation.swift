import Foundation

/// Caret maths on the text the host exposes around the caret. iOS keyboards can only move
/// the caret (`adjustTextPosition`), insert and delete backward, so every Android
/// InputConnection navigation (DPAD key events, setSelection, deleteSurroundingText) is
/// re-expressed here as a character offset or delete count computed from
/// `documentContextBeforeInput` / `documentContextAfterInput`. Ports the helpers of
/// HorizKeebService.kt (hostDeleteWord, lineBounds, paragraphBounds, hostSelectWord,
/// hostMoveCursorVert, hostWordJump). All counts are Swift Characters.
public enum TextNavigation {
    /// HorizKeebService.isWordChar.
    public static func isWordChar(_ c: Character) -> Bool { c.isLetter || c.isNumber || c == "_" || c == "'" }

    /// Characters a backward word-delete removes (whitespace then a word; else one char).
    public static func deleteWordBackwardCount(before: String) -> Int {
        let a = Array(before)
        var i = a.count
        while i > 0 && a[i - 1].isWhitespace { i -= 1 }
        while i > 0 && isWordChar(a[i - 1]) { i -= 1 }
        let n = a.count - i
        return n > 0 ? n : (a.isEmpty ? 0 : 1)
    }

    /// Characters a forward word-delete removes.
    public static func deleteWordForwardCount(after: String) -> Int {
        let a = Array(after)
        var i = 0
        while i < a.count && a[i].isWhitespace { i += 1 }
        while i < a.count && isWordChar(a[i]) { i += 1 }
        return i > 0 ? i : (a.isEmpty ? 0 : 1)
    }

    /// Caret offset of a word jump (Ctrl+arrow): skip whitespace/punctuation then the word.
    public static func wordJumpOffset(before: String, after: String, direction: Int) -> Int {
        if direction < 0 {
            let a = Array(before); var i = a.count
            while i > 0 && !isWordChar(a[i - 1]) { i -= 1 }
            while i > 0 && isWordChar(a[i - 1]) { i -= 1 }
            return -(a.count - i)
        } else {
            let a = Array(after); var i = 0
            while i < a.count && !isWordChar(a[i]) { i += 1 }
            while i < a.count && isWordChar(a[i]) { i += 1 }
            return i
        }
    }

    /// The word around the caret: (chars before the caret, chars after) (hostSelectWord).
    public static func wordAround(before: String, after: String) -> (left: Int, right: Int) {
        let b = Array(before), a = Array(after)
        var l = b.count
        while l > 0 && isWordChar(b[l - 1]) { l -= 1 }
        var r = 0
        while r < a.count && isWordChar(a[r]) { r += 1 }
        return (b.count - l, r)
    }

    /// Distance to the start / end of the current line (lineBounds).
    public static func lineBounds(before: String, after: String) -> (toStart: Int, toEnd: Int) {
        let b = Array(before), a = Array(after)
        let toStart = b.lastIndex(of: "\n").map { b.count - $0 - 1 } ?? b.count
        let toEnd = a.firstIndex(of: "\n") ?? a.count
        return (toStart, toEnd)
    }

    /// Distance to the start / end of the paragraph (paragraphBounds: blank-line separated).
    public static func paragraphBounds(before: String, after: String) -> (toStart: Int, toEnd: Int) {
        let toStart: Int
        if let r = before.range(of: "\n\n", options: .backwards) { toStart = before[r.upperBound...].count } else { toStart = before.count }
        let toEnd: Int
        if let r = after.range(of: "\n\n") { toEnd = after[..<r.lowerBound].count } else { toEnd = after.count }
        return (toStart, toEnd)
    }

    /// Caret offset that moves `lines` lines down (positive) or up (negative), keeping the
    /// column (DPAD_UP / DPAD_DOWN). Stops at the edges of the visible context.
    public static func verticalOffset(before: String, after: String, lines: Int) -> Int {
        guard lines != 0 else { return 0 }
        let b = Array(before), a = Array(after)
        let col = b.lastIndex(of: "\n").map { b.count - $0 - 1 } ?? b.count
        if lines > 0 {
            var pos = 0
            for _ in 0..<lines {
                guard let nl = a[pos...].firstIndex(of: "\n") else { return a.count }  // last line: go to end
                let lineStart = nl + 1
                let lineEnd = a[lineStart...].firstIndex(of: "\n") ?? a.count
                pos = min(lineStart + col, lineEnd)
            }
            return pos
        } else {
            // walk back over `-lines` line starts
            var cur = b.count                 // caret index in `b`
            for _ in 0..<(-lines) {
                let lineStart = b[..<cur].lastIndex(of: "\n").map { $0 + 1 } ?? 0
                guard lineStart > 0 else { return -b.count }  // first line: go to start
                let prevEnd = lineStart - 1
                let prevStart = b[..<prevEnd].lastIndex(of: "\n").map { $0 + 1 } ?? 0
                cur = min(prevStart + col, prevEnd)
            }
            return cur - b.count
        }
    }

    /// Converts a caret offset in Characters to UTF-16 units using the visible context, for
    /// hosts whose `adjustTextPosition` counts UTF-16 units (UNVERIFIED on device: Apple
    /// documents "characters"; several hosts behave as UTF-16). Falls back to the count.
    public static func utf16Offset(characters n: Int, before: String, after: String) -> Int {
        if n < 0 {
            let chars = Array(before)
            let k = min(-n, chars.count)
            let u = String(chars[(chars.count - k)...]).utf16.count
            return -(u + (-n - k))
        } else if n > 0 {
            let chars = Array(after)
            let k = min(n, chars.count)
            let u = String(chars[..<k]).utf16.count
            return u + (n - k)
        }
        return 0
    }
}
