import Foundation

/// The four things an iOS keyboard can do to the host document, plus what it can read.
/// `UITextDocumentProxy` conforms through a tiny adapter in ClackpadKit; tests use
/// `StringDocument`. Kept UIKit-free so the edit maths runs on Linux.
public protocol TextDocument: AnyObject {
    var contextBefore: String? { get }
    var contextAfter: String? { get }
    var selectedText: String? { get }
    func insertText(_ text: String)
    func deleteBackward()
    /// UIKit's `adjustTextPosition(byCharacterOffset:)` (raw units, see `ProxyEditor.caretUnitsAreUTF16`).
    func adjustTextPosition(byCharacterOffset offset: Int)
}

/// Applies `EditOp` batches and caret moves to a `TextDocument`, and tells self-made
/// selection changes apart from the user's (the `selfEditDepth` bracket of the original
/// ios/KeyboardExtension/KeyboardViewController.swift, plus a short time window because
/// `adjustTextPosition` reports its selection change asynchronously in many hosts).
/// The Android counterpart is HorizKeebService's lastSelfEditMs / lastSelfEditNetDelta.
public final class ProxyEditor {
    public let doc: TextDocument
    /// See TextNavigation.utf16Offset. Default true: what the field reports and edits is
    /// counted the way most hosts count, UNVERIFIED on device.
    nonisolated(unsafe) public static var caretUnitsAreUTF16 = true

    public private(set) var selfEditDepth = 0
    public private(set) var lastSelfEdit: Date = .distantPast
    /// Self-made selection changes arriving within this window are not external moves.
    public var selfEditWindow: TimeInterval = 0.25
    public var now: () -> Date = Date.init

    /// Words removed by the current backspace scrub, most recent last (restored by a negative scrub).
    public private(set) var scrubStack: [String] = []

    public init(doc: TextDocument) { self.doc = doc }

    public func before(_ n: Int) -> String {
        let s = doc.contextBefore ?? ""
        return s.count <= n ? s : String(s.suffix(n))
    }
    public func after(_ n: Int) -> String {
        let s = doc.contextAfter ?? ""
        return s.count <= n ? s : String(s.prefix(n))
    }

    /// Bracket one logical edit made of several proxy calls.
    public func selfEdit(_ body: () -> Void) {
        selfEditDepth += 1
        body()
        selfEditDepth -= 1
        lastSelfEdit = now()
    }

    /// True when a selection/text change notification is most likely our own edit.
    public var isSelfEditInFlight: Bool {
        selfEditDepth > 0 || now().timeIntervalSince(lastSelfEdit) < selfEditWindow
    }

    public func apply(_ ops: [EditOp]) {
        selfEdit {
            for op in ops {
                switch op {
                case .commit(let t):
                    if !t.isEmpty { doc.insertText(t) }
                case .replace(let before, let text):
                    deleteBackward(before)
                    if !text.isEmpty { doc.insertText(text) }
                case .deleteAround(let before, let after):
                    if after > 0 {
                        moveRaw(characters: after)
                        deleteBackward(after)
                    }
                    deleteBackward(before)
                case .moveCaret(let off):
                    moveRaw(characters: off)
                }
            }
        }
    }

    public func insert(_ text: String) { selfEdit { if !text.isEmpty { doc.insertText(text) } } }

    public func deleteBackward(count: Int) { selfEdit { deleteBackward(count) } }

    private func deleteBackward(_ n: Int) { for _ in 0..<max(0, n) { doc.deleteBackward() } }

    /// Move the caret by `n` Characters.
    public func moveCaret(characters n: Int) { selfEdit { moveRaw(characters: n) } }

    private func moveRaw(characters n: Int) {
        guard n != 0 else { return }
        let off = Self.caretUnitsAreUTF16
            ? TextNavigation.utf16Offset(characters: n, before: doc.contextBefore ?? "", after: doc.contextAfter ?? "")
            : n
        doc.adjustTextPosition(byCharacterOffset: off)
    }

    /// Replace the current selection (or `before`/`after` characters around the caret) with
    /// `text`. With a selection, inserting replaces it (UIKeyInput semantics).
    public func replace(before: Int, after: Int, with text: String) {
        selfEdit {
            if let sel = doc.selectedText, !sel.isEmpty {
                if text.isEmpty { doc.deleteBackward() } else { doc.insertText(text) }
                return
            }
            if after > 0 { moveRaw(characters: after); deleteBackward(after) }
            deleteBackward(before)
            if !text.isEmpty { doc.insertText(text) }
        }
    }

    // MARK: backspace scrub (ScrubDeleteMath.kt semantics: drag left deletes whole words,
    // dragging back right restores them)

    /// Positive `words`: delete that many more words; negative: restore that many.
    public func scrub(words: Int) {
        if words > 0 {
            selfEdit {
                for _ in 0..<words {
                    let b = doc.contextBefore ?? ""
                    let n = TextNavigation.deleteWordBackwardCount(before: b)
                    guard n > 0 else { break }
                    scrubStack.append(String(b.suffix(n)))
                    deleteBackward(n)
                }
            }
        } else if words < 0 {
            selfEdit {
                for _ in 0..<(-words) {
                    guard let w = scrubStack.popLast() else { break }
                    doc.insertText(w)
                }
            }
        }
    }

    /// End of a scrub gesture (or any other edit): forget what can be restored.
    public func endScrub() { scrubStack.removeAll() }
}

/// In-memory `TextDocument` for tests and previews. Caret moves count Characters when
/// `ProxyEditor.caretUnitsAreUTF16` is false, UTF-16 units otherwise.
public final class StringDocument: TextDocument {
    public var text: String
    public var caret: Int          // Character index
    public var selectionLength = 0
    public init(_ text: String = "", caret: Int? = nil) { self.text = text; self.caret = caret ?? text.count }

    private var chars: [Character] { Array(text) }
    public var contextBefore: String? { String(chars[..<caret]) }
    public var contextAfter: String? { String(chars[(caret + selectionLength)...]) }
    public var selectedText: String? { selectionLength > 0 ? String(chars[caret..<(caret + selectionLength)]) : nil }

    public func insertText(_ t: String) {
        var c = chars
        c.replaceSubrange(caret..<(caret + selectionLength), with: Array(t))
        text = String(c); caret += t.count; selectionLength = 0
    }
    public func deleteBackward() {
        var c = chars
        if selectionLength > 0 { c.removeSubrange(caret..<(caret + selectionLength)); selectionLength = 0 }
        else if caret > 0 { c.remove(at: caret - 1); caret -= 1 }
        text = String(c)
    }
    public func adjustTextPosition(byCharacterOffset offset: Int) {
        selectionLength = 0
        if ProxyEditor.caretUnitsAreUTF16 {
            // walk Characters until the UTF-16 budget is used
            let c = chars
            var remaining = abs(offset)
            if offset > 0 { while remaining > 0 && caret < c.count { remaining -= String(c[caret]).utf16.count; caret += 1 } }
            else { while remaining > 0 && caret > 0 { remaining -= String(c[caret - 1]).utf16.count; caret -= 1 } }
        } else {
            caret = min(max(0, caret + offset), chars.count)
        }
    }
}
