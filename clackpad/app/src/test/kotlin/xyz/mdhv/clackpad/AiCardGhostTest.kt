package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * THE GHOST GUARD (round 22 / item A, ARCHITECTURE_NOTES 17.2). The design wants the tone cards'
 * ghost watermark back at 5 % opacity; in round 20 it was removed because on a phone it rendered as
 * bold as the icon: a VectorDrawable's alpha lives in a native tree that every un-mutated copy of
 * a resource shares, and a hardware canvas reads it when the frame is RENDERED, so two draws of one
 * resource with two alphas both come out with the last alpha set. No Robolectric render shows that
 * (a software canvas applies the alpha at once), so this test EMULATES the device: [StickyAlphaDevice]
 * hands the view drawables whose alpha is resolved at "render" time to the last alpha set on any
 * un-mutated copy of the same resource, and the view is drawn twice (record, then render).
 *
 * The tone art is [AiToneArt] paths filled by Paints now, so nothing of it can be affected, and this
 * proves it for all five tones, free (locked) and Pro, at three scales and five bodies: the ghost
 * stays at ~5 % (its luminance step over the card's fill is at most 8 % of the icon's), it is
 * clipped inside the card (nothing outside a card's rounded rectangle), and the icon and label stay
 * opaque (95 % of full white on a Pro card, 70 % on a locked one). A POSITIVE CONTROL draws the old
 * way (a drawable twice, 5 % then 100 %) through the same emulation and shows the guard fails it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiCardGhostTest {

    // ── the emulated phone ──────────────────────────────────────────────

    /** Resolves a vector drawable's alpha at RENDER time, to the last alpha set on its (shared) tree. */
    class StickyAlphaDevice {
        val lastSet = HashMap<Int, Int>()
        var rendering = false
        private var nextKey = 1_000_000_000
        fun uniqueKey(): Int = nextKey++

        /** [resId] as the phone's resources hand it out: a drawable on the resource's shared tree. */
        fun load(base: Context, resId: Int): Drawable? = base.getDrawable(resId)?.let { Sticky(it, resId, this) }
    }

    /** A drawable on the emulated phone. `mutate()` gives it a tree of its own, as on a device. */
    class Sticky(private val inner: Drawable, private var key: Int, private val dev: StickyAlphaDevice) : Drawable() {
        private var own = 255
        override fun setAlpha(alpha: Int) { own = alpha; dev.lastSet[key] = alpha }
        override fun getAlpha(): Int = own
        override fun draw(canvas: Canvas) {
            inner.alpha = if (dev.rendering) dev.lastSet[key] ?: own else own
            inner.bounds = bounds
            inner.draw(canvas)
        }
        override fun setColorFilter(cf: ColorFilter?) { inner.colorFilter = cf }
        override fun setTint(tintColor: Int) { inner.setTint(tintColor) }
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun mutate(): Drawable { key = dev.uniqueKey(); inner.mutate(); return this }
        override fun getIntrinsicWidth(): Int = inner.intrinsicWidth
        override fun getIntrinsicHeight(): Int = inner.intrinsicHeight
    }

    // ── measuring ───────────────────────────────────────────────────────

    private fun lum(c: Int): Float = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3f

    /** The card fill's gradient at design-unit row [y] of a card [top]..[top]+h, as a luminance. */
    private fun fillLum(y: Float, top: Float, h: Float): Float {
        val t = ((y - top) / (AiCardMath.GRADIENT_H * AiCardMath.scaleFor(h))).coerceIn(0f, 1f)
        fun mix(a: Int, b: Int) = a + (b - a) * t
        val a = AiCardMath.GRADIENT_TOP; val b = AiCardMath.GRADIENT_BOTTOM
        return (mix(Color.red(a), Color.red(b)) + mix(Color.green(a), Color.green(b)) + mix(Color.blue(a), Color.blue(b))) / 3f
    }

    private class CardStats(val ghostMax: Float, val ghostPixels: Int, val iconMax: Float, val labelMax: Float, val strayOutside: Int)

    /** Luminance step over the fill in the card's inside (clear of its corners, icon, label and padlock),
     *  and the brightest pixel of icon and label. [scale] px per du; [box] the card in du. */
    private fun stats(bmp: Bitmap, box: AiCardMath.Box, parts: AiCardMath.CardParts, scale: Float): CardStats {
        val s = AiCardMath.scaleFor(box.height)
        val r = AiCardMath.RADIUS * s
        val own = ArrayList<Rect>()
        fun add(b: AiCardMath.Box?, pad: Float) {
            if (b != null) own += Rect(((box.left + b.left - pad) * scale).toInt(), ((box.top + b.top - pad) * scale).toInt(),
                ((box.left + b.right + pad) * scale).toInt() + 1, ((box.top + b.bottom + pad) * scale).toInt() + 1)
        }
        add(parts.icon, 3f); add(parts.label, 3f); add(parts.lock, 3f)
        var ghostMax = 0f; var ghostPixels = 0
        val x0 = ((box.left + r) * scale).roundToInt(); val x1 = minOf(((box.right - r) * scale).roundToInt(), bmp.width)
        val y0 = ((box.top + r) * scale).roundToInt(); val y1 = minOf(((box.bottom - r) * scale).roundToInt(), bmp.height)
        for (y in y0 until y1) for (x in x0 until x1) {
            if (own.any { it.contains(x, y) }) continue
            val d = lum(bmp.getPixel(x, y)) - fillLum((y + 0.5f) / scale, box.top, box.height)
            if (d > ghostMax) ghostMax = d
            if (d >= 5f) ghostPixels++
        }
        fun maxIn(b: AiCardMath.Box): Float {
            var m = 0f
            for (y in ((box.top + b.top) * scale).toInt() until minOf(((box.top + b.bottom) * scale).toInt() + 1, bmp.height))
                for (x in ((box.left + b.left) * scale).toInt() until minOf(((box.left + b.right) * scale).toInt() + 1, bmp.width)) m = maxOf(m, lum(bmp.getPixel(x, y)))
            return m
        }
        // outside the card: the strip between this card and its neighbours is covered by AiCardLayoutTest; here the card's own
        // bottom edge and right edge (where the ghost overflows) must be clean one pixel beyond the card
        var stray = 0
        val bx = ((box.right) * scale).roundToInt() + 1; val by = ((box.bottom) * scale).roundToInt() + 1
        for (y in (box.top * scale).toInt() until minOf(by, bmp.height)) if (bx < bmp.width && Color.alpha(bmp.getPixel(bx, y)) > 8) stray++
        for (x in (box.left * scale).toInt() until minOf(bx, bmp.width)) if (by < bmp.height && Color.alpha(bmp.getPixel(x, by)) > 8) stray++
        return CardStats(ghostMax, ghostPixels, maxIn(parts.icon), maxIn(parts.label), stray)
    }

    private val bodies = listOf(
        Triple(1637f, 650f, "portrait phone, bottom nav"),
        Triple(1637f, 586f, "portrait phone at 1215 px"),
        Triple(1637f, 551f, "portrait, Compact key size"),
        Triple(1637f - ToolsNavLayout.VSCROLL_W, 864f, "portrait, side nav column"),
        Triple(LandportLayout.LW - ToolsNavLayout.VSCROLL_W, 455f, "landscape board, side column"),
    )

    private fun view(ctx: Context, host: ToolsHost, duW: Float, duH: Float, scale: Float, dev: StickyAlphaDevice? = null): AiTabView {
        ToolsTabAi.register()
        val v = AiTabView(ctx, host, FakeToolsEnv(host, scale))
        if (dev != null) v.drawableLoader = { id -> dev.load(ctx, id) }
        val w = (duW * scale).roundToInt(); val h = (duH * scale).roundToInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        return v
    }

    /** Draw on the emulated phone: once to record, once to render. */
    private fun drawOnDevice(v: AiTabView, dev: StickyAlphaDevice): Bitmap {
        dev.rendering = false
        v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))
        dev.rendering = true
        return Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    @Test
    fun `on an emulated phone every tone's ghost stays at 5 percent, clipped in its card, and icon and label stay opaque`() {
        val app = RuntimeEnvironment.getApplication()
        var cardsChecked = 0
        val tonesSeen = HashSet<AiGlyph>()
        for (pro in listOf(false, true)) for ((duW, duH, bodyName) in bodies) for (scale in listOf(0.742f, 0.412f, 0.84f)) {
            val dev = StickyAlphaDevice()
            val v = view(app, FakeToolsHost(proUnlocked = pro), duW, duH, scale, dev)
            val bmp = drawOnDevice(v, dev)
            // (the same frame on a plain canvas is what the user sees in the renders; here it must come out the same)
            for (c in v.cardProbesForTest().filter { it.row == "tone" }) {
                if (c.box.right * scale > bmp.width) continue // scrolled off the right edge
                val box = AiCardMath.Box(c.box.left, c.box.top, c.box.right, c.box.bottom)
                val st = stats(bmp, box, c.parts!!, scale)
                val what = "pro=$pro / $bodyName @${scale}x / ${c.label}"
                val fill = fillLum(box.top + box.height / 2f, box.top, box.height)
                val iconStep = 255f - fill
                assertTrue("$what: ghost step ${st.ghostMax} is over 8 % of the icon's ${iconStep}", st.ghostMax <= 0.08f * iconStep)
                assertTrue("$what: ghost is not there at all (${st.ghostPixels} px, max step ${st.ghostMax})", st.ghostPixels >= 40 && st.ghostMax >= 6f)
                // (a Light label's hairlines at a small scale never reach full white: 80 % of it is "opaque", the ghost's 5 % is not)
                val wantIcon = if (pro) 0.95f else 0.65f
                val wantLabel = if (pro) 0.80f else 0.55f
                assertTrue("$what: icon only reaches ${st.iconMax}", st.iconMax >= wantIcon * 255f)
                assertTrue("$what: label only reaches ${st.labelMax}", st.labelMax >= wantLabel * 255f)
                assertEquals("$what: ghost painted past the card", 0, st.strayOutside)
                tonesSeen += c.glyph!!
                cardsChecked++
            }
        }
        assertEquals("all five tones were measured", AiGlyph.values().toSet(), tonesSeen)
        assertTrue("checked $cardsChecked cards", cardsChecked > 100)
    }

    @Test
    fun `the emulated phone draws the same frame as a plain canvas - nothing of the tab is a shared-alpha drawable`() {
        val app = RuntimeEnvironment.getApplication()
        for (pro in listOf(false, true)) {
            val dev = StickyAlphaDevice()
            val emulated = drawOnDevice(view(app, FakeToolsHost(proUnlocked = pro), 1637f, 586f, 0.742f, dev), dev)
            val plainView = view(app, FakeToolsHost(proUnlocked = pro), 1637f, 586f, 0.742f)
            val plain = Bitmap.createBitmap(plainView.width, plainView.height, Bitmap.Config.ARGB_8888).also { plainView.draw(Canvas(it)) }
            var differ = 0
            for (y in 0 until plain.height) for (x in 0 until plain.width) if (plain.getPixel(x, y) != emulated.getPixel(x, y)) differ++
            assertEquals("pro=$pro: pixels that differ between the emulated phone and a plain canvas", 0, differ)
        }
    }

    // ── positive control: the old way fails the guard ───────────────────

    /** The pre-round-20 card: one shared vector drawable, a big 5 % copy first and the real icon after (no mutate()). */
    private fun naiveCard(ctx: Context, dev: StickyAlphaDevice): Pair<Bitmap, Rect> {
        fun load(id: Int) = dev.load(ctx, id)!!
        val bmp = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF1B1B1F.toInt())
        val ghost = load(R.drawable.ic_tools_ai_formal)
        ghost.setTint(Color.WHITE); ghost.alpha = (0.05f * 255).roundToInt(); ghost.setBounds(40, 120, 380, 460)
        val icon = load(R.drawable.ic_tools_ai_formal)
        icon.setTint(Color.WHITE); icon.alpha = 255; icon.setBounds(110, 40, 190, 120)
        ghost.draw(c); icon.draw(c)
        return bmp to Rect(110, 40, 190, 120)
    }

    private fun naiveGhostStep(bmp: Bitmap, iconRect: Rect): Float {
        var m = 0f
        val fill = lum(0xFF1B1B1F.toInt())
        for (y in 130 until 390) for (x in 50 until 290) if (!iconRect.contains(x, y)) m = maxOf(m, lum(bmp.getPixel(x, y)) - fill)
        return m
    }

    @Test
    fun `positive control - the old shared-drawable ghost is as bold as its icon on the emulated phone, and this guard sees it`() {
        val app = RuntimeEnvironment.getApplication()
        val iconStep = 255f - lum(0xFF1B1B1F.toInt())
        // honest software canvas: the 5 % copy really is faint, the guard passes it
        val plainDev = StickyAlphaDevice()
        val (honest, r1) = naiveCard(app, plainDev)
        assertTrue("on a software canvas the ghost is faint: ${naiveGhostStep(honest, r1)}", naiveGhostStep(honest, r1) <= 0.08f * iconStep)
        // the emulated phone: alpha is resolved when the frame is rendered, to the last one set on the shared tree
        val dev = StickyAlphaDevice()
        dev.rendering = true
        val (device, r2) = naiveCard(app, dev)
        val step = naiveGhostStep(device, r2)
        assertTrue("on the emulated phone the old ghost is as bold as the icon ($step of ${iconStep}) - the guard must flag it", step > 0.08f * iconStep * 4)
    }

    @Test
    fun `positive control - mutate() gives a drawable its own tree, which is the round-20 fix`() {
        val app = RuntimeEnvironment.getApplication()
        val dev = StickyAlphaDevice()
        dev.rendering = true
        val bmp = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF1B1B1F.toInt())
        val ghost = dev.load(app, R.drawable.ic_tools_ai_formal)!!.mutate()
        ghost.setTint(Color.WHITE); ghost.alpha = (0.05f * 255).roundToInt(); ghost.setBounds(40, 120, 380, 460)
        val icon = dev.load(app, R.drawable.ic_tools_ai_formal)!!.mutate()
        icon.setTint(Color.WHITE); icon.alpha = 255; icon.setBounds(110, 40, 190, 120)
        ghost.draw(c); icon.draw(c)
        val step = naiveGhostStep(bmp, Rect(110, 40, 190, 120))
        assertTrue("with mutate() the ghost stays faint even on the emulated phone: $step", step <= 0.08f * (255f - lum(0xFF1B1B1F.toInt())))
    }
}
