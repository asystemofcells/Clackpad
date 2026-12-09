import Foundation

/// Smart-action chips (Call / Email / Calendar / Maps) for the text before the caret
/// (`SmartActionDetector.kt`). URIs keep Android's shapes; the iOS controller maps them to
/// `tel:` / `mailto:` / Maps / Calendar URLs when it opens one.
public enum SmartActionDetector {
    public struct Match: Equatable, Sendable {
        public let type: String
        public let label: String
        public let text: String
        public init(_ type: String, _ label: String, _ text: String) { self.type = type; self.label = label; self.text = text }
    }

    // Java `\d` / `\s` / `\w` are ASCII: spelled out so ICU's Unicode classes do not widen them.
    private static let D = "[0-9]", S = "[ \\t\\n\\x0B\\f\\r]"
    static let PATTERNS: [(String, String, NSRegularExpression)] = [
        ("phone", "Call", try! NSRegularExpression(pattern: "(\\+?[0-9]{1,3}[-. \\t\\n\\x0B\\f\\r]?)?\\(?[0-9]{3}\\)?[-. \\t\\n\\x0B\\f\\r]?[0-9]{3}[-. \\t\\n\\x0B\\f\\r]?[0-9]{4}\\b")),
        ("email", "Email", try! NSRegularExpression(pattern: "\\b[A-Za-z0-9_.+-]+@[a-zA-Z0-9-]+\\.[a-zA-Z]{2,}\\b")),
        ("date", "Calendar", try! NSRegularExpression(
            pattern: "\\b(\(D){1,2}/\(D){1,2}/\(D){2,4}|\(D){4}-\(D){2}-\(D){2}|(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?\(S)+\(D){1,2}(st|nd|rd|th)?(,?\(S)+\(D){4})?)\\b",
            options: [.caseInsensitive])),
        ("address", "Maps", try! NSRegularExpression(
            pattern: "\(D){1,5}\(S)+([A-Za-z]+\(S)){1,4}(street|st|avenue|ave|road|rd|blvd|boulevard|drive|dr|lane|ln|way|court|ct)\\b",
            options: [.caseInsensitive])),
    ]

    public static func detect(_ text: String, smartChipsOn: Bool, dismissed: String) -> Match? {
        if !smartChipsOn || TypingText.isBlank(text) { return nil }
        let ns = text as NSString
        for (type, label, re) in PATTERNS {
            guard let m = re.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)) else { continue }
            let v = ns.substring(with: m.range)
            if v.isEmpty || v == dismissed { continue }
            return Match(type, label, v)
        }
        return nil
    }

    public static func uri(_ match: Match) -> String? {
        switch match.type {
        case "phone": return "tel:" + String(match.text.unicodeScalars.filter { $0 == "+" || $0.properties.numericType == .decimal }.map(Character.init))
        case "email": return "mailto:" + match.text
        case "address": return "geo:0,0?q=" + encodeURIComponent(match.text)
        case "date": return "content://com.android.calendar/time/"
        default: return nil
        }
    }

    /// Java URLEncoder.encode + the JS-compatible fix-ups.
    static func encodeURIComponent(_ s: String) -> String {
        var out = ""
        for b in s.utf8 {
            let c = Character(Unicode.Scalar(b))
            if (b >= 0x30 && b <= 0x39) || (b >= 0x41 && b <= 0x5A) || (b >= 0x61 && b <= 0x7A) || ".-_".contains(c) { out.append(c) }
            else if b == 0x20 { out += "%20" }
            else if b == 0x7E { out += "~" }
            else { out += String(format: "%%%02X", b) }
        }
        return out
    }

    public static func matchSelectedPhone(_ selection: String) -> String? {
        let trimmed = Autocorrect.kotlinTrim(selection)
        if trimmed.isEmpty { return nil }
        let ns = trimmed as NSString
        guard let m = PATTERNS[0].2.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)) else { return nil }
        let v = ns.substring(with: m.range)
        return v == trimmed ? v : nil
    }

    public struct AppLaunchChip: Equatable {
        public let key: Character
        public let uri: String
    }

    public static func appLaunchChips(_ phoneText: String) -> [AppLaunchChip] {
        let digits = String(phoneText.unicodeScalars.filter { $0.properties.numericType == .decimal }.map(Character.init))
        return [
            AppLaunchChip(key: "p", uri: uri(Match("phone", "Call", phoneText))!),
            AppLaunchChip(key: "w", uri: "https://wa.me/\(digits)"),
            AppLaunchChip(key: "m", uri: "sms:\(phoneText)"),
            AppLaunchChip(key: "t", uri: "https://t.me/+\(digits)"),
            AppLaunchChip(key: "s", uri: "https://signal.me/#p/+\(digits)"),
        ]
    }
}

/// Smart paste clean-up (keyboard.html `cleanPasteText` / `stripTrackingParams`, used by
/// HorizKeebService for Ctrl+V when `smart_paste` is on).
public enum SmartPasteText {
    static let trackingParam = try! NSRegularExpression(
        pattern: "^(utm_[a-z]+|fbclid|gclid|dclid|msclkid|mc_eid|mc_cid|igshid|ref_src|ref)$", options: [.caseInsensitive])
    static let urlRe = try! NSRegularExpression(pattern: "https?://[^\\s]+")

    public static func clean(_ text: String, enabled: Bool = true) -> String {
        if !enabled || text.isEmpty { return text }
        var t = text
        t = t.replacingOccurrences(of: "\u{2018}", with: "'").replacingOccurrences(of: "\u{2019}", with: "'")
        t = t.replacingOccurrences(of: "\u{201C}", with: "\"").replacingOccurrences(of: "\u{201D}", with: "\"")
        t = t.replacingOccurrences(of: "\u{2013}", with: "-").replacingOccurrences(of: "\u{2014}", with: "-")
        t = t.replacingOccurrences(of: "\u{2026}", with: "...")
        t = t.components(separatedBy: "\n").map { line -> String in
            var u = Array(line.utf16)
            while let l = u.last, l == 0x20 || l == 0x09 { u.removeLast() }
            return String(decoding: u, as: UTF16.self)
        }.joined(separator: "\n")
        while t.contains("\n\n\n") { t = t.replacingOccurrences(of: "\n\n\n", with: "\n\n") }
        t = t.trimmingCharacters(in: .whitespacesAndNewlines)
        return stripTrackingParams(t)
    }

    public static func stripTrackingParams(_ text: String) -> String {
        VernacularGuard.replace(urlRe, text) { m, ns in cleanURL(ns.substring(with: m.range)) }
    }

    static func cleanURL(_ url: String) -> String {
        guard let q = url.firstIndex(of: "?") else { return url }
        let base = String(url[..<q])
        var rest = String(url[url.index(after: q)...])
        var frag = ""
        if let h = rest.firstIndex(of: "#") { frag = String(rest[h...]); rest = String(rest[..<h]) }
        let kept = rest.split(separator: "&", omittingEmptySubsequences: false).filter { p in
            let key = String(p.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).first ?? "")
            let ns = key as NSString
            return trackingParam.firstMatch(in: key, range: NSRange(location: 0, length: ns.length)) == nil
        }
        let query = kept.joined(separator: "&")
        return query.isEmpty ? base + frag : base + "?" + query + frag
    }
}
