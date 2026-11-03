package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The Notes CANVAS: an infinite board of note cards. A native Canvas view, no WebView.
 *
 *  - Pan: drag on empty board (or two fingers), with momentum from the shared [FlingScroller] (off under Reduce
 *    motion). Zoom: pinch, 0.25x..3x about the fingers. Fit all: [fitAll].
 *  - Cards: a drag moves one (it comes to the front), a tap opens it, a long-press asks the host for its menu, a
 *    double-tap on empty board asks the host to add a note there. Everything is reported through [Host]; the view
 *    only owns geometry, so the host persists [state] (see [NoteStore.saveCanvas]).
 *  - Smooth when big: only cards intersecting the viewport are drawn, text layouts are cached per card and rebuilt
 *    only when its note, size or ink changes, and below 0.5x the excerpt gives way to the title alone, below 0.3x
 *    to a plain block.
 *  - TalkBack: every visible card is a virtual node ("Note: Title, post-it, at x 120, y 40") with open, menu and
 *    Move left/right/up/down actions, so nothing needs a drag.
 */
class NoteCanvasView(context: Context) : View(context) {

    interface Host {
        fun onOpenNote(id: String)
        fun onCardMenu(id: String)
        fun onAddNoteAt(wx: Float, wy: Float)
        /** Cards or camera changed and should be saved (called once a gesture ends, never per frame). */
        fun onStateChanged(state: CanvasState)
    }

    var host: Host? = null

    private val density = resources.displayMetrics.density
    private var notes: Map<String, Note> = emptyMap()
    private var links: List<CanvasLink> = emptyList()
    var state: CanvasState = CanvasState()
        private set
    private var cam = CanvasCamera(0f, 0f, 1f)
    private var ordered: List<CanvasCard> = emptyList()
    private var cardsById: Map<String, CanvasCard> = emptyMap()

    /** Notes the search keeps lit; null = no filter. The rest are dimmed. */
    var highlight: Set<String>? = null
        set(v) { field = v; invalidate() }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val doubleTapMs = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val flingX = FlingScroller(this) { 1f }
    private val flingY = FlingScroller(this) { 1f }

