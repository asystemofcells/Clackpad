package xyz.mdhv.clackpad

/**
 * The data behind the Analytics charts as the kit page ([AnalyticsVizHost], assets/analytics-viz.html) wants it:
 * `{ tone, ink, ground, lang, columns, labels, cards: [{ id, title, caption?, desc, kind, data, opts?, empty?, select?, legend? }] }`.
 *
 * ANDROID-FREE on purpose, so every card type, the empty and off states, the caps and the encoder are JVM-tested. The
 * app's strings arrive through [VizStrings]; the page contains no user-visible text of its own.
 *
 * NOTHING UNTRUSTED IS EVER BUILT INTO MARKUP OR CODE. Words, app labels and every other string are plain JSON string
 * values ([VizJson]); the page reads them with `JSON.parse` and sets them with `textContent`; the host hands the JSON to
 * the page as one quoted string literal ([VizJson.jsStringLiteral]). A hostile label such as `</script><img onerror=...>` is
 * therefore only ever data.
 *
 * Card -> kit chart (see docs/ARCHITECTURE_NOTES.md, "Analytics charts"):
 *  typing `line`; top words `bars`; apps `bars`; languages `fan` (sweep 360); mistakes `fan` (sweep 360);
 *  lookups `bars`; tests `line`; own words `bars`; activity `line` (step: one count per day).
 */
object AnalyticsVizPayload {
    /** Most points on any line (the longest range is 90 days). */
    const val MAX_POINTS = 90
    /** Most rows on a bar chart (the dashboard shows 3 or 4). */
    const val MAX_ROWS = 12
    /** Most parts of a fan: the kit folds a ninth part into an English "Other", so we never send more than 8. */
    const val MAX_PARTS = 8
    /** Longest label, caption or description that reaches the page. */
    const val MAX_LABEL = 60
    const val MAX_TEXT = 400
    /** Biggest number sent (a counter, never a position or a size). */
    const val MAX_VALUE = 1.0e12

    const val TONE = "night"
    /** The dashboard's card colours, so the kit draws on the ground it sits on (the kit needs the solid colour behind a chart). */
    const val INK = "#F2F2F2"
    const val GROUND = "#000000"
    const val SUB = "#8B8BA0"
    const val BORDER = "#23202F"

    val CARD_IDS = listOf("typing", "words", "apps", "languages", "mistakes", "lookups", "tests", "own", "activity")

    /** Every string the page can show. The Android resolver maps each to a resource; tests pass a fake. */
    enum class VizText {
        TILE_TYPING, TYPING_DESC, TYPING_NONE_DESC, WPM, NO_DATA,
        TILE_TOP_WORDS, TOP_WORDS_NONE_DESC, TOP_WORDS_DESC, WORDS_OFF, OWN_WORDS_KEY,
        TILE_APPS, APPS_NONE_DESC, APPS_DESC,
        TILE_LANGUAGES, LANGUAGES_NONE_DESC, LANGUAGES_DESC, UNIT_WORDS,
        TILE_MISTAKES, MISTAKES_NONE_DESC, MISTAKES_DESC, FIX_KEPT, REVERTED, UNIT_FIXED,
        TILE_LOOKUPS, LOOKUPS_NONE_DESC, LOOKUPS_DESC,
        TILE_TESTS, TESTS_DESC, NO_DATA_SHORT,
        TILE_OWN_WORDS, OWN_NONE_DESC, OWN_DESC, EMOJI, GIFS, SHORTCUTS,
        TILE_ACTIVITY, ACTIVITY_NONE_DESC, ACTIVITY_DESC,
        SESSIONS_UNIT,
        SHOW_TABLE, SHOW_CHART, READOUT, SHARE,
    }

    /** The app's localised strings and the few things that need Android (labels, dates, captions). */
    interface VizStrings {
        fun text(k: VizText, vararg args: Any?): String
        fun shortDate(day: Int): String
        fun appLabel(pkg: String): String
        fun kindLabel(kind: String): String
        /** The one short line under a card (AnalyticsText), or null. [card] is one of [CARD_IDS]. */
        fun caption(card: String, snap: AnalyticsSnapshot): String?
        /** BCP-47 tag of the app language. */
        fun languageTag(): String
    }

