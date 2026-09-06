package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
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
 * TOOLS-PANEL RECOVERY TAB PARITY — NATIVE RENDERER. Sibling to
 * [ToolsTabClipRenderTest] (same fake-host / Robolectric / gated-render /
 * whole-panel-screenshot discipline) but exercises [ToolsTabRecovery]'s real
 * content instead of the "Coming to the native keyboard soon" placeholder:
 * opens the tools panel on the Recovery tab with a fake [ToolsHost] whose
 * [ToolsHost.recoveryHistory] returns three sample entries, ONE still
 * masked (`r1`) and two already revealed (`r2`, `r3`) — the exact fixture
 * `scripts/tools_panel_ref.mjs --tab recover`'s own `RECOVERY_SAMPLES` uses
 * (that script reveals the same two ids via real clicks before its own
 * screenshot), so the two renders are directly comparable region-by-region.
 * [RecoveryTabView]'s `initialRevealed` constructor param exists exactly
 * for this — see that class's own doc.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * [NativeToolsPanelRenderTest].
 *
 * OUTPUT PATH: scratchpad, not `build/` — same reasoning as
 * [NativeToolsPanelRenderTest]'s own doc.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabRecoveryRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"

        /** Matches `scripts/tools_panel_ref.mjs`'s `RECOVERY_SAMPLES` exactly. */
        private fun sampleRecoveryHistoryJson(): String = """[
            {"id":"r1","text":"hello world this got deleted","at":1000,"kind":"delete"},
            {"id":"r2","text":"another lost fragment of text","at":2000,"kind":"leave"},
            {"id":"r3","text":"a third one just to see three cards","at":3000,"kind":"delete"}
        ]""".trimIndent()
    }

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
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
        override fun recoveryHistory(): String = sampleRecoveryHistoryJson()
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun dictLang(): String = "en"
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val proUnlocked: Boolean = true
        override fun translateTargetLabel(): String = ""
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    @Test
    fun `render the recovery tab with three samples one still masked`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val context = RuntimeEnvironment.getApplication()
        // recovery_window must read "on" for RecoveryTabView to show the
        // list instead of the off-explainer — see that class's own
        // "CFG.recoveryWindow GAP" doc for why this is a direct pref read.
        context.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
            .edit().putString("recovery_window", "60s").apply()

        NativeToolsPanel.registerTab(ToolsTabRecovery.ID) { ctx, host, env ->
            RecoveryTabView(ctx, host, env, initialRevealed = setOf("r2", "r3"))
        }

        val g = PortraitLayout.compute(PortraitGeometryInput())

        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(ToolsTabRecovery.ID)

        panel.measure(
            View.MeasureSpec.makeMeasureSpec(g.kbw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(g.kbh, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, "tab_recover.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }
}
