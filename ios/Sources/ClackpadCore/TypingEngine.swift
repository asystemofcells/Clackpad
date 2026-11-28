import Foundation

/// Host-agnostic core typing engine: tracks the word currently being typed,
/// runs the correction cascade at each word boundary (contraction fix ->
/// casing/Microslop fix -> autocorrect), handles sentence-start
/// auto-capitalisation and double-space-to-period, and produces suggestion
/// candidates for the in-progress word.
///
/// This is a fresh, host-agnostic design rather than a line-for-line port of
/// Android's `NativeTypingEngine` — that class is built entirely around
/// Android's `InputConnection`/`EngineHost` plumbing (async epochs for
/// cancelling stale background work, snippets, auto-pair, calculator
/// triggers, glide-alternative overlays, vernacular learning, ...), none of
/// which has an iOS or Maliit/QML equivalent to bind to. What IS ported
/// faithfully is the actual decision logic each of those platforms' word
/// boundary handling depends on: `Autocorrect`, `CasingRules`,
/// `ContractionRules`, all elsewhere in this package.
///
/// The host (a `UIInputViewController` on iOS, a QML `InputContext` on
/// Ubuntu Touch) owns the real text document and cursor; this engine only
/// tracks the word buffer *it has been told about* via `onCharacter`/
/// `onWordBoundary`/`onBackspace`, and returns `Edit` instructions for the
/// host to apply back to the real document. It never reads the document
/// itself, so it has no opinion on cursor-movement-outside-typing (tapping
/// elsewhere in the field) — the host must call `reset()` whenever the
/// cursor moves other than by this engine's own edits, exactly like
/// Android's `NativeTypingEngine.onFieldStart`/epoch-bump handle a field or
/// selection change.
public struct TypingEngine {
    /// An edit the host should apply to the real text document, expressed
    /// relative to the cursor (which always sits at the end of the word this
    /// engine is tracking).
    public enum Edit: Equatable {
        /// Insert `text` at the cursor with no deletion.
        case insert(String)
        /// Delete `deleteCount` UTF-16 code units before the cursor, then
        /// insert `text`. Used for autocorrect/casing fixes and for
        /// double-space-to-period.
        case replace(deleteCount: Int, text: String)
    }

    public var autocapEnabled = true
    public var autocorrectEnabled = true
    public var doubleSpacePeriodEnabled = true
    public var acStrength: String {
        get { autocorrect.acStrength }
        set { autocorrect.acStrength = newValue }
    }

    private let autocorrect: Autocorrect
    private let casing: CasingRules
    private let suggestEngine: Suggest

    /// The word typed so far since the last boundary (space/punctuation),
    /// always in the case the user actually typed it (autocap may have
    /// already upper-cased its first letter via an `Edit` the host applied).
    public private(set) var currentWord: String = ""

    /// Whether the *next* letter typed should be auto-capitalised: true at
    /// the very start of a field and immediately after sentence-ending
    /// punctuation followed by a space.
    public private(set) var atSentenceStart: Bool = true

    /// Whether the previously committed word was itself a casing-table entry
    /// — `CasingRules`'s "context" flag signal (e.g. "claude" before "sonnet").
    private var prevWordWasCasingEntry: Bool = false

    /// Set by `onWordBoundary` right after a plain space commits a word, so a
    /// second space immediately after can be turned into ". " instead of a
    /// redundant space. Cleared by any non-space input.
    private var justCommittedWordWithSpace: Bool = false

    public init(autocorrect: Autocorrect, casing: CasingRules, suggest: Suggest) {
        self.autocorrect = autocorrect
        self.casing = casing
        self.suggestEngine = suggest
    }

    /// The frequency-ordered dictionary backing both autocorrect and
    /// suggestions — exposed so a host can build a `GlideDecoder` without
    /// loading/holding a second copy of the word list.
    public var dictionaryWords: [String] { autocorrect.words() }

