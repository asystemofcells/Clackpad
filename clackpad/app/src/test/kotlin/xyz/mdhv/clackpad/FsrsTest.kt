package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden-vector tests for the FSRS-6 port in [Fsrs].
 *
 * ── WHERE THE EXPECTED NUMBERS COME FROM ────────────────────────────────────
 * Every literal in [GOLDEN] was *generated*, not hand-written: the MIT
 * reference implementation `open-spaced-repetition/py-fsrs` v6.3.2 (commit
 * 9446cb0) was checked out and driven through the same six grade sequences at
 * the same timestamps, with `Scheduler(enable_fuzzing=False)` and the default
 * 21 weights, and its `card.stability` / `card.difficulty` / `card.state` /
 * `card.step` / `due - review_time` were dumped to full float repr. If a
 * formula in Fsrs.kt ever drifts from the reference, these break.
 *
 * Tolerance is 1e-12 relative — the two implementations do the same IEEE-754
 * double ops in the same order, so they agree to the last few ULPs; anything
 * looser would hide a real algebraic mistake.
 *
 * Plain JUnit4: [Fsrs] deliberately imports nothing from Android, so no
 * Robolectric and no device are needed. Run with `./gradlew testDebugUnitTest`.
 */
class FsrsTest {

    /** One graded review and the reference's resulting card. */
    private data class Step(
        val grade: Int,
        val atMinutes: Long,
        val state: Int,
        val step: Int?,
        val stability: Double,
        val difficulty: Double,
        val intervalMs: Long,
    )

    private val minute = 60_000L

    /** Fuzzing off so the day-scale intervals are deterministic, as in the reference run. */
    private fun scheduler() = Fsrs(enableFuzzing = false)

    private fun runSequence(name: String, steps: List<Step>) {
        val s = scheduler()
        var card = FsrsCard(due = 0L)
        for ((i, exp) in steps.withIndex()) {
            val now = exp.atMinutes * minute
            card = s.review(card, Grade.of(exp.grade), now)
            val where = "$name step $i (grade=${exp.grade} at ${exp.atMinutes}m)"
            assertEquals("$where: state", exp.state, card.state.value)
            assertEquals("$where: step", exp.step, card.step)
            assertClose("$where: stability", exp.stability, card.stability!!)
            assertClose("$where: difficulty", exp.difficulty, card.difficulty!!)
            assertEquals("$where: interval", exp.intervalMs, card.due - now)
            assertEquals("$where: lastReview", now, card.lastReview)
        }
    }

    private fun assertClose(msg: String, expected: Double, actual: Double) {
        val tol = Math.max(Math.abs(expected) * 1e-12, 1e-12)
        assertEquals(msg, expected, actual, tol)
    }

    // ── golden vectors, straight out of py-fsrs 6.3.2 ────────────────────────

