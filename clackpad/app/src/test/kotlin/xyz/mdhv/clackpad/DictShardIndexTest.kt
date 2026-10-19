package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The per-letter shard reader behind [Dict]: raw bytes, a line index, binary search. */
class DictShardIndexTest {

    private fun index(vararg rows: String, sep: String = "\n") =
        DictShardIndex.parse(rows.joinToString(sep, postfix = sep).toByteArray(Charsets.UTF_8))

    @Test
    fun `finds every row, by exact key only`() {
        val idx = index("ant\tn^one", "apple\tn^two", "apples\t=apple", "arch\tn^four")
        assertEquals(4, idx.size)
        assertEquals("n^one", idx.find("ant"))
        assertEquals("n^two", idx.find("apple"))
        assertEquals("=apple", idx.find("apples"))
        assertEquals("n^four", idx.find("arch"))
        assertNull("a prefix is not a row", idx.find("app"))
        assertNull("nor is a longer word", idx.find("applesauce"))
        assertNull(idx.find("zzz"))
        assertNull(idx.find("a"))
        assertNull(idx.find(""))
    }

    @Test
    fun `an unsorted shard is sorted on load, so a hand-edited file still answers`() {
        val idx = index("zebra\tz", "apple\ta", "mango\tm", "banana\tb")
        for ((k, v) in listOf("zebra" to "z", "apple" to "a", "mango" to "m", "banana" to "b")) assertEquals(v, idx.find(k))
        assertEquals(listOf("apple", "banana", "mango", "zebra"), idx.keys())
    }

    @Test
    fun `non-ASCII text, blank lines and a missing final newline`() {
        val idx = DictShardIndex.parse("\ncafé\tn^côté\n\nnaïve\tadj^x\nzoo\tlast".toByteArray(Charsets.UTF_8))
        assertEquals(3, idx.size)
        assertEquals("n^côté", idx.find("café"))
        assertEquals("adj^x", idx.find("naïve"))
        assertEquals("a row with no trailing newline is still found", "last", idx.find("zoo"))
    }

    @Test
    fun `control-character separators survive untouched`() {
        val payload = "n\u001Fa gloss\u001Fsyn1,syn2\u001F\u001Fan example\u0002another\u001Fa,b\u001En\u001Fsecond"
        val idx = index("word\t$payload")
        assertEquals(payload, idx.find("word"))
    }

    @Test
    fun `an empty shard finds nothing`() {
        assertNull(DictShardIndex.EMPTY.find("anything"))
        assertEquals(0, DictShardIndex.parse(ByteArray(0)).size)
    }

    @Test
    fun `a big shard is searched, not scanned`() {
        val words = (0 until 20_000).map { "w%05d".format(it) }
        val idx = DictShardIndex.parse(words.joinToString("\n") { "$it\tn^$it" }.toByteArray())
        assertEquals(20_000, idx.size)
        for (i in listOf(0, 1, 9_999, 19_999)) assertEquals("n^w%05d".format(i), idx.find("w%05d".format(i)))
        assertNull(idx.find("w20000"))
        val t0 = System.nanoTime()
        repeat(10_000) { idx.find("w%05d".format(it * 2 % 20_000)) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("10,000 lookups took $ms ms", ms < 2_000)
    }
}
