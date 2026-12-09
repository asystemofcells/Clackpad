import Foundation
import XCTest
@testable import ClackpadCore

/// Port of WpmMathTest.kt.
final class WpmMathTests: XCTestCase {
    @discardableResult
    private func type(_ m: WpmMath.Meter, _ n: Int, _ gap: Int64, _ t0: Int64) -> Int64 {
        var t = t0
        for _ in 0..<n { m.key(t); t += gap }
        return t - gap
    }

    func testSteadyTyping() {
        let m = WpmMath.Meter()
        type(m, 101, 200, 0)
        let s = m.drain()
        XCTAssertEqual(100, s.chars); XCTAssertEqual(20_000, s.activeMs)
        XCTAssertEqual(60.0, WpmMath.wpm(s.chars, s.activeMs)!, accuracy: 1e-9)
    }
    func testPauseEndsBurst() {
        let m = WpmMath.Meter()
        let end = type(m, 51, 200, 0)
        m.key(end + 30_000)
        let s = m.drain()
        XCTAssertEqual(50, s.chars); XCTAssertEqual(10_000, s.activeMs)
    }
    func testTwoSecondBoundary() {
        let a = WpmMath.Meter(); a.key(0); a.key(2_000)
        XCTAssertEqual(2_000, a.drain().activeMs)
        let b = WpmMath.Meter(); b.key(0); b.key(2_001)
        XCTAssertEqual(0, b.drain().activeMs)
    }
    func testIdleBetweenBursts() {
        let m = WpmMath.Meter()
        var t: Int64 = 0
        for _ in 0..<6 { t = type(m, 41, 150, t) + 600_000 }
        let s = m.drain()
        XCTAssertEqual(240, s.chars); XCTAssertEqual(36_000, s.activeMs)
        XCTAssertEqual(80.0, WpmMath.wpm(s.chars, s.activeMs)!, accuracy: 1e-9)
    }
    func testBackspace() {
        let m = WpmMath.Meter()
        m.key(0); m.key(200); m.key(400); m.key(600)
        m.backspace(800); m.backspace(1000)
        m.key(1200); m.key(1400)
        let s = m.drain()
        XCTAssertEqual(3, s.chars); XCTAssertEqual(1_400, s.activeMs)
        let z = WpmMath.Meter(); z.key(0); z.backspace(100); z.backspace(200); z.backspace(300)
        XCTAssertEqual(0, z.drain().chars)
    }
    func testFixedWordCountsOnce() {
        let clean = WpmMath.Meter(); type(clean, 9, 200, 0)
        let fixed = WpmMath.Meter()
        let t = type(fixed, 9, 200, 0)
        fixed.backspace(t + 200); fixed.backspace(t + 400); fixed.key(t + 600); fixed.key(t + 800)
        let c = clean.drain(), f = fixed.drain()
        XCTAssertEqual(8, c.chars); XCTAssertEqual(c.chars, f.chars); XCTAssertGreaterThan(f.activeMs, c.activeMs)
    }
    func testBestBurst() {
        let short = WpmMath.Meter(); type(short, 10, 100, 0); short.finish()
        XCTAssertEqual(0, short.drain().bestWpm10)
        let quick = WpmMath.Meter(); type(quick, 15, 100, 0); quick.finish()
        XCTAssertEqual(0, quick.drain().bestWpm10)
        let ok = WpmMath.Meter(); type(ok, 51, 100, 0); ok.finish()
        XCTAssertEqual(1200, ok.drain().bestWpm10)
        let m = WpmMath.Meter()
        var t = type(m, 51, 200, 0)
        t = type(m, 51, 100, t + 10_000)
        XCTAssertEqual(1200, m.drain().bestWpm10)
        m.key(t + 150_000)
        XCTAssertEqual(1200, m.drain().bestWpm10)
    }
    func testDrainAndFinish() {
        let m = WpmMath.Meter(); type(m, 21, 100, 0)
        XCTAssertFalse(m.drain().isEmpty); XCTAssertTrue(m.drain().isEmpty)
        let f = WpmMath.Meter(); f.key(0); f.key(100); f.finish(); f.key(200)
        XCTAssertEqual(100, f.drain().activeMs)
    }
    func testDayAverageAndTrend() {
        XCTAssertNil(WpmMath.wpm(19, 60_000)); XCTAssertNil(WpmMath.wpm(500, 14_999)); XCTAssertNil(WpmMath.wpm(100, 0))
        XCTAssertEqual(16.0, WpmMath.wpm(20, 15_000)!, accuracy: 1e-9)
        XCTAssertEqual(.UP, WpmMath.trend(Array(repeating: 30.0, count: 7) + Array(repeating: 36.0, count: 7)))
        XCTAssertEqual(.DOWN, WpmMath.trend(Array(repeating: 40.0, count: 7) + Array(repeating: 30.0, count: 7)))
        XCTAssertEqual(.FLAT, WpmMath.trend(Array(repeating: 40.0, count: 7) + Array(repeating: 40.5, count: 7)))
        XCTAssertEqual(.UNKNOWN, WpmMath.trend([30.0, 31.0]))
        XCTAssertEqual(.UP, WpmMath.trend([30.0, nil, 30.0, nil, nil, nil, nil, 40.0, nil, 41.0]))
        XCTAssertEqual(.UNKNOWN, WpmMath.trend(Array(repeating: nil, count: 14)))
    }
}

/// Port of AnalyticsStoreTest.kt.
final class AnalyticsStoreTests: XCTestCase {
    var now: Int64 = 1_790_000_000_000
    var dir: URL!
    var prefs: Prefs!
    var store: AnalyticsStore!
    var today: Int { AnalyticsStore.dayOf(now) }

    override func setUp() {
        dir = DT.tempDir("an")
        prefs = Prefs(store: InMemoryPrefStore())
        store = AnalyticsStore(dir: dir, prefs: prefs, clock: { [unowned self] in self.now })
    }
    override func tearDown() { try? FileManager.default.removeItem(at: dir) }

    @discardableResult
    func write(_ f: (AnalyticsBatch) -> Void) -> Bool { let b = AnalyticsBatch(); f(b); return store.write(b) }
    func pairs(_ a: [(String, Int64)]) -> [String] { a.map { "\($0.0)=\($0.1)" } }

