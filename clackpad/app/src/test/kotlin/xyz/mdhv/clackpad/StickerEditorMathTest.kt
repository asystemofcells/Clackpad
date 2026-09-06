package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * Coverage for [StickerEditorMath] — the Android-free geometry behind
 * [ToolsTabStickerEditor]'s layer drag/resize/rotate and the save-time
 * composite, ported line-for-line from `renderStickerEditorTab()`'s own
 * `renderLayer()`/`onMove()`/save-handler math (keyboard.html
 * ~12920-13004). See [StickerEditorMath]'s own class doc for the CSS-
 * transform derivation these values are pinned against.
 */
class StickerEditorMathTest {

    private fun layer(x: Float = 0f, y: Float = 0f, s: Float = 1f, r: Float = 0f) =
        StickerEditorMath.Layer(id = "l1", type = StickerEditorMath.TYPE_TEXT, content = "hi", x = x, y = y, s = s, r = r)

    // ── rotateDeg ────────────────────────────────────────────────────────

    @Test
    fun `rotateDeg by 90 sends the x axis onto the y axis`() {
        val p = StickerEditorMath.rotateDeg(1f, 0f, 90f)
        assertEquals(0f, p.x, 0.001f)
        assertEquals(1f, p.y, 0.001f)
    }

    @Test
    fun `rotateDeg by 0 is the identity`() {
        val p = StickerEditorMath.rotateDeg(3f, 4f, 0f)
        assertEquals(3f, p.x, 0.001f)
        assertEquals(4f, p.y, 0.001f)
    }

    // ── cornerWorld / worldToLocal — inverse of each other ─────────────────

    @Test
    fun `cornerWorld places an unrotated scaled corner relative to centre`() {
        val l = layer(x = 100f, y = 100f, s = 2f, r = 0f)
        val world = StickerEditorMath.cornerWorld(l, 10f, -5f)
        assertEquals(120f, world.x, 0.001f)
        assertEquals(90f, world.y, 0.001f)
    }

    @Test
    fun `worldToLocal is the exact inverse of cornerWorld`() {
        val l = layer(x = 100f, y = 100f, s = 2f, r = 37f)
        val world = StickerEditorMath.cornerWorld(l, 10f, -5f)
        val back = StickerEditorMath.worldToLocal(l, world.x, world.y)
        assertEquals(10f, back.x, 0.001f)
        assertEquals(-5f, back.y, 0.001f)
    }

    // ── hitTestBox ──────────────────────────────────────────────────────

    @Test
    fun `hitTestBox accepts a point inside an unrotated box`() {
        val l = layer(x = 0f, y = 0f, s = 1f, r = 0f)
        assertTrue(StickerEditorMath.hitTestBox(l, 40f, 40f, 19f, 19f))
    }

    @Test
    fun `hitTestBox rejects a point outside the box`() {
        val l = layer(x = 0f, y = 0f, s = 1f, r = 0f)
        assertFalse(StickerEditorMath.hitTestBox(l, 40f, 40f, 21f, 0f))
    }

    @Test
    fun `hitTestBox accounts for the layer's own scale`() {
        val l = layer(x = 0f, y = 0f, s = 2f, r = 0f)
        // Box is 40x40 pre-scale; scaled by 2 it reaches out to +-40.
        assertTrue(StickerEditorMath.hitTestBox(l, 40f, 40f, 39f, 0f))
        assertFalse(StickerEditorMath.hitTestBox(l, 40f, 40f, 41f, 0f))
    }

    // ── gestureTransform — mirrors onMove()'s `xform` branch exactly ──────

    @Test
    fun `gestureTransform scales proportionally to the distance ratio`() {
        val t = StickerEditorMath.gestureTransform(baseS = 1f, baseRDeg = 0f, baseDist = 10f, baseAngRad = 0f, curDist = 20f, curAngRad = 0f)
        assertEquals(2f, t.x, 0.001f)
        assertEquals(0f, t.y, 0.001f)
    }

    @Test
    fun `gestureTransform clamps scale to the 0-4 to 4 range`() {
        val grown = StickerEditorMath.gestureTransform(1f, 0f, 10f, 0f, 10_000f, 0f)
        assertEquals(StickerEditorMath.MAX_SCALE, grown.x, 0.001f)
        val shrunk = StickerEditorMath.gestureTransform(1f, 0f, 10f, 0f, 0.001f, 0f)
        assertEquals(StickerEditorMath.MIN_SCALE, shrunk.x, 0.001f)
    }

    @Test
    fun `gestureTransform rotation adds the angle delta in degrees, rounded`() {
        val t = StickerEditorMath.gestureTransform(baseS = 1f, baseRDeg = 10f, baseDist = 10f, baseAngRad = 0f, curDist = 10f, curAngRad = (PI / 2).toFloat())
        assertEquals(100f, t.y, 0.5f) // 10 + 90
    }

    @Test
    fun `gestureTransform rotation rounds to the nearest whole degree`() {
        val t = StickerEditorMath.gestureTransform(0f, 0f, 1f, 0f, 1f, (PI / 4).toFloat())
        assertEquals(45f, t.y, 0.001f)
    }

    // ── angleRad / distance ────────────────────────────────────────────

    @Test
    fun `angleRad matches atan2 exactly`() {
        assertEquals(0f, StickerEditorMath.angleRad(0f, 0f, 1f, 0f), 0.001f)
        assertEquals((PI / 2).toFloat(), StickerEditorMath.angleRad(0f, 0f, 0f, 1f), 0.001f)
    }

    @Test
    fun `distance is a plain hypot`() {
        assertEquals(5f, StickerEditorMath.distance(0f, 0f, 3f, 4f), 0.001f)
    }

    // ── compositeScale / compositePosition — the save-handler math ───────

    @Test
    fun `compositeScale computes independent x-y factors and their min`() {
        val s = StickerEditorMath.compositeScale(1000f, 500f, 512f)
        assertEquals(0.512f, s.sx, 0.001f)
        assertEquals(1.024f, s.sy, 0.001f)
        assertEquals(0.512f, s.sMin, 0.001f)
    }

    @Test
    fun `compositePosition applies the non-uniform x-y scale to a layer's centre`() {
        val s = StickerEditorMath.compositeScale(1000f, 500f, 512f)
        val l = layer(x = 500f, y = 250f)
        val pos = StickerEditorMath.compositePosition(l, s)
        assertEquals(256f, pos.x, 0.01f)
        assertEquals(256f, pos.y, 0.01f)
    }

    // ── objectFitContain — the LIVE PREVIEW's base-image fit ─────────────

    @Test
    fun `objectFitContain centres a wide image inside a narrower box`() {
        val r = StickerEditorMath.objectFitContain(boxW = 200f, boxH = 100f, contentW = 400f, contentH = 100f)
        assertEquals(0f, r.x, 0.001f)
        assertEquals(25f, r.y, 0.001f)
        assertEquals(200f, r.w, 0.001f)
        assertEquals(50f, r.h, 0.001f)
    }

    @Test
    fun `objectFitContain degrades gracefully on a zero-size box`() {
        val r = StickerEditorMath.objectFitContain(boxW = 0f, boxH = 100f, contentW = 400f, contentH = 100f)
        assertEquals(0f, r.w, 0.001f)
    }
}
