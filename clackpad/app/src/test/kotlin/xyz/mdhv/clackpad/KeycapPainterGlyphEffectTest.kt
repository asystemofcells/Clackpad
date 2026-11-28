package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * item16-g6 — coverage for [KeycapPainter]'s primary/alt glyph colour
 * effects (SettingsActivity's "Glyph effect"/"Alt glyph effect" pickers,
 * `primary_effect`/`alt_effect`: 'glow'/'gradient'/'shimmer'/'shift'), the
 * migration-completeness gap where these two pickers were settings-exposed
 * but never consumed by the native renderer at all — every board rendered a
 * flat, single-colour legend no matter what was picked.
 *
 * Renders through [KeycapPainter]'s private `drawStandardLegend` directly
 * (reflection — same "no public seam for this" convention
 * [NativeFunctionRowRenderTest] uses for SettingsActivity's own private
 * methods) onto a bare transparent canvas, deliberately skipping
 * [KeycapPainter.draw]'s own cap-body background paint: "soft"'s keycap art
 * fills its ENTIRE bounds opaquely (its own baked-in top-lit/bottom-shadowed
 * gradient, unrelated to any glyph effect), which would otherwise swamp
 * every pixel-based assertion below — a lit-pixel count is already 100% lit
 * before the glyph draws a single pixel, and the canvas's own top/bottom
 * edge colours already legitimately differ for reasons having nothing to do
 * with [primaryEffect]. Isolating the glyph draw call is what actually lets
 * these tests tell "the effect changed the glyph" apart from "the keycap
 * body's own shading did".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeycapPainterGlyphEffectTest {

    // R5-14 added a trailing `ctrlHi: Boolean = false` parameter to
    // drawStandardLegend (see NativeKeyboardView's own ctrlhi doc) -- a
    // private method's default parameter does not generate a JVM overload,
    // so this reflection lookup must include it too.
    private val drawStandardLegendMethod = KeycapPainter::class.java.getDeclaredMethod(
        "drawStandardLegend",
        Canvas::class.java, String::class.java, CapKind::class.java,
        Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
        String::class.java, String::class.java,
        Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType,
        Boolean::class.javaPrimitiveType,
    ).apply { isAccessible = true }

    private fun renderGlyph(
        theme: SkinTheme, legend: String = "H", alt: String? = "1", nowMs: Long = 0L,
        style: String = "soft", kind: CapKind = CapKind.LETTER,
    ): Bitmap {
        val context = RuntimeEnvironment.getApplication()
        val painter = KeycapPainter(context, theme).apply { setScale(1f) }
        val bmp = Bitmap.createBitmap(150, 150, Bitmap.Config.ARGB_8888)
        drawStandardLegendMethod.invoke(painter, Canvas(bmp), style, kind, 150f, 150f, false, legend, alt, false, false, nowMs, false)
        return bmp
    }

    private fun litPixelCount(bmp: Bitmap, alphaThreshold: Int = 8): Int {
        var n = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            if (Color.alpha(bmp.getPixel(x, y)) > alphaThreshold) n++
        }
        return n
    }

    /** The colour of the FIRST (topmost) and LAST (bottommost) solidly-lit
     *  pixel found anywhere in [bmp], scanning row by row — a
     *  geometry-agnostic way to compare "near the top of whatever got drawn"
     *  against "near the bottom", without predicting the glyph's exact
     *  baseline/bounding box. Valid ONLY on a transparent-background render
     *  (see [renderGlyph]) — on an opaque one every row's "topmost lit
     *  pixel" is just the background. */
    private fun topAndBottomLitColor(bmp: Bitmap, alphaThreshold: Int = 200): Pair<Int, Int> {
        var top: Int? = null
        var bottom: Int? = null
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val c = bmp.getPixel(x, y)
                if (Color.alpha(c) >= alphaThreshold) { top = c; break }
            }
            if (top != null) break
        }
        for (y in bmp.height - 1 downTo 0) {
            for (x in 0 until bmp.width) {
                val c = bmp.getPixel(x, y)
                if (Color.alpha(c) >= alphaThreshold) { bottom = c; break }
            }
            if (bottom != null) break
        }
        return (top ?: 0) to (bottom ?: 0)
    }

    /** Average RGB of every FULLY OPAQUE (alpha==255) pixel in the top third
     *  vs bottom third of [bmp]'s own lit rows (rows containing at least one
     *  alpha==255 pixel) — restricting to alpha==255 deliberately excludes
     *  any blurred shadow-edge pixel ([drawStandardLegend]'s own drop-shadow
     *  never exceeds ~235 alpha, `SkinTokens.rgba(0,0,0,.92f)`), so only
     *  genuine solid glyph-fill pixels are ever averaged — a single extreme
     *  pixel ([topAndBottomLitColor]) can land on the shadow's own blur
     *  bleed instead of the glyph fill, which is exactly what made the FLAT
     *  ("none") baseline for this comparison look asymmetric before this
     *  fix. */
    private fun topThirdBottomThirdOpaqueColor(bmp: Bitmap): Pair<Int, Int> {
        val litRows = (0 until bmp.height).filter { y -> (0 until bmp.width).any { x -> Color.alpha(bmp.getPixel(x, y)) == 255 } }
        val third = maxOf(1, litRows.size / 3)
        fun avg(rows: List<Int>): Int {
            var r = 0L; var g = 0L; var b = 0L; var n = 0L
            for (y in rows) for (x in 0 until bmp.width) {
                val c = bmp.getPixel(x, y)
                if (Color.alpha(c) == 255) { r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++ }
            }
            return if (n == 0L) 0 else Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
        }
        return avg(litRows.take(third)) to avg(litRows.takeLast(third))
    }

    private fun colorsClose(a: Int, b: Int, tolerance: Int = 4): Boolean =
        Math.abs(Color.red(a) - Color.red(b)) <= tolerance &&
            Math.abs(Color.green(a) - Color.green(b)) <= tolerance &&
            Math.abs(Color.blue(a) - Color.blue(b)) <= tolerance

    @Test
    fun `primaryEffect none matches the default (unset) theme`() {
        val a = renderGlyph(SkinTheme(keyStyle = "soft", primaryEffect = "none"))
        val b = renderGlyph(SkinTheme(keyStyle = "soft"))
        assertTrue("expected a byte-identical render", a.sameAs(b))
    }

    @Test
    fun `glow adds a coloured halo, lighting strictly more pixels than the flat render`() {
        val flat = renderGlyph(SkinTheme(keyStyle = "soft", primaryEffect = "none", glowColor = Color.RED), alt = null)
        val glow = renderGlyph(SkinTheme(keyStyle = "soft", primaryEffect = "glow", glowColor = Color.RED), alt = null)
        assertTrue(
            "glow's blurred halo must light strictly more pixels than the flat glyph " +
                "(flat=${litPixelCount(flat)}, glow=${litPixelCount(glow)})",
            litPixelCount(glow) > litPixelCount(flat),
        )
    }

    @Test
    fun `gradient shades the top of the glyph differently from the bottom`() {
        val flatTheme = SkinTheme(keyStyle = "soft", glyphColor = Color.WHITE, glowColor = Color.BLACK, primaryEffect = "none")
        val (flatTop, flatBottom) = topThirdBottomThirdOpaqueColor(renderGlyph(flatTheme, alt = null))
        assertTrue("a flat fill's top-third and bottom-third must average to the same colour", colorsClose(flatTop, flatBottom))

        val gradientTheme = flatTheme.copy(primaryEffect = "gradient")
        val (gTop, gBottom) = topThirdBottomThirdOpaqueColor(renderGlyph(gradientTheme, alt = null))
        assertNotEquals(
            "a top-to-bottom gradient must shade the glyph's top differently from its bottom",
            gTop, gBottom,
        )
    }

    @Test
    fun `shimmer sweeps over time, unlike a static effect`() {
        // Deliberately NOT white: shimmer's own moving highlight band is
        // ALSO hardcoded white (matching keyboard.html's `#ffffff` stop) —
        // choosing white here would make [gradientFrom] and the highlight
        // indistinguishable, rendering a uniformly-white glyph regardless of
        // sweep position and defeating this test for the wrong reason.
        val theme = SkinTheme(keyStyle = "soft", glyphColor = Color.BLUE, glowColor = Color.BLACK, primaryEffect = "shimmer")
        val frame0 = renderGlyph(theme, alt = null, nowMs = 0L)
        val frame1 = renderGlyph(theme, alt = null, nowMs = 1700L) // half of the 3.4s period
        assertTrue("shimmer must render differently at two different points in its sweep", !frame0.sameAs(frame1))

        // Sanity control: a static effect must NOT vary with nowMs at all,
        // so the difference above is really shimmer's own animation, not
        // some unrelated nowMs-driven side effect of the draw call.
        val staticTheme = theme.copy(primaryEffect = "none")
        val staticFrame0 = renderGlyph(staticTheme, alt = null, nowMs = 0L)
        val staticFrame1 = renderGlyph(staticTheme, alt = null, nowMs = 1700L)
        assertTrue("a static effect must render identically regardless of nowMs", staticFrame0.sameAs(staticFrame1))
    }

    @Test
    fun `shift hue-rotates the accent colour over a 6s loop`() {
        val accent = Color.RED
        val theme = SkinTheme(keyStyle = "soft", glyphColor = Color.WHITE, glowColor = accent, primaryEffect = "shift")
        val (topAt0, _) = topAndBottomLitColor(renderGlyph(theme, alt = null, nowMs = 0L))
        // At nowMs==0 the hue rotation is 0 degrees — the glyph should render
        // in the plain accent colour, same as an ordinary flat fill using it.
        val flatAccent = topAndBottomLitColor(
            renderGlyph(SkinTheme(keyStyle = "soft", glyphColor = accent, primaryEffect = "none"), alt = null),
        ).first
        assertTrue(
            "shift at t=0 (0 degrees of rotation) must render as the plain accent colour",
            colorsClose(topAt0, flatAccent),
        )

        val (topAtHalfPeriod, _) = topAndBottomLitColor(renderGlyph(theme, alt = null, nowMs = 3000L))
        assertNotEquals(
            "shift half-way through its 6s loop (180 degrees) must render a visibly different hue",
            topAt0, topAtHalfPeriod,
        )
    }

    @Test
    fun `alt corner gradient differs from a flat alt corner`() {
        val flat = renderGlyph(SkinTheme(keyStyle = "soft", altColor = Color.WHITE, altEffect = "none"), legend = "H", alt = "1")
        val gradient = renderGlyph(SkinTheme(keyStyle = "soft", altColor = Color.WHITE, altEffect = "gradient"), legend = "H", alt = "1")
        assertTrue("an alt-corner gradient must render differently from the flat alt corner", !flat.sameAs(gradient))
    }

    @Test
    fun `alt corner glow lights strictly more pixels than a flat alt corner`() {
        val flat = renderGlyph(SkinTheme(keyStyle = "soft", altColor = Color.RED, altEffect = "none"), legend = "H", alt = "1")
        val glow = renderGlyph(SkinTheme(keyStyle = "soft", altColor = Color.RED, altEffect = "glow"), legend = "H", alt = "1")
        assertTrue(litPixelCount(glow) > litPixelCount(flat))
    }

    // ─────────────────────────────────────────────────────────────────────
    // candy/jelly/stone each declare their OWN legend-colour CSS rule at a
    // HIGHER specificity than html.pe-*/ae-* in the real WebView engine, so
    // primaryEffect/altEffect are ALREADY inert for these three styles there
    // — wiring them in here would be a behaviour DIVERGENCE from
    // keyboard.html, not a fix. Pin that these three styles render
    // IDENTICALLY regardless of the effect pref (through the real, public
    // [KeycapPainter.draw] entry point this time — [drawStandardLegend] is
    // never even reached for these styles, so the whole-cap render is the
    // right level to pin the routing decision at).
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `candy, jelly and stone ignore primaryEffect and altEffect entirely`() {
        val context = RuntimeEnvironment.getApplication()
        for (style in listOf("candy", "jelly", "stone")) {
            fun draw(theme: SkinTheme): Bitmap {
                val painter = KeycapPainter(context, theme).apply { setScale(1f) }
                val bmp = Bitmap.createBitmap(150, 150, Bitmap.Config.ARGB_8888)
                painter.draw(
                    Canvas(bmp), android.graphics.RectF(0f, 0f, 150f, 150f), CapKind.LETTER,
                    col = 0, right = false, pressed = false, legend = "H", alt = "1",
                )
                return bmp
            }
            val flat = draw(SkinTheme(keyStyle = style, glowColor = Color.RED, primaryEffect = "none", altEffect = "none"))
            val glowing = draw(SkinTheme(keyStyle = style, glowColor = Color.RED, primaryEffect = "glow", altEffect = "glow"))
            assertTrue(
                "$style must render identically regardless of primaryEffect/altEffect (matches keyboard.html's own CSS cascade)",
                flat.sameAs(glowing),
            )
        }
    }
}
