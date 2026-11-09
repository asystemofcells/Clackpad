package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/** What an export says about itself in `meta`. */
data class ExportMeta(
    val appVersion: String,
    val generatedAtMs: Long,
    /** Was word-level collection on when this was made? Decides the `level` line. */
    val wordLevel: Boolean,
    /** Does the data contain words at all (word-level rows exist, even if collection is off now)? */
    val containsWords: Boolean,
)

/**
 * Local export of Analytics & Trends: a full structured JSON dump and plain CSVs. Generated on the device from the
 * store, handed to the Storage Access Framework (`ACTION_CREATE_DOCUMENT`) or the share sheet (`ACTION_SEND`) by the
 * screen. Nothing here touches the network.
 *
 * JSON: `{ meta, summary, raw }`. `meta` carries a README line, [AnalyticsStore.SCHEMA_VERSION] (`schemaVersion`),
 * the app version, the date range, and `level`: `counts-only` or `word-level`. `summary` is what the screen shows for the
 * selected range (so a reader sees the same numbers); `raw.rows` is every counter row `[date|"older", key, sub, n]`, the
 * lossless data (the `key` names are documented in docs/ANALYTICS.md) plus the typing-test results. The README says what
 * it is: counts per day, not a log of anything typed.
 *
 * CSV: RFC 4180 (comma, double-quote escaping, CRLF), UTF-8 (the file helper adds a BOM so spreadsheets read non-ASCII
 * words correctly). Text cells that a spreadsheet could read as a formula (`=`, `+`, `-`, `@`, tab, CR first) get a
 * leading apostrophe; numeric cells are written bare.
 */
object AnalyticsExport {

    const val README = "Clackpad Analytics & Trends export. Everything here was counted on this device and exported by you; " +
        "nothing was uploaded. The data is aggregated counts per day (word -> how many times that day), not a log of what " +
        "was typed: there is no keystroke history, no message text, and nothing at all from password, incognito, " +
        "no-suggestions or never-learn fields. 'level' says whether the actual words were collected (word-level) or only " +
        "numbers (counts-only). raw.rows are [day, key, sub, count]; day 'older' is everything rolled up after 90 days."

    fun dateOf(day: Int): String = LocalDate.ofEpochDay(day.toLong()).toString()

    // ───────────────────────────── JSON ─────────────────────────────

