package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The Tools Panel Dictionary tab ([DefineTabView] / [DefineContentView]) at
 * phone density: the language picker's ISO codes, their spoken names and
 * touch size, did-you-mean, and the synonym swap — against the REAL bundled
 * corpora.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabDefineTest {

    private class RecordingHost(private val before: String, private var lang: String = "en") : ToolsHost {
        val committed = mutableListOf<String>()
        var deletes = 0
        val langsSet = mutableListOf<String>()
        override fun commitText(text: String) { committed.add(text) }
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = before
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
        override fun setDictLang(v: String) { langsSet.add(v); lang = v }
        override fun dictLang(): String = lang
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun typeKey(ch: String) {}
        override fun deleteBack() { deletes++ }
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = ""
        override val proUnlocked: Boolean = true
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = true,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private var closed = 0

    private fun tab(host: ToolsHost): Pair<DefineTabView, DefineContentView> {
        val app = RuntimeEnvironment.getApplication()
        val w = app.resources.displayMetrics.widthPixels
        val s = w.toFloat() / PortraitLayout.KBW
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = s
            override fun closePanel() { closed++ }
            override fun switchTab(id: String) {}
        }
        val tab = DefineTabView(app, host, env)
        val h = (650 * s).toInt()
        tab.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        tab.layout(0, 0, w, h)
        val content = (0 until tab.childCount).map { tab.getChildAt(it) }.filterIsInstance<DefineContentView>().single()
        return tab to content
    }

    private fun awaitSettled(tab: DefineTabView) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!tab.hasSettledResultForTest() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue("the lookup never landed", tab.hasSettledResultForTest())
    }

    private fun frame(v: View) {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
    }

    @Test
    fun `the language picker shows ISO codes in the same order, with full names for TalkBack`() {
        val (_, content) = tab(RecordingHost(""))
        val options = content.langOptionsForTest()
        assertEquals(listOf("en", "de", "fr", "it", "es", "ja", "ko", "zh", "ar"), options.map { it.first })
        assertEquals(MultiLangDict.LANGS.map { it.code }, options.map { it.first })
        assertEquals("English", options[0].second)
        assertEquals("German (Deutsch)", options[1].second)
        assertEquals("Japanese (日本語)", options[5].second)

        val provider = content.accessibilityNodeProvider
        assertNotNull(provider)
        assertEquals("German (Deutsch)", provider.createAccessibilityNodeInfo(1)!!.contentDescription.toString())
        assertTrue("the active language is announced as selected", provider.createAccessibilityNodeInfo(0)!!.isSelected)
    }

    /** Nine options across a 405dp phone are ~44dp wide each whatever the
     *  layout; the band they sit in is sized to about 40dp, and their touch
     *  boxes tile it edge to edge with no dead gaps. */
    @Test
    fun `each language is a comfortable touch target, and the row has no dead gaps`() {
        val (_, content) = tab(RecordingHost(""))
        val app = RuntimeEnvironment.getApplication()
        val s = app.resources.displayMetrics.widthPixels.toFloat() / PortraitLayout.KBW
        val dp = app.resources.displayMetrics.density
        val boxes = content.langOptionsForTest().map { it.third }
        for (b in boxes) {
            assertTrue("${b.height() * s / dp}dp tall, under 40dp", b.height() * s >= 40f * dp - 0.5f)
            assertTrue("${b.width() * s / dp}dp wide, under 43dp", b.width() * s >= 43f * dp - 0.5f)
        }
        assertEquals(0f, boxes.first().left, 0.01f)
        assertEquals(PortraitLayout.KBW.toFloat(), boxes.last().right, 1f)
        for (i in 1 until boxes.size) assertEquals(boxes[i - 1].right, boxes[i].left, 0.01f)
    }

    @Test
    fun `tapping a language code switches the dictionary language`() {
        val host = RecordingHost("")
        val (_, content) = tab(host)
        val de = content.langOptionsForTest()[1].third
        content.tapForTest(de.centerX(), de.centerY())
        assertEquals(listOf("de"), host.langsSet)
        assertEquals("de", content.currentLangForTest())
    }

    @Test
    fun `a function word resolves in the tab`() {
        val (tab, content) = tab(RecordingHost("Look at The"))
        awaitSettled(tab)
        frame(content)
        assertTrue("no did-you-mean for a word that defines", content.hitsForTest().none { it.kind == DictEntryRenderer.HitKind.SUGGESTION })
    }

    @Test
    fun `a misspelling offers near spellings and a tap looks one up`() {
        val host = RecordingHost("so happpy")
        val (tab, content) = tab(host)
        awaitSettled(tab)
        frame(content)
        val happy = content.hitsForTest().firstOrNull { it.kind == DictEntryRenderer.HitKind.SUGGESTION && it.word == "happy" }
        assertNotNull("expected 'happy' as a suggestion, got ${content.hitsForTest().map { it.word }}", happy)
        content.tapForTest(happy!!.rect.centerX(), happy.rect.centerY())
        assertEquals("happy", content.lookupWordForTest())
        assertTrue("a suggestion tap never edits the field", host.committed.isEmpty())
        assertEquals("the panel stays open on the new entry", 0, closed)
    }

    @Test
    fun `tapping a synonym still swaps the word before the caret`() {
        val host = RecordingHost("I am happy")
        val (tab, content) = tab(host)
        awaitSettled(tab)
        frame(content)
        // "glad" may sit below the fold; scroll is not needed for the seam,
        // which takes content coordinates, but the tap must land in the body.
        val glad = content.hitsForTest().first { it.word == "glad" }
        assertEquals(DictEntryRenderer.HitKind.SYNONYM, glad.kind)
        content.tapForTest(glad.rect.centerX(), glad.rect.centerY())
        assertEquals(5, host.deletes)
        assertEquals(listOf("glad"), host.committed)
        assertEquals(1, closed)
        assertFalse(content.langOptionsForTest().isEmpty())
    }
}
