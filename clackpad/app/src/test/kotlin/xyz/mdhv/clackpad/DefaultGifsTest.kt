package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [DefaultGifs]' pure half and the bundled assets themselves: the planner,
 * naming, manifest parsing, the search hook, and the manifest <-> assets/
 * default_gifs/ bijection (every entry has its file, every file an entry),
 * plus byte-level facts about the 4 GIFs — header, real frame counts, and
 * a pinned sha256 each, so an accidental re-encode, re-crop or re-order of
 * the owner's clips fails here. The I/O shell is in [DefaultGifsSeedTest];
 * the service/Settings first-run behaviour in [DefaultGifsFirstRunTest].
 *
 * Replacing or removing a default means editing [V2] below too (see
 * docs/DEFAULT_GIFS.md) — deliberately: the pinned table is the record that
 * these are exactly the clips the project owner supplied.
 */
class DefaultGifsTest {

    /** One pinned default: asset name, manifest title, true frame count, sha256, and whether the file is the owner's ORIGINAL bytes. */
    private data class Pin(val file: String, val title: String, val frames: Int, val sha256: String, val original: Boolean)

    private companion object {
        // Seed version 2: the four clips the owner supplied, byte for byte (sha256 / frame count read from the
        // shipped files). They replaced the sixteen version-1 memes - see DefaultGifs.RETIRED_V1.
        val V2 = listOf(
            Pin("01-signing-hands.gif", "Signing", 6, "2b497b37bb41b68a684fabb690cff2054713b408202e7192c40f2e51c270039a", true),
            Pin("02-arms-out.gif", "Arms out", 3, "cb8153f299f1f250a17bc4f70a3046f5330a2d18b944eff73f853783650a66e3", true),
            Pin("03-cheers-at-the-bar.gif", "Cheers at the bar", 11, "bf8848cb626edff5429df42c7b5791b20592e4df771e87b867694802b879e9ef", true),
            Pin("04-scrolling-phone.gif", "Scrolling, thinking", 1, "3fe76e78fa64bec9994bc69b183df3ccf920fdd9c0f6e93dcc95322653bb7a44", true),
        )
    }

    private val manifestFile get() = File(TestGifs.assetsDir, "manifest.json")
    private val manifest: List<DefaultGifs.Entry> by lazy { DefaultGifs.parseManifest(manifestFile.readText()) }

    private fun entry(file: String, since: Int = 1) = DefaultGifs.Entry(file, "t-$file", listOf("k"), since)

    // ── destName ─────────────────────────────────────────────────────────

    @Test
    fun `destName drops the numeric prefix and adds the default_ prefix`() {
        assertEquals("default_this-is-fine-dog.gif", DefaultGifs.destName("08-this-is-fine-dog.gif"))
        assertEquals("default_dam.gif", DefaultGifs.destName("dam.gif"))
        assertEquals("default_x-1.gif", DefaultGifs.destName("123-x-1.gif"))
    }

    @Test
    fun `destName is stable under re-numbering`() {
        assertEquals(DefaultGifs.destName("08-this-is-fine-dog.gif"), DefaultGifs.destName("17-this-is-fine-dog.gif"))
    }

