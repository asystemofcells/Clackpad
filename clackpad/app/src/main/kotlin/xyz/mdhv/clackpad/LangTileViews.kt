package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import kotlin.math.max
import kotlin.math.min

/**
 * One [LangTiles] tile as a real View, for the Settings pickers (the Dictionary tab draws the
 * same tiles straight onto its own canvas through [LangTilePainter]). Selection is the View's
 * own [isSelected], so TalkBack hears it without any extra plumbing; [contentDescription] is
 * the language's full name.
 *
 * [badge] is the little pack-state mark the Inline Translation row shows in the tile's bottom
 * right corner, beside the label (the row used to spell it out as a line of small print under every tile, which
 * a tile this size has no room for).
 */
internal class LangTileView(context: Context, val tile: LangTiles.Tile, private val colors: LangTilePainter.Colors) : View(context) {

    enum class Badge { NONE, READY, DOWNLOADABLE, BUSY }

    var badge: Badge = Badge.NONE
        set(value) { if (field != value) { field = value; invalidate() } }

    private val painter = LangTilePainter()
    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgePath = Path()

    init {
        isClickable = true
        isFocusable = true
        // TalkBack reads the language's full name; a caller with more to say (the translate row's
        // pack state) overrides it
        contentDescription = tile.english
    }

    /** The pressed wash is drawn by [onDraw], not by a background drawable, so a state change must repaint. */
    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        painter.draw(canvas, tile, rect, isSelected, isPressed, colors, density)
        if (badge != Badge.NONE) drawBadge(canvas)
    }

    /**
     * Where the pack-state badge sits: the tile's BOTTOM right corner, in the label's row. The glyph
     * zone above is free of it by construction (it ends [LangTilePainter.GLYPH_LABEL_GAP_DP] above the
     * label's cap line, and the badge starts below that line), and the two-letter label, centred, is
     * ~17dp wide at most, so even a 48dp tile leaves it a clear 1.5dp. (The corner mark used to sit in
     * the TOP right, where the wide digraph glyphs -- Indonesian "Ny" -- ran straight into it.)
     */
    internal fun badgeBounds(): RectF {
        val r = BADGE_R_DP * density
        val cx = width - BADGE_MARGIN_DP * density - r
        val cy = height - BADGE_MARGIN_DP * density - r
        return RectF(cx - r, cy - r, cx + r, cy + r)
    }

    private fun drawBadge(canvas: Canvas) {
        val bb = badgeBounds()
        val r = bb.width() / 2f
        val cx = bb.centerX()
        val cy = bb.centerY()
        // against an accent-filled (selected) tile the badge flips to the tile's ink colour
        val ink = if (isSelected) colors.selectedInk else colors.glyphInk
        val face = if (isSelected) colors.accent else colors.tileFill
        when (badge) {
            Badge.READY -> {
                badgePaint.style = Paint.Style.FILL
                badgePaint.color = ink
                canvas.drawCircle(cx, cy, r, badgePaint)
                badgePaint.style = Paint.Style.STROKE
                badgePaint.color = face
                badgePaint.strokeWidth = 1.5f * density
                badgePaint.strokeCap = Paint.Cap.ROUND
                badgePaint.strokeJoin = Paint.Join.ROUND
                badgePath.reset()
                badgePath.moveTo(cx - r * 0.45f, cy + r * 0.02f)
                badgePath.lineTo(cx - r * 0.1f, cy + r * 0.38f)
                badgePath.lineTo(cx + r * 0.5f, cy - r * 0.34f)
                canvas.drawPath(badgePath, badgePaint)
            }
            Badge.DOWNLOADABLE -> {
                badgePaint.style = Paint.Style.STROKE
                badgePaint.color = if (isSelected) ink else colors.labelInk
                badgePaint.strokeWidth = 1.2f * density
                badgePaint.strokeCap = Paint.Cap.ROUND
                badgePaint.strokeJoin = Paint.Join.ROUND
                canvas.drawCircle(cx, cy, r - 0.6f * density, badgePaint)
                badgePath.reset()
                badgePath.moveTo(cx, cy - r * 0.42f)
                badgePath.lineTo(cx, cy + r * 0.38f)
                badgePath.moveTo(cx - r * 0.34f, cy + r * 0.06f)
                badgePath.lineTo(cx, cy + r * 0.42f)
                badgePath.lineTo(cx + r * 0.34f, cy + r * 0.06f)
                canvas.drawPath(badgePath, badgePaint)
            }
            Badge.BUSY -> {
                badgePaint.style = Paint.Style.STROKE
                badgePaint.color = if (isSelected) ink else colors.accent
                badgePaint.strokeWidth = 1.6f * density
                badgePaint.strokeCap = Paint.Cap.ROUND
                canvas.drawArc(cx - r + 0.8f * density, cy - r + 0.8f * density, cx + r - 0.8f * density, cy + r - 0.8f * density, -90f, 270f, false, badgePaint)
            }
            Badge.NONE -> {}
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Button::class.java.name
        info.isSelected = isSelected
    }

    internal companion object {
        const val BADGE_R_DP = 5.5f
        const val BADGE_MARGIN_DP = 3f
    }
}

/**
 * A wrapping grid of [LangTileView]s that FILLS its width: [LangTiles.layout] picks the row
 * count and shares the width out evenly, so there is no horizontal scrolling and every tile is
 * as wide as the row allows (never under [LangTiles.SETTINGS_MIN_TILE_W_DP]) and at least
 * [LangTiles.TILE_H_DP] tall. Settings had these rows as horizontal scrollers of 12 and 18
 * chips, most of them off screen.
 */
