package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.mdhv.clackpad.PredictionBenchMetrics as M

/**
 * The benchmark's metric code on toy cases whose answers are worked out by hand
 * (the comments show the arithmetic). Runs in the normal suite: no engine, no
 * Android. The same cases are mirrored in scripts/prediction_bench/tests.
 */
class PredictionBenchMetricsTest {

    @Test
    fun `rankOf is 1-based, case and apostrophe insensitive, 0 when absent`() {
        val list = listOf("the", "and", "don't", "you")
        assertEquals(1, M.rankOf("The", list))
        assertEquals(3, M.rankOf("don’t", list))     // curly apostrophe folded
        assertEquals(0, M.rankOf("cat", list))
        assertEquals(0, M.rankOf("I", listOf("i", "am"), exactCase = true))   // case-exact: "i" is not "I"
        assertEquals(1, M.rankOf("i", listOf("i", "am"), exactCase = true))
    }

    @Test
    fun `hit rates and MRR on four items with ranks 1, absent, 3, 2`() {
        val ranks = listOf(1, 0, 3, 2)
        // top-1: only rank 1 -> 1/4 ; top-3: ranks 1,3,2 -> 3/4
        assertEquals(0.25, ranks.map { M.hitAt(it, 1) }.average(), 1e-12)
        assertEquals(0.75, ranks.map { M.hitAt(it, 3) }.average(), 1e-12)
        // MRR@8 = (1 + 0 + 1/3 + 1/2) / 4 = 1.8333../4
        assertEquals((1.0 + 1.0 / 3 + 0.5) / 4, ranks.map { M.reciprocalRank(it, 8) }.average(), 1e-12)
        // with the list cut at 2 entries the rank-3 hit no longer counts: (1 + 0 + 0 + 1/2) / 4 = 0.375
        assertEquals(0.375, ranks.map { M.reciprocalRank(it, 2) }.average(), 1e-12)
    }

    @Test
    fun `ksr is one minus keys over plain keys`() {
        assertEquals(0.3, M.ksr(7, 10), 1e-12)
        assertEquals(0.0, M.ksr(10, 10), 1e-12)
        assertEquals(-0.1, M.ksr(11, 10), 1e-12)    // suggestions that cost more than they save are negative
        assertEquals(0.0, M.ksr(0, 0), 1e-12)
    }

    @Test
    fun `percentile is nearest-rank on an unsorted sample`() {
        val s = longArrayOf(5, 1, 4, 2, 3)
        assertEquals(3L, M.percentile(s, 50.0))   // ceil(0.5*5)=3rd smallest
        assertEquals(5L, M.percentile(s, 95.0))   // ceil(4.75)=5th
        assertEquals(1L, M.percentile(s, 0.0))    // rank clamps to 1
        assertEquals(0L, M.percentile(LongArray(0), 50.0))
        assertEquals(longArrayOf(5, 1, 4, 2, 3).toList(), s.toList())   // input untouched
    }

    @Test
    fun `bootstrap of a constant is that constant`() {
        val ci = M.clusterBootstrapMean(listOf("a", "a", "b", "c"), doubleArrayOf(1.0, 1.0, 1.0, 1.0))
        assertEquals(1.0, ci.value, 0.0); assertEquals(1.0, ci.lo, 0.0); assertEquals(1.0, ci.hi, 0.0)
        assertEquals(4, ci.n); assertEquals(3, ci.docs)
    }

    @Test
    fun `bootstrap over two documents can only produce 0, 0_5 or 1 so the interval is exactly 0 to 1`() {
        // docs a=[1,1], b=[0,0]: resampling two documents gives (a,a)=1, (a,b)=(b,a)=0.5, (b,b)=0
        // with probabilities 1/4, 1/2, 1/4, so the 2.5% / 97.5% points of 1000 draws are 0 and 1.
        val ci = M.clusterBootstrapMean(listOf("a", "a", "b", "b"), doubleArrayOf(1.0, 1.0, 0.0, 0.0))
        assertEquals(0.5, ci.value, 1e-12)
        assertEquals(0.0, ci.lo, 0.0)
        assertEquals(1.0, ci.hi, 0.0)
    }

    @Test
    fun `ratio statistic is sum of numerators over sum of denominators`() {
        // docs a: num 1 den 2, b: num 2 den 2 -> 3/4
        val ci = M.clusterBootstrapRatio(listOf("a", "b"), doubleArrayOf(1.0, 2.0), doubleArrayOf(2.0, 2.0))
        assertEquals(0.75, ci.value, 1e-12)
    }

    @Test
    fun `bootstrap is deterministic for a seed and a single document degenerates`() {
        val docs = (0 until 40).map { "d${it % 8}" }
        val vals = DoubleArray(40) { if (it % 3 == 0) 1.0 else 0.0 }
        assertEquals(M.clusterBootstrapMean(docs, vals), M.clusterBootstrapMean(docs, vals))
        val one = M.clusterBootstrapMean(listOf("x", "x"), doubleArrayOf(1.0, 0.0))
        assertEquals(0.5, one.value, 1e-12); assertEquals(0.5, one.lo, 0.0); assertEquals(0.5, one.hi, 0.0)
        assertTrue(M.clusterBootstrapMean(emptyList(), DoubleArray(0)).value.isNaN())
    }

    @Test
    fun `truncateCtx keeps the last n words and the raw text between them`() {
        assertEquals("you doing ", M.truncateCtx("how are you doing ", 2))
        assertEquals("", M.truncateCtx("how are you doing ", 0))
        assertEquals("how are you ", M.truncateCtx("Hi, how are you ", 3))
        assertEquals("Hi, how ", M.truncateCtx("Hi, how ", 5))           // fewer words than asked: unchanged
        assertEquals("don't stop ", M.truncateCtx("please don't stop ", 2))   // an apostrophe word is one word
    }

