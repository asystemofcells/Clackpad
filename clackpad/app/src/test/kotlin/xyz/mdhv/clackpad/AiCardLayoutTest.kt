package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * The AI tab's tone cards are the user's Figma design (round 22 / item A): gradient card, 5 %
 * ghost watermark clipped by its rounded corners, a path icon, an Inter Light label, all scaled by
 * one factor (card height / 396). This is the LAYOUT guard (the ghost's opacity, with a "last
 * alpha wins" emulation of the phone, is [AiCardGhostTest]'s; the numbers are
 * [ToolsTabAiMathTest]'s; the match against the user's render is [AiCardDesignRenderTest]'s).
 *
 * It fails if, at any size the panel can hand the tab: an icon meets its label or leaves its card;
 * the padlock lands on either; a label is cut off or wider than its box; two tones show the same
 * glyph or the same label; anything but the clipped ghost is painted outside a card (the old bug
 * was a watermark taller than its card, over its label); or a tone icon is a VectorDrawable again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiCardLayoutTest {

    private val eps = 0.001f

    // ── the arithmetic, over every glyph, card size and label ───────────

    @Test
    fun `icon, label and padlock never overlap or leave the card, at any card size`() {
        var n = 0
        for (g in AiGlyph.values()) for (h in listOf(90f, 150f, 200f, 297f, 352f, 396f, 438f, 540f)) {
            // the design's own width, and a narrower and a wider card (the user's render squeezes four into 1225 px)
            for (wFactor in listOf(0.70f, AiCardMath.ASPECT, 0.9f, 1.3f)) for (textW in listOf(40f, 200f, 99999f)) for (locked in listOf(false, true)) {
                val w = h * wFactor
                val card = AiCardMath.Box(0f, 0f, w, h)
                val p = AiCardMath.cardParts(w, h, g, textW * h / 396f, locked)
                val what = "$g ${w}x$h text=$textW locked=$locked"
                assertTrue("$what: icon ${p.icon} leaves the card", p.icon.inside(card, eps))
                assertTrue("$what: label ${p.label} leaves the card", p.label.inside(card, eps))
                assertTrue("$what: icon ${p.icon} meets label ${p.label}", !p.icon.intersects(p.label))
                assertTrue("$what: the icon is above the label", p.icon.bottom <= p.label.top + eps)
                assertTrue("$what: label wider than its box", p.label.width <= AiCardMath.labelMaxWidth(h) + eps)
                assertEquals("$what: label is its 44-spec-px line", 44f * h / 396f, p.label.height, eps)
                if (locked) {
                    val lk = p.lock!!
                    assertTrue("$what: lock leaves the card", lk.inside(card, eps))
                    assertTrue("$what: lock meets icon", !lk.intersects(p.icon))
                    assertTrue("$what: lock meets label", !lk.intersects(p.label))
                } else assertNull("$what: padlock on an unlocked card", p.lock)
                n++
            }
        }
        assertTrue("checked $n parts", n >= 900)
    }

    /** The glyph's real ink in glyph units, measured by drawing it at 8x and taking the pixels over half covered. */
    private fun measuredInk(g: AiGlyph): RectF {
        val k = 8f; val off = 24f
        val size = (130 * k).toInt()
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        AiToneArt.draw(Canvas(b), g, off * k, off * k, k, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        var x0 = size; var y0 = size; var x1 = -1; var y1 = -1
        for (y in 0 until size) for (x in 0 until size) if (Color.alpha(b.getPixel(x, y)) > 128) { x0 = minOf(x0, x); y0 = minOf(y0, y); x1 = maxOf(x1, x); y1 = maxOf(y1, y) }
        return RectF(x0 / k - off, y0 / k - off, (x1 + 1) / k - off, (y1 + 1) / k - off)
    }

    @Test
    fun `every glyph's real ink is its declared ink, which lies inside the 80-unit ring box`() {
        for (g in AiGlyph.values()) {
            val b = measuredInk(g)
            assertTrue("$g measured ink $b is not the declared [${g.inkL},${g.inkT},${g.inkR},${g.inkB}]",
                Math.abs(b.left - g.inkL) <= 0.5f && Math.abs(b.top - g.inkT) <= 0.5f && Math.abs(b.right - g.inkR) <= 0.5f && Math.abs(b.bottom - g.inkB) <= 0.5f)
            // the ring box is 73.84 wide, the stroke 6.15 on top of it: 79.99; only the undo arrow-head reaches further, to the left
            assertTrue("$g ink ${g.inkR}", g.inkR <= AiCardMath.ICON_BOX + AiCardMath.STROKE / 2f + 0.01f)
            assertTrue("$g ink ${g.inkB}", g.inkB <= AiCardMath.ICON_BOX + AiCardMath.STROKE / 2f + 0.01f)
            if (g != AiGlyph.REPHRASE) assertTrue("$g ink ${g.inkL}", g.inkL >= -AiCardMath.STROKE / 2f - 0.01f)
        }
    }

    @Test
    fun `the five glyphs are five different shapes`() {
        val size = 96
        val bmps = AiGlyph.values().map { g ->
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            AiToneArt.draw(c, g, 10f, 10f, 1f, paint)
            b
        }
        fun ink(b: Bitmap): Int { var n = 0; for (y in 0 until size) for (x in 0 until size) if (Color.alpha(b.getPixel(x, y)) > 128) n++; return n }
        for ((i, b) in bmps.withIndex()) assertTrue("${AiGlyph.values()[i]} draws ${ink(b)} px", ink(b) in 400..6000)
        for (i in bmps.indices) for (j in i + 1 until bmps.size) {
            var differ = 0
            for (y in 0 until size) for (x in 0 until size) if (Math.abs(Color.alpha(bmps[i].getPixel(x, y)) - Color.alpha(bmps[j].getPixel(x, y))) > 128) differ++
            assertTrue("${AiGlyph.values()[i]} and ${AiGlyph.values()[j]} differ in only $differ px", differ > 500)
        }
    }

    @Test
    fun `the tones show four of the user's glyphs in the order of their render, and the grammar mark`() {
        assertEquals(
            listOf(AiGlyph.REPHRASE, AiGlyph.SHORTEN, AiGlyph.FORMAL, AiGlyph.CASUAL, AiGlyph.GRAMMAR),
            AiTabView.TONES.map { it.third },
        )
        assertEquals(listOf("Rephrase", "Shorten", "Formal", "Casual", "Fix grammar"), AiTabView.TONES.map { it.second })
        assertEquals(5, AiTabView.TONES.map { it.second }.toSet().size)
        assertEquals(5, AiTabView.TONES.map { it.third }.toSet().size)
    }

    // ── the real view, at the sizes the panel gives it ──────────────────

    /** (width du, height du, what it is) — scale is applied on top, so the view's px size is du x scale. */
    private val bodies = listOf(
        Triple(1637f, 650f, "portrait phone, bottom nav"),
        Triple(1637f, 586f, "portrait phone at 1215 px (xxhdpi), bottom nav"),
        Triple(1637f, 551f, "portrait, Compact key size"),
        Triple(1637f, 500f, "short portrait body"),
        Triple(1637f - ToolsNavLayout.VSCROLL_W, 864f, "portrait, side nav column"),
        Triple(LandportLayout.LW - ToolsNavLayout.VSCROLL_W, 455f, "landscape board, side column"),
        Triple(1637f - ToolsNavLayout.VSCROLL_W, 380f, "very short body"),
    )

    private fun view(host: ToolsHost, duW: Float, duH: Float, scale: Float): AiTabView {
        ToolsTabAi.register()
        val v = AiTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, scale))
        val w = (duW * scale).roundToInt()
        val h = (duH * scale).roundToInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        return v
    }

    private val hosts = listOf(
        "free" to FakeToolsHost(proUnlocked = false),
        "pro" to FakeToolsHost(proUnlocked = true),
        "pro, no model" to FakeToolsHost(proUnlocked = true, aiAvailable = false),
        "a long target language" to FakeToolsHost(proUnlocked = false, translateTarget = "Chinese (Traditional, Hong Kong)"),
    )

    @Test
    fun `on the real view no icon meets its label or leaves its card, free or Pro, at every size`() {
        var cards = 0
        for ((hostName, host) in hosts) for ((duW, duH, bodyName) in bodies) for (scale in listOf(0.742f, 0.412f, 0.84f)) {
            val probes = view(host, duW, duH, scale).cardProbesForTest()
            assertTrue("$hostName / $bodyName: has a Translate chip", probes.any { it.row == "translate" })
            for (c in probes.filter { it.row == "tone" }) {
                val what = "$hostName / $bodyName @${scale}x / #${c.index} '${c.label}' box ${c.box.width()}x${c.box.height()}"
                val boxLocal = AiCardMath.Box(0f, 0f, c.box.width(), c.box.height())
                val p = c.parts!!
                assertTrue("$what: icon ${p.icon} leaves the card", p.icon.inside(boxLocal, eps))
                assertTrue("$what: label ${p.label} leaves the card", p.label.inside(boxLocal, eps))
                assertTrue("$what: icon meets label", !p.icon.intersects(p.label))
                p.lock?.let { lk ->
                    assertTrue("$what: lock leaves the card", lk.inside(boxLocal, eps))
                    assertTrue("$what: lock meets the icon/label", !lk.intersects(p.icon) && !lk.intersects(p.label))
                }
                assertEquals("$what: padlock iff free", hostName == "free" || hostName == "a long target language", p.lock != null)
                // the card keeps the design's aspect, at one uniform scale
                assertEquals("$what: aspect", AiCardMath.ASPECT, c.box.width() / c.box.height(), 0.002f)
                cards++
            }
        }
        assertTrue("checked $cards cards", cards > 200)
    }

    @Test
    fun `each card carries its own tone label and its own glyph, never a repeat`() {
        for ((hostName, host) in hosts.filter { it.second.capabilities.aiAvailable || !it.second.proUnlocked }) {
            val probes = view(host, 1637f, 586f, 0.742f).cardProbesForTest().filter { it.row == "tone" }
            assertEquals("$hostName: five cards", 5, probes.size)
            assertEquals(listOf("Rephrase", "Shorten", "Formal", "Casual", "Fix grammar"), probes.map { it.label })
            assertEquals(5, probes.map { it.glyph }.toSet().size)
        }
    }

    // ── what is drawn: the cards' parts, and nothing outside them ───────

    private fun drawn(v: AiTabView): Bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    /** Anti-aliasing leaves a faint tail (alpha 1-3 of 255) one pixel past a card's edge; the ghost, spilling, would be alpha 13. */
    private val FRINGE = 8

    private fun alpha(b: Bitmap, x: Int, y: Int): Int = if (x in 0 until b.width && y in 0 until b.height) Color.alpha(b.getPixel(x, y)) else 0

    /** How many pixels in x0..x1 / y0..y1 are painted at all, and where the first one is (for the message). */
    private fun painted(b: Bitmap, xs: IntRange, ys: IntRange): Pair<Int, String> {
        var n = 0; var first = "-"
        for (y in ys) for (x in xs) if (alpha(b, x, y) > FRINGE) { if (n == 0) first = "($x,$y)=${Integer.toHexString(b.getPixel(x, y))}"; n++ }
        return n to first
    }

    @Test
    fun `nothing is painted between cards, above or below the row, or past a card's rounded corners - the ghost is clipped`() {
        val scale = 0.742f
        for ((hostName, host) in hosts.take(2)) for ((duW, duH, bodyName) in bodies.take(6)) {
            val v = view(host, duW, duH, scale)
            val bmp = drawn(v)
            val content = v.resolveContent(duW, duH) as AiTabView.Content.Cards
            val l = content.layout
            val what = "$hostName / $bodyName"
            fun px(d: Float) = (d * scale).roundToInt()
            // "strictly after" / "strictly before" an edge, a whole pixel clear of its anti-aliasing
            fun after(d: Float) = Math.ceil((d * scale).toDouble()).toInt() + 1
            fun before(d: Float) = Math.floor((d * scale).toDouble()).toInt() - 2
            val top = after(l.rowTop); val bottom = before(l.rowBottom)
            // the gaps between neighbouring cards, over the cards' whole height
            for (i in 0 until l.cards.size - 1) {
                val x0 = after(l.cards[i].right); val x1 = before(l.cards[i + 1].left)
                if (x1 < x0 || x0 >= bmp.width) continue
                val (stray, first) = painted(bmp, x0..minOf(x1, bmp.width - 1), top..bottom)
                assertEquals("$what: $stray painted pixels in the gap after card $i, first at $first (gap x $x0..$x1, rows $top..$bottom)", 0, stray)
            }
            // the strip between the chip and the cards
            painted(bmp, 0 until bmp.width, after(l.chip.bottom)..before(l.rowTop)).let { (n, f) -> assertEquals("$what: $n painted pixels between the chip and the cards, first at $f", 0, n) }
            // under the cards (past the Pro hint's strip when there is one), to the bottom of the tab
            val under = if (l.hint != null) after(l.hint!!.bottom) else after(l.rowBottom)
            painted(bmp, 0 until bmp.width, under until bmp.height).let { (n, f) -> assertEquals("$what: $n painted pixels under the cards, first at $f", 0, n) }
            // left of the first card, and right of the last when the row fits
            painted(bmp, 0..before(l.cards.first().left), top..bottom).let { (n, f) -> assertEquals("$what: $n painted pixels left of the first card, first at $f", 0, n) }
            if (l.maxScroll == 0f) {
                painted(bmp, after(l.cards.last().right) until bmp.width, top..bottom).let { (n, f) -> assertEquals("$what: $n painted pixels right of the last card, first at $f", 0, n) }
            }
            // a card's four extreme corner pixels are outside its rounded corner: nothing there
            for (c in l.cards) {
                if (px(c.right) >= bmp.width) continue
                for ((cx, cy) in listOf(px(c.left) to px(c.top), px(c.right) - 1 to px(c.top), px(c.left) to px(c.bottom) - 1, px(c.right) - 1 to px(c.bottom) - 1)) {
                    assertTrue("$what: corner pixel ($cx,$cy) alpha=${alpha(bmp, cx, cy)}", alpha(bmp, cx, cy) <= 10)
                }
            }
        }
    }

    @Test
    fun `the labels on the five cards are five different words, and each is drawn where its line box is`() {
        val scale = 0.742f
        val host = FakeToolsHost(proUnlocked = true)
        val v = view(host, 1637f, 586f, scale)
        val bmp = drawn(v)
        val probes = v.cardProbesForTest().filter { it.row == "tone" && it.box.right * scale <= bmp.width }
        assertTrue(probes.size >= 4)
        val regions = probes.map { c ->
            val p = c.parts!!
            // the label's line box in px, the whole card width (so a label drawn off its centre shows up)
            val x0 = ((c.box.left) * scale).roundToInt(); val x1 = (c.box.right * scale).roundToInt()
            val y0 = ((c.box.top + p.label.top) * scale).roundToInt(); val y1 = ((c.box.top + p.label.bottom) * scale).roundToInt()
            // ink: every pixel clearly brighter than the card's own fill
            val ink = ArrayList<Pair<Int, Int>>()
            for (y in y0 until y1) for (x in x0 until x1) { val col = bmp.getPixel(x, y); if (Color.red(col) > 120) ink += (x - x0) to (y - y0) }
            Triple(ink, x0, y0)
        }
        for ((i, r) in regions.withIndex()) {
            assertTrue("card $i's label drew ${r.first.size} ink px", r.first.size > 300)
            // the ink lies within the label's box (as wide as the text, centred on the card)
            val p = probes[i].parts!!
            val lo = ((probes[i].box.left + p.label.left) * scale).roundToInt() - 3 - r.second
            val hi = ((probes[i].box.left + p.label.right) * scale).roundToInt() + 3 - r.second
            assertTrue("card $i's label ink [${r.first.minOf { it.first }}..${r.first.maxOf { it.first }}] is outside its box [$lo..$hi]", r.first.all { it.first in lo..hi })
        }
        for (i in regions.indices) for (j in i + 1 until regions.size) {
            assertTrue("cards $i and $j show the same label ink", regions[i].first.toSet() != regions[j].first.toSet())
        }
    }

    @Test
    fun `no tone icon is a VectorDrawable - the cache holds only the translate icon`() {
        // A vector drawable's alpha lives in a native tree every copy of a resource shares (see AiToneArt);
        // the cards draw paths, so the only drawable the tab ever loads is the Translate chip's.
        val v = view(FakeToolsHost(proUnlocked = false), 1637f, 586f, 0.742f)
        drawn(v)
        val f = AiTabView::class.java.getDeclaredField("iconCache").also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val cache = f.get(v) as HashMap<Long, android.graphics.drawable.Drawable?>
        for (key in cache.keys) assertEquals("only the translate icon is a drawable", R.drawable.ic_tools_ai_translate, (key ushr 32).toInt())
        assertFalse("the translate icon is not drawn at a ghost alpha", cache.keys.any { (it and 0xFFFFFFFFL).toInt() ushr 24 in 1..200 })
    }

    @Test
    fun `the label face is the bundled Inter Light`() {
        ToolsTabAi.register()
        AiCardFonts.label(RuntimeEnvironment.getApplication())
        assertTrue("Inter Light should load from assets/${AiCardFonts.ASSET}", AiCardFonts.usingInter)
    }
}
