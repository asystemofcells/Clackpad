package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * Kotlin-side word completion for the native (WebView-free) keyboard.
 *
 * This is deliberately NOT the keyboard.html suggestion/autocorrect engine —
 * that one lives entirely in JS (fuzzy edit-distance correction, bigram
 * prediction, glide decoding, the vernacular store) and cannot be reached
 * without a WebView, which is the whole point of the native surface. What this
 * *is*: a real, honest prefix completer over the SAME bundled corpus the JS
 * engine loads, `assets/dict_full_en.txt` — ~119k English words in DESCENDING
 * FREQUENCY ORDER (see HorizKeebService.dictFullResponse, which serves this
 * very file to loadFullDict()). Because the file is frequency-ordered, the
 * first prefix matches found by a straight top-to-bottom scan already are the
 * best ones, so the scan early-exits after [max] hits and a common prefix costs
 * only a few thousand byte comparisons.
 *
 * Storage is the raw ASCII bytes plus two int arrays of line bounds (~2 MB
 * total) rather than 119k String objects (~7 MB) — an IME is the one process
 * that must not be the reason a phone starts killing background apps.
 * [release] drops all of it when the IME goes away.
 *
 * Everything here is pure lookup: no learning, no persistence, no network.
 */
object NativeSuggest {

    private const val ASSET = "dict_full_en.txt"
    private const val NL = '\n'.code.toByte()
    private const val CR = '\r'.code.toByte()

    @Volatile private var data: ByteArray? = null
    @Volatile private var starts: IntArray? = null
    @Volatile private var ends: IntArray? = null
    @Volatile private var count = 0
    /** Set once a load has been attempted, so a missing/corrupt asset degrades to
     *  "no suggestions" instead of re-reading a megabyte on every keystroke. */
    @Volatile private var attempted = false
    private val lock = Any()

    /** True once the corpus is in memory (i.e. [suggest] can return dictionary hits). */
    val isReady: Boolean get() = data != null

    /**
     * Load the corpus if it isn't already. Blocking and potentially ~30-60 ms on
     * first call — ALWAYS call this (or [suggest], which calls it) off the main
     * thread. Returns false if the asset is missing or unreadable; the caller
     * then simply shows no suggestions.
     */
    fun ensureLoaded(ctx: Context): Boolean {
        if (data != null) return true
        synchronized(lock) {
            if (data != null) return true
            if (attempted) return false
            attempted = true
            return runCatching {
                val bytes = ctx.applicationContext.assets.open(ASSET).use { it.readBytes() }
                // Pass 1: count the non-empty lines so the index arrays are sized
                // exactly once (119k entries — worth not growing them 17 times).
                var n = 0
                var i = 0
                while (i < bytes.size) {
                    val s = i
                    while (i < bytes.size && bytes[i] != NL) i++
                    if (trimmedEnd(bytes, s, i) > s) n++
                    i++
                }
                val st = IntArray(n)
                val en = IntArray(n)
                var k = 0
                i = 0
                while (i < bytes.size && k < n) {
                    val s = i
                    while (i < bytes.size && bytes[i] != NL) i++
                    val e = trimmedEnd(bytes, s, i)
                    if (e > s) { st[k] = s; en[k] = e; k++ }
                    i++
                }
                starts = st
                ends = en
                count = k
                data = bytes
                true
            }.getOrElse {
                data = null; starts = null; ends = null; count = 0
                false
            }
        }
    }

    /** Drop the corpus (called from the IME's onDestroy — it is a process-lifetime
     *  static otherwise, and nothing needs it once the keyboard is gone). */
    fun release() {
        synchronized(lock) {
            data = null; starts = null; ends = null; count = 0; attempted = false
        }
    }

    /** Line end with any trailing CR stripped (the asset ships LF, but a
     *  re-exported CRLF copy must not put a stray \r inside every word). */
    private fun trimmedEnd(b: ByteArray, s: Int, e: Int): Int =
        if (e > s && b[e - 1] == CR) e - 1 else e

    /**
     * Up to [max] completions of [prefix], best (most frequent) first.
     *
     * [extra] is searched ahead of the dictionary — the host passes the user's
     * own "Your words" list there so a name or a piece of jargon they added in
     * Settings outranks anything bundled. Exact matches of [prefix] itself are
     * skipped (a completion that completes nothing is a wasted slot), and
     * [matchCase] re-cases each result against [prefix] AS PASSED IN — but
     * item8-d: [prefix] arriving from either native board's own typing state
     * ([NativeKeyboardView.prefix]/[NativeLandscapeKeyboardView]'s equivalent)
     * is ALWAYS lowercase (`WordPrefixRules.append` lowercases on purpose —
     * load-bearing for item8-a's root-cause fix, see that class's kdoc), so
     * [matchCase] is a no-op on that path in practice. The host
     * (HorizKeebService.onPrefixChanged) re-cases the returned list itself,
     * from the board's separately-tracked `prefixLeadCap()` flag, BEFORE
     * handing completions to the ribbon. [matchCase] stays correct and in
     * place for any OTHER caller that passes an already-cased prefix
     * directly (e.g. the `extra`/user-words path called with real casing).
     *
     * Blocking; call off the main thread (it may trigger [ensureLoaded]).
     */
    fun suggest(ctx: Context, prefix: String, max: Int = 3, extra: List<String> = emptyList()): List<String> {
        if (prefix.isEmpty() || max <= 0) return emptyList()
        val lower = prefix.lowercase()
        val out = ArrayList<String>(max)
        fun offer(w: String) {
            if (out.size >= max) return
            if (out.any { it.equals(w, ignoreCase = true) }) return
            out.add(matchCase(prefix, w))
        }
        for (w in extra) {
            if (out.size >= max) break
            if (w.length > lower.length && w.lowercase().startsWith(lower)) offer(w)
        }
        if (out.size >= max) return out
        if (!ensureLoaded(ctx)) return out
        val d = data ?: return out
        val st = starts ?: return out
        val en = ends ?: return out
        // The bundled list is ASCII; a non-ASCII prefix simply has no hits in it
        // (and byte-comparing a UTF-16 char against it would be wrong, not slow).
        val pb = ByteArray(lower.length)
        for (i in lower.indices) {
            val c = lower[i].code
            if (c > 127) return out
            pb[i] = c.toByte()
        }
        var i = 0
        val n = count
        while (i < n && out.size < max) {
            val s = st[i]
            val e = en[i]
            if (e - s > pb.size && matches(d, s, pb)) offer(String(d, s, e - s, Charsets.UTF_8))
            i++
        }
        return out
    }

    private fun matches(d: ByteArray, s: Int, pb: ByteArray): Boolean {
        for (j in pb.indices) {
            var c = d[s + j].toInt()
            if (c in 65..90) c += 32          // ASCII-lowercase the stored byte
            if (c != pb[j].toInt()) return false
        }
        return true
    }

    /** "Lond" + "london" -> "London"; "lond" + "london" -> "london". */
    fun matchCase(typed: String, word: String): String =
        if (typed.isNotEmpty() && typed[0].isUpperCase())
            word.replaceFirstChar { it.uppercase() }
        else word

    /**
     * The user's own added words ("Your words" — the `user_words` pref, also fed
     * to keyboard.html as CFG.userWords). Stored as a free-form list, so split on
     * anything that isn't part of a word rather than assuming one separator.
     */
    fun userWords(p: SharedPreferences): List<String> {
        val raw = p.getString("user_words", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(Regex("[^\\p{L}\\p{Nd}'\\-]+"))
            .filter { it.length > 1 }
            .take(500)
    }
}
