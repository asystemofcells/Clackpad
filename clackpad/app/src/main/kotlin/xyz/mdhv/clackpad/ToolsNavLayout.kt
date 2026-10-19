package xyz.mdhv.clackpad

/**
 * TOOLS-PANEL NAV BAR — pure geometry, ported from `assets/keyboard.html`'s
 * `.cpclip-nav` CSS (~1461-1573) and `buildClipboard()`'s DOM order
 * (~11603-11637). Every rect below is in DESIGN UNITS on the fixed
 * `KBW=1637` canvas (same convention as [PortraitLayout]/[PortraitKeyPlan])
 * — a caller multiplies by `scale = viewWidthPx / KBW` at draw time, never
 * dp. NO ANDROID TYPES — same discipline as [PortraitGeometry.kt], so this
 * is unit-testable on a plain JVM (see `ToolsNavLayoutTest`).
 *
 * THE THREE LAYOUTS (`CFG.navBarLayout`, Settings > Tools Panel Nav):
 *  - `"hfixed"`  (default) — one bottom row, Back pill at the left then
 *    exactly the user's chosen tabs sharing the rest of the width equally.
 *  - `"hscroll"` — one bottom row, Back pinned at the left, every tab at a
 *    fixed natural width, the row scrolls if tabs overflow.
 *  - `"vscroll"` — a left-hand column the full height of the panel, tabs
 *    stacked at a fixed height, Back pinned at the column's bottom.
 *
 * `KBW`/`BAR_H`/etc. below are exact CSS pixel values from keyboard.html —
 * see each constant's own doc for the citation.
 */
object ToolsNavLayout {

    /** keyboard.html: `const KBW=1637` — same canvas [PortraitLayout.KBW] uses. */
    const val KBW = PortraitLayout.KBW

    /** `.cpclip-nav{height:214px}` (keyboard.html ~1479) — the bottom bar's
     *  height in both `hfixed` and `hscroll`. */
    const val BAR_H = 214f

    /** `.cpclip-done{width:166px}` (~1526) — the Back pill's width in the
     *  bottom-bar layouts. */
    const val BACK_W = 166f

    /** `.cpclip-done{margin:20px 12px 20px 20px}` (~1526) — top/right/bottom/left. */
    const val BACK_MARGIN_TOP = 20f
    const val BACK_MARGIN_RIGHT = 12f
    const val BACK_MARGIN_BOTTOM = 20f
    const val BACK_MARGIN_LEFT = 20f

    /** `.cpclip-nav.hscroll .cpclip-navtab{flex:0 0 208px}` (~1552) — each
     *  tab's fixed width in the `hscroll` layout. */
    const val HSCROLL_TAB_W = 208f

    /** `.cpclip-nav.vscroll{width:236px}` (~1561) — the side column's width. */
    const val VSCROLL_W = 236f

    /** `.cpclip-nav.vscroll .cpclip-navtab{flex:0 0 152px}` (~1566) — each
     *  tab's fixed height in the `vscroll` layout. */
    const val VSCROLL_TAB_H = 152f

    /** `.cpclip-nav.vscroll .cpclip-done{margin:14px 18px}` (~1573) — vertical/horizontal. */
    const val VSCROLL_BACK_MARGIN_V = 14f
    const val VSCROLL_BACK_MARGIN_H = 18f

    /**
     * `vscroll`'s Back pill has no explicit height in the CSS — unlike the
     * bottom-bar layouts (where `align-items:stretch` on the row fills it to
     * `BAR_H` minus its own margins), the column's cross axis is WIDTH
     * (`width:auto` there — see the CSS comment at ~1517-1525), so Back's
     * height is its CONTENT box: the icon (`.cpclip-done svg{width:62px;
     * height:62px}`, ~1530) + the row's `gap:10px` (~1527) + one line of the
     * 34px label (~1531) at the browser default ~1.2 line-height (≈41px) —
     * `62 + 10 + 41 = 113`. Documented as an approximation of a flex
     * shrink-to-fit box, not a literal CSS pixel value like the constants
     * above; see `ToolsNavLayoutTest` / the render-parity comparison for how
     * this was tuned against the real reference render.
     */
    const val VSCROLL_BACK_CONTENT_H = 113f

