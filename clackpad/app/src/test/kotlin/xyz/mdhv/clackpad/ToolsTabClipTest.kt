package xyz.mdhv.clackpad

import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for the coverflow drag/scroll bug (item8): dragging
 * the clipboard coverflow used to run away from the finger and stick at an
 * edge because [ClipTabView.applyDragScroll] reassigned `centerIndex`
 * without compensating `dragAccumDu` for the pitch-shift baked into
 * [ClipFlowMath.scrollLeftForCenteredIndex]'s new base — every reassignment
 * mid-drag double-counted that shift. See [ClipTabView.applyDragScroll]'s
 * own doc for the fix.
 *
 * Drives the REAL [ClipTabView.onTouchEvent] through a multi-event
 * ACTION_DOWN/ACTION_MOVE.../ACTION_UP gesture (not a single synthetic call)
 * — exactly the scenario the pure [ClipFlowMathTest] cannot exercise, since
 * that suite only calls the pure math functions once at a time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabClipTest {

    private class FakeHost(private val clipsJson: String) : ToolsHost {
        override fun commitText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = clipsJson
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private class FakeEnv(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    /** Six clips: enough for `shouldLoop`'s 3-copy render list (setLen>1),
     *  starting centred on flat index [ClipFlowMath.startIndex] = setLen. */
    private fun sixClipsJson(): String {
        val sb = StringBuilder("[")
        for (i in 1..6) {
            if (i > 1) sb.append(',')
            sb.append("""{"id":"c$i","text":"clip number $i","at":${i * 1000},"sensitive":false,"pinned":false}""")
        }
        sb.append(']')
        return sb.toString()
    }

    private lateinit var host: FakeHost
    private lateinit var view: ClipTabView

    private val flowWidthPx = 1637f
    private val flowHeightPx = 900f

    @Before
    fun setUp() {
        host = FakeHost(sixClipsJson())
        val context = RuntimeEnvironment.getApplication()
        view = ClipTabView(context, host, FakeEnv(host))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(flowWidthPx.toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(flowHeightPx.toInt(), View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, flowWidthPx.toInt(), flowHeightPx.toInt())
    }

    private fun motionEvent(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0)

    /** Dispatches one continuous horizontal drag of [totalDeltaDu] design
     *  units (env.scale is 1 here, so du == px), sampled as many small
     *  per-event moves — mirrors real touch-sample granularity — and
     *  releases with ACTION_UP. */
    private fun drag(totalDeltaDu: Float, steps: Int = 60) {
        val t0 = 0L
        var time = t0
        val downX = 900f
        val downY = 200f
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, downX, downY, t0, time))
        var x = downX
        for (i in 1..steps) {
            time += 8
            x = downX + totalDeltaDu * i / steps
            view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x, downY, t0, time))
        }
        time += 8
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_UP, x, downY, t0, time))
    }

    @Test
    fun `coverflow starts centred on the middle copy`() {
        assertEquals(ClipFlowMath.startIndex(6), view.centerIndexForTest())
    }

    @Test
    fun `dragging left by exactly two pitches advances center index by exactly two`() {
        val start = view.centerIndexForTest()
        drag(totalDeltaDu = -2f * ClipFlowMath.PITCH)
        assertEquals(start + 2, view.centerIndexForTest())
    }

    @Test
    fun `dragging right by exactly two pitches retreats to the equivalent slot, re-based into the middle copy`() {
        // The flow starts on the FIRST slot of the middle copy (start ==
        // setLen, per ClipFlowMath.startIndex), so retreating at all leaves
        // the middle copy's safe zone [setLen, 2*setLen-1] immediately —
        // ClipTabView.snapAfterDrag()'s pre-existing wrappedScrollLeft call
        // (mirroring the JS's wireLoopingCoverflow) then re-bases the result
        // by exactly one copy (+setLen) so a static render always has
        // looping headroom on both sides. The raw retreat is still exactly
        // 2 slots — same underlying clip, since index and index+setLen are
        // the same real item (index % setLen) — just represented by a
        // different copy of the 3x-looped list.
        val start = view.centerIndexForTest()
        val setLen = 6
        drag(totalDeltaDu = 2f * ClipFlowMath.PITCH)
        val end = view.centerIndexForTest()
        assertEquals(start - 2 + setLen, end)
        assertEquals(0, (end - (start - 2)).mod(setLen))
    }

    @Test
    fun `a long multi-sample drag does not run away or stick at an edge`() {
        // Regression for the exact failure mode: before the fix, a drag of
        // roughly this size (about 2 pitches, sampled in many small steps
        // to mirror real touch-sample granularity) diverged by several
        // pitches and pinned centerIndex at 0 regardless of further
        // dragging. Finely sampled (300 steps) in BOTH directions to make
        // sure neither the plain accumulation nor the wrap re-basing above
        // is sensitive to step granularity.
        val start = view.centerIndexForTest()
        drag(totalDeltaDu = -2f * ClipFlowMath.PITCH, steps = 300)
        assertEquals(start + 2, view.centerIndexForTest())
    }

    @Test
    fun `a long multi-sample drag in the retreating direction also lands correctly, not stuck at 0`() {
        val start = view.centerIndexForTest()
        val setLen = 6
        drag(totalDeltaDu = 2f * ClipFlowMath.PITCH, steps = 300)
        val end = view.centerIndexForTest()
        assertEquals(start - 2 + setLen, end)
        assertEquals(0, (end - (start - 2)).mod(setLen))
    }

    @Test
    fun `repeated small drags in the same direction accumulate correctly`() {
        val start = view.centerIndexForTest()
        // Three separate one-pitch drags (three distinct gestures) should
        // land in the same place as one three-pitch drag.
        drag(totalDeltaDu = -1f * ClipFlowMath.PITCH)
        drag(totalDeltaDu = -1f * ClipFlowMath.PITCH)
        drag(totalDeltaDu = -1f * ClipFlowMath.PITCH)
        assertEquals(start + 3, view.centerIndexForTest())
    }

    // ── round-7/item3: chips are a vertical column, same width as Back ────

    private fun tap(xDu: Float, yDu: Float) {
        val t0 = 0L
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, xDu, yDu, t0, t0))
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_UP, xDu, yDu, t0, t0 + 10))
    }

    @Test
    fun `chip column is one left-pinned vertical stack, each chip exactly BACK_W wide, below the search button`() {
        // round-12/item2 reworked the rail's CONTENT (full-word pills +
        // a separate search bar -> compact tabs + a merged search button)
        // but, per the Figma mock's own alignment guides (its rail's left
        // AND right edges pin to the Back pill's own edges below it), kept
        // the rail's WIDTH at ToolsNavLayout.BACK_W — same rationale the
        // original round-7/item3 pill column used. A square-ish search
        // button (96 tall, RAIL_W wide — not square, see SEARCH_BTN_H's
        // own doc) sits above the chip stack, so the first chip's top is
        // no longer 0 — it's SEARCH_BTN_H + CHIPS_GAP.
        // CHIPS_GAP (10du, per the spec) is private to ClipTabView — derived
        // here from consecutive chip tops instead of hard-coding it twice.
        val chips = view.chipRectsForTest()
        assertEquals(ClipFlowMath.CLIP_CATS.size, chips.size)
        for (rect in chips) {
            assertEquals(ToolsNavLayout.BACK_MARGIN_LEFT, rect.left, 0.01f)
            assertEquals(ToolsNavLayout.BACK_W, rect.width(), 0.01f)
        }
        assertEquals(106f, chips.first().top, 0.01f) // 96 (search button) + 10 (gap)
        for (i in 1 until chips.size) {
            val gap = chips[i].top - chips[i - 1].bottom
            assertEquals(10f, gap, 0.01f)
        }
    }

    @Test
    fun `chip column never overlaps the coverflow rect`() {
        val chips = view.chipRectsForTest()
        val flow = view.flowRectForTest()
        for (rect in chips) {
            assertTrue("chip $rect must sit strictly left of the flow rect $flow", rect.right <= flow.left)
        }
    }

    @Test
    fun `tapping the third chip filters by that category`() {
        val chips = view.chipRectsForTest()
        val third = chips[2]
        tap(third.centerX(), third.centerY())
        assertEquals(ClipFlowMath.CLIP_CATS[2].first, view.categoryFilterForTest())
    }
}
