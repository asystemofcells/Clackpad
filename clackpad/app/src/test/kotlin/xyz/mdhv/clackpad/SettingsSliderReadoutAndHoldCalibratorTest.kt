package xyz.mdhv.clackpad

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * R8-1/2 (round 8 feedback): the "Healthy at or above" battery-light slider
 * had no value readout, and the long-press hold slider had no recorder like
 * the double-tap window's ("Double-tap here to set your speed" /
 * dblTapCalibrator). Both fixes live in SettingsActivity:
 *  - intSlider() gained an optional `unit` ("%", "ms") that makes sliderRow()
 *    render a live right-aligned "NN<unit>" readout tracking the drag.
 *  - holdCalibrator() mirrors dblTapCalibrator() but measures a single
 *    ACTION_DOWN → ACTION_UP gap instead of a tap-tap gap. This recorder is
 *    NEW behaviour beyond keyboard.html — Settings is native-only, the
 *    legacy WebView engine has no equivalent.
 *
 * These tests reach SettingsActivity's private view-builder methods via
 * reflection (same seam as NativeFunctionRowRenderTest) instead of driving
 * onCreate()'s full settings UI. What they can't cover: real on-device touch
 * dispatch/IME timing jitter — JVM/Robolectric has no real touch pipeline,
 * so the hold test below substitutes a real Thread.sleep() between synthetic
 * ACTION_DOWN/ACTION_UP (same convention already used by
 * NativeKeyboardViewAltGestureTest for its wall-clock-timed double-tap gate).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSliderReadoutAndHoldCalibratorTest {

    private fun buildActivityWithPrefs(): Pair<SettingsActivity, android.content.SharedPreferences> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_slider_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        // No .create() — SettingsActivity.onCreate() builds the whole settings UI
        // (billing, WebView preview, ...) which these tests don't need; the
        // view-builder methods under test only ever touch the injected `prefs`.
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        return activity to prefs
    }

    private fun findByTag(view: View, tag: Any): TextView? {
        if (view is TextView && view.tag == tag) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findByTag(view.getChildAt(i), tag)?.let { return it }
            }
        }
        return null
    }

    private fun findSeekBar(view: View): SeekBar? {
        if (view is SeekBar) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findSeekBar(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun `battery healthy-threshold slider shows a percent readout that updates on drag`() {
        val (activity, _) = buildActivityWithPrefs()
        val method = SettingsActivity::class.java.getDeclaredMethod(
            "intSlider", String::class.java, String::class.java, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            String::class.java, Int::class.javaObjectType, Int::class.javaObjectType, String::class.java
        )
        method.isAccessible = true
        // Mirrors the real "Healthy at or above" call site (batt_high, 30..90, def 60, unit "%").
        val view = method.invoke(
            activity, "Healthy at or above", "batt_high", 30, 90, 60, 1f,
            "Battery % from which the light glows the healthy colour.", null, null, "%"
        ) as View

        val readout = findByTag(view, "sliderValue") ?: error("no value readout view found")
        assertEquals("60%", readout.text.toString())

        val seek = findSeekBar(view) ?: error("no SeekBar found")
        seek.progress = 45 // step 45 of (90-30)=60 -> displayed value 30+45=75
        assertEquals("75%", readout.text.toString())
    }

    @Test
    fun `long-press hold recorder writes a clamped pref after a synthetic down slash up`() {
        val (activity, prefs) = buildActivityWithPrefs()
        val method = SettingsActivity::class.java.getDeclaredMethod(
            "holdCalibrator", String::class.java, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType
        )
        method.isAccessible = true
        // Mirrors the real "Long-press hold (ms)" call site (longpress_ms, 150..600, def 400).
        val view = method.invoke(activity, "longpress_ms", 150, 600, 400, 1f) as LinearLayout
        val btn = view.getChildAt(0) as TextView

        val downTime = System.currentTimeMillis()
        btn.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 10f, 10f, 0))

        // Real ACTION_DOWN -> ACTION_UP gap of ~380ms, held via a real sleep since
        // holdCalibrator (like dblTapCalibrator) times itself off the wall clock.
        Thread.sleep(380)

        val upTime = System.currentTimeMillis()
        btn.dispatchTouchEvent(MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 10f, 10f, 0))

        val stored = prefs.getInt("longpress_ms", -1)
        assertTrue("expected the measured hold clamped into 150..600, got $stored", stored in 150..600)
        // A ~380ms hold should land comfortably inside the range, not pinned to
        // either clamp edge (which would mean the timing wasn't actually measured).
        assertTrue("expected a value reflecting the ~380ms hold, got $stored", stored in 350..600)
    }
}
