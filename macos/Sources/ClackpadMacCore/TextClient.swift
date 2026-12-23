import Foundation

/// The text field being typed into, as the input method sees it (InputMethodKit's `IMKTextInput`).
/// Ranges are UTF-16, as in Cocoa. Any read may fail: many apps answer only some of these.
public protocol TextClient: AnyObject {
    var bundleID: String { get }
    /// nil when the app doesn't say.
    func selectedRange() -> NSRange?
    /// nil when the app doesn't say.
    func text(in range: NSRange) -> String?
    /// Replaces `range`, or the selection when nil. The caret ends up after the new text.
    func insert(_ text: String, replacing range: NSRange?)
    /// Where the caret is on screen.
    func caretRect() -> CGRect?
    /// Chromium (Chrome, Edge, and every Electron app: Slack, Discord, VS Code) hands a key to the page even
    /// when the input method has used it, unless the key inserted two characters or more. So a used Backspace
    /// deletes as well, a used Return sends the message and a used Tab moves to the next field.
    var actsOnUsedKeys: Bool { get }
}

public extension TextClient {
    var actsOnUsedKeys: Bool { false }
}

/// One key press, without AppKit types.
public struct Key: Equatable {
    public enum Kind: Equatable {
        /// Text the key types. Empty for a dead key waiting for its letter.
        case text(String)
        case space, returnKey, tab, escape, backspace, left, right, up, down
        /// Home, function keys, forward delete, page keys...
        case other
    }
    public struct Modifiers: OptionSet, Equatable {
        public let rawValue: Int
        public init(rawValue: Int) { self.rawValue = rawValue }
        public static let shift = Modifiers(rawValue: 1)
        public static let control = Modifiers(rawValue: 2)
        public static let option = Modifiers(rawValue: 4)
        public static let command = Modifiers(rawValue: 8)
    }
    public var kind: Kind
    public var modifiers: Modifiers
    /// The key's own letter or digit with modifiers ignored ("c" for Control-Option-C).
    public var base: String
    /// Held down.
    public var isRepeat: Bool
    public init(_ kind: Kind, _ modifiers: Modifiers = [], base: String = "", isRepeat: Bool = false) {
        self.kind = kind; self.modifiers = modifiers; self.base = base; self.isRepeat = isRepeat
    }
}

/// What the strip shows.
public enum StripContent: Equatable {
    case words([String])
    /// A correction just made: what was typed (Backspace brings it back) and what replaced it.
    case fixed(from: String, to: String)
}

public protocol StripPresenter: AnyObject {
    func showStrip(_ content: StripContent, at caret: CGRect)
    func hideStrip()
}
