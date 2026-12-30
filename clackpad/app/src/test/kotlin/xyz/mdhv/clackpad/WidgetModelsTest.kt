package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Plain JUnit4 tests for the home-screen widgets' Android-free logic
 * (WidgetModels.kt): layout choice per size, what a public surface may show,
 * the Wordbook summaries the widgets draw, calendar labels and the next
 * redraw boundary. No Android runtime, no Robolectric, same as
 * ModelFitVerdictTest.
 *
 * Run with: `./gradlew testDebugUnitTest`.
 */
class WidgetModelsTest {

    private val allBreakpoints = listOf(WidgetSizing.CARD, WidgetSizing.LIST, WidgetSizing.PROGRESS, WidgetSizing.PADS)

    private fun entry(word: String, box: Int, dueAt: Long) = Wordbook.Entry(word, 0L, dueAt, FsrsCard(CardState.REVIEW, null, doubleArrayOf(1.0, 3.0, 10.0, 30.0, 90.0)[box.coerceIn(1, 5) - 1], 5.0, dueAt, 0L))

    // ── sizing ──────────────────────────────────────────────────────────

    @Test
    fun `one launcher row is small upright and one line on its side`() {
        // A 2x1 and a 4x1 widget on a typical phone launcher, portrait then landscape,
        // at every font size: the cells don't grow with the text.
        for (fontScale in listOf(1f, 1.5f, 2f)) {
            for (bp in allBreakpoints.map { it.forFont(fontScale) }) {
                assertEquals(WidgetSize.SMALL, WidgetSizing.classify(130f, 102f, bp))
                assertEquals(WidgetSize.ROW, WidgetSizing.classify(269f, 51f, bp))
                assertEquals(WidgetSize.ROW, WidgetSizing.classify(554f, 51f, bp))
            }
        }
        // A wide row has room for Look Up's whole search bar; the others stay a small summary.
        assertEquals(WidgetSize.ROW, WidgetSizing.classify(276f, 102f, WidgetSizing.PADS))
        for (bp in allBreakpoints - WidgetSizing.PADS) assertEquals(WidgetSize.SMALL, WidgetSizing.classify(276f, 102f, bp))
    }

    @Test
    fun `a larger font steps a widget down a layout rather than cutting its text`() {
        for (bp in allBreakpoints) {
            assertEquals(WidgetSize.LARGE, WidgetSizing.classify(276f, 220f, bp.forFont(1f)))
            assertEquals(WidgetSize.MEDIUM, WidgetSizing.classify(276f, 220f, bp.forFont(1.5f)))
            assertEquals(WidgetSize.LARGE, WidgetSizing.classify(276f, 338f, bp.forFont(1.5f)))
            assertEquals("a small font changes nothing", bp, bp.forFont(0.85f))
        }
        assertTrue(WidgetSizing.isLargeText(1.5f))
        assertTrue(!WidgetSizing.isLargeText(1f))
    }

    @Test
    fun `two narrow columns stay small where pads, box columns or list rows would not fit`() {
        assertEquals(WidgetSize.SMALL, WidgetSizing.classify(130f, 220f, WidgetSizing.PADS))
        assertEquals(WidgetSize.SMALL, WidgetSizing.classify(130f, 220f, WidgetSizing.PROGRESS))
        assertEquals(WidgetSize.SMALL, WidgetSizing.classify(130f, 220f, WidgetSizing.LIST))
        assertEquals(WidgetSize.MEDIUM, WidgetSizing.classify(130f, 220f, WidgetSizing.CARD))
    }

    @Test
    fun `three columns get the medium list and four get every medium layout`() {
        // 203 / 276 dp: three and four columns on the platform's reference grid.
        assertEquals(WidgetSize.MEDIUM, WidgetSizing.classify(203f, 150f, WidgetSizing.LIST))
        for (bp in allBreakpoints) assertEquals(WidgetSize.MEDIUM, WidgetSizing.classify(276f, 150f, bp))
    }

    /** Layout geometry the breakpoints are derived from (dp, at 1x font scale):
     *  14 dp root padding a side; label widths measured for Roboto at 12sp. */
    @Test
    fun `breakpoints leave room for the labels at 1x`() {
        val inner = { w: Float -> w - 28f }
        // Look Up: three pads, two 6 dp gaps, 2 dp padding a side; "Wordbook" ~54 dp.
        assertTrue((inner(WidgetSizing.PADS.mediumW) - 12f) / 3f - 4f >= 58f)
        // Leitner medium: five columns; "Box 5" ~30 dp, "200" at 18sp mono ~32 dp.
        assertTrue(inner(WidgetSizing.PROGRESS.mediumW) / 5f >= 40f)
        // Leitner large: 36 dp count, 8 dp gap, label:bar 6:3; "Box 5 · every 30 days" ~111 dp.
        assertTrue((inner(WidgetSizing.PROGRESS.largeW) - 44f) * 6f / 9f >= 115f)
        // Due Cards: 16 dp mark, 8 dp gap, "due · Box 2" ~62 dp; the word keeps at least ~80 dp.
        assertTrue(inner(WidgetSizing.LIST.mediumW) - 16f - 8f - 62f >= 80f)
    }

