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
 * ROUND 5 / item 1 — [EmojiTabView] after the search moved OFF this panel.
 *
 * The tab used to carry its own miniature a-z0-9 keyboard, query readout and
 * results row, because the IME's input-view window is not focusable and an
 * `EditText` here can never be typed into. The owner rejected that shape —
 * *"the actual keyboard does not engage in the emoji search... I expect the
 * keyboard to remain as if it were the regular keyboard"* — so the 🔍 now
 * hands the query to the real board through [ToolsHost.openKeyboardSearch],
 * and this tab is a category browser again. What that handoff then DOES is
 * [NativeKeyboardViewSearchModeTest]'s subject; this file pins the tab side:
 * the toggle really calls the host, the refusal path is honest, and plain
 * category browsing is untouched by any of it.
 *
 * `@GraphicsMode(NATIVE)`: under Robolectric's default (legacy) graphics
 * shadow, `Paint.hasGlyph` always returns `false` — even for plain ASCII —
 * which would make [EmojiCatalog.filterSupported] (every list this view hands
 * to a cell-building loop goes through it — see [EmojiTabView]'s own
 * "TOFU/COVERAGE" doc) drop every emoji and leave the grid permanently empty
 * regardless of category.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabEmojiTest {

    private class FakeHost(private val acceptSearch: Boolean) : ToolsHost {
        val committed = mutableListOf<String>()
        val searchRequests = mutableListOf<String>()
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
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind,
            tabId: String,
            placeholder: String,
            initialQuery: String,
            callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean {
            searchRequests += kind.name.lowercase()
            return acceptSearch
        }
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private class FakeEnv(override val host: ToolsHost, override val scale: Float = 1f) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private lateinit var host: FakeHost
    private lateinit var view: EmojiTabView

    @Before
    fun setUp() {
        build(acceptSearch = true)
    }

    private fun build(acceptSearch: Boolean) {
        host = FakeHost(acceptSearch)
        view = EmojiTabView(RuntimeEnvironment.getApplication(), host, FakeEnv(host))
    }

    /** Measures + lays out [view] at [PortraitLayout]'s default portrait
     *  canvas (`scale=1f` in [FakeEnv], so design units and px coincide). */
    private fun layoutView() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        view.measure(
            MeasureSpec.makeMeasureSpec(g.kbw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(g.kbh, MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, g.kbw, g.kbh)
    }

    // ── round-5/item1 — the handoff ──────────────────────────────────────

    /** THE regression: the 🔍 must reach the real keyboard, not open a second
     *  one inside this panel. */
    @Test
    fun `the search toggle hands the query to the real keyboard`() {
        view.tapSearchToggleForTest()

        assertEquals(listOf("emoji"), host.searchRequests)
        assertFalse("a successful handoff needs no explanation", view.searchNoteVisibleForTest())
    }

    /** A host that cannot host query mode (landscape today) says so, and the
     *  tab says so too — a tapped 🔍 is never a silent no-op. */
    @Test
    fun `a refused handoff is explained rather than swallowed`() {
        build(acceptSearch = false)

        view.tapSearchToggleForTest()

        assertEquals(listOf("emoji"), host.searchRequests)
        assertTrue(view.searchNoteVisibleForTest())
    }

    @Test
    fun `switching category clears a stale refusal note`() {
        build(acceptSearch = false)
        view.tapSearchToggleForTest()
        assertTrue(view.searchNoteVisibleForTest())

        view.tapCategoryForTest(2)

        assertFalse(view.searchNoteVisibleForTest())
    }

    // ── plain browsing, unaffected ───────────────────────────────────────

    @Test
    fun `the grid shows a category and nothing else`() {
        layoutView()

        assertTrue(view.gridVisibleForTest())
        assertTrue("the starting category should have emoji to show", view.visibleEmojiCountForTest() > 0)
    }

    @Test
    fun `tapping a grid cell commits it`() {
        layoutView()
        assertTrue(view.visibleEmojiCountForTest() > 0)

        view.tapGridEmojiForTest(0)

        assertEquals(1, host.committed.size)
    }

    @Test
    fun `switching category repaints the grid`() {
        layoutView()
        view.tapCategoryForTest(3)
        layoutView()

        assertTrue(view.visibleEmojiCountForTest() > 0)
        assertTrue(view.gridVisibleForTest())
    }

    // ── round-10/item2 — hard minimum emoji cell size ────────────────────

    /**
     * round-10/item2 — `EmojiGridView`'s cell size used to be a bare
     * `TARGET_CELL(110f) * scale` with no floor, so a small `env.scale`
     * shrank every emoji cell proportionally with nothing to stop it — the
     * "dozen tiny emoji crammed into one row" the owner's screenshot showed.
     * `0.28f` here mirrors `HorizKeebService`'s own floating-keyboard floor
     * (`FLOAT_MIN_W_DP = 260f`, the smallest width a resizable floating board
     * is ever let shrink to) at a real-phone `xxhdpi` density: `260dp * 3.0
     * (density) / 1637 (KBW) ≈ 0.4765`; `0.28f` is smaller still, standing in
     * for an even more cramped host (split-screen, a heavily one-handed
     * layout, …) than that floor alone guarantees, so this exercises the
     * floor at a scale well past where [EmojiGridView]'s own
     * `TARGET_CELL * scale` would otherwise collapse toward zero.
     */
    @Test
    fun `emoji cells never shrink below the 38dp floor at a tiny scale`() {
        // xxhdpi (density 3.0) is the same "real-phone" density
        // NativeEditOverlayRenderTest's own 40dp-floor test forces, for the
        // same reason: a dp floor has to survive at real device density, not
        // just at Robolectric's 1.0 default.
        org.robolectric.RuntimeEnvironment.setQualifiers("w1637dp-h3000dp-xxhdpi")
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val tinyScaleHost = FakeHost(true)
        val tinyScaleView = EmojiTabView(
            RuntimeEnvironment.getApplication(), tinyScaleHost, FakeEnv(tinyScaleHost, scale = 0.28f),
        )
        val g = PortraitLayout.compute(PortraitGeometryInput())
        tinyScaleView.measure(
            MeasureSpec.makeMeasureSpec(g.kbw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(g.kbh, MeasureSpec.EXACTLY),
        )
        tinyScaleView.layout(0, 0, g.kbw, g.kbh)

        assertTrue("the starting category should have emoji to show", tinyScaleView.visibleEmojiCountForTest() > 0)
        val cellPx = tinyScaleView.gridCellSizeForTest()
        val cellDp = cellPx / density
        // The floor went 56 -> 70 -> 38dp (ToolsTabEmoji's own MIN_CELL_DP
        // doc): at 70dp it overrode the design-unit cell on ordinary phones.
        assertTrue(
            "cell is ${cellDp}dp wide (${cellPx}px @ density=$density), want >= 38dp",
            cellDp >= 38f - 0.5f,
        )
    }

    // ── a short board: the landscape panel's body ────────────────────────

    /** The tab as the landscape board's panel lays it out: 2964 x 455 du beside the side column, at
     *  the phone's 0.84 px per du and density 3. */
    private fun landscapeView(bodyH: Int = 382): EmojiTabView {
        RuntimeEnvironment.setQualifiers("w896dp-h405dp-land-xxhdpi")
        val h = FakeHost(true)
        val v = EmojiTabView(RuntimeEnvironment.getApplication(), h, FakeEnv(h, scale = 0.84f))
        v.measure(MeasureSpec.makeMeasureSpec(2490, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(bodyH, MeasureSpec.EXACTLY))
        v.layout(0, 0, 2490, bodyH)
        return v
    }

    /** THE finding: under the 140 du category strip the landscape body showed 1.7 rows, the second
     *  cut through its glyphs. Two whole rows fit now, at no less than 34 dp each. */
    @Test
    fun `a short board shows two whole emoji rows, not one and a cut one`() {
        val v = landscapeView()
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val cellH = v.gridCellHeightForTest()
        val padTop = (31.5f * 0.84f).roundToInt()
        val viewport = v.gridViewportHeightForTest()
        assertTrue("two whole rows: pad $padTop + 2 x $cellH within $viewport", padTop + 2 * cellH <= viewport)
        assertTrue("and not much shorter than the room: ${viewport - padTop - 2 * cellH}px spare", viewport - padTop - 2 * cellH <= 2 * 16)
        assertTrue("rows of ${cellH / density} dp", cellH / density >= 34f - 0.5f)
        // before: the reference pitch (163 du = 137 px) left 1.7 rows
        assertTrue(cellH < (163f * 0.84f).roundToInt())
    }

    @Test
    fun `a tall board keeps the reference's row pitch`() {
        val v = landscapeView(bodyH = 1400)
        assertEquals((163f * 0.84f).roundToInt(), v.gridCellHeightForTest())
    }

    @Test
    fun `a body too short even for two rows at the least pitch shows rows at that pitch`() {
        val v = landscapeView(bodyH = 260)
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        assertEquals((34f * density).roundToInt(), v.gridCellHeightForTest())
    }

    // ── the user's edited reference (1216px wide, 0.743 px/du) ───────────

    /** [EmojiTabView] as a phone panel [widthPx] wide on a board [boardPx]
     *  wide (the reference screenshots are 1216px), at [qualifiers]' density. */
    private fun phoneView(qualifiers: String, widthPx: Int = PHONE_W, boardPx: Int = widthPx): EmojiTabView {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val h = FakeHost(true)
        val v = EmojiTabView(RuntimeEnvironment.getApplication(), h, FakeEnv(h, scale = boardPx / 1637f))
        v.measure(
            MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(500, MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, widthPx, 500)
        return v
    }

    /** THE regression: the 70dp floor beat the design-unit cell at xxhdpi
     *  and left 5 sparse columns where the reference has 9. */
    @Test
    fun `a 1215px-wide phone shows 9 columns at any density`() {
        for (q in PHONE_DENSITIES) {
            assertEquals("columns at $q", 9, phoneView(q).gridColumnsForTest())
        }
    }

    @Test
    fun `a 360dp-wide phone still shows 9 columns`() {
        assertEquals(9, phoneView("w360dp-h800dp-xxhdpi", widthPx = 1080).gridColumnsForTest())
    }

    /** The user: "The top bar on the selected subsection item is wrong." In
     *  the reference it is flush with the panel's top edge, about as wide as
     *  the icon and centred over it — not a short bar floating above it. */
    @Test
    fun `the selected icon's bar is flush with the top and as wide as the icon`() {
        val s = PHONE_W / 1637f
        for (q in PHONE_DENSITIES) {
            val v = phoneView(q)
            val bar = v.selectedBarForTest()!!
            assertEquals("bar top at $q", 0f, bar.top, 0.01f)
            assertEquals("bar height at $q", 5.4f * s, bar.height(), 0.5f)
            assertEquals("bar width at $q", 69f * s, bar.width(), 0.5f)
            assertEquals("bar centred on its icon at $q", v.selectedIconCenterXForTest(), bar.centerX(), 0.5f)
            // No recents yet, so Smileys (index 1) is selected: one pitch past the first icon.
            assertEquals("Smileys icon centre at $q", (99.5f + 154f) * s, bar.centerX(), 1.5f)

            v.tapCategoryForTest(4)

            val moved = v.selectedBarForTest()!!
            assertEquals(0f, moved.top, 0.01f)
            assertEquals("Food icon centre at $q", (99.5f + 4 * 154f) * s, moved.centerX(), 1.5f)
        }
    }

    @Test
    fun `all ten category icons fit beside the search icon without overlapping it`() {
        for (q in PHONE_DENSITIES) {
            val v = phoneView(q)
            assertFalse("row overflows at $q", v.categoryRowOverflowsForTest())
            assertTrue("last icon runs under the search at $q", v.lastCategoryRightForTest() <= v.searchToggleLeftForTest())
        }
    }

    /** A narrower panel (e.g. beside a vertical nav rail) scrolls the row
     *  under the fixed search icon rather than pushing the search off. */
    @Test
    fun `a narrower panel scrolls the category row and keeps the search pinned right`() {
        val v = phoneView("w405dp-h900dp-xxhdpi", widthPx = 1000, boardPx = PHONE_W)

        assertTrue(v.categoryRowOverflowsForTest())
        assertEquals(1000 - (106f * PHONE_W / 1637f).roundToInt(), v.searchToggleLeftForTest())
    }

    private companion object {
        const val PHONE_W = 1215
        val PHONE_DENSITIES = listOf("w405dp-h900dp-xxhdpi", "w675dp-h1400dp-288dpi")
    }
}
