package xyz.mdhv.clackpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.floor

/**
 * FN TAB — F1 to F12 plus Esc, Tab, Ins, Del, Home, End, PgUp and PgDn, sent to the focused field as real key events (so a
 * terminal, an editor or a remote desktop sees an actual F5, not the text "F5"). Opened like Clipboard and Emoji: from the
 * Tools panel, or from an "Fn" chip on the function row. The last few keys used sit on a row of their own at the top, and
 * they are what a flick up and a pull down on the row's Fn chip use (see [QuickRecents]).
 *
 * Holographic: each section is one drawn [FnHoloGrid] on a pitch-black ground — smoked-glass keys with thin luminous
 * hairline edges and glowing legends (a blurred glow pass under a crisp core) in the keyboard's accent
 * ([SkinTheme.glowColor], read live so a theme change follows). Every cell is at least [MIN_KEY_DP] tall and a fifth of
 * the width; TalkBack sees one virtual button per key through [DrawnControlsA11y].
 */
object ToolsTabFn {
    const val ID = "fn"
    internal const val COLUMNS = 5
    /** The least a key is tall, in dp: the touch-target floor. */
    internal const val MIN_KEY_DP = 48f
    /** The gap between neighbouring keys, in dp; it belongs to the touch cells, so a touch target is the key plus half of it on every side. */
    internal const val GAP_DP = 6f
    /**
     * Clear margin, in dp, between a grid's edge and its outermost keys. It must cover the widest blur drawn around a
     * key (the pressed halo's 9 dp) less the half gap, or the view's own bounds would cut the glow off in a hard line.
     */
    internal const val GLOW_PAD_DP = 10f

    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> FnTabView(context, host, env) }
    }
}

