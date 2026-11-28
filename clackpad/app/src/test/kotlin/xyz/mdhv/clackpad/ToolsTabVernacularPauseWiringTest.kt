package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * vern-pause-second-writer — end-to-end regression for the fix that routes
 * [ToolsTabVernacular]'s Pause/Resume button through the live engine instead
 * of writing `learned_words` straight to prefs a second time.
 *
 * Before this fix, the tab's button called `VernacularStore.togglePause(store())`
 * + `persist()` directly against `clackpad_prefs`, entirely bypassing
 * [NativeTypingEngine.toggleVernPauseHere] / [NativeVernacular.
 * togglePauseHere]'s synchronous read-modify-write (see that method's own
 * "vern-pause-not-persisted" doc). The bug this test pins is the REVERSE
 * clobber that design already documents: the live [NativeVernacular]
 * instance's in-memory `store` never learned about the tab's direct prefs
 * write, so its own next debounced [NativeVernacular.flushAndSave] of
 * ordinary learned words would silently overwrite `_offApps` back to the
 * pre-toggle state — a pause tapped in the Tools tab would spontaneously
 * un-pause itself the next time the user typed a word elsewhere.
 *
 * This drives the REAL [HorizKeebService.toolsHost] (the same object
 * [ToolsTabVernacular]'s Pause/Resume button calls through — reached here by
 * reflection, exactly like [NativeRecoveryLedgerTest] reaches the real
 * `nativeListener`/`engine()`), not a fake, so a regression back to the
 * direct-prefs body would actually fail this test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabVernacularPauseWiringTest {

    private val pkg = "com.example.formal"

    private fun newService(): HorizKeebService = Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun engineOf(service: HorizKeebService): NativeTypingEngine {
        val method = HorizKeebService::class.java.getDeclaredMethod("engine")
        method.isAccessible = true
        return method.invoke(service) as NativeTypingEngine
    }

    private fun toolsHostOf(service: HorizKeebService): ToolsHost {
        val field = HorizKeebService::class.java.getDeclaredField("toolsHost")
        field.isAccessible = true
        return field.get(service) as ToolsHost
    }

    /** Forces [NativeTypingEngine.ensureEngine]'s one-time [NativeVernacular.
     *  load] to run synchronously — the real trigger is the first word
     *  boundary on the background executor (see that method's own doc), but
     *  this test only needs the SIDE EFFECT (baseWordsLoaded=true, so
     *  [NativeTypingEngine.flushAndSave] below is not a silent no-op), not
     *  the threading itself. */
    private fun forceEngineLoaded(engine: NativeTypingEngine) {
        val method = NativeTypingEngine::class.java.getDeclaredMethod("ensureEngine")
        method.isAccessible = true
        method.invoke(engine)
    }

    private fun prefsOf(service: HorizKeebService) =
        service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    @Test
    fun `a tab toggle through the host persists, and a later flushAndSave does not revert it`() {
        val service = newService()
        val engine = engineOf(service)
        val host = toolsHostOf(service)

        // A focused field for [pkg] — the same thing that makes
        // ToolsTabVernacular's own `host.currentAppPackage()` read [pkg], and
        // what sets NativeVernacular.app so togglePauseHere() actually acts
        // on it (see NativeTypingEngine.onFieldStart).
        engine.onFieldStart(pkg, neverLearn = false, priv = false)
        forceEngineLoaded(engine)

        assertFalse("expected the app to start un-paused", VernacularStore.isPaused(prefsOf(service), pkg))

        // The exact call ToolsTabVernacular's Pause/Resume button now makes.
        val now = host.toggleVernPause(pkg)
        assertTrue("toggleVernPause must return the NEW (paused) state", now)
        assertTrue("the toggle must be visible to an independent prefs reader immediately",
            VernacularStore.isPaused(prefsOf(service), pkg))

        // The reverse clobber: ordinary vernacular learning in ANOTHER app,
        // followed by the same flush [onFinishInputView] triggers, must NOT
        // silently undo the pause this test just set. [engine.vern] is
        // mutated directly here (same idiom NativeVernacularTest's own
        // `vern.app = ...` / `vern.observe(...)` uses) rather than through
        // [NativeTypingEngine.onFieldStart]/[onWordFinalised], which would
        // dispatch onto the real background executor — this test only needs
        // the SAME [store] a real word boundary would mutate, deterministically,
        // not that dispatch.
        engine.vern.app = "com.example.other"
        engine.vern.observe("hello")
        engine.flushAndSave()

        assertTrue("a later learned-word flush must not clobber a pause set through the Tools tab host",
            VernacularStore.isPaused(prefsOf(service), pkg))
    }

    @Test
    fun `toggling back through the host resumes and that too survives a flush`() {
        val service = newService()
        val engine = engineOf(service)
        val host = toolsHostOf(service)

        engine.onFieldStart(pkg, neverLearn = false, priv = false)
        forceEngineLoaded(engine)

        assertTrue("first toggle should pause", host.toggleVernPause(pkg))
        val resumedNow = host.toggleVernPause(pkg)
        assertFalse("second toggle should resume", resumedNow)
        assertFalse(VernacularStore.isPaused(prefsOf(service), pkg))

        engine.vern.app = "com.example.other"
        engine.vern.observe("world")
        engine.flushAndSave()

        assertFalse("a resumed app must stay resumed across a later flush",
            VernacularStore.isPaused(prefsOf(service), pkg))
    }
}
