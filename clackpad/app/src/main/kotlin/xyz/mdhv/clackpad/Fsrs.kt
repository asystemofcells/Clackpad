package xyz.mdhv.clackpad

import java.util.Random
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * FSRS-6 — the Free Spaced Repetition Scheduler, ported to Kotlin.
 *
 * ── PROVENANCE / LICENSING (read before touching this file) ─────────────────
 * This is a hand port of the **MIT-licensed** reference implementation
 * `open-spaced-repetition/py-fsrs` v6.3.2 (`fsrs/scheduler.py`, `fsrs/card.py`,
 * commit 9446cb0), Copyright (c) 2022 Open Spaced Repetition. The MIT notice is
 * reproduced in the repo-root `NOTICE.md` and in the app's
 * *Config → About → Licenses & Attribution* screen, as MIT requires.
 *
 * It is emphatically **NOT** derived from `ankitects/anki` or
 * `ankidroid/Anki-Android`. Those are AGPL-3.0 / GPL-3.0 and copying from them
 * would force Clackpad — a closed-source commercial app — to open-source. If
 * you ever need to change a formula here, go back to py-fsrs or rs-fsrs (both
 * MIT) or fsrs-rs (BSD-3). Never to Anki.
 *
 * ── SCOPE ───────────────────────────────────────────────────────────────────
 * The *scheduler* only. The FSRS **optimizer/trainer** (which fits the 21
 * weights to a user's own review history) is deliberately not ported: it needs
 * a full autograd framework and ~1000 logged reviews before it beats the
 * defaults, neither of which is worth carrying in a keyboard. Clackpad ships
 * the published FSRS-6 default weights, fixed.
 *
 * ── DEPENDENCIES ────────────────────────────────────────────────────────────
 * `kotlin.math` + `java.util.Random`, both already on the platform. No Gradle
 * dependency, no Android import — which also makes this file plain-JUnit
 * testable (see `FsrsTest.kt`), unlike anything that touches `Context`.
 *
 * ── THE MODEL, IN ONE PARAGRAPH ─────────────────────────────────────────────
 * Every card carries two latent numbers. **Stability** (S, in days) is the
 * interval at which recall probability has decayed to 90%. **Difficulty** (D,
 * 1..10) is how much a successful review grows S. Retrievability
 * R(t) = (1 + FACTOR·t/S)^DECAY is the predicted probability of recall t days
 * after the last review. Scheduling is just inverting R: solve for the t at
 * which R hits [desiredRetention]. Each review updates S and D from the grade
 * (Again/Hard/Good/Easy), the elapsed time, and the 21 weights.
 */
object FsrsParams {
    /** FSRS-6's default decay, `FSRS_DEFAULT_DECAY` in py-fsrs. Also w[20]. */
    const val DEFAULT_DECAY = 0.1542

    /**
     * `DEFAULT_PARAMETERS` from py-fsrs 6.3.2 `fsrs/scheduler.py`. 21 weights.
     * w[0..3]   initial stability per grade (Again/Hard/Good/Easy)
     * w[4..5]   initial difficulty
     * w[6..7]   difficulty update (delta + mean reversion)
     * w[8..10]  recall-stability growth
     * w[11..14] forget-stability
     * w[15..16] hard penalty / easy bonus
     * w[17..19] same-day (short-term) stability
     * w[20]     decay
     */
    val DEFAULT = doubleArrayOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001,
        1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014,
        1.8729, 0.5425, 0.0912, 0.0658, DEFAULT_DECAY,
    )

    const val STABILITY_MIN = 0.001
    const val MIN_DIFFICULTY = 1.0
    const val MAX_DIFFICULTY = 10.0
}

/** The four grades. Values match py-fsrs `Rating` (Again=1 … Easy=4). */
enum class Grade(val value: Int) {
    AGAIN(1), HARD(2), GOOD(3), EASY(4);

    companion object {
        fun of(v: Int): Grade = entries.firstOrNull { it.value == v } ?: GOOD
    }
}

/** Card lifecycle. Values match py-fsrs `State` (Learning=1, Review=2, Relearning=3). */
enum class CardState(val value: Int) {
    LEARNING(1), REVIEW(2), RELEARNING(3);

    companion object {
        fun of(v: Int): CardState = entries.firstOrNull { it.value == v } ?: LEARNING
    }
}

