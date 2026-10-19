package xyz.mdhv.clackpad

/**
 * One per-letter dictionary shard (`assets/defs/<a-z>.txt`) held as the raw UTF-8
 * bytes it was read as, plus the offset of every line, so a lookup is a binary search
 * over those offsets and decodes only the one row it wants.
 *
 * Why not a `HashMap<String, String>` of the whole shard, which is what [Dict] used
 * to build: with every common sense, example and synonym a shard is up to ~1.3 MB and
 * ~10,000 rows, and splitting and allocating 20,000 strings to answer one question was
 * the dominant cost of a cold lookup. The bytes are read once (one allocation), the
 * line index is one pass over them, and the memory held per cached shard is the file
 * size plus 4 bytes a row.
 *
 * The shards are written sorted by the UTF-8 bytes of the headword (see
 * `scripts/build_wordnet_defs.py`). An unsorted shard is still handled: the index is
 * sorted once on load, so a hand-edited or older file never silently misses.
 */
internal class DictShardIndex private constructor(
    private val bytes: ByteArray,
    private val starts: IntArray,
) {
    /** Number of rows (headwords plus aliases). */
    val size: Int get() = starts.size

    /** The payload (everything after the tab) of the row for [key], or null. */
    fun find(key: String): String? {
        if (starts.isEmpty() || key.isEmpty()) return null
        val k = key.toByteArray(Charsets.UTF_8)
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compareKey(k, starts[mid])
            when {
                c == 0 -> return payload(starts[mid])
                c < 0 -> hi = mid - 1
                else -> lo = mid + 1
            }
        }
        return null
    }

    /** Every headword in the shard, in file order — for tests and tooling. */
    fun keys(): List<String> = starts.map { s ->
        val t = tabAt(s)
        String(bytes, s, t - s, Charsets.UTF_8)
    }

    /** Sign of (key − the row's headword), comparing unsigned bytes. */
    private fun compareKey(k: ByteArray, lineStart: Int): Int {
        var i = 0
        while (true) {
            val b = if (lineStart + i < bytes.size) bytes[lineStart + i].toInt() and 0xFF else '\n'.code
            val atEnd = b == '\t'.code || b == '\n'.code
            if (i == k.size) return if (atEnd) 0 else -1
            if (atEnd) return 1
            val kb = k[i].toInt() and 0xFF
            if (kb != b) return if (kb < b) -1 else 1
            i++
        }
    }

    /** Index of the tab ending the headword of the line at [lineStart]. */
    private fun tabAt(lineStart: Int): Int {
        var i = lineStart
        while (i < bytes.size && bytes[i] != '\t'.code.toByte() && bytes[i] != '\n'.code.toByte()) i++
        return i
    }

    private fun payload(lineStart: Int): String {
        val tab = tabAt(lineStart)
        if (tab >= bytes.size || bytes[tab] != '\t'.code.toByte()) return ""
        var end = tab + 1
        while (end < bytes.size && bytes[end] != '\n'.code.toByte()) end++
        if (end > tab + 1 && bytes[end - 1] == '\r'.code.toByte()) end--
        return String(bytes, tab + 1, end - tab - 1, Charsets.UTF_8)
    }

    companion object {
        fun parse(bytes: ByteArray): DictShardIndex {
            var lines = 0
            var atStart = true
            for (b in bytes) {
                if (atStart && b != '\n'.code.toByte()) { lines++; atStart = false }
                if (b == '\n'.code.toByte()) atStart = true
            }
            val starts = IntArray(lines)
            var n = 0
            atStart = true
            for (i in bytes.indices) {
                val b = bytes[i]
                if (atStart && b != '\n'.code.toByte()) { starts[n++] = i; atStart = false }
                if (b == '\n'.code.toByte()) atStart = true
            }
            val index = DictShardIndex(bytes, starts)
            return if (index.isSorted()) index else index.sorted()
        }

        val EMPTY = DictShardIndex(ByteArray(0), IntArray(0))
    }

    private fun isSorted(): Boolean {
        for (i in 1 until starts.size) if (compareRows(starts[i - 1], starts[i]) > 0) return false
        return true
    }

    private fun sorted(): DictShardIndex {
        val order = starts.toTypedArray()
        java.util.Arrays.sort(order) { a, b -> compareRows(a, b) }
        return DictShardIndex(bytes, order.toIntArray())
    }

    private fun compareRows(a: Int, b: Int): Int {
        var i = 0
        while (true) {
            val x = byteOrEnd(a + i)
            val y = byteOrEnd(b + i)
            val xe = x == '\t'.code || x == '\n'.code
            val ye = y == '\t'.code || y == '\n'.code
            if (xe && ye) return 0
            if (xe) return -1
            if (ye) return 1
            if (x != y) return if (x < y) -1 else 1
            i++
        }
    }

    private fun byteOrEnd(i: Int): Int = if (i < bytes.size) bytes[i].toInt() and 0xFF else '\n'.code
}
