package xyz.mdhv.clackpad

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * CLACKPAD EXTENSIONS: catalog icons. Android-free; the bitmap decode lives in the screen.
 *
 * WHEN IT RUNS: only while Extensions > Browse (or a catalog detail) is on screen, for the entries shown there.
 * Never in the background, never at install. Nothing is sent but a plain GET through the same [ExtTransport] as the
 * catalog itself, so the audited network surface does not grow.
 *
 * RULES (all enforced here, all unit-tested):
 *  - https only, and the icon's host must EQUAL the host of the catalog source the user chose, redirects included
 *    (a catalog cannot make the phone contact any other server);
 *  - at most [MAX_BYTES] (64 KB), PNG only (magic bytes and an IHDR), at most [MAX_DIM] x [MAX_DIM] px;
 *  - the validated bytes are cached in cacheDir/ext-icons, keyed by the sha256 of the URL, so reopening Browse makes
 *    no repeat request; a failure is remembered for this screen's lifetime and shows the neutral placeholder.
 * Screenshots are never fetched.
 */
class CatalogIcons(cacheDir: File, private val transport: ExtTransport) {

    companion object {
        const val MAX_BYTES = 64 * 1024
        const val MAX_DIM = 256
        const val CACHE_DIR = "ext-icons"
        private const val MAX_CACHED = 200
        private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /** The host the icon may come from: it must equal the catalog source's host (case-insensitive), both https. */
        fun allowed(iconUrl: String, catalogUrl: String): Boolean {
            val i = ExtensionHttp.parseHttps(iconUrl) ?: return false
            val c = ExtensionHttp.parseHttps(catalogUrl) ?: return false
            return i.host.equals(c.host, ignoreCase = true)
        }

        /** Width and height from a PNG's IHDR, or null when [b] is not a PNG, is over [MAX_BYTES], or is over [MAX_DIM] px. */
        fun pngSize(b: ByteArray): Pair<Int, Int>? {
            if (b.size < 33 || b.size > MAX_BYTES) return null
            for (i in PNG_MAGIC.indices) if (b[i] != PNG_MAGIC[i]) return null
            if (b[12] != 'I'.code.toByte() || b[13] != 'H'.code.toByte() || b[14] != 'D'.code.toByte() || b[15] != 'R'.code.toByte()) return null
            fun be(o: Int) = ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
            val w = be(16); val h = be(20)
            if (w < 1 || h < 1 || w > MAX_DIM || h > MAX_DIM) return null
            return w.toInt() to h.toInt()
        }

        /** Power-of-two BitmapFactory sample size so the decoded bitmap is not much larger than [targetPx]. */
        fun sampleSize(w: Int, h: Int, targetPx: Int): Int {
            var s = 1
            if (targetPx <= 0) return 1
            val t = targetPx
            while (w / (s * 2) >= t && h / (s * 2) >= t) s *= 2
            return s
        }
    }

    private val dir = File(cacheDir, CACHE_DIR)
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun cacheFile(url: String) = File(dir, sha256Hex(url.toByteArray(Charsets.UTF_8)) + ".png")

    /** The validated PNG bytes for [iconUrl], from the cache or (once) the catalog's own host; null for anything else. */
    fun load(iconUrl: String, catalogUrl: String): ByteArray? {
        if (!allowed(iconUrl, catalogUrl) || iconUrl in failed) return null
        return try {
            val f = cacheFile(iconUrl)
            if (f.isFile) {
                val cached = runCatching { f.readBytes() }.getOrNull()
                if (cached != null && pngSize(cached) != null) return cached
                f.delete()
            }
            val host = ExtensionHttp.parseHttps(catalogUrl)!!.host.lowercase()
            val r = transport.getFromHosts(iconUrl, MAX_BYTES, setOf(host))
            val bytes = (r as? TransportResult.Ok)?.bytes
            if (bytes == null || pngSize(bytes) == null) { failed += iconUrl; return null }
            store(f, bytes)
            bytes
        } catch (e: Exception) { failed += iconUrl; null }
    }

    private fun store(f: File, bytes: ByteArray) {
        runCatching {
            dir.mkdirs()
            val files = dir.listFiles()
            if (files != null && files.size >= MAX_CACHED) files.sortedBy { it.lastModified() }.take(files.size - MAX_CACHED + 1).forEach { it.delete() }
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) tmp.delete()
        }
    }
}
