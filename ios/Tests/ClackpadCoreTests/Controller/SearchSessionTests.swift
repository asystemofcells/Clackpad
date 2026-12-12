import XCTest
@testable import ClackpadCore

final class SearchSessionTests: XCTestCase {

    func testTypingAndBackspaceEditTheQueryBuffer() {
        var s = KeyboardSearchSession(kind: .emoji, tabId: "emoji")
        XCTAssertEqual(s.placeholder, "Search emoji")
        XCTAssertEqual(s.apply(.text("c")), .queryChanged)
        XCTAssertEqual(s.apply(.text("a")), .queryChanged)
        XCTAssertEqual(s.apply(.text("t")), .queryChanged)
        XCTAssertEqual(s.query, "cat")
        XCTAssertEqual(s.apply(.backspace), .queryChanged)
        XCTAssertEqual(s.query, "ca")
    }

    func testBackspaceOnEmptyBufferExits() {
        var s = KeyboardSearchSession(kind: .clip, tabId: "clip")
        XCTAssertEqual(s.apply(.backspace), .exit)
        XCTAssertEqual(s.query, "")
    }

    func testLeadingSpaceIsDroppedAndNothingChanges() {
        var s = KeyboardSearchSession(kind: .dict, tabId: "define")
        XCTAssertEqual(s.apply(.space), .none)
        XCTAssertEqual(s.query, "")
        _ = s.apply(.text("a"))
        XCTAssertEqual(s.apply(.space), .queryChanged)
        XCTAssertEqual(s.query, "a ")
    }

    func testQueryIsCappedAtTheKindLimit() {
        var s = KeyboardSearchSession(kind: .emoji, tabId: "emoji", initialQuery: String(repeating: "x", count: 60))
        XCTAssertEqual(s.query.count, SearchModeMath.maxQuery)
        XCTAssertEqual(s.apply(.text("y")), .none)
        var j = KeyboardSearchSession(kind: .jot, tabId: "jot")
        XCTAssertEqual(j.apply(.text(String(repeating: "z", count: 100))), .queryChanged)
        XCTAssertEqual(j.query.count, 100)
    }

    func testInitialQuerySeedsAndNewlinesBecomeSpaces() {
        let s = KeyboardSearchSession(kind: .text, tabId: "macro", placeholder: "Macro name", initialQuery: "My\nmacro")
        XCTAssertEqual(s.query, "My macro")
        XCTAssertEqual(s.placeholder, "Macro name")
        XCTAssertEqual(s.results, ["Done ✓"])
    }

    func testEnterIsSubmitAndDeleteWord() {
        var s = KeyboardSearchSession(kind: .gif, tabId: "gif", initialQuery: "funny cat")
        XCTAssertEqual(s.apply(.enter), .submit)
        XCTAssertEqual(s.deleteWord(), .queryChanged)
        XCTAssertEqual(s.query, "funny ")
        XCTAssertEqual(s.deleteWord(), .queryChanged)
        XCTAssertEqual(s.query, "")
        XCTAssertEqual(s.deleteWord(), .exit)
    }

    func testTapActionsPerKind() {
        var e = KeyboardSearchSession(kind: .emoji, tabId: "emoji")
        e.setResults(["😀", "😂"])
        XCTAssertEqual(e.tap(index: 1), .insertEmoji("😂"))
        XCTAssertEqual(e.tap(index: 5), .ignore)
        var d = KeyboardSearchSession(kind: .dict, tabId: "define")
        d.setResults(["cat", "catch"])
        XCTAssertEqual(d.tap(index: 0), .define("cat"))
        var c = KeyboardSearchSession(kind: .clip, tabId: "clip")
        c.setResults(["a", "b"])
        XCTAssertEqual(c.tap(index: 1), .callbackTap(index: 1))
        var t = KeyboardSearchSession(kind: .text, tabId: "macro", initialQuery: "Hello")
        XCTAssertEqual(t.tap(index: 0), .done(query: "Hello"))
        t.setResults(["ignored"])
        XCTAssertEqual(t.results, ["Done ✓"])
        var a = KeyboardSearchSession(kind: .smartActionApps, tabId: "")
        a.setResults(["Call", "Messages"])
        XCTAssertEqual(a.tap(index: 1), .openApp(label: "Messages"))
        var j = KeyboardSearchSession(kind: .jot, tabId: "jot")
        j.setResults(["Save ✓"])
        XCTAssertEqual(j.tap(index: 0), .jotChip("Save ✓"))
    }

