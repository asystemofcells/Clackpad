package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * END-TO-END GLIDE ACCURACY, on the REAL production dictionary
 * (`assets/dict_full_en.txt`, 118,708 words in frequency order, loaded through
 * [NativeSuggest.words]) and the REAL on-screen QWERTY geometry
 * ([NativeKeyboardView]'s own laid-out key rects — not the synthetic
 * single-row a..z fixture [GlideDecoderTest] uses for its JS parity vectors).
 *
 * This is the test that would have caught the "Yu hg hui fh" bug: every other
 * piece of glide coverage either records `visited` without decoding
 * ([NativeKeyboardViewTest]'s RecordingListener) or decodes a 2-letter target
 * against a fixture grid, and neither notices that a real multi-letter word
 * has stopped surviving real geometry.
 *
 * Three families of stroke are exercised against the same 20-word table:
 *
 *  - CLEAN — straight segments through each key centre, densely sampled.
 *  - NOISY — the same route with the corners rounded off and a perpendicular
 *    wobble of a quarter of a key width, i.e. what a thumb actually draws.
 *  - SPARSE — the same route sampled 3 points per segment, standing in for a
 *    fast flick whose samples land far apart.
 *
 * The DECODER is driven directly here (not through [NativeTypingEngine]) so a
 * failure names the candidate list rather than an empty text field; the five
 * engine-level tests at the bottom keep the whole onGlide -> commit path
 * covered, and [NativeKeyboardViewGlideCaptureTest] covers the MotionEvent
 * capture side.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GlideRealWordDecodeTest {

    private class FakeHost : EngineHost {
        val field = StringBuilder()
        override fun textBeforeCursor(n: Int): String = field.toString().takeLast(n)
        override fun textAfterCursor(n: Int): String = ""
        override fun apply(ops: List<EditOp>) {
            for (op in ops) when (op) {
                is EditOp.Replace -> {
                    if (op.before > 0) field.setLength((field.length - op.before).coerceAtLeast(0))
                    field.append(op.text)
                }
                is EditOp.Commit -> field.append(op.text)
                is EditOp.DeleteAround -> field.setLength((field.length - op.before).coerceAtLeast(0))
                is EditOp.MoveCursor -> {}
            }
        }
        override fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) {}
        override fun setGlideAlternatives(g: NativeKeyboardView.GlideAlternatives?) {}
        override fun setWordState(prefix: String, tail: String) {}
        override fun setSuggestions(words: List<String>) {}
        override fun flash(msg: String) {}
        override fun feedback(type: String) {}
        override fun speak(text: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun background(block: () -> Unit) = block()
        override fun main(block: () -> Unit) = block()
    }

    /** Real key rects, laid out exactly like NativeKeyboardViewTest's own
     *  `layoutView` (1637px -> scale 1, screen-px == design units). */
    private class Board(
        val centers: Map<Char, GlidePoint>,
        val rects: Map<Char, RectF>,
        val keyWidth: Double,
    )

    private fun board(): Board {
        cachedBoard?.let { return it }
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val centers = LinkedHashMap<Char, GlidePoint>()
        val rects = LinkedHashMap<Char, RectF>()
        var keyWidth = 100.0
        for (c in 'a'..'z') {
            val r = view.letterKeyRectForTest(c) ?: continue
            centers[c] = GlidePoint(r.centerX().toDouble(), r.centerY().toDouble())
            rects[c] = RectF(r)
            keyWidth = r.width().toDouble()
        }
        val b = Board(centers, rects, keyWidth)
        cachedBoard = b
        return b
    }

    /** The bundled corpus, materialised once for the whole class — it is a
     *  megabyte of asset plus 118k Strings, and every test below wants the
     *  same list. */
    private fun dictionary(): List<String> =
        NativeSuggest.words(RuntimeEnvironment.getApplication())

    private fun decoderFor(b: Board, words: List<String>, hygiene: Boolean): GlideDecoder {
        val d = GlideDecoder(GlideKeyCenters { b.centers })
        d.keyWidth = b.keyWidth
        d.activeWords = words
        d.baseWords = words
        d.wordIndex = cachedIndex ?: GlideGeometry.buildEndFirstLastIndex(words).also { cachedIndex = it }
        // glide-candidate-hygiene is keyed off wordRank being supplied — see
        // GlideDecoder's own class doc. Passing null here reproduces the
        // pre-fix (and keyboard.html-exact) ranking, which is what the
        // BEFORE column of [`glide decode before and after, printed`] shows.
        if (hygiene) {
            d.wordRank = cachedRank ?: GlideGeometry.buildWordRank(words).also { cachedRank = it }
        }
        return d
    }

    // ── stroke synthesis ─────────────────────────────────────────────────

    /** The letters a real touch handler would record: the word's own letters
     *  with consecutive repeats collapsed (a finger crossing a key BOUNDARY is
     *  what gets recorded — see [NativeKeyboardView]'s own append rule). */
    private fun visitedFor(word: String): List<String> {
        val out = mutableListOf<String>()
        for (c in word) { val s = c.toString(); if (out.isEmpty() || out.last() != s) out.add(s) }
        return out
    }

    /** CLEAN — straight segments through each key centre, 12 samples each. */
    private fun cleanPath(b: Board, word: String): List<GlidePoint> = sampled(b, word, 12, 0.0)

    /** SPARSE — a fast flick: 3 samples per segment, so consecutive samples
     *  land most of a key apart. */
    private fun sparsePath(b: Board, word: String): List<GlidePoint> = sampled(b, word, 3, 0.0)

    /** NOISY — the same route with a perpendicular wobble of a quarter key
     *  width. Deterministic (a fixed sine, not a random generator) so a
     *  failure is reproducible. */
    private fun noisyPath(b: Board, word: String): List<GlidePoint> = sampled(b, word, 12, 0.25)

    private fun sampled(b: Board, word: String, per: Int, wobble: Double): List<GlidePoint> {
        val pts = ArrayList<GlidePoint>()
        val letters = word.map { b.centers.getValue(it) }
        var t = 0.0
        for (i in 0 until letters.size - 1) {
            val a = letters[i]
            val c = letters[i + 1]
            val dx = c.x - a.x
            val dy = c.y - a.y
            val len = Math.hypot(dx, dy)
            // unit normal, for the wobble
            val nx = if (len > 0) -dy / len else 0.0
            val ny = if (len > 0) dx / len else 0.0
            for (s in 0 until per) {
                val f = s.toDouble() / per
                val w = if (wobble == 0.0) 0.0 else Math.sin(t * 1.7) * wobble * b.keyWidth
                pts.add(GlidePoint(a.x + dx * f + nx * w, a.y + dy * f + ny * w))
                t += 1.0
            }
        }
        pts.add(letters.last())
        return pts
    }

    /**
     * What the PRE-FIX capture produced for the same finger route: a strict
     * rect hit-test ([NativeKeyboardView.keyAt]) whose result also drove
     * `pointerKeys`, so the first sample that landed in a 14-unit column gap
     * deleted the pointer's key entry and every later sample was skipped
     * outright. Reproduced here — against the SAME real key rects — purely so
     * the diagnostic below can print an honest BEFORE column.
     */
    private fun legacyCapture(b: Board, path: List<GlidePoint>): Pair<List<String>, List<GlidePoint>> {
        val visited = mutableListOf<String>()
        val kept = mutableListOf<GlidePoint>()
        fun rectHit(p: GlidePoint): Char? {
            for ((c, r) in b.rects) {
                if (p.x >= r.left && p.x <= r.right && p.y >= r.top && p.y <= r.bottom) return c
            }
            return null
        }
        var alive = false
        for ((i, p) in path.withIndex()) {
            val hit = rectHit(p)
            if (i == 0) {
                if (hit == null) return emptyList<String>() to emptyList()
                alive = true
                visited.add(hit.toString())
                kept.add(p)
                continue
            }
            if (!alive) break                      // pointerKeys entry gone -> `continue` forever
            kept.add(p)
            if (hit == null) { alive = false; continue }
            val s = hit.toString()
            if (visited.isEmpty() || visited.last() != s) visited.add(s)
        }
        return visited to kept
    }

    // ── the table ────────────────────────────────────────────────────────

    /** Twenty common English words, chosen for coverage of the shapes that
     *  actually break: short high-frequency words whose ideal path is a
     *  fraction of a longer candidate's ("the", "and", "you"), words with a
     *  consecutive double letter ("coffee", "screenshots", "hello"), words
     *  that double back across the board ("because", "question"), and long
     *  ones whose stroke crosses a dozen column gaps ("something",
     *  "tomorrow", "keyboard"). */
    private val words = listOf(
        "the", "and", "you", "have", "that",
        "this", "with", "hello", "please", "thanks",
        "people", "because", "something", "tomorrow", "water",
        "keyboard", "coffee", "screenshots", "morning", "question",
    )

    private fun topFor(d: GlideDecoder, word: String, path: List<GlidePoint>): List<String> =
        d.decode(visitedFor(word), path)

    private fun assertDecodes(kind: String, pathOf: (Board, String) -> List<GlidePoint>) {
        val b = board()
        val dict = dictionary()
        assertTrue("the bundled dictionary failed to load", dict.size > 100_000)
        val d = decoderFor(b, dict, hygiene = true)
        val misses = mutableListOf<String>()
        for (w in words) {
            val cands = topFor(d, w, pathOf(b, w))
            if (cands.firstOrNull() != w) misses.add("$w -> $cands")
        }
        assertTrue("[$kind] these words did not decode to themselves: $misses", misses.isEmpty())
    }

    @Test
    fun `every table word decodes to itself on a clean stroke`() =
        assertDecodes("clean") { b, w -> cleanPath(b, w) }

    @Test
    fun `every table word decodes to itself on a noisy wobbling stroke`() =
        assertDecodes("noisy") { b, w -> noisyPath(b, w) }

    @Test
    fun `every table word decodes to itself on a sparsely sampled fast stroke`() =
        assertDecodes("sparse") { b, w -> sparsePath(b, w) }

    /**
     * glide-candidate-hygiene — the junk the user was actually shown. Every
     * one of these is a real entry in `dict_full_en.txt` and every one of them
     * is a perfect shape match for the first inch of some ordinary stroke;
     * none of them may ever be a glide candidate.
     */
    @Test
    fun `two-letter corpus junk can never be a glide candidate`() {
        val b = board()
        val d = decoderFor(b, dictionary(), hygiene = true)
        val junk = listOf("yu", "hg", "fh", "yt", "tg", "hj", "gh", "dg", "ui", "hu")
        for (j in junk) {
            val cands = d.decode(visitedFor(j), cleanPath(b, j))
            assertTrue("\"$j\" must not decode to itself, got $cands", cands.none { it == j })
        }
        // ...and the 3-letter tail of the same problem.
        for (j in listOf("hui", "plz", "aol", "gmo")) {
            val cands = d.decode(visitedFor(j), cleanPath(b, j))
            assertTrue("\"$j\" must not decode to itself, got $cands", cands.none { it == j })
        }
    }

    /** The other half of the same gate: real two-letter words are still
     *  glideable. A hygiene rule that ate "me"/"hi"/"ok" would be a worse bug
     *  than the one it fixes. */
    @Test
    fun `real two-letter words survive the short-token gate`() {
        val b = board()
        val d = decoderFor(b, dictionary(), hygiene = true)
        for (w in listOf("me", "hi", "ok", "no", "go", "us", "it", "up")) {
            val cands = d.decode(visitedFor(w), cleanPath(b, w))
            assertEquals("\"$w\" must still decode to itself, got $cands", w, cands.firstOrNull())
        }
    }

    /**
     * DIAGNOSTIC, always green: prints the before/after decode for every table
     * word so a reviewer can see what changed without re-deriving it. Three
     * columns:
     *
     *  - CAPTURE-BEFORE — the pre-fix touch handler's own visited-key list and
     *    truncated path ([legacyCapture]) decoded by the pre-fix decoder. This
     *    is what the user's screen recording shows.
     *  - DECODE-BEFORE — the full stroke, decoded WITHOUT
     *    glide-candidate-hygiene (i.e. keyboard.html's exact ranking).
     *  - AFTER — the full stroke, decoded with hygiene on. What ships.
     */
    @Test
    fun `glide decode before and after, printed`() {
        val b = board()
        val dict = dictionary()
        val before = decoderFor(b, dict, hygiene = false)
        val after = decoderFor(b, dict, hygiene = true)
        val out = StringBuilder("\n=== glide decode: before / after ===\n")
        for (w in words + listOf("me", "show", "coffee")) {
            val path = cleanPath(b, w)
            val (lv, lp) = legacyCapture(b, path)
            val capture = if (lv.size >= 2 && lp.size >= 2) before.decode(lv, lp) else emptyList()
            out.append(
                String.format(
                    "%-12s capture-before=%-28s decode-before=%-28s after=%s%n",
                    w,
                    "${lv.joinToString("")}->${capture.firstOrNull() ?: "-"}",
                    before.decode(visitedFor(w), path).firstOrNull() ?: "-",
                    after.decode(visitedFor(w), path).take(4),
                ),
            )
        }
        println(out)
    }

    // ── engine-level regressions (the original five) ─────────────────────

    private fun glideAndCommit(word: String): String {
        val b = board()
        val host = FakeHost()
        val engine = NativeTypingEngine(RuntimeEnvironment.getApplication(), host)
        // the beam decoder is under test: wait for the lexicon a cold first glide would otherwise skip
        engine.awaitGlideLexiconForTest()
        engine.onGlide(visitedFor(word), cleanPath(b, word), b.centers, b.keyWidth)
        return host.field.toString()
    }

    /** The field starts empty, so [NativeTypingEngine.commitGlide]'s own
     *  sentence-start auto-cap rule (correctly) capitalises the first word
     *  and appends a trailing space — that's the real, correct commit
     *  shape, not a test artefact, so assert it exactly rather than
     *  trimming/lower-casing it away. */
    private fun expected(word: String) = word.replaceFirstChar { it.uppercase() } + " "

    @Test
    fun `gliding SHOW across real QWERTY geometry with the real dictionary commits show`() {
        val result = glideAndCommit("show")
        assertEquals(expected("show"), result)
    }

    @Test
    fun `gliding ME across real QWERTY geometry with the real dictionary commits me`() {
        val result = glideAndCommit("me")
        assertEquals(expected("me"), result)
    }

    @Test
    fun `gliding PLEASE across real QWERTY geometry with the real dictionary commits please`() {
        val result = glideAndCommit("please")
        assertEquals(expected("please"), result)
    }

    /** glide-double-letter-coverage — this is the actual bug a user hit
     *  (screen-recorded evidence): "screenshots" carries a consecutive
     *  double letter ("scre-e-nshots"), which [GlideDecoder]'s coverage gate
     *  used to be unable to match past (the glide's own visited-key sequence
     *  collapses consecutive same-key visits, so the word's SECOND "e" had
     *  nothing left to match), scoring "screenshots" a 5-of-11 in-order hit —
     *  well under MIN_COVERAGE — and losing to an unrelated shorter word
     *  ("sensors") on every real glide. */
    @Test
    fun `gliding SCREENSHOTS across real QWERTY geometry with the real dictionary commits screenshots`() {
        val result = glideAndCommit("screenshots")
        assertEquals(expected("screenshots"), result)
    }

    /** Same bug, different shape of repeat ("ff" then "ee" back to back) —
     *  a second, independent word to make sure the fix isn't overfit to
     *  "screenshots" specifically. */
    @Test
    fun `gliding COFFEE across real QWERTY geometry with the real dictionary commits coffee`() {
        val result = glideAndCommit("coffee")
        assertEquals(expected("coffee"), result)
    }

    private companion object {
        /** Laying the board out and building the 118k-word index/rank tables
         *  costs seconds; every test in this class wants the same ones. */
        var cachedBoard: Board? = null
        var cachedIndex: Map<String, List<String>>? = null
        var cachedRank: Map<String, Int>? = null
    }
}
