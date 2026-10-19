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
