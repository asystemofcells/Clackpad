package xyz.mdhv.clackpad

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item11 — the empty-Wordbook landing state must stay on TOP of the ambient
 * word backdrop (z-order was already correct; see DictionaryActivity.kt's
 * own onCreate comments) AND must actually read clearly over it: every real-
 * content row gets an opaque card background, and wordDriftView.avoidRect
 * reserves the illustration/caption's own band so neither DRIFT nor MATRIX
 * seeds or draws a word on top of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryLandingTest {

    private fun findAll(root: View): List<View> {
        val out = mutableListOf(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) out += findAll(root.getChildAt(i))
        return out
    }

    // Same convention as WordDriftTest's attachAndLayout: let the real
    // window's own attach-triggered traversal settle first (idle), THEN
    // force a known, generous size so nothing downstream measures to 0x0.
    private fun buildLaidOutActivity(): DictionaryActivity {
        val controller = Robolectric.buildActivity(DictionaryActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 1920)
        return activity
    }

    /** Walks up from [start] until it finds a view with an opaque
     *  [GradientDrawable] background, or returns false if it reaches the
     *  root without finding one. */
    private fun hasCardAncestor(start: View): Boolean {
        var v: View? = start
        while (v != null) {
            if (v.background is GradientDrawable) return true
            v = v.parent as? View
        }
        return false
    }

    @Test
    fun `wordDriftView is still the background child and scroll the foreground child`() {
        val activity = buildLaidOutActivity()
        val driftView = activity.wordDriftViewForTest()!!
        val stage = driftView.parent as ViewGroup
        // The fix keeps this add-order exactly as it already was -- see
        // DictionaryActivity.kt onCreate's own comment on why it was
        // correct to begin with; this test just locks it in.
        assertTrue("wordDriftView must be the first (background) child of stage", stage.getChildAt(0) === driftView)
        assertTrue("the ScrollView must be the last (foreground) child of stage",
            stage.getChildAt(stage.childCount - 1) is ScrollView)
    }

    @Test
    fun `the empty-Wordbook landing state reserves a non-empty avoidRect for wordDriftView`() {
        val activity = buildLaidOutActivity()
        val driftView = activity.wordDriftViewForTest()!!
        val rect = driftView.avoidRect
        assertNotNull("expected the landing state to set a no-seed/no-draw band", rect)
        assertTrue("avoidRect must have positive width", rect!!.width() > 0f)
        assertTrue("avoidRect must have positive height", rect.height() > 0f)
    }

    @Test
    fun `the WORDBOOK header row has an opaque card background`() {
        val activity = buildLaidOutActivity()
        val header = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "WORDBOOK" }
        assertNotNull("expected a WORDBOOK header label", header)
        assertTrue("expected the WORDBOOK header row to sit on an opaque card, not bare background",
            hasCardAncestor(header!!))
    }

    @Test
    fun `the empty-Wordbook illustration card has an opaque background`() {
        val activity = buildLaidOutActivity()
        val caption = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString().startsWith("Nothing looked up yet") }
        assertNotNull("expected the empty-Wordbook invitation copy", caption)
        assertTrue("expected the empty-state wrap to sit on an opaque card, not bare background",
            hasCardAncestor(caption!!))
    }

    @Test
    fun `the stats strip has an opaque card background`() {
        val activity = buildLaidOutActivity()
        val learned = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "LEARNED" }
        assertNotNull("expected a LEARNED stat label", learned)
        assertTrue("expected the stats strip to sit on an opaque card, not bare background",
            hasCardAncestor(learned!!))
    }

    @Test
    fun `the landing-state caption names what the drifting words actually are`() {
        val activity = buildLaidOutActivity()
        val note = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString().contains("drifting behind this screen") }
        assertNotNull("expected an honest caption for the ambient word backdrop", note)
        // A fresh Wordbook has zero saved lookups, so this can only ever be
        // the WORD_POOL (decorative) phrasing -- see configureDriftView()'s
        // >=8-entry threshold for the personalized variant.
        assertTrue("expected the decorative phrasing for a fresh/empty Wordbook",
            note!!.text.toString().contains("decorative"))
    }
}
