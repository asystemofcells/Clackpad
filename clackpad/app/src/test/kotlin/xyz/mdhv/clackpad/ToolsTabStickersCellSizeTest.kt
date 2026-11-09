package xyz.mdhv.clackpad

import android.view.View.MeasureSpec
import kotlin.math.roundToInt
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
 * Layout geometry of [StickerTabView], read from the real laid-out views
 * (no bitmap): the grid's two square rows fill the height under the top
 * row, the selected category's bar sits flush with the top edge as wide as
 * its label plus a fixed overhang, and none of it changes with screen
 * density at a given design-unit scale (the old 72dp tile floor and 14dp
 * label floor made it do exactly that on a real phone).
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

    /** A 1215px-wide phone, like the reference screenshots. */
    private val phoneScale = 1215f / 1637f

    @Test
    fun `two square rows of tiles fill the height under the top row`() {
        val bodyH = 482
        val view = buildAndLayout(scale = phoneScale, kbw = 1215, kbh = bodyH)

        val first = view.tileRectForTest(0)
        val second = view.tileRectForTest(1)
        assertNotNull("expected the create tile", first)
        assertNotNull("expected a second-row tile", second)
        val rowH = (StickerTabView.TOP_ROW_H * phoneScale).roundToInt()
        assertEquals("first row starts right under the top row", rowH.toFloat(), first!!.top, 0.5f)
        assertEquals("tiles are square", first.width(), first.height(), 0.01f)
        assertEquals(27.5f * phoneScale, first.left, 1f)
        assertEquals("second row sits one gap below the first", first.bottom + 7f * phoneScale, second!!.top, 1f)
        assertEquals("second row ends at the bottom", bodyH.toFloat(), second.bottom, 1.5f)
    }

    /** The reference screenshot's panel is 15px taller than the harness
     *  default; there its tiles measure 202-203px square. */
    @Test
    fun `tiles follow the panel height`() {
        val short = buildAndLayout(scale = phoneScale, kbw = 1215, kbh = 482).tileRectForTest(0)!!
        resetStickerTabStateForTest()
        val tall = buildAndLayout(scale = phoneScale, kbw = 1215, kbh = 497).tileRectForTest(0)!!

        assertEquals(202.5f, tall.width(), 1f)
        assertTrue("a taller panel gets bigger tiles (${short.width()} -> ${tall.width()})", tall.width() > short.width())
    }

    @Test
    fun `the selected label's bar is flush with the top edge and spans the label plus the overhang`() {
        val view = buildAndLayout(scale = phoneScale, kbw = 1215, kbh = 482)

        assertEquals("All", view.selectedChipLabelForTest())
        val bar = view.selectedBarForTest()!!
        val label = view.selectedLabelForTest()!!
        assertEquals(0f, bar.top, 0.01f)
        assertEquals(StickerTabView.CHIP_BAR_H * phoneScale, bar.height(), 0.01f)
        val overhang = StickerTabView.CHIP_BAR_OVERHANG * phoneScale
        assertEquals(label.left - overhang, bar.left, 0.01f)
        assertEquals(label.right + overhang, bar.right, 0.01f)
        assertTrue("the label sits below the bar", label.top > bar.bottom)
    }

    @Test
    fun `tapping a category moves the bar to that label`() {
        val view = buildAndLayout(scale = phoneScale, kbw = 1215, kbh = 482)
        val allBar = view.selectedBarForTest()!!

        view.tapChipForTest("Originals")
        view.measure(
            MeasureSpec.makeMeasureSpec(1215, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(482, MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1215, 482)

        assertEquals("Originals", view.selectedChipLabelForTest())
        val bar = view.selectedBarForTest()!!
        val label = view.selectedLabelForTest()!!
        assertEquals(0f, bar.top, 0.01f)
        assertTrue("the bar moved right, off \"All\"", bar.left > allBar.right)
        assertEquals(label.centerX(), bar.centerX(), 0.01f)
    }

    @Test
    fun `the layout is identical at any density for the same design-unit scale`() {
        fun snapshot(): List<Any?> {
            resetStickerTabStateForTest()
            val v = buildAndLayout(scale = phoneScale, kbw = 1215, kbh = 482)
            return listOf(v.tileRectForTest(0), v.tileRectForTest(3), v.selectedBarForTest(), v.selectedLabelForTest(), v.chipTextSizePxForTest())
        }
        val metrics = RuntimeEnvironment.getApplication().resources.displayMetrics
        metrics.density = 1.8f
        val low = snapshot()
        metrics.density = 3f
        val high = snapshot()

        assertEquals(low, high)
    }
}
