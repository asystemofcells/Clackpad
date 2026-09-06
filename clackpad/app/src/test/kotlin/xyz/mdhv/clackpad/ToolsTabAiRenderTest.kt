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
 * AI TAB PARITY — NATIVE RENDERER. Sibling to [ToolsTabClipRenderTest] (same
 * fake-host / Robolectric / gated-render discipline, and — unlike this
 * file's own earlier revision — the SAME "render the whole
 * [NativeToolsPanel], not the bare tab View" approach, so the PNG frames
 * the identical content area, at the identical `1637×`[PortraitLayout]
 * geometry and `scale=1`, that `scripts/tools_panel_ref_ai.mjs --tab
 * ai|ai-empty|ai-private|ai-sheet`'s whole-panel screenshots do). Covers
 * [AiTabView]'s four states.
 *
 * REACHING EACH STATE: [NativeToolsPanel.open] switches tabs directly by id
 * — it does not consult nav-tab visibility (so Private Mode dropping the
 * "ai" nav entry doesn't stop `.open("ai")` from working here, same as
 * [ClipTabView]'s tab needs no nav click either). For `ai-sheet`, this reads
 * the just-opened tab View back via [NativeToolsPanel.getChildAt] (the panel
 * hosts exactly one child, the current tab — see that class's own doc) to
 * fire a real tap, then calls [NativeToolsPanel.onAiRewrite] — a public
 * override of [ToolsHostCallbacks] that forwards to whichever tab is
 * current — exactly the same path a real async AI result arrives through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabAiRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"
    }

    private fun fakeHost(
        privateMode: Boolean = false,
        proUnlockedVal: Boolean = true,
        aiAvailable: Boolean = true,
        aiModelsJson: String = "",
    ): ToolsHost = object : ToolsHost {
        override fun aiModels(): String = aiModelsJson
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = "The quick brown fox jumps over the lazy dog."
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
        override fun aiSupported(): Boolean = aiAvailable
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
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override val proUnlocked: Boolean = proUnlockedVal
        override fun translateTargetLabel(): String = "Spanish"
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = privateMode,
            aiAvailable = aiAvailable, onlineGifAllowed = true,
        )
    }

    private fun newPanel(context: android.content.Context, host: ToolsHost, kbw: Int, kbh: Int): NativeToolsPanel {
        ToolsTabAi.register()
        val panel = NativeToolsPanel(context, host)
        panel.setGeometry(kbw = kbw, kbh = kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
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

    @Test
    fun `render all four AI tab states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        // chinShown=false: every state below sets the fake host's
        // `proUnlocked=true` (needed to see the tone cards at all — see
        // ToolsHost.proUnlocked's own doc), and `chinShown()` in
        // keyboard.html is `CFG.chin || !CFG.proUnlocked` — a Pro user with
        // no explicit `CFG.chin` override loses the bottom watermark chin
        // row entirely, which is 64 design units of KBH (864 -> 800).
        // Confirmed against a live browser: `scripts/tools_panel_ref_ai.mjs
        // --tab ai` (proUnlocked:true) measures `.cpclip.show` at
        // 1637×800, not 864 — using the default chinShown=true here would
        // silently render 64 units of extra (unused) canvas the reference
        // never has.
        val g = PortraitLayout.compute(PortraitGeometryInput(chinShown = false))
        val context = RuntimeEnvironment.getApplication()

        // ai — tones + Translate, Pro unlocked, model available.
        run {
            val panel = newPanel(context, fakeHost(), g.kbw, g.kbh)
            panel.open("ai")
            layoutPanel(panel, g.kbw, g.kbh)
            save(panel, g.kbw, g.kbh, "tab_ai.png", outDir)
        }

        // ai-empty — Pro unlocked, no on-device model.
        run {
            val panel = newPanel(context, fakeHost(aiAvailable = false), g.kbw, g.kbh)
            panel.open("ai")
            layoutPanel(panel, g.kbw, g.kbh)
            save(panel, g.kbw, g.kbh, "tab_ai-empty.png", outDir)
        }

        // ai-private — Private Mode message only.
        run {
            val panel = newPanel(context, fakeHost(privateMode = true), g.kbw, g.kbh)
            panel.open("ai")
            layoutPanel(panel, g.kbw, g.kbh)
            save(panel, g.kbw, g.kbh, "tab_ai-private.png", outDir)
        }

        // ai-sheet — tap Translate on the hosted tab View, then fire
        // onAiRewrite through the PANEL's own ToolsHostCallbacks forwarding,
        // exactly as a real async result would arrive.
        run {
            val host = fakeHost()
            val panel = newPanel(context, host, g.kbw, g.kbh)
            panel.open("ai")
            layoutPanel(panel, g.kbw, g.kbh)

            val body = ToolsNavLayout.bodyBounds(g.kbw, g.kbh, "hfixed")
            val tabView = panel.getChildAt(0) as AiTabView
            val downX = body.w / 2f
            val downY = 40f
            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, downX, downY, 0)
            val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, downX, downY, 0)
            tabView.onTouchEvent(down)
            tabView.onTouchEvent(up)
            down.recycle(); up.recycle()

            panel.onAiRewrite("El zorro marrón rápido salta sobre el perro perezoso.")
            save(panel, g.kbw, g.kbh, "tab_ai-sheet.png", outDir)
        }

        // ai-empty-models — item6-b: one downloaded-but-off, one downloading,
        // one needs-key model, via the real ToolsHost.aiModels() JSON path
        // (not the literal FALLBACK_MODELS list the plain "ai-empty" case
        // above renders).
        run {
            val fixture = """
                [
                  {"mono":"Ge","name":"Gemini Nano","tag":"On-device"},
                  {"mono":"Gm","name":"Gemma","tag":"Download","state":"downloaded_off"},
                  {"mono":"Ph","name":"Phi","tag":"Download","state":"downloading","pct":43},
                  {"mono":"Ll","name":"Llama","tag":"Download"},
                  {"mono":"Ai","name":"OpenAI","tag":"API key","state":"needs_key"}
                ]
            """.trimIndent()
            val panel = newPanel(context, fakeHost(aiAvailable = false, aiModelsJson = fixture), g.kbw, g.kbh)
            panel.open("ai")
            layoutPanel(panel, g.kbw, g.kbh)
            save(panel, g.kbw, g.kbh, "tab_ai-empty-models.png", outDir)
        }

        // ai-sheet-error — item6-i: same tap-then-callback path as ai-sheet,
        // but the async result is onAiError instead of onAiRewrite.
        run {
            val host = fakeHost()
            val panel = newPanel(context, host, g.kbw, g.kbh)
            panel.open("ai")
            layoutPanel(panel, g.kbw, g.kbh)

            val body = ToolsNavLayout.bodyBounds(g.kbw, g.kbh, "hfixed")
            val tabView = panel.getChildAt(0) as AiTabView
            val downX = body.w / 2f
            val downY = 40f
            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, downX, downY, 0)
            val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, downX, downY, 0)
            tabView.onTouchEvent(down)
            tabView.onTouchEvent(up)
            down.recycle(); up.recycle()

            panel.onAiError("quota exceeded")
            save(panel, g.kbw, g.kbh, "tab_ai-sheet-error.png", outDir)
        }
    }
}
