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
 * TOOLS-PANEL STICKER EDITOR TAB PARITY — NATIVE RENDERER. Sibling to
 * [ToolsTabClipRenderTest] / [ToolsTabDefineRenderTest]: opens the tools
 * panel directly on the Sticker Editor tab id
 * ([ToolsTabStickerEditor.ID]) with a FAKE [ToolsHost], no base image
 * ([ToolsTabStickerEditor.pendingBaseName] left `null` — the "+" create
 * flow), and renders two states —
 *  - BLANK: nothing added yet (the `.cpstked-hint` copy should show).
 *  - LAYERS: one text layer ("hi") + one emoji layer, seeded via
 *    [StickerEditorTabView.seedLayersForTest] (the test-only seam — real
 *    layers only ever come from a drag/tap gesture or the Aa/emoji tools,
 *    none of which this render test drives), matching
 *    `scripts/tools_panel_ref_define.mjs --tab stickeredit-layers`'s own
 *    fixture.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`. OUTPUT PATH:
 * scratchpad, not `build/`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabStickerEditorRenderTest {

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
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun typeKey(ch: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = ""
        override val proUnlocked: Boolean = true
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private fun findStickerEditorView(panel: NativeToolsPanel): StickerEditorTabView? {
        for (i in 0 until panel.childCount) {
            val child = panel.getChildAt(i)
            if (child is StickerEditorTabView) return child
        }
        return null
    }

    private fun openPanel(): Pair<NativeToolsPanel, StickerEditorTabView> {
        resetStickerEditorStateForTest() // round-7/item4 — see that fun's own doc
        ToolsTabStickerEditor.pendingBaseName = null
        ToolsTabStickerEditor.register()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(ToolsTabStickerEditor.ID)

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val tab = findStickerEditorView(panel) ?: error("StickerEditorTabView not found in panel tree")
        return panel to tab
    }

    private fun capture(panel: NativeToolsPanel, g: PortraitGeometry, fileName: String) {
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render the sticker editor with nothing added yet`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val (panel, _) = openPanel()
        capture(panel, PortraitLayout.compute(PortraitGeometryInput()), "tab_stickeredit_blank.png")
    }

    @Test
    fun `render the sticker editor with a text layer and an emoji layer`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val (panel, tab) = openPanel()
        val g = PortraitLayout.compute(PortraitGeometryInput())
        // Same (x,y) pair scripts/tools_panel_ref_define.mjs --tab
        // stickeredit-layers seeds into `stkEdLayers`, for a direct,
        // apples-to-apples side-by-side.
        tab.seedLayersForTest(
            listOf(
                StickerEditorMath.Layer(id = "t1", type = StickerEditorMath.TYPE_TEXT, content = "hi", x = 500f, y = 400f, s = 1f, r = 0f),
                StickerEditorMath.Layer(id = "e1", type = StickerEditorMath.TYPE_EMOJI, content = "😀", x = 900f, y = 400f, s = 1f, r = 0f),
            ),
        )
        capture(panel, g, "tab_stickeredit_layers.png")
    }
}
