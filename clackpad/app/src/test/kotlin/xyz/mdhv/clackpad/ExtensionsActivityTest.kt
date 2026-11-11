package xyz.mdhv.clackpad

import android.app.AlertDialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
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
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtensionsActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: ExtensionStore
    private lateinit var root: File

    @Before fun setUp() {
        root = ExtTestKit.tmp()
        store = ExtensionStore(File(root, "extensions"), MemoryExtPrefs(), hostVersion = 100)
        ExtensionsActivity.testStore = store
        ExtensionsActivity.testOnline = { true }
        ExtensionsActivity.testTransport = null
    }
    @After fun tearDown() { ExtensionsActivity.testStore = null; ExtensionsActivity.testTransport = null; ExtensionsActivity.testOnline = null; root.deleteRecursively() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out }
    private fun open(extId: String? = null) = Robolectric.buildActivity(ExtensionsActivity::class.java, ExtensionsActivity.intent(app, extId)).setup().get()
    private fun texts(a: ExtensionsActivity) = views(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun byTag(a: ExtensionsActivity, tag: String) = views(a.window.decorView).filter { it.tag == tag }
    private fun click(a: ExtensionsActivity, text: String) = views(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == text }.performClick()

    private fun install(id: String, name: String, status: String, perms: List<String> = emptyList(), version: String = "1.0.0", source: ExtSource = ExtSource.CATALOG) {
        val m = ExtTestKit.minimalManifest(id, version, perms).put("name", name).put("author", "Ann")
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(m)), source, status)
    }

    private fun await(cond: () -> Boolean) {
        repeat(100) { shadowOf(Looper.getMainLooper()).idle(); if (cond()) return; Thread.sleep(30) }
        throw AssertionError("timed out")
    }

    @Test fun `empty list shows the actions, safe mode and the source`() {
        val a = open()
        assertTrue(texts(a).containsAll(listOf("Extensions", "Safe mode: disable all", "Browse", "From file", "From link", "Installed", "No extensions installed", "Source")))
        assertEquals(ExtensionStore.DEFAULT_CATALOG_URL, (byTag(a, ExtensionsActivity.TAG_SOURCE).single() as EditText).text.toString())
        assertTrue(byTag(a, ExtensionsActivity.TAG_ROW).isEmpty())
    }

    @Test fun `every control is at least 48dp`() {
        install("com.example.one", "One", "fan-made")
        val a = open(); val d = a.resources.displayMetrics.density
        for (t in listOf(ExtensionsActivity.TAG_BROWSE, ExtensionsActivity.TAG_FROM_FILE, ExtensionsActivity.TAG_FROM_LINK, ExtensionsActivity.TAG_UPDATES, ExtensionsActivity.TAG_SAFE, ExtensionsActivity.TAG_SWITCH)) {
            val v = byTag(a, t).first()
            assertTrue("$t min height", v.minimumHeight >= 48 * d - 1 || (v is TextView && v.minHeight >= 48 * d - 1))
        }
    }

    @Test fun `installed list shows status chips and the enable switch drives the store`() {
        install("com.example.one", "One", "fan-made"); install("com.example.two", "Two", "official"); install("com.example.three", "Three", "sideloaded", source = ExtSource.SIDELOAD)
        val a = open()
        assertEquals(3, byTag(a, ExtensionsActivity.TAG_ROW).size)
        val t = texts(a)
        assertTrue(t.containsAll(listOf("One", "Two", "Three", "fan-made", "official", "sideloaded", "v1.0.0 · Ann")))
        val sw = byTag(a, ExtensionsActivity.TAG_SWITCH).filterIsInstance<Switch>()
        assertEquals(3, sw.size); assertTrue(sw.none { it.isChecked })
        sw[0].isChecked = true
        assertTrue(store.get("com.example.one")!!.record.enabled)
    }

    @Test fun `safe mode switch`() {
        val a = open()
        (byTag(a, ExtensionsActivity.TAG_SAFE).single() as Switch).isChecked = true
        assertTrue(store.safeMode)
    }

    @Test fun `detail shows permissions in plain words and Remove asks first`() {
        install("com.example.one", "One", "fan-made", listOf("typed:read", "uri:obsidian", "net:api.example.com"))
        val a = open("com.example.one")
        val t = texts(a)
        assertTrue(t.toString(), t.any { it.contains("Reads the text you just typed") } && t.any { it.contains("obsidian:") } && t.any { it.contains("api.example.com") })
        assertTrue(t.containsAll(listOf("Permissions", "Remove", "fan-made", "non-commercial")))
        byTag(a, ExtensionsActivity.TAG_REMOVE).single().performClick()
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dlg.isShowing); assertNotNull(store.get("com.example.one"))
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(store.get("com.example.one"))
        assertTrue(texts(a).contains("No extensions installed"))                // back on the list
    }

    @Test fun `detail renders the extension's own options`() {
        val m = ExtTestKit.fullManifest()
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(m)), ExtSource.CATALOG, "fan-made")
        val a = open("com.example.full")
        val t = texts(a)
        assertTrue(t.toString(), t.containsAll(listOf("Options", "Vault", "Vault folder", "Mode", "Not set")))
        val field = views(a.window.decorView).filterIsInstance<EditText>().first { it.contentDescription == "Vault" }
        field.setText("Kept"); field.onFocusChangeListener.onFocusChange(field, false)
        assertEquals("Kept", store.config("com.example.full")["vault"])
        field.setText("x".repeat(60)); field.onFocusChangeListener.onFocusChange(field, false)
        assertEquals("Kept", store.config("com.example.full")["vault"])           // over maxLength: refused and restored
        assertEquals("Kept", field.text.toString())
    }

    @Test fun `source url is validated and persisted`() {
        val a = open()
        val et = byTag(a, ExtensionsActivity.TAG_SOURCE).single() as EditText
        et.setText("https://asystemofcells.dev/index.json"); et.onFocusChangeListener.onFocusChange(et, false)
        assertEquals("https://asystemofcells.dev/index.json", store.catalogUrl())
        et.setText("http://insecure.example/index.json"); et.onFocusChangeListener.onFocusChange(et, false)
        assertEquals("https://asystemofcells.dev/index.json", store.catalogUrl()); assertEquals("https://asystemofcells.dev/index.json", et.text.toString())
        click(a, "Reset")
        assertEquals(ExtensionStore.DEFAULT_CATALOG_URL, store.catalogUrl())
    }

    // ── browse
    private fun catalogJson(vararg e: JSONObject) = JSONObject().put("schema", "clackpad-catalog/1").put("extensions", JSONArray(e.toList())).toString()
    private fun entry(id: String, name: String, bytes: ByteArray, status: String = "fan-made", version: String = "1.0.0") = JSONObject()
        .put("id", id).put("name", name).put("version", version).put("author", "Fan").put("description", "does a thing").put("permissions", JSONArray(listOf("clipboard")))
        .put("package", "https://example.com/$id.cpx").put("sha256", sha256Hex(bytes)).put("status", status).put("noncommercial", true)

    @Test fun `browse lists the catalog, marks installed ones and downloads through a verified confirmation`() {
        val pkg = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.fan", "1.0.0", listOf("clipboard")).put("name", "Fan Thing"))
        val routes = mapOf(ExtensionStore.DEFAULT_CATALOG_URL to TransportResult.Ok(catalogJson(entry("com.example.fan", "Fan Thing", pkg)).toByteArray()),
            "https://example.com/com.example.fan.cpx" to TransportResult.Ok(pkg))
        val asked = ArrayList<String>()
        ExtensionsActivity.testTransport = ExtTransport { u, _, _ -> asked += u; routes[u] ?: TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        val a = open()
        assertTrue("nothing is fetched until Browse is opened", asked.isEmpty())
        byTag(a, ExtensionsActivity.TAG_BROWSE).single().performClick()
        await { texts(a).contains("Fan Thing") }
        assertTrue(texts(a).containsAll(listOf("fan-made", "non-commercial", "does a thing", "clipboard")))
        assertEquals(listOf(ExtensionStore.DEFAULT_CATALOG_URL), asked)
        click(a, "Install")
        await { ShadowDialog.getLatestDialog() != null && (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true }
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        val dt = views(dlg.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(dt.toString(), dt.any { it.startsWith("Install Fan Thing") } && dt.any { it.contains("sha256") } && dt.any { it.contains("Installs turned off") } && dt.any { it.contains("clipboard", ignoreCase = true) })
        assertFalse("a catalog package carries no sideload warning", dt.any { it.contains("not reviewed") })
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val inst = store.get("com.example.fan")!!
        assertFalse(inst.record.enabled); assertEquals("fan-made", inst.record.status); assertEquals(ExtSource.CATALOG, inst.record.source)
    }

    @Test fun `browse states offline and unavailable are calm`() {
        ExtensionsActivity.testOnline = { false }
        val a = open(); byTag(a, ExtensionsActivity.TAG_BROWSE).single().performClick()
        await { texts(a).contains("Offline") }
        ExtensionsActivity.testOnline = { true }
        ExtensionsActivity.testTransport = ExtTransport { _, _, _ -> TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        click(a, "Try again")
        await { texts(a).contains("Catalog unavailable") }
    }

    @Test fun `check for updates only offers newer versions`() {
        install("com.example.fan", "Fan Thing", "fan-made")
        val newer = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.fan", "1.1.0", listOf("clipboard")))
        ExtensionsActivity.testTransport = ExtTransport { u, _, _ -> if (u == ExtensionStore.DEFAULT_CATALOG_URL) TransportResult.Ok(catalogJson(entry("com.example.fan", "Fan Thing", newer, version = "1.1.0")).toByteArray()) else TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        val a = open(); byTag(a, ExtensionsActivity.TAG_UPDATES).single().performClick()
        await { texts(a).contains("Update") }
        // same version: nothing to update, back on the list
        val same = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.fan", "1.0.0"))
        ExtensionsActivity.testTransport = ExtTransport { u, _, _ -> if (u == ExtensionStore.DEFAULT_CATALOG_URL) TransportResult.Ok(catalogJson(entry("com.example.fan", "Fan Thing", same)).toByteArray()) else TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        val b = open(); byTag(b, ExtensionsActivity.TAG_UPDATES).single().performClick()
        await { texts(b).contains("Installed") && texts(b).contains("Browse") && texts(b).contains("Source") }
    }

    @Test fun `a sideloaded package gets the stronger warning and the sha`() {
        val a = open()
        val pkg = ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.side", "1.0.0", listOf("typed:read", "uri:https"))))
        a.confirmInstall(pkg, ExtSource.SIDELOAD, "sideloaded")
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        val dt = views(dlg.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(dt.toString(), dt.any { it.contains("not reviewed") } && dt.any { it.contains(pkg.sha256.take(16)) } && dt.any { it.contains("sideloaded") })
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertNull(store.get("com.example.side"))                              // cancel installs nothing
    }

    @Test fun `back from detail returns to the list`() {
        install("com.example.one", "One", "fan-made")
        val a = open("com.example.one")
        a.onBackPressed()
        assertTrue(texts(a).contains("Installed"))
        assertFalse(a.isFinishing)
        a.onBackPressed(); assertTrue(a.isFinishing)
    }
}
