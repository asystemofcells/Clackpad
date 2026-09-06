package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * MACROS TAB PARITY — NATIVE RENDERER. Sibling to [ToolsTabAiRenderTest]/
 * [ToolsTabClipRenderTest] (same fake-host / Robolectric / gated-render
 * discipline), comparable against `scripts/tools_panel_ref_ai.mjs --tab
 * macro|macro-recording|macro-naming|macro-list`'s browser screenshots.
 *
 * Renders [MacroTabView] DIRECTLY (see [ToolsTabAiRenderTest]'s doc for why
 * this wave's tabs do that rather than going through [NativeToolsPanel]) —
 * `macro-recording`/`macro-naming` are driven by REAL taps through
 * [MacroTabView.onTouchEvent] (the same [MacroTabView] internal seams
 * [ToolsTabMacroTest] uses), not by poking private state, so the rendered
 * frame is whatever an actual user interaction would produce.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabMacroRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/tools/macro/native"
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

    private class FakeEnv(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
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

    private fun save(view: MacroTabView, w: Int, h: Int, fileName: String, outDir: File) {
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render all four Macros tab states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val body = ToolsNavLayout.bodyBounds(g.kbw, g.kbh, "hfixed")
        val w = body.w.roundToInt()
        val h = body.h.roundToInt()
        val context = RuntimeEnvironment.getApplication()

        MacroRecorder.discard()
        val host = fakeHost()

        // macro — idle, no saved macros.
        val idleView = MacroTabView(context, host, FakeEnv(host))
        save(idleView, w, h, "macro.png", outDir)

        // macro-recording — a real tap on "Record new macro".
        MacroRecorder.discard()
        val recView = MacroTabView(context, host, FakeEnv(host))
        recView.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        recView.layout(0, 0, w, h)
        tapControl(recView, "record")
        MacroRecorder.record("commitText", "hello")
        MacroRecorder.record("typeKey", "!")
        save(recView, w, h, "macro-recording.png", outDir)

        // macro-naming — Record, then Stop.
        val nameView = MacroTabView(context, host, FakeEnv(host))
        nameView.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        nameView.layout(0, 0, w, h)
        tapControl(nameView, "stop") // MacroRecorder is already recording from above — reopen lands straight on Stop
        save(nameView, w, h, "macro-naming.png", outDir)
        MacroRecorder.discard()

        // macro-list — two saved macros.
        val listStore = MacroStore(context)
        listStore.save("Sign-off", listOf(MacroMath.MacroStep("commitText", listOf("Best,\nAlex"))))
        listStore.save("Delete word", listOf(MacroMath.MacroStep("deleteBack"), MacroMath.MacroStep("deleteBack")))
        val listView = MacroTabView(context, host, FakeEnv(host))
        save(listView, w, h, "macro-list.png", outDir)
    }
}