    @Test
    fun `a wide tall widget is large for every widget`() {
        for (bp in allBreakpoints) assertEquals(WidgetSize.LARGE, WidgetSizing.classify(276f, 337f, bp))
    }

    @Test
    fun `breakpoints are inclusive`() {
        val bp = WidgetSizing.CARD
        assertEquals(WidgetSize.MEDIUM, WidgetSizing.classify(bp.mediumW, bp.mediumH, bp))
        assertEquals(WidgetSize.SMALL, WidgetSizing.classify(bp.mediumW - 0.5f, bp.mediumH, bp))
        assertEquals(WidgetSize.LARGE, WidgetSizing.classify(bp.largeW, bp.largeH, bp))
        assertEquals(WidgetSize.MEDIUM, WidgetSizing.classify(bp.largeW, bp.largeH - 0.5f, bp))
    }

    /** What RemoteViews does on API 31+ with a size map: the fitting layout
     *  closest to the widget's size, or the smallest layout if none fits. */
    private fun platformPick(layouts: List<SizedLayout>, w: Float, h: Float): WidgetSize {
        val fitting = layouts.filter { it.widthDp <= w && it.heightDp <= h }
        if (fitting.isEmpty()) return layouts.minByOrNull { it.widthDp * it.heightDp }!!.size
        return fitting.minByOrNull { (w - it.widthDp) * (w - it.widthDp) + (h - it.heightDp) * (h - it.heightDp) }!!.size
    }

    @Test
    fun `classify agrees with the launcher's own pick at every size`() {
        for (bp in allBreakpoints + allBreakpoints.map { it.forFont(1.5f) }) {
            val layouts = WidgetSizing.layouts(bp)
            var w = 0f
            while (w <= 700f) {
                var h = 0f
                while (h <= 700f) {
                    assertEquals("bp=$bp w=$w h=$h", platformPick(layouts, w, h), WidgetSizing.classify(w, h, bp))
                    h += 5f
                }
                w += 5f
            }
        }
    }

    @Test
    fun `the size map has one entry per size and each contains the smaller ones`() {
        for (bp in allBreakpoints) {
            val layouts = WidgetSizing.layouts(bp)
            assertEquals(WidgetSize.values().toList(), layouts.map { it.size })
            layouts.sortedBy { it.widthDp * it.heightDp }.zipWithNext().forEach { (smaller, larger) ->
                assertTrue(larger.widthDp >= smaller.widthDp && larger.heightDp >= smaller.heightDp)
                assertTrue(larger.widthDp > smaller.widthDp || larger.heightDp > smaller.heightDp)
            }
        }
    }

