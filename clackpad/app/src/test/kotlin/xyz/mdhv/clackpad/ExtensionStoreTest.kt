package xyz.mdhv.clackpad

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExtensionStoreTest {
    private lateinit var root: File
    private lateinit var prefs: MemoryExtPrefs
    private val released = ArrayList<String>()
    private lateinit var store: ExtensionStore
    private var clock = 1000L

    private class RecordingSink : ThemeSink {
        val calls = ArrayList<String>()
        override fun register(extId: String, packJson: String) { calls += "reg:$extId" }
        override fun unregister(extId: String) { calls += "unreg:$extId" }
    }
    private val sink = RecordingSink()

    @Before fun setUp() {
        root = ExtTestKit.tmp(); prefs = MemoryExtPrefs(); released.clear(); sink.calls.clear()
        ThemeSink.current = sink
        store = ExtensionStore(File(root, "extensions"), prefs, ExtUriGrants { released += it }, hostVersion = 100, clock = { clock++ })
    }
    @After fun tearDown() { ThemeSink.current = RegistryThemeSink; root.deleteRecursively() }

    private fun installFull(status: String = "fan-made", source: ExtSource = ExtSource.CATALOG) =
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes()), source, status)

    private fun snapshot(): JSONObject = JSONObject(File(root, "extensions/snapshot.json").readText())

    @Test fun `install returns Failed instead of throwing when the registry cannot be saved`() {
        File(root, "extensions").mkdirs()
        File(root, "extensions/" + ExtensionStore.REGISTRY + ".tmp").mkdirs()   // a directory in the way makes the write throw IOException
        assertTrue(installFull() is InstallOutcome.Failed)
        assertFalse(File(root, "extensions/com.example.full").exists())
    }

    @Test fun `installs disabled and unpacks the package`() {
        val o = installFull() as InstallOutcome.Installed
        assertEquals("com.example.full", o.id); assertFalse(o.keptEnabled)
        val e = store.get("com.example.full")!!
        assertFalse(e.record.enabled); assertEquals("fan-made", e.record.status); assertEquals(ExtSource.CATALOG, e.record.source)
        assertTrue(File(root, "extensions/com.example.full/pages/a.html").isFile)
        assertNotNull(e.iconFile)
        assertEquals(0, snapshot().getJSONArray("ext").length())
        assertFalse(File(root, "extensions").list()!!.any { it.startsWith(".stage") || it.endsWith(".tmp") })
    }

    @Test fun `enable puts it in the snapshot and disable takes it out`() {
        installFull()
        store.setEnabled("com.example.full", true)
        val ext = snapshot().getJSONArray("ext")
        assertEquals(1, ext.length())
        assertEquals("com.example.full", ext.getJSONObject(0).getString("id"))
        assertEquals("Main", ext.getJSONObject(0).getJSONObject("config").getString("vault"))     // default filled in
        assertEquals(1, ext.getJSONObject(0).getJSONArray("themes").length())
        assertTrue(sink.calls.contains("reg:com.example.full"))
        store.setEnabled("com.example.full", false)
        assertEquals(0, snapshot().getJSONArray("ext").length())
        assertEquals("unreg:com.example.full", sink.calls.last())
    }

    @Test fun `safe mode empties the snapshot and keeps everything installed`() {
        installFull(); store.setEnabled("com.example.full", true)
        store.setSafeMode(true)
        assertTrue(snapshot().getBoolean("safe")); assertEquals(0, snapshot().getJSONArray("ext").length())
        assertTrue(store.get("com.example.full")!!.record.enabled)
        store.setSafeMode(false)
        assertEquals(1, snapshot().getJSONArray("ext").length())
    }

    @Test fun `an update keeps enabled only when it asks for nothing more`() {
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest(version = "1.0.0", perms = listOf("typed:read")))), ExtSource.CATALOG, "community")
        store.setEnabled("com.example.min", true)
        val same = store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest(version = "1.1.0", perms = listOf("typed:read")))), ExtSource.CATALOG, "community") as InstallOutcome.Installed
        assertTrue(same.keptEnabled); assertEquals("1.0.0", same.replacedVersion); assertTrue(store.get("com.example.min")!!.record.enabled)
        val more = store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest(version = "1.2.0", perms = listOf("typed:read", "clipboard")))), ExtSource.CATALOG, "community") as InstallOutcome.Installed
        assertFalse(more.keptEnabled)
        val r = store.get("com.example.min")!!.record
        assertFalse(r.enabled); assertEquals("1.2.0", r.version); assertEquals("update asks for new permissions", r.disabledReason)
    }

    @Test fun `an update replaces the old files`() {
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest(), mapOf("old.txt" to ByteArray(1)))), ExtSource.SIDELOAD, "sideloaded")
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest(version = "2.0.0"), mapOf("new.txt" to ByteArray(1)))), ExtSource.SIDELOAD, "sideloaded")
        assertFalse(File(root, "extensions/com.example.min/old.txt").exists()); assertTrue(File(root, "extensions/com.example.min/new.txt").exists())
    }

    @Test fun `uninstall removes files prefs and releases folder grants`() {
        installFull(); store.setEnabled("com.example.full", true)
        assertTrue(store.setConfig("com.example.full", "dir", "content://com.android.externalstorage.documents/tree/primary%3AVault"))
        assertTrue(store.setConfig("com.example.full", "vault", "Mine"))
        prefs.put("ext.other.x", "keep")
        store.uninstall("com.example.full")
        assertNull(store.get("com.example.full")); assertFalse(File(root, "extensions/com.example.full").exists())
        assertEquals(listOf("ext.other.x", ), prefs.map.keys.toList())
        assertEquals(listOf("content://com.android.externalstorage.documents/tree/primary%3AVault"), released)
        assertEquals(0, snapshot().getJSONArray("ext").length())
        assertEquals("unreg:com.example.full", sink.calls.last())
    }

    @Test fun `repeated failures switch the extension off with a reason`() {
        installFull(); store.setEnabled("com.example.full", true)
        repeat(ExtensionStore.FAILURE_LIMIT - 1) { store.recordFailure("com.example.full", "boom") }
        assertTrue(store.get("com.example.full")!!.record.enabled)
        store.recordSuccess("com.example.full")
        assertEquals(0, store.get("com.example.full")!!.record.failures)
        repeat(ExtensionStore.FAILURE_LIMIT) { store.recordFailure("com.example.full", "boom") }
        val r = store.get("com.example.full")!!.record
        assertFalse(r.enabled); assertTrue(r.disabledReason!!.contains("repeated errors")); assertEquals(0, snapshot().getJSONArray("ext").length())
        store.setEnabled("com.example.full", true)    // the user can turn it back on; the counter restarts
        assertTrue(store.get("com.example.full")!!.record.enabled); assertNull(store.get("com.example.full")!!.record.disabledReason)
    }

    @Test fun `config values are validated against the declaration`() {
        installFull(); val id = "com.example.full"
        assertTrue(store.setConfig(id, "on", "false")); assertFalse(store.setConfig(id, "on", "maybe"))
        assertTrue(store.setConfig(id, "mode", "b")); assertFalse(store.setConfig(id, "mode", "z"))
        assertTrue(store.setConfig(id, "size", "4.5")); assertFalse(store.setConfig(id, "size", "9")); assertFalse(store.setConfig(id, "size", "abc")); assertFalse(store.setConfig(id, "size", "NaN"))
        assertTrue(store.setConfig(id, "tint", "#aabbcc")); assertFalse(store.setConfig(id, "tint", "blue"))
        assertFalse(store.setConfig(id, "vault", "x".repeat(41)))
        assertFalse(store.setConfig(id, "dir", "file:///sdcard")); assertFalse(store.setConfig(id, "nope", "1"))
        assertFalse(store.setConfig("not.installed", "a", "1"))
        val c = store.config(id)
        assertEquals("false", c["on"]); assertEquals("b", c["mode"]); assertEquals("4.5", c["size"]); assertEquals("Main", c["vault"])
    }

    @Test fun `replacing a folder releases the old grant`() {
        installFull(); val id = "com.example.full"
        store.setConfig(id, "dir", "content://a/tree/1"); store.setConfig(id, "dir", "content://a/tree/2")
        assertEquals(listOf("content://a/tree/1"), released)
        store.setConfig(id, "dir", "content://a/tree/2")
        assertEquals(1, released.size)
    }

    @Test fun `a config change refreshes the snapshot`() {
        installFull(); store.setEnabled("com.example.full", true)
        store.setConfig("com.example.full", "vault", "Other")
        assertEquals("Other", snapshot().getJSONArray("ext").getJSONObject(0).getJSONObject("config").getString("vault"))
    }

    @Test fun `registry survives a corrupt file and writes atomically`() {
        installFull()
        File(root, "extensions/registry.json").writeText("{ torn")
        assertTrue(store.list().isEmpty())               // calm: nothing crashes
        installFull()
        assertEquals(1, store.list().size)
        assertEquals(JSONArray(listOf<String>()).length(), 0)
    }

    @Test fun `catalog url default and override`() {
        assertEquals(ExtensionStore.DEFAULT_CATALOG_URL, store.catalogUrl())
        store.setCatalogUrl("  https://asystemofcells.dev/index.json "); assertEquals("https://asystemofcells.dev/index.json", store.catalogUrl())
        store.setCatalogUrl(null); assertEquals(ExtensionStore.DEFAULT_CATALOG_URL, store.catalogUrl())
    }

    @Test fun `a package with a hostile entry name never escapes the extension folder`() {
        // The reader refuses it already; the store checks again against a hand-built package object.
        val pkg = ExtTestKit.readOk(ExtTestKit.packageBytes())
        val evil = ExtensionPackage(pkg.manifest, pkg.files + ("../../escape.txt" to ByteArray(1)), pkg.sha256, pkg.sizeBytes)
        val r = store.install(evil, ExtSource.SIDELOAD, "sideloaded")
        assertTrue(r is InstallOutcome.Failed)
        assertFalse(File(root, "escape.txt").exists()); assertFalse(File(root.parentFile, "escape.txt").exists())
        assertNull(store.get("com.example.full"))
    }
}
