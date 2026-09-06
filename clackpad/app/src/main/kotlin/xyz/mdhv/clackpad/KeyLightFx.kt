package xyz.mdhv.clackpad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.os.BatteryManager
import android.os.SystemClock

/**
 * KEY-LIGHT EFFECTS — native port of keyboard.html's QMK/Planck-style whole-board
 * lighting (`CFG.keyLightEffect`, CSS 626-647, JS `paintKeyLightOverlay`/
 * `fireKeyLightSplash` ~10070-10087, and the caps-LED charging pulse at CSS
 * 496-497 / JS ~4286). The pure animation-curve math lives in [KeyLightFxMath]
 * (unit-tested); this class owns the `Canvas`/`Paint` side plus the one bit of
 * live platform state neither the JS nor [KeyLightFxMath] needs: whether the
 * device is currently charging (for the caps-LED pulse), read from a
 * [BatteryManager] sticky broadcast via [attach]/[detach].
 *
 * `breathing`/`gradient`/`swirl` are WHOLE-DECK effects — [drawDeckOverlay] paints
 * one overlay rect over the whole board, exactly like the JS's shared `.kloverlay`
 * child (its own doc explains why: candy/jelly already claim both key
 * pseudo-elements, so a shared overlay is what stays safe across every key
 * style). `splash` is the one PER-KEY effect ([onKeyDown] + [drawSplashes]).
 * `modTint` is a `ColorFilter` ([modTintFilter]) the caller applies to
 * non-letter/non-space keys' own paint, matching the CSS's
 * `filter:brightness(1.1) contrast(1.08)` on `.cpk:not(.letterkey):not(.cpspace)`.
 */
class KeyLightFx {

    private var effect: String = "none"
    private var color: Int = SkinTokens.hex("#8E7BFF")
    private var modTint: Boolean = false
    private var reducedMotion: Boolean = false

    private var charging = false
    private var batteryReceiver: BroadcastReceiver? = null
    /** item10-f — battery percentage (0-100), or -1 before the first sticky
     *  broadcast lands (there always is one immediately on [attach], since
     *  ACTION_BATTERY_CHANGED is a sticky broadcast — same guarantee
     *  [charging] already relies on). Public var, not just a private field
     *  behind a getter, so a render test can stub it directly without
     *  simulating a broadcast (see NativeKeyboardViewRenderTest's battery
     *  caps-tab cases) — this class has no opinion on `caps_mode`, only the
     *  raw battery state, same division of labour as [charging]. */
    var level: Int = -1

    private data class Splash(val rect: RectF, val startMs: Long)
    private val splashes = ArrayList<Splash>()

    /** `CFG.keyLightEffect`/`keyLightColor` (already resolved to `glowColor` when
     *  blank, per keyboard.html's own `var(--kl-color,var(--v))` CSS fallback —
     *  the caller resolves that, this class just takes the final [color]) /
     *  `modTint` / the reduced-motion signal. */
    fun configure(effect: String, color: Int, modTint: Boolean, reducedMotion: Boolean) {
        this.effect = if (effect in KbConfig.KEY_LIGHT_EFFECTS) effect else "none"
        this.color = color
        this.modTint = modTint
        this.reducedMotion = reducedMotion
    }

    /** `fireKeyLightSplash` (keyboard.html ~10082-10087), called from `setPress(true)`
     *  when `CFG.keyLightEffect==='splash'`. [keyId] is accepted for API symmetry
     *  with a future per-key de-dup need but unused today — a key held down twice
     *  in a row (a second `ACTION_DOWN` before the first ring finishes) is meant
     *  to spawn a second ring, exactly like the JS appending a fresh `.klsplash`
     *  child every press with no de-dup of its own. Skips entirely under reduced
     *  motion (there's no static "final frame" of an expanding ring worth
     *  freezing on, unlike breathing/swirl below). */
    fun onKeyDown(keyId: String, rect: RectF) {
        if (effect != "splash" || reducedMotion) return
        splashes.add(Splash(RectF(rect), SystemClock.uptimeMillis()))
    }

