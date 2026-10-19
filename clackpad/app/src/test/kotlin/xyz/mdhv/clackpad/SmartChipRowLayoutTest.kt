package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The smart-chip row [smartChipItems] builds and both boards lay out: a
 * phone match is "Act on <number>?" / Yes / Copy / ✕; every other type keeps
 * keyboard.html's 3-item open / Copy / ✕ row. Tap routing lives in
 * [SmartChipHapticParityTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmartChipRowLayoutTest {

    private val phone = SmartActionDetector.Match("phone", "Call", "+918817837644")
    private val email = SmartActionDetector.Match("email", "Email", "jane.doe@example.com")

    private fun layout(view: View, widthPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun prefs() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        .also { it.edit().clear().apply() }

    private fun portrait(): NativeKeyboardView =
        NativeKeyboardView(RuntimeEnvironment.getApplication()).also { it.applyPrefs(prefs()) }

    // ── the shared item list ─────────────────────────────────────────────

    @Test
    fun `a phone match asks to act on the number with a Yes pill`() {
        val items = smartChipItems(phone)
        assertEquals(listOf("Act on +918817837644?", "Yes", "Copy", "✕"), items.map { it.label })
        assertEquals(
            listOf(null, SmartChipAction.ACT_ON, SmartChipAction.COPY, SmartChipAction.DISMISS),
            items.map { it.action },
        )
    }

    @Test
    fun `non-phone matches keep the three-item open row`() {
        assertEquals(
            listOf(
                SmartChipItem("Email: jane.doe@example.com", SmartChipAction.OPEN),
                SmartChipItem("Copy", SmartChipAction.COPY),
                SmartChipItem("✕", SmartChipAction.DISMISS),
            ),
            smartChipItems(email),
        )
        val maps = SmartActionDetector.Match("address", "Maps", "1600 Amphitheatre Parkway")
        assertEquals("Maps: 1600 Amphitheatre Park…", smartChipItems(maps).first().label)
    }

    @Test
    fun `a long number in the question is truncated past 22 chars`() {
        val long = SmartActionDetector.Match("phone", "Call", "+91 88178 37644 ext 12345")
        assertEquals("Act on +91 88178 37644 ext 12…?", smartChipItems(long).first().label)
    }

    // ── portrait layout ──────────────────────────────────────────────────

    @Test
    fun `portrait lays the phone row out left to right inside the board`() {
        val view = portrait()
        layout(view, PortraitLayout.KBW)
        view.setSmartChip(phone)

        val row = view.smartChipRowForTest()
        assertEquals(listOf("Act on +918817837644?", "Yes", "Copy", "✕"), row.map { it.first.label })
        val rects = row.map { it.second }
        assertTrue("first item starts inside the board", rects.first().left >= 0f)
        assertTrue("last item ends inside the board", rects.last().right <= PortraitLayout.KBW.toFloat())
        for (i in 1 until rects.size) {
            assertTrue("item $i must sit right of item ${i - 1} without overlapping", rects[i].left >= rects[i - 1].right)
        }
        val h = rects.first().height()
        assertTrue(h > 0f)
        rects.forEach { assertEquals("every item spans the strip's full height", h, it.height(), 0.01f) }
        // Round 20 — every button is a real chip: one padding rule and one floor, so "Yes" is no longer a
        // wider pill than "Copy" but is never a shrink-wrapped one either (see [StripChipMathTest]).
        val yes = rects[1]
        val copy = rects[2]
        val dismiss = rects[3]
        listOf(yes, copy, dismiss).forEach {
            assertTrue("a chip is never narrower than the chip floor (${it.width()})", it.width() >= StripChipMath.MIN_W - 0.01f)
        }
        assertTrue("Yes keeps the padding around its label, at least ${view.chipPadXForTest()} du a side",
            yes.width() >= view.chipPadXForTest() * 2f)
    }

    @Test
    fun `portrait keeps three items for an email match`() {
        val view = portrait()
        layout(view, PortraitLayout.KBW)
        view.setSmartChip(email)

        assertEquals(listOf("Email: jane.doe@example.com", "Copy", "✕"), view.smartChipRowForTest().map { it.first.label })
    }

    @Test
    fun `portrait lays out a chip set before the board was measured`() {
        val view = portrait()
        view.setSmartChip(phone)
        layout(view, PortraitLayout.KBW)

        assertEquals(4, view.smartChipRowForTest().size)
    }

    // ── landport layout ──────────────────────────────────────────────────

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport wraps the phone row inside its narrow console strip`() {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        layout(view, 1600)
        view.setSmartChip(phone)

        val row = view.smartChipRowPxForTest()
        assertEquals(listOf("Act on +918817837644?", "Yes", "Copy", "✕"), row.map { it.first.label })
        val strip = view.stripRectPxForTest()
        val rects = row.map { it.second }
        rects.forEach {
            assertTrue("every item sits inside the strip ($it vs $strip)",
                it.left >= strip.left && it.right <= strip.right && it.top >= strip.top && it.bottom <= strip.bottom)
        }
        val (question, yes, copy, dismiss) = rects
        assertTrue("the question gets its own line above the actions", question.bottom <= yes.top)
        // Round 20 — every button is a real chip now (14 dp of padding either side, never under the 130 du floor), and the
        // console strip is only ~137 dp wide, so the three of them wrap when they cannot share a line uncramped: reading
        // order, left to right and then top to bottom, never overlapping.
        listOf(yes to copy, copy to dismiss).forEach { (a, b) ->
            assertTrue("reading order without overlap (${a} then ${b})",
                b.top >= a.bottom - 0.01f || (Math.abs(b.top - a.top) < 0.01f && b.left >= a.right))
        }
        listOf(yes, copy, dismiss).forEach {
            assertTrue("a chip is never narrower than the 130 du floor (${it.width()} px at ${view.scaleForTest()} px/du)",
                it.width() / view.scaleForTest() >= StripChipMath.MIN_W - 0.5f)
        }
        assertTrue("Yes keeps the padding around its label", yes.width() / view.scaleForTest() >= 2f * view.chipPadXForTest())
    }

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport keeps a long email row inside its strip`() {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        layout(view, 1600)
        view.setSmartChip(email)

        val strip = view.stripRectPxForTest()
        view.smartChipRowPxForTest().forEach { (item, r) ->
            assertTrue("${item.label} ($r) must sit inside the strip ($strip)", r.left >= strip.left && r.right <= strip.right)
        }
    }

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport keeps three items for an email match`() {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        layout(view, 1600)
        view.setSmartChip(email)

        assertEquals(listOf("Email: jane.doe@example.com", "Copy", "✕"), view.smartChipRowPxForTest().map { it.first.label })
    }
}
