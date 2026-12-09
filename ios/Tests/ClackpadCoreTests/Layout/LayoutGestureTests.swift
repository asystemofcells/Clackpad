import XCTest
@testable import ClackpadCore

/// Ported from GestureClassifierTest.kt, SpacebarPullDetectorTest.kt,
/// QuickPullMathTest.kt and TrackpadMathTest.kt.
final class LayoutGestureClassifierTests: XCTestCase {
    func down(_ id: Int, _ x: Double, _ y: Double) -> BoardPointerEvent { BoardPointerEvent(id, .down, x, y) }
    func move(_ id: Int, _ x: Double, _ y: Double) -> BoardPointerEvent { BoardPointerEvent(id, .move, x, y) }

    func together(_ c: GestureClassifier, _ f1: (Double, Double, Double, Double), _ f2: (Double, Double, Double, Double), steps: Int = 50) -> [GestureEvent] {
        var out: [GestureEvent] = []
        for i in 1...steps {
            let t = Double(i) / Double(steps)
            out += c.onEvent(move(1, f1.0 + (f1.2 - f1.0) * t, f1.1 + (f1.3 - f1.1) * t))
            out += c.onEvent(move(2, f2.0 + (f2.2 - f2.0) * t, f2.1 + (f2.3 - f2.1) * t))
        }
        return out
    }
    func swipe(_ c: GestureClassifier, _ dx: Double, _ dy: Double) -> [GestureEvent] {
        _ = c.onEvent(down(1, 100, 300)); _ = c.onEvent(down(2, 140, 300))
        return together(c, (100, 300, 100 + dx, 300 + dy), (140, 300, 140 + dx, 300 + dy))
    }
    func starts(_ e: [GestureEvent]) -> [(String, String)] { e.compactMap { if case .continuousStart(let s, let a) = $0 { return (s, a) }; return nil } }
    func dirs(_ e: [GestureEvent]) -> [Int] { e.compactMap { if case .continuousStep(_, _, let d) = $0 { return d }; return nil } }

    func testSwipeUpVolume() {
        let e = swipe(GestureClassifier(), 0, -100)
        XCTAssertEqual(starts(e).count, 1); XCTAssertEqual(starts(e)[0].0, GestureSlot.twoUp); XCTAssertEqual(starts(e)[0].1, "volume")
        XCTAssertFalse(dirs(e).isEmpty); XCTAssertTrue(dirs(e).allSatisfy { $0 == 1 })
    }
    func testSwipeDown() {
        let e = swipe(GestureClassifier(), 0, 100)
        XCTAssertEqual(starts(e).first?.0, GestureSlot.twoDown); XCTAssertTrue(!dirs(e).isEmpty && dirs(e).allSatisfy { $0 == -1 })
    }
    func testSwipeRightWordJump() {
        let e = swipe(GestureClassifier(), 130, 0)
        XCTAssertEqual(starts(e).first?.0, GestureSlot.twoRight); XCTAssertEqual(starts(e).first?.1, "wordjump")
        XCTAssertTrue(!dirs(e).isEmpty && dirs(e).allSatisfy { $0 == 1 })
    }
    func testSwipeLeft() {
        let e = swipe(GestureClassifier(), -130, 0)
        XCTAssertEqual(starts(e).first?.0, GestureSlot.twoLeft); XCTAssertTrue(dirs(e).allSatisfy { $0 == -1 })
    }
    func testLargeSwipeMultipleSteps() { XCTAssertGreaterThanOrEqual(dirs(swipe(GestureClassifier(), 0, -200)).count, 2) }
    func testOneShotOnce() {
        var cfg = GestureConfig(); cfg.gest2up = "undo"
        let c = GestureClassifier(config: cfg)
        XCTAssertEqual(swipe(c, 0, -100), [.oneShot(slot: GestureSlot.twoUp, action: "undo")])
        XCTAssertTrue((c.onEvent(move(1, 200, 500)) + c.onEvent(move(2, 240, 500))).isEmpty)
    }
    func testNoneConsumes() {
        var cfg = GestureConfig(); cfg.gest2up = "none"
        XCTAssertTrue(swipe(GestureClassifier(config: cfg), 0, -100).isEmpty)
    }
    func testTravelGate() {
        XCTAssertTrue(swipe(GestureClassifier(), 0, -30).isEmpty)
        XCTAssertFalse(swipe(GestureClassifier(), 0, -40).isEmpty)
    }
    func testPinchOut() {
        var cfg = GestureConfig(); cfg.gestPinchOut = "hidekb"
        let c = GestureClassifier(config: cfg)
        _ = c.onEvent(down(1, 100, 300)); _ = c.onEvent(down(2, 140, 300))
        XCTAssertEqual(together(c, (100, 300, 50, 250), (140, 300, 190, 250)), [.oneShot(slot: GestureSlot.pinchOut, action: "hidekb")])
    }
    func testPinchIn() {
        var cfg = GestureConfig(); cfg.gestPinchIn = "tools"
        let c = GestureClassifier(config: cfg)
        _ = c.onEvent(down(1, 0, 300)); _ = c.onEvent(down(2, 200, 300))
        XCTAssertEqual(together(c, (0, 300, 60, 300), (200, 300, 140, 300)), [.oneShot(slot: GestureSlot.pinchIn, action: "tools")])
    }
    func testSmallDistanceChangeIsSwipe() {
        let c = GestureClassifier()
        _ = c.onEvent(down(1, 100, 300)); _ = c.onEvent(down(2, 140, 300))
        XCTAssertTrue(starts(together(c, (100, 300, 85, 200), (140, 300, 155, 200))).contains { $0.0 == GestureSlot.twoUp })
    }
    func testEventNames() {
        XCTAssertEqual(GestureSlot.eventName(GestureSlot.twoUp), "2up")
        XCTAssertEqual(GestureSlot.eventName(GestureSlot.pinchIn), "pinchIn")
        XCTAssertEqual(GestureSlot.eventName(GestureSlot.threeDown), "3down")
    }
}

