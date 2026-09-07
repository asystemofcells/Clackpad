package xyz.mdhv.clackpad

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Behavioural (non-render) coverage for three [NativeEditOverlay] fixes:
 * edit-clip-strip-no-ellipsis, edit-clipstrip-swallows-vscroll, and
 * edit-delete-row-aria-arrows. [NativeEditOverlayRenderTest] covers
 * pixel/geometry parity (gated, `-Dskinparity=1`, since it rasterises real
 * PNGs); this class never calls [NativeEditOverlay.draw] and asserts on
 * plain values instead, so it runs UNGATED in a normal `testDebugUnitTest`
 * pass — but it still needs `@GraphicsMode(NATIVE)` (cheap here: no bitmaps
 * are ever created) because `android.text.TextUtils.ellipsize` needs real
 * text-layout measurement to do anything at all; Robolectric's LEGACY paint
 * shadow doesn't implement it and silently returns the input unshortened,
 * which would make the edit-clip-strip-no-ellipsis tests below pass FOR THE
 * WRONG REASON (measuring nothing, not measuring correctly).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeEditOverlayTest {

    private class FakeListener(var clips: List<ClipFlowMath.ClipItem> = emptyList()) : NativeEditOverlayListener {
        override fun onCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onHome(selecting: Boolean) {}
        override fun onEnd(selecting: Boolean) {}
        override fun onPageUp(selecting: Boolean) {}
        override fun onPageDown(selecting: Boolean) {}
        override fun onSelectAll() {}
        override fun onClipsRequested(): List<ClipFlowMath.ClipItem> = clips
        override fun onDone() {}
        override fun onFeedback(type: String) {}
    }

    private fun buildView(hPx: Int, listener: FakeListener): NativeEditOverlay {
        val view = NativeEditOverlay(RuntimeEnvironment.getApplication())
        view.listener = listener
        view.reset()
        val ws = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val hs = View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
        view.measure(ws, hs)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun motionEvent(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0)

    // ── edit-delete-row-aria-arrows ──────────────────────────────────────

    @Test
    fun `delete row spoken labels spell out direction instead of raw arrow glyphs`() {
        val view = buildView(1600, FakeListener())
        val aria = view.debugDeleteBtnsAria().toMap()
        assertEquals("delete word before cursor", aria["Word ←"])
        assertEquals("delete word after cursor", aria["Word →"])
        assertEquals("delete line", aria["Line"])
        // The visible labels themselves are unchanged (still carry the arrow).
        assertTrue(view.debugDeleteBtns().any { it.first == "Word ←" })
        assertTrue(view.debugDeleteBtns().any { it.first == "Word →" })
    }

    @Test
    fun `select row spoken labels are lowercase action phrases, not the capitalised visible text`() {
        val view = buildView(1600, FakeListener())
        val aria = view.debugSelectBtnsAria().toMap()
        assertEquals("select word", aria["Word"])
        assertEquals("select line", aria["Line"])
        assertEquals("select paragraph", aria["Paragraph"])
        assertEquals("select all", aria["All"])
    }

    // ── edit-clip-strip-no-ellipsis ───────────────────────────────────────

    @Test
    fun `a long clip label is bounded by the pill's own width, not drawn unclipped`() {
        // Regression for edit-clip-strip-no-ellipsis: this used to draw the
        // FULL label under a hard clipRect (mid-character truncation, no
        // ellipsis) with no width bound passed to anything at all. Pin that
        // the fix computes a genuinely bounded `avail` — narrower than the
        // text's own real measured width — before ever calling
        // TextUtils.ellipsize (whose own truncation math is Android's, not
        // this codebase's, to verify — see debugClipLabelAvailWidth's doc).
        val longText = "https://example.com/reset-password?token=" + "a".repeat(80)
        val listener = FakeListener(listOf(ClipFlowMath.ClipItem("1", longText, 0L, sensitive = false, pinned = false)))
        val view = buildView(1600, listener)

        val avail = view.debugClipLabelAvailWidth(0)
        val realWidth = view.debugMeasureText(longText)
        assertTrue("expected avail ($avail) to be narrower than the text's real width ($realWidth)",
            avail < realWidth)
    }

    @Test
    fun `a short clip label fits within its own pill's avail width`() {
        val listener = FakeListener(listOf(ClipFlowMath.ClipItem("1", "milk", 0L, sensitive = false, pinned = false)))
        val view = buildView(1600, listener)

        val avail = view.debugClipLabelAvailWidth(0)
        val realWidth = view.debugMeasureText("milk")
        assertTrue("a short label must fit without needing to shorten: avail=$avail width=$realWidth",
            avail >= realWidth)
        assertEquals("milk", view.debugEllipsizedClipLabel(0))
    }

    @Test
    fun `a masked clip pill is sized to fit its own styled mask text without truncation`() {
        // Regression: the pill's WIDTH used to be measured with the plain
        // (unstyled) paint, then drawn with letter-spacing + bold — a
        // narrower measurement than the eventual draw, which could clip the
        // mask dots. Sizing and drawing now share the SAME styled measure.
        val listener = FakeListener(listOf(ClipFlowMath.ClipItem("1", "secret", 0L, sensitive = true, pinned = false)))
        val view = buildView(1600, listener)

        assertEquals("••••••••••", view.debugEllipsizedClipLabel(0))
    }

    // ── edit-clipstrip-swallows-vscroll ──────────────────────────────────

    @Test
    fun `a vertical drag that starts on the empty clip strip scrolls the body`() {
        // SHORT height forces real vertical scroll room (maxScroll > 0);
        // NO clips means the strip is the "No clips yet." empty band with
        // nothing to horizontally drag or tap — exactly the reported case.
        val view = buildView(500, FakeListener(emptyList()))
        assertTrue("test setup needs real scroll room", view.debugMaxScroll() > 0f)
        assertEquals(0f, view.debugScrollY(), 0f)

        val strip = view.debugClipStripRect()
        val sheetTop = view.debugSheetTop()
        val x = strip.centerX()
        val startY = sheetTop + strip.centerY()
        val t0 = SystemClock.uptimeMillis()

        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, x, startY, t0, t0))
        // Past SCROLL_SLOP_DP (8dp) and predominantly vertical (dx == 0).
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x, startY - 60f, t0, t0 + 16))
        // A second MOVE actually advances scrollY once scrollDragging is armed.
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x, startY - 120f, t0, t0 + 32))

        assertTrue("expected the body to have scrolled, got scrollY=${view.debugScrollY()}",
            view.debugScrollY() > 0f)
    }

    @Test
    fun `a horizontal drag on a real clip pill still scrolls the strip, not the body`() {
        // Enough items that the strip's CONTENT width overflows its visible
        // width regardless of exactly how wide Robolectric's text shadow
        // measures any one label (each item is still floored at its own
        // 60dp minimum width — see layoutContent's `minItemW` — so 40 of
        // them is comfortably wider than the 1637px board no matter what).
        val clips = (0 until 40).map { i -> ClipFlowMath.ClipItem("c$i", "clip number $i", 0L, sensitive = false, pinned = false) }
        val view = buildView(1600, FakeListener(clips))
        val itemRects = view.debugClipItemRects()
        assertTrue("test setup needs enough clips to overflow the strip width", itemRects.isNotEmpty())

        val sheetTop = view.debugSheetTop()
        val (firstRect, _) = itemRects.first()
        val x = firstRect.left + firstRect.width() / 2f
        val startY = sheetTop + firstRect.centerY()
        val t0 = SystemClock.uptimeMillis()

        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, x, startY, t0, t0))
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x - 60f, startY, t0, t0 + 16))
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x - 120f, startY, t0, t0 + 32))

        assertEquals("a horizontal drag must not scroll the body", 0f, view.debugScrollY(), 0f)
        assertNotEquals("expected the strip itself to have scrolled horizontally", 0f, view.debugClipScrollX())
    }
}
