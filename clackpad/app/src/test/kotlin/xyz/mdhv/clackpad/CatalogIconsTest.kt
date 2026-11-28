package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CatalogIconsTest {
    private val catalog = "https://raw.githubusercontent.com/o/r/main/index.json"
    private val iconUrl = "https://raw.githubusercontent.com/o/r/main/x/icon.png"
    private lateinit var cache: File

    @Before fun setUp() { cache = ExtTestKit.tmp() }
    @After fun tearDown() { cache.deleteRecursively() }

    internal fun png(w: Int, h: Int): ByteArray {
        // a real, valid RGBA PNG written by hand (the unit-test classpath has no java.awt)
        val raw = ByteArrayOutputStream()
        for (y in 0 until h) { raw.write(0); for (x in 0 until w) { raw.write(0x33); raw.write(0x66); raw.write(0xCC); raw.write(0xFF) } }
        val z = java.util.zip.Deflater().also { it.setInput(raw.toByteArray()); it.finish() }
        val comp = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (!z.finished()) comp.write(buf, 0, z.deflate(buf))
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val len = java.nio.ByteBuffer.allocate(4).putInt(data.size).array(); out.write(len)
            val td = type.toByteArray() + data; out.write(td)
            val crc = java.util.zip.CRC32().also { it.update(td) }.value
            out.write(java.nio.ByteBuffer.allocate(4).putInt(crc.toInt()).array())
        }
        chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(6).put(0).put(0).put(0).array())
        chunk("IDAT", comp.toByteArray()); chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private class Fake(val reply: (String) -> TransportResult) : ExtTransport {
        val calls = ArrayList<String>()
        val hosts = ArrayList<Set<String>>()
        override fun get(url: String, maxBytes: Int, onProgress: (Long) -> Unit): TransportResult { calls += url; return reply(url) }
        override fun getFromHosts(url: String, maxBytes: Int, hosts: Set<String>): TransportResult { calls += url; this.hosts += hosts; return reply(url) }
    }

    @Test fun `a valid png from the catalog host loads`() {
        val bytes = png(64, 64)
        val t = Fake { TransportResult.Ok(bytes) }
        val got = CatalogIcons(cache, t).load(iconUrl, catalog)
        assertArrayEquals(bytes, got)
        assertEquals(listOf(iconUrl), t.calls)
        assertEquals("redirects are confined to the catalog host", listOf(setOf("raw.githubusercontent.com")), t.hosts)
    }

    @Test fun `a second load is served from the cache with zero transport calls`() {
        val bytes = png(32, 32)
        val t = Fake { TransportResult.Ok(bytes) }
        CatalogIcons(cache, t).load(iconUrl, catalog)
        val t2 = Fake { throw AssertionError("must not be called") }
        val again = CatalogIcons(cache, t2).load(iconUrl, catalog)     // a new loader, as after reopening Browse
        assertArrayEquals(bytes, again)
        assertTrue(t2.calls.isEmpty())
        val f = File(cache, "ext-icons/" + sha256Hex(iconUrl.toByteArray()) + ".png")
        assertTrue("cache key is the sha256 of the url", f.isFile)
    }

    @Test fun `a host other than the catalog's is refused without any request`() {
        val t = Fake { TransportResult.Ok(png(8, 8)) }
        val c = CatalogIcons(cache, t)
        assertNull(c.load("https://evil.example.com/icon.png", catalog))
        assertNull(c.load("https://raw.githubusercontent.com.evil.example/icon.png", catalog))
        assertNull(c.load("https://cdn.raw.githubusercontent.com/icon.png", catalog))
        assertNull(c.load("http://raw.githubusercontent.com/o/r/main/x/icon.png", catalog))
        assertNull(c.load("https://user:pw@raw.githubusercontent.com/icon.png", catalog))
        assertTrue(t.calls.isEmpty())
        assertTrue(CatalogIcons.allowed("https://RAW.githubusercontent.com/a.png", catalog))
    }

    @Test fun `an icon on a catalog the user moved elsewhere must follow that catalog's host`() {
        val t = Fake { TransportResult.Ok(png(8, 8)) }
        assertNull(CatalogIcons(cache, t).load(iconUrl, "https://example.org/index.json"))
        assertTrue(t.calls.isEmpty())
    }

    @Test fun `more than 64 KB is refused`() {
        val big = png(16, 16).copyOf(CatalogIcons.MAX_BYTES + 1)
        val t = Fake { TransportResult.Ok(big) }
        assertNull(CatalogIcons(cache, t).load(iconUrl, catalog))
        assertFalse(File(cache, "ext-icons").exists() && File(cache, "ext-icons").listFiles()!!.isNotEmpty())
        assertEquals(CatalogIcons.MAX_BYTES, 64 * 1024)
    }

    @Test fun `a transport size failure and any other failure give null and never throw`() {
        for (r in listOf<(String) -> TransportResult>({ TransportResult.Failure(TransportResult.Kind.TOO_LARGE) }, { TransportResult.Failure(TransportResult.Kind.HTTP, 404) },
            { TransportResult.Failure(TransportResult.Kind.NO_NETWORK) }, { throw IllegalStateException("boom") })) {
            assertNull(CatalogIcons(cache, Fake(r)).load(iconUrl, catalog))
        }
    }

    @Test fun `only png passes`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(60)
        val gif = "GIF89a".toByteArray() + ByteArray(60)
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='8' height='8'/>".toByteArray()
        for (b in listOf(jpeg, gif, svg, ByteArray(0), "not an image at all, just text padding.....".toByteArray())) {
            assertNull(CatalogIcons.pngSize(b))
            assertNull(CatalogIcons(cache, Fake { TransportResult.Ok(b) }).load(iconUrl, catalog))
        }
        assertEquals(8 to 8, CatalogIcons.pngSize(png(8, 8)))
    }

    @Test fun `dimensions over 256 px are refused, 256 is fine`() {
        assertNotNull(CatalogIcons(cache, Fake { TransportResult.Ok(png(256, 256)) }).load(iconUrl, catalog))
        for ((w, h) in listOf(257 to 16, 16 to 257, 512 to 512, 300 to 300)) {
            val b = png(w, h)
            assertTrue(b.size < CatalogIcons.MAX_BYTES)
            assertNull("$w x $h", CatalogIcons.pngSize(b))
            assertNull(CatalogIcons(ExtTestKit.tmp(), Fake { TransportResult.Ok(b) }).load(iconUrl, catalog))
        }
    }

    @Test fun `a corrupt cache entry is discarded and fetched again`() {
        val t0 = Fake { TransportResult.Ok(png(8, 8)) }
        CatalogIcons(cache, t0).load(iconUrl, catalog)
        File(cache, "ext-icons/" + sha256Hex(iconUrl.toByteArray()) + ".png").writeText("garbage")
        val t = Fake { TransportResult.Ok(png(8, 8)) }
        assertNotNull(CatalogIcons(cache, t).load(iconUrl, catalog))
        assertEquals(1, t.calls.size)
    }

    @Test fun `a failure is not retried by the same loader`() {
        val t = Fake { TransportResult.Failure(TransportResult.Kind.HTTP, 500) }
        val c = CatalogIcons(cache, t)
        assertNull(c.load(iconUrl, catalog)); assertNull(c.load(iconUrl, catalog))
        assertEquals(1, t.calls.size)
    }

    @Test fun `sample size downsamples to about the view size`() {
        assertEquals(1, CatalogIcons.sampleSize(64, 64, 72))
        assertEquals(2, CatalogIcons.sampleSize(256, 256, 100))
        assertEquals(4, CatalogIcons.sampleSize(256, 256, 64))
        assertEquals(1, CatalogIcons.sampleSize(256, 256, 0))
    }
}
