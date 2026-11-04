package xyz.mdhv.clackpad

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round 30 lane B: the typing engine's pure helpers against giant dictionaries, hostile CSV values and silly clocks. */
class InputFuzzEnginesTest {

    private fun word(r: Random, n: Int): String { val sb = StringBuilder(); repeat(n) { sb.append('a' + r.nextInt(26)) }; return sb.toString() }

    private val base = listOf("the", "and", "that", "you", "not", "with", "have", "this", "from", "people", "weather", "situation", "attached")

    private fun ac(userWords: String = "", noCorrect: String = ""): Autocorrect = Autocorrect().also {
        it.baseWords = base; it.userWords = userWords; it.noCorrect = noCorrect; it.applyDict()
    }

    @Test(timeout = 60_000) fun `a 100k word personal dictionary builds and answers within a latency bound`() {
        val r = FuzzKit.rng(31)
        val words = (0 until 100_000).map { word(r, 3 + r.nextInt(9)) }
        val csv = words.joinToString(",")
        val t0 = System.nanoTime()
        val a = FuzzKit.within(40_000, "applyDict 100k") { ac(csv, words.take(50_000).joinToString(",")) }
        val build = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        repeat(200) { a.fixFor("teh"); a.fixFor("wether"); a.fixFor("situaton"); a.fixFor(words[it]) }
        val perCall = (System.nanoTime() - t1) / 1_000_000 / 800.0
        println("InputFuzzEngines: applyDict(100k)=${build}ms, fixFor=${"%.2f".format(perCall)}ms")
        assertTrue("fixFor averaged ${perCall}ms with 100k user words", perCall < 25.0)
    }

    @Test(timeout = 60_000) fun `hostile CSV values for user_words and no_correct do not throw or hang`() {
        val csvs = FuzzKit.NASTY_STRINGS + listOf(
            ",".repeat(5_000_000), "a,".repeat(2_000_000), FuzzKit.hugeString(10_000_000), " , \t,\u0000,".repeat(100_000), "😀,".repeat(300_000),
        )
        for (c in csvs) {
            FuzzKit.within(30_000, "csv ${c.take(8)}…(${c.length})") {
                val a = ac(c, c)
                a.fixFor("teh"); a.fixFor(c.take(40)); a.isProtected(c.take(40)); a.candidatesFor(c.take(40), 2.0)
            }
        }
    }

    @Test(timeout = 60_000) fun `fixFor survives hostile words`() {
        val a = ac()
        for (w in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(200_000) + "a".repeat(5000)) {
            FuzzKit.within(10_000, "fixFor ${w.take(8)}") {
                a.fixFor(w); a.correctionFor(w); a.contractionFor(w); a.candidatesFor(w, 3.0); a.fatFingerFix(w); a.wordRank(w)
                WordCtx.parse(w, w, w)
            }
        }
    }

    @Test fun `wpm and the meter tolerate negative zero and overflowing numbers`() {
        for (c in listOf(Long.MIN_VALUE, -1, 0, 19, 20, Long.MAX_VALUE)) for (ms in listOf(Long.MIN_VALUE, -1, 0, 14_999, 15_000, Long.MAX_VALUE)) {
            val w = WpmMath.wpm(c, ms)
            if (w != null) assertTrue("wpm($c,$ms)=$w", w.isFinite() && w >= 0)
        }
        val m = WpmMath.Meter()
        val times = listOf(0L, 1, -1, Long.MAX_VALUE, Long.MIN_VALUE, 5, 1_000_000, 3, Long.MAX_VALUE - 1)
        for (t in times) { m.key(t); m.backspace(t); m.key(t, Int.MAX_VALUE); m.key(t, -5) }
        val s = m.drain()
        assertTrue("active ms must not go negative: $s", s.activeMs >= 0)
        m.finish()
        // a clock that runs backwards never counts negative typing time
        val back = WpmMath.Meter()
        back.key(10_000); back.key(9_000); back.key(8_000)
        assertTrue(back.drain().activeMs >= 0)
    }

    @Test fun `trend ignores NaN and infinity`() {
        val nan = List(14) { if (it % 2 == 0) Double.NaN else 50.0 }
        WpmMath.trend(nan); WpmMath.trend(List(14) { Double.POSITIVE_INFINITY }); WpmMath.trend(emptyList()); WpmMath.trend(List(14) { 1.0 }, window = 0); WpmMath.trend(List(14) { 1.0 }, window = -3)
    }

    @Test fun `lang guess handles surrogates, controls and giant words`() {
        for (w in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(2_000_000, 'я')) {
            FuzzKit.within(10_000, "langguess") {
                LangGuess.script(w); LangGuess.of(w, { false }, "off", { false }); LangGuess.of(w, { true }, "hi", { true }); LangGuess.label(w)
            }
        }
        assertEquals("script:Cyrl", LangGuess.script("‮привет"))
        assertNull(LangGuess.script("😀"))
    }
}
