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
        assertTrue("Numpad" in titles)
        // group headers are the Settings ones: upper case
        for (t in listOf("Use for", "Style", "Digits typeface", "Period glyph", "Delete glyph", "Haptics")) assertTrue("$t in $titles", t.uppercase() in titles)
        for (k in listOf("scope", "style", "digits", "period", "del", "haptic")) assertTrue(k, all.any { it.tag == "numpad-group:$k" })
        // the glow colour only belongs to Holo
        assertFalse(all.any { it.tag == "numpad-group:glow" })
    }

    @Test fun `the screen is built from the Settings look - car bars, shared palette, a docked preview above the scroll`() {
        prefs.edit().clear().commit()
        val a = open()
        val all = views(root(a))
        val dock = all.first { it.tag == NumpadActivity.TAG_DOCK } as ViewGroup
        val pv = all.first { it.tag == NumpadActivity.TAG_PREVIEW }
        assertTrue("preview sits in the dock", views(dock).contains(pv))
        assertTrue("dock is not inside the scroll", generateSequence(dock.parent) { it.parent }.none { it is android.widget.ScrollView })
        // the preview spans the full window width, like the keyboard's own numpad
        val content = root(a)
        val full = content.width - content.paddingLeft - content.paddingRight
        assertTrue("preview ${pv.width} of $full", pv.width > 0 && Math.abs(full - pv.width) <= full / 20)
        // section headers are the Settings header style
        val header = all.filterIsInstance<TextView>().first { it.text.toString() == "STYLE" }
        assertEquals(SettingsUi.FG, header.currentTextColor)
        // the selected car segment's label is FG, the others SUB
        val on = chip(a, "style", "classic") as ViewGroup; val off = chip(a, "style", "holo") as ViewGroup
        assertEquals(SettingsUi.FG, (on.getChildAt(0) as TextView).currentTextColor)
        assertEquals(SettingsUi.SUB, (off.getChildAt(0) as TextView).currentTextColor)
    }

    @Test fun `Holo shows the glow colours and every pick redraws the preview at once`() {
        prefs.edit().clear().commit()
        val a = open()
        chip(a, "style", "holo").performClick()
        val pv = views(root(a)).first { it.tag == NumpadActivity.TAG_PREVIEW } as NativeNumpadKeypad
        assertTrue(views(root(a)).any { it.tag == "numpad-group:glow" })
        assertTrue(chip(a, "glow", "cyan").isSelected)
        assertEquals(NumpadOptions.glowColor("cyan", null), pv.glowColor)
        chip(a, "glow", "magenta").performClick()
        assertEquals("magenta", NumpadOptions.valueOf(prefs.getString(NumpadOptions.KEY_OPTIONS, null), "glow"))
        assertEquals(NumpadOptions.glowColor("magenta", null), pv.glowColor)
        assertTrue(chip(a, "glow", "magenta").isSelected); assertFalse(chip(a, "glow", "cyan").isSelected)
        prefs.edit().putString("glow_color", "#FF7AB6").commit()
        chip(a, "glow", "accent").performClick()
        assertEquals(0xFFFF7AB6.toInt(), pv.glowColor)
        // custom colours stay a Pro perk: without Pro the dropper changes nothing
        chip(a, "glow", NumpadActivity.CUSTOM).performClick()
        assertEquals("accent", NumpadOptions.valueOf(prefs.getString(NumpadOptions.KEY_OPTIONS, null), "glow"))
        // a stored custom colour shows as the custom chip
        prefs.edit().putString(NumpadOptions.KEY_OPTIONS, NumpadOptions.with(prefs.getString(NumpadOptions.KEY_OPTIONS, null), "glow", "#12AB9F")).commit()
        val b = open()
        assertTrue(chip(b, "glow", NumpadActivity.CUSTOM).isSelected)
        // back to Classic: the glow row goes away
        chip(b, "style", "classic").performClick()
        assertFalse(views(root(b)).any { it.tag == "numpad-group:glow" })
    }

    @Test fun `coming back from Settings with a new accent repaints the accent glow and its chip`() {
        prefs.edit().clear().commit()
        prefs.edit().putString("glow_color", "#FF7AB6").commit()
        val ctl = Robolectric.buildActivity(NumpadActivity::class.java).setup()
        val a = ctl.get()
        chip(a, "style", "holo").performClick()
        chip(a, "glow", "accent").performClick()
        val pv = views(root(a)).first { it.tag == NumpadActivity.TAG_PREVIEW } as NativeNumpadKeypad
        assertEquals(0xFFFF7AB6.toInt(), pv.glowColor)
        // off to Settings, the accent changes, then back
        ctl.pause().stop()
        prefs.edit().putString("glow_color", "#33DD66").commit()
        ctl.restart().start().resume()
        assertEquals(0xFF33DD66.toInt(), pv.glowColor)
        val chipBg = (chip(a, "glow", "accent") as ViewGroup).getChildAt(0).background
        val swatch = android.graphics.Bitmap.createBitmap(40, 40, android.graphics.Bitmap.Config.ARGB_8888)
        chipBg.setBounds(0, 0, 40, 40); chipBg.draw(android.graphics.Canvas(swatch))
        assertEquals(0xFF33DD66.toInt(), swatch.getPixel(20, 20))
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
        assertEquals("""{"style":"holo","digits":"sora","period":"middot","del":"arrow","haptic":"thock","glow":"cyan"}""", json)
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
