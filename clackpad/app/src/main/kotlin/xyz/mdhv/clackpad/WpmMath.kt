package xyz.mdhv.clackpad

/**
 * The typing-speed arithmetic behind Analytics & Trends, kept free of Android so it is unit-tested directly.
 *
 * WPM here is the standard one: a "word" is five characters (a space counts), so `wpm = (chars / 5) / minutes`.
 * Two rules keep it honest on a phone, where nobody types for a whole minute without stopping:
 *
 *  - IDLE GAPS ARE NOT TYPING. A gap longer than [IDLE_CAP_MS] (2 s) between two key events adds nothing to the
 *    active time and ends the current BURST. The first key of a burst only starts the clock (it is not counted as a
 *    character), so a single stray tap never reads as an infinite speed.
 *  - CORRECTED TEXT COUNTS ONCE. A backspace takes one character back off the burst's NET total (never below zero),
 *    so a word typed wrong and fixed is counted at its final length while the time spent fixing it still counts.
 *    This is "net WPM" in the usual sense.
 *
 * Not counted: characters a suggestion tap or a glide inserted (no per-key timing - they are reported separately as
 * "keystrokes saved" and as words), pasted text, and anything typed in a private field (the collector never calls this
 * there).
 */
object WpmMath {
    /** A gap between key events longer than this is a pause, not typing. */
    const val IDLE_CAP_MS = 2_000L
    /** A burst needs this much to be eligible as the day's "best burst" (a 4-letter word is not a speed record). */
    const val MIN_BURST_CHARS = 15L
    const val MIN_BURST_MS = 3_000L
    /** A day's average needs this much typing behind it, or it is reported as "not enough to measure". */
    const val MIN_DAY_CHARS = 20L
    const val MIN_DAY_MS = 15_000L

    /** `(chars / 5) / minutes`, or null when there is too little typing behind the number to mean anything. */
    fun wpm(chars: Long, activeMs: Long, minChars: Long = MIN_DAY_CHARS, minMs: Long = MIN_DAY_MS): Double? {
        if (chars < minChars || activeMs < minMs || activeMs <= 0) return null
        return (chars / 5.0) / (activeMs / 60_000.0)
    }

    /** What a [Meter] hands over when drained. [bestWpm10] is the best burst's WPM times ten (0 = none qualified). */
    data class Sample(val chars: Long, val activeMs: Long, val bestWpm10: Long) {
        val isEmpty: Boolean get() = chars == 0L && activeMs == 0L && bestWpm10 == 0L
    }

    /**
     * The key-path accumulator. Main-thread only; every method is a handful of long additions, with no allocation,
     * no lock and no I/O, which is what lets the keyboard call it on every keystroke. Its totals leave through
     * [drain], at word boundaries and when the keyboard hides, never from the key path itself.
     */
    class Meter(private val idleCapMs: Long = IDLE_CAP_MS) {
        private var last = -1L
        private var burstChars = 0L
        private var burstMs = 0L
        private var chars = 0L
        private var ms = 0L
        private var best10 = 0L

        /** [n] characters were typed on keys at [now] (a monotonic millisecond clock). */
        fun key(now: Long, n: Int = 1) {
            if (!advance(now)) return          // first key of a burst: starts the clock, counts nothing
            burstChars += n; chars += n
        }

        /** One backspace at [now]. */
        fun backspace(now: Long) {
            if (!advance(now)) return
            if (burstChars > 0) { burstChars--; chars-- }
        }

        /** Move the clock to [now]. Returns false when this event OPENS a new burst. */
        private fun advance(now: Long): Boolean {
            val gap = if (last < 0) -1L else now - last
            last = now
            if (gap < 0 || gap > idleCapMs) { closeBurst(); return false }
            ms += gap; burstMs += gap
            return true
        }

        private fun closeBurst() {
            scoreBurst()
            burstChars = 0; burstMs = 0
        }

        private fun scoreBurst() {
            if (burstChars >= MIN_BURST_CHARS && burstMs >= MIN_BURST_MS) {
                val w10 = Math.round((burstChars / 5.0) / (burstMs / 60_000.0) * 10.0)
                if (w10 > best10) best10 = w10
            }
        }

        /** The keyboard went away: the current burst ends here (the next key opens a new one). */
        fun finish() { closeBurst(); last = -1 }

        /** Take everything accumulated since the last drain and start counting from zero. The burst in progress carries on. */
        fun drain(): Sample {
            scoreBurst()   // a burst that is still running can already be the best one; score it without ending it
            val s = Sample(chars, ms, best10)
            chars = 0; ms = 0; best10 = 0
            return s
        }
    }

    /** Trend of a series: compares the mean of the latest [window] values with the [window] before them. */
    enum class Trend { UP, DOWN, FLAT, UNKNOWN }

    /**
     * [values] oldest first, nulls = days with nothing. Needs at least two values in each window; a change under
     * [flatPct] percent reads as FLAT.
     */
    fun trend(values: List<Double?>, window: Int = 7, flatPct: Double = 3.0): Trend {
        val w = window.coerceAtLeast(1)   // a zero or negative window would make takeLast throw
        val recent = values.takeLast(w).filterNotNull()
        val before = values.dropLast(w).takeLast(w).filterNotNull()
        if (recent.size < 2 || before.size < 2) return Trend.UNKNOWN
        val a = recent.average(); val b = before.average()
        if (b <= 0) return Trend.UNKNOWN
        val pct = (a - b) / b * 100.0
        return when { pct > flatPct -> Trend.UP; pct < -flatPct -> Trend.DOWN; else -> Trend.FLAT }
    }
}
