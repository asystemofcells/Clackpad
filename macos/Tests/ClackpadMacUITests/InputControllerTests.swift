import AppKit
import InputMethodKit
import XCTest
import ClackpadCore
import ClackpadMacCore
@testable import ClackpadMacUI

/// Shared by every test here: one runtime, as in the input method's process.
enum World {
    static var secure = false
    static var pasteboard = NSPasteboard(name: NSPasteboard.Name("clackpad-tests"))
    static let folder = FileManager.default.temporaryDirectory.appendingPathComponent("clackpad-mac-ui-\(UUID().uuidString)")
    static let runtime: InputRuntime = {
        _ = NSApplication.shared
        Shared.start(prefs: InMemoryPrefStore(), folder: folder)
        let r = InputRuntime.start(resources: .forTests(), clipboard: .system(pasteboard))
        r.isSecure = { secure }
        r.tools.canRewrite = { false }
        return r
    }()
}

/// Real NSEvents into the code behind the input controller, with a stand-in for the app.
final class InputControllerTests: XCTestCase {
    var field: FakeField!
    var controller: FieldController!

    override func setUp() {
        super.setUp()
        World.secure = false
        field = FakeField()
        let r = World.runtime
        let end = Date().addingTimeInterval(60)
        while !r.engine.isReady, Date() < end { RunLoop.current.run(until: Date().addingTimeInterval(0.05)) }
        controller = FieldController(runtime: r)
        controller.use(field)
        controller.activate()
    }
    override func tearDown() { controller.deactivate(); super.tearDown() }

    static let codes: [Character: UInt16] = [
        "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9, "b": 11, "q": 12, "w": 13, "e": 14, "r": 15, "y": 16, "t": 17,
        "1": 18, "2": 19, "3": 20, "o": 31, "u": 32, "i": 34, "p": 35, "l": 37, "j": 38, "k": 40, ",": 43, "/": 44, "n": 45, "m": 46, ".": 47, "'": 39, "-": 27, " ": 49,
    ]

