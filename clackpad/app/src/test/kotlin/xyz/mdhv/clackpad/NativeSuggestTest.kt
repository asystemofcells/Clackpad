package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * typing-2/item F/H — [NativeSuggest]'s [NativeSuggest.Inputs]-based
 * [NativeSuggest.suggest], assembled in keyboard.html's own order
 * (refreshSugg :5082-5100 / suggestWords :5306-5344): pairLeads, then
 * promoted, then the frequency-ordered base scan, then the REST-state
 * branch for an empty prefix, with `closest` always prepended last,
 * non-destructively. Runs against the REAL bundled `dict_full_en.txt`
 * (Robolectric — [NativeSuggest] reads it off a real [android.content.Context]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeSuggestTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test
    fun `up to max candidates come back for a common prefix`() {
        val out = NativeSuggest.suggest(ctx, "th", 12)
        assertEquals(12, out.size)
        // Every hit really does complete the prefix (case-insensitively) and
        // isn't the prefix itself.
        for (w in out) {
            assertTrue(w, w.length > 2)
            assertTrue(w, w.lowercase().startsWith("th"))
        }
    }

    @Test
    fun `pairLeads come first, then promoted, then the base scan, de-duplicated`() {
        val inputs = NativeSuggest.Inputs(
            pairLeads = listOf("think"),
            promoted = listOf("think", "those"),   // "think" also a pairLead — must not repeat
        )
        val out = NativeSuggest.suggest(ctx, "th", 6, inputs)
        assertEquals("think", out[0])
        assertEquals("those", out[1])
        assertEquals(1, out.count { it.equals("think", ignoreCase = true) })
        assertEquals(6, out.size)
    }

    @Test
    fun `closest is prepended non-destructively and never displaces a real candidate`() {
        val out = NativeSuggest.suggest(ctx, "th", 5, NativeSuggest.Inputs(closest = "teh"))
        assertEquals("teh", out[0])
        assertEquals(5, out.size)
    }

    @Test
    fun `closest already present in the list is not duplicated`() {
        val out = NativeSuggest.suggest(ctx, "th", 3, NativeSuggest.Inputs(closest = out0(ctx)))
        assertEquals(1, out.count { it.equals(out0(ctx), ignoreCase = true) })
    }

    private fun out0(ctx: android.content.Context): String =
        NativeSuggest.suggest(ctx, "th", 1)[0]

    @Test
    fun `userWords are offered ahead of the base scan`() {
        val out = NativeSuggest.suggest(ctx, "th", 4, NativeSuggest.Inputs(userWords = listOf("thermionic")))
        assertEquals("thermionic", out[0])
    }

    @Test
    fun `empty prefix without rest set returns nothing`() {
        assertTrue(NativeSuggest.suggest(ctx, "", 8).isEmpty())
    }

    @Test
    fun `empty prefix with rest set leads with promoted words then REST, de-duplicated`() {
        val out = NativeSuggest.suggest(ctx, "", 8, NativeSuggest.Inputs(promoted = listOf("the"), rest = true))
        assertEquals("the", out[0])   // promoted leads even though it's already in REST
        assertEquals(1, out.count { it == "the" })
        assertEquals(NativeSuggest.REST.size, out.size)   // "the" de-duped, REST fills the rest
    }

    @Test
    fun `REST is the JS's own at-rest starter list`() {
        assertEquals(listOf("the", "and", "you", "that", "have", "for", "with", "this"), NativeSuggest.REST)
    }

    @Test
    fun `lang2 interleaves by rank with the base scan when present`() {
        val out = NativeSuggest.suggest(ctx, "th", 4, NativeSuggest.Inputs(lang2 = listOf("thoralla", "thoribbon")))
        // Interleaved: base[0], lang2[0], base[1], lang2[1], ...
        assertEquals("thoralla", out[1])
        assertEquals("thoribbon", out[3])
    }

    // ── typing-4/item C — the real bundled hi dictionary against "na" ──────

    @Test
    fun `lang2 interleave with real hi dictionary produces en0,xx0,en1 for prefix na`() {
        // dict_full_en.txt's own top "na" matches, frequency order: name,
        // national, natural (verified against the bundled asset). lang_hi.json
        // (id order): hai,hain,ho,hoon,tha,thi,the,kya,kyun,kaise,kahan,kaun,
        // kab,nahi,nahin,… — "nahi"/"nahin" are its own first "na" matches.
        val hi = readLangHi()
        val out = NativeSuggest.suggest(ctx, "na", 3, NativeSuggest.Inputs(lang2 = hi))
        assertEquals(listOf("name", "nahi", "national"), out)
    }

    @Test
    fun `lang2 candidates already offered by a lead are not duplicated`() {
        // "nahi" is a real hi word; if the vernacular/pair layer already
        // promoted it as a LEAD, the lang2 interleave must not offer it a
        // second time (item C's own "dedupe against what the leads already
        // contributed" note).
        val hi = readLangHi()
        val out = NativeSuggest.suggest(ctx, "na", 4, NativeSuggest.Inputs(promoted = listOf("nahi"), lang2 = hi))
        assertEquals(1, out.count { it.equals("nahi", ignoreCase = true) })
        assertEquals("nahi", out[0])   // still leads, from `promoted`, not duplicated by the interleave
    }

    /** The real bundled `assets/dicts/lang_hi.json` — no fixture, so the
     *  interleave test above is the exact behaviour a "hi" second-language
     *  user sees, not a stand-in list that could silently drift from it. */
    private fun readLangHi(): List<String> {
        val text = ctx.assets.open("dicts/lang_hi.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val arr = org.json.JSONArray(text)
        return (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotEmpty() }
    }

    @Test
    fun `max of 0 or less always returns empty`() {
        assertTrue(NativeSuggest.suggest(ctx, "th", 0).isEmpty())
    }

    // ── round7/item1 — the shipped bigram model (assets/bigrams_en.txt,
    // scripts/build_bigrams.py) driving the REST-state / prefix ranking ────

    @Test
    fun `empty prefix after thank offers you first with the shipped model`() {
        val bigramLeads = NativeSuggest.bigramFollowers(ctx, "thank")
        assertTrue("expected the shipped model to know a follower of 'thank', got $bigramLeads",
            bigramLeads.isNotEmpty())
        val out = NativeSuggest.suggest(ctx, "", 8, NativeSuggest.Inputs(bigramLeads = bigramLeads, rest = true))
        assertEquals("you", out[0])
    }

    @Test
    fun `a learned pair outranks the bigram follower in the REST branch`() {
        // Synthetic: [pairContinuationsRest] output ("morning", the LEARNED
        // "good morning" follower) must lead [bigramFollowers] output
        // ("thing", a stand-in bigram guess) even though both are offered.
        val out = NativeSuggest.suggest(
            ctx, "", 8,
            NativeSuggest.Inputs(pairLeads = listOf("morning"), bigramLeads = listOf("thing"), rest = true),
        )
        assertEquals(listOf("morning", "thing"), out.take(2))
    }

    @Test
    fun `prefix y after thank ranks you first via the bigram lead`() {
        val bigramLeads = NativeSuggest.bigramFollowers(ctx, "thank")
        val out = NativeSuggest.suggest(ctx, "y", 6, NativeSuggest.Inputs(bigramLeads = bigramLeads))
        assertEquals("you", out[0])
    }

    @Test
    fun `REST still appears when nothing is known about the previous word`() {
        val bigramLeads = NativeSuggest.bigramFollowers(ctx, "zibblequonk")   // not a real word — no model entry
        assertTrue(bigramLeads.isEmpty())
        val out = NativeSuggest.suggest(ctx, "", 8, NativeSuggest.Inputs(bigramLeads = bigramLeads, rest = true))
        assertEquals(NativeSuggest.REST, out)
    }

    // ── round 19 — the layering around the model's list ──────────────────────────────────────────────

    @Test
    fun `the user's own promoted words keep their place when the model fills the REST strip`() {
        val model = listOf("m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8")
        val out = NativeSuggest.suggest(
            ctx, "", 8,
            NativeSuggest.Inputs(bigramLeads = model, promoted = listOf("own1", "own2"), rest = true),
        )
        assertEquals(8, out.size)
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5", "m6", "own1", "own2"), out)
    }

    @Test
    fun `a learned pair still leads the model in REST and the model still follows it`() {
        val out = NativeSuggest.suggest(
            ctx, "", 8,
            NativeSuggest.Inputs(
                pairLeads = listOf("pair"), bigramLeads = listOf("m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8"),
                promoted = listOf("own1"), rest = true,
            ),
        )
        assertEquals(listOf("pair", "m1", "m2", "m3", "m4", "m5", "m6", "own1"), out)
    }

    @Test
    fun `a complete model list suppresses the frequency scan, an incomplete one is topped up from it`() {
        val s0 = NativeSuggest.dictionaryScans
        val topped = NativeSuggest.suggest(ctx, "th", 5, NativeSuggest.Inputs(bigramLeads = listOf("thx")))
        assertEquals("thx", topped[0])
        assertEquals(5, topped.size)
        val s1 = NativeSuggest.dictionaryScans
        assertEquals("an incomplete model list is topped up from the dictionary", s0 + 1, s1)
        val complete = NativeSuggest.suggest(ctx, "th", 5, NativeSuggest.Inputs(bigramLeads = listOf("thx"), modelComplete = true))
        assertEquals(listOf("thx"), complete)
        assertEquals("a complete one does not walk the dictionary at all", s1, NativeSuggest.dictionaryScans)
    }

    @Test
    fun `ranking is a pure function - the strip suggests, it never inserts`() {
        val m = NativeSuggest.ngramModel(ctx)!!
        val c = m.contextOf("thank you ", true)
        val a = m.rank(c, "", 8).toList()
        assertEquals(a, m.rank(c, "", 8).toList())
    }

    @Test
    fun `the shipped n-gram asset loads against the bundled dictionary`() {
        // Replaces round7's "bigram asset parses, every head has <= 6 followers" (that table is gone: the
        // asset is now assets/ngram_en.bin, whose word map is dict_full_en.txt's line numbers).
        val m = NativeSuggest.ngramModel(ctx)
        assertTrue("ngram_en.bin must load (a stale model would silently disable the whole predictor)", m != null)
        assertTrue(m!!.wordCount in 20_000..65_000)
        assertTrue(m.idOf("the") in 0..3)   // ids are unigram ranks
        assertTrue(m.idOf("thanks") >= 0)
        assertEquals(-1, m.idOf("zibblequonk"))
    }
}
