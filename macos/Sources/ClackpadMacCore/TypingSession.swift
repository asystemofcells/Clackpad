import Foundation
import ClackpadCore

/// What the input method does with each key, in one text field.
///
/// The rule that keeps it predictable: **the app inserts what you type; Clackpad only steps in at the
/// space bar.** Letters, punctuation, Return, Tab, arrows and shortcuts always go through untouched
/// (`handle` returns false). On Space the finished word is looked up, checked against what the document
/// really holds, and only if it needs changing are the word and the space written in its place. If the
/// app won't say what is in the field, or the text isn't what was typed, nothing is changed.
public final class TypingSession {
    public weak var client: TextClient?
    public weak var strip: StripPresenter?
    /// macOS says a password is being typed.
    public var isSecure: () -> Bool = { false }
    public var now: () -> TimeInterval = { Date().timeIntervalSinceReferenceDate }
    /// A moment for a busy app to catch up. Only used when its answer doesn't fit what was typed.
    public var pause: () -> Void = { usleep(3000) }
    public var later: (TimeInterval, @escaping () -> Void) -> Void = { s, b in DispatchQueue.main.asyncAfter(deadline: .now() + s, execute: b) }

    /// How long after a correction Backspace still brings the typed word back.
    public static let undoWindow: TimeInterval = 6
    /// Letters before the strip appears.
    static let minimumPrefix = 2

    struct Fix { var from: String, to: String, closing: String, location: Int, at: TimeInterval, learned: Bool }

    private let engine: MacEngine
    private let settings: MacSettings
    /// Characters typed since the last space, caret move or edit of ours.
    private var typed = ""
    private var lastWasSpace = false
    /// Where the caret was after the last space, while every key since is known.
    private var anchor: Int?
    /// Any key calls off a swap still waiting for the app (`swapBack`).
    private var swapping = 0
    private var fix: Fix?
    private var generation = 0
    public private(set) var shown: StripContent?
    private var shownPrefix = ""
    private var shownAt: NSRange?

    public init(engine: MacEngine, settings: MacSettings) {
        self.engine = engine
        self.settings = settings
    }

    // MARK: field

    public func begin() {
        forget()
        if let id = client?.bundleID, settings.mode(for: id) == .full { engine.enter(app: id) }
    }

    public func end() {
        forget()
        engine.save()
    }

    /// The caret may be anywhere now: whatever was being typed is no longer ours to change.
    public func forget() {
        typed = ""
        lastWasSpace = false
        anchor = nil
        fix = nil
        hide()
    }

    // MARK: keys

    /// True when the key was used up here; false to let the app have it.
    public func handle(_ key: Key) -> Bool {
        guard let client else { return false }
        swapping += 1
        if isSecure() { forget(); return false }
        let mode = settings.mode(for: client.bundleID)
        guard mode != .off, engine.isReady else { forget(); return false }

        if let i = pickIndex(key) {
            if pick(i, byTab: key.kind == .tab) { return true }
            forget()
            return false
        }
        if key.modifiers.contains(.command) || key.modifiers.contains(.control) { forget(); return false }

        switch key.kind {
        case .space where !key.modifiers.contains(.option):
            if key.isRepeat { forget(); return false }
            return space(client, mode)
        case .backspace where key.modifiers.isEmpty:
            return backspace(client, mode)
        case .text(let s):
            fix = nil
            lastWasSpace = false
            typed += s
            refresh(mode)
            return false
        default:
            forget()
            return false
        }
    }

    private func pickIndex(_ key: Key) -> Int? {
        guard case .words(let words)? = shown else { return nil }
        if key.modifiers == [.control], let d = Int(key.base), d >= 1, d <= words.count { return d - 1 }
        if key.kind == .tab, key.modifiers.isEmpty, settings.tabAccepts, !shownPrefix.isEmpty { return 0 }
        return nil
    }

    // MARK: space

