package xyz.mdhv.clackpad

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.security.MessageDigest

/**
 * Test-side helpers for the bundled default GIFs: where the asset folder is on
 * disk (the unit-test JVM's working directory is the module, `clackpad/app`),
 * a sha256, and a tiny strict GIF container parser — header, logical screen
 * descriptor, colour tables, extension blocks, image descriptors, trailer —
 * so a test can say how many FRAMES a file really has without any imaging
 * library (and without trusting `ImageDecoder`, which Robolectric may stub).
 */
object TestGifs {

    val assetsDir: File get() = File("src/main/assets/default_gifs")

    data class Info(val signature: String, val width: Int, val height: Int, val frames: Int)

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Parses [b] as a GIF87a/GIF89a; throws [IllegalArgumentException] if it is not a complete, well-formed one. */
    fun parse(b: ByteArray): Info {
        require(b.size > 13) { "too short to be a GIF (${b.size} bytes)" }
        val sig = String(b, 0, 6, Charsets.ISO_8859_1)
        require(sig == "GIF89a" || sig == "GIF87a") { "bad signature '$sig'" }
        fun u16(at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        val w = u16(6)
        val h = u16(8)
        val screenPacked = b[10].toInt() and 0xFF
        var p = 13
        if (screenPacked and 0x80 != 0) p += 3 * (1 shl ((screenPacked and 7) + 1))

        fun skipSubBlocks() {
            while (true) {
                require(p < b.size) { "truncated inside a data sub-block chain" }
                val n = b[p++].toInt() and 0xFF
                if (n == 0) return
                p += n
                require(p <= b.size) { "sub-block runs past the end of the file" }
            }
        }

        var frames = 0
        while (true) {
            require(p < b.size) { "no trailer: the file ends mid-stream" }
            when (val tag = b[p++].toInt() and 0xFF) {
                0x3B -> {
                    require(p == b.size) { "${b.size - p} stray bytes after the trailer" }
                    require(frames > 0) { "no image data" }
                    return Info(sig, w, h, frames)
                }
                0x21 -> { p++; skipSubBlocks() } // extension: label byte, then sub-blocks
                0x2C -> {
                    require(p + 9 <= b.size) { "truncated image descriptor" }
                    val local = b[p + 8].toInt() and 0xFF
                    p += 9
                    if (local and 0x80 != 0) p += 3 * (1 shl ((local and 7) + 1))
                    p++ // LZW minimum code size
                    skipSubBlocks()
                    frames++
                }
                else -> throw IllegalArgumentException("unexpected block 0x%02x at %d".format(tag, p - 1))
            }
        }
    }

    /**
     * A context whose `filesDir` is an EMPTY folder, for building a [GifTabView] over a list of real seeded names
     * without ever decoding them: the tab's thumbnail loader looks the files up under `filesDir/gifs`, finds none and
     * answers `null` synchronously, so no `ImageDecoder` thread is started. (A native GIF decode still running on the
     * tab's worker thread when the test JVM exits aborts the whole run - "Class not found: java/nio/..." - and
     * Robolectric's native decoder cannot decode a GIF anyway.) Everything else - prefs, assets, the application
     * context - is the real thing.
     */
    class NoThumbsContext(base: Context) : ContextWrapper(base) {
        private val empty = File(base.cacheDir, "no-thumbs").apply { mkdirs() }
        override fun getFilesDir(): File = empty
    }
}
