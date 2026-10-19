package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.text.Spanned
import android.text.style.StyleSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [DictEntryRenderer] — the dictionary/thesaurus layout shared by the
 * definition sheet and the Dictionary tab. Drawn into a real Bitmap
 * (`GraphicsMode.NATIVE`) so text measurement and wrapping are real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictEntryRendererTest {

    private val entry = DictEntry(
        "happy",
        listOf(
            DictSense("adj", "enjoying or showing joy or pleasure", emptyList(), listOf("unhappy")),
            DictSense("adj", "marked by good fortune", listOf("felicitous", "lucky"), emptyList()),
            DictSense("n", "a made-up noun sense for the test", listOf("gladness"), emptyList()),
        ),
    )

    private val canvas = Canvas(Bitmap.createBitmap(1637, 3000, Bitmap.Config.ARGB_8888))

    @Test
    fun `parts of speech are spelled out and senses grouped in first-seen order`() {
        assertEquals("adjective", DictEntryRenderer.posName("adj"))
        assertEquals("noun", DictEntryRenderer.posName("n"))
        assertEquals("preposition", DictEntryRenderer.posName("prep"))
        assertEquals("auxiliary verb", DictEntryRenderer.posName("aux-v"))
        assertEquals("conjunction", DictEntryRenderer.posName("conjunction"))
        val groups = DictEntryRenderer.groupByPos(entry.senses)
        assertEquals(listOf("adjective", "noun"), groups.map { it.first })
        assertEquals(2, groups[0].second.size)
    }

    @Test
    fun `headword display and the from line`() {
        assertEquals("I", DictEntryRenderer.displayHeadword("i"))
        assertEquals("I'm", DictEntryRenderer.displayHeadword("i'm"))
        assertEquals("ice", DictEntryRenderer.displayHeadword("ice"))
        assertEquals("from running", DictEntryRenderer.fromLine("running", "run"))
        assertEquals("", DictEntryRenderer.fromLine("haus", "Haus"))
        assertEquals("", DictEntryRenderer.fromLine("日本語", "日本語"))
        assertEquals("from にっぽんご", DictEntryRenderer.fromLine("にっぽんご", "日本語"))
    }

    @Test
    fun `a curly apostrophe is the same word, and is kept on the headword`() {
        assertEquals("", DictEntryRenderer.fromLine("don’t", "don't"))
        assertEquals("from don’t", DictEntryRenderer.fromLine("don’t", "do"))
        assertEquals("don’t", DictEntryRenderer.shownHeadword("don’t", "don't"))
        assertEquals("don't", DictEntryRenderer.shownHeadword("don't", "don't"))
        assertEquals("run", DictEntryRenderer.shownHeadword("running", "run"))
        assertEquals("I’m", DictEntryRenderer.displayHeadword(DictEntryRenderer.shownHeadword("i’m", "i'm")))
    }

    @Test
    fun `the credit line names who wrote the senses on the page`() {
        assertEquals("WordNet 3.0 · Princeton University", DictEntryRenderer.creditLine("en", 0, 3))
        assertEquals("Definitions: Clackpad", DictEntryRenderer.creditLine("en", 3, 3))
        assertEquals("Clackpad · WordNet 3.0 · Princeton University", DictEntryRenderer.creditLine("en", 2, 5))
    }

    @Test
    fun `a contraction's expansion is not repeated as a synonym line, but stays a thesaurus chip`() {
        val r = DictEntryRenderer()
        val dont = DictEntry("don't", listOf(DictSense("contraction", "short for “do not”", listOf("do not"), emptyList())))
        r.reset()
        r.drawEntry(canvas, dont, DictEntryRenderer.Mode.DEFINE, 40f, 0f, 1000f)
        assertTrue(r.hits.isEmpty())
        r.reset()
        r.drawEntry(canvas, dont, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1000f)
        assertEquals(listOf("do not"), r.hits.map { it.word })
    }

    @Test
    fun `an authored usage example is set after a colon, in italic`() {
        val styled = DictEntryRenderer.styledGloss("used before a noun (“the book on the table”)")
        assertEquals("used before a noun: “the book on the table”", styled.toString())
        val spans = (styled as Spanned).getSpans(0, styled.length, StyleSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals("“the book on the table”", styled.subSequence(styled.getSpanStart(spans[0]), styled.getSpanEnd(spans[0])).toString())
        assertEquals("used before a noun", DictEntryRenderer.plainGloss("used before a noun (“the book on the table”)"))
        assertEquals("a WordNet gloss is untouched", "a unit (`inch')", DictEntryRenderer.styledGloss("a unit (`inch')").toString())
    }

    @Test
    fun `Define makes synonyms tappable and antonyms not, all inside the column`() {
        val r = DictEntryRenderer()
        r.reset()
        val h = r.drawEntry(canvas, entry, DictEntryRenderer.Mode.DEFINE, 40f, 100f, 1000f)
        assertTrue(h > 0f)
        val words = r.hits.map { it.word }
        assertEquals(listOf("felicitous", "lucky", "gladness"), words)
        assertTrue(r.hits.all { it.kind == DictEntryRenderer.HitKind.SYNONYM })
        for (hit in r.hits) {
            assertTrue("${hit.word} starts left of the column", hit.rect.left >= 40f - DictEntryRenderer.WORD_HIT_PAD_X)
            assertTrue("${hit.word} runs past the column", hit.rect.right <= 1040f + DictEntryRenderer.WORD_HIT_PAD_X)
            assertTrue("${hit.word} sits above the entry", hit.rect.top >= 100f)
            assertTrue("${hit.word} sits below the entry", hit.rect.bottom <= 100f + h)
        }
        // Senses read top to bottom.
        val tops = r.hits.map { it.rect.top }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun `Similar draws synonym chips that wrap within the column`() {
        val r = DictEntryRenderer()
        r.reset()
        val many = DictEntry("big", listOf(DictSense("adj", "above average in size", List(12) { "synonym$it" }, emptyList())))
        val h = r.drawEntry(canvas, many, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 700f)
        // The best few only: twelve chips under one sense is a wall, not a thesaurus.
        assertEquals(DictEntryRenderer.SIMILAR_SYN_MAX, r.hits.size)
        assertEquals((0 until DictEntryRenderer.SIMILAR_SYN_MAX).map { "synonym$it" }, r.hits.map { it.word })
        assertTrue("six chips cannot fit one 700du line", r.hits.map { it.rect.top }.distinct().size > 1)
        assertTrue(r.hits.all { it.rect.left >= 40f - DictEntryRenderer.CHIP_GAP && it.rect.right <= 740f + DictEntryRenderer.CHIP_GAP })
        assertTrue(h > 0f)
    }

    @Test
    fun `Similar never claims there is nothing on record for a word that has a definition`() {
        val r = DictEntryRenderer()
        // Nothing to compare at all: one short line, not the definition again.
        val bare = DictEntry("the", listOf(DictSense("article", "used before a noun", emptyList(), emptyList())))
        r.reset()
        val define = r.drawEntry(canvas, bare, DictEntryRenderer.Mode.DEFINE, 40f, 0f, 1000f)
        r.reset()
        val similar = r.drawEntry(canvas, bare, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1000f)
        assertTrue("a short message, no chips: $similar", similar > 0f && r.hits.isEmpty())
        assertEquals("Nothing to compare.", DictEntryRenderer.NOTHING_TO_COMPARE)
        assertTrue("no definition is repeated under it", similar <= define + 1f)

        // No synonyms or opposites, but related words: say so, and show them as lookups.
        val related = DictEntry("key", listOf(DictSense("n", "metal device for a lock", emptyList(), emptyList(), related = listOf("device", "ignition key"))))
        r.reset()
        val h = r.drawEntry(canvas, related, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1000f)
        assertTrue(h > similar)
        assertEquals(listOf("device", "ignition key"), r.hits.map { it.word })
        assertTrue("related words are looked up, never swapped in", r.hits.all { it.kind == DictEntryRenderer.HitKind.SUGGESTION })
        assertTrue(DictEntryRenderer.NO_CLOSE_SYNONYMS.startsWith("No close synonyms"))
        assertTrue("on record" !in DictEntryRenderer.NO_CLOSE_SYNONYMS + DictEntryRenderer.NOTHING_TO_COMPARE)
    }

    @Test
    fun `a sense with few synonyms also lists its related words, a rich one does not`() {
        val r = DictEntryRenderer()
        val e = DictEntry("big", listOf(
            DictSense("adj", "large in size", listOf("large"), listOf("small"), related = listOf("great", "vast")),
            DictSense("adj", "very intense", listOf("a", "b", "c"), emptyList(), related = listOf("intense")),
        ))
        r.reset()
        r.drawEntry(canvas, e, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1000f)
        val syn = r.hits.filter { it.kind == DictEntryRenderer.HitKind.SYNONYM }.map { it.word }
        val rel = r.hits.filter { it.kind == DictEntryRenderer.HitKind.SUGGESTION }.map { it.word }
        assertEquals(listOf("large", "a", "b", "c"), syn)
        assertEquals(listOf("great", "vast"), rel)
    }

    @Test
    fun `WordNet examples are set after the gloss in quotes and italic, the second only while short`() {
        val one = DictEntryRenderer.styledGloss("move fast", listOf("run for the bus"))
        assertEquals("move fast: “run for the bus”", one.toString())
        val spans = (one as Spanned).getSpans(0, one.length, StyleSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals("“run for the bus”", one.subSequence(one.getSpanStart(spans[0]), one.getSpanEnd(spans[0])).toString())
        assertEquals("move fast: “a”; “b”", DictEntryRenderer.styledGloss("move fast", listOf("a", "b")).toString())
        val long = "x".repeat(DictEntryRenderer.EXAMPLES_SHORT)
        assertEquals(listOf(long), DictEntryRenderer.shownExamples("g", listOf(long, "second")))
        assertEquals("no examples, no colon", "move fast", DictEntryRenderer.styledGloss("move fast").toString())
        // Define draws the example inside the sense, so the sense gets taller.
        val r = DictEntryRenderer()
        val bare = DictEntry("run", listOf(DictSense("v", "move fast", emptyList(), emptyList())))
        val withEx = DictEntry("run", listOf(DictSense("v", "move fast", emptyList(), emptyList(), examples = listOf("run for the bus, run for your life, run run run run run run run run run run run run"))))
        r.reset()
        val h0 = r.drawEntry(canvas, bare, DictEntryRenderer.Mode.DEFINE, 40f, 0f, 500f)
        r.reset()
        val h1 = r.drawEntry(canvas, withEx, DictEntryRenderer.Mode.DEFINE, 40f, 0f, 500f)
        assertTrue("$h1 > $h0", h1 > h0)
    }

    @Test
    fun `Define prints at most a few synonyms under a sense`() {
        val r = DictEntryRenderer()
        val many = DictEntry("big", listOf(DictSense("adj", "large", List(9) { "s$it" }, emptyList())))
        r.reset()
        r.drawEntry(canvas, many, DictEntryRenderer.Mode.DEFINE, 40f, 0f, 1000f)
        assertEquals(DictEntryRenderer.DEFINE_SYN_MAX, r.hits.size)
    }

    @Test
    fun `not found offers each suggestion as a tappable word`() {
        val r = DictEntryRenderer()
        r.reset()
        r.drawNotFound(canvas, "happpy", listOf("happy", "happen", "hippy"), null, 40f, 0f, 1000f)
        assertEquals(listOf("happy", "happen", "hippy"), r.hits.map { it.word })
        assertTrue(r.hits.all { it.kind == DictEntryRenderer.HitKind.SUGGESTION })
        r.reset()
        val h = r.drawNotFound(canvas, "zzz", emptyList(), "German", 40f, 0f, 1000f)
        assertTrue(r.hits.isEmpty())
        assertTrue(h > DictEntryRenderer.MESSAGE_FONT)
    }

    @Test
    fun `segments split the track into equal slices`() {
        val r = DictEntryRenderer()
        val track = RectF(100f, 10f, 1000f, 110f)
        val slices = r.drawSegments(canvas, track, listOf("en", "de", "fr"), active = 1)
        assertEquals(3, slices.size)
        assertEquals(track.left, slices.first().left, 0.01f)
        assertEquals(track.right, slices.last().right, 0.01f)
        for (i in 1 until slices.size) assertEquals(slices[i - 1].right, slices[i].left, 0.01f)
        assertEquals(slices[0].width(), slices[2].width(), 0.01f)
    }
}
