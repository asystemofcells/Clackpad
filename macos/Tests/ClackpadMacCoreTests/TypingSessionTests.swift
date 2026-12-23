import XCTest
import ClackpadCore
@testable import ClackpadMacCore

final class TypingSessionTests: SessionTestCase {
    // MARK: correction

    func testCorrectsAtSpace() {
        type("I saw teh ")
        XCTAssertEqual(client.string, "I saw the ")
        XCTAssertEqual(strip.content, .fixed(from: "teh", to: "the"))
        XCTAssertEqual(kept, 1, "only the space that made the correction was kept")
    }

    func testLeavesRightWordsAlone() {
        type("I went home and then we had some tea with them ")
        XCTAssertEqual(client.string, "I went home and then we had some tea with them ")
        XCTAssertEqual(kept, 0)
    }

    func testContractions() {
        type("they dont know and i cant say ")
        XCTAssertEqual(client.string, "They don't know and I can't say ")
    }

    func testApostrophesFollowTheText() {
        type("It’s late and they dont ")
        XCTAssertEqual(client.string, "It’s late and they don’t ")
    }

    func testCapitals() {
        type("hello there. how are you? fine\nyes it is ")
        XCTAssertEqual(client.string, "Hello there. How are you? fine\nYes it is ")
    }

    func testNamesOfDays() {
        type("See you on monday ")
        XCTAssertEqual(client.string, "See you on Monday ")
    }

    func testNoCapitalAfterAbbreviationOrNumber() {
        type("We use tools e.g. hammers, saws etc. and so on ")
        XCTAssertEqual(client.string, "We use tools e.g. hammers, saws etc. and so on ")
    }

    func testBrowserEmptyFieldKeepsItsFirstWord() {
        client.bundleID = "com.google.Chrome"
        session.begin()
        type("how to knit ")
        XCTAssertEqual(client.string, "how to knit ")
    }

    func testPunctuationBeforeTheSpace() {
        type("Give me teh, or \"teh\" ")
        XCTAssertEqual(client.string, "Give me the, or \"the\" ")
    }

    func testAddressesPathsAndNumbersStay() {
        for s in ["www.teh.com ", "teh.txt ", "/usr/teh ", "me@teh.org ", "teh_file ", "recieve2 ", "teh-end ", "#teh ", "iPhone ", "teHe "] {
            client.string = "Open "
            session.forget()
            type(s)
            XCTAssertEqual(client.string, "Open " + s)
        }
    }

    func testReturnAndTabNeverChangeAnything() {
        type("So teh\nSo teh\tso")
        XCTAssertEqual(client.string, "So teh\nSo teh\tso")
        XCTAssertEqual(kept, 0)
    }

    func testCorrectionOffStillPassesEverything() {
        changeSettings { $0.corrects = false; $0.capitalises = false }
        type("teh recieve ")
        XCTAssertEqual(client.string, "teh recieve ")
    }

    func testDoubleSpace() {
        type("That is all  next")
        XCTAssertEqual(client.string, "That is all. next")
        changeSettings { $0.doubleSpacePeriod = false }
        client.string = ""
        session.forget()
        type("That is all  next")
        XCTAssertEqual(client.string, "That is all  next")
    }

    func testHeldSpaceIsJustSpaces() {
        type("word")
        press(Key(.space))
        press(Key(.space, isRepeat: true)); press(Key(.space, isRepeat: true))
        XCTAssertEqual(client.string, "Word   ")
    }

    // MARK: taking it back

    func testBackspaceRestoresTheTypedWord() {
        type("I saw teh ⌫")
        XCTAssertEqual(client.string, "I saw teh")
        XCTAssertNil(strip.content)
        type(" again")
        XCTAssertEqual(client.string, "I saw teh again", "the restored word is not corrected a second time")
        type(" and teh ")
        XCTAssertEqual(client.string, "I saw teh again and teh ", "nor when it is typed again")
        XCTAssertTrue(UserCorrections.neverWords(settings.prefs).contains("teh"))
    }

    func testBackspaceRestoresPunctuationToo() {
        type("I saw teh, ⌫")
        XCTAssertEqual(client.string, "I saw teh,")
    }