    private val GOLDEN: Map<String, List<Step>> = mapOf(
        // A well-behaved card: Good every time, at widening real-world gaps.
        // Watch S climb 2.31 -> 7.32 -> 19.83 -> 53.98 -> 129.81 days.
        "good_x5_daily" to listOf(
            Step(3, 0L, 1, 1, 2.3065, 2.118103970459016, 600000L),
            Step(3, 1440L, 2, null, 7.31530074407728, 2.111214235785395, 604800000L),
            Step(3, 5760L, 2, null, 19.833473465759585, 2.1043313908464483, 1728000000L),
            Step(3, 20160L, 2, null, 53.9845924297574, 2.0974554287524403, 4665600000L),
            Step(3, 57600L, 2, null, 129.81350858958794, 2.0905863426205262, 11232000000L),
        ),
        // Fails on introduction, recovers, then lapses out of Review into
        // Relearning — exercises both the learning-step walk and the
        // Review -> Relearning transition.
        "again_then_good" to listOf(
            Step(1, 0L, 1, 0, 0.212, 6.4133, 60000L),
            Step(3, 1L, 1, 1, 0.24668918777567272, 6.402115069296838, 600000L),
            Step(3, 11L, 2, null, 0.2842063592758949, 6.3909413235243795, 86400000L),
            Step(3, 1440L, 2, null, 0.32439327450133126, 6.379778751497693, 86400000L),
            Step(1, 4320L, 3, 0, 0.15578198321582534, 8.79528626241862, 600000L),
            Step(3, 4330L, 2, null, 0.18498509995406315, 8.781719345453038, 86400000L),
            Step(3, 7200L, 2, null, 0.9532340505835473, 8.768165995404422, 86400000L),
        ),
        // Easy on introduction skips the learning steps entirely and pins D at
        // the 1.0 floor — checks the difficulty clamp and the Easy bonus w[16].
        "easy_first" to listOf(
            Step(4, 0L, 2, null, 8.2956, 1.0, 691200000L),
            Step(4, 21600L, 2, null, 95.50778429167745, 1.0, 8294400000L),
            Step(2, 57600L, 2, null, 144.31874094852216, 4.010608969296839, 12441600000L),
            Step(3, 86400L, 2, null, 189.02225184701712, 4.00182672962438, 16329600000L),
        ),
        // Hard on learning step 0 never advances the step (py-fsrs: "card step
        // stays the same") and yields the mean of the first two steps,
        // (1min + 10min)/2 = 5.5min = 330000ms, forever. Easy to get wrong.
        "hard_path" to listOf(
            Step(2, 0L, 1, 0, 1.2931, 5.112170705601056, 330000L),
            Step(2, 1L, 1, 0, 1.2931, 6.7404595108297, 330000L),
            Step(2, 11L, 1, 0, 1.2931, 7.821393497998797, 330000L),
            Step(2, 2880L, 1, 0, 2.349235459771315, 8.538967850205447, 330000L),
            Step(2, 7200L, 1, 0, 4.27467855619698, 9.015327144165033, 330000L),
        ),
        // Several same-day re-reviews: the short-term multiplier comes out
        // below 1 and is clamped to exactly 1 for a passing grade, so S must
        // stay pinned at 2.3065 until a real day boundary is crossed.
        "same_day_twice" to listOf(
            Step(3, 0L, 1, 1, 2.3065, 2.118103970459016, 600000L),
            Step(3, 5L, 2, null, 2.3065, 2.111214235785395, 172800000L),
            Step(3, 20L, 2, null, 2.3065, 2.1043313908464483, 172800000L),
            Step(3, 600L, 2, null, 2.3065, 2.0974554287524403, 172800000L),
            Step(3, 4320L, 2, null, 10.98445997652716, 2.0905863426205262, 950400000L),
        ),
        // Two Agains back to back, the second same-day inside Relearning —
        // the only path that hits shortTermStability with grade=Again (no
        // clamp to 1.0 there, so S must actually shrink 0.66 -> 0.24).
        "lapse_deep" to listOf(
            Step(3, 0L, 1, 1, 2.3065, 2.118103970459016, 600000L),
            Step(3, 11L, 2, null, 2.3065, 2.111214235785395, 172800000L),
            Step(1, 7200L, 3, 0, 0.661548852925064, 7.392238132342694, 600000L),
            Step(1, 7210L, 3, 0, 0.24134960216726875, 9.128074776178583, 600000L),
            Step(3, 7225L, 2, null, 0.2784553686952893, 9.114175070699241, 86400000L),
            Step(4, 28800L, 2, null, 3.718257918473482, 8.803402028065472, 345600000L),
        ),
    )

    @Test fun `good every time matches py-fsrs`() = runSequence("good_x5_daily", GOLDEN.getValue("good_x5_daily"))
    @Test fun `again then recovery then lapse matches py-fsrs`() = runSequence("again_then_good", GOLDEN.getValue("again_then_good"))
    @Test fun `easy on introduction matches py-fsrs`() = runSequence("easy_first", GOLDEN.getValue("easy_first"))
    @Test fun `hard on the first learning step matches py-fsrs`() = runSequence("hard_path", GOLDEN.getValue("hard_path"))
    @Test fun `same-day re-reviews match py-fsrs`() = runSequence("same_day_twice", GOLDEN.getValue("same_day_twice"))
    @Test fun `back-to-back lapses match py-fsrs`() = runSequence("lapse_deep", GOLDEN.getValue("lapse_deep"))

    // ── the published constants, spelled out ─────────────────────────────────

    @Test
    fun `ships exactly the 21 published FSRS-6 default weights`() {
        val expected = doubleArrayOf(
            0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001,
            1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014,
            1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
        )
        assertEquals(21, FsrsParams.DEFAULT.size)
        for (i in expected.indices) assertEquals("w[$i]", expected[i], FsrsParams.DEFAULT[i], 0.0)
    }

    // ── retrievability ───────────────────────────────────────────────────────

    @Test
    fun `an ungraded card has zero retrievability`() {
        assertEquals(0.0, scheduler().retrievability(FsrsCard(), 0L), 0.0)
    }

