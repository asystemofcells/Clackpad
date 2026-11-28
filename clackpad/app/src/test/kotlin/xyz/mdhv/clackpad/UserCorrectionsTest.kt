package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The My corrections store: validation, parsing, the sanitizer pass, the Never Correct helpers and the row merge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserCorrectionsTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", 0)

    @Test fun `clean lower-cases, trims and straightens the apostrophe`() {
        assertEquals("don't", UserCorrections.clean("  Don’t "))
        assertEquals("e-mail", UserCorrections.clean("E-Mail"))
        assertEquals("a", UserCorrections.clean("a"))
        assertEquals("x".repeat(32), UserCorrections.clean("X".repeat(32)))
    }

    @Test fun `clean refuses anything but letters, apostrophes and hyphens`() {
        for (bad in listOf("", "   ", "x".repeat(33), "two words", "a1", "a_b", "'", "-", "a/b", "http://x", "a\nb", "💥")) assertNull(bad, UserCorrections.clean(bad))
        assertNull(UserCorrections.clean(null))
    }

    @Test fun `a pair needs two valid, different words`() {
        assertEquals("teh" to "the", UserCorrections.pair("Teh", "the"))
        assertNull(UserCorrections.pair("the", "THE"))
        assertNull(UserCorrections.pair("teh", "th e"))
        assertNull(UserCorrections.pair("", "the"))
    }

    @Test fun `parse keeps valid rules in order and drops garbage`() {
        val raw = """{"teh":"the","Bad Key":"x","same":"same","num":5,"nul":null,"UP":"Fixed","ok-ok":"fine"}"""
        assertEquals(listOf("teh" to "the", "up" to "fixed", "ok-ok" to "fine"), UserCorrections.parse(raw).toList())
        for (junk in listOf(null, "", "  ", "not json", "[1,2]", "\"x\"", "{")) assertTrue("$junk", UserCorrections.parse(junk).isEmpty())
    }

    @Test fun `parse caps the table at 500 rules`() {
        val o = org.json.JSONObject()
        for (i in 0 until 600) o.put("w" + "abcdefghij"[i % 10] + "x".repeat(i / 10 % 5) + "z".repeat(i / 50 + 1), "fixed")
        val n = UserCorrections.parse(o.toString()).size
        assertEquals(UserCorrections.MAX_ENTRIES, minOf(n, UserCorrections.MAX_ENTRIES))
        assertTrue(n <= UserCorrections.MAX_ENTRIES)
    }

    @Test fun `sanitize is canonical and idempotent`() {
        val once = UserCorrections.sanitize("""{"Teh":"The","bad key":"x"}""")
        assertEquals("""{"teh":"the"}""", once)
        assertTrue(UserCorrections.isCanonical(once))
        assertEquals(once, UserCorrections.sanitize(once))
        assertEquals("{}", UserCorrections.sanitize("garbage"))
    }

    @Test fun `with adds or replaces a rule and reports why it refuses`() {
        val one = UserCorrections.with(emptyMap(), "Teh", "The").first!!
        assertEquals(mapOf("teh" to "the"), one)
        assertEquals(mapOf("teh" to "tha"), UserCorrections.with(one, "teh", "tha").first)
        assertEquals(UserCorrections.Problem.BAD_TYPO, UserCorrections.with(one, "t h", "x").second)
        assertEquals(UserCorrections.Problem.BAD_FIX, UserCorrections.with(one, "abc", "a b").second)
        assertEquals(UserCorrections.Problem.SAME, UserCorrections.with(one, "abc", "ABC").second)
        val full = (0 until UserCorrections.MAX_ENTRIES).associate { "t${'a' + it % 26}".plus("b".repeat(it / 26 + 1)) to "fixed" }
        assertEquals(UserCorrections.MAX_ENTRIES, full.size)
        assertEquals(UserCorrections.Problem.FULL, UserCorrections.with(full, "brandnew", "fixed").second)
        assertNull("replacing a held typo is not growth", UserCorrections.with(full, full.keys.first(), "other").second)
        assertEquals(emptyMap<String, String>(), UserCorrections.without(one, "TEH"))
    }

    @Test fun `PrefSanitizer repairs the stored value and removes it when nothing is left`() {
        val p = prefs
        p.edit().clear().putString(UserCorrections.KEY, """{"Teh":"The","bad key":"x"}""").commit()
        assertEquals(1, PrefSanitizer.sanitize(p))
        assertEquals("""{"teh":"the"}""", p.getString(UserCorrections.KEY, null))
        assertEquals(0, PrefSanitizer.sanitize(p))
        p.edit().putString(UserCorrections.KEY, "][").commit()
        PrefSanitizer.sanitize(p)
        assertFalse(p.contains(UserCorrections.KEY))
        p.edit().putInt(UserCorrections.KEY, 3).commit()
        PrefSanitizer.sanitize(p)
        assertFalse("a wrong-typed value is dropped like any other pref", p.contains(UserCorrections.KEY))
    }

    @Test fun `save and load round-trip, and an empty table removes the key`() {
        val p = prefs
        p.edit().clear().commit()
        UserCorrections.save(p, mapOf("teh" to "the", "frend" to "friend"))
        assertEquals(mapOf("teh" to "the", "frend" to "friend"), UserCorrections.load(p))
        UserCorrections.save(p, emptyMap())
        assertFalse(p.contains(UserCorrections.KEY))
        assertTrue(UserCorrections.load(p).isEmpty())
    }

    @Test fun `never-correct helpers add once, report it, and drop the usage counter on remove`() {
        val p = prefs
        p.edit().clear().putString("no_correct", "ok").commit()
        assertTrue(UserCorrections.addNever(p, "Teh"))
        assertFalse("already there", UserCorrections.addNever(p, "teh"))
        assertFalse("not a word the list accepts", UserCorrections.addNever(p, "a b"))
        assertEquals(listOf("ok", "teh"), UserCorrections.neverWords(p))
        NeverCorrectStats.bump(p, "teh")
        UserCorrections.removeNever(p, "teh")
        assertEquals(listOf("ok"), UserCorrections.neverWords(p))
        assertEquals(0, NeverCorrectStats.count(NeverCorrectStats.load(p), "teh"))
    }

    // ── the merged rows ──

    private fun ms(typo: String, fix: String, a: Long, r: Long = 0) = MistakeStat(typo, fix, a, r)

    @Test fun `rows merge rules, identified pairs and never-correct words in that order`() {
        val rows = CorrectionRows.build(
            rules = mapOf("zzz" to "own", "teh" to "tha", "wierd" to "weird"),
            identified = listOf(ms("teh", "the", 9), ms("teh", "tha", 4, 1), ms("adn", "and", 6, 2), ms("recieve", "receive", 10)),
            never = listOf("ok", "wierd"),
        )
        assertEquals(listOf("teh", "zzz", "recieve", "adn", "ok", "wierd"), rows.map { it.typo })
        val teh = rows[0]
        assertEquals(CorrectionRow.Kind.EDITED, teh.kind); assertEquals("tha", teh.fix); assertEquals(4L, teh.applied); assertEquals(75, teh.keptPercent)
        assertEquals(CorrectionRow.Kind.MINE, rows[1].kind); assertNull(rows[1].keptPercent)
        assertEquals(CorrectionRow.Kind.CLACKPAD, rows[2].kind); assertEquals(10L, rows[2].applied)
        assertEquals(66, rows[3].keptPercent)
        assertEquals(CorrectionRow.Kind.LEFT_ALONE, rows[4].kind); assertNull(rows[4].fix)
        assertEquals("a never-correct word hides its rule", CorrectionRow.Kind.LEFT_ALONE, rows[5].kind)
    }

    @Test fun `rows filter on either side of a pair`() {
        val all = { q: String -> CorrectionRows.build(mapOf("teh" to "the"), listOf(ms("recieve", "receive", 3)), listOf("ok"), q).map { it.typo } }
        assertEquals(listOf("recieve"), all("RECEI"))
        assertEquals(listOf("teh"), all("the"))
        assertEquals(listOf("ok"), all("ok"))
        assertTrue(all("nothing").isEmpty())
        assertEquals(3, all("").size)
    }
}
