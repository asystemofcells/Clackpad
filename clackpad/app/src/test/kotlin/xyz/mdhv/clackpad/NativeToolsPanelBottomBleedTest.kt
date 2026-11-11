package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [ToolsTabBottomBleed] and [ToolsTabEnv.navLayout]: a tab that opts in may
 * paint up to [ToolsNavLayout.BACK_MARGIN_TOP] below its body rect (the gap
 * above Back) with a bottom-bar nav, never otherwise; every other tab stays
 * clipped to its own bounds. Asserted on real pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeToolsPanelBottomBleedTest {

    /** Fills everything it is allowed to paint, red. */
    private open class RedTab(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) = canvas.drawColor(Color.RED)
    }

    private class BleedingRedTab(context: Context) : RedTab(context), ToolsTabBottomBleed {
        override val bottomBleedDu: Float = 50f // more than the panel allows
    }

    private var lastEnv: ToolsTabEnv? = null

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

    private val kbw = PortraitLayout.KBW
    private val kbh = 900

    @Before
    fun register() {
        NativeToolsPanel.registerTab("test_bleed") { ctx, _, env -> lastEnv = env; BleedingRedTab(ctx) }
        NativeToolsPanel.registerTab("test_plain") { ctx, _, env -> lastEnv = env; RedTab(ctx) }
    }

    private fun panel(layout: String, tab: String, suppressNav: Boolean = false): NativeToolsPanel {
        val p = NativeToolsPanel(RuntimeEnvironment.getApplication(), fakeHost())
        p.setGeometry(kbw = kbw, kbh = kbh, scale = 1f)
        p.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        p.open(tab, suppressNav)
        p.measure(
            View.MeasureSpec.makeMeasureSpec(kbw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(kbh, View.MeasureSpec.EXACTLY),
        )
        p.layout(0, 0, kbw, kbh)
        return p
    }

    private fun render(p: NativeToolsPanel): Bitmap {
        val bmp = Bitmap.createBitmap(kbw, kbh, Bitmap.Config.ARGB_8888)
        p.draw(Canvas(bmp))
        return bmp
    }

    /** Body bottom in the bottom-bar layouts (scale 1, so du == px). */
    private val bodyBottom = (kbh - ToolsNavLayout.BAR_H).toInt()

    // x well right of Back, so the nav's own Back pill can't be mistaken
    // for (or hide) a bleed.
    private val probeX = 900

    @Test
    fun `a bleeding tab paints into the gap above Back, clamped to that gap`() {
        val bmp = render(panel("hfixed", "test_bleed"))
        assertEquals(Color.RED, bmp.getPixel(probeX, bodyBottom - 1))
        assertEquals(Color.RED, bmp.getPixel(probeX, bodyBottom + 5))
        assertEquals(Color.RED, bmp.getPixel(probeX, bodyBottom + ToolsNavLayout.BACK_MARGIN_TOP.toInt() - 1))
        assertNotEquals(Color.RED, bmp.getPixel(probeX, bodyBottom + ToolsNavLayout.BACK_MARGIN_TOP.toInt() + 2))
    }

    @Test
    fun `hscroll allows the same bleed`() {
        val bmp = render(panel("hscroll", "test_bleed"))
        assertEquals(Color.RED, bmp.getPixel(probeX, bodyBottom + 5))
    }

    @Test
    fun `an ordinary tab stays clipped to its own body rect`() {
        val bmp = render(panel("hfixed", "test_plain"))
        assertEquals(Color.RED, bmp.getPixel(probeX, bodyBottom - 1))
        assertNotEquals(Color.RED, bmp.getPixel(probeX, bodyBottom + 1))
    }

    @Test
    fun `no bleed with the vscroll column - the tab stays out of the nav column too`() {
        val bmp = render(panel("vscroll", "test_bleed"))
        val navRight = ToolsNavLayout.VSCROLL_W.toInt()
        assertEquals(Color.RED, bmp.getPixel(navRight + 1, 100))
        assertNotEquals(Color.RED, bmp.getPixel(navRight - 2, 100))
    }

    @Test
    fun `the env reports the live nav layout, and none while the nav is suppressed`() {
        val p = panel("hfixed", "test_bleed")
        assertEquals("hfixed", lastEnv!!.navLayout)
        p.setNav("vscroll", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        assertEquals("vscroll", lastEnv!!.navLayout)
        p.open("test_bleed", suppressNav = true)
        assertEquals(NativeToolsPanel.NAV_NONE, lastEnv!!.navLayout)
    }
}
