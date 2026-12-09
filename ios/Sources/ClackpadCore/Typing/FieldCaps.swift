import Foundation

/// What capitalisation the field asked for, and the board's autocap decisions (`FieldCaps.kt`).
/// The request keeps Android's `InputType` bit values so the logic and tests port 1:1.
public enum FieldCaps {
    public static let CAP_CHARACTERS = 0x1000
    public static let CAP_WORDS = 0x2000
    public static let CAP_SENTENCES = 0x4000
    public static let MASK = CAP_CHARACTERS | CAP_WORDS | CAP_SENTENCES
    public static let DEFAULT = CAP_SENTENCES

    /// iOS twin of `requestFor(inputType)`: nothing for addresses, passwords and numeric
    /// fields, else the field's `autocapitalizationType`.
    public static func request(for f: FieldInfo) -> Int {
        if f.isRawText || f.isPrivate || f.wantsNumeric { return 0 }
        switch f.caps {
        case .none: return 0
        case .sentences: return CAP_SENTENCES
        case .words: return CAP_WORDS
        case .characters: return CAP_CHARACTERS
        }
    }

    public static func wants(_ autocap: Bool, _ request: Int, _ tail: String) -> Bool {
        if !autocap { return false }
        if request & CAP_CHARACTERS != 0 { return true }
        if request & CAP_WORDS != 0 {
            guard let l = tail.utf16.last else { return true }
            if TextUnits.isWhitespace(l) { return true }
        }
        if request & CAP_SENTENCES != 0 && WordPrefixRules.sentenceStartArmed(tail) { return true }
        return false
    }

    public static func rearmsMidWord(_ request: Int) -> Bool { request & CAP_CHARACTERS != 0 }
    public static func fixesLoneI(_ autocap: Bool, _ request: Int) -> Bool { autocap && request != 0 }
    public static func capitalisesEveryLetter(_ autocap: Bool, _ request: Int) -> Bool { autocap && request & CAP_CHARACTERS != 0 }

    public static func glideCase(_ word: String, _ cap: Bool, _ allCaps: Bool) -> String {
        if allCaps { return word.uppercased() }
        if cap { return TypingText.capFirst(word) }
        return word
    }
}

/// The board's word bookkeeping rules (`WordPrefixRules`, NativeKeyboardView.kt).
public enum WordPrefixRules {
    public static func append(_ prefix: String, _ ch: String) -> String { prefix + ch.lowercased() }
    public static func isWordChar(_ c: UInt16) -> Bool { TextUnits.isLetter(c) || c == 0x27 || c == 0x2019 }

    public static func leftWordOf(_ before: String) -> String {
        let u = Array(before.utf16)
        var i = u.count
        while i > 0 && isWordChar(u[i - 1]) { i -= 1 }
        var s = i
        while s < u.count && (u[s] == 0x27 || u[s] == 0x2019) { s += 1 }
        return String(decoding: u[s...], as: UTF16.self)
    }

    public static func rightWordOf(_ after: String) -> String {
        let u = Array(after.utf16)
        var j = 0
        while j < u.count && isWordChar(u[j]) { j += 1 }
        var e = j
        while e > 0 && (u[e - 1] == 0x27 || u[e - 1] == 0x2019) { e -= 1 }
        return String(decoding: u[..<e], as: UTF16.self)
    }

    /// Empty tail, a newline, or `[.!?]["')\]]?\s+\z`.
    public static func sentenceStartArmed(_ tail: String) -> Bool {
        let u = Array(tail.utf16)
        if u.isEmpty { return true }
        if u[u.count - 1] == 0x0A { return true }
        var i = u.count
        while i > 0 && VernacularGuard.jsp(u[i - 1]) { i -= 1 }
        if i == u.count || i == 0 { return false }
        if TextUnits.isTerminal(u[i - 1]) { return true }
        if [0x22, 0x27, 0x29, 0x5D].contains(u[i - 1]) && i >= 2 && TextUnits.isTerminal(u[i - 2]) { return true }
        return false
    }
}

/// String helpers matching Kotlin's per-`Char` operations.
enum TypingText {
    /// Kotlin `replaceFirstChar { it.uppercase() }`.
    static func capFirst(_ s: String) -> String {
        guard let f = s.first else { return s }
        return String(f).uppercased() + s.dropFirst()
    }
    static func isAllUpper(_ s: String) -> Bool { s == s.uppercased() }
    static func firstIsUpper(_ s: String) -> Bool { s.first?.isUppercase ?? false }
    /// Kotlin `takeLast(n)` in Characters.
    static func takeLast(_ s: String, _ n: Int) -> String { n <= 0 ? "" : String(s.suffix(n)) }
    static func dropLast(_ s: String, _ n: Int) -> String { n <= 0 ? s : String(s.dropLast(n)) }
    static func eqIgnoreCase(_ a: String, _ b: String) -> Bool {
        a.count == b.count && (a == b || a.lowercased() == b.lowercased() || a.uppercased() == b.uppercased())
    }
    static func isBlank(_ s: String) -> Bool { s.utf16.allSatisfy { TextUnits.isWhitespace($0) } }
    static func trimEnd(_ s: String) -> String {
        var u = Array(s.utf16)
        while let l = u.last, TextUnits.isWhitespace(l) { u.removeLast() }
        return String(decoding: u, as: UTF16.self)
    }
}

