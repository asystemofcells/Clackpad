package xyz.mdhv.clackpad

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The section tab strip must not move when the user switches sections: on all six screens, measured at one fixed width, every
 * tab sits at the same x with the same width, and the strip itself starts at the same place. Switching plays no window animation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SectionTabsLayoutTest {

    private val app get() = RuntimeEnvironment.getApplication()

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }

    private val screens: List<Pair<SectionTabs.Section, Class<out Activity>>> = listOf(
        SectionTabs.Section.CUSTOMIZATION to SettingsActivity::class.java,
        SectionTabs.Section.DICTIONARY to DictionaryActivity::class.java,
        SectionTabs.Section.ANALYTICS to AnalyticsActivity::class.java,
        SectionTabs.Section.NOTES to NotesActivity::class.java,
        SectionTabs.Section.EXTENSIONS to ExtensionsActivity::class.java,
        SectionTabs.Section.NUMPAD to NumpadActivity::class.java,
    )

    /** x and y of [v] relative to [anc], summed through the parents (no window needed). */
    private fun offset(v: View, anc: View): Pair<Int, Int> {
        var x = 0; var y = 0; var c: View = v
        while (c !== anc) { x += c.left; y += c.top; c = c.parent as View }
        return x to y
    }

    private data class Geometry(val stripX: Int, val stripY: Int, val stripW: Int, val tabs: List<Pair<Int, Int>>, val selected: String, val label: String)

    private fun measure(cls: Class<out Activity>): Geometry {
        val a = Robolectric.buildActivity(cls).setup().get()
        ShadowLooper.idleMainLooper()
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        val root = content.getChildAt(0)
        val dp = app.resources.displayMetrics.density
        val w = (360 * dp).toInt(); val h = (780 * dp).toInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val all = views(root)
        val strips = all.filter { it.tag == SectionTabs.TAG_STRIP }
        assertEquals("${cls.simpleName}: one section strip", 1, strips.size)
        val strip = strips[0]
        assertEquals("${cls.simpleName}: the strip is visible", View.VISIBLE, strip.visibility)
        val tiles = all.filter { (it.tag as? String)?.startsWith("section-tile:") == true }
        assertEquals(6, tiles.size)
        val (sx, sy) = offset(strip, root)
        val sel = tiles.single { it.contentDescription.toString().endsWith("selected") }
        val label = all.single { it.tag == SectionTabs.TAG_LABEL } as TextView
        return Geometry(sx, sy, strip.width, tiles.map { offset(it, root).first to it.width }, sel.tag as String, label.text.toString())
    }

    @Test fun `every tab sits at the same place and width on all six screens`() {
        val dp = app.resources.displayMetrics.density
        val geos = screens.map { (s, cls) -> Triple(s, cls, measure(cls)) }
        val ref = geos.first().third
        for (t in ref.tabs) assertTrue("a tab is at least 44dp wide: ${t.second / dp}", t.second >= 44 * dp - 1)
        assertTrue("all six tabs share the row equally: ${ref.tabs}", ref.tabs.maxOf { it.second } - ref.tabs.minOf { it.second } <= 1)
        for ((s, cls, g) in geos) {
            assertEquals("${cls.simpleName}: the selected tab is its own section", "section-tile:" + s.tag, g.selected)
            assertEquals("${cls.simpleName}: the label names the selected section", app.getString(s.titleRes), g.label)
            assertEquals("${cls.simpleName}: strip x", ref.stripX, g.stripX)
            assertEquals("${cls.simpleName}: strip y", ref.stripY, g.stripY)
            assertEquals("${cls.simpleName}: strip width", ref.stripW, g.stripW)
            assertEquals("${cls.simpleName}: tab x positions and widths", ref.tabs, g.tabs)
        }
    }

    @Test fun `switching sections plays no window animation`() {
        val a = Robolectric.buildActivity(NumpadActivity::class.java).setup().get()
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        views(content).first { it.tag == "section-tile:Notes" }.performClick()
        assertEquals(NotesActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        assertTrue(a.isFinishing)
        assertEquals(0, shadowOf(a).pendingTransitionEnterAnimationResourceId)
        assertEquals(0, shadowOf(a).pendingTransitionExitAnimationResourceId)

        val s = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        views(s.findViewById(android.R.id.content)).first { it.tag == "section-tile:Numpad" }.performClick()
        assertEquals(NumpadActivity::class.java.name, shadowOf(s).nextStartedActivity.component!!.className)
        assertEquals(0, shadowOf(s).pendingTransitionEnterAnimationResourceId)
        assertEquals(0, shadowOf(s).pendingTransitionExitAnimationResourceId)
    }
}
