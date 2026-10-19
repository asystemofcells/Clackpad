package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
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

    private class RecordingHost(
        private val before: String,
        private var lang: String = "en",
        privateMode: Boolean = true,
    ) : ToolsHost {
        val committed = mutableListOf<String>()
        var deletes = 0
        val langsSet = mutableListOf<String>()
        var searches = 0
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind,
            tabId: String,
            placeholder: String,
            initialQuery: String,
            callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean { searches++; return true }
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
            canRecover = true, canFloat = true, privateMode = privateMode,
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

    /** The Dictionary tab shows one entry in about two thirds of the board; an entry that does
     *  not fit scrolls above a strip of its own that holds the same chevron as the sheet (it
     *  used to give no sign at all that more senses waited below). */
    @Test
    fun `an entry taller than the tab scrolls above a strip that holds the scroll hint`() {
        val (tab, content) = tab(RecordingHost("I am key"))
        awaitSettled(tab)
        frame(content); frame(content)
        assertTrue("key is taller than the tab: ${content.maxScrollForTest()}", content.maxScrollForTest() > 100f)
        assertEquals(ScrollHint.GUTTER, content.hintGutterForTest(), 0.01f)
        val s = content.width.toFloat() / PortraitLayout.KBW
        val bmp = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
        content.draw(Canvas(bmp))
        val duH = content.height / s
        val box = ScrollHint().chevronBox(PortraitLayout.KBW.toFloat(), duH - ScrollHint.GUTTER)
        var chevronPixels = 0
        for (y in ((duH - ScrollHint.GUTTER) * s).toInt() + 1 until content.height) for (x in 0 until content.width) {
            val c = bmp.getPixel(x, y)
            val inBox = x >= box.left * s && x < box.right * s && y >= box.top * s && y < box.bottom * s
            if (inBox) { if (android.graphics.Color.alpha(c) > 0) chevronPixels++ }
            else assertEquals("no body pixel in the hint strip at ($x,$y)", 0, android.graphics.Color.alpha(c))
        }
        assertTrue("the chevron is drawn: $chevronPixels", chevronPixels > 30)
        // a drag scrolls, and at the end the chevron is gone
        val t0 = 100L
        repeat(30) { i ->
            val t = t0 + i * 100
            content.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, content.width / 2f, content.height * 0.8f, 0))
            content.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, content.width / 2f, content.height * 0.5f, 0))
            content.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, content.width / 2f, content.height * 0.3f, 0))
            frame(content)
        }
        assertEquals(content.maxScrollForTest(), content.scrollForTest(), 1f)
        val end = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
        content.draw(Canvas(end))
        for (y in ((duH - ScrollHint.GUTTER) * s).toInt() + 1 until content.height) for (x in 0 until content.width) {
            assertEquals("no chevron once the end is reached ($x,$y)", 0, android.graphics.Color.alpha(end.getPixel(x, y)))
        }
        // a short entry needs no strip
        val (tab2, content2) = tab(RecordingHost("I am zzqxv"))
        awaitSettled(tab2)
        frame(content2); frame(content2)
        assertEquals(0f, content2.hintGutterForTest(), 0.01f)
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

        // TalkBack: [0] is the search box, then one node per language.
        val provider = content.accessibilityNodeProvider
        assertNotNull(provider)
        assertEquals("Look up a word", provider.createAccessibilityNodeInfo(0)!!.contentDescription.toString())
        assertEquals("German (Deutsch)", provider.createAccessibilityNodeInfo(2)!!.contentDescription.toString())
        assertTrue("the active language is announced as selected", provider.createAccessibilityNodeInfo(1)!!.isSelected)
        assertFalse(provider.createAccessibilityNodeInfo(2)!!.isSelected)
    }

    @Test
    fun `TalkBack can pick a language by touch or by action`() {
        val host = RecordingHost("")
        val (_, content) = tab(host)
        val s = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels.toFloat() / PortraitLayout.KBW
        val fr = content.langOptionsForTest()[2].third
        content.onHoverEvent(MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_HOVER_ENTER, fr.centerX() * s, (fr.top + 10f) * s, 0))
        assertEquals("explore-by-touch lands on French", 3, content.hoveredControlForTest())
        val provider = content.accessibilityNodeProvider
        assertTrue(provider.performAction(3, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals("fr", content.currentLangForTest())
        assertTrue(provider.createAccessibilityNodeInfo(3)!!.isSelected)
        assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals("the search box hands the lookup to the keyboard", 1, host.searches)
    }

    /** Nine options across a 405dp phone are ~44dp wide each whatever the
     *  layout; each is 48dp tall, and their touch boxes tile the row edge to
     *  edge with no dead gaps. */
    @Test
    fun `each language is a comfortable touch target, and the row has no dead gaps`() {
        val (_, content) = tab(RecordingHost(""))
        val app = RuntimeEnvironment.getApplication()
        val s = app.resources.displayMetrics.widthPixels.toFloat() / PortraitLayout.KBW
        val dp = app.resources.displayMetrics.density
        val boxes = content.langOptionsForTest().map { it.third }
        for (b in boxes) {
            assertTrue("${b.height() * s / dp}dp tall, under 48dp", b.height() * s >= 48f * dp - 0.5f)
            assertTrue("${b.width() * s / dp}dp wide, under 43dp", b.width() * s >= 43f * dp - 0.5f)
        }
        assertEquals(0f, boxes.first().left, 0.01f)
        assertEquals(PortraitLayout.KBW.toFloat(), boxes.last().right, 1f)
        for (i in 1 until boxes.size) assertEquals(boxes[i - 1].right, boxes[i].left, 0.01f)
    }

    /** The language boxes neither eat a slightly low tap on the search box
     *  nor reach over the entry below them. */
    @Test
    fun `the language boxes leave the search box and the entry alone`() {
        val host = RecordingHost("I am happy")
        val (tab, content) = tab(host)
        awaitSettled(tab)
        frame(content)
        val search = content.searchHitForTest()
        val boxes = content.langOptionsForTest().map { it.third }
        assertTrue("a gap under the search box still belongs to it", boxes.all { it.top >= search.bottom })
        assertTrue("the entry starts below the language boxes", boxes.all { it.bottom <= content.entryTopForTest() })
        content.tapForTest(search.centerX(), search.bottom - 2f)
        assertEquals(1, host.searches)
        assertTrue("no language was switched", host.langsSet.isEmpty())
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
        assertEquals("the", content.entryWordForTest())
        assertTrue("no did-you-mean for a word that defines", content.hitsForTest().none { it.kind == DictEntryRenderer.HitKind.SUGGESTION })
    }

    /** Waits until every Wordbook write queued so far has run: [DefineLookup]
     *  records on the same single-thread executor it looks words up on. */
    private fun drainLookups() {
        var done = false
        DefineLookup.lookup(RuntimeEnvironment.getApplication(), "light", MultiLangDict.ENGLISH, 0) { done = true }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue(done)
    }

    /** Outside Private Mode the tab records what it looks up, but the word
     *  before the caret mid-sentence is usually "the" or "to": a review card
     *  for one of those teaches nothing. */
    @Test
    fun `a function word under the caret never joins the Wordbook`() {
        val app = RuntimeEnvironment.getApplication()
        Wordbook.clear(app)
        val (tab, content) = tab(RecordingHost("I went to the", privateMode = false))
        awaitSettled(tab)
        frame(content)
        assertEquals("the", content.entryWordForTest())
        drainLookups()
        assertEquals("nothing recorded for 'the'", 0, Wordbook.rows(app).length())

        val (tab2, _) = this.tab(RecordingHost("so happy", privateMode = false))
        awaitSettled(tab2)
        drainLookups()
        val rows = Wordbook.rows(app)
        assertEquals("a real word still is", 1, rows.length())
        assertEquals("happy", rows.getJSONObject(0).getString("w"))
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
        // "glad" may sit below the fold (the entry has every sense now): scroll it into view,
        // then tap where it is on screen, as a finger would.
        val glad = content.hitsForTest().first { it.word == "glad" }
        assertEquals(DictEntryRenderer.HitKind.SYNONYM, glad.kind)
        content.scrollToForTest(glad.rect.centerY() - (content.entryTopForTest() + 80f))
        frame(content)
        content.tapForTest(glad.rect.centerX(), glad.rect.centerY() - content.scrollForTest())
        assertEquals(5, host.deletes)
        assertEquals(listOf("glad"), host.committed)
        assertEquals(1, closed)
        assertFalse(content.langOptionsForTest().isEmpty())
    }
}
