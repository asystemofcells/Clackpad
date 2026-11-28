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
        assertTrue(texts(a).containsAll(listOf("fan-made", "non-commercial", "does a thing", "Reads or writes the clipboard, when you tap")))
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

    // ───────────── rich Browse and catalog detail ─────────────

    private val iconHost = "https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad"
    private fun rich(id: String, name: String, cat: String?, tags: List<String>, perms: List<String>, desc: String = "does a thing", extra: JSONObject.() -> Unit = {}): JSONObject =
        JSONObject().put("id", id).put("name", name).put("version", "1.0.0").put("author", "Fan").put("description", desc).put("permissions", JSONArray(perms))
            .put("package", "https://example.com/$id.cpx").put("sha256", "0".repeat(64)).put("status", "fan-made").put("noncommercial", true)
            .also { o -> cat?.let { o.put("category", it) }; if (tags.isNotEmpty()) o.put("tags", JSONArray(tags)); o.extra() }

    private fun richCatalog() = catalogJson(
        rich("com.example.frets", "Raised frets", "typing", listOf("suggestions", "frets"), listOf("suggestions:surface"), "Predicted words on the fret bars") {
            put("size", 6893); put("minClackpad", 51); put("homepage", "https://github.com/mbaliga/asystemofcells"); put("icon", "$iconHost/frets.png") },
        rich("com.example.obsidian", "Send to Obsidian", "productivity", listOf("notes"), listOf("typed:read", "clipboard", "uri:obsidian"), "Sends text to your vault"),
        rich("com.example.plain", "Plain thing", null, emptyList(), emptyList(), "Nothing special"))

    private fun openBrowse(transport: (String) -> TransportResult): ExtensionsActivity {
        ExtensionsActivity.testTransport = ExtTransport { u, _, _ -> transport(u) }
        val a = open(); byTag(a, ExtensionsActivity.TAG_BROWSE).single().performClick()
        await { byTag(a, ExtensionsActivity.TAG_SEARCH).isNotEmpty() }
        return a
    }
    private val noIcons: (String) -> TransportResult = { u -> if (u == ExtensionStore.DEFAULT_CATALOG_URL) TransportResult.Ok(richCatalog().toByteArray()) else TransportResult.Failure(TransportResult.Kind.HTTP, 404) }

    @Test fun `browse shows search, only the categories present, a count and plain-language permission lines`() {
        val a = openBrowse(noIcons)
        val chips = byTag(a, ExtensionsActivity.TAG_CATEGORY).map { (it as TextView).text.toString() }
        assertEquals(listOf("All", "Typing", "Productivity"), chips)
        assertEquals("3 of 3", (byTag(a, ExtensionsActivity.TAG_COUNT).single() as TextView).text.toString())
        val t = texts(a)
        assertTrue(t.toString(), t.containsAll(listOf("Raised frets", "Send to Obsidian", "Plain thing", "No permissions", "Shows suggestions on the fret bars")))
        // the riskiest permission leads, the rest are counted, and sensitive ones are amber
        val line = views(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString().startsWith("Reads the text you just typed") }
        assertTrue(line.text.toString(), line.text.toString().endsWith("+2 more"))
        assertEquals(android.graphics.Color.parseColor("#F6AD55"), line.currentTextColor)
        assertEquals(3, byTag(a, ExtensionsActivity.TAG_ROW).size)
    }

    @Test fun `search and category chips filter the rows and the count`() {
        val a = openBrowse(noIcons)
        val search = byTag(a, ExtensionsActivity.TAG_SEARCH).single() as EditText
        search.setText("OBSIDIAN")
        assertEquals(1, byTag(a, ExtensionsActivity.TAG_ROW).size)
        assertEquals("1 of 3", (byTag(a, ExtensionsActivity.TAG_COUNT).single() as TextView).text.toString())
        search.setText("hardware-nothing")
        assertTrue(texts(a).contains("No matches"))
        search.setText("frets")                                   // a tag and part of the name
        assertEquals(1, byTag(a, ExtensionsActivity.TAG_ROW).size)
        search.setText("")
        byTag(a, ExtensionsActivity.TAG_CATEGORY).first { (it as TextView).text == "Productivity" }.performClick()
        assertEquals(1, byTag(a, ExtensionsActivity.TAG_ROW).size); assertTrue(texts(a).contains("Send to Obsidian"))
        byTag(a, ExtensionsActivity.TAG_CATEGORY).first { (it as TextView).text == "All" }.performClick()
        assertEquals(3, byTag(a, ExtensionsActivity.TAG_ROW).size)
    }

    @Test fun `a catalog without the new fields shows All only and every row`() {
        val a = openBrowse { u -> if (u == ExtensionStore.DEFAULT_CATALOG_URL) TransportResult.Ok(catalogJson(entry("com.example.fan", "Fan Thing", ByteArray(1))).toByteArray()) else TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        assertEquals(listOf("All"), byTag(a, ExtensionsActivity.TAG_CATEGORY).map { (it as TextView).text.toString() })
        assertEquals(1, byTag(a, ExtensionsActivity.TAG_ROW).size)
    }

    @Test fun `tapping a row opens the detail and back keeps the search and filter`() {
        val a = openBrowse(noIcons)
        (byTag(a, ExtensionsActivity.TAG_SEARCH).single() as EditText).setText("fret")
        byTag(a, ExtensionsActivity.TAG_CATEGORY).first { (it as TextView).text == "Typing" }.performClick()
        byTag(a, ExtensionsActivity.TAG_ROW).single().performClick()
        val t = texts(a)
        assertTrue(t.toString(), t.containsAll(listOf("Raised frets", "v1.0.0 · Fan", "fan-made", "non-commercial", "Typing", "Predicted words on the fret bars",
            "Size", "6.7 KB", "Requires", "Clackpad build 51 or newer", "Homepage", "github.com/mbaliga/asystemofcells", "Permissions", "Install")))
        assertTrue("tags are shown", t.containsAll(listOf("suggestions", "frets")))
        assertTrue("browse chrome is gone in the detail", byTag(a, ExtensionsActivity.TAG_SEARCH).isEmpty())
        a.onBackPressed()
        assertFalse(a.isFinishing)
        assertEquals("fret", (byTag(a, ExtensionsActivity.TAG_SEARCH).single() as EditText).text.toString())
        assertTrue((byTag(a, ExtensionsActivity.TAG_CATEGORY).first { (it as TextView).text == "Typing" }).isSelected)
        assertEquals(1, byTag(a, ExtensionsActivity.TAG_ROW).size)
        a.onBackPressed()                                         // Browse -> list
        assertTrue(texts(a).contains("Installed"))
    }

    @Test fun `the detail lists every permission with the sensitive ones in amber and opens only an https homepage`() {
        val a = openBrowse(noIcons)
        byTag(a, ExtensionsActivity.TAG_ROW).first { views(it).filterIsInstance<TextView>().any { t -> t.text == "Send to Obsidian" } }.performClick()
        val tvs = views(a.window.decorView).filterIsInstance<TextView>()
        val amber = android.graphics.Color.parseColor("#F6AD55")
        for (s in listOf("Reads the text you just typed, when you tap its button", "Reads or writes the clipboard, when you tap", "Opens obsidian: links in other apps"))
            assertEquals(s, amber, tvs.first { it.text.toString().endsWith(s) }.currentTextColor)
        assertTrue("no homepage row when the entry has none", byTag(a, ExtensionsActivity.TAG_HOMEPAGE).isEmpty())
        a.onBackPressed()
        byTag(a, ExtensionsActivity.TAG_ROW).first { views(it).filterIsInstance<TextView>().any { t -> t.text == "Raised frets" } }.performClick()
        byTag(a, ExtensionsActivity.TAG_HOMEPAGE).single().performClick()
        val started = shadowOf(a).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, started.action); assertEquals("https://github.com/mbaliga/asystemofcells", started.dataString)
    }

    @Test fun `browse and detail controls are 48dp, labelled for TalkBack, and icons have a description`() {
        val a = openBrowse(noIcons); val d = a.resources.displayMetrics.density
        for (v in byTag(a, ExtensionsActivity.TAG_CATEGORY) + byTag(a, ExtensionsActivity.TAG_ACTION) + byTag(a, ExtensionsActivity.TAG_SEARCH)) {
            assertTrue("${v.tag} height", (v as TextView).minHeight >= 48 * d - 1)
            assertFalse(v.contentDescription.isNullOrBlank())
        }
        assertEquals("Install Raised frets", byTag(a, ExtensionsActivity.TAG_ACTION).first().contentDescription.toString())
        for (i in byTag(a, ExtensionsActivity.TAG_ICON)) assertTrue(i.contentDescription.toString().endsWith(" icon"))
        for (r in byTag(a, ExtensionsActivity.TAG_ROW)) assertTrue(r.isClickable && r.minimumHeight >= 48 * d)
        byTag(a, ExtensionsActivity.TAG_ROW).first().performClick()
        for (v in byTag(a, ExtensionsActivity.TAG_ACTION)) assertTrue((v as TextView).minHeight >= 48 * d - 1)
    }

    @Test fun `an installed entry shows Installed and a newer one shows Update in the row and the detail`() {
        install("com.example.frets", "Raised frets", "fan-made", emptyList(), version = "0.9.0")
        install("com.example.plain", "Plain thing", "fan-made", emptyList(), version = "1.0.0")
        val a = openBrowse(noIcons)
        assertTrue(texts(a).containsAll(listOf("Update", "Installed")))
        assertEquals("Update Raised frets", byTag(a, ExtensionsActivity.TAG_ACTION).first().contentDescription.toString())   // updates are listed first
        byTag(a, ExtensionsActivity.TAG_ROW).first().performClick()
        assertTrue(texts(a).contains("Update"))
    }

    @Test fun `icons load from the catalog host once, only while Browse is open, and reopening makes no repeat request`() {
        val png = CatalogIconsTest().png(48, 48)
        val asked = ArrayList<String>()
        val t: (String) -> TransportResult = { u -> asked += u; if (u == "$iconHost/frets.png") TransportResult.Ok(png) else noIcons(u) }
        ExtensionsActivity.testTransport = ExtTransport { u, _, _ -> t(u) }
        val a = open()
        assertTrue(asked.isEmpty())
        byTag(a, ExtensionsActivity.TAG_BROWSE).single().performClick()
        await { asked.contains("$iconHost/frets.png") }
        assertEquals(1, asked.count { it == "$iconHost/frets.png" })
        await { views(a.window.decorView).filterIsInstance<android.widget.ImageView>().any { it.visibility == View.VISIBLE && it.drawable != null } }
        // a second visit (a new screen) reads the cache
        val a2 = open(); byTag(a2, ExtensionsActivity.TAG_BROWSE).single().performClick()
        await { byTag(a2, ExtensionsActivity.TAG_SEARCH).isNotEmpty() }
        await { views(a2.window.decorView).filterIsInstance<android.widget.ImageView>().any { it.visibility == View.VISIBLE && it.drawable != null } }
        assertEquals(1, asked.count { it == "$iconHost/frets.png" })
    }

    @Test fun `an icon on a foreign host is never requested and a failing icon leaves the placeholder`() {
        val cat = catalogJson(
            rich("com.example.evil", "Evil icon", null, emptyList(), emptyList()) { put("icon", "https://tracker.example.net/i.png") },
            rich("com.example.broken", "Broken icon", null, emptyList(), emptyList()) { put("icon", "$iconHost/broken.png") })
        val asked = ArrayList<String>()
        val a = openBrowse { u -> asked += u; if (u == ExtensionStore.DEFAULT_CATALOG_URL) TransportResult.Ok(cat.toByteArray()) else TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        await { asked.contains("$iconHost/broken.png") }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(asked.any { it.contains("tracker.example.net") })
        assertEquals(2, byTag(a, ExtensionsActivity.TAG_ROW).size)
        assertTrue(texts(a).containsAll(listOf("E", "B")))                       // the first-letter placeholders
        assertTrue(views(a.window.decorView).filterIsInstance<android.widget.ImageView>().none { iv ->
            iv.visibility == View.VISIBLE && generateSequence(iv.parent) { it.parent }.filterIsInstance<View>().none { it.tag == "section-tabs" }   // the section tab icons are not catalogue icons
        })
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