    @Test
    fun `options below API 31 fall back to medium before the first layout pass`() {
        assertEquals(WidgetSize.MEDIUM, WidgetSizing.classifyFromOptions(0, 0, WidgetSizing.CARD))
        assertEquals(WidgetSize.MEDIUM, WidgetSizing.classifyFromOptions(276, 0, WidgetSizing.CARD))
        assertEquals(WidgetSize.SMALL, WidgetSizing.classifyFromOptions(130, 102, WidgetSizing.CARD))
        assertEquals(WidgetSize.LARGE, WidgetSizing.classifyFromOptions(276, 337, WidgetSizing.CARD))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `large must contain medium`() {
        WidgetBreakpoints(mediumW = 200f, mediumH = 110f, largeW = 150f, largeH = 300f)
    }

    // ── privacy ─────────────────────────────────────────────────────────

    @Test
    fun `dictionary headwords pass the privacy filter`() {
        assertEquals("lucid", WidgetPrivacy.headword("lucid"))
        assertEquals("self-aware", WidgetPrivacy.headword("self-aware"))
        assertEquals("o'clock", WidgetPrivacy.headword("o'clock"))
        assertEquals("lucid", WidgetPrivacy.headword("  lucid\n"))
    }

    @Test
    fun `anything that is not a headword is withheld`() {
        // Config import can put arbitrary text into the "wordbook" pref; none
        // of it may reach a home screen.
        assertNull(WidgetPrivacy.headword(""))
        assertNull(WidgetPrivacy.headword("meet me at 6"))
        assertNull(WidgetPrivacy.headword("hunter2!"))
        assertNull(WidgetPrivacy.headword("hunter2"))
        assertNull(WidgetPrivacy.headword("1234"))
        assertNull(WidgetPrivacy.headword("someone@example.com"))
        assertNull(WidgetPrivacy.headword("https://example.com"))
        assertNull(WidgetPrivacy.headword("Lucid"))
        assertNull(WidgetPrivacy.headword("two\nlines"))
        assertNull(WidgetPrivacy.headword("a".repeat(33)))
        assertEquals("a".repeat(32), WidgetPrivacy.headword("a".repeat(32)))
    }

    // ── Wordbook summaries ──────────────────────────────────────────────

    @Test
    fun `summary counts boxes, due cards and the next due time`() {
        val now = 1_000_000L
        val s = WidgetDeck.summary(
            listOf(
                entry("a", 1, 0L),            // old row: due immediately
                entry("b", 1, now),           // due exactly now counts as due
                entry("c", 3, now + 5_000L),
                entry("d", 5, now + 2_000L),
                entry("e", 0, now + 9_000L),  // out-of-range boxes are clamped
                entry("f", 9, now - 1L),
            ),
            now
        )
        assertEquals(6, s.total)
        assertEquals(3, s.dueCount)
        assertEquals(listOf(3, 0, 1, 0, 2), s.boxCounts)
        assertEquals(now + 2_000L, s.nextDueAt)
        assertEquals(5, s.topBox)
        assertEquals(2, s.topBoxCount)
    }

    @Test
    fun `an empty Wordbook has nothing due and no next time`() {
        val s = WidgetDeck.summary(emptyList(), 42L)
        assertEquals(0, s.total)
        assertEquals(0, s.dueCount)
        assertEquals(listOf(0, 0, 0, 0, 0), s.boxCounts)
        assertNull(s.nextDueAt)
    }

    @Test
    fun `rows list due cards most overdue first, then upcoming soonest first`() {
        val now = 100L
        val rows = WidgetDeck.rows(
            listOf(entry("late", 2, 300L), entry("due", 1, 90L), entry("soon", 3, 150L), entry("oldest", 4, 10L)),
            now, max = 5
        )
        assertEquals(listOf("oldest", "due", "soon", "late"), rows.rows.map { it.word })
        assertEquals(listOf(true, true, false, false), rows.rows.map { it.due })
        assertEquals(listOf(4, 1, 3, 2), rows.rows.map { it.box })
        assertEquals(0, rows.withheld)
    }

    @Test
    fun `rows stop at the size's maximum`() {
        val entries = ('a'..'h').mapIndexed { i, c -> entry("${c}ord", 1, i.toLong()) }
        assertEquals(3, WidgetDeck.rows(entries, 0L, max = 3).rows.size)
        assertEquals(5, WidgetDeck.rows(entries, 0L, max = 5).rows.size)
    }

    @Test
    fun `rows skip and count words that are withheld`() {
        val rows = WidgetDeck.rows(
            listOf(entry("lucid", 1, 0L), entry("my pin is 1234", 1, 1L), entry("candid", 2, 5L)),
            now = 10L, max = 5
        )
        assertEquals(listOf("lucid", "candid"), rows.rows.map { it.word })
        assertEquals(1, rows.withheld)
    }

    @Test
    fun `counts only withholds every word but keeps the counts`() {
        val entries = listOf(entry("lucid", 1, 0L), entry("candid", 2, 5L), entry("serene", 3, 50L))
        val rows = WidgetDeck.rows(entries, now = 10L, max = 5, showWords = false)
        assertTrue(rows.rows.isEmpty())
        assertEquals(3, rows.withheld)
        val face = WidgetDeck.reviewFace(entries, 10L, showWords = false)!!
        assertNull(face.word)
        assertEquals(2, face.dueCount)
        assertEquals(1, face.box)
    }

    @Test
    fun `review face is the most overdue card, or nothing`() {
        val now = 100L
        assertNull(WidgetDeck.reviewFace(listOf(entry("later", 1, 200L)), now))
        val face = WidgetDeck.reviewFace(listOf(entry("b", 2, 50L), entry("a", 3, 20L), entry("c", 1, 300L)), now)!!
        assertEquals("a", face.word)
        assertEquals(3, face.box)
        assertEquals(2, face.dueCount)
    }

    @Test
    fun `review face withholds a word that is not a headword but keeps the count`() {
        val face = WidgetDeck.reviewFace(listOf(entry("Some Typed Text", 1, 0L), entry("lucid", 1, 5L)), 10L)!!
        assertNull(face.word)
        assertEquals(2, face.dueCount)
    }

    @Test
    fun `box intervals are the lower edge of each stability bucket`() {
        assertEquals(listOf(1, 2, 7, 21, 60), (1..5).map { Wordbook.intervalDays(it) })
        assertEquals(1, Wordbook.intervalDays(0))
        assertEquals(60, Wordbook.intervalDays(9))
    }

    // ── time ────────────────────────────────────────────────────────────

    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, m: Int, d: Int, hh: Int, mm: Int, z: ZoneId = zone) =
        ZonedDateTime.of(y, m, d, hh, mm, 0, 0, z).toInstant().toEpochMilli()

