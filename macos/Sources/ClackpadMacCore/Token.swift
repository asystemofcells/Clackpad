import Foundation

/// The run of non-space characters before the caret, split into opening punctuation, a word and
/// closing punctuation. Only a plain word is ever corrected: anything with a dot, slash, digit,
/// underscore, @ or hyphen inside (addresses, file names, code, numbers) has no `word`.
public struct Token: Equatable {
    public var raw = ""
    public var opening = ""
    public var word = ""
    public var closing = ""

    static let openers = Set("\"'“‘([{*_¿¡")
    static let closers = Set(".,;:!?…)]}\"'”’*_")

    static func isWordCharacter(_ c: Character) -> Bool { c.isLetter || c == "'" || c == "’" }

    public static func last(in text: String) -> Token {
        var t = Token()
        t.raw = String(text.reversed().prefix { !$0.isWhitespace }.reversed())
        if t.raw.isEmpty { return t }
        let body = t.raw.drop { openers.contains($0) }
        t.opening = String(t.raw.prefix(t.raw.count - body.count))
        let closing = String(body.reversed().prefix { closers.contains($0) }.reversed())
        let word = String(body.dropLast(closing.count))
        guard !word.isEmpty, word.allSatisfy(isWordCharacter) else { return Token(raw: t.raw) }
        t.word = word
        t.closing = closing
        return t
    }

    /// Letters typed in MiXed case on purpose (iPhone, camelCase) stay as they are.
    public static func isMixedCase(_ w: String) -> Bool {
        let letters = w.filter(\.isLetter)
        guard letters.dropFirst().contains(where: \.isUppercase) else { return false }
        return letters != letters.uppercased()
    }

    /// Typographic quotes and dashes an app may have swapped in, back to the keys that were pressed.
    public static func plain(_ s: String) -> String {
        String(s.map { c -> Character in
            switch c {
            case "’", "‘": return "'"
            case "“", "”": return "\""
            case "–", "—": return "-"
            default: return c
            }
        })
    }
}

/// Whether the text before a word means the word begins a sentence.
public enum SentenceStart {
    static let abbreviations: Set<String> = [
        "etc.", "vs.", "mr.", "mrs.", "ms.", "dr.", "prof.", "st.", "no.", "approx.", "inc.", "ltd.", "co.", "dept.", "fig.", "vol.", "min.", "max.",
    ]

    /// `atFieldStart`: what to answer for an empty field.
    public static func isStart(before: String, atFieldStart: Bool) -> Bool {
        let trimmed = before.reversed().drop { $0 == " " || $0 == "\t" || $0 == "\u{A0}" }
        guard let last = trimmed.first else { return atFieldStart }
        if last.isNewline { return true }
        if trimmed.count == before.count { return false }
        let previous = Token.last(in: String(trimmed.reversed())).raw
        let bare = String(previous.reversed().drop { "\"'”’)]".contains($0) }.reversed())
        guard let end = bare.last, ".!?".contains(end) else { return false }
        if abbreviations.contains(bare.lowercased()) || bare.hasSuffix("..") { return false }
        // "e.g." and "3." are not the end of a sentence.
        let inner = bare.dropLast()
        if end == ".", inner.contains(".") || inner.isEmpty || inner.allSatisfy(\.isNumber) { return false }
        return true
    }
}
