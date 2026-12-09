import Foundation

/// What the focused text field asked for, translated from `UITextDocumentProxy` traits
/// (the iOS stand-in for Android's `EditorInfo`). Built by the keyboard controller from
/// `textDocumentProxy` on every `textDidChange`; UIKit-free so the engine can use it.
public struct FieldInfo: Equatable, Sendable {
    public enum KeyboardKind: String, Sendable { case text, url, email, number, decimal, phone, twitter, webSearch, ascii, numberPad, namePhone }
    public enum ReturnKind: String, Sendable { case `default`, go, google, join, next, route, search, send, yahoo, done, emergencyCall, `continue` }
    /// Android `FieldCaps` vocabulary: none / sentences / words / characters.
    public enum Caps: String, Sendable { case none, sentences, words, characters }

    public var keyboard: KeyboardKind = .text
    public var returnKey: ReturnKind = .default
    public var caps: Caps = .sentences
    /// `autocorrectionType == .no` (Android: TYPE_TEXT_FLAG_NO_SUGGESTIONS).
    public var noSuggestions = false
    /// `isSecureTextEntry` (password fields): nothing is read, learned, corrected or recorded.
    public var secure = false
    /// `textContentType` raw value (`username`, `oneTimeCode`, `URL`, `emailAddress`, ...).
    public var contentType: String?
    /// `enablesReturnKeyAutomatically`.
    public var returnDisabledWhenEmpty = false
    /// Host app identity. iOS gives keyboards no public way to learn the host bundle id,
    /// so this is always empty on iOS; per-app features key off it and stay inert.
    public var hostApp: String = ""

    public init() {}

    /// Address/URL/email/search/code-ish fields where prose rules must stay out (Android: rawTextField).
    public var isRawText: Bool {
        switch keyboard { case .url, .email, .webSearch, .twitter: return true; default: break }
        if let c = contentType, ["URL", "emailAddress", "username", "oneTimeCode", "password", "newPassword"].contains(c) { return true }
        return false
    }
    /// Numeric fields that should open the numpad layer.
    public var wantsNumeric: Bool { [.number, .decimal, .phone, .numberPad].contains(keyboard) || contentType == "oneTimeCode" }
    /// Private: never read, learn, record analytics or capture notes.
    public var isPrivate: Bool { secure || contentType == "password" || contentType == "newPassword" || contentType == "oneTimeCode" }
}