internal class LangTileGrid(context: Context) : ViewGroup(context) {

    private val density = resources.displayMetrics.density
    private var layoutCache: LangTiles.Layout? = null

    /** The layout the last measure produced (test seam and the tiles' own bounds). */
    internal fun layoutForTest(): LangTiles.Layout? = layoutCache

    private fun layoutFor(width: Int): LangTiles.Layout = LangTiles.layout(
        width = width.toFloat(), count = childCount, unit = density,
        minTileDp = LangTiles.SETTINGS_MIN_TILE_W_DP,
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = max(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight, 1)
        val lay = layoutFor(w)
        layoutCache = lay
        for (i in 0 until childCount) {
            val t = lay.tiles[i]
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(Math.round(t.width()), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.round(t.height()), MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            Math.round(lay.height) + paddingTop + paddingBottom,
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val lay = layoutCache ?: return
        for (i in 0 until min(childCount, lay.tiles.size)) {
            val tr = lay.tiles[i]
            getChildAt(i).layout(
                paddingLeft + Math.round(tr.left), paddingTop + Math.round(tr.top),
                paddingLeft + Math.round(tr.right), paddingTop + Math.round(tr.bottom),
            )
        }
    }
}

/**
 * The sideways scroll of a [LangTiles] row that does not fit its width (`LangTiles.layout(scrollable = true)`):
 * the offset, the drag, the fling, and bringing a tile into view. One per row, owned by the view that draws it
 * (the Dictionary tab draws its tiles on a design-unit canvas), in the SAME units as that view's layout:
 * [duPerPx] converts a touch's pixels into them (`1 / env.scale` there).
 *
 * Wiring, in the host view:
 *  - lay the row out with `scrollable = true, scrollX = row.scrollX`, then tell the row: [onLayout];
 *  - draw the tiles through [LangTiles.drawRow] so the sides that have more fade and show a chevron;
 *  - `onTouchEvent`: `if (row.onTouchEvent(event, y is inside the row's band)) return true` BEFORE the view's own
 *    handling. It never takes a plain tap (a DOWN that did not catch a coasting row returns false, and so does
 *    the UP of a touch that never dragged), so the host's own tap-on-a-tile code runs unchanged; it takes the
 *    gesture once a horizontal drag passes the platform's touch slop, and a DOWN that CATCHES a coasting row.
 *  - bring the selected tile into view with [reveal] when the row first appears and when the selection changes.
 */
internal class LangTileRowScroller(private val view: View, private val duPerPx: () -> Float) {

    var scrollX = 0f
        private set
    var maxScrollX = 0f
        private set

    private val fling = FlingScroller(view, duPerPx)
    private val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var inBand = false
    private var dragging = false
    private var caught = false
    private var pointerId = 0

    /** TEST SEAM: the coast's clock and frame hooks. */
    internal val flingForTest: FlingScroller get() = fling

    /** Record the layout the host just computed (its offset is already clamped and applied). */
    fun onLayout(layout: LangTiles.Layout) {
        maxScrollX = layout.maxScrollX
        scrollX = layout.scrollX
    }

    /** Jump to [x] (clamped), stopping any coast. */
    fun scrollTo(x: Float) {
        fling.stop()
        val c = x.coerceIn(0f, maxScrollX)
        if (c != scrollX) { scrollX = c; view.invalidate() }
    }

    /** Scroll tile [index] of [layout] into view (see [LangTiles.scrollToReveal]; [contextTiles] 0 = only if it is cut off). */
    fun reveal(layout: LangTiles.Layout, index: Int, contextTiles: Float = 0.5f) {
        maxScrollX = layout.maxScrollX
        scrollTo(LangTiles.scrollToReveal(layout, index, contextTiles))
    }

    /** True while a drag or a coast is moving the row. */
    val isMoving: Boolean get() = dragging || fling.isRolling

    /**
     * Feed every touch event of the host. [onRow] says whether this event's pointer is in the row's band (the
     * host decides: it knows its own coordinates). Returns true when the row owns the gesture: the host must then
     * skip its own handling of this event.
     */
    fun onTouchEvent(e: android.view.MotionEvent, onRow: Boolean): Boolean {
        fling.track(e)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastX = e.x
                inBand = onRow; dragging = false
                pointerId = e.getPointerId(0)
                // a touch that lands on a coasting row stops it and is NOT a tap on whatever is under the finger
                caught = onRow && maxScrollX > 0f && fling.catchRoll(true)
                return caught
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!inBand) return false
                val dx = e.x - downX
                val dy = e.y - downY
                if (!dragging && maxScrollX > 0f && Math.abs(dx) > slop && (Math.abs(dx) > Math.abs(dy) || caught)) dragging = true
                if (dragging) {
                    scrollX = (scrollX - (e.x - lastX) * duPerPx()).coerceIn(0f, maxScrollX)
                    view.invalidate()
                }
                lastX = e.x
                return dragging || caught
            }
            android.view.MotionEvent.ACTION_UP -> {
                val owned = dragging || caught
                if (dragging) {
                    val v = fling.scrollVelocityDu(horizontal = true, pointerId = pointerId)
                    fling.rollFree(scrollX, v, 0f, maxScrollX) { scrollX = it; view.invalidate() }
                }
                reset()
                return owned
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                val owned = dragging || caught
                reset()
                return owned
            }
        }
        return dragging || caught
    }

    private fun reset() {
        dragging = false; caught = false; inBand = false
        fling.endTracking()
    }
}