/// Bracket and quote auto-pairing (`AutoPair.kt`).
public enum AutoPair {
    public static let PAIRS: [Character: Character] = ["(": ")", "[": "]", "{": "}"]
    public static let CLOSERS: Set<Character> = [")", "]", "}"]
    public static let QUOTES: [Character: Character] = ["\"": "\""]

    public struct AutoPairResult: Equatable {
        public let consumed: Bool
        public let commitText: String?
        public let moveCursorBy: Int?
        public init(consumed: Bool, commitText: String? = nil, moveCursorBy: Int? = nil) {
            self.consumed = consumed; self.commitText = commitText; self.moveCursorBy = moveCursorBy
        }
        public static let NOT_CONSUMED = AutoPairResult(consumed: false)
    }

    /// `[\s(\[{"]`
    static func openingContext(_ c: Character) -> Bool { c == "(" || c == "[" || c == "{" || c == "\"" || isJavaSpace(c) }
    /// `[\s)\]}>,.;:!?'"]`
    static func sensibleNext(_ c: Character) -> Bool { isJavaSpace(c) || ")]}>,.;:!?'\"".contains(c) }
    static func isJavaSpace(_ c: Character) -> Bool { c.utf16.count == 1 && VernacularGuard.jsp(c.utf16.first!) }

    public static func autoPairHandle(_ ch: Character, _ autoPairEnabled: Bool, _ textBeforeCursor: String, _ textAfterCursor: String) -> AutoPairResult {
        if !autoPairEnabled { return .NOT_CONSUMED }
        let afterFirst = textAfterCursor.first
        if CLOSERS.contains(ch) {
            return afterFirst == ch ? AutoPairResult(consumed: true, moveCursorBy: 1) : .NOT_CONSUMED
        }
        if QUOTES[ch] != nil {
            if afterFirst == ch { return AutoPairResult(consumed: true, moveCursorBy: 1) }
            let before = textBeforeCursor.last
            let opening = before == nil || openingContext(before!)
            if !opening { return .NOT_CONSUMED }
            return AutoPairResult(consumed: true, commitText: "\(ch)\(ch)", moveCursorBy: -1)
        }
        guard let close = PAIRS[ch] else { return .NOT_CONSUMED }
        if let a = afterFirst, !sensibleNext(a) { return .NOT_CONSUMED }
        return AutoPairResult(consumed: true, commitText: "\(ch)\(close)", moveCursorBy: -1)
    }

    public static func shouldBackspaceRemoveEmptyPair(_ autoPairEnabled: Bool, _ textBeforeCursor: String, _ textAfterCursor: String) -> Bool {
        if !autoPairEnabled { return false }
        guard let justBefore = textBeforeCursor.last else { return false }
        let pairedClose: Character? = PAIRS[justBefore] ?? (QUOTES[justBefore] != nil ? justBefore : nil)
        return pairedClose != nil && textAfterCursor.first == pairedClose
    }
}

/// Code-mode quick symbols and long-press keywords (`CodeMode.kt`).
public enum CodeMode {
    public static let CODE_SYMS = ["{", "}", "[", "]", "(", ")", ";", ":", "/", "\\", "`", "=", "<", ">", "&", "|", "!", "_", "\"", "'"]
    public static let CODE_VARS_ORDER = ["f", "t", "n", "u", "c", "l", "r", "i", "e"]
    public static let CODE_VARS: [String: String] = [
        "f": "false", "t": "true", "n": "null", "u": "undefined", "c": "const", "l": "let", "r": "return", "i": "import", "e": "export",
    ]
    public static func quickSymbols() -> [String] { CODE_SYMS }
    public static func longPressVariant(_ keyLetter: String) -> String? { CODE_VARS[keyLetter.lowercased()] }
}

/// `+ - * / ( )` arithmetic for the inline calculator (`SafeMathEval`, NativeTypingEngine.kt).
public enum SafeMathEval {
    public static func eval(_ expr: String) -> Double? {
        let p = Parser(Array(expr.utf16))
        guard let v = try? p.parseExpr() else { return nil }
        p.skipWs()
        return p.pos == p.s.count ? v : nil
    }

    struct Bad: Error {}

