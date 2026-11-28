package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * smartchip-dismiss-haptic-parity — keyboard.html (:5206-5218/:5220) only
 * calls `bridge.vibrate('action')` from the smart-chip strip's primary and
 * Copy click handlers; the dismiss (✕) handler is a bare
 * `smartChipDismissed=match.text; refreshSugg();` with no vibrate, so
 * dismissing a chip must feel like cancelling one, not performing an action.
 *
 * Also pins the tap routing of both rows [smartChipItems] builds: the
 * email/date/address row (open / Copy / ✕) and the phone row ("Act on
 * <number>?" / Yes / Copy / ✕), where "Yes" fires
 * [NativeKeyboardListener.onSmartChipActOn] with the same "action" haptic
 * as the other primary taps and the question label is never a hit target.
 *
 * Real layout and real touch dispatch on both boards: the portrait board is
 * measured at 1637px under `w1637dp-mdpi` (scale 1, so screen px equal
 * design units, as in [NativeStripDefineTest]); the landport board is
 * measured at 1600px and tapped in pixels via its
 * [NativeLandscapeKeyboardView.smartChipRowPxForTest] seam.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmartChipHapticParityTest {

    private class RecordingListener : NativeKeyboardListener {
        val feedbacks = mutableListOf<String>()
        val dismissed = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val copied = mutableListOf<String>()
        val actedOn = mutableListOf<String>()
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
        override fun onSmartChipActOn(phoneText: String) { actedOn.add(phoneText) }
        override fun onSmartChipCopy(text: String) { copied.add(text) }
        override fun onSmartChipDismiss(matchText: String) { dismissed.add(matchText) }

        val anyCallback get() = opened.isNotEmpty() || actedOn.isNotEmpty() || copied.isNotEmpty() || dismissed.isNotEmpty()
    }

    private val email = SmartActionDetector.Match("email", "Email", "jane.doe@example.com")
    private val phone = SmartActionDetector.Match("phone", "Call", "+918817837644")

    private fun prefs(): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().apply()
        return p
    }

    private fun layout(view: View, widthPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun portrait(m: SmartActionDetector.Match): Pair<NativeKeyboardView, RecordingListener> {
        val view = NativeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener
        layout(view, PortraitLayout.KBW)
        view.setSmartChip(m)
        return view to listener
    }

    private fun landport(m: SmartActionDetector.Match): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        view.applyPrefs(prefs())
        val listener = RecordingListener()
        view.listener = listener
        layout(view, 1600)
        view.setSmartChip(m)
        return view to listener
    }

    private fun event(view: View, action: Int, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))
    }

    private fun tap(view: View, r: RectF) {
        event(view, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        event(view, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
    }

    /** Portrait boxes are design units, which equal px at this config's scale 1. */
    private fun portraitBox(view: NativeKeyboardView, label: String): RectF =
        view.smartChipRowForTest().first { it.first.label == label }.second

    private fun landportBox(view: NativeLandscapeKeyboardView, label: String): RectF =
        view.smartChipRowPxForTest().first { it.first.label == label }.second

    // ── portrait — NativeKeyboardView ───────────────────────────────────────

    @Test
    fun `portrait dismiss does not vibrate`() {
        val (view, listener) = portrait(email)
        tap(view, portraitBox(view, "✕"))

        assertEquals(listOf("jane.doe@example.com"), listener.dismissed)
        assertTrue("dismiss must never vibrate — keyboard.html's own handler has no vibrate call",
            listener.feedbacks.isEmpty())
    }

    @Test
    fun `portrait open chip on a non-phone match still opens and vibrates`() {
        val (view, listener) = portrait(email)
        tap(view, portraitBox(view, "Email: jane.doe@example.com"))

        assertEquals(listOf("mailto:jane.doe@example.com"), listener.opened)
        assertEquals(listOf("action"), listener.feedbacks)
    }

    @Test
    fun `portrait Copy still copies and vibrates`() {
        val (view, listener) = portrait(email)
        tap(view, portraitBox(view, "Copy"))

        assertEquals(listOf("jane.doe@example.com"), listener.copied)
        assertEquals(listOf("action"), listener.feedbacks)
    }

    @Test
    fun `portrait phone Yes acts on the number with the action haptic`() {
        val (view, listener) = portrait(phone)
        tap(view, portraitBox(view, "Yes"))

        assertEquals(listOf("+918817837644"), listener.actedOn)
        assertTrue("Yes must not dial directly", listener.opened.isEmpty())
        assertEquals(listOf("action"), listener.feedbacks)
    }

    @Test
    fun `portrait phone question label is not a hit target`() {
        val (view, listener) = portrait(phone)
        tap(view, portraitBox(view, "Act on +918817837644?"))

        assertTrue(!listener.anyCallback)
        assertTrue(listener.feedbacks.isEmpty())
    }

    @Test
    fun `portrait phone Copy and dismiss still work`() {
        val (view, listener) = portrait(phone)
        tap(view, portraitBox(view, "Copy"))
        assertEquals(listOf("+918817837644"), listener.copied)
        assertEquals(listOf("action"), listener.feedbacks)

        tap(view, portraitBox(view, "✕"))
        assertEquals(listOf("+918817837644"), listener.dismissed)
        assertEquals("dismiss adds no haptic of its own", listOf("action"), listener.feedbacks)
    }

    @Test
    fun `portrait sliding off Yes onto Copy cancels the press`() {
        val (view, listener) = portrait(phone)
        val yes = portraitBox(view, "Yes")
        val copy = portraitBox(view, "Copy")
        event(view, MotionEvent.ACTION_DOWN, yes.centerX(), yes.centerY())
        event(view, MotionEvent.ACTION_MOVE, copy.centerX(), copy.centerY())
        event(view, MotionEvent.ACTION_UP, copy.centerX(), copy.centerY())

        assertTrue(!listener.anyCallback)
        assertTrue(listener.feedbacks.isEmpty())
    }

    // ── landscape — NativeLandscapeKeyboardView (same routing) ─────────────

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport dismiss does not vibrate`() {
        val (view, listener) = landport(email)
        tap(view, landportBox(view, "✕"))

        assertEquals(listOf("jane.doe@example.com"), listener.dismissed)
        assertTrue("dismiss must never vibrate on landport either", "action" !in listener.feedbacks)
    }

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport open chip on a non-phone match still opens and vibrates`() {
        val (view, listener) = landport(email)
        tap(view, landportBox(view, "Email: jane.doe@example.com"))

        assertEquals(listOf("mailto:jane.doe@example.com"), listener.opened)
        assertEquals(listOf("action"), listener.feedbacks)
    }

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport phone Yes acts on the number with the action haptic`() {
        val (view, listener) = landport(phone)
        tap(view, landportBox(view, "Yes"))

        assertEquals(listOf("+918817837644"), listener.actedOn)
        assertTrue(listener.opened.isEmpty())
        assertEquals(listOf("action"), listener.feedbacks)
    }

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport phone question label is not a hit target`() {
        val (view, listener) = landport(phone)
        tap(view, landportBox(view, "Act on +918817837644?"))

        assertTrue(!listener.anyCallback)
        assertTrue("action" !in listener.feedbacks)
    }

    @Test
    @Config(qualifiers = "w1600dp-h700dp-mdpi")
    fun `landport phone Copy and dismiss still work`() {
        val (view, listener) = landport(phone)
        tap(view, landportBox(view, "Copy"))
        assertEquals(listOf("+918817837644"), listener.copied)

        tap(view, landportBox(view, "✕"))
        assertEquals(listOf("+918817837644"), listener.dismissed)
        assertEquals(listOf("action"), listener.feedbacks.filter { it == "action" })
    }
}
