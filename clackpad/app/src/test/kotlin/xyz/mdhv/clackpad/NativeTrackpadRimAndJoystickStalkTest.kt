package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round6 items 1/2 — regression coverage for the trackball orb's chrome-ring
 * width (item1: it was a fixed device-dp size regardless of the keyboard's
 * own board scale, reading as "too thick" on any board narrower than the
 * density-implied 1:1 ratio — see [NativeTrackpad.designScale]'s own doc)
 * and the joystick's new stalk (item2: [NativeJoystick.drawStalk]'s own doc).
 *
 * The formula-level test below is the PRIMARY regression guard — exact,
 * fast, and immune to anti-aliasing noise. The bitmap tests underneath it
 * exercise the same fix through a real (NATIVE, not shadow) Skia raster, as
 * asked, sampling ring/no-ring points at least one full ring-width away from
 * the boundary so a couple of px of AA softness at the edge can't flip them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeTrackpadRimAndJoystickStalkTest {

    private fun freshPrefs(name: String): SharedPreferences {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    // ── item1 — chrome ring width follows designScale, not device density ──

    @Test
    fun `chrome ring width is 7 design px times the pushed board scale`() {
        val view = NativeTrackpad(RuntimeEnvironment.getApplication())
        view.designScale = 0.5f
        assertEquals(7f * 0.5f, view.chromeWidthForTest, 0.01f)
    }

    @Test
    fun `chrome ring width falls back to device density when no board scale was ever pushed`() {
        val view = NativeTrackpad(RuntimeEnvironment.getApplication())
        val density = view.resources.displayMetrics.density
        assertEquals(7f * density, view.chromeWidthForTest, 0.01f)
    }

    @Test
    fun `chrome ring is a thin band at boardScale around the orb, not a fixed device-dp one`() {
        val prefs = freshPrefs("clackpad_prefs_rimtest")
        prefs.edit().putString("port_cursor", "orb").apply()
        val view = NativeTrackpad(RuntimeEnvironment.getApplication())
        // A board scale well under 1 — the exact regime ("boardScale « 1")
        // [designScale]'s own doc names as where the old dp(7f) ring read as
        // disproportionately thick.
        view.designScale = 0.4f
        view.applyPrefs(prefs)

        val side = 200
        val spec = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))

        val cx = view.measuredWidth / 2
        val cy = view.measuredHeight / 2
        val orbR = view.orbRForTest
        val chromeWidth = view.chromeWidthForTest
        val chrome = view.chromeColorForTest

        // Dead-centre of the ring band: must read as (close to) the chrome
        // colour.
        val ringX = cx + (orbR + chromeWidth / 2f).roundToInt()
        val ringPx = bmp.getPixel(ringX.coerceIn(0, bmp.width - 1), cy)
        assertTrue(
            "expected the chrome ring's own colour at the ring's centre radius, got ${Integer.toHexString(ringPx)} vs chrome ${Integer.toHexString(chrome)}",
            colorDistance(ringPx, chrome) < 40
        )

        // A full ring-width further out than the ring's outer edge: the old
        // fixed dp(7f) ring (roughly 3x wider at this density/scale
        // combination) would still be solid chrome colour here; the
        // board-scaled ring must not be.
        val pastRingX = cx + (orbR + chromeWidth * 2f).roundToInt()
        if (pastRingX < bmp.width) {
            val pastPx = bmp.getPixel(pastRingX, cy)
            assertTrue(
                "expected the area a full ring-width past the chrome ring to NOT still be chrome-coloured (ring must be boardScale-thin, not a fixed device-dp band)",
                colorDistance(pastPx, chrome) > 40
            )
        }
    }

    private fun colorDistance(a: Int, b: Int): Int {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return kotlin.math.abs(dr) + kotlin.math.abs(dg) + kotlin.math.abs(db)
    }

    // ── item2 — the joystick's new stalk only shows once the nub deflects ──

    private fun newJoystick(sizePx: Int = 160): NativeJoystick {
        val view = NativeJoystick(RuntimeEnvironment.getApplication())
        view.setStyle("analog")
        val spec = View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun drawTo(view: NativeJoystick): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun `deflecting the stick reveals stalk pixels between the socket and the cap`() {
        val view = newJoystick()
        val cx = view.measuredWidth / 2
        val cy = view.measuredHeight / 2
        val restBmp = drawTo(view)
        // Sample a point 40% of the way from centre toward the zone edge, on
        // the +X axis — with the nub centred (rest), this point sits deep
        // inside the nub's own flat fill (analog's nubLo/nubMid tones,
        // uniform there); once deflected right, the SAME point sits on the
        // stalk (a different, gradient-driven shade) instead.
        val sampleX = cx + (view.measuredWidth * 0.18f).roundToInt()
        val restColor = restBmp.getPixel(sampleX.coerceIn(0, restBmp.width - 1), cy)

        val t0 = 1_000L
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, cx.toFloat(), cy.toFloat(), 0)
        val r = view.measuredWidth * 0.30f
        val move = MotionEvent.obtain(t0, t0 + 8, MotionEvent.ACTION_MOVE, cx + r, cy.toFloat(), 0)
        try {
            view.dispatchTouchEvent(down)
            view.dispatchTouchEvent(move)
        } finally {
            down.recycle(); move.recycle()
        }
        val deflectedBmp = drawTo(view)
        val deflectedColor = deflectedBmp.getPixel(sampleX.coerceIn(0, deflectedBmp.width - 1), cy)

        assertTrue(
            "expected the stalk to change what's drawn between the socket and the deflected cap " +
                "(rest=${Integer.toHexString(restColor)}, deflected=${Integer.toHexString(deflectedColor)})",
            colorDistance(restColor, deflectedColor) > 15
        )
    }

    @Test
    fun `a centred, undeflected stick draws no stalk sticking out past the nub`() {
        val view = newJoystick()
        val cx = view.measuredWidth / 2
        val cy = view.measuredHeight / 2
        val bmp = drawTo(view)
        // Just outside the nub's own radius but well inside the zone: at
        // rest this must be the zone's own fill, not stalk material bleeding
        // out from a socket wider than the nub (see drawStalk's own doc:
        // base/tip coincide at rest, so nothing should show past nubR).
        val zoneR = kotlin.math.min(view.measuredWidth, view.measuredHeight) * 0.5f * 0.72f
        val nubR = zoneR * JoystickSkins.ANALOG.nubRatio
        val sampleX = cx + (nubR * 1.4f).roundToInt()
        val px = bmp.getPixel(sampleX.coerceIn(0, bmp.width - 1), cy)
        val zoneMid = JoystickSkins.ANALOG.zoneMid
        assertTrue(
            "expected plain zone fill just past the resting nub, not stalk material",
            colorDistance(px, zoneMid) < 60
        )
    }
}
