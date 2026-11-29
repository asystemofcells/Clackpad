import XCTest

@MainActor
final class SystemIntegrationTests: XCTestCase {
    func testHomeScreenAddsClackpadWidget() throws {
        continueAfterFailure = false
        executionTimeAllowance = 420
        let app = XCUIApplication()
        app.launch()
        XCUIDevice.shared.press(.home)
        XCUIDevice.shared.press(.home)
        let home = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let icon = try XCTUnwrap(home.icons.allElementsBoundByIndex.first { $0.isHittable && !$0.frame.isEmpty },
                                 home.debugDescription)
        icon.press(forDuration: 1.3)
        let editHome = home.buttons["Edit Home Screen"].firstMatch
        XCTAssertTrue(editHome.waitForExistence(timeout: 5), home.debugDescription)
        editHome.tap()

        let edit = home.buttons["Edit"].firstMatch
        if edit.waitForExistence(timeout: 5) { edit.tap() }
        let addWidget = home.buttons["Add Widget"].firstMatch
        XCTAssertTrue(addWidget.waitForExistence(timeout: 8), home.debugDescription)
        addWidget.tap()

        let search = home.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 10), home.debugDescription)
        search.tap()
        search.typeText("Clackpad")
        let clackpad = home.cells["Clackpad"].firstMatch
        XCTAssertTrue(clackpad.waitForExistence(timeout: 8), home.debugDescription)
        clackpad.tap()
        let confirm = home.buttons.matching(NSPredicate(format: "label ENDSWITH %@", "Add Widget")).firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 10), home.debugDescription)
        confirm.tap()
        let done = home.buttons["Done"].firstMatch
        if done.waitForExistence(timeout: 5) { done.tap() } else { XCUIDevice.shared.press(.home) }
        let widget = home.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS[c] %@", "word of the day"
        )).firstMatch
        XCTAssertTrue(widget.waitForExistence(timeout: 15), home.debugDescription)
        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Clackpad Home Screen widget"
        proof.lifetime = .keepAlways
        add(proof)
    }

    func testShareSheetSavesTextToJotpad() {
        continueAfterFailure = false
        let clackpad = XCUIApplication()
        clackpad.launch()
        let jotpad = clackpad.buttons["Jotpad"]
        if !jotpad.isHittable { clackpad.swipeUp() }
        jotpad.tap()
        clackpad.buttons["New note"].tap()
        let editor = clackpad.textViews["Note Markdown"].firstMatch
        XCTAssertTrue(editor.waitForExistence(timeout: 8), clackpad.debugDescription)
        editor.coordinate(withNormalizedOffset: CGVector(dx: 0.18, dy: 0.15)).tap()
        let title = "Shared Jotpad " + String(UUID().uuidString.prefix(7))
        editor.typeText(title)
        clackpad.buttons["Note export options"].tap()
        clackpad.buttons["Share Markdown"].tap()
        let activities = clackpad.collectionViews["activityCollectionView"]
        XCTAssertTrue(activities.waitForExistence(timeout: 8))
        let target = activities.cells.matching(NSPredicate(format: "label IN %@",
            ["Clackpad", "Save to Jotpad"])).firstMatch
        for _ in 0..<4 where !target.isHittable { activities.swipeLeft() }
        XCTAssertTrue(target.waitForExistence(timeout: 10), clackpad.debugDescription)
        target.tap()
        let save = clackpad.buttons["Save note"].firstMatch
        XCTAssertTrue(save.waitForExistence(timeout: 8), clackpad.debugDescription)
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == true"), object: save)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 8), .completed, clackpad.debugDescription)
        let extensionProof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        extensionProof.name = "Jotpad share extension"
        extensionProof.lifetime = .keepAlways
        add(extensionProof)
        save.tap()
        XCTAssertTrue(save.waitForNonExistence(timeout: 10))

        clackpad.launch()
        if !jotpad.isHittable { clackpad.swipeUp() }
        jotpad.tap()
        let list = clackpad.buttons["List"]
        if list.exists && !list.isSelected { list.tap() }
        XCTAssertTrue(clackpad.buttons["jotpad.note." + title].waitForExistence(timeout: 12), clackpad.debugDescription)
        let proof = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        proof.name = "Jotpad note saved from the share sheet"
        proof.lifetime = .keepAlways
        add(proof)
    }
}
