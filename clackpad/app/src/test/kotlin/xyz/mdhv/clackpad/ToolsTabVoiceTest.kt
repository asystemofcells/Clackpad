package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * Interaction/geometry coverage for [VoiceTabView] — R5 items 7/8 ("Tap to
 * talk / Hold to talk toggle... too tiny"). [ToolsTabVoiceRenderTest] covers
 * pixel/screenshot parity (gated, `-Dskinparity=1`); this drives real touch
 * events plus the [VoiceTabView.modeBtnHitRect]/[VoiceTabView.statusText]
 * seams, same pattern as [ToolsTabMacroTest].
 */
// qualifiers = "xxhdpi" (density 3.0) — Robolectric's density-less default
// (1.0) makes the ALREADY-bumped visual pill (74du tall) bigger than 48dp
// outright, so the hit-rect expansion this fix adds would have nothing to
// do and these tests would pass vacuously. A real phone's density (the R5
// investigation measured ~2.625 on its reference device) is what actually
// exposes the pre-fix bug, so tests assert against a realistic density.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "xxhdpi")
class ToolsTabVoiceTest {

    private class FakeHost : ToolsHost {
        val calls = mutableListOf<String>()
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun vibrate(type: String) { calls += "vibrate($type)" }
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
        override fun startVoice() { calls += "startVoice()" }
        override fun holdVoiceStart() { calls += "holdVoiceStart()" }
        override fun holdVoiceStop() { calls += "holdVoiceStop()" }
        override fun setVoiceHoldMode(on: Boolean) { calls += "setVoiceHoldMode($on)" }
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = ""
        override val proUnlocked: Boolean = true
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false, aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private class FakeEnv(override val host: ToolsHost, override val scale: Float) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    /** A view plus the [FakeHost]/scale it was built with, so tests never
     *  need reflection to recover either. */
    private class Fixture(val view: VoiceTabView, val host: FakeHost, val scale: Float) {
        /** [VoiceTabView.onTouchEvent] reads real view-local pixels; the
         *  view's own drawing/hit-test math is in design units (`du`), the
         *  same `px = du * scale` relationship [VoiceTabView.toDu] inverts. */
        fun tap(duX: Float, duY: Float) {
            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, duX * scale, duY * scale, 0)
            val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, duX * scale, duY * scale, 0)
            view.onTouchEvent(down)
            view.onTouchEvent(up)
            down.recycle()
            up.recycle()
        }
    }

    /** Builds a real [VoiceTabView] at the given design-unit scale and forces
     *  one [View.draw] so [VoiceTabView.modeBtnHitRect] has a cached rect to
     *  expand (populated only inside `drawModeBtn`, called from `onDraw`). */
    private fun newFixture(scale: Float): Fixture {
        val host = FakeHost()
        val env = FakeEnv(host, scale)
        val view = VoiceTabView(RuntimeEnvironment.getApplication(), host, env)
        val wPx = (1637 * scale).roundToInt().coerceAtLeast(1)
        val hPx = (2400 * scale).roundToInt().coerceAtLeast(1)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, wPx, hPx)
        view.draw(Canvas(Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)))
        return Fixture(view, host, scale)
    }

    private fun drawnRectOf(view: VoiceTabView): RectF = view.drawnModeBtnRectForTest()!!

    // ── geometry: R5 item 7's ">=48dp hit area" ──────────────────────────
    // (now covering a TWO-SEGMENT "Hold"/"Tap" control — see ToolsTabVoice.kt's
    // own doc on drawModeBtn/modeBtnHitRect for why the floor doubled on the
    // width axis: each segment, split at the seam, needs its own 48dp.)

    @Test
    fun `mode button hit rect is at least 48dp PER SEGMENT on two different panel scales`() {
        for (scale in floatArrayOf(1f, 0.66f)) {
            val fx = newFixture(scale)
            val rect = fx.view.modeBtnHitRect()
            assertNotNull("the combined hit rect must be populated after one onDraw()", rect)
            val density = fx.view.resources.displayMetrics.density
            val wDp = rect!!.width() * scale / density
            val hDp = rect.height() * scale / density
            assertTrue("combined hit rect width ${wDp}dp must be >=96dp (2x48dp, one per segment) at scale=$scale",
                wDp >= 96f - 0.1f)
            assertTrue("hit rect height ${hDp}dp must be >=48dp at scale=$scale", hDp >= 48f - 0.05f)
        }
    }

    @Test
    fun `hit rect strictly expands the drawn pill's old too-tiny rect`() {
        val fx = newFixture(1f)
        val drawn = drawnRectOf(fx.view)
        val hit = fx.view.modeBtnHitRect()!!
        // The old bug: onTouchEvent hit-tested the drawn rect directly, whose
        // height is far under the 48dp-equivalent minimum — confirm the fix's
        // rect is now strictly bigger, not just equal.
        assertTrue(hit.height() > drawn.height())
        assertTrue(hit.width() >= drawn.width())
    }

    // ── behavior: a tap that misses the OLD rect but lands in the NEW one ──

    @Test
    fun `tapping just outside the old tiny rect but inside the expanded hit area still picks the Hold segment`() {
        val fx = newFixture(1f)
        val drawn = drawnRectOf(fx.view)
        val hit = fx.view.modeBtnHitRect()!!
        assertTrue("fixture must actually have room to expand upward", hit.top < drawn.top)

        // Just above the drawn pill's LEFT half ("Hold"): inside the new
        // padding, outside the old (pre-fix) rect entirely.
        val duX = drawn.left + drawn.width() * 0.25f
        val duY = (drawn.top + hit.top) / 2f
        fx.tap(duX, duY)

        assertTrue("tap in the expanded-but-not-drawn region must still pick the segment it's over",
            fx.host.calls.contains("setVoiceHoldMode(true)"))
    }

    @Test
    fun `tapping outside the expanded hit rect entirely does not change hold mode`() {
        val fx = newFixture(1f)
        val hit = fx.view.modeBtnHitRect()!!
        // Well below the pill (inside the ring/mic cluster's territory instead).
        fx.tap(hit.centerX(), hit.bottom + 200f)
        assertTrue(fx.host.calls.none { it.startsWith("setVoiceHoldMode") })
    }

    // ── behavior: segmented control, not a toggle ────────────────────────

    @Test
    fun `tapping the Hold segment sets hold mode regardless of which side was previously active`() {
        val fx = newFixture(1f)
        val drawn = drawnRectOf(fx.view)
        fx.tap(drawn.left + drawn.width() * 0.25f, drawn.centerY()) // left half = "Hold"
        assertEquals(listOf("setVoiceHoldMode(true)", "vibrate(key)"), fx.host.calls)
    }

    @Test
    fun `tapping the Tap segment while already in hold mode switches back, tapping it again is a no-op`() {
        val fx = newFixture(1f)
        val drawn = drawnRectOf(fx.view)
        fx.tap(drawn.left + drawn.width() * 0.25f, drawn.centerY()) // -> hold mode
        fx.host.calls.clear()

        fx.tap(drawn.right - drawn.width() * 0.25f, drawn.centerY()) // right half = "Tap"
        assertEquals(listOf("setVoiceHoldMode(false)", "vibrate(key)"), fx.host.calls)

        fx.host.calls.clear()
        fx.tap(drawn.right - drawn.width() * 0.25f, drawn.centerY()) // same segment again
        assertTrue("re-tapping the already-active segment must be a no-op, same as re-tapping an already-selected chip",
            fx.host.calls.isEmpty())
    }

    // ── state → status text mapping ─────────────────────────────────────

    @Test
    fun `status text tracks voice state, hold mode, and private mode`() {
        val fx = newFixture(1f)
        assertEquals("Tap the mic to speak", fx.view.statusText())

        fx.view.onVoiceState("on")
        assertEquals("Listening, tap to stop", fx.view.statusText())

        fx.view.onVoiceState("error")
        assertEquals("Enable the mic in Clackpad Config under Voice", fx.view.statusText())

        fx.view.onVoiceState("off")
        val drawn = drawnRectOf(fx.view)
        fx.tap(drawn.left + drawn.width() * 0.25f, drawn.centerY()) // taps "Hold"
        assertEquals("Hold the mic to speak", fx.view.statusText())

        fx.view.onVoiceState("on")
        assertEquals("Listening — release to stop", fx.view.statusText())
    }

    // ── the live transcript: the newest words are the ones shown ──────────

    private val longPartial = "please remind me to call the dentist tomorrow morning and then pick up the dry cleaning before lunch"

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real font metrics: the legacy shadow paint measures every string as a speck
    fun `a transcript longer than two lines drops its OLDEST words, never the ones being said now`() {
        val fx = newFixture(1f)
        fx.view.onVoiceState("on")
        fx.view.onVoicePartial(longPartial)
        val w = fx.view.partialAvailWidthForTest()
        val layout = fx.view.partialLayoutFor(w)
        val shown = fx.view.partialShownForTest()
        assertTrue("at most 2 lines, got ${layout.lineCount}: $shown", layout.lineCount <= 2)
        assertTrue("it starts with an ellipsis that says the start is cut: $shown", shown.startsWith("\u2026"))
        assertTrue("the end of what is being said is on screen: $shown", shown.endsWith("pick up the dry cleaning before lunch") || shown.endsWith("before lunch"))
        assertTrue("and no ellipsis ends it: $shown", !shown.endsWith("\u2026"))
        // every word shown is, in order, the tail of the utterance
        assertTrue(longPartial.endsWith(shown.removePrefix("\u2026").trim()))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a transcript that fits is shown whole, and each new word moves the tail on`() {
        val fx = newFixture(1f)
        fx.view.onVoiceState("on")
        fx.view.onVoicePartial("call me back")
        assertEquals("call me back", fx.view.partialShownForTest())
        var last = ""
        for (n in 8..longPartial.split(' ').size) {
            val said = longPartial.split(' ').take(n).joinToString(" ")
            fx.view.onVoicePartial(said)
            val shown = fx.view.partialShownForTest()
            assertTrue("after \"${said.takeLast(12)}\" the screen shows: $shown", shown.endsWith(said.takeLast(6)))
            last = shown
        }
        assertTrue(last.isNotEmpty())
    }
}