    fun toJson(s: AnalyticsSnapshot, rows: List<AnalyticsRow>, tests: List<AnalyticsTestRow>, meta: ExportMeta): String {
        val root = JSONObject()
        root.put("meta", JSONObject().apply {
            put("readme", README)
            put("schemaVersion", AnalyticsStore.SCHEMA_VERSION)
            put("app", "Clackpad")
            put("appVersion", meta.appVersion)
            put("generatedAt", Instant.ofEpochMilli(meta.generatedAtMs).toString())
            put("level", if (meta.wordLevel) "word-level" else "counts-only")
            put("containsWords", meta.containsWords)
            put("summaryRangeDays", s.rangeDays)
            put("summaryFrom", dateOf(s.fromDay))
            put("summaryTo", dateOf(s.today))
            put("dataFirstDay", s.dataFirstDay?.let { dateOf(it) } ?: JSONObject.NULL)
            put("dataLastDay", s.dataLastDay?.let { dateOf(it) } ?: JSONObject.NULL)
            put("counts", JSONObject().apply {
                put("rows", rows.size); put("tests", tests.size)
                put("topWords", s.topWords.size); put("mistakes", s.mistakes.size); put("apps", s.apps.size)
            })
        })
        root.put("summary", JSONObject().apply {
            put("typingSpeed", JSONObject().apply {
                put("averageWpm", s.wpm.average.num()); put("latestWpm", s.wpm.latest.num()); put("bestBurstWpm", s.wpm.bestBurst.num())
                put("trend", s.wpm.trend.name.lowercase()); put("lastWeekWpm", s.wpm.lastWeek.num()); put("previousWeekWpm", s.wpm.prevWeek.num())
                put("activeMinutes", s.wpm.activeMinutes)
                put("daily", JSONArray().apply { s.wpm.series.forEach { put(JSONObject().put("date", dateOf(it.day)).put("wpm", it.value.num())) } })
            })
            put("speedTests", testsJson(s.speedTests))
            put("gameRuns", testsJson(s.gameRuns))
            put("topWords", JSONArray().apply { s.topWords.forEach { put(JSONObject().put("word", it.word).put("count", it.count).put("personal", it.personal)) } })
            put("mistakes", JSONArray().apply {
                s.mistakes.forEach {
                    put(JSONObject().put("typo", it.typo).put("fix", it.fix).put("autocorrected", it.applied).put("reverted", it.reverted)
                        .put("fixKeptPercent", it.keptPercent ?: JSONObject.NULL))
                }
            })
            put("lookups", JSONObject().apply {
                put("terms", JSONArray().apply { s.lookups.forEach { put(JSONObject().put("term", it.term).put("count", it.count)) } })
                put("byKind", JSONArray().apply { s.lookupKinds.forEach { put(JSONObject().put("kind", it.term).put("count", it.count)) } })
            })
            put("apps", JSONArray().apply { s.apps.forEach { put(JSONObject().put("package", it.pkg).put("sessions", it.sessions).put("words", it.words)) } })
            put("languages", JSONArray().apply {
                s.languages.forEach { put(JSONObject().put("code", it.code).put("label", it.label).put("words", it.words).put("share", round(it.share, 4))) }
            })
            put("vernacular", JSONObject().apply {
                put("personalWords", JSONArray().apply { s.vernacular.personalWords.forEach { put(JSONObject().put("word", it.word).put("count", it.count)) } })
                put("personalWordCount", s.vernacular.personalCount)
                put("slang", JSONArray(s.vernacular.slang)); put("loanWords", JSONArray(s.vernacular.loanWords))
                put("shortcuts", JSONArray().apply { s.vernacular.shortcuts.forEach { put(JSONObject().put("shortcut", it.term).put("count", it.count)) } })
                put("emoji", JSONArray().apply { s.vernacular.emoji.forEach { put(JSONObject().put("emoji", it.term).put("count", it.count)) } })
            })
            put("totals", JSONObject().apply {
                val t = s.totals
                put("words", t.words); put("keys", t.keys); put("backspaces", t.backspaces)
                put("suggestionTaps", t.suggestionTaps); put("keystrokesSaved", t.keystrokesSaved); put("sessions", t.sessions)
                put("emoji", t.emoji); put("gifs", t.gifs); put("stickers", t.stickers); put("shortcuts", t.shortcuts); put("macros", t.macros)
                put("fixesApplied", t.fixesApplied); put("fixesReverted", t.fixesReverted)
                put("streakDays", t.streakDays); put("activeDays", t.activeDays)
            })
        })
        root.put("raw", JSONObject().apply {
            put("rows", JSONArray().apply {
                for (r in rows) put(JSONArray().put(if (r.day == AnalyticsStore.ROLLED_DAY) "older" else dateOf(r.day)).put(r.key).put(r.sub).put(r.n))
            })
            put("tests", testsJson(tests))
        })
        return root.toString(2)
    }

    private fun testsJson(tests: List<AnalyticsTestRow>) = JSONArray().apply {
        tests.forEach {
            put(JSONObject().put("at", Instant.ofEpochMilli(it.ts).toString()).put("kind", it.kind).put("wpm", round(it.wpm, 1))
                .put("grossWpm", round(it.gross, 1)).put("accuracyPercent", round(it.accuracy, 1)).put("seconds", round(it.seconds, 1)).put("extra", it.extra))
        }
    }

    private fun Double?.num(): Any = if (this == null) JSONObject.NULL else round(this, 1)
    private fun round(v: Double, places: Int): Double { val m = Math.pow(10.0, places.toDouble()); return Math.round(v * m) / m }

