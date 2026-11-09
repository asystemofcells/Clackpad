package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * WAVE D — THE SIGN TAB. Register once: `ToolsTabSign.register()`.
 *
 * Native port of `assets/keyboard.html`'s `renderSignTab()` (~13358-13391)
 * and its `.cpsign-*` CSS (~2079-2091): a full-area ink canvas, an X
 * (close) and a clear tool button top-left, a hint line, and a bottom-right
 * "Insert" pill that only appears once at least one real stroke exists.
 *
 * EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS, same discipline as
 * [ClipTabView]/[GifTabView]/[VoiceTabView] — [onDraw] wraps its whole body
 * in one `canvas.scale(env.scale, env.scale)`, every constant is the
 * literal CSS pixel number from the `.cpsign-*` rules. Touch points are
 * recorded in DESIGN UNITS too (divided by [ToolsTabEnv.scale] as they
 * arrive), so a stroke drawn at any panel scale reproduces at the same
 * relative position/thickness — `ctx.lineWidth=3.4` (keyboard.html ~13376)
 * is a CSS px on a canvas whose backing store already accounts for
 * `devicePixelRatio`, i.e. exactly one "design unit" on this native
 * surface's own convention, so [INK_WIDTH] is used unscaled-then-scaled
 * like every other constant here.
 *
 * INSERT: unlike the WebView (`canvas.toDataURL('image/png')`), there is no
 * `<canvas>` to already have the pixels — [ToolsHost.insertSignaturePng]
 * takes raw PNG [ByteArray]s instead (see its own kdoc). This view re-draws
 * every recorded stroke into a fresh, transparent, PIXEL-sized (not
 * design-unit-sized) [Bitmap] using the SAME `canvas.scale(env.scale, ...)`
 * transform [onDraw] uses, so the exported image matches what was on
 * screen 1:1, then PNG-encodes and hands the bytes to
 * [ToolsHost.insertSignaturePng] before closing the panel — mirrors
 * `ins.addEventListener('click', ()=>{...bridge.insertSignature(...);
 * hideClipboard();})` exactly (insert-then-close, no confirmation step).
 */
object ToolsTabSign {
    const val ID = "sign"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> SignTabView(ctx, host, env) }
    }
}

class SignTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

    private companion object {
        const val HINT_TOP = 30f
        /** Room left of the hint for the tool column ([toolSize] + [TOOL_LEFT] + this gap). */
        const val HINT_GAP = 24f
        const val HINT_RIGHT = 60f
        /** The hint is text to read: [ToolsType.BODY]. */
        const val HINT_FONT = ToolsType.BODY

        const val TOOL_LEFT = 10f
        /** The close and clear buttons' touch boxes are square, at least this many design units (and 44 dp):
         *  they were 72 du — 18 dp — each. The icon is drawn [TOOL_ICON] big in the middle of its box. */
        const val TOOL_SIZE = 180f
        const val TOOL_MIN_DP = 44f
        const val TOOL_ICON = 80f

        const val INSERT_BOTTOM = 36f
        const val INSERT_RIGHT = 44f
        const val INSERT_PAD_V = 30f
        const val INSERT_PAD_H = 50f
        const val INSERT_RADIUS = 44f
        const val INSERT_ICON = 56f
        const val INSERT_GAP = 16f
        /** The button's label: [ToolsType.BODY], bold. The pill is at least [TOOL_MIN_DP] tall. */
        const val INSERT_FONT = ToolsType.BODY

        const val INK_WIDTH = 3.4f
        val COL_INK = Color.parseColor("#F4F4F6")
        val COL_TOOL = Color.parseColor("#C7C7CF")
        val COL_HINT = Color.parseColor("#8A8A92")
    }

    private fun toDu(px: Float): Float = px / env.scale
    private val density = resources.displayMetrics.density
    /** A tool button's touch box, a square: [TOOL_SIZE] du, or 44 dp when that is more. */
    private fun toolSize(): Float = max(TOOL_SIZE, TOOL_MIN_DP * density / env.scale)

    private val strokes = ArrayList<ArrayList<PointF>>()
    private var currentStroke: ArrayList<PointF>? = null

    init {
        isClickable = true
        contentDescription = "Sign"
    }

    // ── drawing ───────────────────────────────────────────────────────────

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = COL_INK
        strokeWidth = INK_WIDTH
    }
    private val boldTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val duW = toDu(width.toFloat())
        val duH = toDu(height.toFloat())

        drawInk(canvas)
        // `renderSignTab()` appends `.cpsign-hint` unconditionally and never
        // removes/hides it — it stays on screen (`pointer-events:none`, so
        // it never blocks drawing) even once strokes exist and the Insert
        // pill has appeared; ports here mirrored that ONCE (correctly), but
        // an earlier revision of this file added an "only while empty" gate
        // that doesn't exist in the source. Always draw it now, matching a
        // real render of `scripts/tools_panel_ref_media.mjs --tab sign`'s
        // `tab_sign_stroke.png` (hint still visible over the finished stroke).
        drawHint(canvas, duW)
        drawToolButton(canvas, R.drawable.ic_tools_x, toolTop(false))
        drawToolButton(canvas, R.drawable.ic_tools_docpen, toolTop(true))
        if (strokes.isNotEmpty()) drawInsertPill(canvas, duW, duH)

        canvas.restore()
    }

    private fun drawInk(canvas: Canvas) {
        inkPaint.strokeWidth = INK_WIDTH
        for (stroke in strokes) drawStrokePath(canvas, stroke)
        currentStroke?.let { drawStrokePath(canvas, it) }
    }

    private fun drawStrokePath(canvas: Canvas, points: List<PointF>) {
        if (points.size < 2) return
        val path = Path()
        path.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) path.lineTo(points[i].x, points[i].y)
        canvas.drawPath(path, inkPaint)
    }

    private fun drawHint(canvas: Canvas, duW: Float) {
        val msg = "Sign with your finger, then insert to drop it in as an image."
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_HINT
            textSize = HINT_FONT
            // NOTE: deliberately NOT Paint.Align.CENTER here — StaticLayout
            // already centers the line via .setAlignment(ALIGN_CENTER)
            // below; a Paint whose OWN textAlign is also CENTER double-
            // applies the centering (StaticLayout calls Canvas.drawText with
            // the line's left edge as x, which a CENTER-aligned Paint then
            // re-interprets as the line's CENTER, shifting the whole line
            // left by half its own width) — confirmed against a real render
            // (scripts/tools_panel_ref_media.mjs --tab sign's tab_sign_empty
            // vs this view's own Robolectric render before this fix: the
            // hint text rendered flush against the X button instead of
            // starting at HINT_LEFT).
        }
        val left = TOOL_LEFT + toolSize() + HINT_GAP
        val right = duW - HINT_RIGHT
        val availW = (right - left).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(msg, 0, msg.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        canvas.save()
        canvas.translate(left, HINT_TOP)
        layout.draw(canvas)
        canvas.restore()
    }

    /** The close button's top (0), or the clear button's (right under it). */
    private fun toolTop(clear: Boolean): Float = if (clear) toolSize() else 0f

    private fun toolRect(top: Float): RectF = RectF(TOOL_LEFT, top, TOOL_LEFT + toolSize(), top + toolSize())

    /** Test seam: the close and clear buttons' and the Insert button's touch boxes in px (null while nothing is signed). */
    internal fun hitTargetsForTest(): List<Pair<String, RectF>> {
        val s = env.scale
        fun px(r: RectF) = RectF(r.left * s, r.top * s, r.right * s, r.bottom * s)
        return listOfNotNull(
            "close" to px(toolRect(toolTop(false))),
            "clear" to px(toolRect(toolTop(true))),
            insertRectCache?.let { "insert" to px(it) },
        )
    }

    private fun drawToolButton(canvas: Canvas, iconRes: Int, top: Float) {
        val r = toolRect(top)
        drawIconRes(canvas, iconRes, r.centerX(), r.centerY(), TOOL_ICON, COL_TOOL)
    }

    private fun drawInsertPill(canvas: Canvas, duW: Float, duH: Float) {
        boldTextPaint.textSize = INSERT_FONT
        val label = "Insert"
        val textW = boldTextPaint.measureText(label)
        val contentW = INSERT_ICON + INSERT_GAP + textW
        val h = max(INSERT_ICON.coerceAtLeast(INSERT_FONT) + INSERT_PAD_V * 2f, TOOL_MIN_DP * density / env.scale)
        val w = contentW + INSERT_PAD_H * 2f
        val right = duW - INSERT_RIGHT
        val bottom = duH - INSERT_BOTTOM
        val rect = RectF(right - w, bottom - h, right, bottom)
        insertRectCache = rect

        fillPaint.color = env.theme.glowColor
        canvas.drawRoundRect(rect, INSERT_RADIUS, INSERT_RADIUS, fillPaint)

        val iconCx = rect.left + INSERT_PAD_H + INSERT_ICON / 2f
        drawIconRes(canvas, R.drawable.ic_tools_check, iconCx, rect.centerY(), INSERT_ICON, Color.WHITE)
        boldTextPaint.color = Color.WHITE
        drawBaselineCentered(canvas, label, iconCx + INSERT_ICON / 2f + INSERT_GAP, rect.centerY(), boldTextPaint, Paint.Align.LEFT)
    }

    private var insertRectCache: RectF? = null

    // ── small drawing helpers ──────────────────────────────────────────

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

    private var downOnX = false
    private var downOnClear = false
    private var downOnInsert = false
    private var drawingStroke = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val duX = toDu(event.x)
        val duY = toDu(event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downOnX = toolRect(toolTop(false)).contains(duX, duY)
                downOnClear = !downOnX && toolRect(toolTop(true)).contains(duX, duY)
                downOnInsert = !downOnX && !downOnClear && insertRectCache?.contains(duX, duY) == true
                if (!downOnX && !downOnClear && !downOnInsert) {
                    drawingStroke = true
                    val pt = ArrayList<PointF>()
                    pt.add(PointF(duX, duY))
                    currentStroke = pt
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (drawingStroke) {
                    currentStroke?.add(PointF(duX, duY))
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                when {
                    downOnX -> env.closePanel()
                    downOnClear -> {
                        strokes.clear()
                        currentStroke = null
                        invalidate()
                    }
                    downOnInsert -> insertSignature()
                    drawingStroke -> {
                        val s = currentStroke
                        if (s != null && s.size > 1) strokes.add(s)
                        currentStroke = null
                        invalidate()
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> {
                currentStroke = null
                reset()
                invalidate()
            }
        }
        return true
    }

    private fun reset() {
        downOnX = false
        downOnClear = false
        downOnInsert = false
        drawingStroke = false
    }

    // WrongThread: Bitmap.compress is flagged @WorkerThread, but this is a one-off PNG of the signature box (a few ms), and the
    // result must go straight to the InputConnection, which is main-thread only; a hop would only add a race with panel close.
    @android.annotation.SuppressLint("WrongThread")
    private fun insertSignature() {
        if (strokes.isEmpty()) return
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.save()
        canvas.scale(env.scale, env.scale)
        for (stroke in strokes) drawStrokePath(canvas, stroke)
        canvas.restore()
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        host.insertSignaturePng(out.toByteArray())
        env.closePanel()
    }
}
