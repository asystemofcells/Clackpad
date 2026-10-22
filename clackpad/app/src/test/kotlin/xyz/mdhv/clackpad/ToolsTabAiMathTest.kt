package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for [AiCardMath] — the Android-free geometry behind [AiTabView]: the Figma tone card
 * (spec px, one uniform scale) and the panel around it (Translate chip, one row of cards, Pro
 * hint). Every spec number below is the user's Figma Inspect > CSS for the first card
 * (`ai_card_figma_spec.css`, round 22) or a value measured on their render `ee82d7bb-image.png`.
 */
class ToolsTabAiMathTest {

    private val eps = 0.01f

    // ── the Figma frame ─────────────────────────────────────────────────

    @Test
    fun `the frame is 298 x 396 and a card keeps that aspect`() {
        assertEquals(298f, AiCardMath.FRAME_W, 0f)
        assertEquals(396f, AiCardMath.FRAME_H, 0f)
        assertEquals(298f / 396f, AiCardMath.ASPECT, 1e-6f)
        assertEquals(298f, AiCardMath.widthFor(396f), eps)
        assertEquals(1f, AiCardMath.scaleFor(396f), 1e-6f)
        assertEquals(0.5f, AiCardMath.scaleFor(198f), 1e-6f)
        assertEquals(149f, AiCardMath.widthFor(198f), eps)
    }

    @Test
    fun `at design size the icon, label and ghost sit exactly where the CSS puts them`() {
        // icon: the ring box is at left 110.16 / top 136 of the frame
        val ip = AiCardMath.iconPlacement(298f, 396f)
        assertEquals(110.16f, ip.x, eps); assertEquals(136f, ip.y, eps); assertEquals(1f, ip.scale, 1e-6f)
        // the first card's ghost: the same icon x 3.2716 (ring 241.57, stroke 20.13), ring box at (124.04, 175)
        val gp = AiCardMath.ghostPlacement(AiGlyph.REPHRASE, 298f, 396f)
        assertEquals(124.04f, gp.x, eps); assertEquals(175f, gp.y, eps)
        assertEquals(241.57f, AiCardMath.ICON_BOX * gp.scale, 0.05f)
        assertEquals(20.13f, AiCardMath.STROKE * gp.scale, 0.01f)
        // label: line box top 326, 44 high, centred on x = 32 + 236/2 = 150
        val parts = AiCardMath.cardParts(298f, 396f, AiGlyph.REPHRASE, 172f, locked = false)
        assertEquals(326f, parts.label.top, eps); assertEquals(370f, parts.label.bottom, eps)
        assertEquals(150f, parts.label.centerX, eps)
        assertEquals(236f, AiCardMath.labelMaxWidth(396f), eps)
        // the gradient is computed over 414 and clipped by 396
        assertEquals(414f, AiCardMath.GRADIENT_H, 0f)
        assertEquals(0xFF20202C.toInt(), AiCardMath.GRADIENT_TOP)
        assertEquals(0xFF151618.toInt(), AiCardMath.GRADIENT_BOTTOM)
    }

    @Test
    fun `everything scales by card height over 396, from the centre line for icon, label and ghost`() {
        val h = 297f // 3/4 of the design
        val w = AiCardMath.widthFor(h)
        val s = h / 396f
        val ip = AiCardMath.iconPlacement(w, h)
        assertEquals(w / 2f + (110.16f - 149f) * s, ip.x, eps)
        assertEquals(136f * s, ip.y, eps)
        assertEquals(s, ip.scale, 1e-6f)
        val gp = AiCardMath.ghostPlacement(AiGlyph.REPHRASE, w, h)
        assertEquals(w / 2f + (124.04f - 149f) * s, gp.x, eps)
        assertEquals(175f * s, gp.y, eps)
        assertEquals(3.2716f * s, gp.scale, 1e-4f)
        val parts = AiCardMath.cardParts(w, h, AiGlyph.CASUAL, 100f, locked = true)
        assertEquals(326f * s, parts.label.top, eps)
        assertEquals(44f * s, parts.label.height, eps)
        // the padlock badge is a top-right corner mark, scaled with the card
        assertEquals(w - 20f * s, parts.lock!!.right, eps)
        assertEquals(20f * s, parts.lock!!.top, eps)
        assertEquals(32f * s, parts.lock!!.width, eps)
    }

