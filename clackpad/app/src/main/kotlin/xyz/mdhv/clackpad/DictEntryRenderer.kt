package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.Button
import kotlin.math.roundToInt

/**
 * The dictionary / thesaurus typography shared by [NativeDefineSheet] and the
 * Tools Panel Dictionary tab ([DefineContentView]), so the two surfaces can
 * never drift apart in how an entry looks.
 *
 * DEFINE reads like a printed dictionary: a large serif headword, senses
 * grouped under their part of speech (spelled out in italic serif over a
 * hairline rule), numbered within the group, the gloss in a readable serif,
 * and a dimmer "Synonyms:" / "Opposite:" line under each sense. SIMILAR reads
 * like a thesaurus: each sense's gloss as a short italic heading, then its
 * synonyms as a wrapped flow of tappable words, strongest first as the data
 * orders them, then any opposites.
 *
 * Everything is in DESIGN UNITS — the caller has already applied
 * `canvas.scale(px per du)`, the same `scale` every other native surface
 * uses, so the entry looks identical at any density. Tappable words
 * (synonyms and did-you-mean suggestions) are collected into [hits] while
 * drawing, in the caller's content coordinates with no scroll folded in;
 * antonyms are deliberately never tappable (the opposite of what you meant is
 * never the edit you wanted).
 */
internal class DictEntryRenderer {

    enum class Mode { DEFINE, SIMILAR }
    enum class HitKind { SYNONYM, SUGGESTION }
    class Hit(val word: String, val rect: RectF, val kind: HitKind)

    companion object {
        const val HEADWORD_FONT = 76f
        const val SECONDARY_FONT = 36f
        const val SECONDARY_GAP = 26f
        const val HEADWORD_PAD_B = 18f

        const val POS_FONT = 38f
        const val POS_PAD_T = 30f
        const val POS_PAD_B = 16f
        const val RULE_GAP = 20f
        const val RULE_H = 2f

        const val NUM_FONT = 38f
        const val NUM_COL = 54f
        const val GLOSS_FONT = 44f
        const val GLOSS_LINE_MULT = 1.3f
        const val SENSE_GAP = 22f

        const val AUX_FONT = 38f
        const val AUX_LINE_MULT = 1.45f
        const val AUX_PAD_T = 6f
        const val WORD_HIT_PAD_X = 10f

        const val HEADING_FONT = 37f
        const val HEADING_LINE_MULT = 1.3f
        const val HEADING_PAD_B = 14f
        const val CHIP_FONT = 42f
        const val CHIP_PAD_H = 26f
        const val CHIP_PAD_V = 16f
        const val CHIP_RADIUS = 20f
        const val CHIP_GAP = 14f

        const val MESSAGE_FONT = 46f
        const val NOTE_FONT = 38f
        const val NOTE_LINE_MULT = 1.4f
        const val ATTRIB_FONT = 26f
        const val ATTRIB_PAD_T = 30f

        const val SEG_FONT = 40f
        const val SEG_INSET = 5f
        const val SEG_TRACK_RADIUS = 22f
        const val SEG_RADIUS = 17f

        /** Similar, for a word whose senses have no synonym or opposite but do have related words. */
        const val NO_CLOSE_SYNONYMS = "No close synonyms \u2014 related:"
        /** Similar, for a word with nothing at all to compare. */
        const val NOTHING_TO_COMPARE = "Nothing to compare."

        const val DEFAULT_ACCENT = 0xFF8E7BFF.toInt()
        const val COL_HEADWORD = 0xFFF4F3F7.toInt()
        const val COL_SECONDARY = 0xFF9D97AD.toInt()
        const val COL_RULE = 0x2EFFFFFF
        const val COL_GLOSS = 0xFFE6E6EE.toInt()
        const val COL_AUX_LABEL = 0xFF8E8A9C.toInt()
        const val COL_ANT = 0xFFAEABB9.toInt()
        const val COL_HEADING = 0xFFA9A5B8.toInt()
        const val COL_EXAMPLE = 0xFFB4B0C2.toInt()
        const val COL_NOTE = 0xFFA4A0B2.toInt()
        const val COL_ATTRIB = 0xFF6E6A7C.toInt()
        const val COL_SEG_TRACK = Color.BLACK
        const val COL_SEG_ACTIVE = 0xFF2C2D35.toInt()
        const val COL_SEG_ACTIVE_TEXT = 0xFFFCFEFF.toInt()
        const val COL_SEG_TEXT = 0xFFA3A3AE.toInt()
        const val COL_SEG_PRESSED = 0x1FFFFFFF

        private val SERIF = Typeface.SERIF
        private val SERIF_BOLD = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        private val SERIF_ITALIC = Typeface.create(Typeface.SERIF, Typeface.ITALIC)

        /** WordNet / Wiktextract / JMdict part-of-speech codes, spelled out
         *  the way a printed dictionary prints them. Unknown codes pass
         *  through as-is; an empty code (CC-CEDICT) gets no heading. */
        fun posName(code: String): String = when (code.lowercase()) {
            "n" -> "noun"
            "v" -> "verb"
            "adj", "a", "s" -> "adjective"
            "adv", "r" -> "adverb"
            "prep" -> "preposition"
            "pron", "pn" -> "pronoun"
            "conj" -> "conjunction"
            "det" -> "determiner"
            "intj", "int" -> "interjection"
            "num" -> "number"
            "prt" -> "particle"
            "pref" -> "prefix"
            "suf" -> "suffix"
            "exp" -> "expression"
            "ctr" -> "counter"
            "aux-v", "aux" -> "auxiliary verb"
            "postp" -> "postposition"
            "punct" -> "punctuation"
            "prep_phrase" -> "prepositional phrase"
            else -> code.replace('_', ' ')
        }

        /** Senses grouped under their part of speech, groups in the order
         *  their first sense appears, senses in data order within a group. */
        fun groupByPos(senses: List<DictSense>): List<Pair<String, List<DictSense>>> {
            val groups = LinkedHashMap<String, MutableList<DictSense>>()
            for (s in senses) groups.getOrPut(posName(s.pos)) { ArrayList() }.add(s)
            return groups.map { (k, v) -> k to v }
        }

        /** The pronoun "I" (and "I'm", "I'll"…) is stored lowercase like every
         *  other key but is never printed that way. */
        fun displayHeadword(word: String): String =
            if (word == "i" || word.startsWith("i'") || word.startsWith("i’")) "I" + word.substring(1) else word

        /** Same word up to case and apostrophe style ("don’t" is "don't"). */
        private fun sameWord(a: String, b: String): Boolean =
            a.trim().replace('’', '\'').equals(b.trim().replace('’', '\''), ignoreCase = true)

        /** "from <query>" when the entry was reached from an inflection or
         *  alias rather than typed as-is, else "". */
        fun fromLine(asked: String, headword: String): String =
            if (asked.isNotEmpty() && !sameWord(asked, headword)) "from $asked" else ""

        /** Between the reading and the from line beside a headword. */
        private const val SECONDARY_SEP = "  ·  "

        /** The headword as it should be printed for a query of [asked]: the
         *  user's own curly apostrophe is kept ("don’t", not "don't"). */
        fun shownHeadword(asked: String, headword: String): String =
            if ('’' in asked && '\'' in headword && sameWord(asked, headword)) headword.replace('\'', '’') else headword

        /** [c] lightened toward white by [t] (0..1), fully opaque. */
        fun lighten(c: Int, t: Float): Int {
            fun ch(v: Int) = (v + (255 - v) * t).roundToInt().coerceIn(0, 255)
            return Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
        }

        fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)