    // ── paints ──
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
    private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 0.8f }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF8E7BFF.toInt() }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = TITLE_SIZE; typeface = Typeface.DEFAULT_BOLD }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = BODY_SIZE }
    private val rect = RectF()
    private val path = Path()

    private class CardText(val title: StaticLayout, val body: StaticLayout?)
    private val textCache = object : LinkedHashMap<String, CardText>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CardText>?) = size > CACHE_MAX
    }

    /** TEST SEAM: how many layouts were built (the cache is working when this stays flat across redraws). */
    internal var layoutsBuilt = 0
        private set
    /** TEST SEAM: cards drawn in the last frame. */
    internal var lastDrawn = 0
        private set

    init {
        isFocusable = true
        contentDescription = context.getString(R.string.s_canvas_board)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    // ── data ──

    val camera: CanvasCamera get() = cam

    /** Replace the notes and board. The camera is taken from [CanvasState.camera] unless [keepCamera]. */
    fun setData(newNotes: List<Note>, newState: CanvasState, newLinks: List<CanvasLink>, keepCamera: Boolean = false) {
        notes = newNotes.associateBy { it.id }
        links = newLinks
        state = newState
        if (!keepCamera) cam = newState.camera
        rebuildOrder()
        invalidate()
    }

    private fun rebuildOrder() {
        ordered = state.cards.values.filter { !it.hidden && it.id in notes }.sortedWith(compareBy<CanvasCard> { it.z }.thenBy { it.id })
        cardsById = ordered.associateBy { it.id }
    }

    fun setConfig(c: CanvasConfig) { state = state.copy(config = c); textCache.clear(); invalidate(); commit() }

    fun cardCount() = ordered.size
    fun card(id: String): CanvasCard? = cardsById[id]

    fun fitAll(animate: Boolean = false) {
        if (width == 0) { pendingFit = true; return }
        cam = CanvasMath.fitAll(ordered, density, width.toFloat(), height.toFloat())
        invalidate(); commit()
    }
    private var pendingFit = false

    /** Replace one card (menu actions, accessibility moves) and save. */
    fun updateCard(card: CanvasCard) {
        state = state.copy(cards = state.cards + (card.id to card))
        rebuildOrder(); invalidate(); commit()
    }

    fun bringToFront(id: String) {
        val c = state.cards[id] ?: return
        updateCard(c.copy(z = CanvasMath.frontZ(state.cards.values)))
    }

    private fun commit() { host?.onStateChanged(state.copy(camera = cam)) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (pendingFit && w > 0) { pendingFit = false; fitAll() }
    }

    // ── drawing ──

    override fun onDraw(c: Canvas) {
        val cfg = state.config
        c.drawColor(boardColor(cfg.bg))
        val k = CanvasMath.k(cam, density)
        drawGrid(c, cfg.bg, k)
        val vis = CanvasMath.visibleWorld(cam, density, width.toFloat(), height.toFloat())
        c.save()
        c.translate(cam.tx, cam.ty)
        c.scale(k, k)
        drawLinks(c, vis, cfg.bg)
        var drawn = 0
        for (card in ordered) {
            if (!CanvasMath.isVisible(card, vis, 32f)) continue
            drawCard(c, card, cfg, k)
            drawn++
        }
        lastDrawn = drawn
        c.restore()
    }

    private fun boardColor(bg: BoardBg) = when (bg) {
        BoardBg.PAPER -> 0xFFF1ECE0.toInt()
        BoardBg.DARK -> 0xFF0B0A12.toInt()
        BoardBg.GRID, BoardBg.DOTS -> 0xFF100F19.toInt()
    }

    private fun drawGrid(c: Canvas, bg: BoardBg, k: Float) {
        if (bg != BoardBg.GRID && bg != BoardBg.DOTS) return
        var step = GRID_STEP * k
        var mult = 1
        while (step < 14f * density) { step *= 5; mult *= 5 }
        gridPaint.color = 0x33FFFFFF
        val ox = ((cam.tx % step) + step) % step
        val oy = ((cam.ty % step) + step) % step
        if (bg == BoardBg.GRID) {
            gridPaint.strokeWidth = max(1f, density * 0.6f)
            var x = ox
            while (x < width) { c.drawLine(x, 0f, x, height.toFloat(), gridPaint); x += step }
            var y = oy
            while (y < height) { c.drawLine(0f, y, width.toFloat(), y, gridPaint); y += step }
        } else {
            val r = max(1.2f, 1.4f * density)
            var y = oy
            while (y < height) {
                var x = ox
                while (x < width) { c.drawCircle(x, y, r, gridPaint); x += step }
                y += step
            }
        }
    }

    private fun drawLinks(c: Canvas, vis: FloatArray, bg: BoardBg) {
        if (links.isEmpty()) return
        val zoom = cam.zoom
        val dark = bg != BoardBg.PAPER
        for (l in links) {
            val a = cardsById[l.a] ?: continue
            val b = cardsById[l.b] ?: continue
            val left = minOf(a.centerX, b.centerX); val right = maxOf(a.centerX, b.centerX)
            val top = minOf(a.centerY, b.centerY); val bottom = maxOf(a.centerY, b.centerY)
            if (right < vis[0] || left > vis[2] || bottom < vis[1] || top > vis[3]) continue
            val faint = l.kind == CanvasLink.Kind.TAG
            linkPaint.color = if (dark) (if (faint) 0x448E7BFF else 0x998E7BFF.toInt()) else (if (faint) 0x446B5FB5 else 0x996B5FB5.toInt())
            linkPaint.strokeWidth = max(1.6f, 1.6f / zoom)
            linkPaint.pathEffect = if (faint) DashPathEffect(floatArrayOf(6f / zoom.coerceAtMost(1f), 6f / zoom.coerceAtMost(1f)), 0f) else null
            val mx = (a.centerX + b.centerX) / 2; val my = (a.centerY + b.centerY) / 2
            val dx = b.centerX - a.centerX; val dy = b.centerY - a.centerY
            // Bow the line sideways by ~14% of its length so crossing links read as separate curves.
            path.reset()
            path.moveTo(a.centerX, a.centerY)
            path.quadTo(mx - dy * 0.14f, my + dx * 0.14f, b.centerX, b.centerY)
            c.drawPath(path, linkPaint)
        }
    }

    private fun cardFill(card: CanvasCard, cfg: CanvasConfig): Int =
        if (card.color != 0) card.color else if (card.style == CardStyle.PAGE) cfg.pageColor else CanvasPalette.POSTIT[0]

    private fun drawCard(c: Canvas, card: CanvasCard, cfg: CanvasConfig, k: Float) {
        val note = notes[card.id] ?: return
        val fillColor = cardFill(card, cfg)
        val ink = if (cfg.ink != 0) cfg.ink else CanvasPalette.autoInk(fillColor)
        val dimmed = highlight?.let { card.id !in it } == true
        val dragging = card.id == dragId
        val tilt = if (card.style == CardStyle.POSTIT) CanvasMath.tilt(card.id) else 0f
        c.save()
        c.rotate(tilt, card.centerX, card.centerY)
        if (dimmed) c.saveLayerAlpha(card.x - 8, card.y - 8, card.right + 12, card.bottom + 12, 70)
        val radius = if (card.style == CardStyle.POSTIT) 3f else 5f
        rect.set(card.x, card.y, card.right, card.bottom)
        shadow.alpha = if (dragging) 110 else 70
        val lift = if (dragging) 6f else 3f
        c.drawRoundRect(card.x + 1f, card.y + lift, card.right + 1f, card.bottom + lift, radius, radius, shadow)
        fill.color = fillColor
        c.drawRoundRect(rect, radius, radius, fill)
        val zoom = cam.zoom
        if (zoom >= TEXT_MIN_ZOOM) {
            val t = textFor(note, card, ink)
            if (card.style == CardStyle.PAGE) {
                rule.color = (ink and 0xFFFFFF) or 0x22000000
                var y = card.y + PAD + t.title.height + 4f + RULE_STEP - 4f
                while (y < card.bottom - 10f) { c.drawLine(card.x + 12f, y, card.right - 12f, y, rule); y += RULE_STEP }
            }
            c.save()
            c.clipRect(card.x, card.y, card.right, card.bottom)
            c.translate(card.x + PAD, card.y + PAD)
            t.title.draw(c)
            if (t.body != null && zoom >= EXCERPT_MIN_ZOOM) {
                c.translate(0f, t.title.height + 4f)
                t.body.draw(c)
            }
            c.restore()
        } else {
            blockPaint.color = (ink and 0xFFFFFF) or 0x66000000
            val bh = 10f
            c.drawRect(card.x + PAD, card.y + PAD, card.right - PAD * 3, card.y + PAD + bh, blockPaint)
            blockPaint.color = (ink and 0xFFFFFF) or 0x33000000
            c.drawRect(card.x + PAD, card.y + PAD + bh * 2, card.right - PAD, card.y + PAD + bh * 3, blockPaint)
        }
        if (dragging) {
            outline.strokeWidth = max(2f, 2f / zoom)
            c.drawRoundRect(rect, radius, radius, outline)
        }
        if (dimmed) c.restore()
        c.restore()
    }

    private fun textFor(note: Note, card: CanvasCard, ink: Int): CardText {
        val key = "${card.id}|${card.style.key}|${card.w.toInt()}x${card.h.toInt()}|${note.modified}|$ink"
        textCache[key]?.let { return it }
        layoutsBuilt++
        val width = (card.w - PAD * 2).toInt()
        titlePaint.color = ink
        val tp = TextPaint(titlePaint)
        val title = StaticLayout.Builder.obtain(note.displayTitle, 0, note.displayTitle.length, tp, width)
            .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val room = card.h - PAD * 2 - title.height - 4f
        val lineH = RULE_STEP
        val lines = (room / lineH).toInt()
        val body = if (lines >= 1) {
            val text = NoteText.snippet(note.body, if (card.style == CardStyle.PAGE) 360 else 160)
            if (text.isEmpty()) null else {
                val bp = TextPaint(bodyPaint).apply { color = (ink and 0xFFFFFF) or 0xD0000000.toInt() }
                StaticLayout.Builder.obtain(text, 0, text.length, bp, width)
                    .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END)
                    .setLineSpacing(lineH - (bp.fontMetrics.descent - bp.fontMetrics.ascent), 1f).build()
            }
        } else null
        return CardText(title, body).also { textCache[key] = it }
    }

    // ── touch ──

    private enum class Mode { NONE, PENDING, DRAG, PAN, PINCH, IGNORE }
    private var mode = Mode.NONE
    private var downId = -1
    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var activePointer = 0
    private var dragId: String? = null
    private var dragMoved = false
    private var pinchDist = 0f; private var pinchZoom = 1f
    private var pinchWorldX = 0f; private var pinchWorldY = 0f
    private var lastTapTime = 0L; private var lastTapX = 0f; private var lastTapY = 0f
    private var panned = false

    private val longPress = Runnable {
        val id = dragId ?: return@Runnable
        if (mode == Mode.PENDING || (mode == Mode.DRAG && !dragMoved)) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            mode = Mode.IGNORE
            dragId = null
            invalidate()
            host?.onCardMenu(id)
        }
    }

    private fun hit(x: Float, y: Float): CanvasCard? =
        CanvasMath.hitTest(ordered, CanvasMath.toWorldX(cam, density, x), CanvasMath.toWorldY(cam, density, y))

    override fun onTouchEvent(e: MotionEvent): Boolean {
        flingX.track(e); flingY.track(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                flingX.catchRoll(); flingY.catchRoll()
                activePointer = e.getPointerId(0)
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                dragMoved = false; panned = false
                val h = hit(e.x, e.y)
                dragId = h?.id
                mode = Mode.PENDING
                if (h != null) postDelayed(longPress, longPressMs)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                removeCallbacks(longPress)
                if (mode == Mode.DRAG) commit()
                dragId = null
                mode = Mode.PINCH
                pinchDist = max(1f, spread(e)); pinchZoom = cam.zoom
                val cx = (e.getX(0) + e.getX(1)) / 2; val cy = (e.getY(0) + e.getY(1)) / 2
                pinchWorldX = CanvasMath.toWorldX(cam, density, cx); pinchWorldY = CanvasMath.toWorldY(cam, density, cy)
                lastX = cx; lastY = cy
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> onMove(e)
            MotionEvent.ACTION_POINTER_UP -> if (mode == Mode.PINCH && e.pointerCount == 2) {
                val keep = if (e.actionIndex == 0) 1 else 0
                activePointer = e.getPointerId(keep)
                lastX = e.getX(keep); lastY = e.getY(keep)
                mode = Mode.PAN; panned = true
            }
            MotionEvent.ACTION_UP -> onUp(e)
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (mode == Mode.DRAG) commit()
                mode = Mode.NONE; dragId = null; flingX.endTracking(); flingY.endTracking(); invalidate()
            }
        }
        return true
    }

    private fun spread(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    private fun onMove(e: MotionEvent) {
        when (mode) {
            Mode.PINCH -> if (e.pointerCount >= 2) {
                val z = CanvasMath.clampZoom(pinchZoom * spread(e) / pinchDist)
                val cx = (e.getX(0) + e.getX(1)) / 2; val cy = (e.getY(0) + e.getY(1)) / 2
                val k = z * density
                cam = CanvasCamera(cx - pinchWorldX * k, cy - pinchWorldY * k, z)
                invalidate()
            }
            Mode.PENDING -> {
                val i = e.findPointerIndex(activePointer).takeIf { it >= 0 } ?: return
                if (hypot(e.getX(i) - downX, e.getY(i) - downY) > slop) {
                    removeCallbacks(longPress)
                    // Start the move from where the finger landed so the slop distance is not lost.
                    lastX = downX; lastY = downY
                    val id = dragId
                    if (id != null) {
                        mode = Mode.DRAG
                        // The card under the finger comes to the front for the drag.
                        state.cards[id]?.let { c -> updateLocal(c.copy(z = CanvasMath.frontZ(state.cards.values))) }
                    } else mode = Mode.PAN
                    onMove(e)
                }
            }
            Mode.DRAG -> {
                val i = e.findPointerIndex(activePointer).takeIf { it >= 0 } ?: return
                val k = CanvasMath.k(cam, density)
                val id = dragId ?: return
                val c = state.cards[id] ?: return
                val dx = (e.getX(i) - lastX) / k; val dy = (e.getY(i) - lastY) / k
                lastX = e.getX(i); lastY = e.getY(i)
                dragMoved = true
                updateLocal(CanvasMath.moved(c, dx, dy))
            }
            Mode.PAN -> {
                val i = e.findPointerIndex(activePointer).takeIf { it >= 0 } ?: return
                cam = cam.copy(tx = cam.tx + e.getX(i) - lastX, ty = cam.ty + e.getY(i) - lastY)
                lastX = e.getX(i); lastY = e.getY(i)
                panned = true
                invalidate()
            }
            else -> Unit
        }
    }

    /** Change a card without notifying the host (mid-gesture). */
    private fun updateLocal(card: CanvasCard) {
        state = state.copy(cards = state.cards + (card.id to card))
        rebuildOrder(); invalidate()
    }

    private fun onUp(e: MotionEvent) {
        removeCallbacks(longPress)
        parent?.requestDisallowInterceptTouchEvent(false)
        when (mode) {
            Mode.DRAG -> { commit(); dragId = null; invalidate() }
            Mode.PAN -> {
                val pid = activePointer
                val vx = flingX.scrollVelocityDu(true, pid); val vy = flingY.scrollVelocityDu(false, pid)
                val big = 1e7f
                var rolled = flingX.rollFree(-cam.tx, vx, -big, big, onEnd = { commit() }) { cam = cam.copy(tx = -it); invalidate() }
                rolled = flingY.rollFree(-cam.ty, vy, -big, big, onEnd = { commit() }) { cam = cam.copy(ty = -it); invalidate() } || rolled
                if (!rolled) commit()
            }
            Mode.PENDING -> {
                val now = e.eventTime
                val id = dragId
                if (id != null) {
                    lastTapTime = 0L
                    host?.onOpenNote(id)
                } else if (lastTapTime != 0L && now - lastTapTime <= doubleTapMs && hypot(e.x - lastTapX, e.y - lastTapY) <= slop * 3) {
                    lastTapTime = 0L
                    host?.onAddNoteAt(CanvasMath.toWorldX(cam, density, e.x), CanvasMath.toWorldY(cam, density, e.y))
                } else {
                    lastTapTime = now; lastTapX = e.x; lastTapY = e.y
                }
                dragId = null
            }
            Mode.PINCH -> commit()
            else -> Unit
        }
        mode = Mode.NONE
        flingX.endTracking(); flingY.endTracking()
    }

    // ── accessibility ──

    private val a11yIds = HashMap<String, Int>()
    private val a11yCards = HashMap<Int, String>()
    private fun a11yId(cardId: String): Int = a11yIds.getOrPut(cardId) { (a11yIds.size + 1).also { a11yCards[it] = cardId } }

    /** Cards on screen in reading order (top to bottom, then left to right); at most [A11Y_MAX]. */
    private fun visibleReading(): List<CanvasCard> {
        val vis = CanvasMath.visibleWorld(cam, density, width.toFloat(), height.toFloat())
        return ordered.filter { CanvasMath.isVisible(it, vis, 0f) }
            .sortedWith(compareBy<CanvasCard> { (it.y / 60f).toInt() }.thenBy { it.x }.thenBy { it.id })
            .take(A11Y_MAX)
    }

    internal fun describe(card: CanvasCard): String {
        val n = notes[card.id]
        val style = context.getString(if (card.style == CardStyle.POSTIT) R.string.s_style_postit else R.string.s_style_page)
        return context.getString(R.string.notes_card_desc, n?.displayTitle.orEmpty(), style, card.x.roundToInt(), card.y.roundToInt())
    }

    private val provider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@NoteCanvasView)
                this@NoteCanvasView.onInitializeAccessibilityNodeInfo(info)
                for (c in visibleReading()) info.addChild(this@NoteCanvasView, a11yId(c.id))
                return info
            }
            val id = a11yCards[virtualViewId] ?: return null
            val card = cardsById[id] ?: return null
            val info = AccessibilityNodeInfo.obtain(this@NoteCanvasView, virtualViewId)
            info.setParent(this@NoteCanvasView)
            info.packageName = context.packageName
            info.className = "android.widget.Button"
            info.contentDescription = describe(card)
            info.isClickable = true; info.isLongClickable = true; info.isEnabled = true
            val r = screenRect(card)
            info.setBoundsInParent(r)
            val loc = IntArray(2); getLocationOnScreen(loc)
            info.setBoundsInScreen(Rect(r).apply { offset(loc[0], loc[1]) })
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            info.addAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_card_left, context.getString(R.string.s_move_left)))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_card_right, context.getString(R.string.s_move_right)))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_card_up, context.getString(R.string.s_move_up)))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_card_down, context.getString(R.string.s_move_down)))
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == View.NO_ID) return this@NoteCanvasView.performAccessibilityAction(action, arguments)
            val id = a11yCards[virtualViewId] ?: return false
            return performCardAction(id, action)
        }
    }

    /** The accessibility actions on a card, also callable from tests. */
    internal fun performCardAction(id: String, action: Int): Boolean {
        val card = cardsById[id] ?: return false
        val step = CanvasMath.NUDGE
        return when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> { host?.onOpenNote(id); true }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> { host?.onCardMenu(id); true }
            R.id.action_card_left -> nudge(card, -step, 0f)
            R.id.action_card_right -> nudge(card, step, 0f)
            R.id.action_card_up -> nudge(card, 0f, -step)
            R.id.action_card_down -> nudge(card, 0f, step)
            else -> false
        }
    }

    private fun nudge(card: CanvasCard, dx: Float, dy: Float): Boolean {
        val moved = CanvasMath.moved(card, dx, dy)
        updateCard(moved)
        announce(describe(moved))
        return true
    }

    private fun announce(text: String) {
        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am?.isEnabled != true) return
        val ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
        ev.text.add(text); ev.packageName = context.packageName
        parent?.requestSendAccessibilityEvent(this, ev)
    }

    private fun screenRect(card: CanvasCard): Rect {
        val l = CanvasMath.toScreenX(cam, density, card.x); val t = CanvasMath.toScreenY(cam, density, card.y)
        val r = CanvasMath.toScreenX(cam, density, card.right); val b = CanvasMath.toScreenY(cam, density, card.bottom)
        return Rect(l.roundToInt(), t.roundToInt(), r.roundToInt(), b.roundToInt())
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = provider

    override fun onHoverEvent(event: MotionEvent): Boolean = super.onHoverEvent(event)

    /** TEST SEAM: a card's rectangle in view pixels. */
    internal fun screenRectOf(id: String): Rect? = cardsById[id]?.let(::screenRect)

    internal fun cameraForTest(c: CanvasCamera) { cam = c; invalidate() }

    companion object {
        private const val TITLE_SIZE = 14f
        private const val BODY_SIZE = 12f
        private const val PAD = 10f
        private const val RULE_STEP = 18f
        private const val GRID_STEP = 40f
        private const val CACHE_MAX = 400
        private const val A11Y_MAX = 60
        private const val TEXT_MIN_ZOOM = 0.3f
        private const val EXCERPT_MIN_ZOOM = 0.5f
    }
}
