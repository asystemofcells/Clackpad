package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * STICKERS TAB PARITY — NATIVE RENDERER. Rasterises [NativeToolsPanel] open
 * on `"sticker"` (with [ToolsTabStickers] registered) at 1 design unit = 1px
 * on the fixed `KBW=1637` canvas, DEFAULT [PortraitGeometryInput] height —
 * same combo [NativeToolsPanelRenderTest] uses — so
 * `scripts/tools_panel_ref.mjs --tab sticker`'s browser screenshot of the
 * real `keyboard.html` grid can be diffed against this PNG region-by-region
 * (chips row, cell grid, search box).
 *
 * FAKE DATA: the fake [ToolsHost.stickerList] returns 12 sample names, one
 * (or more) per [StickerCatalog] bucket — see [SAMPLE_STICKER_NAMES] — so
 * every chip shows up. No real PNGs are decoded (there are none on disk in
 * this test's private [android.content.Context.getFilesDir]); every sticker
 * cell therefore falls back to the plain placeholder tile
 * ([StickerCellView]'s `bitmap == null` branch) — that is the deliberately
 * accepted approximation the task brief calls out ("no real PNGs needed —
 * draw placeholder tiles when decode fails"), not a rendering bug.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * [NativeToolsPanelRenderTest]/[SkinParityRenderTest].
 *
 * OUTPUT PATH: scratchpad, not `build/` — see [SkinParityRenderTest]'s own
 * doc for why (`build/skin-parity` is not actually git-ignored at the repo
 * root).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabStickersRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"

        /** One name per [StickerCatalog] bucket (plus a second "Mine" name and
         *  a second Fauna name, so both the single- and multi-item cases show
         *  up in the grid), newest-first — matches the shape
         *  [ToolsHost.stickerList] promises ("newest first"). Mirrors the
         *  task brief's own "12 sample names" fixture. */
        val SAMPLE_STICKER_NAMES = listOf(
            "sticker_1738000300000.png", // Mine (sticker-editor save)
            "my_cat_meme.png", // Mine (user import)
            "default_flora_01-fern.png",
            "default_fauna_02-lanternfly.png",
            "default_fauna_01-owl.png",
            "default_bao_04-everyday-life_01-reading.png",
            "default_bao_03-affection-support_01-loving-heart.png",
            "default_bao_02-conversation_01-thinking.png",
            "default_bao_01-core-emotions_02-laughing-tears.png",
            "default_bao_01-core-emotions_01-happy.png",
            "default_bao_00-originals_02-thumbsup.png",
            "default_bao_00-originals_01-wave-hello.png",
        )
    }

    /** A fake [ToolsHost] with no real behaviour beyond [stickerList] and
     *  [capabilities] — this test never asserts on [insertSticker]/[vibrate]
     *  calls, it only needs the tab to draw without throwing. */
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
        override fun stickerList(): String =
            org.json.JSONArray(SAMPLE_STICKER_NAMES).toString()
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

    @Test
    fun `render the sticker tab grid`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        ToolsTabStickers.register()
        try {
            val g = PortraitLayout.compute(PortraitGeometryInput())
            val context = RuntimeEnvironment.getApplication()

            val panel = NativeToolsPanel(context, fakeHost())
            panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
            panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
            panel.setTheme(SkinTheme())
            panel.open(ToolsTabStickers.ID)

            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, g.kbw, g.kbh)

            // Flush the sticker-thumbnail loader's main-thread callbacks (the
            // "file missing -> placeholder" path resolves synchronously, but
            // still posts through a Handler — see StickerThumbnailLoader.load)
            // and Robolectric's default PAUSED main Looper otherwise leaves
            // that queued rather than run before we snapshot the frame.
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            panel.draw(canvas)

            File(outDir, "tab_sticker.png").outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        }
    }
}
