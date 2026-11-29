import XCTest

@MainActor
final class ClackpadSimulatorTests: XCTestCase {
    func testKeyboardEditsTextAndInsertsEmoji() {
        continueAfterFailure = false
        executionTimeAllowance = 420
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 25))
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
        XCTAssertTrue(app.buttons["Optical trackpad"].exists)

        for letter in ["h", "e", "l", "l", "o"] { tap(letter, in: app) }
        XCTAssertEqual((field.value as? String)?.lowercased(), "hello")

        app.buttons["Move cursor left"].tap()
        tap("a", in: app)
        XCTAssertEqual((field.value as? String)?.lowercased(), "hellao")
        app.buttons["Move cursor right"].tap()

        symbols.tap()
        tap("1", in: app)
        XCTAssertEqual((field.value as? String)?.lowercased(), "hellao1")
        app.buttons["Delete"].tap()
        XCTAssertEqual((field.value as? String)?.lowercased(), "hellao")

        tap("(", in: app)
        XCTAssertEqual((field.value as? String)?.lowercased(), "hellao()")
        app.buttons["Delete"].tap()
        XCTAssertEqual((field.value as? String)?.lowercased(), "hellao")

        app.buttons["Emoji keyboard"].tap()
        tap("😀", in: app)
        XCTAssertEqual((field.value as? String)?.lowercased(), "hellao😀")

        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Clackpad editing and emoji insertion"
        proof.lifetime = .keepAlways
        add(proof)
    }

    func testBundledDictionaryFindsOcean() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        app.buttons["Dictionary & Thesaurus"].tap()
        let field = app.textFields["Look up a word"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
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

    private func enableKeyboard() {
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
    }

    private func tap(_ label: String, in app: XCUIApplication) {
        let button = app.buttons.matching(NSPredicate(format: "label ==[c] %@", label)).firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 8), "Missing key: \(label)")
        button.tap()
    }
}
