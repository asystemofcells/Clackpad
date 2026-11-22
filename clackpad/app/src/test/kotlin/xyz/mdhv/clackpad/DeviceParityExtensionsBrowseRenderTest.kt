package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Extensions > Browse and the catalog detail at phone density (405 dp, xxhdpi), with a catalog that uses category,
 * tags, size and icons. Always runs the structural checks (Browse and detail build, nothing throws); writes
 * `build/device-parity/extensions_browse_*.png` when `-Dskinparity=1` is set, like the other device-parity renders.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityExtensionsBrowseRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: ExtensionStore
    private val host = "https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad"

    @Before fun setUp() {
        ExtensionRegistry.resetForTest()
        File(app.filesDir, "extensions").deleteRecursively()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        store = ExtensionStore.forContext(app)
        ExtensionsActivity.testStore = store
        ExtensionsActivity.testOnline = { true }
    }
    @After fun tearDown() { ExtensionsActivity.testStore = null; ExtensionsActivity.testTransport = null; ExtensionsActivity.testOnline = null; ExtensionRegistry.resetForTest() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out }

    private fun draw(a: Activity, name: String) {
        if (System.getProperty("skinparity") == null) return
        val dm = app.resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun idle(cond: () -> Boolean) {
        repeat(100) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); if (cond()) return; Thread.sleep(20) }
    }

    private fun entry(id: String, name: String, cat: String, tags: List<String>, perms: List<String>, desc: String, status: String, icon: Boolean) = JSONObject()
        .put("id", id).put("name", name).put("version", "1.1.0").put("author", "A System of Cells").put("description", desc)
        .put("permissions", JSONArray(perms)).put("package", "https://example.com/$id.cpx").put("sha256", "0".repeat(64))
        .put("status", status).put("noncommercial", status == "fan-made").put("minClackpad", 51).put("category", cat).put("tags", JSONArray(tags)).put("size", 6893)
        .put("homepage", "https://github.com/mbaliga/asystemofcells/tree/main/extensions/clackpad")
        .also { if (icon) it.put("icon", "$host/$id.png") }

    @Test fun `Browse and the catalog detail build and render at phone density`() {
        val png = CatalogIconsTest().png(96, 96)
        val cat = JSONObject().put("schema", "clackpad-catalog/1").put("extensions", JSONArray(listOf(
            entry("dev.example.frets", "Raised frets", "typing", listOf("suggestions", "frets"), listOf("suggestions:surface"), "Predicted words on the fret bars", "fan-made", true),
            entry("dev.example.obsidian", "Send to Obsidian", "productivity", listOf("notes", "obsidian"), listOf("typed:read", "clipboard", "folder:write", "uri:obsidian"), "Sends text to your own vault as notes", "community", false),
            entry("dev.example.night", "Midnight palette", "appearance", listOf("theme"), emptyList(), "A calm dark theme pack", "official", true)))).toString()
        ExtensionsActivity.testTransport = ExtTransport { u, _, _ ->
            when { u == ExtensionStore.DEFAULT_CATALOG_URL -> TransportResult.Ok(cat.toByteArray()); u.endsWith("frets.png") -> TransportResult.Ok(png); else -> TransportResult.Failure(TransportResult.Kind.HTTP, 404) }
        }
        val a = Robolectric.buildActivity(ExtensionsActivity::class.java, ExtensionsActivity.intent(app, null)).setup().visible().get()
        views(a.window.decorView).first { it.tag == ExtensionsActivity.TAG_BROWSE }.performClick()
        idle { views(a.window.decorView).any { it.tag == ExtensionsActivity.TAG_SEARCH } }
        idle { views(a.window.decorView).filterIsInstance<android.widget.ImageView>().any { it.visibility == View.VISIBLE && it.drawable != null } }
        draw(a, "extensions_browse_phone.png")
        assertTrue(views(a.window.decorView).count { it.tag == ExtensionsActivity.TAG_ROW } == 3)

        (views(a.window.decorView).first { it.tag == ExtensionsActivity.TAG_SEARCH } as EditText).setText("obsidian")
        draw(a, "extensions_browse_search_phone.png")
        assertTrue(views(a.window.decorView).count { it.tag == ExtensionsActivity.TAG_ROW } == 1)

        views(a.window.decorView).first { it.tag == ExtensionsActivity.TAG_ROW }.performClick()
        draw(a, "extensions_catalog_detail_phone.png")
        assertTrue(views(a.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Permissions" })
    }
}
