import Foundation

/// Where a search result leads: a Settings section (and the group header to scroll to),
/// or one of the app's other screens.
public enum SettingsDestination: Equatable, Hashable, Sendable {
    case section(SettingsSection, anchor: String?)
    case dictionary, notes, extensions, analytics, pro, dictate, games, onboarding
}

public struct SettingsSearchHit: Equatable, Sendable {
    public let title: String
    public let destination: SettingsDestination
    /// Shown greyed with this reason when the setting cannot work on iOS.
    public let unavailableReason: String?
}

/// Full-text settings search with synonyms. Port of SettingsActivity.searchSettings +
/// SEARCH_INDEX: every query word must prefix-match a token of title + synonyms + section
/// title + anchor; results whose TITLE words match more query words rank first. The index
/// is Android's hand-written SEARCH_INDEX (verbatim, minus entries for Android-only
/// screens) plus every row of `SettingsSchema` so each option is findable by its own name.
public enum SettingsSearch {
    struct Entry {
        let title: String
        let destination: SettingsDestination
        let keys: String
        let sectionTitle: String
        let unavailable: String?
    }

    /// Android SEARCH_INDEX rows that are not one schema row (screens, group headers).
    static let extra: [(SettingsDestination, String, String)] = [
        (.section(.setup, anchor: "Setup"), "Enable the keyboard", "activate turn on select input method ime install start add keyboard settings general"),
        (.section(.setup, anchor: "Make it yours"), "Quick theme", "theme colour color style look skin preset"),
        (.section(.keys, anchor: "Extra Rows & Rails"), "Extra rows and rails", "number row punctuation adaptive side rails layout keys extra"),
        (.section(.gestures, anchor: nil), "Gesture actions", "undo redo copy paste select all hide keyboard emoji tools one handed volume word jump"),
        (.section(.trackpad, anchor: "Colour & Bezel"), "Trackball colour and ring", "orb colour color luminous glow ring marble"),
        (.section(.typing, anchor: "Voice, Stickers & Sign"), "Transform tab", "uppercase lowercase title camel snake kebab pascal constant case url base64 json encode decode sort dedupe lines"),
        (.section(.typing, anchor: "Voice, Stickers & Sign"), "Macros tab", "macro recorder record replay playback automate repeat keystrokes shortcut"),
        (.section(.typing, anchor: "Spoken Feedback"), "Screen reader support", "voiceover accessibility a11y accessible label screen reader blind"),
        (.section(.privacy, anchor: "Full Access"), "Full Access", "allow full access trust network haptics clipboard shared settings why"),
        (.dictionary, "Dictionary & Thesaurus", "dictionary thesaurus lookup word define definition meaning synonym antonym wordnet wordbook"),
        (.notes, "Notes", "notes jot jotpad note idea ideas save as note markdown text file open txt md graph links tags notepad"),
        (.extensions, "Extensions", "extensions extension plugins plug-ins add-ons addons modules puzzle theme packs"),
        (.analytics, "Analytics & Trends", "analytics trends statistics stats typing speed wpm words per minute most used words word graph spelling mistakes typos lookups searching languages vernacular insights export data insights streak"),
        (.pro, "Clackpad Pro", "purchase unlock premium buy upgrade billing restore"),
        (.dictate, "Dictate", "dictation voice speech microphone speak talk transcribe"),
        (.games, "Typing games", "typing speed test game culture wpm play"),
        (.onboarding, "Guided setup", "tour tutorial onboarding guide welcome full access test field"),
    ]

    static let index: [Entry] = {
        var out: [Entry] = []
        for (dest, title, keys) in extra {
            out.append(Entry(title: title, destination: dest, keys: keys, sectionTitle: sectionTitle(dest), unavailable: nil))
        }
        for s in SettingsSchema.all where s.availability.isShown {
            let dest = SettingsDestination.section(s.section, anchor: s.group ?? s.title)
            out.append(Entry(title: s.title, destination: dest, keys: s.synonyms + " " + (s.key ?? "").replacingOccurrences(of: "_", with: " "),
                             sectionTitle: s.section.title,
                             unavailable: s.availability.isUsable ? nil : s.availability.reason))
        }
        return out
    }()

    static func sectionTitle(_ d: SettingsDestination) -> String {
        if case .section(let s, _) = d { return s.title }
        return ""
    }

    static func tokens(_ s: String) -> [String] {
        s.lowercased().split(whereSeparator: { !($0.isLetter || $0.isNumber) }).map(String.init)
    }

    /// All query words must prefix-match somewhere; title matches rank first; duplicates
    /// (same title + destination) are dropped.
    public static func search(_ query: String, limit: Int = 40) -> [SettingsSearchHit] {
        let words = tokens(query)
        if words.isEmpty { return [] }
        var scored: [(Entry, Int, Int)] = []
        for (i, e) in index.enumerated() {
            let hay = tokens(e.title + " " + e.keys + " " + e.sectionTitle + " " + anchorText(e.destination))
            guard words.allSatisfy({ w in hay.contains { $0.hasPrefix(w) } }) else { continue }
            let titleToks = tokens(e.title)
            let score = words.filter { w in titleToks.contains { $0.hasPrefix(w) } }.count
            scored.append((e, score, i))
        }
        scored.sort { $0.1 != $1.1 ? $0.1 > $1.1 : $0.2 < $1.2 }
        var seen = Set<String>()
        var hits: [SettingsSearchHit] = []
        for (e, _, _) in scored {
            let sig = e.title.lowercased() + "|" + "\(e.destination)"
            if !seen.insert(sig).inserted { continue }
            hits.append(SettingsSearchHit(title: e.title, destination: e.destination, unavailableReason: e.unavailable))
            if hits.count >= limit { break }
        }
        return hits
    }

    static func anchorText(_ d: SettingsDestination) -> String {
        if case .section(_, let a) = d { return a ?? "" }
        return ""
    }
}
