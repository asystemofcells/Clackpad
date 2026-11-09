package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 19 review fix-up — corrections as the BOARD produces them: the production [NativeKeyboardView] (its commit path, the
 * auto-space after a comma, auto-capitalisation) driving the production [NativeTypingEngine], key by key, through the benchmark's
 * typing surface ([PredictionBenchKeyboard]). The engine tests in [NativeTypingEngineTest] hand the engine a hand-built field; two
 * review findings (a word closed by a comma was never corrected, because the board's own space is already in the field when it
 * reports the word; the casing path ignored handles, e-mail addresses and paths) slipped past exactly because that field was not what
 * the board writes. These cases cannot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardCorrectionPathTest {

    private fun kb(before: String = "") = PredictionBenchKeyboard(RuntimeEnvironment.getApplication()).also { it.reset(before) }

    /** Lazy typist: no shift key, the board's auto-capitalisation alone decides the capitals. */
    private fun lazy(k: PredictionBenchKeyboard, s: String): String {
        for ((i, c) in s.withIndex()) k.typeLazy(c, i)
        return k.text()
    }

    /** Exact typist: every character as given. */
    private fun exact(k: PredictionBenchKeyboard, s: String): String {
        for ((i, c) in s.withIndex()) k.typeChar(c, i)
        return k.text()
    }

    // The board inserts the space after a comma itself, so a typist goes straight on with the next word.
    @Test
    fun `a word followed by a comma is corrected, capitalised and given its apostrophe`() {
        assertEquals("Hi Sarah, how are you ", lazy(kb(), "hi sarah,how are you "))
        assertEquals("No I don’t, but ok ", lazy(kb(), "no i dont,but ok "))
        assertEquals("Thanks Mike, see you ", lazy(kb(), "thanks mike,see you "))
        assertEquals("The, and ", lazy(kb(), "teh,and "))
        assertEquals("So the, and ", lazy(kb(), "so teh,and "))
        // the same sentence closed by a full stop, for comparison: the comma must behave the same way
        assertEquals("Hi Sarah. How are you ", lazy(kb(), "hi sarah. how are you "))
    }

    @Test
    fun `a fix on a word followed by a comma can be reverted from the chip and from backspace`() {
        val k = kb("so ")
        exact(k, "dont,")
        assertEquals("so don’t, ", k.text())
        k.engine.onPendingChoiceTap(true); k.drain()
        assertEquals("so dont, ", k.text())
        // retyping is left alone this session
        assertEquals("so dont, dont, ", exact(k, "dont,"))

        val j = kb("so ")
        exact(j, "dont,")
        assertEquals("so don’t, ", j.text())
        j.backspace()
        assertEquals("so dont, ", j.text())
    }

    @Test
    fun `handles hashtags e-mail addresses paths short links and ids keep their case`() {
        for (typed in listOf(
            "follow #sarah ",
            "follow @mike_k ",
            "my email is mike@work.com ",
            "my email is xq.sarah@company.com ",
            "ping chris_88@mail.com ",
            "the file is /home/john/docs ",
            "the file is C:\\users\\john\\docs ",
            "check u/mike ",
            "john2024 is my id ",
            "open https://t.co/abc ",
            "open bit.ly/abc ",
            "write to john@microsoft.com ",
            "see www.microsoft.com ",
        )) {
            val k = kb("so ")
            assertEquals("so $typed", exact(k, typed))
        }
    }

    @Test
    fun `the same names typed on their own are capitalised`() {
        assertEquals("so ask Sarah and Mike ", exact(kb("so "), "ask sarah and mike "))
        assertEquals("so tell John ", exact(kb("so "), "tell john "))
    }

    @Test
    fun `an e-mail or URL field leaves everything exactly as typed`() {
        val k = kb("so ")
        k.engine.onFieldStart("com.bench.field", false, false, code = false, rawText = true)
        assertEquals("so ask tom teh dont usa i'm ", exact(k, "ask tom teh dont usa i'm "))
    }

    @Test
    fun `an address field does not leak into the next ordinary field`() {
        val k = kb("so ")
        k.engine.onFieldStart("com.bench.field", false, false, code = false, rawText = true)
        exact(k, "teh ")
        k.reset("so ")
        assertEquals("so the ", exact(k, "teh "))
        assertTrue(k.engine.rawTextField.not())
    }
}
