package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item2/item15 — [HorizKeebService.nativeListener]'s `onChar`/`onFixLoneI`
 * must commit via `ic.commitText()`/`ic.deleteSurroundingText()`, NEVER
 * `ic.sendKeyEvent()`, for the MAIN native typing path (see that block's own
 * item2/item15 comments for the full mechanism this pins: mixing
 * sendKeyEvent's asynchronous key-dispatch delivery with commitText's direct
 * Editable edits on the same hot path used to let the very next keystroke's
 * own edit interleave with — and reorder or drop — a just-typed character,
 * which is both the "capital I ends up after the space" symptom (item2) and
 * the "autocorrect just doesn't fire" symptom (item15, via
 * NativeTypingEngine.applyCorrection's expectSuffix probe no longer matching
 * a field that silently lost/reordered a character underneath it).
 *
 * [RecordingInputConnection] wraps a REAL EditText-backed [InputConnection]
 * (same fixture technique [NativeRecoveryLedgerTest] uses — see that class's
 * own header for why setting `mStartedInputConnection` directly is the right
 * seam here) so assertions can check BOTH the exact InputConnection calls
 * made and the resulting field text, without a bare fake that could silently
 * diverge from what a real target app actually receives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceNativeCommitTest {

    private class RecordingInputConnection(target: InputConnection) : InputConnectionWrapper(target, true) {
        val calls = mutableListOf<String>()
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            calls.add("sendKeyEvent(${event.keyCode})")
            return super.sendKeyEvent(event)
        }
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            calls.add("commitText($text)")
            return super.commitText(text, newCursorPosition)
        }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            calls.add("deleteSurroundingText($beforeLength,$afterLength)")
            return super.deleteSurroundingText(beforeLength, afterLength)
        }
        override fun beginBatchEdit(): Boolean {
            calls.add("beginBatchEdit")
            return super.beginBatchEdit()
        }
        override fun endBatchEdit(): Boolean {
            calls.add("endBatchEdit")
            return super.endBatchEdit()
        }
    }

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** Same technique as [NativeRecoveryLedgerTest.attachRealField], except
     *  the real EditText-backed connection is wrapped in a
     *  [RecordingInputConnection] first, so every InputConnection call
     *  `nativeListener` makes is both recorded AND actually applied to a
     *  real [android.text.Editable] — a genuine end-to-end check, not a
     *  fake that could quietly diverge from what commitText/sendKeyEvent
     *  really do. */
    private fun attachRecordingField(service: HorizKeebService): Pair<EditText, RecordingInputConnection> {
        val editText = EditText(service)
        editText.setText("")
        editText.setSelection(0)
        val info = EditorInfo().apply { packageName = "com.example.committest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val recording = RecordingInputConnection(real)
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, recording)
        return editText to recording
    }

    /** The real, private `nativeListener` — see [NativeRecoveryLedgerTest]'s
     *  own header for why driving THIS object (not a stand-in) matters. */
    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    @Test
    fun `ordinary letters commit via commitText, never sendKeyEvent`() {
        val service = newService()
        val (editText, ic) = attachRecordingField(service)
        val listener = nativeListenerOf(service)

        "hello".forEach { listener.onChar(it.toString()) }

        assertTrue("expected no sendKeyEvent calls, got ${ic.calls}",
            ic.calls.none { it.startsWith("sendKeyEvent") })
        assertEquals(
            listOf("commitText(h)", "commitText(e)", "commitText(l)", "commitText(l)", "commitText(o)"),
            ic.calls
        )
        assertEquals("hello", editText.text.toString())
    }

    /** item15's own open question, answered: digits go through the SAME
     *  onChar path as letters now — no separate OTP/PIN auto-advance call
     *  site exists on the native main-typing path (see HorizKeebService.kt's
     *  onChar comment — the KeyEvent-based emitCharToField() this used to
     *  route through has been removed, not narrowed to a different call
     *  site, since nothing else called it). */
    @Test
    fun `digits also commit via commitText, never sendKeyEvent`() {
        val service = newService()
        val (editText, ic) = attachRecordingField(service)
        val listener = nativeListenerOf(service)

        "123".forEach { listener.onChar(it.toString()) }

        assertTrue(ic.calls.none { it.startsWith("sendKeyEvent") })
        assertEquals("123", editText.text.toString())
    }

    @Test
    fun `onFixLoneI replaces a lone i with a capital I as one atomic batch, never via sendKeyEvent`() {
        val service = newService()
        val (editText, ic) = attachRecordingField(service)
        val listener = nativeListenerOf(service)

        listener.onChar("i")
        ic.calls.clear()
        listener.onFixLoneI()

        assertEquals(
            listOf("beginBatchEdit", "deleteSurroundingText(1,0)", "commitText(I)", "endBatchEdit"),
            ic.calls
        )
        assertEquals(1, ic.calls.count { it == "beginBatchEdit" })
        assertEquals(1, ic.calls.count { it == "endBatchEdit" })
        assertEquals("I", editText.text.toString())
    }

    /** The end-to-end item2 repro: typing "i" then the space that closes the
     *  word, driven straight through the real listener (no interleaving is
     *  possible to reproduce on this single-threaded JVM harness — see this
     *  file's own header and the investigation's testPlan for why the fix
     *  itself, not a timing reproduction, is what's verifiable here) must
     *  still land as "I " with nothing dropped or reordered. */
    @Test
    fun `typing i then space through the real listener ends with a capital I and one trailing space`() {
        val service = newService()
        val (editText, ic) = attachRecordingField(service)
        val listener = nativeListenerOf(service)

        listener.onChar("i")
        listener.onFixLoneI()
        listener.onChar(" ")

        assertTrue("expected no sendKeyEvent calls anywhere in this sequence, got ${ic.calls}",
            ic.calls.none { it.startsWith("sendKeyEvent") })
        assertEquals("I ", editText.text.toString())
    }

    /**
     * item15's own end-to-end repro: the correction logic itself
     * (Autocorrect.TYPO, epoch/staleness guard) is already pinned in
     * isolation by NativeTypingEngineTest's "plain lowercase correction
     * replaces word plus breaker in one batch" — what THAT test can't catch
     * is a desync between what the engine believes it typed and what the
     * field actually holds, which is exactly what the old sendKeyEvent-based
     * onChar risked. Typing "teh" then a space through the REAL nativeListener
     * against a REAL InputConnection, with NO fake standing in for either the
     * engine's background executor or the field, must still land as "the "
     * once the correction resolves. The background executor and the main-
     * thread handler.post it replies through are both real (same idiom
     * [NativeRecoveryLedgerTest]'s own glide test uses for the same reason:
     * this is a genuine async round trip through the real engine and REAL
     * dictionary/TYPO data, not a substitutable seam) — poll/pump the main
     * looper until the correction lands or the deadline passes.
     */
    @Test
    fun `typing teh then space through the real listener autocorrects to the`() {
        val service = newService()
        val (editText, ic) = attachRecordingField(service)
        val listener = nativeListenerOf(service)

        "teh".forEach { listener.onChar(it.toString()) }
        listener.onChar(" ")
        // The View tracks the word-so-far and fires this itself (see
        // NativeKeyboardView.commit's own item8-e call site) — this test
        // drives nativeListener directly, so it must reproduce that one
        // extra call by hand, in the same order commit() makes it (AFTER
        // the breaking space's own onChar).
        listener.onWordFinalised("teh", " ")

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (editText.text.toString() != "the " && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }

        assertEquals("the ", editText.text.toString())
        assertTrue("expected no sendKeyEvent calls anywhere in this sequence, got ${ic.calls}",
            ic.calls.none { it.startsWith("sendKeyEvent") })
    }

    /**
     * bug(4) repro — [HorizKeebService.applyEngineOps]'s MoveCursor branch
     * (~:4840) used to send the AutoPair "step inside the pair" DPAD_LEFT
     * event INSIDE the same ic.beginBatchEdit()/endBatchEdit() window as the
     * preceding commitText("()"), unlike keyboard.html's own autoPairHandle,
     * which issues bridge.commitText() and bridge.moveCursor() as two
     * entirely separate, unbatched bridge calls (doCommitText/hostMoveCursor,
     * neither of which ever opens a batch edit). A real, laid-out EditText's
     * DPAD_LEFT handling resolves against its CURRENT Layout, which a batch
     * edit defers rebuilding until endBatchEdit() — so a key event sent
     * while still batched can act on the stale (pre-commit) layout and clamp
     * past the closing bracket instead of stepping back into it. This is a
     * real-device timing/layout dependency [RecordingInputConnection]'s
     * unattached, never-measured EditText fixture cannot faithfully
     * reproduce (no Layout ever exists for it — see this file's own header
     * on JVM/Robolectric's touch/IME timing limits), so this test pins the
     * actual code-level fix instead: the pair's commit must be fully
     * batched-and-flushed (endBatchEdit already called) BEFORE the caret-move
     * key events go out, exactly matching keyboard.html's own call order.
     */
    @Test
    fun `auto-pair's step-into-the-pair cursor move is never sent while the pair's own commit is still batched`() {
        val service = newService()
        val (editText, ic) = attachRecordingField(service)
        val listener = nativeListenerOf(service)

        val consumed = listener.onAutoPairKey('(', "")

        assertTrue("expected the auto-pair path to fully handle '('", consumed)
        assertEquals("()", editText.text.toString())
        val endBatchIdx = ic.calls.indexOf("endBatchEdit")
        val firstSendKeyIdx = ic.calls.indexOfFirst { it.startsWith("sendKeyEvent") }
        assertTrue("expected a DPAD move for the auto-pair step-into-the-pair", firstSendKeyIdx >= 0)
        assertTrue(
            "endBatchEdit must land before the first sendKeyEvent, got ${ic.calls}",
            endBatchIdx in 0 until firstSendKeyIdx
        )
    }
}
