package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * THE DESIGN MATCH (round 22 / item A): the four tone cards rendered by the native painter at the
 * geometry of the user's own render `ee82d7bb-image.png` (1225 px wide, four 276 x 396 cards at x
 * 28 / 326 / 624 / 922, y 32; scale 1, so spec px = device px) and measured against it: card rect and
 * corner, gradient end colours, icon ink box and shape, label box and shape, ghost extent, shape and
 * opacity.
 *
 * The reference is `src/test/resources/design/ai_cards_ref.png`, cut from the user's render by
 * `scripts/make_ai_cards_ref.py`: the four icon crops, the label crop and the four ghost masks as
 * grey levels (19 KB), so these checks run in every unit-test pass and need neither the original
 * image nor a device. The user's render left each icon and label where the 298-wide Figma frame had
 * them, i.e. 11 spec px right of the middle of its 276-wide card; the shipped cards CENTRE them, so
 * this test draws with that 11-px shift ([AiCardMath.cardParts]'s `shiftSpec`) to compare like with
 * like. (The shipped, centred look is what the other render tests show.)
 *
 * Gated like the other renders (`-Dskinparity=1`), it also writes the 1225 x 614 picture to
 * `build/device-parity/ai_cards_spec_geometry.png` for a side-by-side and a difference heat-map.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiCardDesignRenderTest {

    private val cardX = intArrayOf(28, 326, 624, 922)
    private val cardY = 32
    private val cw = 276
    private val ch = 396
    private val glyphs = listOf(AiGlyph.REPHRASE, AiGlyph.SHORTEN, AiGlyph.FORMAL, AiGlyph.CASUAL)
    private val shift = (AiCardMath.FRAME_W - cw) / 2f

    private fun renderCards(): Bitmap {
        val bmp = Bitmap.createBitmap(1225, 614, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val painter = AiToneCardPainter(RuntimeEnvironment.getApplication())
        for (i in glyphs.indices) painter.draw(c, cardX[i].toFloat(), cardY.toFloat(), cw.toFloat(), ch.toFloat(), glyphs[i], "Rephrase", shiftSpec = shift)
        return bmp
    }

    private fun reference(): Bitmap {
        val s = javaClass.classLoader!!.getResourceAsStream("design/ai_cards_ref.png")
        assertNotNull("design/ai_cards_ref.png is a test resource", s)
        return BitmapFactory.decodeStream(s)
    }

    private fun lum(c: Int): Float = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3f

    /** The CSS gradient (#20202C -> #151618 over 414) at card row [y], per channel. */
    private fun fill(y: Int): FloatArray {
        val t = (y + 0.5f) / 414f
        fun m(a: Int, b: Int) = a + (b - a) * t
        val a = AiCardMath.GRADIENT_TOP; val b = AiCardMath.GRADIENT_BOTTOM
        return floatArrayOf(m(Color.red(a), Color.red(b)), m(Color.green(a), Color.green(b)), m(Color.blue(a), Color.blue(b)))
    }

    private class Mask(val w: Int, val h: Int, val on: BooleanArray) {
        fun count() = on.count { it }
        fun iou(o: Mask): Float {
            var i = 0; var u = 0
            for (k in on.indices) { if (on[k] && o.on[k]) i++; if (on[k] || o.on[k]) u++ }
            return if (u == 0) 1f else i.toFloat() / u
        }
        /** Bounding box of the rows and columns holding at least [min] marked pixels (one stray pixel is noise, not extent). */
        fun bbox(min: Int = 3): IntArray {
            val rows = IntArray(h); val cols = IntArray(w)
            for (y in 0 until h) for (x in 0 until w) if (on[y * w + x]) { rows[y]++; cols[x]++ }
            return intArrayOf(cols.indexOfFirst { it >= min }, rows.indexOfFirst { it >= min }, cols.indexOfLast { it >= min }, rows.indexOfLast { it >= min })
        }
    }

    private fun mask(b: Bitmap, x0: Int, y0: Int, w: Int, h: Int, thr: Float): Mask {
        val on = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) on[y * w + x] = lum(b.getPixel(x0 + x, y0 + y)) > thr
        return Mask(w, h, on)
    }

    /** Native card [i]'s ghost mask, cut the same way the reference was: the step over the gradient, 5.7..20, away from the bright ink. */
    private fun ghostMask(b: Bitmap, i: Int): Pair<Mask, List<Float>> {
        val dl = Array(ch) { y -> FloatArray(cw) { x ->
            val f = fill(y); val p = b.getPixel(cardX[i] + x, cardY + y)
            (Color.red(p) + Color.green(p) + Color.blue(p)) / 3f - (f[0] + f[1] + f[2]) / 3f
        } }
        val bright = Array(ch) { y -> BooleanArray(cw) { x -> dl[y][x] >= 20f || dl[y][x] < -2f } }
        val on = BooleanArray(cw * ch); val levels = ArrayList<Float>()
        for (y in 0 until ch) for (x in 0 until cw) {
            if (dl[y][x] <= 5.7f || dl[y][x] >= 20f) continue
            var nearBright = false
            loop@ for (dy in -3..3) for (dx in -3..3) { val yy = y + dy; val xx = x + dx; if (yy in 0 until ch && xx in 0 until cw && bright[yy][xx]) { nearBright = true; break@loop } }
            if (!nearBright) { on[y * cw + x] = true; levels += dl[y][x] }
        }
        return Mask(cw, ch, on) to levels
    }

    @Test
    fun `native cards at the geometry of the user's render match it - card, gradient, icons, label, ghost`() {
        val native = renderCards()
        val ref = reference()
        val report = StringBuilder()
        val failures = ArrayList<String>()
        fun chk(ok: Boolean, msg: () -> String) { if (!ok) failures += msg() }
        fun near(a: Int, b: Int, tol: Int) = Math.abs(a - b) <= tol

        for (i in glyphs.indices) {
            val x0 = cardX[i]
            val what = "card ${i + 1} (${glyphs[i]})"

            // ── card rect: 276 x 396, rounded 12; black all round ──
            chk(Color.alpha(native.getPixel(x0 + 138, cardY)) == 255 && lum(native.getPixel(x0 + 138, cardY)) > 20f) { "$what: card's first row" }
            chk(lum(native.getPixel(x0 + 138, cardY - 1)) < 0.5f) { "$what: row above the card is not the black page" }
            chk(lum(native.getPixel(x0 + 138, cardY + ch - 1)) > 15f) { "$what: last row" }
            chk(lum(native.getPixel(x0 + 138, cardY + ch)) < 0.5f) { "$what: row below is not the black page" }
            chk(lum(native.getPixel(x0, cardY + 200)) > 15f) { "$what: left column" }
            chk(lum(native.getPixel(x0 - 1, cardY + 200)) < 0.5f) { "$what: column left of the card" }
            chk(lum(native.getPixel(x0 + cw - 1, cardY + 20)) > 15f) { "$what: right column" }
            chk(lum(native.getPixel(x0 + cw, cardY + 20)) < 0.5f) { "$what: column right of the card" }
            // the 12-px corner: the corner pixel is outside the arc, (4,4) inside it, (12,0) on the edge
            chk(lum(native.getPixel(x0, cardY)) < 6f) { "$what: top-left corner pixel is not the page" }
            chk(lum(native.getPixel(x0 + 4, cardY + 4)) > 15f) { "$what: pixel (4,4) is not inside the arc" }
            chk(lum(native.getPixel(x0 + 12, cardY)) > 15f) { "$what: pixel (12,0) is not on the edge" }

            // ── gradient: #20202C at the top to ~#161719 at the bottom of the 396 frame (the 414 rect is clipped) ──
            var worst = 0f
            for (y in 4 until ch - 3 step 16) {
                val p = native.getPixel(x0 + 14, cardY + y)
                val f = fill(y)
                worst = maxOf(worst, Math.abs(Color.red(p) - f[0]), Math.abs(Color.green(p) - f[1]), Math.abs(Color.blue(p) - f[2]))
            }
            chk(worst <= 2.5f) { "$what: gradient off by $worst levels" }
            val top = native.getPixel(x0 + 14, cardY + 1); val bot = native.getPixel(x0 + 14, cardY + ch - 2)
            chk(near(Color.red(top), 0x20, 2) && near(Color.blue(top), 0x2C, 2)) { "$what: top colour ${Integer.toHexString(top)}" }
            chk(near(Color.red(bot), 0x16, 2) && near(Color.blue(bot), 0x19, 2)) { "$what: bottom colour ${Integer.toHexString(bot)} (a 414 gradient clipped at 396)" }

            // ── icon: ink mask (lum > 150) in the 100 x 100 crop at (88, 125) against the reference ──
            val iconN = mask(native, x0 + 88, cardY + 125, 100, 100, 150f)
            val iconR = mask(ref, i * 100, 0, 100, 100, 150f)
            val iou = iconN.iou(iconR)
            val bn = iconN.bbox(); val br = iconR.bbox()
            report.append("$what icon: IoU ${"%.3f".format(iou)} bbox native ${bn.toList()} ref ${br.toList()}\n")
            chk(iou >= 0.88f) { "$what: icon IoU $iou" }
            chk((0..3).all { near(bn[it], br[it], 1) }) { "$what: icon bbox ${bn.toList()} vs reference ${br.toList()}" }

            // ── ghost: shape, extent and opacity ──
            val (gN, levels) = ghostMask(native, i)
            val gR = mask(ref, i * 276, 100, 276, 396, 128f)
            val gi = gN.iou(gR)
            val gbn = gN.bbox(); val gbr = gR.bbox()
            val median = if (levels.isEmpty()) 0f else levels.sorted()[levels.size / 2]
            report.append("$what ghost: IoU ${"%.3f".format(gi)} bbox native ${gbn.toList()} ref ${gbr.toList()} px ${gN.count()}/${gR.count()} level $median\n")
            chk(gi >= 0.85f) { "$what: ghost IoU $gi" }
            chk((0..3).all { near(gbn[it], gbr[it], 3) }) { "$what: ghost bbox ${gbn.toList()} vs reference ${gbr.toList()}" }
            chk(Math.abs(gN.count() - gR.count()) <= gR.count() * 0.08f) { "$what: ghost area ${gN.count()} vs ${gR.count()}" }
            chk(Math.abs(median - 11.4f) <= 1.3f) { "$what: ghost opacity step $median (5 % of ~228 levels = 11.4)" }
        }

        // ── label: "Rephrase", Inter Light 39 px, +0.01 em: ink box and shape ──
        val labelR = mask(ref, 400, 0, 190, 54, 150f)
        for (i in glyphs.indices) {
            val labelN = mask(native, cardX[i] + 55, cardY + 322, 190, 54, 150f)
            val iou = labelN.iou(labelR)
            val bn = labelN.bbox(2); val br = labelR.bbox(2)
            report.append("card ${i + 1} label: IoU ${"%.3f".format(iou)} bbox native ${bn.toList()} ref ${br.toList()}\n")
            chk(iou >= 0.80f) { "card ${i + 1}: label IoU $iou (Inter Light on the user's render)" }
            chk((0..3).all { near(bn[it], br[it], 2) }) { "card ${i + 1}: label bbox ${bn.toList()} vs reference ${br.toList()}" }
        }

        println(report)
        if (System.getProperty("skinparity") != null) {
            val dir = File("build/device-parity").apply { mkdirs() }
            File(dir, "ai_cards_spec_geometry.png").outputStream().use { native.compress(Bitmap.CompressFormat.PNG, 100, it) }
            File(dir, "ai_cards_spec_geometry_report.txt").writeText(report.toString() + failures.joinToString("\n"))
        }
        assertTrue("design mismatches:\n" + failures.joinToString("\n") + "\n" + report, failures.isEmpty())
    }

    @Test
    fun `a card drawn on the centred layout has its icon and label on the card's middle`() {
        // the shipped look: shiftSpec = 0 centres the label on the card's middle (+1 spec px, the Figma box's own offset)
        val b = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.BLACK)
        AiToneCardPainter(RuntimeEnvironment.getApplication()).draw(c, 0f, 0f, 276f, 396f, AiGlyph.REPHRASE, "Rephrase")
        val label = mask(b, 0, 322, 276, 54, 150f).bbox()
        assertEquals("label ink centred on the card", 138f + 1f, (label[0] + label[2] + 1) / 2f, 3f)
        val icon = mask(b, 0, 125, 276, 100, 150f).bbox()
        // the undo arrow-head hangs 11 px left of the ring, so the ring (right edge) is what sits near the middle
        assertEquals("ring right edge", 138f - (149f - 110.16f - 73.84f - 3.08f), icon[2] + 1f, 2f)
    }
}
