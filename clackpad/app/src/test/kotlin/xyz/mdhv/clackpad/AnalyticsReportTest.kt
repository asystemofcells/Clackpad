package xyz.mdhv.clackpad

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What each Analytics metric is computed from: [AnalyticsReport] over a populated store, and the headline sentences. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsReportTest {

    private lateinit var ctx: Context
    private lateinit var store: AnalyticsStore
    private val now = 1_790_000_000_000L
    private val today = AnalyticsStore.dayOf(now)
    private val name = "analytics-report-test.db"

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase(name)
        AnalyticsSettings.prefs(ctx).edit().clear().commit()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        store = AnalyticsStore(ctx, name) { now }
    }

    @After fun tearDown() { store.close(); ctx.deleteDatabase(name) }

    private fun snap(range: Int = 30, hideCommon: Boolean = true, assets: (String) -> String? = { null }) =
        AnalyticsReport.build(ctx, store, today, range, hideCommon, assets)

    private fun withData(words: Boolean = true) {
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, words).commit()
        AnalyticsTestData.populate(store, today, words, now)
    }

    @Test fun `an empty store gives an empty, honest snapshot`() {
        val s = snap()
        assertFalse(s.hasData); assertFalse(s.collecting)
        assertNull(s.wpm.average); assertEquals(WpmMath.Trend.UNKNOWN, s.wpm.trend)
        assertTrue(s.topWords.isEmpty() && s.mistakes.isEmpty() && s.apps.isEmpty() && s.languages.isEmpty() && s.insights.isEmpty())
        assertEquals(0, s.totals.streakDays)
        assertEquals(30, s.wpm.series.size)
        assertTrue(s.wpm.series.all { it.value == null })
        assertTrue(AnalyticsText.typingHeadline(s.wpm).startsWith("Not enough typing measured yet"))
    }

    @Test fun `daily wpm is chars over five per active minute, and days without enough typing are null`() {
        withData()
        val s = snap()
        assertEquals(30, s.wpm.series.size)
        val v = s.wpm.series.mapNotNull { it.value }
        assertTrue("some quiet days are null", v.size < 30)
        assertTrue(v.all { it in 20.0..60.0 })
        val day = s.wpm.series.last { it.value != null }
        val chars = store.sum(AnalyticsKeys.TYPED_CHARS, day.day, day.day); val ms = store.sum(AnalyticsKeys.ACTIVE_MS, day.day, day.day)
        assertEquals((chars / 5.0) / (ms / 60_000.0), day.value!!, 1e-9)
        assertEquals("the average is total chars over total active time, not a mean of days",
            WpmMath.wpm(store.sum(AnalyticsKeys.TYPED_CHARS, today - 29, today), store.sum(AnalyticsKeys.ACTIVE_MS, today - 29, today))!!, s.wpm.average!!, 1e-9)
    }

    @Test fun `a climbing series reads as up with a week over week figure`() {
        withData()
        val s = snap()
        assertEquals(WpmMath.Trend.UP, s.wpm.trend)
        assertTrue(s.wpm.lastWeek!! > s.wpm.prevWeek!!)
        assertTrue(AnalyticsText.typingHeadline(s.wpm).contains("up "))
        assertEquals("↑", AnalyticsText.trendArrow(s.wpm.trend))
    }

    @Test fun `best burst is the best of the range in wpm`() {
        withData()
        val s = snap()
        val best = store.sum(AnalyticsKeys.BEST_BURST, today - 29, today) / 10.0
        assertEquals(best, s.wpm.bestBurst!!, 1e-9)
        assertTrue(snap(7).wpm.bestBurst!! <= best)
    }

    @Test fun `top words honour the range and the hide-common switch`() {
        withData()
        val common = snap(hideCommon = false).topWords
        assertEquals("the", common.first().word)
        assertEquals(25, common.size)
        val own = snap(hideCommon = true).topWords
        assertEquals("project", own.first().word)
        assertTrue(own.none { CommonWords.isCommon(it.word) })
        assertEquals(25, own.size)
        assertTrue("the words were written 2 days ago: a 1-day... range of 2 still has them, 7 has them", snap(7).topWords.isNotEmpty())
    }

    @Test fun `personal words are flagged from the learner and the personal dictionary`() {
        withData()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit()
            .putString("learned_words", """{"en":{"yaar":6,"kubernetes":2}}""").putString("user_words", "coffee,deploy").commit()
        val s = snap()
        val flagged = s.topWords.filter { it.personal }.map { it.word }.toSet()
        assertTrue("yaar (learned >= 3) and coffee/deploy (dictionary) are personal: $flagged", flagged.containsAll(setOf("yaar", "coffee", "deploy")))
        assertFalse("kubernetes was learned only twice", "kubernetes" in flagged)
        assertEquals(1, s.vernacular.personalCount)
        assertEquals(listOf("coffee", "deploy"), s.vernacular.dictionaryWords)
    }

    @Test fun `mistakes pair typos with fixes and count what stuck`() {
        withData()
        val m = snap().mistakes
        assertEquals("teh", m.first().typo)
        val teh = m.first()
        assertEquals(31L, teh.applied); assertEquals(2L, teh.reverted); assertEquals("the", teh.fix)
        assertEquals(93, teh.keptPercent)                                  // (31-2)/31
        val gonna = m.single { it.typo == "gonna" }
        assertEquals(0, gonna.keptPercent)                                  // reverted every time: the user insists
        assertTrue(AnalyticsText.mistakesHeadline(m, snap().totals, true).contains("Autocorrect fixed 83 spelling mistakes"))
    }

    @Test fun `apps rank by sessions, never include clackpad, and carry their words`() {
        withData()
        store.write(AnalyticsBatch().apply { add(today, AnalyticsKeys.APP_SESSIONS, ctx.packageName, 500) })
        val apps = snap().apps
        assertEquals("com.whatsapp", apps.first().pkg)
        assertEquals(120L, apps.first().sessions); assertEquals(5400L, apps.first().words)
        assertTrue(apps.none { it.pkg == ctx.packageName })
        assertEquals(6, apps.size)
        assertTrue(AnalyticsText.appsHeadline(apps) { it.substringAfterLast('.') }.startsWith("Most of your typing happens in whatsapp: 40%"))
    }

    @Test fun `language shares are words per bucket over all words, biggest first`() {
        withData()
        val l = snap().languages
        assertEquals("en", l.first().code)
        val total = AnalyticsTestData.LANGS.sumOf { it.second }
        assertEquals(8200.0 / total, l.first().share, 1e-9)
        assertEquals(1.0, l.sumOf { it.share }, 1e-9)
        assertEquals("English", l.first().label)
        assertTrue(AnalyticsText.languagesHeadline(l).startsWith("${Math.round(8200.0 / total * 100)}% of your words were English"))
    }

    @Test fun `lookups by kind and by term, and the recurring one becomes an insight`() {
        withData()
        val s = snap()
        assertEquals("ephemeral", s.lookups.first().term); assertEquals(5L, s.lookups.first().count)
        assertEquals(setOf("define", "dict-app", "dict-tab"), s.lookupKinds.map { it.term }.toSet())
        val i = s.insights.single { it.kind == Insight.Kind.LOOKUP_RECURRING }
        assertEquals("ephemeral", i.term); assertEquals(5, i.count)
        assertTrue("serendipity was looked up 5 times but 20 days ago: not 'this week'", s.insights.none { it.term == "serendipity" })
        assertTrue("liminal only twice", s.insights.none { it.term == "liminal" })
        // dismissed: gone
        AnalyticsInsights.dismiss(ctx, i.id)
        assertTrue(snap().insights.none { it.kind == Insight.Kind.LOOKUP_RECURRING })
    }

    @Test fun `a recurring typo becomes a spelling insight`() {
        withData()
        val i = snap().insights.filter { it.kind == Insight.Kind.MISTAKE_RECURRING }
        assertEquals(listOf("teh", "definately"), i.map { it.term })
    }

    @Test fun `streak counts consecutive days with words, alive if today has none yet`() {
        assertEquals(3, AnalyticsReport.streak(listOf(10, 9, 8, 5), 10))
        assertEquals(3, AnalyticsReport.streak(listOf(9, 8, 7), 10))
        assertEquals(0, AnalyticsReport.streak(listOf(8, 7), 10))
        assertEquals(0, AnalyticsReport.streak(emptyList(), 10))
    }

    @Test fun `totals, savings and sessions per day come from their own counters`() {
        withData()
        val t = snap().totals
        assertTrue(t.words > 0 && t.keys > 0)
        assertEquals(83L, t.emoji); assertEquals(9L, t.gifs); assertEquals(4L, t.stickers); assertEquals(17L, t.shortcuts); assertEquals(3L, t.macros)
        assertTrue(t.keystrokesSaved > 0 && t.suggestionTaps > 0)
        assertTrue(AnalyticsText.savedHeadline(t).startsWith("Suggestions saved you about ${t.keystrokesSaved} keystrokes"))
        assertEquals(14, snap().sessionsPerDay.size)
        assertEquals(t.streakDays, AnalyticsReport.streak(store.daily(AnalyticsKeys.WORDS, today - 400, today).keys, today))
    }

    @Test fun `vernacular summary finds slang, loan words, shortcuts, emoji and what the user insists on`() {
        withData()
        val assets = mapOf("chat_words_en.txt" to "# slang\nlol\nbrb\nyaar\nwanna\n", "loan_words_en.txt" to "bangalore\nchai\nlol\n")
        val v = snap(assets = { assets[it] }).vernacular
        assertTrue(v.slang.containsAll(listOf("lol", "brb", "yaar", "wanna")))
        assertTrue(v.loanWords.containsAll(listOf("bangalore", "chai")))
        assertTrue("a word in both lists is slang, not a loan word", "lol" !in v.loanWords)
        assertEquals("/addr", v.shortcuts.first().term)
        assertEquals("😂", v.emoji.first().term)
        assertTrue(v.insisted.any { it.typo == "gonna" } && v.insisted.all { it.reverted > 0 })
    }

    @Test fun `counts-only data leaves every word-level card empty and the headline says how to get it`() {
        withData(words = false)
        val s = snap()
        assertTrue(s.topWords.isEmpty() && s.mistakes.isEmpty() && s.lookups.isEmpty() && s.insights.isEmpty())
        assertFalse(s.wordLevel)
        assertTrue(s.apps.isNotEmpty() && s.languages.isNotEmpty() && s.wpm.average != null)
        assertTrue(AnalyticsText.wordsHeadline(s.topWords, false).startsWith("Turn on"))
        assertTrue(AnalyticsText.mistakesHeadline(s.mistakes, s.totals, false).endsWith("Turn on word-level to see which words."))
    }

    @Test fun `test and game results come back newest first`() {
        withData()
        val s = snap()
        assertEquals(9, s.speedTests.size); assertEquals(4, s.gameRuns.size)
        assertTrue(s.speedTests.zipWithNext().all { (a, b) -> a.ts >= b.ts })
        assertTrue(AnalyticsText.testsHeadline(s.speedTests, s.gameRuns).startsWith("Your best speed test: "))
        assertEquals("Your best game run: 42 WPM.", AnalyticsText.testsHeadline(emptyList(), s.gameRuns))
    }

    @Test fun `all headlines say something sensible with nothing to show`() {
        val s = snap()
        assertNotNull(AnalyticsText.testsHeadline(s.speedTests, s.gameRuns)); assertTrue(AnalyticsText.testsHeadline(emptyList(), emptyList()).startsWith("No speed test"))
        assertTrue(AnalyticsText.lookupsHeadline(emptyList(), emptyList()).startsWith("No lookups"))
        assertTrue(AnalyticsText.appsHeadline(emptyList()) { it }.startsWith("No app activity"))
        assertEquals("No words counted yet.", AnalyticsText.languagesHeadline(emptyList()))
        assertTrue(AnalyticsText.vernacularHeadline(s.vernacular, s.totals).startsWith("Your own words"))
        assertEquals("No typing counted yet.", AnalyticsText.habitsHeadline(s.totals))
        assertTrue(AnalyticsText.savedHeadline(s.totals).contains("not saved you any"))
    }
}
