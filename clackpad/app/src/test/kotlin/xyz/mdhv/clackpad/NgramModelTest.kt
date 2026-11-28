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
        // (this assertion used to be vacuous: it compared a list with a copy of itself)
        assertEquals(ids("it", "costs").toList() + model.num, model.contextOf("it costs 5.", false).toList())
        assertEquals(listOf(model.bos), model.contextOf("it costs 5. ", false).toList())
    }

    @Test
    fun `a stop with nothing after it is not a sentence end yet, the whitespace after it makes it one`() {
        // The board arms its capitalisation on terminal punctuation FOLLOWED BY whitespace; the model must agree,
        // or "www." and "john.smith@gmail." and "It works." (caret right after the dot) get a sentence-start
        // list in the wrong case. Found in review: all three used to give [I, the, what, Tom, ...].
        assertEquals(listOf(model.bos) + ids("it", "works").toList(), model.contextOf("It works.", true).toList())
        assertEquals(ids("go", "to", "www").toList(), model.contextOf("go to www.", true).toList())
        assertEquals(listOf(model.bos), model.contextOf("It works. ", true).toList())
        assertEquals(listOf(model.bos), model.contextOf("It works.\n", true).toList())
        // ... and one closing quote or bracket may sit between the stop and the end of the text
        assertEquals(model.contextOf("He said go", true).toList(), model.contextOf("He said \"go.\"", true).toList())
        assertEquals(model.contextOf("see it", true).toList(), model.contextOf("(see it!)", true).toList())
        assertEquals(listOf(model.bos), model.contextOf("He said \"go.\" ", true).toList())
        // a stop in the middle of the text is a sentence end whatever follows it
        assertEquals(listOf(model.bos) + ids("hi").toList(), model.contextOf("Ok. hi", true).toList())
        assertEquals(listOf(model.bos) + ids("hi").toList(), model.contextOf("Ok. hi ", true).toList())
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
        // The brief's example, "how a" -> "are" FIRST, is NOT met: the training mix has more "how about" than
        // "how are" (docs/PREDICTION_BENCHMARK.md R19.8), so "about" leads and "are" is second. This pins what is
        // true, so a rebuild that changes it is noticed rather than assumed.
        assertEquals("about", complete("how ", "a")[0])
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

    // ── review fix-up (docs R19.10) ──────────────────────────────────────────────────────────────────

    @Test
    fun `a determiner is followed by words that follow it, not by the most frequent words of the language`() {
        // Backoff arithmetic used to put and / to / of / is / for ahead of every real follower of "the": the
        // centred, brightest chip of the strip read "and". The text has "the and" 8 times, "the same" 4,329.
        val function = listOf("and", "to", "of", "is", "for", "that", "in", "a")
        for (c in listOf("the ", "I saw the ", "of the ", "your ", "their ", "her ", "my ", "our ")) {
            val top = next(c).take(5)
            assertTrue("$c -> $top", top.none { it in function })
        }
        // ... also while a letter is typed: "the t" -> time, two, top; never "to" / "the"
        for (p in listOf("t", "a", "o")) {
            val out = complete("I saw the ", p).take(5)
            assertTrue("I saw the $p -> $out", out.none { it in function || it == "the" })
        }
        // a sparse context still pads with the common words: the guard only applies to a head that names enough
        assertEquals(8, next("hello zibblequonk ", false).size)
    }

    @Test
    fun `names that only the novels and the translation exercises know do not lead a completion`() {
        val cast = setOf("tom", "mary", "darcy", "zarathustra", "rochester", "elton", "brownlow", "elinor", "dashwood", "tobias", "bruno")
        for (p in listOf("t", "to", "d", "da", "z", "r", "ro", "e", "el", "b", "br")) {
            for (ctx in listOf("", "I need ", "ok ")) {
                val out = complete(ctx, p).take(5)
                assertTrue("'$ctx$p' -> $out", out.none { it in cast })
            }
        }
        assertTrue("the sentence starters hold no name: ${next("")}", next("").none { it in cast })
        assertTrue("... nor does the list after a question word: ${next("Did ")}", next("Did ").take(3).none { it in cast })
    }

    @Test
    fun `entity and placeholder artefacts of the training text are not suggested`() {
        // &amp; &lt;#&gt; <DECIMAL> and friends used to become the words amp, lt, gt, decimal: "i love you" -> amp.
        val artefacts = setOf("amp", "lt", "gt", "quot", "nbsp", "apos", "decimal")
        for (c in listOf("i love you ", "good night ", "I will call you ", "see you ", "thank you ", "let me ", "call me ",
            "hey ", "hello ", "happy ", "what time ", "I think ", "the ", "to ", "of the ", "")) {
            val out = next(c)
            assertTrue("$c -> $out", out.none { it in artefacts })
        }
        for (p in listOf("a", "l", "g", "q", "n", "d")) assertTrue(complete("I saw the ", p).take(3).none { it in artefacts })
    }

    @Test
    fun `a word follows itself only when the model stores that pair strongly`() {
        assertTrue("bye bye: ${next("bye ")}", "bye" in next("bye "))
        assertTrue("bye b: ${complete("bye ", "b")}", "bye" in complete("bye ", "b").take(3))
        // "the the" is a typo in the web text, stored weakly: neither as the next word nor as a completion
        assertFalse("the" in next("the "))
        assertFalse("the" in complete("the ", "t"))
        assertFalse("the" in complete("I saw the ", "th"))
        assertFalse("no" in next("no ", max = 12))
    }

    @Test
    fun `three words of context decide when the shorter contexts disagree`() {
        // 4-gram: attention deficit hyperactivity -> disorder; the last two words alone give "and"
        assertEquals("disorder", next("attention deficit hyperactivity ")[0])
        assertEquals("and", next("deficit hyperactivity ")[0])
        // the same for ordinary phrases
        assertEquals("doing", next("how are you ")[0])
        assertTrue("information in ${next("thanks for the ").take(3)}", "information" in next("thanks for the ").take(3))
        assertTrue("first" !in next("thanks for the ").take(3))
    }

    @Test
    fun `a comma is a token of its own and changes the prediction`() {
        assertEquals("and", next("good morning, ")[0])
        assertTrue(next("good morning, ") != next("good morning "))
        assertTrue("i'm" in next("hey, ").take(2))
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
