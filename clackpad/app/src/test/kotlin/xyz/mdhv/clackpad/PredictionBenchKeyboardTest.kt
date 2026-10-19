package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Keeps the benchmark's typing surface honest in the ordinary suite (a few seconds): it must
 * behave like the keyboard the app ships, because every benchmark number rests on it. If the
 * view/engine wiring in HorizKeebService changes in a way this surface no longer mirrors,
 * these fail before a stale benchmark is trusted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PredictionBenchKeyboardTest {

    private fun kb() = PredictionBenchKeyboard(RuntimeEnvironment.getApplication())

    private fun typeLazy(k: PredictionBenchKeyboard, s: String) { for ((i, c) in s.withIndex()) k.typeLazy(c, i) }

    @Test
    fun `a new field starts with autocap on and the sentence starters showing`() {
        // round 19 (deliberate change): the empty-field strip used to be the fixed lower-case REST list
        // ("the and you ..."); it is now the n-gram model's sentence-start distribution, capitalised the way
        // the auto-capitalised keyboard would type it.
        val k = kb(); k.reset("")
        assertTrue(k.shiftActive())
        assertEquals(8, k.displayed().size)
        assertTrue(k.displayed().all { it[0].isUpperCase() })
        assertTrue("I" in k.displayed())
        assertTrue("The" in k.displayed())
    }

    @Test
    fun `autocap and the typo map work through the real view and engine`() {
        val k = kb(); k.reset("")
        typeLazy(k, "teh dog ")
        assertEquals("The dog ", k.text())
        assertEquals("teh", k.events.first().word)
        assertEquals("The", k.events.first().to)
    }

    @Test
    fun `a lone i becomes I and a missing apostrophe is restored`() {
        val k = kb(); k.reset("")
        typeLazy(k, "i dont know ")
        assertEquals("I don’t know ", k.text())
    }

    @Test
    fun `the strip shows the typed word first and tapping a suggestion commits it with a space`() {
        val k = kb(); k.reset("so ")
        k.typeChar('t', 0); k.typeChar('h', 1)
        val strip = k.displayed()
        assertEquals("th", strip.first())            // the view prepends what was typed
        assertFalse("th" == k.engineList.firstOrNull())
        val i = strip.indexOf("the")
        assertTrue("expected 'the' in $strip", i > 0)
        k.tap(i)
        assertEquals("so the ", k.text())
        assertEquals(0, k.events.size)               // a tapped word never goes through autocorrect
    }

    @Test
    fun `backspace right after an autocorrect restores what was typed (the engine's revert path)`() {
        val k = kb(); k.reset("so ")
        for ((i, c) in "teh ".withIndex()) k.typeChar(c, i)
        assertEquals("so the ", k.text())
        k.backspace()
        assertEquals("so teh ", k.text())
    }

    @Test
    fun `a comma gets its own space from the board, so the gold space after it is not typed`() {
        val k = kb(); k.reset("so ")
        k.typeChar('a', 0); k.typeChar(',', 1)
        assertEquals("so a, ", k.text())
    }

    @Test
    fun `engine list after two words is the model's ranking for both of them`() {
        // round 19 (deliberate change): the list used to be the bigram followers of the LAST word alone (what
        // follows "you"); it now uses the two words ("thank you" -> for / so / very).
        val k = kb(); k.reset("thank you ")
        val m = NativeSuggest.ngramModel(RuntimeEnvironment.getApplication())!!
        val want = m.rank(m.contextOf("thank you ", true), "", 8).map { m.text(it) }
        assertEquals(want, k.engineList)
        assertEquals(8, k.engineList.size)
        assertTrue("for" in k.engineList.take(3))
    }
}