/**
 * A schedulable card's FSRS state. Immutable — [Fsrs.review] returns a new one,
 * mirroring py-fsrs's `copy(card)`.
 *
 * [stability]/[difficulty] are null for a card that has never been graded (a
 * fresh lookup); [step] is the index into the learning/relearning steps and is
 * null exactly when [state] is [CardState.REVIEW]. Times are epoch millis, UTC
 * — the same clock `System.currentTimeMillis()` returns.
 */
data class FsrsCard(
    val state: CardState = CardState.LEARNING,
    val step: Int? = 0,
    val stability: Double? = null,
    val difficulty: Double? = null,
    val due: Long = 0L,
    val lastReview: Long? = null,
)

/**
 * The scheduler itself. Construct once and reuse; it holds no per-card state.
 *
 * [learningStepsMs]/[relearningStepsMs] are the short, same-session steps a
 * card walks before it graduates to real day-scale intervals (py-fsrs defaults:
 * 1min then 10min for new cards, 10min after a lapse).
 */
class Fsrs(
    val parameters: DoubleArray = FsrsParams.DEFAULT,
    val desiredRetention: Double = 0.9,
    val learningStepsMs: LongArray = longArrayOf(60_000L, 600_000L),
    val relearningStepsMs: LongArray = longArrayOf(600_000L),
    val maximumInterval: Int = 36500,
    val enableFuzzing: Boolean = true,
    private val random: Random = Random(),
) {
    private val w = parameters
    private val decay = -w[20]
    private val factor = 0.9.pow(1.0 / decay) - 1.0

    // ── public API ───────────────────────────────────────────────────────────

    /**
     * Predicted probability of recalling [card] at [now]. 0 for a card that has
     * never been reviewed (py-fsrs returns 0 there rather than 1 — an ungraded
     * card has no memory to decay).
     */
    fun retrievability(card: FsrsCard, now: Long): Double {
        val last = card.lastReview ?: return 0.0
        val s = card.stability ?: return 0.0
        val elapsedDays = max(0L, floorDays(now - last))
        return (1.0 + factor * elapsedDays / s).pow(decay)
    }

    /**
     * Grade [card] with [grade] at [now] and return its new state, with [due]
     * set. Direct port of py-fsrs `Scheduler.review_card`.
     *
     * [fuzz] exists so the UI can compute the *shown* "Good · 4d" projection
     * deterministically (fuzz off) while the actually-stored schedule keeps the
     * randomness that stops a whole deck from clumping onto the same day.
     */
    fun review(card: FsrsCard, grade: Grade, now: Long, fuzz: Boolean = enableFuzzing): FsrsCard {
        var state = card.state
        var step = card.step
        var stability = card.stability
        var difficulty = card.difficulty

        // Python: (review_datetime - card.last_review).days — timedelta.days
        // floors, so this is a floor division, not a truncation. Null when the
        // card has never been graded.
        val daysSince: Long? = card.lastReview?.let { floorDays(now - it) }
        var intervalMs = 0L

        when (state) {
            CardState.LEARNING -> {
                val curStep = step ?: 0
                if (stability == null || difficulty == null) {
                    stability = initialStability(grade)
                    difficulty = initialDifficulty(grade, clamp = true)
                } else {
                    val s0 = stability; val d0 = difficulty
                    if (daysSince != null && daysSince < 1) {
                        stability = shortTermStability(s0, grade)
                    } else {
                        stability = nextStability(d0, s0, retrievability(card, now), grade)
                    }
                    difficulty = nextDifficulty(d0, grade)
                }

                // First clause covers a card left mid-way through a longer
                // learning-step list than the scheduler now has.
                if (learningStepsMs.isEmpty() ||
                    (curStep >= learningStepsMs.size && grade != Grade.AGAIN)
                ) {
                    state = CardState.REVIEW; step = null
                    intervalMs = nextIntervalDays(stability) * DAY_MS
                } else when (grade) {
                    Grade.AGAIN -> { step = 0; intervalMs = learningStepsMs[0] }
                    Grade.HARD -> intervalMs = hardStepInterval(learningStepsMs, curStep)
                    Grade.GOOD ->
                        if (curStep + 1 == learningStepsMs.size) {
                            state = CardState.REVIEW; step = null
                            intervalMs = nextIntervalDays(stability) * DAY_MS
                        } else {
                            step = curStep + 1; intervalMs = learningStepsMs[curStep + 1]
                        }
                    Grade.EASY -> {
                        state = CardState.REVIEW; step = null
                        intervalMs = nextIntervalDays(stability) * DAY_MS
                    }
                }
            }

            CardState.REVIEW -> {
                val s0 = stability!!; val d0 = difficulty!!
                stability = if (daysSince != null && daysSince < 1) {
                    shortTermStability(s0, grade)
                } else {
                    nextStability(d0, s0, retrievability(card, now), grade)
                }
                difficulty = nextDifficulty(d0, grade)

                if (grade == Grade.AGAIN && relearningStepsMs.isNotEmpty()) {
                    state = CardState.RELEARNING; step = 0
                    intervalMs = relearningStepsMs[0]
                } else {
                    intervalMs = nextIntervalDays(stability) * DAY_MS
                }
            }

            CardState.RELEARNING -> {
                val curStep = step ?: 0
                val s0 = stability!!; val d0 = difficulty!!
                stability = if (daysSince != null && daysSince < 1) {
                    shortTermStability(s0, grade)
                } else {
                    nextStability(d0, s0, retrievability(card, now), grade)
                }
                difficulty = nextDifficulty(d0, grade)

                if (relearningStepsMs.isEmpty() ||
                    (curStep >= relearningStepsMs.size && grade != Grade.AGAIN)
                ) {
                    state = CardState.REVIEW; step = null
                    intervalMs = nextIntervalDays(stability) * DAY_MS
                } else when (grade) {
                    Grade.AGAIN -> { step = 0; intervalMs = relearningStepsMs[0] }
                    Grade.HARD -> intervalMs = hardStepInterval(relearningStepsMs, curStep)
                    Grade.GOOD ->
                        if (curStep + 1 == relearningStepsMs.size) {
                            state = CardState.REVIEW; step = null
                            intervalMs = nextIntervalDays(stability) * DAY_MS
                        } else {
                            step = curStep + 1; intervalMs = relearningStepsMs[curStep + 1]
                        }
                    Grade.EASY -> {
                        state = CardState.REVIEW; step = null
                        intervalMs = nextIntervalDays(stability) * DAY_MS
                    }
                }
            }
        }

        if (fuzz && state == CardState.REVIEW) intervalMs = fuzzedInterval(intervalMs)

        return FsrsCard(
            state = state, step = step, stability = stability, difficulty = difficulty,
            due = now + intervalMs, lastReview = now,
        )
    }

    /**
     * The interval (in ms from [now]) that grading [card] with [grade] would
     * produce — fuzz off, so the four button labels are stable while the user
     * looks at them. Cheap: it is [review] with the result thrown away.
     */
    fun projectedIntervalMs(card: FsrsCard, grade: Grade, now: Long): Long =
        review(card, grade, now, fuzz = false).due - now

    // ── the algorithm (py-fsrs private methods, one-for-one) ─────────────────

    private fun clampDifficulty(d: Double) = min(max(d, FsrsParams.MIN_DIFFICULTY), FsrsParams.MAX_DIFFICULTY)
    private fun clampStability(s: Double) = max(s, FsrsParams.STABILITY_MIN)

    private fun initialStability(grade: Grade) = clampStability(w[grade.value - 1])

    private fun initialDifficulty(grade: Grade, clamp: Boolean): Double {
        val d = w[4] - exp(w[5] * (grade.value - 1)) + 1.0
        return if (clamp) clampDifficulty(d) else d
    }

    /** Invert R(t) for [desiredRetention]; whole days, clamped to [1, maximumInterval]. */
    private fun nextIntervalDays(stability: Double): Long {
        val raw = (stability / factor) * (desiredRetention.pow(1.0 / decay) - 1.0)
        // Python's round() is round-half-to-even; Math.rint is exactly that.
        val rounded = Math.rint(raw).toLong()
        return min(max(rounded, 1L), maximumInterval.toLong())
    }

    /** Same-day re-review: S moves by a small multiplier, floored at 1 for a pass. */
    private fun shortTermStability(stability: Double, grade: Grade): Double {
        var inc = exp(w[17] * (grade.value - 3 + w[18])) * stability.pow(-w[19])
        if (grade != Grade.AGAIN) inc = max(inc, 1.0)
        return clampStability(stability * inc)
    }

    private fun nextDifficulty(difficulty: Double, grade: Grade): Double {
        // Linear damping: the closer D already is to 10, the less a bad grade
        // can push it further. Mean reversion pulls D back toward the "Easy"
        // initial difficulty with weight w[7].
        val deltaD = -(w[6] * (grade.value - 3))
        val damped = difficulty + (10.0 - difficulty) * deltaD / 9.0
        val arg1 = initialDifficulty(Grade.EASY, clamp = false)
        return clampDifficulty(w[7] * arg1 + (1.0 - w[7]) * damped)
    }

    private fun nextStability(difficulty: Double, stability: Double, r: Double, grade: Grade): Double {
        val s = if (grade == Grade.AGAIN) nextForgetStability(difficulty, stability, r)
        else nextRecallStability(difficulty, stability, r, grade)
        return clampStability(s)
    }

    private fun nextForgetStability(difficulty: Double, stability: Double, r: Double): Double {
        val longTerm = w[11] * difficulty.pow(-w[12]) *
            ((stability + 1.0).pow(w[13]) - 1.0) * exp((1.0 - r) * w[14])
        val shortTerm = stability / exp(w[17] * w[18])
        return min(longTerm, shortTerm)
    }

    private fun nextRecallStability(difficulty: Double, stability: Double, r: Double, grade: Grade): Double {
        val hardPenalty = if (grade == Grade.HARD) w[15] else 1.0
        val easyBonus = if (grade == Grade.EASY) w[16] else 1.0
        return stability * (
            1.0 + exp(w[8]) * (11.0 - difficulty) * stability.pow(-w[9]) *
                (exp((1.0 - r) * w[10]) - 1.0) * hardPenalty * easyBonus
            )
    }

    /**
     * py-fsrs "Hard on a learning step": step 0 with one step is 1.5x it, step 0
     * with two or more is the mean of the first two, otherwise the step repeats.
     */
    private fun hardStepInterval(steps: LongArray, curStep: Int): Long = when {
        curStep == 0 && steps.size == 1 -> (steps[0] * 1.5).toLong()
        curStep == 0 && steps.size >= 2 -> ((steps[0] + steps[1]) / 2.0).toLong()
        else -> steps[curStep]
    }

    /**
     * Spread day-scale intervals a little so a deck learned in one sitting does
     * not come back as one wall on one day. Not applied below 2.5 days.
     */
    private fun fuzzedInterval(intervalMs: Long): Long {
        val days = floorDays(intervalMs)
        if (days < 2.5) return intervalMs

        var delta = 1.0
        for ((start, end, f) in FUZZ_RANGES) delta += f * max(min(days.toDouble(), end) - start, 0.0)

        var minIvl = max(2L, Math.rint(days - delta).toLong())
        val maxIvl = min(Math.rint(days + delta).toLong(), maximumInterval.toLong())
        minIvl = min(minIvl, maxIvl)

        val picked = random.nextDouble() * (maxIvl - minIvl + 1) + minIvl
        return min(Math.rint(picked).toLong(), maximumInterval.toLong()) * DAY_MS
    }

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000

        /** (start, end, factor) — py-fsrs `FUZZ_RANGES`. */
        private val FUZZ_RANGES = listOf(
            Triple(2.5, 7.0, 0.15),
            Triple(7.0, 20.0, 0.1),
            Triple(20.0, Double.POSITIVE_INFINITY, 0.05),
        )

        /** Python `timedelta.days` semantics: floor, not truncate-toward-zero. */
        fun floorDays(ms: Long): Long = Math.floorDiv(ms, DAY_MS)

        // ── Leitner → FSRS migration ─────────────────────────────────────────
        /**
         * The old Wordbook was five Leitner boxes with fixed intervals
         * `[1, 3, 7, 14, 30]` days and no per-card memory beyond the box index.
         * FSRS wants (stability, difficulty), so migration has to invent both.
         *
         * **Stability.** A card sitting in box N had, under Leitner, survived
         * N-1 successful reviews and was next due `INTERVAL_DAYS[N-1]` days
         * out. The honest translation of "this user was successfully recalling
         * this at a D-day spacing" into FSRS's vocabulary is: pick the S whose
         * *own* scheduled interval is that same D at the default 90% retention.
         * Inverting `nextIntervalDays` gives
         *
         *     S = D * FACTOR / (0.9^(1/DECAY) - 1)
         *
         * so a card keeps exactly the spacing it already had. It neither gains
         * free progress nor gets dumped back to "new" — the two failure modes
         * that would make a migration feel like data loss.
         *
         * **Difficulty.** Leitner never recorded difficulty, so any value is a
         * guess; the only defensible guess is a neutral one. We use FSRS's own
         * initial difficulty for a "Good" first answer (~5.28 with default
         * weights) for every migrated card, which is what FSRS itself would
         * have assumed had the card been introduced and passed once. Two or
         * three real reviews move D off this prior anyway.
         *
         * **State.** All migrated cards land in [CardState.REVIEW]: they are
         * genuinely past the introduction phase (they have a box and a due
         * date), and putting them back into 1-minute learning steps would be a
         * worse lie than the difficulty prior. Box 1 included — box 1 under
         * Leitner still means "reviewed, answer it again tomorrow".
         *
         * [dueAt] is carried across verbatim (0 for "due now"), so nothing that
         * was due stops being due and nothing that was scheduled comes early.
         */
        fun fromLeitnerBox(box: Int, dueAt: Long, lastReview: Long?): FsrsCard {
            val b = box.coerceIn(1, LEITNER_INTERVAL_DAYS.size)
            // S is *defined* as the interval at which retrievability hits 0.9,
            // and nextIntervalDays at desiredRetention == 0.9 collapses to
            // (S/FACTOR)*FACTOR == S, so "the S that reproduces a D-day spacing
            // at default retention" is simply S = D. No inversion arithmetic
            // needed, and it stays right whatever DECAY the weights carry.
            val stability = max(LEITNER_INTERVAL_DAYS[b - 1].toDouble(), FsrsParams.STABILITY_MIN)
            // Neutral prior: what FSRS assumes after one "Good".
            val difficulty = (FsrsParams.DEFAULT[4] - exp(FsrsParams.DEFAULT[5] * (Grade.GOOD.value - 1)) + 1.0)
                .coerceIn(FsrsParams.MIN_DIFFICULTY, FsrsParams.MAX_DIFFICULTY)
            return FsrsCard(
                state = CardState.REVIEW, step = null,
                stability = stability, difficulty = difficulty,
                due = dueAt, lastReview = lastReview,
            )
        }

        /**
         * Convert one whole legacy Wordbook row into an FSRS card.
         *
         * The old row shape was `{"w","t","b","d"}` and `recordLookup` wrote
         * `"d": 0` for a word that had merely been *looked up*, never graded.
         * That distinction is worth preserving:
         *
         *  - `dueAt > 0` — Leitner had actually scheduled this card, so it has
         *    a real (if crude) review history. It becomes a Review card via
         *    [fromLeitnerBox], and its last-review time is *reconstructed
         *    exactly*: Leitner set `due = reviewedAt + INTERVAL_DAYS[box-1]`,
         *    so `reviewedAt = due - INTERVAL_DAYS[box-1]`. Without this the
         *    card would have a null lastReview, retrievability would evaluate
         *    to 0 ("totally forgotten"), and the very next Good would hand out
         *    an absurdly large stability bonus.
         *
         *  - `dueAt <= 0` — looked up but never graded. It becomes a genuinely
         *    new card (Learning, no stability yet, due immediately), which is
         *    exactly what it was. Inventing a memory for it would be worse
         *    than admitting there isn't one.
         */
        fun migrateLeitner(box: Int, dueAt: Long): FsrsCard {
            if (dueAt <= 0L) return FsrsCard(CardState.LEARNING, 0, null, null, 0L, null)
            val b = box.coerceIn(1, LEITNER_INTERVAL_DAYS.size)
            val reviewedAt = dueAt - LEITNER_INTERVAL_DAYS[b - 1] * DAY_MS
            return fromLeitnerBox(b, dueAt, reviewedAt)
        }

        /** The old Wordbook's `INTERVAL_DAYS`, kept only for the migration above. */
        val LEITNER_INTERVAL_DAYS = intArrayOf(1, 3, 7, 14, 30)
    }
}
