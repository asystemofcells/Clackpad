package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.mdhv.clackpad.FretSuggestionModel.Band
import xyz.mdhv.clackpad.FretSuggestionModel.FretConfig
import xyz.mdhv.clackpad.FretSuggestionModel.FretLayout
import xyz.mdhv.clackpad.FretSuggestionModel.Seg

/** The frets model needs no Android: a fake QWERTY board in design units and a fixed-width font. */
class FretSuggestionModelTest {
    private val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val metrics = FretSuggestionModel.TextMetrics { it.length * 30f }

    /** Three bars across x 20..1620; letters on rows 0..2 spaced 160 apart with the usual stagger. */
    private fun layout(minSegW: Float = 180f, padX: Float = 20f, gap: Float = 16f): FretLayout {
        val bands = (0..2).map { Band(it, 20f, 1620f, 100f + it * 200f, 28f, 150f) }
        val lb = IntArray(26) { -1 }
        val lc = FloatArray(26)
        for ((r, row) in rows.withIndex()) for ((i, c) in row.withIndex()) {
            lb[c - 'a'] = r
            lc[c - 'a'] = 100f + i * 160f + r * 40f
        }
        return FretLayout(bands, lb, lc, minSegW, padX, gap)
    }

    private fun cfg(n: Int = 3, placement: List<Int> = listOf(0, 1, 2)) = FretConfig(maxCandidates = n, placement = placement)

    private fun assign(c: List<String>, prefix: Int = 0, n: Int = 3, lay: FretLayout = layout(), placement: List<Int> = listOf(0, 1, 2)): List<Seg> =
        FretSuggestionModel.assign(c, prefix, lay, cfg(n, placement), metrics)

    private fun assertNoOverlap(segs: List<Seg>, gap: Float = 16f) {
        for (a in segs) for (b in segs) if (a !== b && a.band == b.band) {
            assertTrue("overlap ${a.word}/${b.word}", a.right + gap - 0.01f <= b.x || b.right + gap - 0.01f <= a.x)
        }
    }

    @Test fun `next letter after the typed prefix picks the bar and the column`() {
        // typed "th": "that" -> a (row 1, x 100+0+40=140), "the" -> e (row 0, x 100+2*160=420), "thy" -> y (row 0)
        val s = assign(listOf("that", "the", "thy"), prefix = 2)
        assertEquals(3, s.size)
        val that = s.first { it.word == "that" }; val the = s.first { it.word == "the" }
        assertEquals(1, that.band); assertEquals(0, the.band)
        assertEquals(140f, that.x + that.w / 2f, 40f)      // centred over (or clamped near) the "a" key
        assertEquals(420f, the.x + the.w / 2f, 1f)         // free to centre exactly over "e"
        assertNoOverlap(s)
    }

    @Test fun `result is ordered by candidate rank and carries the words verbatim`() {
        val s = assign(listOf("those", "there", "then"), prefix = 2)
        assertEquals(listOf(0, 1, 2), s.map { it.cand })
        assertEquals(listOf("those", "there", "then"), s.map { it.word })
    }

    @Test fun `the same next letter on one bar never overlaps - the second word slides or moves`() {
        // typed "he": "hello" -> l, "help" -> l, "hell" -> l : three words about the same key
        val s = assign(listOf("hello", "help", "hell"), prefix = 2)
        assertTrue(s.size >= 2)
        assertNoOverlap(s)
        assertEquals("the best word keeps its spot", 0, s.first().cand)
        val first = s.first { it.cand == 0 }
        assertEquals(1, first.band)                 // l is on row 1
    }

    @Test fun `a better ranked word wins a contested spot`() {
        val s = assign(listOf("quit", "quiz"), prefix = 0)
        val quit = s.first { it.cand == 0 }
        // q is the first key of row 0: centre 100, clamped inside the bar start 20 -> x >= 20
        assertTrue(quit.x >= 20f)
        assertEquals(0, quit.band)
    }

    @Test fun `long words truncate with an ellipsis and never exceed the free stretch`() {
        // 40 chars * 30 = 1200 + 40 pad: fits on the 1600 bar alone, so squeeze it with a neighbour
        val long = "internationalization"
        val s = assign(listOf("it", long, "ice"), prefix = 1, n = 3)
        assertNoOverlap(s)
        val l = s.firstOrNull { it.word == long }
        if (l != null && l.text != long) {
            assertTrue(l.text.endsWith(FretSuggestionModel.ELLIPSIS))
            assertTrue(long.startsWith(l.text.dropLast(1)))
        }
        for (x in s) { assertTrue(x.x >= 20f - 0.01f); assertTrue(x.right <= 1620f + 0.01f) }
    }

