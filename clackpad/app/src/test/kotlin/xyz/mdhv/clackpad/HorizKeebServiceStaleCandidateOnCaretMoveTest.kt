package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R10-1/5 — widens round-8/item4's [HorizKeebService.onUpdateSelection]
 * stale-candidate clear (see [HorizKeebServiceEnterWordStateTest] and
 * [HorizKeebServiceCursorMovedExternallyLandscapeTest], which pin the ENTER
 * key and the service-level routing halves of that same round-8 fix) for the
 * gap the round-10 report describes: type a word — including a FULLY typed
 * one, not only a half-typed one — then move the caret elsewhere (a tap, a
 * hardware arrow key) WITHOUT a space/punctuation commit, and the strip kept
 * showing the abandoned word's candidates.
 *
 * The gap was [HorizKeebService]'s own `lastSelfEditMs` guard: a BARE time
 * window (250ms) can't tell "the framework echoing back the edit we just
 * made" apart from "an unrelated external caret move that happens to land
 * inside the same window" — exactly what happens the instant a real user
 * finishes typing and immediately taps away. This file drives the REAL
 * [HorizKeebService.onUpdateSelection] directly (not through Robolectric's
 * input-connection plumbing, which never calls it on its own) with synthetic
 * before/after selections — safe to do now without faking
 * [System.currentTimeMillis] (the obstacle [HorizKeebServiceCursorMovedExternallyLandscapeTest]'s
 * own doc names): everything below runs within the SAME self-edit grace
 * window a real fast tap-away would, which is precisely the case under test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceStaleCandidateOnCaretMoveTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** Same technique [HorizKeebServiceEnterWordStateTest.attachField] uses. */
    private fun attachField(service: HorizKeebService, text: String = "") {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val info = EditorInfo().apply { packageName = "com.example.stalecandidatetest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, real)
    }

    private fun setPrivateField(service: HorizKeebService, name: String, value: Any?) {
        val field = HorizKeebService::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(service, value)
    }

    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    private fun installNativeView(service: HorizKeebService): NativeKeyboardView {
        val prefs: SharedPreferences = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = nativeListenerOf(service)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        setPrivateField(service, "nativeView", view)
        setPrivateField(service, "usingNative", true)
        return view
    }

    private var clock = 1000L
    private fun tap(view: View, x: Float, y: Float) {
        val t = clock; clock += 40
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun type(view: NativeKeyboardView, word: String) {
        for (ch in word) {
            val r = requireNotNull(view.letterKeyRectForTest(ch)) { "no key for '$ch'" }
            tap(view, r.centerX(), r.centerY())
        }
    }

    /**
     * The round-10 report's own repro: a FULLY typed word (not merely a
     * half-typed one — round-8/item4 already covered that half), abandoned
     * by an external caret move whose own onUpdateSelection call lands well
     * inside the old 250ms self-edit window. Before this fix, the bare
     * time-only guard swallowed this call as if it were the typing's own
     * framework echo, leaving "hello"'s candidates on screen.
     */
    @Test
    fun `an external caret move inside the self-edit window still clears a fully typed word's candidates`() {
        val service = newService()
        attachField(service, "")
        val view = installNativeView(service)

        type(view, "hello")
        view.setSuggestions(listOf("hello", "hellos"))
        assertEquals("sanity: the real taps landed as a full 'hello' prefix", "hello", view.currentPrefix())
        assertTrue("sanity: the completed word produced candidates", view.suggestionsForTest.isNotEmpty())

        // A genuinely external move: the caret jumps from 5 (end of "hello")
        // to 0, NOT the +1 shift onChar('o') just predicted — simulating a
        // tap to the very start of the field (or a hardware Home/arrow key)
        // landing microseconds after the last keystroke, well inside the
        // 250ms grace window.
        service.onUpdateSelection(5, 5, 0, 0, -1, -1)

        assertEquals("the external move must close the fully typed word", "", view.currentPrefix())
        assertTrue(
            "the stale 'hello' candidates must not still be on screen after an external move that " +
                "landed inside the old self-edit window — the round-10 report's own repro",
            view.suggestionsForTest.isEmpty(),
        )
    }

    /** Same shape, but for a HALF-typed word — round-8/item4's own original
     *  case — pinned here too so the widened check demonstrably still covers
     *  it, not only the fully-typed case above. */
    @Test
    fun `an external caret move inside the self-edit window still clears a half-typed word's candidates`() {
        val service = newService()
        attachField(service, "")
        val view = installNativeView(service)

        type(view, "hel")
        view.setSuggestions(listOf("hello", "help"))
        assertEquals("sanity: the real taps landed as a 'hel' prefix", "hel", view.currentPrefix())

        service.onUpdateSelection(3, 3, 0, 0, -1, -1)

        assertEquals("", view.currentPrefix())
        assertTrue(view.suggestionsForTest.isEmpty())
    }

    /**
     * Non-regression: the framework's own echo of the edit we JUST made —
     * old/new selections consistent with exactly the character just typed —
     * must still be recognised as our own and must NOT clear the strip.
     * Without this, every ordinary keystroke's own onUpdateSelection call
     * would spuriously wipe the candidates it had just asked for.
     */
    @Test
    fun `the framework's own echo of a just-typed character does not clear the strip`() {
        val service = newService()
        attachField(service, "")
        val view = installNativeView(service)

        type(view, "hell")
        view.setSuggestions(listOf("hello", "hell"))
        assertTrue(view.suggestionsForTest.isNotEmpty())

        // Exactly what typing the 5th letter predicts: caret 4 -> 5, a
        // single-character forward shift, both ends collapsed.
        type(view, "o")
        service.onUpdateSelection(4, 4, 5, 5, -1, -1)

        assertEquals(
            "the matching echo must be treated as our own edit, not an external move",
            "hello",
            view.currentPrefix(),
        )
    }

    /** Same non-regression, for the backspace path's own predicted delta —
     *  [NativeKeyboardView.backspaceForTest] drives BOTH halves of a real
     *  BKSP press ([NativeKeyboardListener.onBackspace], which is what stamps
     *  [HorizKeebService]'s own delta, and the view's own prefix-shrinking
     *  [NativeKeyboardView.noteBackspace]), exactly like a real key would. */
    @Test
    fun `the framework's own echo of a just-erased character does not clear the strip`() {
        val service = newService()
        attachField(service, "hello")
        val view = installNativeView(service)
        view.setWordForTest("hello", "")

        view.backspaceForTest()
        assertEquals("sanity: backspace shrank the view's own prefix", "hell", view.currentPrefix())

        // A plain single-char backspace: caret 5 -> 4, both ends collapsed —
        // exactly [lastSelfEditNetDelta]'s predicted -1.
        service.onUpdateSelection(5, 5, 4, 4, -1, -1)

        assertEquals(
            "the matching echo must be treated as our own edit, not an external move",
            "hell",
            view.currentPrefix(),
        )
    }
}
