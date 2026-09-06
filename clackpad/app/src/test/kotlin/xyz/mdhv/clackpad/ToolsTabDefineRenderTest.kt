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
import org.robolectric.shadows.ShadowLooper

/**
 * TOOLS-PANEL DICTIONARY TAB PARITY — NATIVE RENDERER. Sibling to
 * [ToolsTabClipRenderTest] (same fake-host / Robolectric / gated-render
 * discipline): opens the tools panel on the Dictionary tab with a FAKE
 * [ToolsHost] and renders three states —
 *  - LANDING: an empty `textBeforeCursor`, so [DefineMath.lastWordToken]
 *    seeds a blank query and the drift field + invitation copy show.
 *  - RESULT: `textBeforeCursor` ending in "light", matching
 *    `scripts/tools_panel_ref_define.mjs --tab define-result`'s own
 *    `defineQuery='light'` fixture, resolved against the REAL bundled
 *    WordNet asset (same corpus [DefineLookupTest] exercises).
 *  - EMPTY: a word with no WordNet entry, for the "No entry for ..." state.
 *
 * The async [DefineLookup.lookup] this tab kicks off on its own `init` runs
 * on a real background thread and posts its result back onto
 * `Looper.getMainLooper()` — [awaitResult] pumps Robolectric's (paused)
 * main looper until [DefineTabView.hasSettledResultForTest] says that
 * result has actually landed, so the captured PNG reflects the resolved
 * state rather than a still-loading frame.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * [NativeToolsPanelRenderTest]. OUTPUT PATH: scratchpad, not `build/`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabDefineRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"
    }

    private fun fakeHost(seedTextBeforeCursor: String): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = seedTextBeforeCursor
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

    /** Pumps the (paused, per Robolectric 4.x default) main looper while the
     *  real background executor [DefineLookup] uses finishes its shard read
     *  and posts back — see [DefineTabView.hasSettledResultForTest]. */
    private fun awaitResult(tab: DefineTabView) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (!tab.hasSettledResultForTest() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun renderOnce(seedTextBeforeCursor: String, fileName: String) {
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        ToolsTabDefine.register()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val panel = NativeToolsPanel(context, fakeHost(seedTextBeforeCursor))
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(ToolsTabDefine.ID)

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val tab = findDefineTabView(panel)
        if (tab != null) awaitResult(tab)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    private fun findDefineTabView(panel: NativeToolsPanel): DefineTabView? {
        for (i in 0 until panel.childCount) {
            val child = panel.getChildAt(i)
            if (child is DefineTabView) return child
        }
        return null
    }

    @Test
    fun `render the dictionary tab landing state`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderOnce(seedTextBeforeCursor = "", fileName = "tab_define_landing.png")
    }

    @Test
    fun `render the dictionary tab with a real WordNet result`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderOnce(seedTextBeforeCursor = "the room was full of light", fileName = "tab_define_result.png")
    }

    @Test
    fun `render the dictionary tab no-entry state`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderOnce(seedTextBeforeCursor = "zzznotarealword", fileName = "tab_define_empty.png")
    }
}
