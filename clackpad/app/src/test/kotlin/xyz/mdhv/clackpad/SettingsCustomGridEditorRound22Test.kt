package xyz.mdhv.clackpad

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / item C — Settings > Keys & Layout > Custom Grid, the leftovers of round 20 item D, driven through the
 * REAL editor view like [SettingsCustomGridEditorTest]:
 *  (a) every grid cell is at least 44dp wide (the grid scrolls sideways when ten columns will not fit), with an
 *      overview strip, edge hints and the selected key scrolled into view;
 *  (b) the punctuation keys are chips and cells that move like every other key;
 *  (c) tapping Custom remembers the geometry the user came from, so an ex-Ortho user starts from the ortho board;
 *  (d) a key tapped onto the middle of a spacebar never leaves two bars;
 *  (e) the palette chips' state is one line at 360dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsCustomGridEditorRound22Test {

    private val legacy = """["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]"""

    private class Rig(val activity: SettingsActivity, val prefs: SharedPreferences, val editor: View) {
        val d: Float get() = activity.resources.displayMetrics.density
    }

    private fun layoutTwice(page: View, w: Int) {
        // twice: the first layout tells the scroller whether the grid is wider than the screen, and the overview
        // strip it then shows is laid out by the second
        repeat(2) {
            page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            page.layout(0, 0, w, page.measuredHeight)
        }
    }

    private fun prefsWith(seed: (SharedPreferences.Editor) -> Unit): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_gridedit22_test_prefs", Context.MODE_PRIVATE)
            .also { it.edit().clear().also(seed).commit() }

    private fun activityWith(prefs: SharedPreferences): SettingsActivity {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(activity, prefs)
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, LinearLayout(activity))
        return activity
    }

    /** The Custom Grid editor alone, mounted inside the settings page's side padding. */
    private fun open(savedGrid: String? = null, seed: (SharedPreferences.Editor) -> Unit = {}): Rig {
        val prefs = prefsWith { e -> if (savedGrid != null) e.putString("custom_grid", savedGrid); seed(e) }
        val activity = activityWith(prefs)
        val d = activity.resources.displayMetrics.density
        val m = SettingsActivity::class.java.getDeclaredMethod("customGridEditor", Float::class.javaPrimitiveType).apply { isAccessible = true }
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), 0, (18 * d).toInt(), 0)
            addView(m.invoke(activity, d) as View)
        }
        layoutTwice(page, activity.resources.displayMetrics.widthPixels)
        return Rig(activity, prefs, page)
    }

    /** The whole Keys & Layout section, for the Grid Geometry control above the editor. */
    private fun openKeysPage(seed: (SharedPreferences.Editor) -> Unit): Rig {
        val prefs = prefsWith(seed)
        val activity = activityWith(prefs)
        val holder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, holder)
        val d = activity.resources.displayMetrics.density
        SettingsActivity::class.java.getDeclaredMethod("buildKeys", Float::class.javaPrimitiveType).apply { isAccessible = true }.invoke(activity, d)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), 0, (18 * d).toInt(), 0)
            addView(holder)
        }
        layoutTwice(page, activity.resources.displayMetrics.widthPixels)
        return Rig(activity, prefs, page)
    }

    private fun Rig.relayout() = layoutTwice(editor, activity.resources.displayMetrics.widthPixels)

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup && v.visibility != View.GONE) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun allHidden(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(allHidden(v.getChildAt(i)))
    }

    private fun Rig.byDesc(prefix: String): View? =
        all(editor).firstOrNull { it.visibility == View.VISIBLE && it.contentDescription?.toString()?.startsWith(prefix) == true }

    private fun Rig.cell(r: Int, c: Int): View = byDesc("Row ${r + 1}, column ${c + 1}:") ?: error("no cell at row ${r + 1}, column ${c + 1}")
    private fun Rig.cellDesc(r: Int, c: Int): String = cell(r, c).contentDescription.toString()
    private fun Rig.chip(name: String): View = byDesc("$name, ") ?: error("no '$name' chip")
    private fun Rig.text(label: String): TextView? =
        all(editor).filterIsInstance<TextView>().firstOrNull { it.visibility == View.VISIBLE && it.text.toString() == label }
    private fun Rig.textContaining(part: String): TextView? =
        all(editor).filterIsInstance<TextView>().firstOrNull { it.visibility == View.VISIBLE && it.text.toString().contains(part) }
    private fun Rig.tap(v: View) { assertTrue("not clickable: ${v.contentDescription}", v.isClickable); v.performClick() }
    private fun Rig.saved(): List<String> {
        val arr = org.json.JSONArray(prefs.getString("custom_grid", "") ?: "")
        return (0 until arr.length()).map { arr.getString(it) }
    }

    private fun Rig.scroller(): CustomGridScrollView = all(editor).filterIsInstance<CustomGridScrollView>().single()
    private fun Rig.overview(): CustomGridOverviewView = allHidden(editor).filterIsInstance<CustomGridOverviewView>().single()
    private fun Rig.gridCells(): List<CustomGridKeyCapView> =
        all(editor).filterIsInstance<CustomGridKeyCapView>().filter { it.contentDescription?.startsWith("Row ") == true }.toList()
    private fun Rig.chipStatuses(): List<TextView> = allHidden(editor).filterIsInstance<TextView>().filter { it.tag == "chipStatus" }.toList()

    /** A cell's left/right edge in the scroller's content coordinates (what scrollX is measured in). */
    private fun contentSpan(cell: View, scroller: CustomGridScrollView): Pair<Int, Int> {
        var l = 0
        var cur: View = cell
        while (cur !== scroller) { l += cur.left; cur = cur.parent as View }
        // the scroller's child (the box of rows) sits at x = 0 of the content
        l -= scroller.getChildAt(0).left
        return l to (l + cell.width)
    }

    // ── (a) 44dp cells that scroll ─────────────────────────────────────────────────────────

    private fun assertScrollingGridAt(what: String) {
        val r = open()
        val d = r.d
        val cells = r.gridCells()
        assertEquals("$what: 29 cells and one spacebar (two cells wide) among them", 29, cells.size)
        for (c in cells) {
            assertTrue("$what: cell ${c.contentDescription} is ${c.width / d}dp wide", c.width >= 44 * d - 1)
            assertTrue("$what: cell is ${c.height / d}dp tall", c.height >= 48 * d - 1)
        }
        val sc = r.scroller()
        assertTrue("$what: ten columns do not fit at 44dp, so the grid scrolls", sc.scrolls())
        assertTrue(sc.canScrollRight()); assertFalse(sc.canScrollLeft())
        val ov = r.overview()
        assertEquals("$what: the overview strip is shown", View.VISIBLE, ov.visibility)
        assertTrue("$what: the strip is ${ov.height / d}dp tall", ov.height >= 44 * d - 1)
        assertNotNull("$what: the caption", r.textContaining("Swipe the grid sideways"))
        // the box of rows is exactly cols x 44dp (+ its padding) wide: no cell is squeezed
        assertEquals((10 * 44 + 8) * d, sc.contentWidthPx().toFloat(), 2f)
    }

    @Test
    fun `the grid keeps every cell at 44dp or more and scrolls sideways - 1215px xxhdpi`() = assertScrollingGridAt("405dp")

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `the grid keeps every cell at 44dp or more and scrolls sideways - 360dp`() = assertScrollingGridAt("360dp")

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `the grid keeps every cell at 44dp or more and scrolls sideways - 320dp`() = assertScrollingGridAt("320dp")

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `where ten columns fit at 44dp nothing scrolls and the overview is not shown - 288dpi`() {
        val r = open()
        assertFalse(r.scroller().scrolls())
        assertEquals(View.GONE, r.overview().visibility)
        assertNull(r.textContaining("Swipe the grid sideways"))
        for (c in r.gridCells()) assertTrue("cell ${c.width / r.d}dp", c.width >= 44 * r.d - 1)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `selecting a key that is off screen scrolls it into view, and selecting the first one scrolls back`() {
        val r = open()
        val sc = r.scroller(); sc.animateReveal = false
        assertEquals(0, sc.scrollX)
        r.tap(r.cell(0, 9))                                   // P, the last column: off screen to the right
        r.relayout()
        val (l, rt) = contentSpan(r.cell(0, 9), sc)
        assertTrue("scrolled right: ${sc.scrollX}", sc.scrollX > 0)
        assertTrue("P is fully on screen: $l..$rt in ${sc.scrollX}..${sc.scrollX + sc.width}", l >= sc.scrollX && rt <= sc.scrollX + sc.width)
        assertTrue(sc.canScrollLeft()); assertFalse(sc.canScrollRight())
        r.tap(r.cell(0, 9))                                   // deselect
        r.tap(r.cell(0, 0))                                   // Q
        r.relayout()
        assertEquals("Q is back in view", 0, sc.scrollX)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `a key that lands off screen is scrolled into view too`() {
        val r = open()
        val sc = r.scroller(); sc.animateReveal = false
        r.tap(r.cell(0, 0)); r.tap(r.cell(0, 9))               // Q <-> P: Q now sits in the last column
        r.relayout()
        val (l, rt) = contentSpan(r.cell(0, 9), sc)
        assertEquals("Row 1, column 10: letter Q", r.cellDesc(0, 9))
        assertTrue("Q ($l..$rt) is in ${sc.scrollX}..${sc.scrollX + sc.width}", l >= sc.scrollX && rt <= sc.scrollX + sc.width)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `a spacebar is brought into view whole`() {
        val r = open()
        val sc = r.scroller(); sc.animateReveal = false
        sc.scrollTo(CustomGridScrollMath.maxScroll(sc.contentWidthPx(), sc.width), 0)      // far right: the bar (columns 5-6) is partly hidden
        r.tap(r.chip("Space"))                                // a placed key's chip selects it
        r.relayout()
        val (l, rt) = contentSpan(r.cell(2, 4), sc)
        assertTrue("the whole bar $l..$rt is in ${sc.scrollX}..${sc.scrollX + sc.width}", l >= sc.scrollX && rt <= sc.scrollX + sc.width)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `dragging on the overview strip moves the grid`() {
        val r = open()
        val sc = r.scroller(); val ov = r.overview()
        fun touch(action: Int, x: Float) = ov.dispatchTouchEvent(MotionEvent.obtain(0, 0, action, x, ov.height / 2f, 0))
        touch(MotionEvent.ACTION_DOWN, ov.width - 4f)
        assertEquals(CustomGridScrollMath.maxScroll(sc.contentWidthPx(), sc.width), sc.scrollX)
        touch(MotionEvent.ACTION_MOVE, 4f)
        assertEquals(0, sc.scrollX)
        touch(MotionEvent.ACTION_UP, 4f)
        touch(MotionEvent.ACTION_DOWN, ov.width / 2f)
        assertTrue("centred: ${sc.scrollX}", sc.scrollX > 0 && sc.scrollX < CustomGridScrollMath.maxScroll(sc.contentWidthPx(), sc.width))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `the scrolling grid is announced as scrollable, its cells keep their descriptions and the strip stays out of TalkBack`() {
        val r = open()
        val sc = r.scroller()
        val info = AccessibilityNodeInfo.obtain()
        sc.onInitializeAccessibilityNodeInfo(info)
        assertTrue("scrollable", info.isScrollable)
        val acts = info.actionList.map { it.id }
        assertTrue("can scroll forward", AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in acts)
        assertFalse("not backward at the start", AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in acts)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, r.overview().importantForAccessibility)
        assertNotNull(all(r.editor).firstOrNull { it.contentDescription == "Custom key grid" })
        for (c in r.gridCells()) assertTrue(c.contentDescription.toString().startsWith("Row "))
        // a cell off screen is still a clickable, focusable node (TalkBack scrolls to it)
        assertTrue(r.cell(0, 9).isClickable && r.cell(0, 9).isFocusable)
    }

    // ── (b) punctuation keys ───────────────────────────────────────────────────────────────

    private val puncNames = listOf("Comma", "Full stop", "Question mark", "Exclamation mark", "Apostrophe", "Colon", "Semicolon", "Hyphen", "At sign", "Hash")

    @Test
    fun `the ten punctuation keys are chips that can be tapped like any other key`() {
        val r = open()
        for (n in puncNames) {
            val c = r.chip(n)
            assertTrue("$n: ${c.contentDescription}", c.contentDescription.toString().endsWith("not in the grid"))
            assertTrue("$n chip is ${c.width / r.d} x ${c.height / r.d}dp", c.height >= 44 * r.d - 1 && c.width >= 44 * r.d - 1)
        }
        assertNotNull(r.text("PUNCTUATION"))
        assertNotNull("the row's own switch is still there", r.byDesc("Punctuation row off"))
    }

    @Test
    fun `a punctuation key is placed, moved, copied and cleared in the grid - and saved as a token the board and landscape read`() {
        val r = open()
        r.tap(r.byDesc("Add a column")!!)
        r.tap(r.chip("Comma"))
        assertNotNull(r.textContaining("Placing comma"))
        r.tap(r.cell(0, 10))
        assertEquals("Row 1, column 11: comma", r.cellDesc(0, 10))
        assertEquals("Q|W|E|R|T|Y|U|I|O|P|comma", r.saved()[0])
        assertTrue(r.chip("Comma").contentDescription.toString().endsWith("placed"))
        assertTrue(KbConfig.validateCustomGrid(r.saved()).first)
        assertEquals("the board reads the saved grid", r.saved(), KbConfig.customGridRows(r.prefs))
        assertEquals(listOf(10, 9, 7), KbConfig.flattenCustomGridForLandscape(KbConfig.customGridRows(r.prefs))!!.map { it.size })
        // a placed key's chip selects it, and the next cell swaps with it
        r.tap(r.chip("Comma"))
        assertTrue(r.cellDesc(0, 10).endsWith("selected"))
        r.tap(r.cell(1, 10))
        assertEquals("Row 2, column 11: comma", r.cellDesc(1, 10))
        // Copy arms another
        r.tap(r.cell(1, 10)); r.tap(r.text("Copy")!!)
        r.tap(r.cell(2, 10))
        assertTrue(r.chip("Comma").contentDescription.toString().endsWith("placed 2 times"))
        assertEquals("Z|X|C|V|space|space|B|N|M|enter|comma", r.saved()[2])
        // Clear takes one out again
        r.tap(r.cell(2, 10)); r.tap(r.text("Clear")!!)
        assertTrue(r.chip("Comma").contentDescription.toString().endsWith("placed"))
    }

    @Test
    fun `the Pick key dialog also offers the punctuation keys`() {
        val r = open()
        r.tap(r.byDesc("Add a column")!!)
        r.tap(r.cell(1, 10)); r.tap(r.text("Pick key…")!!)
        val dlg = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        val hyphen = allHidden(dlg.window!!.decorView).first { it.contentDescription == "Hyphen" }
        hyphen.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Row 2, column 11: hyphen", r.cellDesc(1, 10))
        assertEquals("A|S|D|F|G|H|J|K|L|bksp|hyphen", r.saved()[1])
    }

    // ── (e) the chips never wrap ───────────────────────────────────────────────────────────

    private fun assertChipStatesOneLine(what: String, allowEllipsis: Boolean) {
        val states = listOf<Pair<String, () -> Rig>>(
            "starter" to { open() },
            "legacy (default spots)" to { open(savedGrid = legacy) },
            "no shift tile" to { open { it.putString("row_items", "sym,emoji,tools,pad,clip,punct,ctrl,alt") } },
            "two bars" to { open(savedGrid = """["QWERTYUIOP","ASDFGHJKL|bksp","ZXCV|space|B|space|NM|enter"]""") },
            "shift placed twice" to { open(savedGrid = """["QWERTYUIOP|shift","ASDFGHJKL|bksp|shift","ZXCVBNM|space|space|enter"]""") },
        )
        for ((name, make) in states) {
            val r = make(); r.relayout()
            val statuses = r.chipStatuses()
            assertEquals("$what / $name: four chips", 4, statuses.size)
            for (t in statuses) {
                assertEquals("$what / $name: '${t.text}' wraps", 1, t.lineCount)
                if (!allowEllipsis) assertEquals("$what / $name: '${t.text}' is cut off", 0, t.layout.getEllipsisCount(0))
            }
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `at 360dp every palette chip's state is one whole line`() = assertChipStatesOneLine("360dp", allowEllipsis = false)

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `at 320dp every palette chip's state is one whole line`() = assertChipStatesOneLine("320dp", allowEllipsis = false)

    @Test
    fun `at 405dp with the Large font every palette chip's state is one whole line`() {
        RuntimeEnvironment.setFontScale(1.15f)
        assertChipStatesOneLine("405dp x1.15", allowEllipsis = false)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `with the biggest system font a chip's state still never wraps`() {
        RuntimeEnvironment.setFontScale(1.6f)
        assertChipStatesOneLine("360dp x1.6", allowEllipsis = true)
    }

    // ── (d) in the editor: a key landing on the middle of a bar ────────────────────────────

    @Test
    fun `an unplaced letter tapped onto a three-cell spacebar takes one cell and leaves one bar, never two`() {
        val r = open()
        r.tap(r.byDesc("Add a column")!!)
        r.tap(r.cell(2, 4)); r.tap(r.text("Wider")!!)          // Z X C V [space space space] B N M enter
        assertEquals("Z|X|C|V|space|space|space|B|N|M|enter", r.saved()[2])
        r.tap(r.text("Done")!!)
        r.tap(r.cell(0, 0)); r.tap(r.text("Clear")!!)           // Q is unplaced now
        r.tap(r.byDesc("Unplaced letter Q")!!)
        r.tap(r.cell(2, 4))                                    // the bar is ONE key in the editor: a tap lands on its first cell
        assertEquals("Z|X|C|V|Q|space|space|B|N|M|enter", r.saved()[2])
        assertEquals("a bar of 2 now", "2 wide", r.chipStatuses().first().text.toString())
        assertTrue(r.chip("Space").contentDescription.toString().contains("placed, 2 cells wide"))
        assertFalse(r.chip("Space").contentDescription.toString().contains("separate bars"))
        assertNotNull(r.textContaining("✓ valid — 26/26"))
    }

    @Test
    fun `an unplaced key dropped on a spacebar through the raw JSON model path never leaves two bars either`() {
        // the middle of the bar cannot be tapped in the editor (a bar is one key), but a hand-edited grid and every other
        // caller of CustomGridModel.put reach it: the editor's own model must keep one bar
        val m = CustomGridModel.parse(listOf("Q|W|E|R|T|Y|U|I|O|P", "A|S|D|F|G|H|J|K|L|bksp", "Z|X|C|V|space|space|space|space|space|enter|B|N|M"))
        m.put("hash", 2, 6, fresh = true)
        assertEquals(1, m.spaceBars())
        assertEquals(listOf("Z", "X", "C", "V", "space", "space", "hash", "", "", "enter", "B", "N", "M"), m.snapshot()[2])
    }

    // ── (c) the geometry the user came from, through the real Grid Geometry control ────────

    /** A Grid Geometry segment ("STAG", "ORTHO", "CUSTOM"): the clickable parent of its label. */
    private fun Rig.geometrySeg(label: String): View =
        all(editor).filterIsInstance<TextView>().first { it.visibility == View.VISIBLE && it.text.toString() == label }.parent as View

    @Test
    fun `tapping Custom from Ortholinear remembers Ortho, and the starter is the ortho arrangement`() {
        val r = openKeysPage { it.putString("layout_geometry", "ortho") }
        assertEquals("Row 3, column 8: Space, 2 cells wide", r.cellDesc(2, 7))         // the starter already follows the ortho pref
        r.geometrySeg("CUSTOM").performClick()
        assertEquals("custom", r.prefs.getString("layout_geometry", null))
        assertEquals("ortho", r.prefs.getString("layout_geometry_before_custom", null))
        assertEquals("the editor still starts from the ortho board", "Row 3, column 8: Space, 2 cells wide", r.cellDesc(2, 7))
        assertEquals("Row 3, column 10: Enter", r.cellDesc(2, 9))
        assertFalse("nothing was saved by switching", r.prefs.contains("custom_grid"))
        assertEquals("ortho", KbConfig.boardGeometry(r.prefs))
    }

    @Test
    fun `reopening the editor after Custom was chosen still starts from the ortho arrangement`() {
        // the page rebuilt later, with layout_geometry already "custom" - the case round 21's report described
        val r = openKeysPage { it.putString("layout_geometry", "custom").putString("layout_geometry_before_custom", "ortho") }
        assertEquals("Row 3, column 8: Space, 2 cells wide", r.cellDesc(2, 7))
        val old = openKeysPage { it.putString("layout_geometry", "custom") }                 // an install from before the pref existed
        assertEquals("Row 3, column 5: Space, 2 cells wide", old.cellDesc(2, 4))
    }

    @Test
    fun `the starter follows the geometry buttons while nothing is saved, and choosing Staggered or Ortho forgets the origin`() {
        val r = openKeysPage { it.putString("layout_geometry", "staggered") }
        r.geometrySeg("CUSTOM").performClick()
        assertEquals("staggered", r.prefs.getString("layout_geometry_before_custom", null))
        assertEquals("Row 3, column 5: Space, 2 cells wide", r.cellDesc(2, 4))
        r.geometrySeg("ORTHO").performClick()
        assertFalse(r.prefs.contains("layout_geometry_before_custom"))
        assertEquals("the unsaved starter follows Ortho", "Row 3, column 8: Space, 2 cells wide", r.cellDesc(2, 7))
        r.geometrySeg("CUSTOM").performClick()
        assertEquals("ortho", r.prefs.getString("layout_geometry_before_custom", null))
        r.geometrySeg("STAG").performClick()
        assertFalse(r.prefs.contains("layout_geometry_before_custom"))
        assertEquals("Row 3, column 5: Space, 2 cells wide", r.cellDesc(2, 4))
        // tapping Custom twice does not overwrite the origin with "custom"
        r.geometrySeg("ORTHO").performClick(); r.geometrySeg("CUSTOM").performClick(); r.geometrySeg("CUSTOM").performClick()
        assertEquals("ortho", r.prefs.getString("layout_geometry_before_custom", null))
    }

    @Test
    fun `a grid the user already saved is never replaced by changing the geometry buttons`() {
        val r = openKeysPage { it.putString("layout_geometry", "ortho").putString("custom_grid", legacy) }
        r.geometrySeg("CUSTOM").performClick()
        assertEquals("Row 1, column 1: letter Q", r.cellDesc(0, 0))
        assertEquals("Row 3, column 8: empty", r.cellDesc(2, 7))
        assertEquals(legacy, r.prefs.getString("custom_grid", null))
    }

    // ── review fix-ups: the frame, the strips, the picker, the new column, the chips, motion ─────────

    private fun Rig.frame(): CustomGridFrame = all(editor).filterIsInstance<CustomGridFrame>().single()
    private fun Rig.drawFrame(): Bitmap {
        val f = frame()
        val bmp = Bitmap.createBitmap(f.width, f.height, Bitmap.Config.ARGB_8888)
        f.draw(Canvas(bmp))
        return bmp
    }
    private fun near(argb: Int, rgb: Int, tol: Int) =
        Math.abs(Color.red(argb) - Color.red(rgb)) <= tol && Math.abs(Color.green(argb) - Color.green(rgb)) <= tol && Math.abs(Color.blue(argb) - Color.blue(rgb)) <= tol

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `the frame's outline is drawn above the edge fades - the right border, the top and bottom ends and the corners are whole`() {
        val r = open()
        val sc = r.scroller()
        assertTrue(sc.canScrollRight())
        val bmp = r.drawFrame()
        val stroke = Color.parseColor("#242231")
        val d = r.d
        val midY = bmp.height / 2
        // the right border, on the faded side
        assertTrue("right border ${Integer.toHexString(bmp.getPixel(bmp.width - 1, midY))}", near(bmp.getPixel(bmp.width - 1, midY), stroke, 6))
        assertTrue("right border, a quarter of the way down", near(bmp.getPixel(bmp.width - 1, bmp.height / 4), stroke, 6))
        // the top and bottom borders run to the corner under the fade
        val faded = bmp.width - (24 * d).toInt()                // inside the 30dp strip, past the 14dp corner radius
        assertTrue("top border under the fade", near(bmp.getPixel(faded, 0), stroke, 6))
        assertTrue("bottom border under the fade", near(bmp.getPixel(faded, bmp.height - 1), stroke, 6))
        // the left border is plain (nothing to fade yet)
        assertTrue("left border", near(bmp.getPixel(0, midY), stroke, 6))
        // scrolled to the end, the LEFT side is the faded one
        sc.scrollTo(CustomGridScrollMath.maxScroll(sc.contentWidthPx(), sc.width), 0)
        val atEnd = r.drawFrame()
        assertTrue("left border under the fade", near(atEnd.getPixel(0, midY), stroke, 6))
        assertTrue("top border, left end", near(atEnd.getPixel((24 * d).toInt(), 0), stroke, 6))
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `at 320dp the chevron's strip hides the key caps under it - the arrow never sits on a letter`() {
        val r = open()
        val sc = r.scroller()
        assertTrue(sc.canScrollRight())
        val bmp = r.drawFrame()
        val d = r.d
        val fill = Color.parseColor("#0C0B12")
        val frameW = bmp.width
        val cx = frameW - (3 * d).toInt()                                    // inside the strip's solid part
        val mid = bmp.height / 2
        var checked = 0
        for (yDp in listOf(14, 30, 46, 63, 93, 110, 126, 140)) {
            val y = (yDp * d).toInt()
            if (Math.abs(y - mid) < (6 * d).toInt()) continue                // the chevron itself
            assertTrue("a key cap shows through the strip at y=${yDp}dp: ${Integer.toHexString(bmp.getPixel(cx, y))}", near(bmp.getPixel(cx, y), fill, 14))
            checked++
        }
        assertTrue(checked >= 6)
        // and the chevron is drawn: some light pixel in the middle of the strip
        var light = 0
        for (yy in (mid - (5 * d).toInt())..(mid + (5 * d).toInt())) for (xx in (frameW - (14 * d).toInt()) until frameW - 1)
            if (Color.red(bmp.getPixel(xx, yy)) > 120) light++
        assertTrue("chevron pixels: $light", light > 4)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `a revealed key is brought clear of the fade strip, not left half under it`() {
        val r = open()
        val sc = r.scroller(); sc.animateReveal = false
        r.tap(r.cell(0, 9)); r.relayout()
        val (l, rt) = contentSpan(r.cell(0, 9), sc)
        // P is the last column: the grid ends under it, so it cannot go further than the end; the key before it clears the strip
        r.tap(r.cell(0, 9)); r.tap(r.cell(0, 6)); r.relayout()
        val (l6, r6) = contentSpan(r.cell(0, 6), sc)
        val strip = sc.edgeStripPx
        assertTrue("column 7 ($l6..$r6) clears the right strip (view ${sc.scrollX}..${sc.scrollX + sc.width}, strip $strip)",
            r6 <= sc.scrollX + sc.width - strip + 1 || sc.scrollX >= CustomGridScrollMath.maxScroll(sc.contentWidthPx(), sc.width))
        assertTrue(l >= 0 && rt > l)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `adding a column scrolls the new last column into view`() {
        val r = open()
        val sc = r.scroller(); sc.animateReveal = false
        assertEquals(0, sc.scrollX)
        r.tap(r.byDesc("Add a column")!!)
        r.relayout()
        val (l, rt) = contentSpan(r.cell(0, 10), sc)
        assertTrue("scrolled to the new column: ${sc.scrollX}", sc.scrollX > 0)
        assertTrue("the new column $l..$rt is on screen in ${sc.scrollX}..${sc.scrollX + sc.width}", l >= sc.scrollX && rt <= sc.scrollX + sc.width)
        assertEquals("Row 1, column 11: empty", r.cellDesc(0, 10))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `a reveal glides, unless the app or the system asks for reduced motion - then it jumps`() {
        // (a HorizontalScrollView jumps when its last scroll was under 250 ms ago, and a fresh Robolectric clock is nearer 0 than that)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        val r = open()
        val sc = r.scroller()                               // animateReveal stays on
        r.tap(r.cell(0, 9)); r.relayout()
        assertTrue("a glide has been started, not arrived: target ${sc.lastRevealTarget}, now ${sc.scrollX}", sc.lastRevealTarget > 0 && sc.scrollX < sc.lastRevealTarget)
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putBoolean("reduced_motion", true).commit()
        try {
            val still = open()
            val sc2 = still.scroller()
            still.tap(still.cell(0, 9)); still.relayout()
            assertTrue(sc2.lastRevealTarget > 0)
            assertEquals("reduced motion: straight there", sc2.lastRevealTarget, sc2.scrollX)
        } finally {
            app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().remove("reduced_motion").commit()
        }
    }

    @Test
    fun `the Pick key dialog scrolls - its content is taller than a short window`() {
        val r = open()
        r.tap(r.byDesc("Add a column")!!)
        r.tap(r.cell(1, 10)); r.tap(r.text("Pick key…")!!)
        val dlg = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        val hash = allHidden(dlg.window!!.decorView).first { it.contentDescription == "Hash" }
        var scroll: ScrollView? = null
        var cur: View? = hash
        while (cur != null && scroll == null) { scroll = cur as? ScrollView; cur = cur.parent as? View }
        assertNotNull("the picker's content sits in a ScrollView", scroll)
        // everything is still reachable and tappable inside it
        assertTrue(allHidden(scroll!!).any { it is TextView && it.text.toString() == "Clear this key" })
        hash.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Row 2, column 11: hash", r.cellDesc(1, 10))
    }

    @Test
    fun `the scroll caption is read to TalkBack as something it can act on, not as a strip it cannot reach`() {
        val r = open()
        val caption = r.textContaining("Swipe the grid sideways")!!
        assertTrue("the printed caption keeps the strip for people who can see it", caption.text.toString().contains("strip"))
        val spoken = caption.contentDescription.toString()
        assertFalse("TalkBack is not pointed at the hidden strip: $spoken", spoken.contains("strip"))
        assertTrue(spoken.contains("scroll", ignoreCase = true))
    }

    @Test
    fun `the Advanced raw JSON help lists the punctuation tokens along with the others`() {
        val r = open()
        val help = allHidden(r.editor).filterIsInstance<TextView>().map { it.text.toString() }.firstOrNull { it.contains("pipe-separated") }
        assertNotNull("the JSON help text", help)
        for (t in KbConfig.CUSTOM_GRID_PUNC_TOKENS.keys + listOf("space", "bksp", "enter", "shift")) assertTrue("'$t' is documented", help!!.contains(t))
    }

    private fun assertChipStatusSizesMatch(what: String) {
        val states = listOf<Pair<String, () -> Rig>>(
            "starter" to { open() },
            "legacy (default spots)" to { open(savedGrid = legacy) },
            "no shift tile" to { open { it.putString("row_items", "sym,emoji,tools,pad,clip,punct,ctrl,alt") } },
            "shift on the Trackpad Row, none placed" to { open(savedGrid = """["QWERTYUIOP","ASDFGHJKL|bksp","ZXCV|space|space|BNM|enter"]""") },
            "two bars" to { open(savedGrid = """["QWERTYUIOP","ASDFGHJKL|bksp","ZXCV|space|B|space|NM|enter"]""") },
        )
        for ((name, make) in states) {
            val r = make(); r.relayout()
            val sizes = r.chipStatuses().map { it.textSize }
            assertEquals("$what / $name: four chips", 4, sizes.size)
            assertEquals("$what / $name: the four states are drawn at one size, got $sizes (${r.chipStatuses().map { it.text }})", 1, sizes.toSet().size)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `at 320dp the four chip states are the same size`() = assertChipStatusSizesMatch("320dp")

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `at 360dp the four chip states are the same size`() = assertChipStatusSizesMatch("360dp")
}