    // ── the KSR user model on a toy surface ─────────────────────────────────

    /** Dictionary order = rank. strip = first three dictionary words that extend the typed prefix
     *  (empty prefix: the first three words). [autocorrect] rewrites "teh" to "the" at a space. */
    private class Toy(val autocorrect: Boolean = false) : M.Surface {
        val dict = listOf("the", "that", "cat", "car", "cart")
        var field = ""
        var prefix = ""
        var lastFrom: String? = null
        override fun typeChar(c: Char, idx: Int) {
            field += c
            if (c.isLetter()) prefix += c
            else {
                if (autocorrect && c == ' ' && prefix == "teh") {
                    field = field.dropLast(4) + "the "
                    lastFrom = "teh"
                }
                prefix = ""
            }
        }
        override fun strip(): List<String> = dict.filter { it.length > prefix.length && it.startsWith(prefix) }.take(3)
        override fun tap(index: Int) {
            val w = strip()[index]
            field = field.dropLast(prefix.length) + w + " "
            prefix = ""
        }
        override fun backspace() {
            val f = lastFrom
            if (f != null && field.endsWith("the ")) { field = field.dropLast(4) + f + " "; lastFrom = null; return }
            field = field.dropLast(1)
            if (prefix.isNotEmpty()) prefix = prefix.dropLast(1)
        }
        override fun text() = field
    }

    @Test
    fun `ksr loop - two taps for 'the cat'`() {
        // "the": strip at word start = [the, that, cat] -> tap (1 key, commits "the ").
        // "cat": strip = [the, that, cat] again -> tap (1 key). keys = 2, plain = 7 chars.
        val r = M.runKsr("the cat", Toy())
        assertEquals(2, r.keys); assertEquals(7, r.plainKeys); assertEquals(2, r.taps); assertEquals(0, r.undos)
        assertTrue(r.finalOk)
        assertEquals(1.0 - 2.0 / 7, M.ksr(r.keys, r.plainKeys), 1e-12)
    }

    @Test
    fun `ksr loop - 'cart' needs one letter then a tap with three slots, four keys with one slot`() {
        // k=3: start strip [the,that,cat] misses; type "c" (1) -> strip [cat,car,cart] has cart -> tap (2).
        assertEquals(2, M.runKsr("cart", Toy(), k = 3).keys)
        // k=1: c -> [cat] ; a -> [cat] ; r -> [cart]: tap after typing 3 letters: 3 + 1 = 4 keys, no saving.
        assertEquals(4, M.runKsr("cart", Toy(), k = 1).keys)
    }

    @Test
    fun `ksr loop - punctuation straight after a tapped word costs a backspace`() {
        // "cat." : the strip at word start is [the, that, cat] -> tap cat (1) -> field "cat "; the "."
        // needs that auto-inserted space deleted (2) and is then typed (3): 3 keys against 4 plain.
        val r = M.runKsr("cat.", Toy())
        assertEquals(3, r.keys); assertEquals(4, r.plainKeys); assertTrue(r.finalOk)
        assertEquals(0.25, M.ksr(r.keys, r.plainKeys), 1e-12)
    }

    @Test
    fun `ksr loop - an autocorrect the user did not want costs one undo`() {
        // "teh x": t,e,h (3 keys, no suggestions for them), space (4) -> engine turns it into "the " ->
        // user taps backspace (5), which restores "teh " -> then 'x' (6).
        val r = M.runKsr("teh x", Toy(autocorrect = true), k = 3)
        assertEquals(1, r.undos); assertEquals(6, r.keys); assertTrue(r.finalOk)
    }

    @Test
    fun `strict ksr needs the exact case, lenient does not`() {
        val toy = object : M.Surface {
            var field = ""
            var prefix = ""
            override fun typeChar(c: Char, idx: Int) { field += c; if (c.isLetter()) prefix += c else prefix = "" }
            override fun strip() = if (prefix.isEmpty()) listOf("the") else emptyList()
            override fun tap(index: Int) { field += "the "; prefix = "" }
            override fun backspace() { field = field.dropLast(1) }
            override fun text() = field
        }
        // gold "The": strict does not take "the" (4 keys... T,h,e = 3 keys), lenient taps it (1 key, field "the ").
        val strict = M.runKsr("The", toy, strict = true)
        assertEquals(3, strict.keys); assertFalse(strict.taps > 0)
        val toy2 = object : M.Surface {
            var field = ""
            var prefix = ""
            override fun typeChar(c: Char, idx: Int) { field += c; if (c.isLetter()) prefix += c else prefix = "" }
            override fun strip() = if (prefix.isEmpty()) listOf("the") else emptyList()
            override fun tap(index: Int) { field += "the "; prefix = "" }
            override fun backspace() { field = field.dropLast(1) }
            override fun text() = field
        }
        val lenient = M.runKsr("The", toy2, strict = false)
        assertEquals(1, lenient.keys); assertEquals(1, lenient.taps)
    }

    @Test
    fun `comma auto space costs nothing and is excluded from the plain count`() {
        val toy = object : M.Surface {
            var field = ""
            override val commaAutoSpace = true
            override fun typeChar(c: Char, idx: Int) { field += c; if (c == ',') field += ' ' }
            override fun strip() = emptyList<String>()
            override fun tap(index: Int) {}
            override fun backspace() { field = field.dropLast(1) }
            override fun text() = field
        }
        // "a, b": 'a' ',' (board adds the space) 'b' = 3 keys; plain keys = 4 chars - 1 auto space = 3
        val r = M.runKsr("a, b", toy)
        assertEquals(3, r.keys); assertEquals(3, r.plainKeys); assertTrue(r.finalOk)
    }
}
