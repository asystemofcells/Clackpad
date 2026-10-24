package xyz.mdhv.clackpad

import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Jotpad's footprint in Settings: the Notes row beside Dictionary, and the AntV G6 licence notice. Its own class (own JVM
 *  slot) because building SettingsActivity is the heavy part of the suite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JotSettingsTest {

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }

    @Test fun `settings lists Notes beside the Dictionary row and opens the screen`() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        val row = views(root).firstOrNull { it.contentDescription?.toString()?.startsWith("Notes.") == true }
        assertNotNull("Settings home has a Notes row", row)
        row!!.performClick()
        assertEquals(NotesActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `the graph licence notice ships where the app lists licences`() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val m = SettingsActivity::class.java.getDeclaredMethod("g6Notice").also { it.isAccessible = true }
        val notice = m.invoke(a) as String
        assertTrue(notice, notice.startsWith("MIT License") && notice.contains("Alipay.inc"))
    }
}