    func testTakingBackACapitalTeachesNothing() {
        type("hello ⌫")
        XCTAssertEqual(client.string, "hello")
        type(" there")
        XCTAssertEqual(client.string, "hello there")
        XCTAssertTrue(UserCorrections.neverWords(settings.prefs).isEmpty)
    }

    func testBackspaceLaterIsJustBackspace() {
        type("I saw teh ")
        clock += 60
        type("⌫")
        XCTAssertEqual(client.string, "I saw the")
        type("⌫⌫")
        XCTAssertEqual(client.string, "I saw t")
    }

    func testBackspaceAfterAnotherLetterIsJustBackspace() {
        type("I saw teh c⌫⌫")
        XCTAssertEqual(client.string, "I saw the")
    }

    func testClickingTheTypedWordRestoresIt() {
        type("I saw teh ")
        session.undoFix()
        XCTAssertEqual(client.string, "I saw teh")
    }

    // MARK: standing down

    func testPasswordFieldIsUntouched() {
        secure = true
        type("teh dont ")
        XCTAssertEqual(client.string, "teh dont ")
        XCTAssertEqual(kept, 0)
        settle()
        XCTAssertNil(strip.content)
        XCTAssertEqual(client.inserts.count, 0)
    }

    func testTerminalsAndEditorsAreUntouched() {
        for id in ["com.apple.Terminal", "com.googlecode.iterm2", "com.apple.dt.Xcode", "com.microsoft.VSCode", "com.jetbrains.intellij"] {
            client.bundleID = id
            client.string = ""
            session.begin()
            type("cd teh dont ")
            XCTAssertEqual(client.string, "cd teh dont ", id)
        }
        XCTAssertEqual(kept, 0)
        settle()
        XCTAssertNil(strip.content)
    }

    func testAnAppCanBeTurnedOnOrOff() {
        client.bundleID = "com.apple.Terminal"
        settings.setMode(.full, for: "com.apple.Terminal")
        session.begin()
        type("so teh ")
        XCTAssertEqual(client.string, "So the ")
        settings.setMode(.words, for: "com.apple.Terminal")
        client.string = ""; session.begin()
        type("so teh ")
        XCTAssertEqual(client.string, "so teh ")
        settings.setMode(nil, for: "com.apple.Terminal")
        XCTAssertEqual(settings.mode(for: "com.apple.Terminal"), .off)
    }

    func testShortcutsPassAndEndTheWord() {
        type("I saw teh")
        press(Key(.text("a"), [.command], base: "a"))
        press(Key(.text("a"), [.control], base: "a"))
        XCTAssertEqual(kept, 0)
        type(" ")
        XCTAssertEqual(client.string, "I saw teh ", "after a shortcut the caret may be anywhere: nothing is corrected")
    }

    func testDeadKeysPass() {
        type("caf")
        press(Key(.text(""), [.option], base: "e"))
        press(Key(.text("é"), base: "e"))
        type(" ")
        XCTAssertEqual(client.string, "Café ")
    }

    func testAnAppThatSaysNothingIsNeverEdited() {
        client.isBlind = true
        type("teh dont  ⌫")
        XCTAssertEqual(client.string, "teh dont ")
        XCTAssertEqual(kept, 0)
        XCTAssertEqual(client.inserts.count, 0)
    }

    func testAnAppThatIsBehindIsNotEdited() {
        type("I saw ")
        client.stale = (client.text, client.selection)
        type("teh ")
        XCTAssertEqual(client.string, "I saw teh ")
        client.stale = nil
        type("teh ")
        XCTAssertEqual(client.string, "I saw teh the ")
    }

    func testAWebViewThatAnswersLate() {
        client.bundleID = "com.apple.Safari"
        client.answersLate = true
        session.begin()
        type("I saw teh cat and they dont ")
        XCTAssertEqual(client.string, "I saw the cat and they don't ")
        type("teh ⌫")
        XCTAssertEqual(client.string, "I saw the cat and they don't teh")
    }

