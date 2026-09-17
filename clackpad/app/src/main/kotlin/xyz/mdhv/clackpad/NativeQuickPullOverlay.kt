package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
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
 *
 * R5-15 ("quick-select shows a box behind emojis/symbols — remove it"):
 * keyboard.html's `.cpqg-pill.big` (CSS ~2232) keeps the SAME filled pill as
 * every other pull, only bumping `.cpqg-text`'s font-size — so the emoji/
 * sym/punct glyph sits on a solid `.cpqg-pill` box there too. That's a
 * deliberate deviation FROM keyboard.html, not a porting gap: [onDraw] skips
 * the pill fill whenever [bigText] is set (emoji/sym/punct — see [setState]'s
 * own doc), leaving a bare glyph over the veil. At the time this landed the
 * clip/hand text pill (`bigText=false`) kept its box unchanged, matching
 * `.cpqg-pill` faithfully — see R10-8 below, which removes that box too.
 *
 * R6-7 (long clipboard content): the clip/hand pill's label used a single
 * `drawText`, which just ran text off the pill for a long clip. [onDraw] now
 * lays that label out with a [StaticLayout] — wrapped to `MAX_LABEL_WIDTH_PCT`
 * of the board width, capped at [MAX_LABEL_LINES] lines with a trailing
 * ellipsis, and the source string is hard-truncated to [MAX_LABEL_CHARS]
 * before layout so an enormous paste can't grow the layout pass unbounded.
 * The emoji/sym/punct glyph is always one short codepoint, so it keeps the
 * plain single-line `drawText` path untouched.
 *
 * R10-8 (unify clipboard vs emoji quick-pull visuals): two visible
 * mismatches, one straightforward and one a genuine root-cause bug.
 * (1) R5-15 above only silenced the pill fill for [bigText] pulls, so the
 * clip/hand pull (`bigText=false`) kept drawing its `pillPaint` box — [onDraw]
 * now never fills a pill for ANY trigger kind, so clip/hand matches the
 * already-box-free emoji/sym/punct look exactly.
 * (2) The "Release to cancel" dim state ([QuickPullMath.IDX_CANCEL]) looked
 * different sizes per trigger NOT because two code paths formatted it
 * differently on purpose, but because [bigText] is [setState]'s `big` param
 * verbatim — a property of the PULLED ITEM's own style — and it stays `true`
 * for an emoji/sym/punct pull even once the gesture slides up into cancel.
 * So cancel's fixed `"Release to cancel"` string was still being routed
 * through the 78px single-glyph path for those triggers, vs the 34px wrapped
 * [StaticLayout] path for clip/hand. [onDraw] now checks `dim` ahead of
 * [bigText] so cancel ALWAYS renders through the one shared text path
 * regardless of the pull's own big/wide style — same size, padding and font
 * for every trigger kind.
 */