    /** One coordinate rectangle, design units. Deliberately not
     *  `android.graphics.RectF` — this file has no Android dependency. */
    data class NavRect(val x: Float, val y: Float, val w: Float, val h: Float) {
        val right: Float get() = x + w
        val bottom: Float get() = y + h
    }

    private enum class Kind { HFIXED, HSCROLL, VSCROLL }

    private fun kindOf(layout: String): Kind = when (layout) {
        "hscroll" -> Kind.HSCROLL
        "vscroll" -> Kind.VSCROLL
        else -> Kind.HFIXED   // "hfixed" and any unrecognised value — same fallback CFG.navBarLayout||'hfixed' uses
    }

    /**
     * The whole nav bar/column's own bounds within the `kbw`×`kbh` panel.
     * Bottom-bar layouts: full width, `BAR_H` tall, pinned to the bottom.
     * `vscroll`: `VSCROLL_W` wide, full height, pinned to the LEFT (the JS
     * appends the nav column BEFORE the body for `vscroll` — see
     * `buildClipboard()`'s `if(navLayout==='vscroll') clipPanelEl.append(nav,body)`).
     */
    fun navBounds(kbw: Int, kbh: Int, layout: String): NavRect = when (kindOf(layout)) {
        Kind.VSCROLL -> NavRect(0f, 0f, VSCROLL_W, kbh.toFloat())
        else -> NavRect(0f, kbh - BAR_H, kbw.toFloat(), BAR_H)
    }

    /** The body area left over once the nav bar/column is carved out —
     *  where the current tab's content view is laid out. */
    fun bodyBounds(kbw: Int, kbh: Int, layout: String): NavRect = when (kindOf(layout)) {
        Kind.VSCROLL -> NavRect(VSCROLL_W, 0f, (kbw - VSCROLL_W).coerceAtLeast(0f), kbh.toFloat())
        else -> NavRect(0f, 0f, kbw.toFloat(), (kbh - BAR_H).coerceAtLeast(0f))
    }

    /**
     * The Back pill's rect. Bottom-bar layouts: left-anchored inside the
     * nav bar, stretched to the bar's height minus its own top/bottom
     * margin (`BAR_H - 40`). `vscroll`: pinned to the column's bottom,
     * width = column width minus its own left/right margin, height =
     * [VSCROLL_BACK_CONTENT_H].
     */
    fun backRect(kbw: Int, kbh: Int, layout: String): NavRect {
        val nb = navBounds(kbw, kbh, layout)
        return when (kindOf(layout)) {
            Kind.VSCROLL -> NavRect(
                x = nb.x + VSCROLL_BACK_MARGIN_H,
                y = nb.bottom - VSCROLL_BACK_MARGIN_V - VSCROLL_BACK_CONTENT_H,
                w = (nb.w - 2 * VSCROLL_BACK_MARGIN_H).coerceAtLeast(0f),
                h = VSCROLL_BACK_CONTENT_H,
            )
            else -> NavRect(
                x = nb.x + BACK_MARGIN_LEFT,
                y = nb.y + BACK_MARGIN_TOP,
                w = BACK_W,
                h = (nb.h - BACK_MARGIN_TOP - BACK_MARGIN_BOTTOM).coerceAtLeast(0f),
            )
        }
    }

    /**
     * What a finger must land in to hit Back. The drawn pill ([backRect]) except in the `vscroll`
     * column when [minHitH] (design units) is more than the pill is tall: the landscape board's pill
     * is 31.6 dp on a 2688 px phone, under the 44 dp a touch target wants and the only way out of
     * the panel there. The target then grows to [minHitH], first down into the pill's own bottom
     * margin (the panel's edge), then up into the gap above it — never wider than the pill's
     * column, never into the list, which [listBottom] shortens to match.
     */
    fun backHitRect(kbw: Int, kbh: Int, layout: String, minHitH: Float = 0f): NavRect {
        val pill = backRect(kbw, kbh, layout)
        if (kindOf(layout) != Kind.VSCROLL) return pill
        val need = (minHitH - pill.h).coerceAtLeast(0f)
        if (need <= 0f) return pill
        val down = minOf(need, VSCROLL_BACK_MARGIN_V)
        val up = need - down
        return NavRect(pill.x, pill.y - up, pill.w, pill.h + up + down)
    }