    func testChromiumGetsEachKeyOnce() {
        client.actsOnUsedKeys = true
        type("I can recieve ⌫")
        settle(0.1)
        XCTAssertEqual(client.string, "I can recieve")
        XCTAssertTrue(UserCorrections.neverWords(settings.prefs).contains("recieve"))
        changeSettings { $0.tabAccepts = true }
        client.string = ""; session.forget()
        type("tomor")
        _ = waitForStrip()
        press(Key(.tab))
        XCTAssertEqual(client.string, "tomorrow", "Tab finished the word and did nothing else")
        client.string = ""; session.forget()
        type("tomoro")
        _ = waitForStrip()
        press(Key(.tab))
        XCTAssertEqual(client.string, "tomoro\t", "where it can't, Tab is just Tab")
    }

    func testChromiumTypingOnCallsOffTheSwap() {
        client.actsOnUsedKeys = true
        type("I can recieve ⌫s")
        settle(0.3)
        XCTAssertEqual(client.string, "I can receives")
    }

    func testAFieldTheAppEmptiesIsPickedUpAgain() {
        type("hello there")
        client.string = ""
        type("teh")
        settle(0.2)
        type(" ")
        XCTAssertEqual(client.string, "The ")
    }

    func testTheSameWordTwiceInAnAppThatIsBehind() {
        changeSettings { $0.capitalises = false }
        client.string = "so "
        session.forget()
        type("x ")
        type("teh")
        let behind = (client.text, client.selection)
        session.forget()
        client.string = "so x "
        type("x ")
        type("teh")
        client.stale = behind
        press(Key(.space))
        XCTAssertEqual(client.string, "so x x teh ", "the text matches, but not where the caret should be: nothing is changed")
    }

    func testCaretInTheMiddleOfAWord() {
        client.string = "I sawend"
        client.selection = NSRange(location: 2, length: 0)
        session.forget()
        type("teh ")
        XCTAssertEqual(client.string, "I teh sawend")
    }

    func testTypingOverASelection() {
        client.string = "one two"
        client.selection = NSRange(location: 4, length: 3)
        session.forget()
        type("teh ")
        XCTAssertEqual(client.string, "one the ")
        client.selection = NSRange(location: 0, length: 3)
        type(" ")
        XCTAssertEqual(client.string, "  the ")
    }

    func testEmojiBeforeTheWord() {
        client.string = "👨‍👩‍👧 "
        session.forget()
        type("saw teh ⌫")
        XCTAssertEqual(client.string, "👨‍👩‍👧 saw teh")
    }

    func testUndoInTheAppBetweenKeys() {
        type("I saw teh ")
        press(Key(.text("z"), [.command], base: "z"))
        client.string = "I saw teh "
        type("⌫")
        XCTAssertEqual(client.string, "I saw teh")
    }

    /// Everything typed arrives exactly once, whatever Clackpad does with the words.
    func testNoLetterIsLostOrDoubled() {
        let text = "The quick brown fox jumps over the lazy dog, and then it sleeps by the river until morning. Nobody minds at all "
        type(text)
        XCTAssertEqual(client.string, text)
    }

    // MARK: strip

    func testStripOffersWordsAndAcceptsByKey() {
        type("I am going tomor")
        let words = waitForStrip()
        XCTAssertEqual(words.first, "tomorrow")
        XCTAssertLessThanOrEqual(words.count, 3)
        press(Key(.text("1"), [.control], base: "1"))
        XCTAssertEqual(client.string, "I am going tomorrow", "no space is added")
        type(" ")
        XCTAssertEqual(client.string, "I am going tomorrow ")
    }

    func testStripKeepsTheCapital() {
        type("Tomor")
        XCTAssertEqual(waitForStrip().first, "Tomorrow")
    }

    func testControlDigitPassesWithoutAStrip() {
        type("a ")
        settle()
        let before = kept
        press(Key(.text("1"), [.control], base: "1"))
        XCTAssertEqual(kept, before)
    }

