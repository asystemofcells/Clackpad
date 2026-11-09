package xyz.mdhv.clackpad

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [ThemeRegistry] (the extension point) and [ThemeStore] (persistence + install) on a temp dir. Plain JVM. */
class ThemeRegistryTest {

    private lateinit var dir: File
    private val made = ArrayList<String>()

    @Before fun setUp() { dir = Files.createTempDirectory("themes").toFile() }
    @After fun tearDown() { made.forEach { ThemeRegistry.unregister(it) }; ThemeRegistry.unregisterOwner("ext.one"); ThemeRegistry.unregisterOwner("ext.two"); dir.deleteRecursively() }

    private fun json(id: String, extra: String = "") =
        """{"format":"clackpad-theme/1","id":"$id","name":"N $id"${if (extra.isEmpty()) "" else ",$extra"}}"""
    private fun parsed(id: String, extra: String = "") = ThemePack.parse(json(id, extra)).pack!!

    @Test fun `built-ins are packs resolved by the same pipeline`() {
        val ids = ThemeRegistry.all().filter { it.source == ThemeSource.BUILTIN }.map { it.pack.id }
        assertEquals(listOf("default", "stone", "candy", "chalk"), ids)
        assertTrue(ThemeRegistry.get("default")!!.overrides.isEmpty())  // identity: nothing is overridden
        assertEquals(mapOf("key_style" to "stone", "colorway" to "black"), ThemeRegistry.get("stone")!!.overrides)
        assertEquals(mapOf("key_style" to "candy", "colorway" to "silver"), ThemeRegistry.get("candy")!!.overrides)
        assertEquals(mapOf("key_style" to "chalk"), ThemeRegistry.get("chalk")!!.overrides)
        // every built-in key style is one the keyboard renders
        for (e in ThemeRegistry.all()) e.overrides["key_style"]?.let { assertTrue(it in KbConfig.KEY_STYLES) }
    }

    @Test fun `register replaces own entries but never a built-in or another owner's`() {
        val v0 = ThemeRegistry.version
        assertTrue(ThemeRegistry.register(parsed("ext-a"), ThemeSource.EXTENSION, "ext.one")); made += "ext-a"
        assertTrue(ThemeRegistry.version > v0)
        assertTrue(ThemeRegistry.register(parsed("ext-a", """"palette":{"accent":"#FF7AB6"}"""), ThemeSource.EXTENSION, "ext.one"))
        assertEquals(0xFFFF7AB6.toInt(), ThemeRegistry.get("ext-a")!!.pack.palette.accent)
        assertFalse(ThemeRegistry.register(parsed("ext-a"), ThemeSource.EXTENSION, "ext.two"))
        assertFalse(ThemeRegistry.register(parsed("ext-a"), ThemeSource.IMPORTED))
        assertFalse(ThemeRegistry.register(parsed("stone"), ThemeSource.EXTENSION, "ext.one"))
        assertFalse(ThemeRegistry.unregister("stone"))
        assertEquals(ThemeSource.BUILTIN, ThemeRegistry.get("stone")!!.source)
    }

    @Test fun `unregisterOwner removes only that extension's themes`() {
        ThemeRegistry.register(parsed("ext-b"), ThemeSource.EXTENSION, "ext.one")
        ThemeRegistry.register(parsed("ext-c"), ThemeSource.EXTENSION, "ext.one")
        ThemeRegistry.register(parsed("ext-d"), ThemeSource.EXTENSION, "ext.two"); made += "ext-d"
        assertEquals(2, ThemeRegistry.unregisterOwner("ext.one"))
        assertNull(ThemeRegistry.get("ext-b")); assertNotNull(ThemeRegistry.get("ext-d"))
    }

    @Test fun `store installs, persists, reloads and deletes`() {
        val store = ThemeStore(dir)
        val r = store.install(json("mine", """"palette":{"accent":"#36C58F"}""").toByteArray())
        assertTrue(r.errors.toString(), r.ok); made += "mine"
        assertTrue(File(dir, "mine.cptheme").exists())
        assertEquals(ThemeSource.IMPORTED, ThemeRegistry.get("mine")!!.source)

        ThemeRegistry.unregister("mine")                       // simulate a fresh process
        assertNull(ThemeRegistry.get("mine"))
        assertEquals(1, ThemeStore(dir).loadAll())
        assertEquals("#36C58F", ThemeRegistry.get("mine")!!.overrides["glow_color"])

        assertTrue(store.uninstall("mine"))
        assertFalse(File(dir, "mine.cptheme").exists())
        assertNull(ThemeRegistry.get("mine"))
    }

    @Test fun `store rejects bad packs, built-in ids and does not leave files behind`() {
        val store = ThemeStore(dir)
        assertFalse(store.install("{nope".toByteArray()).ok)
        assertFalse(store.install(json("stone").toByteArray()).ok)
        assertFalse(store.install(json("x1", """"keys":{"style":"neon"}""").toByteArray()).ok)
        assertFalse(store.install(json("e1").toByteArray(), ThemeSource.BUILTIN).ok)
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test fun `extension installs stay in memory only`() {
        val store = ThemeStore(dir)
        val r = store.install(json("ext-e").toByteArray(), ThemeSource.EXTENSION, "ext.one"); made += "ext-e"
        assertTrue(r.ok)
        assertEquals(0, dir.listFiles()?.size ?: 0)
        assertEquals("ext.one", ThemeRegistry.get("ext-e")!!.owner)
    }

    @Test fun `the number of installed themes is capped`() {
        val store = ThemeStore(dir)
        for (i in 0 until ThemeStore.MAX_INSTALLED) { assertTrue(store.install(json("cap$i").toByteArray()).ok); made += "cap$i" }
        assertFalse(store.install(json("capx").toByteArray()).ok)
        // replacing an existing one is still allowed at the cap
        assertTrue(store.install(json("cap0").toByteArray()).ok)
    }

    @Test fun `a corrupt saved file is skipped on load`() {
        File(dir, "junk.cptheme").writeText("not a theme")
        assertEquals(0, ThemeStore(dir).loadAll())
    }
}
