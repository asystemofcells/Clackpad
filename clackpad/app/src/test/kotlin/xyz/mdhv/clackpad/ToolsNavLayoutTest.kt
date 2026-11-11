package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for [ToolsNavLayout] — the Android-free geometry of the tools
 * panel's three nav-bar layouts. All rects are design units on the fixed
 * `KBW=1637` canvas; `kbh` is arbitrary in most cases (the bottom-bar
 * layouts only care about `kbh - BAR_H`, and `vscroll`'s column is full
 * height regardless of `kbh`), so tests use a round number unless a case
 * specifically needs otherwise.
 */
class ToolsNavLayoutTest {

    private val kbw = ToolsNavLayout.KBW // 1637
    private val kbh = 2000

    // ── hfixed ──────────────────────────────────────────────────────────

    @Test
    fun `hfixed Back sits at x 20 to 186`() {
        val back = ToolsNavLayout.backRect(kbw, kbh, "hfixed")
        assertEquals(20f, back.x, 0.001f)
        assertEquals(186f, back.right, 0.001f)
        assertEquals(166f, back.w, 0.001f)
        // stretched to the bar height minus its own 20/20 top/bottom margin.
        assertEquals(174f, back.h, 0.001f)
        assertEquals(kbh - 214f + 20f, back.y, 0.001f)
    }

    @Test
    fun `hfixed with 7 tabs splits the remaining width equally`() {
        val tabs = ToolsNavLayout.tabRects(kbw, kbh, "hfixed", List(7) { "t$it" })
        assertEquals(7, tabs.size)

        // Tabs start immediately after Back + its right margin (186 + 12 = 198).
        assertEquals(198f, tabs.first().x, 0.001f)
        // Equal widths...
        val w0 = tabs[0].w
        for (t in tabs) assertEquals(w0, t.w, 0.01f)
        // ...that exactly fill the rest of the 1637-wide bar.
        assertEquals(kbw.toFloat(), tabs.last().right, 0.01f)
        // Full bar height, not Back's inset height.
        for (t in tabs) assertEquals(214f, t.h, 0.001f)
    }

    @Test
    fun `hfixed with a different tab count still fills the bar exactly`() {
        for (n in listOf(1, 3, 10)) {
            val tabs = ToolsNavLayout.tabRects(kbw, kbh, "hfixed", List(n) { "t$it" })
            assertEquals(n, tabs.size)
            assertEquals(198f, tabs.first().x, 0.001f)
            assertEquals(kbw.toFloat(), tabs.last().right, 0.01f)
        }
    }

    @Test
    fun `unrecognised layout falls back to hfixed`() {
        val known = ToolsNavLayout.backRect(kbw, kbh, "hfixed")
        val fallback = ToolsNavLayout.backRect(kbw, kbh, "bogus")
        assertEquals(known, fallback)
    }

    // ── hscroll ─────────────────────────────────────────────────────────

    @Test
    fun `hscroll gives every tab a fixed natural width after Back`() {
        val tabs = ToolsNavLayout.tabRects(kbw, kbh, "hscroll", List(10) { "t$it" })
        assertEquals(10, tabs.size)
        for ((i, t) in tabs.withIndex()) {
            assertEquals(198f + i * 208f, t.x, 0.001f)
            assertEquals(208f, t.w, 0.001f)
            assertEquals(214f, t.h, 0.001f)
        }
        // Back's own rect is identical to hfixed's (same bottom-bar shape).
        assertEquals(ToolsNavLayout.backRect(kbw, kbh, "hfixed"), ToolsNavLayout.backRect(kbw, kbh, "hscroll"))
    }

    @Test
    fun `hscroll tabs may overflow kbw — that's the scrollable strip`() {
        val tabs = ToolsNavLayout.tabRects(kbw, kbh, "hscroll", List(20) { "t$it" })
        assertTrue(tabs.last().right > kbw)
    }

    // ── vscroll ─────────────────────────────────────────────────────────

    @Test
    fun `vscroll column sits at the left, full height, 236 wide`() {
        val nb = ToolsNavLayout.navBounds(kbw, kbh, "vscroll")
        assertEquals(0f, nb.x, 0.001f)
        assertEquals(0f, nb.y, 0.001f)
        assertEquals(236f, nb.w, 0.001f)
        assertEquals(kbh.toFloat(), nb.h, 0.001f)
    }

