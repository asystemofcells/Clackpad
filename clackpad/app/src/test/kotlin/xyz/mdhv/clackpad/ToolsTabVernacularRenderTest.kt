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
 * item5-x4 — TOOLS-PANEL VERNACULAR TAB, NATIVE RENDERER. Sibling to
 * [ToolsTabHandRenderTest] (same fake-host / Robolectric / gated-render
 * discipline) but exercising [ToolsTabVernacular] against a SEEDED,
 * multi-bucket `learned_words` store — this tab has no `keyboard.html`
 * counterpart to diff against pixel-for-pixel (see that gap's own spec), so
 * this render's job is to confirm the CURRENT app's bucket actually leads,
 * not to match a reference screenshot.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * [ToolsTabHandRenderTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabVernacularRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"
        private const val CURRENT_APP = "com.example.chat"
        // A multi-bucket seed: a language-wide bucket, TWO different apps'
        // buckets (only CURRENT_APP's should render), and an _offApps entry
        // for a THIRD app (must not affect this app's own on/off state).
        private const val SEEDED_STORE = """{
            "en": {"clackpad": 12, "mdhv": 5},
            "en@com.example.chat": {"lol": 9, "brb": 4, "yeet": 2},
            "en@com.other.app": {"invoice": 30},
            "_offApps": ["com.other.app"]
        }"""
    }

    private fun fakeHost(learnedWordsJson: String, currentApp: String, onSave: (String) -> Unit = {}): ToolsHost =
        object : ToolsHost {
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
            override fun learnedWords(): String = learnedWordsJson
            override fun saveLearnedWords(json: String) { onSave(json) }
            override fun currentAppPackage(): String = currentApp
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
            override val proUnlocked: Boolean = true
            override fun translateTargetLabel(): String = ""
            override val capabilities: ToolsCapabilities = ToolsCapabilities(
                canRecover = true, canFloat = true, privateMode = false,
                aiAvailable = true, onlineGifAllowed = true,
            )
        }

    private fun renderPanel(host: ToolsHost, fileName: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
            .edit().clear().apply()

        ToolsTabVernacular.register()

        val g = PortraitLayout.compute(PortraitGeometryInput())
        val panel = NativeToolsPanel(context, host)
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(ToolsTabVernacular.ID)

        panel.measure(
            View.MeasureSpec.makeMeasureSpec(g.kbw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(g.kbh, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bmp))
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render the vernacular tab with the current app's bucket leading`() {
        renderPanel(fakeHost(SEEDED_STORE, CURRENT_APP), "tab_vernacular.png")
    }

    @Test
    fun `render the vernacular tab with no app in focus`() {
        renderPanel(fakeHost(SEEDED_STORE, ""), "tab_vernacular_no_app.png")
    }

    @Test
    fun `render the vernacular tab for a paused app`() {
        renderPanel(fakeHost(SEEDED_STORE, "com.other.app"), "tab_vernacular_paused.png")
    }

    /** Non-render logic check (always runs, not gated): the fake's seeded
     *  store really does put [CURRENT_APP]'s words ahead of the OTHER app's
     *  — i.e. this test would fail loudly if the seed above ever drifted to
     *  no longer exercise "current app leads", rather than the render tests
     *  silently rendering an empty/misleading screenshot. */
    @Test
    fun `seeded store actually leads with the current app's words`() {
        val store = org.json.JSONObject(SEEDED_STORE)
        val words = VernacularStore.wordsForApp(store, CURRENT_APP)
        org.junit.Assert.assertEquals(setOf("lol", "brb", "yeet"), words.keys)
        org.junit.Assert.assertTrue(VernacularStore.isPaused(store, "com.other.app"))
        org.junit.Assert.assertFalse(VernacularStore.isPaused(store, CURRENT_APP))
    }
}
