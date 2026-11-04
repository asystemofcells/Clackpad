package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 34 — the portrait function row MID-DRAG at phone density: the finger has gone down on the
 * pad and moved past the slop (via real MotionEvents through the board), the pad is held expanded
 * (the animation seams are zeroed so the single draw is the settled frame), and the whole board is
 * rendered. With `-Dskinparity=1` the PNGs land in `build/device-parity/` to be looked at: the
 * expanded pad must read as a rounded square with the small corner radius, grid inside, not clipped
 * by the row and drawn above the keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityBloomExpandRenderTest {

    private fun pads(v: View): List<NativeTrackpad> =
        if (v is NativeTrackpad) listOf(v)
        else if (v is ViewGroup) (0 until v.childCount).flatMap { pads(v.getChildAt(it)) } else emptyList()

    /** Top-left of [v] in [root] coordinates (layout position only; the pad is at rest here). */
    private fun originIn(root: View, v: View): Pair<Float, Float> {
        var x = 0f; var y = 0f
        var cur: View = v
        while (cur !== root) { x += cur.left; y += cur.top; cur = cur.parent as View }
        return x to y
    }

    private var downTime = 0L
    private fun send(root: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val ev = MotionEvent.obtain(downTime, now, action, x, y, 0)
        try { root.dispatchTouchEvent(ev) } finally { ev.recycle() }
    }

    private fun render(mode: String, tag: String, drag: Boolean = true): Triple<NativeTrackpad, Bitmap, FrameLayout> {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().putString("port_cursor", "pad").putString("pad_bloom", mode).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeKeyboardView(service).also { it.applyPrefs(p) }
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(view.measuredHeight, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, w, view.measuredHeight)
        val pad = pads(view).first()
        pad.bloomGrowMs = 0L; pad.bloomShrinkMs = 0L; pad.bloomFadeMs = 0L
        if (drag) {
            val (ox, oy) = originIn(container, pad)
            val d = pad.resources.displayMetrics.density
            val cx = ox + pad.width / 2f; val cy = oy + pad.height / 2f
            send(container, MotionEvent.ACTION_DOWN, cx, cy)
            send(container, MotionEvent.ACTION_MOVE, cx + 4f * d, cy + 1f * d)
            send(container, MotionEvent.ACTION_MOVE, cx + 9f * d, cy + 3f * d)
        }
        val bmp = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
        container.draw(Canvas(bmp))
        if (System.getProperty("skinparity") != null) {
            File(DeviceParityHarness.outDir, "bloom_expand_${tag}_$mode.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return Triple(pad, bmp, container)
    }

    private fun check(tag: String) {
        for ((mode, scale) in listOf("keyboard" to 2.4f, "pad" to 3.2f)) {
            val (pad, expanded, _) = render(mode, tag)
            assertEquals("$tag $mode scale", scale, pad.scaleX, 1e-4f)
            val (_, rest, _) = render(mode, "${tag}_rest", drag = false)
            // the expanded frame must differ from the resting one in a region well outside the pad's own box
            var diff = 0
            val pxPad = pad.width
            val x0 = (expanded.width / 2f - pxPad * scale / 2f).toInt().coerceAtLeast(0)
            val y0 = 0
            for (x in x0 until minOf(expanded.width, x0 + (pxPad * scale).toInt()) step 3)
                for (y in y0 until expanded.height step 3) if (expanded.getPixel(x, y) != rest.getPixel(x, y)) diff++
            assertTrue("$tag $mode: expanded pad paints beyond its resting box ($diff px)", diff > 200)
        }
        val (offPad, _, _) = render("off", tag)
        assertEquals("$tag off scale", 1f, offPad.scaleX, 0f)
    }

    @Test
    fun `portrait function row mid-drag at 405dp xxhdpi`() = check("w405")

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `portrait function row mid-drag at 675dp 288dpi`() = check("w675")
}
