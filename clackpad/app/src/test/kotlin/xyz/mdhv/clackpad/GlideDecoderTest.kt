package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Glide/swipe decode parity suite — the Kotlin twin of `tests/glide-decode.test.js`.
 *
 * Every case in that file is mirrored here with the same inputs and the same
 * expectations, and on top of them this suite pins the EXACT score doubles the
 * JavaScript produces. Those numbers were captured by loading the real
 * `resamplePoly` / `pathLength` / `decodeGlide` / `FREQ_RANK` text straight out
 * of `clackpad/app/src/main/assets/keyboard.html` into Node and patching only
 * `decodeGlide`'s final `return` so the internal `{w,s}` list escapes —
 * nothing else about the reference was altered. They are asserted bit-exactly
 * (delta `0.0`), which is a stronger claim than the 1e-12 numeric parity
 * `FsrsTest` holds Fsrs.kt to, and is achievable because [GlideGeometry.jsHypot]
 * reproduces V8's `Math.hypot` arithmetic rather than approximating it.
 *
 * As the JS file's own header says: `decodeGlide()` normally scores candidates
 * against REAL key positions from the live DOM layout. That is not available
 * headless, so — exactly as `scripts/extract_logic.mjs` does — this test injects
 * a fixture [GlideKeyCenters] mapping a..z onto a single-row 100-unit grid.
 * These tests assert the algorithm's ranking/shape behaviour, NOT real-layout
 * key positions (that needs a device/emulator).
 */
class GlideDecoderTest {

    // ── fixtures ────────────────────────────────────────────────────────
    // The port of the harness-authored glideLetterCenters() in
    // scripts/extract_logic.mjs: a..z on one row, 100 units apart.
    // LinkedHashMap so key enumeration order is a..z, matching Object.keys().
    private val fixtureCenters = GlideKeyCenters {
        LinkedHashMap<Char, GlidePoint>().apply {
            for (i in 0 until 26) put(('a' + i), GlidePoint(i * 100.0, 0.0))
        }
    }

    private lateinit var dec: GlideDecoder

    /** Mirrors the JS `beforeEach` — `logic._setKeyWidth(100)`. */
    @Before
    fun setUp() {
        dec = GlideDecoder(fixtureCenters)
        dec.keyWidth = 100.0
    }

