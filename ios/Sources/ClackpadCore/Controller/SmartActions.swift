import Foundation

/// iOS link targets for the smart-action chips the typing engine detects
/// (`NativeTypingEngine.onSmartAction`, SmartActionDetector.kt). Android opened intent URIs
/// (`geo:`, `content://com.android.calendar/`); iOS uses `tel:`, `mailto:`,
/// `maps.apple.com` and `calshow:`.
public enum SmartActionLinks {
    /// The URL a chip opens on iOS (nil = no URL, e.g. Copy).
    public static func url(type: String, text: String) -> String? {
        switch type {
        case "phone": return "tel:" + text.filter { $0.isNumber || $0 == "+" }
        case "email": return "mailto:" + text
        case "address":
            let q = text.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed.subtracting(CharacterSet(charactersIn: "&+=?"))) ?? text
            return "https://maps.apple.com/?q=" + q
        case "date": return "calshow:"
        default: return nil
        }
    }

    /// The chip an iOS keyboard shows for a detected item: it may copy it, but not open the app that would act on it (App
    /// Review guideline 4.4.1). Nil when copying would be pointless.
    public static func copyChip(type: String) -> String? {
        switch type {
        case "phone": return "Copy number"
        case "email": return "Copy email"
        case "address": return "Copy address"
        default: return nil
        }
    }

    /// SmartActionDetector.appLaunchChips (P/W/M/T/S): call, WhatsApp, Messages, Telegram, Signal.
    public static func appLaunchURLs(phone: String) -> [(label: String, url: String)] {
        let digits = phone.filter { $0.isNumber }
        return [
            ("Call", "tel:" + phone.filter { $0.isNumber || $0 == "+" }),
            ("WhatsApp", "https://wa.me/\(digits)"),
            ("Messages", "sms:\(digits)"),
            ("Telegram", "https://t.me/+\(digits)"),
            ("Signal", "https://signal.me/#p/+\(digits)"),
        ]
    }

    /// IntentGuards.isSafeViewUri, iOS scheme set.
    public static func isSafeURL(_ s: String) -> Bool {
        guard !s.isEmpty, s.count <= 2048, !s.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7f }),
              let colon = s.firstIndex(of: ":") else { return false }
        let scheme = s[..<colon].lowercased()
        return ["http", "https", "tel", "mailto", "sms", "calshow", "maps"].contains(scheme)
    }

    /// The "Complete" chip test (HorizKeebService.endsSentenceOrEmoji).
    public static func endsSentenceOrEmoji(_ text: String) -> Bool {
        guard let last = text.unicodeScalars.last else { return false }
        let v = last.value
        return last == "." || last == "!" || last == "?" || (0x1F300...0x1FAFF).contains(v) || (0x2600...0x27BF).contains(v)
    }
}
