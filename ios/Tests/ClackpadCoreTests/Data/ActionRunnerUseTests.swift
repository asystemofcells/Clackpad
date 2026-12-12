import XCTest
@testable import ClackpadCore

final class ActionRunnerUseTests: XCTestCase {
    func testTokensPerActionType() {
        let share = ActionSpec.share(id: "s", label: "S", quick: false, template: "{{selection}} {{date}}", subject: "{{title}}")
        XCTAssertEqual(ActionRunnerUse.tokens(share), ["selection", "date", "title"])
        let save = ActionSpec.saveToFolder(id: "f", label: "F", quick: false, folderKey: "dir", fileName: "{{title}}.md",
                                           template: "{{typed}}", append: false, appendKey: nil, appendIn: [])
        XCTAssertEqual(ActionRunnerUse.tokens(save), ["typed", "title"])
        XCTAssertTrue(ActionRunnerUse.tokens(.openSettings(id: "o", label: "O", quick: false)).isEmpty)
    }

    func testReadsFieldOnlyWhenTemplateUsesIt() {
        XCTAssertTrue(ActionRunnerUse.readsField(.insertText(id: "a", label: "A", quick: false, template: "> {{selection}}")))
        XCTAssertTrue(ActionRunnerUse.readsField(.copy(id: "a", label: "A", quick: false, template: "{{title}}")))
        XCTAssertFalse(ActionRunnerUse.readsField(.insertText(id: "a", label: "A", quick: false, template: "{{date}} {{config.x}}")))
        XCTAssertFalse(ActionRunnerUse.readsField(.launchPage(id: "p", label: "P", quick: false, page: "main")))
    }

    func testPasteboardNeed() {
        XCTAssertTrue(ActionRunnerUse.needsPasteboard(.copy(id: "c", label: "C", quick: false, template: "x")))
        XCTAssertTrue(ActionRunnerUse.needsPasteboard(.share(id: "s", label: "S", quick: false, template: "x", subject: "")))
        XCTAssertTrue(ActionRunnerUse.needsPasteboard(.insertText(id: "i", label: "I", quick: false, template: "{{clipboard}}")))
        XCTAssertFalse(ActionRunnerUse.needsPasteboard(.insertText(id: "i", label: "I", quick: false, template: "{{date}}")))
        XCTAssertFalse(ActionRunnerUse.needsPasteboard(.openUri(id: "u", label: "U", quick: false, uriTemplate: "https://x")))
    }
}