    /**
     * Where the `vscroll` column's tab list ends: above Back's own top margin, or above a
     * [backHitRect] that has grown past it. Design units from the top of the column.
     */
    fun listBottom(kbw: Int, kbh: Int, layout: String, minBackHitH: Float = 0f): Float {
        val pillGap = backRect(kbw, kbh, layout).y - VSCROLL_BACK_MARGIN_V
        return minOf(pillGap, backHitRect(kbw, kbh, layout, minBackHitH).y)
    }

    /**
     * Rects for [tabIds], in order, for the given [layout]:
     *  - `hfixed`: share the width remaining after Back+its margins equally.
     *    Never scrolls — [scrollOffset] is ignored.
     *  - `hscroll`: each [HSCROLL_TAB_W] wide, laid out left-to-right after
     *    Back, shifted left by [scrollOffset] design units (may still
     *    overflow `kbw` once scrolled all the way — the caller clips to its
     *    own view bounds, same as the unscrolled case always did).
     *  - `vscroll`: each [VSCROLL_TAB_H] tall, full column width, stacked
     *    top-to-bottom from `y=0`, shifted up by [scrollOffset] design units.
     * [scrollOffset] is caller-owned and NOT clamped here (see [maxScroll] —
     * the caller clamps once per touch/draw, same geometry feeding both the
     * clamp and these rects so a drag can never scroll hit-testing and
     * drawing out of sync with each other). Returns an empty list for an
     * empty [tabIds].
     */
    fun tabRects(kbw: Int, kbh: Int, layout: String, tabIds: List<String>, scrollOffset: Float = 0f): List<NavRect> {
        if (tabIds.isEmpty()) return emptyList()
        val nb = navBounds(kbw, kbh, layout)
        return when (kindOf(layout)) {
            Kind.HFIXED -> {
                val startX = nb.x + BACK_MARGIN_LEFT + BACK_W + BACK_MARGIN_RIGHT
                val availW = (nb.right - startX).coerceAtLeast(0f)
                val tabW = availW / tabIds.size
                tabIds.indices.map { i -> NavRect(startX + i * tabW, nb.y, tabW, nb.h) }
            }
            Kind.HSCROLL -> {
                val startX = nb.x + BACK_MARGIN_LEFT + BACK_W + BACK_MARGIN_RIGHT - scrollOffset
                tabIds.indices.map { i -> NavRect(startX + i * HSCROLL_TAB_W, nb.y, HSCROLL_TAB_W, nb.h) }
            }
            Kind.VSCROLL -> {
                tabIds.indices.map { i -> NavRect(nb.x, nb.y + i * VSCROLL_TAB_H - scrollOffset, nb.w, VSCROLL_TAB_H) }
            }
        }
    }

    /**
     * How far [tabRects]' [scrollOffset] may go (design units) before the far
     * end of the [tabCount]-long strip/column reaches the end of its own
     * scrollable track — `0` once every tab already fits (so `hfixed`, which
     * never scrolls, and a short `hscroll`/`vscroll` list both correctly
     * report no room to scroll). `hscroll`'s track is the bar width left
     * after Back; `vscroll`'s is the column height above the gap before the
     * pinned Back pill — the SAME boundary ([listBottom], above [backRect] or,
     * with [minBackHitH], above the larger target [backHitRect] grows) reused
     * here rather than re-derived, so this can never drift from where Back's
     * own box actually starts.
     */
    fun maxScroll(kbw: Int, kbh: Int, layout: String, tabCount: Int, minBackHitH: Float = 0f): Float {
        if (tabCount <= 0) return 0f
        val nb = navBounds(kbw, kbh, layout)
        return when (kindOf(layout)) {
            Kind.HFIXED -> 0f
            Kind.HSCROLL -> {
                val startX = nb.x + BACK_MARGIN_LEFT + BACK_W + BACK_MARGIN_RIGHT
                val availW = (nb.right - startX).coerceAtLeast(0f)
                (tabCount * HSCROLL_TAB_W - availW).coerceAtLeast(0f)
            }
            Kind.VSCROLL -> {
                val availH = (listBottom(kbw, kbh, layout, minBackHitH) - nb.y).coerceAtLeast(0f)
                (tabCount * VSCROLL_TAB_H - availH).coerceAtLeast(0f)
            }
        }
    }
}
