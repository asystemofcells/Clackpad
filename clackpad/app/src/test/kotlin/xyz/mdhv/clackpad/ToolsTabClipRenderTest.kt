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
 * TOOLS-PANEL CLIPBOARD TAB PARITY — NATIVE RENDERER. Sibling to
 * [NativeToolsPanelRenderTest] (same fake-host / Robolectric / gated-render
 * discipline) but exercises [ToolsTabClip]'s real content instead of the
 * "Coming to the native keyboard soon" placeholder: opens the tools panel
 * on the Clipboard tab with a FAKE [ToolsHost] returning five sample clips
 * — one pinned, one sensitive/masked — the exact fixture
 * `scripts/tools_panel_ref.mjs --tab clip`'s own `CLIP_SAMPLES` uses, so the
 * two renders (this PNG and that script's `ref/tab_clip.png`) are directly
 * comparable region-by-region.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * [NativeToolsPanelRenderTest] (the app module's `build.gradle.kts` already
 * forwards this system property into the unit-test JVM for every test, not
 * just that one).
 *
 * OUTPUT PATH: scratchpad, not `build/` — same reasoning as
 * [NativeToolsPanelRenderTest]'s own doc.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabClipRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"

        /** Matches `scripts/tools_panel_ref.mjs`'s `CLIP_SAMPLES` exactly —
         *  see [ToolsHost.clipHistory]'s kdoc for the field shape. */
        private fun sampleClipHistoryJson(): String = """[
            {"id":"c1","text":"https://example.com/reset-password?token=abc123","at":5000,"sensitive":false,"pinned":true},
            {"id":"c2","text":"4111 1111 1111 1111","at":4000,"sensitive":true,"pinned":false},
            {"id":"c3","text":"jane.doe@example.com","at":3000,"sensitive":false,"pinned":false},
            {"id":"c4","text":"Remember to pick up milk on the way home from work today.","at":2000,"sensitive":false,"pinned":false},
            {"id":"c5","text":"555-123-4567","at":1000,"sensitive":false,"pinned":false}
        ]""".trimIndent()
    }

    /** A fake [ToolsHost] whose [ToolsHost.clipHistory] returns the fixture
     *  above; every other method is a harmless no-op/empty value, same
     *  spirit as [NativeToolsPanelRenderTest]'s own `fakeHost`. */
    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = sampleClipHistoryJson()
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

    @Test
    fun `render the clipboard tab with five sample clips`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        ToolsTabClip.register()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open("clip")

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, "tab_clip.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    /**
     * The EMPTY-clipboard ([ClipFlowMath.SAMPLES]) state — the first-run
     * surface every user meets, and the one the item-11 freeze lived in —
     * rendered twice: at rest, and mid-drag one pitch along. The browser
     * wires this flow exactly like the real one
     * (`wireLoopingCoverflow(flow, sampleSlots, SAMPLES.length)`,
     * keyboard.html:12017), so both PNGs are directly comparable with
     * `scripts/tools_panel_ref.mjs --tab clip` scrolled the same amount.
     * Same `-Dskinparity` gate as the case above.
     */
    @Test
    fun `render the empty-clipboard coverflow at rest and dragged one pitch`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        ToolsTabClip.register()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val emptyHost = object : ToolsHost by fakeHost() {
            override fun clipHistory(): String = "[]"
        }
        val panel = NativeToolsPanel(RuntimeEnvironment.getApplication(), emptyHost)
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open("clip")
        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        fun shoot(name: String) {
            val b = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
            panel.draw(Canvas(b))
            File(outDir, name).outputStream().use { out -> b.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
        shoot("tab_clip_empty.png")

        // One pitch of finger travel, dispatched through the real panel.
        val clip = panel.getChildAt(0)
        val y = (clip.top + clip.height / 2).toFloat()
        val x0 = 900f
        var t = 0L
        fun ev(action: Int, x: Float) {
            val e = android.view.MotionEvent.obtain(0L, t, action, x, y, 0)
            panel.dispatchTouchEvent(e)
            e.recycle()
        }
        ev(android.view.MotionEvent.ACTION_DOWN, x0)
        for (i in 1..8) {
            t += 8
            ev(android.view.MotionEvent.ACTION_MOVE, x0 - ClipFlowMath.PITCH * i / 8f)
        }
        t += 8
        ev(android.view.MotionEvent.ACTION_UP, x0 - ClipFlowMath.PITCH)
        shoot("tab_clip_empty_dragged.png")
    }
}
