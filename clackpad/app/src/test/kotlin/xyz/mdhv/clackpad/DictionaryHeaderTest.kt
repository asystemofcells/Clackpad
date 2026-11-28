package xyz.mdhv.clackpad

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The Dictionary header is back arrow, title and Review: no Config | Word pill (the Settings home tiles are the way
 * between sections). Also a smoke test for the wider onCreate rewrite: building the Activity end to end must not crash.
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
    fun `the header has no Config or Word pill`() {
        val controller = Robolectric.buildActivity(DictionaryActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val labels = findAll(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertFalse("no Config segment", labels.contains("Config"))
        assertFalse("no Word segment", labels.contains("Word"))
        assertTrue("the title and Review remain", labels.contains("Dictionary") && labels.contains("Review"))
    }
}
