package xyz.mdhv.clackpad

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * WAVE D — STICKER EDITOR, PURE LOGIC HALF. Android-free geometry behind
 * [ToolsTabStickerEditor], ported from `renderStickerEditorTab()`'s
 * `renderLayer()`/`onMove()`/save-handler math (keyboard.html
 * ~12920-13004) — same discipline as [ClipFlowMath]/[StickerCatalog]: plain
 * numbers in and out, no Android import, so [StickerEditorMathTest] runs on
 * a bare JVM.
 *
 * ── THE CSS TRANSFORM, DERIVED ────────────────────────────────────────────
 * Every `.cpstked-layer` is `position:absolute; left:l.x; top:l.y;
 * transform:translate(-50%,-50%) rotate(l.r deg) scale(l.s)`, with
 * `transform-origin` at its own default (the box's own centre). Composing
 * that chain by hand: `translate(-50%,-50%)` (a translate BY the box's own
 * half-size, evaluated on the untransformed box) exactly cancels the
 * box's own top-left/centre offset, so for any point `p` expressed
 * relative to the box's own centre, the fully-transformed world position
 * collapses to
 * ```
 * world = (l.x, l.y) + rotate(l.r) · (l.s · p)
 * ```
 * — i.e. "the box sits centred at (l.x,l.y), scaled and rotated about its
 * own centre", with no residual translate term. [cornerWorld] and
 * [worldToLocal] are exactly this formula and its inverse. The delete
 * badge (`.cpstked-del{top:-22px;right:-22px}`) and resize/rotate handle
 * (`.cpstked-h{bottom:-22px;right:-22px}`) are children with no transform
 * of their own, so they ride the SAME parent transform — their CSS
 * `top/right/bottom` offsets resolve (per the box model, before any
 * transform) to exactly the box's own top-right and bottom-right corners,
 * which is why [ToolsTabStickerEditor] calls [cornerWorld] with the box's
 * plain `(halfW,-halfH)`/`(halfW,halfH)` corners for them.
 */
object StickerEditorMath {

    data class Point(val x: Float, val y: Float)

    /** One draggable layer — mirrors the JS's `{id,type,content,x,y,s,r}`
     *  object exactly. [x]/[y] are the layer's CENTRE in stage-local design
     *  units; [s] a uniform scale factor (`onMove`'s `xform` branch clamps
     *  it to [MIN_SCALE]..[MAX_SCALE]); [r] degrees, unbounded (CSS
     *  `rotate()` wraps on its own). */
    data class Layer(
        val id: String,
        val type: String, // "text" | "emoji"
        val content: String,
        val x: Float,
        val y: Float,
        val s: Float = 1f,
        val r: Float = 0f,
    )

    const val TYPE_TEXT = "text"
    const val TYPE_EMOJI = "emoji"

    const val MIN_SCALE = 0.4f
    const val MAX_SCALE = 4f

    /** `.cpstked-layer{padding:8px}` — the box is the content plus this on
     *  every side; the delete badge / handle sit at the resulting box's
     *  own corners (see the class doc). */
    const val LAYER_PAD = 8f

    fun boxSize(contentW: Float, contentH: Float): Point = Point(contentW + LAYER_PAD * 2f, contentH + LAYER_PAD * 2f)

    fun rotateDeg(x: Float, y: Float, deg: Float): Point {
        val rad = deg * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        return Point(x * c - y * s, x * s + y * c)
    }

    /** World position of a point [localX]/[localY] expressed relative to
     *  layer [l]'s own UNSCALED, UNROTATED box centre — see the class doc's
     *  derivation. Used both for the content's own corners (hit-testing)
     *  and for the delete-badge/resize-handle anchor points. */
    fun cornerWorld(l: Layer, localX: Float, localY: Float): Point {
        val scaled = Point(localX * l.s, localY * l.s)
        val rotated = rotateDeg(scaled.x, scaled.y, l.r)
        return Point(l.x + rotated.x, l.y + rotated.y)
    }

    /** Inverse of [cornerWorld]: a world-space (stage-local) point mapped
     *  back into layer [l]'s own unscaled, unrotated, centre-relative
     *  space — compare directly against a plain contentW×contentH box. */
    fun worldToLocal(l: Layer, worldX: Float, worldY: Float): Point {
        val dx = worldX - l.x
        val dy = worldY - l.y
        val unrot = rotateDeg(dx, dy, -l.r)
        val s = if (l.s == 0f) 1f else l.s
        return Point(unrot.x / s, unrot.y / s)
    }

    /** Point-in-box hit test for the layer's CONTENT (not the wider
     *  padded box — a generous-enough target that also happens to exactly
     *  match where `pointerdown` on `.cpstked-layer` fires in the JS,
     *  since the padding is part of the same element). [contentW]/[contentH]
     *  are the box's own full padded size (see [boxSize]). */
    fun hitTestBox(l: Layer, boxW: Float, boxH: Float, worldX: Float, worldY: Float): Boolean {
        val local = worldToLocal(l, worldX, worldY)
        return local.x in -boxW / 2f..boxW / 2f && local.y in -boxH / 2f..boxH / 2f
    }

    fun distance(cx: Float, cy: Float, px: Float, py: Float): Float = hypot(px - cx, py - cy)

    /** Radians — matches `Math.atan2(dy,dx)` in the JS exactly. */
    fun angleRad(cx: Float, cy: Float, px: Float, py: Float): Float = atan2(py - cy, px - cx)

    /**
     * The resize/rotate handle drag, mirroring `onMove()`'s `xform` branch
     * byte for byte: `l.s=clamp(baseS*(dist/baseDist),0.4,4)`,
     * `l.r=round(baseR+(ang-baseAng)*180/PI)`. [baseAngRad]/[curAngRad] are
     * RADIANS in (as [angleRad] returns); the result's rotation is DEGREES
     * (as [Layer.r] stores it), rounded to the nearest whole degree exactly
     * like `Math.round` in the JS.
     */
    fun gestureTransform(baseS: Float, baseRDeg: Float, baseDist: Float, baseAngRad: Float, curDist: Float, curAngRad: Float): Point {
        val safeBase = if (baseDist == 0f) 1f else baseDist
        val s = (baseS * (curDist / safeBase)).coerceIn(MIN_SCALE, MAX_SCALE)
        val r = baseRDeg + (curAngRad - baseAngRad) * (180f / PI.toFloat())
        return Point(s, r.roundToInt().toFloat())
    }

    /** Composite-time scale factors — mirrors the save handler exactly:
     *  `sx=OUT/r.width`, `sy=OUT/r.height`, `sMin=min(sx,sy)`. Layer
     *  POSITION uses the (possibly non-uniform) [sx]/[sy]; font/stroke
     *  SIZE uses the uniform [sMin] so glyphs never stretch even when the
     *  stage itself isn't square. */
    data class CompositeScale(val sx: Float, val sy: Float, val sMin: Float)

    fun compositeScale(stageW: Float, stageH: Float, out: Float): CompositeScale {
        val sx = if (stageW <= 0f) 1f else out / stageW
        val sy = if (stageH <= 0f) 1f else out / stageH
        return CompositeScale(sx, sy, min(sx, sy))
    }

    /** Where layer [l]'s centre lands on the OUT×OUT composite canvas. */
    fun compositePosition(l: Layer, scale: CompositeScale): Point = Point(l.x * scale.sx, l.y * scale.sy)

    /** `object-fit:contain` — the rect [contentW]×[contentH] scales to fit
     *  inside [boxW]×[boxH] preserving aspect ratio, centred. Used for the
     *  LIVE EDITOR PREVIEW's `.cpstked-baseimg`. NOT used at save time: the
     *  save handler's own `octx.drawImage(baseImg,0,0,OUT,OUT)` stretches
     *  the base image to fill the square output ignoring aspect ratio —
     *  a real quirk of the JS being mirrored deliberately (not a bug in
     *  this port) — see [ToolsTabStickerEditor]'s save method.
     */
    data class ContainRect(val x: Float, val y: Float, val w: Float, val h: Float)

    fun objectFitContain(boxW: Float, boxH: Float, contentW: Float, contentH: Float): ContainRect {
        if (contentW <= 0f || contentH <= 0f || boxW <= 0f || boxH <= 0f) return ContainRect(0f, 0f, boxW, boxH)
        val scale = min(boxW / contentW, boxH / contentH)
        val w = contentW * scale
        val h = contentH * scale
        return ContainRect((boxW - w) / 2f, (boxH - h) / 2f, w, h)
    }
}
