package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R10-10 (video-confirmed) — "pressing SPACE in the ?123 symbols layer flips
 * the board to the ALT/second symbols page (the shifted `& № € … ¬` set) and
 * it stays there for several seconds, as if it had become the new default."
 *
 * ROOT CAUSE — see [NativeKeyboardView.autoCapFromTail]'s own updated doc:
 * every word-breaking commit (SPACE included — [NativeKeyboardView.fireKey]'s
 * SPACE branch is a bare `commit(" ", breaksWord = true)`, no different from
 * any other breaking key) ran that method with no regard for
 * [NativeKeyboardView.symLayer]. [NativeKeyboardView.shiftState] is
 * double-booked: off the symbols layer it means "capitalise the next
 * LETTER"; ON it, [NativeKeyboardView.outputChar]/[NativeKeyboardView.
 * displayChar] read it as "show the SYM_VAR shifted page" instead (`@`→`&`,
 * `#`→`№`, `$`→`€`, `~`→`¬`, … — the exact glyphs the recording showed). A
 * space typed right after any sentence-ending symbol (the recording's own
 * flow: tap a symbol, then space) armed [SHIFT_ON] purely for its ordinary
 * letters-mode meaning, and — because nothing else touches [shiftState]
 * until the NEXT key's own [NativeKeyboardView] `commit()` spends the
 * one-shot shift — the alt page then visibly "stuck" until that next press,
 * exactly like the video shows.
 *
 * THE FIX: [NativeKeyboardView.autoCapFromTail] now no-ops outright while
 * [NativeKeyboardView.symLayer] is on (joining its existing SHIFT_LOCKED
 * guard) — symbols mode has no letter-casing concept for autocap to ever
 * legitimately drive, so the shared [shiftState] is left untouched by it
 * there. The deliberate "hold/tap shift to preview the alt symbols page"
 * gesture is untouched, and re-entering symbols mode still always lands on
 * the PRIMARY page: `"sym"`/`"punct"` in [NativeKeyboardView.
 * handleFunctionToken] already forces [SHIFT_OFF] on every ?123 toggle
 * (unless caps-locked) — the second test below pins that existing, correct
 * behaviour down too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewSymbolsSpaceTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val listener = RecordingListener()
        view.listener = listener
        return view to listener
    }

    /** A real ACTION_DOWN/ACTION_UP pair at [rect]'s centre — same convention
     *  as [NativeKeyboardViewSpacePullRoutingTest]'s own down/up helpers, so
     *  this drives the exact same [NativeKeyboardView.onTouchEvent] path a
     *  finger tap does, not a test-only shortcut into [NativeKeyboardView.commit]. */
    private fun tap(view: View, rect: RectF, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, rect.centerX(), rect.centerY(), 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t + 10, t + 10, MotionEvent.ACTION_UP, rect.centerX(), rect.centerY(), 0))
    }

    @Test
    fun `space in symbols mode after a sentence-ending symbol never arms the alt page`() {
        val (view, listener) = buildView()
        view.setSymLayerForTest(true)

        // SYM_ROWS' "!" is itself terminal punctuation
        // (WordPrefixRules.SENTENCE_END) — the recording's own flow: tap a
        // symbol, then space.
        val bang = view.letterKeyRectForTest('!')!!
        val space = view.spaceKeyRectForTest()!!
        var t = 1_000L

        tap(view, bang, t); t += 100

        repeat(5) { i ->
            tap(view, space, t); t += 100
            assertFalse(
                "space press #${i + 1} must never leave the alt/shifted symbols page armed",
                view.shiftArmedForTest,
            )
        }

        assertEquals(
            "each space press must still commit a literal space character",
            listOf("!", " ", " ", " ", " ", " "),
            listener.chars,
        )

        // The visible PAGE itself, not just the shift flag: "!"'s own primary
        // glyph must still be what a subsequent tap on it commits — never its
        // SYM_VAR shifted twin ("¡") — the actual on-screen symptom the video showed.
        tap(view, bang, t)
        assertEquals(listOf("!", " ", " ", " ", " ", " ", "!"), listener.chars)
    }

    @Test
    fun `re-entering symbols mode from letters always shows the primary page`() {
        val (view, _) = buildView()

        // Arm shift in LETTERS mode via the exact same autocap path a real
        // "type a sentence, then a space" flow would (a "." then a space
        // arms the next sentence's capital).
        view.commitForTest(".", breaksWord = true)
        view.commitForTest(" ", breaksWord = true)
        assertTrue("sanity: the letters-mode autocap path still arms shift", view.shiftArmedForTest)

        view.setSymLayerForTest(true)
        assertFalse(
            "?123 must always land on the PRIMARY symbols page, never a remembered alt page",
            view.shiftArmedForTest,
        )
    }
}
