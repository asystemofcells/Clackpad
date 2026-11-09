package xyz.mdhv.clackpad

/**
 * The `frets` suggestion surface, host side and Android-free: takes the candidates the suggestion strip already holds
 * plus the keyboard geometry and decides which fret bar each word sits on and where along it.
 *
 * AN EXTENSION ONLY CONFIGURES THIS (style, count, placement, gesture, [FretConfig]); it never supplies a word. The
 * surface exists only while an enabled extension contributes a `suggestionSurface` with surface id `frets`
 * ([ExtensionRegistry.surfaceFor]); with none configured the views hold a null [FretSurface.config] and never call
 * into this file (FretSuggestionPerfTest pins that).
 *
 * PLACEMENT RULE. Candidates are taken best first. A candidate wants to sit on the fret directly ABOVE the key of the
 * letter that follows the typed prefix inside it (`cand[prefixLen]`, e.g. typed "th", candidate "that" -> "a"): the
 * fret above the row that letter is on, centred over that key's column. Candidates are placed in order, so a better
 * word wins a contested spot. When the wanted spot is taken the word slides along its bar to the nearest free
 * stretch; when the bar has no room it is truncated with an ellipsis down to [FretLayout.minSegW]; when that still
 * does not fit (or the letter is not on any allowed bar - punctuation, accents, the rest state) it falls back to an
 * EVEN SPREAD: the widest free stretch left on any allowed bar. With [FretConfig.layout] `even` every word goes straight
 * to that even spread. Anything that fits nowhere is dropped, never overlapped.
 *
 * Work per call is bounded by [MAX_CANDIDATES] (5) x the bar count (3 per half): a handful of float compares and one
 * list of at most five [Seg]s. Nothing here runs unless the surface is configured.
 */
object FretSuggestionModel {
    const val MAX_CANDIDATES = 5
    const val ELLIPSIS = "…"

    /** Counts [assign] calls (test seam: proves the typing path never reaches here with no surface configured). */
    @Volatile var assignCalls = 0
        private set

    fun resetCountersForTest() { assignCalls = 0 }

    /** Widths in design units; implemented by the views over a Paint, and by a fixed-width fake in tests. */
    fun interface TextMetrics { fun width(text: String): Float }

    /**
     * One fret bar. [fret] is its number top to bottom (0, 1, 2) as the manifest's `placement` names it; a split
     * (landscape) board has two bars per number, one per half. [x0]..[x1] is the stretch along which labels may sit.
     */
    class Band(val fret: Int, val x0: Float, val x1: Float, val y: Float, val h: Float, val belowH: Float)

    /**
     * Geometry in design units. [letterBand]/[letterCx]: for each letter a..z (index 0..25) the band directly above
     * the row that letter is on and the key's centre x, or band -1 when the letter is not on a bar's row beneath.
     * [minSegW]: the narrowest a label may be (44 dp in design units), [padX]: side padding inside the label,
     * [gap]: the clear space kept between two labels on one bar.
     */
    class FretLayout(
        val bands: List<Band>, val letterBand: IntArray, val letterCx: FloatArray,
        val minSegW: Float, val padX: Float, val gap: Float,
    ) {
        companion object {
            fun empty() = FretLayout(emptyList(), IntArray(26) { -1 }, FloatArray(26), 0f, 0f, 0f)
        }
    }

    /** What the manifest's `suggestionSurface` entry says once the user's options are applied ([SuggestionSurfaceSpec.resolved]). */
    data class FretConfig(
        val fontSizeSp: Int = 12,
        val colorRole: String = "text",
        val maxCandidates: Int = 3,
        val placement: List<Int> = listOf(0, 1, 2),
        val gesture: String = "tap",
        val showOnLandscape: Boolean = true,
        val replaceStrip: Boolean = false,
        /** `above-next-letter` (default) or `even`: with `even` no word seeks the key it would type next. */
        val layout: String = "above-next-letter",
        /** `plate` (raised plate on the bar, default) or `text` (plain words hanging on the fret, no plate). */
        val look: String = "plate",
    ) {
        val textLook: Boolean get() = look == "text"
        val tapEnabled: Boolean get() = gesture == "tap" || gesture == "both"
        val flickEnabled: Boolean get() = gesture == "flick-up" || gesture == "both"

        companion object {
            fun of(s: SuggestionSurfaceSpec) = FretConfig(
                s.fontSizeSp, s.colorRole, s.maxCandidates.coerceIn(1, MAX_CANDIDATES), s.placement, s.gesture,
                s.showOnLandscape, s.replaceStrip, s.layout, s.look,
            )
        }
    }

