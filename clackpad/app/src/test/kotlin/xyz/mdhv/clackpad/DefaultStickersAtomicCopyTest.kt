package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** R30 lane C: a disk-full or killed default-sticker copy must leave NO truncated file under the final name. */
class DefaultStickersAtomicCopyTest {
    private fun dir(): File = java.nio.file.Files.createTempDirectory("stk").toFile().also { it.deleteOnExit() }

    @Test fun `a complete copy lands under the final name with no scratch file left`() {
        val d = dir(); val dst = File(d, "default_a.png")
        DefaultStickers.copyAtomically({ ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }, dst)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), dst.readBytes())
        assertEquals(listOf("default_a.png"), d.list()!!.toList())
    }

    @Test fun `ENOSPC half way leaves neither a final file nor a scratch file`() {
        val d = dir(); val dst = File(d, "default_b.png")
        val full = { f: File ->
            object : OutputStream() {
                val real = f.outputStream(); var n = 0
                override fun write(b: Int) { if (++n > 2) throw IOException("No space left on device"); real.write(b) }
                override fun write(b: ByteArray, off: Int, len: Int) { for (i in 0 until len) write(b[off + i].toInt()) }
                override fun close() = real.close()
            } as OutputStream
        }
        try {
            DefaultStickers.copyAtomically({ ByteArrayInputStream(ByteArray(64) { 7 }) }, dst, full)
            fail("the disk-full error must reach the caller (it keeps the seed version unrecorded)")
        } catch (e: IOException) { assertTrue(e.message!!.contains("No space")) }
        assertFalse("no truncated sticker under the final name", dst.exists())
        assertEquals("no scratch file", emptyList<String>(), d.list()!!.toList())
    }

    @Test fun `an existing whole sticker is never replaced by a failed re-copy`() {
        val d = dir(); val dst = File(d, "default_c.png"); dst.writeBytes(byteArrayOf(9, 9, 9))
        try { DefaultStickers.copyAtomically({ throw IOException("asset missing") }, dst) } catch (_: IOException) {}
        assertArrayEquals(byteArrayOf(9, 9, 9), dst.readBytes())
    }
}
