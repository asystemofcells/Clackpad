package xyz.mdhv.clackpad

import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * a11y-1 — with the trackpad's tappable edit-mode corner icon removed and
 * the long-press gated off while [NativeTrackpad.screenReaderOn] is true
 * (see that field's own doc), a TalkBack user had no way into edit mode at
 * all. Pins the fix: an AccessibilityNodeInfo custom action
 * ("Edit trackpad row", [R.id.action_edit_trackpad_row]) is present on the
 * node and, when performed, reaches [NativeTrackpadListener.onEditRequested]
 * exactly like the long-press does — while the long-press gate itself stays
 * in force (this action is the substitute, not a removal, of that gate).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeTrackpadAccessibilityTest {

    private class RecordingListener : NativeTrackpadListener {
        var editRequested = 0
        override fun onPointerDelta(dx: Int, dy: Int) {}
        override fun onClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, steps: Int) {}
        override fun onDragEnd() {}
        override fun onFeedback(type: String) {}
        override fun onEditRequested() { editRequested++ }
    }

    private fun newTrackpad(): Pair<NativeTrackpad, RecordingListener> {
        val pad = NativeTrackpad(RuntimeEnvironment.getApplication())
        val listener = RecordingListener()
        pad.listener = listener
        return pad to listener
    }

    @Test
    fun `custom action is advertised on the accessibility node`() {
        val (pad, _) = newTrackpad()
        val info = AccessibilityNodeInfo.obtain()
        pad.onInitializeAccessibilityNodeInfo(info)
        val hasEditAction = info.actionList.any { it.id == R.id.action_edit_trackpad_row }
        assertTrue("expected the 'Edit trackpad row' custom action to be advertised", hasEditAction)
        info.recycle()
    }

    @Test
    fun `performing the custom action enters edit mode`() {
        val (pad, listener) = newTrackpad()
        val handled = pad.performAccessibilityAction(R.id.action_edit_trackpad_row, null)
        assertTrue("performAccessibilityAction should report it handled the edit action", handled)
        assertTrue("onEditRequested should have fired exactly once", listener.editRequested == 1)
    }

    @Test
    fun `the action still works while screenReaderOn gates the long-press`() {
        // screenReaderOn=true is exactly the state that gates the sighted
        // long-press gesture off (NativeTrackpad.handleDown never arms
        // openEditRunnable while it's true) — the custom action must still
        // work, since it is TalkBack's own replacement entry point.
        val (pad, listener) = newTrackpad()
        pad.screenReaderOn = true
        val handled = pad.performAccessibilityAction(R.id.action_edit_trackpad_row, null)
        assertTrue(handled)
        assertTrue(listener.editRequested == 1)
    }

    @Test
    fun `landport advertises no edit action and performing it does nothing`() {
        // a11y-action-noop-in-landscape — NativeTrackpad is shared by both
        // boards, but landport has no NativeEditOverlay to open
        // (NativeLandscapeKeyboardView.onEditRequested is an empty body).
        // Before this gate, TalkBack advertised the action there too, and
        // performing it fired a felt buzz with no actual effect — worse than
        // silence, because it read as accepted.
        val (pad, listener) = newTrackpad()
        pad.padChrome = PadChrome.LANDPORT

        val info = AccessibilityNodeInfo.obtain()
        pad.onInitializeAccessibilityNodeInfo(info)
        val hasEditAction = info.actionList.any { it.id == R.id.action_edit_trackpad_row }
        assertFalse("the edit action must not be advertised in landport", hasEditAction)
        info.recycle()

        val handled = pad.performAccessibilityAction(R.id.action_edit_trackpad_row, null)
        assertFalse("performAccessibilityAction must report it did NOT handle the edit action in landport", handled)
        assertTrue("onEditRequested must never fire in landport", listener.editRequested == 0)
    }
}
