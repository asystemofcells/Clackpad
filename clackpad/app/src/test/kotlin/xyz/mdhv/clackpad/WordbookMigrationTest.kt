package xyz.mdhv.clackpad

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the SharedPreferences-JSON → SQLite migration over a **realistic old
 * blob**: the exact `{"w","t","b","d"}` row shape the pre-FSRS `Wordbook` wrote,
 * including the two legacy oddities that actually exist in the wild — rows
 * written before Leitner was added (no `"b"`/`"d"` keys at all) and rows for
 * words looked up but never graded (`"d": 0`).
 *
 * What this can and cannot cover, stated plainly: it exercises
 * [Wordbook.legacyRowToCard], which is the entire *semantic* content of the
 * migration — which words survive, and what FSRS state each one lands in. It
 * does **not** exercise the `SQLiteDatabase.insertWithOnConflict` call that
 * writes those rows, because that needs an Android runtime and this project has
 * no Robolectric or instrumentation harness (and adding one for a single INSERT
 * would be a poor trade). The insert itself is a straight column-for-column
 * mapping in `Wordbook.valuesFor`.
 *
 * `org.json` in the unit-test `android.jar` is a throwing stub, so the real
 * implementation is on the test classpath — see the `testImplementation` note
 * in `app/build.gradle.kts`. It is test-scope only and never ships.
 */
class WordbookMigrationTest {

    private val day = Fsrs.DAY_MS
    private val now = 1_760_000_000_000L // a fixed, plausible "now"

    /**
     * A believable pre-FSRS Wordbook: a spread of Leitner boxes, a couple of
     * never-graded lookups, one ancient pre-Leitner row, and one junk row.
     */
    private fun legacyBlob(): JSONArray = JSONArray(
        """
        [
          {"w":"petrichor",     "t":${now - 1 * day},  "b":1, "d":${now + 1 * day}},
          {"w":"susurrus",      "t":${now - 5 * day},  "b":2, "d":${now + 3 * day}},
          {"w":"vellichor",     "t":${now - 9 * day},  "b":3, "d":${now - 2 * day}},
          {"w":"apricity",      "t":${now - 20 * day}, "b":4, "d":${now + 9 * day}},
          {"w":"sonder",        "t":${now - 60 * day}, "b":5, "d":${now + 21 * day}},
          {"w":"limerence",     "t":${now - 2 * day},  "b":1, "d":0},
          {"w":"hiraeth",       "t":${now - 3 * day}},
          {"w":"",              "t":${now - 3 * day},  "b":2, "d":${now}},
          {"w":"eigengrau",     "t":${now - 40 * day}, "b":9, "d":${now + 4 * day}}
        ]
        """.trimIndent(),
    )

