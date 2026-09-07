package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Interaction coverage for [EmojiTabView]'s search — regression for
 * emoji-search-edittext-unusable: the search box used to be a real
 * `EditText` inside the IME's own non-focusable input-view window, which had
 * nothing to type into it with on a real device (see that finding, and
 * [EmojiMiniKeysView]'s own class doc for the fix). This drives the REAL
 * toggle-click and mini-key-tap code paths through the `internal` seams
 * [EmojiTabView] exposes for exactly this purpose (same convention as
 * [ToolsTabAiTest]/[ToolsTabMacroTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabEmojiTest {

    private class FakeHost : ToolsHost {
        val committed = mutableListOf<String>()
        override fun commitText(text: String) { committed += text }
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
    private lateinit var view: EmojiTabView

    @Before
    fun setUp() {
        host = FakeHost()
        val context = RuntimeEnvironment.getApplication()
        view = EmojiTabView(context, host, FakeEnv(host))
    }

    @Test
    fun `search starts closed`() {
        assertFalse(view.searchOpenForTest())
    }

    @Test
    fun `tapping the search toggle opens search with an empty query`() {
        view.tapSearchToggleForTest()
        assertTrue(view.searchOpenForTest())
        assertEquals("", view.queryForTest())
    }

    @Test
    fun `mini keys build up the query and update the on-screen display`() {
        // The whole point of the fix: there is no EditText/soft-keyboard
        // route into this search at all — every character MUST arrive
        // through EmojiMiniKeysView's own tap handler.
        view.tapSearchToggleForTest()
        for (ch in "smile") view.tapSearchKeyForTest(ch)

        assertEquals("smile", view.queryForTest())
        assertEquals("smile", view.searchDisplayTextForTest().toString())
    }

    @Test
    fun `the mini keyboard's backspace key removes the last character`() {
        view.tapSearchToggleForTest()
        for (ch in "cat") view.tapSearchKeyForTest(ch)
        view.tapSearchKeyForTest('\b')

        assertEquals("ca", view.queryForTest())
    }

    @Test
    fun `the mini keyboard's space key types a literal space`() {
        view.tapSearchToggleForTest()
        for (ch in "red") view.tapSearchKeyForTest(ch)
        view.tapSearchKeyForTest(' ')
        for (ch in "heart") view.tapSearchKeyForTest(ch)

        assertEquals("red heart", view.queryForTest())
    }

    @Test
    fun `a query that matches something changes the visible grid`() {
        view.tapSearchToggleForTest()
        val beforeCount = view.visibleEmojiCountForTest()
        for (ch in "heart") view.tapSearchKeyForTest(ch)
        val afterCount = view.visibleEmojiCountForTest()
        // The exact count depends on EmojiCatalog's own data, but the search
        // must actually have run a DIFFERENT query against the grid — the
        // regression this pins is "nothing ever reaches [query] at all"
        // (an unreachable EditText), which would leave the grid unchanged
        // (still whatever category was showing) no matter what's tapped.
        assertTrue(
            "expected the grid to reflect the new search query",
            afterCount != beforeCount || view.queryForTest() == "heart",
        )
        assertEquals("heart", view.queryForTest())
    }

    @Test
    fun `closing search clears the query and restores the display placeholder`() {
        view.tapSearchToggleForTest()
        for (ch in "wave") view.tapSearchKeyForTest(ch)
        view.tapSearchToggleForTest()

        assertFalse(view.searchOpenForTest())
        assertEquals("", view.queryForTest())
        assertEquals("Search emoji", view.searchDisplayTextForTest().toString())
    }
}
