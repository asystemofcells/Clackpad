package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The two externally installable example extensions (repo folder `extensions/`, NOT bundled in the app): the built,
 * committed `.cpx` packages are loaded exactly as a user's install would, switched on, and exercised end to end:
 * registered contributions, the Obsidian tab, the bytes `sendTyped` / `sendClipboard` would write in every mode (through
 * the real [ExtensionFolderWriter] merge rules on an in-memory folder), and the privacy gate. Gated renders (`-Dskinparity=1`)
 * write `build/device-parity/example_*.png` at 405 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExampleExtensionsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: ExtensionStore

    private val repo = listOf(File("../../extensions"), File("../extensions"), File("extensions")).first { File(it, "index.json").isFile }
    private val frets = "dev.asystemofcells.frets.raised"
    private val obsidian = "dev.asystemofcells.sendto.obsidian"
    private val vaultUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FMyVault"

    private fun cpx(id: String): ByteArray = File(repo, "dist").listFiles()!!.first { it.name.startsWith("$id-") && it.name.endsWith(".cpx") }.readBytes()

    @Before fun setUp() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        ExtensionRegistry.resetForTest()
        File(app.filesDir, "extensions").deleteRecursively()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        store = ExtensionStore.forContext(app)
        ExtensionsActivity.testStore = store
    }
    @After fun tearDown() { ExtensionsActivity.testStore = null; ExtensionRegistry.resetForTest() }

    private fun install(id: String, enable: Boolean = true): InstallOutcome {
        val pkg = (ExtensionPackageReader.read(cpx(id), BuildConfig.VERSION_CODE) as? PackageResult.Ok)?.pkg ?: error("package $id does not load")
        return store.install(pkg, ExtSource.CATALOG, if (id == frets) "fan-made" else "community").also { if (enable) store.setEnabled(id, true); reload() }
    }

    private fun reload() { ExtensionRegistry.resetForTest(); ExtensionRegistry.attach(app.filesDir); ExtensionRegistry.refreshIfChanged() }

    // ── the packages themselves ─────────────────────────────────────────────

    @Test fun `both packages load, install switched off, and contribute nothing until enabled`() {
        for (id in listOf(frets, obsidian)) {
            val r = ExtensionPackageReader.read(cpx(id), BuildConfig.VERSION_CODE)
            assertTrue("$id: $r", r is PackageResult.Ok)
            val out = install(id, enable = false)
            assertTrue(out.toString(), out is InstallOutcome.Installed)
            assertFalse(store.get(id)!!.record.enabled)
        }
        assertNull(ExtensionRegistry.surfaceFor("frets")); assertTrue(ExtensionRegistry.toolsTabs().isEmpty())
        store.setEnabled(frets, true); store.setEnabled(obsidian, true); reload()
        assertEquals(frets, ExtensionRegistry.surfaceFor("frets")!!.extId)
        assertEquals(listOf("ext:$obsidian:main"), ExtensionRegistry.toolsTabs().map { it.navId })
        assertEquals(listOf("sendTyped", "sendClipboard", "openInObsidian", "connect"), ExtensionRegistry.actions().filter { it.extId == obsidian }.map { it.spec.id })
    }

    @Test fun `the packages carry their licence and notice and no third-party marks`() {
        for (id in listOf(frets, obsidian)) {
            val pkg = (ExtensionPackageReader.read(cpx(id), BuildConfig.VERSION_CODE) as PackageResult.Ok).pkg
            assertTrue(pkg.files.keys.containsAll(listOf("extension.json", "icon.png", "LICENSE", "NOTICE.md", "README.md", "CHANGELOG.md")))
            assertEquals("MIT", pkg.manifest.license)
            val notice = pkg.files.getValue("NOTICE.md").decodeToString()
            assertTrue(notice.contains("not affiliated", ignoreCase = true)); assertTrue(notice.contains("trademarks", ignoreCase = true))
            for ((name, bytes) in pkg.files) if (name.endsWith(".md") || name.endsWith(".json") || name == "LICENSE") {
                val t = bytes.decodeToString().lowercase()
                for (mark in listOf("blackberry", "research in motion", "rim ")) assertFalse("$id/$name mentions $mark", t.contains(mark))
            }
        }
        val m = (ExtensionPackageReader.read(cpx(frets), BuildConfig.VERSION_CODE) as PackageResult.Ok).pkg.manifest
        assertTrue(m.description.contains("inspired by"))
    }

    @Test fun `the catalog index lists both with the real sha256 and parses in the app`() {
        val text = File(repo, "index.json").readText()
        val r = CatalogClient.parse(text, BuildConfig.VERSION_CODE) as CatalogResult.Ok
        assertEquals(0, r.skipped)
        assertEquals(listOf(frets, obsidian).sorted(), r.entries.map { it.id })
        for (e in r.entries) {
            val bytes = cpx(e.id)
            assertEquals(e.id, sha256Hex(bytes), e.sha256)
            assertTrue(e.noncommercial)
            val m = (ExtensionPackageReader.read(bytes, BuildConfig.VERSION_CODE) as PackageResult.Ok).pkg.manifest
            assertEquals(m.version, e.version); assertEquals(m.permissions.toSet(), e.permissions.toSet())
            assertTrue(e.packageUrl.startsWith("https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/dist/"))
        }
        assertEquals("fan-made", r.entries.first { it.id == frets }.status)
    }

    // ── fret suggestions ────────────────────────────────────────────────────

    @Test fun `the frets extension registers a surface that follows its options`() {
        install(frets)
        fun eff(): SuggestionSurfaceSpec { reload(); return ExtensionRegistry.surfaceFor("frets")!!.spec.resolved(ExtensionRegistry.live(frets)!!.config) }
        val d = eff()
        assertEquals(3, d.maxCandidates); assertEquals("both", d.gesture); assertEquals("above-next-letter", d.layout); assertTrue(d.keepStrip)
        assertEquals(12, d.fontSizeSp); assertEquals("text", d.colorRole); assertTrue(d.showOnLandscape); assertEquals("host", d.acceptSource)
        assertEquals("plate", d.look)
        assertTrue(store.setConfig(frets, "look", "text")); assertEquals("text", eff().look)
        assertFalse(store.setConfig(frets, "look", "neon")); assertTrue(store.setConfig(frets, "look", "plate"))
        assertTrue(store.setConfig(frets, "count", "5")); assertTrue(store.setConfig(frets, "gesture", "flick-up"))
        assertTrue(store.setConfig(frets, "placement", "even")); assertTrue(store.setConfig(frets, "keepStrip", "false"))
        assertTrue(store.setConfig(frets, "fontSize", "15")); assertTrue(store.setConfig(frets, "colorRole", "accent")); assertTrue(store.setConfig(frets, "landscape", "false"))
        val e = eff()
        assertEquals(5, e.maxCandidates); assertEquals("flick-up", e.gesture); assertEquals("even", e.layout); assertFalse(e.keepStrip)
        assertEquals(15, e.fontSizeSp); assertEquals("accent", e.colorRole); assertFalse(e.showOnLandscape)
        for ((k, v) in listOf("count" to "0", "count" to "6", "gesture" to "shake", "placement" to "diagonal", "fontSize" to "7", "fontSize" to "19", "keepStrip" to "maybe"))
            assertFalse("$k=$v must be refused", store.setConfig(frets, k, v))
        assertEquals(listOf("suggestions:surface"), store.get(frets)!!.manifest.permissions)
    }

    // ── Send to Obsidian: the files it would write ──────────────────────────

    /** An in-memory vault folder that applies the same create / append / unique-name rules as [ExtensionFolderWriter]. */
    private class FakeVault(val env: ExtTestKit.FakeEnv) : ExtActionEnv {
        val files = LinkedHashMap<String, ByteArray>()
        override fun clipboardText() = env.clipboardText()
        override fun insertText(text: String) = false
        override fun openUri(uri: String) = env.openUri(uri)
        override fun share(text: String, subject: String) = false
        override fun copy(text: String) = false
        override fun launchPage(extId: String, page: String) = false
        override fun nowMillis() = env.now
        override fun saveToFolder(folderUri: String, fileName: String, content: String, append: Boolean): Boolean {
            val hit = files[fileName]
            if (append && hit != null) files[fileName] = ExtensionFolderWriter.appended(hit, content)
            else files[ExtensionFolderWriter.uniqueName(fileName, files.keys)] = content.toByteArray(Charsets.UTF_8)
            return true
        }
        fun text(name: String) = files[name]?.toString(Charsets.UTF_8)
    }

    private fun send(vault: FakeVault, action: String, text: String?, gesture: ExtGestureContext = ExtGestureContext(false, text, null)): ActionResult {
        reload()
        return ActionRunner(vault).run(ExtensionRegistry.live(obsidian)!!, action, emptyMap(), gesture)
    }

    private fun setup(vararg opts: Pair<String, String>): FakeVault {
        if (store.get(obsidian) != null) store.uninstall(obsidian)       // every call starts from the shipped defaults
        install(obsidian)
        assertTrue(store.setConfig(obsidian, "dir", vaultUri))
        for ((k, v) in opts) assertTrue("$k=$v", store.setConfig(obsidian, k, v))
        return FakeVault(ExtTestKit.FakeEnv())
    }

    @Test fun `new note per send writes frontmatter, tags and the text, and never overwrites`() {
        val v = setup()
        assertEquals(ActionResult.Done, send(v, "sendTyped", "Buy milk\nand eggs"))
        assertEquals("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\ntags: [clackpad]\n---\n\nBuy milk\nand eggs\n", v.text("Buy milk.md"))
        assertEquals(ActionResult.Done, send(v, "sendTyped", "Buy milk\nagain"))
        assertEquals(listOf("Buy milk.md", "Buy milk (2).md"), v.files.keys.toList())
        assertTrue(v.text("Buy milk (2).md")!!.endsWith("\n---\n\nBuy milk\nagain\n"))
    }

    @Test fun `frontmatter off and custom tags and a custom name template`() {
        val v = setup("frontmatter" to "false")
        send(v, "sendTyped", "Plain note")
        assertEquals("Plain note\n", v.text("Plain note.md"))
        val w = setup("frontmatter" to "true", "tags" to "inbox, idea", "nameNew" to "{{date}} {{title}}")
        send(w, "sendTyped", "# Heading: [[link]] #tag?\nbody")
        assertEquals("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\ntags: [inbox, idea]\n---\n\n# Heading: [[link]] #tag?\nbody\n", w.text("2026-01-01 Heading link tag.md"))
        val x = setup("tags" to "")
        send(x, "sendTyped", "No tags")
        assertEquals("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\n---\n\nNo tags\n", x.text("No tags.md"))
    }

    @Test fun `append to the daily note creates it then appends under a time heading`() {
        val v = setup("mode" to "daily")
        send(v, "sendTyped", "first thought")
        v.env.now += 7 * 60_000
        send(v, "sendTyped", "second\nthought")
        assertEquals(listOf("2026-01-01.md"), v.files.keys.toList())
        assertEquals("## 00:00\n\nfirst thought\n\n## 00:07\n\nsecond\nthought\n", v.text("2026-01-01.md"))
        v.env.now += 86_400_000
        send(v, "sendTyped", "next day")
        assertEquals("## 00:07\n\nnext day\n", v.text("2026-01-02.md"))
    }

    @Test fun `append to one note keeps adding to the same file, and appends to an existing note that lacks a final newline`() {
        val v = setup("mode" to "one")
        v.files["Clackpad inbox.md"] = "# Inbox".toByteArray()
        send(v, "sendTyped", "alpha")
        v.env.now += 3 * 3_600_000 + 5 * 60_000
        send(v, "sendClipboard", null, ExtGestureContext.NONE)
        assertEquals(listOf("Clackpad inbox.md"), v.files.keys.toList())
        assertEquals("# Inbox\n\n## 00:00\n\nalpha\n\n## 03:05\n\nclip-text\n", v.text("Clackpad inbox.md"))
        // a different single-note name
        val w = setup("mode" to "one", "nameOne" to "Inbox/{{date}} log")
        send(w, "sendTyped", "x")
        assertEquals(listOf("Inbox 2026-01-01 log.md"), w.files.keys.toList())
    }

    @Test fun `sendClipboard titles a new note from the clipboard and tags it`() {
        val v = setup()
        v.env.clip = "Copied from a web page\nsecond line"
        assertEquals(ActionResult.Done, send(v, "sendClipboard", null, ExtGestureContext.NONE))
        assertEquals("---\ncreated: 2026-01-01 00:00\nsource: Clackpad\ntags: [clackpad]\n---\n\nCopied from a web page\nsecond line\n", v.text("Copied from a web page.md"))
    }

    @Test fun `a password field blocks both actions and nothing is written`() {
        val v = setup()
        assertTrue((send(v, "sendTyped", "secret", ExtGestureContext.BLOCKED) as ActionResult.Refused).why == ExtRefusal.PRIVATE_FIELD)
        assertTrue((send(v, "sendClipboard", null, ExtGestureContext.BLOCKED) as ActionResult.Refused).why == ExtRefusal.PRIVATE_FIELD)
        assertTrue(v.files.isEmpty())
        // a buggy host that leaks text in a blocked gesture is still ignored
        assertTrue((send(v, "sendTyped", "x", ExtGestureContext(true, "leak", "leak")) as ActionResult.Refused).why == ExtRefusal.PRIVATE_FIELD)
        // other refusals: nothing typed, and no folder chosen yet
        assertTrue((send(v, "sendTyped", "  ") as ActionResult.Refused).why == ExtRefusal.NOTHING_TYPED)
        store.setConfig(obsidian, "dir", null)
        assertTrue((send(v, "sendTyped", "hello") as ActionResult.Refused).why == ExtRefusal.NO_FOLDER)
        assertTrue(v.files.isEmpty())
    }

    @Test fun `open vault builds an encoded obsidian link and opens only that scheme`() {
        val v = setup("vault" to "My Vault")
        assertEquals(ActionResult.Done, send(v, "openInObsidian", null, ExtGestureContext.NONE))
        store.setConfig(obsidian, "openNote", "{{date}}")
        assertEquals(ActionResult.Done, send(v, "openInObsidian", null, ExtGestureContext.BLOCKED))   // reads no text, so it runs even in a private field
        assertEquals(listOf("obsidian://open?vault=My%20Vault", "obsidian://open?vault=My%20Vault&file=2026-01-01"), v.env.uris)
        store.setConfig(obsidian, "vault", "A&b=c#d")
        send(v, "openInObsidian", null, ExtGestureContext.NONE)
        assertEquals("obsidian://open?vault=A%26b%3Dc%23d&file=2026-01-01", v.env.uris.last())
    }

    // ── the Tools Panel tab ─────────────────────────────────────────────────

    private class Host(var gesture: ExtGestureContext = ExtGestureContext(false, "Remember the milk", null)) : FakeToolsHost() {
        val committed = ArrayList<String>()
        override fun commitText(text: String) { committed += text }
        override fun extensionGesture(readText: Boolean): ExtGestureContext = gesture
    }

    private fun panel(host: ToolsHost): NativeToolsPanel {
        val p = NativeToolsPanel(app, host)
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        return p
    }

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> { if (v is TextView) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out); return out }
    private fun currentView(p: NativeToolsPanel): View = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(p) as View

    @Test fun `the Obsidian tab shows the vault status and four buttons, and the buttons work`() {
        install(obsidian)
        val p = panel(Host()); p.open("ext:$obsidian:main")
        val v = currentView(p)
        assertTrue(v is ExtensionToolsTabView)
        assertEquals("Not connected", texts(v)[0].text.toString())
        assertEquals(listOf("Send typed text", "Send clipboard", "Open vault", "Connect vault"), texts(v).drop(1).map { it.text.toString() }.filter { it.isNotEmpty() }.take(4))
        // connect the vault: the status row now names it
        store.setConfig(obsidian, "dir", vaultUri); store.setConfig(obsidian, "vault", "MyVault"); reload()
        val p2 = panel(Host()); p2.open("ext:$obsidian:main")
        val v2 = currentView(p2)
        assertEquals("Vault: MyVault", texts(v2)[0].text.toString())
        // Open vault launches the obsidian:// link
        texts(v2).first { it.text == "Open vault" }.performClick()
        assertEquals("obsidian://open?vault=MyVault", shadowOf(app).nextStartedActivity.dataString)
        // Connect vault opens this extension's page in Settings
        texts(v2).first { it.text == "Connect vault" }.performClick()
        val started = shadowOf(app).nextStartedActivity
        assertEquals(ExtensionsActivity::class.java.name, started.component!!.className)
        assertEquals(obsidian, started.getStringExtra(ExtensionsActivity.EXTRA_ID))
    }

    @Test fun `in a private field the tab refuses to send and says why`() {
        install(obsidian); store.setConfig(obsidian, "dir", vaultUri); reload()
        val p = panel(Host(ExtGestureContext.BLOCKED)); p.open("ext:$obsidian:main")
        val v = currentView(p)
        texts(v).first { it.text == "Send typed text" }.performClick()
        assertTrue(texts(v).any { it.text == app.getString(R.string.ext_msg_private) })
    }

    // ── renders (gated, viewed by hand) ─────────────────────────────────────

    private fun save(b: Bitmap, name: String) { File(DeviceParityHarness.outDir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    private fun draw(a: Activity, name: String) {
        val dm = app.resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels * 2, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, dm.widthPixels, decor.measuredHeight.coerceAtLeast(1))
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.BLACK); decor.draw(c); save(bmp, name)
    }

    private fun drawView(decor: View, name: String) {
        val dm = app.resources.displayMetrics
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, dm.widthPixels, decor.measuredHeight.coerceAtLeast(1))
        val bmp = Bitmap.createBitmap(dm.widthPixels, decor.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.BLACK); decor.draw(c); save(bmp, name)
    }

    @Test fun `render the Obsidian tab and both extension screens`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        install(frets); install(obsidian)
        store.setConfig(obsidian, "dir", vaultUri); store.setConfig(obsidian, "vault", "MyVault"); store.setConfig(obsidian, "mode", "daily"); reload()
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, "ext:$obsidian:main")
        DeviceParityHarness.snap(f, "example_obsidian_tab_connected.png")
        store.setConfig(obsidian, "dir", null); reload()
        val g = DeviceParityHarness.build()
        DeviceParityHarness.openTab(g, "ext:$obsidian:main")
        DeviceParityHarness.snap(g, "example_obsidian_tab_not_connected.png")
        val open = { id: String? -> Robolectric.buildActivity(ExtensionsActivity::class.java, ExtensionsActivity.intent(app, id)).setup().visible().get() }
        draw(open(frets), "example_detail_frets.png")
        draw(open(obsidian), "example_detail_obsidian.png")
        draw(open(null), "example_list.png")
        for (id in listOf(frets, obsidian)) {
            val a = open(null)
            a.confirmInstall((ExtensionPackageReader.read(cpx(id), BuildConfig.VERSION_CODE) as PackageResult.Ok).pkg, ExtSource.SIDELOAD, "sideloaded")
            val dlg = ShadowDialog.getLatestDialog() as AlertDialog
            drawView(dlg.window!!.decorView, "example_install_${if (id == frets) "frets" else "obsidian"}.png")
            dlg.dismiss()
        }
    }
}
