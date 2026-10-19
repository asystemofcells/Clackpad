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
 * Round 20 / item C, the touch half: the hit-rects moved WITH the drawn rects. Real [MotionEvent]
 * taps on the centre of every console control at the user's phone density (2688 px) still reach it
 * (click pads, mode toggle halves, the three chips, a quick-access button, a candidate, the pad's own
 * view), and a tap on a fret or in the clear band between a fret and a control reaches nothing — before
 * the fix the chips and the bottom row extended under the frets, so a tap "on the silver" pressed a
 * button.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandportFretClearanceTouchTest {

    private class Rec : NativeKeyboardListener {
        val tokens = mutableListOf<String>()
        val clicks = mutableListOf<Boolean>()
        val picked = mutableListOf<String>()
        val chars = mutableListOf<String>()
        val moves = mutableListOf<Pair<Int, Int>>()
        override fun onWordFinalised(word: String, breaker: String) {}
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { picked.add(word) }
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) { moves.add(dx to dy) }
        override fun onCursorClick(secondary: Boolean) { clicks.add(secondary) }
        override fun onCursorClickShortcut(secondary: Boolean) {}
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
        override fun onToken(token: String) { tokens.add(token) }
        override fun onTokenLongPress(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onSpaceKey(prefix: String, tail: String): Boolean = false
        override fun onPlainSpaceCommitted(tail: String) {}
        override fun onEnterKey(): Boolean = false
        override fun onCalcTrigger(): Boolean = false
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {}
    }

    private var clock = 7_000_000L

    private fun build(layout: String, cursor: String = "pad", extra: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeLandscapeKeyboardView, Rec> {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctx = RuntimeEnvironment.getApplication()
        val p = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().putString("land_layout", layout).putString("port_cursor", cursor).putInt("longpress_ms", 400).also(extra).commit()
        val view = NativeLandscapeKeyboardView(ctx)
        view.applyPrefs(p)
        val rec = Rec()
        view.listener = rec
        view.shiftClockForTest = { clock }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(ctx.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        view.onFieldStart("see you")
        view.setSuggestions(listOf("the", "and", "you", "that"))
        return view to rec
    }

    private fun tap(view: View, x: Float, y: Float) {
        clock += 500
        val t = clock
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        clock += 30
        view.dispatchTouchEvent(MotionEvent.obtain(t, clock, MotionEvent.ACTION_UP, x, y, 0))
    }

    /** px rect of a design-unit rect. */
    private fun px(view: NativeLandscapeKeyboardView, r: LRect): RectF {
        val s = view.scaleForTest()
        return RectF(r.x * s, r.y * s, r.right * s, r.bottom * s)
    }

    @Test
    fun `a tap on the centre of every console control still reaches it`() {
        val (v0, _) = build("console")
        val g = v0.geometryForTest()
        // the click pads: left = primary, right = secondary
        run {
            val (v, rec) = build("console")
            tap(v, v.clickLeftRectPxForTest().centerX(), v.clickLeftRectPxForTest().centerY())
            tap(v, v.clickRightRectPxForTest().centerX(), v.clickRightRectPxForTest().centerY())
            assertEquals(listOf(false, true), rec.clicks)
        }
        // the mode toggle: its left half steps back, its right half forward
        run {
            val (v, rec) = build("console")
            val r = v.modeTogRectPxForTest()
            tap(v, r.left + r.width() * 0.25f, r.centerY())
            tap(v, r.left + r.width() * 0.75f, r.centerY())
            assertEquals(listOf("landport_mode_prev", "landport_mode_next"), rec.tokens)
        }
        // the three chips
        run {
            val (v, _) = build("console")
            assertFalse(v.shiftOnForTest)
            tap(v, v.shiftRectPxForTest().centerX(), v.shiftRectPxForTest().centerY())
            assertTrue("shift armed", v.shiftOnForTest)
        }
        run {
            val (v, _) = build("console")
            tap(v, v.ctrlRectPxForTest().centerX(), v.ctrlRectPxForTest().centerY())
            assertTrue("ctrl armed", v.ctrlOnForTest)
        }
        run {
            val (v, _) = build("console")
            tap(v, v.altRectPxForTest().centerX(), v.altRectPxForTest().centerY())
            assertTrue("alt armed", v.altOnForTest)
        }
        // a quick-access button and a candidate
        run {
            val (v, rec) = build("console")
            val t = v.quickTileRectPxForTest("emoji")!!
            tap(v, t.centerX(), t.centerY())
            assertEquals(listOf("emoji"), rec.tokens)
        }
        run {
            val (v, rec) = build("console")
            val c = v.suggestionCenterPxForTest(1)!!
            tap(v, c.x, c.y)
            assertEquals(listOf("and"), rec.picked)
        }
        // the trackpad's own view sits exactly on its rect, which is inside the frame frets
        run {
            val (v, _) = build("console")
            val pad = (0 until v.childCount).map { v.getChildAt(it) }.filterIsInstance<NativeTrackpad>().single()
            val want = px(v, g.trackpad!!.rest)
            assertEquals(Math.round(want.left), pad.left)
            assertEquals(Math.round(want.top), pad.top)
            val top = px(v, g.fretRects[g.fretRects.size - 4])
            val bottom = px(v, g.fretRects[g.fretRects.size - 3])
            assertTrue("pad top ${pad.top} clear of the top fret (${top.bottom})", pad.top >= top.bottom + 3f)
            assertTrue("pad bottom ${pad.bottom} clear of the bottom fret (${bottom.top})", pad.bottom <= bottom.top - 3f)
        }
    }

    @Test
    fun `a tap on a fret or in the clear band beside one reaches no control`() {
        for ((layout, cursor) in listOf("console" to "pad", "console" to "off", "linear" to "pad")) {
            val (v, rec) = build(layout, cursor)
            val g = v.geometryForTest()
            val s = v.scaleForTest()
            val controls = buildList {
                add(g.shiftRect); add(g.ctrlRect); add(g.altRect); add(g.modeTogRect)
                add(g.clickLeftRect); add(g.clickRightRect); g.quickRowRect?.let { add(it) }; add(g.stripFullRect)
            }
            // above every control and below every control: the fret (console) / lip, bezel (linear) and the band
            // between it and the control
            val bars = if (layout == "console") listOf(g.fretRects[g.fretRects.size - 4], g.fretRects[g.fretRects.size - 3])
            else listOf(g.lipRects[0], g.bezelRects[0])
            for (c in controls) for (bar in bars) {
                val x = (c.x + c.w / 2f) * s
                val barMid = (bar.y + bar.h / 2f) * s
                val nearEdge = if (bar.y < c.y) c.y else c.bottom                  // the control edge facing this bar
                // only the controls that stand next to this bar (not the chips and the bottom fret, say)
                if (Math.abs(nearEdge - (if (bar.y < c.y) bar.bottom else bar.y)) > 30f) continue
                val gapMid = if (bar.y < c.y) ((bar.bottom + nearEdge) / 2f) * s else ((nearEdge + bar.y) / 2f) * s
                for ((what, y) in listOf("on the bar" to barMid, "in the clear band" to gapMid)) {
                    tap(v, x, y)
                    val msg = "$layout/$cursor: tap $what at ($x, $y) over $c"
                    assertTrue("$msg: tokens ${rec.tokens}", rec.tokens.isEmpty())
                    assertTrue("$msg: clicks ${rec.clicks}", rec.clicks.isEmpty())
                    assertTrue("$msg: picked ${rec.picked}", rec.picked.isEmpty())
                    assertTrue("$msg: chars ${rec.chars}", rec.chars.isEmpty())
                    assertFalse("$msg: shift", v.shiftOnForTest)
                    assertFalse("$msg: ctrl", v.ctrlOnForTest)
                    assertFalse("$msg: alt", v.altOnForTest)
                }
            }
        }
    }
}
