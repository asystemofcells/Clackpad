package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android-free half of the landscape quick-access strip: which Trackpad Row tokens appear
 * ([LandportQuickRow.forConsole]) and how the buttons are laid out and scrolled
 * ([LandportQuickRow.Layout]). Every number is hand-worked from the constants' own docs, on the
 * user's phone (2688 px wide at density 3.0: a design unit is 0.28 dp).
 */
class LandportQuickRowTest {

    private val dpPerDu = (2688f / 3200f) / 3f

    // ── which tokens ─────────────────────────────────────────────────────

    @Test
    fun `the default Trackpad Row becomes emoji, tools and clip`() {
        val row = NativeFunctionRow.parseTokens(NativeFunctionRow.ROW_DEFAULT)
        assertEquals(listOf("emoji", "tools", "clip"), LandportQuickRow.forConsole(row))
    }

    @Test
    fun `the user's order is kept`() {
        assertEquals(
            listOf("voice", "clip", "ai", "emoji"),
            LandportQuickRow.forConsole(listOf("voice", "shift", "clip", "pad", "ai", "ctrl", "emoji")),
        )
    }

    @Test
    fun `the console's own controls are never duplicated as buttons`() {
        for (t in listOf("shift", "ctrl", "alt", "pad")) {
            assertTrue(t, t in LandportQuickRow.OWN_CONTROLS)
            assertEquals(t, emptyList<String>(), LandportQuickRow.forConsole(listOf(t)))
        }
    }

    @Test
    fun `tokens that mean nothing on this board are dropped`() {
        for (t in listOf("sym", "punct", "hand", "blank")) {
            assertTrue(t, t in LandportQuickRow.NOT_ON_THIS_BOARD)
            assertEquals(t, emptyList<String>(), LandportQuickRow.forConsole(listOf(t, t)))
        }
    }

    @Test
    fun `every other token of the Settings catalogue gets a button, tools panel tokens included`() {
        val catalogue = listOf(
            "shift", "sym", "emoji", "tools", "clip", "hand", "punct", "ctrl", "alt", "collapse",
            "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define", "pad", "blank",
        )
        val shown = LandportQuickRow.forConsole(catalogue)
        assertEquals(catalogue.filter { it !in LandportQuickRow.EXCLUDED }, shown)
        assertEquals(
            listOf("emoji", "tools", "clip", "collapse", "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define"),
            shown,
        )
        // every one of them opens a Tools Panel tab through the host's token path, or is one of the
        // two tokens the host handles itself ("tools" reopens the last tab, "collapse" hides the board)
        for (t in shown) {
            val handled = ToolsTabs.tabForToken(t) != null || t == "tools" || t == "collapse"
            assertTrue("$t has a destination", handled)
        }
    }

    @Test
    fun `a token listed twice gets one button and an empty or all-excluded row gets none`() {
        assertEquals(listOf("clip", "emoji"), LandportQuickRow.forConsole(listOf("clip", "emoji", "clip")))
        assertEquals(emptyList<String>(), LandportQuickRow.forConsole(emptyList()))
        assertEquals(emptyList<String>(), LandportQuickRow.forConsole(listOf("shift", "ctrl", "alt", "pad", "sym", "punct", "blank")))
    }

    @Test
    fun `an empty Trackpad Row pref still falls back to the default row`() {
        // parseTokens' own rule: "" -> ROW_DEFAULT, so an emptied row_items is not a row with no
        // buttons but the default three
        assertEquals(listOf("emoji", "tools", "clip"), LandportQuickRow.forConsole(NativeFunctionRow.parseTokens("")))
    }

    @Test
    fun `only tools has a held behaviour`() {
        assertEquals(setOf("tools"), LandportQuickRow.LONG_PRESS_TOKENS)
    }

