package xyz.mdhv.clackpad

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The .cpx reader: zip bombs, traversal, symlinks, native code, oversize, and the manifest's references. */
class ExtensionPackageTest {

    private fun rejected(bytes: ByteArray, vararg fragments: String) {
        val r = ExtensionPackageReader.read(bytes, 100)
        assertTrue("expected rejection", r is PackageResult.Rejected)
        val text = (r as PackageResult.Rejected).issues.joinToString(" | ")
        for (f in fragments) assertTrue("'$f' not in: $text", text.contains(f))
    }

    private val good = ExtTestKit.packageBytes()

    @Test fun `a good package is read with its hash and files`() {
        val pkg = ExtTestKit.readOk(good)
        assertEquals("com.example.full", pkg.manifest.id)
        assertEquals(sha256Hex(good), pkg.sha256)
        assertTrue(pkg.files.keys.containsAll(listOf("extension.json", "icon.png", "themes/dusk.json", "pages/a.html")))
    }

    @Test fun `sdk starter packs and reads`() {
        val dir = java.io.File("../extensions-sdk/templates/hello")
        val files = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes() }
        val pkg = ExtTestKit.readOk(ExtTestKit.zip(*files.map { it.key to it.value }.toTypedArray()))
        assertEquals("com.example.hello", pkg.manifest.id)
    }

    @Test fun `not a zip and too big and empty`() {
        rejected("hello".toByteArray(), "not a zip")
        rejected(ByteArray(100), "not a zip")
        rejected(ByteArray(ExtensionLimits.PACKAGE_MAX_BYTES + 1), "larger than 5 MB")
        rejected(ExtTestKit.rawZip(emptyList()), "empty")
    }

    @Test fun `too many entries is refused before inflating`() {
        val many = (0..ExtensionLimits.MAX_ENTRIES).map { "f$it.txt" to ByteArray(1) }.toTypedArray()
        rejected(ExtTestKit.zip(*many), "more than 200 entries")
    }

    @Test fun `zip bomb by declared size`() {
        // 4 x 5 MB of zeros compress to a few KB; the directory declares 20 MB unpacked.
        val zeros = ByteArray(5 * 1024 * 1024)
        val bytes = ExtTestKit.zip("extension.json" to ExtTestKit.fullManifest().toString().toByteArray(), "a.bin" to zeros, "b.bin" to zeros, "c.bin" to zeros, "d.bin" to zeros)
        assertTrue("fixture should be small", bytes.size < 200_000)
        rejected(bytes, "more than 16 MB")
    }

    @Test fun `one entry over 5 MB`() {
        val big = ByteArray(6 * 1024 * 1024)
        rejected(ExtTestKit.zip("extension.json" to ByteArray(2), "big.txt" to big), "larger than 5 MB unpacked")
    }

    @Test fun `zip bomb with a lying header`() {
        // Declares 10 bytes, inflates to 1 MB: caught while inflating, never buffered.
        val data = ByteArray(1024 * 1024)
        rejected(ExtTestKit.rawZip(listOf(ExtTestKit.RawEntry("extension.json", data, declaredSize = 10, deflate = true))), "more than its declared size")
    }

    @Test fun `path traversal and unsafe names`() {
        for (name in listOf("../evil.txt", "a/../../evil.txt", "/abs.txt", "C:/x.txt", "a\\b.txt", "a/./b.txt", "a//b.txt", "x".repeat(200) + ".txt", "tab\tname.txt"))
        {
            val r = ExtensionPackageReader.read(ExtTestKit.rawZip(listOf(ExtTestKit.RawEntry(name, ByteArray(1)))), 100)
            assertTrue(name, r is PackageResult.Rejected)
            val t = (r as PackageResult.Rejected).issues.joinToString()
            assertTrue(t, listOf("safe relative path", "traversal", "longer than", "empty segment").any { t.contains(it) })
        }
    }

    @Test fun `symlinks are refused`() {
        rejected(ExtTestKit.rawZip(listOf(ExtTestKit.RawEntry("link", "/etc/passwd".toByteArray(), unixMode = 0xA1FF))), "symbolic link")
    }

    @Test fun `native and dalvik code is refused by name and by content`() {
        for (n in listOf("classes.dex", "lib/arm64/x.so", "a.apk", "x.jar", "Foo.class", "x.DEX", "libx.so.1", "a.dex.txt"))
            rejected(ExtTestKit.packageBytes(extra = mapOf(n to ByteArray(4))), "forbidden file type")
        rejected(ExtTestKit.packageBytes(extra = mapOf("notes.txt" to byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2))), "native or Dalvik")
        rejected(ExtTestKit.packageBytes(extra = mapOf("notes.txt" to "dex\n035\u0000".toByteArray())), "native or Dalvik")
        rejected(ExtTestKit.packageBytes(extra = mapOf("inner.dat" to ExtTestKit.zip("a" to ByteArray(1)))), "native or Dalvik")
    }

    @Test fun `duplicate names`() {
        rejected(ExtTestKit.rawZip(listOf(ExtTestKit.RawEntry("a.txt", ByteArray(1)), ExtTestKit.RawEntry("A.TXT", ByteArray(1)))), "appears twice")
    }

    @Test fun `manifest problems`() {
        rejected(ExtTestKit.zip("readme.txt" to ByteArray(1)), "extension.json is missing")
        rejected(ExtTestKit.zip("extension.json" to "{bad".toByteArray()), "not valid JSON")
        // a nested manifest does not count
        rejected(ExtTestKit.zip("sub/extension.json" to ExtTestKit.fullManifest().toString().toByteArray()), "extension.json is missing")
        val m = ExtTestKit.fullManifest(); m.put("minClackpad", 999)
        rejected(ExtTestKit.packageBytes(m), "needs Clackpad build 999")
    }

    @Test fun `referenced files must exist and be what they claim`() {
        val m = ExtTestKit.fullManifest()
        rejected(ExtTestKit.zip("extension.json" to m.toString().toByteArray()), "referenced by the manifest")
        rejected(ExtTestKit.packageBytes(m, mapOf("icon.png" to "not a png at all".toByteArray())), "not a PNG")
        rejected(ExtTestKit.packageBytes(m, mapOf("icon.png" to ExtTestKit.PNG + ByteArray(70_000))), "larger than 64 KB")
        rejected(ExtTestKit.packageBytes(m, mapOf("themes/dusk.json" to """{"format":"nope"}""".toByteArray())), "clackpad-theme/1")
    }

    @Test fun `directories are allowed`() {
        val bytes = ExtTestKit.rawZip(listOf(ExtTestKit.RawEntry("pages/", ByteArray(0), unixMode = 0x41ED)) +
            ExtTestKit.readOk(good).files.map { ExtTestKit.RawEntry(it.key, it.value) })
        assertEquals("com.example.full", ExtTestKit.readOk(bytes).manifest.id)
    }

    @Test fun `name rules are reusable`() {
        assertEquals(null, ExtensionPackageReader.nameProblem("pages/a.html", false))
        assertTrue(ExtensionPackageReader.nameProblem("../a", false) != null)
        assertTrue(JSONObject(String(ExtTestKit.readOk(good).files["extension.json"]!!)).has("contributes"))
    }
}
