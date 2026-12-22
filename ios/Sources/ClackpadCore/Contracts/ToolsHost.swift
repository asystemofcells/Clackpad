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

    // Strip search (Android `openKeyboardSearch` / `setKeyboardSearchResults`, round-7/item4).
    /// Hides this panel and puts the real board into query mode for `kind`: typed keys edit a query buffer
    /// shown in the suggestion strip instead of the field, and the results sit where the function row is.
    /// `callback` is required for `.clip`, `.stickers`, `.gif` and `.text` (the tab keeps its own data) and
    /// ignored for `.emoji` and `.dict` (the host searches). Returns false when the host cannot (a preview
    /// with no board): the tab then keeps its own inline field.
    @discardableResult
    func openKeyboardSearch(kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String,
                            callback: KeyboardSearchCallback?) -> Bool
    /// Pushes the match list for the open search. `labels` are text pills (clip, text, dictionary), glyphs
    /// (emoji) or the captions of image cells (stickers, GIFs). iOS note: the board draws labels only, so
    /// there is no `thumbs` parameter as on Android.
    func setKeyboardSearchResults(_ labels: [String])
    /// Leaves query mode and shows the tab that opened it again (the board's own ✕ does the same).
    func closeKeyboardSearch()
}

/// What a tab hands `ToolsHost.openKeyboardSearch` (Android `ToolsHost.KeyboardSearchCallback`).
/// The host relays; every decision stays in the tab. Calls arrive on the main thread.
public protocol KeyboardSearchCallback: AnyObject {
    /// The query buffer changed (a key, a backspace, or the seed fired on open). Push matches back.
    func onQueryChanged(_ query: String)
    /// The result at `index` of the list last pushed was tapped. The host leaves query mode right after.
    func onResultTap(_ index: Int)
    /// Enter, or the Done chip of a `.text` search: the query is final. The host leaves query mode after.
    func onDone(_ query: String)
}

public extension KeyboardSearchCallback {
    func onQueryChanged(_ query: String) {}
    func onResultTap(_ index: Int) {}
    func onDone(_ query: String) {}
}

/// Hosts with no board to hand a search to (the container app's preview, test fakes) get "no".
public extension ToolsHost {
    @discardableResult
    func openKeyboardSearch(kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String,
                            callback: KeyboardSearchCallback?) -> Bool { false }
    func setKeyboardSearchResults(_ labels: [String]) {}
    func closeKeyboardSearch() {}
}