        /** A usage example authored at the end of a gloss, e.g.
         *  `… already known (“the book on the table”)`. WordNet glosses never
         *  carry one (they quote with backticks), only the function-word file. */
        private val EXAMPLE = Regex("""\s*\((“[^()]*”)\)""")

        /** The gloss as a dictionary prints it: a usage example moved after a colon
         *  and set in italic, in a softer colour. Hand-written glosses carry theirs
         *  inside the text as `(“…”)`; a WordNet sense passes its [examples] — the
         *  first, plus a second when the two together stay short. */
        /** [gloss] without a hand-written `(“…”)` example, for a collapsed one-or-two-line row. */
        fun bareGloss(gloss: String): String = gloss.replace(EXAMPLE, "")

        fun styledGloss(gloss: String, examples: List<String> = emptyList()): CharSequence {
            val m = EXAMPLE.find(gloss)
            if (m != null) {
                val head = gloss.substring(0, m.range.first) + ": "
                val example = m.groupValues[1]
                val text = SpannableString(head + example + gloss.substring(m.range.last + 1))
                val end = head.length + example.length
                text.setSpan(StyleSpan(Typeface.ITALIC), head.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(ForegroundColorSpan(COL_EXAMPLE), head.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                return text
            }
            val shown = shownExamples(gloss, examples)
            if (shown.isEmpty()) return gloss
            val head = "$gloss: "
            val quoted = shown.joinToString("; ") { "\u201c$it\u201d" }
            val text = SpannableString(head + quoted)
            text.setSpan(StyleSpan(Typeface.ITALIC), head.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(ForegroundColorSpan(COL_EXAMPLE), head.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return text
        }

        /** The examples of a WordNet sense worth printing under [gloss]: the first, and
         *  the second only while the whole line stays under [EXAMPLES_SHORT] characters. */
        fun shownExamples(gloss: String, examples: List<String>): List<String> {
            if (examples.isEmpty()) return emptyList()
            val first = examples[0]
            val second = examples.getOrNull(1)
            return if (second != null && gloss.length + first.length + second.length <= EXAMPLES_SHORT) listOf(first, second) else listOf(first)
        }

        const val EXAMPLES_SHORT = 120
        /** Most synonyms the Define view prints under a sense (Similar has its own). */
        const val DEFINE_SYN_MAX = 4
        /** Most synonym chips Similar prints under a sense. */
        const val SIMILAR_SYN_MAX = 6

        /** The definition sheet's sizes. */
        val SHEET = TextSizes(
            gloss = GLOSS_FONT, num = NUM_FONT, pos = POS_FONT, aux = AUX_FONT, heading = HEADING_FONT, chip = CHIP_FONT,
            message = MESSAGE_FONT, note = NOTE_FONT, attrib = ATTRIB_FONT, secondary = SECONDARY_FONT,
        )

        /** The Tools Panel Dictionary tab's sizes (see [TextSizes]). The sense gap and the line height are
         *  tightened a little with the bigger type so that ~3 senses of `key` still show in 1215 x 530. */
        val TAB = TextSizes(
            gloss = ToolsType.BODY_DENSE, num = ToolsType.CAPTION, pos = ToolsType.CAPTION, aux = ToolsType.CAPTION,
            heading = ToolsType.CAPTION, chip = ToolsType.BODY_DENSE, message = ToolsType.BODY, note = ToolsType.BODY_DENSE,
            attrib = ToolsType.CAPTION, secondary = ToolsType.LABEL,
            glossLineMult = 1.22f, senseGap = 14f,
        )

        /** The gloss without its usage example, for the thesaurus's short
         *  sense headings. */
        fun plainGloss(gloss: String): String = EXAMPLE.replace(gloss, "")

        /** Whether a hand-written [gloss] already carries its own `(“…”)` example. */
        fun hasEmbeddedExample(gloss: String): Boolean = EXAMPLE.containsMatchIn(gloss)

        /** The credit line for an entry of [senseCount] senses whose first
         *  [ownSenses] are Clackpad's own text (see [Dict.lookup]). */
        fun creditLine(lang: String, ownSenses: Int, senseCount: Int): String = when {
            ownSenses <= 0 -> MultiLangDict.sourceLine(lang)
            ownSenses >= senseCount -> "Definitions: Clackpad"
            else -> "Clackpad · ${MultiLangDict.sourceLine(lang)}"
        }
    }

    /**
     * Every type size the entry draws, design units. [SHEET] is the definition sheet's own (the companion's
     * constants); [TAB] is the Tools Panel Dictionary tab's, on [ToolsType]'s scale: the gloss — the text
     * being read — is [ToolsType.BODY_DENSE] (the 12 sp floor: a dense reading surface that must show ~3
     * senses at 1215 x 530), everything that labels or annotates it (part of speech, sense numbers, the
     * synonym lines, the credit) a [ToolsType.CAPTION], and a message is [ToolsType.BODY].
     */
    class TextSizes(
        val gloss: Float, val num: Float, val pos: Float, val aux: Float, val heading: Float, val chip: Float,
        val message: Float, val note: Float, val attrib: Float, val secondary: Float,
        val glossLineMult: Float = GLOSS_LINE_MULT, val senseGap: Float = SENSE_GAP,
    )

    /** The sizes in force; the definition sheet keeps [SHEET], the Dictionary tab sets [TAB]. */
    var sizes: TextSizes = SHEET

    var accent: Int = DEFAULT_ACCENT
    /** Index into [hits] of the word under the finger, drawn pressed. */
    var pressedHit: Int = -1
    val hits = ArrayList<Hit>()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val headPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = SERIF_BOLD }
    private val italicPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = SERIF_ITALIC }
    private val serifPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = SERIF }
    private val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = SERIF_BOLD }
    private val sansPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }

    /** Start a frame: forget last frame's tappable words. */
    fun reset() { hits.clear() }

    private val synColor get() = lighten(accent, 0.45f)
    private val chipText get() = lighten(accent, 0.78f)

    // ─────────────────────────────────────────────────────────────────────
    // Headword
    // ─────────────────────────────────────────────────────────────────────

    /** The headword on [baseline], then on the same baseline when there is
     *  room: the [reading] in small upright serif (kana and hanzi are never
     *  set in italic) and the [from] line in small italic. Returns the right
     *  edge. */
    fun drawHeadwordAt(canvas: Canvas, headword: String, reading: String, from: String, left: Float, baseline: Float, maxW: Float, size: Float = HEADWORD_FONT): Float {
        headPaint.textSize = size
        headPaint.color = COL_HEADWORD
        val shown = TextUtils.ellipsize(displayHeadword(headword), headPaint, maxW.coerceAtLeast(1f), TextUtils.TruncateAt.END).toString()
        canvas.drawText(shown, left, baseline, headPaint)
        val limit = left + maxW
        var right = left + headPaint.measureText(shown)
        var drewReading = false
        if (reading.isNotEmpty()) {
            val x = right + SECONDARY_GAP
            secondaryAt(canvas, reading, serifPaint, x, baseline, limit)?.let { right = it; drewReading = true }
        }
        if (from.isNotEmpty()) {
            serifPaint.textSize = sizes.secondary
            val sepW = serifPaint.measureText(SECONDARY_SEP)
            val x = if (drewReading) right + sepW else right + SECONDARY_GAP
            val end = secondaryAt(canvas, from, italicPaint, x, baseline, limit)
            if (end != null) {
                if (drewReading) {
                    serifPaint.color = COL_SECONDARY
                    canvas.drawText(SECONDARY_SEP, right, baseline, serifPaint)
                }
                right = end
            }
        }
        return right
    }

    /** One part of the headword's secondary line at [x], ellipsized to
     *  [limit]; null (nothing drawn) when there is no real room for it. */
    private fun secondaryAt(canvas: Canvas, text: String, paint: TextPaint, x: Float, baseline: Float, limit: Float): Float? {
        val room = limit - x
        if (room <= sizes.secondary * 2) return null
        paint.textSize = sizes.secondary
        paint.color = COL_SECONDARY
        val t = TextUtils.ellipsize(text, paint, room, TextUtils.TruncateAt.END).toString()
        canvas.drawText(t, x, baseline, paint)
        return x + paint.measureText(t)
    }

    /** Baseline that vertically centres a headword of [size] on [cy]. */
    fun headwordBaselineFor(cy: Float, size: Float = HEADWORD_FONT): Float {
        headPaint.textSize = size
        val fm = headPaint.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2f
    }

    /** Headword block at the top of an entry; returns its height. */
    fun drawHeadword(canvas: Canvas, headword: String, reading: String, from: String, left: Float, top: Float, maxW: Float): Float {
        headPaint.textSize = HEADWORD_FONT
        val fm = headPaint.fontMetrics
        drawHeadwordAt(canvas, headword, reading, from, left, top - fm.ascent, maxW)
        return (fm.descent - fm.ascent) + HEADWORD_PAD_B
    }

    /**
     * The compact head: the headword with the entry's first part of speech ([pos], and its rule running on to
     * the right edge) on the SAME baseline — a whole POS row saved. Returns the block's height, or null (nothing
     * drawn) when [pos] does not fit beside the headword, when the caller draws the ordinary block instead.
     * The caller then calls [drawEntry] with `skipFirstPos = true`.
     */
    fun drawHeadwordInline(canvas: Canvas, headword: String, pos: String, left: Float, top: Float, maxW: Float): Float? {
        headPaint.textSize = HEADWORD_FONT
        val fm = headPaint.fontMetrics
        val baseline = top - fm.ascent
        italicPaint.textSize = sizes.pos
        val shown = TextUtils.ellipsize(displayHeadword(headword), headPaint, maxW.coerceAtLeast(1f), TextUtils.TruncateAt.END).toString()
        val headW = headPaint.measureText(shown)
        val posX = left + headW + SECONDARY_GAP
        val posW = italicPaint.measureText(pos)
        if (posX + posW + RULE_GAP + 2 * sizes.pos > left + maxW) return null
        drawHeadwordAt(canvas, headword, "", "", left, baseline, maxW)
        italicPaint.textSize = sizes.pos
        italicPaint.color = accent or (0xFF shl 24)
        canvas.drawText(pos, posX, baseline, italicPaint)
        fill.color = COL_RULE
        val ruleY = baseline - sizes.pos * 0.3f
        canvas.drawRect(posX + posW + RULE_GAP, ruleY - RULE_H / 2f, left + maxW, ruleY + RULE_H / 2f, fill)
        return (fm.descent - fm.ascent) + HEADWORD_PAD_B / 2f
    }

    // ─────────────────────────────────────────────────────────────────────
    // Entry
    // ─────────────────────────────────────────────────────────────────────

    /**
     * The body of an entry in [mode], starting at [top]. Returns the height drawn.
     * [skipFirstPos]: the first part-of-speech heading was already drawn beside the headword ([drawHeadwordInline]).
     *
     * SIMILAR is a thesaurus, never a dead end: a sense with synonyms, opposites or
     * related words is drawn, one with none of those is skipped. A word whose senses
     * have no synonym or opposite at all says "No close synonyms — related:" and shows
     * the related words instead; only a word with nothing whatever to compare says so
     * in one short line.
     */
    fun drawEntry(canvas: Canvas, entry: DictEntry, mode: Mode, left: Float, top: Float, width: Float, skipFirstPos: Boolean = false): Float {
        var y = top
        var skipPos = skipFirstPos
        var first = true
        var drewAny = false
        val similar = mode == Mode.SIMILAR
        val anyClose = entry.senses.any { it.syn.isNotEmpty() || it.ant.isNotEmpty() }
        val anyRelated = entry.senses.any { it.related.isNotEmpty() }
        if (similar && entry.senses.isNotEmpty()) {
            if (!anyClose && !anyRelated) return drawNote(canvas, NOTHING_TO_COMPARE, left, y, width)
            if (!anyClose) y += drawNote(canvas, NO_CLOSE_SYNONYMS, left, y, width) + POS_PAD_T / 2f
        }
        for ((pos, senses) in groupByPos(entry.senses)) {
            val shown = if (similar) senses.filter { it.syn.isNotEmpty() || it.ant.isNotEmpty() || it.related.isNotEmpty() } else senses
            if (shown.isEmpty()) continue
            drewAny = true
            if (!first) y += POS_PAD_T
            first = false
            if (pos.isNotEmpty()) {
                if (skipPos) skipPos = false else y += drawPosHeading(canvas, pos, left, y, width)
            }
            // Numbered by what is on the page: a thesaurus group that skips a
            // sense with no synonyms still reads 1, 2, never 2, 3.
            val numbered = shown.size > 1
            shown.forEachIndexed { i, sense ->
                y += if (!similar) drawDefineSense(canvas, sense, if (numbered) i + 1 else 0, left, y, width)
                else drawSimilarSense(canvas, sense, if (numbered) i + 1 else 0, left, y, width)
                y += sizes.senseGap
            }
        }
        if (!drewAny) y += drawNote(canvas, "No definitions on file for this entry.", left, y, width)
        return y - top
    }

    private fun drawPosHeading(canvas: Canvas, pos: String, left: Float, top: Float, width: Float): Float {
        italicPaint.textSize = sizes.pos
        italicPaint.color = accent or (0xFF shl 24)
        val fm = italicPaint.fontMetrics
        val baseline = top - fm.ascent
        canvas.drawText(pos, left, baseline, italicPaint)
        val ruleL = left + italicPaint.measureText(pos) + RULE_GAP
        if (ruleL < left + width) {
            fill.color = COL_RULE
            val ruleY = baseline - sizes.pos * 0.3f
            canvas.drawRect(ruleL, ruleY - RULE_H / 2f, left + width, ruleY + RULE_H / 2f, fill)
        }
        return (fm.descent - fm.ascent) + POS_PAD_B
    }

    /** Draws the sense number (if any) in the hanging-indent column and
     *  returns the x where the sense's text starts. */
    private fun drawNumber(canvas: Canvas, n: Int, left: Float, firstBaseline: Float): Float {
        if (n <= 0) return left
        numPaint.textSize = sizes.num
        numPaint.color = withAlpha(accent, 0xE6)
        canvas.drawText(n.toString(), left, firstBaseline, numPaint)
        return left + NUM_COL
    }

    private fun drawDefineSense(canvas: Canvas, sense: DictSense, n: Int, left: Float, top: Float, width: Float): Float {
        serifPaint.textSize = sizes.gloss
        serifPaint.color = COL_GLOSS
        val textL = if (n > 0) left + NUM_COL else left
        val textW = (left + width - textL).coerceAtLeast(1f)
        val layout = layout(styledGloss(sense.gloss, sense.examples), serifPaint, textW, sizes.glossLineMult)
        drawNumber(canvas, n, left, top + layout.getLineBaseline(0))
        canvas.save(); canvas.translate(textL, top); layout.draw(canvas); canvas.restore()
        var y = top + layout.height
        // A contraction's gloss already spells out its expansion; listing it
        // again as a "synonym" just repeats the line above (Similar keeps it
        // as a tappable chip).
        if (sense.syn.isNotEmpty() && sense.pos != "contraction") y += AUX_PAD_T + drawWordLine(canvas, "Synonyms:", sense.syn.take(DEFINE_SYN_MAX), true, textL, y + AUX_PAD_T, textW)
        if (sense.ant.isNotEmpty()) y += AUX_PAD_T + drawWordLine(canvas, "Opposite:", sense.ant, false, textL, y + AUX_PAD_T, textW)
        return y - top
    }

    private fun drawSimilarSense(canvas: Canvas, sense: DictSense, n: Int, left: Float, top: Float, width: Float): Float {
        italicPaint.textSize = sizes.heading
        italicPaint.color = COL_HEADING
        val textL = if (n > 0) left + NUM_COL else left
        val textW = (left + width - textL).coerceAtLeast(1f)
        val heading = layout(plainGloss(sense.gloss), italicPaint, textW, HEADING_LINE_MULT, maxLines = 2)
        drawNumber(canvas, n, left, top + heading.getLineBaseline(0))
        canvas.save(); canvas.translate(textL, top); heading.draw(canvas); canvas.restore()
        var y = top + heading.height + HEADING_PAD_B
        if (sense.syn.isNotEmpty()) y += drawChips(canvas, sense.syn.take(SIMILAR_SYN_MAX), HitKind.SYNONYM, textL, y, textW)
        if (sense.ant.isNotEmpty()) {
            if (sense.syn.isNotEmpty()) y += AUX_PAD_T
            y += drawWordLine(canvas, "Opposite:", sense.ant, false, textL, y, textW)
        }
        // Related words stand in when a sense has few synonyms; tapping one looks it
        // up (it is not a replacement for the word being typed).
        if (sense.related.isNotEmpty() && sense.syn.size < 3) {
            if (sense.syn.isNotEmpty() || sense.ant.isNotEmpty()) y += AUX_PAD_T
            y += drawWordLine(canvas, "Related:", sense.related, true, textL, y, textW, HitKind.SUGGESTION)
        }
        return y - top
    }

    /**
     * "Label: word, word, word" — an italic label, then the words wrapped as a
     * flow. Tappable words are tinted and become [HitKind.SYNONYM] hits sized
     * to the whole line box; non-tappable ones stay plain. Returns height.
     */
    private fun drawWordLine(canvas: Canvas, label: String, words: List<String>, tappable: Boolean, left: Float, top: Float, width: Float, kind: HitKind = HitKind.SYNONYM): Float {
        val lineH = sizes.aux * AUX_LINE_MULT
        italicPaint.textSize = sizes.aux
        italicPaint.color = COL_AUX_LABEL
        serifPaint.textSize = sizes.aux
        val fm = serifPaint.fontMetrics
        fun baselineOf(lineTop: Float) = lineTop + (lineH - (fm.descent - fm.ascent)) / 2f - fm.ascent
        var lineTop = top
        canvas.drawText(label, left, baselineOf(lineTop), italicPaint)
        var x = left + italicPaint.measureText(label) + sizes.aux * 0.35f
        val comma = ","
        val commaW = serifPaint.measureText(comma)
        val spaceW = serifPaint.measureText(" ")
        words.forEachIndexed { i, w ->
            val ww = serifPaint.measureText(w)
            val tail = if (i < words.size - 1) commaW else 0f
            if (x + ww + tail > left + width && x > left) { x = left; lineTop += lineH }
            val base = baselineOf(lineTop)
            if (tappable) {
                val hitIndex = hits.size
                val rect = RectF(x - WORD_HIT_PAD_X, lineTop, x + ww + WORD_HIT_PAD_X, lineTop + lineH)
                if (hitIndex == pressedHit) {
                    fill.color = withAlpha(accent, 0x33)
                    canvas.drawRoundRect(RectF(x - 8f, lineTop + 4f, x + ww + 8f, lineTop + lineH - 4f), 12f, 12f, fill)
                }
                serifPaint.color = synColor
                canvas.drawText(w, x, base, serifPaint)
                fill.color = withAlpha(synColor, 0x66)
                canvas.drawRect(x, base + sizes.aux * 0.14f, x + ww, base + sizes.aux * 0.14f + 2f, fill)
                hits.add(Hit(w, rect, kind))
            } else {
                serifPaint.color = COL_ANT
                canvas.drawText(w, x, base, serifPaint)
            }
            x += ww
            if (i < words.size - 1) {
                serifPaint.color = COL_AUX_LABEL
                canvas.drawText(comma, x, base, serifPaint)
                x += commaW + spaceW
            }
        }
        return lineTop + lineH - top
    }

    /** A wrapped flow of tappable word chips; returns height. */
    fun drawChips(canvas: Canvas, words: List<String>, kind: HitKind, left: Float, top: Float, width: Float): Float {
        serifPaint.textSize = sizes.chip
        val fm = serifPaint.fontMetrics
        val chipH = (fm.descent - fm.ascent) + CHIP_PAD_V * 2
        var x = left
        var y = top
        for (w in words) {
            val cw = serifPaint.measureText(w) + CHIP_PAD_H * 2
            val clipped = cw.coerceAtMost(width)
            if (x + clipped > left + width && x > left) { x = left; y += chipH + CHIP_GAP }
            val rect = RectF(x, y, x + clipped, y + chipH)
            val pressed = hits.size == pressedHit
            fill.color = withAlpha(accent, if (pressed) 0x55 else 0x24)
            canvas.drawRoundRect(rect, CHIP_RADIUS, CHIP_RADIUS, fill)
            stroke.strokeWidth = 2f
            stroke.color = withAlpha(accent, 0x5A)
            canvas.drawRoundRect(rect, CHIP_RADIUS, CHIP_RADIUS, stroke)
            serifPaint.color = chipText
            val label = TextUtils.ellipsize(w, serifPaint, clipped - CHIP_PAD_H * 2, TextUtils.TruncateAt.END).toString()
            canvas.drawText(label, rect.left + CHIP_PAD_H, rect.centerY() - (fm.ascent + fm.descent) / 2f, serifPaint)
            hits.add(Hit(w, RectF(rect.left - CHIP_GAP / 2f, rect.top - CHIP_GAP / 2f, rect.right + CHIP_GAP / 2f, rect.bottom + CHIP_GAP / 2f), kind))
            x += clipped + CHIP_GAP
        }
        return y + chipH - top
    }

    // ─────────────────────────────────────────────────────────────────────
    // Empty / loading / notes
    // ─────────────────────────────────────────────────────────────────────

    /**
     * A word with no entry: a plain statement, then up to five tappable
     * "Did you mean" words ([HitKind.SUGGESTION]) when there are any, or a
     * hint on what to try instead. Returns height.
     */
    fun drawNotFound(canvas: Canvas, asked: String, suggestions: List<String>, langName: String?, left: Float, top: Float, width: Float): Float {
        var y = top
        serifPaint.textSize = sizes.message
        serifPaint.color = COL_GLOSS
        val msg = if (langName == null) "No entry for “$asked”" else "No entry for “$asked” in $langName"
        val l = layout(msg, serifPaint, width, 1.25f)
        canvas.save(); canvas.translate(left, y); l.draw(canvas); canvas.restore()
        y += l.height + 18f
        if (suggestions.isNotEmpty()) {
            italicPaint.textSize = sizes.note
            italicPaint.color = COL_NOTE
            val fm = italicPaint.fontMetrics
            canvas.drawText("Did you mean", left, y - fm.ascent, italicPaint)
            y += (fm.descent - fm.ascent) + 16f
            y += drawChips(canvas, suggestions, HitKind.SUGGESTION, left, y, width)
        } else {
            val hint = if (langName == null) "Check the spelling, or try a related word."
                else "Check the spelling, or switch to another language."
            y += drawNote(canvas, hint, left, y, width)
        }
        return y - top
    }

    /** A legible line of explanatory copy (loading, "English-only", …). */
    fun drawNote(canvas: Canvas, text: String, left: Float, top: Float, width: Float, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): Float {
        sansPaint.textSize = sizes.note
        sansPaint.color = COL_NOTE
        val l = layout(text, sansPaint, width, NOTE_LINE_MULT, align = align)
        canvas.save(); canvas.translate(left, top); l.draw(canvas); canvas.restore()
        return l.height.toFloat()
    }

    /** The corpus credit (required on every dictionary screen for JMdict). */
    fun drawAttribution(canvas: Canvas, lang: String, left: Float, top: Float, width: Float, ownSenses: Int = 0, senseCount: Int = 0): Float {
        sansPaint.textSize = sizes.attrib
        sansPaint.color = COL_ATTRIB
        val line = creditLine(lang, ownSenses, senseCount)
        val l = layout(line, sansPaint, width, 1.4f)
        canvas.save(); canvas.translate(left, top + ATTRIB_PAD_T); l.draw(canvas); canvas.restore()
        return ATTRIB_PAD_T + l.height
    }

    // ─────────────────────────────────────────────────────────────────────
    // Segmented control (Define/Similar, language picker)
    // ─────────────────────────────────────────────────────────────────────

    /**
     * The app's segmented control (the Voice tab's Hold/Tap shape): one dark
     * track holding every option, the active option an inset lighter rounded
     * segment, regular-weight labels. Options share the width equally.
     * Returns each option's slice of the track.
     */
    fun drawSegments(canvas: Canvas, track: RectF, labels: List<String>, active: Int, pressed: Int = -1, font: Float = SEG_FONT, trackColor: Int = COL_SEG_TRACK): List<RectF> {
        fill.color = trackColor
        canvas.drawRoundRect(track, SEG_TRACK_RADIUS, SEG_TRACK_RADIUS, fill)
        val n = labels.size.coerceAtLeast(1)
        val w = track.width() / n
        val slices = List(labels.size) { i -> RectF(track.left + w * i, track.top, track.left + w * (i + 1), track.bottom) }
        sansPaint.textSize = font
        val fm = sansPaint.fontMetrics
        slices.forEachIndexed { i, r ->
            val inset = RectF(r.left + SEG_INSET, r.top + SEG_INSET, r.right - SEG_INSET, r.bottom - SEG_INSET)
            if (i == active) {
                fill.color = COL_SEG_ACTIVE
                canvas.drawRoundRect(inset, SEG_RADIUS, SEG_RADIUS, fill)
            } else if (i == pressed) {
                fill.color = COL_SEG_PRESSED
                canvas.drawRoundRect(inset, SEG_RADIUS, SEG_RADIUS, fill)
            }
            sansPaint.color = if (i == active) COL_SEG_ACTIVE_TEXT else COL_SEG_TEXT
            sansPaint.textAlign = Paint.Align.CENTER
            val label = TextUtils.ellipsize(labels[i], sansPaint, (r.width() - 2 * SEG_INSET).coerceAtLeast(1f), TextUtils.TruncateAt.END).toString()
            canvas.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, sansPaint)
            sansPaint.textAlign = Paint.Align.LEFT
        }
        return slices
    }

    /** Width a segmented control needs so its widest label fits with [padX]
     *  either side, every option the same width. */
    fun segmentsWidth(labels: List<String>, padX: Float, font: Float = SEG_FONT): Float {
        sansPaint.textSize = font
        val widest = labels.maxOfOrNull { sansPaint.measureText(it) } ?: 0f
        return (widest + 2 * padX + 2 * SEG_INSET) * labels.size
    }

    // ─────────────────────────────────────────────────────────────────────

    private fun layout(
        text: CharSequence, paint: TextPaint, width: Float, mult: Float,
        maxLines: Int = Int.MAX_VALUE, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout {
        val b = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.roundToInt().coerceAtLeast(1))
            .setAlignment(align).setLineSpacing(0f, mult).setIncludePad(false)
        if (maxLines != Int.MAX_VALUE) b.setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END)
        return b.build()
    }
}