    /** A placed label: candidate [cand] (index into the list given to [assign]) shown as [text] on [band] at [x], [w] wide. */
    class Seg(val cand: Int, val word: String, val text: String, val band: Int, val x: Float, val w: Float) {
        val right: Float get() = x + w
    }

    /**
     * The letter a candidate is "about" given what is typed: `cand[prefixLen]` lower-cased, or the first letter when
     * nothing is typed, or 0 when that character is not a..z.
     */
    fun nextLetter(cand: String, prefixLen: Int): Char {
        val c = cand.getOrNull(prefixLen.coerceAtLeast(0)) ?: return 0.toChar()
        val l = c.lowercaseChar()
        return if (l in 'a'..'z') l else 0.toChar()
    }

    /**
     * Assigns up to [FretConfig.maxCandidates] of [cands] (best first, the typed word itself NOT included) to bars.
     * Returns segments ordered by candidate index. [prefixLen] is how many characters are typed.
     */
    fun assign(cands: List<String>, prefixLen: Int, layout: FretLayout, cfg: FretConfig, metrics: TextMetrics): List<Seg> {
        assignCalls++
        if (cands.isEmpty() || layout.bands.isEmpty()) return emptyList()
        val want = minOf(cfg.maxCandidates.coerceIn(1, MAX_CANDIDATES), cands.size)
        val allowed = BooleanArray(layout.bands.size) { layout.bands[it].fret in cfg.placement }
        if (allowed.none { it }) return emptyList()

        val placed = ArrayList<Seg>(want)
        val deferred = IntArray(want)
        var nDef = 0
        var taken = 0
        var i = 0
        while (i < cands.size && taken < want) {
            val word = cands[i]
            if (word.isEmpty()) { i++; continue }
            taken++
            val letter = nextLetter(word, prefixLen)
            val b = if (cfg.layout != "even" && letter != 0.toChar()) layout.letterBand[letter - 'a'] else -1
            var seg: Seg? = null
            if (b >= 0 && allowed[b]) seg = fitNear(i, word, b, layout.letterCx[letter - 'a'], placed, layout, metrics)
            if (seg == null) deferred[nDef++] = i else placed += seg
            i++
        }
        // Even spread for the rest: the widest free stretch on any allowed bar, best word first.
        for (d in 0 until nDef) {
            val ci = deferred[d]
            val seg = fitWidest(ci, cands[ci], allowed, placed, layout, metrics) ?: continue
            placed += seg
        }
        placed.sortBy { it.cand }
        return placed
    }

    /** Free stretches of band [b] after [placed], as [x0,x1] pairs, left to right. */
    private fun freeStretches(b: Int, placed: List<Seg>, layout: FretLayout, out: FloatArray): Int {
        val band = layout.bands[b]
        var n = 0
        var cursor = band.x0
        // placed is small and unsorted: scan for the next occupied start repeatedly (<= 5 items).
        while (true) {
            var nextStart = Float.MAX_VALUE
            var nextEnd = 0f
            for (s in placed) if (s.band == b && s.x >= cursor - 0.001f && s.x < nextStart) { nextStart = s.x; nextEnd = s.right }
            val limit = if (nextStart == Float.MAX_VALUE) band.x1 else nextStart - layout.gap
            if (limit > cursor && n + 2 <= out.size) { out[n++] = cursor; out[n++] = limit }
            if (nextStart == Float.MAX_VALUE) break
            cursor = nextEnd + layout.gap
        }
        return n
    }

    private fun natural(word: String, metrics: TextMetrics, layout: FretLayout) =
        metrics.width(word) + 2f * layout.padX

    /** Truncates [word] with an ellipsis so the label (text + padding) is at most [maxW] wide; null when even [FretLayout.minSegW] cannot hold two letters. */
    internal fun fitText(word: String, maxW: Float, metrics: TextMetrics, layout: FretLayout): Pair<String, Float>? {
        val nat = natural(word, metrics, layout)
        if (nat <= maxW) return word to maxOf(nat, minOf(layout.minSegW, maxW))
        if (maxW < layout.minSegW - 0.001f) return null
        var n = word.length - 1
        while (n >= 2) {
            val t = word.substring(0, n) + ELLIPSIS
            if (natural(t, metrics, layout) <= maxW) return t to maxOf(natural(t, metrics, layout), minOf(layout.minSegW, maxW))
            n--
        }
        return null
    }

