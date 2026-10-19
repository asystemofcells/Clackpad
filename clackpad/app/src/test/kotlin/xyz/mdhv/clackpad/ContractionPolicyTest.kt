package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Round 19 — [ContractionPolicy]: which apostrophe is restored where. Pure logic; the numbers behind the trigger lists
 * (P(contraction | stem, previous word) in the TRAIN split) are in docs/PREDICTION_BENCHMARK.md, "Round 19 results".
 */
class ContractionPolicyTest {

    private val A = '’'

    @Test
    fun `the unambiguous stems are restored whatever precedes them`() {
        val expected = mapOf(
            "dont" to "don${A}t", "doesnt" to "doesn${A}t", "didnt" to "didn${A}t", "isnt" to "isn${A}t",
            "wasnt" to "wasn${A}t", "arent" to "aren${A}t", "werent" to "weren${A}t", "hasnt" to "hasn${A}t",
            "havent" to "haven${A}t", "hadnt" to "hadn${A}t", "couldnt" to "couldn${A}t", "wouldnt" to "wouldn${A}t",
            "shouldnt" to "shouldn${A}t", "im" to "I${A}m", "ive" to "I${A}ve", "youre" to "you${A}re",
            "youll" to "you${A}ll", "theyre" to "they${A}re", "thats" to "that${A}s", "whats" to "what${A}s",
            "theres" to "there${A}s", "hes" to "he${A}s", "shes" to "she${A}s", "itll" to "it${A}ll",
            "couldve" to "could${A}ve", "howve" to "how${A}ve", "aint" to "ain${A}t", "yall" to "y${A}all",
        )
        for ((typed, fixed) in expected) {
            assertEquals(typed, fixed, ContractionPolicy.fixFor(typed))
            assertEquals(typed, fixed, ContractionPolicy.fixFor(typed, prev = "random", sentenceStart = false))
        }
    }

    @Test
    fun `cant and wont are restored unless a possessive or article makes them nouns`() {
        assertEquals("can${A}t", ContractionPolicy.fixFor("cant", "i"))
        assertEquals("won${A}t", ContractionPolicy.fixFor("wont", "it"))
        assertEquals("won${A}t", ContractionPolicy.fixFor("wont"))
        assertNull(ContractionPolicy.fixFor("wont", "his"))
        assertNull(ContractionPolicy.fixFor("cant", "the"))
    }

    // Changed in round 19 (second pass): `ill` used to need a trigger word before it; it is now the contraction after
    // everything except the contexts that announce the adjective (TRAIN counts: 93 % of "ill" tokens are I'll).
    @Test
    fun `ill is I'll except where the word before it announces the adjective`() {
        for (prev in listOf("and", "that", "think", "okay", "but", "so", "guess", "maybe", "if", "me", "later", "sure", "tom", "you")) {
            assertEquals(prev, "I${A}ll", ContractionPolicy.fixFor("ill", prev))
        }
        assertEquals("I${A}ll", ContractionPolicy.fixFor("ill", "", sentenceStart = true))
        for (prev in listOf("feel", "was", "is", "been", "very", "too", "get", "fell", "the", "an", "mentally", "seriously", "tom${A}s", "tom's", "or")) {
            assertNull(prev, ContractionPolicy.fixFor("ill", prev))
        }
        assertNull("no context at all: leave it", ContractionPolicy.fixFor("ill"))
    }

    @Test
    fun `lets its hell id shed wed follow their own trigger lists`() {
        assertEquals("let${A}s", ContractionPolicy.fixFor("lets", sentenceStart = true))
        assertEquals("let${A}s", ContractionPolicy.fixFor("lets", "so"))
        assertNull(ContractionPolicy.fixFor("lets", "she"))
        assertNull(ContractionPolicy.fixFor("lets", "and"))   // 79 % in the counts: below the bar

        assertEquals("it${A}s", ContractionPolicy.fixFor("its", sentenceStart = true))
        assertEquals("it${A}s", ContractionPolicy.fixFor("its", "think"))
        assertNull(ContractionPolicy.fixFor("its", "of"))
        assertNull(ContractionPolicy.fixFor("its", "wagged"))
        assertNull(ContractionPolicy.fixFor("its", "and"))    // 46 %

        assertEquals("he${A}ll", ContractionPolicy.fixFor("hell", "that"))
        assertNull("the swear word at a sentence start stays", ContractionPolicy.fixFor("hell", sentenceStart = true))
        assertNull(ContractionPolicy.fixFor("hell", "the"))

        assertEquals("I${A}d", ContractionPolicy.fixFor("id", sentenceStart = true))
        assertEquals("I${A}d", ContractionPolicy.fixFor("id", "if"))
        assertNull(ContractionPolicy.fixFor("id", "user"))
        assertNull(ContractionPolicy.fixFor("id", "photo"))

        assertEquals("she${A}d", ContractionPolicy.fixFor("shed", "said"))
        assertNull(ContractionPolicy.fixFor("shed", "garden"))
        assertEquals("we${A}d", ContractionPolicy.fixFor("wed", sentenceStart = true))
        assertNull(ContractionPolicy.fixFor("wed", "on"))
    }

