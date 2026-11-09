package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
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

/**
 * ROUND 5 / item 1 — THE IN-KEYBOARD QUERY MODE, on the real board.
 *
 * The user's report is the spec: *"The actual keyboard does not engage in the
 * emoji search, or the in-keyboard dictionary — that's not correct. In emoji
 * search, I expect the keyboard to remain as if it were the regular keyboard,
 * with the query appearing in place of the suggestions and the results
 * appearing where the trackpad row normally is."* Every test below drives a
 * REAL [MotionEvent] against the REAL key rects — never a private setter —
 * because "the actual keyboard engages" is precisely the claim under test.
 *
 * The most important assertions here are the NEGATIVE ones: while a search is
 * running, [NativeKeyboardListener.onChar] / [onPrefixChanged] /
 * [onWordFinalised] / [onTypingBoundary] / [onSpaceKey] / [onEnterKey] /
 * [onGlide] must never fire, since those are what carry a keystroke into the
 * field, into autocorrect, into learning, into the host's authored-text
 * ledger and into macro recording.
 *
 * `qualifiers`/`@GraphicsMode` match [NativeKeyboardViewTest]'s own fixture,
 * and for the same reasons (see that class's doc): a 1637-wide, tall device
 * so `scale == 1` and screen px equal DESIGN units, and NATIVE graphics so
 * text measurement is real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewSearchModeTest {

    /** Records everything a keystroke could leak into, plus the query-mode
     *  channel itself. */
    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val prefixes = mutableListOf<String>()
        val finalised = mutableListOf<Pair<String, String>>()
        val boundaries = mutableListOf<String>()
        val glides = mutableListOf<List<String>>()
        var backspaces = 0
        var enters = 0
        var spaceKeyCalls = 0
        var enterKeyCalls = 0

        val queries = mutableListOf<Pair<KeyboardSearchKind, String>>()
        val resultTaps = mutableListOf<Pair<KeyboardSearchKind, String>>()
        val submits = mutableListOf<Pair<KeyboardSearchKind, String>>()
        val closes = mutableListOf<KeyboardSearchKind>()

        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() { backspaces++ }
        override fun onEnter() { enters++ }
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) { prefixes.add(prefix) }
        override fun onWordFinalised(word: String, breaker: String) { finalised.add(word to breaker) }
        override fun onTypingBoundary(tail: String) { boundaries.add(tail) }
        override fun onSpaceKey(prefix: String, tail: String): Boolean { spaceKeyCalls++; return false }
        override fun onEnterKey(): Boolean { enterKeyCalls++; return false }
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            glides.add(visited)
        }

        override fun onSearchQueryChanged(kind: KeyboardSearchKind, query: String) { queries.add(kind to query) }
        override fun onSearchResultTap(kind: KeyboardSearchKind, value: String) { resultTaps.add(kind to value) }
        override fun onSearchSubmit(kind: KeyboardSearchKind, query: String) { submits.add(kind to query) }
        override fun onSearchClosed(kind: KeyboardSearchKind) { closes.add(kind) }
    }

    private fun buildView(): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        layoutView(view)
        return view to listener
    }

    private fun layoutView(view: View, widthPx: Int = 1637) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private var clock = 1000L
    private fun tap(view: View, x: Float, y: Float) {
        val t = clock; clock += 40
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun tapRect(view: View, r: RectF) = tap(view, r.centerX(), r.centerY())

    private fun tapLetter(view: NativeKeyboardView, ch: Char) {
        val r = requireNotNull(view.letterKeyRectForTest(ch)) { "no key for '$ch'" }
        tapRect(view, r)
    }

    private fun typeQuery(view: NativeKeyboardView, text: String) {
        for (c in text) tapLetter(view, c)
    }

    private fun bkspRect(view: NativeKeyboardView): RectF =
        requireNotNull(view.keyRectOfKindForTest(PortraitKeyPlan.Kind.BKSP))

    private fun enterRect(view: NativeKeyboardView): RectF =
        requireNotNull(view.keyRectOfKindForTest(PortraitKeyPlan.Kind.ENTER))

    // ─────────────────────────────────────────────────────────────────────
    // The keyboard STAYS the keyboard, and its keys feed the query
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `the real keys build the query instead of typing into the field`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)

        typeQuery(view, "smile")

        assertEquals("smile", view.searchQuery())
        // THE regression: not one character reached the field.
        assertTrue("no character may reach the field during a search", listener.chars.isEmpty())
        assertEquals(
            listOf("", "s", "sm", "smi", "smil", "smile").map { KeyboardSearchKind.EMOJI to it },
            listener.queries,
        )
    }

    /** Autocorrect, learning, auto-translate and the pending-choice window all
     *  hang off these three callbacks. A search must not touch any of them. */
    @Test
    fun `typing a query never touches the prefix, word-finalise or boundary channels`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.DICT)

        typeQuery(view, "cat")
        tapRect(view, view.spaceKeyRectForTest()!!)
        typeQuery(view, "dog")

        assertEquals("cat dog", view.searchQuery())
        assertTrue(listener.prefixes.isEmpty())
        assertTrue(listener.finalised.isEmpty())
        assertTrue(listener.boundaries.isEmpty())
        // The engine's own space hook (snippet expansion / double-space
        // period) must not run either — the space was a literal one.
        assertEquals(0, listener.spaceKeyCalls)
    }

    @Test
    fun `backspace edits the query, not the field`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        typeQuery(view, "cat")

        tapRect(view, bkspRect(view))

        assertEquals("ca", view.searchQuery())
        assertEquals(0, listener.backspaces)
    }

    /** The exit that doesn't need the ✕: deleting past the start of an empty
     *  query leaves query mode (and says so), rather than silently starting to
     *  eat the user's real text. */
    @Test
    fun `backspace on an empty query leaves search mode and reports it`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)

        tapRect(view, bkspRect(view))

        assertFalse(view.searchActive)
        assertEquals(listOf(KeyboardSearchKind.EMOJI), listener.closes)
        assertEquals(0, listener.backspaces)
    }

    @Test
    fun `enter submits the query instead of sending a newline`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.DICT)
        typeQuery(view, "wax")

        tapRect(view, enterRect(view))

        assertEquals(listOf(KeyboardSearchKind.DICT to "wax"), listener.submits)
        assertEquals(0, listener.enters)
        assertEquals(0, listener.enterKeyCalls)
        assertTrue("the search stays open on submit", view.searchActive)
    }

    /** A glide across the keys can only ever produce a decoded WORD committed
     *  to the field — forbidden here. */
    @Test
    fun `a glide across the keys decodes nothing during a search`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val e = view.letterKeyRectForTest('e')!!

        val t = clock; clock += 200
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, q.centerX(), q.centerY(), 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, w.centerX(), w.centerY(), 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_MOVE, e.centerX(), e.centerY(), 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, e.centerX(), e.centerY(), 0))

        assertTrue("a glide must never decode into the field mid-search", listener.glides.isEmpty())
        assertTrue(listener.chars.isEmpty())
    }

    // ─────────────────────────────────────────────────────────────────────
    // The two bands
    // ─────────────────────────────────────────────────────────────────────

    /** "the results appearing where the trackpad row normally is" — the
     *  results band IS the function/trackpad row's band, and that row's own
     *  View gets out of the way rather than being drawn over. */
    @Test
    fun `the results row occupies the trackpad row's own band`() {
        val (view, _) = buildView()
        val g = PortraitLayout.compute(PortraitGeometryInput())

        assertTrue("the function row is mounted while not searching", view.functionRowVisibleForTest())

        view.openSearch(KeyboardSearchKind.EMOJI)

        val band = view.searchResultsBandForTest()
        assertEquals(g.funcY.toFloat(), band.top, 0.5f)
        assertEquals((g.funcY + g.funcH).toFloat(), band.bottom, 0.5f)
        assertFalse("the trackpad row must vacate its band", view.functionRowVisibleForTest())

        view.closeSearch()
        assertTrue("and come back when the search ends", view.functionRowVisibleForTest())
    }

    /** "the query appearing in place of the suggestions" — the strip band is
     *  the query's, so the strip's own pinned Define/Similar actions vacate. */
    @Test
    fun `the strip's pinned actions vacate for the query readout`() {
        val (view, _) = buildView()
        view.setWordState("hap", "I am hap")
        view.setSuggestions(listOf("hap", "happy", "happen"))
        assertTrue("Define/Similar show while typing normally", view.stripActionsForTest().isNotEmpty())

        view.openSearch(KeyboardSearchKind.DICT)

        assertTrue(view.stripActionsForTest().isEmpty())
    }

    @Test
    fun `results are laid out inside the band, in the pushed order`() {
        val (view, _) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.setSearchResults(listOf("😀", "😃", "😄"))

        val rects = view.searchResultRectsForTest()
        val band = view.searchResultsBandForTest()
        assertEquals(3, rects.size)
        for (r in rects) {
            assertTrue("cell must sit inside the results band", r.top >= band.top && r.bottom <= band.bottom)
        }
        // Left to right, in order, never overlapping.
        assertTrue(rects[0].right <= rects[1].left)
        assertTrue(rects[1].right <= rects[2].left)
    }

    @Test
    fun `tapping a result reports it to the host and nothing else`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.setSearchResults(listOf("😀", "😃", "😄"))

        tapRect(view, view.searchResultRectsForTest()[1])

        assertEquals(listOf(KeyboardSearchKind.EMOJI to "😃"), listener.resultTaps)
        // The view NEVER inserts anything itself — same "view reports, host
        // owns every side effect" split as the rest of this class.
        assertTrue(listener.chars.isEmpty())
        assertTrue("an emoji pick keeps the search open for the next one", view.searchActive)
    }

    /** A drag across the row scrolls it and cancels the tap it started on —
     *  the same slop rule the candidate strip uses. */
    @Test
    fun `dragging the results row scrolls instead of picking`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        // Enough hits to overflow the band and make a scroll meaningful.
        view.setSearchResults((1..40).map { "😀" })

        val first = view.searchResultRectsForTest()[0]
        val startX = first.centerX()
        val y = first.centerY()
        val t = clock; clock += 200
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, startX, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, startX - 300f, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, startX - 300f, y, 0))

        assertTrue("a drag is a scroll, not a pick", listener.resultTaps.isEmpty())
        assertTrue(
            "the row must actually have moved",
            view.searchResultRectsForTest()[0].left < first.left,
        )
    }

    @Test
    fun `the close X leaves search mode`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        typeQuery(view, "cat")

        val closeR = view.searchCloseRectForTest()
        assertNotNull("query mode must offer an explicit way out", closeR)
        tapRect(view, closeR!!)

        assertFalse(view.searchActive)
        assertEquals("", view.searchQuery())
        assertEquals(listOf(KeyboardSearchKind.EMOJI), listener.closes)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────

    /** A query belongs to the field it was opened over. [closeSearch] is the
     *  HOST closing it, so it is silent — no [onSearchClosed] echo. */
    @Test
    fun `a new field ends the search, silently`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.DICT)
        typeQuery(view, "cat")

        view.onFieldStart("")

        assertFalse(view.searchActive)
        assertTrue("a host-driven close must not echo back to the host", listener.closes.isEmpty())
    }

    /** Results pushed after the user has left are dropped, not shown over a
     *  keyboard that is typing again. */
    @Test
    fun `results that land after the search closed are ignored`() {
        val (view, _) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.closeSearch()

        view.setSearchResults(listOf("😀", "😃"))

        assertTrue(view.searchResults().isEmpty())
        assertTrue(view.searchResultRectsForTest().isEmpty())
    }

    /** Ordinary typing must be completely unaffected once the search is over
     *  — the [commit] intercept is a branch, not a mode the board can get
     *  stuck in. */
    @Test
    fun `ordinary typing resumes untouched after a search`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        typeQuery(view, "cat")
        view.closeSearch()

        tapLetter(view, 'h')
        tapLetter(view, 'i')

        assertEquals(listOf("h", "i"), listener.chars)
        assertEquals("hi", view.currentPrefix())
    }

    @Test
    fun `opening a search seeds the host with an empty query`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.DICT)
        assertEquals(listOf(KeyboardSearchKind.DICT to ""), listener.queries)
        assertEquals(KeyboardSearchKind.DICT, view.searchKind())
    }

    /** Drawing must not blow up in either mode or either state (empty row,
     *  full row) — the render tests are skin-parity-gated, so this is the
     *  only place the query bands are actually rasterised on every run. */
    @Test
    fun `both query modes draw without throwing, empty and populated`() {
        val (view, _) = buildView()
        for (kind in listOf(KeyboardSearchKind.EMOJI, KeyboardSearchKind.DICT)) {
            view.openSearch(kind)
            drawOnce(view)
            typeQuery(view, "ca")
            drawOnce(view)
            view.setSearchResults(if (kind == KeyboardSearchKind.EMOJI) listOf("😀", "🐱") else listOf("cat", "cattle"))
            drawOnce(view)
            view.closeSearch()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — CLIP/STICKERS/GIF/TEXT generalise the same mechanism.
    // The board neither knows nor cares which of these is active beyond
    // [KeyboardSearchKind] itself — see [SearchModeMath]'s own doc — so
    // these tests pin exactly what's NEW: a caller-supplied placeholder/
    // seed, image-cell results (with and without a thumbnail), and that all
    // six kinds draw without throwing.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `openSearch takes a caller-supplied placeholder and seed, unlike EMOJI-DICT's shared defaults`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.CLIP, placeholder = "Search clips", seed = "hello")

        assertEquals("hello", view.searchQuery())
        assertEquals(listOf(KeyboardSearchKind.CLIP to "hello"), listener.queries)
    }

    @Test
    fun `TEXT seeds from whatever the tab already held, so a reopen resumes`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.TEXT, placeholder = "Macro name", seed = "my ma")
        typeQuery(view, "cro")

        assertEquals("my macro", view.searchQuery())
        assertEquals(
            listOf("my ma", "my mac", "my macr", "my macro").map { KeyboardSearchKind.TEXT to it },
            listener.queries,
        )
    }

    @Test
    fun `an image-cell result with a thumbnail draws without throwing`() {
        val (view, _) = buildView()
        view.openSearch(KeyboardSearchKind.STICKERS)
        val thumb = android.graphics.drawable.ColorDrawable(android.graphics.Color.RED)
        view.setSearchResults(listOf("cat.png", "dog.png"), listOf(thumb, null))

        val rects = view.searchResultRectsForTest()
        assertEquals(2, rects.size)
        drawOnce(view)
    }

    @Test
    fun `an image-cell result with no thumbnail falls back to its label, never a blank cell`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.GIF)
        view.setSearchResults(listOf("funny.gif"))

        tapRect(view, view.searchResultRectsForTest()[0])

        assertEquals(listOf(KeyboardSearchKind.GIF to "funny.gif"), listener.resultTaps)
    }

    @Test
    fun `all six query kinds draw without throwing, empty and populated`() {
        val (view, _) = buildView()
        for (kind in KeyboardSearchKind.values()) {
            view.openSearch(kind)
            drawOnce(view)
            typeQuery(view, "ca")
            drawOnce(view)
            val thumb = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE)
            view.setSearchResults(listOf("one", "two"), listOf(thumb, null))
            drawOnce(view)
            view.closeSearch()
        }
    }

    private fun drawOnce(view: View) {
        val bmp = android.graphics.Bitmap.createBitmap(
            view.measuredWidth.coerceAtLeast(1), view.measuredHeight.coerceAtLeast(1),
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        view.draw(android.graphics.Canvas(bmp))
        bmp.recycle()
    }
}