final class LayoutSpacePullTests: XCTestCase {
    func at(_ x: Double, _ y: Double) -> SpacebarPullDetector { let d = SpacebarPullDetector(); d.onDown(x, y); return d }
    func testDirections() {
        XCTAssertEqual(at(0, 0).onUp(28, 0), .pull(.comma))
        XCTAssertEqual(at(0, 0).onUp(-40, 0), .pull(.period))
        XCTAssertEqual(at(0, 0).onUp(0, 34), .pull(.toggleSecondLanguage))
        XCTAssertEqual(at(0, 0).onUp(0, -50), .pull(.pauseVernacular))
        XCTAssertEqual(SpacebarPullDetector.direction(.comma), "right")
        XCTAssertEqual(SpacebarPullDetector.direction(.period), "left")
        XCTAssertEqual(SpacebarPullDetector.direction(.toggleSecondLanguage), "down")
        XCTAssertEqual(SpacebarPullDetector.direction(.pauseVernacular), "up")
    }
    func testTapAndGates() {
        XCTAssertEqual(at(100, 100).onUp(105, 103), .tap)
        XCTAssertEqual(at(0, 0).onUp(27, 5), .cancelled)
        XCTAssertEqual(at(0, 0).onUp(2, 33), .cancelled)
        XCTAssertEqual(at(0, 0).onUp(30, 32), .cancelled)
        XCTAssertEqual(at(0, 0).onUp(50, 10), .pull(.comma))
        XCTAssertEqual(at(0, 0).onUp(10, -50), .pull(.pauseVernacular))
    }
    func testCancelAndOrphanUp() {
        let d = at(0, 0); d.onCancel(); XCTAssertEqual(d.onUp(28, 0), .cancelled)
        XCTAssertEqual(SpacebarPullDetector().onUp(28, 0), .cancelled)
    }
}

