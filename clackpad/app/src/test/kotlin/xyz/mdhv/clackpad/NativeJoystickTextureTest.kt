package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * item9 audit follow-up — the two texture details the earlier six-skin port
 * left out ([JoystickSkins] class doc): the reactor's `.well` grille
 * (`repeating-linear-gradient(90deg,…0px,…2px,…4px,…6px)`, [NativeJoystick]'s
 * own `drawGrille`) and the metal skins' four `.dot.d-t/.d-b/.d-l/.d-r`
 * rivets (`drawRivets`). Uses the same real-Skia [GraphicsMode.Mode.NATIVE]
 * bitmap approach as [NativeTrackpadRimAndJoystickStalkTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeJoystickTextureTest {

    private fun newJoystick(style: String, sizePx: Int = 200): NativeJoystick {
        val view = NativeJoystick(RuntimeEnvironment.getApplication())
        view.setStyle(style)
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

    private fun luminance(px: Int): Int = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3

    private fun zoneR(view: NativeJoystick) = min(view.measuredWidth, view.measuredHeight) * 0.5f * 0.72f

    // ── reactor's well grille — periodic dark/light alternation ───────────

    @Test
    fun `reactor well shows a periodic light-dark grille across its radius`() {
        val view = newJoystick("reactor")
        val bmp = drawTo(view)
        val cx = view.measuredWidth / 2
        val cy = view.measuredHeight / 2
        val ringR = (zoneR(view) * JoystickSkins.REACTOR.rings.first().radiusRatio).roundToInt()

        // Sample luminance across the well's own diameter (avoiding the
        // very edge, where the wellGlow / bevel can dominate) and count sign
        // changes — a smooth radial gradient alone would give at most one
        // or two, a repeating grille gives many.
        val margin = (ringR * 0.15f).roundToInt()
        var prev = -1
        var flips = 0
        for (x in (cx - ringR + margin)..(cx + ringR - margin)) {
            val lum = luminance(bmp.getPixel(x.coerceIn(0, bmp.width - 1), cy))
            if (prev >= 0) {
                val delta = lum - prev
                if (kotlin.math.abs(delta) > 3) {
                    val rising = delta > 0
                    if (flips == 0 || rising != lastRising) { flips++; lastRising = rising }
                }
            }
            prev = lum
        }
        assertTrue("expected several light/dark alternations from the grille, got $flips", flips >= 4)
    }

    private var lastRising = false

    @Test
    fun `analog has no rings at all so no grille can appear`() {
        assertTrue(JoystickSkins.ANALOG.rings.isEmpty())
        assertTrue(!JoystickSkins.ANALOG.grille)
    }

    // ── metal rivets — four dots at top/bottom/left/right of the nub ──────

    @Test
    fun `metal_amber nub shows four rivet dots at the expected compass points`() {
        val view = newJoystick("metal_amber")
        val bmp = drawTo(view)
        val cx = view.measuredWidth / 2f
        val cy = view.measuredHeight / 2f
        val nubR = zoneR(view) * JoystickSkins.METAL_AMBER.nubRatio
        val offset = nubR * 0.46f
        val rivetLum = luminance(Color.rgb(0xcd, 0xd0, 0xd4))

        val points = listOf(
            cx to (cy - offset), cx to (cy + offset),
            (cx - offset) to cy, (cx + offset) to cy,
        )
        for ((px, py) in points) {
            val sample = bmp.getPixel(px.roundToInt().coerceIn(0, bmp.width - 1), py.roundToInt().coerceIn(0, bmp.height - 1))
            assertTrue(
                "expected a rivet-coloured dot near ($px,$py), got ${Integer.toHexString(sample)}",
                kotlin.math.abs(luminance(sample) - rivetLum) < 40
            )
        }

        // A diagonal point at the same radius, where no rivet sits, must NOT
        // read as the rivet colour (rules out "the whole nub happens to be
        // this bright" as a false pass).
        val diagOffset = offset * 0.70710678f // same radius, 45°
        val diagPx = bmp.getPixel(
            (cx + diagOffset).roundToInt().coerceIn(0, bmp.width - 1),
            (cy - diagOffset).roundToInt().coerceIn(0, bmp.height - 1)
        )
        assertTrue(
            "expected no rivet at a 45° point (rivets are compass-only)",
            kotlin.math.abs(luminance(diagPx) - rivetLum) > 15
        )
    }

    @Test
    fun `metal_green also carries rivets, chrome and analog do not`() {
        assertTrue(JoystickSkins.METAL_GREEN.rivets)
        assertTrue(!JoystickSkins.CHROME.rivets)
        assertTrue(!JoystickSkins.ANALOG.rivets)
        assertTrue(!JoystickSkins.HALO.rivets)
    }

    // ── the three untouched skins keep rendering the same formula ─────────
    // (grille/rivets are both false for analog/halo/chrome, so onDraw never
    // enters either new branch for them — see NativeJoystick.kt's onDraw:
    // `if (skin.grille) …` / `if (skin.rivets) …` — these three pin the
    // pre-existing zone/nub gradient formula so a future edit that widens
    // either gate by mistake gets caught here.)

    @Test
    fun `analog zone centre still reads as the plain zoneHi-driven gradient, no new texture`() {
        val view = newJoystick("analog")
        val bmp = drawTo(view)
        val cx = view.measuredWidth / 2
        val cy = view.measuredHeight / 2
        val zoneR = zoneR(view)
        // A point on the zone (well outside the nub) at rest.
        val nubR = zoneR * JoystickSkins.ANALOG.nubRatio
        val x = cx + ((nubR + zoneR) / 2f).roundToInt()
        val px = bmp.getPixel(x.coerceIn(0, bmp.width - 1), cy)
        assertTrue(
            "expected analog's undisturbed zoneMid tone (no grille/rivets ever run for this skin)",
            colorDistance(px, JoystickSkins.ANALOG.zoneMid) < 90
        )
    }

    @Test
    fun `halo and chrome zones are also untouched by the new textures`() {
        for (style in listOf("halo", "chrome")) {
            val view = newJoystick(style)
            val skin = JoystickSkins.byId(style)
            val bmp = drawTo(view)
            val cx = view.measuredWidth / 2
            val cy = view.measuredHeight / 2
            val zoneR = zoneR(view)
            val nubR = zoneR * skin.nubRatio
            val x = cx + ((nubR + zoneR) / 2f).roundToInt()
            val px = bmp.getPixel(x.coerceIn(0, bmp.width - 1), cy)
            assertTrue(
                "$style zone tone drifted from its own zoneMid — unexpected for a skin with no grille/rivets",
                colorDistance(px, skin.zoneMid) < 90
            )
        }
    }

    private fun colorDistance(a: Int, b: Int): Int {
        val dr = Color.red(a) - Color.red(b)
        val dg = Color.green(a) - Color.green(b)
        val db = Color.blue(a) - Color.blue(b)
        return kotlin.math.abs(dr) + kotlin.math.abs(dg) + kotlin.math.abs(db)
    }
}
