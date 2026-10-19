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
 * plus byte-level facts about the 16 GIFs — header, real frame counts, and
 * a pinned sha256 each, so an accidental re-encode, re-crop or re-order of
 * the owner's clips fails here. The I/O shell is in [DefaultGifsSeedTest];
 * the service/Settings first-run behaviour in [DefaultGifsFirstRunTest].
 *
 * Replacing or removing a default means editing [V1] below too (see
 * docs/DEFAULT_GIFS.md) — deliberately: the pinned table is the record that
 * these are exactly the clips the project owner supplied.
 */
class DefaultGifsTest {

    /** One pinned v1 default: asset name, manifest title, true frame count, sha256, and whether the file is the owner's ORIGINAL bytes. */
    private data class Pin(val file: String, val title: String, val frames: Int, val sha256: String, val original: Boolean)

    private companion object {
        // Originals: byte-for-byte the GIFs the owner uploaded (sha256 taken from the uploads themselves).
        // Non-originals (05, 10, 14, 15, 16): single-frame GIFs converted from the static WebP images the
        // owner sent (longest side <= 720 px, 256 colours) — see docs/DEFAULT_GIFS.md.
        val V1 = listOf(
            Pin("01-tom-and-cat-ring.gif", "Tom & the cat — the ring", 12, "fb2e1e0d8b26848aee86b767444ac8ebc07d612c39f6fce156312ecdb1846204", true),
            Pin("02-hamster-your-meme.gif", "Hamster — your meme here", 47, "68a5d6b0a7332b724f5b4601cc2e31bff34fec1c0271bf1eda84585c1842845e", true),
            Pin("03-spongebob-toothbrush.gif", "SpongeBob brushing", 65, "e433576bc462c9789efd4c4b0e345191ebe6fc59ae23fe640bc9bc07914452b2", true),
            Pin("04-dark-room-red-glow.gif", "Dark room, red glow", 45, "1b27a8741ff38e71fe150cacab3b3aeb3069c671c7e15c7c7fd28df9f8e49545", true),
            Pin("05-simpsons-thats-the-joke.gif", "That's the joke", 1, "e5b4dd3516c7878a9c9bd381a3d0de98f9316c6449594630e1aa2f73ec03de06", false),
            Pin("06-ostrich-ahaha.gif", "Ostrich laughing", 9, "b4959e359b6e7b3e8c131dc45733062a5aab79914e5d376851c5ee5a2714bdb1", true),
            Pin("07-homer-brain-monkey.gif", "Homer's brain monkey", 28, "727a526a237846abfdf39dd31cd4845a4cb90bcff4b264049ce180c982c73508", true),
            Pin("08-this-is-fine-dog.gif", "This is fine", 33, "4027da9ad211bcbc990a08bca325ad88afeada04afcc5a047cc9da735a91a04d", true),
            Pin("09-beaver-dam.gif", "Dam!", 14, "8f60dce54a5a744d9b7ae6cd9c4d416f460da97cd519b7409a779c1a86ed97c6", true),
            Pin("10-technically-correct.gif", "Technically correct", 1, "9141500335b1a1f88413e79dd757c8c47e1854108d06316ae19ce896aaa77146", false),
            Pin("11-nibbling-cage-bars.gif", "Nibbling the bars", 12, "f24f928c9963229ba7c4adf352b3a26b56cfcc41a50cd93888e8741d9daebde8", true),
            Pin("12-anakin-padme-looks.gif", "Anakin and Padmé", 64, "9c10af8084c408d69aa0f9a915864b5d586e74291008a4692c2addc912c24fc2", true),
            Pin("13-okay-this-is-crazy.gif", "Okay, this is crazy", 17, "dd77a23d5c1c6a04581ff608ae944718011be9cabaf3096f1a399ba17e1df221", true),
            Pin("14-viva-la-resolution.gif", "Viva la resolution", 1, "10987edf52fdc9951e82ea7b21339e43bd843cdffdaed39c5f112f1bae31feb8", false),
            Pin("15-please-sir-some-less.gif", "Please sir, may I have some less", 1, "07fbfee653823bcd4cd0592e8e8145acc25d560bf4950fe1e8fe670ab9ab7697", false),
            Pin("16-first-of-all-yikes.gif", "First of all, yikes", 1, "135f5e6d9b06805c3ed6676fd370b5fcbaa41e76ab1c7f74c119268a3ffbddcf", false),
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
            "this is fine dog fire fine coffee calm",
            index["default_this-is-fine-dog.gif"],
        )
        assertEquals(manifest.map { it.destName }.toSet(), index.keys)
    }

    @Test
    fun `typing fine yikes or futurama finds the right default`() {
        assertEquals(listOf("default_this-is-fine-dog.gif"), hits("fine"))
        assertEquals(listOf("default_first-of-all-yikes.gif"), hits("yikes"))
        assertEquals(listOf("default_technically-correct.gif"), hits("futurama"))
    }

    @Test
    fun `keywords find a clip whose file name does not contain the word`() {
        // "jerry" is only a keyword of the Tom and the cat clip; "toothbrush"/"foam" only of SpongeBob's.
        assertEquals(listOf("default_tom-and-cat-ring.gif"), hits("jerry"))
        assertEquals(listOf("default_spongebob-toothbrush.gif"), hits("foam"))
        assertEquals(listOf("default_okay-this-is-crazy.gif"), hits("animal crossing"))
        assertEquals(listOf("default_dark-room-red-glow.gif"), hits("lightsaber"))
    }