    /** `klBreathe`'s brightness multiplier for the whole deck, `1f` when the
     *  effect isn't `"breathing"` (or motion is reduced — frozen at the resting
     *  `1.0`, the animation's own `0%`/`100%` value). The caller is expected to
     *  apply this as a paint-level brightness (e.g. a `ColorMatrix` scale) over
     *  whatever it draws for the deck this frame. */
    fun deckBrightness(nowMs: Long): Float =
        if (effect == "breathing" && !reducedMotion) KeyLightFxMath.deckBrightness(nowMs.toDouble()).toFloat() else 1f

    private val overlayPaint = Paint()

    /**
     * `.kloverlay.kl-gradient`/`.kl-swirl` (keyboard.html 10073-10079): a
     * whole-deck overlay compositing with `mix-blend-mode:overlay`, approximated
     * the same way [CasePainter.drawGraniteGrain] already does elsewhere in this
     * codebase — `PorterDuffXfermode(PorterDuff.Mode.OVERLAY)` — for consistency
     * (that call site works across this project's whole supported API range, so
     * there's no need for a separate `BlendMode`-API-29 branch here). No-op for
     * every other effect. [deckRect] is DESIGN units; multiplied by [scale]
     * (kept separate rather than folded into the rect, matching [ChinDotMatrix]'s
     * convention) so the gradient math below stays in the same units as the CSS
     * percentages it's ported from.
     */
    fun drawDeckOverlay(canvas: Canvas, deckRect: RectF, scale: Float, nowMs: Long) {
        val rect = RectF(deckRect.left * scale, deckRect.top * scale, deckRect.right * scale, deckRect.bottom * scale)
        when (effect) {
            "gradient" -> {
                // linear-gradient(180deg, transparent 0%, color 160%), opacity .6
                overlayPaint.shader = LinearGradient(
                    rect.left, rect.top, rect.left, rect.top + rect.height() * 1.6f,
                    Color.TRANSPARENT, color, Shader.TileMode.CLAMP,
                )
                overlayPaint.alpha = (0.6f * 255).toInt()
                overlayPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
                canvas.drawRect(rect, overlayPaint)
            }
            "swirl" -> {
                val hueDeg = if (reducedMotion) 0.0 else KeyLightFxMath.swirlHueDeg(nowMs.toDouble())
                val swirlColor = rotateHue(color, hueDeg)
                // linear-gradient(115deg, color, transparent 40%, color 70%, transparent), opacity .55 —
                // same CSS corner-to-corner line geometry every other linear gradient in this codebase
                // uses ([SkinShaders.linear]/[SkinTokens.cssGradientLine]), not an ad hoc half-diagonal
                // (which under-ran the box and read as one hard-edged stripe instead of two soft bands).
                overlayPaint.shader = SkinShaders.linear(
                    rect, 115f,
                    listOf(
                        GradientStop(0f, swirlColor), GradientStop(.4f, Color.TRANSPARENT),
                        GradientStop(.7f, swirlColor), GradientStop(1f, Color.TRANSPARENT),
                    ),
                )
                overlayPaint.alpha = (0.55f * 255).toInt()
                overlayPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
                canvas.drawRect(rect, overlayPaint)
            }
            else -> return
        }
        overlayPaint.shader = null
        overlayPaint.xfermode = null
    }

