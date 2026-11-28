package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [HorizKeebService.doAddNeverCorrectWord] used to be a pure set-add — `if
 * (word in existing) return` before touching anything else — so there was
 * ZERO frequency data for the "Never Correct" list, no matter how many times
 * a word got added. This pins the fix: [NeverCorrectStats.bump] must fire on
 * EVERY add, including a REPEAT add of a word already in the `no_correct`
 * CSV pref — exactly the shape both [NativeTypingEngine] revert call sites
 * (`revertChoice`/`onBackspaceIntercept`, via `EngineHost.addNeverCorrectWord`)
 * produce when the same word gets reverted more than once, and the one new
 * call site this wave adds nothing to cover for free.
 *
 * Reaches the private method via reflection — same technique
 * [HorizKeebServiceGestureToolsTest.performGestureAction] already uses for a
 * private `HorizKeebService` method — rather than standing up a whole
 * `NativeTypingEngine`/`EngineHost` wiring just to exercise a two-line glue
 * method.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceNeverCorrectStatsTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun addNeverCorrectWord(service: HorizKeebService, word: String) {
        val method = HorizKeebService::class.java.getDeclaredMethod("doAddNeverCorrectWord", String::class.java)
        method.isAccessible = true
        method.invoke(service, word)
    }

    private fun noCorrectCsv(service: HorizKeebService): List<String> {
        val prefs = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        return (prefs.getString("no_correct", "") ?: "").split(",").filter { it.isNotEmpty() }
    }

    private fun statCount(service: HorizKeebService, word: String): Int {
        val prefs = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        return NeverCorrectStats.count(NeverCorrectStats.load(prefs), word)
    }

    @Test
    fun `the first add bumps the counter to 1 and writes the CSV pref`() {
        val service = newService()
        addNeverCorrectWord(service, "teh")
        assertEquals(1, statCount(service, "teh"))
        assertEquals(listOf("teh"), noCorrectCsv(service))
    }

    @Test
    fun `a repeat add of the same word keeps bumping the counter, even though the CSV write short-circuits`() {
        val service = newService()
        addNeverCorrectWord(service, "teh")
        addNeverCorrectWord(service, "teh")
        addNeverCorrectWord(service, "teh")

        assertEquals(
            "every add must bump the stats counter, not just the first one that actually writes the pref",
            3, statCount(service, "teh")
        )
        // The exact old behaviour this guards against: doAddNeverCorrectWord
        // used to return immediately once a word was already present,
        // touching nothing else — so the CSV pref itself still holds the
        // word only once, same as before this change.
        assertEquals(listOf("teh"), noCorrectCsv(service))
    }

    @Test
    fun `adding two different words keeps their counters independent`() {
        val service = newService()
        addNeverCorrectWord(service, "teh")
        addNeverCorrectWord(service, "ok")
        addNeverCorrectWord(service, "teh")

        assertEquals(2, statCount(service, "teh"))
        assertEquals(1, statCount(service, "ok"))
    }

    @Test
    fun `an invalid word is rejected before either the pref or the stats are touched`() {
        val service = newService()
        addNeverCorrectWord(service, "not a word!")

        assertEquals(emptyList<String>(), noCorrectCsv(service))
        assertEquals(0, statCount(service, "not a word!"))
    }
}
