package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Behavioural coverage for [WordDriftView] -- item1-b (cold-open animates),
 * item1-g (no per-frame allocation / pause on reduced motion), item1-x2
 * (a re-layout re-fits rather than restarting the scene), and item1-x3
 * (word source is a per-host opt-in, never a mode-wide default).
 *
 * No pixels are asserted here -- see [ToolsTabDefineRenderTest] and
 * [DictionaryLandingRenderTest] for the gated render coverage.
 */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [34])
class WordDriftTest {

    // ValueAnimator.setDurationScale(float) is a @TestApi -- present at
    // runtime (Robolectric's android-all jar) but not in the compile-time
    // SDK stub, so it's invoked reflectively rather than directly.
    private fun setAnimatorDurationScale(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
            .invoke(null, scale)
    }

    @After
    fun restoreAnimatorScale() {
        setAnimatorDurationScale(1f)
    }

    /** Attaches [view] to a real, resumed Activity's decor view, mirroring
     *  the shape the item1-b fix spec calls for: setup() alone does NOT run
     *  a layout traversal, so onSizeChanged never fires without an explicit
     *  measure/layout pass on the decor view. */
    // Kept as a field so a test can re-measure/layout it later (item1-x2's
    // resize case) without hunting the view tree again.
    private lateinit var container: ViewGroup

    private fun attachAndLayout(view: View, w: Int = 1080, h: Int = 1920): Activity {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        container = android.widget.FrameLayout(activity)
        container.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // setContentView attaches `container` (and so `view`) to the real
        // window -- required for isShown()/windowVisibility to be true.
        // Measuring/laying out `container` itself directly (rather than
        // trusting the decor's own internal chrome to propagate an exact
        // size down to an arbitrary added child) is what actually gives
        // [view] the deterministic w x h this test asks for.
        activity.setContentView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Let the real window's OWN attach-triggered traversal (sized to
        // Robolectric's small default display) settle first...
        ShadowLooper.idleMainLooper()
        // ...THEN force our explicit size. measure()/layout() run
        // synchronously, so no further idling is needed here -- idling
        // again would let a newly-queued ViewRootImpl traversal (still
        // sized to the real default display) silently override this.
        layoutContainer(w, h)
        return activity
    }

    private fun layoutContainer(w: Int, h: Int) {
        container.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        container.layout(0, 0, w, h)
    }

    @Test
    fun `cold open animates immediately -- resume before layout still starts once seeded`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        // The real host calls resume() in onResume(), which typically fires
        // BEFORE the first layout pass -- this is exactly the ordering bug
        // item1-b fixes.
        view.resume()
        attachAndLayout(view)
        assertTrue("expected the field to be animating once seeded", view.isAnimatingForTest())
    }

    @Test
    fun `reduced motion keeps the composition still instead of animating`() {
        setAnimatorDurationScale(0f)
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        view.resume()
        attachAndLayout(view)
        assertFalse("reduced motion must not animate", view.isAnimatingForTest())
    }

    @Test
    fun `a hidden host view never starts animating`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx).apply { visibility = View.GONE }
        view.resume()
        attachAndLayout(view)
        assertFalse("a GONE view must not animate behind the scenes", view.isAnimatingForTest())
    }

    @Test
    fun `a resize re-fits the existing scene instead of reseeding it`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        attachAndLayout(view, w = 1080, h = 1920)
        val before = view.itemsSnapshotForTest()

        // Re-layout at a slightly different height (e.g. the IME opening
        // over part of the screen) -- item1-x2 says this must NOT reseed.
        layoutContainer(1080, 1500)
        val after = view.itemsSnapshotForTest()

        assertEquals("re-fit must keep the same words/depths, not roll new ones", before.map { it.first }, after.map { it.first })
    }

    @Test
    fun `a fresh view at a given size does seed`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        assertEquals(0, view.itemCountForTest())
        attachAndLayout(view)
        assertTrue(view.itemCountForTest() > 0)
    }

    @Test
    fun `wordSource defaults to WORD_POOL and is a per-host opt-in`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        assertEquals(WordDriftView.WORD_POOL, view.wordSource)

        val custom = listOf("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel")
        view.wordSource = custom
        attachAndLayout(view)
        val words = view.itemsSnapshotForTest().map { it.first }.filter { it.isNotEmpty() }
        assertTrue("expected only the custom source's words to appear", words.all { it in custom })
    }

    @Test
    fun `an empty wordSource falls back to WORD_POOL rather than crashing`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        view.wordSource = emptyList()
        assertEquals(WordDriftView.WORD_POOL, view.wordSource)
    }

    @Test
    fun `MATRIX mode seeds columns, not the DRIFT item pool`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx).apply { mode = WordDriftView.Mode.MATRIX; matrixColW = 100f }
        attachAndLayout(view, w = 1000, h = 1000)
        // columnCount(1000, 100) == 10 -- see WordRainMathTest.
        assertEquals(10, view.itemCountForTest())
    }

    @Test
    fun `typeface defaults to monospace and is settable to plain for non-Latin hosts`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        assertEquals(android.graphics.Typeface.MONOSPACE, view.typeface)
        view.typeface = android.graphics.Typeface.DEFAULT
        assertEquals(android.graphics.Typeface.DEFAULT, view.typeface)
    }

    // ── item13: speedMultiplier ───────────────────────────────────────────

    @Test
    fun `speedMultiplier defaults to 1x`() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals(1f, WordDriftView(ctx).speedMultiplier)
    }

    @Test
    fun `speedMultiplier clamps to the documented band regardless of what's assigned`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)

        view.speedMultiplier = 999f
        assertEquals(WordDriftView.SPEED_MULT_MAX, view.speedMultiplier)

        view.speedMultiplier = -999f
        assertEquals(WordDriftView.SPEED_MULT_MIN, view.speedMultiplier)

        view.speedMultiplier = 1.5f
        assertEquals(1.5f, view.speedMultiplier)
    }

    // ── R5-6: sparse, slow DRIFT tuned to the reference ─────────────────────

    @Test
    fun `DRIFT's default pool is sparse -- a handful of items, not a crowd`() {
        // "default to sparse, slow, individual drifting words tuned to the
        // reference (no Matrix columns by default)" -- the user's own words,
        // against feedback5/v1_sheet.png (a handful of individual words
        // adrift across the whole screen at once, never a crowd).
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        assertEquals(WordDriftView.Mode.DRIFT, view.mode)
        assertTrue("expected a sparse default pool (<= 6 concurrent items)", view.pool <= 6)
        attachAndLayout(view)
        assertEquals("itemCountForTest() must match the sparse pool size", view.pool, view.itemCountForTest())
    }

    @Test
    fun `DRIFT's default speed band is slower than the pre-R5-6 numbers`() {
        val ctx = RuntimeEnvironment.getApplication()
        val view = WordDriftView(ctx)
        // Pre-R5-6 this was 4.5f/12f (itself already halved once, from the
        // original 9f/24f) -- R5-6 halves it again per the user's own
        // "slow" ask, tuned against the reference stills.
        assertTrue("expected spdMin below the pre-R5-6 4.5f floor", view.spdMin < 4.5f)
        assertTrue("expected spdMax below the pre-R5-6 12f ceiling", view.spdMax < 12f)
        assertTrue("spdMin must stay positive -- words must still drift, not freeze", view.spdMin > 0f)
    }
}
