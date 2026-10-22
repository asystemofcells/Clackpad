package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "The spacebar loses the original shape and becomes some sort of trapezoid on
 * movement." The space key's SILHOUETTE must be its resting outline for the whole
 * gesture: the cap slides INSIDE it (clipped to it) and the well fills what the cap has
 * uncovered, in every direction, armed or not, and through the snap-back.
 *
 * Rendered at phone density through the real [NativeKeyboardView] and real touches (see
 * [DeviceParitySpaceSlideRenderTest] for the density configs), in every key style the
 * board draws. Each frame's pixel footprint ([SpaceSilhouette]) is compared with the key's
 * footprint at rest (held, for the frames of a live pull; resting, for the snap-back):
 *
 *  - the footprint must match to within one pixel of anti-aliasing at the outline — no cap,
 *    bevel, highlight or shadow poking out, no hole where the cap has left;
 *  - nothing farther than two pixels from the key may change at all (its drop shadow / ring
 *    stay exactly as at rest, and no neighbour is painted over);
 *  - nothing farther than 1.5px from the key's resting OUTLINE may differ, by more than 2 levels
 *    of any channel, from the reference. (Measured from the footprint above, which includes the key's own
 *    shadow and ring, a cap overflowing by a few px inside that halo went unseen at some densities;
 *    `a sloppy clip is caught` shows this does catch it.)
 *
 * And, since they are what the user sees of the key at the edges of its motion rather than in the
 * middle of it: the snap-back ends on the home frame with nothing that pops ([tail]), the bowed
 * jelly outline leaves no well hairline along its curved top and bottom ([slivers]), and holo's bare
 * glyph is one glyph, not two, as the well fades out under it ([holo single glyph]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceSlideSilhouetteTest {

    private class Pull(val name: String, val dx: Float, val dy: Float)

    private val pulls = listOf(
        Pull("dead zone", 6f, 0f),
        Pull("right, short and not yet armed", 20f, 0f),
        Pull("right, armed", 54f, 0f),
        Pull("right, at the clamp", 400f, 0f),
        Pull("left, armed", -80f, 0f),
        Pull("left, at the clamp", -400f, 0f),
        Pull("down, armed", 0f, 70f),
        Pull("down, at the clamp", 0f, 400f),
        Pull("up, armed", 0f, -70f),
        Pull("up, at the clamp", 0f, -400f),
    )

    private fun buildView(style: String, colorway: String?, anim: String? = null): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("key_style", style)
            .also { e -> colorway?.let { e.putString("colorway", it) }; anim?.let { e.putString("space_anim", it) } }.commit()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        view.setNowMsForTest(0L)
        val w = context.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun draw(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    /** The same board without its space key — what the key sits on. */
    @Suppress("UNCHECKED_CAST")
    private fun drawWithoutSpace(view: NativeKeyboardView): Bitmap {
        val f = NativeKeyboardView::class.java.getDeclaredField("keys").apply { isAccessible = true }
        val all = f.get(view) as List<PortraitKeyPlan.KeySlot>
        f.set(view, all.filter { it.kind != PortraitKeyPlan.Kind.SPACE })
        try {
            return draw(view)
        } finally {
            f.set(view, all)
        }
    }

    private fun touch(view: View, t0: Long, t: Long, action: Int, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t, action, x, y, 0))
    }

    private fun violet(bmp: Bitmap, fp: SpaceSilhouette.Footprint): Int = SpaceSilhouette.violet(bmp, fp)

    private class Rig(
        val view: NativeKeyboardView, val roi: Rect, val du: Float, val cx: Float, val cy: Float,
        val keyPx: RectF, val capWdu: Float, val capHdu: Float,
    ) {
        lateinit var rest: Bitmap
        lateinit var bg: Bitmap
        lateinit var restFp: SpaceSilhouette.Footprint

        /** The key's resting outline in view px: while it is held (a stone pill is smaller under the finger),
         *  and at rest. */
        lateinit var outlineHeld: Path
        lateinit var outlineRest: Path

        /** Holo paints no cap, so at rest its footprint is only the bare glyph; the silhouette its
         *  slide keeps is the box the well is (`.cpsp-well`: the key's rect, 13du corners). */
        var box: SpaceSilhouette.Footprint? = null
    }

    private fun rig(style: String, colorway: String?, anim: String? = null): Rig? {
        val view = buildView(style, colorway, anim)
        val sp = view.spaceKeyRectPxForTest() ?: return null
        val du = sp.width() / view.spaceKeyRectForTest()!!.width()
        val pad = (40f * du).toInt()
        val roi = Rect(
            (sp.left - pad).toInt().coerceAtLeast(0), (sp.top - pad / 2).toInt().coerceAtLeast(0),
            (sp.right + pad).toInt().coerceAtMost(view.measuredWidth), (sp.bottom + pad).toInt().coerceAtMost(view.measuredHeight),
        )
        val dsp = view.spaceKeyRectForTest()!!
        return Rig(view, roi, du, sp.centerX(), sp.centerY(), sp, dsp.width(), dsp.height()).also {
            it.outlineHeld = view.spaceOutlineForTest(true)!!
            it.outlineRest = view.spaceOutlineForTest(false)!!
            it.rest = draw(view)
            it.bg = drawWithoutSpace(view)
            it.restFp = SpaceSilhouette.footprint(it.rest, it.bg, roi)
            if (style == "holo") it.box = SpaceSilhouette.roundRect(roi, sp, 13f * du)
        }
    }

    /** [shapeToo] false checks only that nothing leaves the outline (holo's well fades out over the
     *  last stretch of its snap-back, so its footprint legitimately shrinks inside the box then). */
    private fun assertSameSilhouette(
        label: String, r: Rig, refImg: Bitmap, refFp: SpaceSilhouette.Footprint, got: Bitmap, outline: Path, shapeToo: Boolean = true,
    ) = SpaceSilhouette.assertSame(label, r.roi, r.bg, refImg, refFp, got, shapeToo, outline)

    /** One style through a live pull in every direction and through the snap-back. */
    private fun run(tag: String, style: String, colorway: String?) {
        val r = rig(style, colorway) ?: return
        val view = r.view
        val du = r.du

        // Live pulls — the key is held, so the reference is the held key.
        val t0 = 1_000L
        touch(view, t0, t0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
        val held = draw(view)
        val heldFp = r.box ?: SpaceSilhouette.footprint(held, r.bg, r.roi)
        var t = t0
        for (p in pulls) {
            t += 10
            touch(view, t0, t, MotionEvent.ACTION_MOVE, r.cx + p.dx * du, r.cy + p.dy * du)
            val frame = draw(view)
            // Holo's box only shows once the cap has left the dead zone.
            assertSameSilhouette("$tag ${p.name}", r, held, heldFp, frame, r.outlineHeld, shapeToo = r.box == null || p.name != "dead zone")
            if (p.name != "dead zone") {
                assertTrue(
                    "$tag ${p.name}: the well must show inside the key's outline",
                    violet(frame, heldFp) > violet(held, heldFp) + 50,
                )
            }
        }
        touch(view, t0, t + 10, MotionEvent.ACTION_CANCEL, r.cx, r.cy)

        // Snap-back — released, so the reference is the key at rest.
        for ((name, dx, dy) in listOf(Triple("right", 400f, 0f), Triple("left", -400f, 0f), Triple("down", 0f, 400f), Triple("up", 0f, -400f))) {
            val g0 = 5_000L
            touch(view, g0, g0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
            touch(view, g0, g0 + 10, MotionEvent.ACTION_MOVE, r.cx + dx * du, r.cy + dy * du)
            touch(view, g0, g0 + 20, MotionEvent.ACTION_CANCEL, r.cx + dx * du, r.cy + dy * du)
            val releasedAt = SystemClock.uptimeMillis()
            for (dt in listOf(8L, 30L, 60L, 100L, 140L, 156L)) {
                view.setNowMsForTest(releasedAt + dt)
                assertSameSilhouette("$tag snap-back $name +${dt}ms", r, r.rest, r.box ?: r.restFp, draw(view), r.outlineRest, shapeToo = r.box == null)
            }
            view.setNowMsForTest(releasedAt + 200L)
            val home = draw(view)
            assertEquals("$tag snap-back $name: once home the key is exactly the key at rest", 0, SpaceSilhouette.differingPixels(r.rest, home, r.roi))
            view.setNowMsForTest(0L)
        }
    }

    @Test
    fun `generic trapezoid keeps its outline while sliding`() {
        for (style in listOf("soft", "sharp", "angled", "jellybean", "blocky")) run("phone $style", style, null)
    }

    @Test
    fun `stone pill keeps its outline while sliding`() { run("phone stone", "stone", null) }

    @Test
    fun `candy keeps its outline while sliding`() { run("phone candy", "candy", null) }

    @Test
    fun `jelly bow keeps its outline while sliding`() { run("phone jelly", "jelly", null) }

    @Test
    fun `chalk and slate keep their outline while sliding`() {
        run("phone chalk", "chalk", null)
        run("phone slate", "slate", null)
    }

    @Test
    fun `holo box keeps its outline while sliding`() { run("phone holo", "holo", null) }

    @Test
    fun `light colourway keeps its outline while sliding`() {
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate")) run("phone silver $style", style, "silver")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `second density generic trapezoid and stone`() {
        run("288dpi soft", "soft", null)
        run("288dpi stone", "stone", null)
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `second density candy jelly chalk slate holo`() {
        for (style in listOf("candy", "jelly", "chalk", "slate", "holo")) run("288dpi $style", style, null)
    }

    // ── the snap-back's last frames ─────────────────────────────────────────────────────────────

    private val releases = listOf(Triple("right", 400f, 0f), Triple("left", -400f, 0f), Triple("down", 0f, 400f), Triple("up", 0f, -400f))

    /** Pulls the held space key out to ([dx], [dy]) design units and lets go; the view's clock is the
     *  test's from here. Returns the time of the release. */
    private fun release(r: Rig, dx: Float, dy: Float): Long {
        val g0 = 5_000L
        touch(r.view, g0, g0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
        touch(r.view, g0, g0 + 10, MotionEvent.ACTION_MOVE, r.cx + dx * r.du, r.cy + dy * r.du)
        touch(r.view, g0, g0 + 20, MotionEvent.ACTION_CANCEL, r.cx + dx * r.du, r.cy + dy * r.du)
        return SystemClock.uptimeMillis()
    }

    /** One style through the last 65ms of the snap-back of a release from the clamp in every direction, a frame
     *  every 2ms (a real display shows one every 16): the well's accent line along the cap's leading edge dies
     *  away with the offset instead of hanging on at full strength until the offset is 0, and the key lands on
     *  the key at rest with no jump — the last frame that still slides is within anti-aliasing noise of the home
     *  one (<= 8 levels over <= 20 px; it used to be 106 levels over 240 px), and the home frame is the rest frame
     *  to the byte. */
    private fun tail(tag: String, style: String, colorway: String?) {
        val r = rig(style, colorway) ?: return
        val view = r.view
        val baseViolet = violet(r.rest, r.restFp)
        for ((name, dx, dy) in releases) {
            val at = release(r, dx, dy)
            val dts = ((96L..162L step 2L).toList() + listOf(159L, 161L)).distinct().sorted()
            var prev: Bitmap? = null
            var prevViolet = Int.MAX_VALUE / 2
            for (dt in dts) {
                view.setNowMsForTest(at + dt)
                val frame = draw(view)
                val label = "$tag $name +${dt}ms"
                val v = violet(frame, r.restFp) - baseViolet
                // The accent only ever shrinks on the way home — it is not a line that stays put and then goes.
                assertTrue("$label: accent grew from $prevViolet to $v px", v <= prevViolet + 16)
                prevViolet = v
                if (dt >= 140L) assertTrue("$label: $v px of accent still showing a hair from home", v <= 4)
                if (dt >= 148L) {
                    val d = SpaceSilhouette.diff(r.rest, frame, r.roi)
                    assertTrue("$label: ${d.over} px (max ${d.max} levels) still differ from the key at rest", d.over <= 20)
                }
                if (dt >= 146L) {
                    val d = SpaceSilhouette.diff(prev!!, frame, r.roi)
                    assertTrue("$label: one frame changed ${d.over} px by up to ${d.max} levels", d.over <= 20)
                    if (dt >= 156L) assertTrue("$label: the last frames moved by ${d.max} levels", d.max <= 8)
                }
                prev = frame
            }
            val home = draw(view)
            assertEquals("$tag $name: home is exactly the key at rest", 0, SpaceSilhouette.differingPixels(r.rest, home, r.roi))
            view.setNowMsForTest(0L)
        }
    }

    @Test
    fun `tail - the default trapezoid lands on the home frame`() { tail("tail soft", "soft", null) }

    @Test
    fun `tail - candy and stone land on the home frame`() {
        tail("tail candy", "candy", null)
        tail("tail stone", "stone", null)
    }

    @Test
    fun `tail - the light colourway lands on the home frame`() { tail("tail silver soft", "soft", "silver") }

    @Test
    fun `tail - jelly, chalk and slate land on the home frame`() {
        tail("tail jelly", "jelly", null)
        tail("tail chalk", "chalk", null)
        tail("tail slate", "slate", null)
    }

    // ── the well's hairline along a bowed outline ───────────────────────────────────────────────

    private fun tint(p: Int) = (p and 0xFF) - ((p shr 8) and 0xFF)

    /** The pixels of [frame] where the well's accent has come through (blue over green, more than the same
     *  pixel of [ref] by 12 levels) beyond the seam of a cap that is [dxPx] out along the row — past the
     *  cap's rounded trailing end (`0.2 * width + 4px` from the key's trailing edge, the outline's own
     *  corners take 0.16 of it at most): none belongs there. */
    private fun accentBeyondSeam(r: Rig, ref: Bitmap, refFp: SpaceSilhouette.Footprint, frame: Bitmap, dxPx: Float): Int {
        var l = refFp.w; var rt = 0
        for (y in 0 until refFp.h) for (x in 0 until refFp.w) if (refFp.at(x, y)) { if (x < l) l = x; if (x > rt) rt = x }
        val w = (rt - l + 1).toFloat()
        var n = 0
        for (y in 0 until refFp.h) for (x in 0 until refFp.w) {
            if (!refFp.at(x, y)) continue
            val inSeam = if (dxPx > 0f) x <= l + dxPx + 0.2f * w + 4f else x >= rt + dxPx - 0.2f * w - 4f
            if (inSeam) continue
            val px = r.roi.left + x
            val py = r.roi.top + y
            if (tint(frame.getPixel(px, py)) - tint(ref.getPixel(px, py)) > 12) n++
        }
        return n
    }

    /** Every horizontal pull of the live drag and a few frames of the snap-back from either end: how many
     *  accent pixels sit beyond the seam. */
    private fun slivers(tag: String, style: String, colorway: String?, wellEdgeInset: Float? = null): Int {
        val r = rig(style, colorway) ?: return 0
        wellEdgeInset?.let { r.view.setSpaceWellEdgeInsetForTest(it) }
        var total = 0
        fun count(label: String, ref: Bitmap, refFp: SpaceSilhouette.Footprint, frame: Bitmap, dxPx: Float) {
            val n = accentBeyondSeam(r, ref, refFp, frame, dxPx)
            if (wellEdgeInset == null) assertEquals("$label: accent pixels beyond the cap's trailing end", 0, n)
            total += n
        }
        val t0 = 1_000L
        touch(r.view, t0, t0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
        val held = draw(r.view)
        val heldFp = SpaceSilhouette.footprint(held, r.bg, r.roi)
        var t = t0
        for ((name, dx) in listOf("right short" to 20f, "right armed" to 54f, "right max" to 400f, "left armed" to -80f, "left max" to -400f)) {
            t += 10
            touch(r.view, t0, t, MotionEvent.ACTION_MOVE, r.cx + dx * r.du, r.cy)
            val travel = kotlin.math.min(kotlin.math.abs(dx), 0.45f * r.capWdu) * r.du
            count("$tag $name", held, heldFp, draw(r.view), kotlin.math.sign(dx) * travel)
        }
        touch(r.view, t0, t + 10, MotionEvent.ACTION_CANCEL, r.cx, r.cy)
        for (sign in listOf(1f, -1f)) {
            val at = release(r, sign * 400f, 0f)
            val from = 0.45f * r.capWdu
            for (dt in listOf(16L, 32L, 45L, 60L)) {
                r.view.setNowMsForTest(at + dt)
                val travel = (from * (1 - SpaceBarFxMath.snapBackProgress(dt.toDouble())) * r.du).toFloat()
                count("$tag snap-back ${if (sign > 0) "right" else "left"} +${dt}ms", r.rest, r.restFp, draw(r.view), sign * travel)
            }
            r.view.setNowMsForTest(0L)
        }
        return total
    }

    @Test
    fun `slivers - the jelly bow shows no well hairline along its curved top and bottom`() {
        slivers("sliver jelly", "jelly", null)
        slivers("sliver silver jelly", "jelly", "silver")
        // The same scan sees the hairline when the well is let touch the outline's rim: there is something to find.
        val without = slivers("sliver jelly, no inset", "jelly", null, wellEdgeInset = 0f)
        assertTrue("with the well's inset off the scan finds the hairline ($without px)", without >= 100)
    }

    @Test
    fun `slivers - candy, chalk and slate neither`() {
        slivers("sliver candy", "candy", null)
        slivers("sliver chalk", "chalk", null)
        slivers("sliver slate", "slate", null)
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `slivers - second density`() {
        slivers("sliver 288dpi jelly", "jelly", null)
        slivers("sliver 288dpi candy", "candy", null)
    }

    // ── holo's single glyph ─────────────────────────────────────────────────────────────────────

    /** The bright grey pixels (the glyph's core: grey, not the accent) of the key's rectangle: how many, and the brightest. */
    private fun glyph(bmp: Bitmap, key: RectF): Pair<Int, Int> {
        var area = 0
        var peak = 0
        for (y in key.top.toInt() until key.bottom.toInt()) for (x in key.left.toInt() until key.right.toInt()) {
            val p = bmp.getPixel(x, y)
            val red = (p shr 16) and 0xFF; val green = (p shr 8) and 0xFF; val blue = p and 0xFF
            if (blue - red > 25) continue
            val luma = (299 * red + 587 * green + 114 * blue) / 1000
            if (luma >= 150) area++
            if (luma > peak) peak = luma
        }
        return area to peak
    }

    private fun holoSingleGlyph(tag: String, colorway: String?) {
        val r = rig("holo", colorway) ?: return
        val (restArea, restPeak) = glyph(r.rest, r.keyPx)
        assertTrue("$tag: the bracket is found at rest ($restArea px)", restArea > 300)
        for ((name, dx, dy) in releases) {
            val at = release(r, dx, dy)
            // From +120ms the box is a few levels from gone and the glyph shows as it rests; before that the box
            // tints what is under it.
            for (dt in listOf(120L, 130L, 140L, 150L, 159L, 161L)) {
                r.view.setNowMsForTest(at + dt)
                val (area, peak) = glyph(draw(r.view), r.keyPx)
                // One bracket: not a second one at the rest position (about a quarter more core by +120ms, twice
                // as much while the two are apart), and not blended twice (226 against 181 at home) — the glyph
                // is the same brightness from the moment the box is gone. (Its anti-aliased core moves with
                // the sub-pixel position: a few tenths of a percent a frame near the end, more at +120.)
                val slack = if (dt >= 140L) 10 else 30
                assertTrue("$tag $name +${dt}ms: $area px of glyph core, $restArea at rest", area in (restArea * (100 - slack) / 100)..(restArea * (100 + slack / 2 + 5) / 100))
                assertTrue("$tag $name +${dt}ms: glyph brightness $peak, $restPeak at rest", peak <= restPeak + 4)
            }
            r.view.setNowMsForTest(at + 200L)
            assertEquals("$tag $name: home is the key at rest", 0, SpaceSilhouette.differingPixels(r.rest, draw(r.view), r.roi))
            r.view.setNowMsForTest(0L)
        }
    }

    @Test
    fun `holo single glyph - dark colourway`() { holoSingleGlyph("holo", null) }

    @Test
    fun `holo single glyph - light colourway`() { holoSingleGlyph("holo silver", "silver") }

    // ── the fx overlay (Settings > space animation) rides the cap but stays inside the key ───────────

    private val fxAnims = listOf("glow", "pulse", "fire", "burst", "scene")

    /** The overlay's moment: a glow at its strongest, a pulse on its pink keyframe, a one-shot 150ms after the press. */
    private fun fxClock(anim: String, pressedAt: Long): Long = when (anim) {
        "glow" -> 1_700L
        "pulse" -> 660L
        else -> pressedAt + 150L
    }

    /** How far past the key's resting outline the effect may paint while the cap is [offsetDu] design units from
     *  home, px: flames / burst / scene none; a glow / pulse halo one key gap once the cap is [SpaceBarFx.HALO_FEATHER_DU]
     *  out, and on the way there (the first stretch of a pull, the last of a snap-back) the step of the feather it is
     *  at ([SpaceBarFx.haloOuterDu]). */
    private fun fxReachPx(anim: String, du: Float, offsetDu: Float = Float.MAX_VALUE): Float {
        if (anim != "glow" && anim != "pulse") return 0f
        val f = SpaceBarFx()
        return f.haloOuterDu(f.haloFeather(offsetDu)) * du
    }

    private fun offsetDu(r: Rig, nowMs: Long): Float {
        val o = r.view.spaceCapOffsetForTest(nowMs)
        return kotlin.math.hypot(o.x, o.y)
    }

    /** The same frame with the effect on and off: the difference is the overlay alone. */
    private class FxPair(val plain: Rig, val fx: Rig)

    private fun fxPair(style: String, colorway: String?, anim: String): FxPair? {
        val plain = rig(style, colorway) ?: return null
        val fx = rig(style, colorway, anim) ?: return null
        return FxPair(plain, fx)
    }

    private fun both(p: FxPair, action: (Rig) -> Unit) { action(p.plain); action(p.fx) }

    /** The overlay's pixels farther than [radius] from the key's resting outline: the overlay is the difference of the
     *  frame with the effect and the frame without it. */
    private fun overlayEscapes(p: FxPair, plain: Bitmap, fx: Bitmap, radius: Float, held: Boolean = true) =
        SpaceSilhouette.outsideOutline(plain, fx, if (held) p.fx.outlineHeld else p.fx.outlineRest, p.fx.roi, radius)

    /** How much of the overlay shows inside the key's rect: pixels that differ from the frame without the effect. */
    private fun overlayInside(p: FxPair, plain: Bitmap, fx: Bitmap): Int = SpaceSilhouette.diff(plain, fx, p.fx.roi, tol = 2).over

    /**
     * One effect on one key style, through a live pull in every direction and through the snap-back: not one pixel of the
     * overlay farther than its reach from the key's resting outline (a glow / pulse halo one key gap once the cap is out
     * and its feather step before that, flames / dots / star none) — the overlay used to ride the cap unclipped and light up the neighbouring keys and the caps tab. And
     * the effect is still there to see inside the key. At rest the overlay is as it always was (a halo's glow reaches well
     * past a gap there), so the dead zone and the held key are not part of this.
     */
    private fun runFx(tag: String, style: String, colorway: String?, anim: String) {
        val p = fxPair(style, colorway, anim) ?: return
        val r = p.fx
        val du = r.du
        val t0 = 1_000L
        both(p) { touch(it.view, t0, t0, MotionEvent.ACTION_DOWN, it.cx, it.cy) }
        val clock = fxClock(anim, SystemClock.uptimeMillis())
        both(p) { it.view.setNowMsForTest(clock) }
        var t = t0
        var shown = 0
        for (pull in pulls) {
            t += 10
            both(p) { touch(it.view, t0, t, MotionEvent.ACTION_MOVE, it.cx + pull.dx * du, it.cy + pull.dy * du) }
            val a = draw(p.plain.view)
            val b = draw(p.fx.view)
            if (pull.name == "dead zone") continue // the cap has not left rest: the overlay is drawn as at rest
            val radius = fxReachPx(anim, du, offsetDu(p.fx, clock)) + 1.5f
            val out = overlayEscapes(p, a, b, radius)
            if (out.isNotEmpty()) SpaceSilhouette.saveFailure("$tag $anim ${pull.name}", b)
            assertTrue(
                "$tag $anim, ${pull.name}: ${out.size} px of the overlay farther than ${"%.1f".format(radius)}px from the key's resting outline " +
                    "(first ${out.take(6).map { (x, y) -> "${r.roi.left + x},${r.roi.top + y}" }})",
                out.isEmpty(),
            )
            if (pull.dy == 0f && pull.dx != 0f && pull.name != "dead zone") shown += if (overlayInside(p, a, b) > 40) 1 else 0
        }
        // a horizontal pull leaves most of the cap (and what it carries) in the key: the effect shows
        assertTrue("$tag $anim: the effect shows inside the key in at least 3 of the 4 horizontal pulls (it did in $shown)", shown >= 3)
        both(p) { touch(it.view, t0, t + 10, MotionEvent.ACTION_CANCEL, it.cx, it.cy) }

        // Snap-back — released from each clamp.
        for ((name, dx, dy) in releases) {
            val g0 = 5_000L
            both(p) {
                touch(it.view, g0, g0, MotionEvent.ACTION_DOWN, it.cx, it.cy)
                touch(it.view, g0, g0 + 10, MotionEvent.ACTION_MOVE, it.cx + dx * du, it.cy + dy * du)
                touch(it.view, g0, g0 + 20, MotionEvent.ACTION_CANCEL, it.cx + dx * du, it.cy + dy * du)
            }
            val releasedAt = SystemClock.uptimeMillis()
            for (dt in listOf(8L, 30L, 60L, 100L, 140L)) {
                both(p) { it.view.setNowMsForTest(releasedAt + dt) }
                val radius = fxReachPx(anim, du, offsetDu(p.fx, releasedAt + dt)) + 1.5f
                val a = draw(p.plain.view)
                val b = draw(p.fx.view)
                val out = overlayEscapes(p, a, b, radius, held = false) // released: the key is at rest (a stone pill is bigger)
                if (out.isNotEmpty()) SpaceSilhouette.saveFailure("$tag $anim snap-back $name +${dt}ms", b)
                assertTrue(
                    "$tag $anim, snap-back $name +${dt}ms: ${out.size} px of the overlay farther than ${"%.1f".format(radius)}px from the resting outline " +
                        "(first ${out.take(6).map { (x, y) -> "${r.roi.left + x},${r.roi.top + y}" }})",
                    out.isEmpty(),
                )
            }
            both(p) { it.view.setNowMsForTest(clock) }
        }
    }

    @Test
    fun `fx - every effect stays in the default trapezoid while it is pulled`() {
        for (anim in fxAnims) runFx("fx soft", "soft", null, anim)
    }

    @Test
    fun `fx - every effect stays in the stone pill`() {
        for (anim in fxAnims) runFx("fx stone", "stone", null, anim)
    }

    @Test
    fun `fx - every effect stays in candy and jelly`() {
        for (anim in fxAnims) { runFx("fx candy", "candy", null, anim); runFx("fx jelly", "jelly", null, anim) }
    }

    @Test
    fun `fx - every effect stays in the key on the light colourway`() {
        for (anim in listOf("glow", "fire", "burst")) runFx("fx silver soft", "soft", "silver", anim)
    }

    @Test
    fun `fx - holo's box too`() {
        for (anim in fxAnims) runFx("fx holo", "holo", null, anim)
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `fx - second density`() {
        for (anim in fxAnims) { runFx("fx 288dpi soft", "soft", null, anim); runFx("fx 288dpi stone", "stone", null, anim) }
    }

    @Test
    fun `fx - at rest the overlay is not clipped (the effects look as they always did)`() {
        // The halo of a pulse at rest reaches well past one key gap: the clip is for the pull, not for the key.
        val p = fxPair("soft", null, "pulse")!!
        both(p) { it.view.setNowMsForTest(660L) }
        val a = draw(p.plain.view)
        val b = draw(p.fx.view)
        val gapPx = SpaceBarFx.HALO_ALLOWANCE_DU * p.fx.du
        val farther = overlayEscapes(p, a, b, gapPx + 1.5f)
        assertTrue("a pulse's halo at rest reaches past one key gap (${farther.size} px do)", farther.size > 500)
    }

    @Test
    fun `fx - a sloppy mask is caught by the fx-bounds check`() {
        // flames carried by a cap pulled to either clamp, over a key mask 8 percent too wide: the check must see them
        // outside the outline; over the clean mask it sees none.
        fun escapes(inflate: Float): Int {
            val p = fxPair("soft", null, "fire")!!
            p.fx.view.inflateSpaceConfineForTest(inflate)
            val t0 = 1_000L
            both(p) { touch(it.view, t0, t0, MotionEvent.ACTION_DOWN, it.cx, it.cy) }
            both(p) { it.view.setNowMsForTest(700L) }
            var n = 0
            var t = t0
            for (dx in listOf(400f, -400f)) {
                t += 10
                both(p) { touch(it.view, t0, t, MotionEvent.ACTION_MOVE, it.cx + dx * it.du, it.cy) }
                n += overlayEscapes(p, draw(p.plain.view), draw(p.fx.view), 1.5f).size
            }
            return n
        }
        assertEquals("a clean mask lets nothing out", 0, escapes(0f))
        assertTrue("an 8% wider mask lets flames onto the neighbours: ${escapes(0.08f)} px", escapes(0.08f) > 30)
    }

    // ── mutation: the stricter check does catch a sloppy clip ───────────────────────────────────

    @Test
    fun `a sloppy clip is caught - the stone pill's mask 3 percent too wide at phone density`() {
        val r = rig("stone", null)!!
        // The ring around the pill hides a cap that overflows the outline by a few px from a check that
        // measures from the key's footprint; measured from the outline itself it cannot.
        r.view.inflateSpaceConfineForTest(0.03f)
        val t0 = 1_000L
        touch(r.view, t0, t0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
        val held = draw(r.view)
        val heldFp = SpaceSilhouette.footprint(held, r.bg, r.roi)
        var byOutline = 0
        var byFootprint = 0
        var t = t0
        for (dx in listOf(54f, 400f, -80f, -400f)) {
            t += 10
            touch(r.view, t0, t, MotionEvent.ACTION_MOVE, r.cx + dx * r.du, r.cy)
            val frame = draw(r.view)
            if (SpaceSilhouette.outsideOutline(held, frame, r.outlineHeld, r.roi).isNotEmpty()) byOutline++
            if (SpaceSilhouette.spill(held, frame, heldFp).isNotEmpty()) byFootprint++
        }
        assertTrue("the outline check catches the overflow in $byOutline of 4 pulls", byOutline >= 3)
        assertTrue("the footprint check alone catches it in fewer ($byFootprint)", byFootprint < byOutline)
    }
}