    func testSubmitPicksTopHitOrRawQuery() {
        var e = KeyboardSearchSession(kind: .emoji, tabId: "emoji")
        XCTAssertEqual(e.submit(), .ignore)
        e.setResults(["🐱", "🐈"])
        XCTAssertEqual(e.submit(), .insertEmoji("🐱"))
        var d = KeyboardSearchSession(kind: .dict, tabId: "define", initialQuery: " zzyzx ")
        XCTAssertEqual(d.submit(), .define("zzyzx"))
        d.setResults(["zebra"])
        XCTAssertEqual(d.submit(), .define("zebra"))
        let t = KeyboardSearchSession(kind: .text, tabId: "s", initialQuery: "x")
        XCTAssertEqual(t.submit(), .done(query: "x"))
        XCTAssertEqual(KeyboardSearchSession(kind: .jot, tabId: "jot").submit(), .ignore)
    }

    func testTokenParsing() {
        XCTAssertEqual(KeyboardSearchSession.parse(token: "search:close"), .close)
        XCTAssertEqual(KeyboardSearchSession.parse(token: "search:pick:3"), .pick(3))
        XCTAssertNil(KeyboardSearchSession.parse(token: "search:pick:x"))
        XCTAssertNil(KeyboardSearchSession.parse(token: "search:pick:-1"))
        XCTAssertNil(KeyboardSearchSession.parse(token: "clip"))
    }

    func testOwnership() {
        for k in [KeyboardSearchKind.clip, .stickers, .gif, .text] {
            XCTAssertTrue(KeyboardSearchSession.isTabOwned(k))
            XCTAssertFalse(KeyboardSearchSession.isHostOwned(k))
        }
        for k in [KeyboardSearchKind.emoji, .dict, .smartActionApps] {
            XCTAssertTrue(KeyboardSearchSession.isHostOwned(k))
        }
        XCTAssertFalse(KeyboardSearchSession.isTabOwned(.jot) || KeyboardSearchSession.isHostOwned(.jot))
    }

    func testFilterLabels() {
        let all = ["Call", "WhatsApp", "Messages"]
        XCTAssertEqual(KeyboardSearchSession.filterLabels(all, query: "  "), all)
        XCTAssertEqual(KeyboardSearchSession.filterLabels(all, query: "WHAT"), ["WhatsApp"])
        XCTAssertEqual(KeyboardSearchSession.filterLabels(all, query: "zz"), [])
    }

    // MARK: jot

    func testJotSaveAndSavedBand() {
        var m = JotSearchMachine()
        XCTAssertEqual(m.queryChanged("idea"), [.setResults(["Save ✓"])])
        XCTAssertEqual(m.submit(), [.saveBuffer])
        XCTAssertEqual(m.saved(), [.setResults(["Undo", "Done"])])
        XCTAssertEqual(m.queryChanged(""), [.setResults(["Undo", "Done"])])
        XCTAssertEqual(m.queryChanged("x"), [.end, .typeIntoField("x")])
        XCTAssertEqual(m.chip("Undo"), [.undoLast, .end])
        XCTAssertEqual(m.submit(), [.end])
    }

    func testJotCloseAsksFirstThenDiscards() {
        var m = JotSearchMachine()
        XCTAssertEqual(m.closeRequested(hasText: true), [.setResults(["Discard ✕", "Keep typing"])])
        XCTAssertEqual(m.phase, .confirmDiscard)
        XCTAssertEqual(m.submit(), [.setResults(["Save ✓"])])
        XCTAssertEqual(m.phase, .typing)
        _ = m.closeRequested(hasText: true)
        XCTAssertEqual(m.closeRequested(hasText: true), [.end])
        var empty = JotSearchMachine()
        XCTAssertEqual(empty.closeRequested(hasText: false), [.end])
        var b = JotSearchMachine()
        XCTAssertEqual(b.back(hasText: true), [.setResults(["Discard ✕", "Keep typing"])])
        XCTAssertEqual(b.back(hasText: true), [.setResults(["Save ✓"])])
    }

    func testJotRescue() {
        var m = JotSearchMachine()
        XCTAssertTrue(m.shouldRescue(buffer: "half an idea"))
        XCTAssertFalse(m.shouldRescue(buffer: "  \n"))
        _ = m.saved()
        XCTAssertFalse(m.shouldRescue(buffer: "half an idea"))
    }
}

final class EditCommandTests: XCTestCase {

