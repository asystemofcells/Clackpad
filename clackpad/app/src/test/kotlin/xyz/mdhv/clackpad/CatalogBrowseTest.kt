package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogBrowseTest {
    private fun e(id: String, name: String, desc: String = "does a thing", cat: String? = null, tags: List<String> = emptyList()) =
        CatalogEntry(id, name, "1.0.0", "A", desc, emptyList(), "https://example.com/$id.cpx", "0".repeat(64), null, null, "community", false, 1, cat, tags, null)

    private val all = listOf(
        e("a.one", "Raised frets", "Predicted words on the fret bars", "typing", listOf("suggestions", "Hardware-Feel")),
        e("a.two", "Send to Obsidian", "Notes into your vault", "productivity", listOf("notes")),
        e("a.three", "Midnight", "A dark theme", "appearance"),
        e("a.four", "Plain"),
    )

    @Test fun `search hits name, description and tags, case-insensitively`() {
        assertEquals(listOf("a.one"), CatalogBrowse.visible(all, "FRETS", null) { false }.map { it.id })
        assertEquals(listOf("a.two"), CatalogBrowse.visible(all, "vault", null) { false }.map { it.id })
        assertEquals(listOf("a.one"), CatalogBrowse.visible(all, "hardware-feel", null) { false }.map { it.id })
        assertEquals(listOf("a.two"), CatalogBrowse.visible(all, "  notes  ", null) { false }.map { it.id })
        assertTrue(CatalogBrowse.visible(all, "zzz", null) { false }.isEmpty())
    }

    @Test fun `every word must match and an empty query shows everything`() {
        assertEquals(listOf("a.one"), CatalogBrowse.visible(all, "fret suggestions", null) { false }.map { it.id })
        assertTrue(CatalogBrowse.visible(all, "fret vault", null) { false }.isEmpty())
        assertEquals(4, CatalogBrowse.visible(all, "", null) { false }.size)
        assertEquals(4, CatalogBrowse.visible(all, "   ", null) { false }.size)
    }

    @Test fun `category filter and search combine, null means All`() {
        assertEquals(listOf("a.three"), CatalogBrowse.visible(all, "", "appearance") { false }.map { it.id })
        assertTrue(CatalogBrowse.visible(all, "vault", "typing") { false }.isEmpty())
        assertEquals(listOf("a.two"), CatalogBrowse.visible(all, "vault", "productivity") { false }.map { it.id })
        assertTrue(CatalogBrowse.visible(all, "", "developer") { false }.isEmpty())
    }

    @Test fun `updates come first and catalog order holds inside each group`() {
        val r = CatalogBrowse.visible(all, "", null) { it.id == "a.three" || it.id == "a.four" }
        assertEquals(listOf("a.three", "a.four", "a.one", "a.two"), r.map { it.id })
    }

    @Test fun `category chips list only categories present, in a fixed order`() {
        assertEquals(listOf("typing", "productivity", "appearance"), CatalogBrowse.categoriesPresent(all))
        assertTrue(CatalogBrowse.categoriesPresent(listOf(e("a.x", "X"))).isEmpty())
    }

    @Test fun `human sizes`() {
        assertEquals("0 B", CatalogBrowse.humanSize(0))
        assertEquals("812 B", CatalogBrowse.humanSize(812))
        assertEquals("6.7 KB", CatalogBrowse.humanSize(6893))
        assertEquals("1.5 MB", CatalogBrowse.humanSize(1572864))
        assertFalse(CatalogBrowse.humanSize(1023).contains("KB"))
    }
}
