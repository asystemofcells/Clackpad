package xyz.mdhv.clackpad

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * gap4/8-landscape-chips — migration-completeness audit item 16: the AI
 * "Complete" sentence-completion chip and the deterministic "Proofread" ✓
 * chip ([NativeKeyboardView.setPrimaryChip]/[NativeKeyboardView.
 * setProofreadAvailable]) had NO landport twin at all — rotating to
 * landscape silently dropped both, even though the underlying AI/proofread
 * logic ([HorizKeebService.doAiCompleteChipTap]/[HorizKeebService.
 * doProofread]) is orientation-agnostic. `grep -c
 * 'setPrimaryChip\|setProofreadAvailable\|onPrimaryChipTap\|hasPrimaryChip'
 * NativeLandscapeKeyboardView.kt` was 0 before this fix.
 *
 * Drives the REAL public API ([NativeLandscapeKeyboardView.setPrimaryChip]/
 * [setProofreadAvailable]) and REAL touch dispatch end to end — the same
 * "let the view's own hit-test do the work" spirit as
 * [NativeLandscapeKeyboardViewTest]'s own tap tests — rather than reflection
 * into private fields, since (unlike [SmartChipHapticParityTest]'s smart-chip
 * rects) neither chip's box needs a real layout pass to seed: [proofreadRect]/
 * [primaryChipRect] read [LandportGeometry.stripRect] directly, which a
 * freshly measured/laid-out view already has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class LandscapeChipParityTest {

    private class RecordingListener : NativeKeyboardListener {
        var proofreadCalls = 0
        var primaryChipTapCalls = 0
        val feedbacks = mutableListOf<String>()
        override fun onChar(ch: String) {}
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) { feedbacks.add(type) }
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onProofread() { proofreadCalls++ }
        override fun onPrimaryChipTap() { primaryChipTapCalls++ }
    }

    private fun buildView(): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console").apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to listener
    }

    private fun down(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }

    private fun up(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun move(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    }

    /** Pixel-space centre of the ✓ chip's trailing box — same
     *  [NativeLandscapeKeyboardView.stripRectPxForTest]/[NativeLandscapeKeyboardView.scaleForTest]
     *  convention every other landport touch test in this suite uses,
     *  hand-computing the trailing zone the same way [proofreadRect] does. */
    private fun proofreadCenterPx(view: NativeLandscapeKeyboardView): Pair<Float, Float> {
        val strip = view.stripRectPxForTest()
        val scale = view.scaleForTest()
        val w = (2 * NativeLandscapeKeyboardView.PROOFREAD_PAD_X + NativeLandscapeKeyboardView.PROOFREAD_GLYPH_W) * scale
        return (strip.right - w / 2f) to strip.centerY()
    }

    @Test
    fun `hasPrimaryChip reflects setPrimaryChip`() {
        val (view, _) = buildView()
        assertFalse(view.hasPrimaryChip())
        view.setPrimaryChip("Complete")
        assertTrue(view.hasPrimaryChip())
        view.setPrimaryChip(null)
        assertFalse(view.hasPrimaryChip())
    }

    @Test
    fun `tapping the Complete chip fires onPrimaryChipTap`() {
        val (view, listener) = buildView()
        view.setPrimaryChip("Complete")
        val strip = view.stripRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, strip.centerX(), strip.centerY(), t0)
        up(view, strip.centerX(), strip.centerY(), t0 + 20)

        assertEquals(1, listener.primaryChipTapCalls)
        assertEquals(listOf("suggest"), listener.feedbacks)
        assertEquals(0, listener.proofreadCalls)
    }

    /**
     * THE regression this gap fix is actually about, on TWO fronts at once:
     * (1) before this fix, [NativeLandscapeKeyboardView] had no
     * [NativeLandscapeKeyboardView.setProofreadAvailable] at all, so the ✓
     * chip could never even be armed on this board; (2) porting portrait's
     * own onStripDown/onStripUp verbatim would have reproduced a SEPARATE,
     * narrower defect that view already has — see [pressedProofread]'s own
     * field doc — where a tap landing SOLELY on the ✓ box (no suggestions,
     * no Complete chip, i.e. exactly the state [HorizKeebService.
     * refreshProofreadChip] leaves a field in once the user has already
     * accepted/typed past every live candidate) never reaches `onStripUp`
     * at all, because the outer ACTION_UP dispatch only calls it when one of
     * the OTHER `pressed*` flags is already truthy. This test fails on
     * EITHER defect.
     */
    @Test
    fun `tapping the proofread chip fires onProofread with nothing else on the ribbon`() {
        val (view, listener) = buildView()
        view.setProofreadAvailable(true)
        val (cx, cy) = proofreadCenterPx(view)
        val t0 = SystemClock.uptimeMillis()
        down(view, cx, cy, t0)
        up(view, cx, cy, t0 + 20)

        assertEquals(1, listener.proofreadCalls)
        assertEquals(listOf("suggest"), listener.feedbacks)
    }

    @Test
    fun `dragging off the proofread chip before release does not fire onProofread`() {
        val (view, listener) = buildView()
        view.setProofreadAvailable(true)
        val (cx, cy) = proofreadCenterPx(view)
        val strip = view.stripRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, cx, cy, t0)
        move(view, strip.left + 5f, cy, t0 + 10)
        up(view, strip.left + 5f, cy, t0 + 20)

        assertEquals(0, listener.proofreadCalls)
    }

    @Test
    fun `setProofreadAvailable(false) removes the tap target`() {
        val (view, listener) = buildView()
        view.setProofreadAvailable(true)
        view.setProofreadAvailable(false)
        val (cx, cy) = proofreadCenterPx(view)
        val t0 = SystemClock.uptimeMillis()
        down(view, cx, cy, t0)
        up(view, cx, cy, t0 + 20)

        assertEquals(0, listener.proofreadCalls)
    }

    /** [HorizKeebService.refreshProofreadChip]'s own mutual-exclusion gate
     *  (`hasPrimaryChip() != true`) means this combination should never
     *  really arise, but the VIEW's own tap-priority must still match
     *  portrait's ([NativeKeyboardView.onStripUp] checks [primaryChipRect]
     *  before `proofreadRect()`) rather than crash or double-fire. */
    @Test
    fun `the Complete chip takes tap priority over the proofread chip if both are set`() {
        val (view, listener) = buildView()
        view.setPrimaryChip("Complete")
        view.setProofreadAvailable(true)
        val strip = view.stripRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, strip.centerX(), strip.centerY(), t0)
        up(view, strip.centerX(), strip.centerY(), t0 + 20)

        assertEquals(1, listener.primaryChipTapCalls)
        assertEquals(0, listener.proofreadCalls)
    }
}