    @Test
    fun `the user's render left icon and label where the 298 frame had them - a +11 spec px shift on a 276 card`() {
        val shift = (AiCardMath.FRAME_W - 276f) / 2f
        assertEquals(11f, shift, 1e-6f)
        val ip = AiCardMath.iconPlacement(276f, 396f, shift)
        assertEquals(110.16f, ip.x, eps)
        assertEquals(150f, AiCardMath.labelCentre(276f, 396f, shift), eps)
        assertEquals(124.04f, AiCardMath.ghostPlacement(AiGlyph.REPHRASE, 276f, 396f, shift).x, eps)
    }

    @Test
    fun `the label is never wider than its box, and the icon clears the label at every card size`() {
        for (h in listOf(120f, 200f, 297f, 396f, 540f)) for (g in AiGlyph.values()) {
            val w = AiCardMath.widthFor(h)
            val p = AiCardMath.cardParts(w, h, g, 99999f, locked = true)
            assertEquals(AiCardMath.labelMaxWidth(h), p.label.width, eps)
            assertTrue("$g h=$h icon ${p.icon} meets label ${p.label}", !p.icon.intersects(p.label))
            assertTrue("$g h=$h lock meets icon", !p.lock!!.intersects(p.icon))
            assertTrue("$g h=$h lock meets label", !p.lock!!.intersects(p.label))
        }
    }

    // ── the panel ───────────────────────────────────────────────────────

    private val avail = 1637f - 2 * AiCardMath.ROW_PAD_SIDE // 1577

    @Test
    fun `at the phone's portrait body a Pro row is 438 tall, four cards and most of a fifth`() {
        // 1637 x 586: the AI tab's body at a 1215-px phone (xxhdpi), bottom nav
        val l = AiCardMath.layoutPanel(1637f, 586f, 5, wantHint = false)
        assertNull(l.hint)
        val cardH = 586f - AiCardMath.PAD_TOP - AiCardMath.CHIP_H - AiCardMath.CHIP_GAP - AiCardMath.PAD_BOTTOM
        assertEquals(cardH, l.cardH, eps)
        assertEquals(AiCardMath.widthFor(cardH), l.cardW, eps)
        assertEquals(cardH / 396f, l.scale, 1e-5f)
        assertEquals(5, l.cards.size)
        // starts at the side padding, gap = 22 spec px
        assertEquals(AiCardMath.ROW_PAD_SIDE, l.cards[0].left, eps)
        assertEquals(22f * l.scale, l.cards[1].left - l.cards[0].right, eps)
        // four whole cards fit in the row; the fifth runs past the right padding and scrolls in
        assertTrue(l.cards[3].right <= 1637f - AiCardMath.ROW_PAD_SIDE)
        assertTrue(l.cards[4].right > 1637f)
        assertEquals(l.cards[4].right - (1637f - AiCardMath.ROW_PAD_SIDE), l.maxScroll, eps)
        // chip over cards, the group centred vertically (no spare room here)
        assertEquals(AiCardMath.PAD_TOP, l.chip.top, eps)
        assertEquals(AiCardMath.CHIP_H, l.chip.height, eps)
        assertEquals(l.chip.bottom + AiCardMath.CHIP_GAP, l.rowTop, eps)
        assertEquals(l.rowTop + cardH, l.rowBottom, eps)
        assertEquals(586f - AiCardMath.PAD_BOTTOM, l.rowBottom, eps)
    }

    @Test
    fun `the free plan's hint takes its strip off the cards, and the five cards then just fit`() {
        val l = AiCardMath.layoutPanel(1637f, 586f, 5, wantHint = true)
        val hint = l.hint
        assertNotNull(hint)
        assertEquals(AiCardMath.HINT_H, hint!!.height, eps)
        assertEquals(l.rowBottom, hint.top, eps)
        assertEquals(586f - AiCardMath.PAD_BOTTOM, hint.bottom, eps)
        assertEquals(586f - AiCardMath.PAD_TOP - AiCardMath.CHIP_H - AiCardMath.CHIP_GAP - AiCardMath.PAD_BOTTOM - AiCardMath.HINT_H, l.cardH, eps)
        // the row would overflow by a sliver, so it was shrunk to fit: no scroll, centred
        assertEquals(0f, l.maxScroll, eps)
        assertEquals(1637f - l.cards.last().right, l.cards.first().left, eps)
    }

