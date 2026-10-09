package xyz.mdhv.clackpad

import android.view.View.MeasureSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for round-12/item1's sticker-tile enlargement — see
 * [StickerCellView.cellPx]'s own doc for the full reasoning (on-device
 * feedback: sticker tiles read as too small). Pins both halves of that fix
 * directly via [StickerTabView.firstStickerTileRectForTest] (same "read the
 * real laid-out rect, no bitmap" technique [ToolsTabStickersRenderTest]
 * already uses that seam for) rather than reaching into the private
 * [StickerCellView] class itself:
 *
 * 1. The new 290-design-unit base (up from the CSS-parity 252) at an
 *    ordinary scale.
 * 2. The new 72dp real-device-pixel floor at a tiny scale — mirrors
 *    [ToolsTabEmojiTest]'s own `MIN_CELL_DP` floor test for the identical
 *    failure mode and fix shape.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabStickersCellSizeTest {

    private val sampleNames = listOf("my_cat_meme.png", "default_bao_00-originals_01-wave-hello.png")

    private class FakeHost(private val names: List<String>) : ToolsHost {
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind, tabId: String, placeholder: String,
            initialQuery: String, callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean = false
        override fun setKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?>) {}
        override fun commitText(text: String) {}
        override fun insertSticker(name: String) {}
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
        override fun stickerList(): String = org.json.JSONArray(names).toString()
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

    private class FakeEnv(override val host: ToolsHost, override val scale: Float = 1f) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    @Before
    fun setUp() {
        resetStickerTabStateForTest()
    }

    private fun buildAndLayout(scale: Float, kbw: Int, kbh: Int): StickerTabView {
        val host = FakeHost(sampleNames)
        val view = StickerTabView(RuntimeEnvironment.getApplication(), host, FakeEnv(host, scale))
        view.measure(
            MeasureSpec.makeMeasureSpec(kbw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(kbh, MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, kbw, kbh)
        return view
    }

    @Test
    fun `at an ordinary scale the tile is the new 290-unit size, not the old 252-unit one`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val view = buildAndLayout(scale = 1f, kbw = g.kbw, kbh = g.kbh)

        val rect = view.firstStickerTileRectForTest()
        assertNotNull("expected a visible sticker tile", rect)
        assertEquals(290f, rect!!.width(), 0.5f)
        assertEquals(290f, rect.height(), 0.5f)
    }

    @Test
    fun `sticker tiles never shrink below the 72dp floor at a tiny scale`() {
        // Same technique as ToolsTabEmojiTest's own MIN_CELL_DP floor test:
        // a dp floor has to survive at real device density, not just at
        // Robolectric's 1.0 default, so force xxhdpi (density 3.0).
        org.robolectric.RuntimeEnvironment.setQualifiers("w1637dp-h3000dp-xxhdpi")
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val view = buildAndLayout(scale = 0.28f, kbw = g.kbw, kbh = g.kbh)

        val rect = view.firstStickerTileRectForTest()
        assertNotNull("expected a visible sticker tile even at a tiny scale", rect)
        val cellDp = rect!!.width() / density
        assertTrue(
            "cell is ${cellDp}dp wide (${rect.width()}px @ density=$density), want >= 72dp",
            cellDp >= 72f - 0.5f,
        )
    }
}
