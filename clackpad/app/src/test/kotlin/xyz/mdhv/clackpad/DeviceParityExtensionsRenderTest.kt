package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import java.io.File
import org.json.JSONArray
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The Extensions section at phone density (405 dp wide, xxhdpi): empty, three installed (one fan-made, one off with a
 * reason), a detail screen with permissions and options, the install confirmation (sideloaded, with the stronger
 * warning), Browse, and an extension's own tab in the Tools Panel. Gated like every device-parity render
 * (`-Dskinparity=1`); writes `build/device-parity/extensions_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityExtensionsRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: ExtensionStore
    private lateinit var root: File

    @Before fun setUp() {
        ExtensionRegistry.resetForTest()
        root = ExtTestKit.tmp()
        File(app.filesDir, "extensions").deleteRecursively()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        // the real, app-private store: the Tools Panel reads the snapshot it writes
        store = ExtensionStore.forContext(app)
        ExtensionsActivity.testStore = store
        ExtensionsActivity.testOnline = { true }
    }
    @After fun tearDown() { ExtensionsActivity.testStore = null; ExtensionsActivity.testTransport = null; ExtensionsActivity.testOnline = null; ExtensionRegistry.resetForTest() }

    private fun save(b: Bitmap, name: String) { File(DeviceParityHarness.outDir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    private fun drawView(decor: View, w: Int, h: Int, name: String) {
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, w, decor.measuredHeight.coerceAtLeast(1))
        val bmp = Bitmap.createBitmap(w, decor.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.BLACK); decor.draw(c); save(bmp, name)
    }

    private fun draw(a: Activity, name: String) {
        val dm = app.resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp)); save(bmp, name)
    }

    private fun install(id: String, name: String, status: String, perms: List<String>, source: ExtSource, version: String = "1.0.0", description: String = "d") {
        val m = ExtTestKit.minimalManifest(id, version, perms).put("name", name).put("author", "mbaliga").put("description", description)
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(m)), source, status)
    }

    private fun renderAll(prefix: String) {
        val open = { id: String? -> Robolectric.buildActivity(ExtensionsActivity::class.java, ExtensionsActivity.intent(app, id)).setup().visible().get() }
        draw(open(null), "${prefix}_empty.png")

        install("dev.asystemofcells.frets", "Fret Suggestions", "fan-made", listOf("typed:read", "suggestions:surface"), ExtSource.CATALOG, "0.3.0", "Predicted words on the silver frets")
        install("dev.asystemofcells.obsidian", "Send to Obsidian", "fan-made", listOf("typed:read", "uri:obsidian", "folder:write"), ExtSource.CATALOG, "1.2.0", "Send what you typed to a vault")
        install("com.example.palette", "Midnight Palette", "sideloaded", emptyList(), ExtSource.SIDELOAD, "2.0.1", "A theme pack")
        store.setEnabled("dev.asystemofcells.obsidian", true)
        store.setEnabled("com.example.palette", true)
        store.recordFailure("com.example.palette", "boom"); repeat(ExtensionStore.FAILURE_LIMIT) { store.recordFailure("com.example.palette", "boom") }
        draw(open(null), "${prefix}_three.png")

        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.fullManifest().put("id", "dev.asystemofcells.obsidian").put("name", "Send to Obsidian").put("author", "mbaliga"))), ExtSource.CATALOG, "fan-made")
        store.setEnabled("dev.asystemofcells.obsidian", true)
        draw(open("dev.asystemofcells.obsidian"), "${prefix}_detail.png")

        val a = open(null)
        a.confirmInstall(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.new", "1.0.0", listOf("typed:read", "clipboard", "uri:https", "net:api.example.com")).put("name", "Quick Capture"))), ExtSource.SIDELOAD, "sideloaded")
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        drawView(dlg.window!!.decorView, app.resources.displayMetrics.widthPixels, app.resources.displayMetrics.heightPixels, "${prefix}_install_dialog.png")
        dlg.dismiss()

        val pkg = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("dev.asystemofcells.hello", "1.0.0", listOf("clipboard")).put("name", "Hello Fan"))
        val entry = { id: String, n: String, st: String, p: List<String> -> org.json.JSONObject().put("id", id).put("name", n).put("version", "1.0.0").put("author", "mbaliga").put("description", "Calm, fan-made, free")
            .put("permissions", JSONArray(p)).put("package", "https://example.com/$id.cpx").put("sha256", sha256Hex(pkg)).put("status", st).put("noncommercial", st == "fan-made") }
        val cat = org.json.JSONObject().put("schema", "clackpad-catalog/1").put("extensions", JSONArray(listOf(
            entry("dev.asystemofcells.frets", "Fret Suggestions", "fan-made", listOf("typed:read", "suggestions:surface")),
            entry("dev.asystemofcells.hello", "Hello Fan", "community", listOf("clipboard")),
            entry("dev.asystemofcells.core", "Clackpad Extras", "official", emptyList())))).toString()
        ExtensionsActivity.testTransport = ExtTransport { _, _, _ -> TransportResult.Ok(cat.toByteArray()) }
        val b = open(null)
        b.findViewById<View>(android.R.id.content).let { }
        (b.window.decorView.let { v -> ArrayList<View>().also { l -> fun walk(x: View) { l += x; if (x is android.view.ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i)) }; walk(v) } }).first { it.tag == ExtensionsActivity.TAG_BROWSE }.performClick()
        repeat(100) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
        draw(b, "${prefix}_browse.png")
    }

    private fun panelManifest() = ExtTestKit.fullManifest().put("id", "dev.asystemofcells.obsidian").put("name", "Send to Obsidian").put("author", "mbaliga").also {
        it.getJSONObject("contributes").getJSONArray("toolsTab").getJSONObject(0).put("title", "Obsidian").put("icon", "Ob").put("ui", JSONArray("""[
          {"type":"text","text":"Send to Obsidian","style":"title"},
          {"type":"field","config":"vault","label":"Vault"},
          {"type":"button","label":"Send as note","action":"obs","primary":true},
          {"type":"row","children":[{"type":"button","label":"Save to vault","action":"save"},{"type":"button","label":"Copy","action":"cpy"}]},
          {"type":"text","text":"Nothing leaves this device except through Obsidian.","style":"caption"}]"""))
    }

    private fun panelRender(prefix: String) {
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(panelManifest())), ExtSource.CATALOG, "fan-made")
        store.setEnabled("dev.asystemofcells.obsidian", true)
        ExtensionRegistry.resetForTest()
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, "clip")
        DeviceParityHarness.snap(f, "${prefix}_panel_nav.png")
        DeviceParityHarness.openTab(f, "ext:dev.asystemofcells.obsidian:t")
        DeviceParityHarness.snap(f, "${prefix}_panel_tab.png")
    }

    @Test fun `render the extension tab in the Tools Panel`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        panelRender("extensions_phone")
    }

    @Test fun `render Extensions at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("extensions_phone")
    }
}