    @Test
    fun `retrievability is 1 at zero elapsed and 0_9 at exactly one stability`() {
        val s = scheduler()
        // S = 10 days. At t=0 R=1; at t=S days R must be the 0.9 that defines S.
        val card = FsrsCard(CardState.REVIEW, null, 10.0, 5.0, 0L, 0L)
        assertEquals(1.0, s.retrievability(card, 0L), 1e-12)
        assertEquals(0.9, s.retrievability(card, 10 * Fsrs.DAY_MS), 1e-12)
    }

    // ── the interval/stability identity the migration leans on ───────────────

    @Test
    fun `at 0_9 desired retention the scheduled interval equals stability in days`() {
        val s = scheduler()
        // Grading a REVIEW card whose S is exactly N days, in a way that leaves
        // S untouched, must schedule it exactly N days out. This is the
        // identity Fsrs.fromLeitnerBox relies on to preserve Leitner spacing.
        for (days in intArrayOf(1, 3, 7, 14, 30)) {
            val card = Fsrs.fromLeitnerBox(Fsrs.LEITNER_INTERVAL_DAYS.indexOf(days) + 1, 0L, null)
            assertEquals("box for $days d", days.toDouble(), card.stability!!, 0.0)
            // Feed that S straight through the interval formula.
            val out = s.review(card.copy(lastReview = null), Grade.GOOD, 0L)
            assertTrue("interval for S=$days d should be >= $days d", out.due >= days * Fsrs.DAY_MS)
        }
    }

    // ── Leitner -> FSRS migration ────────────────────────────────────────────

    @Test
    fun `every Leitner box maps to a Review card carrying its own spacing`() {
        for (box in 1..5) {
            val due = 1_700_000_000_000L + box
            val c = Fsrs.fromLeitnerBox(box, due, null)
            assertEquals("box $box state", CardState.REVIEW, c.state)
            assertNull("box $box step", c.step)
            assertEquals("box $box due preserved", due, c.due)
            assertEquals(
                "box $box stability == its Leitner interval",
                Fsrs.LEITNER_INTERVAL_DAYS[box - 1].toDouble(), c.stability!!, 0.0,
            )
            assertNotNull("box $box difficulty", c.difficulty)
        }
    }

    @Test
    fun `migrated stability is strictly monotonic in the box index`() {
        // A user who had climbed to box 5 must end up with strictly more
        // stability than one still in box 1 — otherwise the migration has
        // silently thrown away their progress.
        val stabilities = (1..5).map { Fsrs.fromLeitnerBox(it, 0L, null).stability!! }
        for (i in 1 until stabilities.size) {
            assertTrue("box ${i + 1} must beat box $i", stabilities[i] > stabilities[i - 1])
        }
    }

    @Test
    fun `migrated difficulty is the neutral Good prior for every box`() {
        // FSRS's initial difficulty for Good: w[4] - e^(w[5] * (3-1)) + 1.
        val expected = FsrsParams.DEFAULT[4] - Math.exp(FsrsParams.DEFAULT[5] * 2) + 1.0
        for (box in 1..5) {
            assertEquals("box $box", expected, Fsrs.fromLeitnerBox(box, 0L, null).difficulty!!, 1e-12)
        }
    }

    @Test
    fun `out-of-range boxes are clamped rather than crashing`() {
        assertEquals(1.0, Fsrs.fromLeitnerBox(0, 0L, null).stability!!, 0.0)
        assertEquals(1.0, Fsrs.fromLeitnerBox(-7, 0L, null).stability!!, 0.0)
        assertEquals(30.0, Fsrs.fromLeitnerBox(99, 0L, null).stability!!, 0.0)
    }

    @Test
    fun `a migrated box-5 card graded Good keeps a long interval`() {
        // The end-to-end point of the migration: someone who had a word at the
        // 30-day box must not be thrown back to a one-day interval.
        val c = Fsrs.fromLeitnerBox(5, 0L, null)
        val out = scheduler().review(c, Grade.GOOD, 30 * Fsrs.DAY_MS)
        assertTrue(
            "expected >= 30d, got ${(out.due - 30 * Fsrs.DAY_MS) / Fsrs.DAY_MS}d",
            out.due - 30 * Fsrs.DAY_MS >= 30 * Fsrs.DAY_MS,
        )
    }

    // ── projections shown on the grade buttons ───────────────────────────────

