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

    /** [widthPx], [tabWDu] and [bodyDu] default to the portrait Tools Panel (the display's full width
     *  is the board's 1637 design units, the body 650 of them); [landscapeTab] and [portraitTab] build
     *  the other sizes the panel really has. */
    private fun tab(
        host: ToolsHost,
        widthPx: Int = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels,
        tabWDu: Float = PortraitLayout.KBW.toFloat(),
        bodyDu: Float = 650f,
    ): Pair<DefineTabView, DefineContentView> {
        val app = RuntimeEnvironment.getApplication()
        val w = widthPx
        val s = w.toFloat() / tabWDu
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = s
            override fun closePanel() { closed++ }
            override fun switchTab(id: String) {}
        }
        val tab = DefineTabView(app, host, env)
        val h = (bodyDu * s).toInt()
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
        assertTrue("over an entry the nine tiles are folded into the chip", content.langOptionsForTest().isEmpty())
        content.toggleLangRowForTest() // the chip unfolds them
        frame(content)
        val search = content.searchHitForTest()
        val boxes = content.langOptionsForTest().map { it.third }
        assertEquals(9, boxes.size)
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
        assertNotNull("the language chip is still there", content.chipHitForTest())
    }

    // ─────────────────────────────────────────────────────────────────────
    // Round 21 / C -- the language tiles
    // ─────────────────────────────────────────────────────────────────────

    private fun dpOf() = RuntimeEnvironment.getApplication().resources.displayMetrics.density
    private fun scaleOf() = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels.toFloat() / PortraitLayout.KBW

    private fun snapshot(v: View): Bitmap {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun `the language row is nine tiles, Jp Kr Cn labels, a glyph each, 48dp tall and 36dp wide`() {
        val (_, content) = tab(RecordingHost(""))
        val s = scaleOf(); val dp = dpOf()
        val tiles = content.langTilesForTest()
        assertEquals(listOf("En", "De", "Fr", "It", "Es", "Jp", "Kr", "Cn", "Ar"), tiles.map { it.first.label })
        assertEquals(MultiLangDict.LANGS.map { it.code }, tiles.map { it.first.code })
        for ((tile, r) in tiles) {
            assertNotNull("${tile.code} has no glyph", tile.glyph)
            assertTrue("${tile.code} is ${r.height() * s / dp}dp tall", r.height() * s >= 48f * dp - 0.5f)
            assertTrue("${tile.code} is ${r.width() * s / dp}dp wide", r.width() * s >= 36f * dp)
        }
        println("Dictionary tile at 405dp: " + tiles.map { "%.1f x %.1f dp".format(it.second.width() * s / dp, it.second.height() * s / dp) }.first())
        val (block, rows) = content.langBlockForTest()
        assertEquals("nine tiles fit one row at 405dp", 1, rows)
        // the row fills the width evenly; round 22: the side padding gives way (down to nothing) so every touch box
        // reaches the 44dp floor, so the tiles start inside the padding the block asks for, never outside it
        assertTrue(tiles.first().second.left <= block.left + 0.5f && tiles.first().second.left >= 0f)
        assertTrue(tiles.last().second.right >= block.right - 0.5f)
        val widths = tiles.map { it.second.width() }
        assertEquals(widths.min(), widths.max(), 0.01f)
        // every language's touch box is at least 44dp x 44dp (the drawn tile is the box less half a gap each side)
        for ((code, _, box) in content.langOptionsForTest()) {
            assertTrue("$code box is ${box.width() * s / dp}dp wide", box.width() * s >= 44f * dp - 0.5f)
            assertTrue("$code box is ${box.height() * s / dp}dp tall", box.height() * s >= 44f * dp - 0.5f)
        }
    }

    @Test
    fun `the selected tile is accent filled, the others dark, and the glyphs are on the canvas`() {
        val (_, content) = tab(RecordingHost("", lang = "ja"))
        frame(content)
        val bmp = snapshot(content)
        val s = scaleOf(); val dp = dpOf()
        val accent = SkinTheme().glowColor or (0xFF shl 24)
        for ((tile, r) in content.langTilesForTest()) {
            val x = (r.left * s + 4 * dp).toInt(); val y = (r.centerY() * s).toInt()
            val want = if (tile.code == "ja") accent else 0xFF1D1E25.toInt()
            assertEquals("${tile.code} tile colour", want, bmp.getPixel(x, y))
            // glyph ink: the lit pixels of the upper half of the tile are not the fill
            var ink = 0
            for (yy in (r.top * s).toInt() until (r.centerY() * s).toInt())
                for (xx in (r.left * s).toInt() until (r.right * s).toInt()) if (bmp.getPixel(xx, yy) != want) ink++
            assertTrue("${tile.code} draws no glyph ($ink)", ink > 300)
        }
    }

    @Test
    fun `tapping a tile sets the dictionary code, never the label, edges and gaps included`() {
        val host = RecordingHost("", lang = "de")
        val (_, content) = tab(host)
        val tiles = content.langTilesForTest()
        val boxes = content.langOptionsForTest().map { it.third }
        fun tapTile(code: String) {
            val i = tiles.indexOfFirst { it.first.code == code }
            content.tapForTest(tiles[i].second.centerX(), tiles[i].second.centerY())
        }
        tapTile("ja"); assertEquals("ja", content.currentLangForTest())
        tapTile("ko"); assertEquals("ko", content.currentLangForTest())
        tapTile("zh"); assertEquals("zh", content.currentLangForTest())
        // the leftmost and rightmost pixels of the board belong to En and Ar
        val y = tiles[0].second.centerY()
        content.tapForTest(0.5f, y); assertEquals("en", content.currentLangForTest())
        content.tapForTest(PortraitLayout.KBW - 0.5f, y); assertEquals("ar", content.currentLangForTest())
        // the seam between two tiles belongs to one of them: just left of the middle of the gap is Es, just right is Jp
        val mid = (tiles[4].second.right + tiles[5].second.left) / 2f
        content.tapForTest(mid - 0.3f, y); assertEquals("es", content.currentLangForTest())
        content.tapForTest(mid + 0.3f, y); assertEquals("ja", content.currentLangForTest())
        // the touch boxes of the row cover it with no dead spot
        var x = 0.5f
        while (x < PortraitLayout.KBW) { assertTrue("dead spot at $x", boxes.any { it.contains(x, y) }); x += 1.7f }
        // what reached the host are dictionary codes only: Jp/Kr/Cn are drawn, never stored
        val codes = MultiLangDict.LANGS.map { it.code }.toSet()
        assertTrue("host saw ${host.langsSet}", host.langsSet.all { it in codes })
        assertTrue(host.langsSet.none { it in listOf("Jp", "Kr", "Cn") })
        assertEquals(listOf("ja", "ko", "zh", "en", "ar", "es", "ja"), host.langsSet)
    }

    @Test
    fun `TalkBack still hears the full language name and the selection on every tile`() {
        val (_, content) = tab(RecordingHost("", lang = "zh"))
        val provider = content.accessibilityNodeProvider
        val names = (1..9).map { provider.createAccessibilityNodeInfo(it)!!.contentDescription.toString() }
        assertEquals(
            listOf("English", "German (Deutsch)", "French (Français)", "Italian (Italiano)", "Spanish (Español)",
                "Japanese (日本語)", "Korean (한국어)", "Chinese (中文)", "Arabic (العربية)"),
            names,
        )
        for (i in 1..9) assertEquals("tile $i selected", i == 8, provider.createAccessibilityNodeInfo(i)!!.isSelected)
        val bounds = android.graphics.Rect()
        provider.createAccessibilityNodeInfo(6)!!.getBoundsInParent(bounds)
        assertTrue("the node covers its tile, ${bounds.height()}px tall", bounds.height() >= (48f * dpOf() - 1f).toInt())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `on a 320dp phone the row stays one row of 44dp tiles (it scrolls), not nine squeezed to 32dp`() {
        val (_, content) = tab(RecordingHost(""))
        val s = scaleOf(); val dp = dpOf()
        val (_, rows) = content.langBlockForTest()
        assertEquals(1, rows)
        for ((tile, r) in content.langTilesForTest()) {
            assertTrue("${tile.code} ${r.width() * s / dp}dp wide", r.width() * s >= 44f * dp - 0.5f)
            // (HEAD's tab-text side had relaxed this to 40: the 44 dp search box takes ~8 dp of a 320 dp board's row. The 44 dp
            // floor wins now while the body keeps TIGHT_OUT_DU under the row.)
            assertTrue("${tile.code} ${r.height() * s / dp}dp tall", r.height() * s >= 44f * dp - 0.5f)
        }
        println("Dictionary tile at 320dp: %.1f dp wide".format(content.langTilesForTest()[0].second.width() * s / dp))
        // and it still draws
        frame(content)
    }

    @Test
    @Config(qualifiers = "w280dp-h560dp-xhdpi")
    fun `on a board too narrow for nine 36dp tiles the row stays ONE row, a second row would eat the entry`() {
        val host = RecordingHost("", lang = "en")
        val (_, content) = tab(host)
        val s = scaleOf(); val dp = dpOf()
        val (block, rows) = content.langBlockForTest()
        assertEquals(1, rows)
        val tiles = content.langTilesForTest()
        assertEquals("one row: every tile at the same height", 1, tiles.map { it.second.top }.toSet().size)
        for ((tile, r) in tiles) {
            assertTrue("${tile.code} ${r.width() * s / dp}dp wide", r.width() * s >= 24f * dp)
            assertTrue("${tile.code} ${r.height() * s / dp}dp tall", r.height() * s >= 28f * dp - 0.5f)
        }
        assertTrue(tiles.all { it.second.bottom <= block.bottom + 0.01f })
        assertTrue(content.langOptionsForTest().all { it.third.bottom <= content.entryTopForTest() })
        // the entry keeps room: the least the row leaves is MIN_OUT_DU
        assertTrue("entry starts at ${content.entryTopForTest()}", 650f - content.entryTopForTest() >= 200f - 16f)
        for (code in listOf("ko", "zh", "ar", "ja")) {
            val i = MultiLangDict.LANGS.indexOfFirst { it.code == code }
            // (round 22: a row that scrolls moves when a cut-off tile is picked, so ask for the tile's place afresh)
            val now = content.langTilesForTest()[i].second
            content.tapForTest(now.centerX(), now.centerY())
            assertEquals(code, content.currentLangForTest())
        }
        frame(content)
    }

    // ── the row fits the tab body: it never takes the room a lookup result needs ──

    /** Portrait Tools Panel at a board [boardDp] wide (xxhdpi: 3px/dp), the 650 design-unit body. */
    private fun portraitTab(host: ToolsHost, boardDp: Float) = tab(host, widthPx = (boardDp * 3f).toInt())
    /** Landscape Tools Panel at a board [boardDp] wide: the tab is 2800 design units across and 455 high
     *  and gets 7/8 of the board's width (the side column has the rest). */
    private fun landscapeTab(host: ToolsHost, boardDp: Float) =
        tab(host, widthPx = (boardDp * 3f * 2800f / 3200f).toInt(), tabWDu = 2800f, bodyDu = 455f)

    private fun writePng(bmp: Bitmap, name: String) {
        if (System.getProperty("skinparity") == null) return
        java.io.File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Draws [tab] over black, as the panel does; returns the frame. */
    private fun drawn(tab: DefineTabView): Bitmap {
        val bmp = Bitmap.createBitmap(tab.width.coerceAtLeast(1), tab.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF000000.toInt()); tab.draw(c)
        return bmp
    }

    /** What a lookup result needs from the out area to be worth reading: a headword and a sense line. */
    private val minOutDu = 200f

    @Test
    fun `a lookup result DRAWS at every portrait board width, Float-small included, with room for the entry`() {
        for (boardDp in listOf(405f, 360f, 320f, 316f, 300f, 281f, 250f)) {
            val (tab, content) = portraitTab(RecordingHost("happy"), boardDp)
            awaitSettled(tab)
            val label = "${boardDp.toInt()}dp portrait"
            // folded (the entry's state): no row at all, the whole body under the search box is the entry's
            assertEquals("$label: the row is folded into the chip", 0, content.langBlockForTest().second)
            assertTrue("$label leaves only ${650f - content.entryTopForTest()} du for the entry while folded", 650f - content.entryTopForTest() >= 420f)
            content.toggleLangRowForTest()
            val (block, rows) = content.langBlockForTest()
            assertEquals("$label wraps to $rows rows", 1, rows)
            val outRoom = 650f - content.entryTopForTest()
            // unfolded, the row is a transient picker (choosing a tile folds it again): the entry keeps a headword and a line
            assertTrue("$label leaves only $outRoom du under the tile row", outRoom >= 140f)
            assertTrue("$label: the row runs off the tab (${block.bottom} du of 650)", block.bottom < 650f - 140f + 1f)
            val bmp = drawn(tab) // threw IllegalArgumentException (ScrollHint coerceIn) at 316dp before the fix
            writePng(bmp, "langtiles_fit_p${boardDp.toInt()}_happy.png")
            assertEquals("the headword is on screen", "happy", content.entryWordForTest())
        }
    }

    @Test
    fun `the landing hint and the ghost field stay on the panel at every portrait board width`() {
        for (boardDp in listOf(405f, 316f, 281f)) {
            val (tab, content) = portraitTab(RecordingHost("", privateMode = false), boardDp)
            val copy = requireNotNull(content.landingCopyRectPx())
            assertTrue("${boardDp}dp: the hint (${copy.top}..${copy.bottom}px) is off the ${tab.height}px panel", copy.top >= 0f && copy.bottom <= tab.height)
            assertTrue("the hint is below the tile row", copy.top >= content.langBlockForTest().first.bottom * (tab.width / PortraitLayout.KBW.toFloat()))
            writePng(drawn(tab), "langtiles_fit_p${boardDp.toInt()}_landing.png")
        }
    }

    @Test
    fun `a lookup result DRAWS on the landscape board at every width, the tiles shrink to leave the entry its room`() {
        val dp = dpOf()
        for (boardDp in listOf(896f, 840f, 800f, 740f, 640f)) {
            val (tab, content) = landscapeTab(RecordingHost("happy"), boardDp)
            awaitSettled(tab)
            val label = "${boardDp.toInt()}dp landscape"
            val s = tab.width / 2800f
            assertEquals("$label: the row is folded into the chip", 0, content.langBlockForTest().second)
            content.toggleLangRowForTest() // unfolded, the entry gives way to the choice (it keeps one line)
            val (_, rows) = content.langBlockForTest()
            assertEquals("$label wraps to $rows rows", 1, rows)
            val outRoom = 455f - content.entryTopForTest()
            // Unfolded the row is a transient picker and the entry gives way to the choice: it keeps a headword and a line
            // (SHORT_OUT_DU). The room an open lookup "always had" (205 du, the grid side's rule) is the folded state's now:
            // see `a lookup open on the landscape tab folds the row away`.
            assertTrue("$label leaves only $outRoom du under the tile row", outRoom >= 64f)
            val bmp = drawn(tab) // threw at 800/740/640dp before the fix
            writePng(bmp, "langtiles_fit_l${boardDp.toInt()}_happy.png")
            for ((tile, r) in content.langTilesForTest()) {
                assertTrue("$label ${tile.code} is ${r.height() * s / dp}dp tall", r.height() * s >= 27.5f * dp)
            }
            // every tile still has a thumb-sized touch box: the boxes tile the row, so a short tile does not shrink its target
            val boxes = content.langOptionsForTest().map { it.third }
            val y = content.langTilesForTest()[0].second.centerY()
            var x = 0.5f
            while (x < 2800f) { assertTrue("$label dead spot at $x", boxes.any { it.contains(x, y) }); x += 3.3f }
            assertEquals("happy", content.entryWordForTest())
        }
    }

    @Test
    fun `the landscape landing keeps a line of invitation under the tiles, whatever the board width`() {
        // the landing's out area holds the invitation (one line on this short body); an entry has the chip instead
        for (boardDp in listOf(896f, 800f, 740f)) {
            val (_, content) = landscapeTab(RecordingHost(""), boardDp)
            val out = 455f - content.langBlockForTest().first.bottom - 8f
            // (90 du on the tab-text side, which kept 96 du for a line; the invitation's first line is 78 du and needs no more)
            assertTrue("${boardDp}dp landscape landing out area is $out du", out >= 78f)
            val copy = requireNotNull(content.landingCopyRectPx())
            assertTrue("the invitation fits under the tiles: ${copy.top}..${copy.bottom}", copy.top >= content.langBlockForTest().first.bottom * 0.7f)
        }
    }

    @Test
    fun `a lookup open on the landscape tab folds the row away, so the entry has more than the old 205 du`() {
        // Round 22 (grid side): "the landscape tab keeps the old entry room with a lookup open" -- 205 du under a SHORTENED tile row.
        // The row now folds over an entry (tab-text side), which supersedes that rule: no row at all, the entry starts right
        // under the 140 du search box, and the tiles never have to give up their 44dp for it.
        for (boardDp in listOf(896f, 800f, 740f, 640f)) {
            val (tab, content) = landscapeTab(RecordingHost("happy"), boardDp)
            awaitSettled(tab)
            assertEquals("${boardDp}dp: no tile row over an entry", 0, content.langBlockForTest().second)
            assertTrue(content.langTilesForTest().isEmpty())
            val out = 455f - content.entryTopForTest()
            assertTrue("${boardDp}dp landscape: the entry has $out du, over the old 205", out >= 280f)
            assertNotNull("the chip carries the language", content.chipHitForTest())
        }
    }

    @Test
    fun `landscape with nothing to look up - 44dp tiles from 800dp up, and the hint always whole on the panel`() {
        // (Was "from 760dp up" on the grid side, whose search box was 108 du tall. The search box is a 44 dp touch box now, which takes
        // 7 dp more of a 127 dp body: a 44 dp row plus the invitation's one line fits an 800 dp board by a hair and a 760 dp one not.)
        val dp = dpOf()
        for (boardDp in listOf(960f, 896f, 840f, 800f)) {
            val (tab, content) = landscapeTab(RecordingHost(""), boardDp)
            val s = tab.width / 2800f
            for ((tile, r) in content.langTilesForTest()) {
                assertTrue("${boardDp}dp ${tile.code} is ${r.height() * s / dp}dp tall", r.height() * s >= 44f * dp - 0.5f)
            }
            for ((code, _, box) in content.langOptionsForTest()) {
                assertTrue("${boardDp}dp $code box ${box.height() * s / dp}dp tall", box.height() * s >= 44f * dp - 0.5f)
            }
        }
        // at every landscape width the hint (its first line, descenders and all) is inside the panel, with the tiles above it
        // (600dp, a 270 dp tall board no phone has, left out: its search box and a 28 dp row take all but 57 du of the body)
        for (boardDp in listOf(960f, 896f, 800f, 760f, 740f, 700f, 640f)) {
            val (tab, content) = landscapeTab(RecordingHost(""), boardDp)
            val copy = requireNotNull(content.landingCopyRectPx())
            val tileBottom = content.langBlockForTest().first.bottom * (tab.width / 2800f)
            assertTrue("${boardDp}dp: the hint (${copy.top}..${copy.bottom}px) is cut by the ${tab.height}px panel", copy.top >= tileBottom - 1f && copy.bottom <= tab.height + 0.5f)
            writePng(drawn(tab), "langtiles_fit_l${boardDp.toInt()}_landing.png")
        }
    }

    /** Review renders (gated by -Dskinparity): the landscape Dictionary tab with the landing hint and with "key" looked up. */
    @Test
    fun `render the landscape tab - the landing hint and a lookup open - at 896dp and 640dp`() {
        if (System.getProperty("skinparity") == null) return
        for (boardDp in listOf(896f, 640f)) {
            val (landTab, _) = landscapeTab(RecordingHost(""), boardDp)
            writePng(drawn(landTab), "gl_land${boardDp.toInt()}_dict_landing.png")
            val (entryTab, _) = landscapeTab(RecordingHost("I am key"), boardDp)
            awaitSettled(entryTab)
            writePng(drawn(entryTab), "gl_land${boardDp.toInt()}_dict_entry_key.png")
            val (happyTab, _) = landscapeTab(RecordingHost("so happy"), boardDp)
            awaitSettled(happyTab)
            writePng(drawn(happyTab), "gl_land${boardDp.toInt()}_dict_entry_happy.png")
        }
    }

    @Test
    fun `at the user's own phones the row keeps 48dp tiles in portrait, 44dp or more in landscape, and folds away over a lookup`() {
        val dp = dpOf()
        val (_, p) = portraitTab(RecordingHost(""), 405f)
        val sp = 3f * 405f / PortraitLayout.KBW
        assertEquals(48f, p.langTilesForTest()[0].second.height() * sp / dp, 0.1f)
        val sl = 3f * 896f * 2800f / 3200f / 2800f
        val (_, landing) = landscapeTab(RecordingHost(""), 896f)
        val landingDp = landing.langTilesForTest()[0].second.height() * sl / dp
        println("landscape 896dp tile on the landing: %.1f dp tall".format(landingDp))
        assertTrue("landscape landing tile is ${landingDp}dp (44 dp where the body has room: the 896 dp board does)", landingDp in 43.9f..48.5f)
        // with a lookup open the row is folded into the chip: no tiles at all, and unfolded (a tap on the chip) they are the same
        // 44dp-plus tiles, no longer the ~35dp the grid side's stop-gap drew under an open entry
        val (entryTab, entry) = landscapeTab(RecordingHost("happy"), 896f)
        awaitSettled(entryTab)
        assertTrue("folded over an entry", entry.langTilesForTest().isEmpty())
        entry.toggleLangRowForTest()
        val unfoldedDp = entry.langTilesForTest()[0].second.height() * sl / dp
        println("landscape 896dp tile unfolded over a lookup: %.1f dp tall".format(unfoldedDp))
        assertTrue("landscape unfolded tile is ${unfoldedDp}dp", unfoldedDp in 43.9f..48.5f)
    }

    // ── the ghost words behind the content ───────────────────────────────

    private fun driftOf(tab: DefineTabView): WordDriftView =
        (0 until tab.childCount).map { tab.getChildAt(it) }.filterIsInstance<WordDriftView>().single()

    @Test
    fun `the ghost field is behind the content, starts under the tile row, and is dim`() {
        val (tab, content) = tab(RecordingHost("", privateMode = false))
        val drift = driftOf(tab)
        assertEquals("drawn before the content", 0, tab.indexOfChild(drift))
        assertTrue(tab.indexOfChild(drift) < tab.indexOfChild(content))
        assertEquals(View.VISIBLE, drift.visibility)
        val s = scaleOf()
        val (block, _) = content.langBlockForTest()
        assertTrue("the field starts at ${drift.top}px, the tiles end at ${block.bottom * s}px", drift.top >= block.bottom * s - 0.5f)
        assertTrue("the field is not dim enough: ${drift.matrixAlphaScale}", drift.matrixAlphaScale <= 0.5f)
        assertTrue("the head must not be white", drift.matrixHeadColor != android.graphics.Color.WHITE)
        val head = drift.matrixHeadColor
        val peak = maxOf(android.graphics.Color.red(head), android.graphics.Color.green(head), android.graphics.Color.blue(head)) * drift.matrixAlphaScale
        assertTrue("the brightest ghost ink is $peak/255", peak <= 110f)
    }

    @Test
    fun `on the composited tab the hint is the brightest thing in the body, every ghost pixel is dimmer`() {
        val (tab, content) = tab(RecordingHost("", privateMode = false))
        val drift = driftOf(tab)
        val copy = requireNotNull(content.landingCopyRectPx())
        var ghostPeak = 0
        var hintPeak = 0
        repeat(40) {
            drift.stepForTest(0.7f)
            val bmp = snapshot(tab)
            for (y in drift.top until tab.height) for (x in 0 until tab.width) {
                val p = bmp.getPixel(x, y)
                // over black, as on the panel: premultiply the alpha in
                val v = maxOf(android.graphics.Color.red(p), android.graphics.Color.green(p), android.graphics.Color.blue(p)) * android.graphics.Color.alpha(p) / 255
                if (copy.contains(x.toFloat(), y.toFloat())) hintPeak = maxOf(hintPeak, v) else ghostPeak = maxOf(ghostPeak, v)
            }
        }
        assertTrue("the hint peaks at only $hintPeak/255", hintPeak >= 200)
        assertTrue("a ghost word reaches $ghostPeak/255 against the hint's $hintPeak", ghostPeak <= 130 && ghostPeak < hintPeak - 70)
    }

    /** Draws [drift] alone (transparent behind) and returns the frame. */
    private fun driftFrame(drift: WordDriftView): Bitmap = snapshot(drift)

    @Test
    fun `no ghost word ever draws over the invitation copy, and the ghost ink stays dim`() {
        val (tab, content) = tab(RecordingHost("", privateMode = false))
        val drift = driftOf(tab)
        val avoid = requireNotNull(drift.avoidRect) { "the landing must reserve the copy's band" }
        val band = android.graphics.Rect(
            avoid.left.toInt().coerceAtLeast(0), avoid.top.toInt().coerceAtLeast(0),
            avoid.right.toInt().coerceAtMost(drift.width), avoid.bottom.toInt().coerceAtMost(drift.height),
        )
        assertTrue("the copy band is on the field", band.width() > 100 && band.height() > 20)
        var inkInBand = 0
        var inkWithoutAvoid = 0
        var peak = 0
        repeat(260) { step ->
            drift.stepForTest(0.25f)
            val bmp = driftFrame(drift)
            for (y in 0 until bmp.height) for (x in 0 until bmp.width step 2) {
                val p = bmp.getPixel(x, y)
                val a = android.graphics.Color.alpha(p)
                if (a == 0) continue
                peak = maxOf(peak, maxOf(android.graphics.Color.red(p), android.graphics.Color.green(p), android.graphics.Color.blue(p)) * a / 255)
                if (band.contains(x, y)) inkInBand++
            }
            // negative control: with no band reserved the very same field does paint over that area
            if (step % 4 == 0) {
                val keep = drift.avoidRect
                drift.avoidRect = null
                val free = driftFrame(drift)
                drift.avoidRect = keep
                for (y in band.top until band.bottom) for (x in band.left until band.right step 2) if (android.graphics.Color.alpha(free.getPixel(x, y)) > 0) inkWithoutAvoid++
            }
        }
        assertEquals("ghost ink inside the invitation copy's band", 0, inkInBand)
        assertTrue("the control never saw a word cross the band, so this proves nothing ($inkWithoutAvoid)", inkWithoutAvoid > 0)
        // and against the copy's REAL box (what the user reads), not only the padded band the field reserves
        val copy = requireNotNull(content.landingCopyRectPx())
        val real = android.graphics.Rect(
            copy.left.toInt().coerceAtLeast(0), (copy.top - drift.top).toInt().coerceAtLeast(0),
            copy.right.toInt().coerceAtMost(drift.width), (copy.bottom - drift.top).toInt().coerceAtMost(drift.height),
        )
        assertTrue("the copy's real box is on the field", real.width() > 100 && real.height() > 20)
        var inkInReal = 0
        var realWithoutAvoid = 0
        repeat(120) { step ->
            drift.stepForTest(0.3f)
            val bmp = driftFrame(drift)
            for (y in real.top until real.bottom) for (x in real.left until real.right) if (android.graphics.Color.alpha(bmp.getPixel(x, y)) > 0) inkInReal++
            if (step % 3 == 0) {
                val keep = drift.avoidRect
                drift.avoidRect = null
                val free = driftFrame(drift)
                drift.avoidRect = keep
                for (y in real.top until real.bottom) for (x in real.left until real.right) if (android.graphics.Color.alpha(free.getPixel(x, y)) > 0) realWithoutAvoid++
            }
        }
        assertEquals("ghost ink inside the copy's real box", 0, inkInReal)
        assertTrue("with no band reserved a word does cross the real box ($realWithoutAvoid)", realWithoutAvoid > 0)
        assertTrue("the ghost ink peaks at $peak/255: it is not dim (half-bright at most, even where two head words overlap)", peak <= 128)
    }

    /** Pixels both frames paint (alpha at least 48 in each: the crisp body of a glyph, not its anti-aliased fringe). */
    private fun sharedInk(a: Bitmap, b: Bitmap): Int {
        var n = 0
        for (y in 0 until a.height) for (x in 0 until a.width)
            if (android.graphics.Color.alpha(a.getPixel(x, y)) >= 48 && android.graphics.Color.alpha(b.getPixel(x, y)) >= 48) n++
        return n
    }

    @Test
    fun `a head word and the trail behind it never print through each other`() {
        val (tab, _) = tab(RecordingHost("", privateMode = false))
        val drift = driftOf(tab)
        assertTrue("the Dictionary landing keeps its trail clear of the head", drift.matrixClearHead)
        drift.avoidRect = null                                   // nothing skipped: the raw geometry of every column
        drift.matrixAlphaScale = 1f                              // full strength, so a shared pixel is plain to see
        fun overlapNow(): Int {
            drift.onlyGlyphForTest = WordDriftView.HEAD_ONLY
            val heads = driftFrame(drift)
            drift.onlyGlyphForTest = WordDriftView.TRAIL_ONLY
            val trail = driftFrame(drift)
            drift.onlyGlyphForTest = WordDriftView.ALL
            return sharedInk(heads, trail)
        }
        var shared = 0
        var frames = 0
        repeat(70) { drift.stepForTest(0.8f); shared += overlapNow(); frames++ }
        assertEquals("a trail word shares $shared pixels with the head word it falls behind ($frames frames)", 0, shared)
        // negative control: the old, evenly spaced column overprints
        drift.matrixClearHead = false
        var control = 0
        repeat(70) { drift.stepForTest(0.8f); control += overlapNow() }
        assertTrue("the control never saw a head overprinted ($control): the test proves nothing", control > 300)
    }

    @Test
    fun `ghost words fade out above the nav bar instead of being cut in half`() {
        val (tab, _) = tab(RecordingHost("", privateMode = false))
        val drift = driftOf(tab)
        // this test is about the FADE, not the invitation copy's reserved band (round 22's BODY-size copy takes most of
        // this short field, which would hide every head word that low): take the band away
        drift.avoidRect = null
        drift.setHeadYForTest(drift.height - 1f) // every head word's baseline one pixel above the bottom edge
        val raw = driftFrame(drift)
        val full = snapshot(tab)
        fun peakInk(b: Bitmap, rows: IntRange, offsetY: Int): Int {
            var m = 0
            for (y in rows) for (x in 0 until b.width) {
                val p = b.getPixel(x, y + offsetY)
                m = maxOf(m, maxOf(android.graphics.Color.red(p), android.graphics.Color.green(p), android.graphics.Color.blue(p)) * android.graphics.Color.alpha(p) / 255)
            }
            return m
        }
        val bottomRows = (drift.height - 4) until drift.height
        val rawPeak = peakInk(raw, bottomRows, 0)
        val shownPeak = peakInk(full, bottomRows, drift.top)
        assertTrue("the control field has no ink at its bottom edge ($rawPeak): the test proves nothing", rawPeak > 40)
        assertTrue("ghost ink at the bottom edge is $shownPeak/255 -- it is cut off, not faded (raw $rawPeak)", shownPeak < rawPeak / 4)
    }
}
