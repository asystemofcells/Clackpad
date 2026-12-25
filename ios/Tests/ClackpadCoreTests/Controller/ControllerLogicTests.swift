import XCTest
@testable import ClackpadCore

final class ControllerLogicTests: XCTestCase {
    func prefs(_ v: [String: Any] = [:]) -> Prefs { Prefs(store: InMemoryPrefStore(v)) }

    // MARK: ctrl combos
    func testCtrlDefaults() {
        XCTAssertEqual(CtrlComboMap.ctrlAction(letter: "C", prefs: prefs()), "copy")
        XCTAssertNil(CtrlComboMap.ctrlAction(letter: "q", prefs: prefs()))
    }
    func testCtrlUserMapValidatesAndFallsBack() {
        let p = prefs(["ctrl_combos": #"{"Q":"undo","b":"explode","zz":"copy"}"#])
        XCTAssertEqual(CtrlComboMap.ctrlAction(letter: "q", prefs: p), "undo")
        XCTAssertNil(CtrlComboMap.ctrlAction(letter: "b", prefs: p))
        XCTAssertEqual(CtrlComboMap.ctrlAction(letter: "v", prefs: p), "paste")
        XCTAssertEqual(CtrlComboMap.ctrl("not json"), CtrlComboMap.defaultCtrl)
    }
    func testCtrlShiftTier() {
        let p = prefs(["ctrl_shift_combos": #"{"h":"hidekb","e":"emoji","x":"bogus"}"#])
        XCTAssertEqual(CtrlComboMap.ctrlShiftAction(letter: "H", prefs: p), "hidekb")
        XCTAssertNil(CtrlComboMap.ctrlShiftAction(letter: "x", prefs: p))
        XCTAssertNil(CtrlComboMap.ctrlShiftAction(letter: "a", prefs: prefs()))
    }

    // MARK: gestures
    func testGestureBindings() {
        XCTAssertEqual(GestureBindings.action(for: "2left", prefs: prefs()), "wordjump")
        XCTAssertNil(GestureBindings.action(for: "3up", prefs: prefs()))
        XCTAssertEqual(GestureBindings.action(for: "3up", prefs: prefs(["gest_3up": "hidekb"])), "hidekb")
        XCTAssertNil(GestureBindings.action(for: "2left", prefs: prefs(["multi_gestures": false])))
        XCTAssertEqual(GestureBindings.action(for: "undo", prefs: prefs()), "undo")
        XCTAssertEqual(GestureBindings.direction(of: "2left"), -1)
        XCTAssertEqual(GestureBindings.direction(of: "2right"), 1)
    }

    // MARK: smart actions
    func testSmartActionLinks() {
        XCTAssertEqual(SmartActionLinks.url(type: "phone", text: "+1 555-123-4567"), "tel:+15551234567")
        XCTAssertEqual(SmartActionLinks.url(type: "address", text: "12 Main St"), "https://maps.apple.com/?q=12%20Main%20St")
        XCTAssertTrue(SmartActionLinks.endsSentenceOrEmoji("done."))
        XCTAssertTrue(SmartActionLinks.endsSentenceOrEmoji("yay 🎉"))
        XCTAssertFalse(SmartActionLinks.endsSentenceOrEmoji("word"))
        XCTAssertTrue(SmartActionLinks.isSafeURL("tel:123"))
        XCTAssertFalse(SmartActionLinks.isSafeURL("javascript:alert(1)"))
        XCTAssertEqual(SmartActionLinks.appLaunchURLs(phone: "555 1234").count, 5)
        XCTAssertEqual(SmartActionLinks.copyChip(type: "phone"), "Copy number")
        XCTAssertEqual(SmartActionLinks.copyChip(type: "email"), "Copy email")
        XCTAssertNil(SmartActionLinks.copyChip(type: "date"))
    }

    // MARK: auto-translate
    func testClosedSegment() {
        XCTAssertEqual(AutoTranslate.closedSegment(text: "Hello there. How are you? ", mode: "sentence", last: ""), "How are you?")
        XCTAssertNil(AutoTranslate.closedSegment(text: "Hello there.", mode: "sentence", last: ""))
        XCTAssertNil(AutoTranslate.closedSegment(text: "Hi. ", mode: "sentence", last: "Hi."))
        XCTAssertEqual(AutoTranslate.closedSegment(text: "a\nfirst para\n", mode: "paragraph", last: ""), "first para")
        XCTAssertNil(AutoTranslate.closedSegment(text: "x. ", mode: "off", last: ""))
        XCTAssertFalse(AutoTranslate.eligible(proUnlocked: true, mode: "sentence", privateField: true))
    }
    func testSwapSafety() {
        XCTAssertEqual(AutoTranslate.swap(window: "x Hola. ", source: "Hola.", translated: "Hello."), .replace(before: 6, text: "Hello. "))
        XCTAssertNil(AutoTranslate.swap(window: "Hola. y", source: "Hola.", translated: "Hello."))   // typed on
        XCTAssertNil(AutoTranslate.swap(window: "Hol", source: "Hola.", translated: "Hello."))       // backspaced
        XCTAssertNil(AutoTranslate.swap(window: "Hola. ", source: "Hola.", translated: "Hola."))
    }

    // MARK: navigation
    func testTextNavigation() {
        XCTAssertEqual(TextNavigation.deleteWordBackwardCount(before: "hello world  "), 7)
        XCTAssertEqual(TextNavigation.deleteWordBackwardCount(before: "a ."), 1)
        XCTAssertEqual(TextNavigation.deleteWordForwardCount(after: "  foo bar"), 5)
        XCTAssertEqual(TextNavigation.wordJumpOffset(before: "one two ", after: "", direction: -1), -4)
        XCTAssertEqual(TextNavigation.wordJumpOffset(before: "", after: ", three x", direction: 1), 7)
        XCTAssertEqual(TextNavigation.wordAround(before: "he said hel", after: "lo there").left, 3)
        XCTAssertEqual(TextNavigation.wordAround(before: "he said hel", after: "lo there").right, 2)
        XCTAssertEqual(TextNavigation.lineBounds(before: "a\nbcd", after: "ef\ng").toStart, 3)
        XCTAssertEqual(TextNavigation.lineBounds(before: "a\nbcd", after: "ef\ng").toEnd, 2)
        XCTAssertEqual(TextNavigation.paragraphBounds(before: "p1\n\nab", after: "c\n\np3").toStart, 2)
    }
    func testVerticalOffset() {
        // caret after "ab" on line 2 of "xyz\nabcd\nqr"
        XCTAssertEqual(TextNavigation.verticalOffset(before: "xyz\nab", after: "cd\nqr", lines: 1), 5)   // -> "qr|" (col clamps to 2)
        XCTAssertEqual(TextNavigation.verticalOffset(before: "xyz\nab", after: "cd\nqr", lines: -1), -4) // -> "xy|z"
        XCTAssertEqual(TextNavigation.verticalOffset(before: "ab", after: "cd", lines: -1), -2)
        XCTAssertEqual(TextNavigation.verticalOffset(before: "ab", after: "cd", lines: 1), 2)
    }
    func testUtf16Offset() {
        XCTAssertEqual(TextNavigation.utf16Offset(characters: -2, before: "a😀b", after: ""), -3)
        XCTAssertEqual(TextNavigation.utf16Offset(characters: 1, before: "", after: "😀"), 2)
    }

    // MARK: proxy editor
    func testProxyEditorOps() {
        let d = StringDocument("hello wrld", caret: 10)
        let e = ProxyEditor(doc: d)
        e.apply([.replace(before: 4, text: "world"), .commit(" ")])
        XCTAssertEqual(d.text, "hello world ")
        d.caret = 6
        e.apply([.deleteAround(before: 1, after: 5)])
        XCTAssertEqual(d.text, "hello ")
        e.apply([.moveCaret(-2)])
        XCTAssertEqual(d.caret, 3)
        XCTAssertTrue(e.isSelfEditInFlight)
    }
    func testProxyEditorEmoji() {
        let d = StringDocument("a😀b", caret: 3)
        let e = ProxyEditor(doc: d)
        e.moveCaret(characters: -2)
        XCTAssertEqual(d.caret, 1)
    }
    func testScrub() {
        let d = StringDocument("one two three")
        let e = ProxyEditor(doc: d)
        e.scrub(words: 2)
        XCTAssertEqual(d.text, "one ")
        e.scrub(words: -1)
        XCTAssertEqual(d.text, "one two ")
        e.endScrub(); e.scrub(words: -1)
        XCTAssertEqual(d.text, "one two ")
    }
    func testReplaceSelection() {
        let d = StringDocument("abc def"); d.caret = 4; d.selectionLength = 3
        ProxyEditor(doc: d).replace(before: 0, after: 0, with: "XYZ")
        XCTAssertEqual(d.text, "abc XYZ")
    }

    // MARK: remote AI
    func testOpenAIRequest() throws {
        let c = ByoConfig(endpoint: "https://api.example.com/v1/chat/completions", key: "k", model: "")
        XCTAssertEqual(c.provider, .openAI)
        let r = try RemoteAIRequest.build(c, system: "s", user: "u", temperature: 0.6)
        XCTAssertEqual(r.headers["Authorization"], "Bearer k")
        let o = try JSONSerialization.jsonObject(with: r.body) as! [String: Any]
        XCTAssertEqual(o["model"] as? String, "gpt-4o-mini")
        let resp = #"{"choices":[{"message":{"content":" hi "}}]}"#.data(using: .utf8)!
        XCTAssertEqual(try RemoteAIRequest.parse(.openAI, status: 200, data: resp), "hi")
        XCTAssertThrowsError(try RemoteAIRequest.parse(.openAI, status: 401, data: resp))
    }
    func testAnthropicRequest() throws {
        let c = ByoConfig(endpoint: "https://api.anthropic.com", key: "k", model: "")
        XCTAssertEqual(c.provider, .anthropic)
        let r = try RemoteAIRequest.build(c, system: "s", user: "u", temperature: 0.6)
        XCTAssertEqual(r.url.absoluteString, "https://api.anthropic.com/v1/messages")
        XCTAssertEqual(r.headers["anthropic-version"], "2023-06-01")
        let o = try JSONSerialization.jsonObject(with: r.body) as! [String: Any]
        XCTAssertNil(o["temperature"])
        let resp = #"{"content":[{"type":"thinking","thinking":""},{"type":"text","text":"ok"}],"stop_reason":"end_turn"}"#.data(using: .utf8)!
        XCTAssertEqual(try RemoteAIRequest.parse(.anthropic, status: 200, data: resp), "ok")
        let ref = #"{"content":[],"stop_reason":"refusal"}"#.data(using: .utf8)!
        XCTAssertThrowsError(try RemoteAIRequest.parse(.anthropic, status: 200, data: ref))
    }
    func testGeminiRequest() throws {
        let c = ByoConfig(endpoint: "https://generativelanguage.googleapis.com", key: "k", model: "")
        let r = try RemoteAIRequest.build(c, system: "s", user: "u", temperature: 0.3)
        XCTAssertEqual(r.url.absoluteString, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent")
        XCTAssertEqual(r.headers["x-goog-api-key"], "k")
        let resp = #"{"candidates":[{"content":{"parts":[{"text":"hola"}]}}]}"#.data(using: .utf8)!
        XCTAssertEqual(try RemoteAIRequest.parse(.gemini, status: 200, data: resp), "hola")
    }
    func testNotConfigured() {
        XCTAssertThrowsError(try RemoteAIRequest.build(ByoConfig(endpoint: "", key: "", model: ""), system: "", user: "", temperature: 0))
        XCTAssertThrowsError(try RemoteAIRequest.build(ByoConfig(endpoint: "ftp://x", key: "k", model: ""), system: "", user: "", temperature: 0))
        XCTAssertEqual(AIPrompts.firstWord("  Hello, world"), "Hello")
    }

    // MARK: feedback
    func testFeedbackPlan() {
        let p = prefs()
        let h = FeedbackPlan.haptic(type: "key", prefs: p)!
        XCTAssertEqual(h.intensity, 0.7, accuracy: 0.0001)
        XCTAssertEqual(h.style, "auto")
        XCTAssertNil(FeedbackPlan.haptic(type: "autocorrect", prefs: p))
        XCTAssertNil(FeedbackPlan.haptic(type: "key", prefs: prefs(["vibrate_on": false])))
        XCTAssertEqual(FeedbackPlan.haptic(type: "del", prefs: prefs(["hap_style_del": "heavy"]))?.style, "heavy")
        XCTAssertEqual(FeedbackPlan.haptic(type: "trackpad", prefs: p)!.intensity, 0.14, accuracy: 0.0001)
        XCTAssertNil(FeedbackPlan.sound(type: "key", prefs: p, pro: false))
        XCTAssertEqual(FeedbackPlan.sound(type: "key", prefs: prefs(["key_sound": "thock"]), pro: false), "thock")
        XCTAssertNil(FeedbackPlan.sound(type: "suggest", prefs: prefs(["key_sound": "thock"]), pro: false))
        XCTAssertNil(FeedbackPlan.sound(type: "key", prefs: prefs(["key_sound": "custom"]), pro: false))
        let w = FeedbackPlan.customWaveform(#"{"timings":[0,20,30,10],"amplitudes":[0,255,0,128]}"#, intensity: 1)!
        XCTAssertEqual(w.count, 4)
        XCTAssertEqual(w[1].amplitude, 1, accuracy: 0.001)
    }
    func testWavSynth() {
        let d = KeySoundSynth.wav(style: "clack")
        XCTAssertEqual(String(decoding: d.prefix(4), as: UTF8.self), "RIFF")
        XCTAssertGreaterThan(d.count, 44)
    }
    func testProStatus() {
        XCTAssertFalse(ProStatus.isUnlocked(prefs()))
        XCTAssertTrue(ProStatus.isUnlocked(prefs(["pro_unlocked": true])))
    }
}
