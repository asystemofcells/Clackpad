import Foundation

/// Apostrophe restoration with context (`ContractionPolicy.kt`, round 19). Fixes use U+2019.
public enum ContractionPolicy {
    private static let A = "\u{2019}"

    private static let ALWAYS_PAIRS: [(String, String)] = [
        ("dont", "don\(A)t"), ("doesnt", "doesn\(A)t"), ("didnt", "didn\(A)t"),
        ("isnt", "isn\(A)t"), ("wasnt", "wasn\(A)t"), ("arent", "aren\(A)t"), ("werent", "weren\(A)t"),
        ("hasnt", "hasn\(A)t"), ("havent", "haven\(A)t"), ("hadnt", "hadn\(A)t"),
        ("couldnt", "couldn\(A)t"), ("wouldnt", "wouldn\(A)t"), ("shouldnt", "shouldn\(A)t"),
        ("mustnt", "mustn\(A)t"), ("neednt", "needn\(A)t"),
        ("cant", "can\(A)t"), ("aint", "ain\(A)t"),
        ("im", "I\(A)m"), ("ive", "I\(A)ve"),
        ("youre", "you\(A)re"), ("youll", "you\(A)ll"), ("youve", "you\(A)ve"), ("youd", "you\(A)d"),
        ("theyre", "they\(A)re"), ("theyll", "they\(A)ll"), ("theyve", "they\(A)ve"), ("theyd", "they\(A)d"),
        ("weve", "we\(A)ve"),
        ("hes", "he\(A)s"), ("shes", "she\(A)s"),
        ("thats", "that\(A)s"), ("whats", "what\(A)s"), ("theres", "there\(A)s"), ("heres", "here\(A)s"),
        ("wheres", "where\(A)s"), ("whos", "who\(A)s"), ("hows", "how\(A)s"),
        ("itll", "it\(A)ll"), ("thatll", "that\(A)ll"), ("wholl", "who\(A)ll"), ("whatll", "what\(A)ll"),
        ("therell", "there\(A)ll"),
        ("couldve", "could\(A)ve"), ("shouldve", "should\(A)ve"), ("wouldve", "would\(A)ve"),
        ("mightve", "might\(A)ve"), ("mustve", "must\(A)ve"), ("whove", "who\(A)ve"), ("howve", "how\(A)ve"),
        ("oclock", "o\(A)clock"), ("yall", "y\(A)all"), ("cmon", "c\(A)mon"),
    ]

    /// Missing-apostrophe forms that are never a word of their own.
    public static let ALWAYS: [String: String] = Dictionary(uniqueKeysWithValues: ALWAYS_PAIRS)
    /// The keys of `ALWAYS`, in declaration order: also the channel's contraction targets.
    public static let STEMS: [String] = ALWAYS_PAIRS.map { $0.0 }

    private static let WONT_NOT_AFTER: Set<String> = ["his", "her", "their", "my", "your", "our", "its", "the", "a", "an", "as", "is", "was", "of"]

    private static let CONTEXTUAL: [String: (fix: String, after: Set<String>)] = [
        "lets": ("let\(A)s", ["^", "so", "now", "but", "ok", "on"]),
        "its": ("it\(A)s", ["maybe", "say", "no", "sometimes", "today", "course", "fact", "yeah", "case", "guess", "afraid", "oh", "actually", "hey"]),
        "id": ("I\(A)d", [
            "^", "that", "hi", "thought", "if", "think", "but", "wish", "so", "you", "what", "yes", "something", "guess",
            "well", "time", "me", "knew", "said", "sure", "way", "hoping", "where", "yeah", "because",
        ]),
        "shed": ("she\(A)d", ["that", "said", "me", "if", "thought", "where", "what", "admitted"]),
        "wed": ("we\(A)d", ["that", "thought", "think"]),
    ]

    /// The apostrophe form of `lowerWord` given the previous word (`""` unknown) or nil.
    public static func fixFor(_ lowerWord: String, prev: String = "", sentenceStart: Bool = false, prev2: String = "") -> String? {
        if let fix = ALWAYS[lowerWord] {
            if lowerWord == "cant" || lowerWord == "wont" { return WONT_NOT_AFTER.contains(prev) ? nil : fix }
            return fix
        }
        if lowerWord == "wont" { return WONT_NOT_AFTER.contains(prev) ? nil : "won\(A)t" }
        let key = sentenceStart ? "^" : prev
        if lowerWord == "ill" { return (!key.isEmpty && !illIsTheAdjectiveAfter(key, prev2)) ? "I\(A)ll" : nil }
        guard let c = CONTEXTUAL[lowerWord] else { return nil }
        return (!key.isEmpty && c.after.contains(key)) ? c.fix : nil
    }

    private static func illIsTheAdjectiveAfter(_ prev: String, _ prev2: String = "") -> Bool {
        ILL_ADJECTIVE_AFTER.contains(prev) || (prev.utf16.count > 4 && prev.hasSuffix("ly")) || isBeContraction(prev) ||
            (prev == "so" && !prev2.isEmpty && (ILL_ADJECTIVE_AFTER.contains(prev2) || isBeContraction(prev2)))
    }

    private static func isBeContraction(_ prev: String) -> Bool {
        if BE_WITHOUT_APOSTROPHE.contains(prev) { return true }
        let p = prev.replacingOccurrences(of: A, with: "'")
        return p.hasSuffix("'m") || p.hasSuffix("'s") || p.hasSuffix("'re") ||
            p == "isn't" || p == "wasn't" || p == "aren't" || p == "weren't" || p == "ain't"
    }

    private static let BE_WITHOUT_APOSTROPHE: Set<String> = [
        "im", "youre", "theyre", "hes", "shes", "thats", "whats", "theres", "heres", "whos",
        "isnt", "wasnt", "arent", "werent", "aint",
    ]

    private static let ILL_ADJECTIVE_AFTER: Set<String> = [
        "was", "were", "is", "are", "am", "be", "been", "being", "become", "became", "becomes", "get", "gets", "got", "getting",
        "fell", "fall", "falls", "fallen", "falling", "felt", "feel", "feels", "feeling", "look", "looks", "looked", "looking",
        "seem", "seems", "seemed", "very", "too", "quite", "rather", "fairly", "somewhat", "a", "an", "the", "no", "any",
        "his", "her", "their", "my", "our", "your", "these", "those", "of", "to", "with", "for", "from", "by", "at", "in", "into",
        "out", "make", "makes", "made", "keep", "speak", "or",
        "not", "really", "still", "pretty", "bit", "mostly", "taken", "take", "took", "taking", "stay", "stays", "stayed",
        "staying", "remain", "remains", "remained", "remaining", "report", "reported",
    ]

    /// ALL-CAPS: `DONT` -> `DON’T`, but `IM`/`IVE` are left alone (instant messaging, an acronym).
    public static func fixForAllCaps(_ lowerWord: String) -> String? {
        (lowerWord == "im" || lowerWord == "ive") ? nil : ALWAYS[lowerWord]
    }

    /// `i'm` / `i’ll` / `i've` / `i'd` -> capital I, else nil.
    public static func capitaliseI(_ lowerToken: String) -> String? {
        let u = Array(lowerToken.utf16)
        if u.count < 3 || u[0] != 0x69 { return nil }
        let ap = u[1]
        if ap != 0x27 && ap != 0x2019 { return nil }
        let rest = String(decoding: u[2...], as: UTF16.self)
        switch rest {
        case "m", "ll", "ve", "d": return "I" + String(decoding: u[1...], as: UTF16.self)
        default: return nil
        }
    }
}
