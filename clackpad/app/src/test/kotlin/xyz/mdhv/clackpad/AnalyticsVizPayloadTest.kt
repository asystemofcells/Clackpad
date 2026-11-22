package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.mdhv.clackpad.AnalyticsVizPayload.VizText
import java.io.File

/**
 * [AnalyticsVizPayload]: what the kit page is told to draw, with no Android in sight. One test per card type, the empty and off
 * states, localisation through the string resolver, the caps, finite non-negative numbers, and the encoder that keeps every
 * untrusted string (a hostile app label or word) inert JSON.
 */
class AnalyticsVizPayloadTest {

    /** A resolver that is not the English app: every string is tagged, so a hard-coded English fallback would show. */
    private class FakeStrings(val tag: String = "§") : AnalyticsVizPayload.VizStrings {
        override fun text(k: VizText, vararg args: Any?): String = tag + k.name + (if (args.isEmpty()) "" else args.joinToString(prefix = "(", postfix = ")", separator = "|"))
        override fun shortDate(day: Int): String = "d$day"
        override fun appLabel(pkg: String): String = labels[pkg] ?: pkg
        override fun kindLabel(kind: String): String = "kind:$kind"
        override fun caption(card: String, snap: AnalyticsSnapshot): String? = captions[card]
        override fun languageTag(): String = "de-DE"
        val labels = HashMap<String, String>()
        val captions = HashMap<String, String?>()
    }

    private val today = 20_000

    private fun totals(fixes: Long = 0, reverted: Long = 0, emoji: Long = 0, gifs: Long = 0) = Totals(
        words = 1000, keys = 5000, backspaces = 300, suggestionTaps = 40, keystrokesSaved = 200, sessions = 60,
        emoji = emoji, gifs = gifs, stickers = 0, shortcuts = 0, macros = 0, fixesApplied = fixes, fixesReverted = reverted, streakDays = 3, activeDays = 10,
    )

    private fun wpm(values: List<Double?>) = WpmSummary(
        series = values.mapIndexed { i, v -> DayValue(today - values.size + 1 + i, v) }, average = values.filterNotNull().average().takeIf { !it.isNaN() },
        latest = values.filterNotNull().lastOrNull(), bestBurst = 61.0, trend = WpmMath.Trend.UP, lastWeek = 40.0, prevWeek = 35.0, activeMinutes = 120,
    )