    class VizCard(
        val id: String,
        val title: String,
        val caption: String?,
        val desc: String,
        /** The kit chart ([ALLOWED_KINDS]); null when the card is [empty]. */
        val kind: String?,
        /** Kit data: List/Map/Number/String/null only. */
        val data: Any?,
        val opts: Map<String, Any?> = emptyMap(),
        val empty: String? = null,
        /** `"word"`: tapping a bar opens that word in the Dictionary. Only the top-words card. */
        val select: String? = null,
        /** Keys drawn under the chart (`[{label, fill}]`). */
        val legend: List<Map<String, Any?>> = emptyList(),
    )

    class Payload(
        val lang: String, val columns: Int, val labels: Map<String, String>, val cards: List<VizCard>,
        /** Not sent: the words card is empty because word-level counting is off, so the shell can offer the switch. */
        val needsWordLevel: Boolean,
    ) {
        fun toJson(): String = VizJson.encode(toMap())

        fun toMap(): Map<String, Any?> = linkedMapOf(
            "tone" to TONE, "ink" to INK, "ground" to GROUND, "sub" to SUB, "border" to BORDER,
            "lang" to lang, "columns" to columns, "labels" to labels,
            "cards" to cards.map { c ->
                val m = linkedMapOf<String, Any?>("id" to c.id, "title" to c.title, "desc" to c.desc)
                if (c.caption != null) m["caption"] = c.caption
                if (c.empty != null) m["empty"] = c.empty else { m["kind"] = c.kind; m["data"] = c.data }
                if (c.opts.isNotEmpty()) m["opts"] = c.opts
                if (c.select != null) m["select"] = c.select
                if (c.legend.isNotEmpty()) m["legend"] = c.legend
                m
            },
        )
    }

    val ALLOWED_KINDS = setOf("line", "spark", "bars", "fan", "stack", "steps", "columns", "area", "halftone", "calendar")

    fun build(snap: AnalyticsSnapshot, s: VizStrings, columns: Int): Payload {
        val cards = listOf(typing(snap, s), words(snap, s), apps(snap, s), languages(snap, s), mistakes(snap, s),
            lookups(snap, s), tests(snap, s), own(snap, s), activity(snap, s))
        val needsWords = !snap.wordLevel && snap.topWords.isEmpty()
        return Payload(
            lang = s.languageTag().take(35), columns = columns.coerceIn(1, 3),
            labels = linkedMapOf(
                "showTable" to s.text(VizText.SHOW_TABLE), "showChart" to s.text(VizText.SHOW_CHART),
                "readout" to s.text(VizText.READOUT), "share" to s.text(VizText.SHARE),
            ),
            cards = cards, needsWordLevel = needsWords,
        )
    }

    // ── numbers and strings that may reach the page ──

    /** Finite, non-negative, capped. NaN and infinity become 0; a value is never a position or a size. */
    fun num(v: Double): Double = if (v.isNaN() || v.isInfinite()) 0.0 else Math.round(v.coerceIn(0.0, MAX_VALUE) * 100.0) / 100.0
    fun num(v: Long): Double = num(v.toDouble())

