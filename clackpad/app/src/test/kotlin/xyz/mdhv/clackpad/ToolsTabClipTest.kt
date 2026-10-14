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
        val pasted = ArrayList<String>()
        val pins = ArrayList<Pair<String, Boolean>>()
        override fun commitText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun commitPastedText(text: String) { pasted += text }
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = clipsJson
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) { pins += id to pinned }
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

    private class FakeEnv(override val host: ToolsHost, override val navLayout: String = "hfixed") : ToolsTabEnv {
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
        view = buildView("hfixed")
    }

    private fun buildView(navLayout: String): ClipTabView {
        val context = RuntimeEnvironment.getApplication()
        val v = ClipTabView(context, host, FakeEnv(host, navLayout))
        v.measure(
            View.MeasureSpec.makeMeasureSpec(flowWidthPx.toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(flowHeightPx.toInt(), View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, flowWidthPx.toInt(), flowHeightPx.toInt())
        return v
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

    // ── the filter rail: a search box over a filter box, right above Back ──

    private fun tap(xDu: Float, yDu: Float) {
        val t0 = 0L
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, xDu, yDu, t0, t0))
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_UP, xDu, yDu, t0, t0 + 10))
    }

    @Test
    fun `the rail is a search box over a filter box, both exactly the Back pill's width and left edge`() {
        val left = ToolsNavLayout.BACK_MARGIN_LEFT
        val search = view.searchBoxRectForTest()!!
        assertEquals(left, search.left, 0.01f)
        assertEquals(ToolsNavLayout.BACK_W, search.width(), 0.01f)
        assertEquals(14f, search.top, 0.01f)
        assertEquals(110f, search.height(), 0.01f)
        val box = view.filterBoxRectForTest()!!
        assertEquals(left, box.left, 0.01f)
        assertEquals(ToolsNavLayout.BACK_W, box.width(), 0.01f)
        assertEquals(search.bottom + 7f, box.top, 0.01f)
    }

    @Test
    fun `with a bottom bar the filter box runs on to 12 du above the Back pill`() {
        // The view IS the body, so Back's top is BACK_MARGIN_TOP below it.
        val backTop = flowHeightPx + ToolsNavLayout.BACK_MARGIN_TOP
        assertEquals(backTop - 12f, view.filterBoxRectForTest()!!.bottom, 0.01f)
        assertEquals(8f, view.bottomBleedDu, 0.01f)
        assertEquals(8f, buildView("hscroll").bottomBleedDu, 0.01f)
    }

    @Test
    fun `the five filter tabs split the filter box into equal slots`() {
        val box = view.filterBoxRectForTest()!!
        val chips = view.chipRectsForTest()
        assertEquals(ClipFlowMath.CLIP_CATS.size, chips.size)
        assertEquals(box.top, chips.first().top, 0.01f)
        assertEquals(box.bottom, chips.last().bottom, 0.01f)
        for (rect in chips) {
            assertEquals(box.left, rect.left, 0.01f)
            assertEquals(box.width(), rect.width(), 0.01f)
            assertEquals(box.height() / chips.size, rect.height(), 0.01f)
        }
        for (i in 1 until chips.size) assertEquals(chips[i - 1].bottom, chips[i].top, 0.01f)
    }

    @Test
    fun `the coverflow centres in the space right of the rail`() {
        val flow = view.flowRectForTest()
        val railRight = ToolsNavLayout.BACK_MARGIN_LEFT + ToolsNavLayout.BACK_W
        assertEquals(railRight + ToolsNavLayout.BACK_MARGIN_RIGHT, flow.left, 0.01f)
        assertEquals(flowWidthPx, flow.right, 0.01f)
        assertEquals(flow.centerX(), view.centeredCardCenterXForTest(), 0.5f)
    }

    @Test
    fun `with the vscroll nav column the rail moves to the body's right edge, mirrored`() {
        val v = buildView("vscroll")
        val search = v.searchBoxRectForTest()!!
        val box = v.filterBoxRectForTest()!!
        val right = flowWidthPx - ToolsNavLayout.BACK_MARGIN_LEFT
        assertEquals(right, search.right, 0.01f)
        assertEquals(right, box.right, 0.01f)
        assertEquals(ToolsNavLayout.BACK_W, box.width(), 0.01f)
        // No Back below it: the box stops as far above the bottom as the
        // search box starts below the top, and paints nothing past the body.
        assertEquals(flowHeightPx - search.top, box.bottom, 0.01f)
        assertEquals(0f, v.bottomBleedDu, 0.01f)
        val flow = v.flowRectForTest()
        assertEquals(0f, flow.left, 0.01f)
        assertEquals(search.left - ToolsNavLayout.BACK_MARGIN_RIGHT, flow.right, 0.01f)
        for (chip in v.chipRectsForTest()) assertTrue(chip.left >= flow.right)
    }

    @Test
    fun `with the nav suppressed the rail stays left but ends above the body's own bottom`() {
        val v = buildView(NativeToolsPanel.NAV_NONE)
        assertEquals(ToolsNavLayout.BACK_MARGIN_LEFT, v.searchBoxRectForTest()!!.left, 0.01f)
        assertEquals(flowHeightPx - 14f, v.filterBoxRectForTest()!!.bottom, 0.01f)
        assertEquals(0f, v.bottomBleedDu, 0.01f)
    }

    @Test
    fun `a swipe up that starts on the rail never pastes the card tucked under it`() {
        // The outer card on the left runs on under the rail; a swipe up is
        // "paste this card" anywhere else.
        val chip = view.chipRectsForTest()[2]
        val x = chip.right - 10f
        val y = chip.centerY()
        val t0 = 0L
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        for (i in 1..5) view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x, y - 20f * i, t0, t0 + 8L * i))
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_UP, x, y - 100f, t0, t0 + 50))
        assertTrue(host.pasted.isEmpty())
        // ...while the same swipe on the card itself, just right of the rail, does.
        val x2 = view.flowRectForTest().left + 5f
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_DOWN, x2, y, t0, t0))
        for (i in 1..5) view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_MOVE, x2, y - 20f * i, t0, t0 + 8L * i))
        view.dispatchTouchEvent(motionEvent(MotionEvent.ACTION_UP, x2, y - 100f, t0, t0 + 50))
        assertEquals(1, host.pasted.size)
    }

    @Test
    fun `tapping the centred card pastes it`() {
        val cx = view.centeredCardCenterXForTest()
        tap(cx, view.flowRectForTest().centerY())
        assertEquals(listOf("clip number 1"), host.pasted)
    }

    @Test
    fun `tapping the centred card's pin pins it instead of pasting`() {
        // Regression: the pin hit-test used to look up the FIRST copy of the
        // clip in the 3-copy looping list, off-screen to the left, so a tap
        // on the visible card's pin pasted it instead.
        val flow = view.flowRectForTest()
        val cardW = ClipFlowMath.CARD_W
        val cardH = flow.height() * ClipFlowMath.CARD_HEIGHT_FRAC
        val s = cardW / 573f
        val pinX = view.centeredCardCenterXForTest() + cardW / 2f - (14f + 57.6f / 2f) * s
        val pinY = flow.centerY() - cardH / 2f + (14f + 57.6f / 2f) * s
        tap(pinX, pinY)
        assertTrue(host.pasted.isEmpty())
        assertEquals(listOf("c1" to true), host.pins)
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