    private fun vern(personal: Int = 0) = VernacularSummary(emptyList(), personal, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

    private fun snap(
        wpm: WpmSummary = wpm(listOf(30.0, null, 32.5, 35.0)),
        words: List<WordCount> = listOf(WordCount("project", 142), WordCount("yaar", 61, personal = true), WordCount("tea", 26)),
        wordLevel: Boolean = true,
        apps: List<AppStat> = listOf(AppStat("com.whatsapp", 120, 5400), AppStat("com.slack", 29, 1500)),
        langs: List<LangStat> = listOf(LangStat("en", "English", 8200, 0.82), LangStat("hi", "Hindi", 1800, 0.18)),
        totals: Totals = totals(fixes = 78, reverted = 12, emoji = 83, gifs = 9),
        kinds: List<TermStat> = listOf(TermStat("define", 14), TermStat("dict-app", 9)),
        tests: List<AnalyticsTestRow> = listOf(test(1, 41.0), test(2, 44.4), test(3, 43.0)),
        sessions: List<DayValue> = (0 until 14).map { DayValue(today - 13 + it, it.toDouble()) },
        hasData: Boolean = true,
        vern: VernacularSummary = vern(personal = 4),
    ) = AnalyticsSnapshot(
        today = today, rangeDays = 30, fromDay = today - 29, collecting = true, wordLevel = wordLevel, hasData = hasData, wpm = wpm,
        speedTests = tests, gameRuns = emptyList(), topWords = words, mistakes = emptyList(), lookups = emptyList(), lookupKinds = kinds,
        apps = apps, languages = langs, vernacular = vern, sessionsPerDay = sessions, totals = totals, insights = emptyList(),
        dataFirstDay = today - 39, dataLastDay = today,
    )

    private fun test(i: Int, wpm: Double) = AnalyticsTestRow(ts = (today - 10 + i) * 86_400_000L, kind = "speedtest", wpm = wpm, gross = wpm + 3, accuracy = 96.0, seconds = 60.0)

    private fun emptySnap() = snap(
        wpm = wpm(listOf(null, null, null)), words = emptyList(), apps = emptyList(), langs = emptyList(), totals = totals(),
        kinds = emptyList(), tests = emptyList(), sessions = (0 until 14).map { DayValue(today - 13 + it, 0.0) }, hasData = false, vern = vern(),
    )

    private fun build(s: AnalyticsSnapshot = snap(), strings: FakeStrings = FakeStrings(), cols: Int = 2): AnalyticsVizPayload.Payload =
        AnalyticsVizPayload.build(s, strings, cols)

    private fun card(p: AnalyticsVizPayload.Payload, id: String) = p.cards.first { it.id == id }
    private fun json(p: AnalyticsVizPayload.Payload) = JSONObject(p.toJson())
    private fun jcard(p: AnalyticsVizPayload.Payload, id: String): JSONObject {
        val a = json(p).getJSONArray("cards")
        return (0 until a.length()).map { a.getJSONObject(it) }.first { it.getString("id") == id }
    }

    // ───────────────────────── one test per card type ─────────────────────────

    @Test fun `there are nine cards in the dashboard order and each has a title and a description`() {
        val p = build()
        assertEquals(AnalyticsVizPayload.CARD_IDS, p.cards.map { it.id })
        p.cards.forEach { assertTrue(it.id, it.title.isNotBlank() && it.desc.isNotBlank()) }
        assertTrue(p.cards.all { it.kind == null || it.kind in AnalyticsVizPayload.ALLOWED_KINDS })
    }

    @Test fun `typing is a line of wpm per day with gaps kept as null and the dates as the x labels`() {
        val c = jcard(build(), "typing")
        assertEquals("line", c.getString("kind"))
        val series = c.getJSONArray("data").getJSONObject(0)
        assertEquals("§WPM", series.getString("label"))
        val v = series.getJSONArray("values")
        assertEquals(4, v.length()); assertTrue(v.isNull(1)); assertEquals(32.5, v.getDouble(2), 0.0)
        assertEquals(4, c.getJSONObject("opts").getJSONArray("x").length())
        assertEquals("d${today - 3}", c.getJSONObject("opts").getJSONArray("x").getString(0))
    }

    @Test fun `top words are ranked bars, own words are hatched, a tap opens the word`() {
        val c = jcard(build(), "words")
        assertEquals("bars", c.getString("kind")); assertEquals("word", c.getString("select"))
        val rows = c.getJSONArray("data")
        assertEquals("project", rows.getJSONObject(0).getString("label")); assertEquals(142.0, rows.getJSONObject(0).getDouble("value"), 0.0)
        assertEquals("solid", rows.getJSONObject(0).getString("fill")); assertEquals("hatch", rows.getJSONObject(1).getString("fill"))
        // bars that mean nothing special each get a different fill, so the chart is not a stack of identical bars
        val fills = (0 until rows.length()).map { rows.getJSONObject(it).getString("fill") }.filter { it != "hatch" }
        assertEquals(fills.size, fills.toSet().size)
        assertEquals(1, c.getJSONArray("legend").length())
    }

    @Test fun `only the top words card is selectable`() {
        val p = build()
        assertEquals(listOf("words"), p.cards.filter { it.select != null }.map { it.id })
    }

    @Test fun `apps are bars of sessions labelled with the resolved app name`() {
        val f = FakeStrings(); f.labels["com.whatsapp"] = "WhatsApp"
        val c = jcard(build(strings = f), "apps")
        assertEquals("bars", c.getString("kind"))
        assertEquals("WhatsApp", c.getJSONArray("data").getJSONObject(0).getString("label"))
        assertEquals("com.slack", c.getJSONArray("data").getJSONObject(1).getString("label"))
    }

    @Test fun `languages are a full ring with the total in the middle and textures in the kit order`() {
        val c = jcard(build(), "languages")
        assertEquals("fan", c.getString("kind")); assertEquals(360, c.getJSONObject("opts").getInt("sweep"))
        assertEquals("10k", c.getJSONObject("opts").getString("callout"))
        val keys = c.getJSONArray("legend")
        assertEquals("solid", keys.getJSONObject(0).getString("fill")); assertEquals("hatch", keys.getJSONObject(1).getString("fill"))
    }

    @Test fun `mistakes are a ring of kept against reverted fixes`() {
        val c = jcard(build(), "mistakes")
        assertEquals("fan", c.getString("kind"))
        val d = c.getJSONArray("data")
        assertEquals(66.0, d.getJSONObject(0).getDouble("value"), 0.0); assertEquals("solid", d.getJSONObject(0).getString("fill"))
        assertEquals(12.0, d.getJSONObject(1).getDouble("value"), 0.0); assertEquals("hatch", d.getJSONObject(1).getString("fill"))
        assertEquals("78", c.getJSONObject("opts").getString("callout"))
    }

    @Test fun `lookups are bars by kind with the localised kind name`() {
        val c = jcard(build(), "lookups")
        assertEquals("bars", c.getString("kind"))
        assertEquals("kind:define", c.getJSONArray("data").getJSONObject(0).getString("label"))
    }

    @Test fun `tests are a line of speed test results, oldest first`() {
        val c = jcard(build(snap(tests = listOf(test(3, 43.0), test(1, 41.0), test(2, 44.4)))), "tests")
        assertEquals("line", c.getString("kind"))
        val v = c.getJSONArray("data").getJSONObject(0).getJSONArray("values")
        assertEquals(41.0, v.getDouble(0), 0.0); assertEquals(44.4, v.getDouble(1), 0.0); assertEquals(43.0, v.getDouble(2), 0.0)
    }

    @Test fun `own words are three textured bars`() {
        val c = jcard(build(), "own")
        assertEquals("bars", c.getString("kind")); assertEquals("each", c.getJSONObject("opts").getString("fill"))
        assertEquals(3, c.getJSONArray("data").length())
        assertEquals(83.0, c.getJSONArray("data").getJSONObject(0).getDouble("value"), 0.0)
    }

    @Test fun `activity is a step line of sessions per day`() {
        val f = FakeStrings(); f.captions["activity"] = "busy"
        val c = jcard(build(strings = f), "activity")
        assertEquals("line", c.getString("kind")); assertTrue(c.getJSONObject("opts").getBoolean("step"))
        assertEquals(14, c.getJSONArray("data").getJSONObject(0).getJSONArray("values").length())
    }

    // ───────────────────────── empty and off states ─────────────────────────

    @Test fun `with no data every card is an empty state with text and no chart`() {
        val p = build(emptySnap())
        for (c in p.cards) {
            assertNull(c.id, c.kind); assertNull(c.id, c.data)
            assertEquals(c.id, "§NO_DATA", c.empty)
        }
        val j = json(p).getJSONArray("cards")
        for (i in 0 until j.length()) { assertFalse(j.getJSONObject(i).has("kind")); assertTrue(j.getJSONObject(i).getString("empty").isNotBlank()) }
    }

    @Test fun `with word counting off the top words card says so and the shell is told to offer the switch`() {
        val p = build(snap(words = emptyList(), wordLevel = false))
        assertEquals("§WORDS_OFF", card(p, "words").empty)
        assertTrue(p.needsWordLevel)
        assertFalse(build().needsWordLevel)
        assertFalse(build(snap(words = emptyList(), wordLevel = true)).needsWordLevel)
        assertEquals("§NO_DATA", card(build(snap(words = emptyList(), wordLevel = true)), "words").empty)
    }

    @Test fun `a single speed test is a sentence, not a line`() {
        val f = FakeStrings(); f.captions["tests"] = "best 41"
        val c = card(build(snap(tests = listOf(test(1, 41.0))), f), "tests")
        assertNull(c.kind); assertEquals("best 41", c.empty)
    }

    @Test fun `no reverted fixes still draws the ring, no fixes at all is empty`() {
        assertNull(card(build(snap(totals = totals(fixes = 5, reverted = 0))), "mistakes").empty)
        assertEquals("§NO_DATA", card(build(snap(totals = totals(fixes = 0))), "mistakes").empty)
    }

    @Test fun `a quiet fortnight (no caption) leaves the activity card empty`() {
        assertEquals("§NO_DATA", card(build(), "activity").empty)  // the fake gives no captions
    }

    // ───────────────────────── localisation ─────────────────────────

    @Test fun `every string on the page came from the resolver, and the labels and language too`() {
        val f = FakeStrings("¤")
        val p = build(strings = f)
        assertEquals("de-DE", p.lang)
        assertEquals("¤SHOW_TABLE", p.labels["showTable"]); assertEquals("¤SHOW_CHART", p.labels["showChart"])
        assertEquals("¤READOUT", p.labels["readout"]); assertEquals("¤SHARE", p.labels["share"])
        for (c in p.cards) assertTrue("${c.id} title", c.title.startsWith("¤"))
        val text = p.toJson()
        assertFalse("an English fallback leaked", listOf("No data yet", "Typing speed", "Top words", "Show as table").any { text.contains(it) })
    }

    // ───────────────────────── caps and numbers ─────────────────────────

    @Test fun `points and rows are capped`() {
        val long = wpm((0 until 400).map { it.toDouble() })
        val c = jcard(build(snap(wpm = long)), "typing")
        assertEquals(AnalyticsVizPayload.MAX_POINTS, c.getJSONArray("data").getJSONObject(0).getJSONArray("values").length())
        assertEquals(AnalyticsVizPayload.MAX_POINTS, c.getJSONObject("opts").getJSONArray("x").length())
        val manyApps = (0 until 50).map { AppStat("p$it", 100L - it, 1) }
        assertTrue(jcard(build(snap(apps = manyApps)), "apps").getJSONArray("data").length() <= AnalyticsVizPayload.MAX_ROWS)
        val manyLangs = (0 until 30).map { LangStat("l$it", "L$it", 100L - it, 0.03) }
        assertTrue(jcard(build(snap(langs = manyLangs)), "languages").getJSONArray("data").length() <= AnalyticsVizPayload.MAX_PARTS)
        val manyTests = (0 until 300).map { test(it, 30.0 + it) }
        assertEquals(20, jcard(build(snap(tests = manyTests)), "tests").getJSONArray("data").getJSONObject(0).getJSONArray("values").length())
        assertEquals(3, build(cols = 9).columns); assertEquals(1, build(cols = 0).columns)
    }

    @Test fun `long strings are cut with an ellipsis and control characters become spaces`() {
        val s = AnalyticsVizPayload.clean("a".repeat(500))
        assertEquals(AnalyticsVizPayload.MAX_LABEL, s.length); assertTrue(s.endsWith("…"))
        assertEquals("a b c", AnalyticsVizPayload.clean("a\u0000b\nc"))
        // a surrogate pair is never cut in half, a lone surrogate is replaced
        val emoji = "x".repeat(AnalyticsVizPayload.MAX_LABEL - 2) + "😀😀"
        val cut = AnalyticsVizPayload.clean(emoji)
        assertTrue(cut.length <= AnalyticsVizPayload.MAX_LABEL); assertFalse(Character.isHighSurrogate(cut[cut.length - 2]))
        assertEquals("�", AnalyticsVizPayload.clean("\uD83D"))
    }

    @Test fun `numbers are finite and non-negative whatever the counters say`() {
        val weird = wpm(listOf(Double.NaN, Double.POSITIVE_INFINITY, -5.0, 1e30, 40.0))
        val p = build(snap(wpm = weird, words = listOf(WordCount("a", -3), WordCount("b", Long.MAX_VALUE)), langs = listOf(LangStat("en", "E", -4, 0.5)),
            apps = listOf(AppStat("x", -1, 0))))
        val numbers = ArrayList<Double>()
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> v.keys().forEach { walk(v.get(it)) }
                is JSONArray -> for (i in 0 until v.length()) walk(if (v.isNull(i)) null else v.get(i))
                is Number -> numbers += v.toDouble()
            }
        }
        walk(json(p))
        assertTrue(numbers.isNotEmpty())
        for (n in numbers) assertTrue("bad number $n", n.isFinite() && n >= 0.0 && n <= AnalyticsVizPayload.MAX_VALUE)
        assertEquals(0.0, AnalyticsVizPayload.num(Double.NaN), 0.0); assertEquals(0.0, AnalyticsVizPayload.num(-1.0), 0.0)
    }

    // ───────────────────────── hostile strings stay data ─────────────────────────

    private val hostile = listOf(
        "</script><img src=x onerror=alert(1)>", "\"};alert(1);//", "'+alert(1)+'", "<svg/onload=alert(1)>", " alert(1) ", "\${alert(1)}",
        "a\\\"b", "&lt;b&gt;", "\u0000\u001f", "\uD83D",
    )

    @Test fun `the encoder never emits a raw angle bracket, ampersand, quote-breaker or line separator`() {
        for (h in hostile) {
            val enc = VizJson.encode(mapOf("k" to h, "list" to listOf(h)))
            for (bad in listOf("<", ">", "&", "'", " ", " ", "\u0000")) assertFalse("'$h' leaked '${bad.toCharArray().map { it.code }}'", enc.contains(bad))
            // and it decodes back to exactly what went in (a lone surrogate excepted: it becomes U+FFFD)
            val back = JSONObject(enc).getString("k")
            assertEquals(if (h == "\uD83D") "�" else h, back)
        }
    }

    @Test fun `hostile app labels and words reach the json as plain string values only`() {
        val f = FakeStrings()
        val h = hostile[0]
        f.labels["com.evil"] = h
        val p = build(snap(words = listOf(WordCount(h, 5), WordCount("</script>", 4)), apps = listOf(AppStat("com.evil", 3, 1))), f)
        val text = p.toJson()
        assertFalse(text.contains("<")); assertFalse(text.contains(">"))
        val words = jcard(p, "words").getJSONArray("data")
        assertEquals(h.take(AnalyticsVizPayload.MAX_LABEL), words.getJSONObject(0).getString("label"))
        assertEquals(h.take(AnalyticsVizPayload.MAX_LABEL), jcard(p, "apps").getJSONArray("data").getJSONObject(0).getString("label"))
    }

    @Test fun `the script that hands the payload over is one quoted literal with no way out of it`() {
        for (h in hostile) {
            val lit = VizJson.jsStringLiteral(VizJson.encode(mapOf("k" to h)))
            assertTrue(lit.startsWith("\"") && lit.endsWith("\""))
            // the literal contains no unescaped quote inside
            assertFalse(Regex("(?<!\\\\)\"").findAll(lit.substring(1, lit.length - 1)).any())
            for (bad in listOf("<", ">", "&", "'", " ", " ", "\n", "\r")) assertFalse(lit.contains(bad))
        }
    }

    @Test fun `non-finite numbers and unknown objects cannot break the encoder`() {
        assertEquals("[0,0,0]", VizJson.encode(listOf(Double.NaN, Double.POSITIVE_INFINITY, Float.NaN)))
        assertEquals("{\"a\":1.5,\"b\":null,\"c\":true}", VizJson.encode(linkedMapOf("a" to 1.5, "b" to null, "c" to true)))
        assertEquals("\"X\"", VizJson.encode(object { override fun toString() = "X" }))
    }

    // ───────────────────────── fixtures for the Chromium check (kept out of the repo's sources) ─────────────────────────

    @Test fun `writes the realistic and hostile payloads for the offline Chromium render check`() {
        val f = FakeStrings("")
        val realistic = snap(
            wpm = wpm((0 until 30).map { if (it % 9 == 4) null else 27.0 + it * 0.33 + (it % 4) }),
            words = listOf(WordCount("project", 142), WordCount("tomorrow", 118, personal = true), WordCount("meeting", 96), WordCount("thanks", 91, personal = true)),
            tests = (1..8).map { test(it, 38.0 + it * 0.9) },
        )
        val named = object : AnalyticsVizPayload.VizStrings by f {
            override fun text(k: VizText, vararg args: Any?): String = when (k) {
                VizText.TILE_TYPING -> "Typing speed"; VizText.TILE_TOP_WORDS -> "Top words"; VizText.TILE_APPS -> "Apps"; VizText.TILE_LANGUAGES -> "Languages"
                VizText.TILE_MISTAKES -> "Mistakes"; VizText.TILE_LOOKUPS -> "Lookups"; VizText.TILE_TESTS -> "Tests"; VizText.TILE_OWN_WORDS -> "Own words"
                VizText.TILE_ACTIVITY -> "Activity"; VizText.WPM -> "WPM"; VizText.NO_DATA -> "No data yet"; VizText.UNIT_WORDS -> "words"
                VizText.UNIT_FIXED -> "fixed"; VizText.FIX_KEPT -> "Fix kept"; VizText.REVERTED -> "Reverted by you"; VizText.EMOJI -> "Emoji"
                VizText.GIFS -> "GIFs"; VizText.SHORTCUTS -> "Shortcuts"; VizText.SESSIONS_UNIT -> "Sessions"; VizText.SHOW_TABLE -> "Show as table"
                VizText.SHOW_CHART -> "Show as chart"; VizText.READOUT -> "Readout; arrow keys step through the points"; VizText.SHARE -> "Share"
                VizText.OWN_WORDS_KEY -> "Own words"
                else -> k.name.lowercase().replace('_', ' ') + if (args.isEmpty()) "" else " " + args.joinToString(" ")
            }
            override fun appLabel(pkg: String) = mapOf("com.whatsapp" to "WhatsApp", "com.slack" to "Slack")[pkg] ?: pkg
            override fun kindLabel(kind: String) = mapOf("define" to "Define", "dict-app" to "Dictionary app")[kind] ?: kind
            override fun shortDate(day: Int): String = java.time.LocalDate.ofEpochDay(day.toLong()).let { "${it.dayOfMonth} ${it.month.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() }}" }
            override fun caption(card: String, snap: AnalyticsSnapshot): String? = when (card) {
                "typing" -> "Best burst 61 WPM"; "words" -> "“project” ×142"; "mistakes" -> "85% of fixes kept"; "activity" -> "13 sessions a day"; else -> null
            }
        }
        val dir = File("build/tmp/viz-fixtures").apply { mkdirs() }
        File(dir, "realistic.json").writeText(AnalyticsVizPayload.build(realistic, named, 2).toJson())
        File(dir, "realistic-3col.json").writeText(AnalyticsVizPayload.build(realistic, named, 3).toJson())
        File(dir, "realistic-1col.json").writeText(AnalyticsVizPayload.build(realistic, named, 1).toJson())
        File(dir, "empty.json").writeText(AnalyticsVizPayload.build(emptySnap(), named, 2).toJson())
        val evil = "</script><img src=x onerror=\"window.__pwned=1\">"
        val hostileSnap = snap(
            words = listOf(WordCount(evil, 90, personal = true), WordCount("\"};window.__pwned=1;//", 40)),
            apps = listOf(AppStat("com.evil", 33, 1), AppStat("com.evil2", 20, 1)),
            langs = listOf(LangStat("x", evil, 600, 0.6), LangStat("y", "<svg onload=window.__pwned=1>", 400, 0.4)),
        )
        val hostileNamed = object : AnalyticsVizPayload.VizStrings by named {
            override fun appLabel(pkg: String) = if (pkg == "com.evil") evil else "<b onmouseover=window.__pwned=1>x</b>"
            override fun text(k: VizText, vararg args: Any?): String = if (k == VizText.TILE_APPS) evil else named.text(k, *args)
            override fun caption(card: String, snap: AnalyticsSnapshot): String? = if (card == "words") evil else named.caption(card, snap)
        }
        File(dir, "hostile.json").writeText(AnalyticsVizPayload.build(hostileSnap, hostileNamed, 2).toJson())
        assertNotNull(File(dir, "hostile.json").readText().takeIf { it.isNotEmpty() })
    }
}
