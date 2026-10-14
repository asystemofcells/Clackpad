package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The function-word supplement (`assets/defs/function_words.txt`) behind
 * [Dict.lookup], against the REAL bundled assets: WordNet has no articles,
 * pronouns, prepositions or conjunctions at all, so without it "the" — the
 * most common word in English — had no entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictFunctionWordsTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test
    fun `the resolves in any capitalisation`() {
        for (q in listOf("the", "The", "THE", "  the ")) {
            val e = Dict.lookup(ctx, q)
            assertNotNull("'$q' must resolve", e)
            assertEquals("the", e!!.word)
            assertEquals("article", e.senses.first().pos)
            assertTrue(e.senses.all { it.gloss.isNotBlank() })
        }
    }

    @Test
    fun `because is a conjunction with genuine synonyms`() {
        val e = Dict.lookup(ctx, "because")
        assertNotNull(e)
        val first = e!!.senses.first()
        assertEquals("conjunction", first.pos)
        assertTrue("expected 'since' among ${first.syn}", "since" in first.syn)
        assertTrue(Dict.isFunctionWord(ctx, "Because"))
    }

    @Test
    fun `a WordNet word is still resolved by WordNet alone`() {
        assertFalse(Dict.isFunctionWord(ctx, "run"))
        val e = Dict.lookup(ctx, "run")
        assertNotNull(e)
        assertEquals("run", e!!.word)
        assertEquals("n", e.senses.first().pos)
        assertEquals("a score in baseball made by a runner touching all four bases safely", e.senses.first().gloss)
        // An inflection still peels back to the WordNet lemma.
        assertEquals("happy", Dict.lookup(ctx, "happier")?.word)
    }

    @Test
    fun `WordNet's own senses for a function word are kept, after the function-word ones`() {
        val e = Dict.lookup(ctx, "in")!!
        assertEquals("preposition", e.senses.first().pos)
        assertTrue(
            "WordNet's 'inch' sense must survive the merge: ${e.senses.map { it.gloss }}",
            e.senses.any { "inch" in it.syn },
        )
    }

    @Test
    fun `a bad WordNet alias is not followed for a function word`() {
        // WordNet aliases "was" to "wa" (Washington) and "does" to "doe" (a deer).
        val was = Dict.lookup(ctx, "was")!!
        assertEquals("was", was.word)
        assertTrue(was.senses.none { it.syn.any { s -> "Washington" in s } })
        val does = Dict.lookup(ctx, "does")!!
        assertEquals("does", does.word)
        assertTrue(does.senses.none { "female" in it.gloss })
    }

    @Test
    fun `single letters and curly-apostrophe contractions resolve`() {
        assertEquals("a", Dict.lookup(ctx, "a")?.word)
        assertEquals("i", Dict.lookup(ctx, "I")?.word)
        assertEquals("don't", Dict.lookup(ctx, "don’t")?.word)
        assertEquals("I'm", DictEntryRenderer.displayHeadword(Dict.lookup(ctx, "I'm")!!.word))
    }

    @Test
    fun `every supplement row parses into well-formed senses`() {
        val rows = ctx.assets.open("defs/function_words.txt").bufferedReader(Charsets.UTF_8).readLines()
        assertTrue("expected about 250 function words, got ${rows.size}", rows.size >= 250)
        for (row in rows) {
            val word = row.substringBefore('\t')
            assertEquals("keys are stored lowercase: '$word'", word.lowercase(), word)
            val e = Dict.lookup(ctx, word)
            assertNotNull("'$word' must resolve", e)
            assertTrue("'$word' needs at least one sense", e!!.senses.isNotEmpty())
            for (s in e.senses) {
                assertTrue("'$word' has a sense with no part of speech", s.pos.isNotBlank())
                assertTrue("'$word' has a sense with no gloss", s.gloss.isNotBlank())
                assertTrue("'$word' lists itself as its own synonym", word !in s.syn)
            }
        }
    }
}
