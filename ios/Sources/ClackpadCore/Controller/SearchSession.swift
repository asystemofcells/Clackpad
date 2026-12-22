import Foundation

/// The query-mode state machine behind the strip search band. Port of the keyboard-side
/// half of NativeKeyboardView.kt (`openSearch`, `appendSearch`, `backspaceSearch`, the
/// empty-buffer exit) and the routing in HorizKeebService.kt (`doSearchResultTap`,
/// `doSearchSubmit`). Foundation only: the controller feeds it board events and applies the
/// outcomes. The board on iOS does not own the buffer (it only draws `BoardState.queryText`),
/// so the controller keeps one of these while a search is open.
public struct KeyboardSearchSession: Equatable, Sendable {
    public let kind: KeyboardSearchKind
    /// The opening tab (`ToolsHost.openKeyboardSearch(tabId:)`); `.text` hands "done" back to it.
    public let tabId: String
    public var placeholder: String
    public private(set) var query: String
    public private(set) var results: [String] = []

    /// `TEXT`'s results row is always this one chip (HorizKeebService.textDoneLabel).
    public static let textDoneLabel = "Done ✓"
    /// HorizKeebService.searchMaxResults.
    public static let maxResults = 24

    public init(kind: KeyboardSearchKind, tabId: String, placeholder: String? = nil, initialQuery: String = "") {
        self.kind = kind
        self.tabId = tabId
        self.placeholder = (placeholder?.isEmpty == false) ? placeholder! : SearchModeMath.placeholder(kind)
        self.query = SearchModeMath.append("", initialQuery, max: SearchModeMath.maxFor(kind))
        if kind == .text { results = [Self.textDoneLabel] }
    }

    /// Kinds whose matches come from the opening tab (round-7/item4): the host only relays.
    public static func isTabOwned(_ kind: KeyboardSearchKind) -> Bool {
        kind == .clip || kind == .stickers || kind == .gif || kind == .text
    }

    /// Kinds the host searches itself, end to end.
    public static func isHostOwned(_ kind: KeyboardSearchKind) -> Bool {
        kind == .emoji || kind == .dict || kind == .smartActionApps
    }

    public enum Input: Equatable, Sendable {
        /// A typed key (a letter, digit, punctuation or a pasted run).
        case text(String)
        case space
        case backspace
        case enter
    }

    public enum Outcome: Equatable, Sendable {
        /// Nothing changed (a full buffer, a leading space).
        case none
        /// The buffer changed: run the search for `query`.
        case queryChanged
        /// Enter: the query is final.
        case submit
        /// Backspace on an empty buffer leaves query mode.
        case exit
    }

    /// Routes one key into the buffer instead of the host field.
    public mutating func apply(_ input: Input) -> Outcome {
        switch input {
        case .text(let t):
            return edit(SearchModeMath.append(query, t, max: SearchModeMath.maxFor(kind)))
        case .space:
            return edit(SearchModeMath.append(query, " ", max: SearchModeMath.maxFor(kind)))
        case .backspace:
            if query.isEmpty { return .exit }
            return edit(SearchModeMath.backspace(query))
        case .enter:
            return .submit
        }
    }

    /// Deletes one word (the backspace scrub while searching); an empty buffer exits.
    public mutating func deleteWord() -> Outcome {
        if query.isEmpty { return .exit }
        var chars = Array(query)
        while let l = chars.last, l == " " { chars.removeLast() }
        while let l = chars.last, l != " " { chars.removeLast() }
        return edit(String(chars))
    }

    private mutating func edit(_ next: String) -> Outcome {
        if next == query { return .none }
        query = next
        return .queryChanged
    }

    /// The tab's (or the host's) match list. `.text` keeps its single Done chip.
    public mutating func setResults(_ labels: [String]) {
        results = kind == .text ? [Self.textDoneLabel] : labels
    }

    // MARK: taps

    public enum Action: Equatable, Sendable {
        /// Emoji: type it and stay open.
        case insertEmoji(String)
        /// Dictionary: show the definition of this headword.
        case define(String)
        /// Clip / stickers / GIF: hand the tap to the tab, then back to the panel.
        case callbackTap(index: Int)
        /// Text: the query is final, hand it to the tab, then back to the panel.
        case done(query: String)
        /// Smart-action app list: open this app (by label), then close.
        case openApp(label: String)
        /// Jot: one of the band's chips (Save / Discard / ...).
        case jotChip(String)
        case ignore
    }

    /// A tap on result `index` (`doSearchResultTap`).
    public func tap(index: Int) -> Action {
        guard results.indices.contains(index) else { return .ignore }
        let value = results[index]
        switch kind {
        case .jot: return .jotChip(value)
        case .emoji: return .insertEmoji(value)
        case .dict: return .define(value)
        case .clip, .stickers, .gif: return .callbackTap(index: index)
        case .smartActionApps: return .openApp(label: value)
        case .text: return .done(query: query)
        }
    }