    private func space(_ client: TextClient, _ mode: AppMode) -> Bool {
        let mine = typed, doubled = lastWasSpace
        typed = ""
        lastWasSpace = true
        fix = nil
        let known = anchor
        anchor = nil
        guard let ctx = read(client, typed: mine, from: known) else { hide(); return false }
        anchor = ctx.caret + 1

        if doubled {
            lastWasSpace = false
            hide()
            guard mode == .full, fullStop(client, ctx) else { return false }
            anchor = ctx.caret + 1
            return true
        }
        let token = Token.last(in: ctx.before)
        guard !mine.isEmpty else { nextWords(mode); return false }

        if mode == .full, let e = engine.expansion(before: ctx.before), expand(client, ctx, e) { anchor = nil; hide(); return true }
        guard mode == .full, !token.word.isEmpty, !ctx.splitsWord, let f = correction(token, ctx, client.bundleID) else {
            nextWords(mode)
            return false
        }
        let old = token.word + token.closing
        let start = ctx.caret - old.utf16.count
        client.insert(f.to + token.closing + " ", replacing: NSRange(location: start, length: old.utf16.count))
        anchor = start + (f.to + token.closing).utf16.count + 1
        fix = Fix(from: token.word, to: f.to, closing: token.closing, location: start, at: now(), learned: f.learned)
        show(.fixed(from: token.word, to: f.to))
        let g = generation
        later(TypingSession.undoWindow) { [weak self] in if let self, self.generation == g { self.hide() } }
        return true
    }

    /// The text before the caret, once it ends with what was typed and the caret is where those keys put it.
    /// nil when the app doesn't say, is behind, or something else changed the text.
    private func read(_ client: TextClient, typed: String, from anchor: Int?) -> Context? {
        for attempt in 0..<4 {
            if attempt > 0 { pause() }
            guard let ctx = Context.settled(client) else { continue }
            if ctx.selected > 0 { return nil }
            if let anchor, anchor + typed.utf16.count != ctx.caret { continue }
            if Token.plain(Token.last(in: ctx.before).raw).hasSuffix(Token.plain(typed)) { return ctx }
        }
        return nil
    }

    /// What the finished word should have been, or nil to leave it.
    private func correction(_ t: Token, _ ctx: Context, _ app: String) -> (to: String, learned: Bool)? {
        if Token.isMixedCase(t.word) { return nil }
        let head = String(ctx.before.dropLast(t.raw.count))
        var out = t.word
        var learned = false
        // The engine corrects, fixes contractions and casing, and learns words that are left alone.
        if let c = engine.finish(word: t.word, breaker: t.closing + " ", before: ctx.before + " ") {
            out = Apostrophe.like(ctx.before, c.to)
            learned = true
        }
        if settings.capitalises {
            if out == "i" { out = "I" }
            let start = SentenceStart.isStart(before: head, atFieldStart: AppPolicy.capitalisesEmptyField(app))
            if start, out == out.lowercased(), let f = out.first, f.isLetter { out = f.uppercased() + out.dropFirst() }
        }
        return out == t.word ? nil : (out, learned)
    }

    private func fullStop(_ client: TextClient, _ ctx: Context) -> Bool {
        guard settings.doubleSpacePeriod, ctx.before.hasSuffix(" "), let c = ctx.before.dropLast().last,
              c.isLetter || c.isNumber || "\"'”’)]".contains(c) else { return false }
        client.insert(". ", replacing: NSRange(location: ctx.caret - 1, length: 1))
        return true
    }

    private func expand(_ client: TextClient, _ ctx: Context, _ e: MacEngine.Expansion) -> Bool {
        let key = String(ctx.before.suffix(e.length))
        // Only when the shortcut stands alone: "/addr", not the end of a path.
        guard key.count == e.length, Token.last(in: ctx.before).raw.count == key.count else { return false }
        let range = NSRange(location: ctx.caret - key.utf16.count, length: key.utf16.count)
        let split = e.text.index(e.text.endIndex, offsetBy: -min(e.caretBack, e.text.count))
        if split == e.text.endIndex {
            client.insert(e.text, replacing: range)
        } else {
            // An input method can't move the caret, but text it inserts leaves the caret after itself:
            // put the second half in first, then the first half before it.
            client.insert(String(e.text[split...]), replacing: range)
            client.insert(String(e.text[..<split]), replacing: NSRange(location: range.location, length: 0))
        }
        return true
    }

    // MARK: backspace

