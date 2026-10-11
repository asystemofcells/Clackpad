package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * WAVE D — THE VOICE DICTATION TAB. Register once: `ToolsTabVoice.register()`.
 *
 * Native port of `assets/keyboard.html`'s `renderVoiceTab()`
 * (~13008-13090) and its `.cpvoice-*` CSS (~2020-2077): five staggered
 * "ripple" rings behind a central mic glyph, a tap/hold mode-switch pill
 * top-right, a live partial-transcript line, and a status line whose text
 * depends on [ToolsCapabilities.privateMode] / the current voice state.
 *
 * EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS — same discipline as
 * [ClipTabView]/[GifTabView]: [onDraw] wraps its whole body in one
 * `canvas.scale(env.scale, env.scale)`, every constant is the literal CSS
 * pixel number from the `.cpvoice-*` rules.
 *
 * ANIMATION: the JS drives the rings/mic-pulse with CSS `@keyframes` running
 * for free on the browser's own compositor. Native has no such thing for a
 * View drawn on a plain `Canvas`, so this runs its own clock
 * ([SystemClock.uptimeMillis]) and repaints via
 * [postInvalidateOnAnimation] in a self-rescheduling `Runnable` — armed in
 * [onAttachedToWindow]/whenever [voiceState] becomes `"on"`, disarmed in
 * [onDetachedFromWindow]/whenever it stops — so this view never animates
 * while off-screen or idle, matching `.cpvoice-ring.on`'s own CSS gating
 * (the animation class is added/removed with the state, not merely paused).
 *
 * VOICE_HOLD_MODE PERSISTENCE: [ToolsHost] has [ToolsHost.setVoiceHoldMode]
 * (write-only) but no matching getter — `keyboard.html` itself reads its
 * initial value from `CFG.voiceHoldMode`, which arrives with the rest of the
 * boot config JSON this native surface has no equivalent push for. The real
 * preference is persisted (by [ToolsHost]'s eventual implementation) into
 * the SAME `"clackpad_prefs"` file / `"voice_hold_mode"` key
 * `HorizKeebService.AndroidBridge.setVoiceHoldMode` already writes
 * (HorizKeebService.kt ~2273) — same reasoning as [GifFavorites]/
 * `StickerFavorites` reading their own `localStorage`-mirroring keys
 * directly rather than inventing a new one — so this tab reads THAT key
 * directly for its initial pill state, then keeps its own in-memory copy in
 * sync as the user toggles it. Documented as a residual in this wave's
 * report: a cleaner long-term fix is a `ToolsHost.voiceHoldMode(): Boolean`
 * getter, but that would mean editing `ToolsHost.kt`, which this wave's
 * house rules reserve for another agent.
 */
object ToolsTabVoice {
    const val ID = "voice"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> VoiceTabView(ctx, host, env) }
    }
}

class VoiceTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHostCallbacks {

