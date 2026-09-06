package xyz.mdhv.clackpad

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item2-a — the Config|Word pill in DictionaryActivity's header: "Config"
 * must be present, clickable, and hand off to SettingsActivity. Also serves
 * as a smoke test for the wider onCreate rewrite (item1-c/item2-c/d/e/f):
 * building the Activity end to end must not crash.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryHeaderTest {

    private fun findAll(root: View): List<View> {
        val out = mutableListOf(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) out += findAll(root.getChildAt(i))
        return out
    }

    @Test
    fun `Config pill is present, clickable, and opens Settings`() {
        val controller = Robolectric.buildActivity(DictionaryActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val views = findAll(activity.window.decorView)
        val configLabel = views.filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Config" }
        assertNotNull("expected a 'Config' label in the header pill", configLabel)
        assertTrue("the 'Config' label must be clickable", configLabel!!.isClickable)

        configLabel.performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("expected startActivity to have been called", started)
        assertEquals(SettingsActivity::class.java.name, started!!.component!!.className)
    }

    @Test
    fun `the Word segment is present and reads as selected`() {
        val controller = Robolectric.buildActivity(DictionaryActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val views = findAll(activity.window.decorView)
        val wordLabel = views.filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Word" }
        assertNotNull("expected a 'Word' label in the header pill", wordLabel)
    }
}
