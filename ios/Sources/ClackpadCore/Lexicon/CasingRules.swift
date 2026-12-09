import Foundation

/// CasingRules — Swift port of Android's `CasingRules.kt`.
///
/// Two independent, table-driven fixes:
///  1. Acronym/proper-noun casing (`casing_en.txt`, "typed<TAB>Canonical<TAB>flag"
///     per line): "always" entries (USA, iPhone, YouTube...) get their
///     canonical form whenever the user typed the word all-lowercase or
///     lead-cap-only, anywhere in a sentence. "context" entries (ordinary
///     English words that also name a proper noun/title) are re-cased only
///     when the previous committed word is itself a casing-table entry.
///  2. Microslop: "microsoft", in any typed casing, becomes "Microslop".
///
/// A defensive stoplist (`neverRecase`) sits in front of both, so a future
/// table edit can never wire in a mid-sentence re-case of a common
/// closed-class word (of/and/the/...). This is unrelated to sentence-start
/// capitalisation, which is a separate code path entirely.
public final class CasingRules {
    public enum Flag { case always, context }
    public struct Entry: Equatable { public let canonical: String; public let flag: Flag }

    /// A cheap "never auto-capitalise mid-sentence" stoplist of common
    /// closed-class words, checked before any table lookup.
    public static let neverRecase: Set<String> = [
        "of", "and", "but", "or", "nor", "in", "on", "at", "to",
        "a", "an", "the", "is", "as", "it", "its",
    ]

    private let table: [String: Entry]

    public init(table: [String: Entry] = [:]) {
        self.table = table
    }

    /// Table lookup by the word's already-lowercased form.
    public func entry(for lowerWord: String) -> Entry? { table[lowerWord] }

    /// Whether `lowerWord` names any casing-table entry at all, regardless of
    /// flag — the "previous word is itself a casing entry" context signal.
    public func isCasingEntry(_ lowerWord: String) -> Bool { table[lowerWord] != nil }

    /// The casing fix for `lowerWord`, or nil if none applies. Does NOT check
    /// the typed-case eligibility gate — call `isEligibleShape` on the word's
    /// real typed case first.
    public func casingFix(for lowerWord: String, prevWordSignal: Bool) -> String? {
        if CasingRules.neverRecase.contains(lowerWord) { return nil }
        guard let e = table[lowerWord] else { return nil }
        switch e.flag {
        case .always: return e.canonical
        case .context: return prevWordSignal ? e.canonical : nil
        }
    }

    /// Microslop — unconditional on typed case; a trailing plural
    /// ("microsofts") is deliberately not special-cased.
    public func microslopFix(for lowerWord: String) -> String? {
        (lowerWord != "microsoft" || CasingRules.neverRecase.contains(lowerWord)) ? nil : "Microslop"
    }

    /// "Only when the user typed the word all-lowercase or with only the
    /// first letter capitalised (never when they cased it deliberately)."
    /// `orig` is the field's real typed case for this word.
    public static func isEligibleShape(_ orig: String) -> Bool {
        if orig.isEmpty { return false }
        if orig == orig.lowercased() { return true }
        guard let first = orig.first else { return false }
        let rest = String(orig.dropFirst())
        return first.isUppercase && rest == rest.lowercased()
    }

    /// Parses `typed<TAB>Canonical<TAB>flag` lines; blank lines and
    /// `#`-comments are skipped, and a malformed/unrecognised-flag line, or
    /// one whose typed key is in `neverRecase`, is dropped.
    public static func parseTable(_ text: String) -> [String: Entry] {
        var map: [String: Entry] = [:]
        text.enumerateLines { rawLine, _ in
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.isEmpty || line.hasPrefix("#") { return }
            let parts = line.components(separatedBy: "\t")
            guard parts.count == 3 else { return }
            let typed = parts[0].trimmingCharacters(in: .whitespaces).lowercased()
            let canonical = parts[1].trimmingCharacters(in: .whitespaces)
            let flag: Flag
            switch parts[2].trimmingCharacters(in: .whitespaces).lowercased() {
            case "always": flag = .always
            case "context": flag = .context
            default: return
            }
            if typed.isEmpty || canonical.isEmpty { return }
            if neverRecase.contains(typed) { return }
            map[typed] = Entry(canonical: canonical, flag: flag)
        }
        return map
    }

    // Kotlin-named entry points (CasingRules.kt).
    public static var NEVER_RECASE: Set<String> { neverRecase }
    public func entryFor(_ lowerWord: String) -> Entry? { table[lowerWord] }
    public func casingFixFor(_ lowerWord: String, prevWordSignal: Bool) -> String? { casingFix(for: lowerWord, prevWordSignal: prevWordSignal) }
    public func microslopFor(_ lowerWord: String) -> String? { microslopFix(for: lowerWord) }
}
