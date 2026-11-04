package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** A package that passed every check: the parsed manifest, every file's bytes, and the package's sha256. */
class ExtensionPackage(val manifest: ExtensionManifest, val files: Map<String, ByteArray>, val sha256: String, val sizeBytes: Int)

sealed class PackageResult {
    class Ok(val pkg: ExtensionPackage) : PackageResult()
    class Rejected(val issues: List<ExtIssue>) : PackageResult() {
        override fun toString(): String = "Rejected(" + issues.joinToString("; ") { (if (it.path.isEmpty()) "" else it.path + ": ") + it.message } + ")"
    }
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Reads a `.cpx` (a zip) and refuses anything that is not exactly a data package. Android-free; unit-tested with zip
 * bombs, traversal names, symlinks and native-code entries.
 *
 * ORDER MATTERS: everything that can be decided from the zip's central directory (entry count, declared sizes, names,
 * symlink bits, encryption, Zip64) is decided BEFORE a single byte is inflated, and inflation is then bounded by what
 * was declared and by a package-wide ceiling, so a lying header cannot make this allocate more than
 * [ExtensionLimits.MAX_UNPACKED_BYTES].
 */
object ExtensionPackageReader {
    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Long = (u16(b, o).toLong()) or (u16(b, o + 2).toLong() shl 16)

    private class Cd(val name: String, val declared: Long, val method: Int)

