package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The exporters: JSON round-trip with schema version and meta, CSV escaping, unicode, empty data, the formula guard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsExportTest {

    private lateinit var ctx: Context
    private lateinit var store: AnalyticsStore
    private val now = 1_790_000_000_000L
    private val today = AnalyticsStore.dayOf(now)
    private val name = "analytics-export-test.db"

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase(name)
        AnalyticsSettings.prefs(ctx).edit().clear().commit()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        store = AnalyticsStore(ctx, name) { now }
    }

    @After fun tearDown() { store.close(); ctx.deleteDatabase(name) }

    private fun snap(words: Boolean = true) = AnalyticsReport.build(ctx, store, today, 30, false, loadAsset = { null })
    private fun populate(words: Boolean = true) {
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, words).commit()
        AnalyticsTestData.populate(store, today, words, now)
    }
    private fun meta(words: Boolean) = ExportMeta("1.3.0", now, words, store.rows().any { it.key in AnalyticsKeys.WORD_LEVEL })
    private fun json(words: Boolean = true) = JSONObject(AnalyticsExport.toJson(snap(), store.rows(), store.tests(), meta(words)))

    // ── JSON ──

    @Test fun `the json dump parses and carries a schema version and a readme in meta`() {
        populate()
        val m = json().getJSONObject("meta")
        assertEquals(AnalyticsStore.SCHEMA_VERSION, m.getInt("schemaVersion"))
        assertEquals("Clackpad", m.getString("app")); assertEquals("1.3.0", m.getString("appVersion"))
        assertTrue(m.getString("readme").contains("not a log of what was typed") && m.getString("readme").contains("nothing was uploaded"))
        assertEquals("word-level", m.getString("level")); assertTrue(m.getBoolean("containsWords"))
        assertEquals(java.time.Instant.ofEpochMilli(now).toString(), m.getString("generatedAt"))
        assertEquals(AnalyticsExport.dateOf(today - 29), m.getString("summaryFrom")); assertEquals(AnalyticsExport.dateOf(today), m.getString("summaryTo"))
        assertEquals(store.rowCount(), m.getJSONObject("counts").getInt("rows"))
    }

    @Test fun `counts-only data says counts-only and contains no words`() {
        populate(words = false)
        val j = json(words = false)
        assertEquals("counts-only", j.getJSONObject("meta").getString("level")); assertFalse(j.getJSONObject("meta").getBoolean("containsWords"))
        val text = j.toString()
        for (w in listOf("kubernetes", "definately", "ephemeral", "project")) assertFalse("'$w' must not appear in a counts-only export", text.contains(w))
        assertEquals(0, j.getJSONObject("summary").getJSONArray("topWords").length())
    }

    @Test fun `raw rows round-trip exactly to the store`() {
        populate()
        val raw = json().getJSONObject("raw").getJSONArray("rows")
        val rows = store.rows()
        assertEquals(rows.size, raw.length())
        for (i in rows.indices) {
            val r = raw.getJSONArray(i)
            assertEquals(AnalyticsExport.dateOf(rows[i].day), r.getString(0)); assertEquals(rows[i].key, r.getString(1))
            assertEquals(rows[i].sub, r.getString(2)); assertEquals(rows[i].n, r.getLong(3))
        }
    }

    @Test fun `the rolled bucket is labelled older and tests round-trip`() {
        populate()
        val arr = AnalyticsExport.toJson(snap(), listOf(AnalyticsRow(AnalyticsStore.ROLLED_DAY, "w", "old", 7)), emptyList(), meta(true))
        assertEquals("older", JSONObject(arr).getJSONObject("raw").getJSONArray("rows").getJSONArray(0).getString(0))
        val tests = json().getJSONObject("raw").getJSONArray("tests")
        assertEquals(13, tests.length())
        assertTrue(tests.getJSONObject(0).has("accuracyPercent") && tests.getJSONObject(0).has("grossWpm"))
    }

    @Test fun `the summary matches what the screen shows`() {
        populate()
        val s = snap(); val sum = json().getJSONObject("summary")
        val ts = sum.getJSONObject("typingSpeed")
        assertEquals(Math.round(s.wpm.average!! * 10) / 10.0, ts.getDouble("averageWpm"), 1e-9)
        assertEquals(s.wpm.trend.name.lowercase(), ts.getString("trend"))
        assertEquals(30, ts.getJSONArray("daily").length())
        assertTrue("quiet days are null, not zero", (0 until 30).any { ts.getJSONArray("daily").getJSONObject(it).isNull("wpm") })
        assertEquals(s.topWords.first().word, sum.getJSONArray("topWords").getJSONObject(0).getString("word"))
        assertEquals("teh", sum.getJSONArray("mistakes").getJSONObject(0).getString("typo"))
        assertEquals(93, sum.getJSONArray("mistakes").getJSONObject(0).getInt("fixKeptPercent"))
        assertEquals("com.whatsapp", sum.getJSONArray("apps").getJSONObject(0).getString("package"))
        assertEquals("en", sum.getJSONArray("languages").getJSONObject(0).getString("code"))
        assertEquals(s.totals.words, sum.getJSONObject("totals").getLong("words"))
    }

    @Test fun `an empty store exports valid json with empty lists`() {
        val j = json(words = false)
        assertEquals(0, j.getJSONObject("raw").getJSONArray("rows").length()); assertEquals(0, j.getJSONObject("raw").getJSONArray("tests").length())
        assertTrue(j.getJSONObject("summary").getJSONObject("typingSpeed").isNull("averageWpm"))
        assertTrue(j.getJSONObject("meta").isNull("dataFirstDay"))
        assertEquals("counts-only", j.getJSONObject("meta").getString("level"))
    }

    @Test fun `unicode words and emoji survive the json round trip`() {
        store.write(AnalyticsBatch().apply {
            add(today, AnalyticsKeys.WORD, "café", 4); add(today, AnalyticsKeys.WORD, "привет", 3); add(today, AnalyticsKeys.EMOJI, "😂", 2)
            add(today, AnalyticsKeys.WORDS, "", 9)
        })
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).commit()
        val out = AnalyticsExport.toJson(snap(), store.rows(), store.tests(), meta(true))
        val rows = JSONObject(out).getJSONObject("raw").getJSONArray("rows")
        val subs = (0 until rows.length()).map { rows.getJSONArray(it).getString(2) }
        assertTrue(subs.containsAll(listOf("café", "привет", "😂")))
    }

    // ── CSV ──

    @Test fun `csv cells with commas, quotes and newlines are quoted and parse back`() {
        assertEquals("plain", AnalyticsExport.csvText("plain"))
        assertEquals("\"a,b\"", AnalyticsExport.csvText("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", AnalyticsExport.csvText("say \"hi\""))
        assertEquals("\"two\nlines\"", AnalyticsExport.csvText("two\nlines"))
        val tricky = listOf("a,b", "say \"hi\"", "two\nlines", "café", "😂", "", "back\\slash", "semi;colon")
        val line = tricky.joinToString(",") { AnalyticsExport.csvText(it) } + "\r\n"
        assertEquals(tricky, AnalyticsExport.parseCsv(line).single())
    }

    @Test fun `a cell a spreadsheet could read as a formula gets a leading apostrophe`() {
        for (f in listOf("=SUM(A1)", "+1", "-1", "@cmd", "\tTAB")) assertTrue(f, AnalyticsExport.csvText(f).startsWith("'"))
        assertEquals("fine=ok", AnalyticsExport.csvText("fine=ok"))
    }

    @Test fun `every csv table has a header and one row per item, in rfc 4180 shape`() {
        populate()
        val s = snap()
        val words = AnalyticsExport.parseCsv(AnalyticsExport.topWordsCsv(s))
        assertEquals(listOf("rank", "word", "count", "personal_word"), words.first())
        assertEquals(s.topWords.size + 1, words.size)
        assertEquals(listOf("1", s.topWords.first().word, s.topWords.first().count.toString(), "false"), words[1])
        val mistakes = AnalyticsExport.parseCsv(AnalyticsExport.mistakesCsv(s))
        assertEquals(listOf("teh", "the", "31", "2", "93"), mistakes[1])
        val apps = AnalyticsExport.parseCsv(AnalyticsExport.appsCsv(s))
        assertEquals(listOf("com.whatsapp", "120", "5400"), apps[1])
        val wpm = AnalyticsExport.parseCsv(AnalyticsExport.dailyWpmCsv(s))
        assertEquals(31, wpm.size); assertEquals(listOf("date", "wpm"), wpm.first())
        assertTrue("quiet days have an empty wpm cell", wpm.drop(1).any { it[1].isEmpty() })
        val langs = AnalyticsExport.parseCsv(AnalyticsExport.languagesCsv(s))
        assertEquals("en", langs[1][0]); assertEquals("English", langs[1][1])
        assertTrue(AnalyticsExport.dailyWpmCsv(s).contains("\r\n") && !AnalyticsExport.dailyWpmCsv(s).replace("\r\n", "").contains("\n"))
        val tests = AnalyticsExport.parseCsv(AnalyticsExport.testsCsv(s))
        assertEquals(1 + 13, tests.size); assertEquals(listOf("at", "kind", "wpm", "gross_wpm", "accuracy_percent", "seconds"), tests.first())
    }

    @Test fun `the all-in-one csv holds every table under its own heading`() {
        populate()
        val all = AnalyticsExport.allCsv(snap())
        for (h in listOf("# daily_wpm", "# top_words", "# mistakes", "# apps", "# languages", "# typing_tests_and_game")) assertTrue(h, all.contains(h))
        assertTrue(all.indexOf("# top_words") > all.indexOf("# daily_wpm"))
    }

    @Test fun `a unicode word survives csv and the file carries a byte order mark`() {
        store.write(AnalyticsBatch().apply { add(today, AnalyticsKeys.WORD, "café", 4); add(today, AnalyticsKeys.WORD, "привет", 3); add(today, AnalyticsKeys.WORD, "naïve,\"x\"", 2) })
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).commit()
        val csv = AnalyticsExport.topWordsCsv(snap())
        val bytes = AnalyticsExport.csvBytes(csv)
        assertEquals(listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.take(3))
        val parsed = AnalyticsExport.parseCsv(String(bytes, Charsets.UTF_8))
        assertEquals(setOf("café", "привет", "naïve,\"x\""), parsed.drop(1).map { it[1] }.toSet())
    }

    @Test fun `empty data exports header-only csvs and still parses`() {
        val s = snap()
        for (csv in listOf(AnalyticsExport.topWordsCsv(s), AnalyticsExport.mistakesCsv(s), AnalyticsExport.appsCsv(s), AnalyticsExport.languagesCsv(s), AnalyticsExport.testsCsv(s))) {
            val rows = AnalyticsExport.parseCsv(csv)
            assertEquals(1, rows.size)
        }
        assertEquals(31, AnalyticsExport.parseCsv(AnalyticsExport.dailyWpmCsv(s)).size)         // dates with empty cells
        assertNotNull(AnalyticsExport.allCsv(s))
    }

    @Test fun `file names carry the date and the kind`() {
        assertEquals("clackpad-analytics-${AnalyticsExport.dateOf(today)}.json", AnalyticsExport.fileName("json", today))
        assertTrue(AnalyticsExport.fileName("csv", today).endsWith(".csv"))
    }

    @Test fun `the parser reads what the exporter writes for a json array of words too`() {
        populate()
        val arr: JSONArray = json().getJSONObject("summary").getJSONArray("topWords")
        assertTrue(arr.length() > 0)
    }
}
