package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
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
 *
 * SEARCH IS NOT IN THIS TAB ANY MORE (round-5/item1). It used to be: a
 * canvas-drawn mini a-z0-9 keyboard (`EmojiMiniKeysView`) plus a query
 * readout plus a results row, all inside this panel, because the IME's own
 * input-view window is not focusable and a real `EditText` here can never be
 * typed into — the same fix `keyboard.html`'s own `buildEmojiSearch()`
 * (~8787-8836) applies, and the same one `ToolsTabGif`/`ClipTabView` still
 * use. The owner rejected it outright: *"The actual keyboard does not engage
 * in the emoji search... I expect the keyboard to remain as if it were the
 * regular keyboard, with the query appearing in place of the suggestions and
 * the results appearing where the trackpad row normally is."*
 *
 * So the 🔍 toggle now HANDS THE SEARCH OVER: [ToolsHost.openKeyboardSearch]
 * closes this panel and puts the real board into query mode (see
 * [NativeKeyboardView.openSearch] for the whole design). Every mini key, the
 * in-panel readout and the in-panel results row are gone with it — this tab
 * is a category browser again, which is all it needs to be once the search
 * lives on the keyboard.
 *
 * WHEN THE HANDOFF IS REFUSED (no board is mounted to hand the search to —
 * see [ToolsHost.openKeyboardSearch]'s own doc), the toggle says so in
 * [searchNote] instead of silently doing nothing. That is an honest gap, not
 * a fallback: bringing the mini keyboard back would reintroduce exactly what
 * was rejected. Both the portrait and landscape boards can host the search
 * today; this note exists only for the case neither is up yet.
 *
 * GEOMETRY follows the user's edited reference screenshot (measured at its
 * 0.743 px/du), all in design units × [ToolsTabEnv.scale] so it comes out
 * the same at any screen density: ten category icons at a fixed pitch with
 * the active one glowing under an icon-wide bar flush with the panel's top
 * edge, the 🔍 pinned at the right, and a 9-column grid below.
 */
class EmojiTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : LinearLayout(context) {

    private companion object {
        const val CAT_STRIP_H = 140f
        /** Puts the first icon's centre at the reference's 99.5du. */
        const val CAT_PAD_START = 22.5f
        const val CAT_PITCH = 154f
        const val CAT_ICON_FONT = 61f
        const val CAT_ICON_CY = 70f
        /** The selected icon's bar: as wide as the icon glyph, flush with the top. */
        const val CAT_BAR_W = 69f
        const val CAT_BAR_H = 5.4f
        const val CAT_GLOW_RADIUS = 7f
        val CAT_GLOW_COLOR = Color.argb(150, 255, 255, 255)
        /** The last icon's chip stops just past its glyph and glow instead of
         *  a full pitch, so all ten icons fit beside the 🔍 without scrolling. */
        const val CAT_LAST_TRAIL = CAT_BAR_W / 2f + 8f
        const val CAT_FADE_LEN = 48f
        /** What [CAT_PAD_START], nine pitches and the trimmed last chip leave
         *  of the board's 1637du (109du), less slack for pixel rounding. */
        const val SEARCH_W = 106f
        /** The 🔍 glyph's centre, measured from the panel's right edge. */
        const val SEARCH_CX_FROM_RIGHT = 67f
        const val SEARCH_CY = 75f
        const val SEARCH_FONT = 67f
    }

    private val scale get() = env.scale

    private var activeCat = if (EmojiCatalog.recentEmoji(context).isNotEmpty()) 0 else 1

    private val catScroll: HorizontalScrollView
    private val catRow: LinearLayout
    private val searchToggleView: EmojiGlyphButton
    /** round-5/item1 — shown only when [ToolsHost.openKeyboardSearch] refuses
     *  the handoff (no board mounted), so a tapped 🔍 is never a no-op. */
    private val searchNote: TextView
    private val grid: EmojiGridView
    private val gridScroll: ScrollView
    private val emptyHint: TextView
    private val hasGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        contentDescription = "Emoji"
        setBackgroundColor(Color.BLACK)