    @Test
    fun `were and well are never rewritten`() {
        for (prev in listOf("", "and", "so", "that", "what", "they")) {
            assertNull(ContractionPolicy.fixFor("were", prev))
            assertNull(ContractionPolicy.fixFor("well", prev))
        }
        assertNull(ContractionPolicy.fixFor("were", sentenceStart = true))
        assertNull(ContractionPolicy.fixFor("well", sentenceStart = true))
    }

    @Test
    fun `ALL CAPS gets the unambiguous forms only, never IM or IVE`() {
        assertEquals("don${A}t", ContractionPolicy.fixForAllCaps("dont"))
        assertNull(ContractionPolicy.fixForAllCaps("im"))
        assertNull(ContractionPolicy.fixForAllCaps("ive"))
        assertNull(ContractionPolicy.fixForAllCaps("ill"))
    }

    @Test
    fun `a lower-case I contraction typed with an apostrophe gets its capital`() {
        assertEquals("I'm", ContractionPolicy.capitaliseI("i'm"))
        assertEquals("I'll", ContractionPolicy.capitaliseI("i'll"))
        assertEquals("I've", ContractionPolicy.capitaliseI("i've"))
        assertEquals("I'd", ContractionPolicy.capitaliseI("i'd"))
        assertEquals("I${A}m", ContractionPolicy.capitaliseI("i${A}m"))
        assertNull(ContractionPolicy.capitaliseI("i'x"))
        assertNull(ContractionPolicy.capitaliseI("it's"))
        assertNull(ContractionPolicy.capitaliseI("i"))
    }

    @Test
    fun `every stem is lower-case letters and every fix keeps its letters in order`() {
        for ((stem, fix) in ContractionPolicy.ALWAYS) {
            assertTrue(stem, stem.all { it in 'a'..'z' })
            assertEquals(stem, stem, fix.lowercase().replace(A.toString(), ""))
        }
        assertTrue(ContractionPolicy.STEMS.containsAll(listOf("dont", "im", "thats")))
        assertFalse("its is contextual, not a stem", "its" in ContractionPolicy.STEMS)
    }

    @Test
    fun `the shipped assets parse and honour their own rules`() {
        // typo_map_en.txt: typo<TAB>fix, no dictionary words, nothing the built-in map already has, no apostrophes in the typo
        val assets = File("src/main/assets")
        val dict = File(assets, "dict_full_en.txt").readLines().toHashSet()
        val typoLines = File(assets, "typo_map_en.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(typoLines.size in 40..400)
        for (line in typoLines) {
            val p = line.split('\t')
            assertEquals(line, 2, p.size)
            assertTrue("typo '${p[0]}' is a dictionary word", p[0] !in dict)
            assertFalse("duplicate of the built-in map: ${p[0]}", Autocorrect.TYPO.containsKey(p[0]))
            assertTrue(p[0].all { it in 'a'..'z' })
            assertTrue("fix '${p[1]}' is not made of dictionary words", p[1].split(' ').all { it in dict })
        }
        // chat_words_en.txt: lower-case, no duplicates
        val chat = File(assets, "chat_words_en.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals(chat.size, chat.toSet().size)
        assertTrue(chat.all { it == it.lowercase() && it.isNotEmpty() })
        // casing_en.txt: every line parses, nothing closed-class, microslop's word stays out
        val text = File(assets, "casing_en.txt").readText()
        val table = CasingRules.parseTable(text)
        assertTrue(table.size > 1000)
        assertFalse("microsoft" in table)
        assertEquals("Tom", table["tom"]?.canonical)
        assertEquals(CasingRules.Flag.ALWAYS, table["tom"]?.flag)
        assertNull("will is an ordinary word", table["will"]?.takeIf { it.flag == CasingRules.Flag.ALWAYS })
        assertTrue(table.keys.none { it in CasingRules.NEVER_RECASE })
    }
}
