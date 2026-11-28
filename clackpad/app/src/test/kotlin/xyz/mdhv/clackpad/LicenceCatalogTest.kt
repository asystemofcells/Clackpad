package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Guards the compact Licences list against dropping a notice or drifting from NOTICE.md, the
 * legal source: every row has a licence tag and a non-empty full text, the full text carries the
 * component's copyright line, and NOTICE.md lists the component's id and carries the same line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LicenceCatalogTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    /** Collapses whitespace so a line wrapped differently in prose and in the asset still matches. */
    private fun norm(s: String) = s.replace(Regex("""\s+"""), " ").replace("*", "").trim()

    private val notice: String by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "NOTICE.md").isFile) dir = dir.parentFile
        File(requireNotNull(dir) { "NOTICE.md not found above ${File("").absolutePath}" }, "NOTICE.md").readText()
    }

    @Test fun `every component has a name, a licence tag and a one-line purpose`() {
        for (c in LicenceCatalog.all) {
            assertTrue("${c.id}: name", c.name.isNotBlank())
            assertTrue("${c.id}: licence tag", c.tag.isNotBlank())
            assertTrue("${c.id}: tag short enough for a chip", c.tag.length <= 20)
            assertTrue("${c.id}: what for", c.whatFor.isNotBlank())
            assertTrue("${c.id}: one line", '\n' !in c.whatFor && c.whatFor.length <= 70)
        }
    }

    @Test fun `ids are unique`() {
        assertEquals(LicenceCatalog.all.size, LicenceCatalog.all.map { it.id }.toSet().size)
    }

    @Test fun `every component's full text loads, is not a stub, and carries its copyright line`() {
        for (c in LicenceCatalog.all) {
            val full = LicenceCatalog.fullText(ctx, c)
            assertTrue("${c.id}: full text empty (${c.textAsset})", full.isNotEmpty())
            assertTrue("${c.id}: full text is a stub (${full.length} chars)", full.length >= 80)
            assertTrue("${c.id}: '${c.copyright}' missing from ${c.textAsset}", norm(c.copyright) in norm(full))
        }
    }

    @Test fun `NOTICE md lists every component id and carries every copyright line`() {
        val n = norm(notice)
        for (c in LicenceCatalog.all) {
            assertTrue("${c.id}: not in NOTICE.md's component index", "`${c.id}`" in notice)
            assertTrue("${c.id}: '${c.copyright}' missing from NOTICE.md", norm(c.copyright) in n)
        }
    }

    @Test fun `NOTICE md's component index has no id the app does not list`() {
        val indexIds = Regex("""^\| `([a-z0-9-]+)` \|""", RegexOption.MULTILINE).findAll(notice).map { it.groupValues[1] }.toSet()
        assertEquals(LicenceCatalog.all.map { it.id }.toSet(), indexIds)
    }

    @Test fun `no required notice was dropped in the rework`() {
        // The inventory of the old inline screen and NOTICE.md, each still reachable from the list.
        val required = setOf(
            "wordnet", "wordfreq", "ngram-corpora", "jmdict", "cc-cedict", "kanjivg", "wiktextract",
            "noto-sans", "inter", "antv-g6", "fsrs", "llama-cpp", "models", "mlkit",
            "stickers", "default-gifs", "streamline", "lucide",
        )
        assertTrue(LicenceCatalog.all.map { it.id }.containsAll(required))
    }

    @Test fun `the groups are the six the screen shows, in order, all used`() {
        assertEquals(
            listOf("Dictionary data", "Fonts", "Graph", "AI models", "Stickers & art", "Code"),
            LicenceGroup.values().map { it.title },
        )
        assertTrue(LicenceGroup.values().all { LicenceCatalog.inGroup(it).isNotEmpty() })
        assertEquals(LicenceGroup.GRAPH, LicenceCatalog.all.first { it.id == "antv-g6" }.group)
        assertEquals(LicenceGroup.FONTS, LicenceCatalog.all.first { it.id == "inter" }.group)
    }

    @Test fun `the licences that must stay verbatim are intact`() {
        val wordnet = LicenceCatalog.fullText(ctx, LicenceCatalog.all.first { it.id == "wordnet" })
        assertTrue(wordnet.contains("The name of Princeton University or Princeton may not be used in"))
        assertTrue(wordnet.contains("ALL copies"))
        val g6 = LicenceCatalog.fullText(ctx, LicenceCatalog.all.first { it.id == "antv-g6" })
        assertTrue(g6.startsWith("MIT License") && g6.contains("Alipay.inc"))
        val noto = LicenceCatalog.fullText(ctx, LicenceCatalog.all.first { it.id == "noto-sans" })
        assertTrue(noto.contains("SIL OPEN FONT LICENSE Version 1.1") && noto.contains("PERMISSION & CONDITIONS"))
        val inter = LicenceCatalog.fullText(ctx, LicenceCatalog.all.first { it.id == "inter" })
        assertTrue(inter.contains("SIL OPEN FONT LICENSE Version 1.1"))
        for (id in listOf("fsrs", "llama-cpp")) {
            val mit = LicenceCatalog.fullText(ctx, LicenceCatalog.all.first { it.id == id })
            assertTrue("$id: MIT permission notice", mit.contains("Permission is hereby granted, free of charge"))
            assertTrue("$id: warranty disclaimer", mit.contains("THE SOFTWARE IS PROVIDED \"AS IS\""))
        }
        val jm = LicenceCatalog.fullText(ctx, LicenceCatalog.all.first { it.id == "jmdict" })
        assertTrue("EDRDG acknowledgement", jm.contains("Electronic Dictionary Research and Development Group"))
    }
}
