package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * WAVE D TAB — TRANSFORM. The categories of [TextTransforms.GROUPS] in
 * [ToolsCategoryStrip] (the same strip as Symbols) over Figma-style property
 * rows: a grey label on the left and a segmented track of short options on
 * the right (`Case [AB | ab | Ab]`, `Code [camel | … | CONST]`, see [ROWS]).
 * Tapping an option runs [TextTransforms.apply] on the current
 * text-before-cursor context and REPLACES it with the result — see
 * [TransformTabView.applyTransform] for exactly how (delete-then-commit via
 * [ToolsHost.deleteBack]/[ToolsHost.commitText]). Nothing stays selected:
 * the inset segment only shows while a finger is down.
 *
 * CONTEXT TEXT: mirrors `aiContextText()` (keyboard.html ~7408-7414) as
 * actually written — despite that function's own comment ("Selected text,
 * else recent text before the cursor"), it never reads a selection at all;
 * it only ever calls `bridge.textBeforeCursor(500)` (falling back to the
 * WebView's local `typedBuffer` when that's empty, a fallback with no
 * native equivalent — see [ToolsHost.textBeforeCursor]'s own doc: Private
 * Mode already makes it return `""`, same net effect). So this tab reads
 * [ToolsHost.textBeforeCursor] only, exactly like the JS it ports — no
 * [ToolsHost.getSelectionInfo] call, matching the real behaviour rather
 * than the stale doc comment.
 *
 * GEOMETRY: design units scaled by [ToolsTabEnv.scale], so the look is the
 * same at any density. Rows split the body's height evenly, capped so a
 * short category stays top-aligned; each row's whole band (not just its
 * drawn track) is the touch target, which keeps the 2-row categories over
 * 48dp on a 1215px-wide xxhdpi phone.
 */
object ToolsTabTransform {
    const val ID = "xform"

    /** One labelled row: its transform keys and their short option labels.
     *  The full [TextTransforms.Transform.label] is the accessibility name. */
    class Row(val label: String, val options: List<Pair<String, String>>)

    /** Rows per [TextTransforms.GROUPS] category, every key exactly once. */
    val ROWS: Map<String, List<Row>> = mapOf(
        "Case" to listOf(
            Row("Case", listOf("upper" to "AB", "lower" to "ab", "title" to "Ab")),
            Row("Code", listOf("camel" to "camel", "pascal" to "Pascal", "snake" to "snake", "kebab" to "kebab", "constant" to "CONST")),
        ),
        "Lines" to listOf(
            Row("Lines", listOf("sortlines" to "Sort", "dedupe" to "Dedupe", "joinlines" to "Join")),
            Row("Spaces", listOf("trim" to "Trim")),
        ),
        "Encode / Decode" to listOf(
            Row("URL", listOf("urlenc" to "Encode", "urldec" to "Decode")),
            Row("Base64", listOf("b64enc" to "Encode", "b64dec" to "Decode")),
            Row("JSON", listOf("jsonfmt" to "Pretty")),
        ),
    )

    /** Register this tab's [ToolsTabFactory] with [NativeToolsPanel]. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> TransformTabView(ctx, host, env) }
    }
}

class TransformTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

    companion object {
        private const val PAD_H = ToolsCategoryStrip.PAD_H
        /** Label column: fits "Base64"/"Spaces" with a clear gap before the track. */
        private const val LABEL_COL_W = 250f
        private const val MAX_PITCH = 216f
        private const val MIN_PITCH = 140f
        private const val TRACK_H = 112f
        private const val TRACK_RADIUS = 22f
        private const val SEG_INSET = 5f
        private const val SEG_RADIUS = 17f
        private const val DIVIDER_W = 2f
        private const val DIVIDER_INSET = 30f
        private const val FONT = 54f
        /** Least room either side of an option's text, where width allows. */
        private const val SEG_PAD_MIN = 32f
        /** Options share one width: the longest row fills the space right of
         *  the label column and the others line up beneath it. */
        private val MAX_OPTIONS = ToolsTabTransform.ROWS.values.flatten().maxOf { it.options.size }