    @Test
    fun `vscroll body starts right after the column`() {
        val body = ToolsNavLayout.bodyBounds(kbw, kbh, "vscroll")
        assertEquals(236f, body.x, 0.001f)
        assertEquals((kbw - 236).toFloat(), body.w, 0.001f)
        assertEquals(kbh.toFloat(), body.h, 0.001f)
    }

    @Test
    fun `vscroll tabs stack top to bottom at full column width`() {
        val tabs = ToolsNavLayout.tabRects(kbw, kbh, "vscroll", List(3) { "t$it" })
        assertEquals(3, tabs.size)
        for (t in tabs) assertEquals(236f, t.w, 0.001f)
        assertEquals(0f, tabs[0].y, 0.001f)
        assertEquals(152f, tabs[0].h, 0.001f)
        assertEquals(152f, tabs[1].y, 0.001f)
        assertEquals(304f, tabs[2].y, 0.001f)
    }

    @Test
    fun `vscroll Back is pinned to the column's bottom`() {
        val back = ToolsNavLayout.backRect(kbw, kbh, "vscroll")
        assertEquals(18f, back.x, 0.001f)
        assertEquals(236f - 2 * 18f, back.w, 0.001f)
        assertEquals(kbh - 14f - 113f, back.y, 0.001f)
        assertEquals(113f, back.h, 0.001f)
        // Never runs off the bottom edge regardless of kbh.
        assertTrue(back.bottom <= kbh.toFloat())
    }

    // ── empty tab list ──────────────────────────────────────────────────

