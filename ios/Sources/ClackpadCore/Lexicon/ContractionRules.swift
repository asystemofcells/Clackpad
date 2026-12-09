import Foundation

/// High-confidence, exact-match contraction corrections ("cant" -> "can't",
/// etc), ported from Android's `ContractionRules` object. Kept separate from
/// `Autocorrect.typo` because that map is a byte-for-byte port of the
/// original `keyboard.html` TYPO table; these entries have no JS counterpart.
///
/// Deliberately skipped (would clobber a common non-contracted word): its/it's,
/// your/you're, were/we're, whos/whose, id/I'd — see the Android source's own
/// note for the reasoning behind each.
public enum ContractionRules {
    public static let map: [String: String] = [
        "cant": "can’t", "dont": "don’t", "wont": "won’t",
        "im": "I’m", "ive": "I’ve",
        "youre": "you’re", "theyre": "they’re",
        "isnt": "isn’t", "arent": "aren’t",
        "wasnt": "wasn’t", "werent": "weren’t",
        "hasnt": "hasn’t", "havent": "haven’t", "hadnt": "hadn’t",
        "couldnt": "couldn’t", "wouldnt": "wouldn’t", "shouldnt": "shouldn’t",
        "lets": "let’s", "thats": "that’s", "whats": "what’s",
        "hes": "he’s", "shes": "she’s", "wheres": "where’s",
        "howve": "how’ve",
    ]

    /// Exact-match lookup only — no fuzzy/edit-distance scoring, by design.
    /// `lowerWord` must already be lowercased.
    public static func fix(for lowerWord: String) -> String? { map[lowerWord] }
    /// Kotlin name (`ContractionRules.fixFor`).
    public static func fixFor(_ lowerWord: String) -> String? { map[lowerWord] }
    public static var MAP: [String: String] { map }
}