    /** Control characters out, lone surrogates out, length capped with an ellipsis. Not an HTML filter: nothing here is ever markup. */
    fun clean(s: String, max: Int = MAX_LABEL): String {
        val sb = StringBuilder(minOf(s.length, max + 1))
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(c).append(s[i + 1]); i++ }
                Character.isSurrogate(c) -> sb.append('�')
                c.code < 0x20 || c.code == 0x7f || c == ' ' || c == ' ' -> sb.append(' ')
                else -> sb.append(c)
            }
            i++
        }
        val out = sb.toString().trim()
        if (out.length <= max) return out
        var cut = max - 1
        if (cut > 0 && Character.isHighSurrogate(out[cut - 1])) cut--
        return out.substring(0, cut.coerceAtLeast(0)) + "…"
    }

    private fun d(s: String) = clean(s, MAX_TEXT)
    private fun capt(s: VizStrings, card: String, snap: AnalyticsSnapshot): String? = s.caption(card, snap)?.let { clean(it) }.takeUnless { it.isNullOrBlank() }
    private fun row(label: String, value: Double, fill: String? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>("label" to clean(label), "value" to num(value)).also { if (fill != null) it["fill"] = fill }

    private fun emptyCard(id: String, title: String, desc: String, text: String) =
        VizCard(id, clean(title), null, d(desc), null, null, empty = clean(text, MAX_TEXT))

    // ── the nine cards ──

    private fun typing(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val w = snap.wpm
        val title = s.text(VizText.TILE_TYPING)
        val cap = capt(s, "typing", snap)
        if (w.series.none { it.value != null }) return emptyCard("typing", title, s.text(VizText.TYPING_NONE_DESC), s.text(VizText.NO_DATA))
        val pts = w.series.takeLast(MAX_POINTS)
        val desc = w.average?.let { s.text(VizText.TYPING_DESC, Math.round(it).toString()) + (cap?.let { c -> ". $c" } ?: "") } ?: s.text(VizText.TYPING_NONE_DESC)
        return VizCard("typing", clean(title), cap, d(desc), "line",
            listOf(linkedMapOf("label" to clean(s.text(VizText.WPM)), "values" to pts.map { p -> p.value?.let { num(it) } })),
            opts = linkedMapOf("x" to pts.map { clean(s.shortDate(it.day)) }, "unit" to clean(s.text(VizText.WPM)), "height" to 120))
    }

    private fun words(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val shown = snap.topWords.take(4)
        val title = s.text(VizText.TILE_TOP_WORDS)
        if (shown.isEmpty()) {
            return emptyCard("words", title, s.text(VizText.TOP_WORDS_NONE_DESC), s.text(if (!snap.wordLevel) VizText.WORDS_OFF else VizText.NO_DATA))
        }
        val personal = shown.any { it.personal }
        return VizCard("words", clean(title), capt(s, "words", snap),
            d(s.text(VizText.TOP_WORDS_DESC, shown.joinToString(", ") { "${clean(it.word)} ${it.count}" })), "bars",
            shown.mapIndexed { i, w -> row(w.word, num(w.count), if (w.personal) "hatch" else plainFill(i)) },
            opts = linkedMapOf("unit" to clean(title)),
            select = "word",
            legend = if (personal) listOf(linkedMapOf("label" to clean(s.text(VizText.OWN_WORDS_KEY)), "fill" to "hatch")) else emptyList())
    }

    private fun apps(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val shown = snap.apps.take(4)
        val title = s.text(VizText.TILE_APPS)
        if (shown.isEmpty()) return emptyCard("apps", title, s.text(VizText.APPS_NONE_DESC), s.text(VizText.NO_DATA))
        val rows = shown.map { it to clean(s.appLabel(it.pkg)) }
        return VizCard("apps", clean(title), capt(s, "apps", snap),
            d(s.text(VizText.APPS_DESC, rows.joinToString(", ") { (a, l) -> "$l ${a.sessions}" })), "bars",
            rows.mapIndexed { i, (a, l) -> row(l, num(a.sessions), plainFill(i)) },
            opts = linkedMapOf("unit" to clean(s.text(VizText.SESSIONS_UNIT))))
    }

    private fun languages(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val top = snap.languages.take(4)
        val title = s.text(VizText.TILE_LANGUAGES)
        if (top.isEmpty()) return emptyCard("languages", title, s.text(VizText.LANGUAGES_NONE_DESC), s.text(VizText.NO_DATA))
        val total = snap.languages.sumOf { it.words }.toDouble()
        return VizCard("languages", clean(title), capt(s, "languages", snap),
            d(s.text(VizText.LANGUAGES_DESC, top.joinToString(", ") { "${clean(it.label)} ${Math.round(it.share * 100)}%" })), "fan",
            top.map { row(it.label, num(it.words)) },
            opts = linkedMapOf("sweep" to 360, "inner" to 0.62, "callout" to compact(total), "caption" to clean(s.text(VizText.UNIT_WORDS)), "unit" to clean(s.text(VizText.UNIT_WORDS))),
            legend = top.mapIndexed { i, l -> linkedMapOf<String, Any?>("label" to clean(l.label), "fill" to TEXTURES[i % TEXTURES.size], "value" to num(l.words)) })
    }

    private fun mistakes(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val t = snap.totals
        val title = s.text(VizText.TILE_MISTAKES)
        if (t.fixesApplied == 0L) return emptyCard("mistakes", title, s.text(VizText.MISTAKES_NONE_DESC), s.text(VizText.NO_DATA))
        val kept = (t.fixesApplied - t.fixesReverted).coerceAtLeast(0)
        val cap = capt(s, "mistakes", snap)
        return VizCard("mistakes", clean(title), cap, d(s.text(VizText.MISTAKES_DESC, t.fixesApplied, t.fixesReverted, cap ?: "")), "fan",
            listOf(row(s.text(VizText.FIX_KEPT), num(kept), "solid"), row(s.text(VizText.REVERTED), num(t.fixesReverted), "hatch")),
            opts = linkedMapOf("sweep" to 360, "inner" to 0.62, "callout" to compact(t.fixesApplied.toDouble()), "caption" to clean(s.text(VizText.UNIT_FIXED)), "unit" to clean(s.text(VizText.UNIT_FIXED))),
            legend = listOf(
                linkedMapOf("label" to clean(s.text(VizText.FIX_KEPT)), "fill" to "solid", "value" to num(kept)),
                linkedMapOf("label" to clean(s.text(VizText.REVERTED)), "fill" to "hatch", "value" to num(t.fixesReverted))))
    }

    private fun lookups(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val shown = snap.lookupKinds.take(3)
        val title = s.text(VizText.TILE_LOOKUPS)
        if (shown.isEmpty()) return emptyCard("lookups", title, s.text(VizText.LOOKUPS_NONE_DESC), s.text(VizText.NO_DATA))
        val rows = shown.map { clean(s.kindLabel(it.term)) to it.count }
        return VizCard("lookups", clean(title), capt(s, "lookups", snap),
            d(s.text(VizText.LOOKUPS_DESC, rows.joinToString(", ") { (l, n) -> "$l $n" })), "bars",
            rows.mapIndexed { i, (l, n) -> row(l, num(n), plainFill(i)) },
            opts = linkedMapOf("unit" to clean(title)))
    }

    private fun tests(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val title = s.text(VizText.TILE_TESTS)
        val cap = capt(s, "tests", snap)
        val desc = d(s.text(VizText.TESTS_DESC, cap ?: s.text(VizText.NO_DATA_SHORT)))
        val ordered = snap.speedTests.sortedBy { it.ts }.takeLast(minOf(20, MAX_POINTS))
        if (ordered.size < 2) {
            // one result (or none) is a sentence, not a line
            return VizCard("tests", clean(title), null, desc, null, null, empty = clean(cap ?: s.text(VizText.NO_DATA), MAX_TEXT))
        }
        return VizCard("tests", clean(title), cap, desc, "line",
            listOf(linkedMapOf("label" to clean(s.text(VizText.WPM)), "values" to ordered.map { num(it.wpm) })),
            opts = linkedMapOf("x" to ordered.map { clean(s.shortDate(dayOf(it.ts))) }, "unit" to clean(s.text(VizText.WPM)), "height" to 120))
    }

    private fun own(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val t = snap.totals; val v = snap.vernacular
        val title = s.text(VizText.TILE_OWN_WORDS)
        val none = t.emoji + t.gifs + t.stickers + t.shortcuts + t.macros == 0L && v.personalCount == 0
        if (none) return emptyCard("own", title, s.text(VizText.OWN_NONE_DESC), s.text(VizText.NO_DATA))
        return VizCard("own", clean(title), capt(s, "own", snap),
            d(s.text(VizText.OWN_DESC, v.personalCount, t.emoji, t.gifs + t.stickers, t.shortcuts + t.macros)), "bars",
            listOf(row(s.text(VizText.EMOJI), num(t.emoji), "solid"), row(s.text(VizText.GIFS), num(t.gifs + t.stickers), "hatch"),
                row(s.text(VizText.SHORTCUTS), num(t.shortcuts + t.macros), "dots")),
            opts = linkedMapOf("unit" to clean(title), "fill" to "each"))
    }

    private fun activity(snap: AnalyticsSnapshot, s: VizStrings): VizCard {
        val title = s.text(VizText.TILE_ACTIVITY)
        val cap = capt(s, "activity", snap)
        if (cap == null) return emptyCard("activity", title, s.text(VizText.ACTIVITY_NONE_DESC), s.text(VizText.NO_DATA))
        val days = snap.sessionsPerDay.takeLast(MAX_POINTS)
        return VizCard("activity", clean(title), cap, d(s.text(VizText.ACTIVITY_DESC, cap)), "line",
            listOf(linkedMapOf("label" to clean(s.text(VizText.SESSIONS_UNIT)), "values" to days.map { num(it.value ?: 0.0) })),
            opts = linkedMapOf("x" to days.map { clean(s.shortDate(it.day)) }, "unit" to clean(s.text(VizText.SESSIONS_UNIT)), "step" to true, "height" to 110))
    }

    private fun dayOf(ms: Long): Int = Math.floorDiv(ms + java.util.TimeZone.getDefault().getOffset(ms), 86_400_000L).toInt()

    /** The kit's textures in its fixed order (a legend key must match what the fan paints). */
    /** Fills for bars that carry no meaning of their own (hatch stays reserved for "your own words"/"reverted"): each bar differs. */
    private val PLAIN = listOf("solid", "dots", "fade", "cross", "lines", "checks", "stipple")
    private fun plainFill(i: Int): String = PLAIN[i % PLAIN.size]
    val TEXTURES = listOf("solid", "hatch", "dots", "fade", "cross", "lines", "checks", "stipple")

    /** "950", "1.2k", "34k", "1.5M". */
    fun compact(n: Double): String {
        val a = Math.abs(n)
        fun trim(v: Double): String = (Math.round(v * 10) / 10.0).let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() }
        return when {
            a >= 1_000_000 -> trim(n / 1_000_000) + "M"
            a >= 10_000 -> Math.round(n / 1000.0).toString() + "k"
            a >= 1_000 -> trim(n / 1000) + "k"
            else -> Math.round(n).toString()
        }
    }
}

