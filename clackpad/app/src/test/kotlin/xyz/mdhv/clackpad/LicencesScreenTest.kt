package xyz.mdhv.clackpad

import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The compact Licences list: one row per component under collapsible group headers, no
 * paragraphs on the list, the full text one tap away in a sheet, rows at least 48 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
class LicencesScreenTest {

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }

    private fun open() = Robolectric.buildActivity(LicencesActivity::class.java).setup().get()
    private fun root(a: LicencesActivity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun rows(a: LicencesActivity) =
        views(root(a)).filter { it.isClickable && it.contentDescription?.contains("Opens the full licence text") == true }
    private fun headers(a: LicencesActivity) =
        views(root(a)).filter { it.isClickable && it.contentDescription?.contains(" components, ") == true }

    @Test fun `one row per component, grouped under six headers`() {
        val a = open()
        assertEquals(LicenceCatalog.all.size, rows(a).size)
        assertEquals(LicenceGroup.values().map { it.title }, headers(a).map { it.contentDescription.toString().substringBefore(",") })
        val titles = views(root(a)).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(titles.contains("${LicenceCatalog.all.size} components"))
    }

    @Test fun `each row shows name, tag and purpose, and no paragraph appears on the list`() {
        val a = open()
        val texts = views(root(a)).filterIsInstance<TextView>().map { it.text.toString() }
        for (c in LicenceCatalog.all) {
            assertTrue("${c.name} listed", texts.contains(c.name))
            assertTrue("${c.id} tag listed", texts.contains(c.tag))
            assertTrue("${c.id} purpose listed", texts.contains(c.whatFor))
        }
        assertTrue("a long text on the list screen: ${texts.maxByOrNull { it.length }}", texts.all { it.length <= 70 })
    }

    @Test fun `tapping a row opens the full required text in a sheet`() {
        val a = open()
        val wordnet = rows(a).first { it.contentDescription.toString().startsWith("WordNet 3.0") }
        wordnet.performClick()
        val dlg: Dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dlg); assertTrue(dlg.isShowing)
        val sheetTexts = views(dlg.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(sheetTexts.contains("WordNet 3.0"))
        val full = sheetTexts.first { it.startsWith("WordNet Release 3.0") }
        assertTrue(full.contains("The name of Princeton University or Princeton may not be used in"))
        assertTrue(full.contains("Copyright 2006 by Princeton University"))
    }

    @Test fun `every row opens a non-empty sheet`() {
        val a = open()
        for (c in LicenceCatalog.all) {
            a.showText(c)
            val dlg = ShadowDialog.getLatestDialog()
            val body = views(dlg.window!!.decorView).filterIsInstance<TextView>().maxByOrNull { it.text.length }!!.text.toString()
            assertTrue("${c.id}: sheet text empty", body.length >= 80)
            assertFalse("${c.id}: fell back to the error text", body.startsWith("The full text could not be read"))
        }
    }

    @Test fun `the sheet offers the project page and closes`() {
        val a = open()
        val c = LicenceCatalog.all.first { it.id == "antv-g6" }
        a.showText(c)
        val dlg = ShadowDialog.getLatestDialog()
        val all = views(dlg.window!!.decorView)
        val min = 48 * a.resources.displayMetrics.density
        val open = all.first { it.contentDescription?.toString()?.startsWith("Open the AntV G6 page") == true }
        val close = all.first { it.contentDescription == "Close" }
        assertTrue(open.minimumHeight >= min && close.minimumHeight >= min)
        open.performClick()
        assertEquals(c.url, shadowOf(a).nextStartedActivity.data.toString())
        close.performClick()
        assertFalse(dlg.isShowing)
    }

    @Test fun `a group header collapses and expands its rows`() {
        val a = open()
        val total = rows(a).size
        val fonts = headers(a).first { it.contentDescription.toString().startsWith("Fonts") }
        fonts.performClick()
        assertEquals(total - LicenceCatalog.inGroup(LicenceGroup.FONTS).size, rows(a).size)
        val again = headers(a).first { it.contentDescription.toString().startsWith("Fonts") }
        assertTrue(again.contentDescription.toString().endsWith("collapsed"))
        again.performClick()
        assertEquals(total, rows(a).size)
    }

    @Test fun `rows and headers are named and at least 48 dp`() {
        val a = open()
        val min = 48 * a.resources.displayMetrics.density
        for (v in views(root(a)).filter { it.isClickable }) {
            assertTrue("unnamed control $v", !v.contentDescription.isNullOrBlank())
            assertTrue("${v.contentDescription}: ${v.minimumHeight}px < 48 dp", v.minimumHeight >= min)
        }
        for (r in rows(a)) assertTrue("row under 56 dp", r.minimumHeight >= 56 * a.resources.displayMetrics.density)
    }
}