        val stripH = (CAT_STRIP_H * scale).roundToInt()
        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding((CAT_PAD_START * scale).roundToInt(), 0, 0, 0)
        }
        catScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            // round-12/item8 — if the row ever overflows, icons fade out
            // before the fixed 🔍 rather than clipping hard against it.
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength((CAT_FADE_LEN * scale).roundToInt())
        }
        catRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        catScroll.addView(catRow, ViewGroup.LayoutParams.WRAP_CONTENT, stripH)
        topBar.addView(catScroll, LinearLayout.LayoutParams(0, stripH, 1f))
        searchToggleView = buildSearchToggle()
        topBar.addView(searchToggleView, LinearLayout.LayoutParams((SEARCH_W * scale).roundToInt(), stripH))
        addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, stripH))

        searchNote = TextView(context).apply {
            text = "Emoji search is unavailable right now."
            setTextColor(Color.parseColor("#B7B3CC"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ToolsType.BODY * scale)
            gravity = Gravity.CENTER
            visibility = GONE
            val padH = (24f * scale).roundToInt()
            val padV = (16f * scale).roundToInt()
            setPadding(padH, padV, padH, padV)
        }
        addView(searchNote, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val stack = FrameLayout(context)
        grid = EmojiGridView(context, scale) { emoji -> onEmojiTapped(emoji) }
        gridScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        gridScroll.addView(grid, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        stack.addView(gridScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        emptyHint = TextView(context).apply {
            text = "No emoji here yet"
            setTextColor(Color.parseColor("#7e7e88"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ToolsType.BODY * scale)
            gravity = Gravity.CENTER
            visibility = GONE
        }
        stack.addView(
            emptyHint,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        addView(stack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        buildCategoryChips()
        rebuildGrid()
    }

    /** Tells the grid how much room it scrolls in (the tab less its category strip) BEFORE the pass
     *  that measures its rows, so a short board's rows are sized in the same pass — see
     *  [EmojiGridView.viewportHeightPx]. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            val stripH = (CAT_STRIP_H * scale).roundToInt()
            grid.viewportHeightPx = (MeasureSpec.getSize(heightMeasureSpec) - stripH).coerceAtLeast(0)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun onEmojiTapped(emoji: String) {
        host.commitText(emoji)
        host.vibrate("key")
        EmojiCatalog.recordRecent(context, emoji, host.capabilities.privateMode)
        // A commit from the Recent tray itself just reordered it — repaint so
        // the tapped glyph visibly jumps back to the front, mirroring the
        // JS's own paintEmojiMode() re-run after every commit while on Recent.
        if (activeCat == 0) rebuildGrid()
    }

    /**
     * round-5/item1 — the 🔍 hands the search to the REAL keyboard (see this
     * class's own doc). Nothing about the search happens in this panel any
     * more: [ToolsHost.openKeyboardSearch] closes it and puts the board into
     * query mode, so the very next tap the user makes is on a full-size key
     * they already know.
     */
    private fun buildSearchToggle() = EmojiGlyphButton(
        context,
        glyph = "🔍",
        textSizePx = SEARCH_FONT * scale,
        iconCx = (SEARCH_W - SEARCH_CX_FROM_RIGHT) * scale,
        iconCy = SEARCH_CY * scale,
    ).apply {
        contentDescription = "search emoji"
        setOnClickListener {
            host.vibrate("key")
            val handed = host.openKeyboardSearch(KeyboardSearchKind.EMOJI, ToolsTabEmoji.ID, SearchModeMath.placeholder(KeyboardSearchKind.EMOJI))
            searchNote.visibility = if (handed) GONE else VISIBLE
        }
    }

    /** One full-pitch chip per category (the last trimmed, see
     *  [CAT_LAST_TRAIL]); the active one draws the bar and glow itself. */
    private fun buildCategoryChips() {
        catRow.removeAllViews()
        val last = EmojiCatalog.CATEGORY_COUNT - 1
        for (i in 0..last) {
            val chip = EmojiGlyphButton(
                context,
                glyph = EmojiCatalog.CATEGORY_ICONS[i],
                textSizePx = CAT_ICON_FONT * scale,
                iconCx = CAT_PITCH / 2f * scale,
                iconCy = CAT_ICON_CY * scale,
                barW = CAT_BAR_W * scale,
                barH = CAT_BAR_H * scale,
                glowRadius = CAT_GLOW_RADIUS * scale,
                glowColor = CAT_GLOW_COLOR,
            ).apply {
                setOnClickListener {
                    if (activeCat == i) return@setOnClickListener
                    activeCat = i
                    searchNote.visibility = GONE
                    host.vibrate("key")
                    syncCategoryChips()
                    rebuildGrid()
                }
            }
            // Rounded at each edge, not per width, so icons don't drift off the pitch.
            val left = (i * CAT_PITCH * scale).roundToInt()
            val right = ((i * CAT_PITCH + if (i == last) CAT_PITCH / 2f + CAT_LAST_TRAIL else CAT_PITCH) * scale).roundToInt()
            catRow.addView(chip, LinearLayout.LayoutParams(right - left, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        syncCategoryChips()
    }

    private fun syncCategoryChips() {
        for (i in 0 until catRow.childCount) {
            val chip = catRow.getChildAt(i) as EmojiGlyphButton
            chip.on = i == activeCat
            chip.contentDescription = "emoji category: ${EmojiCatalog.CATEGORY_NAMES[i]}" + if (chip.on) ", selected" else ""
        }
    }

    private fun currentCategoryList(): List<String> =
        if (activeCat == 0) EmojiCatalog.recentEmoji(context) else EmojiCatalog.LITERAL_CATEGORIES[activeCat - 1]

    /** Repaint the grid for [activeCat]. Every list goes through
     *  [EmojiCatalog.filterSupported] first — see this class's own
     *  "TOFU/COVERAGE" doc. */
    private fun rebuildGrid() {
        val filtered = EmojiCatalog.filterSupported(hasGlyphPaint, currentCategoryList())
        grid.setEmoji(filtered)
        gridScroll.visibility = if (filtered.isEmpty()) GONE else VISIBLE
        emptyHint.visibility = if (filtered.isEmpty()) VISIBLE else GONE
    }

    // ── test-only seams ──────────────────────────────────────────────────
    // Drive the REAL code paths (the toggle's own click listener, a cell's
    // own click listener) rather than poking private state directly, so
    // these seams can't drift from what a real tap does.
    internal fun tapSearchToggleForTest() = searchToggleView.performClick()
    internal fun tapCategoryForTest(index: Int) = catRow.getChildAt(index).performClick()
    /** round-5/item1 — visible only when [ToolsHost.openKeyboardSearch]
     *  refused the handoff. */
    internal fun searchNoteVisibleForTest(): Boolean = searchNote.visibility == VISIBLE
    internal fun visibleEmojiCountForTest(): Int = grid.childCount
    internal fun tapGridEmojiForTest(index: Int) = grid.getChildAt(index).performClick()
    internal fun gridVisibleForTest(): Boolean = gridScroll.visibility == VISIBLE
    /** A laid-out cell's own measured (real-px) width, for asserting it
     *  never drops under [EmojiGridView]'s `MIN_CELL_DP` floor. Requires a
     *  prior layout pass so the grid actually has a child to measure. */
    internal fun gridCellSizeForTest(): Int = grid.getChildAt(0)?.measuredWidth ?: 0
    internal fun gridColumnsForTest(): Int = grid.columns
    internal fun gridCellHeightForTest(): Int = grid.getChildAt(0)?.measuredHeight ?: 0
    /** The height the grid scrolls in, px. */
    internal fun gridViewportHeightForTest(): Int = grid.viewportHeightPx
    /** The selected icon's bar in this view's coordinates (after layout). */
    internal fun selectedBarForTest(): RectF? {
        val chip = catRow.getChildAt(activeCat) as EmojiGlyphButton
        val bar = chip.barRect() ?: return null
        bar.offset(leftInThis(chip).toFloat(), topInThis(chip).toFloat())
        return bar
    }
    /** The selected icon's glyph centre x in this view's coordinates. */
    internal fun selectedIconCenterXForTest(): Float = leftInThis(catRow.getChildAt(activeCat)) + CAT_PITCH / 2f * scale
    /** Whether the category row is wider than the space left of the 🔍. */
    internal fun categoryRowOverflowsForTest(): Boolean = catRow.width > catScroll.width
    internal fun lastCategoryRightForTest(): Int = catRow.getChildAt(catRow.childCount - 1).let { leftInThis(it) + it.width }
    internal fun searchToggleLeftForTest(): Int = leftInThis(searchToggleView)

    private fun leftInThis(v: View): Int {
        var x = 0
        var cur = v
        while (cur !== this) {
            val p = cur.parent as View
            x += cur.left - p.scrollX
            cur = p
        }
        return x
    }

    private fun topInThis(v: View): Int {
        var y = 0
        var cur = v
        while (cur !== this) {
            val p = cur.parent as View
            y += cur.top - p.scrollY
            cur = p
        }
        return y
    }
}

/**
 * One emoji drawn centred on ([iconCx], [iconCy]) inside a tappable box, for
 * the category strip and the 🔍. When [on], it glows and draws a [barW]-wide
 * bar flush with its own top edge (which is the panel's top edge).
 */
private class EmojiGlyphButton(
    context: Context,
    private val glyph: String,
    textSizePx: Float,
    private val iconCx: Float,
    private val iconCy: Float,
    private val barW: Float = 0f,
    private val barH: Float = 0f,
    private val glowRadius: Float = 0f,
    private val glowColor: Int = 0,
) : View(context) {

    var on = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = textSizePx
        // Only a glyph the font draws monochrome (⚽ in some fonts) takes
        // this colour; on the default black it would vanish.
        color = Color.WHITE
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    init {
        isClickable = true
        isFocusable = true
    }

    fun barRect(): RectF? =
        if (on && barW > 0f) RectF(iconCx - barW / 2f, 0f, iconCx + barW / 2f, barH) else null

    override fun onDraw(canvas: Canvas) {
        barRect()?.let { canvas.drawRect(it, barPaint) }
        if (on && glowRadius > 0f) glyphPaint.setShadowLayer(glowRadius, 0f, 0f, glowColor) else glyphPaint.clearShadowLayer()
        val fm = glyphPaint.fontMetrics
        canvas.drawText(glyph, iconCx, iconCy - (fm.ascent + fm.descent) / 2f, glyphPaint)
    }
}

/**
 * A vertically-scrolling wrap grid of emoji cells. Cells are plain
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
        /** Between 1601du / 10 and 1601du / 9 (the board less [PAD_H]; 178du
         *  is the reference's column pitch), so a full-width panel floors to
         *  9 columns at any density. Earlier rounds sized it 110 -> 128 ->
         *  160du, but the dp floor (see [MIN_CELL_DP]) overrode it on real
         *  phones. */
        private const val TARGET_CELL = 170f
        private const val PAD_H = 18f
        /** Lands the first row's centre on the reference's 253du. */
        private const val PAD_TOP = 31.5f
        private const val PAD_BOTTOM = 16f
        /** The reference's row pitch; cells abut, no gap. */
        private const val ROW_H = 163f
        /** Glyphs ~112du wide, like the reference's (~63% of the pitch).
         *  History: 96du in round 16, when it was first decoupled from the
         *  cell size. */
        private const val CELL_FONT = 101f
        /** Only the pre-first-measure placeholder for [columns]. */
        private const val MIN_COLS = 4
        /**
         * Hard floor on cell size in real device pixels, independent of
         * `scale`, so a shrunk/floating/split-screen board drops columns
         * instead of cramming in tiny cells (round-10/item2). It only drops
         * columns when the cells would actually come out under it.
         * History: 48 -> 56 -> 70dp; at 70dp it dominated the design-unit
         * size on ordinary phones (5 columns at xxhdpi instead of 9). 38dp
         * keeps 9 columns on a 360dp-wide phone (~39dp cells).
         */
        private const val MIN_CELL_DP = 38f
        /** The shortest a row gets when the board is too short for two whole rows at the reference
         *  pitch — see [viewportHeightPx]. */
        private const val MIN_SHORT_ROW_DP = 34f
    }

    private val density = context.resources.displayMetrics.density
    var columns = MIN_COLS
        private set
    private var padLeft = 0

    /**
     * The height the grid scrolls in, px (0 until the tab is laid out). A board too short for two
     * whole rows at the reference pitch ([ROW_H]) — the landscape board shows 1.7 of them under the
     * category strip, the second cut in half — gets rows just short enough that two fit whole,
     * down to [MIN_SHORT_ROW_DP]: a row cut through its glyphs reads as a drawing fault, where
     * two whole rows read as a grid that scrolls. A taller board is untouched.
     */
    var viewportHeightPx = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    fun setEmoji(list: List<String>) {
        removeAllViews()
        for (e in list) {
            val cell = TextView(context).apply {
                text = e
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CELL_FONT * scale)
                gravity = Gravity.CENTER
                includeFontPadding = false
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
        val padH = (PAD_H * scale).roundToInt()
        val avail = (w - 2 * padH).coerceAtLeast(1)
        val minCellPx = MIN_CELL_DP * density
        val designCols = (avail / (TARGET_CELL * scale)).toInt()
        val floorCols = (avail / minCellPx).toInt()
        columns = minOf(designCols, floorCols).coerceAtLeast(1)
        val cellW = avail / columns
        padLeft = padH + (avail - cellW * columns) / 2
        val naturalH = maxOf((ROW_H * scale).roundToInt(), minCellPx.roundToInt())
        val padTop = (PAD_TOP * scale).roundToInt()
        val padBottom = (PAD_BOTTOM * scale).roundToInt()
        val fitTwo = (viewportHeightPx - padTop - padBottom) / 2
        val cellH = if (viewportHeightPx > 0 && fitTwo < naturalH) maxOf(fitTwo, (MIN_SHORT_ROW_DP * density).roundToInt()) else naturalH
        val wSpec = MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY)
        val hSpec = MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(wSpec, hSpec)
        val rows = (childCount + columns - 1) / columns
        val h = padTop + rows * cellH + padBottom
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (childCount == 0) return
        val cellW = getChildAt(0).measuredWidth
        val cellH = getChildAt(0).measuredHeight
        val top = (PAD_TOP * scale).roundToInt()
        for (i in 0 until childCount) {
            val x = padLeft + (i % columns) * cellW
            val y = top + (i / columns) * cellH
            getChildAt(i).layout(x, y, x + cellW, y + cellH)
        }
    }
}
