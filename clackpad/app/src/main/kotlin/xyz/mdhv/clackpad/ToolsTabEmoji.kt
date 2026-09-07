package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

object ToolsTabEmoji {
    const val ID = "emoji"

    /** Register this tab's [ToolsTabFactory] with [NativeToolsPanel]. Called
     *  from [ToolsTabs.registerAll]. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> EmojiTabView(context, host, env) }
    }
}

/**
 * item4-c — THE EMOJI TOOLS-PANEL TAB. Data comes from [EmojiCatalog] (a
 * verbatim port of keyboard.html's `EMOJI_CATS`/`EMOJI_KW_RAW`/`emojiSearch`/
 * `RECENT_EMOJI` — see that object's own class doc). This VIEW's shape is a
 * DELIBERATE DIVERGENCE from keyboard.html, spelled out there in full: the
 * JS has no tools-panel emoji tab to mirror at all (`NAV_TABS` never lists
 * one) — emoji there is a whole keyboard MODE that swaps the key grid itself
 * into a category picker (`paintEmojiMode`). Porting that 1:1 would mean a
 * second `NativeKeyboardView` layer, not a `ToolsTabXxx` file; this task's
 * own file list (`ToolsTabEmoji.kt` registered through the same
 * `ToolsTabs`/`NativeToolsPanel` machinery every other tab uses) calls for
 * the tab shape instead, so that is what ships here — the tab UI borrows
 * [ToolsTabStickers]' layout language (category strip + toggleable search +
 * scrolling grid) since there is no `.cpclip-*` CSS for an emoji tab to
 * pixel-match against.
 *
 * TOFU/COVERAGE: every list handed to [EmojiGridView] is passed through
 * [EmojiCatalog.filterSupported] first (item4-c's own "Emoji 12-14 on API
 * 28-31" concern) — an emoji this device's system font can't shape at all is
 * silently dropped rather than shown as a tofu box.
 *
 * SKIN TONES: not implemented — keyboard.html's own `EMOJI_CATS` carries no
 * Fitzpatrick-modifier variants (there is nothing in that file to port), so
 * every glyph here is shown as its single base form, matching the JS.
 *
 * RECENT: category 0 is the live [EmojiCatalog.recentEmoji] tray — tapping
 * ANY emoji (from any category, or a search result) unshifts it to the
 * front via [EmojiCatalog.recordRecent], gated on
 * [ToolsCapabilities.privateMode] exactly like the JS's own
 * `recordRecentEmoji`. A fresh open starts on Recent once it actually has
 * something in it, else Smileys — mirrors `emojiCat=RECENT_EMOJI.length?0:1`
 * (keyboard.html ~3640).
 */
class EmojiTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : LinearLayout(context) {

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor

    private var searchOpen = false
    private var query = ""
    private var activeCat = if (EmojiCatalog.recentEmoji(context).isNotEmpty()) 0 else 1