    @Test
    fun `empty tab list yields no rects, for any layout`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            assertEquals(emptyList<ToolsNavLayout.NavRect>(), ToolsNavLayout.tabRects(kbw, kbh, layout, emptyList()))
        }
    }

    // ── scroll offset / maxScroll — reported "the scroll isn't working" ──

    @Test
    fun `hfixed never scrolls regardless of tab count`() {
        for (n in listOf(0, 1, 7, 20)) {
            assertEquals(0f, ToolsNavLayout.maxScroll(kbw, kbh, "hfixed", n), 0.001f)
        }
    }

    @Test
    fun `hscroll maxScroll is 0 when every tab already fits`() {
        // availW = kbw - 198 = 1439; 6 tabs * 208 = 1248 <= 1439.
        assertEquals(0f, ToolsNavLayout.maxScroll(kbw, kbh, "hscroll", 6), 0.001f)
    }

    @Test
    fun `hscroll maxScroll is exactly the overflow once tabs exceed the bar`() {
        // 10 tabs * 208 = 2080; availW = 1637 - 198 = 1439; overflow = 641.
        assertEquals(2080f - (kbw - 198f), ToolsNavLayout.maxScroll(kbw, kbh, "hscroll", 10), 0.01f)
    }

    @Test
    fun `hscroll tabRects shifts every rect left by exactly scrollOffset`() {
        val unscrolled = ToolsNavLayout.tabRects(kbw, kbh, "hscroll", List(10) { "t$it" })
        val scrolled = ToolsNavLayout.tabRects(kbw, kbh, "hscroll", List(10) { "t$it" }, scrollOffset = 150f)
        for (i in unscrolled.indices) {
            assertEquals(unscrolled[i].x - 150f, scrolled[i].x, 0.001f)
            assertEquals(unscrolled[i].w, scrolled[i].w, 0.001f) // width/height untouched
        }
    }

    @Test
    fun `hscroll scrolled all the way to maxScroll ends with the last tab's right edge at the bar's own edge`() {
        val n = 10
        val max = ToolsNavLayout.maxScroll(kbw, kbh, "hscroll", n)
        val tabs = ToolsNavLayout.tabRects(kbw, kbh, "hscroll", List(n) { "t$it" }, scrollOffset = max)
        assertEquals(kbw.toFloat(), tabs.last().right, 0.01f)
    }

    @Test
    fun `vscroll maxScroll is 0 when every tab already fits above Back`() {
        // listBottom = backRect.y - 14; availH = listBottom - 0.
        // 2 tabs * 152 = 304 fits comfortably in a 2000-tall column.
        assertEquals(0f, ToolsNavLayout.maxScroll(kbw, kbh, "vscroll", 2), 0.001f)
    }

    @Test
    fun `vscroll maxScroll is exactly the overflow past the space above Back`() {
        val back = ToolsNavLayout.backRect(kbw, kbh, "vscroll")
        val availH = back.y - 14f // VSCROLL_BACK_MARGIN_V
        val n = 20 // 20 * 152 = 3040, comfortably past a 2000-tall column's availH
        assertEquals(n * 152f - availH, ToolsNavLayout.maxScroll(kbw, kbh, "vscroll", n), 0.01f)
    }

    @Test
    fun `vscroll tabRects shifts every rect up by exactly scrollOffset`() {
        val unscrolled = ToolsNavLayout.tabRects(kbw, kbh, "vscroll", List(5) { "t$it" })
        val scrolled = ToolsNavLayout.tabRects(kbw, kbh, "vscroll", List(5) { "t$it" }, scrollOffset = 90f)
        for (i in unscrolled.indices) {
            assertEquals(unscrolled[i].y - 90f, scrolled[i].y, 0.001f)
        }
    }

    @Test
    fun `an empty tab list has no maxScroll regardless of layout`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            assertEquals(0f, ToolsNavLayout.maxScroll(kbw, kbh, layout, 0), 0.001f)
        }
    }

    // ── Back's touch target (the landscape board's 31.6 dp pill) ────────

    /** The landscape board on the 2688 px phone: 455 du tall at 0.28 dp per du. */
    private val landKbw = LandportLayout.LW
    private val landKbh = 455
    private val dpPerDu = (2688f / 3200f) / 3f

    @Test
    fun `Back's hit rect is the drawn pill unless a larger minimum is asked for, and never for the bottom bars`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            assertEquals(layout, ToolsNavLayout.backRect(kbw, kbh, layout), ToolsNavLayout.backHitRect(kbw, kbh, layout))
        }
        for (layout in listOf("hfixed", "hscroll")) {
            assertEquals(layout, ToolsNavLayout.backRect(kbw, kbh, layout), ToolsNavLayout.backHitRect(kbw, kbh, layout, 400f))
        }
        // a pill already taller than the minimum is left alone
        assertEquals(
            ToolsNavLayout.backRect(landKbw, landKbh, "vscroll"),
            ToolsNavLayout.backHitRect(landKbw, landKbh, "vscroll", 100f),
        )
    }

    @Test
    fun `a 44dp Back on the phone grows into the bottom margin first, then up, and keeps the pill's column`() {
        val minDu = 44f / dpPerDu   // 157.1
        val pill = ToolsNavLayout.backRect(landKbw, landKbh, "vscroll")
        assertEquals(113f, pill.h, 0f)
        val hit = ToolsNavLayout.backHitRect(landKbw, landKbh, "vscroll", minDu)
        assertEquals(minDu, hit.h, 0.01f)
        assertTrue("44 dp: ${hit.h * dpPerDu}", hit.h * dpPerDu >= 43.99f)
        assertEquals(pill.x, hit.x, 0f)
        assertEquals(pill.w, hit.w, 0f)
        // down into the 14 du margin (the panel's edge), the rest up
        assertEquals(landKbh.toFloat(), hit.bottom, 0.01f)
        assertEquals(pill.y - (minDu - 113f - 14f), hit.y, 0.01f)
        assertTrue(hit.y < pill.y && hit.bottom > pill.bottom)
    }

    @Test
    fun `the list ends where the Back target begins, so the two never overlap`() {
        val minDu = 44f / dpPerDu
        val hit = ToolsNavLayout.backHitRect(landKbw, landKbh, "vscroll", minDu)
        val bottom = ToolsNavLayout.listBottom(landKbw, landKbh, "vscroll", minDu)
        assertEquals(hit.y, bottom, 0.01f)
        // without a minimum it is the old boundary: Back's top less its 14 du margin
        assertEquals(
            ToolsNavLayout.backRect(landKbw, landKbh, "vscroll").y - 14f,
            ToolsNavLayout.listBottom(landKbw, landKbh, "vscroll"), 0f,
        )
        // maxScroll follows: 20 tabs overflow by their height less the shorter list
        assertEquals(20 * 152f - bottom, ToolsNavLayout.maxScroll(landKbw, landKbh, "vscroll", 20, minDu), 0.01f)
        assertTrue(
            ToolsNavLayout.maxScroll(landKbw, landKbh, "vscroll", 20, minDu) >
                ToolsNavLayout.maxScroll(landKbw, landKbh, "vscroll", 20),
        )
        // and on a roomier device (288 dpi, 0.4375 dp per du) 44 dp is 100 du, under the pill: nothing grows
        assertEquals(
            ToolsNavLayout.listBottom(landKbw, landKbh, "vscroll"),
            ToolsNavLayout.listBottom(landKbw, landKbh, "vscroll", 44f / 0.4375f), 0f,
        )
    }
}
