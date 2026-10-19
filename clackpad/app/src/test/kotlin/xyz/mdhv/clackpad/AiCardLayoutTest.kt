package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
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
 * "The ai section is messed up again": the tone cards' big pale watermark icons came out LARGER
 * than the card and drawn over the labels, with a small duplicate icon floating above. Each card
 * is now exactly: a small padlock badge top-right (locked), ONE icon sized to fit inside the card
 * (never past 45 % of its height), the label under it, nothing overlapping, nothing cropped.
 *
 * This is the guard: it fails if any icon rect meets its label rect, or leaves its card, at any
 * size the panel can hand the tab; and if anything but the card's own parts is drawn on a card.
 * ([AiCardMath.cardParts]'s note explains why no software render ever showed the bug.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiCardLayoutTest {

    private val eps = 0.001f

    // ── the arithmetic, over every card size and label ───────────────────

    private fun check(what: String, w: Float, h: Float, textW: Float, labelH: Float, locked: Boolean): AiCardMath.CardParts {
        val card = AiCardMath.Box(0f, 0f, w, h)
        val p = AiCardMath.cardParts(w, h, textW, labelH, locked)
        assertTrue("$what: label $p leaves the card", p.label.inside(card))
        assertEquals("$what: the label is one line, its own height", labelH, p.label.height, eps)
        p.icon?.let { ic ->
            assertTrue("$what: icon $ic leaves the card", ic.inside(card))
            assertEquals("$what: the icon is square", ic.width, ic.height, eps)
            assertTrue("$what: icon ${ic.height} is past the ${AiCardMath.ICON_MAX} du cap", ic.height <= AiCardMath.ICON_MAX + eps)
            assertTrue("$what: icon ${ic.height} is past 45 % of the card's $h", ic.height <= AiCardMath.ICON_MAX_FRAC * h + eps)
            assertTrue("$what: icon $ic meets label ${p.label}", !ic.intersects(p.label))
            assertTrue("$what: icon/label gap ${p.label.top - ic.bottom} is under ${AiCardMath.CONTENT_GAP_MIN}",
                p.label.top - ic.bottom >= AiCardMath.CONTENT_GAP_MIN - eps)
            assertTrue("$what: icon ${ic.top} is not in the upper part (label ${p.label.top})", ic.bottom <= p.label.top)
            assertEquals("$what: icon is centred across the card", w / 2f, (ic.left + ic.right) / 2f, eps)
        }
        p.lock?.let { lk ->
            assertTrue("$what: lock $lk leaves the card", lk.inside(card))
            assertTrue("$what: lock meets the icon", p.icon == null || !lk.intersects(p.icon))
            assertTrue("$what: lock meets the label", !lk.intersects(p.label))
            assertEquals("$what: lock sits in the top-right corner", w - AiCardMath.LOCK_INSET, lk.right, eps)
        }
        if (!locked) assertNull("$what: no badge on an unlocked card", p.lock)
        return p
    }

    @Test
    fun `icon, label and padlock never overlap or leave the card, at any card size`() {
        for (w in listOf(340f, 410f, 700f, 1387f, 1577f, 2900f)) {
            var h = 70f
            while (h <= 520f) {
                for (labelH in listOf(55f, 61f, 70f)) {
                    for (textW in listOf(80f, 250f, 340f, 5000f)) {
                        for (locked in listOf(false, true)) {
                            check("w=$w h=$h label=$labelH text=$textW locked=$locked", w, h, textW, labelH, locked)
                        }
                    }
                }
                h += 3f
            }
        }
    }

    @Test
    fun `every card at least minCardH tall keeps its icon and its padlock`() {
        for (labelH in listOf(55f, 61f, 70f)) {
            val min = AiCardMath.minCardH(labelH)
            var h = min
            while (h <= 600f) {
                for (w in listOf(340f, 1577f)) {
                    val p = check("w=$w h=$h label=$labelH", w, h, 340f, labelH, locked = true)
                    assertNotNull("icon at h=$h", p.icon)
                    assertNotNull("padlock at h=$h", p.lock)
                }
                h += 1f
            }
        }
    }

    @Test
    fun `a roomy card keeps the reference look - 98 du icon, 46 du gap, block centred`() {
        val p = AiCardMath.cardParts(340f, 300f, 200f, 61f, locked = false)
        assertEquals(98f, p.icon!!.height, eps)
        assertEquals(46f, p.label.top - p.icon!!.bottom, eps)
        assertEquals("centred", (300f - (98f + 46f + 61f)) / 2f, p.icon!!.top, eps)
    }

    @Test
    fun `a short card shrinks the gap first, then the icon, and drops the icon before it would overlap`() {
        val gapClosed = AiCardMath.cardParts(340f, 210f, 200f, 61f, locked = false)
        assertEquals("icon holds its size while the gap gives", 94.5f, gapClosed.icon!!.height, eps)
        val shrunk = AiCardMath.cardParts(340f, 171.5f, 200f, 61f, locked = true) // the landscape board's cards
        assertTrue(shrunk.icon!!.height in 60f..80f)
        assertEquals(AiCardMath.CONTENT_GAP_MIN, shrunk.label.top - shrunk.icon!!.bottom, eps)
        val tiny = AiCardMath.cardParts(340f, 100f, 200f, 61f, locked = false)
        assertNull("no room for an icon beside the label: the label stands alone", tiny.icon)
        assertEquals((100f - 61f) / 2f, tiny.label.top, eps)
    }

    // ── the real view, at the sizes the panel gives it ──────────────────

    /** (width du, height du, what it is) — scale is applied on top, so the view's px size is du x scale. */
    private val bodies = listOf(
        Triple(1637f, 650f, "portrait phone, bottom nav"),
        Triple(1637f, 551f, "portrait, Compact key size"),
        Triple(1637f, 500f, "short portrait body (Pro hint dropped)"),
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

    @Test
    fun `on the real view no icon meets its label or leaves its card, free or Pro, at every size`() {
        val hosts = listOf(
            "free" to FakeToolsHost(proUnlocked = false),
            "pro" to FakeToolsHost(proUnlocked = true),
            "pro, no model" to FakeToolsHost(proUnlocked = true, aiAvailable = false),
            "a long target language" to FakeToolsHost(proUnlocked = false, translateTarget = "Chinese (Traditional, Hong Kong)"),
        )
        var cards = 0
        for ((hostName, host) in hosts) for ((duW, duH, bodyName) in bodies) for (scale in listOf(0.742f, 0.412f, 0.84f)) {
            val probes = view(host, duW, duH, scale).cardProbesForTest()
            assertTrue("$hostName / $bodyName: has cards", probes.isNotEmpty())
            for (c in probes) {
                val what = "$hostName / $bodyName @${scale}x / ${c.row}#${c.index} '${c.label}' box ${c.box.width()}x${c.box.height()}"
                val boxLocal = AiCardMath.Box(0f, 0f, c.box.width(), c.box.height())
                val p = c.layout.parts
                assertTrue("$what: one line", c.layout.label.lineCount == 1)
                assertTrue("$what: label ${p.label} leaves the card", p.label.inside(boxLocal))
                p.icon?.let {
                    assertTrue("$what: icon $it leaves the card", it.inside(boxLocal))
                    assertTrue("$what: icon meets label", !it.intersects(p.label))
                    assertTrue("$what: icon ${it.height} past 45 % of ${c.box.height()}", it.height <= 0.45f * c.box.height() + eps)
                }
                p.lock?.let { lk ->
                    assertTrue("$what: lock leaves the card", lk.inside(boxLocal))
                    assertTrue("$what: lock meets the icon/label", (p.icon == null || !lk.intersects(p.icon)) && !lk.intersects(p.label))
                }
                // where the card is tall enough for everything, nothing may have been dropped
                if (c.box.height() >= AiCardMath.minCardH(c.layout.label.height.toFloat())) {
                    assertNotNull("$what: icon dropped from a card with room", p.icon)
                    if (c.row == "tone" && hostName == "free") assertNotNull("$what: padlock dropped", p.lock)
                }
                cards++
            }
        }
        assertTrue("checked $cards cards", cards > 200)
    }

    // ── what is drawn on a card: its parts, and nothing else ───────────

    private val cardBg = 0xFF1B1B1F.toInt()

    @Test
    fun `nothing but the icon, the label and the padlock is drawn on a card - no watermark copy`() {
        val scale = 0.742f
        for (proUnlocked in listOf(false, true)) for ((duW, duH, bodyName) in bodies.take(5)) {
            val v = view(FakeToolsHost(proUnlocked = proUnlocked), duW, duH, scale)
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            for (c in v.cardProbesForTest()) {
                val parts = c.layout.parts
                // the card's inside, clear of the rounded corners
                val r = 30f
                val inner = android.graphics.RectF(c.box.left + r, c.box.top + r, c.box.right - r, c.box.bottom - r)
                val own = ArrayList<android.graphics.RectF>()
                fun add(b: AiCardMath.Box?, pad: Float = 3f) {
                    if (b != null) own += android.graphics.RectF(c.box.left + b.left - pad, c.box.top + b.top - pad, c.box.left + b.right + pad, c.box.top + b.bottom + pad)
                }
                add(parts.icon); add(parts.label); add(parts.lock)
                if (c.row == "translate") own += android.graphics.RectF(c.box.right - 300f, c.box.top, c.box.right, c.box.top + 100f) // CHANGE ›
                // the label's StaticLayout is as wide as the card less its padding; its ink is within `label`
                var stray = 0
                var firstStray: String? = null
                // (the last tone card runs off the right edge: that part is the scroll's, not the card's)
                val x0 = (inner.left * scale).roundToInt(); val x1 = minOf((inner.right * scale).roundToInt(), bmp.width)
                val y0 = (inner.top * scale).roundToInt(); val y1 = minOf((inner.bottom * scale).roundToInt(), bmp.height)
                for (y in y0 until y1) for (x in x0 until x1) {
                    val duX = x / scale; val duY = y / scale
                    if (own.any { it.contains(duX, duY) }) continue
                    if (bmp.getPixel(x, y) != cardBg) {
                        stray++
                        if (firstStray == null) firstStray = "($x,$y) = ${Integer.toHexString(bmp.getPixel(x, y))}"
                    }
                }
                assertEquals("proUnlocked=$proUnlocked / $bodyName / ${c.row}#${c.index}: $stray pixels of something else on the card, first at $firstStray", 0, stray)
            }
        }
    }

    @Test
    fun `an icon is never drawn at two different alphas from one drawable`() {
        // On a hardware canvas a vector drawable's alpha is read when the frame renders, from a tree
        // every copy of the resource shares: so every (icon, colour+alpha) must be its own mutated
        // drawable, set up once — else the faint copy draws as bold as the real one on a phone.
        val v = view(FakeToolsHost(proUnlocked = false), 1637f, 650f, 0.742f)
        v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))
        val f = AiTabView::class.java.getDeclaredField("iconCache").also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val cache = f.get(v) as HashMap<Long, android.graphics.drawable.Drawable?>
        assertTrue("the six card icons are cached", cache.size >= 6)
        val seen = ArrayList<android.graphics.drawable.Drawable>()
        for ((key, dw) in cache) {
            dw!!
            assertEquals("alpha of ${java.lang.Long.toHexString(key)}", (key and 0xFFFFFFFFL).toInt() ushr 24, dw.alpha)
            for (o in seen) assertNotSame("two cache entries share one drawable", o, dw)
            seen += dw
        }
        // and the locked icons really are the 70 % ones — one icon per card, nothing at 5.5 %
        assertFalse("a watermark-alpha icon is still cached", cache.keys.any { (it and 0xFFFFFFFFL).toInt() ushr 24 in 1..40 })
    }
}
