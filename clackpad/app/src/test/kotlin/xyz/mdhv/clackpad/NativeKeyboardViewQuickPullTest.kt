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
 * item4, gap 2/8 of the migration-completeness audit — end-to-end coverage
 * for [NativeKeyboardView]'s real `functionRowListener` wiring of the
 * quick-pull gesture on the four tokens the prior "clip"-only wiring left
 * with zero native spec (keyboard.html's QP_SPECS.emoji/sym/punct/hand,
 * ~11303-11312): holding one of clip/emoji/sym/punct/hand and pulling down
 * blooms [NativeQuickPullOverlay] and steps through that icon's own items as
 * the finger drags further, committing on lift or cancelling on slide-back-up.
 *
 * Unlike [NativeFunctionRowQuickPullTest] (a FakeListener exercising only
 * [NativeFunctionRow]'s own gesture recognizer in isolation), this drives
 * real [MotionEvent]s into the REAL, laid-out [NativeKeyboardView] — the
 * function row is a genuine child view positioned by
 * [NativeKeyboardView.onLayout], so a touch at the right on-screen
 * coordinate reaches it through ordinary ViewGroup dispatch
 * (`dispatchTouchEvent` → `super.dispatchTouchEvent`) exactly like a real
 * finger would — and asserts (1) the overlay actually becomes visible on a
 * qualifying drag and (2) the correct item commits through
 * [NativeKeyboardListener.onEditPasteClip]/[onOneHandChanged] on release,
 * using [QuickPullMath]'s OWN engagePx/stepPx formulas (never a hand-typed
 * constant) against the view's REAL keyboard height so the test can't drift
 * out of sync with a future geometry change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewQuickPullTest {

    private class RecordingListener : NativeKeyboardListener {
        val pastedForeign = mutableListOf<String>()
        val oneHandChanges = mutableListOf<Pair<Int, String>>()
        override fun onChar(ch: String) {}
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
        override fun onOneHandChanged(mult: Int, side: String) { oneHandChanges.add(mult to side) }
        override fun onEditPasteClip(text: String) { pastedForeign.add(text) }
        override fun onGlide(
            visited: List<String>,
            path: List<GlidePoint>,
            centers: Map<Char, GlidePoint>,
            keyWidth: Double,
            capsOn: Boolean,
        ) {}
    }

    /** Builds a real, laid-out [NativeKeyboardView] whose function row carries
     *  every quick-pull token (no "pad" slot — port_cursor=off — so the test
     *  doesn't need to reason about the trackpad's own square carve-out). */
    private fun buildView(): Triple<NativeKeyboardView, RecordingListener, NativeFunctionRow> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences =
            context.getSharedPreferences("clackpad_prefs_qp_kv_test", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("row_items", "clip,emoji,sym,punct,hand")
            .putString("port_cursor", "off")
            .apply()
        val view = NativeKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.applyPrefs(prefs)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        val rowField = NativeKeyboardView::class.java.getDeclaredField("functionRow")
        rowField.isAccessible = true
        val functionRow = rowField.get(view) as NativeFunctionRow
        return Triple(view, listener, functionRow)
    }

    /** Absolute, [NativeKeyboardView]-space centre of [token]'s tile —
     *  reflected straight out of the laid-out [NativeFunctionRow] (its own
     *  `tiles`/rect, plus its real `left`/`top` offset inside the parent),
     *  never re-derived by hand, so a placeZone change can't silently desync
     *  the test's touch coordinates from the real tile. */
    private fun tileCenter(row: NativeFunctionRow, token: String): FloatArray {
        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val tile = tiles.first { t ->
            val tokenField = t!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(t) == token
        }!!
        val rectField = tile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        val rect = rectField.get(tile) as RectF
        return floatArrayOf(row.left + rect.centerX(), row.top + rect.centerY())
    }

    private fun kbhPx(row: NativeFunctionRow): Float {
        val f = NativeFunctionRow::class.java.getDeclaredField("kbhPx")
        f.isAccessible = true
        return f.get(row) as Float
    }

    private fun overlayVisible(view: NativeKeyboardView): Boolean {
        val f = NativeKeyboardView::class.java.getDeclaredField("quickPullOverlay")
        f.isAccessible = true
        return (f.get(view) as View).visibility == View.VISIBLE
    }

    private fun down(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    private fun move(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    private fun up(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))

    @Test
    fun `pulling emoji down reveals the overlay and commits the pulled-to glyph`() {
        val (view, listener, row) = buildView()
        val (x, y) = tileCenter(row, "emoji")
        val h = kbhPx(row)
        val engagePx = QuickPullMath.engagePx(h)
        val stepPx = QuickPullMath.stepPx(h, wide = true)
        val t0 = 1_000L

        assertFalse("overlay must start hidden", overlayVisible(view))
        down(view, x, y, t0)
        move(view, x, y + engagePx + 10f, t0 + 16)
        assertTrue("overlay must appear once the pull engages", overlayVisible(view))

        move(view, x, y + engagePx + stepPx * 2.5f, t0 + 32)   // floor(2.5) -> index 2
        up(view, x, y + engagePx + stepPx * 2.5f, t0 + 300)

        assertFalse("overlay must close on lift", overlayVisible(view))
        val expected = EmojiCatalog.LITERAL_CATEGORIES.flatten()[2]
        assertEquals(listOf(expected), listener.pastedForeign)
    }

    @Test
    fun `pulling sym down commits the pulled-to symbol`() {
        val (view, listener, row) = buildView()
        val (x, y) = tileCenter(row, "sym")
        val h = kbhPx(row)
        val engagePx = QuickPullMath.engagePx(h)
        val stepPx = QuickPullMath.stepPx(h, wide = true)
        val t0 = 1_000L

        down(view, x, y, t0)
        // The FIRST move past engagePx always lands on index 0 (mirrors
        // keyboard.html's own `setIdx(items.length?0:-2)` on the engaging
        // move itself, keyboard.html:11284) — a SECOND move is what actually
        // recomputes the real stepIndex from the current dy.
        move(view, x, y + engagePx + 10f, t0 + 16)
        move(view, x, y + engagePx + stepPx * 1.5f, t0 + 32)   // floor(1.5) -> index 1
        up(view, x, y + engagePx + stepPx * 1.5f, t0 + 300)

        val expected = SymbolsData.CATEGORIES.flatMap { it.chars }[1]
        assertEquals(listOf(expected), listener.pastedForeign)
    }

    @Test
    fun `pulling punct down commits the pulled-to punctuation mark`() {
        val (view, listener, row) = buildView()
        val (x, y) = tileCenter(row, "punct")
        val h = kbhPx(row)
        val engagePx = QuickPullMath.engagePx(h)
        val stepPx = QuickPullMath.stepPx(h, wide = true)
        val t0 = 1_000L

        down(view, x, y, t0)
        // Also index 0 on the engaging move itself (see the "sym" test's own
        // comment) — coincides with floor(0.5) here either way.
        move(view, x, y + engagePx + stepPx * 0.5f, t0 + 16)
        up(view, x, y + engagePx + stepPx * 0.5f, t0 + 300)

        assertEquals(listOf(","), listener.pastedForeign)   // QP_PUNCT_ITEMS[0]
    }

    @Test
    fun `pulling hand down and releasing applies the pulled-to one-hand strength`() {
        val (view, listener, row) = buildView()
        val (x, y) = tileCenter(row, "hand")
        val h = kbhPx(row)
        val engagePx = QuickPullMath.engagePx(h)
        val stepPx = QuickPullMath.stepPx(h, wide = false)
        val t0 = 1_000L

        down(view, x, y, t0)
        // See the "sym" test's own comment: the engaging move always lands
        // on index 0, so a second move is needed to reach index 1.
        move(view, x, y + engagePx + 10f, t0 + 16)
        move(view, x, y + engagePx + stepPx * 1.5f, t0 + 32)   // floor(1.5) -> index 1 -> value 2
        up(view, x, y + engagePx + stepPx * 1.5f, t0 + 300)

        assertEquals(listOf(2 to "right"), listener.oneHandChanges)
        assertTrue("hand commits a mode change, never inserted text", listener.pastedForeign.isEmpty())
    }

    @Test
    fun `sliding a symbol pull back up cancels — nothing commits`() {
        val (view, listener, row) = buildView()
        val (x, y) = tileCenter(row, "sym")
        val h = kbhPx(row)
        val engagePx = QuickPullMath.engagePx(h)
        val t0 = 1_000L

        down(view, x, y, t0)
        move(view, x, y + engagePx + 20f, t0 + 16)
        assertTrue(overlayVisible(view))
        move(view, x, y + engagePx * 0.3f, t0 + 32)   // back near the icon -> cancel zone
        up(view, x, y + engagePx * 0.3f, t0 + 300)

        assertFalse(overlayVisible(view))
        assertTrue(listener.pastedForeign.isEmpty())
    }

    @Test
    fun `a plain tap on emoji still opens the tools panel token, no pull`() {
        val (view, listener, row) = buildView()
        val (x, y) = tileCenter(row, "emoji")
        val t0 = 1_000L
        var tapped: String? = null
        // onToken forwards "emoji" to the host (handleFunctionToken's `else`
        // branch) — swap in a listener that records it, same instance shape
        // as RecordingListener, for this one assertion.
        val tapListener = object : NativeKeyboardListener by listener {
            override fun onToken(token: String) { tapped = token }
        }
        view.listener = tapListener

        down(view, x, y, t0)
        up(view, x, y, t0 + 20)

        assertEquals("emoji", tapped)
        assertFalse(overlayVisible(view))
        assertTrue(listener.pastedForeign.isEmpty())
    }
}
