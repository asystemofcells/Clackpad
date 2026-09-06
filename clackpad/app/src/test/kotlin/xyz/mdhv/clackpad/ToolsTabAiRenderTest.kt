package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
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
 * AI TAB PARITY — NATIVE RENDERER. Sibling to [ToolsTabClipRenderTest] (same
 * fake-host / Robolectric / gated-render discipline) covering [AiTabView]'s
 * four states side-by-side comparable against `scripts/tools_panel_ref_ai.mjs
 * --tab ai|ai-empty|ai-private|ai-sheet`'s browser screenshots.
 *
 * RENDERS [AiTabView] DIRECTLY, NOT THROUGH [NativeToolsPanel] — unlike
 * [ToolsTabClipRenderTest]'s precedent. [NativeToolsPanel] only forwards
 * [ToolsHostCallbacks] pushes to WHATEVER tab is current, and exposes no way
 * to reach the tab View instance it created — fine for a tab whose every
 * state is reachable purely through [ToolsHost]/[ToolsCapabilities] (Clip),
 * but the `ai-sheet` state here needs to fire [ToolsHostCallbacks.onAiRewrite]
 * on the SAME instance a tap already put into "request in flight", which
 * this file only has a reference to when it builds [AiTabView] itself. Sized
 * to [ToolsNavLayout.bodyBounds]'s own `hfixed` body rect (the same body a
 * panel-hosted tab would actually get), so the PNG frames the same content
 * area the reference script's whole-panel screenshot does, minus the nav
 * bar — noted as the one framing difference from [ToolsTabClipRenderTest]'s
 * whole-panel screenshots when comparing side-by-sides.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabAiRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/tools/ai/native"
    }

    private fun fakeHost(
        privateMode: Boolean = false,
        proUnlocked: Boolean = true,
        aiAvailable: Boolean = true,
        translateLabel: String = "Spanish",
        onAiRewriteCall: ((String, String) -> Unit)? = null,
    ): ToolsHost = object : ToolsHost {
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
        override fun aiRewrite(text: String, tone: String) { onAiRewriteCall?.invoke(text, tone) }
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
        override val proUnlocked: Boolean = proUnlocked
        override fun translateTargetLabel(): String = translateLabel
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = privateMode,
            aiAvailable = aiAvailable, onlineGifAllowed = true,
        )
    }

    private class FakeEnv(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun renderAndSave(view: View, w: Int, h: Int, fileName: String, outDir: File) {
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render all four AI tab states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val body = ToolsNavLayout.bodyBounds(g.kbw, g.kbh, "hfixed")
        val w = body.w.roundToInt()
        val h = body.h.roundToInt()
        val context = RuntimeEnvironment.getApplication()

        // ai — tones + Translate, Pro unlocked, model available.
        renderAndSave(AiTabView(context, fakeHost(), FakeEnv(fakeHost())), w, h, "ai.png", outDir)

        // ai-empty — Pro unlocked, no on-device model.
        renderAndSave(AiTabView(context, fakeHost(aiAvailable = false), FakeEnv(fakeHost(aiAvailable = false))), w, h, "ai-empty.png", outDir)

        // ai-private — Private Mode message only.
        renderAndSave(AiTabView(context, fakeHost(privateMode = true), FakeEnv(fakeHost(privateMode = true))), w, h, "ai-private.png", outDir)

        // ai-sheet — tap Translate, then fire onAiRewrite as the async result would.
        val host = fakeHost()
        val env = FakeEnv(host)
        val sheetView = AiTabView(context, host, env)
        sheetView.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        sheetView.layout(0, 0, w, h)
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        val up = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_UP, 100f, 100f, 0)
        sheetView.onTouchEvent(down)
        sheetView.onTouchEvent(up)
        down.recycle(); up.recycle()
        sheetView.onAiRewrite("El zorro marrón rápido salta sobre el perro perezoso.")
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sheetView.draw(Canvas(bmp))
        File(outDir, "ai-sheet.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }
}
