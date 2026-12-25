#if canImport(UIKit)
import UIKit
import ClackpadCore

/// `TextDocument` over the live `UITextDocumentProxy` (looked up on every call, since
/// UIKit may hand the controller a new proxy object between fields).
/// Android counterpart: HorizKeebService.currentInputConnection.
final class ProxyDocument: TextDocument {
    private let proxy: () -> UITextDocumentProxy?
    init(_ proxy: @escaping () -> UITextDocumentProxy?) { self.proxy = proxy }

    var contextBefore: String? { proxy()?.documentContextBeforeInput }
    var contextAfter: String? { proxy()?.documentContextAfterInput }
    var selectedText: String? { proxy()?.selectedText }
    func insertText(_ text: String) { proxy()?.insertText(text) }
    func deleteBackward() { proxy()?.deleteBackward() }
    func adjustTextPosition(byCharacterOffset offset: Int) { proxy()?.adjustTextPosition(byCharacterOffset: offset) }
}

/// Builds `FieldInfo` from the proxy's `UITextInputTraits` (Android: EditorInfo inputType /
/// imeOptions, see HorizKeebService.onStartInputView / computePrivateMode / FieldCaps).
enum FieldInfoBuilder {
    static func make(_ p: UITextDocumentProxy) -> FieldInfo {
        var f = FieldInfo()
        switch p.keyboardType ?? .default {
        case .URL: f.keyboard = .url
        case .emailAddress: f.keyboard = .email
        case .numbersAndPunctuation: f.keyboard = .number
        case .decimalPad: f.keyboard = .decimal
        case .phonePad: f.keyboard = .phone
        case .numberPad, .asciiCapableNumberPad: f.keyboard = .numberPad
        case .namePhonePad: f.keyboard = .namePhone
        case .twitter: f.keyboard = .twitter
        case .webSearch: f.keyboard = .webSearch
        case .asciiCapable: f.keyboard = .ascii
        default: f.keyboard = .text
        }
        switch p.returnKeyType ?? .default {
        case .go: f.returnKey = .go
        case .google: f.returnKey = .google
        case .join: f.returnKey = .join
        case .next: f.returnKey = .next
        case .route: f.returnKey = .route
        case .search: f.returnKey = .search
        case .send: f.returnKey = .send
        case .yahoo: f.returnKey = .yahoo
        case .done: f.returnKey = .done
        case .emergencyCall: f.returnKey = .emergencyCall
        case .continue: f.returnKey = .continue
        default: f.returnKey = .default
        }
        switch p.autocapitalizationType ?? .sentences {
        case .none: f.caps = .none
        case .words: f.caps = .words
        case .allCharacters: f.caps = .characters
        default: f.caps = .sentences
        }
        f.noSuggestions = (p.autocorrectionType ?? .default) == .no
        f.secure = p.isSecureTextEntry ?? false
        f.contentType = contentTypeRaw(p)
        f.returnDisabledWhenEmpty = p.enablesReturnKeyAutomatically ?? false
        f.hostApp = ""   // iOS gives keyboards no host bundle id
        return f
    }

    /// `textContentType` is an optional requirement of an implicitly-unwrapped type, so its
    /// Swift spelling nests optionals; a dynamic cast through `Any` reads it either way.
    static func contentTypeRaw(_ p: UITextDocumentProxy) -> String? {
        let any: Any? = p.textContentType as Any?
        if let t = any as? UITextContentType { return t.rawValue }
        return nil
    }

    /// Android FieldCaps-style "is this a password / OTP / secure field" plus the empty-field
    /// return-key rule.
    static func returnEnabled(_ f: FieldInfo, hasText: Bool) -> Bool {
        !f.returnDisabledWhenEmpty || hasText
    }
}

/// Opens `clackpad://<path>` in the container app from the keyboard. Apple gives custom
/// keyboards no supported way to open URLs (`extensionContext.open` only works for Today
/// widgets), so this does what shipping keyboards do: walk the responder chain to the
/// host's `UIApplication` object and send it `openURL:options:completionHandler:` (iOS 18
/// made the older `openURL:` a no-op) by selector, never touching `UIApplication.shared`,
/// which is unavailable to extensions. Returns false when no application object was found.
/// UNVERIFIED on device; Apple may close this path in any release.
///
/// Only Clackpad's own links are opened. App Review guideline 4.4.1 says a keyboard must not launch other apps, so the phone,
/// mail, maps and calendar chips and an extension's "open link" action, which Android has, copy or explain here instead.
enum URLOpener {
    static func open(_ url: URL, from responder: UIResponder?) -> Bool {
        guard url.scheme?.lowercased() == "clackpad" else { return false }
        var r: UIResponder? = responder
        let appClass: AnyClass? = NSClassFromString("UIApplication")
        while let cur = r {
            if let cls = appClass, cur.isKind(of: cls) {
                return invokeOpen(on: cur, url: url)
            }
            r = cur.next
        }
        return false
    }

    private static func invokeOpen(on app: NSObject, url: URL) -> Bool {
        let modern = NSSelectorFromString("openURL:options:completionHandler:")
        if let m = class_getInstanceMethod(type(of: app), modern) {
            typealias Fn = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, AnyObject?) -> Void
            let fn = unsafeBitCast(method_getImplementation(m), to: Fn.self)
            fn(app, modern, url as NSURL, NSDictionary(), nil)
            return true
        }
        let legacy = NSSelectorFromString("openURL:")
        if app.responds(to: legacy) {
            _ = app.perform(legacy, with: url)
            return true
        }
        return false
    }
}
#endif