    @Test
    fun `a row that overflows by less than 8 percent is shrunk to fit, a bigger overflow scrolls`() {
        // find a height whose natural row is ~4 % too wide
        fun rowW(h: Float) = 5 * AiCardMath.widthFor(h) + 4 * 22f * h / 396f
        val h = 1577f * 1.04f / rowW(1f)
        val body = AiCardMath.PAD_TOP + AiCardMath.CHIP_H + AiCardMath.CHIP_GAP + h + AiCardMath.PAD_BOTTOM
        val l = AiCardMath.layoutPanel(1637f, body, 5, wantHint = false)
        assertEquals(0f, l.maxScroll, eps)
        assertEquals(1577f, l.cards.last().right - l.cards.first().left, 0.05f)
        assertTrue("shrunk below the natural height", l.cardH < h)
        // 20 % too wide: scrolls
        val h2 = 1577f * 1.2f / rowW(1f)
        val l2 = AiCardMath.layoutPanel(1637f, AiCardMath.PAD_TOP + AiCardMath.CHIP_H + AiCardMath.CHIP_GAP + h2 + AiCardMath.PAD_BOTTOM, 5, wantHint = false)
        assertEquals(h2, l2.cardH, eps)
        assertTrue(l2.maxScroll > 0f)
    }

    @Test
    fun `the hint gives way before the cards drop below 250 units, and a short body keeps the cards`() {
        val minBody = AiCardMath.PAD_TOP + AiCardMath.CHIP_H + AiCardMath.CHIP_GAP + AiCardMath.PAD_BOTTOM + AiCardMath.HINT_H + AiCardMath.HINT_MIN_CARD_H
        assertNotNull(AiCardMath.layoutPanel(1637f, minBody, 5, true).hint)
        assertNull(AiCardMath.layoutPanel(1637f, minBody - 1f, 5, true).hint)
        assertTrue(AiCardMath.hintFits(minBody)); assertTrue(!AiCardMath.hintFits(minBody - 1f))
        val short = AiCardMath.layoutPanel(1637f, minBody - 1f, 5, true)
        assertEquals(minBody - 1f - AiCardMath.PAD_TOP - AiCardMath.CHIP_H - AiCardMath.CHIP_GAP - AiCardMath.PAD_BOTTOM, short.cardH, eps)
    }

    @Test
    fun `a tall body caps the cards and centres the whole group`() {
        val l = AiCardMath.layoutPanel(1637f - 236f, 864f, 5, wantHint = true)
        assertEquals(AiCardMath.CARD_H_MAX, l.cardH, eps)
        val groupH = AiCardMath.CHIP_H + AiCardMath.CHIP_GAP + AiCardMath.CARD_H_MAX + AiCardMath.HINT_H
        val spare = 864f - AiCardMath.PAD_TOP - AiCardMath.PAD_BOTTOM - groupH
        assertTrue(spare > 0f)
        assertEquals(AiCardMath.PAD_TOP + spare / 2f, l.chip.top, eps)
        assertEquals(864f - AiCardMath.PAD_BOTTOM - spare / 2f, l.hint!!.bottom, eps)
    }

    @Test
    fun `when every card fits the row is centred and does not scroll`() {
        // the landscape board's side-column body: 2964 x 455
        val l = AiCardMath.layoutPanel(3200f - 236f, 455f, 5, wantHint = false)
        assertEquals(0f, l.maxScroll, eps)
        val left = l.cards.first().left
        val right = (3200f - 236f) - l.cards.last().right
        assertEquals(left, right, 0.01f)
        assertTrue(left > AiCardMath.ROW_PAD_SIDE)
        // the chip stays at most the portrait content width, centred
        assertEquals(AiCardMath.CHIP_MAX_W, l.chip.width, eps)
        assertEquals((3200f - 236f) / 2f, l.chip.centerX, eps)
    }

    @Test
    fun `the chip spans the content width on a phone and never leaves the tab`() {
        for (w in listOf(1637f, 1401f, 800f, 3000f)) {
            val c = AiCardMath.chipOnly(w)
            assertTrue(c.left >= 0f && c.right <= w)
            assertEquals(w / 2f, c.centerX, eps)
            assertEquals(AiCardMath.PAD_TOP, c.top, eps)
            assertTrue(c.width <= AiCardMath.CHIP_MAX_W + eps)
        }
        assertEquals(avail, AiCardMath.chipOnly(1637f).width, eps)
    }

    @Test
    fun `zero cards, a tiny body and a negative size never produce a negative box`() {
        val none = AiCardMath.layoutPanel(1637f, 586f, 0, true)
        assertTrue(none.cards.isEmpty())
        assertEquals(0f, none.maxScroll, 0f)
        val tiny = AiCardMath.layoutPanel(1637f, 100f, 5, true)
        assertEquals(0f, tiny.cardH, 0f)
        assertNull(tiny.hint)
        for (b in tiny.cards) assertTrue(b.width >= 0f && b.height >= 0f)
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