    @Test
    fun `due labels are calendar facts`() {
        val now = at(2026, 11, 4, 9, 30) // a Wednesday
        assertEquals(DueLabel.Due, WidgetTime.dueLabel(now, now, zone))
        assertEquals(DueLabel.Due, WidgetTime.dueLabel(now, now - 1, zone))
        assertEquals(DueLabel.Today(LocalTime.of(18, 5)), WidgetTime.dueLabel(now, at(2026, 11, 4, 18, 5), zone))
        assertEquals(DueLabel.Tomorrow, WidgetTime.dueLabel(now, at(2026, 11, 5, 0, 10), zone))
        assertEquals(DueLabel.ThisWeek(DayOfWeek.FRIDAY), WidgetTime.dueLabel(now, at(2026, 11, 6, 8, 0), zone))
        assertEquals(DueLabel.ThisWeek(DayOfWeek.TUESDAY), WidgetTime.dueLabel(now, at(2026, 11, 10, 8, 0), zone))
        assertEquals(DueLabel.Later(LocalDate.of(2026, 11, 11)), WidgetTime.dueLabel(now, at(2026, 11, 11, 8, 0), zone))
    }

    @Test
    fun `due labels follow the phone's time zone`() {
        // 23:30 UTC on the 4th is already the 5th in Kolkata.
        val utc = ZoneId.of("UTC")
        val now = at(2026, 11, 4, 20, 0, utc)
        val due = at(2026, 11, 4, 23, 30, utc)
        assertEquals(DueLabel.Today(LocalTime.of(23, 30)), WidgetTime.dueLabel(now, due, utc))
        assertEquals(DueLabel.Tomorrow, WidgetTime.dueLabel(at(2026, 11, 4, 9, 0), due, zone))
    }

    @Test
    fun `next redraw is local midnight when no card falls due sooner`() {
        val now = at(2026, 11, 4, 21, 0)
        val midnight = at(2026, 11, 5, 0, 0)
        assertEquals(midnight + WidgetTime.BOUNDARY_SLACK_MS, WidgetTime.nextRefreshAt(now, zone, emptyList()))
        // Past due times and ones after midnight don't pull it earlier.
        assertEquals(
            midnight + WidgetTime.BOUNDARY_SLACK_MS,
            WidgetTime.nextRefreshAt(now, zone, listOf(now - 5_000L, now, midnight + 60_000L))
        )
    }

    @Test
    fun `next redraw is the next card falling due before midnight`() {
        val now = at(2026, 11, 4, 9, 0)
        val due = at(2026, 11, 4, 14, 30)
        assertEquals(due + WidgetTime.BOUNDARY_SLACK_MS, WidgetTime.nextRefreshAt(now, zone, listOf(at(2026, 11, 4, 20, 0), due)))
    }

    @Test
    fun `midnight is computed in local time across a daylight-saving change`() {
        val ny = ZoneId.of("America/New_York")
        // 2026-11-01 is the US fall-back day: that day has 25 hours.
        val now = at(2026, 11, 1, 12, 0, ny)
        val expected = at(2026, 11, 2, 0, 0, ny) + WidgetTime.BOUNDARY_SLACK_MS
        assertEquals(expected, WidgetTime.nextRefreshAt(now, ny, emptyList()))
    }

    // ── word of the day card ────────────────────────────────────────────

    @Test
    fun `word card keeps the first senses and distinct related words`() {
        val entry = DictEntry(
            "lucid",
            listOf(
                DictSense("adj", "(of language) transparently clear", listOf("limpid", "luculent", "Lucid", "crystal_clear"), emptyList()),
                DictSense("adj", "having a clear mind", emptyList(), listOf("confused")),
                DictSense("adj", "capable of thinking clearly", listOf("coherent", "limpid", "logical"), emptyList()),
                DictSense("adj", "a fourth sense", listOf("extra"), emptyList()),
            )
        )
        val card = WidgetWordCard.from(entry, maxSenses = 3, maxAlso = 4)
        assertEquals("lucid", card.word)
        assertEquals(3, card.senses.size)
        assertEquals("(of language) transparently clear", card.senses.first().gloss)
        assertEquals(listOf("limpid", "luculent", "crystal clear", "coherent"), card.also)
        assertEquals(listOf("confused"), card.opposite)
    }

    @Test
    fun `word card with no related words has empty lists`() {
        val card = WidgetWordCard.from(DictEntry("laager", listOf(DictSense("n", "a camp", emptyList(), emptyList()))))
        assertTrue(card.also.isEmpty())
        assertTrue(card.opposite.isEmpty())
    }
}
