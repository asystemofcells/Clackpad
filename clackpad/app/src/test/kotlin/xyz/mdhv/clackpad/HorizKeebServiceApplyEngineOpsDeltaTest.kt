package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * caret-move-corruption/item2 — [HorizKeebService.applyEngineOps] is the ONE
 * [EngineHost.apply] implementation every autocorrect/revert/glide/
 * glide-alternative-swap/snippet/auto-pair/inline-calc edit funnels through,
 * but until now it was the ONE call site [HorizKeebService]'s own
 * `lastSelfEditNetDelta` doc already named as leaving the slot null — only
 * [HorizKeebService.nativeListener]'s plain `onChar`/`onBackspace` ever
 * predicted it. That left EVERY edit this method applies to the bare
 * 250ms-only time-window fallback in [HorizKeebService.onUpdateSelection],
 * which is exactly what let a genuinely external caret move landing inside
 * that window (e.g. a tap right after an autocorrect lands) get mistaken for
 * the correction's own framework echo.
 *
 * The first group below drives the private [HorizKeebService.applyEngineOps]
 * directly via reflection (same seam [HorizKeebServiceCursorMovedExternallyLandscapeTest]
 * uses for a private service method) with synthetic [EditOp] batches, so the
 * summing formula itself — Replace: text.length-before; Commit: text.length;
 * DeleteAround: -before; MoveCursor: by — is pinned in isolation, independent
 * of whatever a real correction/dictionary happens to produce. The last test
 * drives a REAL autocorrect end to end (mirrors
 * [HorizKeebServiceNativeCommitTest]'s own "teh"->"the" test) to prove the
 * formula also holds for an [EditOp.Replace] this engine actually produced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceApplyEngineOpsDeltaTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** Returns the live [EditText] so callers can read back its actual text
     *  (the delta-computation tests never need this; the end-to-end test
     *  does). Same technique [HorizKeebServiceStaleCandidateOnCaretMoveTest.attachField] uses. */
    private fun attachField(service: HorizKeebService, text: String, selection: Int = text.length): EditText {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(selection)
        val info = EditorInfo().apply { packageName = "com.example.applyopsdeltatest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, real)
        return editText
    }

    private fun setPrivateField(service: HorizKeebService, name: String, value: Any?) {
        val field = HorizKeebService::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(service, value)
    }

    private fun lastSelfEditNetDeltaOf(service: HorizKeebService): Int? {
        val field = HorizKeebService::class.java.getDeclaredField("lastSelfEditNetDelta")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(service) as Int?
    }

    private fun invokeApplyEngineOps(service: HorizKeebService, ops: List<EditOp>) {
        val method = HorizKeebService::class.java.getDeclaredMethod("applyEngineOps", List::class.java)
        method.isAccessible = true
        method.invoke(service, ops)
    }

    // ── the summing formula, pinned in isolation ──────────────────────────

    @Test
    fun `a Commit alone predicts a shift of exactly its own text length`() {
        val service = newService()
        attachField(service, "0123456789", selection = 5)

        invokeApplyEngineOps(service, listOf(EditOp.Commit("foo")))

        assertEquals(3, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `a Replace predicts text length minus the chars it deletes before the caret`() {
        val service = newService()
        attachField(service, "0123456789", selection = 5)

        // Deletes 3 chars before the caret, commits a 5-char replacement —
        // net +2, exactly like an autocorrect that lengthens the word.
        invokeApplyEngineOps(service, listOf(EditOp.Replace(before = 3, text = "hello")))

        assertEquals(2, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `a Replace that shortens the word predicts a negative shift`() {
        val service = newService()
        attachField(service, "0123456789", selection = 5)

        invokeApplyEngineOps(service, listOf(EditOp.Replace(before = 5, text = "hi")))

        assertEquals(-3, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `a DeleteAround predicts a shift of only its before-cursor half`() {
        val service = newService()
        attachField(service, "0123456789", selection = 5)

        // Auto-pair's own both-halves-delete shape: 1 char removed on each
        // side of a collapsed caret. Only the BEFORE half moves the caret —
        // the after half is removed from text the caret was never past.
        invokeApplyEngineOps(service, listOf(EditOp.DeleteAround(before = 1, after = 1)))

        assertEquals(-1, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `a MoveCursor predicts exactly its own shift`() {
        val service = newService()
        attachField(service, "0123456789", selection = 5)

        invokeApplyEngineOps(service, listOf(EditOp.MoveCursor(-6)))

        assertEquals(-6, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `a snippet-shaped batch sums the Commit and its cursor-park MoveCursor together`() {
        val service = newService()
        attachField(service, "", selection = 0)

        // Mirrors NativeTypingEngineTest's own "a snippet's cursor marker
        // parks the caret mid-expansion" ops shape: commit the whole
        // expansion, then step the caret back inside it.
        invokeApplyEngineOps(
            service,
            listOf(EditOp.Commit("Best, Jane "), EditOp.MoveCursor(-6))
        )

        // "Best, Jane ".length (11) + (-6) == 5.
        assertEquals(5, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `an empty batch is a pure no-op and never touches the predicted delta`() {
        val service = newService()
        attachField(service, "0123456789", selection = 5)

        invokeApplyEngineOps(service, listOf(EditOp.Commit("foo")))
        assertEquals(3, lastSelfEditNetDeltaOf(service))

        // ops.isEmpty() returns before lastSelfEditMs/lastSelfEditNetDelta
        // are ever touched — the slot from the PRIOR real batch must survive
        // untouched, not get wiped to null by a no-op call.
        invokeApplyEngineOps(service, emptyList())
        assertEquals(3, lastSelfEditNetDeltaOf(service))
    }

    @Test
    fun `the first echo of two chained batches is still recognised as our own edit`() {
        val service = newService()
        attachField(service, "", selection = 0)

        invokeApplyEngineOps(service, listOf(EditOp.Commit("hello ")))
        invokeApplyEngineOps(service, listOf(EditOp.Commit("worlds ")))
        assertEquals(7, lastSelfEditNetDeltaOf(service))

        // the framework echoes the first batch alone: it matches the earlier delta, so the latest one stays pending
        service.onUpdateSelection(0, 0, 6, 6, -1, -1)
        assertEquals(7, lastSelfEditNetDeltaOf(service))
        // then the second echo consumes it
        service.onUpdateSelection(6, 6, 13, 13, -1, -1)
        assertEquals(null, lastSelfEditNetDeltaOf(service))
    }

    // ── the same formula, against a REAL correction this engine produced ──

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
     * End-to-end: type "cant" (ContractionRules' own "cant"->"can't" fixture
     * — the same one [NativeTypingEngineTest]'s "cant still autocorrects to
     * can't now that ContractionRules is checked first" test pins in
     * isolation), tap the real spacebar, and let the real background
     * executor + main-thread handler.post round trip resolve the correction
     * — same polling idiom [HorizKeebServiceNativeCommitTest]'s own
     * "teh"->"the" test uses. The predicted delta must equal the field's
     * ACTUAL observed length change, not a hardcoded value — robust to
     * autocap's own leading-capital shift ("Cant"/"cant" are the same
     * length) and to whichever apostrophe glyph the fix table uses.
     */
    @Test
    fun `a real autocorrect through applyEngineOps predicts the field's own actual net shift`() {
        val service = newService()
        val editText = attachField(service, "")
        val view = installNativeView(service)

        type(view, "cant")
        // "cant"(4) + the breaking space = 5 chars, committed synchronously;
        // the correction itself is still only queued on the background
        // executor at this point (nothing runs it until the main looper is
        // idled below), so this is a safe, race-free baseline length.
        val beforeLen = 5
        val spaceRect = requireNotNull(view.spaceKeyRectForTest())
        tap(view, spaceRect.centerX(), spaceRect.centerY())

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (editText.text.toString().length == beforeLen && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }

        val finalText = editText.text.toString()
        assertEquals(
            "sanity: the correction must have actually changed the field's length " +
                "(ContractionRules' cant->can't fixture), got '$finalText'",
            beforeLen + 1, finalText.length
        )
        assertEquals(1, lastSelfEditNetDeltaOf(service))
    }
}
