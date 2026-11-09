package xyz.mdhv.clackpad

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 32: the Notes tab is a row of three compact cards (Save, Jot, Notes) and a switch-like Clear chip, in the AI
 * tab's card look, with no footer prose ([JotCardMath]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JotCardsTest {

    @Before fun clean() { NoteStore.resetShared() }
    @After fun after() { NoteStore.resetShared() }

    @Test fun `the card row's height follows the body but stays between 44 and 76 dp`() {
        for (body in listOf(60f, 91f, 100f, 127f, 160f, 200f, 480f)) {
            val h = JotCardMath.cardHeightDp(body)
            assertTrue("body $body -> $h dp", h >= 44f && h <= 60f && h <= 96f)
        }
        assertEquals(44f, JotCardMath.cardHeightDp(91f), 0.01f)
        assertEquals(60f, JotCardMath.cardHeightDp(300f), 0.01f)
    }

    @Test fun `the icon and the label never touch inside a card`() {
        for (h in listOf(44f, 52f, 64f, 76f)) {
            val unit = 1f
            val label = 12f
            val p = JotCardMath.parts(h, label, unit)
            val capTop = p.labelBaseline - JotCardMath.LABEL_CAP * label
            assertTrue("h $h: icon bottom ${p.iconCy + p.iconSize / 2} vs label top $capTop", p.iconCy + p.iconSize / 2f <= capTop)
            assertTrue("icon top inside the card", p.iconCy - p.iconSize / 2f >= 0f)
            assertTrue("label above the foot", p.labelBaseline <= h)
        }
    }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
        return out
    }

    private fun tab(): View {
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, "jot")
        DeviceParityHarness.settle(f)
        return NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(f.panel) as View
    }

    @Test fun `three cards and a chip, each at least 44 dp, labelled, with no prose`() {
        val v = tab()
        val dp = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val cards = views(v).filterIsInstance<JotCardView>().filter { it.visibility == View.VISIBLE }
        assertEquals("Save, Jot, Notes and the Clear chip", 4, cards.size)
        for (c in cards) {
            assertTrue("'${c.contentDescription}' spoken", !c.contentDescription.isNullOrBlank())
            assertTrue("${c.contentDescription}: ${c.height / dp} dp tall", c.height >= 44f * dp - 0.5f && c.height <= 96f * dp)
            assertTrue("${c.contentDescription}: ${c.width / dp} dp wide", c.width >= 44f * dp - 0.5f)
        }
        val row = cards.take(3)
        assertEquals("one row", 1, row.map { it.top }.toSet().size)
        assertTrue("compact: no taller than 96 dp", row.all { it.height <= 96f * dp })
        val texts = views(v).filterIsInstance<TextView>().map { it.text.toString() }
        assertFalse("the privacy footer is gone: $texts", texts.any { it.contains("device only") || it.contains("Markdown") })
        assertTrue("no text on the tab but the (empty) status: $texts", texts.all { it.isBlank() })
    }

    @Test fun `the cards still do their jobs`() {
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, "jot")
        val v = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(f.panel) as View
        val chip = views(v).first { it.contentDescription?.startsWith("Also clear the field") == true } as JotCardView
        assertFalse(chip.on)
        chip.performClick()
        assertTrue(chip.on)
        assertTrue(chip.contentDescription.toString().endsWith("on"))
        chip.performClick()
        assertFalse(chip.on)
    }

    @Test fun `the labels are translated`() {
        val res = java.io.File("src/main/res")
        for (lang in listOf("hi", "es", "de")) {
            val xml = java.io.File(res, "values-$lang/strings.xml").readText()
            for (n in listOf("jot_card_save", "jot_card_jot", "jot_card_notes", "jot_chip_clear")) assertTrue("$lang/$n", xml.contains("name=\"$n\""))
        }
    }
}
