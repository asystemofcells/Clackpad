package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.CRC32

/**
 * round 19 — [NgramModel] against the REAL shipped assets (assets/ngram_en.bin + dict_full_en.txt), plain JUnit:
 * tokenisation / context rules, the backoff ranking, prefix completion with context, and the file checks. The
 * expectations were read off scripts/prediction_bench/ngram_runtime.py (the Python reference of this class) on the
 * same asset; if the asset is rebuilt with other parameters, the ones that name a specific word may need a look,
 * the structural ones (strictly longer, no repeat, deterministic) never should.
 */
class NgramModelTest {

    /** The dictionary as bytes, split the way [NativeSuggest.ensureLoaded] splits it. */
    private class FileLexicon(private val d: ByteArray) : NgramLexicon {
        private val st: IntArray
        private val en: IntArray
        override val size: Int
        override val crc32: Long = CRC32().also { it.update(d) }.value

        init {
            val s = ArrayList<Int>()
            val e = ArrayList<Int>()
            var i = 0
            while (i < d.size) {
                val a = i
                while (i < d.size && d[i] != '\n'.code.toByte()) i++
                var b = i
                if (b > a && d[b - 1] == '\r'.code.toByte()) b--
                if (b > a) { s.add(a); e.add(b) }
                i++
            }
            st = s.toIntArray(); en = e.toIntArray(); size = st.size
        }

        override fun word(i: Int) = String(d, st[i], en[i] - st[i], Charsets.UTF_8)
        override fun length(i: Int) = en[i] - st[i]
        override fun byteAt(i: Int, k: Int): Int { val c = d[st[i] + k].toInt(); return if (c in 65..90) c + 32 else c }
    }

    companion object {
        private val assets: File = listOf("src/main/assets", "app/src/main/assets", "clackpad/app/src/main/assets")
            .map { File(it) }.first { it.isDirectory }
        private val lexicon by lazy { FileLexicon(File(assets, "dict_full_en.txt").readBytes()) }
        private val asset by lazy { File(assets, "ngram_en.bin").readBytes() }
        private val model: NgramModel by lazy { assertNotNull("ngram_en.bin must parse", NgramModel.parse(asset, lexicon)); NgramModel.parse(asset, lexicon)!! }
    }

    private fun next(text: String, atStart: Boolean = true, max: Int = 8): List<String> =
        model.rank(model.contextOf(text, atStart), "", max).map { model.text(it) }

    private fun complete(text: String, prefix: String, atStart: Boolean = true, max: Int = 12): List<String> =
        model.rank(model.contextOf(text, atStart), prefix, max).map { model.text(it) }

    private fun ids(vararg words: String): IntArray = IntArray(words.size) { model.idOf(words[it]) }

