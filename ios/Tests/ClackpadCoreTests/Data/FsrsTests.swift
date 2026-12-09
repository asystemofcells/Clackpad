import Foundation
import XCTest
@testable import ClackpadCore

/// Port of FsrsTest.kt (py-fsrs golden sequences, Leitner migration, fuzz bounds).
final class FsrsTests: XCTestCase {
    struct S { let grade: Int, at: Int64, state: Int, step: Int?, stability: Double, difficulty: Double, interval: Int64
        init(_ g: Int, _ a: Int64, _ s: Int, _ st: Int?, _ stab: Double, _ d: Double, _ i: Int64) {
            grade = g; at = a; state = s; step = st; stability = stab; difficulty = d; interval = i } }
    let golden: [String: [S]] = [
        "good_x5_daily": [
            S(3, 0, 1, 1, 2.3065, 2.118103970459016, 600000),
            S(3, 1440, 2, nil, 7.31530074407728, 2.111214235785395, 604800000),
            S(3, 5760, 2, nil, 19.833473465759585, 2.1043313908464483, 1728000000),
            S(3, 20160, 2, nil, 53.9845924297574, 2.0974554287524403, 4665600000),
            S(3, 57600, 2, nil, 129.81350858958794, 2.0905863426205262, 11232000000),
        ],
        "again_then_good": [
            S(1, 0, 1, 0, 0.212, 6.4133, 60000),
            S(3, 1, 1, 1, 0.24668918777567272, 6.402115069296838, 600000),
            S(3, 11, 2, nil, 0.2842063592758949, 6.3909413235243795, 86400000),
            S(3, 1440, 2, nil, 0.32439327450133126, 6.379778751497693, 86400000),
            S(1, 4320, 3, 0, 0.15578198321582534, 8.79528626241862, 600000),
            S(3, 4330, 2, nil, 0.18498509995406315, 8.781719345453038, 86400000),
            S(3, 7200, 2, nil, 0.9532340505835473, 8.768165995404422, 86400000),
        ],
        "easy_first": [
            S(4, 0, 2, nil, 8.2956, 1.0, 691200000),
            S(4, 21600, 2, nil, 95.50778429167745, 1.0, 8294400000),
            S(2, 57600, 2, nil, 144.31874094852216, 4.010608969296839, 12441600000),
            S(3, 86400, 2, nil, 189.02225184701712, 4.00182672962438, 16329600000),
        ],
        "hard_path": [
            S(2, 0, 1, 0, 1.2931, 5.112170705601056, 330000),
            S(2, 1, 1, 0, 1.2931, 6.7404595108297, 330000),
            S(2, 11, 1, 0, 1.2931, 7.821393497998797, 330000),
            S(2, 2880, 1, 0, 2.349235459771315, 8.538967850205447, 330000),
            S(2, 7200, 1, 0, 4.27467855619698, 9.015327144165033, 330000),
        ],
        "same_day_twice": [
            S(3, 0, 1, 1, 2.3065, 2.118103970459016, 600000),
            S(3, 5, 2, nil, 2.3065, 2.111214235785395, 172800000),
            S(3, 20, 2, nil, 2.3065, 2.1043313908464483, 172800000),
            S(3, 600, 2, nil, 2.3065, 2.0974554287524403, 172800000),
            S(3, 4320, 2, nil, 10.98445997652716, 2.0905863426205262, 950400000),
        ],
        "lapse_deep": [
            S(3, 0, 1, 1, 2.3065, 2.118103970459016, 600000),
            S(3, 11, 2, nil, 2.3065, 2.111214235785395, 172800000),
            S(1, 7200, 3, 0, 0.661548852925064, 7.392238132342694, 600000),
            S(1, 7210, 3, 0, 0.24134960216726875, 9.128074776178583, 600000),
            S(3, 7225, 2, nil, 0.2784553686952893, 9.114175070699241, 86400000),
            S(4, 28800, 2, nil, 3.718257918473482, 8.803402028065472, 345600000),
        ],
    ]
    func run(_ name: String) {
        let s = Fsrs(enableFuzzing: false)
        var card = FsrsCard(due: 0)
        for (i, e) in golden[name]!.enumerated() {
            let now = e.at * 60_000
            card = s.review(card, Grade.of(e.grade), now)
            let w = "\(name) step \(i)"
            XCTAssertEqual(e.state, card.state.value, w)
            XCTAssertEqual(e.step, card.step, w)
            XCTAssertEqual(e.stability, card.stability!, accuracy: max(abs(e.stability) * 1e-12, 1e-12), w)
            XCTAssertEqual(e.difficulty, card.difficulty!, accuracy: max(abs(e.difficulty) * 1e-12, 1e-12), w)
            XCTAssertEqual(e.interval, card.due - now, w)
            XCTAssertEqual(now, card.lastReview, w)
        }
    }
    func testGoodEveryTime() { run("good_x5_daily") }
    func testAgainThenGood() { run("again_then_good") }
    func testEasyFirst() { run("easy_first") }
    func testHardPath() { run("hard_path") }
    func testSameDayTwice() { run("same_day_twice") }
    func testLapseDeep() { run("lapse_deep") }
    func testDefaultWeights() {
        XCTAssertEqual([0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614,
                        0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542], FsrsParams.defaults)
    }
    func testRetrievability() {
        let s = Fsrs(enableFuzzing: false)
        XCTAssertEqual(0, s.retrievability(FsrsCard(), 0))
        let card = FsrsCard(state: .review, step: nil, stability: 10, difficulty: 5, due: 0, lastReview: 0)
        XCTAssertEqual(1.0, s.retrievability(card, 0), accuracy: 1e-12)
        XCTAssertEqual(0.9, s.retrievability(card, 10 * Fsrs.dayMs), accuracy: 1e-12)
    }
    func testLeitnerMigration() {
        let s = Fsrs(enableFuzzing: false)
        for days in [1, 3, 7, 14, 30] {
            var card = Fsrs.fromLeitnerBox(Fsrs.leitnerIntervalDays.firstIndex(of: days)! + 1, dueAt: 0, lastReview: nil)
            XCTAssertEqual(Double(days), card.stability)
            card.lastReview = nil
            XCTAssertGreaterThanOrEqual(s.review(card, .good, 0).due, Int64(days) * Fsrs.dayMs)
        }
        let expectedD = FsrsParams.defaults[4] - exp(FsrsParams.defaults[5] * 2) + 1.0
        var prev = 0.0
        for box in 1...5 {
            let due: Int64 = 1_700_000_000_000 + Int64(box)
            let c = Fsrs.fromLeitnerBox(box, dueAt: due, lastReview: nil)
            XCTAssertEqual(.review, c.state); XCTAssertNil(c.step); XCTAssertEqual(due, c.due)
            XCTAssertEqual(Double(Fsrs.leitnerIntervalDays[box - 1]), c.stability)
            XCTAssertEqual(expectedD, c.difficulty!, accuracy: 1e-12)
            XCTAssertGreaterThan(c.stability!, prev); prev = c.stability!
        }
        XCTAssertEqual(1, Fsrs.fromLeitnerBox(0, dueAt: 0, lastReview: nil).stability)
        XCTAssertEqual(1, Fsrs.fromLeitnerBox(-7, dueAt: 0, lastReview: nil).stability)
        XCTAssertEqual(30, Fsrs.fromLeitnerBox(99, dueAt: 0, lastReview: nil).stability)
        let out = s.review(Fsrs.fromLeitnerBox(5, dueAt: 0, lastReview: nil), .good, 30 * Fsrs.dayMs)
        XCTAssertGreaterThanOrEqual(out.due - 30 * Fsrs.dayMs, 30 * Fsrs.dayMs)
        XCTAssertEqual(FsrsCard(state: .learning, step: 0), Fsrs.migrateLeitner(3, dueAt: 0))
        XCTAssertEqual(1_000_000_000 - 7 * Fsrs.dayMs, Fsrs.migrateLeitner(3, dueAt: 1_000_000_000).lastReview)
    }
    func testProjectionsOrderedAndDeterministic() {
        let s = Fsrs(enableFuzzing: false)
        let card = FsrsCard(state: .review, step: nil, stability: 12, difficulty: 5, due: 0, lastReview: 0)
        let now = 12 * Fsrs.dayMs
        let a = s.projectedIntervalMs(card, .again, now), h = s.projectedIntervalMs(card, .hard, now)
        let g = s.projectedIntervalMs(card, .good, now), e = s.projectedIntervalMs(card, .easy, now)
        XCTAssertTrue(a <= h && h <= g && g <= e)
        let f = Fsrs(enableFuzzing: true)
        let c40 = FsrsCard(state: .review, step: nil, stability: 40, difficulty: 5, due: 0, lastReview: 0)
        let first = f.projectedIntervalMs(c40, .good, 40 * Fsrs.dayMs)
        for _ in 0..<50 { XCTAssertEqual(first, f.projectedIntervalMs(c40, .good, 40 * Fsrs.dayMs)) }
    }
    func testFuzzBand() {
        let s = Fsrs(enableFuzzing: true)
        let card = FsrsCard(state: .review, step: nil, stability: 40, difficulty: 5, due: 0, lastReview: 0)
        let now = 40 * Fsrs.dayMs
        let unfuzzed = s.projectedIntervalMs(card, .good, now) / Fsrs.dayMs
        for _ in 0..<400 {
            let days = (s.review(card, .good, now).due - now) / Fsrs.dayMs
            XCTAssertGreaterThanOrEqual(days, 2)
            XCTAssertLessThanOrEqual(abs(days - unfuzzed), unfuzzed / 4 + 2)
        }
        let s2 = Fsrs(relearningStepsMs: [], enableFuzzing: true)
        let c2 = FsrsCard(state: .review, step: nil, stability: 2, difficulty: 5, due: 0, lastReview: 0)
        let expected = s2.projectedIntervalMs(c2, .again, 2 * Fsrs.dayMs)
        XCTAssertLessThan(Double(expected), 2.5 * Double(Fsrs.dayMs))
        for _ in 0..<100 { XCTAssertEqual(expected, s2.review(c2, .again, 2 * Fsrs.dayMs).due - 2 * Fsrs.dayMs) }
        for _ in 0..<50 {
            let first = s.review(FsrsCard(), .good, 0)
            XCTAssertEqual(.learning, first.state); XCTAssertEqual(600_000, first.due)
        }
        // Seeded scheduler is reproducible (java.util.Random parity).
        let x = Fsrs(seed: 42), y = Fsrs(seed: 42)
        XCTAssertEqual(x.review(card, .good, now), y.review(card, .good, now))
    }
    func testFloorDaysAndEnums() {
        XCTAssertEqual(0, Fsrs.floorDays(0)); XCTAssertEqual(0, Fsrs.floorDays(Fsrs.dayMs - 1))
        XCTAssertEqual(1, Fsrs.floorDays(Fsrs.dayMs)); XCTAssertEqual(1, Fsrs.floorDays(Fsrs.dayMs + 1))
        XCTAssertEqual(-1, Fsrs.floorDays(-1)); XCTAssertEqual(-1, Fsrs.floorDays(-Fsrs.dayMs))
        XCTAssertEqual(-2, Fsrs.floorDays(-Fsrs.dayMs - 1))
        for g in Grade.allCases { XCTAssertEqual(g, Grade.of(g.value)) }
        XCTAssertEqual(.good, Grade.of(99)); XCTAssertEqual(.learning, CardState.of(0))
    }
}