/**
 * TalkBack for the controls a surface draws on its own canvas (the
 * Dictionary tab's search box and language picker, the definition sheet's
 * Define / Similar / ✕, the Tools Panel's Back and tabs, the Macros tab):
 * one virtual node per control, explore-by-touch via [onHover], and click and
 * accessibility-focus actions. The host returns this from
 * `getAccessibilityNodeProvider()` and forwards `onHoverEvent` here.
 *
 * A provider replaces a ViewGroup host's children in the accessibility tree,
 * so such a host lists its real child views in [views]; they come ahead of
 * the drawn controls.
 */
internal class DrawnControlsA11y(
    private val host: View,
    private val controls: () -> List<Control>,
    private val onClick: (Int) -> Unit,
    private val views: () -> List<View> = { emptyList() },
    /** Called when control [Int] takes accessibility focus, e.g. so a host in a scroller can bring it into view. */
    private val onFocused: (Int) -> Unit = {},
) : AccessibilityNodeProvider() {

    /** [boundsPx] is in the host's own pixel space; [selected] is null for a
     *  control with no on/off state; [visibleToUser] is false while it is
     *  scrolled out of view. */
    class Control(
        val description: String,
        val boundsPx: Rect,
        val selected: Boolean? = null,
        val visibleToUser: Boolean = true,
    )

    private var hovered = View.NO_ID
    private var focused = View.NO_ID

    /** The virtual id under the host-pixel point, or [View.NO_ID]. */
    fun idAt(x: Float, y: Float): Int {
        val i = controls().indexOfFirst { it.visibleToUser && it.boundsPx.contains(x.roundToInt(), y.roundToInt()) }
        return if (i < 0) View.NO_ID else i
    }

    /** Explore-by-touch: announce the control under a hovering finger.
     *  Returns whether one is under it, so a host can keep the event from
     *  also announcing itself. */
    fun onHover(event: MotionEvent): Boolean {
        val id = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) View.NO_ID else idAt(event.x, event.y)
        if (id == hovered) return id != View.NO_ID
        val old = hovered
        hovered = id
        if (id != View.NO_ID) send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        if (old != View.NO_ID) send(old, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        return id != View.NO_ID
    }

    internal fun hoveredForTest(): Int = hovered

    /** Sends [type] "from" virtual control [id], e.g. TYPE_VIEW_SELECTED when
     *  a picker option becomes the active one. */
    fun send(id: Int, type: Int) {
        val am = host.context.getSystemService(AccessibilityManager::class.java)
        if (am?.isEnabled != true) return
        val parent = host.parent ?: return
        val c = controls().getOrNull(id) ?: return
        val event = AccessibilityEvent.obtain(type)
        event.setSource(host, id)
        event.packageName = host.context.packageName
        event.className = Button::class.java.name
        event.contentDescription = c.description
        parent.requestSendAccessibilityEvent(host, event)
    }

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
        val all = controls()
        if (virtualViewId == View.NO_ID) {
            val info = AccessibilityNodeInfo.obtain(host)
            host.onInitializeAccessibilityNodeInfo(info)
            for (v in views()) info.addChild(v)
            for (i in all.indices) info.addChild(host, i)
            return info
        }
        val c = all.getOrNull(virtualViewId) ?: return null
        val info = AccessibilityNodeInfo.obtain(host, virtualViewId)
        info.setParent(host)
        info.packageName = host.context.packageName
        info.className = Button::class.java.name
        info.contentDescription = c.description
        info.isEnabled = true
        info.isClickable = true
        info.isVisibleToUser = c.visibleToUser
        c.selected?.let { info.isSelected = it }
        info.setBoundsInParent(c.boundsPx)
        val loc = IntArray(2)
        host.getLocationOnScreen(loc)
        info.setBoundsInScreen(Rect(c.boundsPx).apply { offset(loc[0], loc[1]) })
        info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (focused == virtualViewId) {
            info.isAccessibilityFocused = true
            info.addAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
        } else {
            info.addAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
        }
        return info
    }

    override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        if (virtualViewId == View.NO_ID) return host.performAccessibilityAction(action, arguments)
        // Focus is cleared even from a control that has since gone (nav
        // hidden, a shorter list); otherwise the id would come back still
        // marked focused and refuse to take focus again.
        if (action == AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS) {
            if (focused != virtualViewId) return false
            focused = View.NO_ID
            send(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            host.invalidate()
            return true
        }
        if (controls().getOrNull(virtualViewId) == null) return false
        return when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> {
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                onClick(virtualViewId)
                true
            }
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (focused == virtualViewId) return false
                val old = focused
                focused = virtualViewId
                if (old != View.NO_ID) send(old, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                host.invalidate()
                onFocused(virtualViewId)
                true
            }
            else -> false
        }
    }
}
