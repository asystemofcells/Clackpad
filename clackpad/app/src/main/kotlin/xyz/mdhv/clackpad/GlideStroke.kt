package xyz.mdhv.clackpad

/** The width and height of one letter key, design units. */
data class GlideKeySize(val w: Double, val h: Double)

/**
 * glide-wire: everything a board hands the engine for one finished glide stroke
 * ([NativeKeyboardListener.onGlideStroke]). Coordinates are DESIGN units.
 *
 *  - [visited]: the collapsed key labels the capture walked (the legacy [GlideDecoder] needs them).
 *  - [path]: the raw finger samples, every one of them (history included).
 *  - [times]: ms since the stroke's first sample, one per [path] point (MotionEvent event times), or
 *    null when the caller has none. [GlideBeamDecoder] reads dwell cues from them.
 *  - [centers]: LETTER-key centres keyed by lower-case label, in the board's key order.
 *  - [keyWidth]: the width of a letter key on THIS layout (a custom grid's column width, a lattice's pitch).
 *  - [keySizes]: each letter key's own size.
 */
class GlideStroke(
    val visited: List<String>,
    val path: List<GlidePoint>,
    val times: LongArray?,
    val centers: Map<Char, GlidePoint>,
    val keyWidth: Double,
    val keySizes: Map<Char, GlideKeySize> = emptyMap(),
) {
    /** [times] when it lines up with [path], else null. */
    fun alignedTimes(): LongArray? = times?.takeIf { it.size == path.size }

    /** glide-fix — the distance between letter rows, design units: the median gap between successive rows of
     *  [centers] (centres within 0.3 key widths of each other vertically count as one row). NaN when the board has
     *  fewer than two rows. The Key Height pref and the landscape board change it relative to [keyWidth], and
     *  [GlideBeamDecoder] rescales y by it. */
    fun rowPitch(): Double = rowPitchOf(centers.values, keyWidth)

    companion object {
        fun rowPitchOf(centers: Collection<GlidePoint>, keyWidth: Double): Double {
            if (centers.size < 2 || !(keyWidth > 0.0)) return Double.NaN
            val ys = centers.map { it.y }.filter { !it.isNaN() }.sorted()
            val rows = ArrayList<Double>()
            var sum = 0.0; var cnt = 0; var last = Double.NaN
            for (y in ys) {
                if (cnt > 0 && y - last > 0.3 * keyWidth) { rows.add(sum / cnt); sum = 0.0; cnt = 0 }
                sum += y; cnt++; last = y
            }
            if (cnt > 0) rows.add(sum / cnt)
            if (rows.size < 2) return Double.NaN
            val gaps = (1 until rows.size).map { rows[it] - rows[it - 1] }.sorted()
            return gaps[gaps.size / 2]
        }

        /** The typical (median) letter-key width of [sizes], or [fallback] when there are none. */
        fun letterKeyWidth(sizes: Collection<GlideKeySize>, fallback: Double): Double {
            if (sizes.isEmpty()) return fallback
            val ws = sizes.map { it.w }.filter { it > 0.0 }.sorted()
            return if (ws.isEmpty()) fallback else ws[ws.size / 2]
        }
    }
}

/**
 * glide-wire: the boards' sample-time log for the stroke in flight, kept in step with their GlidePoint
 * path (one time per path point; [add] is called exactly where the path grows). Primitive storage, so a
 * long stroke allocates nothing per sample.
 */
class GlideTimeLog {
    private var a = LongArray(256)
    var size = 0
        private set

    fun clear() { size = 0 }

    fun add(t: Long) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = t
    }

    /** The times relative to the first one, or null when they do not line up with a path of [pathSize] points. */
    fun relative(pathSize: Int): LongArray? {
        if (size != pathSize || size == 0) return null
        val t0 = a[0]
        return LongArray(size) { a[it] - t0 }
    }
}

/**
 * glide-wire: the production decode for one stroke. [GlideBeamDecoder] is the default; the legacy
 * [GlideDecoder] (passed in as [legacy], so the caller keeps its cached tables) runs instead when the user
 * forces it, when there is no lexicon yet, or when the beam decoder throws or finds nothing.
 *
 * One instance per engine. The beam decoder's scratch tables are not thread-safe, so decodes are
 * serialised on this object; the lexicon itself is shared and read-only. The cached beam decoder is dropped
 * whenever a stroke arrives with a different lexicon or none (dictionary changed, lexicon not built yet,
 * legacy forced), so this object never keeps a superseded lexicon (a whole-dictionary trie) alive.
 */
class GlideDecodeRouter {
    private var beam: GlideBeamDecoder? = null

    /** Which decoder produced the last result: "beam", "legacy" or "none" (for tests and the bench). */
    @Volatile var lastSource: String = "none"
        private set

    /** The beam decoder's raw result for the stroke: up to [maxOut] words, best first. Throws what it throws. */
    fun decodeBeam(stroke: GlideStroke, lexicon: GlideLexicon, ctx: IntArray?, maxOut: Int = MAX_OUT): List<String> =
        synchronized(this) {
            val d = beam?.takeIf { it.lex === lexicon } ?: run { beam = null; GlideBeamDecoder(lexicon).also { beam = it } }
            val n = stroke.path.size
            val xs = DoubleArray(n) { stroke.path[it].x }
            val ys = DoubleArray(n) { stroke.path[it].y }
            d.decodeScored(xs, ys, stroke.alignedTimes(), n, stroke.centers, stroke.keyWidth, ctx, maxOut, stroke.rowPitch()).map { it.word }
        }

    fun decode(
        stroke: GlideStroke,
        lexicon: GlideLexicon?,
        ctx: IntArray?,
        forceLegacy: Boolean,
        legacy: (GlideStroke) -> List<String>,
    ): List<String> {
        if (forceLegacy || lexicon == null) synchronized(this) { beam = null }
        if (!forceLegacy && lexicon != null) {
            // every Throwable, like the legacy branch below: an Error escaping here would reach the suggestion
            // executor's default handler and kill the IME process
            val out = runCatching { decodeBeam(stroke, lexicon, ctx) }.getOrDefault(emptyList())
            if (out.isNotEmpty()) { lastSource = "beam"; return out }
        }
        val out = runCatching { legacy(stroke) }.getOrDefault(emptyList())
        lastSource = if (out.isEmpty()) "none" else "legacy"
        return out
    }

    /** The lexicon the cached beam decoder holds, or null. Tests only. */
    internal fun heldLexiconForTest(): GlideLexicon? = synchronized(this) { beam?.lex }

    companion object {
        /** As many as the alternatives ribbon can use. */
        const val MAX_OUT = 4
    }
}