    private func backspace(_ client: TextClient, _ mode: AppMode) -> Bool {
        lastWasSpace = false
        if let f = fix {
            fix = nil
            hide()
            if now() - f.at <= TypingSession.undoWindow {
                if client.actsOnUsedKeys {
                    // The app deletes the space whatever is answered here: let it, then put the word back.
                    typed = ""
                    anchor = nil
                    swapBack(f, swapping, tries: 15)
                    return false
                }
                if restore(client, f, after: " ") { return true }
            }
        }
        if typed.isEmpty { anchor = nil } else { typed.removeLast() }
        refresh(mode)
        return false
    }

    private func swapBack(_ f: Fix, _ turn: Int, tries: Int) {
        later(0.012) { [weak self] in
            guard let self, self.swapping == turn, let client = self.client else { return }
            if !self.restore(client, f, after: ""), tries > 1 { self.swapBack(f, turn, tries: tries - 1) }
        }
    }

    /// Puts the typed word back in place of the correction and the space after it.
    private func restore(_ client: TextClient, _ f: Fix, after space: String) -> Bool {
        let written = f.to + f.closing + space
        let range = NSRange(location: f.location, length: written.utf16.count)
        guard let ctx = Context.settled(client), ctx.selected == 0, ctx.caret == range.location + range.length,
              let there = client.text(in: range), Token.plain(there) == Token.plain(written) else { return false }
        client.insert(f.from + f.closing, replacing: range)
        typed = ""
        anchor = nil
        if f.learned { engine.reverted(.init(from: f.from, to: f.to)) }
        return true
    }

    /// The typed word on the strip was clicked.
    public func undoFix() {
        guard let client, let f = fix else { return }
        fix = nil
        hide()
        _ = restore(client, f, after: " ")
    }

    // MARK: strip

    /// Looks again at the text once the app has put the letter in.
    private func refresh(_ mode: AppMode) {
        generation += 1
        let g = generation
        later(0.045) { [weak self] in
            guard let self, self.generation == g, let client = self.client else { return }
            let before: String, right: String
            if let ctx = Context.settled(client) {
                guard ctx.selected == 0 else { self.hide(); return }
                before = ctx.before; right = ctx.wordAfter
                // No key for a moment: what the app says now is right, whatever moved the caret before.
                let there = Token.plain(Token.last(in: before).raw), mine = Token.plain(self.typed)
                // The app emptied the field mid-word: only the letters since then are still there.
                if !there.isEmpty, there.count < mine.count, mine.hasSuffix(there) { self.typed = String(self.typed.suffix(there.count)) }
                self.anchor = !mine.isEmpty && there.hasSuffix(Token.plain(self.typed)) ? ctx.caret - self.typed.utf16.count : nil
            } else {
                before = self.typed; right = ""
            }
            guard self.settings.strip != .off else { self.hide(); return }
            let word = Token.last(in: before)
            guard word.closing.isEmpty, word.word.count >= TypingSession.minimumPrefix, !Token.isMixedCase(word.word) else { self.hide(); return }
            self.ask(before: before, prefix: word.word, right: right, g)
        }
    }

    private func nextWords(_ mode: AppMode) {
        generation += 1
        let g = generation
        guard settings.strip == .always else { hide(); return }
        later(0.045) { [weak self] in
            guard let self, self.generation == g, let client = self.client, let ctx = Context.settled(client), ctx.selected == 0 else { return }
            self.ask(before: ctx.before, prefix: "", right: "", g)
        }
    }

    private func ask(before: String, prefix: String, right: String, _ g: Int) {
        engine.words(before: before, prefix: prefix, right: right) { [weak self] words in
            guard let self, self.generation == g else { return }
            let whole = Token.plain(prefix + right).lowercased()
            var ranked = words.filter { !$0.isEmpty && Token.plain($0).lowercased() != whole }.map { Apostrophe.like(before, $0) }
            // Once four letters are in, words that begin with them come before words that merely look alike.
            if prefix.count >= 4, right.isEmpty {
                let begins = ranked.filter { Token.plain($0).lowercased().hasPrefix(whole) }
                ranked = begins + ranked.filter { !begins.contains($0) }
            }
            let useful = ranked.prefix(3)
            if useful.isEmpty { self.hide(); return }
            self.shownPrefix = prefix
            self.show(.words(Array(useful)))
        }
    }