    func testTabAcceptsOnlyWhenAskedTo() {
        type("tomor")
        _ = waitForStrip()
        press(Key(.tab))
        XCTAssertEqual(client.string, "tomor\t")
        changeSettings { $0.tabAccepts = true }
        client.string = ""; session.forget()
        type("tomor")
        _ = waitForStrip()
        press(Key(.tab))
        XCTAssertEqual(client.string, "tomorrow")
        press(Key(.tab))
        XCTAssertEqual(client.string, "tomorrow\t")
    }

    func testMidWordPickReplacesTheWholeWord() {
        client.string = "see you tomorow"
        client.selection = NSRange(location: 12, length: 0)
        session.forget()
        type("o⌫")
        let words = waitForStrip()
        guard let i = words.firstIndex(of: "tomorrow") else { return XCTFail("\(words)") }
        XCTAssertTrue(session.pick(i))
        XCTAssertEqual(client.string, "see you tomorrow")
    }

    func testNextWordsWhenAskedFor() {
        type("Thank ")
        settle()
        XCTAssertNil(strip.content)
        changeSettings { $0.strip = .always }
        type("you for ")
        let words = waitForStrip()
        XCTAssertFalse(words.isEmpty)
        XCTAssertTrue(session.pick(0))
        XCTAssertEqual(client.string, "Thank you for " + words[0])
        let more = waitForStrip()
        XCTAssertTrue(session.pick(0))
        XCTAssertEqual(client.string, "Thank you for \(words[0]) \(more.first ?? "?")", "a second pick brings its own space")
    }

    func testStripOffShowsNothing() {
        changeSettings { $0.strip = .off }
        type("tomor")
        settle()
        XCTAssertNil(strip.content)
    }

    func testBlindAppCanStillFinishAWord() {
        client.isBlind = true
        type("tomor")
        XCTAssertEqual(waitForStrip().first, "tomorrow")
        XCTAssertTrue(session.pick(0))
        XCTAssertEqual(client.string, "tomorrow")
    }

    func testClickElsewhereHidesTheStrip() {
        type("I am going tomor")
        _ = waitForStrip()
        session.checkCaret()
        XCTAssertNotNil(strip.content)
        client.selection = NSRange(location: 0, length: 0)
        session.checkCaret()
        XCTAssertNil(strip.content)
        type("⌫")
        XCTAssertEqual(client.string, "I am going tomor")
    }

    // MARK: learning

    func testLearnsAWordTypedThreeTimes() {
        type("we ate frobnitz and frobnitz and frobnitz and ")
        XCTAssertEqual(client.string, "We ate frobnitz and frobnitz and frobnitz and ")
        type("frobn")
        XCTAssertEqual(waitForStrip().first, "frobnitz")
        engine.save()
        settle()
        let file = JSONBlobFile(url: root.appendingPathComponent("learned.json"))
        XCTAssertTrue(VernacularStore.list(file).contains { $0.word == "frobnitz" })
        VernacularStore.forgetAll(file)
        engine.reloadLearnedWords()
        type("⌫⌫⌫⌫⌫frobn")
        settle()
        if case .words(let w)? = strip.content { XCTAssertFalse(w.contains("frobnitz")) }
    }

    func testLearnsNothingWhereItIsOffOrPrivate() {
        secure = true
        type("frobnitz frobnitz frobnitz frobnitz ")
        secure = false
        settings.setMode(.words, for: client.bundleID)
        type("wozzle wozzle wozzle wozzle ")
        engine.save()
        settle()
        XCTAssertTrue(VernacularStore.list(JSONBlobFile(url: root.appendingPathComponent("learned.json"))).isEmpty)
    }

    // MARK: snippets

    func testSnippets() {
        changeSettings { $0.saveSnippet(key: "/addr", text: "12 Lake Road"); $0.saveSnippet(key: "sig", text: "Dear {cursor}, thanks") }
        type("Send to /addr ")
        XCTAssertEqual(client.string, "Send to 12 Lake Road ")
        client.string = ""; session.forget()
        type("sig ")
        XCTAssertEqual(client.string, "Dear , thanks ")
        XCTAssertEqual(client.selection.location, 5, "the caret lands where {cursor} was")
        client.string = ""; session.forget()
        type("go home/addr ")
        XCTAssertEqual(client.string, "Go home/addr ")
    }
}
