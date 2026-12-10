import Foundation

/// A point in board coordinates (points, origin top-left). UIKit-free stand-in for CGPoint.
public struct BoardPoint: Equatable, Hashable, Sendable {
    public var x: Double
    public var y: Double
    public init(_ x: Double, _ y: Double) { self.x = x; self.y = y }
}

/// Everything the keyboard surface (ClackpadKit's board view: portrait split board,
/// landscape console, numpad) reports to the controller. Swift twin of Android's
/// `NativeKeyboardListener` (NativeKeyboardView.kt:93). The board never edits text
/// itself; the controller turns these into engine calls and `textDocumentProxy` edits.
public enum BoardEvent: Equatable, Sendable {
    case char(String)                       // a letter/digit/symbol keycap (already shifted)
    case backspace
    case backspaceScrub(words: Int)         // drag-left-on-backspace delete (negative undoes)
    case enter
    case space
    case fixLoneI
    case fnKey(String)                      // "esc","tab","home","end","pgup","pgdn","up","down","left","right","f1".."f12"
    case glide(points: [BoardPoint], keyCenters: [String: BoardPoint])
    case suggestionPicked(word: String, replacing: String)
    case midWordSuggestionPicked(word: String, before: Int, after: Int)
    case suggestionHeld(word: String)       // hold a chip: open Define for it
    case pendingChoiceTap(keepTyped: Bool)
    case glideAlternativePicked(String)
    case prefixChanged(String)
    case feedback(String)                   // haptic/sound vocabulary, see EngineHost.feedback
    case cursorMove(dx: Int, dy: Int)       // trackpad/orb/joystick caret steps (characters / lines)
    case cursorClick(secondary: Bool)
    case selectWordTap
    case selectStart
    case selectDrag(granularity: String, direction: Int)
    case selectionDragEnd
    case token(String)                      // function-row / nav tokens: "sym","emoji","tools","clip","gif","ai","xform","macro","sticker","voice","sign","pwgen","define","hand","jot","punct","pad","settings","hide","globe", ...
    case tokenHeld(String)                  // long-press a function-row icon
    case quickPullPicked(token: String, value: String)
    case rowOrderChanged([String])
    case spacePull(String)                  // "left" (.), "right" (,), "up" (pause vernacular), "down" (second language)
    case gesture(String)                    // multi-touch: "2up","2down","2left","2right","pinchIn","pinchOut","3up","3down"
    case shiftChanged(ShiftState)
    case modifier(String, Bool)             // ("ctrl"|"alt", down)
    case ctrlCombo(String)                  // letter pressed while ctrl held
    case ctrlShiftCombo(String)
    case layerChanged(BoardLayer)
    case oneHanded(String)                  // "off","left","right"
    case nextKeyboard                       // globe key
}

public enum ShiftState: String, Equatable, Sendable { case off, once, locked }
public enum BoardLayer: String, Equatable, Sendable { case letters, symbols, symbols2, numpad, emoji }

/// Everything the controller pushes to the board. The board re-renders on any change.
public struct BoardState: Equatable, Sendable {
    public var suggestions: [String] = []
    public var pendingChoice: PendingChoice?
    public var glideAlternatives: GlideAlternatives?
    public var wordPrefix = ""
    public var wordTail = ""
    public var flash: String?
    public var shift: ShiftState = .off
    public var layer: BoardLayer = .letters
    public var ctrlHeld = false
    public var altHeld = false
    public var returnKey: FieldInfo.ReturnKind = .default
    public var returnEnabled = true
    public var field = FieldInfo()
    /// Smart action chips (Call / Email / Calendar / Maps / Copy) for detected text.
    public var actionChips: [String] = []
    /// Strip search/jot band ("", "jot", "define", "gif", "emoji").
    public var queryMode = ""
    public var queryText = ""
    /// Text shown in the query strip while `queryText` is empty (defaults to `SearchModeMath.placeholder`).
    public var queryPlaceholder = ""
    /// The results row shown where the function row normally is, while `queryMode` is non-empty. A tap on
    /// result `i` sends `.token("search:pick:<i>")`, the ✕ sends `.token("search:close")`.
    public var queryResults: [String] = []
    public var vernacularPaused = false
    public var secondLanguage = "off"
    public var macroRecording = false
    public var batteryLevel: Double = -1     // 0...1, -1 unknown
    public var charging = false
    public var hasFullAccess = false
    /// Whether to show the globe key (`needsInputModeSwitchKey`).
    public var needsGlobe = true
    public init() {}
}