    private fun migrate(arr: JSONArray): Map<String, Triple<String, Long, FsrsCard>> {
        val out = LinkedHashMap<String, Triple<String, Long, FsrsCard>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val row = Wordbook.legacyRowToCard(o) ?: continue
            out[row.first] = row
        }
        return out
    }

    // ── nothing is lost ──────────────────────────────────────────────────────

    @Test
    fun `every real word in the legacy blob survives migration`() {
        val got = migrate(legacyBlob())
        val expected = listOf(
            "petrichor", "susurrus", "vellichor", "apricity",
            "sonder", "limerence", "hiraeth", "eigengrau",
        )
        assertEquals("migrated word set", expected.toSet(), got.keys.toSet())
        // 9 rows in, 8 out: only the blank-word junk row is dropped.
        assertEquals(8, got.size)
    }

    @Test
    fun `the blank-word junk row is the only thing dropped`() {
        assertNull(Wordbook.legacyRowToCard(org.json.JSONObject("""{"w":"","t":1,"b":2,"d":3}""")))
        assertNull(Wordbook.legacyRowToCard(org.json.JSONObject("""{"t":1}""")))
    }

    @Test
    fun `lookup recency is carried across verbatim`() {
        val got = migrate(legacyBlob())
        assertEquals(now - 60 * day, got.getValue("sonder").second)
        assertEquals(now - 1 * day, got.getValue("petrichor").second)
    }

    // ── boxes map sensibly ───────────────────────────────────────────────────

    @Test
    fun `each graded box lands in Review with its own Leitner spacing as stability`() {
        val got = migrate(legacyBlob())
        val expected = mapOf(
            "petrichor" to 1.0, "susurrus" to 3.0, "vellichor" to 7.0,
            "apricity" to 14.0, "sonder" to 30.0,
        )
        for ((word, stability) in expected) {
            val card = got.getValue(word).third
            assertEquals("$word state", CardState.REVIEW, card.state)
            assertNull("$word step", card.step)
            assertEquals("$word stability", stability, card.stability!!, 0.0)
            assertNotNull("$word difficulty", card.difficulty)
        }
    }

    @Test
    fun `due dates are preserved exactly so nothing comes early or late`() {
        val got = migrate(legacyBlob())
        assertEquals(now + 1 * day, got.getValue("petrichor").third.due)
        assertEquals(now - 2 * day, got.getValue("vellichor").third.due) // still overdue
        assertEquals(now + 21 * day, got.getValue("sonder").third.due)
    }

    @Test
    fun `an already-overdue card is still overdue after migration`() {
        val card = migrate(legacyBlob()).getValue("vellichor").third
        assertTrue("vellichor should still be due", card.due <= now)
    }

    @Test
    fun `last review is reconstructed from due minus the box interval`() {
        // Leitner set due = reviewedAt + INTERVAL_DAYS[box-1]. Inverting that
        // is what stops the first post-migration Good from seeing
        // retrievability 0 and handing out a wildly inflated stability bonus.
        val got = migrate(legacyBlob())
        assertEquals(now + 1 * day - 1 * day, got.getValue("petrichor").third.lastReview)
        assertEquals(now + 3 * day - 3 * day, got.getValue("susurrus").third.lastReview)
        assertEquals(now + 21 * day - 30 * day, got.getValue("sonder").third.lastReview)
    }

    @Test
    fun `a reconstructed last-review gives a sane retrievability not zero`() {
        val s = Fsrs(enableFuzzing = false)
        val card = migrate(legacyBlob()).getValue("sonder").third
        val r = s.retrievability(card, card.due)
        // Due date == one stability out == the 0.9 that defines stability.
        assertEquals(0.9, r, 1e-9)
    }

    // ── never-graded rows stay new ───────────────────────────────────────────

    @Test
    fun `a looked-up-but-never-graded word migrates as a genuinely new card`() {
        val card = migrate(legacyBlob()).getValue("limerence").third
        assertEquals(CardState.LEARNING, card.state)
        assertEquals(0, card.step)
        assertNull("no invented stability", card.stability)
        assertNull("no invented difficulty", card.difficulty)
        assertNull("no invented review history", card.lastReview)
        assertEquals("due immediately", 0L, card.due)
    }

    @Test
    fun `a pre-Leitner row with no b or d keys also migrates as new`() {
        val card = migrate(legacyBlob()).getValue("hiraeth").third
        assertEquals(CardState.LEARNING, card.state)
        assertNull(card.stability)
        assertEquals(0L, card.due)
    }

    // ── robustness ───────────────────────────────────────────────────────────

    @Test
    fun `an out-of-range box is clamped rather than dropped or crashing`() {
        // "b":9 is not a real Leitner box; the word must still survive, at the
        // top box's spacing, rather than vanish.
        val card = migrate(legacyBlob()).getValue("eigengrau").third
        assertEquals(CardState.REVIEW, card.state)
        assertEquals(30.0, card.stability!!, 0.0)
        assertEquals(now + 4 * day, card.due)
    }

    @Test
    fun `progress is strictly ordered by the old box after migration`() {
        // The migration's headline promise: someone at box 5 must still be
        // meaningfully ahead of someone at box 1.
        val got = migrate(legacyBlob())
        val ladder = listOf("petrichor", "susurrus", "vellichor", "apricity", "sonder")
            .map { got.getValue(it).third.stability!! }
        for (i in 1 until ladder.size) assertTrue("box ${i + 1} > box $i", ladder[i] > ladder[i - 1])
    }

    @Test
    fun `a migrated box-5 card answered Good schedules further out not back to day one`() {
        val s = Fsrs(enableFuzzing = false)
        val card = migrate(legacyBlob()).getValue("sonder").third
        val reviewedAt = card.due
        val next = s.review(card, Grade.GOOD, reviewedAt)
        val days = (next.due - reviewedAt) / day
        assertTrue("expected a long interval, got ${days}d", days >= 30)
    }

    @Test
    fun `an empty or corrupt legacy blob migrates to nothing rather than throwing`() {
        assertEquals(0, migrate(JSONArray("[]")).size)
        assertEquals(0, migrate(JSONArray("""[null, 3, "x"]""")).size)
    }

    @Test
    fun `a duplicated word in the blob does not lose the others`() {
        // The legacy writer deduped, but a restored or hand-edited blob need
        // not have. The migration uses INSERT OR IGNORE, so the first row wins
        // and the rest of the deck is unaffected.
        val arr = JSONArray(
            """[{"w":"a","t":1,"b":5,"d":${now}},{"w":"a","t":2,"b":1,"d":${now}},{"w":"b","t":3,"b":2,"d":${now}}]""",
        )
        val seen = ArrayList<String>()
        for (i in 0 until arr.length()) {
            Wordbook.legacyRowToCard(arr.getJSONObject(i))?.let { seen.add(it.first) }
        }
        assertEquals(listOf("a", "a", "b"), seen)
        assertEquals(setOf("a", "b"), seen.toSet())
    }

    // ── the old cap is gone ──────────────────────────────────────────────────

    @Test
    fun `the deck capacity is now thousands of cards not two hundred`() {
        assertTrue("capacity ${Wordbook.CAPACITY} should be in the thousands", Wordbook.CAPACITY >= 1000)
    }

    @Test
    fun `a legacy blob far larger than the old 200 cap migrates in full`() {
        val arr = JSONArray()
        repeat(5_000) { i ->
            arr.put(
                org.json.JSONObject()
                    .put("w", "word$i").put("t", now - i)
                    .put("b", (i % 5) + 1).put("d", now + i),
            )
        }
        val got = migrate(arr)
        assertEquals("no word may be dropped by the old MAX=200 cap", 5_000, got.size)
    }

    // ── interval formatting shown on the grade buttons ───────────────────────

    @Test
    fun `formatInterval reads the way a flashcard button should`() {
        assertEquals("<1m", Wordbook.formatInterval(30_000L))
        assertEquals("1m", Wordbook.formatInterval(60_000L))
        assertEquals("10m", Wordbook.formatInterval(600_000L))
        assertEquals("2h", Wordbook.formatInterval(2 * 3_600_000L))
        assertEquals("4d", Wordbook.formatInterval(4 * day))
        assertTrue(Wordbook.formatInterval(90 * day).endsWith("mo"))
        assertTrue(Wordbook.formatInterval(800 * day).endsWith("y"))
    }
}
