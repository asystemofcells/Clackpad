package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [NativeToolsPanel.setLandscape] — on the landscape board (~127 dp tall at 2688 x 1215 px) the
 * panel's nav is the side column whatever `nav_bar_layout` says, so the tab keeps the board's full
 * height. That column is the only way between tabs there (the quick strip is under the panel), so it
 * lists every eligible tab — not `hfixed`'s seven, not minus the tabs the Trackpad Row also reaches —
 * scrolls the open one into view and says it scrolls; flipping back to portrait restores the picked
 * shape and the portrait lists. The end-to-end version (real taps through the service) is
 * [HorizKeebServiceLandscapeToolsTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeToolsPanelLandscapeNavTest {

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private val kbw = LandportLayout.LW
    private val kbh = 455

    private fun panel(layout: String = "hfixed", height: Int = kbh): NativeToolsPanel {
        val panel = NativeToolsPanel(RuntimeEnvironment.getApplication(), fakeHost())
        panel.setGeometry(kbw = kbw, kbh = height, scale = 1f)
        panel.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.measure(View.MeasureSpec.makeMeasureSpec(kbw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, kbw, height)
        return panel
    }

    private fun labels(p: NativeToolsPanel): List<String> {
        val provider = p.accessibilityNodeProvider!!
        val out = ArrayList<String>()
        var id = 0
        while (true) { out += (provider.createAccessibilityNodeInfo(id) ?: break).contentDescription.toString(); id++ }
        return out
    }

    @Test
    fun `portrait is untouched - the picked layout draws, the body sits above a bottom bar`() {
        for (layout in listOf("hfixed", "hscroll")) {
            val p = panel(layout)
            p.open("clip")
            assertEquals(layout, p.navShapeForTest())
            assertEquals((kbh - ToolsNavLayout.BAR_H), p.bodyBoundsForTest().h, 0.01f)
        }
        val v = panel("vscroll")
        v.open("clip")
        assertEquals("vscroll", v.navShapeForTest())
    }

    @Test
    fun `landscape forces the side column for every picked layout and the tab gets the full height beside it`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            val p = panel(layout)
            p.setLandscape(true)
            p.open("clip")
            assertEquals(layout, "vscroll", p.navShapeForTest())
            val body = p.bodyBoundsForTest()
            assertEquals(layout, 0f, body.y, 0f)
            assertEquals(layout, kbh.toFloat(), body.h, 0f)
            assertEquals(layout, ToolsNavLayout.VSCROLL_W, body.x, 0f)
            assertEquals(layout, kbw - ToolsNavLayout.VSCROLL_W, body.w, 0f)
        }
    }

    @Test
    fun `a bottom bar would have left the landscape tab under half the board`() {
        val bar = ToolsNavLayout.bodyBounds(kbw, kbh, "hfixed")
        val side = ToolsNavLayout.bodyBounds(kbw, kbh, "vscroll")
        // 455 du board: a bottom bar leaves 241 du (~67 dp at the phone's 0.28 dp per du), the column all of it
        assertEquals(241f, bar.h, 0f)
        assertTrue(side.h >= bar.h * 1.8f)
    }

    @Test
    fun `tabs are told the nav is the side column`() {
        var env: ToolsTabEnv? = null
        NativeToolsPanel.registerTab("zz_probe") { ctx, _, e -> env = e; View(ctx) }
        try {
            val p = panel("hfixed")
            p.open("zz_probe")
            assertEquals("hfixed", env!!.navLayout)
            p.setLandscape(true)
            assertEquals("a tab reads it live", "vscroll", env!!.navLayout)
            p.open("zz_probe", suppressNav = true)
            assertEquals(NativeToolsPanel.NAV_NONE, env!!.navLayout)
            p.open("zz_probe")
            p.setLandscape(false)
            assertEquals("hfixed", env!!.navLayout)
        } finally {
            NativeToolsPanel.unregisterTab("zz_probe")
        }
    }

    private val everyTab = listOf(
        "Clipboard", "Emoji", "GIFs", "Symbols", "AI", "Transform", "Macros", "Stickers", "Voice", "Sign",
        // Fn is left out of portrait's nav (the Trackpad Row's chip opens it) but the landscape strip
        // has no Fn button, so the column is its way in there
        "Generator", "Dictionary", "Jot", "Fn", "Recovery", "Float", "Vernacular",
    )

    @Test
    fun `the landscape column lists every eligible tab, whatever the nav pick or the Trackpad Row`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            val p = panel(layout)
            p.setLandscape(true)
            // the Trackpad Row reaches clip and emoji: in portrait that drops them from the nav, but
            // the landscape strip is under this panel, so the column must keep them
            p.setRowShortcutTabs(setOf("clip", "emoji", "gif", "ai"))
            p.open("clip")
            assertEquals(layout, listOf("Back") + everyTab, labels(p))
        }
    }

    @Test
    fun `portrait still lists the user's pick minus the tabs the row reaches, also after a trip through landscape`() {
        val p = panel("hfixed")
        p.setRowShortcutTabs(setOf("clip", "gif"))
        p.open("sym")
        val expected = listOf("Back", "Symbols", "AI", "Stickers", "Voice", "Dictionary")
        assertEquals(expected, labels(p))
        p.setLandscape(true)
        assertEquals(listOf("Back") + everyTab, labels(p))
        p.setLandscape(false)
        assertEquals(expected, labels(p))
    }

    @Test
    fun `opening a tab scrolls the column to it and it is the one drawn active`() {
        val p = panel("hfixed")
        p.setLandscape(true)
        p.open("clip")
        assertEquals("the first tab needs no scroll", 0f, p.navScrollOffsetForTest(), 0f)
        for ((i, id) in listOf("clip", "emoji", "gif", "sym", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define", "jot", "fn", "recover", "float", "vernacular").withIndex()) {
            p.open(id)
            val offset = p.navScrollOffsetForTest()
            val top = i * ToolsNavLayout.VSCROLL_TAB_H - offset
            val bottom = top + ToolsNavLayout.VSCROLL_TAB_H
            val listBottom = ToolsNavLayout.listBottom(kbw, kbh, "vscroll")
            assertTrue("$id top $top", top >= -0.01f)
            assertTrue("$id bottom $bottom of $listBottom", bottom <= listBottom + 0.01f)
            assertEquals("$id is the active tab", SkinTheme().glowColor, p.tabColorForTest(id))
            for (other in listOf("clip", "vernacular").filter { it != id }) {
                assertEquals("$other is resting", NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest(other))
            }
        }
        p.open("clip")
        assertEquals("back to the first tab, back to the top", 0f, p.navScrollOffsetForTest(), 0f)
    }

    @Test
    fun `switching to a tab that is already in view leaves the column where the user scrolled it`() {
        val p = panel("hfixed")
        p.setLandscape(true)
        p.open("clip")
        p.open("pwgen")
        val at = p.navScrollOffsetForTest()
        assertTrue(at > 0f)
        // the column shows two tabs; the one just above pwgen is in view, so opening it moves nothing
        p.open("sign")
        assertEquals(at, p.navScrollOffsetForTest(), 0f)
    }

    private fun draw(p: NativeToolsPanel): Bitmap {
        val bmp = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        p.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun `a scroll bar on the column's edge says there are more tabs, and is not drawn when they all fit`() {
        val tall = panel("hfixed", height = 3200)
        tall.setLandscape(true)
        tall.open("clip")
        val short = panel("hfixed")
        short.setLandscape(true)
        short.open("clip")
        // 15 tabs x 152 du overflow the short board's ~314 du list, not the 3200 du one: the thumb sits
        // 6 du in from the column's right hairline, at the top while the column is unscrolled
        val x = (ToolsNavLayout.VSCROLL_W - 6f - 4f).toInt()
        val shortBar = draw(short).getPixel(x, 8)
        val tallBar = draw(tall).getPixel(x, 8)
        assertTrue("a thumb is drawn on the short board: ${Integer.toHexString(shortBar)}", shortBar != Color.BLACK)
        assertEquals("no thumb when every tab fits", Color.BLACK, tallBar)
        // it travels with the scroll
        short.open("vernacular")
        val moved = draw(short)
        assertEquals("thumb left the top", Color.BLACK, moved.getPixel(x, 8))
    }

    @Test
    fun `leaving landscape restores the picked shape, and a flip starts the column unscrolled`() {
        val p = panel("hscroll")
        p.open("clip")
        p.setLandscape(true)
        assertEquals("vscroll", p.navShapeForTest())
        p.setLandscape(false)
        assertEquals("hscroll", p.navShapeForTest())
        assertEquals(0f, p.navScrollOffsetForTest(), 0f)
        // setting the same value again is a no-op
        p.setLandscape(false)
        assertEquals("hscroll", p.navShapeForTest())
    }
}
