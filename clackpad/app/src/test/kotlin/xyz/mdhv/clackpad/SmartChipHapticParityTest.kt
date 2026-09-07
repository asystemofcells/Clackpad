package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * smartchip-dismiss-haptic-parity — keyboard.html (:5206-5218/:5220) only
 * calls `bridge.vibrate('action')` from the smart-chip strip's primary and
 * Copy click handlers; the dismiss (✕) handler is a bare
 * `smartChipDismissed=match.text; refreshSugg();` with no vibrate. Both
 * native boards' `onStripUp` used to fire `onFeedback("action")` for all
 * three indices unconditionally, so dismissing a chip felt like performing
 * an action rather than cancelling one.
 *
 * Drives the REAL private `onStripUp` via reflection, with [smartChipRects]/
 * [pressedSmartChip] seeded directly rather than through a full layout pass —
 * [layoutEvenRow] (the function that would normally populate those rects)
 * returns nothing until the view has a real measured `geometry.suggH`, which
 * is exactly the kind of view-lifecycle plumbing this test has no interest
 * in; the tap-routing logic under test only ever reads [pressedSmartChip]
 * (which index) and hit-tests [smartChipRects] against the given point, so
 * seeding both directly exercises the identical code path a real tap would.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartChipHapticParityTest {

    private class RecordingListener : NativeKeyboardListener {
        val feedbacks = mutableListOf<String>()
        val dismissed = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val copied = mutableListOf<String>()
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
        override fun onSmartChipOpen(uri: String) { opened.add(uri) }
        override fun onSmartChipCopy(text: String) { copied.add(text) }
        override fun onSmartChipDismiss(matchText: String) { dismissed.add(matchText) }
    }

    private val match = SmartActionDetector.Match("phone", "Call", "555-123-4567")

    /** Seeds [smartChipRects] (a fixed-size `arrayOfNulls<RectF>(3)`) with
     *  three non-overlapping rects and points [pressedSmartChip] (and
     *  [smartChip] itself) at index [idx], then invokes the real private
     *  `onStripUp` with a point inside that rect — exactly what a genuine
     *  tap-then-release on chip [idx] drives. */
    private fun tapSmartChip(target: Any, viewClass: Class<*>, idx: Int) {
        val smartChipField = viewClass.getDeclaredField("smartChip").apply { isAccessible = true }
        smartChipField.set(target, match)

        val rectsField = viewClass.getDeclaredField("smartChipRects").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val rects = rectsField.get(target) as Array<RectF?>
        rects[0] = RectF(0f, 0f, 10f, 10f)
        rects[1] = RectF(20f, 0f, 30f, 10f)
        rects[2] = RectF(40f, 0f, 50f, 10f)

        val pressedField = viewClass.getDeclaredField("pressedSmartChip").apply { isAccessible = true }
        pressedField.set(target, idx)

        val onStripUp = viewClass.getDeclaredMethod("onStripUp", Float::class.java, Float::class.java)
        onStripUp.isAccessible = true
        val r = rects[idx]!!
        onStripUp.invoke(target, r.centerX(), r.centerY())
    }

    private fun prefs(): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().apply()
        return p
    }

    // ── portrait — NativeKeyboardView ───────────────────────────────────────

    @Test
    fun `portrait dismiss (index 2) does not vibrate`() {
        val view = NativeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener

        tapSmartChip(view, NativeKeyboardView::class.java, 2)

        assertEquals(listOf("555-123-4567"), listener.dismissed)
        assertTrue("dismiss must never vibrate — keyboard.html's own handler has no vibrate call",
            listener.feedbacks.isEmpty())
    }

    @Test
    fun `portrait primary tap (index 0) still vibrates`() {
        val view = NativeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener

        tapSmartChip(view, NativeKeyboardView::class.java, 0)

        assertEquals(listOf("tel:5551234567"), listener.opened)
        assertEquals(listOf("action"), listener.feedbacks)
    }

    @Test
    fun `portrait Copy tap (index 1) still vibrates`() {
        val view = NativeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener

        tapSmartChip(view, NativeKeyboardView::class.java, 1)

        assertEquals(listOf("555-123-4567"), listener.copied)
        assertEquals(listOf("action"), listener.feedbacks)
    }

    // ── landscape — NativeLandscapeKeyboardView (same fix, same shape) ──────

    @Test
    fun `landport dismiss (index 2) does not vibrate`() {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener

        tapSmartChip(view, NativeLandscapeKeyboardView::class.java, 2)

        assertEquals(listOf("555-123-4567"), listener.dismissed)
        assertFalse("dismiss must never vibrate on landport either", listener.feedbacks.contains("action"))
    }

    @Test
    fun `landport primary tap (index 0) still vibrates`() {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener

        tapSmartChip(view, NativeLandscapeKeyboardView::class.java, 0)

        assertEquals(listOf("tel:5551234567"), listener.opened)
        assertEquals(listOf("action"), listener.feedbacks)
    }
}
