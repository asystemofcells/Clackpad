package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for [AiCardMath] — the Android-free flex-row math behind
 * [AiTabView]'s native port of `.cpai-cards`/`.cpai-card` (CSS ~1698-1708).
 * Values are hand-computed CSS flexbox arithmetic (`flex:1 0 340px`, 24px
 * gap, in a 1637-wide panel minus the row's own 30px/30px side padding —
 * i.e. an available width of 1577), not a browser measurement — see
 * [AiCardMath]'s own class doc for why a browser dump isn't needed here.
 */
class ToolsTabAiMathTest {

    private val availW = 1637f - 2 * AiCardMath.ROW_PAD_SIDE // 1577

    // ── cardRects ───────────────────────────────────────────────────────

    @Test
    fun `a single card grows to fill the whole row`() {
        val rects = AiCardMath.cardRects(1, availW)
        assertEquals(1, rects.size)
        assertEquals(0f, rects[0].x, 0.001f)
        assertEquals(availW, rects[0].width, 0.001f)
    }

    @Test
    fun `two cards that fit split the leftover space evenly`() {
        // basisTotal = 2*340 + 24 = 704 <= 800 -> growth = (800-704)/2 = 48 each -> 388 wide.
        val rects = AiCardMath.cardRects(2, 800f)
        assertEquals(2, rects.size)
        assertEquals(388f, rects[0].width, 0.001f)
        assertEquals(388f, rects[1].width, 0.001f)
        assertEquals(0f, rects[0].x, 0.001f)
        assertEquals(388f + AiCardMath.CARD_GAP, rects[1].x, 0.001f)
        assertEquals(800f, AiCardMath.contentWidth(2, 800f), 0.001f)
        assertEquals(0f, AiCardMath.maxScroll(2, 800f), 0.001f)
    }

    @Test
    fun `five tone cards do not fit the 1577-wide row and stay pinned at basis`() {
        // basisTotal = 5*340 + 4*24 = 1700+96 = 1796 > 1577 -> flex-shrink:0, no growth.
        val rects = AiCardMath.cardRects(5, availW)
        assertEquals(5, rects.size)
        for (r in rects) assertEquals(AiCardMath.CARD_BASIS, r.width, 0.001f)
        assertEquals(0f, rects[0].x, 0.001f)
        assertEquals(364f, rects[1].x, 0.001f) // 340 + 24
        assertEquals(728f, rects[2].x, 0.001f)
        assertEquals(1796f, AiCardMath.contentWidth(5, availW), 0.001f)
        assertEquals(219f, AiCardMath.maxScroll(5, availW), 0.001f) // 1796-1577
    }

    @Test
    fun `zero or negative count yields no cards and no scroll`() {
        assertTrue(AiCardMath.cardRects(0, availW).isEmpty())
        assertEquals(0f, AiCardMath.contentWidth(0, availW), 0.001f)
        assertEquals(0f, AiCardMath.maxScroll(0, availW), 0.001f)
    }

    // ── chip carousel (fixed-width, no grow/shrink) ────────────────────

    @Test
    fun `chip carousel content width is a plain fixed-width sum`() {
        // 11 MODELS chips, 212 wide, 20 gap: 11*212 + 10*20 = 2332+200 = 2532.
        assertEquals(2532f, AiCardMath.chipContentWidth(11), 0.001f)
    }

    @Test
    fun `chip carousel scroll range is content minus the visible width`() {
        assertEquals(2532f - 1500f, AiCardMath.chipMaxScroll(11, 1500f), 0.001f)
        // Already fits -> nothing to scroll.
        assertEquals(0f, AiCardMath.chipMaxScroll(11, 3000f), 0.001f)
    }
}