    fun read(bytes: ByteArray, hostVersion: Int = Int.MAX_VALUE): PackageResult {
        val bad = ArrayList<ExtIssue>()
        fun reject(msg: String): PackageResult = PackageResult.Rejected(bad + ExtIssue("", msg))
        if (bytes.size > ExtensionLimits.PACKAGE_MAX_BYTES) return reject("package is larger than 5 MB")
        if (bytes.size < 22) return reject("not a zip file")

        // --- central directory
        var eocd = -1
        var i = bytes.size - 22
        val stop = maxOf(0, bytes.size - 22 - 65535)
        while (i >= stop) { if (u32(bytes, i) == 0x06054b50L) { eocd = i; break }; i-- }
        if (eocd < 0) return reject("not a zip file")
        val total = u16(bytes, eocd + 10)
        val cdSize = u32(bytes, eocd + 12)
        val cdOff = u32(bytes, eocd + 16)
        if (total == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOff == 0xFFFFFFFFL) return reject("Zip64 packages are not accepted")
        if (total > ExtensionLimits.MAX_ENTRIES) return reject("more than ${ExtensionLimits.MAX_ENTRIES} entries")
        if (total == 0) return reject("package is empty")
        if (cdOff + cdSize > eocd.toLong()) return reject("corrupt zip directory")

        val cds = ArrayList<Cd>()
        var p = cdOff.toInt()
        var declaredTotal = 0L
        val seen = HashSet<String>()
        for (n in 0 until total) {
            if (p + 46 > bytes.size || u32(bytes, p) != 0x02014b50L) return reject("corrupt zip directory")
            val madeBy = u16(bytes, p + 4)
            val flags = u16(bytes, p + 8)
            val method = u16(bytes, p + 10)
            val uncomp = u32(bytes, p + 24)
            val nameLen = u16(bytes, p + 28)
            val extraLen = u16(bytes, p + 30)
            val commentLen = u16(bytes, p + 32)
            val ext = u32(bytes, p + 38)
            if (p + 46 + nameLen > bytes.size) return reject("corrupt zip directory")
            val name = String(bytes, p + 46, nameLen, Charsets.UTF_8)
            p += 46 + nameLen + extraLen + commentLen
            if (flags and 1 != 0) return reject("encrypted entries are not accepted")
            if (method != 0 && method != 8) return reject("\"$name\" uses an unsupported compression method")
            if ((madeBy shr 8) == 3 && ((ext shr 16) and 0xF000L) == 0xA000L) return reject("\"$name\" is a symbolic link")
            val isDir = name.endsWith("/")
            val why = nameProblem(name, isDir)
            if (why != null) return reject("\"${name.take(60)}\" $why")
            if (!seen.add(name.lowercase())) return reject("\"$name\" appears twice")
            if (uncomp > ExtensionLimits.MAX_ENTRY_BYTES) return reject("\"$name\" is larger than 5 MB unpacked")
            declaredTotal += uncomp
            if (declaredTotal > ExtensionLimits.MAX_UNPACKED_BYTES) return reject("package unpacks to more than 16 MB")
            if (!isDir) cds += Cd(name, uncomp, method)
        }

        // --- inflate, bounded by what the directory declared
        val files = LinkedHashMap<String, ByteArray>()
        var budget = ExtensionLimits.MAX_UNPACKED_BYTES.toLong()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (e.isDirectory) continue
                    val declared = cds.firstOrNull { it.name == e.name } ?: return reject("\"${e.name.take(60)}\" is not in the zip directory")
                    val cap = minOf(declared.declared, budget, ExtensionLimits.MAX_ENTRY_BYTES.toLong())
                    val out = java.io.ByteArrayOutputStream(minOf(cap, 65536L).toInt())
                    val buf = ByteArray(8192)
                    var got = 0L
                    while (true) {
                        val r = zin.read(buf)
                        if (r < 0) break
                        got += r
                        if (got > cap) return reject("\"${e.name}\" unpacks to more than its declared size")
                        out.write(buf, 0, r)
                    }
                    budget -= got
                    files[e.name] = out.toByteArray()
                }
            }
        } catch (e: ZipException) {
            return reject("corrupt zip data")
        } catch (e: java.io.IOException) {
            return reject("corrupt zip data")
        } catch (e: IllegalArgumentException) {
            return reject("corrupt zip data")   // ZipInputStream throws this for an entry name that is not valid UTF-8
        }
        if (files.keys != cds.map { it.name }.toSet()) return reject("the zip directory and its entries disagree")

        for ((name, data) in files) {
            if (looksLikeCode(data)) return reject("\"$name\" contains native or Dalvik code, which extensions may never ship")
        }

        // --- the manifest and everything it points at
        val mBytes = files["extension.json"] ?: return reject("extension.json is missing at the package root")
        val result = ExtensionManifestParser.parse(String(mBytes, Charsets.UTF_8), hostVersion)
        bad += result.issues
        val m = result.manifest
        if (m == null) return PackageResult.Rejected(bad.ifEmpty { listOf(ExtIssue("", "extension.json is invalid")) })
        for (ref in m.referencedFiles) if (ref !in files) bad += ExtIssue(ref, "is referenced by the manifest but is not in the package")
        m.icon?.let { ic ->
            val d = files[ic]
            if (d != null) {
                if (d.size > ExtensionLimits.ICON_MAX_BYTES) bad += ExtIssue("icon", "is larger than 64 KB")
                if (d.size < 8 || d[0] != 0x89.toByte() || d[1] != 'P'.code.toByte() || d[2] != 'N'.code.toByte() || d[3] != 'G'.code.toByte())
                    bad += ExtIssue("icon", "is not a PNG image")
            }
        }
        for (t in m.themes) t.file?.let { f ->
            val d = files[f] ?: return@let
            val r = runCatching { ThemeParser.parseJson(String(d, Charsets.UTF_8)) }.getOrNull()
            if (r?.pack == null) bad += ExtIssue(f, "is not a clackpad-theme/1 JSON file" + (r?.errors?.firstOrNull()?.let { ": $it" } ?: ""))
        }
        if (bad.isNotEmpty()) return PackageResult.Rejected(bad)
        return PackageResult.Ok(ExtensionPackage(m, files, sha256Hex(bytes), bytes.size))
    }

    /** Why a zip entry NAME is unacceptable, or null. Directories pass the same path rules. */
    fun nameProblem(name: String, isDir: Boolean): String? {
        val n = if (isDir) name.dropLast(1) else name
        if (n.isEmpty()) return "has an empty name"
        if (name.length > ExtensionLimits.MAX_PATH_CHARS) return "has a path longer than ${ExtensionLimits.MAX_PATH_CHARS} characters"
        if (n.startsWith("/") || n.contains('\\') || n.contains(':') || n.any { it < ' ' || it == '\u007f' || Character.getType(it) == Character.FORMAT.toInt() }) return "is not a safe relative path"   // FORMAT = bidi overrides, zero-width marks
        if (n.split('/').any { it == ".." || it == "." || it.isEmpty() }) return "uses a path traversal or empty segment"
        if (!isDir) {
            val parts = n.substringAfterLast('/').split('.').drop(1).map { it.lowercase() }
            if (parts.any { it in ExtensionLimits.FORBIDDEN_EXTENSIONS }) return "has a forbidden file type (no .dex/.so/.apk/.jar)"
        }
        return null
    }

    /** ELF, DEX, a nested zip/apk/jar: caught by content too, so renaming a payload does not hide it. */
    private fun looksLikeCode(d: ByteArray): Boolean {
        if (d.size < 4) return false
        val b0 = d[0].toInt() and 0xFF; val b1 = d[1].toInt(); val b2 = d[2].toInt(); val b3 = d[3].toInt()
        if (b0 == 0x7F && b1 == 'E'.code && b2 == 'L'.code && b3 == 'F'.code) return true
        if (b0 == 'd'.code && b1 == 'e'.code && b2 == 'x'.code && b3 == '\n'.code) return true
        if (b0 == 'P'.code && b1 == 'K'.code && b2 == 3 && b3 == 4) return true
        if (b0 == 0xCA && (d[1].toInt() and 0xFF) == 0xFE && (d[2].toInt() and 0xFF) == 0xBA && (d[3].toInt() and 0xFF) == 0xBE) return true
        return false
    }
}
