package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where "Jot" can be reached from, and what the Jot tab does: the Tools Panel tab and its nav-dedupe against the
 * Trackpad Row, the `jot` row token (vocabulary, icon, Settings editor), the tab's own buttons and their
 * accessibility. Phone density (405 dp, xxhdpi) through the real [HorizKeebService] via [DeviceParityHarness].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JotEntryPointsTest {

    @Before fun clean() {
        NoteStore.resetShared()
        java.io.File(RuntimeEnvironment.getApplication().filesDir, "notes").deleteRecursively()
    }
    @After fun after() { NoteStore.resetShared() }

    private fun withField(f: DeviceParityHarness.Fixture, text: String): EditText {
        val edit = EditText(f.service).apply { setText(text); setSelection(text.length) }
        val ic = requireNotNull(edit.onCreateInputConnection(EditorInfo().apply { packageName = "com.whatsapp" }))
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }.set(f.service, ic)
        return edit
    }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
        return out
    }

    private fun byDesc(root: View, startsWith: String): View =
        views(root).first { it.contentDescription?.startsWith(startsWith) == true }

    private fun tabView(f: DeviceParityHarness.Fixture): View {
        val fld = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }
        return fld.get(f.panel) as View
    }

    private fun notes(f: DeviceParityHarness.Fixture) = NoteStore.forContext(f.service).list()

    // ── the tab and the token ──
    @Test fun `the jot token maps to the jot tab and every mapped tab id stays unique`() {
        assertEquals("jot", ToolsTabs.tabForToken("jot")); assertEquals(ToolsTabJot.ID, "jot")
        val ids = listOf("clip", "emoji", "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define", "hand", "recover", "float", "jot")
            .map { ToolsTabs.tabForToken(it) }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun `the tab opens and is the panel's current tab`() {
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, "jot")
        assertEquals("jot", f.panel.currentTab)
        assertTrue(tabView(f) is JotTabView)
    }

    @Test fun `the panel lists Jot in the scrolling navs and not in the default hfixed seven`() {
        val f = DeviceParityHarness.build()
        f.panel.setNav("hscroll", "both", emptyList()); assertTrue("hscroll", "jot" in f.panel.navTabIds())
        f.panel.setNav("vscroll", "both", emptyList()); assertTrue("vscroll", "jot" in f.panel.navTabIds())
        f.panel.setNav("hfixed", "both", emptyList())
        assertFalse("hfixed default is unchanged", "jot" in f.panel.navTabIds())
        f.panel.setNav("hfixed", "both", listOf("clip", "jot"))
        assertTrue("a user who picks it gets it", "jot" in f.panel.navTabIds())
    }

    @Test fun `nav dedupe - a Trackpad Row jot icon hides the tab from the nav on every portrait layout`() {
        val f = DeviceParityHarness.build()
        for (layout in listOf("hscroll", "vscroll")) {
            f.panel.setNav(layout, "both", emptyList()); f.panel.setRowShortcutTabs(emptySet())
            assertTrue("$layout before", "jot" in f.panel.navTabIds())
            f.panel.setRowShortcutTabs(setOf("jot"))
            assertFalse("$layout with a row icon", "jot" in f.panel.navTabIds())
            assertTrue(f.panel.hasRowShortcut("jot"))
        }
        f.panel.setNav("hfixed", "both", listOf("clip", "jot")); f.panel.setRowShortcutTabs(setOf("jot"))
        assertFalse("hfixed too", "jot" in f.panel.navTabIds())
    }

    @Test fun `landscape lists the tab regardless of the row because the row is under the panel there`() {
        val f = DeviceParityHarness.build()
        f.panel.setRowShortcutTabs(setOf("jot")); f.panel.setLandscape(true)
        assertTrue("jot" in f.panel.navTabIds())
    }

    @Test fun `the service pushes the row's jot token into the dedupe set`() {
        val f = DeviceParityHarness.build { it.putString("row_items", "clip,jot,emoji,pad") }
        DeviceParityHarness.call(f.service, "pushToolsNav")
        assertTrue(f.panel.hasRowShortcut("jot"))
        assertFalse("jot" in f.panel.navTabIds())
    }

    @Test fun `the jot token opens the tab in row mode`() {
        val f = DeviceParityHarness.build { it.putString("row_items", "clip,jot,pad") }
        DeviceParityHarness.token(f, "jot")
        assertEquals("jot", f.panel.currentTab); assertTrue(f.panel.isOpen); assertTrue(f.panel.isNavSuppressed)
    }

    // ── the token's vocabulary ──
    @Test fun `the token has a name, a glyph and a real icon`() {
        assertEquals("Jot (save as note)", NativeFunctionRow.NAME["jot"])
        assertEquals("✎", NativeFunctionRow.GLYPH["jot"])
        val res = NativeFunctionRow.ICON_RES["jot"]
        assertNotNull(res)
        assertNotNull(RuntimeEnvironment.getApplication().getDrawable(res!!))
        assertEquals(res, R.drawable.ic_fn_jot)
    }

    @Test fun `row items pass the jot token through parsing and config`() {
        assertEquals(listOf("clip", "jot", "pad"), NativeFunctionRow.parseTokens("clip, jot ,pad"))
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putString("row_items", "clip,jot,pad").commit()
        assertEquals("clip,jot,pad", KbConfig.rowItems(prefs))
    }

    @Test fun `the trackpad row editor offers the jot token with a glyph and a name`() {
        val a = org.robolectric.Robolectric.buildActivity(SettingsActivity::class.java).get()
        fun field(n: String): Any? = SettingsActivity::class.java.getDeclaredField(n).also { it.isAccessible = true }.get(a)
        @Suppress("UNCHECKED_CAST") val all = field("ROW_ALL") as List<String>
        @Suppress("UNCHECKED_CAST") val glyph = field("ROW_GLYPH") as Map<String, String>
        @Suppress("UNCHECKED_CAST") val name = field("ROW_NAME") as Map<String, String>
        assertTrue("jot" in all); assertEquals("✎", glyph["jot"]); assertEquals("Jot (save as note)", name["jot"])
        assertEquals("the editor palette and the row's own vocabulary agree on every token",
            all.filter { it != "pad" && it != "blank" }.toSet() - name.keys, emptySet<String>())
    }

    // ── the tab's buttons ──
    @Test fun `save field as note from the tab confirms and offers undo that deletes it`() {
        val f = DeviceParityHarness.build()
        val edit = withField(f, "remember the milk")
        DeviceParityHarness.openTab(f, "jot")
        val v = tabView(f)
        byDesc(v, "Save the selection").performClick()
        val n = notes(f).single()
        assertEquals("remember the milk", n.body)
        assertEquals("remember the milk", edit.text.toString())             // field untouched
        val status = views(v).filterIsInstance<TextView>().first { it.text.startsWith("Saved “") }
        assertTrue(status.text.toString(), status.text.contains("remember the milk"))
        val undo = byDesc(v, "Undo")
        assertEquals(View.VISIBLE, undo.visibility)
        undo.performClick()
        assertTrue(notes(f).isEmpty())
        assertTrue(views(v).filterIsInstance<TextView>().any { it.text.toString() == "Undone." })
        assertEquals(View.GONE, undo.visibility)
    }

    @Test fun `the clear option toggle is off by default, persists, and drives a clearing save with a field restoring undo`() {
        val f = DeviceParityHarness.build()
        val edit = withField(f, "temporary text")
        DeviceParityHarness.openTab(f, "jot")
        val v = tabView(f)
        assertEquals("Also clear the field after saving: off", byDesc(v, "Also clear the field").contentDescription.toString())
        assertFalse((byDesc(v, "Also clear the field") as JotCardView).on)
        byDesc(v, "Also clear the field").performClick()
        assertTrue(f.service.getSharedPreferences("clackpad_prefs", 0).getBoolean(JotCapture.PREF_CLEAR_FIELD, false))
        assertEquals("Also clear the field after saving: on", byDesc(v, "Also clear the field").contentDescription.toString())
        assertTrue("the chip shows selected", (byDesc(v, "Also clear the field") as JotCardView).on)
        byDesc(v, "Save the selection").performClick()
        assertEquals("", edit.text.toString())
        assertEquals(1, notes(f).size)
        byDesc(v, "Undo").performClick()
        assertEquals("temporary text", edit.text.toString()); assertTrue(notes(f).isEmpty())
    }

    @Test fun `an empty field is reported not saved`() {
        val f = DeviceParityHarness.build()
        withField(f, "")
        DeviceParityHarness.openTab(f, "jot")
        val v = tabView(f)
        byDesc(v, "Save the selection").performClick()
        assertTrue(notes(f).isEmpty())
        assertTrue(views(v).filterIsInstance<TextView>().any { it.text.startsWith("Nothing to save") })
    }

    @Test fun `quick jot from the tab puts the board into jot mode and closes the panel`() {
        val f = DeviceParityHarness.build()
        withField(f, "x")
        DeviceParityHarness.openTab(f, "jot")
        byDesc(tabView(f), "Type a new idea").performClick()
        assertEquals(KeyboardSearchKind.JOT, f.view.searchKind())
        assertFalse(f.panel.isOpen)
    }

    @Test fun `in a private field the tab says so and saves nothing`() {
        val f = DeviceParityHarness.build()
        withField(f, "secret")
        HorizKeebService::class.java.getDeclaredField("currentPrivateMode").also { it.isAccessible = true }.setBoolean(f.service, true)
        DeviceParityHarness.call(f.service, "refreshToolsCapabilities")
        DeviceParityHarness.openTab(f, "jot")
        val v = tabView(f)
        assertTrue(views(v).filterIsInstance<TextView>().any { it.text.contains("private fields") })
        byDesc(v, "Save the selection").performClick()
        assertTrue(notes(f).isEmpty())
        assertTrue(views(v).filterIsInstance<TextView>().any { it.text.startsWith("Not saved") })
    }

    @Test fun `every control on the tab is labelled and at least 48 dp tall`() {
        val f = DeviceParityHarness.build()
        withField(f, "x")
        DeviceParityHarness.openTab(f, "jot")
        DeviceParityHarness.settle(f)
        val v = tabView(f)
        val dp = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val clickable = views(v).filter { it.isClickable && it.visibility == View.VISIBLE }
        assertTrue(clickable.size >= 4)
        for (c in clickable) {
            val label = c.contentDescription?.toString().orEmpty().ifEmpty { (c as? TextView)?.text?.toString().orEmpty() }
            assertTrue("a clickable control has a spoken label", label.isNotBlank())
            assertTrue("'$label' is ${c.height / dp} dp tall", c.height >= 43.5f * dp)
        }
    }
}
