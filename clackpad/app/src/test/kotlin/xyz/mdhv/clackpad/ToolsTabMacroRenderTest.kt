package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * MACROS TAB PARITY — NATIVE RENDERER. Sibling to [ToolsTabAiRenderTest]/
 * [ToolsTabClipRenderTest] — renders the WHOLE [NativeToolsPanel] (not the
 * bare [MacroTabView]) at the identical `1637×`[PortraitLayout] geometry,
 * `scale=1`, comparable against `scripts/tools_panel_ref_ai.mjs --tab
 * macro|macro-recording|macro-naming|macro-list`'s whole-panel screenshots.
 * Uses `"hscroll"` nav (not the default `"hfixed"`) so "Macros" actually
 * appears in the drawn nav bar as the active tab — `hfixed`'s default 7
 * fixed slots ([NativeToolsPanel.DEFAULT_FIXED_TABS]) don't include it,
 * same reason the reference script overrides `navBarLayout` for these
 * states.
 *
 * `macro-recording`/`macro-naming` are driven by REAL taps on the hosted
 * tab View (via [NativeToolsPanel.getChildAt] — the panel hosts exactly one
 * child, the current tab), through the SAME round trip a real user does:
 * tapping "Record new macro" calls [ToolsTabEnv.closePanel] (the panel
 * really goes `GONE`); [MacroRecorder] keeps recording regardless; a fresh
 * [NativeToolsPanel.open] (mirroring the user reopening Macros) creates a
 * NEW [MacroTabView] whose own init reads [MacroRecorder.recording] and
 * lands directly on the Stop row — see [MacroTabView]'s own doc for why.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabMacroRenderTest {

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
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override val proUnlocked: Boolean = true
        override fun translateTargetLabel(): String = ""
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private fun newPanel(context: android.content.Context, host: ToolsHost, kbw: Int, kbh: Int): NativeToolsPanel {
        ToolsTabMacro.register()
        val panel = NativeToolsPanel(context, host)
        panel.setGeometry(kbw = kbw, kbh = kbh, scale = 1f)
        panel.setNav("hscroll", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        return panel
    }

    private fun layoutPanel(panel: NativeToolsPanel, kbw: Int, kbh: Int) {
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(kbw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(kbh, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, kbw, kbh)
    }

    private fun save(panel: NativeToolsPanel, kbw: Int, kbh: Int, fileName: String, outDir: File) {
        val bmp = Bitmap.createBitmap(kbw, kbh, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bmp))
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    private fun tap(view: MacroTabView, x: Float, y: Float) {
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle(); up.recycle()
    }

    private fun tapControl(view: MacroTabView, id: String) {
        val r = view.computeLayout().recRects.first { it.id == id }.rect
        tap(view, r.centerX() + 30f, r.centerY())
    }

    @Test
    fun `render all four Macros tab states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()
        val host = fakeHost()

        MacroRecorder.discard()
        resetMacroNamingStateForTest()

        // macro — idle, no saved macros.
        run {
            val panel = newPanel(context, host, g.kbw, g.kbh)
            panel.open("macro")
            layoutPanel(panel, g.kbw, g.kbh)
            save(panel, g.kbw, g.kbh, "tab_macro.png", outDir)
        }

        // macro-recording — tap Record, then REOPEN Macros (a fresh
        // MacroTabView, matching a real close+reopen round trip) so the new
        // view's own init lands on the Stop row.
        run {
            val panel = newPanel(context, host, g.kbw, g.kbh)
            panel.open("macro")
            layoutPanel(panel, g.kbw, g.kbh)
            tapControl(panel.getChildAt(0) as MacroTabView, "record")

            panel.open("macro") // reopen — visibility back to VISIBLE, fresh child view
            layoutPanel(panel, g.kbw, g.kbh)
            val recView = panel.getChildAt(0) as MacroTabView
            MacroRecorder.record("commitText", "hello")
            MacroRecorder.record("typeKey", "!")
            // The nav-tab "still recording" dot is [NativeToolsPanel]'s own
            // concern, driven by [MacroRecorder.listener] in the real IME
            // (see MacroStore.kt's own doc) — set directly here so this
            // screenshot shows the full, wired-up picture rather than the
            // panel's un-networked default.
            panel.macroRecording = true
            save(panel, g.kbw, g.kbh, "tab_macro-recording.png", outDir)
        }

        // macro-naming — from the still-recording state above, tap Stop.
        run {
            val panel = newPanel(context, host, g.kbw, g.kbh)
            panel.open("macro") // MacroRecorder is still recording -> lands straight on the Stop row
            layoutPanel(panel, g.kbw, g.kbh)
            tapControl(panel.getChildAt(0) as MacroTabView, "stop")
            save(panel, g.kbw, g.kbh, "tab_macro-naming.png", outDir)
        }
        MacroRecorder.discard()
        resetMacroNamingStateForTest()

        // macro-list — two saved macros.
        run {
            MacroStore(context).save("Sign-off", listOf(MacroMath.MacroStep("commitText", listOf("Best,\nAlex"))))
            MacroStore(context).save("Delete word", listOf(MacroMath.MacroStep("deleteBack"), MacroMath.MacroStep("deleteBack")))
            val panel = newPanel(context, host, g.kbw, g.kbh)
            panel.open("macro")
            layoutPanel(panel, g.kbw, g.kbh)
            save(panel, g.kbw, g.kbh, "tab_macro-list.png", outDir)
        }
    }
}
