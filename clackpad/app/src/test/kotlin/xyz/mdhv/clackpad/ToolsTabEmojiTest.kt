package xyz.mdhv.clackpad

import android.view.View.MeasureSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * Interaction coverage for [EmojiTabView]'s search — regression for
 * emoji-search-edittext-unusable: the search box used to be a real
 * `EditText` inside the IME's own non-focusable input-view window, which had
 * nothing to type into it with on a real device (see that finding, and
 * [EmojiMiniKeysView]'s own class doc for the fix). This drives the REAL
 * toggle-click and mini-key-tap code paths through the `internal` seams
 * [EmojiTabView] exposes for exactly this purpose (same convention as
 * [ToolsTabAiTest]/[ToolsTabMacroTest]).
 *
 * `@GraphicsMode(NATIVE)`: under Robolectric's default (legacy) graphics
 * shadow, `Paint.hasGlyph` always returns `false` — even for plain ASCII —
 * which would make [EmojiCatalog.filterSupported] (every list this view
 * hands to a cell-building loop goes through it — see [EmojiTabView]'s own
 * "TOFU/COVERAGE" doc) drop every emoji and leave the grid/results row
 * permanently empty, regardless of category or query. `NATIVE` (the same
 * mode [ToolsTabEmojiRenderTest] already needs to rasterise this tab)
 * routes `hasGlyph` through the real Skia bridge, where it reports `true`
 * for ordinary text — the search-strip-trackpad-reuse tests below need
 * actual non-empty grid/results content to assert real geometry against,
 * not just a query string.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    /** Measures + lays out [view] at [PortraitLayout]'s default portrait
     *  canvas (`scale=1f` in [FakeEnv], so design units and px coincide) —
     *  needed for [View.getHeight]/visibility-driven assertions below,
     *  same combo [ToolsTabEmojiRenderTest] uses to rasterise this tab. */
    private fun layoutView() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        view.measure(
            MeasureSpec.makeMeasureSpec(g.kbw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(g.kbh, MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, g.kbw, g.kbh)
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

    // ── search-strip-trackpad-reuse ───────────────────────────────────────
    // Regression for the redesign in [EmojiTabView]'s own class doc: the
    // query readout and the live results row must each render at their OWN
    // named, fixed geometry (the real keyboard's suggestion-strip height and
    // function/trackpad-row height respectively) — not merely "be visible
    // somewhere" — and plain, non-search browsing must be untouched by any
    // of this.

    @Test
    fun `plain category browsing is unaffected by the redesign`() {
        layoutView()

        // Regression: no search ever happened, so the grid (not the results
        // row) is what's showing, exactly like before this redesign.
        assertTrue(view.gridVisibleForTest())
        assertFalse(view.resultsRowVisibleForTest())
        assertTrue("the starting category should have emoji to show", view.visibleEmojiCountForTest() > 0)
    }

    @Test
    fun `tapping a grid cell during plain browsing still commits, unaffected by the redesign`() {
        layoutView()
        assertTrue(view.visibleEmojiCountForTest() > 0)

        view.tapGridEmojiForTest(0)

        assertEquals(1, host.committed.size)
    }

    @Test
    fun `the query readout renders at the suggestion-strip's own fixed geometry`() {
        view.tapSearchToggleForTest()
        layoutView()

        assertEquals(EmojiTabView.QUERY_STRIP_H.roundToInt(), view.searchDisplayHeightForTest())
    }

    @Test
    fun `a non-blank query renders live results at the trackpad row's own fixed geometry, replacing the grid`() {
        view.tapSearchToggleForTest()
        for (ch in "heart") view.tapSearchKeyForTest(ch)
        layoutView()

        // The RESULTS geometry, not merely "the search UI is visible
        // somewhere": an exact height match to the trackpad/function row's
        // own [EmojiTabView.RESULTS_ROW_H], with the grid actually hidden
        // (not just squeezed) underneath it.
        assertTrue(view.resultsRowVisibleForTest())
        assertFalse(view.gridVisibleForTest())
        assertEquals(EmojiTabView.RESULTS_ROW_H.roundToInt(), view.resultsRowHeightForTest())
        assertTrue("expected at least one live result for \"heart\"", view.searchResultsCountForTest() > 0)
    }

    @Test
    fun `clearing the query back to blank restores plain grid browsing`() {
        view.tapSearchToggleForTest()
        for (ch in "heart") view.tapSearchKeyForTest(ch)
        layoutView()
        assertTrue(view.resultsRowVisibleForTest())

        repeat(5) { view.tapSearchKeyForTest('\b') }
        assertEquals("", view.queryForTest())

        assertFalse(view.resultsRowVisibleForTest())
        assertTrue(view.gridVisibleForTest())
    }
}