    func testCountsAndDays() {
        XCTAssertTrue(write { $0.add(today, AnalyticsKeys.WORD, "hello", 2); $0.add(today, AnalyticsKeys.WORD, "hello", 3); $0.add(today - 1, AnalyticsKeys.WORD, "hello", 4) })
        XCTAssertTrue(write { $0.add(today, AnalyticsKeys.WORD, "hello", 1) })
        XCTAssertEqual(6, store.sum(AnalyticsKeys.WORD, from: today, to: today, sub: "hello"))
        XCTAssertEqual(4, store.sum(AnalyticsKeys.WORD, from: today - 1, to: today - 1, sub: "hello"))
        XCTAssertEqual(10, store.sum(AnalyticsKeys.WORD, from: today - 5, to: today))
        XCTAssertEqual([today - 1: 4, today: 6], store.daily(AnalyticsKeys.WORD, from: today - 5, to: today))
    }
    func testTopOrder() {
        write { $0.add(today, AnalyticsKeys.WORD, "b", 5); $0.add(today, AnalyticsKeys.WORD, "a", 5); $0.add(today, AnalyticsKeys.WORD, "c", 9); $0.add(today - 1, AnalyticsKeys.WORD, "a", 1) }
        XCTAssertEqual(["c=9", "a=6", "b=5"], pairs(store.top(AnalyticsKeys.WORD, limit: 10, from: today - 3)))
        XCTAssertEqual(["c=9", "a=6"], pairs(store.top(AnalyticsKeys.WORD, limit: 2, from: today - 3)))
        XCTAssertEqual(["c=9", "a=5", "b=5"], pairs(store.top(AnalyticsKeys.WORD, limit: 10, from: today)))
        write { $0.add(today, AnalyticsKeys.WORD, "kubernetes", 12); $0.add(today, AnalyticsKeys.APP_WORDS, "com.x", 99) }
        XCTAssertEqual(["kubernetes=12"], pairs(store.topWords(1)))
    }
    func testNegativeAdjustment() {
        write { $0.add(today, AnalyticsKeys.WORD, "w", 1) }
        write { $0.add(today, AnalyticsKeys.WORD, "w", -1) }
        XCTAssertEqual(0, store.rowCount())
        write { $0.add(today, AnalyticsKeys.WORD, "w", -5) }
        XCTAssertEqual(0, store.sum(AnalyticsKeys.WORD)); XCTAssertEqual(0, store.rowCount())
    }
    func testBestBurstIsMax() {
        write { $0.max(today, AnalyticsKeys.BEST_BURST, "", 412) }
        write { $0.max(today, AnalyticsKeys.BEST_BURST, "", 380) }
        write { $0.max(today, AnalyticsKeys.BEST_BURST, "", 455) }
        XCTAssertEqual(455, store.sum(AnalyticsKeys.BEST_BURST, from: today, to: today))
        write { $0.max(today - 1, AnalyticsKeys.BEST_BURST, "", 500) }
        XCTAssertEqual(500, store.sum(AnalyticsKeys.BEST_BURST, from: today - 3, to: today))
    }
    func testOneRowPerCell() {
        for _ in 0..<50 { write { $0.add(today, AnalyticsKeys.WORD, "same", 1) } }
        XCTAssertEqual(1, store.rowCount()); XCTAssertEqual(50, store.sum(AnalyticsKeys.WORD))
    }
    func testTestRows() {
        write { $0.test(AnalyticsTestRow(ts: 1000, kind: "speedtest", wpm: 40, gross: 45, accuracy: 95, seconds: 12, extra: 43))
                $0.test(AnalyticsTestRow(ts: 2000, kind: "game", wpm: 30, gross: 30, accuracy: 90, seconds: 50, extra: 700)) }
        XCTAssertEqual(["game", "speedtest"], store.tests().map(\.kind))
        XCTAssertEqual(700, store.tests().first?.extra)
        XCTAssertEqual([40.0], store.tests(kind: "speedtest").map(\.wpm))
        for b in 0..<5 { write { for i in 0..<120 { $0.test(AnalyticsTestRow(ts: 3000 + Int64(b * 1000 + i), kind: "speedtest", wpm: 1, gross: 1, accuracy: 1, seconds: 1)) } } }
        XCTAssertEqual(AnalyticsStore.MAX_TESTS, store.tests().count)
        // and a fresh instance reads them back from the file
        let again = AnalyticsStore(dir: dir, prefs: prefs, clock: { [unowned self] in self.now })
        XCTAssertEqual(store.tests(limit: 3), again.tests(limit: 3))
    }
    func testRollUp() {
        let old = today - 120
        // first write of the day rolls up: seed it with a write that pre-dates the old rows
        write { $0.add(old, AnalyticsKeys.WORD, "ancient", 7); $0.add(old - 3, AnalyticsKeys.WORD, "ancient", 5); $0.add(old, AnalyticsKeys.WORDS, "", 40); $0.max(old, AnalyticsKeys.BEST_BURST, "", 612) }
        // (that write already rolled them up, as Android's first write of the day does)
        write { $0.add(today, AnalyticsKeys.WORD, "fresh", 1) }
        let rows = store.rows()
        XCTAssertTrue(rows.allSatisfy { !($0.day >= 1 && $0.day < today - AnalyticsStore.ROLLUP_AFTER_DAYS) })
        let anc = rows.filter { $0.key == AnalyticsKeys.WORD && $0.sub == "ancient" }
        XCTAssertEqual(1, anc.count); XCTAssertEqual(12, anc[0].n); XCTAssertEqual(AnalyticsStore.ROLLED_DAY, anc[0].day)
        XCTAssertEqual(612, store.sum(AnalyticsKeys.BEST_BURST))
        XCTAssertEqual(0, store.sum(AnalyticsKeys.WORD, from: today - 89, to: today, sub: "ancient"))
        XCTAssertEqual(40, store.sum(AnalyticsKeys.WORDS))
    }
    func testRollUpOncePerDay() {
        write { $0.add(today - 30, AnalyticsKeys.WORD, "recent", 3) }
        write { $0.add(today, AnalyticsKeys.WORD, "x", 1) }
        XCTAssertEqual(3, store.sum(AnalyticsKeys.WORD, from: today - 31, to: today - 29, sub: "recent"))
        write { $0.add(today - 200, AnalyticsKeys.WORD, "late", 2) }
        XCTAssertEqual(1, store.rows().filter { $0.day == today - 200 }.count)
        now += 86_400_000
        write { $0.add(today, AnalyticsKeys.WORD, "y", 1) }
        XCTAssertEqual(0, store.rows().filter { $0.day == today - 201 }.count)
        XCTAssertEqual(2, store.sum(AnalyticsKeys.WORD, from: AnalyticsStore.ROLLED_DAY, sub: "late"))
    }
    func testCaps() {
        let perDay = AnalyticsStore.CAPS.first { $0.0 == AnalyticsKeys.WORD }!.1
        write { b in for i in 0..<(perDay + 300) { b.add(today, AnalyticsKeys.WORD, String(format: "w%04d", i), Int64(i + 1)) } }
        let kept = store.top(AnalyticsKeys.WORD, limit: Int.max, from: today, to: today)
        XCTAssertEqual(perDay, kept.count)
        XCTAssertEqual(String(format: "w%04d", perDay + 299), kept.first?.0)
        XCTAssertFalse(kept.contains { $0.0 == "w0000" })
        write { b in for i in 0..<200 { b.add(today, AnalyticsKeys.LOOKUP_KIND, "k\(i)", 1) } }
        XCTAssertEqual(200, store.top(AnalyticsKeys.LOOKUP_KIND, limit: Int.max).count)
    }
    func testRolledBucketCapped() {
        let rolled = AnalyticsStore.CAPS.first { $0.0 == AnalyticsKeys.WORD }!.2
        now -= 86_400_000 * 2   // write the old rows on a day whose roll-up already ran
        write { $0.add(AnalyticsStore.dayOf(now), AnalyticsKeys.WORDS, "", 1) }
        let old = today - 200
        for chunk in 0..<10 { write { b in for i in 0..<500 { b.add(old - chunk, AnalyticsKeys.WORD, "o\(chunk)_\(i)", Int64(i + 1)) } } }
        now += 86_400_000 * 2
        write { $0.add(today, AnalyticsKeys.WORD, "now", 1) }
        let n = store.rows().filter { $0.day == AnalyticsStore.ROLLED_DAY && $0.key == AnalyticsKeys.WORD }.count
        XCTAssertLessThanOrEqual(n, rolled)
        XCTAssertGreaterThan(n, 0)
    }
    func testSizeCap() {
        store.maxBytes = 200_000
        for day in 0..<12 { write { b in for i in 0..<490 { b.add(today - day, AnalyticsKeys.WORD, "flood-\(day)-\(i)-" + String(repeating: "x", count: 20), 1) } } }
        XCTAssertLessThanOrEqual(store.sizeBytes(), store.maxBytes)
        XCTAssertLessThan(store.rowCount(), 12 * 480)
    }
    func testCorruptFileIsParkedAndFlagged() {
        write { $0.add(today, AnalyticsKeys.WORD, "x", 1) }
        try! Data(repeating: 7, count: 4096).write(to: store.file)
        let s2 = AnalyticsStore(dir: dir, prefs: prefs, clock: { [unowned self] in self.now })
        XCTAssertEqual(0, s2.sum(AnalyticsKeys.WORD))
        XCTAssertTrue(s2.top(AnalyticsKeys.WORD, limit: 5).isEmpty)
        XCTAssertTrue(DT.exists(dir.appendingPathComponent("analytics.json.bad")))
        XCTAssertTrue(s2.write(AnalyticsBatch().with { $0.add(today, AnalyticsKeys.WORD, "y", 1) }))
        XCTAssertTrue(s2.takeRecoveryNotice()); XCTAssertFalse(s2.takeRecoveryNotice())
        XCTAssertEqual(1, s2.sum(AnalyticsKeys.WORD))
    }
    func testDeleteAllAndWordLevel() {
        write { $0.add(today, AnalyticsKeys.WORD, "secret-ish", 3); $0.test(AnalyticsTestRow(ts: 1, kind: "speedtest", wpm: 1, gross: 1, accuracy: 1, seconds: 1)) }
        XCTAssertTrue(DT.exists(store.file))
        store.deleteAll()
        XCTAssertFalse(DT.exists(store.file)); XCTAssertTrue(store.isEmpty())
        XCTAssertTrue(write { $0.add(today, AnalyticsKeys.WORD, "after", 1) })
        XCTAssertEqual(["after=1"], pairs(store.top(AnalyticsKeys.WORD, limit: 5)))
        XCTAssertFalse(DT.read(store.file).contains("secret-ish"))
        write {
            $0.add(today, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the"), 2); $0.add(today, AnalyticsKeys.LOOKUP, "ephemeral", 3)
            $0.add(today, AnalyticsKeys.EMOJI, "😀", 1); $0.add(today, AnalyticsKeys.SNIPPET, "/sig", 1)
            $0.add(today, AnalyticsKeys.WORDS, "", 9); $0.add(today, AnalyticsKeys.APP_WORDS, "com.x", 4); $0.add(today, AnalyticsKeys.LANG, "en", 9)
        }
        store.deleteWordLevel()
        XCTAssertEqual(Set([AnalyticsKeys.WORDS, AnalyticsKeys.APP_WORDS, AnalyticsKeys.LANG]), Set(store.rows().map(\.key)))
        XCTAssertFalse(DT.read(store.file).contains("ephemeral"))
    }
    func testHelpers() {
        let auckland = TimeZone(identifier: "Pacific/Auckland")!
        var cal = Calendar(identifier: .gregorian); cal.timeZone = auckland
        let ms = Int64(cal.date(from: DateComponents(year: 2026, month: 10, day: 28, hour: 0, minute: 30))!.timeIntervalSince1970 * 1000)
        let d1026_10_28 = 20_754   // LocalDate.of(2026, 10, 28).toEpochDay()
        XCTAssertEqual(d1026_10_28, AnalyticsStore.dayOf(ms, tz: auckland))
        XCTAssertEqual(d1026_10_28 - 1, AnalyticsStore.dayOf(ms, tz: TimeZone(identifier: "UTC")!))
        let p = AnalyticsKeys.pair("definately", "definitely")
        XCTAssertEqual("definately", AnalyticsKeys.splitPair(p)?.0); XCTAssertEqual("definitely", AnalyticsKeys.splitPair(p)?.1)
        XCTAssertNil(AnalyticsKeys.splitPair("nopair")); XCTAssertNil(AnalyticsKeys.splitPair("\u{1F}x")); XCTAssertNotNil(AnalyticsKeys.splitPair("a\u{1F}b"))
        XCTAssertNil(store.dayRange())
        write { $0.add(today - 3, AnalyticsKeys.WORDS, "", 1); $0.add(today, AnalyticsKeys.WORDS, "", 1) }
        XCTAssertEqual(today - 3, store.dayRange()?.0); XCTAssertEqual(today, store.dayRange()?.1)
    }
}

extension AnalyticsBatch {
    func with(_ f: (AnalyticsBatch) -> Void) -> AnalyticsBatch { f(self); return self }
}

/// Port of AnalyticsCollectorTest.kt.
final class AnalyticsCollectorTests: XCTestCase {
    var up: Int64 = 1_000
    var wall: Int64 = 1_790_000_000_000
    var dir: URL!
    var prefs: Prefs!
    var store: AnalyticsStore!
    var c: AnalyticsCollector!

