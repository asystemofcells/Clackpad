package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The AI tab's tone row at the body a REAL phone gives it (the whole keyboard and Tools Panel built
 * through [DeviceParityHarness] at 1215 px xxhdpi), free plan and Pro: what the layout math says
 * about a body is only as true as the body, and a round-22 report once claimed "all five free cards
 * just fit" from a 586-unit body the free phone does not have. This measures the body and asserts the
 * behaviour that actually ships: four whole cards, a peeking fifth, a row that scrolls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiCardPhoneBodyTest {

    private class Measured(val duW: Float, val duH: Float, val tones: List<AiTabView.CardProbe>, val maxScroll: Float)

    private fun measure(pro: Boolean): Measured {
        val f = DeviceParityHarness.build {
            it.putBoolean("pro_unlocked", pro)
            if (pro) { it.putBoolean("byo_enabled", true); it.putString("byo_endpoint", "https://example.com/v1"); it.putString("byo_key", "sk-test") }
        }
        DeviceParityHarness.openTab(f, "ai")
        DeviceParityHarness.settle(f)
        val tab = f.panel.getChildAt(0) as AiTabView
        val (w, h) = tab.designSizeForTest()
        return Measured(w, h, tab.cardProbesForTest().filter { it.row == "tone" }, tab.maxTonesScrollForTest())
    }

    private fun peek(m: Measured): Float {
        val fifth = m.tones[4].box
        return ((m.duW - fifth.left) / fifth.width()).coerceIn(0f, 1f)
    }

    @Test
    fun `free plan on a phone - four whole cards, the fifth peeking, the row scrolls`() {
        val m = measure(pro = false)
        assertEquals("the tab is on the 1637-unit canvas", 1637f, m.duW, 1f)
        assertEquals(5, m.tones.size)
        // the card height is whatever the body minus chip, padding and hint leaves (never a guess)
        val expected = AiCardMath.layoutPanel(m.duW, m.duH, 5, wantHint = true)
        assertNotNull("the hint fits at this body (${m.duH} du)", expected.hint)
        assertEquals(expected.cardH, m.tones[0].box.height(), 0.5f)
        assertTrue("the free row scrolls at body ${m.duH}: max scroll ${m.maxScroll}", m.maxScroll > 50f)
        assertTrue("four whole cards: the fourth ends at ${m.tones[3].box.right}", m.tones[3].box.right <= m.duW - AiCardMath.ROW_PAD_SIDE + 0.5f)
        assertTrue("the fifth card peeks by ${peek(m)}", peek(m) in 0.2f..0.5f)
    }

    @Test
    fun `Pro on a phone - four whole cards, the fifth peeking, the row scrolls`() {
        val m = measure(pro = true)
        assertEquals(5, m.tones.size)
        val expected = AiCardMath.layoutPanel(m.duW, m.duH, 5, wantHint = false)
        assertEquals(expected.cardH, m.tones[0].box.height(), 0.5f)
        assertTrue("the Pro row scrolls at body ${m.duH}: max scroll ${m.maxScroll}", m.maxScroll > 50f)
        assertTrue("four whole cards", m.tones[3].box.right <= m.duW - AiCardMath.ROW_PAD_SIDE + 0.5f)
        assertTrue("the fifth card peeks by ${peek(m)}", peek(m) in 0.2f..0.7f)
    }
}