    /** Port of the JS test helper of the same name. */
    private fun strokeThrough(letters: List<Char>, samplesPerHop: Int = 8): List<GlidePoint> {
        val centers = letters.map { GlidePoint((it.code - 97) * 100.0, 0.0) }
        val path = ArrayList<GlidePoint>()
        for (i in 0 until centers.size - 1) {
            val a = centers[i]
            val b = centers[i + 1]
            for (s in 0 until samplesPerHop) {
                val t = s.toDouble() / samplesPerHop
                path.add(GlidePoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
            }
        }
        path.add(centers[centers.size - 1])
        return path
    }

    private fun visited(vararg keys: Char) = keys.map { it.toString() }

    private fun assertScores(expected: List<Pair<String, Double>>, actual: List<ScoredGlideWord>) {
        assertEquals("candidate words", expected.map { it.first }, actual.map { it.word })
        for (i in expected.indices) {
            // delta 0.0 — bit-exact parity with the JavaScript, not "close".
            assertEquals("score for '${expected[i].first}'", expected[i].second, actual[i].score, 0.0)
        }
    }

    // ── the five cases from tests/glide-decode.test.js, verbatim ────────

    @Test
    fun `a straight a-b-c stroke resolves to abc over the shape-mismatched acb`() {
        dec.activeWords = listOf("abc", "acb", "bad", "dab")
        val result = dec.decode(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertTrue("expected at least one candidate", result.isNotEmpty())
        assertEquals("abc", result[0])
    }

    @Test
    fun `a short direct hop with low letter coverage yields no candidates`() {
        dec.activeWords = listOf("abc", "acb", "bad", "dab")
        // Stroke jumps straight from "a" to "e", never crossing b/c — "abc"/"acb"
        // both fail the coverage gate.
        val result = dec.decode(visited('a', 'e'), strokeThrough(listOf('a', 'e')))
        assertEquals(emptyList<String>(), result)
    }

    @Test
    fun `fewer than 2 visited keys always returns no candidates`() {
        dec.activeWords = listOf("abc")
        assertEquals(
            emptyList<String>(),
            dec.decode(visited('a'), strokeThrough(listOf('a', 'b', 'c'))),
        )
    }

    @Test
    fun `a too-short glidePath always returns no candidates`() {
        dec.activeWords = listOf("abc")
        val twoPoints = listOf(GlidePoint(0.0, 0.0), GlidePoint(100.0, 0.0))
        assertEquals(emptyList<String>(), dec.decode(visited('a', 'b'), twoPoints))
    }

    @Test
    fun `results are capped at 4 candidates`() {
        dec.activeWords = listOf("ab", "ac", "ad", "ae", "af", "ag")
        // A short a→g sweep is a plausible (if messy) shape match for several of
        // the 2-letter "a?" candidates above — enough to exercise the cap.
        val result = dec.decode(visited('a', 'g'), strokeThrough(listOf('a', 'g')))
        assertTrue(result.size <= GlideDecoder.MAX_RESULTS)
    }

    // ── exact-score parity for those same strokes ───────────────────────

    @Test
    fun `abc stroke scores match the JavaScript exactly`() {
        dec.activeWords = listOf("abc", "acb", "bad", "dab")
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertScores(
            listOf("abc" to -0.25000000000000006, "acb" to 1.3478536139718647),
            scored,
        )
        assertEquals(listOf("abc", "acb"), dec.decode(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c'))))
    }

    @Test
    fun `the coverage-gated a-e stroke scores nothing at all`() {
        dec.activeWords = listOf("abc", "acb", "bad", "dab")
        assertEquals(
            emptyList<ScoredGlideWord>(),
            dec.scoreCandidates(visited('a', 'e'), strokeThrough(listOf('a', 'e'))),
        )
    }

    @Test
    fun `the two-point stroke is killed by the ideal-path length gate, not the point count`() {
        // Documents a subtlety the JS test's own name gets wrong: decodeGlide's
        // early return is `glidePath.length < 2`, so a 2-point path is NOT
        // rejected up front. "abc" dies later, on the length gate — its ideal
        // path is 200px and the finger travelled 100px, below the 0.6 floor.
        dec.activeWords = listOf("abc")
        val twoPoints = listOf(GlidePoint(0.0, 0.0), GlidePoint(100.0, 0.0))
        assertEquals(emptyList<ScoredGlideWord>(), dec.scoreCandidates(visited('a', 'b'), twoPoints))
        // Same stroke, a word whose ideal path the finger DID cover: survives.
        dec.activeWords = listOf("ab")
        assertScores(
            listOf("ab" to -0.25000000000000006),
            dec.scoreCandidates(visited('a', 'b'), twoPoints),
        )
    }

    @Test
    fun `the 4-candidate cap case scores exactly one survivor`() {
        dec.activeWords = listOf("ab", "ac", "ad", "ae", "af", "ag")
        val scored = dec.scoreCandidates(visited('a', 'g'), strokeThrough(listOf('a', 'g')))
        assertScores(listOf("ag" to -0.25), scored)
    }

    // ── scoring components, one at a time ───────────────────────────────

    @Test
    fun `exact-endpoint match beats a common word that only ends adjacent`() {
        // The endsPenalty case the JS comments call out by name: "get" must not
        // steal a stroke the user clearly aimed at "hey".
        dec.activeWords = listOf("get", "hey", "her", "hi", "he")
        val scored = dec.scoreCandidates(visited('h', 'e', 'y'), strokeThrough(listOf('h', 'e', 'y')))
        assertScores(listOf("hey" to -0.11510067114093969), scored)
    }

    @Test
    fun `FREQ_RANK prior separates two otherwise similar candidates`() {
        // "the" is rank 0 (freq 0.0); "te" is unlisted and takes the neutral 0.5
        // prior, so despite its shorter, tighter shape it loses.
        dec.activeWords = listOf("the", "thy", "toe", "tie", "te")
        val scored = dec.scoreCandidates(visited('t', 'h', 'e'), strokeThrough(listOf('t', 'h', 'e')))
        assertScores(listOf("the" to -0.55, "te" to -0.24999999999999994), scored)
    }

    @Test
    fun `key width rescales the shape cost`() {
        // Same stroke as the abc case, KEY_W_CUR doubled: cost is divided by
        // N*KEY_W_CUR, so the mismatched "acb" gets cheaper while the exact
        // match stays pinned by its zero shape cost.
        dec.keyWidth = 200.0
        dec.activeWords = listOf("abc", "acb", "bad", "dab")
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertScores(
            listOf("abc" to -0.25000000000000006, "acb" to 1.1612594110733139),
            scored,
        )
    }

    @Test
    fun `words longer than the visited run plus four are never scored`() {
        dec.activeWords = listOf("abcdefg", "abc")
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertScores(listOf("abc" to -0.25000000000000006), scored)
    }

    @Test
    fun `a repeated dictionary entry is scored once`() {
        dec.activeWords = listOf("abc", "abc", "acb")
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertScores(
            listOf("abc" to -0.25000000000000006, "acb" to 1.3478536139718647),
            scored,
        )
    }

    @Test
    fun `equal scores keep dictionary order — the sort is stable`() {
        // An arched stroke from a to c: "abc" and "ac" resample to the SAME
        // ideal polyline, so their scores are bit-identical and only stability
        // decides the winner. Dictionary order is abc, acb, ac.
        val curve = (0..40).map {
            val t = it / 40.0
            GlidePoint(t * 200.0, Math.sin(t * Math.PI) * 60.0)
        }
        dec.activeWords = listOf("abc", "acb", "ac")
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), curve)
        assertScores(
            listOf(
                "abc" to 0.16012371279039317,
                "ac" to 0.16012371279039317,
                "acb" to 1.4581551659609546,
            ),
            scored,
        )
        assertEquals(scored[0].score, scored[1].score, 0.0)   // a genuine tie
    }

    // ── dictionary sources ──────────────────────────────────────────────

    @Test
    fun `baseWords is used only when activeWords is empty`() {
        dec.activeWords = emptyList()
        dec.baseWords = listOf("abc", "acb")
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertScores(
            listOf("abc" to -0.25000000000000006, "acb" to 1.3478536139718647),
            scored,
        )

        // Non-empty activeWords wins outright; baseWords is not consulted.
        dec.activeWords = listOf("abc")
        assertScores(
            listOf("abc" to -0.25000000000000006),
            dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c'))),
        )
    }

    @Test
    fun `the second-language pass adds candidates and never duplicates them`() {
        dec.activeWords = listOf("abc")
        dec.words2 = listOf("abc", "aac", "abb")   // "abc" is in BOTH dictionaries
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        // glide-double-letter-coverage — "aac"/"abb" each carry a consecutive
        // repeated letter. Coverage is now walked against each word's own
        // repeats COLLAPSED (see [GlideDecoder.scoreWord]'s own doc): "aac"
        // collapses to "ac" and now fully matches (2-of-2, was 1-of-3 and
        // gated out before the fix — a real glide through a-b-c legitimately
        // supports "aac" reducing to "ac"), and "abb" collapses to "ab",
        // raising its coverage from 2/3 to 2/2 and changing its score
        // (still gated in either way, just a different exact number).
        assertScores(
            listOf("abc" to -0.25000000000000006, "aac" to -0.25000000000000006, "abb" to 1.3908645369262356),
            scored,
        )
    }

    @Test
    fun `the indexed path scores the same words in bucket order`() {
        // WORD_BY_ENDFL enumeration visits startLetter x endLetter buckets, so
        // candidates are scored in a different ORDER than the linear scan —
        // which, through the stable sort, is observable. Same words, same
        // scores, and "bad" is still dropped by the coverage gate.
        val words = listOf("abc", "acb", "aec", "bad", "dab", "ab")
        dec.activeWords = words
        dec.wordIndex = GlideGeometry.buildEndFirstLastIndex(words)
        val scored = dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c')))
        assertScores(
            listOf(
                "abc" to -0.25000000000000006,
                "acb" to 1.3478536139718647,
                "ab" to 1.3908645369262356,
            ),
            scored,
        )
    }

    @Test
    fun `buildEndFirstLastIndex mirrors buildWordIndexes' WORD_BY_ENDFL`() {
        val idx = GlideGeometry.buildEndFirstLastIndex(listOf("abc", "acb", "a", "", "ab", "aec"))
        // "a" (length 1) and "" are skipped; bucket order follows word order.
        assertEquals(setOf("ac", "ab"), idx.keys)
        assertEquals(listOf("abc", "aec"), idx["ac"])
        assertEquals(listOf("acb", "ab"), idx["ab"])
    }

    // ── FREQ_RANK ───────────────────────────────────────────────────────

    @Test
    fun `FREQ_RANK reproduces the JavaScript Map exactly, duplicate and all`() {
        assertEquals(150, GlideDecoder.FREQ_WORDS.split(' ').size)
        // "when" is listed twice; `new Map` keeps the LAST index and counts the
        // key once — so size is 149, and 149 is the divisor of the freq prior.
        assertEquals(149, GlideDecoder.FREQ_RANK.size)
        assertEquals(122, GlideDecoder.FREQ_RANK["when"])
        assertEquals(0, GlideDecoder.FREQ_RANK["the"])
        assertEquals(149, GlideDecoder.FREQ_RANK["always"])
        assertEquals(5, GlideDecoder.FREQ_RANK["a"])
        assertEquals(null, GlideDecoder.FREQ_RANK["zzz"])
        // Insertion order preserved (LinkedHashMap), first occurrence wins the slot.
        assertEquals("the", GlideDecoder.FREQ_RANK.keys.first())
    }

    // ── geometry helpers ────────────────────────────────────────────────

    private fun assertPoints(expected: List<Pair<Double, Double>>, actual: List<GlidePoint>) {
        assertEquals("point count", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("x[$i]", expected[i].first, actual[i].x, 0.0)
            assertEquals("y[$i]", expected[i].second, actual[i].y, 0.0)
        }
    }

    @Test
    fun `pathLength matches the JavaScript`() {
        assertEquals(
            15.0,
            GlideGeometry.pathLength(
                listOf(GlidePoint(0.0, 0.0), GlidePoint(3.0, 4.0), GlidePoint(3.0, 14.0)),
            ),
            0.0,
        )
        assertEquals(0.0, GlideGeometry.pathLength(emptyList()), 0.0)
        assertEquals(0.0, GlideGeometry.pathLength(listOf(GlidePoint(5.0, 5.0))), 0.0)
    }

    @Test
    fun `resamplePoly matches the JavaScript on straight, bent and uneven paths`() {
        assertPoints(
            listOf(0.0 to 0.0, 25.0 to 0.0, 50.0 to 0.0, 75.0 to 0.0, 100.0 to 0.0),
            GlideGeometry.resamplePoly(listOf(GlidePoint(0.0, 0.0), GlidePoint(100.0, 0.0)), 5),
        )
        assertPoints(
            listOf(0.0 to 0.0, 14.0 to 0.0, 28.0 to 0.0, 30.0 to 12.0, 30.0 to 26.0, 30.0 to 40.0),
            GlideGeometry.resamplePoly(
                listOf(GlidePoint(0.0, 0.0), GlidePoint(30.0, 0.0), GlidePoint(30.0, 40.0)),
                6,
            ),
        )
        assertPoints(
            listOf(
                0.0 to 0.0,
                18.5 to 0.0,
                37.0 to 0.0,
                55.50000000000001 to 0.0,
                74.0 to 0.0,
                92.5 to 0.0,
                101.0 to 10.0,
            ),
            GlideGeometry.resamplePoly(
                listOf(
                    GlidePoint(0.0, 0.0),
                    GlidePoint(1.0, 0.0),
                    GlidePoint(101.0, 0.0),
                    GlidePoint(101.0, 10.0),
                ),
                7,
            ),
        )
        // A zero-length leading segment must not divide by zero (`seg || 1`).
        assertPoints(
            listOf(0.0 to 0.0, 12.5 to 12.5, 25.0 to 25.0, 37.5 to 37.5, 50.0 to 50.0),
            GlideGeometry.resamplePoly(
                listOf(GlidePoint(0.0, 0.0), GlidePoint(0.0, 0.0), GlidePoint(50.0, 50.0)),
                5,
            ),
        )
    }

    @Test
    fun `resamplePoly degenerate cases match the JavaScript`() {
        // Empty in, empty out — NOT n copies.
        assertEquals(emptyList<GlidePoint>(), GlideGeometry.resamplePoly(emptyList(), 5))
        // One point in: n copies of it.
        assertPoints(
            listOf(3.0 to 4.0, 3.0 to 4.0, 3.0 to 4.0),
            GlideGeometry.resamplePoly(listOf(GlidePoint(3.0, 4.0)), 3),
        )
        // Zero total length: n copies of pts[0].
        assertPoints(
            listOf(3.0 to 4.0, 3.0 to 4.0, 3.0 to 4.0, 3.0 to 4.0),
            GlideGeometry.resamplePoly(
                listOf(GlidePoint(3.0, 4.0), GlidePoint(3.0, 4.0), GlidePoint(3.0, 4.0)),
                4,
            ),
        )
        // n == 2 is the endpoints.
        assertPoints(
            listOf(0.0 to 0.0, 10.0 to 0.0),
            GlideGeometry.resamplePoly(listOf(GlidePoint(0.0, 0.0), GlidePoint(10.0, 0.0)), 2),
        )
        // n == 1 divides by (n-1) == 0 in the JS and yields NaN. Faithfully so.
        val one = GlideGeometry.resamplePoly(listOf(GlidePoint(0.0, 0.0), GlidePoint(10.0, 0.0)), 1)
        assertEquals(1, one.size)
        assertTrue("x should be NaN, was ${one[0].x}", one[0].x.isNaN())
        assertTrue("y should be NaN, was ${one[0].y}", one[0].y.isNaN())
    }

    @Test
    fun `jsHypot matches Math hypot on the values and edge cases that matter`() {
        assertEquals(5.0, GlideGeometry.jsHypot(3.0, 4.0), 0.0)
        assertEquals(5.0, GlideGeometry.jsHypot(-3.0, -4.0), 0.0)
        assertEquals(0.0, GlideGeometry.jsHypot(0.0, 0.0), 0.0)
        assertEquals(100.0, GlideGeometry.jsHypot(100.0, 0.0), 0.0)
        // Infinity wins over NaN — the order of V8's checks.
        assertEquals(
            Double.POSITIVE_INFINITY,
            GlideGeometry.jsHypot(Double.POSITIVE_INFINITY, Double.NaN),
            0.0,
        )
        assertTrue(GlideGeometry.jsHypot(Double.NaN, 1.0).isNaN())
        // Symmetric, and no overflow on huge inputs (the reason for the scaling).
        assertEquals(
            GlideGeometry.jsHypot(1e308, 1e308),
            GlideGeometry.jsHypot(1e308, 1e308),
            0.0,
        )
        assertTrue(GlideGeometry.jsHypot(1e308, 1e308).isFinite())
    }

    // ── sort semantics ──────────────────────────────────────────────────

    @Test
    fun `stableSortByScore is stable and treats NaN as equal, like SortCompare`() {
        val input = listOf(
            ScoredGlideWord("b", 1.0),
            ScoredGlideWord("a", 1.0),
            ScoredGlideWord("c", 0.5),
            ScoredGlideWord("d", 1.0),
        )
        assertEquals(
            listOf("c", "b", "a", "d"),
            GlideDecoder.stableSortByScore(input).map { it.word },
        )
        // A NaN score compares equal to everything and simply keeps its place —
        // Kotlin's own Double ordering would sort it to the very end instead.
        val withNaN = listOf(
            ScoredGlideWord("x", Double.NaN),
            ScoredGlideWord("y", 2.0),
            ScoredGlideWord("z", 1.0),
        )
        assertEquals(
            listOf("x", "z", "y"),
            GlideDecoder.stableSortByScore(withNaN).map { it.word },
        )
        assertEquals(emptyList<ScoredGlideWord>(), GlideDecoder.stableSortByScore(emptyList()))
    }

    // ── injection contract ──────────────────────────────────────────────

    /** Straight-line interpolation through `route`, `per` samples per hop. */
    private fun lerpRoute(route: List<GlidePoint>, per: Int): List<GlidePoint> {
        val p = ArrayList<GlidePoint>()
        for (i in 0 until route.size - 1) {
            for (s in 0 until per) {
                val t = s.toDouble() / per
                p.add(
                    GlidePoint(
                        route[i].x + (route[i + 1].x - route[i].x) * t,
                        route[i].y + (route[i + 1].y - route[i].y) * t,
                    ),
                )
            }
        }
        p.add(route[route.size - 1])
        return p
    }

    @Test
    fun `a word using a letter the layout does not expose is dropped`() {
        // Real geometry only publishes the keys actually on screen; a candidate
        // touching a missing letter must fall out (JS: `centers[ch]` undefined
        // -> `ok=false`). "abzc" clears the endpoint gates AND full coverage —
        // the missing 'z' centre is the only thing that can reject it.
        val partial = GlideKeyCenters {
            LinkedHashMap<Char, GlidePoint>().apply {
                for (c in listOf('a', 'b', 'c')) put(c, GlidePoint((c - 'a') * 100.0, 0.0))
            }
        }
        val d = GlideDecoder(partial)
        d.keyWidth = 100.0
        d.activeWords = listOf("abzc", "abc")
        val stroke = lerpRoute(listOf(GlidePoint(0.0, 0.0), GlidePoint(200.0, 0.0)), 16)
        val scored = d.scoreCandidates(listOf("a", "b", "z", "c"), stroke)
        assertScores(listOf("abc" to -0.25000000000000006), scored)
    }

    @Test
    fun `a surrogate pair in a candidate word is handled as one code point`() {
        // decodeGlide indexes `w[0]`/`w[w.length-1]` by CODE UNIT but walks the
        // ideal polyline with `for (const ch of w)`, i.e. by CODE POINT. This
        // port keeps both. Here "a😀c" clears the endpoint gates AND
        // full coverage (the visited run carries the two surrogate halves as
        // separate "keys"), so the ONLY thing that can reject it is the
        // code-point lookup missing `centers`. It is duly rejected, and plain
        // "ac" — which the same surrogate-laden visited run still covers —
        // survives with the JavaScript's exact score.
        dec.activeWords = listOf("a😀c", "ac", "abc")
        val stroke = lerpRoute(listOf(GlidePoint(0.0, 0.0), GlidePoint(200.0, 0.0)), 16)
        val scored = dec.scoreCandidates(listOf("a", "\uD83D", "\uDE00", "c"), stroke)
        assertScores(listOf("ac" to -0.25000000000000006), scored)
    }

    @Test
    fun `real geometry can be fed in through the same interface`() {
        // Proof the abstraction is not fixture-shaped: a three-row staggered
        // grid with row offsets decodes without touching the decoder, and the
        // scores still match the JavaScript run on the same geometry.
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val staggered = GlideKeyCenters {
            LinkedHashMap<Char, GlidePoint>().apply {
                rows.forEachIndexed { r, row ->
                    row.forEachIndexed { i, c ->
                        put(c, GlidePoint(i * 110.0 + r * 55.0, r * 140.0))
                    }
                }
            }
        }
        val d = GlideDecoder(staggered)
        d.keyWidth = 110.0
        d.activeWords = listOf("the", "thy", "toe", "top")
        val centers = staggered.centers()
        val stroke = lerpRoute(listOf(centers['t']!!, centers['h']!!, centers['e']!!), 12)
        assertScores(
            listOf("the" to -0.5499999999999998),
            d.scoreCandidates(listOf("t", "h", "e"), stroke),
        )
        assertEquals(listOf("the"), d.decode(listOf("t", "h", "e"), stroke))
    }

    // ── glide-candidate-hygiene ─────────────────────────────────────────
    // The two accuracy rules layered on top of the JS port, and the promise
    // that neither of them fires unless the caller opts in by supplying the
    // corpus rank map. See GlideDecoder's own class doc.

    @Test
    fun `a rank map is a word to its zero-based first position`() {
        val rank = GlideGeometry.buildWordRank(listOf("the", "and", "you", "the"))
        assertEquals(0, rank["the"])
        assertEquals(1, rank["and"])
        assertEquals(2, rank["you"])
        assertEquals("a repeated word is one entry, at its BEST rank", 3, rank.size)
    }

    /** With no [GlideDecoder.wordRank] the decoder is keyboard.html, exactly —
     *  including its willingness to commit a two-letter corpus token. Every
     *  parity vector above depends on this. */
    @Test
    fun `without a rank map short junk is still a candidate, as in the JavaScript`() {
        dec.activeWords = listOf("ac", "abc")
        val scored = dec.scoreCandidates(visited('a', 'c'), strokeThrough(listOf('a', 'c')))
        assertTrue("expected the 2-letter token to score", scored.any { it.word == "ac" })
    }

    /** With one, "ac" is what it is in the real corpus: noise. */
    @Test
    fun `with a rank map a two-letter non-word is dropped`() {
        dec.activeWords = listOf("ac", "abc")
        dec.wordRank = GlideGeometry.buildWordRank(dec.activeWords)
        val scored = dec.scoreCandidates(visited('a', 'c'), strokeThrough(listOf('a', 'c')))
        assertTrue("\"ac\" is not an English word and must not be glideable", scored.none { it.word == "ac" })
    }

    /** ...but a real two-letter word on the allow-list still is. */
    @Test
    fun `with a rank map a real two-letter word survives`() {
        dec.activeWords = listOf("ab", "am")
        dec.wordRank = GlideGeometry.buildWordRank(dec.activeWords)
        val scored = dec.scoreCandidates(visited('a', 'm'), strokeThrough(listOf('a', 'm')))
        assertTrue("\"am\" must stay glideable", scored.any { it.word == "am" })
    }

    /** A three-letter candidate ranked past [GlideDecoder.SHORT3_MAX_RANK] in
     *  the corpus is an initialism, not a word. Simulated here by padding the
     *  rank map rather than shipping a 20,000-word fixture. */
    @Test
    fun `with a rank map a deeply ranked three-letter token is dropped`() {
        dec.activeWords = listOf("abc")
        dec.wordRank = mapOf("abc" to GlideDecoder.SHORT3_MAX_RANK)
        assertTrue(
            dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c'))).isEmpty(),
        )
        dec.wordRank = mapOf("abc" to GlideDecoder.SHORT3_MAX_RANK - 1)
        assertTrue(
            dec.scoreCandidates(visited('a', 'b', 'c'), strokeThrough(listOf('a', 'b', 'c'))).isNotEmpty(),
        )
    }

    /** The rank-aware prior is monotone: of two otherwise identical
     *  candidates, the one the corpus says is commoner must score lower
     *  (better). Without it both got the flat [GlideDecoder.NEUTRAL_FREQ] and
     *  the tie fell to dictionary order, which is how "hg" beat "hello". */
    @Test
    fun `the rank-aware prior prefers the commoner of two equal-shaped words`() {
        // "abcd" and "abce" have near-identical ideal paths on the fixture row.
        dec.activeWords = listOf("abce", "abcd")
        dec.wordRank = mapOf("abcd" to 10, "abce" to 90_000)
        val stroke = strokeThrough(listOf('a', 'b', 'c', 'd'))
        val scored = dec.scoreCandidates(visited('a', 'b', 'c', 'd'), stroke)
        assertEquals("abcd", scored.first().word)
        val common = scored.first { it.word == "abcd" }.score
        val rare = scored.firstOrNull { it.word == "abce" }
        if (rare != null) assertTrue("the rare word must score worse", rare.score > common)
    }

    // ── contractions and hyphens: no key carries them, the output keeps them ──

    @Test
    fun `an apostrophe word is decoded from its letters and returned whole`() {
        dec.activeWords = listOf("don't", "it's", "i'm", "dot")
        assertEquals(listOf("don't"), dec.decode(visited('d', 'o', 'n', 't'), strokeThrough(listOf('d', 'o', 'n', 't'))).take(1))
        assertEquals("it's", dec.decode(visited('i', 't', 's'), strokeThrough(listOf('i', 't', 's'))).first())
        assertEquals("i'm", dec.decode(visited('i', 'm'), strokeThrough(listOf('i', 'm'))).first())
    }

    @Test
    fun `a plain word beats its contraction on a geometric tie`() {
        dec.activeWords = listOf("i'll", "ill")
        val r = dec.decode(visited('i', 'l', 'l'), strokeThrough(listOf('i', 'l', 'l')))
        assertEquals("ill", r.first())
    }

    @Test
    fun `a typographic apostrophe and a hyphen are skipped the same way`() {
        dec.activeWords = listOf("don\u2019t", "a-b")
        assertEquals("don\u2019t", dec.decode(visited('d', 'o', 'n', 't'), strokeThrough(listOf('d', 'o', 'n', 't'))).first())
        assertEquals("a-b", dec.decode(visited('a', 'b'), strokeThrough(listOf('a', 'b'))).first())
    }

    @Test
    fun `stripGlideMarks leaves a plain word as the same instance`() {
        val w = "hello"
        assertTrue(w === GlideDecoder.stripGlideMarks(w))
        assertEquals("dont", GlideDecoder.stripGlideMarks("don't"))
    }
}
