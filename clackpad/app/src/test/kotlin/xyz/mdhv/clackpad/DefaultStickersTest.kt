package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for [DefaultStickers]'s pure planning half — [DefaultStickers.destName]
 * and [DefaultStickers.plan]. `seedIfNeeded()` itself touches `context.assets` and
 * the real filesystem and isn't exercised here; this suite pins down the naming
 * convention and the delete/copy decisions that drive it.
 */
class DefaultStickersTest {

    // Manifest order the real pack walks in: bao 00-originals..04-everyday-life,
    // then fauna, then flora. Kept short here — plan() only cares about order
    // and extension, not real file counts.
    private val samplePaths = listOf(
        "bao/00-originals/01-garland.png",
        "bao/00-originals/02-victory.png",
        "bao/01-core-emotions/01-delighted-grin.png",
        "fauna/01-leaf-footed-bug.png",
        "manifest.json",
    )

    // ── destName ─────────────────────────────────────────────────────────
    @Test
    fun `destName joins a nested path with underscores under the default_ prefix`() {
        assertEquals(
            "default_bao_01-core-emotions_02-laughing-tears.png",
            DefaultStickers.destName("bao/01-core-emotions/02-laughing-tears.png"),
        )
    }

    @Test
    fun `destName handles a flat top-level path the same way`() {
        assertEquals(
            "default_fauna_03-lanternfly.png",
            DefaultStickers.destName("fauna/03-lanternfly.png"),
        )
    }

    // ── plan: version gating ─────────────────────────────────────────────
    @Test
    fun `plan at the current SEED_VERSION is a no-op`() {
        val existing = DefaultStickers.LEGACY_NAMES + setOf("my_own_sticker.png")
        val result = DefaultStickers.plan(samplePaths, existing, DefaultStickers.SEED_VERSION)
        assertTrue(result.deletes.isEmpty())
        assertTrue(result.copies.isEmpty())
    }

    @Test
    fun `plan past the current SEED_VERSION is also a no-op`() {
        val result = DefaultStickers.plan(samplePaths, emptySet(), DefaultStickers.SEED_VERSION + 5)
        assertTrue(result.deletes.isEmpty())
        assertTrue(result.copies.isEmpty())
    }

    // ── plan: version 0 (never seeded) ──────────────────────────────────
    @Test
    fun `plan at version 0 with all legacy names plus a user file deletes exactly the legacy set`() {
        val existing = DefaultStickers.LEGACY_NAMES + setOf("my_own_sticker.png")
        val result = DefaultStickers.plan(samplePaths, existing, 0)

        assertEquals(DefaultStickers.LEGACY_NAMES.sorted(), result.deletes.sorted())
        assertEquals(25, result.deletes.size)
        // the user's own file is never a delete target
        assertTrue("my_own_sticker.png" !in result.deletes)
    }

    @Test
    fun `plan at version 0 copies every png asset with strictly increasing index`() {
        val existing = DefaultStickers.LEGACY_NAMES + setOf("my_own_sticker.png")
        val result = DefaultStickers.plan(samplePaths, existing, 0)

        // 4 pngs in samplePaths; manifest.json is not a copy target
        assertEquals(4, result.copies.size)
        assertEquals(listOf(0, 1, 2, 3), result.copies.map { it.index })
        assertEquals(
            listOf(
                "bao/00-originals/01-garland.png",
                "bao/00-originals/02-victory.png",
                "bao/01-core-emotions/01-delighted-grin.png",
                "fauna/01-leaf-footed-bug.png",
            ),
            result.copies.map { it.assetRelPath },
        )
        assertEquals(
            listOf(
                "default_bao_00-originals_01-garland.png",
                "default_bao_00-originals_02-victory.png",
                "default_bao_01-core-emotions_01-delighted-grin.png",
                "default_fauna_01-leaf-footed-bug.png",
            ),
            result.copies.map { it.destName },
        )
    }

    // ── plan: version 1 (legacy boolean pref, never version-stamped) ────
    @Test
    fun `plan at version 1 behaves the same as version 0`() {
        val existing = DefaultStickers.LEGACY_NAMES + setOf("my_own_sticker.png")
        val v0 = DefaultStickers.plan(samplePaths, existing, 0)
        val v1 = DefaultStickers.plan(samplePaths, existing, 1)
        assertEquals(v0, v1)
    }

    // ── plan: already-present assets are skipped without renumbering ────
    @Test
    fun `plan skips an already-present asset but keeps manifest-order index for the rest`() {
        // the second bao/00-originals sticker is already seeded
        val existing = setOf("default_bao_00-originals_02-victory.png")
        val result = DefaultStickers.plan(samplePaths, existing, 0)

        assertEquals(3, result.copies.size)
        // index 1 (the skipped entry's position) never appears; the later
        // entries keep their true position in samplePaths rather than being
        // renumbered 0,1,2.
        assertEquals(listOf(0, 2, 3), result.copies.map { it.index })
        assertTrue(result.copies.none { it.destName == "default_bao_00-originals_02-victory.png" })
    }