    func testParse() {
        XCTAssertEqual(EditCommand.parse(token: "edit:word:-1"), .wordMove(-1))
        XCTAssertEqual(EditCommand.parse(token: "edit:word:1"), .wordMove(1))
        XCTAssertEqual(EditCommand.parse(token: "edit:doc:start"), .docEdge(forward: false))
        XCTAssertEqual(EditCommand.parse(token: "edit:doc:end"), .docEdge(forward: true))
        XCTAssertEqual(EditCommand.parse(token: "edit:select:pgdn"), .select(.pgdn))
        XCTAssertEqual(EditCommand.parse(token: "edit:select:paragraph"), .select(.paragraph))
        XCTAssertEqual(EditCommand.parse(token: "edit:delete:word:-1"), .deleteWord(-1))
        XCTAssertEqual(EditCommand.parse(token: "edit:delete:word:1"), .deleteWord(1))
        XCTAssertEqual(EditCommand.parse(token: "edit:delete:line"), .deleteLine)
        XCTAssertEqual(EditCommand.parse(token: "edit:note"), .note)
        XCTAssertNil(EditCommand.parse(token: "edit:select:nope"))
        XCTAssertNil(EditCommand.parse(token: "edit:"))
        XCTAssertNil(EditCommand.parse(token: "clip"))
    }

    func testEveryOverlayEventParses() {
        let actions: [EditOverlayMath.Action] = [.home, .end, .pageUp, .pageDown, .selectWord, .selectLine, .selectParagraph, .selectAll,
                                                 .deleteWord(-1), .deleteWord(1), .deleteLine, .clipboard("note"), .clipboard("c")]
        for a in actions {
            for sel in [true, false] {
                for e in EditOverlayMath.events(a, selecting: sel) {
                    if case .token(let t) = e { XCTAssertNotNil(EditCommand.parse(token: t), t) }
                }
            }
        }
        for dir in ["left", "right", "up", "down"] {
            for u in [EditOverlayMath.Unit.char, .word, .line, .doc] {
                for sel in [true, false] {
                    for e in EditOverlayMath.arrowEvents(dir, selecting: sel, unit: u) {
                        if case .token(let t) = e { XCTAssertNotNil(EditCommand.parse(token: t), t) }
                    }
                }
            }
        }
    }

    func testPlans() {
        XCTAssertEqual(EditCommand.wordMove(-1).plan(before: "hello big", after: " world"), .moveCaret(-3))
        XCTAssertEqual(EditCommand.wordMove(1).plan(before: "hello", after: " big world"), .moveCaret(4))
        XCTAssertEqual(EditCommand.wordMove(1).plan(before: "x", after: ""), .nothing)
        XCTAssertEqual(EditCommand.docEdge(forward: false).plan(before: "a", after: "b"), .moveToEdge(forward: false))
        XCTAssertEqual(EditCommand.deleteWord(-1).plan(before: "hello big", after: ""), .delete(before: 3, after: 0))
        XCTAssertEqual(EditCommand.deleteWord(1).plan(before: "", after: " big world"), .delete(before: 0, after: 4))
        XCTAssertEqual(EditCommand.deleteWord(-1).plan(before: "", after: "x"), .nothing)
        XCTAssertEqual(EditCommand.deleteLine.plan(before: "one\ntw", after: "o\nthree"), .delete(before: 2, after: 1))
        XCTAssertEqual(EditCommand.deleteLine.plan(before: "", after: ""), .nothing)
        XCTAssertEqual(EditCommand.select(.line).plan(before: "a", after: "b"), .selectionUnsupported)
        XCTAssertEqual(EditCommand.note.plan(before: "", after: ""), .saveNote)
    }
}

final class BoardTokenCoverageTests: XCTestCase {

    /// Every row token a user can place (portrait row or landscape quick row) must mean something to the controller
    /// or be handled by the board itself as a modifier event.
    func testEveryRowTokenIsHandled() {
        let boardOwned: Set<String> = ["shift", "ctrl", "alt"]
        for t in RowItemsCodec.allTokens where !boardOwned.contains(t) {
            XCTAssertTrue(BoardTokens.isHandled(t), "row token \(t) falls into 'Coming to iOS soon'")
        }
        for t in FunctionRowModel.names.keys where !boardOwned.contains(t) {
            XCTAssertTrue(BoardTokens.isHandled(t), "named token \(t) falls into 'Coming to iOS soon'")
        }
    }

    func testBoardGeneratedTokensAreHandled() {
        for t in ["tools", "sym", "search:close", "search:pick:2", "action:Copy", "edit:note", "landport_mode_next", "landport_mode_prev",
                  "ext.demo.tab"] {
            XCTAssertTrue(BoardTokens.isHandled(t), t)
        }
        XCTAssertFalse(BoardTokens.isHandled("totally-unknown"))
    }

    func testSearchPlaceholdersMatchKinds() {
        for k in [KeyboardSearchKind.emoji, .dict, .clip, .stickers, .gif, .text, .smartActionApps, .jot] {
            XCTAssertEqual(SearchBandMath.kind(forMode: k.rawValue), k)
            XCTAssertFalse(SearchModeMath.placeholder(k).isEmpty)
        }
    }
}
