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
import android.view.accessibility.AccessibilityManager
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
 * same at any density. Every category has two rows and row 0 sits at the
 * same height in each. A row's touch band is its track plus half the gap to
 * its neighbour; above row 0 the strip keeps the sliver under its labels,
 * and below the last row only a short slop is live. A transform rewrites the
 * field with no undo, so blank space never fires one.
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
            Row("Order", listOf("sortlines" to "Sort", "dedupe" to "Dedupe")),
            Row("Tidy", listOf("joinlines" to "Join", "trim" to "Trim")),
        ),
        "Encode / Decode" to listOf(
            Row("Encode", listOf("urlenc" to "URL", "b64enc" to "Base64")),
            // Pretty-printing turns packed JSON back into readable text, the
            // same direction as the two decodes beside it.
            Row("Decode", listOf("urldec" to "URL", "b64dec" to "Base64", "jsonfmt" to "JSON")),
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
        /** Label column where the body is wide enough for it. */
        private const val LABEL_COL_W = 250f
        /** Label to track, when a narrow body sizes the column to its labels. */
        private const val LABEL_GAP = 36f
        /** Strip bottom to row 0's track top, the same in every category. */
        private const val FIRST_GAP = 52f
        private const val MAX_PITCH = 224f
        private const val MIN_PITCH = 140f
        private const val TRACK_H = 112f
        /** How far the strip's own hit zone reaches below it; row 0's band starts there. */
        private const val STRIP_SLOP = 20f
        /** How far the last row's band reaches below its track. */
        private const val EDGE_SLOP = 32f
        private const val TRACK_RADIUS = 22f
        private const val SEG_INSET = 5f
        private const val SEG_RADIUS = 17f
        private const val DIVIDER_W = 2f
        private const val DIVIDER_INSET = 30f
        /** The segments' text: body text on [ToolsType]'s scale. It used to be 54 du, UNDER the sub-tab
         *  strip's 58 du — the section label read larger than the text it labels. */
        private const val FONT = ToolsType.BODY
        /** The row labels ("Case", "Code") and — via [ToolsCategoryStrip]'s `font` — the sub-tab
         *  titles (Case / Lines / Encode / Decode): quieter than the segments, 0.83 x [FONT]. */
        private const val LABEL_FONT = ToolsType.LABEL
        /** Least room either side of an option's text. */
        private const val SEG_PAD_MIN = 26f
        /** Options share one width: the longest row fills the space right of
         *  the label column and the others line up beneath it. */
        private val MAX_OPTIONS = ToolsTabTransform.ROWS.values.flatten().maxOf { it.options.size }

        private val COLOR_ROW_LABEL = Color.parseColor("#8A8A8A")
        private val COLOR_TRACK = Color.parseColor("#15161A")
        private val COLOR_DIVIDER = Color.argb(20, 255, 255, 255)
        private val COLOR_OPTION_TEXT = Color.parseColor("#E4E4EC")
        private val COLOR_PRESSED = Color.parseColor("#2A2B31")

        private const val A11Y_OPTION_BASE = 100
        private const val A11Y_NONE = Int.MIN_VALUE
    }

    private class Option(val key: String, val short: String, val rect: RectF)
    private fun Option.inView(): RectF = RectF(rect).apply { offset(0f, -scrollYPos) }
    private class LaidRow(val label: String, val track: RectF, val bandTop: Float, val bandBottom: Float, val options: List<Option>)

    private var activeGroup = 0
    private var cats: List<ToolsCategoryStrip.Label> = emptyList()
    private var rows: List<LaidRow> = emptyList()
    private var contentHeight = 0f
    private var scrollYPos = 0f
    private var pressedKey: String? = null
    private var optionTextSize = 0f
    /** The sub-tab titles' size in du — [LABEL_FONT] unless a narrow body has shrunk the segments' text. */
    private var stripFont = LABEL_FONT

    private val catPaint = ToolsCategoryStrip.newLabelPaint()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        color = COLOR_ROW_LABEL
    }

    private var downX = 0f
    private var downY = 0f
    private var downScrollY = 0f
    private var trackingPointerId = -1
    private var isDragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scale: Float get() = env.scale

    /** Release velocity + coast for the rows' vertical scroll (round 21 / item B). The scroll
     *  itself is in px here, the coast in design units, so every call converts by [scale]. */
    private val fling = FlingScroller(this) { 1f / scale }
    /** A touch whose DOWN caught the rows mid-roll: it only stops the scroll, never picks an option. */
    private var caughtRoll = false
    /** Test seams: the coast's clock/frame hooks, and the scroll it drives (px). */
    internal val flingForTest: FlingScroller get() = fling
    internal fun scrollForTest(): Float = scrollYPos
    internal fun maxScrollForTest(): Float = maxScroll()
    private val stripH: Float get() = ToolsCategoryStrip.HEIGHT * scale
    /** Taps above this (view y) belong to the category strip. */
    private val stripHitBottom: Float get() = stripH + STRIP_SLOP * scale

    init {
        contentDescription = "Transform"
        isClickable = true
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recompute()
    }

    /** How one category's rows fit the body: where its tracks start, how wide a segment is, and the
     *  size its option text ends up at (px). */
    private class Fit(val trackLeft: Float, val segW: Float, val optionPx: Float)

    private fun fit(groupRows: List<ToolsTabTransform.Row>): Fit {
        val pad = PAD_H * scale
        textPaint.textSize = FONT * scale
        labelPaint.textSize = LABEL_FONT * scale
        val widest = groupRows.flatMap { it.options }.maxOfOrNull { textPaint.measureText(it.second) } ?: 0f
        val segPad = SEG_PAD_MIN * scale
        val need = widest + 2 * segPad
        var labelCol = LABEL_COL_W * scale
        if ((width - 2 * pad - labelCol) / MAX_OPTIONS < need) {
            // A narrow body (beside the side nav): this category's own labels
            // set the column, so its options keep their full size.
            val labelW = groupRows.maxOfOrNull { labelPaint.measureText(it.label) } ?: 0f
            labelCol = minOf(labelCol, labelW + LABEL_GAP * scale)
        }
        val trackLeft = pad + labelCol
        val avail = width - pad - trackLeft
        val segW = maxOf(avail / MAX_OPTIONS, need)
            .coerceAtMost(avail / (groupRows.maxOfOrNull { it.options.size } ?: 1))
        // Narrower still, the text gives way rather than the padding.
        val optionPx = if (segW >= need || widest <= 0f) FONT * scale else FONT * scale * (segW - 2 * segPad) / widest
        return Fit(trackLeft, segW, optionPx)
    }

    private fun recompute() {
        if (width <= 0) return
        val groupRows = ToolsTabTransform.ROWS[TextTransforms.GROUPS[activeGroup].first].orEmpty()
        val fit = fit(groupRows)
        val trackLeft = fit.trackLeft
        val segW = fit.segW
        optionTextSize = fit.optionPx
        // The labels (row labels and sub-tab titles) stay 0.83 x the text they label: when a narrow body
        // makes the segments' text give way, they give way with it, so a title is never larger than its
        // body. The strip's titles follow the SMALLEST option size of any category, so the strip does not
        // change size as the categories are switched.
        val smallestOptionPx = TextTransforms.GROUPS.minOf { g -> fit(ToolsTabTransform.ROWS[g.first].orEmpty()).optionPx }
        val ratio = ToolsType.LABEL / ToolsType.BODY
        stripFont = minOf(LABEL_FONT * scale, smallestOptionPx * ratio) / scale
        cats = ToolsCategoryStrip.layout(TextTransforms.GROUPS.map { it.first }, catPaint, scale, stripFont)
        labelPaint.textSize = minOf(LABEL_FONT * scale, fit.optionPx * ratio)

        val trackH = TRACK_H * scale
        val edgeSlop = EDGE_SLOP * scale
        val top0 = stripH + FIRST_GAP * scale
        val pitch = if (groupRows.size < 2) 0f else
            ((height - top0 - trackH - edgeSlop) / (groupRows.size - 1)).coerceIn(MIN_PITCH * scale, MAX_PITCH * scale)
        val half = (pitch - trackH) / 2f
        rows = groupRows.mapIndexed { i, row ->
            val top = top0 + i * pitch
            val opts = row.options.mapIndexed { j, (key, short) ->
                Option(key, short, RectF(trackLeft + j * segW, top, trackLeft + (j + 1) * segW, top + trackH))
            }
            val bandTop = if (i == 0) stripHitBottom else top - half
            val bandBottom = if (i == groupRows.lastIndex) top + trackH + edgeSlop else top + trackH + half
            LaidRow(row.label, RectF(trackLeft, top, opts.last().rect.right, top + trackH), bandTop, bandBottom, opts)
        }
        contentHeight = rows.lastOrNull()?.bandBottom ?: stripH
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
        ToolsCategoryStrip.draw(canvas, cats, activeGroup, scale, 0f, width, catPaint, barPaint, stripFont)
        canvas.save()
        canvas.clipRect(0f, stripH, width.toFloat(), height.toFloat())
        canvas.translate(0f, -scrollYPos)
        textPaint.textSize = optionTextSize
        for (row in rows) drawRow(canvas, row)
        canvas.restore()
    }

    private fun drawRow(canvas: Canvas, row: LaidRow) {
        val fm = textPaint.fontMetrics
        val baseline = row.track.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(row.label, PAD_H * scale, baseline, labelPaint)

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
    // Touch — category tap, option tap (a row's band, within its option's
    // column), and a vertical drag for when the rows overflow a short
    // panel. One tracked pointer, same discipline as Symbols.
    // ─────────────────────────────────────────────────────────────────────

    /** The option under content point ([x], [y]): its row's band, its own column. */
    private fun optionAt(x: Float, y: Float): Option? {
        val row = rows.firstOrNull { y >= it.bandTop && y < it.bandBottom } ?: return null
        return row.options.firstOrNull { x >= it.rect.left && x < it.rect.right }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                // Catch a coast where it is: this touch stops the rows, it applies nothing.
                // Only a touch on the rows catches: the category strip above them answers
                // on its first tap, and a coast down to its last few dp counts as at rest.
                caughtRoll = fling.catchRoll(downY >= stripHitBottom)
                downScrollY = scrollYPos
                isDragging = false
                pressedKey = if (!caughtRoll && downY >= stripHitBottom) optionAt(downX, downY + scrollYPos)?.key else null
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
                    if (caughtRoll) {
                        // The catching touch only stopped the rows.
                    } else if (downY < stripHitBottom) {
                        selectGroup(ToolsCategoryStrip.indexAt(cats, downX))
                    } else {
                        pressedKey?.let { key -> applyTransform(key) }
                    }
                } else if (downY >= stripH && maxScroll() > 0f) {
                    // Released with speed: the rows keep scrolling, stopping at their ends.
                    val v = fling.scrollVelocityDu(horizontal = false, pointerId = trackingPointerId)
                    fling.rollFree(scrollYPos / scale, v, 0f, maxScroll() / scale) { scrollYPos = it * scale; clampScroll(); invalidate() }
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
        caughtRoll = false
        fling.endTracking()
        invalidate()
    }

    /** Shows category [i]'s rows (a no-op for the active or an unknown one). */
    internal fun selectGroup(i: Int) {
        if (i !in TextTransforms.GROUPS.indices || i == activeGroup) return
        activeGroup = i
        fling.stop()
        scrollYPos = 0f
        recompute()
        // The option nodes now name other transforms.
        if (a11yFocusedId >= A11Y_OPTION_BASE) a11yFocusedId = A11Y_NONE
        if (hoveredId >= A11Y_OPTION_BASE) hoveredId = A11Y_NONE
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

    /** Test seam: where a finger picks option [key] — its column across its row's whole band (the track plus the
     *  share of the gap each side), not just the drawn segment. Px in this view's coordinates. */
    internal fun optionHitBounds(key: String): RectF? {
        val row = rows.firstOrNull { r -> r.options.any { it.key == key } } ?: return null
        val o = row.options.first { it.key == key }
        return RectF(o.rect.left, row.bandTop, o.rect.right, row.bandBottom).apply { offset(0f, -scrollYPos) }
    }

    /** Row [i]'s full touch band, top to bottom, in view coordinates. */
    internal fun rowBand(i: Int): Pair<Float, Float> = rows[i].let { (it.bandTop - scrollYPos) to (it.bandBottom - scrollYPos) }

    /** The virtual node explore-by-touch last entered, or null. */
    internal val hoveredVirtualId: Int? get() = hoveredId.takeIf { it != A11Y_NONE }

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
     * with one deliberate fix: `aiPending` there is the TRIMMED context, so
     * whitespace right before the cursor (the usual state after typing a
     * word and a space) left that many characters of the original in the
     * field ahead of the result ("hello world " → "hHELLO WORLD"). Here the
     * trailing whitespace is deleted too and put back after the result, so
     * only the transformed span changes. Leading whitespace is never
     * reached, as before. [ToolsHost.deleteBack] deletes one UTF-16 unit
     * before the cursor per call, matching [String.length]; with a selection
     * active its first call clears the selection instead, as in the JS.
     *
     * COMMIT METHOD: [ToolsHost.commitText], not [ToolsHost.commitPastedText]
     * — [ToolsHost.commitText]'s own doc explicitly names this tab's exact
     * case ("a Transform tab's rewritten text going back in as 'what the
     * user typed'").
     */
    private fun applyTransform(key: String) {
        val raw = host.textBeforeCursor(500)
        val body = raw.trimEnd()
        val tail = raw.substring(body.length)
        val text = body.trimStart()
        if (text.isEmpty()) return
        val out = TextTransforms.apply(key, text) ?: return
        repeat(text.length + tail.length) { host.deleteBack() }
        host.commitText(out + tail)
        host.vibrate("action")
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — the strip's categories and every visible option as
    // virtual nodes, each option named by its transform's full label
    // ("UPPERCASE", "URL decode") rather than the short glyph drawn. Nodes
    // take accessibility focus and explore-by-touch hovers map onto them,
    // so TalkBack can swipe to and land on each one.
    // ─────────────────────────────────────────────────────────────────────

    private var nodeProvider: TransformNodeProvider? = null
    private var a11yFocusedId = A11Y_NONE
    private var hoveredId = A11Y_NONE

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider =
        nodeProvider ?: TransformNodeProvider().also { nodeProvider = it }

    /** The virtual node under view point ([x], [y]), hit-tested like a tap. */
    private fun virtualIdAt(x: Float, y: Float): Int {
        if (y < stripHitBottom) return ToolsCategoryStrip.indexAt(cats, x).takeIf { it in cats.indices } ?: A11Y_NONE
        val idx = optionAt(x, y + scrollYPos)?.let { shownOptions().indexOf(it) } ?: -1
        return if (idx >= 0) A11Y_OPTION_BASE + idx else A11Y_NONE
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val id = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) A11Y_NONE else virtualIdAt(event.x, event.y)
        if (id != hoveredId) {
            if (hoveredId != A11Y_NONE) sendVirtualEvent(hoveredId, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hoveredId = id
            if (id != A11Y_NONE) sendVirtualEvent(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        }
        return super.onHoverEvent(event)
    }

    /** Sends [type] from virtual node [id]. Skipped while accessibility is
     *  off, where the framework would throw (a mouse hover still lands here). */
    private fun sendVirtualEvent(id: Int, type: Int) {
        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am?.isEnabled != true) return
        val event = AccessibilityEvent.obtain(type)
        event.setSource(this, id)
        event.packageName = context.packageName
        event.className = View::class.java.name
        parent?.requestSendAccessibilityEvent(this, event)
    }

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
            val focused = virtualViewId == a11yFocusedId
            info.isAccessibilityFocused = focused
            info.addAction(
                if (focused) AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                else AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
            )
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
            val exists = if (virtualViewId >= A11Y_OPTION_BASE) {
                virtualViewId - A11Y_OPTION_BASE in shownOptions().indices
            } else {
                virtualViewId in cats.indices
            }
            if (!exists) return false
            when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocusedId == virtualViewId) return false
                    val old = a11yFocusedId
                    a11yFocusedId = virtualViewId
                    if (old != A11Y_NONE) sendVirtualEvent(old, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocusedId != virtualViewId) return false
                    a11yFocusedId = A11Y_NONE
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    if (virtualViewId >= A11Y_OPTION_BASE) {
                        applyTransform(shownOptions()[virtualViewId - A11Y_OPTION_BASE].key)
                    } else {
                        selectGroup(virtualViewId)
                    }
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    return true
                }
            }
            return false
        }
    }
}