    @Test fun `a word wider than the whole bar is truncated to fit it`() {
        val long = "a".repeat(80)
        val s = assign(listOf(long), prefix = 0, n = 1)
        assertEquals(1, s.size)
        assertTrue(s[0].text.endsWith(FretSuggestionModel.ELLIPSIS))
        assertTrue(s[0].w <= 1600f + 0.01f)
        assertTrue(s[0].w >= layout().minSegW - 0.01f)
    }

    @Test fun `every label is at least the minimum width`() {
        val s = assign(listOf("a", "i", "o"), prefix = 0)
        assertTrue(s.all { it.w >= layout().minSegW - 0.01f })
    }

    @Test fun `a non letter first character falls back to an even spread`() {
        val s = assign(listOf("123", "!!!", "...", "???"), prefix = 0, n = 3)
        assertEquals(3, s.size)
        assertNoOverlap(s)
        // spread: they land on different places, not stacked
        assertEquals(3, s.map { it.band to it.x }.toSet().size)
    }

    @Test fun `the rest state spreads next-word predictions by their first letter`() {
        val s = assign(listOf("the", "and", "you", "that", "have"), prefix = 0, n = 5)
        assertEquals(5, s.size)
        assertNoOverlap(s)
    }

    @Test fun `maxCandidates is honoured and capped at five`() {
        val cs = listOf("aa", "bb", "cc", "dd", "ee", "ff", "gg")
        assertEquals(1, assign(cs, n = 1).size)
        assertEquals(2, assign(cs, n = 2).size)
        assertEquals(5, assign(cs, n = 5).size)
        assertEquals(5, FretSuggestionModel.assign(cs, 0, layout(), FretConfig(maxCandidates = 9), metrics).size)
    }

    @Test fun `fewer candidates than the cap show only what exists`() {
        assertEquals(2, assign(listOf("one", "two"), n = 5).size)
        assertTrue(assign(emptyList()).isEmpty())
    }

    @Test fun `placement limits the bars used`() {
        val s = assign(listOf("quit", "ask", "zoo"), prefix = 0, placement = listOf(1))
        assertTrue(s.all { it.band == 1 })
        assertNoOverlap(s)
    }

    @Test fun `a placement with no bars yields nothing`() {
        assertTrue(assign(listOf("quit"), placement = emptyList()).isEmpty())
    }

    @Test fun `words that cannot fit anywhere are dropped rather than overlapped`() {
        // one tiny bar: room for two minimum labels only
        val bands = listOf(Band(0, 0f, 400f, 100f, 28f, 150f))
        val lb = IntArray(26) { 0 }; val lc = FloatArray(26) { 200f }
        val lay = FretLayout(bands, lb, lc, 180f, 20f, 16f)
        val s = FretSuggestionModel.assign(listOf("aa", "bb", "cc"), 0, lay, FretConfig(maxCandidates = 3), metrics)
        assertTrue(s.size <= 2)
        assertNoOverlap(s)
    }

    @Test fun `two halves of a split board keep their own bars`() {
        // landscape: band index = fret*2 + half; left letters on even bands
        val bands = listOf(Band(0, 0f, 700f, 50f, 14f, 100f), Band(0, 800f, 1500f, 50f, 14f, 100f))
        val lb = IntArray(26) { -1 }; val lc = FloatArray(26)
        lb['a' - 'a'] = 0; lc['a' - 'a'] = 300f
        lb['l' - 'a'] = 1; lc['l' - 'a'] = 1200f
        val lay = FretLayout(bands, lb, lc, 180f, 20f, 16f)
        val s = FretSuggestionModel.assign(listOf("art", "lot"), 0, lay, FretConfig(maxCandidates = 2), metrics)
        assertEquals(0, s.first { it.word == "art" }.band)
        assertEquals(1, s.first { it.word == "lot" }.band)
    }

    @Test fun `next letter is the character after the prefix, lower-cased`() {
        assertEquals('a', FretSuggestionModel.nextLetter("That", 2))
        assertEquals('t', FretSuggestionModel.nextLetter("The", 0))
        assertEquals(0.toChar(), FretSuggestionModel.nextLetter("the", 3))
        assertEquals(0.toChar(), FretSuggestionModel.nextLetter("é", 1))
        assertEquals(0.toChar(), FretSuggestionModel.nextLetter("12", 0))
    }

    @Test fun `empty candidate strings are skipped`() {
        val s = assign(listOf("", "hi", "ho"), prefix = 0, n = 2)
        assertEquals(listOf("hi", "ho"), s.map { it.word })
    }

    // ── hit testing and gestures

