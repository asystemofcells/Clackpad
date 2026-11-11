package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * SPACE-BAR ANIMATIONS — native port of keyboard.html's `CFG.spaceAnim` cap
 * effects (CSS `.spfx`/`.spflame`/`.spburst`/`.spscene-sprite`, `fireSpaceOneShot`
 * ~10051-10062/10142-10147) and its always-on slide-reveal
 * (`attachSpaceSlide`, ~6952-7005 + its `.cpsp-well` CSS). The pure timing/
 * geometry math (axis lock/clamp, snap-back curve, pulse colour cycle, burst
 * dot positions) is [SpaceBarFxMath] (unit-tested); this class owns the
 * `Canvas`/`Paint` side and the small bit of touch-session state a live board
 * needs (the current drag offset, the in-flight one-shot's start time).
 *
 * THE SLIDE KEEPS THE KEY'S SHAPE: the JS moves the whole cap element over a
 * well at the cap's rest position, which on this board made the key's overall
 * silhouette change mid-pull (a cap standing out past the key's own edge, a
 * well that only partly matched the cap beside it). Here the key's resting
 * outline is the silhouette for the whole gesture and the snap-back: the cap
 * slides INSIDE it, clipped to it, over the well that fills what the cap has
 * uncovered — [drawSliding], with [SpaceSlideGeometry] for where. The fx
 * overlay is not part of the key's body, but it rides the cap, so it is confined
 * to the same outline while the cap is displaced ([drawOverSliding]): flames and
 * stars never cross onto a neighbouring key or the caps tab, and the glow / pulse
 * halo, which is meant to light up beyond the key, only by [HALO_ALLOWANCE_DU] (one
 * key gap) — reached smoothly over the first [HALO_FEATHER_DU] of pull rather than the
 * moment the cap leaves the dead zone. At rest the overlay is drawn exactly as before
 * ([drawOver]).
 *
 * CALL SHAPE mirrors the JS's own event split: [onPress] on `touchstart`
 * (captures the cap's rect and, for `burst`/`scene`, stamps the one-shot's start
 * time — `fireSpaceOneShot` fires from the SAME `setPress(true)` the JS's splash
 * effect does), [onDrag] on `touchmove` (the CALLER resolves `armedGlyph`/`armed`
 * — [SpacebarPullDetector]'s own gesture classification and the language/
 * vernacular state `wellGlyph()` reads both live outside this class), and
 * [onRelease] on `touchend`/`touchcancel` (starts the snap-back).
 */
class SpaceBarFx {

    private var anim: String = "none"
    private var accent: Int = SkinTokens.hex("#8E7BFF")
    private var reducedMotion: Boolean = false

    private var capRect = RectF()
    private var dragging = false
    private var dragDx = 0.0
    private var dragDy = 0.0
    private var armedGlyph: String? = null
    private var armed = false

    private var releasing = false
    private var releaseStartMs = 0L
    private var releaseFromCx = 0.0
    private var releaseFromCy = 0.0

    private var oneShotKind: String? = null
    private var oneShotStartMs = 0L

    /** `CFG.spaceAnim` / the resolved accent colour (`--v`/`glowColor`) / the
     *  reduced-motion signal. */
    fun configure(anim: String, accent: Int, reducedMotion: Boolean) {
        this.anim = if (anim in KbConfig.SPACE_ANIMS) anim else "none"
        this.accent = accent
        this.reducedMotion = reducedMotion
        dropSoftMask()
    }

    /** `touchstart` on the space key. [capRect] is DESIGN units (the same rect
     *  the caller draws the key body in). */
    fun onPress(capRect: RectF) {
        this.capRect = RectF(capRect)
        dragging = true
        dragDx = 0.0
        dragDy = 0.0
        armedGlyph = null
        armed = false
        releasing = false
        softKeyValid = false   // a new gesture: whatever outline the cached halo mask was cut for is not trusted
        if (!reducedMotion && (anim == "burst" || anim == "scene")) {
            oneShotKind = anim
            oneShotStartMs = SystemClock.uptimeMillis()
        }
    }

    /** `touchmove`. [dx]/[dy] are raw pointer deltas from the press point (same
     *  convention as [SpacebarPullDetector]); [armedGlyph]/[armed] are supplied
     *  by the caller, which alone knows the language/vernacular state
     *  `wellGlyph()` needs (`attachSpaceSlide`'s own `wellGlyph`, ~6961-6968). */
    fun onDrag(dx: Double, dy: Double, armedGlyph: String?, armed: Boolean) {
        dragDx = dx
        dragDy = dy
        this.armedGlyph = armedGlyph
        this.armed = armed
    }

    /** `touchend`/`touchcancel`. Starts the 160ms snap-back from wherever the cap
     *  currently sits. */
    fun onRelease() {
        if (dragging) {
            val (cx, cy) = SpaceBarFxMath.capOffset(dragDx, dragDy, capRect.width().toDouble(), capRect.height().toDouble())
            releaseFromCx = cx
            releaseFromCy = cy
            releasing = true
            releaseStartMs = SystemClock.uptimeMillis()
        }
        dragging = false
        armed = false
    }

    /** The cap's current visual offset from rest, DESIGN-unit px: the live
     *  clamped/axis-locked drag while [dragging], the 160ms snap-back curve
     *  right after release, or `(0,0)` at rest. Non-zero means the key is drawn
     *  by [drawSliding] (which shifts the cap by it, inside the key's outline). */
    fun capOffset(nowMs: Long): PointF {
        if (dragging) {
            val (cx, cy) = SpaceBarFxMath.capOffset(dragDx, dragDy, capRect.width().toDouble(), capRect.height().toDouble())
            return PointF(cx.toFloat(), cy.toFloat())
        }
        if (releasing) {
            val elapsed = (nowMs - releaseStartMs).toDouble()
            if (elapsed >= 160.0) {
                releasing = false
                dropSoftMask()   // the gesture is over: the halo's mask bitmap is not kept for the life of the view
                return PointF(0f, 0f)
            }
            val p = SpaceBarFxMath.snapBackProgress(elapsed)
            return PointF((releaseFromCx * (1 - p)).toFloat(), (releaseFromCy * (1 - p)).toFloat())
        }
        return PointF(0f, 0f)
    }

    private val wellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wellTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val settlePaint = Paint()
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    private val geometry = SpaceSlideGeometry()
    private val wellRegion = Path()
    private val outlineBounds = RectF()
    private val sliverAt = PointF()
    private val maskPath = Path()
    private val maskMatrix = Matrix()

    /** TEST-ONLY mutation hook: grows [confine]'s mask by this fraction about the outline's
     *  centre, as if the clip were sloppy. The silhouette tests turn it on to prove they would
     *  notice a cap that overflows the key's outline by a few px ([SpaceSlideSilhouetteTest]). */
    internal var confineInflationForTest = 0f

    /** TEST-ONLY: the well's inset from the key's outline ([SpaceSlideGeometry.EDGE_INSET_PX] unless a
     *  test turns it off to show what the inset prevents — an accent hairline along a bowed outline). */
    internal var wellEdgeInsetForTest = SpaceSlideGeometry.EDGE_INSET_PX

    /** [outline] as the mask the confine steps use: itself, or (only when a test turns [confineInflationForTest] on)
     *  grown about its centre. Leaves the mask's bounds in [outlineBounds]. */
    private fun maskFor(outline: Path): Path {
        outline.computeBounds(outlineBounds, true)
        val inflate = confineInflationForTest
        if (inflate == 0f) return outline
        maskMatrix.setScale(1f + inflate, 1f + inflate, outlineBounds.centerX(), outlineBounds.centerY())
        maskPath.set(outline)
        maskPath.transform(maskMatrix)
        maskPath.computeBounds(outlineBounds, true)
        return maskPath
    }

    /**
     * Runs [draw] with everything it paints confined to [outline] — the single
     * "clip to the key's resting outline" step every part of a sliding space
     * key goes through. An anti-aliased mask rather than `clipPath`, so the
     * rim is smooth on every pipeline (the GL canvas of Android 9 aliases
     * clip edges); the offscreen layer is only live while the key is sliding.
     */
    fun confine(canvas: Canvas, outline: Path, draw: () -> Unit) {
        val mask = maskFor(outline)
        val layer = canvas.saveLayer(outlineBounds, null)
        // [draw] may move the canvas (the slide's own translate): the mask below
        // must land on the outline where it stands, so undo whatever it leaves.
        val inner = canvas.save()
        draw()
        canvas.restoreToCount(inner)
        // DST_OUT through the INVERSE of the outline: erases everything the
        // outline does not cover (with its own anti-aliased coverage on the
        // rim). A plain DST_IN would only touch the pixels the path itself
        // covers and leave the rest of the layer untouched.
        mask.toggleInverseFillType()
        canvas.drawPath(mask, maskPaint)
        mask.toggleInverseFillType()
        canvas.restoreToCount(layer)
    }

    /**
     * The whole space key while its cap is displaced by [offset] (the value of
     * [capOffset], DESIGN units): `.cpsp-well` (keyboard.html 2453-2457) + the
     * slide of the cap over it, with the key's SILHOUETTE held at its resting
     * [outline] ([KeycapPainter.spaceSlideOutline], view px) the whole time:
     *
     *  1. [drawCap] at rest — the key as it stands, so its frame (drop shadow,
     *     stone's ring, jelly's border) stays put exactly as at rest. Only when
     *     [capHasArt]: with no cap body there is no frame to keep, and a bare glyph
     *     drawn twice (here and shifted) would show doubled, and brighter, as the
     *     well fades out under it at the end of every snap-back;
     *  2. the well, filling only what the cap has uncovered
     *     ([SpaceSlideGeometry.uncovered]) — accent, brightened `1.18x` once
     *     [armed] — with its action glyph centred in the visible sliver;
     *  3. [drawCap] again, shifted by [offset] and [confine]d to [outline]: the
     *     cap (bevel, highlight, shadow and all) slides INSIDE the key and
     *     never past it — not over the neighbours, not over the caps tab.
     *
     *  [capHasArt] false (holo: no cap body, only a glyph) shows the well across
     *  the whole outline instead, the CSS well's own look. [drawCap] must paint
     *  the cap exactly as the key rests; it is called with the canvas already
     *  shifted for the slide (the second time). The well stays under the cap
     *  until it is home — through the whole 160ms snap-back (the JS drops
     *  `.show` at 140ms, which left the last stretch with a hole in the key).
     *
     *  THE LAST STRETCH HOME: steps 2-3 are painted over the key as it rests, so within
     *  [SpaceBarFxMath.SETTLE_DU] of home they fade in from it
     *  ([SpaceBarFxMath.settleWeight]) instead of being laid at full strength on top.
     *  Two caps on one another double-blend their anti-aliased rim and translucent
     *  highlight row, so a sliding key that is only a pixel from home is still brighter
     *  along its top edge than the key at rest; the snap-back would then end in one frame
     *  where that row dims and the last sliver of well disappears together. Faded in, the
     *  last sliding frame IS the home frame (only the well's own hairline and the shifted
     *  cap's rim go, smoothly, with the offset).
     */
    fun drawSliding(canvas: Canvas, scale: Float, offset: PointF, outline: Path, capHasArt: Boolean, drawCap: () -> Unit) {
        val offXpx = offset.x * scale
        val offYpx = offset.y * scale
        val settle = if (capHasArt) SpaceBarFxMath.settleWeight(hypot(offset.x, offset.y).toDouble()).toFloat() else 1f
        if (capHasArt) drawCap()
        val settleAlpha = (settle * 255f + .5f).toInt()
        if (settleAlpha <= 0) return // not a level of it left to show: the key at rest, drawn above, is the frame
        var settleLayer = -1
        if (settleAlpha < 255) {
            outline.computeBounds(outlineBounds, true)
            outlineBounds.inset(-2f, -2f)
            settlePaint.alpha = settleAlpha
            settleLayer = canvas.saveLayer(outlineBounds, settlePaint)
        }
        wellPaint.shader = null
        wellPaint.colorFilter = null
        wellPaint.color = scaleBrightness(accent, if (armed && dragging) 1.18f else 1f)
        // No cap body to uncover it gradually (holo): the well is the whole box, so over the
        // last [SpaceBarFxMath.DEAD_ZONE] of the snap-back it fades out with the cap's return
        // instead of the box vanishing in one frame once the cap is home.
        val fade = if (capHasArt) 1f else (hypot(offset.x, offset.y) / SpaceBarFxMath.DEAD_ZONE.toFloat()).coerceIn(0f, 1f)
        wellPaint.alpha = (fade * 255f).toInt()
        wellTextPaint.alpha = (fade * 255f).toInt()
        if (capHasArt) {
            geometry.uncovered(outline, offXpx, offYpx, wellRegion, edgeInset = wellEdgeInsetForTest)
            canvas.drawPath(wellRegion, wellPaint)
        } else {
            canvas.drawPath(outline, wellPaint)
        }
        val glyph = armedGlyph

        confine(canvas, outline) {
            if (glyph != null) {
                // round-10/item7 — "sliding has to quickly reveal what would get
                // triggered": the well div in keyboard.html is the SAME size as the
                // cap with the glyph centred in it by flexbox, but the cap's own live
                // offset never exceeds `0.45*capW`/`1.05*capH` (SpaceBarFxMath.capOffset's
                // own clamp) — short of the 50% mark the glyph sits at — so the cap
                // sat on TOP of the glyph for the ENTIRE drag. The glyph is instead
                // centred in whichever sliver is ALREADY exposed ([SpaceSlideGeometry.
                // sliverCentre]). [SpacebarPullDetector]'s own release thresholds
                // (28px/34px) are untouched by this — only where the glyph is drawn.
                val at = geometry.sliverCentre(outline, offXpx, offYpx, sliverAt)
                wellTextPaint.textSize = 46f * scale
                val fm = wellTextPaint.fontMetrics
                canvas.drawText(glyph, at.x, at.y - (fm.ascent + fm.descent) / 2f, wellTextPaint)
            }
            canvas.translate(offXpx, offYpx)
            drawCap()
        }
        if (settleLayer >= 0) canvas.restoreToCount(settleLayer)
    }

    private fun scaleBrightness(color: Int, mul: Float): Int {
        fun ch(c: Int, shift: Int) = ((c ushr shift) and 0xFF)
        fun up(v: Int) = (v * mul).toInt().coerceIn(0, 255)
        val a = ch(color, 24)
        return (a shl 24) or (up(ch(color, 16)) shl 16) or (up(ch(color, 8)) shl 8) or up(ch(color, 0))
    }

    private val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val softApplyPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val softMaskCanvas = Canvas()
    private var softMask: Bitmap? = null
    private var softBlurSigma = -1f

    // What the cached [softMask] was built for: the resting outline's bounds and the two distances ([confineSoft]). The
    // outline is the same for the whole pull and snap-back, and the distances stop changing once the cap is
    // [HALO_FEATHER_DU] out, so the mask is built a few times at the start of a pull and not again until the next one.
    private var softKeyValid = false
    private var softKeyBounds = RectF()
    private var softKeyInner = 0f
    private var softKeyOuter = 0f

    /** TEST-ONLY: how many times the soft halo mask has been (re)built, and whether a bitmap is still held. */
    internal var softMaskBuildsForTest = 0
    internal fun softMaskHeldForTest(): Boolean = softMask != null

    /** Lets go of the cached halo mask and its bitmap (the gesture is over, or the effect was reconfigured). */
    private fun dropSoftMask() {
        softKeyValid = false
        softMask = null
    }

    /** How far past the key's resting outline the current effect may paint once the cap is well out, in design
     *  units: a glow / pulse halo is the one effect that is MEANT to light up beyond the key, by one key gap; flames,
     *  the burst's dots and the scene's star stay inside the key. */
    internal fun overlayReachDu(): Float = if (anim == "glow" || anim == "pulse") HALO_ALLOWANCE_DU else 0f

    /**
     * How far along from "the halo as it is at rest" (0) to "the halo confined to one key gap" (1) a cap [offsetDu]
     * design units from home is: linear over [HALO_FEATHER_DU] of pull, quantised to 1/[FEATHER_STEPS] so the cached
     * mask is reused between nearby frames. A tap that drifts a few dp (or the last stretch of a snap-back) therefore
     * narrows the halo a little, not all at once. (The curve the narrowing follows is [haloOuterDu]'s.)
     */
    internal fun haloFeather(offsetDu: Float): Float {
        val s = (offsetDu / HALO_FEATHER_DU).coerceIn(0f, 1f)
        return Math.round(s * FEATHER_STEPS) / FEATHER_STEPS.toFloat()
    }

    /** The distance (design units) past which a halo at feather [t] is gone: [HALO_REST_OUTER_DU] at rest,
     *  [HALO_ALLOWANCE_DU] once confined. A halo is a blur that is nearly flat close to the key and then dies away, so
     *  the visible halo hardly changes while the mask sweeps in from the far tail: the first [FEATHER_KNEE] of the
     *  feather brings the mask in to [HALO_KNEE_OUTER_DU] (where it starts to touch the halo) and the rest sweeps the
     *  dense part, at a constant rate — the halo then fades out evenly over the pull instead of holding on and
     *  collapsing in the last few dp. */
    internal fun haloOuterDu(t: Float): Float =
        if (t <= FEATHER_KNEE) HALO_REST_OUTER_DU + (HALO_KNEE_OUTER_DU - HALO_REST_OUTER_DU) * (t / FEATHER_KNEE)
        else HALO_KNEE_OUTER_DU + (HALO_ALLOWANCE_DU - HALO_KNEE_OUTER_DU) * ((t - FEATHER_KNEE) / (1f - FEATHER_KNEE))

    /** The distance (design units) up to which a halo at feather [t] is kept whole: [HALO_REST_INNER_DU] at rest,
     *  the outline itself once confined — [haloOuterDu] less a soft edge that narrows from [HALO_REST_SOFT_DU] to one
     *  key gap. */
    internal fun haloInnerDu(t: Float): Float =
        max(0f, haloOuterDu(t) - (HALO_REST_SOFT_DU + (HALO_ALLOWANCE_DU - HALO_REST_SOFT_DU) * t))

    /**
     * Like [confine], but the mask is SOFT: whatever [draw] paints is kept whole up to [innerPx] beyond [outline],
     * fades out between there and [outerPx], and is gone past that. A halo cut off by a hard edge one key gap out
     * reads as a pink / violet rectangle hugging the key; fading over the same distance reads as a halo that is simply
     * not as wide. The mask is the outline grown by the mean of the two and blurred so that it is ~98% at [innerPx] and
     * ~2% at [outerPx] ([softMask], cached: see [softKeyValid]).
     */
    private fun confineSoft(canvas: Canvas, outline: Path, innerPx: Float, outerPx: Float, draw: () -> Unit) {
        val region = maskFor(outline)
        val sameKey = softKeyValid && softKeyBounds == outlineBounds && softKeyInner == innerPx && softKeyOuter == outerPx
        softKeyBounds.set(outlineBounds)
        outlineBounds.inset(-(outerPx + 2f), -(outerPx + 2f))
        val left = floor(outlineBounds.left).toInt()
        val top = floor(outlineBounds.top).toInt()
        val w = max(1, ceil(outlineBounds.right).toInt() - left)
        val h = max(1, ceil(outlineBounds.bottom).toInt() - top)
        outlineBounds.set(left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat())
        val layer = canvas.saveLayer(outlineBounds, null)
        val inner = canvas.save()
        draw()
        canvas.restoreToCount(inner)
        // ARGB, not ALPHA_8: an alpha-only image is a COVERAGE mask, under which DST_IN keeps the layer whole.
        var bmp = softMask
        val resized = bmp == null || bmp.width != w || bmp.height != h
        if (resized) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            softMask = bmp
        }
        if (resized || !sameKey) {
            if (!resized) bmp!!.eraseColor(Color.TRANSPARENT)
            val sigma = max(0.5f, (outerPx - innerPx) / 4f)
            if (softBlurSigma != sigma) {
                softBlurSigma = sigma
                // BlurMaskFilter's radius -> sigma is 0.57735 * radius + 0.5
                softPaint.maskFilter = BlurMaskFilter(max(0.5f, (sigma - 0.5f) / 0.57735f), BlurMaskFilter.Blur.NORMAL)
            }
            softPaint.strokeWidth = innerPx + outerPx   // grown by half of it: the mean of the two distances
            softMaskCanvas.setBitmap(bmp)
            softMaskCanvas.translate(-left.toFloat(), -top.toFloat())
            softMaskCanvas.drawPath(region, softPaint)
            softMaskCanvas.setBitmap(null)
            softKeyValid = true
            softMaskBuildsForTest++
            softKeyInner = innerPx
            softKeyOuter = outerPx
        }
        canvas.drawBitmap(bmp!!, left.toFloat(), top.toFloat(), softApplyPaint)
        canvas.restoreToCount(layer)
    }

    /** Whether the overlay has anything to paint at [nowMs]: always for the continuous effects, only until the
     *  one-shot has run out for `burst` / `scene` — afterwards [drawOver] draws nothing, and a pull or snap-back
     *  need not pay for an offscreen layer to prove it. (The one-shot clears itself in its own draw, so the first
     *  frame after it ends is still drawn.) */
    private fun overlayHasWork(): Boolean = when (anim) {
        "burst", "scene" -> oneShotKind != null
        else -> true
    }

    /**
     * The fx overlay while the cap is displaced by [offset] (the value of [capOffset], DESIGN units). It rides the
     * cap exactly as before — the key's own body is clipped to [outline], the key's RESTING outline (view px), and an
     * overlay that slid with the cap unclipped carried flames and halos off the key, onto the neighbouring keys and
     * the caps tab. Now it is confined: to the outline itself for flames / burst / scene, and for a glow / pulse
     * halo to the outline plus one key gap, fading out over it ([confineSoft]) — the halo narrows from its resting
     * reach to that over the first [HALO_FEATHER_DU] of pull ([haloFeather]) so a tap that drifts a hair does not
     * flicker it away and back. At rest [drawOver] draws it unclipped, as it always did.
     */
    fun drawOverSliding(canvas: Canvas, capRect: RectF, scale: Float, offset: PointF, outline: Path, nowMs: Long) {
        if (reducedMotion || anim == "none" || !overlayHasWork()) return
        val draw = {
            canvas.translate(offset.x * scale, offset.y * scale)
            drawOver(canvas, capRect, scale, nowMs)
        }
        if (overlayReachDu() > 0f) {
            val t = haloFeather(hypot(offset.x, offset.y))
            confineSoft(canvas, outline, haloInnerDu(t) * scale, haloOuterDu(t) * scale, draw)
        } else {
            confine(canvas, outline, draw)
        }
    }

    /** The continuous/one-shot cap overlay effects — `glow`/`pulse`/`fire` render
     *  every frame while [anim] is set to them; `burst`/`scene` render only for
     *  the ~0.5-0.9s after the [onPress] that started them. [capRect] is DESIGN
     *  units, drawn at [scale]. A no-op under [reducedMotion] for every effect
     *  here (all five are purely decorative motion, unlike the slide-reveal well
     *  above which stays fully functional either way). */
    fun drawOver(canvas: Canvas, capRect: RectF, scale: Float, nowMs: Long) {
        if (reducedMotion) return
        val r = RectF(capRect.left * scale, capRect.top * scale, capRect.right * scale, capRect.bottom * scale)
        when (anim) {
            "glow" -> drawGlow(canvas, r, scale, nowMs.toDouble())
            "pulse" -> drawPulse(canvas, r, scale, nowMs.toDouble())
            "fire" -> drawFire(canvas, r, scale, nowMs.toDouble())
            "burst" -> drawBurst(canvas, r, scale, nowMs)
            "scene" -> drawScene(canvas, r, scale, nowMs)
        }
    }

    /** Single-midpoint ease-in-out `@keyframes`, same shape as
     *  [KeyLightFxMath]'s own private `breathe` — kept as a small local copy
     *  rather than exposing that one, since `spGlow`/`spFlame`'s per-track values
     *  (blur px, spread px, opacity, scale, rotation degrees) are specific to
     *  this class's own drawing, not shared math worth a public API. */
    private fun breathe(elapsedMs: Double, periodMs: Double, a: Double, b: Double): Double {
        val half = periodMs / 2.0
        var t = elapsedMs % periodMs
        if (t < 0) t += periodMs
        val (from, to, frac) = if (t < half) Triple(a, b, t / half) else Triple(b, a, (t - half) / half)
        val eased = (1 - cos(PI * frac)) / 2.0
        return from + (to - from) * eased
    }

    /** `spGlow` (keyboard.html 1263-1266): `.35/.7` opacity halo, `14px/2px ->
     *  34px/7px` blur/spread, 3.4s ease-in-out. */
    private fun drawGlow(canvas: Canvas, r: RectF, scale: Float, nowMs: Double) {
        val blur = breathe(nowMs, 3400.0, 14.0, 34.0) * scale
        val spread = breathe(nowMs, 3400.0, 2.0, 7.0) * scale
        val alpha = breathe(nowMs, 3400.0, 0.35, 0.7)
        fxPaint.shader = null
        fxPaint.style = Paint.Style.STROKE
        fxPaint.strokeWidth = spread.toFloat()
        fxPaint.color = withAlpha(accent, alpha)
        fxPaint.maskFilter = BlurMaskFilter(maxOf(1f, blur.toFloat()), BlurMaskFilter.Blur.NORMAL)
        val corner = r.height() / 2f
        canvas.drawRoundRect(r, corner, corner, fxPaint)
        fxPaint.maskFilter = null
    }

    /** `spPulse` (keyboard.html 1268-1273): a 2s, non-uniform 0/33/66/100%
     *  keyframe cycle through fixed colours (the CSS hardcodes `#8E7BFF`/
     *  `#FF5CA2`/`#3DA5FF` — it does NOT follow the configured accent, so
     *  neither does this) with matching blur/spread swings. */
    private fun drawPulse(canvas: Canvas, r: RectF, scale: Float, nowMs: Double) {
        val color = SpaceBarFxMath.pulseColor(nowMs, PULSE_C0, PULSE_C33, PULSE_C66)
        // blur/spread follow the same three keyframes as the colour (18/3 at 0%
        // and 100%, 40/9 at both 33% and 66% — the CSS's middle two keyframes
        // share one box-shadow size, only the colour differs between them).
        val period = 2000.0
        var t = nowMs % period; if (t < 0) t += period
        val (blur, spread) = when {
            t <= period * 0.33 -> breathe(t, period * 0.66, 18.0, 40.0) to breathe(t, period * 0.66, 3.0, 9.0)
            t <= period * 0.66 -> 40.0 to 9.0
            else -> breathe(t - period * 0.66, period * 0.68, 40.0, 18.0) to breathe(t - period * 0.66, period * 0.68, 9.0, 3.0)
        }
        fxPaint.shader = null
        fxPaint.style = Paint.Style.STROKE
        fxPaint.strokeWidth = (spread * scale).toFloat()
        fxPaint.color = color
        fxPaint.maskFilter = BlurMaskFilter(maxOf(1f, (blur * scale).toFloat()), BlurMaskFilter.Blur.NORMAL)
        val corner = r.height() / 2f
        canvas.drawRoundRect(r, corner, corner, fxPaint)
        fxPaint.maskFilter = null
    }

    private data class FlameSpec(val leftPct: Float, val heightPct: Float, val delayMs: Double)
    private val flames = listOf(
        FlameSpec(.06f, .36f, 100.0),
        FlameSpec(.24f, .50f, 550.0),
        FlameSpec(.43f, .58f, 200.0),
        FlameSpec(.62f, .48f, 700.0),
        FlameSpec(.80f, .38f, 350.0),
    )

    /** `.spflame`/`spFlame` (CSS 1274-1283/1287-1290): 5 blobs, width 13% of the
     *  cap, bottom-anchored 8% up, each on its own phase of a shared 1.1s
     *  ease-in-out cycle (`animation-delay` is NEGATIVE in the CSS — i.e. each
     *  flame starts already that many ms into the cycle — so this adds the
     *  magnitude instead of subtracting it). */
    private fun drawFire(canvas: Canvas, r: RectF, scale: Float, nowMs: Double) {
        val w = r.width()
        val h = r.height()
        for (f in flames) {
            val local = nowMs + f.delayMs
            val scaleY = breathe(local, 1100.0, 1.0, 1.2)
            val scaleX = breathe(local, 1100.0, 1.0, 0.88)
            val rotDeg = breathe(local, 1100.0, -3.0, 4.0)
            val opacity = breathe(local, 1100.0, 0.85, 1.0)

            val flameW = w * 0.13f
            val flameH = h * f.heightPct
            val bottom = r.bottom - h * 0.08f
            val left = r.left + w * f.leftPct
            val cx = left + flameW / 2f
            canvas.save()
            canvas.translate(cx, bottom)
            canvas.rotate(rotDeg.toFloat())
            canvas.scale(scaleX.toFloat(), scaleY.toFloat())
            val rect = RectF(-flameW / 2f, -flameH, flameW / 2f, 0f)
            // CSS `linear-gradient(0deg, #ff3d00 0%, ..., #fff59d 100%)`: 0deg
            // means "to top", so the 0% stop sits at the BOTTOM of the box (the
            // flame's anchor here, `rect.bottom`) and 100% at the TOP (the
            // flame's tip, `rect.top`) — the gradient line runs bottom-to-top,
            // not top-to-bottom.
            fxPaint.shader = LinearGradient(
                0f, rect.bottom, 0f, rect.top,
                intArrayOf(
                    SkinTokens.hex("#ff3d00"), SkinTokens.hex("#ff8f00"),
                    SkinTokens.hex("#ffd54f"), SkinTokens.hex("#fff59d"),
                ),
                floatArrayOf(0f, .45f, .8f, 1f), Shader.TileMode.CLAMP,
            )
            fxPaint.style = Paint.Style.FILL
            fxPaint.alpha = (opacity.coerceIn(0.0, 1.0) * 0.92 * 255).toInt()
            fxPaint.maskFilter = null
            val path = Path().apply {
                moveTo(0f, rect.top)
                cubicTo(rect.right, rect.top, rect.right, rect.bottom, 0f, rect.bottom)
                cubicTo(rect.left, rect.bottom, rect.left, rect.top, 0f, rect.top)
                close()
            }
            canvas.drawPath(path, fxPaint)
            canvas.restore()
        }
        fxPaint.shader = null
        fxPaint.alpha = 255
    }

    /** `spBurst` (keyboard.html 2290-2296), fired once from [onPress]: 8 dots
     *  radiating from the cap's centre along [SpaceBarFxMath.burstOffsets],
     *  staggered [SpaceBarFxMath.burstDelayMs] apart, each a 0.5s ease-out
     *  scale/fade. Gone once the last dot's animation finishes (~560ms total). */
    private fun drawBurst(canvas: Canvas, r: RectF, scale: Float, nowMs: Long) {
        if (oneShotKind != "burst") return
        val pressElapsed = (nowMs - oneShotStartMs).toDouble()
        val cx = r.centerX()
        val cy = r.centerY()
        val baseR = 5.5f * scale
        var anyAlive = false
        SpaceBarFxMath.burstOffsets().forEachIndexed { i, (dx, dy) ->
            val local = pressElapsed - SpaceBarFxMath.burstDelayMs(i)
            if (local < 0.0 || local > 500.0) return@forEachIndexed
            anyAlive = true
            val s = SpaceBarFxMath.burstScale(local)
            val op = SpaceBarFxMath.burstOpacity(local)
            val px = cx + (dx * scale * (local / 500.0)).toFloat()
            val py = cy + (dy * scale * (local / 500.0)).toFloat()
            fxPaint.shader = RadialGradientCache.dotShader(px, py, (baseR * s).toFloat(), accent)
            fxPaint.alpha = (op.coerceIn(0.0, 1.0) * 255).toInt()
            fxPaint.style = Paint.Style.FILL
            canvas.drawCircle(px, py, (baseR * s).toFloat(), fxPaint)
        }
        fxPaint.shader = null
        fxPaint.alpha = 255
        if (!anyAlive && pressElapsed > 560.0) oneShotKind = null
    }

    private val starPath = Path()

    /** `spScenePop` (keyboard.html 2301-2311): one 5-point star, popping up and
     *  rotating over 0.8s, clipped to the cap's own bounds (the JS relies on the
     *  cap's `clip-path` for this; drawn here inside a `save/clipRect` instead). */
    private fun drawScene(canvas: Canvas, r: RectF, scale: Float, nowMs: Long) {
        if (oneShotKind != "scene") return
        val elapsed = (nowMs - oneShotStartMs).toDouble()
        if (elapsed > 900.0) {
            oneShotKind = null
            return
        }
        val p = (elapsed / 800.0).coerceIn(0.0, 1.0)
        val (ty, sc, rot, op) = sceneKeyframe(p)
        canvas.save()
        canvas.clipRect(r)
        canvas.translate(r.centerX(), r.centerY() + ty.toFloat() * scale)
        canvas.rotate(rot.toFloat())
        canvas.scale(sc.toFloat(), sc.toFloat())
        val size = 15f * scale
        buildStarPath(starPath, size)
        fxPaint.shader = null
        fxPaint.style = Paint.Style.FILL
        fxPaint.color = SkinTokens.hex("#FFD54F")
        fxPaint.alpha = (op.coerceIn(0.0, 1.0) * 255).toInt()
        canvas.drawPath(starPath, fxPaint)
        fxPaint.alpha = 255
        canvas.restore()
    }

    /** `spScenePop`'s 4 keyframes (0/35/70/100%) for `(translateY, scale,
     *  rotateDeg, opacity)`, linearly interpolated between whichever pair [p]
     *  falls between (the CSS's own `cubic-bezier(.3,1.4,.4,1)` timing function
     *  is a single easing applied across the WHOLE animation rather than
     *  per-segment; approximated here as linear per-segment since this one-shot
     *  sprite isn't under unit test). */
    private fun sceneKeyframe(p: Double): DoubleArray {
        val marks = doubleArrayOf(0.0, .35, .70, 1.0)
        val ty = doubleArrayOf(0.0, -14.0, -18.0, -22.0)
        val sc = doubleArrayOf(.2, 1.15, 1.0, .6)
        val rot = doubleArrayOf(0.0, 140.0, 220.0, 320.0)
        val op = doubleArrayOf(0.0, 1.0, 1.0, 0.0)
        var seg = marks.size - 2
        for (i in 0 until marks.size - 1) if (p <= marks[i + 1]) { seg = i; break }
        val span = marks[seg + 1] - marks[seg]
        val frac = if (span > 0) ((p - marks[seg]) / span).coerceIn(0.0, 1.0) else 0.0
        fun lerp(a: DoubleArray) = a[seg] + (a[seg + 1] - a[seg]) * frac
        return doubleArrayOf(lerp(ty), lerp(sc), lerp(rot), lerp(op))
    }

    private fun buildStarPath(path: Path, r: Float) {
        path.reset()
        val points = 5
        val inner = r * 0.42f
        for (i in 0 until points * 2) {
            val radius = if (i % 2 == 0) r else inner
            val angle = (Math.PI / points) * i - Math.PI / 2
            val x = (radius * cos(angle)).toFloat()
            val y = (radius * kotlin.math.sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    private fun withAlpha(color: Int, alpha: Double): Int =
        (Math.round(alpha.coerceIn(0.0, 1.0) * 255.0).toInt() shl 24) or (color and 0x00FFFFFF)

    /** Whether the host view needs to keep invalidating: any continuous cap
     *  effect (`glow`/`pulse`/`fire`), a live one-shot (`burst`/`scene`) within
     *  its window, or the slide/snap-back itself in motion. Always `false` under
     *  reduced motion, including for the drag/snap-back — the slide-reveal is
     *  functional either way (see [drawSliding]'s own doc), but a view that is
     *  ALREADY invalidating on every touch move doesn't need this to say so
     *  again; a caller not already doing that would still see [capOffset]
     *  answer correctly on the next draw it does trigger. */
    val animating: Boolean
        get() = !reducedMotion && (
            anim == "glow" || anim == "pulse" || anim == "fire" ||
                oneShotKind != null || releasing
            )

    companion object {
        /** How far (design units) a glow / pulse halo may reach past the key's resting outline while the cap is
         *  displaced: one key gap ([PortraitLayout.COL_GAP]). */
        const val HALO_ALLOWANCE_DU = PortraitLayout.COL_GAP.toFloat()

        /** The pull (design units of cap offset) over which a halo narrows from its resting reach to
         *  [HALO_ALLOWANCE_DU]: ~10 dp at phone density, so a tap that drifts a couple of dp dims it a little. */
        const val HALO_FEATHER_DU = 40f

        /** A halo at rest (a glow / pulse is a blur of at most ~40 du, so visible to ~60 du past the key) is kept
         *  whole to [HALO_REST_INNER_DU] and gone by [HALO_REST_OUTER_DU] — so the mask at the very start of a pull
         *  hardly touches it. [HALO_KNEE_OUTER_DU] is where, as the cap goes out, the mask starts to reach the halo. */
        internal const val HALO_REST_INNER_DU = 72f
        internal const val HALO_REST_OUTER_DU = 112f
        internal const val HALO_KNEE_OUTER_DU = 56f
        internal const val HALO_REST_SOFT_DU = HALO_REST_OUTER_DU - HALO_REST_INNER_DU
        private const val FEATHER_KNEE = 0.35f
        private const val FEATHER_STEPS = 32

        private val PULSE_C0 = SkinTokens.hex("#8E7BFF")
        private val PULSE_C33 = SkinTokens.hex("#FF5CA2")
        private val PULSE_C66 = SkinTokens.hex("#3DA5FF")
    }
}

/** A tiny one-shader-at-a-time cache so [SpaceBarFx.drawBurst] doesn't allocate a
 *  fresh [RadialGradient] per dot per frame — the burst's dot count/size is small
 *  and short-lived, but this keeps the allocation pattern the same as every other
 *  painter in this codebase ([CasePainter]/[KeycapPainter] both cache their
 *  shaders rather than rebuild one every call). */
private object RadialGradientCache {
    fun dotShader(cx: Float, cy: Float, radius: Float, accent: Int): Shader {
        val r = maxOf(radius, 0.01f)
        return android.graphics.RadialGradient(
            cx, cy, r,
            intArrayOf(Color.WHITE, accent, Color.TRANSPARENT),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP,
        )
    }
}
