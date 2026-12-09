import XCTest
@testable import ClackpadCore

/// Ported from ScrubDeleteMathTest.kt, CapGeometryTest.kt and LayerStateTest.kt.
final class LayoutScrubDeleteTests: XCTestCase {
    private func math(_ max: Int = ScrubDeleteMath.maxDeletesDefault) -> ScrubDeleteMath { ScrubDeleteMath(keyWidth: 100, minStep: 10, maxDeletes: max) }

    func testDoesNotEngageBelowThreshold() { let m = math(); m.begin(500, 100); XCTAssertEqual(0, m.onSample(466, 100)); XCTAssertFalse(m.engaged) }
    func testEngagesAtThreshold() { let m = math(); m.begin(500, 100); XCTAssertEqual(1, m.onSample(465, 100)); XCTAssertTrue(m.engaged) }
    func testVerticalDominanceBlocks() { let m = math(); m.begin(500, 100); XCTAssertEqual(0, m.onSample(460, 160)); XCTAssertFalse(m.engaged) }
    func testRightwardNeverEngages() { let m = math(); m.begin(500, 100); XCTAssertEqual(0, m.onSample(700, 100)) }
    func testStepsAccumulate() {
        let m = math(); m.begin(500, 100)
        XCTAssertEqual(1, m.onSample(465, 100)); XCTAssertEqual(0, m.onSample(436, 100))
        XCTAssertEqual(1, m.onSample(435, 100)); XCTAssertEqual(3, m.onSample(345, 100)); XCTAssertEqual(5, m.deleted)
    }
    func testBatchEqualsIncremental() {
        let xs = (0...60).map { 500.0 - Double($0) * 5 }
        let a = math(); a.begin(500, 0); var inc = 0
        for x in xs { inc += a.onSample(x, 0) }
        let b = math(); b.begin(500, 0)
        XCTAssertEqual(inc, a.deleted); XCTAssertEqual(inc, b.onSample(xs.last!, 0))
    }
    func testRightwardAfterEngageThenResume() {
        let m = math(); m.begin(500, 0); _ = m.onSample(400, 0)
        let before = m.deleted
        XCTAssertEqual(0, m.onSample(480, 0)); XCTAssertEqual(before, m.deleted)
        XCTAssertEqual(0, m.onSample(460, 0)); XCTAssertEqual(1, m.onSample(450, 0))
    }
    func testCapLimits() {
        let m = math(5); m.begin(5000, 0)
        XCTAssertEqual(1, m.onSample(4960, 0)); XCTAssertEqual(4, m.onSample(0, 0)); XCTAssertEqual(0, m.onSample(-1000, 0)); XCTAssertEqual(5, m.deleted)
    }
    func testMinStepFloors() {
        let m = ScrubDeleteMath(keyWidth: 10, minStep: 10); m.begin(100, 0)
        XCTAssertEqual(0, m.onSample(95, 0)); XCTAssertEqual(1, m.onSample(90, 0)); XCTAssertEqual(0, m.onSample(81, 0)); XCTAssertEqual(1, m.onSample(80, 0))
    }
    func testDeleteRepeatAccelerates() {
        XCTAssertEqual(145, DeleteRepeat.interval(afterCount: 0))
        XCTAssertEqual(136, DeleteRepeat.interval(afterCount: 1))
        XCTAssertEqual(26, DeleteRepeat.interval(afterCount: 100))
    }
}

final class LayoutCapGeometryTests: XCTestCase {
    func testJellySkewTable() {
        XCTAssertEqual(10.5, CapGeometry.jellySkew(0).skewDeg); XCTAssertEqual(0, CapGeometry.jellySkew(0).offsetY)
        XCTAssertEqual(1.2, CapGeometry.jellySkew(4).skewDeg); XCTAssertEqual(39, CapGeometry.jellySkew(4).offsetY)
        XCTAssertEqual(-1.2, CapGeometry.jellySkew(5).skewDeg); XCTAssertEqual(-10.5, CapGeometry.jellySkew(9).skewDeg)
        XCTAssertEqual(CapGeometry.jellySkew(9), CapGeometry.jellySkew(nil))
    }
    func testStonePip() {
        XCTAssertEqual("#7a7540", CapGeometry.stonePip("a"))
        XCTAssertEqual(CapGeometry.stonePip("a"), CapGeometry.stonePip("A"))
        for c in "abcdefghijklmnopqrstuvwxyz" { XCTAssertTrue(CapGeometry.stonePips.contains(CapGeometry.stonePip(c))) }
    }
    func testPopupSizes() {
        XCTAssertTrue(CapGeometry.popupSize("candy", 150, 112) == (168, 141))
        XCTAssertTrue(CapGeometry.popupSize("jelly", 150, 112) == (189, 132))
        for s in ["soft", "sharp", "angled", "jellybean", "blocky", "holo", "stone"] {
            XCTAssertTrue(CapGeometry.popupSize(s, 150, 112) == (195, 123), s)
        }
    }
    func testCssInset() {
        let r = CapGeometry.cssInset(200, 100, 0.02, 0.10, 0.02, 0.10)
        XCTAssertEqual(r[0], 20, accuracy: 1e-4); XCTAssertEqual(r[1], 2, accuracy: 1e-4)
        XCTAssertEqual(r[2], 180, accuracy: 1e-4); XCTAssertEqual(r[3], 98, accuracy: 1e-4)
    }
    func testJellySpaceMap() {
        let o = CapGeometry.jellySpaceMapPoint(0, -8, 351, 226)
        XCTAssertEqual(o.0, 0, accuracy: 1e-4); XCTAssertEqual(o.1, 0, accuracy: 1e-4)
        let f = CapGeometry.jellySpaceMapPoint(702, 444, 351, 226)
        XCTAssertEqual(f.0, 351, accuracy: 1e-3); XCTAssertEqual(f.1, 226, accuracy: 1e-3)
    }
}