    @Test fun `tap zone is the bar plus the bounded extra, only under a word`() {
        val lay = layout()
        val segs = assign(listOf("that"), prefix = 2, n = 1, lay = lay)
        val s = segs[0]
        val cx = s.x + s.w / 2f
        val bar = lay.bands[s.band]
        val extra = 40f
        assertEquals(0, FretSuggestionModel.tapHit(segs, lay, cx, bar.y + bar.h / 2f, extra))
        assertEquals(0, FretSuggestionModel.tapHit(segs, lay, cx, bar.y - extra / 2f + 0.5f, extra))
        assertEquals(0, FretSuggestionModel.tapHit(segs, lay, cx, bar.y + bar.h + extra / 2f - 0.5f, extra))
        assertEquals(-1, FretSuggestionModel.tapHit(segs, lay, cx, bar.y - extra / 2f - 1f, extra))
        assertEquals(-1, FretSuggestionModel.tapHit(segs, lay, cx, bar.y + bar.h + extra / 2f + 1f, extra))
        assertEquals(-1, FretSuggestionModel.tapHit(segs, lay, s.right + 5f, bar.y + 5f, extra))
        // deep inside the key row below: not a tap on the word
        assertEquals(-1, FretSuggestionModel.tapHit(segs, lay, cx, bar.y + bar.h + 60f, extra))
    }

    @Test fun `flick start is the key row under the bar within the label span`() {
        val lay = layout()
        val segs = assign(listOf("that"), prefix = 2, n = 1, lay = lay)
        val s = segs[0]; val bar = lay.bands[s.band]
        val cx = s.x + s.w / 2f
        assertEquals(0, FretSuggestionModel.flickStartHit(segs, lay, cx, bar.y + bar.h + 40f))
        assertEquals(0, FretSuggestionModel.flickStartHit(segs, lay, s.x + 1f, bar.y + bar.h + 149f))
        assertEquals(-1, FretSuggestionModel.flickStartHit(segs, lay, cx, bar.y + bar.h + 151f))
        assertEquals(-1, FretSuggestionModel.flickStartHit(segs, lay, s.right + 10f, bar.y + bar.h + 40f))
        assertEquals(-1, FretSuggestionModel.flickStartHit(segs, lay, cx, bar.y - 5f))
    }

    @Test fun `flick up needs enough upward travel and a mostly vertical path`() {
        assertTrue(FretSuggestionModel.isFlickUp(0f, -80f, 60f))
        assertTrue(FretSuggestionModel.isFlickUp(30f, -80f, 60f))
        assertFalse("too short", FretSuggestionModel.isFlickUp(0f, -40f, 60f))
        assertFalse("downwards", FretSuggestionModel.isFlickUp(0f, 80f, 60f))
        assertFalse("sideways glide", FretSuggestionModel.isFlickUp(120f, -70f, 60f))
        assertFalse("a tap", FretSuggestionModel.isFlickUp(0f, 0f, 60f))
    }

    @Test fun `gesture setting maps to tap and flick enablement`() {
        assertTrue(FretConfig(gesture = "tap").tapEnabled); assertFalse(FretConfig(gesture = "tap").flickEnabled)
        assertFalse(FretConfig(gesture = "flick-up").tapEnabled); assertTrue(FretConfig(gesture = "flick-up").flickEnabled)
        assertTrue(FretConfig(gesture = "both").tapEnabled); assertTrue(FretConfig(gesture = "both").flickEnabled)
    }

    @Test fun `config is built from the manifest spec`() {
        val spec = SuggestionSurfaceSpec("frets", 14, "accent", 4, listOf(0, 2), "flick-up", false, "host", keepStrip = false)
        val c = FretConfig.of(spec)
        assertEquals(14, c.fontSizeSp); assertEquals("accent", c.colorRole); assertEquals(4, c.maxCandidates)
        assertEquals(listOf(0, 2), c.placement); assertEquals("flick-up", c.gesture); assertFalse(c.showOnLandscape); assertTrue(c.replaceStrip)
    }

    @Test fun `many words at many prefixes always stay inside the bars and never overlap`() {
        val words = listOf("the", "that", "this", "there", "then", "than", "think", "thing", "through", "though", "quick", "queen", "zebra", "xylophone", "jazz", "amazing", "international", "so", "I", "a")
        val lay = layout()
        for (n in 1..5) for (prefix in 0..3) for (start in words.indices) {
            val c = (0 until 6).map { words[(start + it) % words.size] }
            val s = FretSuggestionModel.assign(c, prefix, lay, cfg(n), metrics)
            assertTrue(s.size <= n)
            assertNoOverlap(s)
            for (x in s) { assertTrue(x.x >= 20f - 0.01f && x.right <= 1620f + 0.01f); assertTrue(x.w >= lay.minSegW - 0.01f) }
            assertEquals("ordered by rank", s.map { it.cand }, s.map { it.cand }.sorted())
        }
    }

    @Test fun `assign counts its calls for the perf test`() {
        FretSuggestionModel.resetCountersForTest()
        assign(listOf("a"))
        assertNotEquals(0, FretSuggestionModel.assignCalls)
    }
}