final class LayoutQuickPullTests: XCTestCase {
    func testEngageAndStep() {
        XCTAssertEqual(QuickPullMath.engagePx(0), 30); XCTAssertEqual(QuickPullMath.engagePx(200), 30)
        XCTAssertEqual(QuickPullMath.engagePx(1000), 110, accuracy: 1e-6); XCTAssertEqual(QuickPullMath.engagePx(1400), 154, accuracy: 1e-6)
        XCTAssertEqual(QuickPullMath.stepPx(100, wide: false), 44); XCTAssertEqual(QuickPullMath.stepPx(100, wide: true), 18)
        XCTAssertEqual(QuickPullMath.stepPx(1000, wide: false), 200, accuracy: 1e-6); XCTAssertEqual(QuickPullMath.stepPx(1000, wide: true), 80, accuracy: 1e-6)
    }
    func testShouldEngage() {
        XCTAssertTrue(QuickPullMath.shouldEngage(120, 10, 110))
        XCTAssertFalse(QuickPullMath.shouldEngage(100, 10, 110))
        XCTAssertFalse(QuickPullMath.shouldEngage(120, 200, 110))
        XCTAssertFalse(QuickPullMath.shouldEngage(110, 0, 110))
    }
    func testStepIndex() {
        XCTAssertEqual(QuickPullMath.idxCancel, QuickPullMath.stepIndex(60, 110, 44, 3))
        XCTAssertEqual(QuickPullMath.idxEmpty, QuickPullMath.stepIndex(150, 110, 44, 0))
        XCTAssertEqual(0, QuickPullMath.stepIndex(111, 110, 44, 3))
        XCTAssertEqual(1, QuickPullMath.stepIndex(110 + 44 * 1.5, 110, 44, 3))
        XCTAssertEqual(2, QuickPullMath.stepIndex(110 + 44 * 50, 110, 44, 3))
    }
    func testCanCommit() {
        XCTAssertFalse(QuickPullMath.canCommit(engagedAtMs: 1000, nowMs: 1100))
        XCTAssertTrue(QuickPullMath.canCommit(engagedAtMs: 1000, nowMs: 1140))
        XCTAssertTrue(QuickPullMath.canCommit(engagedAtMs: 0, nowMs: 100, minMs: 100))
    }
}

final class LayoutTrackpadMathTests: XCTestCase {
    func testSensitivityAndSteps() {
        XCTAssertEqual(TrackpadMath.sensitivity(nil), 1); XCTAssertEqual(TrackpadMath.sensitivity(0.1), 0.4)
        XCTAssertEqual(TrackpadMath.sensitivity(5), 2.2); XCTAssertEqual(TrackpadMath.stepX(2), 10); XCTAssertEqual(TrackpadMath.stepY(1), 30)
    }
    func testAccel() {
        XCTAssertEqual(TrackpadMath.accelGain(0, 0.5), 1, accuracy: 1e-4)
        XCTAssertEqual(TrackpadMath.accelGain(14, 0.5), 1.55, accuracy: 1e-4)
        XCTAssertEqual(TrackpadMath.accelGain(28, 0.5), 2.1, accuracy: 1e-4)
        XCTAssertEqual(TrackpadMath.accelGain(200, 0.5), 2.1, accuracy: 1e-4)
        XCTAssertEqual(TrackpadMath.accelGain(5, 0), 1, accuracy: 1e-4)
        XCTAssertEqual(TrackpadMath.accelGain(100, 1), 3.2, accuracy: 1e-4)
    }
    func testGranularity() {
        XCTAssertEqual(TrackpadMath.granularityFor(59.9), "char"); XCTAssertEqual(TrackpadMath.granularityFor(60), "word")
        XCTAssertEqual(TrackpadMath.granularityFor(160), "line")
        XCTAssertEqual(TrackpadMath.selectStep(1, "word"), 80, accuracy: 1e-6); XCTAssertEqual(TrackpadMath.selectStep(1, "line"), 200, accuracy: 1e-6)
    }
    func testAccumulate() {
        let a = TrackpadMath.accumulateAndDrain(0, 25, 0.5, 20); XCTAssertEqual(a.0, 9.5536, accuracy: 1e-3); XCTAssertEqual(a.1, 2)
        let b = TrackpadMath.accumulateAndDrain(0, -25, 0.5, 20); XCTAssertEqual(b.0, -9.5536, accuracy: 1e-3); XCTAssertEqual(b.1, -2)
        let c = TrackpadMath.accumulateAndDrain(15, 5, 0.5, 20); XCTAssertEqual(c.0, 0.9821, accuracy: 1e-3); XCTAssertEqual(c.1, 1)
        XCTAssertEqual(TrackpadMath.accumulateAndDrain(0, 1000, 0.5, 0).1, 0)
    }
    func testBloomMode() {
        XCTAssertEqual(TrackpadMath.normalizePadBloomMode("pad"), "pad"); XCTAssertEqual(TrackpadMath.normalizePadBloomMode("off"), "off")
        XCTAssertEqual(TrackpadMath.normalizePadBloomMode(nil), "keyboard"); XCTAssertEqual(TrackpadMath.normalizePadBloomMode("OFF"), "keyboard")
    }
    func testTrackpadGestureTapIsClick() {
        let g = TrackpadGesture()
        _ = g.touchDown(100, 100, now: 0)
        let out = g.touchUp(101, 100, now: 100)
        XCTAssertFalse(out.isEmpty)
    }
}