class NativeQuickPullOverlay @JvmOverloads constructor(
    context: Context
) : View(context) {

    companion object {
        /** R6-7 — hard cap on the clip/hand label's SOURCE length, applied
         *  before layout so a huge paste can't make [StaticLayout] itself do
         *  unbounded work; the ellipsis below almost always fires first. */
        private const val MAX_LABEL_CHARS = 140
        private const val MAX_LABEL_LINES = 3
        /** Wrap ceiling for the clip/hand label, as a fraction of this
         *  overlay's own width (i.e. the board width). keyboard.html's own
         *  `.cpqg-text{-webkit-line-clamp:2;overflow-wrap:anywhere}` (CSS
         *  ~2214-2216) already wraps/clamps a long clip, at its `.cpqg-pill`
         *  width cap of 78% — R6-7 asks natively for a slightly larger cap
         *  (80%) and one more line (3, below) plus a hard char cap on the
         *  source string, which keyboard.html doesn't need (a DOM node has
         *  no equivalent unbounded-layout cost), so this is a deliberate,
         *  requested native-only widening rather than a keyboard.html port. */
        private const val MAX_LABEL_WIDTH_PCT = 0.80f
    }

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
    // R10-8 — no trigger kind fills a pill behind its label any more (see the
    // class doc's R10-8 entry), so the old clip/hand-only `pillPaint` box
    // fill is gone; nothing in [onDraw] paints a pill background any more.
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    // R6-7 — the clip/hand pill's label, laid out with StaticLayout so a long
    // clip wraps/truncates (see [onDraw]). Deliberately left at Align.LEFT
    // (the default): StaticLayout does its own per-line centering via
    // Layout.Alignment.ALIGN_CENTER, and combining that with a Paint whose
    // own textAlign is CENTER double-centers/misplaces the glyphs.
    private val clipTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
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

    /**
     * R6-7 — the clip/hand pill label's wrap/truncate/ellipsize pass, pulled
     * out of [onDraw] so it's independently testable (same reasoning as
     * [QuickPullMath]'s pure functions): hard-truncates [text] to
     * [MAX_LABEL_CHARS] then lays it out at [maxWidthPx], centred, capped at
     * [MAX_LABEL_LINES] lines with a trailing ellipsis.
     */
    private fun buildClipLayout(text: String, maxWidthPx: Int): StaticLayout {
        clipTextPaint.textSize = dp(15f)
        val truncated = if (text.length > MAX_LABEL_CHARS) text.take(MAX_LABEL_CHARS) else text
        return StaticLayout.Builder.obtain(truncated, 0, truncated.length, clipTextPaint, maxWidthPx)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(MAX_LABEL_LINES)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
    }

    /** Test-only window onto [buildClipLayout] — lets a test assert
     *  line-count/width bounds directly instead of sampling rendered pixels. */
    internal fun buildClipLayoutForTest(text: String, maxWidthPx: Int): StaticLayout =
        buildClipLayout(text, maxWidthPx)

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
        val pillTop = dp(48f)
        val pillCx = w / 2f
        val pillRect: RectF

        if (bigText && !dim) {
            // Emoji/sym/punct glyph — .cpqg-pill.big .cpqg-text{font-size:78px}
            // vs the plain .cpqg-text's 34px (a 78/34 ratio on this view's own
            // base size). R5-15: bare glyph, no pill fill behind it — see the
            // class doc for why this deliberately departs from keyboard.html.
            // R10-8: gated on `!dim` too — [bigText] is the PULLED ITEM's own
            // style and stays true for an emoji/sym/punct pull even once the
            // gesture reaches [QuickPullMath.IDX_CANCEL], but the cancel
            // state's fixed "Release to cancel" string must render through
            // the ONE shared path below regardless of trigger kind (that was
            // the actual root cause of the reported per-trigger size/format
            // mismatch, not a difference in the shared path itself).
            textPaint.color = textColor
            textPaint.textSize = dp(15f) * (78f / 34f)
            val textW = min(w * 0.78f - dp(46f) * 2, textPaint.measureText(itemLabel))
            val pillW = min(w * 0.78f, textW + dp(46f) * 2).coerceAtLeast(dp(80f))
            val pillH = dp(26f) * 2 + textPaint.textSize * 1.3f
            pillRect = RectF(pillCx - pillW / 2f, pillTop, pillCx + pillW / 2f, pillTop + pillH)
            val fm = textPaint.fontMetrics
            canvas.drawText(
                itemLabel, pillCx,
                pillRect.centerY() - (fm.ascent + fm.descent) / 2f,
                textPaint,
            )
        } else {
            // Shared plain-text path — clip/hand's own normal-item label
            // (R6-7: wrap instead of overflowing, cap lines and hard-truncate
            // the source so a huge paste stays bounded), AND now (R10-8) the
            // "Release to cancel" dim state for EVERY trigger kind, including
            // an emoji/sym/punct pull that would otherwise have used the
            // bigText branch above — see the `!dim` guard on that branch and
            // the class doc's R10-8 entry. R10-8 also drops the pill fill
            // here (`pillPaint` is gone) so clip/hand's normal items and every
            // trigger's cancel state render bare text over the veil, matching
            // the already-box-free emoji/sym/punct glyph look from R5-15.
            clipTextPaint.color = textColor
            val maxTextW = (w * MAX_LABEL_WIDTH_PCT - dp(46f) * 2).toInt().coerceAtLeast(dp(40f).toInt())
            val layout = buildClipLayout(itemLabel, maxTextW)
            val actualTextW = (0 until layout.lineCount).maxOf { layout.getLineWidth(it) }
            val pillW = min(w * MAX_LABEL_WIDTH_PCT, actualTextW + dp(46f) * 2).coerceAtLeast(dp(80f))
            val pillH = dp(26f) * 2 + layout.height.toFloat()
            pillRect = RectF(pillCx - pillW / 2f, pillTop, pillCx + pillW / 2f, pillTop + pillH)
            canvas.save()
            canvas.translate(pillCx - layout.width / 2f, pillRect.centerY() - layout.height / 2f)
            layout.draw(canvas)
            canvas.restore()
        }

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
