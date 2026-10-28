package xyz.mdhv.clackpad

import java.util.Random

/**
 * A believable month of counted typing, written straight into an [AnalyticsStore] (no keyboard involved), shared by the report,
 * export, activity, graph and render tests so they all describe the same person.
 */
object AnalyticsTestData {

    val WORDS = listOf(
        "the" to 920, "i" to 610, "to" to 560, "you" to 480, "and" to 450, "a" to 430, "it" to 330, "is" to 310, "that" to 250, "of" to 240,
        "project" to 142, "tomorrow" to 118, "meeting" to 96, "thanks" to 91, "kubernetes" to 77, "lol" to 74, "yaar" to 61, "coffee" to 58,
        "deploy" to 52, "weekend" to 49, "schedule" to 44, "definitely" to 41, "receipt" to 37, "accommodate" to 33, "beautiful" to 30,
        "separate" to 28, "tea" to 26, "invoice" to 24, "brb" to 22, "ephemeral" to 11, "liminal" to 9, "gonna" to 21, "wanna" to 17,
        "restaurant" to 15, "calendar" to 14, "weird" to 13, "friend" to 12, "bangalore" to 10, "chai" to 8, "sprint" to 18,
    )
    val MISTAKES = listOf(
        Triple("teh", "the", 31 to 2), Triple("definately", "definitely", 12 to 1), Triple("recieve", "receive", 9 to 0),
        Triple("seperate", "separate", 8 to 3), Triple("wierd", "weird", 6 to 0), Triple("accomodate", "accommodate", 5 to 1),
        Triple("adress", "address", 4 to 0), Triple("gonna", "going to", 3 to 3), Triple("occured", "occurred", 3 to 0), Triple("thx", "thanks", 2 to 2),
    )
    val APPS = listOf(
        "com.whatsapp" to (120 to 5400), "com.google.android.gm" to (64 to 2900), "org.telegram.messenger" to (51 to 1900),
        "com.android.chrome" to (33 to 700), "com.slack" to (29 to 1500), "com.spotify.music" to (6 to 60),
    )
    val LANGS = listOf("en" to 8200, "?" to 640, "hi" to 410, "de" to 120, "script:Deva" to 90)

    /** Fills [store] for the 40 days ending [today]. [words]: write the word-level rows too. */
    fun populate(store: AnalyticsStore, today: Int, words: Boolean = true, now: Long = 1_790_000_000_000L) {
        val rnd = Random(7)
        for (back in 39 downTo 0) {
            val day = today - back
            if (back % 9 == 4) continue                                    // a few quiet days
            val b = AnalyticsBatch()
            val wpm = 27.0 + (39 - back) * 0.33 + rnd.nextDouble() * 4      // a slow climb with noise
            val activeMs = (240_000 + rnd.nextInt(300_000)).toLong()
            val chars = (wpm * 5 * activeMs / 60_000.0).toLong()
            b.add(day, AnalyticsKeys.TYPED_CHARS, "", chars); b.add(day, AnalyticsKeys.ACTIVE_MS, "", activeMs)
            b.max(day, AnalyticsKeys.BEST_BURST, "", (wpm * 1.5 * 10).toLong())
            b.add(day, AnalyticsKeys.WORDS, "", chars / 5); b.add(day, AnalyticsKeys.KEYS, "", chars + 40); b.add(day, AnalyticsKeys.BACKSPACES, "", 25)
            b.add(day, AnalyticsKeys.SESSIONS, "", 6L + rnd.nextInt(10)); b.add(day, AnalyticsKeys.SUGG_TAPS, "", 12); b.add(day, AnalyticsKeys.SUGG_SAVED, "", 70)
            store.write(b)
        }
        val b = AnalyticsBatch()
        for ((pkg, sw) in APPS) { b.add(today - 1, AnalyticsKeys.APP_SESSIONS, pkg, sw.first.toLong()); b.add(today - 1, AnalyticsKeys.APP_WORDS, pkg, sw.second.toLong()) }
        for ((l, n) in LANGS) b.add(today - 1, AnalyticsKeys.LANG, l, n.toLong())
        b.add(today, AnalyticsKeys.EMOJI_N, "", 83); b.add(today, AnalyticsKeys.GIF_N, "", 9); b.add(today, AnalyticsKeys.STICKER_N, "", 4)
        b.add(today, AnalyticsKeys.SNIPPET_N, "", 17); b.add(today, AnalyticsKeys.MACRO_N, "", 3)
        b.add(today, AnalyticsKeys.FIX_AUTO_N, "", MISTAKES.sumOf { it.third.first }.toLong()); b.add(today, AnalyticsKeys.FIX_REV_N, "", MISTAKES.sumOf { it.third.second }.toLong())
        b.add(today, AnalyticsKeys.LOOKUP_KIND, "define", 14); b.add(today, AnalyticsKeys.LOOKUP_KIND, "dict-app", 9); b.add(today, AnalyticsKeys.LOOKUP_KIND, "dict-tab", 6)
        if (words) {
            for ((w, n) in WORDS) b.add(today - 2, AnalyticsKeys.WORD, w, n.toLong())
            for ((typo, fix, an) in MISTAKES) {
                b.add(today - 3, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair(typo, fix), an.first.toLong())
                if (an.second > 0) b.add(today - 3, AnalyticsKeys.FIX_REV, AnalyticsKeys.pair(typo, fix), an.second.toLong())
            }
            b.add(today, AnalyticsKeys.LOOKUP, "ephemeral", 2); b.add(today - 2, AnalyticsKeys.LOOKUP, "ephemeral", 2); b.add(today - 4, AnalyticsKeys.LOOKUP, "ephemeral", 1)
            b.add(today - 1, AnalyticsKeys.LOOKUP, "liminal", 2); b.add(today - 20, AnalyticsKeys.LOOKUP, "serendipity", 5)
            b.add(today - 5, AnalyticsKeys.LOOKUP, "tea", 1)
            b.add(today, AnalyticsKeys.EMOJI, "😂", 31); b.add(today, AnalyticsKeys.EMOJI, "🙏", 17); b.add(today, AnalyticsKeys.EMOJI, "❤️", 12)
            b.add(today, AnalyticsKeys.SNIPPET, "/addr", 9); b.add(today, AnalyticsKeys.SNIPPET, "omw", 8)
        }
        for (i in 0 until 9) b.test(AnalyticsTestRow(now - (9 - i) * 86_400_000L * 2, "speedtest", 31.0 + i * 2.5 + (i % 3), 35.0 + i * 2.5, 92.0 + i % 5, 14.0 + i % 4, 43))
        for (i in 0 until 4) b.test(AnalyticsTestRow(now - (4 - i) * 86_400_000L * 5, "game", 33.0 + i * 3, 33.0 + i * 3, 88.0 + i, 55.0 + i * 8, 420L + i * 130))
        store.write(b)
    }
}
