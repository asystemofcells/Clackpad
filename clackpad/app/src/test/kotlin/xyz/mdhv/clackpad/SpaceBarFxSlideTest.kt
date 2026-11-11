package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The single "keep the slid space key inside its resting outline" step
 * ([SpaceBarFx.confine] / [SpaceBarFx.drawSliding]), on a synthetic key: a grey cap on a
 * tapered outline with a dark halo (its drop shadow / ring) around it. No board, no style —
 * the style-by-style behaviour is [SpaceSlideSilhouetteTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceBarFxSlideTest {

    private val accent = SkinTokens.hex("#8E7BFF")
    private val cap = Color.rgb(90, 90, 90)
    private val halo = Color.argb(160, 0, 0, 0)
    private val w = 400
    private val h = 200

    private fun outline() = Path().apply {
        moveTo(50f, 40f); lineTo(350f, 40f); lineTo(324.5f, 140f); lineTo(75.5f, 140f); close()
    }

    private fun fx(): SpaceBarFx = SpaceBarFx().apply {
        configure("none", accent, reducedMotion = false)
        onPress(RectF(50f, 40f, 350f, 140f))
    }

    private fun canvasOf(bmp: Bitmap) = Canvas(bmp).also { it.drawColor(Color.rgb(10, 10, 10)) }

    /** The key at rest: its halo (outside the outline only), then the cap. */
    private fun drawKey(canvas: Canvas, shift: PointF = PointF(0f, 0f)) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        canvas.translate(shift.x, shift.y)
        val ring = Path(outline())
        p.style = Paint.Style.STROKE; p.strokeWidth = 8f; p.color = halo
        canvas.drawPath(ring, p)
        p.style = Paint.Style.FILL; p.color = cap
        canvas.drawPath(outline(), p)
        canvas.restore()
    }

    private fun px(bmp: Bitmap, x: Int, y: Int) = bmp.getPixel(x, y)

    private fun inside(x: Int, y: Int, margin: Float): Boolean {
        // Distance test against the trapezoid by rasterising once.
        return insideMask(margin).getPixel(x, y) == Color.WHITE
    }

    private val masks = HashMap<Float, Bitmap>()
    private fun insideMask(margin: Float): Bitmap = masks.getOrPut(margin) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply { color = Color.WHITE; isAntiAlias = false }
        c.drawPath(outline(), p)
        if (margin != 0f) {
            // Erode (margin > 0): erase a stroke of the outline; dilate (margin < 0): stroke it on.
            val s = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f * kotlin.math.abs(margin); isAntiAlias = false }
            s.color = if (margin > 0f) Color.TRANSPARENT else Color.WHITE
            if (margin > 0f) s.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
            c.drawPath(outline(), s)
        }
        bmp
    }

    private val offsets = listOf(
        PointF(3f, 0f) to "tiny right",
        PointF(0.2f, 0f) to "sub-pixel right",
        PointF(70f, 0f) to "right",
        PointF(-70f, 0f) to "left",
        PointF(0f, 30f) to "down",
        PointF(0f, -30f) to "up",
        PointF(135f, 0f) to "right, at the clamp",
        PointF(0f, 105f) to "down, at the clamp",
        PointF(0f, -105f) to "up, at the clamp",
    )

    @Test
    fun `confine erases everything outside the outline and keeps the canvas as it was`() {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val before = Matrix().also { canvas.getMatrix(it) }
        fx().confine(canvas, outline()) {
            canvas.translate(37f, 5f)
            canvas.drawColor(Color.MAGENTA)
        }
        val after = Matrix().also { canvas.getMatrix(it) }
        assertEquals(before, after)
        for (y in 0 until h) for (x in 0 until w) {
            val a = Color.alpha(px(bmp, x, y))
            if (inside(x, y, 1.5f)) assertEquals("inside ($x,$y)", 255, a)
            if (inside(x, y, -1.5f).not()) assertEquals("outside ($x,$y)", 0, a)
        }
    }

    @Test
    fun `confine anti-aliases the rim`() {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        fx().confine(canvas, outline()) { canvas.drawColor(Color.MAGENTA) }
        // The slanted left edge passes through fractional pixels: some are part-covered.
        var partial = 0
        for (y in 40 until 140) for (x in 40 until 90) {
            val a = Color.alpha(px(bmp, x, y))
            if (a in 20..235) partial++
        }
        assertTrue("slanted rim should have anti-aliased pixels, had $partial", partial > 40)
    }

    @Test
    fun `a slid key keeps the silhouette of the key at rest`() {
        for ((off, name) in offsets) {
            val rest = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { drawKey(canvasOf(it)) }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = canvasOf(bmp)
            val f = fx()
            f.onDrag(off.x.toDouble(), off.y.toDouble(), ",", armed = false)
            f.drawSliding(canvas, 1f, off, outline(), capHasArt = true) { drawKey(canvas) }
            for (y in 0 until h) for (x in 0 until w) {
                val p = px(bmp, x, y)
                if (inside(x, y, 1.5f)) {
                    // Inside the outline: the cap, the well, the glyph, or a blend of them at a seam — the
                    // cap's own halo slides with it and may darken the well beside it, but the bare deck
                    // (10) never shows: every one of those is far brighter.
                    val lit = maxOf(Color.red(p), Color.green(p), Color.blue(p))
                    assertTrue("$name: ($x,$y) is the deck, not cap or well: 0x${Integer.toHexString(p)}", Color.alpha(p) == 255 && lit >= 80)
                } else if (!inside(x, y, -2.5f)) {
                    // Well outside it: byte-identical to the key at rest (the halo stays put, nothing leaks out).
                    assertEquals("$name: ($x,$y) outside the outline changed", px(rest, x, y), p)
                }
            }
        }
    }

    @Test
    fun `the cap is only ever drawn shifted by the offset and the well only where it left`() {
        val off = PointF(60f, 0f)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = canvasOf(bmp)
        val f = fx()
        f.onDrag(60.0, 0.0, ",", armed = false)
        f.drawSliding(canvas, 1f, off, outline(), capHasArt = true) { drawKey(canvas) }
        // Row y=60: the outline spans x = 55.1..344.9, the well the first 60 of it; the cap now starts there.
        assertEquals(accent, px(bmp, 70, 60))
        assertEquals(cap, px(bmp, 200, 60))
        assertEquals(cap, px(bmp, 335, 60))
        // Past the right edge of the outline (and its halo): the bare deck, exactly as at rest.
        assertEquals(Color.rgb(10, 10, 10), px(bmp, 352, 60))
        assertEquals(Color.rgb(10, 10, 10), px(bmp, 380, 60))
    }

    @Test
    fun `armed brightens the well`() {
        fun wellAt(armed: Boolean): Int {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = canvasOf(bmp)
            val f = fx()
            f.onDrag(60.0, 0.0, ",", armed = armed)
            f.drawSliding(canvas, 1f, PointF(60f, 0f), outline(), capHasArt = true) { drawKey(canvas) }
            return px(bmp, 70, 60)
        }
        val plain = wellAt(false)
        val armed = wellAt(true)
        assertEquals(accent, plain)
        assertTrue("armed well is brighter", Color.blue(armed) >= Color.blue(plain) && Color.red(armed) > Color.red(plain))
    }

    private fun drawCalls(offset: PointF, capHasArt: Boolean): Int {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = canvasOf(bmp)
        val f = fx()
        f.onDrag(offset.x.toDouble(), offset.y.toDouble(), ",", armed = false)
        var calls = 0
        f.drawSliding(canvas, 1f, offset, outline(), capHasArt) { calls++; drawKey(canvas) }
        return calls
    }

    @Test
    fun `a key with cap art draws the cap at rest and again shifted, one without draws it once`() {
        // Holo's cap is a bare glyph: drawn twice it showed doubled while the well faded out under it,
        // and 20% brighter until the snap-back ended.
        assertEquals(2, drawCalls(PointF(60f, 0f), capHasArt = true))
        assertEquals(2, drawCalls(PointF(0f, -30f), capHasArt = true))
        assertEquals(1, drawCalls(PointF(60f, 0f), capHasArt = false))
        assertEquals(1, drawCalls(PointF(0.5f, 0f), capHasArt = false))
        assertEquals(1, drawCalls(PointF(0f, 30f), capHasArt = false))
    }

    @Test
    fun `a key a hair from home is only the key at rest`() {
        // No well and no second cap yet: just the cap at rest, drawn once.
        assertEquals(1, drawCalls(PointF(0.0001f, 0f), capHasArt = true))
        assertEquals(1, drawCalls(PointF(0f, -0.0001f), capHasArt = true))
    }

    /** A cap with a translucent bright row along its top edge, half outside the outline: two caps drawn on
     *  one another double that row. */
    private fun drawRimmedKey(canvas: Canvas) {
        drawKey(canvas)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = Color.argb(120, 255, 255, 255)
        canvas.drawLine(60f, 40f, 340f, 40f, p)
    }

    private fun frame(offset: PointF): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = canvasOf(bmp)
        val f = fx()
        f.onDrag(offset.x.toDouble(), offset.y.toDouble(), ",", armed = false)
        f.drawSliding(canvas, 1f, offset, outline(), capHasArt = true) { drawRimmedKey(canvas) }
        return bmp
    }

    private fun maxDiff(a: Bitmap, b: Bitmap): Int {
        var m = 0
        for (y in 0 until h) for (x in 0 until w) {
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            m = maxOf(m, kotlin.math.abs(Color.red(p) - Color.red(q)), kotlin.math.abs(Color.green(p) - Color.green(q)), kotlin.math.abs(Color.blue(p) - Color.blue(q)))
        }
        return m
    }

    @Test
    fun `the sliding key fades into the key at rest instead of landing on it at full strength`() {
        val rest = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { drawRimmedKey(canvasOf(it)) }
        // 3px out, the full sliding key; the doubled rim row is there to see.
        assertTrue("fully slid: rim doubled", maxDiff(rest, frame(PointF(3f, 0f))) > 40)
        // Each step nearer home is nearer the key at rest, monotonically, down to nothing.
        var prev = Int.MAX_VALUE
        for (px in listOf(1f, 0.7f, 0.4f, 0.2f, 0.1f, 0.03f, 0.005f)) {
            val d = maxDiff(rest, frame(PointF(px, 0f)))
            assertTrue("offset $px: $d is no nearer home than $prev", d <= prev)
            prev = d
        }
        assertTrue("a hair from home the last sliding frame is the home frame ($prev)", prev <= 2)
    }

    @Test
    fun `without cap art the well fills the whole outline and fades out as the cap comes home`() {
        fun wellAt(off: Float): Int {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = canvasOf(bmp)
            val f = fx()
            f.onDrag(off.toDouble(), 0.0, ",", armed = false)
            f.drawSliding(canvas, 1f, PointF(off, 0f), outline(), capHasArt = false) { }
            return px(bmp, 300, 60)
        }
        assertEquals(accent, wellAt(60f))
        assertEquals(accent, wellAt(10f))
        val nearlyHome = wellAt(2f)
        assertTrue("2px from home the box is mostly faded: ${Integer.toHexString(nearlyHome)}", Color.blue(nearlyHome) < Color.blue(accent) / 2 + 40)
        assertTrue("home, nothing of the box is left", Color.blue(wellAt(0.01f)) < 16)
    }
}
