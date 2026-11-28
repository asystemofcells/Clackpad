import Foundation

/// Standard key layouts for the core typing surface: letters (QWERTY, with a
/// shifted/symbols variant) and a numeric keypad for number/phone/PIN fields.
///
/// This is a fresh, idiomatic layout for the port rather than a pixel-for-pixel
/// copy of Android Clackpad's own deeply customisable, preference-driven
/// layout system (`KbConfig`/`NativeKeyboardView`, which supports a dozen key
/// shapes, custom grids, adjustable row heights, etc.) — that whole
/// customisation system is out of scope for this initial "core typing" port.
public enum KeyboardLayout {
    /// A single key on the letters/symbols layer. `alt` is the character
    /// produced by a long-press (e.g. "e" long-presses to "3"/accented forms
    /// on some layouts) — kept minimal here (digits only) for the core port.
    public struct Key {
        public let label: String
        public let alt: String?
        public init(_ label: String, alt: String? = nil) {
            self.label = label
            self.alt = alt
        }
    }

    /// Standard QWERTY, lowercase. Row 3 has no leading/trailing letters —
    /// shift and backspace are placed by the UI layer, not this data.
    public static let lettersRows: [[Key]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"].map { Key($0) },
        ["a", "s", "d", "f", "g", "h", "j", "k", "l"].map { Key($0) },
        ["z", "x", "c", "v", "b", "n", "m"].map { Key($0) },
    ]

    /// First symbols page (digits + common punctuation).
    public static let symbolsRows1: [[Key]] = [
        ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"].map { Key($0) },
        ["-", "/", ":", ";", "(", ")", "$", "&", "@", "\""].map { Key($0) },
        [".", ",", "?", "!", "'"].map { Key($0) },
    ]

    /// Second symbols page (less common punctuation/math).
    public static let symbolsRows2: [[Key]] = [
        ["[", "]", "{", "}", "#", "%", "^", "*", "+", "="].map { Key($0) },
        ["_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•"].map { Key($0) },
        [".", ",", "?", "!", "'"].map { Key($0) },
    ]

    /// Numeric keypad for `TYPE_CLASS_NUMBER`/phone/PIN-style fields — a
    /// standard phone-style 3x4 grid (matches Android's `NativeNumericKeypad`
    /// in spirit: this exists specifically so OTP/PIN/amount fields get real
    /// number keys instead of the full letters layout).
    public static let numericRows: [[Key]] = [
        ["1", "2", "3"].map { Key($0) },
        ["4", "5", "6"].map { Key($0) },
        ["7", "8", "9"].map { Key($0) },
        [".", "0", "⌫"].map { Key($0) },
    ]

    /// Whether a UITextInputTraits-reported keyboard type should use the
    /// numeric keypad instead of the full letters layout.
    public static func wantsNumericKeypad(isNumberField: Bool, isPhoneField: Bool) -> Bool {
        isNumberField || isPhoneField
    }
}