    // ───────────────────────────── CSV ─────────────────────────────

    /** One text cell, RFC 4180-quoted, with the spreadsheet-formula guard. */
    fun csvText(v: String): String {
        var s = v
        if (s.isNotEmpty() && s[0] in "=+-@\t\r") s = "'$s"
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    private fun num(v: Double?): String = if (v == null) "" else (Math.round(v * 10.0) / 10.0).toString()
    private fun row(vararg cells: String) = cells.joinToString(",") + "\r\n"

    fun dailyWpmCsv(s: AnalyticsSnapshot): String = buildString {
        append(row("date", "wpm"))
        s.wpm.series.forEach { append(row(dateOf(it.day), num(it.value))) }
    }

    fun topWordsCsv(s: AnalyticsSnapshot): String = buildString {
        append(row("rank", "word", "count", "personal_word"))
        s.topWords.forEachIndexed { i, w -> append(row((i + 1).toString(), csvText(w.word), w.count.toString(), w.personal.toString())) }
    }

    fun mistakesCsv(s: AnalyticsSnapshot): String = buildString {
        append(row("typed", "autocorrected_to", "autocorrected_times", "reverted_by_you_times", "fix_kept_percent"))
        s.mistakes.forEach { append(row(csvText(it.typo), csvText(it.fix), it.applied.toString(), it.reverted.toString(), it.keptPercent?.toString() ?: "")) }
    }

    fun appsCsv(s: AnalyticsSnapshot): String = buildString {
        append(row("package", "sessions", "words"))
        s.apps.forEach { append(row(csvText(it.pkg), it.sessions.toString(), it.words.toString())) }
    }

    fun languagesCsv(s: AnalyticsSnapshot): String = buildString {
        append(row("code", "language", "words", "share_percent"))
        s.languages.forEach { append(row(csvText(it.code), csvText(it.label), it.words.toString(), num(it.share * 100))) }
    }

    fun testsCsv(s: AnalyticsSnapshot): String = buildString {
        append(row("at", "kind", "wpm", "gross_wpm", "accuracy_percent", "seconds"))
        (s.speedTests + s.gameRuns).sortedBy { it.ts }.forEach {
            append(row(Instant.ofEpochMilli(it.ts).toString(), csvText(it.kind), num(it.wpm), num(it.gross), num(it.accuracy), num(it.seconds)))
        }
    }

    /** Every table in one file, each under a `# name` line and separated by a blank line. */
    fun allCsv(s: AnalyticsSnapshot): String =
        listOf("daily_wpm" to dailyWpmCsv(s), "top_words" to topWordsCsv(s), "mistakes" to mistakesCsv(s), "apps" to appsCsv(s),
            "languages" to languagesCsv(s), "typing_tests_and_game" to testsCsv(s))
            .joinToString("\r\n") { (name, body) -> "# $name\r\n$body" }

    /** UTF-8 with a byte-order mark, so a spreadsheet opens non-ASCII words correctly. */
    fun csvBytes(text: String): ByteArray = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)

    /** A parser for the CSV this object writes (tests, and anyone re-reading an export): rows of cells. */
    fun parseCsv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var cur = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        val t = text.removePrefix("\uFEFF")
        fun endCell() { cur.add(sb.toString()); sb.setLength(0) }
        while (i < t.length) {
            val c = t[i]
            if (inQuotes) {
                if (c == '"') { if (i + 1 < t.length && t[i + 1] == '"') { sb.append('"'); i++ } else inQuotes = false } else sb.append(c)
            } else when (c) {
                '"' -> inQuotes = true
                ',' -> endCell()
                '\r' -> {}
                '\n' -> { endCell(); rows.add(cur); cur = ArrayList() }
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotEmpty() || cur.isNotEmpty()) { endCell(); rows.add(cur) }
        return rows
    }

    fun fileName(kind: String, day: Int): String = "clackpad-analytics-${dateOf(day)}.$kind"
}