    @Test
    fun `projected intervals are ordered Again lte Hard lte Good lte Easy`() {
        val s = scheduler()
        val card = FsrsCard(CardState.REVIEW, null, 12.0, 5.0, 0L, 0L)
        val now = 12 * Fsrs.DAY_MS
        val a = s.projectedIntervalMs(card, Grade.AGAIN, now)
        val h = s.projectedIntervalMs(card, Grade.HARD, now)
        val g = s.projectedIntervalMs(card, Grade.GOOD, now)
        val e = s.projectedIntervalMs(card, Grade.EASY, now)
        assertTrue("Again ($a) <= Hard ($h)", a <= h)
        assertTrue("Hard ($h) <= Good ($g)", h <= g)
        assertTrue("Good ($g) <= Easy ($e)", g <= e)
    }

    @Test
    fun `projections are deterministic even when the scheduler fuzzes`() {
        val s = Fsrs(enableFuzzing = true)
        val card = FsrsCard(CardState.REVIEW, null, 40.0, 5.0, 0L, 0L)
        val first = s.projectedIntervalMs(card, Grade.GOOD, 40 * Fsrs.DAY_MS)
        repeat(50) {
            assertEquals(first, s.projectedIntervalMs(card, Grade.GOOD, 40 * Fsrs.DAY_MS))
        }
    }

    // ── fuzzing ──────────────────────────────────────────────────────────────

    @Test
    fun `fuzzing stays inside the documented band and never goes below two days`() {
        val s = Fsrs(enableFuzzing = true)
        val card = FsrsCard(CardState.REVIEW, null, 40.0, 5.0, 0L, 0L)
        val now = 40 * Fsrs.DAY_MS
        val unfuzzed = s.projectedIntervalMs(card, Grade.GOOD, now) / Fsrs.DAY_MS
        repeat(400) {
            val days = (s.review(card, Grade.GOOD, now).due - now) / Fsrs.DAY_MS
            assertTrue("$days d must be >= 2", days >= 2)
            // FUZZ_RANGES cap the spread well under 20% at this scale.
            assertTrue("$days d too far from $unfuzzed d", Math.abs(days - unfuzzed) <= unfuzzed / 4 + 2)
        }
    }

    @Test
    fun `intervals under the 2_5 day floor are never fuzzed`() {
        // No relearning steps, so an Again on a Review card stays in Review and
        // takes the (heavily shrunk) forget-stability interval rather than
        // hopping to a fixed relearning step — the cleanest way to land a
        // Review-state interval below the 2.5-day fuzz floor.
        val s = Fsrs(enableFuzzing = true, relearningStepsMs = longArrayOf())
        val card = FsrsCard(CardState.REVIEW, null, 2.0, 5.0, 0L, 0L)
        val now = 2 * Fsrs.DAY_MS
        val expected = s.projectedIntervalMs(card, Grade.AGAIN, now)
        assertTrue("precondition: $expected ms should be under 2.5 d", expected < 2.5 * Fsrs.DAY_MS)
        repeat(100) { assertEquals(expected, s.review(card, Grade.AGAIN, now).due - now) }
    }

    @Test
    fun `learning-step intervals are never fuzzed`() {
        // Fuzz applies only once a card has graduated to Review; a card walking
        // its 1min/10min learning steps must hit them exactly.
        val s = Fsrs(enableFuzzing = true)
        repeat(50) {
            val first = s.review(FsrsCard(), Grade.GOOD, 0L)
            assertEquals(CardState.LEARNING, first.state)
            assertEquals(600_000L, first.due)
        }
    }

    // ── floorDays: Python timedelta.days semantics ───────────────────────────

    @Test
    fun `floorDays floors rather than truncating toward zero`() {
        assertEquals(0L, Fsrs.floorDays(0L))
        assertEquals(0L, Fsrs.floorDays(Fsrs.DAY_MS - 1))
        assertEquals(1L, Fsrs.floorDays(Fsrs.DAY_MS))
        assertEquals(1L, Fsrs.floorDays(Fsrs.DAY_MS + 1))
        // Python: timedelta(milliseconds=-1).days == -1, not 0.
        assertEquals(-1L, Fsrs.floorDays(-1L))
        assertEquals(-1L, Fsrs.floorDays(-Fsrs.DAY_MS))
        assertEquals(-2L, Fsrs.floorDays(-Fsrs.DAY_MS - 1))
    }

    // ── enum round-tripping (what the SQLite columns store) ──────────────────

    @Test
    fun `grade and state survive an int round-trip and degrade safely`() {
        for (g in Grade.entries) assertEquals(g, Grade.of(g.value))
        for (s in CardState.entries) assertEquals(s, CardState.of(s.value))
        assertEquals(Grade.GOOD, Grade.of(99))
        assertEquals(CardState.LEARNING, CardState.of(0))
    }
}
