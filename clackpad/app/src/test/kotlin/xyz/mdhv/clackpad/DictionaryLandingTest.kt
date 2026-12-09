package xyz.mdhv.clackpad

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * R5-6 — cleaning up the Dictionary app's Word tab per the user's own report
 * (feedback5 item 6 + item 5's first sentence, referencing feedback5/v1_sheet.png,
 * the reference Japanese-vocab app): every card/box on the landing screen comes
 * off (stats, the WORDBOOK header, the empty-Wordbook illustration card), the
 * ambient word field defaults to sparse individual DRIFT rather than MATRIX
 * columns, and the drifting words are visible straight through the landing
 * content instead of being walled off behind opaque per-row backgrounds.
 *
 * This supersedes the item11 version of this file, which asserted the exact
 * opposite (that these rows DID sit on opaque cards) -- that was the correct
 * fix for the bug on file at the time (the ambient field bleeding through
 * gaps around unbacked rows); the user's later report asks for that
 * bleed-through instead, hence the reversal here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryLandingTest {

    // Wordbook caches a process-wide DB; clear leftovers from other tests (e.g. WordbookStatsTest).
    @Before fun clearWordbook() {
        Wordbook.clear(RuntimeEnvironment.getApplication())
    }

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
    fun `the Dictionary landing defaults to DRIFT, not MATRIX columns`() {
        // R5-6: "default to sparse, slow, individual drifting words tuned to
        // the reference (no Matrix columns by default)" -- KbConfig's own
        // dictLandingFx() default flipped from "matrix" to "drift"; this
        // locks in the end-to-end result on a fresh install (no stored pref).
        val activity = buildLaidOutActivity()
        val driftView = activity.wordDriftViewForTest()!!
        assertEquals(WordDriftView.Mode.DRIFT, driftView.mode)
    }

    @Test
    fun `the WORDBOOK header row has no card background`() {
        val activity = buildLaidOutActivity()
        val header = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "WORDBOOK" }
        assertNotNull("expected a WORDBOOK header label", header)
        assertFalse("WORDBOOK is a plain label now -- no bounding box behind it",
            hasCardAncestor(header!!))
    }

    @Test
    fun `the empty-Wordbook state is one dim line -- no card and no illustration`() {
        val activity = buildLaidOutActivity()
        val caption = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString().startsWith("Nothing looked up yet") }
        assertNotNull("expected the empty-Wordbook invitation copy", caption)
        assertFalse("the empty state must not sit on an opaque card",
            hasCardAncestor(caption!!))
        assertTrue("the empty state must be a bare TextView, not a wrapping container",
            caption.parent === activity.resultsHolderForTest())
        val illustrations = findAll(activity.resultsHolderForTest()).filterIsInstance<ImageView>()
        assertTrue("expected no illustration anywhere in the landing content", illustrations.isEmpty())
    }

    @Test
    fun `the empty-Wordbook state no longer carries a second decorative-caption line`() {
        // R5-6: "empty state as one dim line" -- the old second line
        // explaining the field is decorative is gone along with the card
        // that used to hold it; the fix to the underlying MATRIX rendering
        // bug (default now DRIFT) is what actually addressed the user's
        // confusion, not this caption.
        val activity = buildLaidOutActivity()
        val note = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString().contains("drifting behind this screen") }
        assertNull("expected no second caption line in the empty-Wordbook state", note)
    }

    @Test
    fun `the stats strip has no bounding box but does separate its three columns with a rule`() {
        val activity = buildLaidOutActivity()
        val learned = findAll(activity.window.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "LEARNED" }
        assertNotNull("expected a LEARNED stat label", learned)
        assertFalse("the stats strip must not sit on an opaque card",
            hasCardAncestor(learned!!))

        // TextView -> column (LinearLayout) -> row (the stats strip itself).
        val row = learned.parent?.parent as? LinearLayout
        assertNotNull("expected the LEARNED label's grandparent to be the stats row", row)
        assertEquals("expected exactly three plain columns (LEARNED / IN WORDBOOK / DUE)", 3, row!!.childCount)
        assertEquals("expected a vertical rule between columns, not a bounding box",
            LinearLayout.SHOW_DIVIDER_MIDDLE, row.showDividers)
        assertNotNull("expected a divider drawable backing the vertical rules", row.dividerDrawable)
    }
}
