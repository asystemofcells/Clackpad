package xyz.mdhv.clackpad

import android.content.Intent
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

/**
 * The House screen: smoke, grouping on screen, tap-through to the browser, and accessibility
 * (every card named, every control at least 48 dp). Phone density so dp thresholds are real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
class SuiteScreenTest {

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }

    private fun open() = Robolectric.buildActivity(SuiteActivity::class.java).setup().get()
    private fun root(a: SuiteActivity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun texts(a: SuiteActivity) = views(root(a)).filterIsInstance<TextView>().map { it.text.toString() }

    private fun cards(a: SuiteActivity): List<View> =
        views(root(a)).filter { it.isClickable && it.contentDescription?.contains(" in your browser") == true && it.contentDescription!!.contains(". ") }

    @Test fun `the screen shows the four cell types in the site's order`() {
        val a = open()
        val t = texts(a)
        val idx = listOf("DAILY CELLS", "AMBIENT CELLS", "MAKER CELLS", "CONNECTIVE TISSUE").map { t.indexOf(it) }
        assertTrue("every cell type heading is on screen: $idx", idx.all { it >= 0 })
        assertEquals("in order", idx.sorted(), idx)
        assertTrue(t.contains(HouseBrand.NAME))
        assertTrue(t.contains(HouseBrand.TAGLINE))
        assertTrue(t.contains(HouseBrand.STEM_LINE))
    }

    @Test fun `every app has a card, in roster order`() {
        val a = open()
        val suite = SuiteData.load(a)
        val cs = cards(a)
        assertEquals(suite.apps.size, cs.size)
        val names = suite.groups.flatMap { suite.appsIn(it.id) }.map { it.name }
        cs.forEachIndexed { i, c ->
            assertTrue("card $i should be ${names[i]}: ${c.contentDescription}", c.contentDescription.toString().startsWith(names[i]))
        }
    }

    @Test fun `statuses and the store row come from the data`() {
        val a = open()
        val t = texts(a)
        assertTrue(t.contains("BETA")); assertTrue(t.contains("SOON")); assertTrue(t.contains("LIVE"))
        assertTrue("this app is marked", t.contains("THIS APP"))
        assertTrue("store row label", t.contains("Google Play"))
        assertTrue(t.any { it == " · Beta" })
        assertTrue(t.any { it == " · Not yet" })
    }

    @Test fun `only Clackpad's own card shows an age rating, as the data records`() {
        val a = open()
        assertFalse(texts(a).any { it.contains("★") })
        val rated = cards(a).filter { it.contentDescription.toString().contains("Rated for") }
        assertEquals("exactly one card carries an age rating", 1, rated.size)
        assertTrue(rated.single().contentDescription.toString().startsWith("Clackpad"))
        assertTrue(rated.single().contentDescription.toString().contains("Rated for ages 3 and over"))
    }

    @Test fun `the list is dated and the placeholders are admitted`() {
        val a = open()
        val footer = texts(a).first { it.startsWith("List as of ") }
        assertTrue(footer, footer.contains(SuiteData.load(a).fetched))
        assertTrue(footer, footer.contains("never fetched"))
        assertTrue(footer, footer.contains("placeholders"))
    }

    @Test fun `tapping a card hands that app's page to the browser`() {
        val a = open()
        val suite = SuiteData.load(a)
        val nooz = cards(a).first { it.contentDescription.toString().startsWith("Nooz") }
        nooz.performClick()
        val i = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals(suite.apps.first { it.id == "nooz" }.url, i.data.toString())
        // an app on its own domain opens that domain
        cards(a).first { it.contentDescription.toString().startsWith("Animalcules") }.performClick()
        assertEquals("https://animalcules.app", shadowOf(a).nextStartedActivity.data.toString())
    }

    @Test fun `the visit row opens the house home page`() {
        val a = open()
        val visit = views(root(a)).first { it.contentDescription?.toString()?.startsWith("Visit ") == true }
        visit.performClick()
        assertEquals(HouseBrand.SITE, shadowOf(a).nextStartedActivity.data.toString())
    }

    @Test fun `every control is named and at least 48 dp`() {
        val a = open()
        val min = 48 * a.resources.displayMetrics.density
        val controls = views(root(a)).filter { it.isClickable }
        assertTrue(controls.size >= 16)  // 15 cards + back + visit
        for (c in controls) {
            assertTrue("clickable without a name: $c", !c.contentDescription.isNullOrBlank())
            assertTrue("${c.contentDescription} is ${c.minimumHeight}px tall, under 48 dp", c.minimumHeight >= min)
        }
    }

    @Test fun `the back chevron finishes the screen`() {
        val a = open()
        views(root(a)).first { it.contentDescription == "Back" }.performClick()
        assertTrue(a.isFinishing)
    }

    @Test fun `logo tiles are placeholders with readable letters`() {
        val a = open()
        val suite = SuiteData.load(a)
        for (app in suite.apps.filter { it.id !in setOf("clackpad", "animalcules") }) {
            val c = SuiteViews.contrast(app.accent, SuiteViews.onAccent(app.accent))
            assertTrue("${app.name}: monogram contrast ${"%.2f".format(c)}", c >= 3.0)
        }
        assertNotNull(a.resources.getIdentifier("ic_house_mark", "drawable", a.packageName).takeIf { it != 0 })
    }
}
