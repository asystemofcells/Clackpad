import Foundation

/// The "is this learned vernacular" check the AI tab hands to `VernacularGuard.aiVernacularGuard`.
/// Port of `isVernAttestedLite` / `countAcross` in `ToolsTabAi.kt`: one word counts when its learned count summed over
/// every language bucket reaches `VERN_PROMOTE`; two words count when that pair was typed `PAIR_PROMOTE` times.
public enum AiVernacular {
    public static let VERN_PROMOTE = 3
    public static let PAIR_PROMOTE = 3

    /// `text` lower-cased, split on whitespace, each word stripped of everything but a-z and ' at both ends.
    static func words(_ text: String) -> [String] {
        let raw = text.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.isEmpty { return [] }
        func keep(_ c: Character) -> Bool { (c >= "a" && c <= "z") || c == "'" }
        return raw.split(whereSeparator: { $0.isWhitespace }).map { w -> String in
            var s = Substring(w)
            while let f = s.first, !keep(f) { s.removeFirst() }
            while let l = s.last, !keep(l) { s.removeLast() }
            return String(s)
        }.filter { !$0.isEmpty }
    }

    /// True when the learned-words store attests `text` (a single word or a two-word phrase).
    public static func isAttested(_ text: String, store: OrderedJSONObject) -> Bool {
        let w = words(text)
        switch w.count {
        case 1: return (VernacularStore.words(store)[w[0]] ?? 0) >= VERN_PROMOTE
        case 2: return (VernacularStore.pairs(store)["\(w[0]) \(w[1])"] ?? 0) >= PAIR_PROMOTE
        default: return false
        }
    }

    /// The grammar tone's result with every learned word the model deleted put back. Other tones pass through.
    public static func guardResult(tone: String, input: String, output: String, store: OrderedJSONObject) -> String {
        guard tone == "grammar", !output.isEmpty, !input.isEmpty else { return output }
        return VernacularGuard.aiVernacularGuard(input, output) { isAttested($0, store: store) }
    }
}
