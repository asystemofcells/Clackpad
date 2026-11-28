package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Settings > About after the asystemofcells rebrand: the house card, contact, links, the licence
 * entry, all through the real SettingsActivity.buildAbout (same reflection seam as
 * [SettingsAboutVersionBuildTest]). Its own class: building SettingsActivity is the heavy part.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
class AboutScreenTest {

    private fun about(): Pair<SettingsActivity, LinearLayout> {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_about_screen_test", Context.MODE_PRIVATE)
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(activity, prefs)
        val holder = LinearLayout(activity)
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, holder)
        SettingsActivity::class.java.getDeclaredMethod("buildAbout", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, activity.resources.displayMetrics.density)
        return activity to holder
    }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }
    private fun byDesc(root: View, start: String) = views(root).first { it.contentDescription?.toString()?.startsWith(start) == true }

    @Test fun `the hero reads as part of the house`() {
        val (_, root) = about()
        val t = texts(root)
        assertTrue(t.contains("Clackpad"))
        assertTrue(t.contains("DAILY CELL"))
        assertTrue(t.any { it == "  by ${HouseBrand.NAME}" })
        assertTrue(t.any { it.startsWith("Version ") })
    }

    @Test fun `the house card names the house and opens the whole list`() {
        val (a, root) = about()
        val t = texts(root)
        assertTrue(t.contains(HouseBrand.NAME))
        assertTrue(t.contains(HouseBrand.TAGLINE))
        assertTrue(t.contains(HouseBrand.STEM_LINE))
        val entry = byDesc(root, "The whole house, 15 apps")
        entry.performClick()
        assertEquals(SuiteActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `contact and links point at asystemofcells`() {
        val (a, root) = about()
        assertTrue(texts(root).any { it.contains(HouseBrand.SUPPORT_EMAIL) })
        byDesc(root, "Email ${HouseBrand.SUPPORT_EMAIL}").performClick()
        assertEquals("mailto:${HouseBrand.SUPPORT_EMAIL}", shadowOf(a).nextStartedActivity.data.toString())
        byDesc(root, "Open the privacy policy").performClick()
        assertEquals(HouseBrand.PRIVACY_URL, shadowOf(a).nextStartedActivity.data.toString())
        byDesc(root, "Open the Clackpad terms of service").performClick()
        assertEquals(HouseBrand.TERMS_URL, shadowOf(a).nextStartedActivity.data.toString())
        byDesc(root, "Open the Clackpad page").performClick()
        assertEquals(HouseBrand.CLACKPAD_URL, shadowOf(a).nextStartedActivity.data.toString())
        byDesc(root, "Open the ${HouseBrand.NAME} contact page").performClick()
        assertEquals(HouseBrand.CONTACT_URL, shadowOf(a).nextStartedActivity.data.toString())
        byDesc(root, "Tip Jar").performClick()
        assertEquals(HouseBrand.TIP_JAR_URL, shadowOf(a).nextStartedActivity.data.toString())
        assertFalse(texts(root).any { it.contains("mdhv", ignoreCase = true) })
    }

    @Test fun `the old inline licence blocks are gone, one entry opens the list`() {
        val (a, root) = about()
        val t = texts(root)
        assertFalse("no licence paragraph on About", t.any { it.contains("Permission is hereby granted") || it.contains("WordNet Release 3.0") })
        assertTrue(t.any { it.startsWith("Licences & attribution  ·  ${LicenceCatalog.all.size} components") })
        byDesc(root, "Licences and attribution").performClick()
        assertEquals(LicencesActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `every About control added by the house sections is named and 48 dp`() {
        val (a, root) = about()
        val min = 48 * a.resources.displayMetrics.density
        val mine = listOf("Email ", "Open ", "Tip Jar", "The whole house", "Licences and attribution")
        val houseControls = views(root).filter { v -> v.isClickable && mine.any { v.contentDescription?.toString()?.startsWith(it) == true } }
        assertEquals(10, houseControls.size)   // the Terms of service row is the tenth
        for (c in houseControls) assertTrue("${c.contentDescription}: ${c.minimumHeight}px", c.minimumHeight >= min)
    }
}
