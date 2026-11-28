package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for two findings in the automatic AI-prediction path
 * ([HorizKeebService]'s `engineHost.aiPredict` override):
 *
 *  - aipredict-leaks-smartreply-client — the call site must be self-limiting
 *    ([HorizKeebService.shouldSkipAiPredict]), since `NativeTypingEngine
 *    .candidates()` reaches it after every committed word and its backing
 *    `SmartReplyGenerator` has no cancellable in-flight request.
 *  - aipredict-wrong-capability-gate — the call must NOT be gated on
 *    `AiEngine.isSupported()` (the cached Gemini Nano *Rewriter* result),
 *    since the work performed is ML Kit SmartReply, an unrelated and far
 *    more widely available capability. Gating on it made the feature dead
 *    on every non-flagship device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceAiPredictTest {

    // ── shouldSkipAiPredict — pure decision, no Android needed ─────────────

    @Test
    fun `shouldSkipAiPredict skips while a request is already in flight`() {
        assertTrue(HorizKeebService.shouldSkipAiPredict(inFlight = true, before = "a", lastBefore = null))
    }

    @Test
    fun `shouldSkipAiPredict skips a repeat ask for identical preceding text`() {
        assertTrue(HorizKeebService.shouldSkipAiPredict(inFlight = false, before = "hello", lastBefore = "hello"))
    }

    @Test
    fun `shouldSkipAiPredict allows a fresh ask when nothing is in flight and the text changed`() {
        assertFalse(HorizKeebService.shouldSkipAiPredict(inFlight = false, before = "hello", lastBefore = "goodbye"))
        assertFalse(HorizKeebService.shouldSkipAiPredict(inFlight = false, before = "hello", lastBefore = null))
    }

    // ── EngineHost.aiPredict wiring — real service, real InputConnection ───

    /** Same technique as NativeRecoveryLedgerTest's own [attachRealField]:
     *  set InputMethodService's private started-connection field directly so
     *  [currentInputConnection] is a real, working connection without
     *  running the full board-build startup this test has no interest in. */
    private fun attachRealField(service: HorizKeebService, text: String): EditText {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val info = EditorInfo().apply { packageName = "com.example.aipredicttest" }
        val ic = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, ic)
        return editText
    }

    /** The real, private `engineHost` — the exact [EngineHost] instance
     *  `NativeTypingEngine.candidates()` calls `aiPredict` through. */
    private fun engineHostOf(service: HorizKeebService): EngineHost {
        val field = HorizKeebService::class.java.getDeclaredField("engineHost")
        field.isAccessible = true
        return field.get(service) as EngineHost
    }

    private fun lastAiPredictBeforeOf(service: HorizKeebService): String? {
        val field = HorizKeebService::class.java.getDeclaredField("lastAiPredictBefore")
        field.isAccessible = true
        return field.get(service) as String?
    }

    @Test
    fun `aiPredict attempts even when AiEngine reports capability unsupported`() {
        // Precondition: nothing in this process has ever run checkSupport(),
        // so cachedSupported sits at its documented default — exactly the
        // "no Gemini Nano on this device" state that used to make aiPredict
        // a permanent no-op via the wrong capability gate.
        assertFalse(
            "test precondition: AiEngine must report unsupported for this test to mean anything",
            AiEngine.isSupported(RuntimeEnvironment.getApplication())
        )
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        attachRealField(service, "hello world ")
        val host = engineHostOf(service)

        host.aiPredict("") { }

        // [lastAiPredictBefore] is only ever set AFTER the private-mode/
        // sensitive-field checks and the self-limiting guard both pass —
        // if the old AiEngine.isSupported() gate were still present it would
        // have returned early before reaching that assignment at all.
        assertEquals("hello world ", lastAiPredictBeforeOf(service))
    }

    @Test
    fun `a second aiPredict call with identical preceding text is dropped, not re-asked`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        attachRealField(service, "same text ")
        val host = engineHostOf(service)

        host.aiPredict("") { }
        var secondResult: String? = "unset"
        host.aiPredict("") { secondResult = it }

        assertNull(
            "a repeat ask for text identical to the last one must be dropped synchronously with a null result",
            secondResult
        )
    }
}