    override func setUp() {
        dir = DT.tempDir("col")
        prefs = Prefs(store: InMemoryPrefStore())
        store = AnalyticsStore(dir: dir, prefs: prefs, clock: { [unowned self] in self.wall })
        c = make()
    }
    override func tearDown() { try? FileManager.default.removeItem(at: dir) }
    func make() -> AnalyticsCollector {
        AnalyticsCollector(store: { [unowned self] in self.store }, prefs: { [unowned self] in self.prefs },
                           clock: { [unowned self] in self.wall }, uptime: { [unowned self] in self.up }, autoFlush: false)
    }
    func on(words: Bool = false, pkg: String = "com.whatsapp", blocked: Bool = false) {
        c.setConfigForTest(counts: true, words: words)
        c.onFieldStart(pkg: pkg, blocked: blocked, restarting: false)
    }
    func sum(_ k: String, _ sub: String? = nil) -> Int64 { store.sum(k, sub: sub) }

    func testMasterOff() {
        c.setConfigForTest(counts: false, words: false)
        c.onFieldStart(pkg: "com.whatsapp", blocked: false, restarting: false)
        for i in 0..<200 { c.onKey(nowUptimeMs: up + Int64(i) * 100); c.onBackspace(nowUptimeMs: up + Int64(i) * 100) }
        c.wordTyped(word: "hello", lang: "en"); c.spellingFix(typo: "teh", fix: "the", reverted: false); c.suggestionTaken(word: "hello", typedPrefixLen: 2)
        c.lookup(term: "ephemeral", kind: "define"); c.emoji(glyph: "😀"); c.snippet(key: "/sig"); c.used(key: AnalyticsKeys.GIF_N)
        c.testResult(kind: "speedtest", wpm: 40, gross: 40, accuracy: 99, seconds: 10); c.onKeyboardHidden()
        XCTAssertEqual(0, c.pendingCount())
        c.flushBlocking()
        XCTAssertFalse(DT.exists(store.file)); XCTAssertTrue(store.isEmpty())
    }
    func testSwitchOffDropsQueue() {
        on(words: true)
        c.wordTyped(word: "hello", lang: "en"); c.wordTyped(word: "world", lang: "en")
        XCTAssertEqual(3, c.pendingCount())
        c.setConfigForTest(counts: false, words: false)
        c.flushBlocking()
        XCTAssertTrue(store.isEmpty())
        let real = make()
        prefs.set(AnalyticsSettings.KEY_ON, true)
        real.refreshConfig(); real.onFieldStart(pkg: "com.x", blocked: false, restarting: false)
        real.wordTyped(word: "again", lang: "en")
        XCTAssertEqual(2, real.pendingCount())
        prefs.set(AnalyticsSettings.KEY_ON, false)
        real.refreshConfig(discardPending: true)
        XCTAssertEqual(0, real.pendingCount())
    }
    func testDefaultsOff() {
        let fresh = make()
        fresh.onFieldStart(pkg: "com.x", blocked: false, restarting: false); fresh.wordTyped(word: "w", lang: "en")
        XCTAssertEqual(0, fresh.pendingCount())
        prefs.set(AnalyticsSettings.KEY_ON, true)
        fresh.refreshConfig(); fresh.onFieldStart(pkg: "com.x", blocked: false, restarting: false); fresh.wordTyped(word: "w", lang: "en")
        XCTAssertEqual(2, fresh.pendingCount())
        XCTAssertFalse(AnalyticsSettings.wordLevel(prefs)); XCTAssertFalse(AnalyticsSettings.useWords(prefs))
        XCTAssertEqual("analytics_on", AnalyticsSettings.KEY_ON)   // the controller's AnalyticsHooks gate reads this key
    }
    func testCountsOnlyNeverStoresWords() {
        on(words: false)
        c.wordTyped(word: "hello", lang: "en"); c.wordTyped(word: "secretword", lang: "en")
        c.spellingFix(typo: "teh", fix: "the", reverted: false); c.spellingFix(typo: "teh", fix: "the", reverted: true)
        c.lookup(term: "ephemeral", kind: "define"); c.emoji(glyph: "😀"); c.snippet(key: "/sig"); c.wordReverted(typed: "teh", fix: "the")
        c.flushBlocking()
        XCTAssertEqual(2, sum(AnalyticsKeys.WORDS)); XCTAssertEqual(2, sum(AnalyticsKeys.LANG, "en"))
        XCTAssertEqual(1, sum(AnalyticsKeys.FIX_AUTO_N)); XCTAssertEqual(1, sum(AnalyticsKeys.FIX_REV_N))
        XCTAssertEqual(1, sum(AnalyticsKeys.LOOKUP_KIND, "define"))
        XCTAssertEqual(1, sum(AnalyticsKeys.EMOJI_N)); XCTAssertEqual(1, sum(AnalyticsKeys.SNIPPET_N))
        let everything = store.rows().map { $0.key + "/" + $0.sub }.joined(separator: "|")
        for secret in ["hello", "secretword", "teh", "the", "ephemeral", "😀", "/sig"] { XCTAssertFalse(everything.contains(secret), secret) }
        XCTAssertFalse(DT.read(store.file).contains("secretword"))
    }
    func testWordLevel() {
        on(words: true)
        for _ in 0..<3 { c.wordTyped(word: "hello", lang: "en") }
        c.correctionApplied(typo: "teh", fix: "the"); c.correctionReverted(typo: "teh", fix: "the")
        c.lookup(term: "ephemeral", kind: "define"); c.emoji(glyph: "😀"); c.snippet(key: "/Sig")
        c.flushBlocking()
        XCTAssertEqual(3, sum(AnalyticsKeys.WORD, "hello"))
        XCTAssertEqual(1, sum(AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the")))
        XCTAssertEqual(1, sum(AnalyticsKeys.FIX_REV, AnalyticsKeys.pair("teh", "the")))
        XCTAssertEqual(1, sum(AnalyticsKeys.LOOKUP, "ephemeral"))
        XCTAssertEqual(1, sum(AnalyticsKeys.EMOJI, "😀")); XCTAssertEqual(1, sum(AnalyticsKeys.SNIPPET, "/sig"))
    }
    func testPlausibleWordsOnly() {
        on(words: true)
        for w in ["hello", "don't", "co-op", "café", "привет"] { c.wordTyped(word: w, lang: "?") }
        for w in ["123", "a1b2", "http://x.y", String(repeating: "x", count: 40), "", "#tag", "@mike"] { c.wordTyped(word: w, lang: "?") }
        c.flushBlocking()
        XCTAssertEqual(Set(["hello", "don't", "co-op", "café", "привет"]), Set(store.top(AnalyticsKeys.WORD, limit: 50).map(\.0)))
        XCTAssertEqual(12, sum(AnalyticsKeys.WORDS))
    }
    func testRevertedFixMovesCount() {
        on(words: true)
        c.wordTyped(word: "the", lang: "en"); c.wordReverted(typed: "teh", fix: "the")
        c.flushBlocking()
        XCTAssertEqual(1, sum(AnalyticsKeys.WORD, "teh")); XCTAssertEqual(0, sum(AnalyticsKeys.WORD, "the")); XCTAssertEqual(1, sum(AnalyticsKeys.WORDS))
    }
    func testPrivateFieldRecordsNothing() {
        on(words: true, pkg: "com.bank", blocked: true)
        for i in 0..<100 { c.onKey(nowUptimeMs: up + Int64(i) * 100); c.onBackspace(nowUptimeMs: up + Int64(i) * 100) }
        c.wordTyped(word: "hunter2", lang: "en"); c.spellingFix(typo: "teh", fix: "the", reverted: false); c.suggestionTaken(word: "password", typedPrefixLen: 3)
        c.lookup(term: "secret", kind: "define"); c.emoji(glyph: "😀"); c.snippet(key: "/pw"); c.used(key: AnalyticsKeys.GIF_N); c.wordReverted(typed: "a", fix: "b")
        c.onKeyboardHidden()
        XCTAssertEqual(0, c.pendingCount())
        c.flushBlocking()
        XCTAssertTrue(store.isEmpty())
    }
    func testGateDefaultsBlocked() {
        c.setConfigForTest(counts: true, words: true)
        c.wordTyped(word: "early", lang: "en"); c.onKey(nowUptimeMs: up)
        XCTAssertEqual(0, c.pendingCount())
        c.onFieldStart(pkg: "com.a", blocked: false, restarting: false)
        c.wordTyped(word: "ok", lang: "en")
        c.onFieldStart(pkg: "com.b", blocked: true, restarting: false)
        c.wordTyped(word: "secret", lang: "en")
        c.flushBlocking()
        XCTAssertEqual(["ok"], store.top(AnalyticsKeys.WORD, limit: 10).map(\.0))
    }
    func testAppLookupNeedsOnlyMaster() {
        on(words: true, blocked: true)
        c.lookup(term: "kept", kind: "dict-app", fromApp: true)
        c.lookup(term: "dropped", kind: "define")
        c.flushBlocking()
        XCTAssertEqual(["kept"], store.top(AnalyticsKeys.LOOKUP, limit: 10).map(\.0))
    }
    func testSessions() {
        on(pkg: "com.whatsapp")
        c.onFieldStart(pkg: "com.whatsapp", blocked: false, restarting: true)
        c.onFieldStart(pkg: "com.whatsapp", blocked: false, restarting: false)
        up += 5_000; c.onFieldStart(pkg: "com.whatsapp", blocked: false, restarting: false)
        c.onKeyboardHidden()
        c.onFieldStart(pkg: "com.whatsapp", blocked: false, restarting: false)
        c.onFieldStart(pkg: "com.slack", blocked: false, restarting: false)
        up += AnalyticsCollector.SESSION_GAP_MS + 1
        c.onFieldStart(pkg: "com.slack", blocked: false, restarting: false)
        c.flushBlocking()
        XCTAssertEqual(2, sum(AnalyticsKeys.APP_SESSIONS, "com.whatsapp"))
        XCTAssertEqual(2, sum(AnalyticsKeys.APP_SESSIONS, "com.slack"))
        XCTAssertEqual(4, sum(AnalyticsKeys.SESSIONS))
    }
    func testOwnAppAndBlankAreNotApps() {
        on(pkg: AnalyticsCollector.OWN_PACKAGE)
        c.wordTyped(word: "inside", lang: "en")
        c.onFieldStart(pkg: "", blocked: false, restarting: false)
        c.flushBlocking()
        XCTAssertEqual(0, sum(AnalyticsKeys.SESSIONS))
        XCTAssertTrue(store.top(AnalyticsKeys.APP_SESSIONS, limit: 5).isEmpty); XCTAssertTrue(store.top(AnalyticsKeys.APP_WORDS, limit: 5).isEmpty)
        XCTAssertEqual(1, sum(AnalyticsKeys.WORDS))
    }
    func testWordsCreditedToApp() {
        on(pkg: "com.a"); c.wordTyped(word: "one", lang: "en"); c.wordTyped(word: "two", lang: "en")
        c.onFieldStart(pkg: "com.b", blocked: false, restarting: false); c.wordTyped(word: "three", lang: "en")
        c.flushBlocking()
        XCTAssertEqual(2, sum(AnalyticsKeys.APP_WORDS, "com.a")); XCTAssertEqual(1, sum(AnalyticsKeys.APP_WORDS, "com.b"))
    }
    func testLookupDedupeAndSuggestions() {
        on(words: true)
        c.lookup(term: "Ephemeral", kind: "define"); up += 5_000; c.lookup(term: "ephemeral ", kind: "dict-tab"); up += 5_000; c.lookup(term: "ephemeral", kind: "define")
        up += AnalyticsCollector.LOOKUP_DEDUPE_MS; c.lookup(term: "ephemeral", kind: "define")
        c.suggestionTaken(word: "kubernetes", typedPrefixLen: 3); c.suggestionTaken(word: "it", typedPrefixLen: 5)
        c.flushBlocking()
        XCTAssertEqual(2, sum(AnalyticsKeys.LOOKUP, "ephemeral"))
        XCTAssertEqual(2, sum(AnalyticsKeys.SUGG_TAPS)); XCTAssertEqual(7, sum(AnalyticsKeys.SUGG_SAVED))
    }
    func testSpeedReachesStoreOnHide() {
        on()
        var t: Int64 = 10_000
        for _ in 0..<101 { c.onKey(nowUptimeMs: t); t += 200 }
        c.onBackspace(nowUptimeMs: t); c.onBackspace(nowUptimeMs: t + 100)
        c.onKeyboardHidden()
        c.flushBlocking()
        XCTAssertEqual(98, sum(AnalyticsKeys.TYPED_CHARS)); XCTAssertEqual(20_300, sum(AnalyticsKeys.ACTIVE_MS))
        XCTAssertEqual(101, sum(AnalyticsKeys.KEYS)); XCTAssertEqual(2, sum(AnalyticsKeys.BACKSPACES))
        XCTAssertGreaterThan(sum(AnalyticsKeys.BEST_BURST), 0)
    }
    func testTestResultOutsideFieldsAndQueueCap() {
        c.setConfigForTest(counts: true, words: false)
        c.testResult(kind: "speedtest", wpm: 50, gross: 52, accuracy: 97, seconds: 30)
        c.flushBlocking()
        XCTAssertEqual(1, store.tests().count)
        on()
        for _ in 0..<(AnalyticsCollector.QUEUE_CAP + 50) { c.wordTyped(word: "w", lang: "en") }
        XCTAssertEqual(AnalyticsCollector.QUEUE_CAP, c.pendingCount())
        c.discardPending()
        XCTAssertEqual(0, c.pendingCount())
    }
}

/// Ports of AnalyticsInsightsTest.kt, AnalyticsBoostTest.kt (data parts), AnalyticsReportTest.kt, AnalyticsExportTest.kt, AnalyticsGraphTest.kt.
final class AnalyticsReportTests: XCTestCase {
    var dir: URL!
    var prefs: Prefs!
    var store: AnalyticsStore!
    let now: Int64 = 1_790_000_000_000
    var today: Int { AnalyticsStore.dayOf(now) }

    override func setUp() {
        dir = DT.tempDir("rep")
        prefs = Prefs(store: InMemoryPrefStore())
        store = AnalyticsStore(dir: dir, prefs: prefs, clock: { [unowned self] in self.now })
    }
    override func tearDown() { try? FileManager.default.removeItem(at: dir); AnalyticsBoost.clear() }
    func build(range: Int = 30, hideCommon: Bool = true) -> AnalyticsSnapshot {
        AnalyticsReport.build(store: store, today: today, rangeDays: range, hideCommon: hideCommon, prefs: prefs, loadAsset: { DT.resources.text($0) })
    }
    func write(_ f: (AnalyticsBatch) -> Void) { let b = AnalyticsBatch(); f(b); store.write(b) }

    func testRecurringLookups() {
        let t = 100
        XCTAssertEqual(["a"], AnalyticsInsights.recurringLookups(["a": [t: 3], "b": [t: 2]], today: t).map(\.0))
        let win = AnalyticsInsights.recurringLookups(["in": [t - 6: 3], "out": [t - 7: 3]], today: t)
        XCTAssertEqual(["in"], win.map(\.0))
        let r = AnalyticsInsights.recurringLookups(["x": [t: 2, t - 1: 2], "y": [t: 5]], today: t)
        XCTAssertEqual(["y", "x"], r.map(\.0)); XCTAssertEqual([5, 4], r.map(\.1))
        let i = AnalyticsInsights.lookupInsight("ephemeral", 3)
        XCTAssertEqual("lookup:ephemeral", i.id)
        XCTAssertEqual([.addToWords, .saveNote, .snooze, .dismiss], i.actions)
    }
    func testDismissSnoozeAndDelete() {
        let a = AnalyticsInsights.lookupInsight("a", 3), b = AnalyticsInsights.lookupInsight("b", 3)
        AnalyticsInsights.dismiss(a.id, prefs)
        XCTAssertEqual([b.id], AnalyticsInsights.visible([a, b], today: 10, prefs).map(\.id))
        AnalyticsInsights.snooze(b.id, today: 10, prefs)
        XCTAssertTrue(AnalyticsInsights.visible([b], today: 16, prefs).isEmpty)
        XCTAssertEqual(1, AnalyticsInsights.visible([b], today: 17, prefs).count)
        AnalyticsSettings.deleteAll(prefs, store: store)
        XCTAssertEqual(2, AnalyticsInsights.visible([a, b], today: 10, prefs).count)
    }
    func testAddToMyWordsAndNote() {
        prefs.set("user_words", "alpha,beta")
        XCTAssertTrue(AnalyticsInsights.addToMyWords(" Kubernetes ", prefs))
        XCTAssertEqual("alpha,beta,kubernetes", prefs.string("user_words", ""))
        XCTAssertTrue(AnalyticsInsights.addToMyWords("alpha", prefs))
        XCTAssertEqual("alpha,beta,kubernetes", prefs.string("user_words", ""))
        XCTAssertFalse(AnalyticsInsights.addToMyWords("x", prefs)); XCTAssertFalse(AnalyticsInsights.addToMyWords("123", prefs))
        let notes = NoteStore(dir: dir.appendingPathComponent("notes"))
        let n = AnalyticsInsights.saveAsNote(term: "ephemeral", count: 3, gloss: " lasting a very short time ", store: notes)
        XCTAssertEqual("# ephemeral\n\nlasting a very short time\n\nLooked up 3 times in a week.\n", n?.body)
    }
    func testMistakeInsights() {
        let s = [MistakeStat(typo: "teh", fix: "the", applied: 4, reverted: 1), MistakeStat(typo: "adn", fix: "and", applied: 9, reverted: 0),
                 MistakeStat(typo: "hte", fix: "the", applied: 3, reverted: 0), MistakeStat(typo: "rare", fix: "rare", applied: 2, reverted: 0)]
        let ins = AnalyticsInsights.mistakeInsights(s)
        XCTAssertEqual(["typo:adn", "typo:teh"], ins.map(\.id))
        XCTAssertTrue(ins[1].detail.contains("75%"))
        XCTAssertNil(MistakeStat(typo: "a", fix: "b", applied: 0, reverted: 3).keptPercent)
        XCTAssertEqual(0, MistakeStat(typo: "a", fix: "b", applied: 2, reverted: 5).keptPercent)
    }
    func testBoost() {
        XCTAssertEqual(["kubernetes", "tensorflow"],
                       AnalyticsBoost.pick([("kubernetes", 12), ("the", 50), ("ab", 9), ("tensorflow", 5), ("rare", 4), ("x1y2", 20)]))
        AnalyticsBoost.setForTest(true, ["kubernetes", "kubectl", "kube", "tensorflow"])
        XCTAssertEqual(["kubernetes", "kubectl"], AnalyticsBoost.matches("kub", 2))
        XCTAssertEqual([], AnalyticsBoost.matches("kube", 0))
        XCTAssertFalse(AnalyticsBoost.matches("kube", 5).contains("kube"))
        XCTAssertTrue(AnalyticsBoost.vocabularyHint().hasSuffix("kubernetes, kubectl, kube, tensorflow."))
        AnalyticsBoost.setForTest(false, [])
        XCTAssertEqual("", AnalyticsBoost.vocabularyHint()); XCTAssertEqual([], AnalyticsBoost.matches("kub", 3))
        // the real switches: master + word-level + use-words
        prefs.set(AnalyticsSettings.KEY_ON, true); prefs.set(AnalyticsSettings.KEY_WORDS, true)
        write { $0.add(today, AnalyticsKeys.WORD, "kubernetes", 9) }
        AnalyticsBoost.refreshConfig(prefs, store: store)
        XCTAssertFalse(AnalyticsBoost.isEnabled())
        prefs.set(AnalyticsSettings.KEY_USE_WORDS, true)
        AnalyticsBoost.refreshConfig(prefs, store: store)
        XCTAssertEqual(["kubernetes"], AnalyticsBoost.topWords(5))
    }
    func testEmptySnapshot() {
        let s = build()
        XCTAssertFalse(s.hasData); XCTAssertFalse(s.collecting)
        XCTAssertEqual(30, s.wpm.series.count); XCTAssertNil(s.wpm.average); XCTAssertEqual(.UNKNOWN, s.wpm.trend)
        XCTAssertTrue(s.topWords.isEmpty && s.mistakes.isEmpty && s.insights.isEmpty)
        XCTAssertNil(AnalyticsText.typingCaption(s.wpm)); XCTAssertNil(AnalyticsText.wordsCaption(s.topWords))
        XCTAssertNil(AnalyticsText.mistakesCaption(s.totals)); XCTAssertNil(AnalyticsText.habitsCaption(s.totals))
        XCTAssertNil(AnalyticsText.languagesCaption(s.languages)); XCTAssertNil(AnalyticsText.testsCaption([], []))
    }
    func testDashboard() {
        prefs.set(AnalyticsSettings.KEY_ON, true); prefs.set(AnalyticsSettings.KEY_WORDS, true)
        prefs.set("user_words", "kubernetes")
        prefs.set("learned_words", "{\"en\":{\"yeet\":4,\"meh\":1},\"_meta\":{\"x\":9},\"en@com.x\":{\"zzz\":9}}")
        write { b in
            for d in 0..<14 { b.add(self.today - d, AnalyticsKeys.TYPED_CHARS, "", 500); b.add(self.today - d, AnalyticsKeys.ACTIVE_MS, "", d < 7 ? 120_000 : 150_000) }
            b.max(today, AnalyticsKeys.BEST_BURST, "", 712)
            b.add(today, AnalyticsKeys.WORD, "the", 50); b.add(today, AnalyticsKeys.WORD, "kubernetes", 7); b.add(today, AnalyticsKeys.WORD, "yeet", 3)
            b.add(today - 40, AnalyticsKeys.WORD, "outofrange", 99)
            b.add(today, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the"), 4); b.add(today, AnalyticsKeys.FIX_REV, AnalyticsKeys.pair("teh", "the"), 1)
            b.add(today, AnalyticsKeys.FIX_AUTO_N, "", 4); b.add(today, AnalyticsKeys.FIX_REV_N, "", 1)
            b.add(today, AnalyticsKeys.LOOKUP, "ephemeral", 2); b.add(today - 2, AnalyticsKeys.LOOKUP, "ephemeral", 1)
            b.add(today, AnalyticsKeys.LOOKUP_KIND, "define", 3)
            b.add(today, AnalyticsKeys.APP_SESSIONS, "com.a", 2); b.add(today, AnalyticsKeys.APP_SESSIONS, AnalyticsCollector.OWN_PACKAGE, 9)
            b.add(today, AnalyticsKeys.APP_WORDS, "com.b", 5)
            b.add(today, AnalyticsKeys.LANG, "en", 75); b.add(today, AnalyticsKeys.LANG, "?", 25)
            b.add(today, AnalyticsKeys.WORDS, "", 60); b.add(today - 1, AnalyticsKeys.WORDS, "", 10); b.add(today - 3, AnalyticsKeys.WORDS, "", 1)
            b.add(today, AnalyticsKeys.SESSIONS, "", 3); b.add(today, AnalyticsKeys.SUGG_SAVED, "", 11)
            b.test(AnalyticsTestRow(ts: now - 10, kind: "speedtest", wpm: 61.26, gross: 64, accuracy: 96.4, seconds: 30))
        }
        let s = build()
        XCTAssertTrue(s.hasData); XCTAssertTrue(s.collecting); XCTAssertTrue(s.wordLevel)
        XCTAssertEqual(50.0, s.wpm.series.last!.value!, accuracy: 1e-9)    // 500 chars / 5 / 2 min
        XCTAssertEqual(.UP, s.wpm.trend)
        XCTAssertEqual(71.2, s.wpm.bestBurst!, accuracy: 1e-9)
        XCTAssertEqual("↑10", AnalyticsText.wpmDelta(s.wpm))
        XCTAssertEqual(["kubernetes", "yeet"], s.topWords.map(\.word))
        XCTAssertEqual([true, true], s.topWords.map(\.personal))
        XCTAssertEqual(["the", "kubernetes", "yeet"], build(hideCommon: false).topWords.map(\.word))
        XCTAssertEqual([MistakeStat(typo: "teh", fix: "the", applied: 4, reverted: 1)], s.mistakes)
        XCTAssertEqual(["typo:teh", "lookup:ephemeral"].sorted(), s.insights.map(\.id).sorted())
        XCTAssertEqual(["com.a", "com.b"], s.apps.map(\.pkg))
        XCTAssertEqual(["English", "Not recognised (names, slang, other languages)"], s.languages.map(\.label))
        XCTAssertEqual("English 75%", AnalyticsText.languagesCaption(s.languages))
        XCTAssertEqual(2, s.totals.streakDays); XCTAssertEqual(3, s.totals.activeDays); XCTAssertEqual(11, s.totals.keystrokesSaved)
        XCTAssertEqual("2-day streak", AnalyticsText.habitsCaption(s.totals))
        XCTAssertEqual("75% kept", AnalyticsText.mistakesCaption(s.totals))
        XCTAssertEqual("Best 61 WPM, 96%", AnalyticsText.testsCaption(s.speedTests, s.gameRuns))
        XCTAssertEqual(["yeet"], s.vernacular.personalWords.map(\.word))
        XCTAssertEqual(["teh"], s.vernacular.insisted.map(\.typo))
        XCTAssertEqual(14, s.sessionsPerDay.count); XCTAssertEqual(3.0, s.sessionsPerDay.last?.value)
        XCTAssertEqual(4, AnalyticsReport.streak([10, 9, 8, 7, 5], today: 11))
        XCTAssertEqual(0, AnalyticsReport.streak([9], today: 11))
    }
    func testExportJsonAndCsv() throws {
        prefs.set(AnalyticsSettings.KEY_ON, true); prefs.set(AnalyticsSettings.KEY_WORDS, true)
        write { b in
            b.add(today, AnalyticsKeys.WORD, "naïve, \"quoted\"", 3); b.add(today, AnalyticsKeys.WORD, "=SUM(A1)", 2)
            b.add(today, AnalyticsKeys.EMOJI, "😀", 1)
            b.add(today, AnalyticsKeys.TYPED_CHARS, "", 500); b.add(today, AnalyticsKeys.ACTIVE_MS, "", 120_000)
            b.test(AnalyticsTestRow(ts: 1_790_000_000_123, kind: "speedtest", wpm: 40.04, gross: 41, accuracy: 99.96, seconds: 12))
        }
        let json = AnalyticsExport.json(store: store, prefs: prefs, appVersion: "1.2", now: now)
        let root = try DJParser.object(json)
        let meta = root.optObject("meta")!
        XCTAssertEqual(1, meta.optInt("schemaVersion")); XCTAssertEqual("word-level", meta.optString("level"))
        XCTAssertTrue(meta.optBoolean("containsWords")); XCTAssertEqual(AnalyticsExport.README, meta.optString("readme"))
        XCTAssertEqual("2026-09-21T14:13:20Z", meta.optString("generatedAt"))
        let rows = root.optObject("raw")!.optArray("rows")!
        XCTAssertEqual(store.rowCount(), rows.count)
        XCTAssertTrue(rows.contains { $0.arrayValue?[2].stringValue == "😀" })
        let t = root.optObject("raw")!.optArray("tests")![0].objectValue!
        XCTAssertEqual("2026-09-21T14:13:20.123Z", t.optString("at")); XCTAssertEqual(40.0, t.optDouble("wpm")); XCTAssertEqual(100.0, t.optDouble("accuracyPercent"))
        XCTAssertTrue(json.contains("\n  \"meta\": {"))

        XCTAssertEqual("'=SUM(A1)", AnalyticsExport.csvText("=SUM(A1)"))
        XCTAssertEqual("\"a,b\"", AnalyticsExport.csvText("a,b"))
        XCTAssertEqual("\"say \"\"hi\"\"\"", AnalyticsExport.csvText("say \"hi\""))
        let s = build()
        let words = AnalyticsExport.parseCsv(AnalyticsExport.topWordsCsv(s))
        XCTAssertEqual(["rank", "word", "count", "personal_word"], words[0])
        XCTAssertEqual(["1", "naïve, \"quoted\"", "3", "false"], words[1])
        XCTAssertEqual(["2", "'=SUM(A1)", "2", "false"], words[2])
        let wpm = AnalyticsExport.parseCsv(AnalyticsExport.dailyWpmCsv(s))
        XCTAssertEqual([AnalyticsExport.dateOf(today), "50.0"], wpm.last)
        let all = AnalyticsExport.allCsv(s)
        for name in ["daily_wpm", "top_words", "mistakes", "apps", "languages", "typing_tests_and_game"] { XCTAssertTrue(all.contains("# \(name)\r\n")) }
        XCTAssertEqual([0xEF, 0xBB, 0xBF], Array(AnalyticsExport.csvBytes("x").prefix(3)))
        XCTAssertEqual("clackpad-analytics-1970-01-02.csv", AnalyticsExport.fileName("csv", day: 1))
        XCTAssertEqual("2026-10-28", AnalyticsExport.dateOf(20_754))
        // counts-only export holds no words
        store.deleteWordLevel(); prefs.set(AnalyticsSettings.KEY_WORDS, false)
        let plain = try DJParser.object(AnalyticsExport.json(store: store, prefs: prefs, now: now))
        XCTAssertEqual("counts-only", plain.optObject("meta")!.optString("level"))
        XCTAssertFalse(plain.optObject("meta")!.optBoolean("containsWords"))
    }
    func testWordGraph() {
        let words = [WordCount("hello", 40), WordCount("kubernetes", 9, personal: true), WordCount("yeet", 3, personal: true), WordCount("the", 0)]
        let mistakes = [MistakeStat(typo: "teh", fix: "the", applied: 5, reverted: 2), MistakeStat(typo: "Hello", fix: "hello", applied: 1, reverted: 0)]
        let g = AnalyticsWordGraph.build(words, mistakes)
        XCTAssertEqual(["hello", "kubernetes", "yeet", "the", "teh", "Hello (2)", "your words"], g.nodes.map(\.label))
        XCTAssertEqual([.word, .personal, .personal, .word, .typo, .typo, .hub], g.nodes.map(\.kind))
        XCTAssertEqual([WordEdge(a: 4, b: 3, rel: .fixed), WordEdge(a: 4, b: 3, rel: .kept), WordEdge(a: 5, b: 0, rel: .fixed),
                        WordEdge(a: 1, b: 6, rel: .own), WordEdge(a: 2, b: 6, rel: .own)], g.edges)
        XCTAssertEqual(9, AnalyticsWordGraph.tierOf(40, 40)); XCTAssertEqual(1, AnalyticsWordGraph.tierOf(1, 1000)); XCTAssertEqual(0, AnalyticsWordGraph.tierOf(0, 9))
        XCTAssertNil(AnalyticsWordGraph.build([WordCount("a", 1, personal: true)], []).nodes.first { $0.kind == .hub })
        let d = AnalyticsGraphData(g)
        XCTAssertTrue(d.nodesTsv.hasPrefix("hello\tn9\n")); XCTAssertTrue(d.nodesTsv.hasSuffix("your words\tv\n"))
        XCTAssertTrue(d.edgesTsv.hasPrefix("4,h,3\n4,m,3\n5,h,0\n"))
        XCTAssertTrue(d.wordsTsv.contains("hello\t0\nhello (2)\t5\n"))
        XCTAssertTrue(d.glossShard("t").contains("teh\tn\u{1F}Autocorrect changed “teh” to “the” 5 times. You put your own spelling back 2 times. The fix stuck 60% of the time.\n"))
        XCTAssertTrue(AnalyticsWordGraph.build([], []).nodes.isEmpty)
    }
}