    @Test
    fun `destName rejects anything that is not NN-slug dot gif`() {
        for (bad in listOf("../x.gif", "a/b.gif", "a\\b.gif", "x.png", "X.gif", "x.GIF", "-x.gif", ".gif", "a b.gif", "x.gif.tmp", "")) {
            try {
                DefaultGifs.destName(bad)
                fail("expected '$bad' to be rejected")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `a seeded name can never be a user import or an online insert name`() {
        for (e in manifest) {
            assertTrue(e.destName.startsWith("default_"))
            assertFalse(e.destName.startsWith("gif_"))
            assertFalse(e.destName.startsWith("online_"))
            assertFalse(e.destName.endsWith(DefaultGifs.TEMP_SUFFIX))
        }
    }

    // ── manifest parsing ─────────────────────────────────────────────────

    @Test
    fun `parseManifest reads file title keywords and since, defaulting since to 1`() {
        val m = DefaultGifs.parseManifest(
            """[{"file":"01-a.gif","title":"A","keywords":["x","y z"],"since":2},{"file":"02-b.gif","title":"B"}]""",
        )
        assertEquals(DefaultGifs.Entry("01-a.gif", "A", listOf("x", "y z"), 2), m[0])
        assertEquals(DefaultGifs.Entry("02-b.gif", "B", emptyList(), 1), m[1])
    }

    @Test
    fun `parseManifest rejects a blank title, a zero since, a bad file name and a duplicate seeded name`() {
        val bad = listOf(
            """[{"file":"01-a.gif","title":" "}]""",
            """[{"file":"01-a.gif","title":"A","since":0}]""",
            """[{"file":"../a.gif","title":"A"}]""",
            """[{"file":"01-a.gif","title":"A"},{"file":"02-a.gif","title":"B"}]""", // same seeded name
        )
        for (json in bad) {
            try {
                DefaultGifs.parseManifest(json)
                fail("expected a rejection for $json")
            } catch (_: Exception) {
            }
        }
    }

    // ── plan ─────────────────────────────────────────────────────────────

    private val three = listOf(entry("01-a.gif"), entry("02-b.gif"), entry("03-c.gif"))

    @Test
    fun `plan on a fresh install copies every entry in manifest order with its fixed mtime`() {
        val p = DefaultGifs.plan(three, emptySet(), 0)
        assertEquals(listOf("default_a.gif", "default_b.gif", "default_c.gif"), p.map { it.destName })
        assertEquals(listOf(0, 1, 2), p.map { it.index })
        assertEquals(listOf(0, 1, 2).map { DefaultGifs.lastModifiedFor(it) }, p.map { it.lastModified })
    }

    @Test
    fun `plan at the current version is a no-op, and so is a newer stored version`() {
        assertTrue(DefaultGifs.plan(three, emptySet(), DefaultGifs.SEED_VERSION).isEmpty())
        assertTrue(DefaultGifs.plan(three, emptySet(), DefaultGifs.SEED_VERSION + 4).isEmpty())
    }

    @Test
    fun `plan never overwrites an existing default name and keeps each neighbour's manifest index`() {
        val p = DefaultGifs.plan(three, setOf("default_b.gif"), 0)
        assertEquals(listOf("default_a.gif", "default_c.gif"), p.map { it.destName })
        assertEquals("c keeps position 2, it is not renumbered to 1", listOf(0, 2), p.map { it.index })
    }

    @Test
    fun `plan skips a default the user deleted`() {
        val p = DefaultGifs.plan(three, emptySet(), 0, deletedNames = setOf("default_a.gif", "default_c.gif"))
        assertEquals(listOf("default_b.gif"), p.map { it.destName })
    }

    @Test
    fun `plan ignores every file that is not a default name - it only ever produces copies`() {
        val existing = setOf("gif_1738000000000.gif", "online_5.gif", "party_wave.gif", "default_unknown.gif", "notes.txt")
        val p = DefaultGifs.plan(three, existing, 0)
        assertEquals(3, p.size)
        assertTrue(p.none { it.destName in existing })
    }

    @Test
    fun `a bump only adds entries newer than the stored version, even if older ones are missing`() {
        val bumped = three + listOf(entry("04-d.gif", since = 2), entry("05-e.gif", since = 2))
        // An install that completed v1 and deleted "b": only d and e arrive.
        val p = DefaultGifs.plan(bumped, setOf("default_a.gif", "default_c.gif"), storedVersion = 1, targetVersion = 2)
        assertEquals(listOf("default_d.gif", "default_e.gif"), p.map { it.destName })
        assertEquals("positions continue after the v1 entries", listOf(3, 4), p.map { it.index })
        // A fresh install gets everything, in order.
        assertEquals(5, DefaultGifs.plan(bumped, emptySet(), 0, targetVersion = 2).size)
    }

    @Test
    fun `plan copies a duplicated seeded name only once`() {
        val dup = listOf(entry("01-a.gif"), entry("02-a.gif"))
        assertEquals(1, DefaultGifs.plan(dup, emptySet(), 0).size)
    }

    // ── ordering constants ───────────────────────────────────────────────

    @Test
    fun `mtimes strictly decrease with the manifest position, one second apart, and predate any real import`() {
        val m = (0 until 40).map { DefaultGifs.lastModifiedFor(it) }
        for (i in 1 until m.size) assertEquals(1000L, m[i - 1] - m[i])
        assertEquals(1_420_070_400_000L, m[0]) // 2015-01-01T00:00:00Z
        assertTrue("older than Android 9 (Aug 2018)", m[0] < 1_533_081_600_000L)
        assertTrue("a plausible import mtime (2024-01-01) sorts above the newest default", 1_704_067_200_000L > m[0])
    }

    // ── search hook ──────────────────────────────────────────────────────

    private val index by lazy { DefaultGifs.buildSearchIndex(manifest) }

    private fun hits(query: String): List<String> =
        index.keys.filter { DefaultGifs.matches(index[it], query.lowercase()) }

    @Test
    fun `search index text is the lower-cased title plus keywords`() {
        assertEquals(
            "scrolling, thinking phone scroll thinking hmm reading text waiting",
            index["default_scrolling-phone.gif"],
        )
        assertEquals(manifest.map { it.destName }.toSet(), index.keys)
    }

    @Test
    fun `typing a title word or a keyword finds the right default`() {
        assertEquals(listOf("default_signing-hands.gif"), hits("asl"))
        assertEquals(listOf("default_arms-out.gif"), hits("shrug"))
        assertEquals(listOf("default_cheers-at-the-bar.gif"), hits("cheers"))
        assertEquals(listOf("default_scrolling-phone.gif"), hits("phone"))
    }

    @Test
    fun `keywords find a clip whose file name does not contain the word`() {
        assertEquals(listOf("default_signing-hands.gif"), hits("talking"))
        assertEquals(listOf("default_arms-out.gif"), hits("vibe"))
        assertEquals(listOf("default_cheers-at-the-bar.gif"), hits("night out"))
        assertEquals(listOf("default_scrolling-phone.gif"), hits("hmm"))
    }

    @Test
    fun `search matches the title with its punctuation`() {
        assertEquals(listOf("default_scrolling-phone.gif"), hits("scrolling,"))
        assertEquals(listOf("default_signing-hands.gif"), hits("sign language"))
    }

    @Test
    fun `a multi-word query matches when every word is somewhere in the text`() {
        assertEquals(listOf("default_cheers-at-the-bar.gif"), hits("bar friends"))
        assertEquals(listOf("default_cheers-at-the-bar.gif"), hits("friends bar")) // order does not matter
        assertTrue(hits("bar zebra").isEmpty())
    }

    @Test
    fun `a blank query and a non-default file never match`() {
        assertTrue(hits("").isEmpty())
        assertTrue(hits("   ").isEmpty())
        assertFalse(DefaultGifs.matches(null, "fine"))
        assertFalse(DefaultGifs.matches(index["default_arms-out.gif"], "zebra"))
    }

    @Test
    fun `trailing whitespace in the query is ignored`() {
        assertEquals(listOf("default_arms-out.gif"), hits("shrug "))
    }

    // ── display titles ───────────────────────────────────────────────────

    private val titles by lazy { DefaultGifs.buildTitleIndex(manifest) }

    @Test
    fun `every default has a readable display title, and it is the manifest's, not the file name`() {
        assertEquals(manifest.map { it.destName }.toSet(), titles.keys)
        assertEquals("Signing", DefaultGifs.displayTitle(titles, "default_signing-hands.gif"))
        assertEquals("Scrolling, thinking", DefaultGifs.displayTitle(titles, "default_scrolling-phone.gif"))
        assertEquals("Cheers at the bar", DefaultGifs.displayTitle(titles, "default_cheers-at-the-bar.gif"))
        for (e in manifest) {
            val shown = DefaultGifs.displayTitle(titles, e.destName)
            assertEquals(e.title, shown)
            assertFalse("${e.destName} paints a title, not a file name", shown!!.endsWith(".gif") || shown.startsWith(DefaultGifs.DEST_PREFIX))
        }
    }

    @Test
    fun `a file that is not a bundled default has no display title, so it keeps painting its name`() {
        for (n in listOf("gif_1738000000000.gif", "online_99.gif", "cat_typing.gif", "party_wave.gif", "")) {
            assertEquals(n, null, DefaultGifs.displayTitle(titles, n))
        }
        // not even a near miss: the asset's numbered name is not the seeded name
        assertEquals(null, DefaultGifs.displayTitle(titles, "02-arms-out.gif"))
        assertEquals(null, DefaultGifs.displayTitle(titles, "DEFAULT_ARMS-OUT.GIF"))
        // a retired v1 name no longer has a title either
        assertEquals(null, DefaultGifs.displayTitle(titles, "default_this-is-fine-dog.gif"))
    }

    // ── manifest <-> assets bijection ────────────────────────────────────

    private val assetGifs: List<File> by lazy {
        TestGifs.assetsDir.listFiles { f -> f.isFile && f.name.endsWith(".gif") }!!.sortedBy { it.name }
    }

    @Test
    fun `the manifest and the asset folder list exactly the same files`() {
        assertTrue("assets/default_gifs/ is missing", TestGifs.assetsDir.isDirectory)
        assertEquals(manifest.map { it.file }.sorted(), assetGifs.map { it.name })
        // and nothing else is in the folder but the manifest (a stray file would ship in the APK)
        assertEquals(
            (assetGifs.map { it.name } + "manifest.json").sorted(),
            TestGifs.assetsDir.list()!!.sorted(),
        )
    }

    @Test
    fun `file names and seeded names are unique, and every title is`() {
        assertEquals(manifest.size, manifest.map { it.file }.toSet().size)
        assertEquals(manifest.size, manifest.map { it.destName }.toSet().size)
        assertEquals(manifest.size, manifest.map { it.title }.toSet().size)
    }

    @Test
    fun `the manifest is in numeric file order, numbered from 01`() {
        val numbers = manifest.map { it.file.substringBefore('-').toInt() }
        assertEquals((1..manifest.size).toList(), numbers)
    }

    @Test
    fun `since values are positive and SEED_VERSION is the largest of them`() {
        assertTrue(manifest.all { it.since >= 1 })
        assertEquals("bump SEED_VERSION together with a new since", manifest.maxOf { it.since }, DefaultGifs.SEED_VERSION)
        assertEquals("an entry is only ever appended: since never decreases down the manifest",
            manifest.map { it.since }, manifest.map { it.since }.sorted())
    }

    @Test
    fun `every entry has a title and at least one keyword in lower case`() {
        for (e in manifest) {
            assertTrue(e.file, e.title.isNotBlank())
            assertTrue(e.file, e.keywords.isNotEmpty())
            for (k in e.keywords) assertEquals("$k in ${e.file}", k.lowercase().trim(), k)
        }
    }

    @Test
    fun `the four defaults are exactly the owner's, in the owner's order with the owner's titles, all since 2`() {
        assertEquals(V2.map { it.file }, manifest.map { it.file })
        assertEquals(V2.map { it.title }, manifest.map { it.title })
        assertEquals(4, V2.size)
        assertTrue(manifest.all { it.since == 2 })
    }

    @Test
    fun `no retired version-1 name is in the manifest, and every retired name is a well-formed default name`() {
        val current = manifest.map { it.destName }.toSet()
        assertEquals(16, DefaultGifs.RETIRED_V1.size)
        assertEquals(16, DefaultGifs.RETIRED_V1.toSet().size)
        for (n in DefaultGifs.RETIRED_V1) {
            assertTrue(n, n.startsWith("default_") && n.endsWith(".gif"))
            assertFalse("$n must not be both retired and shipped", n in current)
        }
    }

    // ── the bytes ────────────────────────────────────────────────────────

    @Test
    fun `every asset is a complete GIF87a or GIF89a that parses`() {
        for (f in assetGifs) {
            val info = TestGifs.parse(f.readBytes())
            assertTrue(f.name, info.signature == "GIF89a" || info.signature == "GIF87a")
            assertTrue("${f.name} has a size", info.width > 0 && info.height > 0)
            assertTrue("${f.name} stays phone-sized", maxOf(info.width, info.height) <= 720)
        }
    }

    @Test
    fun `the four defaults keep their real frame counts - three animated, one still`() {
        for (p in V2) assertEquals(p.file, p.frames, TestGifs.parse(File(TestGifs.assetsDir, p.file).readBytes()).frames)
        assertEquals(3, V2.count { it.frames > 1 })
        assertEquals(1, V2.count { it.frames == 1 })
    }

    @Test
    fun `each default is byte-identical to the file that was reviewed - the owner's uploads`() {
        for (p in V2) {
            val f = File(TestGifs.assetsDir, p.file)
            assertTrue(p.file, f.isFile)
            assertEquals("${p.file} (owner's original)", p.sha256, TestGifs.sha256(f.readBytes()))
        }
        assertEquals("4 originals", 4, V2.count { it.original })
    }

    @Test
    fun `the bundle is at most 12 MB`() {
        val total = assetGifs.sumOf { it.length() }
        assertTrue("bundle is $total bytes", total <= 12L * 1024 * 1024)
    }
}
