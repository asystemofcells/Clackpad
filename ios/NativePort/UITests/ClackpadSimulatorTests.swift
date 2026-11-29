import XCTest

@MainActor
final class ClackpadSimulatorTests: XCTestCase {
    func testAndroidPortraitGridAndSpacePulls() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let field = useClackpad(in: app)
        let keyA = app.buttons.matching(NSPredicate(format: "label ==[c] %@", "a")).firstMatch
        let keyV = app.buttons.matching(NSPredicate(format: "label ==[c] %@", "v")).firstMatch
        let keyB = app.buttons.matching(NSPredicate(format: "label ==[c] %@", "b")).firstMatch
        let delete = app.buttons["Delete"]
        let space = app.buttons["Space"]
        let enter = app.buttons["Return"]
        XCTAssertEqual(keyA.frame.midY, delete.frame.midY, accuracy: 2)
        XCTAssertEqual(space.frame.midY, enter.frame.midY, accuracy: 2)
        XCTAssertLessThan(keyV.frame.midX, space.frame.midX)
        XCTAssertLessThan(space.frame.midX, keyB.frame.midX)
        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Clackpad Android portrait layout on iPhone"
        proof.lifetime = .keepAlways
        add(proof)

        tap("a", in: app)
        let center = space.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        center.press(forDuration: 0.05, thenDragTo: center.withOffset(CGVector(dx: 50, dy: 0)))
        assertText("a,", in: field)
        tap("b", in: app)
        center.press(forDuration: 0.05, thenDragTo: center.withOffset(CGVector(dx: -50, dy: 0)))
        assertText("a,b.", in: field)
    }

    func testPhrasesStayInTheSelectedLearningProfile() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let field = useClackpad(in: app)
        func tools() {
            app.buttons["Keyboard tools"].tap()
            app.buttons["Phrase learning and profiles"].tap()
        }
        func select(_ label: String) {
            let button = app.buttons[label].firstMatch
            XCTAssertTrue(button.isHittable, app.debugDescription)
            if !button.isSelected { button.tap() }
        }
        tools()
        select("Learn phrases")
        select("Learning profile: Work")
        app.buttons["Letters"].tap()
        func enter(_ word: String) {
            for letter in word { tap(String(letter), in: app) }
            app.buttons["Space"].tap()
        }
        for _ in 0..<3 {
            enter("tea")
            enter("mug")
        }
        enter("tea")
        let continuation = app.buttons.matching(NSPredicate(format: "label ==[c] %@", "mug")).firstMatch
        XCTAssertTrue(continuation.waitForExistence(timeout: 8))
        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Clackpad phrase suggestion on iPhone"
        proof.lifetime = .keepAlways
        add(proof)
        continuation.tap()
        assertText(String(repeating: "tea mug ", count: 4), in: field)
        tools()
        select("Learning profile: Personal")
        app.buttons["Letters"].tap()
        enter("tea")
        XCTAssertFalse(continuation.exists)
        tools()
        let option = app.buttons["Learn phrases"].firstMatch
        if option.isSelected { option.tap() }
    }

    func testAnalyticsShowsKeyboardActivityAndPeriodFilters() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        enableKeyboard(fullAccess: true)
        app.activate()
        openAnalytics(in: app)
        let enable = app.buttons["Turn on analytics"]
        if enable.exists { enable.tap() }
        XCTAssertTrue(app.buttons["30 days"].waitForExistence(timeout: 10))
        func wordCount() -> Int {
            let chip = app.descendants(matching: .any)["analytics.kpi.Words"].firstMatch
            return Int(chip.label.filter(\.isNumber)) ?? 0
        }
        let initialCount = wordCount()
        app.navigationBars.buttons.firstMatch.tap()
        app.launch()
        let field = useClackpad(in: app)
        for letter in "analytics" { tap(String(letter), in: app) }
        app.buttons["Space"].tap()
        assertText("analytics ", in: field)
        app.buttons["Done"].tap()
        openAnalytics(in: app)
        let noActivity = app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH %@",
                                                                "To see keyboard activity here")).firstMatch
        if noActivity.exists { app.swipeDown() }
        let chip = app.descendants(matching: .any)["analytics.kpi.Words"].firstMatch
        let increased = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label MATCHES %@",
            NSRegularExpression.escapedPattern(for: (initialCount + 1).formatted()) + "[, ]+Words"), object: chip)
        XCTAssertEqual(XCTWaiter.wait(for: [increased], timeout: 10), .completed, app.debugDescription)
        app.buttons["30 days"].tap()
        XCTAssertTrue(app.buttons["30 days"].isSelected)
        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Clackpad Analytics dashboard on iPhone"
        proof.lifetime = .keepAlways
        add(proof)
    }

    private func openAnalytics(in app: XCUIApplication) {
        let dashboard = app.buttons["Analytics & Trends"]
        for _ in 0..<4 where !dashboard.isHittable { app.swipeUp() }
        XCTAssertTrue(dashboard.isHittable, app.debugDescription)
        dashboard.tap()
    }

    func testKeyboardEditsTextAndInsertsEmoji() {
        continueAfterFailure = false
        executionTimeAllowance = 420
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 25))
        let field = useClackpad(in: app)
        let symbols = app.buttons["Numbers and symbols"]
        XCTAssertTrue(app.buttons["Optical trackpad"].exists)

        for letter in ["h", "e", "l", "l", "o"] { tap(letter, in: app) }
        assertText("hello", in: field)

        app.buttons["Move cursor left"].tap()
        tap("a", in: app)
        assertText("hellao", in: field)
        app.buttons["Move cursor right"].tap()

        symbols.tap()
        tap("1", in: app)
        assertText("hellao1", in: field)
        app.buttons["Delete"].tap()
        assertText("hellao", in: field)

        tap("(", in: app)
        assertText("hellao()", in: field)
        app.buttons["Delete"].tap()
        assertText("hellao", in: field)

        app.buttons["Emoji keyboard"].tap()
        tap("😀", in: app)
        assertText("hellao😀", in: field)

        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Clackpad editing and emoji insertion"
        proof.lifetime = .keepAlways
        add(proof)
    }

    func testClipboardClipTravelsToSystemKeyboard() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let nav = app.buttons["Clipboard"]
        if !nav.isHittable { app.swipeUp() }
        nav.tap()
        let media = app.buttons["GIFs and Stickers"]
        if !media.isHittable { app.swipeUp() }
        media.tap()
        XCTAssertTrue(app.staticTexts["Signing"].waitForExistence(timeout: 12))
        app.navigationBars.buttons["Clipboard"].firstMatch.tap()
        let clip = app.textViews["Clip text"].firstMatch
        XCTAssertTrue(clip.waitForExistence(timeout: 12))
        clip.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.25)).tap()
        switchToSystemKeyboard(in: app)
        let token = "clackpad clip " + String(UUID().uuidString.prefix(6)).lowercased()
        clip.typeText(token)
        app.buttons["Save clip"].tap()
        XCTAssertTrue(app.staticTexts[token].waitForExistence(timeout: 8))

        app.launch()
        let practice = useClackpad(in: app)
        app.buttons["keyboard.clipboard"].tap()
        let paste = app.buttons["Paste " + token]
        XCTAssertTrue(paste.waitForExistence(timeout: 8))
        paste.tap()
        assertText(token, in: practice)
    }

    func testInlineCalculatorAndListContinuation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let field = useClackpad(in: app)
        app.buttons["Numbers and symbols"].tap()
        tap("2", in: app)
        app.buttons["Switch symbols page"].tap()
        tap("+", in: app)
        app.buttons["Switch symbols page"].tap()
        tap("2", in: app)
        assertText("2+2", in: field)
        app.buttons["Switch symbols page"].tap()
        tap("=", in: app)
        assertText("4 ", in: field)

        app.buttons["Letters"].tap()
        app.buttons["Return"].tap()
        app.buttons["Numbers and symbols"].tap()
        tap("-", in: app)
        app.buttons["Space"].tap()
        app.buttons["Letters"].tap()
        for letter in ["t", "a", "s", "k"] { tap(letter, in: app) }
        app.buttons["Return"].tap()
        assertText("4 \n- task\n- ", in: field)
    }

    func testKeyboardLearnsAnUnknownWordAndShowsLocalActivity() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let field = useClackpad(in: app)
        func openPersonalization() {
            if !app.buttons["Learn words"].exists { app.buttons["Keyboard tools"].tap() }
        }
        func configure(_ name: String, enabled: Bool) {
            openPersonalization()
            let option = app.buttons[name].firstMatch
            XCTAssertTrue(option.waitForExistence(timeout: 8))
            if option.isSelected != enabled { option.tap() }
        }
        configure("Learn words", enabled: true)
        configure("Measure typing activity", enabled: true)
        app.buttons["Letters"].tap()

        let suffix = String(UUID().uuidString.lowercased().prefix(3)).compactMap { character -> Character? in
            guard let digit = character.hexDigitValue else { return nil }
            return Array("abcdefghijklmnop")[digit]
        }
        let word = "qzjb" + String(suffix)
        for _ in 0..<3 {
            for character in word { tap(String(character), in: app) }
            app.buttons["Space"].tap()
        }
        assertText(String(repeating: word + " ", count: 3), in: field)
        for character in word.dropLast() { tap(String(character), in: app) }
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label ==[c] %@", word))
            .firstMatch.waitForExistence(timeout: 10))

        openPersonalization()
        app.buttons["View typing activity"].tap()
        let today = app.staticTexts["keyboard.activity.0"]
        XCTAssertTrue(today.waitForExistence(timeout: 10))
        XCTAssertTrue(today.label.contains("characters"))
        XCTAssertFalse(today.label.hasPrefix("Today: 0 characters"))
        app.buttons["Letters"].tap()
        configure("Learn words", enabled: false)
        configure("Measure typing activity", enabled: false)
    }

    func testBundledDictionaryFindsOcean() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        app.buttons["Dictionary & Thesaurus"].tap()
        let field = app.textFields["Look up a word"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        switchToSystemKeyboard(in: app)
        field.typeText("ocean")
        app.buttons["Look up"].tap()
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(
            format: "label CONTAINS[c] %@", "body of water"
        )).firstMatch.waitForExistence(timeout: 15))
    }

    func testCultureLoadsItsBundledKeyboardController() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        app.buttons["Clackpad Culture"].tap()
        XCTAssertTrue(app.webViews["CultureKeyboardReady"].firstMatch.waitForExistence(timeout: 25))
    }

    func testExtensionStudioLoadsAndroidSDKOffline() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let tool = app.buttons["Extension Studio"]
        if !tool.isHittable { app.swipeUp() }
        tool.tap()
        let sdk = app.webViews["ExtensionStudio"]
        let name = sdk.textFields.matching(NSPredicate(format: "value == %@", "My extension")).firstMatch
        XCTAssertTrue(name.waitForExistence(timeout: 25))
        let version = sdk.textFields.matching(NSPredicate(format: "value == %@", "1.0.0")).firstMatch
        XCTAssertTrue(version.exists)
    }

    func testInstalledExtensionInsertsItsTextAction() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let extensions = app.buttons["Installed Extensions"]
        if !extensions.isHittable { app.swipeUp() }
        extensions.tap()
        let sample = app.buttons["Install Hello sample"]
        if sample.waitForExistence(timeout: 5) {
            sample.tap()
            app.alerts.buttons["Install"].tap()
        }
        let enabled = app.switches["Enable text actions"].firstMatch
        XCTAssertTrue(enabled.waitForExistence(timeout: 8))
        if enabled.value as? String != "1" {
            enabled.coordinate(withNormalizedOffset: CGVector(dx: 0.90, dy: 0.5)).tap()
            let state = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", "1"), object: enabled)
            XCTAssertEqual(XCTWaiter.wait(for: [state], timeout: 8), .completed)
        }

        app.launch()
        let field = useClackpad(in: app)
        app.buttons["Keyboard tools"].tap()
        let action = app.buttons["Hello: Say hello"].firstMatch
        XCTAssertTrue(action.waitForExistence(timeout: 10), app.debugDescription)
        action.tap()
        let inserted = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value BEGINSWITH %@", "Hello, world!"),
                                                 object: field)
        XCTAssertEqual(XCTWaiter.wait(for: [inserted], timeout: 10), .completed)
    }

    func testBundledAndroidStickerCanBeFoundAndCopied() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let clipboard = app.buttons["Clipboard"]
        if !clipboard.isHittable { app.swipeUp() }
        clipboard.tap()
        let media = app.buttons["GIFs and Stickers"]
        if !media.isHittable { app.swipeUp() }
        media.tap()
        let query = app.searchFields.firstMatch
        XCTAssertTrue(query.waitForExistence(timeout: 10))
        query.tap()
        switchToSystemKeyboard(in: app)
        query.typeText("toolz laptop")
        let copy = app.buttons["Copy Laptop Code"]
        XCTAssertTrue(copy.waitForExistence(timeout: 10))
        copy.tap()
        XCTAssertTrue(app.staticTexts["Copied Laptop Code. Paste it in an app that accepts images."]
            .waitForExistence(timeout: 10))
    }

    func testBundledGermanDictionaryFindsHaus() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        app.buttons["Dictionary & Thesaurus"].tap()
        let language = app.buttons["dictionary.language"]
        XCTAssertTrue(language.waitForExistence(timeout: 10))
        language.tap()
        app.buttons["Deutsch"].tap()
        let field = app.textFields["Look up a word"]
        field.tap()
        switchToSystemKeyboard(in: app)
        field.typeText("Haus")
        app.buttons["Look up"].tap()
        let definition = app.staticTexts.containing(NSPredicate(format: "label CONTAINS[c] %@", "house, building"))
        XCTAssertTrue(definition.firstMatch.waitForExistence(timeout: 15))
    }

    func testJotpadSavesSearchesAndRestoresMarkdown() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let entry = app.buttons["Jotpad"]
        if !entry.isHittable { app.swipeUp() }
        entry.tap()

        let title = "Test note " + String(UUID().uuidString.prefix(7))
        app.buttons["New note"].tap()
        let editor = app.textViews["Note Markdown"].firstMatch
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        editor.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.12)).tap()
        switchToSystemKeyboard(in: app)
        editor.typeText("# " + title + "\n[[Related idea]] #simulator")
        app.buttons["Save"].tap()

        let search = app.textFields["Search notes"]
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.tap()
        search.typeText(title)
        let note = app.buttons["jotpad.note." + title]
        XCTAssertTrue(note.waitForExistence(timeout: 8))
        note.swipeLeft()
        app.buttons["jotpad.delete." + title].tap()
        XCTAssertTrue(app.buttons["Undo"].waitForExistence(timeout: 8))
        app.buttons["Undo"].tap()
        XCTAssertTrue(note.waitForExistence(timeout: 8))
        note.tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 8))
        XCTAssertTrue((editor.value as? String)?.contains("[[Related idea]] #simulator") == true)
        app.buttons["Save"].tap()
        app.buttons["Graph"].tap()
        app.buttons["All Notes Graph"].tap()
        let close = app.buttons["Done"]
        XCTAssertTrue(close.waitForExistence(timeout: 8))
        close.tap()
        app.buttons["List"].tap()
    }

    func testStudioLoadsBundledKeyboardPreview() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        app.buttons["Clackpad Studio"].tap()
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 15))
        let preview = app.webViews["StudioPreviewReady"].firstMatch
        XCTAssertTrue(preview.waitForExistence(timeout: 25), "Studio did not start its bundled preview")
        let apply = preview.buttons["Apply to iOS Keyboard"]
        XCTAssertTrue(apply.waitForExistence(timeout: 8))
        apply.tap()
        XCTAssertTrue(app.alerts["Keyboard profile applied"].waitForExistence(timeout: 10))
    }

    func testWordbookRevealsAndGradesADueCard() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["CLACKPAD_TEST_WORDBOOK"] = UUID().uuidString
        app.launch()
        app.buttons["Dictionary & Thesaurus"].tap()
        let field = app.textFields["Look up a word"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        switchToSystemKeyboard(in: app)
        field.typeText("lagoon")
        app.buttons["Look up"].tap()
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(
            format: "label CONTAINS[c] %@", "body of water"
        )).firstMatch.waitForExistence(timeout: 15))
        let wordbook = app.buttons["Wordbook"]
        if !wordbook.isHittable { app.swipeUp() }
        wordbook.tap()
        app.buttons["Review"].tap()
        app.buttons["Reveal"].tap()
        let good = app.buttons["review.Good"]
        XCTAssertTrue(good.waitForExistence(timeout: 10))
        good.tap()
        XCTAssertTrue(app.buttons["Reveal"].waitForExistence(timeout: 10))
    }

    func testWidgetDictionaryRouteOpensWordDefinition() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        app.open(URL(string: "clackpad-ios://dictionary?word=ocean")!)
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(
            format: "label CONTAINS[c] %@", "body of water"
        )).firstMatch.waitForExistence(timeout: 15))
        app.buttons["Word Graph"].tap()
        XCTAssertTrue(app.buttons["sea"].firstMatch.waitForExistence(timeout: 10))
    }

    func testWritingToolsReportsTheProofreadingOutcome() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let tool = app.buttons["Writing Tools"]
        if !tool.isHittable { app.swipeUp() }
        tool.tap()
        let status = app.staticTexts["On-device model status"]
        if status.waitForExistence(timeout: 3) { return }
        let editor = app.textViews["Source text"].firstMatch
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        editor.coordinate(withNormalizedOffset: CGVector(dx: 0.18, dy: 0.24)).tap()
        switchToSystemKeyboard(in: app)
        editor.typeText("I has a dog.")
        app.buttons["writing.generate"].tap()
        let outcome = app.staticTexts.matching(NSPredicate(format: "identifier IN %@",
            ["writing.output", "writing.error"])).firstMatch
        XCTAssertTrue(outcome.waitForExistence(timeout: 40))
        if outcome.identifier == "writing.error" {
            XCTAssertTrue(outcome.label.contains("on-device model") || outcome.label.contains("Apple Intelligence"))
            return
        }
        let output = app.staticTexts["writing.output"]
        XCTAssertTrue(output.label.lowercased().contains("dog"))
        XCTAssertNotEqual(output.label, "I has a dog.")
    }

    func testTypingSpeedTestScoresAnExactPrompt() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let view = app.buttons["Typing Speed Test"]
        if !view.isHittable { app.swipeUp() }
        view.tap()
        let prompt = app.staticTexts["Typing test prompt"]
        XCTAssertTrue(prompt.waitForExistence(timeout: 10))
        let editor = app.textViews["Typing test text"].firstMatch
        editor.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.25)).tap()
        switchToSystemKeyboard(in: app)
        editor.typeText(prompt.label)
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(
            format: "label CONTAINS %@", "100%"
        )).firstMatch.waitForExistence(timeout: 10))
        app.buttons["New line"].tap()
        XCTAssertNotEqual(prompt.label, "the quick brown fox jumps over the lazy dog")
    }

    private func useClackpad(in app: XCUIApplication) -> XCUIElement {
        let field = app.textViews["Practice text"].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 20))
        field.tap()
        let symbols = app.buttons["Numbers and symbols"]
        let globe = app.buttons.matching(NSPredicate(format: "label ==[c] %@", "Next keyboard")).firstMatch
        if !symbols.waitForExistence(timeout: 4), !globe.exists {
            enableKeyboard()
            app.activate()
            XCTAssertTrue(app.wait(for: .runningForeground, timeout: 25))
            field.tap()
        }
        for _ in 0..<4 {
            if symbols.waitForExistence(timeout: 5) { break }
            XCTAssertTrue(globe.waitForExistence(timeout: 4), "Enable Clackpad in the simulator's keyboard settings")
            globe.tap()
        }
        XCTAssertTrue(symbols.waitForExistence(timeout: 10))
        return field
    }

    private func enableKeyboard(fullAccess: Bool = false) {
        let settings = XCUIApplication(bundleIdentifier: "com.apple.Preferences")
        settings.launch()
        let general = settings.buttons["com.apple.settings.general"]
        XCTAssertTrue(general.waitForExistence(timeout: 20))
        general.tap()
        let keyboard = settings.buttons["com.apple.settings.general.keyboard"]
        XCTAssertTrue(keyboard.waitForExistence(timeout: 15))
        keyboard.tap()

        let list = settings.buttons.matching(NSPredicate(
            format: "identifier == %@ OR label BEGINSWITH[c] %@", "KEYBOARDS", "Keyboards"
        )).firstMatch
        XCTAssertTrue(list.waitForExistence(timeout: 12))
        list.tap()
        let enabled = settings.descendants(matching: .any).matching(NSPredicate(
            format: "label ==[c] %@ OR identifier == %@", "Clackpad", "xyz.mdhv.clackpad.ios.keyboard"
        )).firstMatch
        if !enabled.exists {
            let add = settings.buttons.matching(NSPredicate(
                format: "identifier == %@ OR label BEGINSWITH %@", "AddNewKeyboard", "Add New Keyboard"
            )).firstMatch
            XCTAssertTrue(add.waitForExistence(timeout: 12))
            add.tap()
            let clackpad = settings.cells["xyz.mdhv.clackpad.ios"].firstMatch
            XCTAssertTrue(clackpad.waitForExistence(timeout: 12))
            clackpad.tap()
        }
        if fullAccess {
            XCTAssertTrue(enabled.waitForExistence(timeout: 10), settings.debugDescription)
            enabled.tap()
            let access = settings.switches["Allow Full Access"].firstMatch
            XCTAssertTrue(access.waitForExistence(timeout: 10), settings.debugDescription)
            if access.value as? String != "1" {
                access.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
                let allow = settings.alerts.buttons["Allow"]
                XCTAssertTrue(allow.waitForExistence(timeout: 10), settings.debugDescription)
                allow.tap()
            }
        }
    }

    private func tap(_ label: String, in app: XCUIApplication) {
        let button = app.buttons.matching(NSPredicate(format: "label ==[c] %@", label)).firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 8), "Missing key: \(label)")
        button.tap()
    }

    private func switchToSystemKeyboard(in app: XCUIApplication) {
        let trackpad = app.buttons["Optical trackpad"]
        if trackpad.waitForExistence(timeout: 2) {
            let globe = app.buttons["Next keyboard"].firstMatch
            XCTAssertTrue(globe.exists)
            globe.tap()
        }
    }

    private func assertText(_ expected: String, in field: XCUIElement,
                            file: StaticString = #filePath, line: UInt = #line) {
        // The keyboard and host run in separate processes. A tap can finish
        // before the host publishes its accessibility value.
        let updated = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value ==[c] %@", expected),
                                                object: field)
        guard XCTWaiter.wait(for: [updated], timeout: 8) != .completed else { return }
        XCTAssertEqual((field.value as? String)?.lowercased(), expected, file: file, line: line)
    }
}
