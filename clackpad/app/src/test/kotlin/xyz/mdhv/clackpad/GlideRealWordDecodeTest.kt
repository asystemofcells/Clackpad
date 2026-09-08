package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * DIAGNOSTIC (not yet a pinned regression test): does a realistic glide
 * gesture, fed the REAL production dictionary (NativeTypingEngine lazily
 * loads it via NativeSuggest.words(ctx) on first onGlide call) and REAL
 * on-screen QWERTY key geometry (NativeKeyboardView's actual layout, not a
 * synthetic single-row a..z fixture), actually decode to the intended word?
 *
 * Existing glide coverage (NativeKeyboardViewTest, NativeTypingEngineTest)
 * either records `visited` without decoding (RecordingListener.onGlide) or
 * decodes against a synthetic single-row fixture with a 2-letter target
 * ("ok") — neither proves a real multi-letter word survives real QWERTY
 * geometry end to end. This fills that gap.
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
    private fun realCentersAndKeyWidth(): Pair<Map<Char, GlidePoint>, Double> {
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
        var keyWidth = 100.0
        for (c in 'a'..'z') {
            val r = view.letterKeyRectForTest(c) ?: continue
            centers[c] = GlidePoint(r.centerX().toDouble(), r.centerY().toDouble())
            keyWidth = r.width().toDouble()
        }
        return centers to keyWidth
    }

    /** A straight-line path through each letter's centre in turn, sampled
     *  densely (12 points per segment) — a real finger's ACTION_MOVE stream
     *  is far denser than the single point per key this test's siblings use,
     *  and GlideDecoder's shape cost is sensitive to that resampling. */
    private fun pathThrough(centers: Map<Char, GlidePoint>, word: String): List<GlidePoint> {
        val pts = ArrayList<GlidePoint>()
        val letters = word.map { centers.getValue(it) }
        for (i in 0 until letters.size - 1) {
            val a = letters[i]; val b = letters[i + 1]
            for (s in 0 until 12) {
                val f = s / 12.0
                pts.add(GlidePoint(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f))
            }
        }
        pts.add(letters.last())
        return pts
    }

    private fun glideAndCommit(word: String): String {
        val (centers, keyWidth) = realCentersAndKeyWidth()
        val host = FakeHost()
        val engine = NativeTypingEngine(RuntimeEnvironment.getApplication(), host)
        val visited = word.map { it.toString() }.distinct().let { list ->
            // collapse consecutive duplicate letters like the real touch
            // handler's "only append when different from the last" rule
            val out = mutableListOf<String>()
            for (l in word.map { it.toString() }) if (out.isEmpty() || out.last() != l) out.add(l)
            out
        }
        engine.onGlide(visited, pathThrough(centers, word), centers, keyWidth)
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
        assertTrue("expected \"${expected("show")}\" to be committed, field was \"$result\"", result == expected("show"))
    }

    @Test
    fun `gliding ME across real QWERTY geometry with the real dictionary commits me`() {
        val result = glideAndCommit("me")
        assertTrue("expected \"${expected("me")}\" to be committed, field was \"$result\"", result == expected("me"))
    }

    @Test
    fun `gliding PLEASE across real QWERTY geometry with the real dictionary commits please`() {
        val result = glideAndCommit("please")
        assertTrue("expected \"${expected("please")}\" to be committed, field was \"$result\"", result == expected("please"))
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
        assertTrue(
            "expected \"${expected("screenshots")}\" to be committed, field was \"$result\"",
            result == expected("screenshots"),
        )
    }

    /** Same bug, different shape of repeat ("ff" then "ee" back to back) —
     *  a second, independent word to make sure the fix isn't overfit to
     *  "screenshots" specifically. */
    @Test
    fun `gliding COFFEE across real QWERTY geometry with the real dictionary commits coffee`() {
        val result = glideAndCommit("coffee")
        assertTrue(
            "expected \"${expected("coffee")}\" to be committed, field was \"$result\"",
            result == expected("coffee"),
        )
    }
}
