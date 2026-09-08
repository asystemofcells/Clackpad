package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * item4 — the Quick-pull reveal (keyboard.html's `.cpqg`/`buildOverlay`,
 * ~2178-2232 / ~11196-11239): a full-board veil + a floating pill that shows
 * the currently-pulled-to item, with dot indicators for narrow item lists
 * (clip/hand) or a "N / total" position counter for wide ones (emoji/sym/
 * punct — see [NativeFunctionRow.QUICK_PULL_TOKENS]'s own doc and
 * [setState]'s `wide`/`big` params). Purely a display surface:
 * [NativeFunctionRow] recognises the gesture and does the index
 * math ([QuickPullMath]); [NativeKeyboardView] owns one instance of this,
 * sized to cover everything BELOW the suggestion row (matching the JS's own
 * `ovEl.style.top=TH+'px'` where `TH===SUGG_H`) and drives it purely through
 * [setSkin]/[setState]/[show]/[hide] — no listener back out, nothing here
 * ever touches an InputConnection or SharedPreferences.
 *
 * COLOUR: `fx-glow`/`fx-smoke` PIN their own tokens regardless of colorway
 * (CSS `.cpqg.fx-glow{--qg-glow:...}` / `.cpqg.fx-smoke{...}`), `fx-material`
 * uses the colourway's `--qg-mat`/`--qg-mat-ink` disc colour instead of the
 * glow/deep wash, and plain `fx-fog` uses the colourway's own
 * `--qg-glow`/`--qg-deep`/`--qg-ink` — all four resolved once in [setSkin],
 * never re-read per frame.
 */
class NativeQuickPullOverlay @JvmOverloads constructor(
    context: Context
) : View(context) {

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    // ── skin (see class doc) ────────────────────────────────────────────
    private var fx = "fog"
    private var qgGlow = Color.rgb(250, 249, 255)
    private var qgDeep = Color.rgb(238, 236, 250)
    private var qgInk = Color.rgb(33, 28, 58)
    private var qgMat = Color.rgb(198, 198, 204)

    /** Pushed by the host once per skin/prefs change ([CaseTokens]'s own
     *  qg* fields, [KbConfig.quickPullFx]'s clamped fx name). */
    fun setSkin(tokens: CaseTokens, fx: String) {
        this.fx = fx
        when (fx) {
            "glow" -> { qgGlow = Color.rgb(250, 249, 255); qgDeep = Color.rgb(238, 236, 250); qgInk = Color.rgb(33, 28, 58) }
            "smoke" -> { qgGlow = Color.rgb(22, 20, 26); qgDeep = Color.rgb(6, 6, 9); qgInk = Color.rgb(236, 234, 244) }
            "material" -> { qgMat = tokens.qgMat; qgInk = tokens.qgMatInk }
            else -> { qgGlow = tokens.qgGlow; qgDeep = tokens.qgDeep; qgInk = tokens.qgInk }
        }
        invalidate()
    }

    // ── content ──────────────────────────────────────────────────────────
    private var itemLabel = ""
    private var hintText = ""
    private var counterText = ""
    private var itemCount = 0
    private var idx = QuickPullMath.IDX_EMPTY
    private var dim = false
    private var bigText = false

    /**
     * [index]/[items] are exactly what [NativeFunctionRowListener.onTokenPullEngaged]/
     * `onTokenPullStep` exchanged — [QuickPullMath.IDX_CANCEL] shows the
     * "Release to cancel" dim state, an empty [items] shows [emptyText]/
     * [emptyHint], otherwise `items[index]` with [hint] (mirrors `paint()`).
     * [wide] mirrors the spec's own `wide` flag (keyboard.html's
     * `if(wide){ind.className='cpqg-count'}else{...dots...}`, ~11209-11211) —
     * a WIDE source (emoji/sym/punct: tens to hundreds of items) gets the
     * "N / total" position counter instead of one dot per item. [big]
     * mirrors QP_SPECS's own separate `big` flag (`.cpqg-pill.big .cpqg-text`,
     * CSS ~2232) — emoji/sym/punct set both `wide` AND `big` (a glyph is only
     * useful to look at pulled large), so in practice today the two always
     * agree, but they are genuinely independent spec fields upstream.
     */
    fun setState(
        index: Int,
        items: List<String>,
        emptyText: String,
        emptyHint: String,
        hint: String,
        wide: Boolean = false,
        big: Boolean = false,
    ) {
        itemCount = items.size
        idx = index
        bigText = big
        when {
            index == QuickPullMath.IDX_CANCEL -> { dim = true; itemLabel = "Release to cancel"; hintText = ""; counterText = "" }
            items.isEmpty() -> { dim = false; itemLabel = emptyText; hintText = emptyHint; counterText = "" }
            else -> {
                dim = false
                itemLabel = items.getOrElse(index.coerceIn(0, items.size - 1)) { "" }
                hintText = hint
                // `.cpqg-count`'s own `paint()` text: `(idx+1)+' / '+items.length`.
                counterText = if (wide) "${index.coerceIn(0, items.size - 1) + 1} / ${items.size}" else ""
            }
        }
        invalidate()
    }

    fun show() { visibility = VISIBLE; invalidate() }
    fun hide() { visibility = GONE }

    // ── paints ───────────────────────────────────────────────────────────
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val counterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun withAlpha(color: Int, a: Float): Int =
        Color.argb((a * 255f).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // .cpqg-veil: radial-gradient(120% 95% at 50% 0%, glow .96, deep .86
        // 46%, deep .5 74%, deep 0 96%) — fx-material grows a solid disc
        // instead (approximated here as a flat fill; the JS's animated
        // clip-path circle growth is a one-shot entrance transition this
        // static Canvas overlay has no need to reproduce frame-by-frame).
        if (fx == "material") {
            veilPaint.shader = null
            veilPaint.color = withAlpha(qgMat, 1f)
            canvas.drawRect(0f, 0f, w, h, veilPaint)
        } else {
            veilPaint.shader = RadialGradient(
                w / 2f, 0f, max(w, h) * 0.95f,
                intArrayOf(withAlpha(qgGlow, 0.96f), withAlpha(qgDeep, 0.86f), withAlpha(qgDeep, 0.5f), withAlpha(qgDeep, 0f)),
                floatArrayOf(0f, 0.46f, 0.74f, 0.96f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, veilPaint)
        }

        // .cpqg-pill (margin-top:96px, padding:26px 46px, radius:44px).
        val textColor = if (dim) withAlpha(qgInk, 0.55f) else qgInk
        textPaint.color = textColor
        // .cpqg-pill.big .cpqg-text{font-size:78px} vs the plain .cpqg-text's
        // 34px — a 78/34 ratio applied to this view's own base size.
        textPaint.textSize = if (bigText) dp(15f) * (78f / 34f) else dp(15f)
        val textW = min(w * 0.78f - dp(46f) * 2, textPaint.measureText(itemLabel))
        val pillW = min(w * 0.78f, textW + dp(46f) * 2).coerceAtLeast(dp(80f))
        val pillTop = dp(48f)
        val pillH = dp(26f) * 2 + textPaint.textSize * 1.3f
        val pillCx = w / 2f
        val pillRect = RectF(pillCx - pillW / 2f, pillTop, pillCx + pillW / 2f, pillTop + pillH)
        pillPaint.color = withAlpha(qgGlow, 0.95f)
        canvas.drawRoundRect(pillRect, dp(22f), dp(22f), pillPaint)
        val fm = textPaint.fontMetrics
        canvas.drawText(
            itemLabel, pillCx,
            pillRect.centerY() - (fm.ascent + fm.descent) / 2f,
            textPaint,
        )

        var y = pillRect.bottom + dp(24f)
        if (counterText.isNotEmpty()) {
            // .cpqg-count{margin-top:30px;font-size:26px;font-weight:600} —
            // the wide-source "N / total" position readout, in place of dots.
            counterPaint.color = withAlpha(qgInk, 0.75f)
            counterPaint.textSize = dp(15f) * (26f / 34f)
            val cfm = counterPaint.fontMetrics
            canvas.drawText(counterText, pillCx, y - cfm.ascent, counterPaint)
            y += (cfm.descent - cfm.ascent) + dp(14f)
        } else if (itemCount in 1..8) {
            // .cpqg-dots — one per item, the current one enlarged/solid.
            val dotR = dp(6f); val gap = dp(12f)
            val totalW = itemCount * dotR * 2 + (itemCount - 1) * gap
            var cx = pillCx - totalW / 2f + dotR
            for (i in 0 until itemCount) {
                val on = i == idx
                dotPaint.color = if (on) qgInk else withAlpha(qgInk, 0.22f)
                canvas.drawCircle(cx, y + dotR, if (on) dotR * 1.25f else dotR, dotPaint)
                cx += dotR * 2 + gap
            }
            y += dotR * 2 + dp(22f)
        }
        if (hintText.isNotEmpty()) {
            hintPaint.textSize = dp(11f)
            hintPaint.color = withAlpha(qgInk, 0.70f)
            val hfm = hintPaint.fontMetrics
            canvas.drawText(hintText, pillCx, y - (hfm.ascent + hfm.descent) / 2f, hintPaint)
        }
    }
}
