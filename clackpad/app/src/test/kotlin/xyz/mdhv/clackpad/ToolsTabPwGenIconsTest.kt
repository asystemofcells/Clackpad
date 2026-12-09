package xyz.mdhv.clackpad

import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 32: the Generator's icon-only mode control and actions, the strength bar without its word, and the left
 * column's N options filling the right column's height.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabPwGenIconsTest {

    private fun tab(): PwGenTabView {
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, ToolsTabPwGen.ID)
        DeviceParityHarness.settle(f)
        return NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(f.panel) as PwGenTabView
    }

    private val dp get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    @Test fun `N equal heights fill the column for N 1 to 4`() {
        val v = tab()
        for (n in 1..4) {
            val hs = v.columnHeights(n, 618f, 14f)
            assertEquals(n, hs.size)
            assertEquals("all equal", hs.min(), hs.max(), 0.001f)
            assertEquals("N=$n fills the column", 618f, hs.sum() + (n - 1) * 14f, 0.01f)
        }
        assertEquals(618f, v.columnHeights(1, 618f, 14f)[0], 0.001f)
        assertEquals((618f - 14f) / 2f, v.columnHeights(2, 618f, 14f)[0], 0.001f)
    }

    @Test fun `side button floor keeps 44dp then compresses the gap then shrinks`() {
        val v = tab()
        // already tall enough: untouched
        assertEquals(60f to 10f, v.sideButtonMetrics(60f, 10f, 500f, 44f))
        // short buttons but room: height raised, gap kept
        assertEquals(44f to 10f, v.sideButtonMetrics(40f, 10f, 300f, 44f))
        // 4*44 + 3*10 = 206 > 190: gap compressed, height stays 44
        val (h, g) = v.sideButtonMetrics(40f, 10f, 190f, 44f)
        assertEquals(44f, h, 0.001f); assertEquals(14f / 3f, g, 0.001f)
        assertEquals(190f, 4 * h + 3 * g, 0.01f)
        // not even 4*44 fits: gap 0, heights share the body
        assertEquals(40f to 0f, v.sideButtonMetrics(30f, 10f, 160f, 44f))
    }

    private fun assertFills(v: PwGenTabView, n: Int) {
        val left = v.leftButtonRectsForTest()
        val right = v.rightButtonRectsForTest()
        assertEquals(n, left.size)
        assertEquals("the left column spans the right column's height", right.first().top, left.first().top, 0.5f)
        assertEquals(right.last().bottom, left.last().bottom, 0.5f)
        assertEquals("equal heights", left.minOf { it.height() }, left.maxOf { it.height() }, 0.5f)
        for (r in left + right) assertTrue("${r.width() / dp} dp wide", r.width() >= 44f * dp - 0.5f)
    }

    @Test fun `every mode fills the column with its options`() {
        val v = tab()
        assertFills(v, 4)                                  // Random
        v.selectModeForTest("PASSPHRASE"); assertFills(v, 3)
        v.selectModeForTest("PIN"); assertEquals(0, v.leftButtonRectsForTest().size)
        v.setUsernameModeForTest("anon"); assertFills(v, 3)
        v.setUsernameModeForTest("name")
        assertFills(v, 1)
        val only = v.leftButtonRectsForTest()[0]
        assertEquals("one option takes the whole column", v.rightButtonRectsForTest().sumOf { it.height().toDouble() } + 3 * (v.rightButtonRectsForTest()[1].top - v.rightButtonRectsForTest()[0].bottom), only.height().toDouble(), 1.0)
        assertTrue("and is at least 44 dp tall", only.height() >= 44f * dp)
        for (n in listOf(3)) assertTrue("three options are 44 dp tall at least", { v.setUsernameModeForTest("anon"); v.leftButtonRectsForTest().all { it.height() >= 44f * dp } }())
    }

    @Test fun `every control is named for TalkBack, the icon-only ones included`() {
        val v = tab()
        val names = v.a11yForTest().map { it.first }
        for (n in listOf("Password", "Username", "Random", "Passphrase", "PIN", "Close", "New", "Copy", "Use", "Uppercase letters", "Lowercase letters", "Digits", "Symbols", "Hide password")) assertTrue("$n in $names", n in names)
        assertTrue("the strength is spoken: $names", names.any { it.startsWith("Strength: ") })
        for ((n, r) in v.a11yForTest()) assertTrue("$n has a box", r.width() > 0f && r.height() > 0f)
        v.setUsernameModeForTest("name")
        val un = v.a11yForTest().map { it.first }
        for (n in listOf("Anonymous", "From recent text", "Rescan recent text")) assertTrue("$n in $un", n in un)
    }

    @Test fun `no word is drawn for the actions, the modes or the strength`() {
        val v = tab()
        val drawn = TextCensus.of(v).runs.map { it.text }
        for (w in listOf("Close", "New", "Copy", "Use", "Random", "Passphrase", "PIN", "Weak", "Fair", "Strong", "Very Strong")) assertFalse("'$w' drawn: $drawn", w in drawn)
    }

    @Test fun `the mode segments are icons, 44 by 48 dp at least`() {
        val v = tab()
        for (r in v.modeSegmentsForTest()) assertTrue(r.width() >= 44f * dp - 0.5f && r.height() >= 48f * dp - 0.5f)
        assertEquals(listOf("RANDOM", "PASSPHRASE", "PIN"), v.modeIdsForTest())
        for (d in listOf(ToolsIcons.DICE, ToolsIcons.WORDS, ToolsIcons.HASH, ToolsIcons.MASK, ToolsIcons.CURSOR, ToolsIcons.NOTE_PLUS, ToolsIcons.PENCIL, ToolsIcons.NOTES_LIST, ToolsIcons.CLEAR, ToolsIcons.REFRESH)) {
            val b = RectF(); ToolsIcons.path(d).computeBounds(b, true)
            assertTrue("$d bounds $b", b.left >= 0f && b.top >= 0f && b.right <= 24f && b.bottom <= 24f && maxOf(b.width(), b.height()) >= 10f)
        }
    }

    @Test fun `the translations exist`() {
        for (lang in listOf("hi", "es", "de")) {
            val xml = java.io.File("src/main/res/values-$lang/strings.xml").readText()
            for (n in listOf("pwgen_mode_random", "pwgen_act_use", "pwgen_opt_rescan", "pwgen_strength_cd", "pwgen_eye_show")) assertTrue("$lang/$n", xml.contains("name=\"$n\""))
        }
    }
}