    // ── plan: non-png entries are ignored ────────────────────────────────
    @Test
    fun `plan ignores manifest json and other non-png entries`() {
        val paths = samplePaths + listOf("notes.txt", "bao/README.md")
        val result = DefaultStickers.plan(paths, emptySet(), 0)
        assertTrue(result.copies.none { it.assetRelPath == "manifest.json" })
        assertTrue(result.copies.none { it.assetRelPath == "notes.txt" })
        assertTrue(result.copies.none { it.assetRelPath == "bao/README.md" })
        assertEquals(4, result.copies.size)
    }

    // ── plan: delete targeting is name-based, exactly as documented ─────
    @Test
    fun `plan deletes a user file that happens to share a legacy name`() {
        // Documented behaviour: a v1 legacy name is always a delete target,
        // even if what's actually sitting there today is something the user
        // put there themselves under that same name.
        val legacyName = DefaultStickers.LEGACY_NAMES.first()
        val result = DefaultStickers.plan(samplePaths, setOf(legacyName), 0)
        assertTrue(legacyName in result.deletes)
    }

    @Test
    fun `plan leaves a differently-named user file untouched`() {
        val existing = setOf("my_own_sticker.png", "vacation_photo.png")
        val result = DefaultStickers.plan(samplePaths, existing, 0)
        assertTrue(result.deletes.isEmpty())
        assertTrue(result.copies.none { existing.contains(it.destName) })
    }

    // ── plan: v2 -> v3 artwork refresh (item4-x-seed) ───────────────────
    // The bundled pack artwork was corrected in place (item4-a/b/f) with every
    // file name unchanged, so a v2 install must have every pack file deleted
    // and re-copied, not skipped as "already present".

    private val allDestNames: Set<String> = samplePaths
        .filter { it.endsWith(".png") }
        .map { DefaultStickers.destName(it) }
        .toSet()

    @Test
    fun `plan at version 2 with every v2 destName present deletes and recopies all of them`() {
        val result = DefaultStickers.plan(samplePaths, allDestNames, 2)

        assertEquals(allDestNames.size, result.deletes.size)
        assertEquals(allDestNames.size, result.copies.size)
        assertTrue(result.deletes.all { it.startsWith("default_bao_") || it.startsWith("default_fauna_") })
        assertEquals(allDestNames, result.copies.map { it.destName }.toSet())
    }

    @Test
    fun `plan at version 2 never deletes or skips a user file even if it sits alongside the pack`() {
        val userFiles = setOf("sticker_1738000300000.png", "my_cat_meme.png")
        val result = DefaultStickers.plan(samplePaths, allDestNames + userFiles, 2)

        assertTrue(userFiles.none { it in result.deletes })
        // the user files are never copy targets either (copies only ever land under
        // this pack's own destNames)
        assertTrue(result.copies.none { it.destName in userFiles })
    }

    @Test
    fun `plan at the current SEED_VERSION is a no-op even with the pack destNames present`() {
        val result = DefaultStickers.plan(samplePaths, allDestNames, DefaultStickers.SEED_VERSION)
        assertTrue(result.deletes.isEmpty())
        assertTrue(result.copies.isEmpty())
    }

    // ── plan: v4 -> v5 withdrawal of the Toolz pack ─────────────────────
    private val toolzPaths = listOf("toolz/01-smile.png", "toolz/28-sunset.png")
    private val toolzDestNames = toolzPaths.map { DefaultStickers.destName(it) }.toSet()

    @Test
    fun `plan at version 4 deletes the seeded Toolz files and nothing else`() {
        val userFiles = setOf("sticker_1738000300000.png", "my_toolz_collection.png")
        val result = DefaultStickers.plan(samplePaths, allDestNames + toolzDestNames + userFiles, 4)

        assertEquals(toolzDestNames, result.deletes.toSet())
        assertTrue(userFiles.none { it in result.deletes })
        // the Bao and Fauna files are already present, so nothing is copied
        assertTrue(result.copies.isEmpty())
    }

    @Test
    fun `plan never copies a Toolz asset even when the build still ships the folder`() {
        val result = DefaultStickers.plan(samplePaths + toolzPaths, emptySet(), 0)

        assertTrue(result.copies.none { it.destName in toolzDestNames })
        assertEquals(allDestNames, result.copies.map { it.destName }.toSet())
    }

    @Test
    fun `plan at version 1 deletes Toolz files only once`() {
        val result = DefaultStickers.plan(samplePaths, DefaultStickers.LEGACY_NAMES + toolzDestNames, 1)

        assertEquals(result.deletes.size, result.deletes.toSet().size)
        assertTrue(toolzDestNames.all { it in result.deletes })
    }

    @Test
    fun `plan at version 1 also deletes the v2-shaped pack names alongside the 25 legacy names`() {
        val existing = DefaultStickers.LEGACY_NAMES + allDestNames + setOf("my_own_sticker.png")
        val result = DefaultStickers.plan(samplePaths, existing, 1)

        assertEquals(DefaultStickers.LEGACY_NAMES.sorted(), result.deletes.filter { it in DefaultStickers.LEGACY_NAMES }.sorted())
        assertTrue(allDestNames.all { it in result.deletes })
        assertEquals(DefaultStickers.LEGACY_NAMES.size + allDestNames.size, result.deletes.size)
        assertTrue("my_own_sticker.png" !in result.deletes)
        // everything just deleted gets recopied
        assertEquals(allDestNames, result.copies.map { it.destName }.toSet())
    }
}
