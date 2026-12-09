import Foundation

/// What a tools-panel tab may ask of the keyboard. Swift twin of Android's `ToolsHost`
/// (ToolsHost.kt:41), with JSON-string payloads replaced by typed values. Implemented by
/// the keyboard controller (real typing) and by the container app's preview (no-op text).
///
/// Callbacks may arrive on any thread; tabs hop to main before touching UI.
public protocol ToolsHost: AnyObject {
    // Text
    func commitText(_ text: String)
    func commitPastedText(_ text: String)
    func deleteBackward(_ count: Int)
    func textBeforeCursor(_ n: Int) -> String
    func textAfterCursor(_ n: Int) -> String
    func selectedText() -> String?
    /// Replace the current selection (or, with none, the `before`/`after` characters around the caret).
    func replace(before: Int, after: Int, with text: String)
    func moveCaret(_ offset: Int)
    var field: FieldInfo { get }

    // Keyboard
    func closeTools()
    func openTab(_ id: String)
    func vibrate(_ type: String)
    func speak(_ text: String)
    func toast(_ msg: String)
    /// Opens the container app at a section (`clackpad://settings/<section>`, `clackpad://notes`, ...).
    /// iOS keyboards cannot open URLs officially; implementation uses the documented
    /// `extensionContext`/responder-chain approach and reports false when it could not.
    @discardableResult func openApp(_ path: String) -> Bool
    var hasFullAccess: Bool { get }
    var isPro: Bool { get }

    // Pasteboard and rich content (iOS: needs Full Access; inserting an image means
    // copying it to the pasteboard and asking the user to paste, since keyboards
    // cannot insert images into the host field).
    func copyToPasteboard(text: String)
    func copyToPasteboard(imageData: Data, uti: String) -> Bool

    // AI / translation (route chosen by the host: Apple on-device model, BYO key, or none).
    func aiSupported() -> Bool
    func aiRewrite(_ text: String, tone: String, completion: @escaping (Result<String, Error>) -> Void)
    func aiComplete(_ context: String, completion: @escaping (Result<String, Error>) -> Void)
    func translate(_ text: String, to lang: String, completion: @escaping (Result<String, Error>) -> Void)

    // Vernacular / corrections
    func addNeverCorrectWord(_ w: String)
}