    @Test
    fun `labels are the Settings editor's names`() {
        assertEquals("Clipboard", LandportQuickRow.label("clip"))
        assertEquals("Emoji", LandportQuickRow.label("emoji"))
        assertEquals("Collapse keyboard", LandportQuickRow.label("collapse"))
        assertEquals("Dictionary", LandportQuickRow.label("define"))
        for (t in NativeFunctionRow.NAME.keys) assertTrue(t, LandportQuickRow.label(t).isNotBlank())
        // an unknown token still reads as something
        assertEquals("Frobnicate", LandportQuickRow.label("frobnicate"))
    }

    // ── layout ───────────────────────────────────────────────────────────

    private val consoleW = 598f   // 1560 - 2*26 - 359 - 499 - 2*26 : the default console's strip
    private val rowH = 171f

    @Test
    fun `a short row shares the strip equally, capped at 212 du and centred`() {
        val three = LandportQuickRow.Layout(3, consoleW, rowH)
        // inner = 598 - 16 = 582 -> 194 each, filling the strip
        assertEquals(194f, three.tileW, 0f)
        assertEquals(8f, three.startX, 0f)
        assertEquals(0f, three.maxScroll, 0f)
        assertFalse(three.scrolls)

        val two = LandportQuickRow.Layout(2, consoleW, rowH)
        assertEquals(212f, two.tileW, 0f)
        assertEquals(8f + (582f - 424f) / 2f, two.startX, 0.001f)
        // centred: equal space either side
        val first = two.tileRect(0)
        val last = two.tileRect(1)
        assertEquals(first.x, consoleW - last.right, 0.001f)

        val one = LandportQuickRow.Layout(1, consoleW, rowH)
        assertEquals(212f, one.tileW, 0f)
        assertEquals((consoleW - 212f) / 2f, one.tileRect(0).x, 0.001f)
    }

    @Test
    fun `a long row keeps every button at the 44dp minimum and scrolls`() {
        val four = LandportQuickRow.Layout(4, consoleW, rowH)
        assertEquals(158f, four.tileW, 0f)
        assertEquals(4 * 158f - 582f, four.maxScroll, 0.001f)
        assertTrue(four.scrolls)
        val thirteen = LandportQuickRow.Layout(13, consoleW, rowH)
        assertEquals(158f, thirteen.tileW, 0f)
        assertEquals(13 * 158f - 582f, thirteen.maxScroll, 0.001f)
        assertTrue(LandportQuickRow.MIN_TILE_W * dpPerDu >= 44f)
    }

    @Test
    fun `no button is ever narrower than 158 du whatever the strip width or token count`() {
        // 388 (land_split 0.7) .. 983 (trackpad off) console strips and the linear column's 390
        for (w in listOf(388f, 390f, 598f, 800f, 983f, 1300f)) for (n in 1..20) {
            val lay = LandportQuickRow.Layout(n, w, rowH)
            assertTrue("w=$w n=$n tileW=${lay.tileW}", lay.tileW >= LandportQuickRow.MIN_TILE_W)
            assertTrue("w=$w n=$n tileW=${lay.tileW}", lay.tileW <= LandportQuickRow.MAX_TILE_W)
            assertTrue(lay.maxScroll >= 0f)
            // either everything fits or the strip scrolls to the very last button's right edge
            if (!lay.scrolls) assertTrue(lay.contentW <= w - 2 * LandportQuickRow.PAD_X + 0.001f)
            else assertEquals(lay.contentW - (w - 2 * LandportQuickRow.PAD_X), lay.maxScroll, 0.001f)
        }
    }

    @Test
    fun `the linear column's 390 du fits two buttons and a bit, so it scrolls from three`() {
        // 374 du of room: two 158s fit (316), three do not (474)
        assertFalse(LandportQuickRow.Layout(2, 390f, 165f).scrolls)
        assertTrue(LandportQuickRow.Layout(3, 390f, 165f).scrolls)
    }

