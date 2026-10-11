package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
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
 */
class EmojiTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : LinearLayout(context) {

    private companion object {
        // round-12/item6 — same bar-above convention
        // ToolsTabSymbols/ToolsTabTransform already use for their own
        // category strips (CAT_UNDERLINE_W/H there), reused here for the
        // active category ICON instead of a filled background box — see
        // rebuildCategoryChips's own doc.
        const val CAT_BAR_W = 38f
        const val CAT_BAR_H = 5f
        const val CAT_BAR_GAP = 10f
        // round-12/item8 — the category icons themselves read as too
        // small once the filled background box (which gave the active one
        // some visual weight) was removed; 32->42 (~30% bigger).
        // round-16 — a Current-vs-Updated comparison flagged the whole tab
        // (icons + grid) as still reading small; 42->52 (~24% bigger),
        // alongside EmojiGridView's own TARGET_CELL/CELL_FONT/MIN_CELL_DP
        // bump below, same proportion.
        const val CAT_ICON_FONT = 52f
        const val CAT_FADE_LEN = 48f
        const val CAT_GLOW_RADIUS = 10f
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor

    private var activeCat = if (EmojiCatalog.recentEmoji(context).isNotEmpty()) 0 else 1

    private val catRow: LinearLayout
    private lateinit var searchToggleView: View
    /** round-5/item1 — shown only when [ToolsHost.openKeyboardSearch] refuses
     *  the handoff (no board mounted), so a tapped 🔍 is never a no-op. */
    private lateinit var searchNote: TextView
    private val grid: EmojiGridView
    private lateinit var gridScroll: ScrollView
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
        val catScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            // round-12/item8 — when the category row overflows, the
            // scrolled-past icons used to clip abruptly right at the fixed
            // search button's own left edge. Android's own edge-fade
            // (automatically active only on the side(s) that still have
            // more content to scroll to) fades them out before that edge
            // instead, against this view's black background.
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength((CAT_FADE_LEN * scale).roundToInt())
        }
        catRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        catScroll.addView(catRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        topBar.addView(catScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchToggleView = buildSearchToggle()
        topBar.addView(
            searchToggleView,
            LinearLayout.LayoutParams((84f * scale).roundToInt(), (84f * scale).roundToInt()),
        )
        addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        searchNote = TextView(context).apply {
            text = "Emoji search is unavailable right now."
            setTextColor(Color.parseColor("#B7B3CC"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f * scale)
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
        if (activeCat == 0) rebuildGrid()
    }

    /**
     * round-5/item1 — the 🔍 hands the search to the REAL keyboard (see this
     * class's own doc). Nothing about the search happens in this panel any
     * more: [ToolsHost.openKeyboardSearch] closes it and puts the board into
     * query mode, so the very next tap the user makes is on a full-size key
     * they already know.
     */
    private fun buildSearchToggle(): View = TextView(context).apply {
        text = "🔍"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f * scale)
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#B7B3CC"))
        isClickable = true
        contentDescription = "search emoji"
        setOnClickListener {
            host.vibrate("key")
            val handed = host.openKeyboardSearch(KeyboardSearchKind.EMOJI, ToolsTabEmoji.ID, SearchModeMath.placeholder(KeyboardSearchKind.EMOJI))
            searchNote.visibility = if (handed) GONE else VISIBLE
        }
    }

    /** round-12/item6 — the filled rounded-rect background used to mark
     *  the active category icon; a Figma mock asked for the same "glowing
     *  + a thin bar above" treatment this round already gave the
     *  Clipboard rail and Stickers' own chip row (see that tab's
     *  `buildChipView` for the identical compound-drawable technique) —
     *  no background box at all any more. [Paint.setShadowLayer]'s blur
     *  still composites behind a colour-emoji glyph (it shadows whatever
     *  the Canvas draw call paints, not a per-glyph colour override), so
     *  this reads as a soft halo behind the active icon rather than a
     *  no-op. */
    private fun rebuildCategoryChips() {
        catRow.removeAllViews()
        for (i in 0 until EmojiCatalog.CATEGORY_COUNT) {
            val on = i == activeCat
            val chip = TextView(context).apply {
                text = EmojiCatalog.CATEGORY_ICONS[i]
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CAT_ICON_FONT * scale)
                gravity = Gravity.CENTER
                val name = EmojiCatalog.CATEGORY_NAMES[i]
                contentDescription = "emoji category: $name" + if (on) ", selected" else ""
                val padH = (18f * scale).roundToInt()
                val padV = (12f * scale).roundToInt()
                // round-12/item8 — the bar sits flush against the chip's own
                // top edge (no top inset above it) per a Figma mock; only
                // the bottom/side padding stays, so the touch target keeps
                // its usual breathing room everywhere else.
                setPadding(padH, 0, padH, padV)
                isClickable = true
                background = null
                if (on) {
                    setShadowLayer(CAT_GLOW_RADIUS * scale, 0f, 0f, glow)
                    val bar = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        setSize((CAT_BAR_W * scale).roundToInt(), (CAT_BAR_H * scale).roundToInt())
                    }
                    compoundDrawablePadding = (CAT_BAR_GAP * scale).roundToInt()
                    setCompoundDrawablesWithIntrinsicBounds(null, bar, null, null)
                } else {
                    setShadowLayer(0f, 0f, 0f, 0)
                    setCompoundDrawablesWithIntrinsicBounds(null, null, null, null)
                }
                setOnClickListener {
                    if (activeCat == i) return@setOnClickListener
                    activeCat = i
                    searchNote.visibility = GONE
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
    /** round-10/item2 — a laid-out cell's own measured (real-px) side
     *  length, for asserting it never drops under [EmojiGridView]'s
     *  `MIN_CELL_DP` floor. Requires a prior [tapCategoryForTest]/layout
     *  pass so the grid actually has a child to measure. */
    internal fun gridCellSizeForTest(): Int = grid.getChildAt(0)?.measuredWidth ?: 0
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
        /** round-12/item1 — on-device feedback was that emoji cells read as
         *  too small; raised from the round-10/item2 baseline of 110 (and
         *  [MIN_CELL_DP]/[CELL_FONT] bumped by the same ~16-17% alongside
         *  it, so the glyph still fills roughly the same proportion of its
         *  enlarged cell). No CSS to stay in parity with here (see this
         *  class's own doc), so nothing else depends on this exact number.
         *  round-16 — still read as too small in a Current-vs-Updated
         *  comparison; 128->160 (25% bigger). Pixel-measured against the
         *  reference images (glyph-blob width vs column pitch, both in real
         *  pixels — see the PR history for the measurement script): because
         *  [onMeasure] picks a whole NUMBER of columns via `floor`, a modest
         *  rise here only trims the column count by one (10 cols -> 9 at a
         *  typical phone width) and barely moves the realized per-cell PITCH
         *  (+~8% measured) — nothing like the ~2x bigger glyphs the
         *  reference actually shows. [CELL_FONT] is NOT tied to this value
         *  proportionally any more (see its own doc) — it is what actually
         *  closes that gap, by filling far more of this still-similar-size
         *  cell rather than both growing together. */
        private const val TARGET_CELL = 160f
        private const val GAP = 6f
        private const val PAD_V = 16f
        /** Only the pre-first-measure placeholder for [cols] now — see
         *  round-10/item2's doc on [onMeasure] for why this is no longer a
         *  column-count floor. */
        private const val MIN_COLS = 4
        /**
         * round-16 correction — earlier this round this was raised 54->68,
         * "the same proportion" as [TARGET_CELL]'s own 128->160 bump (kept
         * the glyph filling the same ~42% share of its cell, just a bigger
         * cell). A pixel measurement against the Current/Updated reference
         * images (glyph-blob width ÷ column pitch, both real pixels) showed
         * that assumption was wrong: the reference's own cell PITCH barely
         * moved (+~8%, see [TARGET_CELL]'s doc) while its glyph fill ratio
         * roughly DOUBLED, from ~0.28 to ~0.59 of the cell's own pitch. This
         * renderer's glyph width scales close to linearly with [CELL_FONT]
         * (measured 75px wide at 68, a 182px pitch), so matching that same
         * ~0.59 fill ratio here — without moving [TARGET_CELL]/the column
         * count/the pitch any further — means raising just this value,
         * disproportionately, to 68 * (0.59*182/75) ≈ 96.
         */
        private const val CELL_FONT = 96f
        /**
         * round-10/item2 — hard floor on cell size in REAL device pixels,
         * independent of `scale`. [TARGET_CELL]`*scale` is a DESIGN-unit size
         * (same `viewWidthPx / KBW` convention every native surface uses —
         * see [ToolsTabEnv.scale]'s own doc); at a small `scale` (a narrow
         * panel, a shrunk/floating board, split-screen, …) that alone can
         * render far below any comfortable tap target, which is exactly what
         * produced the "dozen tiny emoji crammed into one row" screenshot the
         * owner flagged. 48dp mirrors the accessibility floor
         * [NativeEditOverlay.minTarget] already enforces the same way
         * (`resources.displayMetrics.density`-based, NOT `scale`-based) —
         * that class's own doc calls 48dp its prior, un-shrunk default, only
         * reduced to 40dp there to fit a FIXED-height sheet. Nothing here
         * forces that same trade-off, since the grid below already scrolls
         * (see [onMeasure]'s own doc for why growing rows, not shrinking
         * cells, is the fix the owner asked for).
         *
         * round-12/item1 — raised from 48 to 56 alongside [TARGET_CELL]'s
         * own increase, same reasoning, same proportion.
         *
         * round-16 — raised from 56 to 70 alongside [TARGET_CELL]'s own
         * 128->160 bump, same proportion.
         */
        private const val MIN_CELL_DP = 70f
    }

    private val density = context.resources.displayMetrics.density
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

    /**
     * round-10/item2 — `cols` used to be `(w / target).coerceAtLeast(MIN_COLS)`:
     * a floor on the COLUMN COUNT, not on the cell's own pixel size. That cut
     * two ways, both shrinking cells the owner's screenshot showed:
     *  1. [TARGET_CELL]`*scale` itself had no floor, so at a small `scale`
     *     `target` was already tiny — and since `cols` naturally grows as
     *     `target` shrinks (more of a small size fit across the same width),
     *     the grid packed in MORE, tinier columns instead of fewer
     *     comfortable ones (the "dozen tiny emoji crammed into one row").
     *  2. on a narrow width the `coerceAtLeast(MIN_COLS)` floor forced 4
     *     columns even when only 1-3 comfortably-sized ones fit, shrinking
     *     every cell to `w/4` regardless of [TARGET_CELL].
     * The fix inverts which side is floored: [MIN_CELL_DP] (real device px,
     * via [density] — NOT `scale`) is now the floor, and `cols` is instead
     * CAPPED at whatever fits without any cell dropping under it. Fewer
     * columns just means more ROWS — [EmojiTabView] already wraps this view
     * in a [ScrollView] (`gridScroll`), so the panel scrolls further / grows
     * taller rather than cramming more, tinier columns into a fixed height,
     * per the owner's explicit call.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val gapI = (GAP * scale).roundToInt()
        val minCellPx = MIN_CELL_DP * density
        val target = (TARGET_CELL * scale).coerceAtLeast(minCellPx)
        // floor(), not round: guarantees cols*target + (cols-1)*gapI <= w, i.e.
        // the resulting cellSize below can never fall under `target`.
        cols = (((w + gapI) / (target + gapI)).toInt()).coerceAtLeast(1)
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
