package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rebrand guard: the maker's old address (mdhv.xyz) must not come back into anything a user
 * can see or follow: Kotlin string literals, resources, bundled assets, the Studio pages, the
 * store/privacy docs. Plain file scans, no Android needed.
 *
 * The Android identity is the opposite: `xyz.mdhv.clackpad` (applicationId, namespace, FileProvider
 * authority, package directories) must NOT change, and a second test pins that. The few documents
 * that record history (signing certificate subject, merge handoffs) are allowlisted by name.
 */
class BrandingGuardTest {

    private val root: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "NOTICE.md").isFile) dir = dir.parentFile
        requireNotNull(dir) { "repo root not found" }
    }

    /** Files that deliberately keep the old name, each for a stated reason (see docs/BRANDING.md). */
    private val allowlist = setOf(
        "MERGE-HANDOFF.md",             // records the signing certificate subject, O=mdhv.xyz
        "HANDOFF-PR7.md",               // same
        "docs/ARCHITECTURE_NOTES.md",   // historical brief-vs-reality table
        "docs/BRANDING.md",             // documents what changed
    )

    private val textExt = setOf("kt", "kts", "xml", "html", "json", "txt", "md", "js", "mjs", "sh", "yml", "properties")

    private fun scan(vararg rels: String): List<String> {
        val hits = mutableListOf<String>()
        fun visit(f: File) {
            if (f.isDirectory) { f.listFiles()?.sortedBy { it.name }?.forEach(::visit); return }
            if (f.extension !in textExt || f.length() > 3_000_000) return
            val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
            if (rel in allowlist) return
            f.readLines().forEachIndexed { i, line ->
                if (line.contains("mdhv.xyz", ignoreCase = true)) hits += "$rel:${i + 1}: ${line.trim().take(100)}"
            }
        }
        rels.map { File(root, it) }.filter { it.exists() }.forEach(::visit)
        return hits
    }

    @Test fun `no shipped source, resource or asset mentions mdhv xyz`() {
        val hits = scan(
            "clackpad/app/src/main/kotlin", "clackpad/app/src/main/res", "clackpad/app/src/main/assets",
            "clackpad/app/src/main/AndroidManifest.xml", "web-config", "scripts/refresh_suite.mjs",
        )
        assertTrue("old address still present:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test fun `no store, privacy or project doc points at mdhv xyz`() {
        val hits = scan("NOTICE.md", "README.md", "SCOPE.md", "STATE.md", "clackpad/LAUNCH.md",
            "clackpad/FEATURES.md", "clackpad/README.md", "docs")
        assertTrue("old address still present:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test fun `the Android identity is untouched`() {
        val gradle = File(root, "clackpad/app/build.gradle.kts").readText()
        assertTrue(gradle.contains("namespace = \"xyz.mdhv.clackpad\""))
        assertTrue(gradle.contains("applicationId = \"xyz.mdhv.clackpad\""))
        assertTrue(File(root, "clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt").isFile)
    }

    @Test fun `the house links all point at asystemofcells com`() {
        for (u in listOf(HouseBrand.SITE, HouseBrand.CLACKPAD_URL, HouseBrand.ABOUT_URL, HouseBrand.PRIVACY_URL, HouseBrand.TERMS_URL, HouseBrand.CONTACT_URL)) {
            assertTrue(u, u == "https://asystemofcells.com" || u.startsWith("https://asystemofcells.com/"))
        }
        assertTrue(HouseBrand.SUPPORT_EMAIL.endsWith("@asystemofcells.com"))
        assertEquals("asystemofcells", HouseBrand.NAME)
    }
}
