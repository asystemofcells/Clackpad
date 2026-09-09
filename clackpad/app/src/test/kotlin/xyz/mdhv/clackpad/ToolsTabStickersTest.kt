package xyz.mdhv.clackpad

import org.junit.After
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
 * Interaction coverage for [StickerTabView]'s search — regression for
 * sticker-search-edittext-unusable: the search box used to be a real
 * `EditText` inside the IME's own non-focusable input-view window, which had
 * nothing to type into it with on a real device (the exact same defect
 * [ToolsTabEmojiTest] already pins for [EmojiTabView] — see that class's own
 * doc, and [StickerMiniKeysView]'s class doc for this tab's fix). This drives
 * the REAL toggle-click and mini-key-tap code paths through the `internal`
 * seams [StickerTabView] exposes for exactly this purpose (same convention
 * as [ToolsTabEmojiTest]).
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

    private class FakeHost(private val names: List<String>) : ToolsHost {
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
        override fun stickerList(): String = org.json.JSONArray(names).toString()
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

    private lateinit var view: StickerTabView

    @Before
    fun setUp() {
        // StickerTabState is a module-level object (mirrors keyboard.html's
        // own stkSearchQ/stkFavOnly/stkCat globals — see its class doc) so a
        // fresh StickerTabView otherwise inherits whatever a PRIOR test (or
        // real tab visit) last left it at.
        resetStickerTabStateForTest()
        val host = FakeHost(sampleNames)
        val context = RuntimeEnvironment.getApplication()
        view = StickerTabView(context, host, FakeEnv(host))
    }

    @After
    fun tearDown() {
        resetStickerTabStateForTest()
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
        // through StickerMiniKeysView's own tap handler.
        view.tapSearchToggleForTest()
        for (ch in "cat") view.tapSearchKeyForTest(ch)

        assertEquals("cat", view.queryForTest())
        assertEquals("cat", view.searchDisplayTextForTest().toString())
    }

    @Test
    fun `the mini keyboard's backspace key removes the last character`() {
        view.tapSearchToggleForTest()
        for (ch in "owl") view.tapSearchKeyForTest(ch)
        view.tapSearchKeyForTest('\b')

        assertEquals("ow", view.queryForTest())
    }

    @Test
    fun `the space and backspace pills are fully inside the mini keyboard's own measured bounds`() {
        // sticker-mini-key-test-seams-bypass-hit-testing — [tapSearchKeyForTest]
        // used to invoke the onKey callback directly, so no test here ever
        // exercised StickerMiniKeysView's real onMeasure/layoutKeysDu/
        // onTouchEvent hit-testing at all; a broken layout (a mispositioned
        // wide pill, a zero-sized rect) would have shipped with every test
        // in this file still green. Now that the seam drives a real
        // measure/layout + a real MotionEvent, this checks the layout math
        // itself: the wide space/backspace pills must land INSIDE the
        // view's own measured width/height, not off either edge.
        view.tapSearchToggleForTest()
        val (w, h) = view.searchKeysSizeForTest()
        val bounds = android.graphics.RectF(0f, 0f, w.toFloat(), h.toFloat())

        val spaceRect = view.searchKeyRectForTest(' ')
        val bkspRect = view.searchKeyRectForTest('\b')
        assertTrue("expected a space key rect", spaceRect != null)
        assertTrue("expected a backspace key rect", bkspRect != null)
        assertTrue("space pill ($spaceRect) must be fully inside the measured bounds ($bounds)", bounds.contains(spaceRect!!))
        assertTrue("backspace pill ($bkspRect) must be fully inside the measured bounds ($bounds)", bounds.contains(bkspRect!!))
    }

    @Test
    fun `the mini keyboard's space key types a literal space`() {
        view.tapSearchToggleForTest()
        for (ch in "cat") view.tapSearchKeyForTest(ch)
        view.tapSearchKeyForTest(' ')
        for (ch in "meme") view.tapSearchKeyForTest(ch)

        assertEquals("cat meme", view.queryForTest())
    }

    @Test
    fun `a query that matches something narrows the visible grid`() {
        view.tapSearchToggleForTest()
        val beforeCount = view.visibleStickerCountForTest()
        for (ch in "cat") view.tapSearchKeyForTest(ch)
        val afterCount = view.visibleStickerCountForTest()
        // The regression this pins is "nothing ever reaches the query at
        // all" (an unreachable EditText), which would leave the grid
        // unchanged (still every sticker, or whatever chip was showing) no
        // matter what's tapped — so the grid MUST actually shrink to the
        // one name containing "cat".
        assertTrue(
            "expected the grid to narrow once a query actually reaches it",
            afterCount < beforeCount,
        )
        assertEquals(1, afterCount)
        assertEquals("cat", view.queryForTest())
    }

    @Test
    fun `a matching tile stays fully inside the panel bounds with search open`() {
        // sticker-search-pushes-results-off-screen — SECOND iteration. The
        // FIRST fix (stacking search above the weight-1 grid with no
        // vertical scroll) squeezed the grid down to almost nothing. That
        // fix was replaced with a top-aligned overlay, which kept the grid's
        // own height/tile size intact but then simply COVERED the top of
        // that full-height grid instead — a tile can be fully "inside the
        // panel bounds" (this test's ORIGINAL assertion, which the overlay
        // version also passed) while still sitting directly underneath, and
        // therefore hidden by, the search block drawn on top of it in
        // z-order. The actual fix lays the search block IN-FLOW so it pushes
        // the grid down instead of covering it (see [StickerTabView]'s own
        // init doc) — this test now additionally asserts the tile sits
        // BELOW the search block, which the overlay version would fail.
        // Measured/laid out at a REAL panel size (matching NativeToolsPanel's
        // own PortraitLayout geometry — the render test's exact "render the
        // sticker tab grid with search open" scenario, minus rendering a
        // PNG) so this actually exercises the same squeeze/cover the bug
        // lived in.
        val g = PortraitLayout.compute(PortraitGeometryInput())
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, g.kbw, g.kbh)

        view.tapSearchToggleForTest()
        for (ch in "cat") view.tapSearchKeyForTest(ch)

        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, g.kbw, g.kbh)

        assertTrue("expected the narrowed grid to still show a match", view.visibleStickerCountForTest() > 0)
        val tileRect = view.firstStickerTileRectForTest()
        assertTrue("expected a visible sticker tile rect", tileRect != null)
        val panelBounds = android.graphics.RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        assertTrue(
            "expected the first matching tile's rect ($tileRect) to be fully inside the panel bounds ($panelBounds)",
            panelBounds.contains(tileRect!!),
        )

        val searchRect = view.searchBlockRectForTest()
        assertTrue("expected a measured search block rect while search is open", searchRect != null)
        assertTrue(
            "expected the tile row ($tileRect) to sit fully BELOW the search block ($searchRect), " +
                "not merely somewhere inside the panel — an overlaid search block can cover a tile " +
                "that is still technically 'inside the panel bounds'",
            tileRect!!.top >= searchRect!!.bottom,
        )
    }

    @Test
    fun `closing search clears the query and restores the display placeholder`() {
        view.tapSearchToggleForTest()
        for (ch in "owl") view.tapSearchKeyForTest(ch)
        view.tapSearchToggleForTest()

        assertFalse(view.searchOpenForTest())
        assertEquals("", view.queryForTest())
        assertEquals("Search stickers", view.searchDisplayTextForTest().toString())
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