    @Test
    fun `search matches the title with its punctuation and an accent`() {
        assertEquals(listOf("default_anakin-padme-looks.gif"), hits("padmé"))
        assertEquals(listOf("default_anakin-padme-looks.gif"), hits("padme")) // the plain keyword
        assertEquals(listOf("default_beaver-dam.gif"), hits("dam!"))
    }

    @Test
    fun `a multi-word query matches when every word is somewhere in the text`() {
        assertEquals(listOf("default_tom-and-cat-ring.gif"), hits("tom cat"))
        assertEquals(listOf("default_tom-and-cat-ring.gif"), hits("cat tom")) // order does not matter
        assertTrue(hits("tom zebra").isEmpty())
    }

    @Test
    fun `a blank query and a non-default file never match`() {
        assertTrue(hits("").isEmpty())
        assertTrue(hits("   ").isEmpty())
        assertFalse(DefaultGifs.matches(null, "fine"))
        assertFalse(DefaultGifs.matches(index["default_this-is-fine-dog.gif"], "zebra"))
    }

    @Test
    fun `trailing whitespace in the query is ignored`() {
        assertEquals(listOf("default_this-is-fine-dog.gif"), hits("fine "))
    }

    // ── display titles ───────────────────────────────────────────────────

    private val titles by lazy { DefaultGifs.buildTitleIndex(manifest) }

    @Test
    fun `every default has a readable display title, and it is the manifest's, not the file name`() {
        assertEquals(manifest.map { it.destName }.toSet(), titles.keys)
        assertEquals("This is fine", DefaultGifs.displayTitle(titles, "default_this-is-fine-dog.gif"))
        assertEquals("Please sir, may I have some less", DefaultGifs.displayTitle(titles, "default_please-sir-some-less.gif"))
        assertEquals("Anakin and Padmé", DefaultGifs.displayTitle(titles, "default_anakin-padme-looks.gif"))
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
        assertEquals(null, DefaultGifs.displayTitle(titles, "08-this-is-fine-dog.gif"))
        assertEquals(null, DefaultGifs.displayTitle(titles, "DEFAULT_THIS-IS-FINE-DOG.GIF"))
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
    fun `the 16 v1 defaults are exactly the owner's, in the owner's order with the owner's titles`() {
        val v1 = manifest.filter { it.since == 1 }
        assertEquals(V1.map { it.file }, v1.map { it.file })
        assertEquals(V1.map { it.title }, v1.map { it.title })
        assertEquals(16, V1.size)
    }

    @Test
    fun `the manifest keeps every keyword the owner's brief listed`() {
        val brief = mapOf(
            "01-tom-and-cat-ring.gif" to "tom jerry cartoon ring proposal cat",
            "05-simpsons-thats-the-joke.gif" to "simpsons comedian standup microphone joke",
            "08-this-is-fine-dog.gif" to "dog fire fine coffee calm",
            "10-technically-correct.gif" to "futurama correct best kind of correct bureaucrat",
            "16-first-of-all-yikes.gif" to "devil yikes red first of all",
        )
        for ((file, words) in brief) {
            val text = manifest.first { it.file == file }.let { (listOf(it.title) + it.keywords).joinToString(" ").lowercase() }
            for (w in words.split(" ")) assertTrue("'$w' findable for $file", text.contains(w))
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
    fun `the eleven animated originals keep their original frame counts and the five stills are one frame`() {
        val animated = mapOf(
            "01-tom-and-cat-ring.gif" to 12, "02-hamster-your-meme.gif" to 47, "03-spongebob-toothbrush.gif" to 65,
            "04-dark-room-red-glow.gif" to 45, "06-ostrich-ahaha.gif" to 9, "07-homer-brain-monkey.gif" to 28,
            "08-this-is-fine-dog.gif" to 33, "09-beaver-dam.gif" to 14, "11-nibbling-cage-bars.gif" to 12,
            "12-anakin-padme-looks.gif" to 64, "13-okay-this-is-crazy.gif" to 17,
        )
        val stills = listOf("05-simpsons-thats-the-joke.gif", "10-technically-correct.gif", "14-viva-la-resolution.gif",
            "15-please-sir-some-less.gif", "16-first-of-all-yikes.gif")
        for ((file, n) in animated) assertEquals(file, n, TestGifs.parse(File(TestGifs.assetsDir, file).readBytes()).frames)
        for (file in stills) assertEquals(file, 1, TestGifs.parse(File(TestGifs.assetsDir, file).readBytes()).frames)
        assertEquals(16, animated.size + stills.size)
        // and the pinned table agrees
        for (p in V1) assertEquals(p.file, p.frames, TestGifs.parse(File(TestGifs.assetsDir, p.file).readBytes()).frames)
    }

    @Test
    fun `each default is byte-identical to the file that was reviewed - originals to the owner's uploads`() {
        for (p in V1) {
            val f = File(TestGifs.assetsDir, p.file)
            assertTrue(p.file, f.isFile)
            assertEquals("${p.file} (${if (p.original) "owner's original" else "converted still"})", p.sha256, TestGifs.sha256(f.readBytes()))
        }
        assertEquals("11 originals", 11, V1.count { it.original })
    }

    @Test
    fun `the bundle is at most 12 MB`() {
        val total = assetGifs.sumOf { it.length() }
        assertTrue("bundle is $total bytes", total <= 12L * 1024 * 1024)
    }
}