    final class Parser {
        let s: [UInt16]
        var pos = 0
        init(_ s: [UInt16]) { self.s = s }
        func skipWs() { while pos < s.count && TextUnits.isWhitespace(s[pos]) { pos += 1 } }
        func peek() -> UInt16? { skipWs(); return pos < s.count ? s[pos] : nil }
        func parseExpr() throws -> Double {
            var v = try parseTerm()
            while true {
                switch peek() {
                case 0x2B: pos += 1; v += try parseTerm()
                case 0x2D: pos += 1; v -= try parseTerm()
                default: return v
                }
            }
        }
        func parseTerm() throws -> Double {
            var v = try parseUnary()
            while true {
                switch peek() {
                case 0x2A: pos += 1; v *= try parseUnary()
                case 0x2F: pos += 1; v /= try parseUnary()
                default: return v
                }
            }
        }
        func parseUnary() throws -> Double {
            switch peek() {
            case 0x2D: pos += 1; return -(try parseUnary())
            case 0x2B: pos += 1; return try parseUnary()
            default: return try parseAtom()
            }
        }
        func parseAtom() throws -> Double {
            if peek() == 0x28 {
                pos += 1
                let v = try parseExpr()
                skipWs()
                if peek() != 0x29 { throw Bad() }
                pos += 1
                return v
            }
            let start = pos
            while pos < s.count && (TextUnits.isDigit(s[pos]) || s[pos] == 0x2E) { pos += 1 }
            if pos <= start { throw Bad() }
            guard let d = JavaDouble.parse(String(decoding: s[start..<pos], as: UTF16.self)) else { throw Bad() }
            return d
        }
    }
}

/// Java `Double.parseDouble` / `toString` for the plain decimals the calculator sees.
enum JavaDouble {
    /// Digits with at most one dot (".5", "5." allowed, "." not); nil otherwise.
    static func parse(_ s: String) -> Double? {
        let u = Array(s.utf8)
        var dots = 0, digits = 0
        var i = 0
        if i < u.count && (u[i] == 0x2B || u[i] == 0x2D) { i += 1 }
        while i < u.count {
            if u[i] == 0x2E { dots += 1 } else if u[i] >= 0x30 && u[i] <= 0x39 { digits += 1 } else { return nil }
            i += 1
        }
        if dots > 1 || digits == 0 { return nil }
        return Double(s.hasPrefix(".") ? "0" + s : (s.hasSuffix(".") ? s + "0" : s))
    }

    /// Java `Double.toString(d)`: shortest repr; scientific outside [1e-3, 1e7).
    static func toString(_ d: Double) -> String {
        if d.isNaN { return "NaN" }
        if d.isInfinite { return d < 0 ? "-Infinity" : "Infinity" }
        if d == 0 { return d.sign == .minus ? "-0.0" : "0.0" }
        let a = abs(d)
        if a >= 1e-3 && a < 1e7 {
            var s = "\(d)"   // Swift's shortest repr, plain notation in this range
            if s.contains("e") { s = String(format: "%f", d) }
            if !s.contains(".") { s += ".0" }
            return s
        }
        // scientific: shortest digits, Java style "1.0E7", "1.234E-5"
        let sw = "\(d)"   // e.g. "1e+07", "1.234e-05"
        let parts = sw.lowercased().split(separator: "e")
        var mant = String(parts[0])
        var exp = parts.count > 1 ? Int(parts[1]) ?? 0 : 0
        if parts.count == 1 {
            // Swift printed plain digits (large integer); normalise
            let neg = mant.hasPrefix("-")
            var digits = mant.replacingOccurrences(of: "-", with: "")
            var intPart = digits
            var frac = ""
            if let dot = digits.firstIndex(of: ".") { intPart = String(digits[..<dot]); frac = String(digits[digits.index(after: dot)...]) }
            exp = intPart.count - 1
            digits = intPart + frac
            while digits.count > 1 && digits.hasSuffix("0") { digits.removeLast() }
            mant = (neg ? "-" : "") + String(digits.prefix(1)) + "." + (digits.count > 1 ? String(digits.dropFirst()) : "0")
        } else if !mant.contains(".") {
            mant += ".0"
        }
        return "\(mant)E\(exp)"
    }
}

/// Engine-wide constants shared with Settings / LangGuess (`NativeTypingEngine.Companion`).
public enum TypingConstants {
    public static let LANG2_CODES = ["hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro"]
    public static let LANG_NAMES: [String: String] = [
        "hi": "Hindi", "es": "Español", "fr": "Français", "de": "Deutsch",
        "it": "Italiano", "pt": "Português",
        "nl": "Nederlands", "pl": "Polski", "tr": "Türkçe",
        "id": "Bahasa Indonesia", "ro": "Română",
    ]
}