/**
 * A strict JSON writer, so that no JSON library's escaping rules are trusted for the one place untrusted words travel.
 * Output is valid JSON AND a valid JavaScript expression, and contains no `<`, `>`, `&`, `'`, U+2028 or U+2029 raw: it cannot
 * close a `<script>`, start a tag or an entity, or end a JS line, wherever it is placed.
 */
object VizJson {
    fun encode(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    /** [json] as one quoted string literal, ready to be pasted into `JSON.parse(<here>)` or `render(<here>)`. */
    fun jsStringLiteral(json: String): String = StringBuilder().also { quote(it, json) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(sb, v)
            is Boolean -> sb.append(v)
            is Int, is Long, is Short, is Byte -> sb.append(v.toString())
            is Float -> number(sb, v.toDouble())
            is Double -> number(sb, v)
            is Map<*, *> -> {
                sb.append('{'); var first = true
                for ((k, x) in v) { if (!first) sb.append(','); first = false; quote(sb, k.toString()); sb.append(':'); write(sb, x) }
                sb.append('}')
            }
            is Iterable<*> -> { sb.append('['); var first = true; for (x in v) { if (!first) sb.append(','); first = false; write(sb, x) }; sb.append(']') }
            else -> quote(sb, v.toString())
        }
    }

    private fun number(sb: StringBuilder, d: Double) {
        if (d.isNaN() || d.isInfinite()) { sb.append('0'); return }
        if (d == Math.rint(d) && Math.abs(d) < 1e15) sb.append(d.toLong()) else sb.append(d.toString())
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(c).append(s[i + 1]); i++ }
                Character.isSurrogate(c) -> sb.append("\\uFFFD")
                c.code < 0x20 || c.code == 0x7f || c == '<' || c == '>' || c == '&' || c == '\'' || c == ' ' || c == ' ' ->
                    sb.append("\\u").append(String.format("%04x", c.code))
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
    }
}