    @Test
    fun `hit testing follows the scroll`() {
        val lay = LandportQuickRow.Layout(13, consoleW, rowH)
        // unscrolled: button i spans 8 + 158 i .. 8 + 158 (i+1)
        assertEquals(0, lay.tileAt(8f))
        assertEquals(0, lay.tileAt(100f))
        assertEquals(1, lay.tileAt(8f + 158f + 1f))
        assertEquals(-1, lay.tileAt(4f))                       // the left padding
        assertEquals(-1, lay.tileAt(consoleW - 4f))            // the right padding
        // scrolled by 316: button 2 now starts at the left padding edge
        assertEquals(2, lay.tileAt(10f, 316f))
        assertEquals(3, lay.tileAt(8f + 158f + 5f, 316f))
        // the last button, scrolled all the way
        assertEquals(12, lay.tileAt(consoleW - 12f, lay.maxScroll))
    }

    @Test
    fun `clamp keeps the scroll inside the content`() {
        val lay = LandportQuickRow.Layout(13, consoleW, rowH)
        assertEquals(0f, lay.clamp(-50f), 0f)
        assertEquals(lay.maxScroll, lay.clamp(1e6f), 0f)
        assertEquals(100f, lay.clamp(100f), 0f)
        assertEquals(0f, LandportQuickRow.Layout(3, consoleW, rowH).clamp(100f), 0f)
    }

    @Test
    fun `more-this-way hints show exactly where there is more`() {
        val lay = LandportQuickRow.Layout(13, consoleW, rowH)
        assertFalse(lay.moreLeft(0f))
        assertTrue(lay.moreRight(0f))
        assertTrue(lay.moreLeft(200f))
        assertTrue(lay.moreRight(200f))
        assertTrue(lay.moreLeft(lay.maxScroll))
        assertFalse(lay.moreRight(lay.maxScroll))
        val short = LandportQuickRow.Layout(3, consoleW, rowH)
        assertFalse(short.moreLeft(0f))
        assertFalse(short.moreRight(0f))
    }

    @Test
    fun `scrollToReveal brings a button fully in, clear of the fade, with the least movement`() {
        val lay = LandportQuickRow.Layout(13, consoleW, rowH)
        val margin = LandportQuickRow.FADE_W - LandportQuickRow.PAD_X   // 80
        // already whole and clear of both edges: unchanged
        assertEquals(0f, lay.scrollToReveal(1, 0f), 0f)
        // off to the right: scroll until its right edge is a fade's width clear of the strip's end
        assertEquals(6 * 158f + 158f - 582f + margin, lay.scrollToReveal(6, 0f), 0.001f)
        // off to the left: scroll back until its left edge is a fade's width in
        assertEquals(2 * 158f - margin, lay.scrollToReveal(2, 1000f), 0.001f)
        // against the true start no fade is needed: back to 0
        assertEquals(0f, lay.scrollToReveal(0, 1000f), 0f)
        // the last one clamps at the end, where only the padding is needed
        assertEquals(lay.maxScroll, lay.scrollToReveal(12, 0f), 0.001f)
        // a row that fits never moves
        assertEquals(0f, LandportQuickRow.Layout(3, consoleW, rowH).scrollToReveal(2, 0f), 0f)
    }

    @Test
    fun `a revealed button is whole, hit-testable, and clear of any fade over it`() {
        val lay = LandportQuickRow.Layout(13, consoleW, rowH)
        for (i in 0 until 13) for (from in listOf(0f, 400f, lay.maxScroll)) {
            val sc = lay.scrollToReveal(i, from)
            val r = lay.tileRect(i, sc)
            val msg = "i=$i from=$from sc=$sc"
            assertTrue("$msg left ${r.x}", r.x >= (if (lay.moreLeft(sc)) LandportQuickRow.FADE_W else LandportQuickRow.PAD_X) - 0.001f)
            assertTrue("$msg right ${r.right}", r.right <= consoleW - (if (lay.moreRight(sc)) LandportQuickRow.FADE_W else LandportQuickRow.PAD_X) + 0.001f)
            assertEquals(msg, i, lay.tileAt(r.x + r.w / 2f, sc))
        }
    }
}
