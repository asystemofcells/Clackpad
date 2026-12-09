import Foundation

/// Translate-as-you-type boundary detection and the safe swap. Port of
/// AutoTranslateBoundary.kt (keyboard.html `maybeAutoTranslate`) plus
/// HorizKeebService.applyAutoTranslation's re-read-before-swap rule (FEATURES.md §8):
/// the field is re-read when the translation arrives and is only replaced when it still
/// ends with exactly the source plus at most whitespace typed since.
public enum AutoTranslate {
    /// `([^.!?\n]+[.!?]["')\]]?)\s+\z`
    static let sentenceEnd = try! NSRegularExpression(pattern: "([^.!?\\n]+[.!?][\"')\\]]?)\\s+\\z")

    /// HorizKeebService.autoTranslateEligible.
    public static func eligible(proUnlocked: Bool, mode: String, privateField: Bool) -> Bool {
        proUnlocked && mode != "off" && !privateField
    }

    /// AutoTranslateBoundary.closedSegment.
    public static func closedSegment(text: String, mode: String, last: String) -> String? {
        let raw: String
        switch mode {
        case "sentence":
            let ns = text as NSString
            guard let m = sentenceEnd.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)) else { return nil }
            raw = ns.substring(with: m.range(at: 1))
        case "paragraph":
            guard text.hasSuffix("\n") else { return nil }
            let body = String(text.dropLast())
            if let nl = body.lastIndex(of: "\n") { raw = String(body[body.index(after: nl)...]) } else { raw = body }
        default:
            return nil
        }
        let seg = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if seg.count < 2 || seg == last { return nil }
        return seg
    }

    /// The edit that swaps `source` for `translated`, given the text now before the caret
    /// (`window`, read fresh when the translation arrives). Nil = drop the translation.
    public static func swap(window: String, source: String, translated: String) -> EditOp? {
        let tr = translated
        if tr.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || tr == source || source.isEmpty { return nil }
        guard let r = window.range(of: source, options: .backwards) else { return nil }
        let tail = String(window[r.upperBound...])
        if !tail.isEmpty && !tail.allSatisfy({ $0.isWhitespace }) { return nil }
        return .replace(before: source.count + tail.count, text: tr + tail)
    }

    /// Characters to read before the caret for the swap re-read.
    public static func windowLength(source: String) -> Int { source.count + 24 }

    /// Translate target languages (HorizKeebService.TRANSLATE_LANG_NAMES).
    public static let languageNames: [String: String] = [
        "en": "English", "hi": "Hindi", "es": "Spanish", "fr": "French", "de": "German",
        "it": "Italian", "pt": "Portuguese", "nl": "Dutch", "pl": "Polish", "tr": "Turkish",
        "id": "Indonesian", "ro": "Romanian",
    ]
}
