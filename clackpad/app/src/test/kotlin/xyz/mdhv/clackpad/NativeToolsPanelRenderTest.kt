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
 * TOOLS-PANEL NAV PARITY — NATIVE RENDERER. Rasterises [NativeToolsPanel]'s
 * frame (background + nav bar: Back pill, tab icons, seams) for each of the
 * three `CFG.navBarLayout` shapes, at exactly 1 design unit = 1 px on the
 * fixed `KBW=1637` canvas, with the DEFAULT [PortraitGeometryInput] height
 * (same combo [SkinParityRenderTest] uses) — so `scripts/tools_panel_ref.mjs`'s
 * browser-side screenshots of the real `keyboard.html` panel can be diffed
 * against these PNGs region-by-region.
 *
 * TAB BODY: no [ToolsTabFactory] is registered for `"clip"` in this test
 * (Wave D builds this frame + contract; the tabs themselves are built
 * AFTER, against [ToolsHost]/[NativeToolsPanel]'s public API, by later
 * waves) — so the body renders [NativeToolsPanel]'s own "Coming to the
 * native keyboard soon" placeholder rather than `keyboard.html`'s real
 * empty-clipboard copy ("Nothing copied yet"). That mismatch is expected
 * and outside this test's scope: the comparison this test (and the owner's
 * eyeball pass) cares about is the NAV BAR — Back pill size/colour/radius,
 * tab widths, seams, icon sizes, label font — not tab body content, which
 * doesn't exist natively yet.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism
 * (and same app module `build.gradle.kts` property forward) as
 * [SkinParityRenderTest].
 *
 * OUTPUT PATH: scratchpad, not `build/` — see [SkinParityRenderTest]'s own
 * doc for why (`build/skin-parity` is not actually git-ignored at the repo
 * root).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeToolsPanelRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"
    }

    /** A fake [ToolsHost] with no real behaviour — this test only needs
     *  [ToolsHost.capabilities] (to decide which nav tabs are eligible),
     *  never called for any actual command. */
    private fun fakeHost(caps: ToolsCapabilities = ToolsCapabilities(
        canRecover = true, canFloat = true, privateMode = false,
        aiAvailable = true, onlineGifAllowed = true,
    )): ToolsHost = object : ToolsHost {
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
        override val capabilities: ToolsCapabilities = caps
    }

    @Test
    fun `render the empty panel in every nav layout`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val failures = mutableListOf<String>()
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            try {
                renderOne(context, layout, g.kbw, g.kbh, outDir)
            } catch (t: Throwable) {
                failures += "$layout: ${t::class.simpleName}: ${t.message}"
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("tools-panel render failed for ${failures.size}/3 layouts:\n" + failures.joinToString("\n"))
        }
    }

    private fun renderOne(context: android.content.Context, layout: String, kbw: Int, kbh: Int, outDir: File) {
        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = kbw, kbh = kbh, scale = 1f)
        panel.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open("clip")

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, kbw, kbh)

        val bmp = Bitmap.createBitmap(kbw, kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, "tools_$layout.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }
}
