package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * SYMBOLS TAB RENDER PARITY — rasterises the whole [NativeToolsPanel] (nav +
 * [SymbolsTabView] body) with the Symbols tab registered and open, at
 * 1 design unit = 1 px on the fixed `KBW=1637` canvas, same default height
 * combo as [NativeToolsPanelRenderTest]/[SkinParityRenderTest] (864px) — so
 * `scripts/tools_panel_ref.mjs --tab sym`'s Playwright screenshot of the
 * real `keyboard.html` panel (`ref/tab_sym.png`) can be diffed against this
 * PNG region-by-region.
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
class ToolsTabSymbolsRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"
    }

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
        override fun dictLang(): String = "en"
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun typeKey(ch: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override val proUnlocked: Boolean = true
        override fun translateTargetLabel(): String = "Spanish"
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    @Test
    fun `render the Symbols tab`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        ToolsTabSymbols.register()

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(ToolsTabSymbols.ID)

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, "tab_sym.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }
}