    private companion object {
        // `[0.52,0.68,0.83,0.99,1.20]` — `.cpvoice-ring` diameter fractions of
        // the panel's own width (renderVoiceTab()'s requestAnimationFrame
        // sizing block, keyboard.html ~13076-13079).
        val RING_FRACTIONS = floatArrayOf(0.52f, 0.68f, 0.83f, 0.99f, 1.20f)
        const val RING_STAGGER_S = 0.58f // i*0.58s (keyboard.html ~13017)
        const val RING_PERIOD_S = 3.2f // vripple 3.2s
        const val RING_OPACITY_MIN = 0.3f
        const val RING_OPACITY_MAX = 1.0f
        const val RING_SCALE_MIN = 0.82f
        const val RING_SCALE_MAX = 1.18f

        const val MIC_SIZE = 168f // .cpvoice-mic svg{width:168px;height:168px}

        const val MODEBTN_TOP = 26f
        const val MODEBTN_RIGHT = 26f
        // R5 item 7 "too tiny" — bumped from keyboard.html's literal 14/22/30/26
        // for legibility (placement/shape unchanged, only size). The drawn pill
        // was ~14.6dp tall at that original size on a representative phone —
        // a third of Android's 48dp minimum touch target, matching the user's
        // screenshot. See modeBtnHitRect() below for the separate, load-bearing
        // 48dp hit-area guarantee (that one is not a visual/legibility call).
        const val MODEBTN_PAD_V = 20f
        const val MODEBTN_PAD_H = 26f
        const val MODEBTN_RADIUS = 999f
        const val MODEBTN_FONT = 30f
        // round-16 — pixel-measured against the reference image (box edges,
        // text glyphs): the gap between the two options is about 30% of one
        // option's own box width, not touching/seamed.
        const val MODEBTN_GAP = 54f
        const val MODEBTN_GLOW_RADIUS = 8f

        const val STATUS_BOTTOM = 34f
        const val STATUS_FONT = 28f

        const val PARTIAL_TOP = 38f
        const val PARTIAL_PAD_H = 70f
        const val PARTIAL_FONT = 34f
        const val PARTIAL_LINE_MULT = 1.3f

        const val COL_MIC = Color.WHITE
        const val COL_RING_BASE_R = 12
        const val COL_RING_BASE_G = 16
        const val COL_RING_BASE_B = 180
        val COL_MODEBTN_TEXT = Color.parseColor("#C8C8D0")
        // Reported: the old swap-icon pill (which named only the CURRENT mode
        // and relied on a ⇄ glyph to imply "tap to cycle") read as a single
        // mystery button. Now a real two-option segmented control — both
        // "Hold"/"Tap" always on screen, the selected one marked by its own
        // dark rounded-rect box and a glowing white label; the other option
        // is plain text with no box at all, not a second half of a shared
        // pill (round-16 correction — see [drawModeBtn]'s own doc history).
        val COL_MODEBTN_ACTIVE_BG = Color.parseColor("#15161A")
        val COL_MODEBTN_ACTIVE_TEXT = Color.WHITE
        val COL_STATUS = Color.parseColor("#9A9AA6")
        val COL_PARTIAL = Color.parseColor("#E6E6EE")
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDu(px: Float): Float = px / env.scale

    private var voiceState = "off" // "off" | "on" | "error" — driven by onVoiceState
    private var partialText = ""
    private var micRmsScale = 1f // onVoiceRms's own inline transform:scale()

    private var holdMode: Boolean = readPersistedHoldMode()

    private fun readPersistedHoldMode(): Boolean = runCatching {
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .getBoolean("voice_hold_mode", false)
    }.getOrDefault(false)

    private val privateMode: Boolean get() = host.capabilities.privateMode

    init {
        isClickable = true
        contentDescription = "Voice dictation"
        setLayerType(LAYER_TYPE_SOFTWARE, null) // BlurMaskFilter (ring/glow softness) needs software rendering
    }

    // ── ToolsHostCallbacks ──────────────────────────────────────────────

    override fun onVoiceState(state: String) {
        voiceState = state.ifEmpty { "off" }
        if (voiceState != "on") micRmsScale = 1f
        updateAnimationArmed()
        invalidate()
    }

    override fun onVoicePartial(text: String) {
        partialText = text
        invalidate()
    }

    override fun onVoiceRms(value: Float) {
        val clamped = value.coerceIn(0f, 10f)
        micRmsScale = 1f + clamped / 10f * 0.14f
        invalidate()
    }

    // ── animation clock ───────────────────────────────────────────────────

    private var animArmed = false
    private val frameTick: Runnable = object : Runnable {
        override fun run() {
            if (!animArmed) return
            invalidate()
            postDelayed(this, 16L)
        }
    }

    private fun updateAnimationArmed() {
        val shouldRun = isAttachedToWindow && voiceState == "on"
        if (shouldRun == animArmed) return
        animArmed = shouldRun
        if (shouldRun) postDelayed(frameTick, 16L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationArmed()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animArmed = false
    }

    // ── drawing ───────────────────────────────────────────────────────────

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val duW = toDu(width.toFloat())
        val duH = toDu(height.toFloat())
        val cx = duW / 2f
        val cy = duH / 2f

        canvas.save()
        canvas.clipRect(0f, 0f, duW, duH) // .cpvoice{overflow:hidden}
        drawRings(canvas, cx, cy, duW)
        drawMic(canvas, cx, cy)
        canvas.restore()

        drawModeBtn(canvas, duW)
        drawPartial(canvas, duW)
        drawStatus(canvas, duW, duH)

        canvas.restore()
    }

    /** Ease-in-out breathing factor in `[0,1]`, 0 at phase edges and 1 at the
     *  midpoint — mirrors `@keyframes vripple`'s `0%,100%{...} 50%{...}`
     *  pairing via a raised cosine, which is smooth (zero slope) at both
     *  ends exactly like a real `ease-in-out` timing function is. */
    private fun breathe(periodS: Float, offsetS: Float, nowS: Float): Float {
        val t = ((nowS - offsetS) % periodS + periodS) % periodS
        val phase = (t / periodS) * (2 * Math.PI).toFloat()
        return (1f - cos(phase)) / 2f
    }

    private fun drawRings(canvas: Canvas, cx: Float, cy: Float, panelW: Float) {
        val nowS = android.os.SystemClock.uptimeMillis() / 1000f
        for ((i, frac) in RING_FRACTIONS.withIndex()) {
            val baseD = panelW * frac
            var scale = 1f
            var opacity = 1f
            if (voiceState == "on") {
                val f = breathe(RING_PERIOD_S, i * RING_STAGGER_S, nowS)
                scale = RING_SCALE_MIN + f * (RING_SCALE_MAX - RING_SCALE_MIN)
                opacity = RING_OPACITY_MIN + f * (RING_OPACITY_MAX - RING_OPACITY_MIN)
            }
            val radius = (baseD * scale) / 2f
            if (radius <= 0f) continue
            fillPaint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(
                    Color.argb((0.16f * opacity * 255).roundToInt(), COL_RING_BASE_R, COL_RING_BASE_G, COL_RING_BASE_B),
                    Color.argb((0.16f * opacity * 255).roundToInt(), COL_RING_BASE_R, COL_RING_BASE_G, COL_RING_BASE_B),
                    Color.argb((0.09f * opacity * 255).roundToInt(), COL_RING_BASE_R, COL_RING_BASE_G, COL_RING_BASE_B),
                    Color.argb(0, COL_RING_BASE_R, COL_RING_BASE_G, COL_RING_BASE_B),
                ),
                floatArrayOf(0f, 0.91f, 0.97f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, cy, radius, fillPaint)
            fillPaint.shader = null
        }
    }

    private fun drawMic(canvas: Canvas, cx: Float, cy: Float) {
        val disabled = privateMode
        val alpha = if (disabled) 0.4f else 1f

        // .cpvoice-mic.on's vmicpulse drop-shadow glow — approximated as a
        // soft blurred disc behind the glyph, brightening/widening on the
        // same 3.2s cycle as the rings (both pulses are meant to read as one
        // system). Needs LAYER_TYPE_SOFTWARE (set in init) for the
        // BlurMaskFilter to actually blur rather than draw a hard edge.
        if (voiceState == "on" && !disabled) {
            val nowS = android.os.SystemClock.uptimeMillis() / 1000f
            val f = breathe(RING_PERIOD_S, 0f, nowS)
            val glowR = MIC_SIZE * (0.55f + f * 0.15f)
            fillPaint.shader = null
            fillPaint.maskFilter = BlurMaskFilter(24f, BlurMaskFilter.Blur.NORMAL)
            fillPaint.color = Color.argb((60 + f * 60).roundToInt(), 70, 90, 235)
            canvas.drawCircle(cx, cy, glowR, fillPaint)
            fillPaint.maskFilter = null
        }

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(micRmsScale, micRmsScale)
        drawIconRes(canvas, R.drawable.ic_tools_voice_mic, 0f, 0f, MIC_SIZE, withAlpha(COL_MIC, alpha))
        canvas.restore()
    }

    /**
     * Reported: "Hold to talk" (a single pill naming only the CURRENT mode,
     * with a ⇄ glyph implying tap-to-cycle) replaced with a real two-option
     * segmented control — "Hold" and "Tap" both on screen at once, the
     * selected one marked.
     *
     * round-16 correction: the FIRST shot at this drew both options inside
     * one shared, continuously-filled outer pill (light fill on the active
     * half, clipped to a flat inner seam). Pixel-measuring the actual
     * reference image (box edges and glyph colours, not an eyeball guess)
     * showed that isn't the design at all — there is no shared pill: only
     * the ACTIVE option gets its own dark rounded-rect box and a glowing
     * white label; the OTHER option is plain dim text with no box, sitting
     * in the clear a [MODEBTN_GAP] away. So each option's rect is now
     * independent (not two halves of one clipped shape), and only the
     * active one is ever filled/boxed.
     */
    private fun drawModeBtn(canvas: Canvas, panelW: Float) {
        boldTextPaint.textSize = MODEBTN_FONT
        boldTextPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val holdBoxW = boldTextPaint.measureText("Hold") + MODEBTN_PAD_H * 2f
        val tapBoxW = boldTextPaint.measureText("Tap") + MODEBTN_PAD_H * 2f
        val h = MODEBTN_FONT + MODEBTN_PAD_V * 2f
        val right = panelW - MODEBTN_RIGHT
        val tapRect = android.graphics.RectF(right - tapBoxW, MODEBTN_TOP, right, MODEBTN_TOP + h)
        val holdRect = android.graphics.RectF(
            tapRect.left - MODEBTN_GAP - holdBoxW, MODEBTN_TOP,
            tapRect.left - MODEBTN_GAP, MODEBTN_TOP + h,
        )

        val activeRect = if (holdMode) holdRect else tapRect
        fillPaint.color = COL_MODEBTN_ACTIVE_BG
        canvas.drawRoundRect(activeRect, MODEBTN_RADIUS, MODEBTN_RADIUS, fillPaint)

        boldTextPaint.color = if (holdMode) COL_MODEBTN_ACTIVE_TEXT else COL_MODEBTN_TEXT
        if (holdMode) boldTextPaint.setShadowLayer(MODEBTN_GLOW_RADIUS * env.scale, 0f, 0f, env.theme.glowColor)
        drawBaselineCentered(canvas, "Hold", holdRect.centerX(), holdRect.centerY(), boldTextPaint, Paint.Align.CENTER)
        boldTextPaint.setShadowLayer(0f, 0f, 0f, 0)

        boldTextPaint.color = if (!holdMode) COL_MODEBTN_ACTIVE_TEXT else COL_MODEBTN_TEXT
        if (!holdMode) boldTextPaint.setShadowLayer(MODEBTN_GLOW_RADIUS * env.scale, 0f, 0f, env.theme.glowColor)
        drawBaselineCentered(canvas, "Tap", tapRect.centerX(), tapRect.centerY(), boldTextPaint, Paint.Align.CENTER)
        boldTextPaint.setShadowLayer(0f, 0f, 0f, 0)

        holdRectCache = holdRect
        tapRectCache = tapRect
    }

    private var holdRectCache: android.graphics.RectF? = null
    private var tapRectCache: android.graphics.RectF? = null

    /** Test/geometry seam only — the two options' own independent drawn
     *  rects (round-16: no longer touching — see [drawModeBtn]'s own doc),
     *  combined into the one bounding rect they together occupy. */
    internal fun drawnModeBtnRectForTest(): android.graphics.RectF? {
        val h = holdRectCache ?: return null
        val t = tapRectCache ?: return null
        return android.graphics.RectF(h.left, h.top, t.right, t.bottom)
    }

    /** The design-unit X splitting the combined hit area into its Hold
     *  (left) and Tap (right) halves — the midpoint of the [MODEBTN_GAP]
     *  between the two drawn rects, so a tap in that gap still picks
     *  whichever option it's visually closer to instead of always one side. */
    private fun modeBtnSeamX(): Float? {
        val h = holdRectCache ?: return null
        val t = tapRectCache ?: return null
        return (h.right + t.left) / 2f
    }

    /** R5 item 7's ">=48dp hit area" ask, computed at runtime for whatever
     *  device/density this actually renders on rather than a hardcoded
     *  worst-case design-unit constant — now covering BOTH segments, with
     *  the floor doubled on the width axis so each HALF (not just the
     *  combined pill) clears 48dp once [modeBtnSeamX] splits it in
     *  [onTouchEvent]. Used ONLY for the touch test — the drawn pill
     *  (drawModeBtn) is unaffected, so this can grow the tappable region
     *  well past the visible pixels without the pill itself looking
     *  oversized. Clamped against the top/left/right panel edges only:
     *  nothing else occupies this tab's top-right region, and the mic/ring
     *  cluster below has generous clearance at any height this tab renders.
     *
     *  A plain symmetric pad can still land short of 48dp when clamping
     *  eats into one side more than the other (MODEBTN_TOP=26 is a small
     *  margin — on a large-scale panel a high-density 48dp needs more
     *  headroom above the pill than that margin has), so any shortfall left
     *  by a clamp is pushed onto the OTHER edge (which was proven to have
     *  room, or it would have clamped too) rather than silently shipping an
     *  under-48dp target. */
    internal fun modeBtnHitRect(): android.graphics.RectF? {
        val r = drawnModeBtnRectForTest() ?: return null
        val minSide = toDu(dp(48f))
        val minW = minSide * 2f // one 48dp floor per segment, once split at the seam
        val duW = toDu(width.toFloat())

        val padX = ((minW - r.width()) / 2f).coerceAtLeast(0f)
        var left = (r.left - padX).coerceAtLeast(0f)
        var right = (r.right + padX).coerceAtMost(duW)
        if (right - left < minW) {
            if (left <= 0f) right = (left + minW).coerceAtMost(duW) else left = (right - minW).coerceAtLeast(0f)
        }

        val padY = ((minSide - r.height()) / 2f).coerceAtLeast(0f)
        val top = (r.top - padY).coerceAtLeast(0f)
        var bottom = r.bottom + padY // no bottom clamp needed (see doc above)
        if (bottom - top < minSide) bottom = top + minSide

        return android.graphics.RectF(left, top, right, bottom)
    }

    /** Pulled out of [drawStatus] so [statusText] is directly unit-testable
     *  without rendering a bitmap. */
    internal fun statusText(): String = when {
        privateMode -> "Voice dictation is off for private/incognito fields"
        voiceState == "on" -> if (holdMode) "Listening — release to stop" else "Listening, tap to stop"
        voiceState == "error" -> "Enable the mic in Clackpad Config under Voice"
        else -> if (holdMode) "Hold the mic to speak" else "Tap the mic to speak"
    }

    private fun drawStatus(canvas: Canvas, panelW: Float, panelH: Float) {
        textPaint.color = COL_STATUS
        textPaint.textSize = STATUS_FONT
        drawBaselineCentered(canvas, statusText(), panelW / 2f, panelH - STATUS_BOTTOM - STATUS_FONT / 2f, textPaint, Paint.Align.CENTER)
    }

    private fun drawPartial(canvas: Canvas, panelW: Float) {
        if (partialText.isEmpty()) return
        val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_PARTIAL
            textSize = PARTIAL_FONT
            // Deliberately NOT Paint.Align.CENTER — see SignTabView.drawHint's
            // doc for why a CENTER-aligned Paint fed into StaticLayout
            // double-applies the centering (ALIGN_CENTER below already does
            // it) and shifts the whole line left by half its own width.
        }
        val availW = (panelW - 2 * PARTIAL_PAD_H).coerceAtLeast(1f).roundToInt()
        val layout = android.text.StaticLayout.Builder.obtain(partialText, 0, partialText.length, tp, availW)
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, PARTIAL_LINE_MULT)
            .build()
        canvas.save()
        canvas.translate(panelW / 2f - availW / 2f, PARTIAL_TOP)
        layout.draw(canvas)
        canvas.restore()
    }

    // ── small drawing helpers ──────────────────────────────────────────

    private fun withAlpha(color: Int, mul: Float): Int {
        val a = ((color ushr 24) and 0xFF) * mul.coerceIn(0f, 1f)
        return (a.roundToInt() shl 24) or (color and 0x00FFFFFF)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prevAlign = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        val baseline = y - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, baseline, p)
        p.textAlign = prevAlign
    }

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizeDu / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ── touch ─────────────────────────────────────────────────────────────

    private var downOnModeBtn = false
    private var downOnMic = false
    private var moved = false
    private var downXpx = 0f
    private var downYpx = 0f

    private fun micRect(): android.graphics.RectF {
        val duW = toDu(width.toFloat())
        val duH = toDu(height.toFloat())
        val half = MIC_SIZE / 2f
        return android.graphics.RectF(duW / 2f - half, duH / 2f - half, duW / 2f + half, duH / 2f + half)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val duX = toDu(event.x)
        val duY = toDu(event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downXpx = event.x; downYpx = event.y; moved = false
                downOnModeBtn = modeBtnHitRect()?.contains(duX, duY) == true
                downOnMic = !downOnModeBtn && micRect().contains(duX, duY)
                if (downOnMic && holdMode && !privateMode) {
                    host.holdVoiceStart()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(event.x - downXpx) > dp(16f) || abs(event.y - downYpx) > dp(16f))) moved = true
            }
            MotionEvent.ACTION_UP -> {
                if (downOnMic && holdMode && !privateMode) {
                    host.holdVoiceStop()
                } else if (downOnModeBtn && !moved) {
                    // Segmented control, not a toggle: which side of the seam
                    // was tapped picks the mode DIRECTLY — tapping the
                    // already-active segment is a no-op, same as re-tapping
                    // an already-selected chip elsewhere in this app.
                    val wantsHold = duX < (modeBtnSeamX() ?: (toDu(width.toFloat()) / 2f))
                    if (wantsHold != holdMode) {
                        holdMode = wantsHold
                        host.setVoiceHoldMode(holdMode)
                        host.vibrate("key")
                        invalidate()
                    }
                } else if (downOnMic && !holdMode && !moved && !privateMode) {
                    host.startVoice()
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (downOnMic && holdMode && !privateMode) host.holdVoiceStop()
                reset()
            }
        }
        return true
    }

    private fun reset() {
        downOnModeBtn = false
        downOnMic = false
        moved = false
    }
}