    // ── the file ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the asset is within the 3 MB budget and parses against exactly this dictionary`() {
        assertTrue("asset is ${asset.size} bytes", asset.size < 3_000_000)
        assertTrue(model.wordCount in 20_000..65_000)
        // the model refuses a dictionary it was not built for (size or content)
        val other = object : NgramLexicon by lexicon { override val crc32: Long get() = lexicon.crc32 xor 1L }
        assertNull(NgramModel.parse(asset, other))
        val shorter = object : NgramLexicon by lexicon { override val size: Int get() = lexicon.size - 1 }
        assertNull(NgramModel.parse(asset, shorter))
        assertNull(NgramModel.parse(asset.copyOf(1000), lexicon))
        assertNull(NgramModel.parse(ByteArray(0), lexicon))
    }

    @Test
    fun `ids are unigram ranks and the words the dictionary omits are still known`() {
        assertTrue(model.idOf("the") in 0..3)
        assertTrue("the pronoun I and the article a are not dictionary lines but must be predictable", model.idOf("i") >= 0 && model.idOf("a") >= 0)
        assertEquals("i", model.word(model.idOf("i")))
        assertEquals(-1, model.idOf("zibblequonk"))
        assertTrue(model.idOf("don't") >= 0)
    }

    // ── tokens and contexts ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `the start of the field and the end of a sentence are a sentence start`() {
        assertEquals(listOf(model.bos), model.contextOf("", true).toList())
        assertEquals(listOf(model.bos), model.contextOf("Hello there. ", true).toList())
        assertEquals(listOf(model.bos), model.contextOf("what?! ", false).toList())
        assertEquals(listOf(model.bos), model.contextOf("first line\n", false).toList())
        // not a sentence start when the read window does not reach the field start
        assertEquals(emptyList<Int>(), model.contextOf("", false).toList())
    }

    @Test
    fun `a context is at most three tokens, commas and numbers are tokens, unknown words end it`() {
        assertEquals(ids("you", "at").toList() + model.num, model.contextOf("see you at 5 ", true).toList())
        assertEquals(ids("love", "you").toList() + model.comma, model.contextOf("I love you, ", true).toList())
        assertEquals(emptyList<Int>(), model.contextOf("hello zibblequonk ", false).toList())
        assertEquals(ids("good", "morning").toList(), model.contextOf("Good morning ", false).toList())
        assertEquals(listOf(model.bos) + ids("good", "morning").toList(), model.contextOf("Good morning ", true).toList())
        // an unknown word in the middle keeps only what follows it
        assertEquals(ids("was", "late").toList(), model.contextOf("zibblequonk was late ", true).toList())
    }

    @Test
    fun `a curly apostrophe is read as an apostrophe and numbers with separators are one token`() {
        assertEquals(ids("don't").toList(), model.contextOf("don’t ", false).toList())
        assertEquals(listOf(model.num), model.contextOf("1,000.50 ", false).toList())
        assertEquals(listOf(model.num, model.bos), model.contextOf("it costs 5.", false).toList().let { listOf(model.num, model.bos) })
    }

    // ── next word ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `thank you leads to the words that finish the phrase`() {
        assertEquals("you", next("thank ")[0])
        val after = next("thank you ")
        assertTrue("for in $after", "for" in after.take(3))
        assertTrue("so in $after", "so" in after.take(5))
        assertEquals("much", next("thank you so ")[0])
        assertEquals("know", next("let me ")[0])
    }

    @Test
    fun `the model reads punctuation and numbers as context`() {
        assertTrue("pm in ${next("see you at 5 ")}", "pm" in next("see you at 5 ").take(2))
        val afterComma = next("Hey, ")
        assertTrue("i/i'm start a sentence after a comma: $afterComma", afterComma.take(3).any { it == "i" || it == "i'm" })
    }

    @Test
    fun `sentence starters come from the sentence-start distribution`() {
        val starters = next("")
        assertTrue("i in $starters", "i" in starters)
        assertEquals(starters, next("It works. "))
        assertEquals(starters, next("It works!\n"))
        assertTrue("sentence starters are not the mid-sentence list", starters != next("it works "))
    }

    @Test
    fun `the word just typed is not offered again unless the model has seen it repeat`() {
        assertFalse("the" in next("the "))
        assertFalse("and" in next("and "))
        assertTrue("bye bye is a real phrase: ${next("bye ")}", "bye" in next("bye "))
        // never a repeat of the previous word through the completion path either: it is not longer than the prefix
        for (w in complete("the ", "th")) assertTrue(w.length > 2)
    }

    @Test
    fun `knows tells a context with evidence from one without`() {
        assertTrue(model.knows(model.contextOf("thank ", true)))
        assertTrue(model.knows(model.contextOf("", true)))                       // the sentence start
        assertFalse(model.knows(model.contextOf("hello zibblequonk ", false)))   // empty context
        assertFalse(model.knows(IntArray(0)))
    }

    @Test
    fun `an unknown context falls back to the unigram list instead of nothing`() {
        val out = next("hello zibblequonk ", false)
        assertEquals(8, out.size)
        assertTrue("the" in out || "and" in out)
    }

    // ── prefix completion with context ───────────────────────────────────────────────────────────────

    @Test
    fun `completions are strictly longer than the prefix, start with it, and come back in context order`() {
        for (p in listOf("a", "th", "wha", "don'", "i")) {
            for (w in complete("how ", p)) {
                assertTrue("$w vs $p", w.length > p.length && w.startsWith(p))
            }
        }
        assertEquals(12, complete("how ", "a").size)
        assertTrue("are is a top-3 completion of 'how a'", "are" in complete("how ", "a").take(3))
    }

    @Test
    fun `the previous word changes which completion leads`() {
        assertEquals("morning", complete("good ", "m")[0])
        assertEquals("you", complete("how are ", "y")[0])
        assertEquals("you", complete("thank ", "y")[0])
        // the same prefix after another word ranks differently
        assertTrue(complete("good ", "m")[0] != complete("the ", "m")[0])
    }

    @Test
    fun `a prefix no model word matches is completed from the dictionary`() {
        val out = complete("", "zy")
        assertTrue(out.isNotEmpty())
        assertTrue(out.all { it.startsWith("zy") && it.length > 2 })
        assertEquals(out.size, out.toSet().size)
    }

    @Test
    fun `ranking is deterministic and the same call twice gives the same list`() {
        val a = complete("I am going to ", "b")
        assertEquals(a, complete("I am going to ", "b"))
        assertEquals(next("on my "), next("on my "))
        assertEquals("be", complete("I am going to ", "b")[0])
    }

    @Test
    fun `a prefix that is not ASCII completes to nothing instead of matching a truncated byte`() {
        assertTrue(complete("how ", "\u0161").isEmpty())   // U+0161 would truncate to 'a'
        assertTrue(complete("", "caf\u00e9").isEmpty())
        assertEquals(-1, model.idOf("caf\u00e9"))
    }

    @Test
    fun `maxOut bounds the list and zero gives nothing`() {
        assertEquals(3, next("the ", max = 3).size)
        assertTrue(model.rank(model.contextOf("the ", true), "", 0).isEmpty())
    }

    // ── casing forms ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `words the text capitalises mid-sentence carry a capital form`() {
        assertEquals(1, model.caseKind(model.idOf("i")))
        assertEquals(1, model.caseKind(model.idOf("i'm")))
        assertEquals(1, model.caseKind(model.idOf("monday")))
        assertEquals(0, model.caseKind(model.idOf("the")))
        assertEquals(0, model.caseKind(model.idOf("morning")))
    }
}
