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
        assertFalse(Dict.isFunctionWord(ctx, "light"))
        assertEquals(0, Dict.ownSenseCount(ctx, "cheerful"))
        val e = Dict.lookup(ctx, "cheerful")
        assertNotNull(e)
        assertEquals("cheerful", e!!.word)
        assertEquals("adj", e.senses.first().pos)
        // WordNet's whole definition now (the old shards cut it at the first clause).
        assertTrue(e.senses.first().gloss, e.senses.first().gloss.startsWith("being full of or promoting cheer"))
    }

    @Test
    fun `the commonest words read like a thesaurus, not WordNet's leftovers`() {
        // Bundled WordNet gave "happy" only "felicitous" and "glad", and no
        // synonym at all for its main sense.
        val happy = Dict.lookup(ctx, "happy")!!
        assertTrue(Dict.ownSenseCount(ctx, "happy") >= 3)
        val main = happy.senses.first()
        assertEquals("adj", main.pos)
        assertTrue("expected 'cheerful' among ${main.syn}", "cheerful" in main.syn)
        assertTrue("expected 'sad' among ${main.ant}", "sad" in main.ant)
        val happier = Dict.lookup(ctx, "happier")!!
        assertEquals("an inflection reaches the hand-written entry", "happy", happier.word)
        assertEquals(main.gloss, happier.senses.first().gloss)
        for ((w, syn) in listOf("important" to "significant", "idea" to "plan", "explain" to "describe", "big" to "large")) {
            val s = Dict.lookup(ctx, w)!!.senses.first()
            assertTrue("'$w' main sense should offer '$syn', got ${s.syn}", syn in s.syn)
        }
        // Set phrases and interjections are labelled as such, after the word's own parts of speech.
        val sure = DictEntryRenderer.groupByPos(Dict.lookup(ctx, "sure")!!.senses).map { it.first }
        assertEquals("phrase", sure.last())
        assertTrue("interjection" in DictEntryRenderer.groupByPos(Dict.lookup(ctx, "sorry")!!.senses).map { it.first })
    }

    @Test
    fun `WordNet's own senses for a function word are kept, after the function-word ones`() {
        val e = Dict.lookup(ctx, "back")!!
        assertEquals("adv", e.senses.first().pos)
        assertTrue(
            "WordNet's 'part of the body' sense must survive the merge: ${e.senses.map { it.gloss }}",
            e.senses.any { it.pos == "n" && "spine" in it.gloss },
        )
    }

    @Test
    fun `names, symbols and abbreviations are not merged into a function word`() {
        fun glosses(w: String) = Dict.lookup(ctx, w)!!.senses.map { it.gloss }
        val inSenses = Dict.lookup(ctx, "in")!!.senses
        assertEquals("preposition", inSenses.first().pos)
        assertTrue("no inch / indium / Indiana: ${inSenses.map { it.gloss }}", inSenses.none { s -> s.syn.any { it == "inch" || it == "indium" || it == "Indiana" } })
        assertTrue(glosses("who").none { "United Nations" in it })
        assertTrue(glosses("here").none { "Olympian" in it })
        assertTrue(glosses("more").none { "Henry VIII" in it })
        assertTrue(glosses("be").none { "metallic element" in it })
        assertTrue(glosses("it").none { "engineering" in it })
        assertTrue(glosses("or").none { "hospital" in it })
        assertTrue(glosses("lest").none { "forty" in it })
        // ...while a real sense with a lowercase gloss stays.
        assertTrue(glosses("well").any { "deep hole" in it })
    }

    @Test
    fun `same, other, own and one open on their everyday sense`() {
        val same = Dict.lookup(ctx, "same")!!
        assertEquals("adj", same.senses.first().pos)
        assertTrue("identical" in same.senses.first().syn)
        assertTrue("the Sami people are gone: ${same.senses.map { it.gloss }}", same.senses.none { s -> s.syn.any { it == "Sami" } })
        for (w in listOf("other", "own", "one")) {
            assertTrue("'$w' is a function word", Dict.isFunctionWord(ctx, w))
            assertTrue(Dict.lookup(ctx, w)!!.senses.first().pos in setOf("determiner", "number"))
        }
    }

    @Test
    fun `a common verb leads with its verb senses, not WordNet's first noun`() {
        val come = Dict.lookup(ctx, "come")!!
        assertEquals("v", come.senses.first().pos)
        assertTrue(come.senses.first().gloss.startsWith("to move toward"))
        val own = Dict.ownSenseCount(ctx, "come")
        assertTrue(own in 2 until come.senses.size)
        // WordNet's verb senses are merged in after the core ones (the user wants every
        // common sense), but never a sense the core ones already say.
        val core = come.senses.take(own)
        for (added in come.senses.drop(own)) {
            assertTrue("'${added.gloss}' repeats a core sense: ${core.map { it.gloss }}", core.none { DictMerge.isDuplicate(it, added) })
        }
        assertTrue("at most six verb senses: ${come.senses.count { it.pos == "v" }}", come.senses.count { it.pos == "v" } <= DictMerge.MAX_PER_POS)

        // Through WordNet's aliases and inflection peels, too.
        assertEquals("go", Dict.lookup(ctx, "went")?.word)
        assertEquals("v", Dict.lookup(ctx, "went")!!.senses.first().pos)
        // "running" is also a WordNet noun, but next to "run" it is a participle: the data
        // build aliases such weak participles to their verb (see build_wordnet_defs.py).
        val running = Dict.lookup(ctx, "running")!!
        assertEquals("run", running.word)
        assertEquals("to move fast on foot (“run for the bus”)", running.senses.first().gloss)
        assertEquals("get", Dict.lookup(ctx, "gets")?.word)

        for (w in listOf("go", "see", "get", "take", "want", "tell", "know", "make", "say", "think", "look", "give")) {
            assertEquals("'$w' leads with a verb", "v", Dict.lookup(ctx, w)!!.senses.first().pos)
        }
        assertTrue(Dict.lookup(ctx, "tell")!!.senses.none { s -> s.syn.any { "William" in it } })
        assertTrue(Dict.lookup(ctx, "go")!!.senses.none { "methylenedioxymethamphetamine" in it.gloss })
        assertFalse("a core word is still a word worth reviewing", Dict.isFunctionWord(ctx, "come"))
    }

    @Test
    fun `a common adjective leads with its adjective senses and keeps WordNet's nouns`() {
        val good = Dict.lookup(ctx, "good")!!
        assertEquals("adj", good.senses.first().pos)
        assertTrue("bad" in good.senses.first().ant)
        assertTrue("WordNet's noun 'benefit' is kept after them", good.senses.any { it.pos == "n" && it.gloss == "benefit" })
        for (w in listOf("right", "great", "last", "best", "long", "high", "old", "free", "real", "small", "young", "same")) {
            assertEquals("'$w' leads with an adjective", "adj", Dict.lookup(ctx, w)!!.senses.first().pos)
        }
    }

    @Test
    fun `every core-word row parses into well-formed senses`() {
        val rows = ctx.assets.open("defs/core_words.txt").bufferedReader(Charsets.UTF_8).readLines()
        assertTrue("expected the common verbs and adjectives, got ${rows.size}", rows.size >= 50)
        for (row in rows) {
            val word = row.substringBefore('\t')
            assertEquals("keys are stored lowercase: '$word'", word.lowercase(), word)
            assertFalse("'$word' is in both supplements", Dict.isFunctionWord(ctx, word))
            val e = Dict.lookup(ctx, word)
            assertNotNull("'$word' must resolve", e)
            assertEquals(word, e!!.word)
            val own = Dict.ownSenseCount(ctx, word)
            assertTrue("'$word' needs its own senses", own > 0)
            for (s in e.senses.take(own)) {
                assertTrue("'$word' has a sense with no part of speech", s.pos.isNotBlank())
                assertTrue("'$word' has a sense with no gloss", s.gloss.isNotBlank())
                assertTrue("'$word' lists itself as its own synonym", word !in s.syn)
            }
        }
    }

    @Test
    fun `function words never join the Wordbook, other words do`() {
        assertFalse(DefineLookup.worthRecording(ctx, "the", MultiLangDict.ENGLISH))
        assertFalse(DefineLookup.worthRecording(ctx, "don’t", MultiLangDict.ENGLISH))
        assertTrue(DefineLookup.worthRecording(ctx, "happy", MultiLangDict.ENGLISH))
        assertTrue(DefineLookup.worthRecording(ctx, "come", MultiLangDict.ENGLISH))
        assertTrue("German 'in' is not an English function word", DefineLookup.worthRecording(ctx, "in", "de"))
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