    /** `hue-rotate(deg)` approximated as an HSV hue rotation of [base] — close
     *  enough for a single flat overlay colour (the actual CSS filter operates
     *  per composited pixel across the whole subtree; this class only ever needs
     *  it on the one solid [color] the swirl gradient is built from). */
    private fun rotateHue(base: Int, deg: Double): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)
        hsv[0] = ((hsv[0] + deg) % 360.0).toFloat()
        if (hsv[0] < 0f) hsv[0] += 360f
        return (base and 0xFF000000.toInt()) or (Color.HSVToColor(hsv) and 0x00FFFFFF)
    }

    private val splashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** `.klsplash` (keyboard.html 638-641): an expanding, fading ring per pressed
     *  key, removed 560ms after [onKeyDown] (matching the JS's own
     *  `setTimeout(...,560)` — 10ms past the 550ms animation so the very last
     *  frame is never truncated). [rects] are DESIGN units, scaled the same way
     *  [drawDeckOverlay] scales its own rect. */
    fun drawSplashes(canvas: Canvas, scale: Float, nowMs: Long) {
        if (splashes.isEmpty()) return
        val it = splashes.iterator()
        while (it.hasNext()) {
            val s = it.next()
            val elapsed = (nowMs - s.startMs).toDouble()
            if (elapsed >= 560.0) {
                it.remove()
                continue
            }
            val radius = KeyLightFxMath.splashRadiusPx(elapsed).toFloat() * scale
            val opacity = KeyLightFxMath.splashOpacity(elapsed)
            if (radius <= 0f) continue
            splashPaint.strokeWidth = radius
            splashPaint.color = withAlpha(color, opacity)
            val inset = radius / 2f
            val r = RectF(
                s.rect.left * scale - inset, s.rect.top * scale - inset,
                s.rect.right * scale + inset, s.rect.bottom * scale + inset,
            )
            val corner = r.height() / 2f
            canvas.drawRoundRect(r, corner, corner, splashPaint)
        }
    }

    private fun withAlpha(color: Int, alpha: Double): Int =
        (Math.round(alpha.coerceIn(0.0, 1.0) * 255.0).toInt() shl 24) or (color and 0x00FFFFFF)

    /** `html.kl-modtint .cpk:not(.letterkey):not(.cpspace)`
     *  (`filter:brightness(1.1) contrast(1.08)`, keyboard.html 645-646). `null`
     *  when [modTint] is off — the caller should skip setting a filter at all,
     *  rather than set-and-clear one every key. */
    val modTintFilter: ColorFilter?
        get() = if (modTint) ColorMatrixColorFilter(MOD_TINT_MATRIX) else null

    /** `cpcapspulse` (CSS 496-497 / JS ~4286): only meaningful while the caller
     *  has already established `caps_mode=="battery"` — this class has no
     *  opinion on that pref, it only knows [charging] (via [attach]) and
     *  [reducedMotion]. Returns `1f` (no pulse) otherwise. */
    fun capsPulseBrightness(nowMs: Long): Float =
        if (charging && !reducedMotion) KeyLightFxMath.capsPulseBrightness(nowMs.toDouble()).toFloat() else 1f

    /** Whether the host view needs to keep invalidating: breathing/swirl animate
     *  continuously (unless motion is reduced), any live splash ring needs
     *  frames until it expires, and the caps pulse needs frames while actually
     *  charging (and not reduced). */
    val animating: Boolean
        get() = (!reducedMotion && (effect == "breathing" || effect == "swirl")) ||
            splashes.isNotEmpty() ||
            (charging && !reducedMotion)

    /** Registers the [BatteryManager.ACTION_BATTERY_CHANGED] sticky-broadcast
     *  receiver [capsPulseBrightness] needs to know [charging]. Idempotent —
     *  a second call while already attached is a no-op. Call from the host
     *  view's `onAttachedToWindow`. */
    fun attach(context: Context) {
        if (batteryReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                // item10-f — same broadcast, same receiver: the battery-lamp
                // caps tab needs the level, not just charging.
                val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (rawLevel >= 0 && scale > 0) level = rawLevel * 100 / scale
            }
        }
        batteryReceiver = receiver
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    /** Unregisters the receiver [attach] installed. Safe to call when not
     *  attached (or twice). Call from the host view's `onDetachedFromWindow`. */
    fun detach(context: Context) {
        batteryReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        batteryReceiver = null
    }

    private companion object {
        /** `filter:brightness(1.1) contrast(1.08)` as one combined 4x5 Android
         *  `ColorMatrix` (brightness applied first, then contrast, matching the
         *  CSS filter list's left-to-right order): `out = in*1.1*1.08 +
         *  127.5*(1-1.08)`. */
        val MOD_TINT_MATRIX: ColorMatrix = run {
            val brightness = 1.1f
            val contrast = 1.08f
            val scale = brightness * contrast
            val translate = 127.5f * (1f - contrast)
            ColorMatrix(
                floatArrayOf(
                    scale, 0f, 0f, 0f, translate,
                    0f, scale, 0f, 0f, translate,
                    0f, 0f, scale, 0f, translate,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
        }
    }
}
