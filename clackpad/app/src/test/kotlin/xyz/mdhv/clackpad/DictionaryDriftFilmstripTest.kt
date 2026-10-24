package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Round 23 -- filmstrip of the app's Dictionary landing after a swipe (t = rest, 0, 250, 500, 1000, 2000 ms), gated by
 * -Dskinparity; written to build/device-parity/define_drift_filmstrip_app.png.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryDriftFilmstripTest {

    private var nowMs = 3_000_000L

    @Test
    fun `filmstrip of the Dictionary screen after a swipe`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val activity = Robolectric.buildActivity(DictionaryActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()
        val m = RuntimeEnvironment.getApplication().resources.displayMetrics
        val w = m.widthPixels; val h = m.heightPixels
        val decor = activity.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        val drift = activity.wordDriftViewForTest()!!
        drift.clockNanos = { nowMs * 1_000_000L }
        val stage = drift.parent as android.view.ViewGroup
        fun shot(): Bitmap {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.BLACK)
            decor.draw(Canvas(b))
            return b
        }
        val frames = ArrayList<Bitmap>()
        frames += shot()
        // a leftward swipe across the middle of the screen
        val t0 = 1_000L
        val y = h * 0.5f
        stage.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, w * 0.85f, y, 0))
        stage.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 70, MotionEvent.ACTION_MOVE, w * 0.25f, y, 0))
        stage.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 80, MotionEvent.ACTION_UP, w * 0.2f, y, 0))
        var t = 0L
        for (mark in listOf(0L, 250L, 500L, 1000L, 2000L)) {
            while (t < mark) { nowMs += 33; t += 33; drift.tickForTest() }
            frames += shot()
        }
        val gap = 8
        val strip = Bitmap.createBitmap(w * frames.size + gap * (frames.size - 1), h, Bitmap.Config.ARGB_8888)
        strip.eraseColor(Color.DKGRAY)
        val c = Canvas(strip)
        frames.forEachIndexed { i, b -> c.drawBitmap(b, (i * (w + gap)).toFloat(), 0f, null) }
        File(DeviceParityHarness.outDir, "define_drift_filmstrip_app.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
