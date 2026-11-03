package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An enabled extension's toolsTab in the Tools Panel: nav placement after the built-ins, rendering, taps, the privacy gate, and zero cost when there is none. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtensionToolsTabTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: ExtensionStore

    @Before fun setUp() {
        ExtensionRegistry.resetForTest()
        File(app.filesDir, "extensions").deleteRecursively()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        store = ExtensionStore.forContext(app)
    }
    @After fun tearDown() { ExtensionRegistry.resetForTest() }

    private class Host(var gesture: ExtGestureContext = ExtGestureContext(false, "Remember the milk", null)) : FakeToolsHost() {
        val committed = ArrayList<String>(); var lastReadText: Boolean? = null
        override fun commitText(text: String) { committed += text }
        override fun extensionGesture(readText: Boolean): ExtGestureContext { lastReadText = readText; return gesture }
    }

    private fun panel(host: ToolsHost, layout: String = "hfixed"): NativeToolsPanel {
        val p = NativeToolsPanel(app, host)
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        return p
    }

    private fun install(manifest: org.json.JSONObject, enable: Boolean = true) {
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(manifest)), ExtSource.SIDELOAD, "fan-made")
        if (enable) store.setEnabled(manifest.getString("id"), true)
    }

    private fun tabManifest(template: String = "Note: {{typed}}", perms: List<String> = listOf("typed:read")) = ExtTestKit.minimalManifest("com.example.note", "1.0.0", perms).also {
        it.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", template)
        it.getJSONObject("contributes").getJSONArray("toolsTab").getJSONObject(0).put("title", "Note").put("icon", "N")
            .put("ui", org.json.JSONArray("""[{"type":"text","text":"Send it","style":"title"},{"type":"button","label":"Insert note","action":"hi","primary":true},{"type":"divider"}]"""))
    }

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> { if (v is TextView) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out); return out }
    private fun currentView(p: NativeToolsPanel): View = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(p) as View

    @Test fun `extension tabs follow the built-ins on every layout and nothing changes without them`() {
        val before = panel(Host()).also { it.open("clip") }.navTabIds()
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, before)
        install(tabManifest())
        val p = panel(Host()); p.open("clip")
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS + "ext:com.example.note:t", p.navTabIds())
        val scroll = panel(Host(), "hscroll"); scroll.open("clip")
        val ids = scroll.navTabIds()
        assertEquals("ext:com.example.note:t", ids.last())
        assertEquals("vernacular", ids[ids.size - 2])            // directly after the last built-in
        assertTrue(scroll.isInNav("ext:com.example.note:t"))
    }

    @Test fun `a disabled or removed extension adds no tab`() {
        install(tabManifest(), enable = false)
        assertFalse(panel(Host()).also { it.open("clip") }.navTabIds().any { it.startsWith("ext:") })
        store.setEnabled("com.example.note", true); ExtensionRegistry.resetForTest()
        assertTrue(panel(Host()).also { it.open("clip") }.navTabIds().any { it.startsWith("ext:") })
        store.setSafeMode(true); ExtensionRegistry.resetForTest()
        assertFalse(panel(Host()).also { it.open("clip") }.navTabIds().any { it.startsWith("ext:") })
    }

    @Test fun `opening the tab renders the declarative ui and a tap inserts the expanded template`() {
        install(tabManifest())
        val host = Host(); val p = panel(host)
        p.open("ext:com.example.note:t")
        val v = currentView(p)
        assertTrue(v is ExtensionToolsTabView)
        assertEquals(listOf("Send it", "Insert note"), texts(v).map { it.text.toString() }.filter { it.isNotEmpty() }.take(2))
        texts(v).first { it.text == "Insert note" }.performClick()
        assertEquals(listOf("Note: Remember the milk"), host.committed)
        assertEquals(true, host.lastReadText)                    // the template uses {{typed}}, so the host was asked to read
        assertTrue(texts(v).any { it.text == app.getString(R.string.ext_msg_done) })
    }

    @Test fun `field text is requested only when the action uses it`() {
        install(tabManifest(template = "plain {{date}}", perms = emptyList()))
        val host = Host(); val p = panel(host); p.open("ext:com.example.note:t")
        texts(currentView(p)).first { it.text == "Insert note" }.performClick()
        assertEquals(false, host.lastReadText)
        assertTrue(host.committed.single().startsWith("plain "))
    }

    @Test fun `in a private field nothing is read and nothing is inserted`() {
        install(tabManifest())
        val host = Host(ExtGestureContext.BLOCKED); val p = panel(host); p.open("ext:com.example.note:t")
        val v = currentView(p)
        texts(v).first { it.text == "Insert note" }.performClick()
        assertTrue(host.committed.isEmpty())
        assertTrue(texts(v).any { it.text == app.getString(R.string.ext_msg_private) })
    }

    @Test fun `extensions with a stale tab id fall back to the placeholder`() {
        val p = panel(Host()); p.open("ext:com.example.gone:t")
        assertFalse(currentView(p) is ExtensionToolsTabView)
    }

    @Test fun `the panel does no extension io when none is installed`() {
        val p = panel(Host()); p.open("clip"); p.open("gif")
        assertTrue(ExtensionRegistry.isEmpty())
        assertTrue(ExtensionRegistry.toolsTabs().isEmpty())
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
    }
}
