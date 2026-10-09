package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ITEM 11, THIRD ATTEMPT — the clipboard coverflow in the state the user is
 * actually testing: an EMPTY clipboard, i.e. [ClipFlowMath.SAMPLES].
 *
 * Rounds 3 and 4 both fixed real bugs in `centerIndex`'s arithmetic and both
 * were covered by [ToolsTabClipTest] — which constructs the view with SIX
 * REAL CLIPS and asserts only on `centerIndexForTest()`, a state variable.
 * Neither round noticed that `drawCoverflow` threw `centerIndex` away
 * entirely in the samples branch (`val idx = if (isSamples) start else ...`),
 * so on an empty clipboard — the first-run state for 100% of users — touch
 * was delivered, `centerIndex` moved, `invalidate()` fired, and `onDraw` then
 * re-rendered the identical frame. This suite therefore asserts on
 * **rendered geometry and on real pixels**, not on state, and drives the
 * gesture through the genuine `NativeToolsPanel -> ClipTabView`
 * `ViewGroup.dispatchTouchEvent` path (which is also what proves nothing in
 * the panel tree intercepts the drag).
 *
 * `@GraphicsMode(NATIVE)` so text layout and the bitmaps are real — same
 * mechanism [ToolsTabClipRenderTest] already uses.
 *
 * CANNOT BE COVERED HERE: real digitizer sampling, IME window insets and
 * frame pacing. The settle animation ([ClipTabView.startSettle]) runs
 * synchronously in these tests because the View has no window, so its
 * *timing* (not its endpoint) is an on-device check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabClipSamplesDragTest {

    /** Empty clipboard -> the SAMPLES branch, the failing state. */
    private class EmptyClipHost : ToolsHost {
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
        override fun clipHistory(): String = "[]"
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

    private lateinit var panel: NativeToolsPanel
    private lateinit var clip: ClipTabView
    private var kbw = 0
    private var kbh = 0

    /** SAMPLES is 5 items, so the flat render list is 15 and a fresh render
     *  starts centred on flat index 5 (the middle copy's first slot). */
    private val setLen get() = ClipFlowMath.SAMPLES.size

    @Before
    fun setUp() {
        ToolsTabClip.register()
        val g = PortraitLayout.compute(PortraitGeometryInput())
        kbw = g.kbw
        kbh = g.kbh
        panel = NativeToolsPanel(RuntimeEnvironment.getApplication(), EmptyClipHost())
        panel.setGeometry(kbw = kbw, kbh = kbh, scale = 1f) // scale 1 => du == px
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(ToolsTabClip.ID)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(kbw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(kbh, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, kbw, kbh)
        clip = panel.getChildAt(0) as ClipTabView
        assertTrue("the tab view must have a real width to lay the flow out", clip.width > 0)
    }

    // ── gesture helpers — everything is dispatched into the PANEL, never
    //    straight into the tab view, so the whole ViewGroup dispatch path is
    //    exercised (no ancestor may intercept the drag). ─────────────────────

    private var clock = 0L
    private var downTime = 0L
    private var lastX = 0f
    private val gestureY get() = (clip.top + clip.height / 2).toFloat()

    private fun send(action: Int, x: Float) {
        val ev = MotionEvent.obtain(downTime, clock, action, x, gestureY, 0)
        panel.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun touchDown(x: Float) {
        downTime = clock
        lastX = x
        send(MotionEvent.ACTION_DOWN, x)
    }

    /** Moves [deltaDu] further (negative = finger travels LEFT = browse
     *  forward), in steps comfortably larger than the tap slop. */
    private fun touchMove(deltaDu: Float, steps: Int = 8) {
        for (i in 1..steps) {
            clock += 8
            send(MotionEvent.ACTION_MOVE, lastX + deltaDu * i / steps)
        }
        lastX += deltaDu
    }

    private fun touchUp() {
        clock += 8
        send(MotionEvent.ACTION_UP, lastX)
    }

    private fun drag(deltaDu: Float, steps: Int = 8) {
        touchDown(900f)
        touchMove(deltaDu, steps)
        touchUp()
    }

    /** The coverflow's OWN pixels — what [ClipTabView.onDraw] actually
     *  paints, so "the render moved" is asserted against bitmaps rather than
     *  against a state variable. */
    private fun snapshot(): IntArray {
        val w = clip.width
        val h = clip.height
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        clip.draw(Canvas(bmp))
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return px
    }

    // ── THE REGRESSION: the samples coverflow used to be a static picture ──

    @Test
    fun `dragging the empty-state coverflow actually changes the pixels`() {
        val before = snapshot()
        drag(-ClipFlowMath.PITCH)
        val after = snapshot()
        // Pre-fix this failed: drawCoverflow pinned the samples flow to
        // ClipFlowMath.startIndex(5) and never read centerIndex, so the two
        // renders were byte-identical no matter how far the finger travelled.
        assertFalse(
            "the samples coverflow must actually re-render after a one-pitch drag",
            before.contentEquals(after),
        )
    }

    @Test
    fun `the drawn centre card follows the finger one-to-one, with no half-pitch dead zone`() {
        val flowW = clip.width.toFloat()
        assertEquals(flowW / 2f, clip.centeredCardCenterXForTest(), 0.5f)

        // A sub-pitch drag: pre-fix NOTHING moved until |dragAccum| passed
        // PITCH/2 = 222.5 du (165 px on the user's device) and then the flow
        // teleported a whole card. The browser's .cpclip-flow is a real
        // scroller, so it tracks the finger from the first millimetre.
        val partial = 0.4f * ClipFlowMath.PITCH
        touchDown(900f)
        touchMove(-partial)
        assertEquals(partial, clip.flowOffsetForTest(), 0.5f)
        assertEquals(flowW / 2f - partial, clip.centeredCardCenterXForTest(), 0.5f)
        assertEquals("a sub-pitch drag must not have snapped yet", setLen, clip.centerIndexForTest())

        // ...and it is on screen, not just in a variable.
        val midDrag = snapshot()
        touchUp()
        val settled = snapshot()
        assertFalse(
            "a sub-pitch drag must be visible on screen, then settle back",
            midDrag.contentEquals(settled),
        )
    }

    @Test
    fun `releasing settles the flow exactly onto a slot`() {
        drag(-0.4f * ClipFlowMath.PITCH)
        // Under half a pitch -> snaps back to where it started, offset zeroed
        // (mirrors scroll-snap-type:x mandatory), not left hanging.
        assertEquals(setLen, clip.centerIndexForTest())
        assertEquals(0f, clip.flowOffsetForTest(), 0.01f)
        assertEquals(clip.width / 2f, clip.centeredCardCenterXForTest(), 0.5f)
    }

    @Test
    fun `dragging two pitches through the real panel hierarchy advances two cards`() {
        drag(-2f * ClipFlowMath.PITCH)
        assertEquals(setLen + 2, clip.centerIndexForTest())
        assertEquals(0f, clip.flowOffsetForTest(), 0.01f)
        assertEquals(clip.width / 2f, clip.centeredCardCenterXForTest(), 0.5f)
    }

    @Test
    fun `a long continuous drag keeps moving instead of dying at the end of the tripled list`() {
        // renderCount(5) is 15, so without the mid-drag wrap the flow runs out
        // of slots after ~9 pitches and indexOfFirst{isCenter} pins at 14.
        // wireLoopingCoverflow wraps on every scroll tick, so this must keep
        // browsing forever; 20 pitches is four full laps of the 5-card set.
        touchDown(1400f)
        var lastCentred = clip.centerIndexForTest()
        var moves = 0
        repeat(20) {
            touchMove(-ClipFlowMath.PITCH, steps = 4)
            if (clip.centerIndexForTest() != lastCentred) moves++
            lastCentred = clip.centerIndexForTest()
            // Never allowed to leave the flat list, and never allowed to pin
            // to its last slot.
            assertTrue(lastCentred in 0 until ClipFlowMath.renderCount(setLen))
        }
        touchUp()
        assertEquals("every one of the 20 one-pitch steps must move the flow", 20, moves)
        // Rest position: always re-based into the middle copy.
        assertTrue(clip.centerIndexForTest() in setLen until 2 * setLen)
    }

    @Test
    fun `off-screen cards are culled instead of laid out every frame`() {
        // The flat list is 3 copies (15 cards for SAMPLES, 60 for a full
        // 20-clip history) and every drawn card builds a StaticLayout; only
        // the handful that intersect the flow rect may be paid for.
        val drawn = clip.drawnCardCountForTest()
        assertTrue("something must be drawn", drawn >= 3)
        assertTrue(
            "expected far fewer than the ${ClipFlowMath.renderCount(setLen)} flat cards, got $drawn",
            drawn < ClipFlowMath.renderCount(setLen),
        )
    }

    // ── SPACING: CSS line-height vs Android's line-spacing MULTIPLIER ──────

    @Test
    fun `line boxes match the CSS line-height, not Android's font-relative multiplier`() {
        // setLineSpacing(0f, mult) multiplies the FONT's own line height
        // (~1.172 em), so every one of these used to render 17.19% looser
        // than the browser. Measured on the user's own frames: sample-tip
        // baselines 43 px apart at scale 0.743 = 57.9 du, vs the CSS's 49.
        // .cpclip-stip  {font-size:35px; line-height:1.4 } (keyboard.html:1632)
        assertEquals(49, clip.lineHeightForTest(35f, 1.4f))
        // .cpclip-ctext {font-size:38px; line-height:1.5 } (keyboard.html:1604)
        assertEquals(57, clip.lineHeightForTest(38f, 1.5f))
        // .cpclip-empty {font-size:36px; line-height:1.42} (keyboard.html:1577)
        assertEquals(51, clip.lineHeightForTest(36f, 1.42f))
    }

    @Test
    fun `the old setLineSpacing(0, mult) port really was looser than the CSS`() {
        // Guards the fix against being quietly reverted to the shorter-looking
        // `setLineSpacing(0f, cssMult)` call: that multiplies the FONT's own
        // line height, not the font size, so it is ~17% too tall. Built here
        // rather than behind a production seam so no legacy code has to live
        // in ClipTabView just to be tested.
        fun legacy(fontSize: Float, mult: Float): Int {
            val tp = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.SANS_SERIF
                textSize = fontSize
            }
            val s = "one two three four five six seven eight nine ten eleven twelve"
            val l = android.text.StaticLayout.Builder.obtain(s, 0, s.length, tp, 200)
                .setLineSpacing(0f, mult)
                .build()
            return l.getLineTop(2) - l.getLineTop(1)
        }
        for ((size, mult, css) in listOf(
            Triple(35f, 1.4f, 49),
            Triple(38f, 1.5f, 57),
            Triple(36f, 1.42f, 51),
        )) {
            assertTrue(
                "legacy ${size}px x $mult should be looser than the CSS's $css du",
                legacy(size, mult) > css,
            )
            assertEquals(css, clip.lineHeightForTest(size, mult))
        }
    }

    @Test
    fun `the coverflow geometry the reference render pins is unchanged`() {
        // Guard-rail: the spacing fix above must not have moved any of the
        // card magnitudes measured off scripts/tools_panel_ref.mjs --tab clip
        // (and independently re-measured on the user's device frames).
        //
        // round-12/item4 updated PITCH itself (445 -> 503.05, see its own
        // doc in ClipFlowMath) on further confirmed feedback, to remove the
        // centre/neighbour overlap that formula produced — this guard-rail
        // now pins THAT value, so a future unrelated change (like the
        // line-height fix above) can't silently perturb it again either.
        // Per-distance width/height/opacity are untouched by PITCH's own
        // value (ClipFlowMathTest's own doc on why), so those stay pinned
        // to the same reference numbers as before.
        assertEquals(503.05f, ClipFlowMath.PITCH, 0.01f)
        val frames = ClipFlowMath.cardFramesAtRest(15, 1637f, 527f, 5)
        assertEquals(573f, frames[5].width, 0.5f)
        assertEquals(401f, frames[6].width, 1f)
        assertEquals(0.905f, frames[6].opacity, 0.001f)
        assertEquals(ClipFlowMath.PITCH, frames[6].centerX - frames[5].centerX, 0.5f)
    }
}