final class LayoutLayerStateTests: XCTestCase {
    let n = 4
    func testStartsOnHome() { let s = LayerState(); XCTAssertEqual(0, s.active(n)); XCTAssertEqual(-1, s.held); XCTAssertEqual(-1, s.oneShot); XCTAssertFalse(s.reset()) }
    func testToAndTg() {
        let s = LayerState()
        XCTAssertTrue(s.fire("to", 2)); XCTAssertEqual(2, s.active(n))
        XCTAssertTrue(s.fire("tg", 1)); XCTAssertEqual(1, s.active(n))
        XCTAssertTrue(s.fire("tg", 1)); XCTAssertEqual(0, s.active(n))
        XCTAssertFalse(s.fire("zz", 1))
    }
    func testMoHold() {
        let s = LayerState()
        XCTAssertTrue(s.beginHold(7)); XCTAssertEqual(0, s.active(n))
        XCTAssertTrue(s.commitHold(7, 3)); XCTAssertEqual(3, s.active(n))
        XCTAssertTrue(s.endHold()); XCTAssertEqual(0, s.active(n)); XCTAssertEqual(-1, s.holdPointer)
    }
    func testHoldReleasedBeforeCommit() { let s = LayerState(); _ = s.beginHold(7); XCTAssertFalse(s.endHold()); XCTAssertFalse(s.commitHold(7, 3)) }
    func testSecondFinger() { let s = LayerState(); XCTAssertTrue(s.beginHold(1)); XCTAssertFalse(s.beginHold(2)); XCTAssertFalse(s.commitHold(2, 3)) }
    func testPriority() {
        let s = LayerState()
        s.fire("to", 1); s.fire("osl", 2); XCTAssertEqual(2, s.active(n))
        _ = s.beginHold(9); _ = s.commitHold(9, 3); XCTAssertEqual(3, s.active(n))
        s.endHold(); XCTAssertEqual(2, s.active(n))
        XCTAssertTrue(s.afterKey(wasLayerKey: false)); XCTAssertEqual(1, s.active(n))
    }
    func testOneShot() {
        let s = LayerState(); s.fire("osl", 2)
        XCTAssertFalse(s.afterKey(wasLayerKey: true)); XCTAssertEqual(2, s.active(n))
        XCTAssertTrue(s.afterKey(wasLayerKey: false)); XCTAssertEqual(0, s.active(n))
    }
    func testLit() {
        let s = LayerState()
        XCTAssertFalse(s.isLit("tg", 1)); s.fire("tg", 1); XCTAssertTrue(s.isLit("tg", 1)); XCTAssertTrue(s.isLit("to", 1))
        s.fire("osl", 2); XCTAssertTrue(s.isLit("osl", 2)); XCTAssertFalse(s.isLit("zz", 1))
    }
    func testShrink() { let s = LayerState(); s.fire("to", 3); XCTAssertEqual(3, s.active(4)); XCTAssertEqual(0, s.active(2)) }
}

final class LayoutShiftMachineTests: XCTestCase {
    func testTapCycles() {
        let m = ShiftMachine()
        m.tap(now: 10_000); XCTAssertEqual(m.state, .once)
        m.spendOneShot(); XCTAssertEqual(m.state, .off)
    }
    func testDoubleTapLocks() {
        let m = ShiftMachine()
        m.tap(now: 10_000); m.tap(now: 10_100); XCTAssertEqual(m.state, .locked)
        m.spendOneShot(); XCTAssertEqual(m.state, .locked)
        m.tap(now: 11_000); XCTAssertEqual(m.state, .off)
    }
    func testModifierOneShot() {
        let m = ModifierMachine()
        XCTAssertTrue(m.tap("ctrl")); XCTAssertTrue(m.ctrlOn)
        m.spendOneShot(); XCTAssertFalse(m.ctrlOn)
    }
}
