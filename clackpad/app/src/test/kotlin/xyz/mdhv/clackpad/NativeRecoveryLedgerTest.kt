package xyz.mdhv.clackpad

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * RECOVERY-NATIVE — end-to-end regression test for the fix that makes the
 * P8.1 typed-content recovery buffer work on the native (default, WebView-
 * free) keyboard.
 *
 * Before this fix, [HorizKeebService]'s `nativeListener` (a
 * [NativeKeyboardListener]) called `clearAuthored()` unconditionally from
 * `onChar`/`onBackspace`/`onSuggestionPicked`, so [authoredTail] — the
 * authorship ledger `doRecoveryHistory()` is the sole reader of — could never
 * hold anything a user typed on the native boards. Since native is the
 * SHIPPING default engine, that made the user-visible feature (Settings →
 * Recovery, and the native Recovery tools tab) dead in practice: turning the
 * setting on did nothing observable. This test drives the REAL
 * `nativeListener` object (via reflection to reach the private field — the
 * object itself is exercised exactly as HorizKeebService's own boards call
 * it, nothing here is a stand-in) against a REAL [android.view.inputmethod.
 * InputConnection] backed by a plain [EditText]'s `Editable`, so
 * `commitText`/`deleteSurroundingText`/`getSelectedText` are the genuine
 * Android implementations.
 *
 * Wiring the connection: [InputMethodService.getCurrentInputConnection] (the
 * accessor every capture/backspace path in HorizKeebService reads) returns
 * the package-private `mStartedInputConnection` field. Setting that field
 * directly — rather than driving the full bind/start-input lifecycle through
 * `doStartInput` — is deliberate: it gives `currentInputConnection` a real,
 * working connection without also invoking HorizKeebService's own
 * `onStartInputView`/board-build machinery, which expects a real WebView/
 * native view hierarchy this unit test has no interest in building.
 * [currentFieldPkg] and [currentPrivateMode] are therefore never touched by
 * this test either — both default to "" / false, which is a self-consistent
 * pair for a capture-then-immediately-read test like this one (the
 * [RecoveryItem.pkg] scoping check in `recoveryHistoryJson()` only needs
 * capture time and read time to agree, and here both are the untouched
 * default).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeRecoveryLedgerTest {

    /** RECOVERY_MIN_DELETE (tests/recovery-source.test.js pins this at 12) —
     *  a run this long, once fully deleted, must seal into one entry. */
    private val longRun = "!".repeat(14)

    /** Well under RECOVERY_MIN_DELETE — deleting this must produce nothing;
     *  the task's own "three chars" framing, kept as its own case so the
     *  threshold this fix must still respect is pinned by name, not just
     *  exercised incidentally by the longer run above. */
    private val shortRun = "!!!"

    private fun newArmedService(): HorizKeebService {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        // recovery_window ships "off" (P8.1's default posture — see
        // tests/recovery-source.test.js's own "shipped default is off" case);
        // arm it the same way a user flipping the Settings toggle on would.
        service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().putString("recovery_window", "60s").apply()
        // recoveryTtlMs (the field every note*/clearAuthored capture reads,
        // gating recoveryArmed()) is only refreshed on create/onStartInputView/
        // a doRecoveryHistory() read — .create() already ran against the
        // OLD ("off") pref above, so without this warm-up read every capture
        // below would silently no-op and this test would "pass" for the wrong
        // reason (nothing was ever armed, not "the threshold worked").
        recoveryEntries(service)
        return service
    }

    /** Gives [service] a real, working [android.view.inputmethod.
     *  InputConnection] — see this class's own header comment for why this
     *  sets the field directly instead of running the full start-input
     *  lifecycle. Returns the backing [EditText] so a test can assert on the
     *  actual field text too, though every assertion here goes through
     *  [doRecoveryHistory] instead — the ledger, not the field, is what P8.1
     *  guarantees never reads anything back out of the field it edited. */
    private fun attachRealField(service: HorizKeebService): EditText {
        val editText = EditText(service)
        editText.setText("")
        editText.setSelection(0)
        val info = EditorInfo().apply { packageName = "com.example.recoverytest" }
        val ic = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, ic)
        return editText
    }

    /** The real, private `nativeListener` — see this class's own header. */
    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    /** The real, private `engine()` accessor — the SAME [NativeTypingEngine]
     *  instance `nativeListener`/the real boards drive, wired to the real
     *  [HorizKeebService.engineHost] (→ [HorizKeebService.applyEngineOps]),
     *  not a fake — glide-wipes-recovery-ledger is a bug in THAT wiring. */
    private fun engineOf(service: HorizKeebService): NativeTypingEngine {
        val method = HorizKeebService::class.java.getDeclaredMethod("engine")
        method.isAccessible = true
        return method.invoke(service) as NativeTypingEngine
    }

    /** [HorizKeebService.doRecoveryHistory] — the sole reader of the ledger,
     *  and (per tests/recovery-source.test.js) the method that re-reads
     *  `recovery_window` on every call, so no separate "refresh the TTL"
     *  step is needed before this. */
    private fun recoveryEntries(service: HorizKeebService): JSONArray {
        val method = HorizKeebService::class.java.getDeclaredMethod("doRecoveryHistory")
        method.isAccessible = true
        return JSONArray(method.invoke(service) as String)
    }

    private fun typeThenDeleteAll(listener: NativeKeyboardListener, text: String) {
        for (ch in text) listener.onChar(ch.toString())
        // The delRunnable auto-repeat hold (NativeKeyboardView's own swipe/
        // hold-to-delete) calls listener.onBackspace() once per tick — this
        // reproduces that exactly, one call per character, all landing well
        // inside RECOVERY_COALESCE_MS of each other so they seal into ONE
        // entry, same as a real hold would.
        repeat(text.length) { listener.onBackspace() }
    }

    @Test
    fun `typing then a native hold-delete past RECOVERY_MIN_DELETE yields one recovery entry`() {
        val service = newArmedService()
        attachRealField(service)
        val listener = nativeListenerOf(service)

        typeThenDeleteAll(listener, longRun)

        val entries = recoveryEntries(service)
        assertEquals("expected exactly one sealed entry for a ${longRun.length}-char delete",
            1, entries.length())
        val entry = entries.getJSONObject(0)
        assertEquals(longRun, entry.getString("text"))
        assertEquals("delete", entry.getString("kind"))
    }

    @Test
    fun `a delete below RECOVERY_MIN_DELETE produces no entry, even on the native path`() {
        val service = newArmedService()
        attachRealField(service)
        val listener = nativeListenerOf(service)

        typeThenDeleteAll(listener, shortRun)

        assertEquals(0, recoveryEntries(service).length())
    }

    @Test
    fun `a native paste is never captured, even when later deleted in bulk`() {
        val service = newArmedService()
        attachRealField(service)
        val listener = nativeListenerOf(service)

        // onEditPasteClip -> doCommitPastedText -> clearAuthored(): the exact
        // "foreign text" body tests/recovery-source.test.js already pins for
        // the WebView/AndroidBridge path (P8.1: foreign text reaches the
        // field WITHOUT touching the ledger) — this is that same shared body,
        // reached from the native trackpad edit panel's clip strip instead of
        // the WebView's own clipboard/recovery panels.
        val pasted = "pasted content nobody typed on this keyboard"
        listener.onEditPasteClip(pasted)
        // Deleting it back out (well past RECOVERY_MIN_DELETE) must not
        // manufacture an entry: the ledger has nothing to attribute this text
        // to, so noteBackwardLoss finds an empty authoredTail and captures
        // zero characters, not the pasted ones.
        repeat(pasted.length) { listener.onBackspace() }

        assertTrue("a pasted-then-deleted run must never appear in recovery",
            recoveryEntries(service).length() == 0)
    }

    // ── glide-wipes-recovery-ledger ─────────────────────────────────────────
    // Before this fix, [HorizKeebService.applyEngineOps] (EngineHost.apply's
    // real body, reached by [NativeTypingEngine.commitGlide]/
    // [NativeTypingEngine.onGlideAlternativeTap]/[NativeTypingEngine.
    // applyCorrection]) called clearAuthored() UNCONDITIONALLY, so a glide
    // stroke wiped whatever the ledger held INSTEAD of adding to it — the
    // glide-typed word itself could never be recovered, and typing it then
    // deleting it produced no entry at all.

    @Test
    fun `a glide-typed word then a 14-char delete seals a recovery entry containing it`() {
        val service = newArmedService()
        val editText = attachRealField(service)
        val listener = nativeListenerOf(service)
        val engine = engineOf(service)

        // Same o->k stroke idiom NativeTypingEngineTest's own glide-commit
        // tests use — decoded against the engine's REAL shared corpus (not a
        // fake), so the exact word isn't pinned; what matters is that it
        // lands as one committed, keyboard-authored word.
        val centers = LinkedHashMap<Char, GlidePoint>().apply {
            for (i in 0 until 26) put('a' + i, GlidePoint(i * 100.0, 0.0))
        }
        val ox = centers['o']!!.x; val kx = centers['k']!!.x
        val path = (0..8).map { s -> GlidePoint(ox + (kx - ox) * (s / 8.0), 0.0) }
        engine.onGlide(listOf("o", "k"), path, centers, 100.0)

        // onGlide decodes on the real background executor, then commits via
        // handler.post — pump the main looper the same way DefineLookupTest
        // does for its own real background executor while waiting for both.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (editText.text.isEmpty() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        val glided = editText.text.toString()
        assertTrue("expected the glide stroke to commit a real word, got '$glided'", glided.isNotEmpty())

        // Pad the glide-authored text out to RECOVERY_MIN_DELETE (12) plus
        // margin — 14 chars total, the same "well past the threshold" framing
        // [longRun] uses above — with ordinary typed characters, all of it
        // still keyboard-authored either way. Then delete every one of those
        // 14 characters in one hold, same as [typeThenDeleteAll].
        val extra = StringBuilder()
        while (glided.length + extra.length < 14) { listener.onChar("x"); extra.append('x') }
        val fullText = glided + extra.toString()
        assertEquals(14, fullText.length)

        repeat(fullText.length) { listener.onBackspace() }

        val entries = recoveryEntries(service)
        assertEquals("expected exactly one sealed entry for a ${fullText.length}-char delete",
            1, entries.length())
        val entry = entries.getJSONObject(0)
        assertEquals(fullText, entry.getString("text"))
        assertTrue("the sealed entry must contain the glide-typed word — the fix this test pins",
            entry.getString("text").contains(glided))
    }
}