    /// Enter (`doSearchSubmit`): the top hit for the pick kinds, the raw query for the dictionary, "done" for text.
    /// Jot's Enter is a state-machine matter (`JotSearchMachine.submit`) and returns `.ignore` here.
    public func submit() -> Action {
        switch kind {
        case .emoji, .clip, .stickers, .gif, .smartActionApps:
            return results.isEmpty ? .ignore : tap(index: 0)
        case .dict:
            let word = results.first ?? query.trimmingCharacters(in: .whitespaces)
            return word.isEmpty ? .ignore : .define(word)
        case .text: return .done(query: query)
        case .jot: return .ignore
        }
    }

    // MARK: tokens

    public enum Token: Equatable, Sendable {
        case close
        case pick(Int)
    }

    /// `search:close` and `search:pick:<i>` as the board sends them.
    public static func parse(token: String) -> Token? {
        if token == "search:close" { return .close }
        let pre = "search:pick:"
        if token.hasPrefix(pre), let i = Int(token.dropFirst(pre.count)), i >= 0 { return .pick(i) }
        return nil
    }

    // MARK: matching helpers

    /// `SmartActionApps.filter`: an empty query shows everything, else a case-insensitive substring match.
    public static func filterLabels(_ all: [String], query: String) -> [String] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if q.isEmpty { return all }
        return all.filter { $0.lowercased().contains(q) }
    }
}

/// The quick-jot band (KeyboardSearchKind.jot): HorizKeebService's JotState machine. The strip holds
/// the buffer, the results row holds the chips; Save files the buffer as a note.
public struct JotSearchMachine: Equatable, Sendable {
    public enum Phase: Equatable, Sendable { case typing, confirmDiscard, saved }

    public static let chipSave = "Save ✓"
    public static let chipDiscard = "Discard ✕"
    public static let chipKeep = "Keep typing"
    public static let chipUndo = "Undo"
    public static let chipDone = "Done"
    /// How long the "Saved" band stays (JOT_SAVED_BAND_MS).
    public static let savedBandSeconds = 6.0

    public private(set) var phase = Phase.typing
    public init() {}

    public enum Effect: Equatable, Sendable {
        case setResults([String])
        /// File the current buffer as a note (then call `saved()`).
        case saveBuffer
        /// Leave query mode without saving what is in the buffer.
        case end
        /// Delete the last captured note.
        case undoLast
        /// A key pressed on the "saved" band is ordinary typing: leave the band and type this into the field.
        case typeIntoField(String)
    }

    public static var typingResults: [String] { [chipSave] }

    /// The buffer changed (`onJotQuery`).
    public mutating func queryChanged(_ query: String) -> [Effect] {
        switch phase {
        case .saved:
            if query.isEmpty { return [.setResults([Self.chipUndo, Self.chipDone])] }
            return [.end, .typeIntoField(query)]
        case .confirmDiscard:
            phase = .typing
            return [.setResults(Self.typingResults)]
        case .typing:
            return [.setResults(Self.typingResults)]
        }
    }

    /// A chip was tapped (`onJotChip`).
    public mutating func chip(_ value: String) -> [Effect] {
        switch value {
        case Self.chipSave: return [.saveBuffer]
        case Self.chipDiscard: return [.end]
        case Self.chipKeep:
            phase = .typing
            return [.setResults(Self.typingResults)]
        case Self.chipUndo: return [.undoLast, .end]
        case Self.chipDone: return [.end]
        default: return []
        }
    }

    /// Enter (`onJotSubmit`).
    public mutating func submit() -> [Effect] {
        switch phase {
        case .typing: return [.saveBuffer]
        case .confirmDiscard: return chip(Self.chipKeep)
        case .saved: return [.end]
        }
    }

    /// The note was filed: the band now says so (`showJotSavedBand`).
    public mutating func saved() -> [Effect] {
        phase = .saved
        return [.setResults([Self.chipUndo, Self.chipDone])]
    }

    /// The ✕ box (`onJotCloseRequested`): a typed idea asks first, a second ✕ discards.
    public mutating func closeRequested(hasText: Bool) -> [Effect] {
        guard hasText else { return back(hasText: false) }
        switch phase {
        case .typing: return enterConfirm()
        case .confirmDiscard, .saved: return [.end]
        }
    }

    /// Back, or backspace on an empty buffer (`jotBackRequested`).
    public mutating func back(hasText: Bool) -> [Effect] {
        if phase == .typing && hasText { return enterConfirm() }
        if phase == .confirmDiscard { return chip(Self.chipKeep) }
        return [.end]
    }

    private mutating func enterConfirm() -> [Effect] {
        phase = .confirmDiscard
        return [.setResults([Self.chipDiscard, Self.chipKeep])]
    }

    /// Whether leaving query mode from outside (a field change, a panel opening) must file the buffer
    /// as a note instead of eating it (`rescueJotBuffer`). Never after a save or an explicit discard.
    public func shouldRescue(buffer: String) -> Bool {
        phase != .saved && !JotCapture.normalize(buffer).isEmpty
    }
}