    private val catRow: LinearLayout
    // emoji-search-edittext-unusable — a real EditText inside the IME's own
    // non-focusable input-view window gets a caret at best and no key events
    // ever (the input-view window is not focusable, and Clackpad IS the
    // keyboard, so there is no OTHER keyboard to summon over this panel). A
    // plain, non-editable TextView plus [EmojiMiniKeysView] (a canvas-drawn
    // mini key strip, the SAME fix ToolsTabGif.kt/ClipTabView already use for
    // their own in-panel search) replace it.
    private val searchContainer: LinearLayout
    private lateinit var searchDisplay: TextView
    private lateinit var searchKeysView: EmojiMiniKeysView
    private lateinit var searchToggleView: View
    private val grid: EmojiGridView
    private val emptyHint: TextView
    private val hasGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        contentDescription = "Emoji"
        setBackgroundColor(Color.BLACK)

        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = (14f * scale).roundToInt()
            setPadding(pad, pad, pad, 0)
        }
        val catScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        catRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        catScroll.addView(catRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        topBar.addView(catScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchToggleView = buildSearchToggle()
        topBar.addView(
            searchToggleView,
            LinearLayout.LayoutParams((84f * scale).roundToInt(), (84f * scale).roundToInt()),
        )
        addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        searchContainer = buildSearchArea()
        addView(searchContainer)

        val stack = FrameLayout(context)
        grid = EmojiGridView(context, scale) { emoji -> onEmojiTapped(emoji) }
        val gridScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        gridScroll.addView(grid, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        stack.addView(gridScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        emptyHint = TextView(context).apply {
            text = "No matching emoji"
            setTextColor(Color.parseColor("#7e7e88"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * scale)
            gravity = Gravity.CENTER
            visibility = GONE
        }
        stack.addView(
            emptyHint,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        addView(stack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        rebuildCategoryChips()
        rebuildGrid()
    }

    private fun onEmojiTapped(emoji: String) {
        host.commitText(emoji)
        host.vibrate("key")
        EmojiCatalog.recordRecent(context, emoji, host.capabilities.privateMode)
        // A commit from the Recent tray itself just reordered it — repaint so
        // the tapped glyph visibly jumps back to the front, mirroring the
        // JS's own paintEmojiMode() re-run after every commit while on Recent.
        if (activeCat == 0 && query.isBlank()) rebuildGrid()
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    private fun buildSearchToggle(): View = TextView(context).apply {
        text = "🔍"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f * scale)
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#B7B3CC"))
        isClickable = true
        contentDescription = "search emoji"
        setOnClickListener {
            searchOpen = !searchOpen
            searchContainer.visibility = if (searchOpen) VISIBLE else GONE
            if (!searchOpen) {
                query = ""
                updateSearchDisplay()
                rebuildGrid()
            }
        }
    }

    /**
     * emoji-search-edittext-unusable — replaces the old real `EditText`
     * (unreachable: the IME's own input-view window is not focusable, so it
     * got a caret at best and no key events ever, and Clackpad IS the
     * keyboard so there was no OTHER keyboard to type into it with) with
     * [searchDisplay] (a plain, non-editable readout of [query]) plus
     * [EmojiMiniKeysView], a canvas-drawn mini key strip — the same fix
     * `ToolsTabGif.kt`'s `searchKeys`/`SEARCHKB_ROW_H` and ClipTabView's own
     * twin already use for their in-panel search, and what keyboard.html's
     * own `buildEmojiSearch()` (~8787-8836) does too.
     */
    private fun buildSearchArea(): LinearLayout {
        val m = (20f * scale).roundToInt()
        searchDisplay = TextView(context).apply {
            setHintTextColor(Color.parseColor("#6d6885"))
            setTextColor(Color.parseColor("#e6e6ee"))
            setSingleLine(true)
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * scale)
            val padH = (24f * scale).roundToInt()
            val padV = (18f * scale).roundToInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = 18f * scale
                setColor(Color.parseColor("#15151c"))
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(m, m, m, 0)
            }
        }
        updateSearchDisplay()
        searchKeysView = EmojiMiniKeysView(context, scale) { ch ->
            query = if (ch == '\b') query.dropLast(1) else query + ch
            updateSearchDisplay()
            rebuildGrid()
        }
        return LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            addView(searchDisplay)
            addView(
                searchKeysView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(m, m, m, m)
                },
            )
        }
    }

    private fun updateSearchDisplay() {
        searchDisplay.text = query.ifEmpty { "Search emoji" }
        searchDisplay.setTextColor(Color.parseColor(if (query.isEmpty()) "#6d6885" else "#e6e6ee"))
    }

    private fun rebuildCategoryChips() {
        catRow.removeAllViews()
        for (i in 0 until EmojiCatalog.CATEGORY_COUNT) {
            val on = i == activeCat
            val chip = TextView(context).apply {
                text = EmojiCatalog.CATEGORY_ICONS[i]
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f * scale)
                gravity = Gravity.CENTER
                val name = EmojiCatalog.CATEGORY_NAMES[i]
                contentDescription = "emoji category: $name" + if (on) ", selected" else ""
                val padH = (18f * scale).roundToInt()
                val padV = (12f * scale).roundToInt()
                setPadding(padH, padV, padH, padV)
                isClickable = true
                background = if (on) {
                    GradientDrawable().apply { cornerRadius = 16f * scale; setColor(withAlpha(glow, 0x33)) }
                } else null
                setOnClickListener {
                    if (activeCat == i && query.isBlank()) return@setOnClickListener
                    activeCat = i
                    query = ""
                    searchOpen = false
                    searchContainer.visibility = GONE
                    updateSearchDisplay()
                    host.vibrate("key")
                    rebuildCategoryChips()
                    rebuildGrid()
                }
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = (6f * scale).roundToInt()
            catRow.addView(chip, lp)
        }
    }

    private fun currentCategoryList(): List<String> =
        if (activeCat == 0) EmojiCatalog.recentEmoji(context) else EmojiCatalog.LITERAL_CATEGORIES[activeCat - 1]

    private fun rebuildGrid() {
        val raw = if (query.isNotBlank()) EmojiCatalog.search(query) else currentCategoryList()
        val filtered = EmojiCatalog.filterSupported(hasGlyphPaint, raw)
        grid.setEmoji(filtered)
        emptyHint.visibility = if (filtered.isEmpty()) VISIBLE else GONE
    }

    // ── emoji-search-edittext-unusable — test-only seams ─────────────────
    // Drive the REAL code paths (the toggle's own click listener, the mini
    // keyboard's own onKey callback) rather than poking private state
    // directly, so these seams can't drift from what a real tap does.
    internal fun searchOpenForTest(): Boolean = searchOpen
    internal fun queryForTest(): String = query
    internal fun searchDisplayTextForTest(): CharSequence = searchDisplay.text
    internal fun tapSearchToggleForTest() = searchToggleView.performClick()
    internal fun tapSearchKeyForTest(ch: Char) = searchKeysView.tapKeyForTest(ch)
    internal fun visibleEmojiCountForTest(): Int = grid.childCount
}

/**
 * A vertically-scrolling wrap grid of emoji cells — column count is derived
 * from the available width at a roughly-fixed target cell size (no CSS to
 * mirror here; see [EmojiTabView]'s own doc for why). Cells are plain
 * [TextView]s (Android's stock click/press handling inside a [ScrollView]
 * "just works" the same way it does for any button — no custom touch code
 * needed, unlike [SymbolsTabView]'s single continuous fling surface).
 */
private class EmojiGridView(
    context: Context,
    private val scale: Float,
    private val onTap: (String) -> Unit,
) : ViewGroup(context) {

    companion object {
        private const val TARGET_CELL = 110f
        private const val GAP = 6f
        private const val PAD_V = 16f
        private const val MIN_COLS = 4
        private const val CELL_FONT = 46f
    }

    private var cols = MIN_COLS

    fun setEmoji(list: List<String>) {
        removeAllViews()
        for (e in list) {
            val cell = TextView(context).apply {
                text = e
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CELL_FONT * scale)
                gravity = Gravity.CENTER
                isClickable = true
                contentDescription = e
                setOnClickListener { onTap(e) }
            }
            addView(cell)
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val target = (TARGET_CELL * scale).roundToInt().coerceAtLeast(1)
        cols = (w / target).coerceAtLeast(MIN_COLS)
        val gapI = (GAP * scale).roundToInt()
        val cellSize = ((w - (cols - 1) * gapI) / cols).coerceAtLeast(1)
        val childSpec = MeasureSpec.makeMeasureSpec(cellSize, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(childSpec, childSpec)
        val rows = if (childCount == 0) 0 else (childCount + cols - 1) / cols
        val padI = (PAD_V * scale).roundToInt()
        val h = if (rows == 0) padI * 2 else rows * cellSize + (rows - 1) * gapI + padI * 2
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (childCount == 0) return
        val cellSize = getChildAt(0).measuredWidth
        val gapI = (GAP * scale).roundToInt()
        val padI = (PAD_V * scale).roundToInt()
        for (i in 0 until childCount) {
            val col = i % cols
            val row = i / cols
            val x = col * (cellSize + gapI)
            val y = padI + row * (cellSize + gapI)
            getChildAt(i).layout(x, y, x + cellSize, y + cellSize)
        }
    }
}

/**
 * emoji-search-edittext-unusable — a canvas-drawn mini QWERTY-ish search
 * keyboard (a-z0-9 + space + backspace), the same shape as
 * `ToolsTabGif.kt`'s own `searchKeys`/`SEARCHKB_ROW_H` (see that file's
 * header) and ClipTabView's twin, and what keyboard.html's own
 * `buildEmojiSearch()` (~8787-8836) does for the exact same reason: the
 * IME's own input-view window is not focusable, so a real `EditText` here
 * has nothing to type into it with. [onKey] receives the literal character,
 * `' '` for space, or `'\b'` for backspace.
 */
private class EmojiMiniKeysView(
    context: Context,
    private val scale: Float,
    private val onKey: (Char) -> Unit,
) : View(context) {

    private companion object {
        const val ROW_H = 72f
        const val GAP = 8f
        const val COLS = 9
        const val KEY_RADIUS = 10f
        const val KEY_FONT = 24f
        const val WIDE_FONT = 20f
        val KEYS = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray()
    }

    private data class KeyRect(val ch: Char, val wide: Boolean, val rect: RectF)

    private var keys: List<KeyRect> = emptyList()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    init {
        isClickable = true
        contentDescription = "emoji search keyboard"
    }

    private fun toDu(px: Float): Float = px / scale

    private fun layoutKeysDu(duW: Float) {
        val colW = (duW - (COLS - 1) * GAP) / COLS
        val list = ArrayList<KeyRect>(KEYS.size + 2)
        var col = 0
        var row = 0
        for (ch in KEYS) {
            val x = col * (colW + GAP)
            val y = row * (ROW_H + GAP)
            list += KeyRect(ch, false, RectF(x, y, x + colW, y + ROW_H))
            col++
            if (col >= COLS) { col = 0; row++ }
        }
        val wideW = colW * 4 + GAP * 3
        val wy = row * (ROW_H + GAP)
        list += KeyRect(' ', true, RectF(0f, wy, wideW, wy + ROW_H))
        list += KeyRect('\b', true, RectF(duW - wideW, wy, duW, wy + ROW_H))
        keys = list
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wPx = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        layoutKeysDu(toDu(wPx.toFloat()))
        // 4 rows of letters/digits (36 keys / 9 cols) + 1 wide row (space/backspace).
        val heightDu = 5 * ROW_H + 4 * GAP
        setMeasuredDimension(wPx, (heightDu * scale).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(scale, scale)
        for (k in keys) {
            fillPaint.color = Color.parseColor("#1C1C24")
            canvas.drawRoundRect(k.rect, KEY_RADIUS, KEY_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1f
            strokePaint.color = Color.argb(18, 255, 255, 255)
            canvas.drawRoundRect(k.rect, KEY_RADIUS, KEY_RADIUS, strokePaint)
            val label = when (k.ch) { ' ' -> "space"; '\b' -> "⌫"; else -> k.ch.toString() }
            textPaint.color = if (k.wide) Color.parseColor("#B7B3CC") else Color.parseColor("#E6E6EE")
            textPaint.textSize = if (k.wide) WIDE_FONT else KEY_FONT
            val fm = textPaint.fontMetrics
            canvas.drawText(label, k.rect.centerX(), k.rect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            val duX = toDu(event.x)
            val duY = toDu(event.y)
            for (k in keys) {
                if (k.rect.contains(duX, duY)) {
                    onKey(k.ch)
                    performClick()
                    return true
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** Test-only seam — invokes the REAL [onKey] callback, same as a real
     *  touch on [ch]'s own key rect would (see [EmojiTabView]'s own
     *  `tapSearchKeyForTest`, which is how a test outside this file reaches
     *  this without needing to name this private class). */
    internal fun tapKeyForTest(ch: Char) = onKey(ch)
}
