package xyz.mdhv.clackpad

import android.content.Context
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

/**
 * The "you keep looking this up" rule (3 or more lookups of one term in 7 days), the spelling-habit insight, and the state
 * the actions leave behind: dismiss, snooze (a week), add to my words, save as note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsInsightsTest {

    private lateinit var ctx: Context
    private val today = 20_400

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        AnalyticsSettings.prefs(ctx).edit().clear().commit()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        NoteStore.resetShared(); java.io.File(ctx.filesDir, "notes").deleteRecursively()
    }

    private fun looked(vararg pairs: Pair<String, Map<Int, Long>>) = mapOf(*pairs)

    // ── the lookup rule ──

    @Test fun `three lookups in seven days is an insight, two is not`() {
        val r = AnalyticsInsights.recurringLookups(looked("ephemeral" to mapOf(today to 1L, today - 2 to 1L, today - 5 to 1L), "tea" to mapOf(today to 1L, today - 1 to 1L)), today)
        assertEquals(listOf("ephemeral" to 3), r)
    }

    @Test fun `the window is today and the six days before it`() {
        val inside = AnalyticsInsights.recurringLookups(looked("w" to mapOf(today to 1L, today - 3 to 1L, today - 6 to 1L)), today)
        assertEquals(listOf("w" to 3), inside)
        val seventhDayBack = AnalyticsInsights.recurringLookups(looked("w" to mapOf(today to 1L, today - 3 to 1L, today - 7 to 1L)), today)
        assertTrue("a lookup 7 days ago is outside the window", seventhDayBack.isEmpty())
        val future = AnalyticsInsights.recurringLookups(looked("w" to mapOf(today + 1 to 5L)), today)
        assertTrue(future.isEmpty())
    }

    @Test fun `counts on one day add up and the busiest term comes first`() {
        val r = AnalyticsInsights.recurringLookups(looked("a" to mapOf(today to 3L), "b" to mapOf(today to 5L), "c" to mapOf(today to 3L)), today)
        assertEquals(listOf("b" to 5, "a" to 3, "c" to 3), r)
    }

    @Test fun `the threshold and window are the ones the spec names`() {
        assertEquals(3, AnalyticsInsights.LOOKUP_MIN); assertEquals(7, AnalyticsInsights.LOOKUP_DAYS)
    }

    @Test fun `the lookup insight offers add to words, save as note, snooze and dismiss`() {
        val i = AnalyticsInsights.lookupInsight("ephemeral", 5)
        assertEquals("You've looked up “ephemeral” 5 times this week", i.headline)
        assertEquals(listOf(Insight.Action.ADD_TO_WORDS, Insight.Action.SAVE_NOTE, Insight.Action.SNOOZE, Insight.Action.DISMISS), i.actions)
        assertEquals("lookup:ephemeral", i.id)
    }

    // ── dismiss and snooze persistence ──

    @Test fun `dismissing hides a term for good and survives a restart`() {
        val i = AnalyticsInsights.lookupInsight("ephemeral", 5)
        assertEquals(listOf(i), AnalyticsInsights.visible(ctx, listOf(i), today))
        AnalyticsInsights.dismiss(ctx, i.id)
        assertTrue(AnalyticsInsights.visible(ctx, listOf(i), today).isEmpty())
        // a fresh read of the preferences file (what a restarted app sees)
        assertTrue(ctx.getSharedPreferences(AnalyticsSettings.PREFS, Context.MODE_PRIVATE).getBoolean("insight.dismiss.lookup:ephemeral", false))
        assertTrue(AnalyticsInsights.visible(ctx, listOf(i), today + 365).isEmpty())
    }

    @Test fun `snoozing hides a term for a week and then it comes back`() {
        val i = AnalyticsInsights.lookupInsight("ephemeral", 5)
        AnalyticsInsights.snooze(ctx, i.id, today)
        assertEquals(today + 7, AnalyticsInsights.snoozedUntil(ctx, i.id))
        for (d in today..today + 6) assertTrue("hidden on day +${d - today}", AnalyticsInsights.visible(ctx, listOf(i), d).isEmpty())
        assertEquals("back on day +7", listOf(i), AnalyticsInsights.visible(ctx, listOf(i), today + 7))
    }

    @Test fun `dismissing one term does not hide another`() {
        val a = AnalyticsInsights.lookupInsight("a", 3); val b = AnalyticsInsights.lookupInsight("b", 3)
        AnalyticsInsights.dismiss(ctx, a.id)
        assertEquals(listOf(b), AnalyticsInsights.visible(ctx, listOf(a, b), today))
    }

    @Test fun `deleting the analytics data forgets dismissals and snoozes too`() {
        val i = AnalyticsInsights.lookupInsight("ephemeral", 5)
        AnalyticsInsights.dismiss(ctx, i.id); AnalyticsInsights.snooze(ctx, "lookup:other", today)
        AnalyticsSettings.setOn(ctx, true)
        AnalyticsSettings.deleteAll(ctx)
        assertEquals(listOf(i), AnalyticsInsights.visible(ctx, listOf(i), today))
        assertEquals(0, AnalyticsInsights.snoozedUntil(ctx, "lookup:other"))
        assertTrue("the switches themselves are not part of the data", AnalyticsSettings.isOn(ctx))
    }

    // ── the actions ──

    @Test fun `add to my words appends to the personal dictionary the keyboard already reads`() {
        val prefs = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        assertTrue(AnalyticsInsights.addToMyWords(ctx, "Ephemeral"))
        assertEquals("ephemeral", prefs.getString("user_words", ""))
        assertTrue(AnalyticsInsights.addToMyWords(ctx, "liminal"))
        assertEquals("ephemeral,liminal", prefs.getString("user_words", ""))
        assertEquals(listOf("ephemeral", "liminal"), NativeSuggest.userWords(prefs))
        assertTrue("adding twice is a no-op", AnalyticsInsights.addToMyWords(ctx, "ephemeral"))
        assertEquals("ephemeral,liminal", prefs.getString("user_words", ""))
    }

    @Test fun `add to my words refuses what is not a word`() {
        assertFalse(AnalyticsInsights.addToMyWords(ctx, "a")); assertFalse(AnalyticsInsights.addToMyWords(ctx, "123")); assertFalse(AnalyticsInsights.addToMyWords(ctx, "http://x"))
        assertEquals("", ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).getString("user_words", ""))
    }

    @Test fun `save as note writes a note about the term with its gloss`() {
        val n = AnalyticsInsights.saveAsNote(ctx, "ephemeral", 5, "lasting a very short time")
        assertNotNull(n)
        val saved = NoteStore.forContext(ctx).list().single()
        assertEquals("ephemeral", saved.displayTitle)
        assertTrue(saved.body, saved.body.contains("lasting a very short time") && saved.body.contains("5 times"))
        assertNotNull(AnalyticsInsights.saveAsNote(ctx, "no-gloss", 3, null))
        assertEquals(2, NoteStore.forContext(ctx).list().size)
    }

    // ── the spelling habit ──

    @Test fun `a mistake fixed three times is an insight with the share of fixes that stuck`() {
        val i = AnalyticsInsights.mistakeInsights(listOf(MistakeStat("definately", "definitely", 8, 2), MistakeStat("teh", "the", 2, 0))).single()
        assertEquals("You mistype “definately” often", i.headline)
        assertEquals("Autocorrect changed it to “definitely” 8 times, and you kept the fix 75% of the time.", i.detail)
        assertEquals(listOf(Insight.Action.DISMISS), i.actions)
        assertNull(AnalyticsInsights.mistakeInsights(listOf(MistakeStat("teh", "the", 2, 0))).firstOrNull())
    }

    @Test fun `at most two spelling insights, the most frequent first`() {
        val r = AnalyticsInsights.mistakeInsights(listOf(MistakeStat("a", "A", 3, 0), MistakeStat("b", "B", 9, 0), MistakeStat("c", "C", 5, 0)))
        assertEquals(listOf("b", "c"), r.map { it.term })
    }

    @Test fun `kept percent is clamped and null without fixes`() {
        assertEquals(0, MistakeStat("a", "b", 3, 9).keptPercent)
        assertEquals(100, MistakeStat("a", "b", 3, 0).keptPercent)
        assertNull(MistakeStat("a", "b", 0, 0).keptPercent)
    }
}
