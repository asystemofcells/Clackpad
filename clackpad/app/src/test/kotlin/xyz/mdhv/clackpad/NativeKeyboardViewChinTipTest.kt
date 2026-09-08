package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * item16-g5 — end-to-end regression for the "Chin discovery tips" toggle
 * (SettingsActivity.kt's `chin_hints` pref, default on, ~:2138). Before this fix,
 * [NativeKeyboardView.onDraw] unconditionally called
 * `casePainter.drawBezelAndChin(..., chinIsTip = false, ...)` — the pref was never
 * read anywhere in this file, so the toggle had no effect on the real board at
 * all (only the legacy WebView's `buildConfigJson` ever consulted it). This test
 * drives the REAL `applyPrefs` → `onDraw` path (see [ChinTipTickerTest] for the
 * [ChinTipTicker]/[ChinTipMath] unit coverage in isolation) and reads back
 * [NativeKeyboardView.chinTipTextForTest] — the exact value the last real draw
 * fed into [CasePainter.drawBezelAndChin].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewChinTipTest {

    private fun view(chinHints: Boolean, chinMode: String = "off", reducedMotion: Boolean = false): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putBoolean("chin_on", true)
            .putBoolean("chin_hints", chinHints)
            .putString("chin_mode", chinMode)
            .putBoolean("reduced_motion", reducedMotion)
            .apply()
        val v = NativeKeyboardView(context)
        v.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        v.measure(widthSpec, heightSpec)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    /** Forces a real [NativeKeyboardView.onDraw] pass (private/protected — driven
     *  through the public [View.draw] the same way [BoardFxRenderTest] does). */
    private fun draw(v: NativeKeyboardView) {
        val bmp = Bitmap.createBitmap(v.measuredWidth.coerceAtLeast(1), v.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
    }

    @Test
    fun `chin_hints on rotates the tip text over simulated time`() {
        val v = view(chinHints = true)

        v.setNowMsForTest(0L); draw(v)
        assertNull("no tip yet at t=0", v.chinTipTextForTest)

        v.setNowMsForTest(17_000L); draw(v)
        assertEquals(ChinTipMath.TIPS[0], v.chinTipTextForTest)

        v.setNowMsForTest(21_500L); draw(v)
        assertNull("tip should have reverted to the plain label", v.chinTipTextForTest)

        v.setNowMsForTest(34_000L); draw(v)
        assertEquals(ChinTipMath.TIPS[1], v.chinTipTextForTest)
    }

    @Test
    fun `chin_hints off keeps the chin label fixed at every time checked`() {
        val v = view(chinHints = false)
        for (t in longArrayOf(0L, 17_000L, 21_499L, 34_000L, 100_000L)) {
            v.setNowMsForTest(t); draw(v)
            assertNull("chin_hints=false must never show a tip (t=$t)", v.chinTipTextForTest)
        }
    }

    @Test
    fun `a dot-matrix chin mode suppresses tips even with chin_hints on`() {
        // chinMode != "off" means ChinDotMatrix already owns the whole band —
        // CasePainter's own drawChinText doc: no tip-ticker string alongside it.
        val v = view(chinHints = true, chinMode = "clock")
        v.setNowMsForTest(17_000L); draw(v)
        assertNull(v.chinTipTextForTest)
    }

    @Test
    fun `reduced motion suppresses tips even with chin_hints on`() {
        // keyboard.html's motionReduced() guard at the top of startChinTips (:4667)
        // stops the whole rotation, not just the CSS pulse.
        val v = view(chinHints = true, reducedMotion = true)
        v.setNowMsForTest(17_000L); draw(v)
        assertNull(v.chinTipTextForTest)
    }
}
