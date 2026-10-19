package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How hand-written senses and WordNet's senses become one entry — see [DictMerge]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictMergeTest {

    private fun s(pos: String, gloss: String, syn: List<String> = emptyList(), ant: List<String> = emptyList()) =
        DictSense(pos, gloss, syn, ant)

    private val curatedRun = listOf(
        s("v", "to move fast on foot (“run for the bus”)", listOf("sprint", "dash", "race"), listOf("walk")),
        s("v", "to manage or be in charge of (“run a business”)", listOf("manage", "operate", "direct")),
        s("v", "to flow (“tears ran down her face”)", listOf("flow", "stream", "pour")),
    )

    @Test
    fun `curated senses come first and untouched, WordNet's after them`() {
        val wn = listOf(
            s("v", "move fast by using one's feet, with one foot off the ground at any given time"),
            s("v", "stretch out over a distance, space, time, or scope", listOf("extend", "lead", "go")),
            s("n", "a score in baseball made by a runner touching all four bases safely", listOf("tally")),
        )
        val merged = DictMerge.merge("run", curatedRun, wn)
        assertEquals(curatedRun, merged.take(3))
        assertEquals(
            "the first WordNet sense says what the first curated one says, so it is dropped",
            listOf("stretch out over a distance, space, time, or scope", "a score in baseball made by a runner touching all four bases safely"),
            merged.drop(3).map { it.gloss },
        )
    }

    @Test
    fun `a WordNet sense is a duplicate by shared synonym, shared opposite, or mostly the same words`() {
        val a = s("adj", "feeling cheerful and glad; full of joy", listOf("cheerful", "joyful"), listOf("sad", "unhappy"))
        assertTrue("shares a synonym", DictMerge.isDuplicate(a, s("adj", "full of delight", listOf("joyful"))))
        assertTrue("shares an opposite", DictMerge.isDuplicate(a, s("adj", "enjoying or showing or marked by joy", emptyList(), listOf("unhappy"))))
        assertTrue(DictMerge.isDuplicate(s("v", "to move fast on foot"), s("v", "move fast by using one's feet, one foot off the ground, on foot")))
        assertTrue("its whole gloss is one of ours synonyms", DictMerge.isDuplicate(s("adj", "important or serious", listOf("important", "significant")), s("adj", "significant")))
        assertFalse("different part of speech", DictMerge.isDuplicate(s("v", "to flow", listOf("stream")), s("n", "a flow", listOf("stream"))))
        assertFalse("different meaning", DictMerge.isDuplicate(s("n", "a score in baseball"), s("n", "an unbroken series of events", listOf("streak"))))
        assertFalse(DictMerge.isDuplicate(s("n", "a seat for one person"), s("n", "an elected member's place in parliament or congress")))
    }

    @Test
    fun `a one-line inflection sense is a duplicate of WordNet saying the same`() {
        val line = s("adj", "comparative of good").copy(related = listOf("good"))
        val wn = s("adj", "(comparative of ‘good’) superior to another in excellence or quality")
        assertTrue(DictMerge.restatesInflection(line, wn))
        assertTrue(DictMerge.isDuplicate(wn, line))
        // not the same thing: a different base word, a different kind of form, another part of speech
        assertFalse(DictMerge.restatesInflection(line, s("adj", "(comparative of ‘bad’) inferior")))
        assertFalse(DictMerge.restatesInflection(line, s("adj", "(superlative of ‘good’) having the most positive qualities")))
        assertFalse(DictMerge.isDuplicate(line, s("n", "(comparative of ‘good’) a thing")))
        val plural = s("n", "plural of hand").copy(related = listOf("hand"))
        assertTrue(DictMerge.restatesInflection(plural, s("n", "plural of hand; a crew of workers")))
        assertFalse(DictMerge.restatesInflection(s("n", "a plain gloss"), wn))
    }

    @Test
    fun `no more than six senses of a part of speech or twelve in all, curated never dropped`() {
        val things = listOf("apple", "brick", "candle", "dragon", "engine", "forest", "garden", "harbor", "island", "jungle")
        val curated = List(5) { s("v", "tame the ${things[it]}") }
        val wn = List(10) { s("v", "polish the ${things[it]} slowly") } +
            List(10) { s("n", "a small ${things[it]} shop") }
        val merged = DictMerge.merge("thing", curated, wn)
        assertEquals("verbs capped at six: ${merged.map { it.gloss }}", DictMerge.MAX_PER_POS, merged.count { it.pos == "v" })
        assertEquals(curated, merged.take(5))
        assertTrue(merged.size <= DictMerge.MAX_TOTAL)
        // with no curated senses it is a plain cap
        val capped = DictMerge.cap(wn)
        assertEquals(DictMerge.MAX_PER_POS, capped.count { it.pos == "v" })
        assertEquals(DictMerge.MAX_PER_POS, capped.count { it.pos == "n" })
        assertEquals(DictMerge.MAX_TOTAL, capped.size)
    }

    @Test
    fun `names, symbols and abbreviations are not merged under a hand-written entry`() {
        assertTrue(DictMerge.isNameOrAbbreviation("who", s("n", "World Health Organization")))
        assertTrue(DictMerge.isNameOrAbbreviation("in", s("n", "a unit of length", listOf("inch"))))
        assertTrue(DictMerge.isNameOrAbbreviation("be", s("n", "a light metallic element", listOf("beryllium"))))
        assertTrue(DictMerge.isNameOrAbbreviation("it", s("n", "the branch of engineering", listOf("information technology"))))
        assertTrue(DictMerge.isNameOrAbbreviation("or", s("n", "a hospital room", listOf("operating room"))))
        assertFalse(DictMerge.isNameOrAbbreviation("well", s("n", "a deep hole or shaft dug to obtain water")))
        val merged = DictMerge.merge("in", listOf(s("preposition", "inside")), listOf(s("n", "a unit of length", listOf("inch")), s("adj", "currently fashionable")))
        assertEquals(listOf("inside", "currently fashionable"), merged.map { it.gloss })
    }

    @Test
    fun `a curated sense is lent what WordNet knows and it lacks, and never overwritten`() {
        val curated = listOf(
            s("n", "a small metal device shaped so that it opens or locks a lock (“the key to the door”)"),
            s("adj", "feeling cheerful and glad; full of joy", listOf("cheerful"), listOf("sad", "unhappy")),
        )
        val wn = listOf(
            DictSense("n", "metal device shaped in such a way that when it is inserted into the appropriate lock the lock's mechanism can be rotated",
                emptyList(), emptyList(), examples = listOf("he lost the key"), related = listOf("device", "ignition key")),
            DictSense("adj", "enjoying or showing or marked by joy or pleasure", listOf("joyous"), listOf("unhappy"),
                examples = listOf("a happy smile"), related = listOf("blissful")),
        )
        val merged = DictMerge.merge("key", curated, wn)
        assertEquals("both WordNet senses were duplicates, so nothing was added", 2, merged.size)
        assertEquals(curated[0].gloss, merged[0].gloss)
        assertEquals("a lock key lends its related words", listOf("device", "ignition key"), merged[0].related)
        assertTrue("its own embedded example is enough", merged[0].examples.isEmpty())
        assertEquals("what the curated sense says is kept", listOf("cheerful"), merged[1].syn)
        assertEquals(listOf("sad", "unhappy"), merged[1].ant)
        assertEquals("but an empty field is filled", listOf("a happy smile"), merged[1].examples)
        assertEquals(listOf("blissful"), merged[1].related)
    }

    @Test
    fun `an entry with no curated senses is WordNet's, capped`() {
        val wn = listOf(s("n", "one"), s("n", "two"))
        assertEquals(wn, DictMerge.merge("whatever", emptyList(), wn))
    }

    @Test
    fun `content words ignore examples, labels, stop words and endings`() {
        assertEquals(setOf("move", "fast", "foot"), DictMerge.contentWords("to move fast on foot (“run for the bus”)"))
        assertEquals(setOf("mov", "quickly"), DictMerge.contentWords("moved quickly"))
        assertTrue(DictMerge.similarGloss("flowing water", "of water, flowing"))
        assertFalse(DictMerge.similarGloss("", "anything"))
    }
}