    /// Call whenever the cursor moves for a reason other than this engine's
    /// own edits (tapping elsewhere in the field, switching fields, opening
    /// the keyboard on a field that isn't empty).
    public mutating func reset(atSentenceStart: Bool = true) {
        currentWord = ""
        self.atSentenceStart = atSentenceStart
        prevWordWasCasingEntry = false
        justCommittedWordWithSpace = false
    }

    /// A plain letter/apostrophe was typed. Returns an `Edit` when autocap
    /// should upper-case it (the host still inserts the character itself if
    /// this returns nil — nil means "insert `ch` unmodified").
    public mutating func onCharacter(_ ch: Character) -> Edit? {
        justCommittedWordWithSpace = false
        let shouldCap = autocapEnabled && atSentenceStart && currentWord.isEmpty && ch.isLowercase
        let toInsert = shouldCap ? Character(ch.uppercased()) : ch
        currentWord.append(toInsert)
        atSentenceStart = false
        return shouldCap ? .insert(String(toInsert)) : nil
    }

    /// A backspace was pressed while `currentWord` is non-empty. Keeps the
    /// tracked word in sync with the real field; the host still performs the
    /// actual deletion.
    public mutating func onBackspaceWithinWord() {
        justCommittedWordWithSpace = false
        if !currentWord.isEmpty { currentWord.removeLast() }
    }

    /// A word boundary — space or punctuation — was typed, ending
    /// `currentWord`. Runs the correction cascade (contraction fix, then
    /// casing/Microslop, then autocorrect) and returns the `Edit` to apply,
    /// or nil if no fix applies (the host just types `breaker` as normal).
    ///
    /// `breaker` is what the host is about to insert right after the word
    /// (typically " ", but any punctuation that ends a word works the same
    /// way). The returned `Edit.replace` always covers exactly `currentWord`
    /// plus this boundary character, so undo/backspace-through-a-correction
    /// stays simple for the host.
    public mutating func onWordBoundary(breaker: Character) -> Edit? {
        defer {
            if breaker == "." || breaker == "!" || breaker == "?" {
                atSentenceStart = true
            }
            justCommittedWordWithSpace = (breaker == " ")
            prevWordWasCasingEntry = casing.isCasingEntry(currentWord.lowercased())
            currentWord = ""
        }
        guard autocorrectEnabled, !currentWord.isEmpty else { return nil }
        let lower = currentWord.lowercased()

        if let fix = ContractionRules.fix(for: lower) {
            return .replace(deleteCount: currentWord.utf16.count, text: fix + String(breaker))
        }
        if CasingRules.isEligibleShape(currentWord) {
            if let fix = casing.microslopFix(for: lower) {
                return .replace(deleteCount: currentWord.utf16.count, text: fix + String(breaker))
            }
            if let fix = casing.casingFix(for: lower, prevWordSignal: prevWordWasCasingEntry) {
                return .replace(deleteCount: currentWord.utf16.count, text: fix + String(breaker))
            }
        }
        if let fix = autocorrect.correctionFor(lower) {
            let cased = currentWord.first?.isUppercase == true
                ? fix.prefix(1).uppercased() + fix.dropFirst()
                : fix
            return .replace(deleteCount: currentWord.utf16.count, text: cased + String(breaker))
        }
        return nil
    }

    /// A space was typed immediately after a word was committed with a
    /// space (i.e. two spaces in a row). Returns the double-space-to-period
    /// edit (deletes the just-inserted space, inserts ". ") when enabled,
    /// else nil (host just inserts a second plain space).
    public mutating func onSecondSpace() -> Edit? {
        guard doubleSpacePeriodEnabled, justCommittedWordWithSpace else { return nil }
        justCommittedWordWithSpace = false
        atSentenceStart = true
        return .replace(deleteCount: 1, text: ". ")
    }

    /// Suggestion candidates for `currentWord`. `restWhenEmpty` mirrors
    /// Android's REST-state branch: when true and `currentWord` is empty,
    /// returns `Suggest.rest` instead of nothing.
    public func candidates(max: Int = 12, restWhenEmpty: Bool = false) -> [String] {
        suggestEngine.suggest(prefix: currentWord, max: max, includeRest: restWhenEmpty)
    }
}