    private func show(_ c: StripContent) {
        if case .fixed = c { generation += 1; shownPrefix = "" }
        guard settings.strip != .off, let rect = client?.caretRect() else { shown = nil; strip?.hideStrip(); return }
        shown = c
        shownAt = nil
        strip?.showStrip(c, at: rect)
    }

    private func hide() {
        generation += 1
        guard shown != nil else { return }
        shown = nil
        shownPrefix = ""
        strip?.hideStrip()
    }

    /// Puts a word from the strip into the text, by its key or a click. No space is added: the next key is yours.
    @discardableResult
    public func pick(_ index: Int, byTab: Bool = false) -> Bool {
        guard let client, case .words(let words)? = shown, words.indices.contains(index) else { return false }
        let word = words[index], prefix = shownPrefix
        if let ctx = Context.settled(client) {
            guard ctx.selected == 0 else { return false }
            if prefix.isEmpty {
                let gap = ctx.before.last.map { !$0.isWhitespace } ?? false
                client.insert((gap ? " " : "") + word, replacing: nil)
            } else {
                guard Token.last(in: ctx.before).word == prefix else { return false }
                let n = prefix.utf16.count
                if byTab, client.actsOnUsedKeys {
                    // Only typing the rest of the word, two letters or more, keeps Tab from moving on.
                    guard word.hasPrefix(prefix), word.utf16.count >= n + 2, ctx.wordAfter.isEmpty else { return false }
                    client.insert(String(word.dropFirst(prefix.count)), replacing: nil)
                    return picked(client)
                }
                client.insert(word, replacing: NSRange(location: ctx.caret - n, length: n + ctx.wordAfter.utf16.count))
            }
        } else {
            // The app doesn't say what is in the field: only finish the word that was typed.
            guard !typed.isEmpty, word.lowercased().hasPrefix(typed.lowercased()), word.count >= typed.count + (byTab && client.actsOnUsedKeys ? 2 : 1) else { return false }
            client.insert(String(word.dropFirst(typed.count)), replacing: nil)
        }
        return picked(client)
    }

    private func picked(_ client: TextClient) -> Bool {
        typed = ""
        anchor = nil
        fix = nil
        lastWasSpace = false
        hide()
        nextWords(settings.mode(for: client.bundleID))
        return true
    }

    /// Called now and then while the strip shows: a click may have moved the caret without a key.
    public func checkCaret() {
        guard shown != nil else { return }
        guard let here = client?.selectedRange() else { return }
        if let was = shownAt, was != here { forget() } else { shownAt = here }
    }
}

/// The engine writes typographic apostrophes; a Mac keyboard types straight ones. Follow what the text uses.
enum Apostrophe {
    static func like(_ text: String, _ word: String) -> String {
        text.contains("’") ? word : word.replacingOccurrences(of: "’", with: "'")
    }
}

/// The text around the caret, read from the app.
struct Context {
    var before = ""
    var wordAfter = ""
    var caret = 0
    var selected = 0
    /// The caret sits inside a word: what is before it isn't a finished word.
    var splitsWord: Bool { !wordAfter.isEmpty }

    /// Web views answer the first question from what they last knew and look afresh only then, so ask until
    /// two answers agree.
    static func settled(_ client: TextClient) -> Context? {
        guard var last = Context(client) else { return nil }
        for _ in 0..<4 {
            guard let next = Context(client) else { return nil }
            if next.caret == last.caret, next.selected == last.selected, next.before == last.before { return next }
            last = next
        }
        return nil
    }

    init?(_ client: TextClient) {
        guard let sel = client.selectedRange(), sel.location != NSNotFound, sel.location >= 0 else { return nil }
        caret = sel.location
        selected = sel.length
        if caret > 0 {
            var got: String?
            for n in [200, 48] where got == nil {
                let len = min(n, caret)
                if let s = client.text(in: NSRange(location: caret - len, length: len)), s.utf16.count == len { got = s }
            }
            guard let got else { return nil }
            before = got
        }
        let after = client.text(in: NSRange(location: caret + selected, length: 24)) ?? ""
        wordAfter = String(after.prefix { $0.isLetter || $0.isNumber || $0 == "'" || $0 == "’" })
    }
}