    func event(_ code: UInt16, _ chars: String, _ flags: NSEvent.ModifierFlags = [], ignoring: String? = nil) -> NSEvent {
        NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: flags, timestamp: 0, windowNumber: 0, context: nil,
                         characters: chars, charactersIgnoringModifiers: ignoring ?? chars, isARepeat: false, keyCode: code)!
    }

    /// Sends a key the way macOS does: the input method first, the text view if it declines.
    @discardableResult
    func press(_ e: NSEvent) -> Bool {
        if controller.handle(e) { return true }
        if e.modifierFlags.isDisjoint(with: [.command, .control]) {
            switch e.keyCode {
            case 51: field.view.deleteBackward(nil)
            case 36: field.view.insertNewline(nil)
            case 48: field.view.insertText("\t", replacementRange: field.view.selectedRange())
            case 53: break
            default: field.view.insertText(e.characters ?? "", replacementRange: field.view.selectedRange())
            }
        }
        return false
    }
    func type(_ s: String) {
        for c in s {
            let lower = Character(c.lowercased())
            press(event(InputControllerTests.codes[lower] ?? 0, String(c), c.isUppercase ? .shift : []))
        }
    }
    func backspace() { press(event(51, "\u{7F}")) }
    func wait(_ s: TimeInterval) { RunLoop.current.run(until: Date().addingTimeInterval(s)) }

    func testCorrectAndTakeBack() {
        type("I saw teh ")
        XCTAssertEqual(field.view.string, "I saw the ")
        backspace()
        XCTAssertEqual(field.view.string, "I saw teh")
        type(" recieve ")
        XCTAssertEqual(field.view.string, "I saw teh receive ")
    }

    func testStripShowsAndPicks() {
        type("I am going tomor")
        wait(0.6)
        XCTAssertTrue(World.runtime.strip.isVisible)
        XCTAssertEqual(World.runtime.strip.view.cells.first?.text, "tomorrow")
        XCTAssertTrue(press(event(18, "1", .control)))
        XCTAssertEqual(field.view.string, "I am going tomorrow")
        XCTAssertFalse(World.runtime.strip.isVisible)
    }

    func testClickOnTheStrip() {
        type("I am going tomor")
        wait(0.6)
        let v = World.runtime.strip.view, r = v.cells[0].rect
        let at = v.convert(CGPoint(x: r.midX, y: r.midY), to: nil)
        for t in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
            let e = NSEvent.mouseEvent(with: t, location: at, modifierFlags: [], timestamp: 0, windowNumber: v.window!.windowNumber, context: nil, eventNumber: 0, clickCount: 1, pressure: 1)!
            v.window!.sendEvent(e)
        }
        XCTAssertEqual(field.view.string, "I am going tomorrow")
    }

    func testPasswordAndTerminal() {
        World.secure = true
        type("teh ")
        XCTAssertFalse(press(event(8, "ç", [.control, .option], ignoring: "c")), "the tools panel stays shut over a password")
        World.secure = false
        XCTAssertEqual(field.view.string, "teh ")
        field.view.string = ""
        field.bundle = "com.apple.Terminal"
        type("teh dont ")
        wait(0.3)
        XCTAssertEqual(field.view.string, "teh dont ")
        XCTAssertFalse(World.runtime.strip.isVisible)
    }

    func testShortcutsFunctionKeysAndDeadKeysPass() {
        XCTAssertFalse(controller.handle(event(0, "a", .command)))
        XCTAssertFalse(controller.handle(event(0, "\u{1}", .control, ignoring: "a")))
        XCTAssertFalse(controller.handle(event(122, "\u{F704}", .function)))
        XCTAssertFalse(controller.handle(event(14, "", .option, ignoring: "e")))
        XCTAssertFalse(controller.handle(event(123, "\u{F702}", [.function, .numericPad])))
        XCTAssertFalse(controller.handle(event(53, "\u{1B}")))
    }

    func testToolsPanelTypesWhileTheFieldKeepsItsCaret() {
        type("Hi ")
        XCTAssertTrue(press(event(8, "ç", [.control, .option], ignoring: "c")))
        XCTAssertTrue(World.runtime.tools.isOpen)
        World.runtime.tools.model?.open(.emoji)
        type("rocket")
        XCTAssertEqual(field.view.string, "Hi ", "the search is typed into the panel")
        press(event(36, "\r"))
        XCTAssertEqual(field.view.string, "Hi 🚀")
        XCTAssertFalse(World.runtime.tools.isOpen)
    }

    func testOverChromiumThePanelHasTheKeyboard() {
        let tools = World.runtime.tools
        final class Page: TextClient {
            var bundleID = "com.example.page", got = "", actsOnUsedKeys = true
            func selectedRange() -> NSRange? { NSRange(location: 0, length: 0) }
            func text(in range: NSRange) -> String? { "" }
            func insert(_ text: String, replacing range: NSRange?) { got += text }
            func caretRect() -> CGRect? { CGRect(x: 300, y: 300, width: 1, height: 16) }
        }
        let page = Page()
        tools.open(for: page)
        XCTAssertTrue(tools.ownsKeyboard)
        tools.model?.open(.symbols)
        for c in "rupee" { _ = tools.handle(Key(.text(String(c)), base: String(c))) }
        _ = tools.handle(Key(.returnKey))
        XCTAssertFalse(tools.isOpen)
        XCTAssertEqual(page.got, "", "not before the page has the keyboard back")
        tools.fieldIsBack(page)
        let end = Date().addingTimeInterval(5)
        while page.got.isEmpty, Date() < end { wait(0.05) }
        XCTAssertEqual(page.got, "₹")
        wait(0.8)
        XCTAssertEqual(page.got, "₹", "once only")
    }

    func testChromiumIsToldByItsEngine() {
        XCTAssertFalse(ChromiumApps.isChromium(URL(fileURLWithPath: "/System/Applications/TextEdit.app")))
        let chrome = URL(fileURLWithPath: "/Applications/Google Chrome.app")
        if FileManager.default.fileExists(atPath: chrome.path) { XCTAssertTrue(ChromiumApps.isChromium(chrome)) }
    }

    func testTransformReplacesTheSelection() {
        field.view.string = "make this loud"
        field.view.setSelectedRange(NSRange(location: 5, length: 9))
        press(event(8, "ç", [.control, .option], ignoring: "c"))
        World.runtime.tools.model?.open(.transform)
        press(event(36, "\r"))
        XCTAssertEqual(field.view.string, "make THIS LOUD")
    }

    func testMenu() {
        let titles = controller.menu().items.map(\.title)
        XCTAssertTrue(titles.first?.hasPrefix("Tools") ?? false)
        XCTAssertTrue(titles.contains { $0.hasPrefix("Off in ") })
        controller.modeOff(nil)
        type("teh ")
        XCTAssertEqual(field.view.string, "teh ")
        controller.modeFull(nil)
        XCTAssertNil(World.runtime.settings.appModes[field.bundle], "back to the built-in rule leaves nothing behind")
    }

    func testClipboardHistoryFromARealPasteboard() {
        let pb = World.pasteboard, settings = World.runtime.settings
        ClipStore.shared.clear()
        settings.keepsClipboard = true
        wait(0.2)
        pb.clearContents(); pb.setString("kept", forType: .string)
        wait(1.2)
        pb.clearContents(); pb.setString("hunter2", forType: .string); pb.setString("", forType: NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType"))
        wait(1.2)
        XCTAssertEqual(ClipStore.shared.list().map(\.text), ["kept"])
        settings.keepsClipboard = false
        wait(0.2)
        pb.clearContents(); pb.setString("later", forType: .string)
        wait(1.0)
        XCTAssertEqual(ClipStore.shared.list().map(\.text), ["kept"])
    }

    func testPlacement() {
        let screen = CGRect(x: 0, y: 0, width: 1000, height: 800), size = CGSize(width: 200, height: 32)
        XCTAssertEqual(Placement.origin(size: size, caret: CGRect(x: 100, y: 400, width: 1, height: 16), screens: [screen]), CGPoint(x: 88, y: 362))
        XCTAssertEqual(Placement.origin(size: size, caret: CGRect(x: 100, y: 10, width: 1, height: 16), screens: [screen]).y, 32, "above when there is no room below")
        XCTAssertEqual(Placement.origin(size: size, caret: CGRect(x: 990, y: 400, width: 1, height: 16), screens: [screen]).x, 796)
        let second = CGRect(x: 1000, y: 0, width: 1000, height: 800)
        XCTAssertGreaterThan(Placement.origin(size: size, caret: CGRect(x: 1500, y: 400, width: 1, height: 16), screens: [screen, second]).x, 1000)
    }
}
