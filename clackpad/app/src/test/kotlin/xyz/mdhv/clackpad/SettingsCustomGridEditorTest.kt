package xyz.mdhv.clackpad

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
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
 * Round 20 / item D — "When arranging the keys, the space, enter, caps, backspace etc keys must
 * also be available and visible": Settings > Keys & Layout > Custom Grid. Drives the REAL editor view
 * ([SettingsActivity.customGridEditor], reached by reflection like the other Settings tests, since
 * onCreate's whole UI is not needed) with real taps and reads what it saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsCustomGridEditorTest {

    private val legacy = """["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]"""

    private class Rig(val activity: SettingsActivity, val prefs: SharedPreferences, val editor: View) {
        val d: Float get() = activity.resources.displayMetrics.density
    }

    private fun open(savedGrid: String? = null, seed: (SharedPreferences.Editor) -> Unit = {}): Rig {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_gridedit_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also { if (savedGrid != null) it.putString("custom_grid", savedGrid) }.also(seed).commit()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        contentField.set(activity, LinearLayout(activity))
        val m = SettingsActivity::class.java.getDeclaredMethod("customGridEditor", Float::class.javaPrimitiveType)
        m.isAccessible = true
        val d = activity.resources.displayMetrics.density
        val editor = m.invoke(activity, d) as View
        // mount it like the settings page does: inside the page's side padding
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), 0, (18 * d).toInt(), 0)
            addView(editor)
        }
        val w = activity.resources.displayMetrics.widthPixels
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, w, page.measuredHeight)
        return Rig(activity, prefs, page)
    }

    private fun Rig.relayout() {
        val w = activity.resources.displayMetrics.widthPixels
        editor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        editor.layout(0, 0, w, editor.measuredHeight)
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        // a GONE subtree (the collapsed Advanced block) is not on screen: do not walk into it
        if (v is ViewGroup && v.visibility != View.GONE) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    /** Every view, collapsed (GONE) subtrees included - the raw JSON field lives in one. */
    private fun allHidden(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(allHidden(v.getChildAt(i)))
    }

    private fun Rig.jsonField(): EditText = allHidden(editor).filterIsInstance<EditText>().single()

    private fun Rig.byDesc(prefix: String): View? =
        all(editor).firstOrNull { it.visibility == View.VISIBLE && it.contentDescription?.toString()?.startsWith(prefix) == true }

    private fun Rig.cell(r: Int, c: Int): View =
        byDesc("Row ${r + 1}, column ${c + 1}:") ?: error("no cell at row ${r + 1}, column ${c + 1}")

    private fun Rig.cellDesc(r: Int, c: Int): String = cell(r, c).contentDescription.toString()

    private fun Rig.chip(name: String): View = byDesc("$name, ") ?: error("no '$name' chip")

    private fun Rig.text(label: String): TextView? =
        all(editor).filterIsInstance<TextView>().firstOrNull { it.visibility == View.VISIBLE && it.text.toString() == label }

    private fun Rig.textContaining(part: String): TextView? =
        all(editor).filterIsInstance<TextView>().firstOrNull { it.visibility == View.VISIBLE && it.text.toString().contains(part) }

    private fun Rig.tap(v: View) { assertTrue("not clickable: ${v.contentDescription}", v.isClickable); v.performClick() }

    private fun Rig.saved(): List<String> {
        val raw = prefs.getString("custom_grid", "") ?: ""
        val arr = org.json.JSONArray(raw)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    // ── every key is shown ─────────────────────────────────────────────────────────────────

    @Test
    fun `the editor lists Space, Enter, Backspace and Shift as palette keys`() {
        val r = open()
        assertNotNull("palette header", r.text("SPECIAL KEYS"))
        for (name in listOf("Space", "Enter", "Backspace", "Shift")) assertNotNull("$name chip", r.chip(name))
    }

    @Test
    fun `with nothing saved the editor shows the real default board - special keys in their real places`() {
        val r = open()
        assertEquals("Row 1, column 1: letter Q", r.cellDesc(0, 0))
        assertEquals("Row 2, column 9: letter L", r.cellDesc(1, 8))
        assertEquals("Row 2, column 10: Backspace", r.cellDesc(1, 9))
        assertEquals("Row 3, column 9: letter M", r.cellDesc(2, 8))
        assertEquals("Row 3, column 10: Enter", r.cellDesc(2, 9))
        assertEquals("Row 3, column 5: Space, 2 cells wide", r.cellDesc(2, 4))
        assertNotNull(r.textContaining("✓ valid — 26/26 letters placed"))
        assertNotNull(r.textContaining("Space, Enter and Backspace are all in the grid"))
        assertNotNull("says it is the current layout, not a saved custom one", r.textContaining("your current layout"))
        // the chips agree
        assertTrue(r.chip("Space").contentDescription.toString().contains("placed"))
        assertTrue(r.chip("Shift").contentDescription.toString().contains("not in grid"))
        assertNull("nothing is unplaced", r.textContaining("UNPLACED LETTERS"))
    }

    @Test
    fun `opening the editor never writes the pref - starter or legacy`() {
        val starter = open()
        assertEquals("", starter.prefs.getString("custom_grid", ""))
        assertEquals(false, starter.prefs.contains("custom_grid"))

        val saved = open(savedGrid = legacy)
        assertEquals(legacy, saved.prefs.getString("custom_grid", null))
        // and the raw JSON field mirrors the saved text without having written it
        val json = saved.jsonField()
        assertEquals(legacy, json.text.toString())
        assertEquals(legacy, saved.prefs.getString("custom_grid", null))
    }

    @Test
    fun `a legacy grid lists Backspace, Enter and Space as unplaced at their default spots`() {
        val r = open(savedGrid = legacy)
        assertEquals("Row 1, column 1: letter Q", r.cellDesc(0, 0))
        assertEquals("Row 2, column 10: empty", r.cellDesc(1, 9))
        for (name in listOf("Backspace", "Enter", "Space")) {
            val d = r.chip(name).contentDescription.toString()
            assertTrue("$name: $d", d.contains("unplaced — default spot"))
        }
        assertNotNull(r.textContaining("Backspace, Enter, Space aren't in the grid"))
        // the 26/26 rule still reads the way it always did
        assertNotNull(r.textContaining("✓ valid — 26/26 letters placed"))
        assertNull("a saved grid is not 'your current layout'", r.textContaining("your current layout"))
    }

    // ── unplaced counting ──────────────────────────────────────────────────────────────────

    @Test
    fun `clearing a letter lists it as an unplaced letter and the validity line counts it`() {
        val r = open()
        r.tap(r.cell(0, 0))                                  // select Q
        assertTrue(r.cellDesc(0, 0).endsWith("selected"))
        r.tap(r.text("Clear")!!)
        assertEquals("Row 1, column 1: empty", r.cellDesc(0, 0))
        assertNotNull(r.textContaining("1 letters unplaced: Q"))
        assertNotNull(r.textContaining("UNPLACED LETTERS · 1"))
        assertNotNull("the letter is in the tray", r.byDesc("Unplaced letter Q"))
        assertEquals("QWERTYUIOP".replaceFirst("Q", " ").trimEnd(), r.saved()[0])
        // tapping the tray letter then the empty cell puts it back
        r.tap(r.byDesc("Unplaced letter Q")!!)
        assertNotNull(r.textContaining("Placing letter Q"))
        r.tap(r.cell(0, 0))
        assertEquals("Row 1, column 1: letter Q", r.cellDesc(0, 0))
        assertNull(r.textContaining("UNPLACED LETTERS"))
        assertNotNull(r.textContaining("✓ valid — 26/26 letters placed"))
    }

    // ── swapping and placing ───────────────────────────────────────────────────────────────

    @Test
    fun `selecting a key and tapping an occupied cell swaps them and saves`() {
        val r = open()
        r.tap(r.cell(0, 0)); r.tap(r.cell(0, 1))             // Q <-> W
        assertEquals("Row 1, column 1: letter W", r.cellDesc(0, 0))
        assertEquals("Row 1, column 2: letter Q", r.cellDesc(0, 1))
        assertEquals("WQERTYUIOP", r.saved()[0])
        // a special key swaps with a letter too: backspace <-> L
        r.tap(r.cell(1, 9)); r.tap(r.cell(1, 8))
        assertEquals("Row 2, column 9: Backspace", r.cellDesc(1, 8))
        assertEquals("Row 2, column 10: letter L", r.cellDesc(1, 9))
        assertEquals("A|S|D|F|G|H|J|K|bksp|L", r.saved()[1])
        assertNotNull(r.textContaining("✓ valid"))
    }

    @Test
    fun `a spacebar moves as one key`() {
        val r = open()
        r.tap(r.cell(2, 4)); r.tap(r.cell(0, 0))
        assertEquals("Row 1, column 1: Space, 2 cells wide", r.cellDesc(0, 0))
        assertEquals("space|space|E|R|T|Y|U|I|O|P", r.saved()[0])
        assertEquals("Z|X|C|V|Q|W|B|N|M|enter", r.saved()[2])
    }

    @Test
    fun `tapping an unplaced special key then a cell places it - and so does a cell then the key`() {
        val r = open(savedGrid = legacy)
        r.tap(r.chip("Backspace"))
        assertNotNull(r.textContaining("Placing Backspace"))
        r.tap(r.cell(1, 9))                                  // the empty cell after L
        assertEquals("Row 2, column 10: Backspace", r.cellDesc(1, 9))
        assertEquals("A|S|D|F|G|H|J|K|L|bksp", r.saved()[1])
        assertTrue(r.chip("Backspace").contentDescription.toString().contains("placed"))

        r.tap(r.cell(2, 9))                                  // an empty cell: select it ...
        assertNotNull(r.textContaining("Empty cell selected"))
        r.tap(r.chip("Enter"))                               // ... then the key
        assertEquals("Row 3, column 10: Enter", r.cellDesc(2, 9))
        assertEquals("Z|X|C|V|B|N|M|||enter", r.saved()[2])
        // the other two legacy rows were not touched by any of that
        assertEquals("QWERTYUIOP", r.saved()[0])
        assertTrue(KbConfig.validateCustomGrid(r.saved()).first)
    }

    @Test
    fun `a placed special key's chip selects it so it can be moved`() {
        val r = open()
        r.tap(r.chip("Enter"))
        assertTrue(r.cellDesc(2, 9).endsWith("selected"))
        r.tap(r.cell(0, 0))                                  // enter <-> Q
        assertEquals("Row 1, column 1: Enter", r.cellDesc(0, 0))
        assertEquals("Row 3, column 10: letter Q", r.cellDesc(2, 9))
        assertTrue(r.saved()[0].startsWith("enter|W|E"))
    }

    @Test
    fun `Shift can be placed as a grid key, copied, and the grid still validates`() {
        val r = open()
        r.tap(r.byDesc("Add a column")!!)                     // a free column on every row
        r.tap(r.chip("Shift")); r.tap(r.cell(2, 10))
        assertEquals("Row 3, column 11: Shift", r.cellDesc(2, 10))
        assertEquals("Z|X|C|V|space|space|B|N|M|enter|shift", r.saved()[2])
        assertTrue(r.chip("Shift").contentDescription.toString().contains("placed"))
        assertTrue(!r.chip("Shift").contentDescription.toString().contains("not in grid"))
        // Copy arms a second one
        r.tap(r.cell(2, 10)); r.tap(r.text("Copy")!!)
        assertNotNull(r.textContaining("Placing Shift"))
        r.tap(r.cell(0, 10))
        assertEquals("Q|W|E|R|T|Y|U|I|O|P|shift", r.saved()[0])
        assertTrue(r.chip("Shift").contentDescription.toString().contains("×2"))
        val (ok, msg) = KbConfig.validateCustomGrid(r.saved())
        assertTrue(msg, ok)
        // and the board reads the same saved grid back
        assertEquals(r.saved(), KbConfig.customGridRows(r.prefs))
    }

    // ── spacebar width ─────────────────────────────────────────────────────────────────────

    @Test
    fun `Wider and Narrower resize the spacebar`() {
        val r = open()
        r.tap(r.byDesc("Add a column")!!)
        r.tap(r.cell(2, 4))
        assertNotNull(r.textContaining("Space selected (2 cells wide)"))
        r.tap(r.text("Wider")!!)                              // B N M enter shift over into the new blank column
        assertEquals("Z|X|C|V|space|space|space|B|N|M|enter", r.saved()[2])
        assertEquals("Row 3, column 5: Space, 3 cells wide, selected", r.cellDesc(2, 4))
        r.tap(r.text("Narrower")!!); r.tap(r.text("Narrower")!!)
        assertEquals("Z|X|C|V|space|||B|N|M|enter", r.saved()[2])
        assertEquals("Row 3, column 5: Space, selected", r.cellDesc(2, 4))
        assertNotNull(r.textContaining("Space selected (1 cell wide)"))
    }

    // ── other controls ─────────────────────────────────────────────────────────────────────

    @Test
    fun `the raw JSON field and the grid stay in sync both ways`() {
        val r = open()
        val json = r.jsonField()
        json.setText("[\"QWERTYUIOP\",\"A|S|D|F|G|H|J|K|L|bksp\",\"ZXCVBNM\"]")
        assertEquals("Row 2, column 10: Backspace", r.cellDesc(1, 9))
        assertEquals("A|S|D|F|G|H|J|K|L|bksp", r.saved()[1])
        // grid -> JSON
        r.tap(r.cell(0, 0)); r.tap(r.cell(0, 1))
        assertTrue(json.text.toString(), json.text.toString().startsWith("[\"WQERTYUIOP\""))
    }

    @Test
    fun `the punctuation row is shown as a fixed row with its own switch`() {
        val r = open()
        assertNotNull(r.text("PUNCTUATION ROW"))
        val sw = r.byDesc("Punctuation row off")!!
        r.tap(sw)
        assertEquals(true, r.prefs.getBoolean("punc_row", false))
        assertNotNull(r.byDesc("Punctuation row on"))
        assertNotNull(r.byDesc("Punctuation row keys: , . ? ! ' : ; - @ #"))
    }

    @Test
    fun `reset puts back the default board after a confirmation`() {
        val r = open(savedGrid = legacy)
        r.tap(r.text("Reset to the default layout")!!)
        val dlg: AlertDialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()     // the dialog delivers its button click via a Handler
        assertEquals("Row 2, column 10: Backspace", r.cellDesc(1, 9))
        assertEquals("Row 3, column 5: Space, 2 cells wide", r.cellDesc(2, 4))
        assertEquals(CustomGridModel.parse(KbConfig.defaultCustomGrid()).serialize(), r.saved())
    }

    @Test
    fun `reshaping keeps the model honest - removing a column that holds keys asks first`() {
        val r = open()
        r.tap(r.byDesc("Remove a column")!!)
        val dlg = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        assertTrue(dlg.isShowing)
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Row 2, column 10: Backspace", r.cellDesc(1, 9))   // kept
        assertEquals("declining must not write anything", false, r.prefs.contains("custom_grid"))
    }

    // ── layout: touch targets and overflow ─────────────────────────────────────────────────

    private fun assertLayoutFits(r: Rig) {
        r.relayout()
        val w = r.editor.width
        val d = r.d
        for (v in all(r.editor)) {
            if (v.visibility != View.VISIBLE || v === r.editor) continue
            var left = 0; var top = 0; var cur: View = v
            while (cur !== r.editor) { left += cur.left; top += cur.top; cur = cur.parent as View }
            assertTrue("${v.javaClass.simpleName} '${v.contentDescription}' overflows: right=${left + v.width} > $w", left + v.width <= w + 1)
            assertTrue("${v.javaClass.simpleName} starts left of the editor", left >= -1)
        }
        // every tap target is at least 44dp tall; chips/steppers/buttons also 44dp wide
        val gridCells = all(r.editor).filterIsInstance<CustomGridKeyCapView>().filter { it.contentDescription?.startsWith("Row ") == true }.toList()
        assertTrue(gridCells.isNotEmpty())
        // 10 columns share the board's width: ~36dp on a 405dp phone (each is a full 48dp-tall tap target)
        for (c in gridCells) assertTrue("grid cell is ${c.width / d}dp wide", c.width >= 34 * d)
        for (v in all(r.editor).filter { it.isClickable && it.visibility == View.VISIBLE }) {
            assertTrue("'${v.contentDescription ?: (v as? TextView)?.text}' is ${v.height / d}dp tall", v.height >= 44 * d - 1)
            if (v !in gridCells) assertTrue("'${v.contentDescription ?: (v as? TextView)?.text}' is ${v.width / d}dp wide", v.width >= 44 * d - 1)
        }
    }

    @Test
    fun `at phone density nothing overflows and every control is a 44dp tap target`() {
        assertLayoutFits(open())
        assertLayoutFits(open(savedGrid = legacy))
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `at 288dpi nothing overflows and every control is a 44dp tap target`() {
        RuntimeEnvironment.setFontScale(1.6f)
        assertLayoutFits(open())
        assertLayoutFits(open(savedGrid = legacy))
    }
}
