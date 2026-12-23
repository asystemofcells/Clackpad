import AppKit
import InputMethodKit

/// Stands in for the app being typed in: InputMethodKit's client protocol over a real NSTextView, so
/// replacement ranges, the caret and undo behave as Cocoa makes them behave.
final class FakeField: NSObject, IMKTextInput {
    let view = NSTextView(frame: CGRect(x: 0, y: 0, width: 400, height: 200))
    var bundle = "com.apple.TextEdit"

    override init() {
        super.init()
        view.isRichText = false
        view.isAutomaticSpellingCorrectionEnabled = false
        view.isAutomaticQuoteSubstitutionEnabled = false
        view.isAutomaticTextReplacementEnabled = false
    }

    func insertText(_ string: Any!, replacementRange: NSRange) { view.insertText(string as Any, replacementRange: replacementRange) }
    func setMarkedText(_ string: Any!, selectionRange: NSRange, replacementRange: NSRange) {}
    func selectedRange() -> NSRange { view.selectedRange() }
    func markedRange() -> NSRange { NSRange(location: NSNotFound, length: 0) }
    func attributedSubstring(from range: NSRange) -> NSAttributedString! { view.attributedSubstring(forProposedRange: range, actualRange: nil) }
    func length() -> Int { (view.string as NSString).length }
    func characterIndex(for point: NSPoint, tracking mappingMode: IMKLocationToOffsetMappingMode, inMarkedRange: UnsafeMutablePointer<ObjCBool>!) -> Int { 0 }
    func attributes(forCharacterIndex index: Int, lineHeightRectangle lineRect: UnsafeMutablePointer<NSRect>!) -> [AnyHashable: Any]! {
        lineRect?.pointee = CGRect(x: 300, y: 300, width: 1, height: 16)
        return [:]
    }
    func validAttributesForMarkedText() -> [Any]! { [] }
    func overrideKeyboard(withKeyboardNamed keyboardUniqueName: String!) {}
    func selectMode(_ modeIdentifier: String!) {}
    func supportsUnicode() -> Bool { true }
    func bundleIdentifier() -> String! { bundle }
    func windowLevel() -> CGWindowLevel { 0 }
    func supportsProperty(_ property: TSMDocumentPropertyTag) -> Bool { false }
    func uniqueClientIdentifierString() -> String! { "fake" }
    func string(from range: NSRange, actualRange: NSRangePointer!) -> String! { (view.string as NSString).substring(with: range) }
    func firstRect(forCharacterRange aRange: NSRange, actualRange: NSRangePointer!) -> NSRect { CGRect(x: 300, y: 300, width: 1, height: 16) }
}