class FnTabView(context: Context, private val host: ToolsHost, private val env: ToolsTabEnv) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private val content = LinearLayout(context).apply { orientation = VERTICAL }
    private val grids = ArrayList<FnHoloGrid>(2)

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        // no side padding: each grid carries its own glow margin ([ToolsTabFn.GLOW_PAD_DP]) so the halo fades out in it
        content.setPadding(0, dp(2f), 0, dp(2f))
        val scroller = ScrollView(context).apply { isFillViewport = false; isVerticalScrollBarEnabled = false; setBackgroundColor(Color.BLACK) }
        // keys that scroll in or out of view change TalkBack's visible set
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> for (g in grids) g.onScrolled() }
        scroller.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroller, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        build()
    }

    private fun build() {
        content.removeAllViews()
        grids.clear()
        val recents = QuickRecents.list(context, ToolsTabFn.ID).mapNotNull { l -> FnKeys.KEYS.firstOrNull { it.label == l } }
        if (recents.isNotEmpty()) {
            content.addView(label("Recent"))
            content.addView(grid(recents, recent = true))
        }
        content.addView(label("Function keys"))
        content.addView(grid(FnKeys.KEYS, recent = false))
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = text; setTextColor(Color.parseColor("#8b8ba0")); textSize = 12f
        isAllCaps = true; letterSpacing = 0.08f
        // lines up with the keys' left edge: the grid's glow margin plus half a gap
        setPadding(dp(ToolsTabFn.GLOW_PAD_DP + ToolsTabFn.GAP_DP / 2f), dp(6f), 0, 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun grid(keys: List<FnKeys.Key>, recent: Boolean): FnHoloGrid =
        FnHoloGrid(context, keys, recent, accent = { env.theme.glowColor }, onKey = ::fire).also {
            grids.add(it)
            it.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    private fun fire(k: FnKeys.Key) {
        host.sendKeyCode(k.keyCode)
        host.vibrate("key")
        QuickRecents.record(context, ToolsTabFn.ID, k.label, host.capabilities.privateMode)
    }

    /** Test seam: the drawn grids, Recent first when there is one. */
    internal fun gridsForTest(): List<FnHoloGrid> = grids
}

/**
 * One section of the Fn tab, drawn: [ToolsTabFn.COLUMNS] equal touch cells per row, each [ToolsTabFn.MIN_KEY_DP] plus
 * [ToolsTabFn.GAP_DP] tall, with the key itself inset half a gap, all inside a [ToolsTabFn.GLOW_PAD_DP] margin the glow
 * fades out in (the outermost touch cells reach across it to the view's edge, so it is not a dead strip). Every shader is built in [onSizeChanged]; the accent
 * reaches the canvas only as a paint colour, so [onDraw] allocates nothing.
 */
@SuppressLint("ViewConstructor")
class FnHoloGrid(
    context: Context,
    private val keys: List<FnKeys.Key>,
    private val recent: Boolean,
    private val accent: () -> Int,
    private val onKey: (FnKeys.Key) -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val rows = (keys.size + ToolsTabFn.COLUMNS - 1) / ToolsTabFn.COLUMNS
    private val cellH = (ToolsTabFn.MIN_KEY_DP + ToolsTabFn.GAP_DP) * density
    private val inset = ToolsTabFn.GAP_DP / 2f * density
    private val pad = ToolsTabFn.GLOW_PAD_DP * density
    private val radius = 10f * density
    private val hair = maxOf(1f, density * .75f)

    /** Touch / TalkBack cells (the key plus half a gap all round) and the drawn keys, in view pixels. */
    private val cells = Array(keys.size) { RectF() }
    private val keyRects = Array(keys.size) { RectF() }
    private val glassShaders = arrayOfNulls<Shader>(keys.size)
    private val sheenShaders = arrayOfNulls<Shader>(keys.size)
    /** TalkBack bounds per key (the touch cell, rounded out); visibility is worked out live in [a11yControls]. */
    private val a11yBounds = Array(keys.size) { Rect() }
    private val visible = Rect()
    /** Which keys TalkBack was last told are on screen, so a scroll only announces a change when that set moves. */
    private val shownLast = BooleanArray(keys.size)

    private var pressed = -1

    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; maskFilter = BlurMaskFilter(9f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = hair }
    private val edgeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * hair; maskFilter = BlurMaskFilter(2.5f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val face = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val legendGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = face; textAlign = Paint.Align.CENTER; textSize = 15f * resources.displayMetrics.scaledDensity
        maskFilter = BlurMaskFilter(4f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val legendGlowDown = Paint(legendGlow).apply { maskFilter = BlurMaskFilter(7f * density, BlurMaskFilter.Blur.NORMAL) }
    private val legend = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textAlign = Paint.Align.CENTER; textSize = legendGlow.textSize }
    /** The legend size the user's font scale asks for, px. The keys do not grow with it (fixed dp cells). */
    private val legendBase = legendGlow.textSize
    /** Per key: the legend size actually drawn, px ([legendBase] or smaller, so the legend fits its key; see [fitLegends]),
     *  and its baseline offset from the key's centre, so it sits optically centred. Worked out in [onSizeChanged]. */
    private val legendSize = FloatArray(keys.size) { legendBase }
    private val baselineDy = FloatArray(keys.size)
    private val measurePaint = Paint(legend)

    private val a11y = DrawnControlsA11y(this, controls = ::a11yControls, onClick = { i -> keys.getOrNull(i)?.let(onKey) },
        // the framework scrolled a focused TextView into view; do the same for a drawn key
        onFocused = { i -> a11yBounds.getOrNull(i)?.let { requestRectangleOnScreen(Rect(it), false) } })

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, ceil(rows * cellH + 2f * pad).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val cw = (w - 2f * pad) / ToolsTabFn.COLUMNS
        for (i in keys.indices) {
            val col = i % ToolsTabFn.COLUMNS
            val row = i / ToolsTabFn.COLUMNS
            val k = keyRects[i]
            k.set(pad + col * cw, pad + row * cellH, pad + (col + 1) * cw, pad + (row + 1) * cellH)
            // the touch cell is the layout cell, stretched across the glow margin on the outer sides
            cells[i].set(
                if (col == 0) 0f else k.left, if (row == 0) 0f else k.top,
                if (col == ToolsTabFn.COLUMNS - 1) w.toFloat() else k.right, if (row == rows - 1) h.toFloat() else k.bottom)
            k.inset(inset, inset)
            // smoked glass: lighter at the top, almost clear at the foot
            glassShaders[i] = LinearGradient(0f, k.top, 0f, k.bottom,
                intArrayOf(argb(.13f, 200, 214, 255), argb(.05f, 160, 176, 220), argb(.02f, 120, 136, 180)),
                floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)
            // a diagonal sheen across the upper half, like light on a glass face
            sheenShaders[i] = LinearGradient(k.left, k.top, k.right, k.top + k.height() * .9f,
                intArrayOf(argb(0f, 255, 255, 255), argb(.07f, 225, 235, 255), argb(0f, 255, 255, 255)),
                floatArrayOf(.18f, .38f, .58f), Shader.TileMode.CLAMP)
        }
        for (i in keys.indices) {
            val c = cells[i]
            a11yBounds[i].set(floor(c.left).toInt(), floor(c.top).toInt(), ceil(c.right).toInt(), ceil(c.bottom).toInt())
        }
        fitLegends()
    }

    /**
     * Legends follow the font scale but the keys are fixed, so at a large scale (up to 2x) a long legend would run past
     * its key and be clipped by its neighbours. Each legend keeps the size the font scale asks for when it fits, and is
     * otherwise drawn just small enough to fit inside the key with a little side room (width) and within the key's
     * height. Measured once per size change, so [onDraw] only sets the size.
     */
    private fun fitLegends() {
        val side = LEGEND_SIDE_DP * density
        measurePaint.textSize = legendBase
        val fm = measurePaint.fontMetrics
        val lineH = fm.descent - fm.ascent
        for (i in keys.indices) {
            val k = keyRects[i]
            val maxW = (k.width() - 2f * side).coerceAtLeast(1f)
            val maxH = (k.height() * LEGEND_MAX_HEIGHT).coerceAtLeast(1f)
            val w = measurePaint.measureText(keys[i].label)
            var f = 1f
            if (w > maxW) f = minOf(f, maxW / w)
            if (lineH > maxH) f = minOf(f, maxH / lineH)
            legendSize[i] = legendBase * f
            baselineDy[i] = -(fm.ascent + fm.descent) / 2f * f
        }
    }

    /**
     * One TalkBack node per key. The grid sits in a ScrollView, so a key scrolled out of the panel reports itself not
     * visible to the user (TalkBack then skips it and scrolls the panel instead of focusing a key nobody can see).
     */
    private fun a11yControls(): List<DrawnControlsA11y.Control> {
        val any = width > 0 && getLocalVisibleRect(visible)
        return keys.indices.map { i ->
            val b = a11yBounds[i]
            DrawnControlsA11y.Control(keys[i].label + " key", Rect(b), visibleToUser = any && Rect.intersects(visible, b))
        }
    }

    /** The enclosing scroller moved: if that changed which keys are on screen, tell TalkBack the virtual tree changed. */
    internal fun onScrolled() {
        if (width == 0) return
        val any = getLocalVisibleRect(visible)
        var changed = false
        for (i in keys.indices) {
            val shown = any && Rect.intersects(visible, a11yBounds[i])
            if (shown != shownLast[i]) { shownLast[i] = shown; changed = true }
        }
        if (!changed) return
        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am?.isEnabled != true) return
        val p = parent ?: return
        val e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        e.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        e.setSource(this)
        e.packageName = context.packageName
        p.requestSendAccessibilityEvent(this, e)
    }

    override fun onDraw(canvas: Canvas) {
        val ac = accent()
        for (i in keys.indices) {
            val r = keyRects[i]
            val down = i == pressed
            // glass body
            glass.color = BASE_GLASS
            glass.shader = null
            canvas.drawRoundRect(r, radius, radius, glass)
            glass.shader = glassShaders[i]
            canvas.drawRoundRect(r, radius, radius, glass)
            glass.shader = sheenShaders[i]
            canvas.drawRoundRect(r, radius, radius, glass)
            glass.shader = null
            // a faint accent wash on the Recent keys; a bright one, and a soft halo, under a pressed key
            if (down) {
                halo.color = withAlpha(ac, .34f)
                canvas.drawRoundRect(r, radius, radius, halo)
                wash.color = withAlpha(ac, .22f)
                canvas.drawRoundRect(r, radius, radius, wash)
            } else if (recent) {
                wash.color = withAlpha(ac, .07f)
                canvas.drawRoundRect(r, radius, radius, wash)
            }
            // luminous hairline edge: a soft bloom under a crisp line
            edgeGlow.color = withAlpha(ac, if (down) .60f else if (recent) .30f else .20f)
            canvas.drawRoundRect(r, radius, radius, edgeGlow)
            edge.color = withAlpha(mix(ac, Color.WHITE, if (down) .55f else .30f), if (down) .95f else if (recent) .70f else .52f)
            canvas.drawRoundRect(r, radius, radius, edge)
            // glowing legend: blurred accent pass, then the crisp core
            val label = keys[i].label
            val cx = r.centerX()
            val by = r.centerY() + baselineDy[i]
            val g = if (down) legendGlowDown else legendGlow
            g.textSize = legendSize[i]
            legend.textSize = legendSize[i]
            g.color = withAlpha(ac, if (down) 1f else .85f)
            canvas.drawText(label, cx, by, g)
            legend.color = if (down) Color.WHITE else mix(ac, Color.WHITE, .72f)
            canvas.drawText(label, cx, by, legend)
        }
    }

    private fun hit(x: Float, y: Float): Int {
        for (i in cells.indices) if (cells[i].contains(x, y)) return i
        return -1
    }

    @SuppressLint("ClickableViewAccessibility") // keys are clickable through the virtual nodes' ACTION_CLICK
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { setPressedKey(hit(event.x, event.y)); return pressed >= 0 }
            MotionEvent.ACTION_MOVE -> if (pressed >= 0 && !cells[pressed].contains(event.x, event.y)) setPressedKey(-1)
            MotionEvent.ACTION_UP -> {
                val i = pressed
                setPressedKey(-1)
                if (i >= 0 && cells[i].contains(event.x, event.y)) { performClick(); onKey(keys[i]) }
            }
            MotionEvent.ACTION_CANCEL -> setPressedKey(-1)
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private fun setPressedKey(i: Int) {
        if (i == pressed) return
        pressed = i
        invalidate()
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (a11y.onHover(event)) return true
        return super.onHoverEvent(event)
    }

    // ── test seams ──
    internal fun keysForTest(): List<FnKeys.Key> = keys
    internal fun cellForTest(i: Int): RectF = RectF(cells[i])
    internal fun keyRectForTest(i: Int): RectF = RectF(keyRects[i])
    internal fun pressedForTest(): Int = pressed
    internal fun a11yForTest(): DrawnControlsA11y = a11y
    internal fun a11yVisibleForTest(): List<Boolean> = a11yControls().map { it.visibleToUser }
    /** The legend size drawn for key [i], px, and the width of its legend at that size. */
    internal fun legendSizeForTest(i: Int): Float = legendSize[i]
    internal fun legendBaseForTest(): Float = legendBase
    internal fun legendWidthForTest(i: Int): Float = Paint(measurePaint).apply { textSize = legendSize[i] }.measureText(keys[i].label)

    private companion object {
        const val BASE_GLASS = 0xFF0B0D13.toInt()
        /** Room kept clear on each side of a legend inside its key. */
        const val LEGEND_SIDE_DP = 4f
        /** The most of a key's height a legend line may take. */
        const val LEGEND_MAX_HEIGHT = .72f
        fun argb(a: Float, r: Int, g: Int, b: Int): Int = Color.argb((a * 255f + .5f).toInt(), r, g, b)
        fun withAlpha(c: Int, a: Float): Int = (c and 0x00FFFFFF) or ((a * 255f + .5f).toInt().coerceIn(0, 255) shl 24)
        fun mix(a: Int, b: Int, t: Float): Int {
            val u = 1f - t
            return Color.rgb(
                (Color.red(a) * u + Color.red(b) * t + .5f).toInt(),
                (Color.green(a) * u + Color.green(b) * t + .5f).toInt(),
                (Color.blue(a) * u + Color.blue(b) * t + .5f).toInt(),
            )
        }
    }
}
