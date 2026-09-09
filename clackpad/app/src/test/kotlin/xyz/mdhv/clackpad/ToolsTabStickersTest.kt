package xyz.mdhv.clackpad

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Interaction coverage for [StickerTabView]'s search — round-7/item4 moved
 * it off this panel entirely: the search box used to be a real `EditText`
 * inside the IME's own non-focusable input-view window (unreachable on a
 * real device, the same defect [ToolsTabEmojiTest] already pinned for
 * [EmojiTabView]), fixed first with an in-panel mini keyboard and now, like
 * EMOJI/DICT before it, by handing the query to the REAL keyboard via
 * [ToolsHost.openKeyboardSearch] — see [StickerTabView]'s own class doc.
 * This drives the REAL toggle-click and the [ToolsHost.KeyboardSearchCallback]
 * methods the board would call back with, through the `internal` seams
 * [StickerTabView] exposes for exactly this purpose (same convention as
 * [ToolsTabEmojiTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabStickersTest {

    /** One name per [StickerCatalog] bucket, so a chip/category-scoped
     *  search has more than one candidate to narrow from. */
    private val sampleNames = listOf(
        "my_cat_meme.png", // Mine
        "default_bao_00-originals_01-wave-hello.png",
        "default_bao_01-core-emotions_01-happy.png",
        "default_fauna_01-owl.png",
        "default_flora_01-fern.png",
    )

    private class FakeHost(private val names: List<String>, private val acceptSearch: Boolean = true) : ToolsHost {
        val calls = mutableListOf<String>()
        /** Every label list [StickerTabView] has pushed via
         *  [setKeyboardSearchResults], flattened — enough to assert a name
         *  reached the board without depending on thumbnail-loading timing. */
        val pushedLabels = mutableListOf<String>()
        var searchCallback: ToolsHost.KeyboardSearchCallback? = null
        var lastOpenKeyboardSearch: List<Any?>? = null
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind,
            tabId: String,
            placeholder: String,
            initialQuery: String,
            callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean {
            lastOpenKeyboardSearch = listOf(kind, tabId, placeholder, initialQuery)
            searchCallback = callback
            return acceptSearch
        }
        override fun setKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?>) {
            pushedLabels += labels
        }
        override fun commitText(text: String) { calls += "commitText($text)" }
        override fun insertSticker(name: String) { calls += "insertSticker($name)" }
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
        override fun stickerList(): String = org.json.JSONArray(names).toString()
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

    private lateinit var host: FakeHost
    private lateinit var view: StickerTabView

    @Before
    fun setUp() {
        // StickerTabState is a module-level object (mirrors keyboard.html's
        // own stkSearchQ/stkFavOnly/stkCat globals — see its class doc) so a
        // fresh StickerTabView otherwise inherits whatever a PRIOR test (or
        // real tab visit) last left it at.
        resetStickerTabStateForTest()
        host = FakeHost(sampleNames)
        val context = RuntimeEnvironment.getApplication()
        view = StickerTabView(context, host, FakeEnv(host))
    }

    @After
    fun tearDown() {
        resetStickerTabStateForTest()
    }

    @Test
    fun `tapping the search toggle hands the query to the real keyboard, seeded with the current query`() {
        view.tapSearchToggleForTest()

        val opened = requireNotNull(host.lastOpenKeyboardSearch) { "expected a call to openKeyboardSearch" }
        assertEquals(KeyboardSearchKind.STICKERS, opened[0])
        assertEquals(ToolsTabStickers.ID, opened[1])
        assertEquals("", opened[3]) // initialQuery — empty the first time
        assertTrue("StickerTabView itself is the callback", host.searchCallback === view)
    }

    @Test
    fun `a refused handoff shows the note`() {
        host = FakeHost(sampleNames, acceptSearch = false)
        view = StickerTabView(RuntimeEnvironment.getApplication(), host, FakeEnv(host))

        view.tapSearchToggleForTest()

        assertTrue("a refused handoff must say so, not silently no-op", view.searchNoteVisibleForTest())
    }

    /** round-7/item4 — the whole point of the fix: a keystroke arrives
     *  through [ToolsHost.KeyboardSearchCallback.onQueryChanged], exactly as
     *  the REAL keyboard would call it, not through any in-panel control. */
    @Test
    fun `onQueryChanged narrows the visible grid`() {
        val beforeCount = view.visibleStickerCountForTest()
        view.onQueryChanged("cat")
        val afterCount = view.visibleStickerCountForTest()
        // The regression this pins is "nothing ever reaches the query at
        // all" (an unreachable EditText), which would leave the grid
        // unchanged (still every sticker, or whatever chip was showing) no
        // matter what's typed — so the grid MUST actually shrink to the one
        // name containing "cat".
        assertTrue(
            "expected the grid to narrow once a query actually reaches it",
            afterCount < beforeCount,
        )
        assertEquals(1, afterCount)
        assertEquals("cat", view.queryForTest())
    }

    @Test
    fun `onQueryChanged pushes matching sticker names to the keyboard's results row`() {
        view.tapSearchToggleForTest() // registers the callback and, incidentally, this view as it
        view.onQueryChanged("cat")

        // The exact thumbnail-loading contract (async, via StickerThumbnailLoader)
        // isn't observable without a real decode; what's pinned here is that
        // matching names DO reach setKeyboardSearchResults — the regression
        // this whole item guards against is "nothing reaches the board".
        assertTrue(host.pushedLabels.any { it.contains("my_cat_meme.png") })
    }

    @Test
    fun `onResultTap sends the sticker through the normal insertSticker path`() {
        view.onQueryChanged("cat") // narrows to exactly one match: my_cat_meme.png

        view.onResultTap(0)

        assertEquals(listOf("insertSticker(my_cat_meme.png)"), host.calls)
    }

    @Test
    fun `an empty query is a real query too — it re-narrows back to everything`() {
        view.onQueryChanged("cat")
        val narrowed = view.visibleStickerCountForTest()
        view.onQueryChanged("")
        val cleared = view.visibleStickerCountForTest()

        assertTrue("clearing the query must restore the wider grid", cleared > narrowed)
    }

    /** R5-9/10 ("Stickers section tabs too tiny") — at a `scale` small enough
     *  that a literal `.cpstk-chip` port (26px*scale) would be illegibly
     *  small on a real device, the chip's actual rendered text must be
     *  floored above that literal size — see [StickerTabView]'s own
     *  `MIN_CHIP_FONT_DP` doc for the measured evidence this floor exists
     *  to fix. */
    @Test
    fun `chip text floors above a legibility threshold when the design-unit scale is tiny`() {
        val host = FakeHost(sampleNames)
        val context = RuntimeEnvironment.getApplication()
        context.resources.displayMetrics.density = 3f // e.g. a real ~480dpi phone
        val tinyScaleEnv = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = 0.25f
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        val tinyView = StickerTabView(context, host, tinyScaleEnv)

        val literalPx = 26f * 0.25f // a bit-for-bit .cpstk-chip port at this scale
        val flooredPx = tinyView.chipTextSizePxForTest()

        assertTrue(
            "expected the chip font ($flooredPx px) to be floored above the literal " +
                "$literalPx px port",
            flooredPx > literalPx,
        )
        // MIN_CHIP_FONT_DP(14) * density(3) == 42 raw px.
        assertEquals(42f, flooredPx, 0.01f)
    }

    /** The floor in [StickerTabView.chipTextSizePxForTest] is a MINIMUM, not
     *  an unconditional bump: once `26px*scale` is already at or above it,
     *  the chip must render at EXACTLY keyboard.html's own `.cpstk-chip`
     *  size — no departure from parity where none is needed. */
    @Test
    fun `chip text stays at literal keyboard-html parity once the design-unit scale is already legible`() {
        val host = FakeHost(sampleNames)
        val context = RuntimeEnvironment.getApplication()
        context.resources.displayMetrics.density = 1f
        val roomyEnv = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = 1f
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        val roomyView = StickerTabView(context, host, roomyEnv)

        assertEquals(26f, roomyView.chipTextSizePxForTest(), 0.01f)
    }
}
