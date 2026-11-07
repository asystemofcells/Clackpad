package xyz.mdhv.clackpad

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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Numpad section: its choices write the validated prefs, the live preview follows, no prose, 48dp targets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NumpadActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun open() = Robolectric.buildActivity(NumpadActivity::class.java).setup().get()
    private fun root(a: NumpadActivity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun chip(a: NumpadActivity, key: String, id: String) =
        views(root(a)).first { it.tag == NumpadActivity.TAG_CHIP + key + ":" + id }

    @Test fun `it has the six groups, a live preview and the section title`() {
        prefs.edit().clear().commit()
        val a = open()
        val all = views(root(a))
        assertNotNull(all.firstOrNull { it.tag == NumpadActivity.TAG_PREVIEW } as? NativeNumpadKeypad)
        val titles = all.filterIsInstance<TextView>().map { it.text.toString() }
        for (t in listOf("Numpad", "Use for", "Style", "Digits typeface", "Period glyph", "Delete glyph", "Haptics")) assertTrue("$t in $titles", t in titles)
        for (k in listOf("scope", "style", "digits", "period", "del", "haptic")) assertTrue(k, all.any { it.tag == "numpad-group:$k" })
    }

    @Test fun `defaults are payment apps only, classic, arimo, period, outline, click`() {
        prefs.edit().clear().commit()
        val a = open()
        for ((k, v) in listOf("scope" to "payment", "style" to "classic", "digits" to "arimo", "period" to "period", "del" to "outline", "haptic" to "click"))
            assertTrue("$k=$v selected", chip(a, k, v).isSelected)
    }

    @Test fun `picking a choice writes the validated prefs and moves the preview`() {
        prefs.edit().clear().commit()
        val a = open()
        chip(a, "style", "holo").performClick()
        chip(a, "digits", "sora").performClick()
        chip(a, "period", "middot").performClick()
        chip(a, "del", "arrow").performClick()
        chip(a, "haptic", "thock").performClick()
        chip(a, "scope", "all").performClick()
        val json = prefs.getString(NumpadOptions.KEY_OPTIONS, null)
        assertEquals("""{"style":"holo","digits":"sora","period":"middot","del":"arrow","haptic":"thock"}""", json)
        assertEquals("all", prefs.getString(NumpadOptions.KEY_SCOPE, null))
        assertTrue(chip(a, "style", "holo").isSelected); assertFalse(chip(a, "style", "classic").isSelected)
        val pv = views(root(a)).first { it.tag == NumpadActivity.TAG_PREVIEW } as NativeNumpadKeypad
        assertEquals("holo", pv.style)
    }

    @Test fun `stored garbage shows the defaults rather than crashing`() {
        prefs.edit().putString(NumpadOptions.KEY_OPTIONS, "{{{").putString(NumpadOptions.KEY_SCOPE, "x").commit()
        val a = open()
        assertTrue(chip(a, "style", "classic").isSelected)
        assertTrue(chip(a, "scope", "payment").isSelected)
    }

    @Test fun `every choice is at least 48dp, labelled, and there is no prose`() {
        prefs.edit().clear().commit()
        val a = open()
        val dp = app.resources.displayMetrics.density
        for (c in views(root(a)).filter { (it.tag as? String)?.startsWith(NumpadActivity.TAG_CHIP) == true }) {
            assertTrue("${c.tag} clickable", c.isClickable && c.isFocusable)
            assertTrue("${c.tag} labelled", !c.contentDescription.isNullOrBlank())
            val h = if (c.minimumHeight > 0) c.minimumHeight else (c as? TextView)?.minHeight ?: 0
            assertTrue("${c.tag} min height ${h / dp}dp", h >= 48 * dp - 1)
        }
        for (t in views(root(a)).filterIsInstance<TextView>()) assertTrue("no sentences: '${t.text}'", t.text.length <= 40 && t.text.split(" ").count { it.isNotBlank() } <= 5)
    }

    @Test fun `the back arrow closes the screen`() {
        val a = open()
        val back = views(root(a)).first { it.contentDescription == a.getString(R.string.s_back) }
        back.performClick()
        assertTrue(a.isFinishing)
    }
}
