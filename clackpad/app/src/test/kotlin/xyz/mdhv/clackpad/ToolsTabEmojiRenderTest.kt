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
 * EMOJI TAB PARITY — NATIVE RENDERER. Rasterises [NativeToolsPanel] open on
 * `"emoji"` (with [ToolsTabEmoji] registered) at 1 design unit = 1px on the
 * fixed `KBW=1637` canvas, DEFAULT [PortraitGeometryInput] height — the same
 * combo every other tab's own render test uses (see
 * [ToolsTabStickersRenderTest]) — for
 * `scripts/tools_panel_ref_media.mjs --tab emoji`'s output to be diffed
 * against.
 *
 * See [ToolsTabEmoji]'s own class doc for why this tab's shape is a
 * DELIBERATE DIVERGENCE from keyboard.html (no `.cpclip-*` CSS exists for an
 * emoji tab to pixel-match against — the JS's own emoji picker is a keyboard
 * MODE, not a tools-panel tab) — the reference this test's PNG is diffed
 * against is therefore this app's OWN chosen layout, not a browser
 * screenshot of `keyboard.html`'s DOM the way most other tabs' render tests
 * are.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * every other render test in this suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabEmojiRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"
    }

    /** A fake [ToolsHost] with no real behaviour beyond [capabilities] — this
     *  test only needs the tab to draw without throwing. */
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

    @Test
    fun `render the emoji tab grid`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        NativeToolsPanel.unregisterTab(ToolsTabEmoji.ID)
        ToolsTabEmoji.register()
        try {
            val g = PortraitLayout.compute(PortraitGeometryInput())
            val context = RuntimeEnvironment.getApplication()

            val panel = NativeToolsPanel(context, fakeHost())
            panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
            panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
            panel.setTheme(SkinTheme())
            panel.open(ToolsTabEmoji.ID)

            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, g.kbw, g.kbh)

            val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            panel.draw(canvas)

            File(outDir, "tab_emoji.png").outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            NativeToolsPanel.unregisterTab(ToolsTabEmoji.ID)
        }
    }
}
