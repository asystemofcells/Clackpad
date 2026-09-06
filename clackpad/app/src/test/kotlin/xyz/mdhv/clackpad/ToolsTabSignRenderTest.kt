package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TOOLS-PANEL SIGN TAB PARITY — NATIVE RENDERER. Sibling to
 * [ToolsTabClipRenderTest]/[ToolsTabGifRenderTest]/[ToolsTabVoiceRenderTest]
 * — renders the Sign tab empty (hint visible, no Insert pill) and with one
 * drawn stroke (hint gone, Insert pill shown), driving the SAME touch path
 * a real finger would (`onTouchEvent` DOWN/MOVE/MOVE/UP), matching
 * `scripts/tools_panel_ref_media.mjs --tab sign`'s own real-pointer-events
 * stroke.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`.
 * OUTPUT PATH: `scratchpad/skin-parity/tools/sign/native/`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabSignRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/tools/sign/native"
    }

    private var insertedBytes: ByteArray? = null

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun typeKey(ch: String) {}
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
        override fun insertSignaturePng(bytes: ByteArray) { insertedBytes = bytes }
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

    private fun renderOne(stem: String, outDir: File, prep: (SignTabView) -> Unit) {
        ToolsTabSign.register()
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open("sign")

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        (panel.getChildAt(0) as? SignTabView)?.let(prep)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render the sign tab empty and with one stroke`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        renderOne("tab_sign_empty", outDir) {}
        renderOne("tab_sign_stroke", outDir) { view -> drawStroke(view) }
    }

    private fun drawStroke(view: SignTabView) {
        val pts = listOf(300f to 700f, 500f to 600f, 700f to 500f, 900f to 460f, 1100f to 500f)
        var t = 0L
        val down = MotionEvent.obtain(0, t, MotionEvent.ACTION_DOWN, pts[0].first, pts[0].second, 0)
        view.onTouchEvent(down)
        down.recycle()
        for (i in 1 until pts.size) {
            t += 16
            val move = MotionEvent.obtain(0, t, MotionEvent.ACTION_MOVE, pts[i].first, pts[i].second, 0)
            view.onTouchEvent(move)
            move.recycle()
        }
        t += 16
        val up = MotionEvent.obtain(0, t, MotionEvent.ACTION_UP, pts.last().first, pts.last().second, 0)
        view.onTouchEvent(up)
        up.recycle()
    }
}
