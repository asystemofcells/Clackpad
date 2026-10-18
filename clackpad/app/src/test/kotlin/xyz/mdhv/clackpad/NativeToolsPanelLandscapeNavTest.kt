package xyz.mdhv.clackpad

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [NativeToolsPanel.setLandscape] — on the landscape board (~127 dp tall at 2688 x 1215 px) the
 * panel's nav is the side column whatever `nav_bar_layout` says, so the tab keeps the board's full
 * height; every other thing the user picked (which tabs the nav lists) is untouched, and flipping
 * back to portrait restores the picked shape. The end-to-end version (real taps through the
 * service) is [HorizKeebServiceLandscapeToolsTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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

    private fun panel(layout: String = "hfixed"): NativeToolsPanel {
        val panel = NativeToolsPanel(RuntimeEnvironment.getApplication(), fakeHost())
        panel.setGeometry(kbw = kbw, kbh = kbh, scale = 1f)
        panel.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.measure(View.MeasureSpec.makeMeasureSpec(kbw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(kbh, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, kbw, kbh)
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

    @Test
    fun `the user's nav pick still decides which tabs the column lists`() {
        val hfixed = panel("hfixed")
        hfixed.setLandscape(true)
        hfixed.open("clip")
        assertEquals(listOf("Back", "Clipboard", "GIFs", "Symbols", "AI", "Stickers", "Voice", "Dictionary"), labels(hfixed))

        val scrolling = panel("hscroll")
        scrolling.setLandscape(true)
        scrolling.open("clip")
        assertTrue(labels(scrolling).containsAll(listOf("Back", "Clipboard", "Emoji", "Transform", "Macros", "Generator", "Dictionary")))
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