        private val COLOR_ROW_LABEL = Color.parseColor("#8A8A8A")
        private val COLOR_TRACK = Color.parseColor("#15161A")
        private val COLOR_DIVIDER = Color.argb(20, 255, 255, 255)
        private val COLOR_OPTION_TEXT = Color.parseColor("#E4E4EC")
        private val COLOR_PRESSED = Color.parseColor("#2A2B31")

        private const val A11Y_OPTION_BASE = 100
    }

    private class Option(val key: String, val short: String, val rect: RectF)
    private fun Option.inView(): RectF = RectF(rect).apply { offset(0f, -scrollYPos) }
    private class LaidRow(val label: String, val track: RectF, val bandTop: Float, var bandBottom: Float, val options: List<Option>)

    private var activeGroup = 0
    private var cats: List<ToolsCategoryStrip.Label> = emptyList()
    private var rows: List<LaidRow> = emptyList()
    private var contentHeight = 0f
    private var scrollYPos = 0f
    private var pressedKey: String? = null

    private val catPaint = ToolsCategoryStrip.newLabelPaint()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private var downX = 0f
    private var downY = 0f
    private var downScrollY = 0f
    private var trackingPointerId = -1
    private var isDragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scale: Float get() = env.scale
    private val stripH: Float get() = ToolsCategoryStrip.HEIGHT * scale

    init {
        contentDescription = "Transform"
        isClickable = true
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recompute()
    }

    private fun recompute() {
        if (width <= 0) return
        cats = ToolsCategoryStrip.layout(TextTransforms.GROUPS.map { it.first }, catPaint, scale)
        val groupRows = ToolsTabTransform.ROWS[TextTransforms.GROUPS[activeGroup].first].orEmpty()
        val trackLeft = (PAD_H + LABEL_COL_W) * scale
        val avail = width - PAD_H * scale - trackLeft
        // A narrow body (the side nav column) squeezes the shared column; a
        // category of shorter rows may then widen its own to fit its text.
        textPaint.textSize = FONT * scale
        val widest = groupRows.flatMap { it.options }.maxOfOrNull { textPaint.measureText(it.second) } ?: 0f
        val segW = maxOf(avail / MAX_OPTIONS, widest + 2 * SEG_PAD_MIN * scale)
            .coerceAtMost(avail / (groupRows.maxOfOrNull { it.options.size } ?: 1))
        val trackH = TRACK_H * scale
        val pitch = ((height - stripH) / groupRows.size.coerceAtLeast(1))
            .coerceIn(MIN_PITCH * scale, MAX_PITCH * scale)
        rows = groupRows.mapIndexed { i, row ->
            val bandTop = stripH + i * pitch
            val top = bandTop + (pitch - trackH) / 2f
            val opts = row.options.mapIndexed { j, (key, short) ->
                Option(key, short, RectF(trackLeft + j * segW, top, trackLeft + (j + 1) * segW, top + trackH))
            }
            LaidRow(row.label, RectF(trackLeft, top, opts.last().rect.right, top + trackH), bandTop, bandTop + pitch, opts)
        }
        contentHeight = stripH + rows.size * pitch
        // The last row also owns whatever is left below it.
        rows.lastOrNull()?.let { it.bandBottom = maxOf(it.bandBottom, height.toFloat()) }
        clampScroll()
    }

    private fun shownOptions(): List<Option> = rows.flatMap { it.options }

    private fun maxScroll(): Float = (contentHeight - height).coerceAtLeast(0f)
    private fun clampScroll() { scrollYPos = scrollYPos.coerceIn(0f, maxScroll()) }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        ToolsCategoryStrip.draw(canvas, cats, activeGroup, scale, 0f, width, catPaint, barPaint)
        canvas.save()
        canvas.clipRect(0f, stripH, width.toFloat(), height.toFloat())
        canvas.translate(0f, -scrollYPos)
        textPaint.textSize = FONT * scale
        for (row in rows) drawRow(canvas, row)
        canvas.restore()
    }

    private fun drawRow(canvas: Canvas, row: LaidRow) {
        val fm = textPaint.fontMetrics
        val baseline = row.track.centerY() - (fm.ascent + fm.descent) / 2f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = COLOR_ROW_LABEL
        canvas.drawText(row.label, PAD_H * scale, baseline, textPaint)

        fillPaint.color = COLOR_TRACK
        canvas.drawRoundRect(row.track, TRACK_RADIUS * scale, TRACK_RADIUS * scale, fillPaint)
        val pressedIdx = row.options.indexOfFirst { it.key == pressedKey }
        if (pressedIdx >= 0) {
            val r = RectF(row.options[pressedIdx].rect)
            r.inset(SEG_INSET * scale, SEG_INSET * scale)
            fillPaint.color = COLOR_PRESSED
            canvas.drawRoundRect(r, SEG_RADIUS * scale, SEG_RADIUS * scale, fillPaint)
        }
        fillPaint.color = COLOR_DIVIDER
        for (j in 1 until row.options.size) {
            if (j == pressedIdx || j - 1 == pressedIdx) continue
            val x = row.options[j].rect.left
            val half = DIVIDER_W * scale / 2f
            canvas.drawRect(x - half, row.track.top + DIVIDER_INSET * scale, x + half, row.track.bottom - DIVIDER_INSET * scale, fillPaint)
        }
        textPaint.textAlign = Paint.Align.CENTER
        for ((j, opt) in row.options.withIndex()) {
            textPaint.color = if (j == pressedIdx) Color.WHITE else COLOR_OPTION_TEXT
            canvas.drawText(opt.short, opt.rect.centerX(), baseline, textPaint)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — category tap, option tap (a row's whole band, within its
    // option's column), and a vertical drag for when the rows overflow a
    // short panel. One tracked pointer, same discipline as Symbols.
    // ─────────────────────────────────────────────────────────────────────

    /** The option under content point ([x], [y]): its row's band, its own column. */
    private fun optionAt(x: Float, y: Float): Option? {
        val row = rows.firstOrNull { y >= it.bandTop && y < it.bandBottom } ?: return null
        return row.options.firstOrNull { x >= it.rect.left && x < it.rect.right }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                downScrollY = scrollYPos
                isDragging = false
                pressedKey = if (downY >= stripH) optionAt(downX, downY + scrollYPos)?.key else null
                if (pressedKey != null) invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!isDragging && (abs(x - downX) > touchSlop || abs(y - downY) > touchSlop)) {
                    isDragging = true
                    pressedKey = null
                    invalidate()
                }
                if (isDragging && downY >= stripH && maxScroll() > 0f) {
                    scrollYPos = downScrollY - (y - downY)
                    clampScroll()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    if (downY < stripH) {
                        selectGroup(ToolsCategoryStrip.indexAt(cats, downX))
                    } else {
                        pressedKey?.let { key -> applyTransform(key) }
                    }
                }
                finishTouch()
            }
            MotionEvent.ACTION_CANCEL -> finishTouch()
        }
        return true
    }

    private fun finishTouch() {
        pressedKey = null
        trackingPointerId = -1
        isDragging = false
        invalidate()
    }

    /** Shows category [i]'s rows (a no-op for the active or an unknown one). */
    internal fun selectGroup(i: Int) {
        if (i !in TextTransforms.GROUPS.indices || i == activeGroup) return
        activeGroup = i
        scrollYPos = 0f
        recompute()
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    /** Inspection hooks for tests. */
    internal val activeGroupIndex: Int get() = activeGroup

    /** Category label [i]'s text box in view coordinates. */
    internal fun categoryBounds(i: Int): RectF = cats[i].let { RectF(it.left, 0f, it.right, stripH) }

    /** Option [key]'s drawn segment in view coordinates, or null when its
     *  category isn't showing. */
    internal fun optionBounds(key: String): RectF? = shownOptions().firstOrNull { it.key == key }?.inView()

    /** Row [i]'s full touch band, top to bottom, in view coordinates. */
    internal fun rowBand(i: Int): Pair<Float, Float> = rows[i].let { (it.bandTop - scrollYPos) to (it.bandBottom - scrollYPos) }

    /**
     * Runs [key]'s transform and commits the result. Mirrors `doTransform`
     * (keyboard.html ~12423-12430) PLUS the field edit `insertAiResult()`
     * (keyboard.html ~7629-7639) performs once the (here: immediate, no
     * preview sheet) "Insert" happens:
     * ```
     * const text = aiContextText(); if(!text) return;
     * aiPending = text;
     * let out; try{ out=spec.fn(text); }catch(e){ out=text; }
     * // insertAiResult():
     * for (i=0;i<aiPending.length;i++) bridge.deleteBack();
     * bridge.commitText(out);
     * ```
     * [ToolsHost.deleteBack] (added to the contract after this tab's first
     * pass — see this wave's report) makes the delete-then-commit replace
     * possible natively: it deletes one character before the cursor per
     * call (or the active selection on its first call — same as
     * `AndroidBridge.deleteBack()`), so calling it `text.length` times
     * removes exactly the span [text] was read from, then [ToolsHost.commitText]
     * puts the transformed result back — an exact match for
     * `insertAiResult()`, not an approximation.
     *
     * COMMIT METHOD: [ToolsHost.commitText], not [ToolsHost.commitPastedText]
     * — [ToolsHost.commitText]'s own doc explicitly names this tab's exact
     * case ("a Transform tab's rewritten text going back in as 'what the
     * user typed'"), overriding what the legacy WebView bridge call happens
     * to be (there is no bridge call here to defer to — the JS itself goes
     * through the shared `commitText`-calling `insertAiResult` for this
     * too).
     */
    private fun applyTransform(key: String) {
        val text = host.textBeforeCursor(500).trim()
        if (text.isEmpty()) return
        val out = TextTransforms.apply(key, text) ?: return
        repeat(text.length) { host.deleteBack() }
        host.commitText(out)
        host.vibrate("action")
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — the strip's categories and every visible option as
    // virtual nodes, each option named by its transform's full label
    // ("UPPERCASE", "URL decode") rather than the short glyph drawn.
    // ─────────────────────────────────────────────────────────────────────

    private var nodeProvider: TransformNodeProvider? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider =
        nodeProvider ?: TransformNodeProvider().also { nodeProvider = it }

    private inner class TransformNodeProvider : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            val self = this@TransformTabView
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(self)
                onInitializeAccessibilityNodeInfo(info)
                cats.indices.forEach { info.addChild(self, it) }
                shownOptions().indices.forEach { info.addChild(self, A11Y_OPTION_BASE + it) }
                return info
            }
            val (label, bounds, selected) = if (virtualViewId >= A11Y_OPTION_BASE) {
                val opt = shownOptions().getOrNull(virtualViewId - A11Y_OPTION_BASE) ?: return null
                Triple(TextTransforms.TRANSFORMS[opt.key]?.label ?: opt.short, opt.inView(), false)
            } else {
                if (virtualViewId !in cats.indices) return null
                Triple(cats[virtualViewId].text, categoryBounds(virtualViewId), virtualViewId == activeGroup)
            }
            val info = AccessibilityNodeInfo.obtain(self, virtualViewId)
            info.setParent(self)
            info.packageName = context.packageName
            info.className = View::class.java.name
            info.contentDescription = label
            info.isSelected = selected
            info.isClickable = true
            info.isEnabled = true
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            val inParent = Rect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt())
            info.setBoundsInParent(inParent)
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            info.setBoundsInScreen(Rect(inParent).apply { offset(loc[0], loc[1]) })
            info.isVisibleToUser = virtualViewId < A11Y_OPTION_BASE || (inParent.bottom > stripH && inParent.top < height)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == View.NO_ID) return performAccessibilityAction(action, arguments)
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            if (virtualViewId >= A11Y_OPTION_BASE) {
                val opt = shownOptions().getOrNull(virtualViewId - A11Y_OPTION_BASE) ?: return false
                applyTransform(opt.key)
            } else {
                if (virtualViewId !in cats.indices) return false
                selectGroup(virtualViewId)
            }
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }
}