    private fun fitNear(cand: Int, word: String, b: Int, cx: Float, placed: List<Seg>, layout: FretLayout, metrics: TextMetrics): Seg? {
        val band = layout.bands[b]
        val stretches = FloatArray(12)
        val n = freeStretches(b, placed, layout, stretches)
        val nat = natural(word, metrics, layout)
        // Prefer the stretch holding the wanted centre, else the nearest; the label slides to stay inside it.
        var best = -1
        var bestDist = Float.MAX_VALUE
        var k = 0
        while (k < n) {
            val a = stretches[k]; val e = stretches[k + 1]
            val d = if (cx < a) a - cx else if (cx > e) cx - e else 0f
            if (d < bestDist && e - a >= layout.minSegW - 0.001f) { bestDist = d; best = k }
            k += 2
        }
        if (best < 0) return null
        val a = stretches[best]; val e = stretches[best + 1]
        val (text, w) = fitText(word, e - a, metrics, layout) ?: return null
        val wanted = cx - w / 2f
        val x = wanted.coerceIn(a, e - w)
        // A slide further than about 1.6 labels away from its key stops saying "above that letter": let the even spread
        // look for a better home on another bar instead (the word keeps its rank either way).
        if (kotlin.math.abs((x + w / 2f) - cx) > maxOf(w, nat) * 1.6f && bestDist > 0f) return null
        return Seg(cand, word, text, b, x, w)
    }

    private fun fitWidest(cand: Int, word: String, allowed: BooleanArray, placed: List<Seg>, layout: FretLayout, metrics: TextMetrics): Seg? {
        val stretches = FloatArray(12)
        var bb = -1
        var ba = 0f
        var bw = -1f
        for (b in layout.bands.indices) {
            if (!allowed[b]) continue
            val n = freeStretches(b, placed, layout, stretches)
            var k = 0
            while (k < n) {
                val w = stretches[k + 1] - stretches[k]
                if (w > bw) { bw = w; bb = b; ba = stretches[k] }
                k += 2
            }
        }
        if (bb < 0 || bw < layout.minSegW - 0.001f) return null
        val (text, w) = fitText(word, bw, metrics, layout) ?: return null
        return Seg(cand, word, text, bb, ba + (bw - w) / 2f, w)
    }

    // ── hit testing (design units). [extra] is the bounded tap zone beyond the bar (total, split above/below).

    /** The visible plate / tap zone of [s]: the bar plus [extraTotal] (the label is centred on the bar). */
    fun plateTop(layout: FretLayout, s: Seg, extraTotal: Float, up: Float = extraTotal / 2f): Float = layout.bands[s.band].y - up
    fun plateBottom(layout: FretLayout, s: Seg, extraTotal: Float): Float = layout.bands[s.band].let { it.y + it.h + extraTotal / 2f }

    /** Index into [segs] of the label whose tap zone contains (x, y), or -1. */
    fun tapHit(segs: List<Seg>, layout: FretLayout, x: Float, y: Float, extraTotal: Float, up: Float = extraTotal / 2f): Int {
        for (i in segs.indices) {
            val s = segs[i]
            if (x < s.x || x > s.right) continue
            if (y >= plateTop(layout, s, extraTotal, up) && y <= plateBottom(layout, s, extraTotal)) return i
        }
        return -1
    }

    /**
     * Index of the label a flick-up that STARTS at (x, y) belongs to: the touch began on the key row directly under the
     * bar (within its row height) and beneath the label's x span. This zone lies in the key row, which is why it is
     * allowed to be larger than the tap zone: a key tap there still types its letter unless the finger flicks up.
     */
    fun flickStartHit(segs: List<Seg>, layout: FretLayout, x: Float, y: Float): Int {
        for (i in segs.indices) {
            val s = segs[i]
            if (x < s.x || x > s.right) continue
            val b = layout.bands[s.band]
            if (y >= b.y + b.h && y <= b.y + b.h + b.belowH) return i
        }
        return -1
    }

    /** True when the finger travelled up at least [minUp] and mostly vertically (not a diagonal glide or a tap). */
    fun isFlickUp(dx: Float, dy: Float, minUp: Float): Boolean = -dy >= minUp && kotlin.math.abs(dx) <= -dy * 0.8f
}
