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
 * round-9/item1 — [NativeKeyboardViewSearchModeTest]'s landscape twin: the
 * in-keyboard query mode brought to [NativeLandscapeKeyboardView]. Same
 * discipline — real [MotionEvent]s against real key/band rects, never a
 * private setter — and the same negative assertions matter most: while a
 * search is running, none of [NativeKeyboardListener.onChar]/`onSpaceKey`/
 * `onEnterKey`/`onGlide` may fire, since those are what would carry a
 * keystroke into the field, autocorrect, learning or macro recording.
 *
 * Geometry is asserted against [LandportLayout.compute] directly (design
 * units) rather than hand-derived pixel numbers, mirroring
 * [NativeKeyboardViewSearchModeTest]'s own `PortraitLayout.compute` checks —
 * scaled by [NativeLandscapeKeyboardView.scaleForTest] since this fixture's
 * 1600dp width is narrower than [LandportLayout.LW] (3200), unlike
 * portrait's own 1:1 fixture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeKeyboardViewSearchModeTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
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
        override fun onPrefixChanged(prefix: String) {}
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
        override fun onSpaceKey(prefix: String, tail: String): Boolean { spaceKeyCalls++; return false }
        override fun onEnterKey(): Boolean { enterKeyCalls++; return false }
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            glides.add(visited)
        }

        override fun onSearchQueryChanged(kind: KeyboardSearchKind, query: String) { queries.add(kind to query) }
        override fun onSearchResultTap(kind: KeyboardSearchKind, value: String) { resultTaps.add(kind to value) }
        override fun onSearchSubmit(kind: KeyboardSearchKind, query: String) { submits.add(kind to query) }
        override fun onSearchClosed(kind: KeyboardSearchKind) { closes.add(kind) }
    }

    private fun buildView(): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        // Avoid autocap surprises on the first letter typed — same reason
        // NativeKeyboardViewSearchModeTest's own fixture never calls
        // onFieldStart either; this one does, but with a tail that leaves
        // shiftOn disarmed, so typed letters come out lower-case.
        view.onFieldStart("hi")
        return view to listener
    }

    private var clock = 1000L
    private fun tap(view: View, x: Float, y: Float) {
        val t = clock; clock += 40
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun tapRect(view: View, r: RectF) = tap(view, r.centerX(), r.centerY())

    private fun tapLetter(view: NativeLandscapeKeyboardView, ch: Char) {
        val p = requireNotNull(view.letterKeyCenterPxForTest(ch)) { "no key for '$ch'" }
        tap(view, p.x, p.y)
    }

    private fun typeQuery(view: NativeLandscapeKeyboardView, text: String) {
        for (c in text) tapLetter(view, c)
    }

    private fun keyPxRect(view: NativeLandscapeKeyboardView, kind: LandportKey.Kind): RectF {
        val scale = view.scaleForTest()
        val k = requireNotNull(keysForTest(view).firstOrNull { it.kind == kind })
        return RectF(k.x * scale, k.y * scale, (k.x + k.w) * scale, (k.y + k.h) * scale)
    }

    private fun keysForTest(view: NativeLandscapeKeyboardView): List<LandportKey> {
        val f = NativeLandscapeKeyboardView::class.java.getDeclaredField("keys")
        f.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return f.get(view) as List<LandportKey>
    }

    // ─────────────────────────────────────────────────────────────────────
    // The keyboard stays the keyboard, and its keys feed the query
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `the real keys build the query instead of typing into the field`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)

        typeQuery(view, "smile")

        assertEquals("smile", view.searchQuery())
        assertTrue("no character may reach the field during a search", listener.chars.isEmpty())
        assertEquals(
            listOf("", "s", "sm", "smi", "smil", "smile").map { KeyboardSearchKind.EMOJI to it },
            listener.queries,
        )
    }

    @Test
    fun `backspace edits the query, not the field`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        typeQuery(view, "cat")

        tapRect(view, keyPxRect(view, LandportKey.Kind.BKSP))

        assertEquals("ca", view.searchQuery())
        assertEquals(0, listener.backspaces)
    }

    @Test
    fun `backspace on an empty query leaves search mode and reports it`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)

        tapRect(view, keyPxRect(view, LandportKey.Kind.BKSP))

        assertFalse(view.searchActive)
        assertEquals(listOf(KeyboardSearchKind.EMOJI), listener.closes)
        assertEquals(0, listener.backspaces)
    }

    @Test
    fun `enter submits the query instead of sending a newline`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.DICT)
        typeQuery(view, "wax")

        tapRect(view, keyPxRect(view, LandportKey.Kind.ENTER))

        assertEquals(listOf(KeyboardSearchKind.DICT to "wax"), listener.submits)
        assertEquals(0, listener.enters)
        assertEquals(0, listener.enterKeyCalls)
        assertTrue("the search stays open on submit", view.searchActive)
    }

    @Test
    fun `space is a literal space, not the snippet-expansion hook`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.TEXT)
        typeQuery(view, "cat")
        tapRect(view, keyPxRect(view, LandportKey.Kind.SPACE))
        typeQuery(view, "dog")

        assertEquals("cat dog", view.searchQuery())
        assertEquals(0, listener.spaceKeyCalls)
    }

    @Test
    fun `a glide across the keys decodes nothing during a search`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        val q = requireNotNull(view.letterKeyCenterPxForTest('q'))
        val w = requireNotNull(view.letterKeyCenterPxForTest('w'))
        val e = requireNotNull(view.letterKeyCenterPxForTest('e'))

        val t = clock; clock += 200
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, q.x, q.y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, w.x, w.y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_MOVE, e.x, e.y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, e.x, e.y, 0))

        assertTrue("a glide must never decode into the field mid-search", listener.glides.isEmpty())
        assertTrue(listener.chars.isEmpty())
    }

    // ─────────────────────────────────────────────────────────────────────
    // The two bands — asserted against LandportLayout's own geometry
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `the query readout occupies the ordinary suggestion strip's own band`() {
        val (view, _) = buildView()
        val g = LandportLayout.compute(LandportInput(keyH = 1.2f))
        val scale = view.scaleForTest()

        assertTrue("the trackpad is mounted while not searching", view.trackpadVisibleForTest())

        view.openSearch(KeyboardSearchKind.EMOJI)

        val band = view.searchStripBandPxForTest()
        assertEquals(g.stripRect.x * scale, band.left, 1f)
        assertEquals(g.stripRect.y * scale, band.top, 1f)
        assertEquals(g.stripRect.right * scale, band.right, 1f)
        assertEquals(g.stripRect.bottom * scale, band.bottom, 1f)
        assertFalse("the trackpad must vacate for the results row", view.trackpadVisibleForTest())

        view.closeSearch()
        assertTrue("and come back when the search ends", view.trackpadVisibleForTest())
    }

    /** The results band is the bounding box of the mode-toggle/ctrl/alt/
     *  clickbox tokens — deliberately NOT the trackpad's own column, since
     *  that sits directly against [LandportGeometry.stripRect] with no gap
     *  (the query readout paints over whatever the results row would have
     *  drawn there, and the touch-down dispatch checks the strip first) —
     *  see [NativeLandscapeKeyboardView.searchResultsBand]'s own doc. */
    @Test
    fun `the results row occupies the band the console's own tokens sit in`() {
        val (view, _) = buildView()
        val g = LandportLayout.compute(LandportInput(keyH = 1.2f))
        val scale = view.scaleForTest()

        view.openSearch(KeyboardSearchKind.EMOJI)

        val band = view.searchResultsBandPxForTest()
        val expectedLeft = minOf(g.modeTogRect.x, g.ctrlRect.x, g.altRect.x, g.clickboxRect.x)
        val expectedRight = maxOf(g.modeTogRect.right, g.ctrlRect.right, g.altRect.right, g.clickboxRect.right)
        assertEquals(expectedLeft * scale, band.left, 1f)
        assertEquals(expectedRight * scale, band.right, 1f)
        // Same y-range as the strip's own band, by construction.
        assertEquals(g.stripRect.y * scale, band.top, 1f)
        assertEquals(g.stripRect.bottom * scale, band.bottom, 1f)
    }

    /** The LINEAR layout's own twin — "the linear layout is one row": the
     *  same bounding box now reads as one contiguous row rather than a
     *  console flanked on two sides, but the maths is identical. */
    @Test
    fun `the results row also works for the linear layout`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "linear").apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        view.listener = RecordingListener()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        view.openSearch(KeyboardSearchKind.EMOJI)

        val band = view.searchResultsBandPxForTest()
        assertTrue("the band must have real width", band.width() > 0f)
        assertTrue("the band must have real height", band.height() > 0f)
        assertFalse(view.trackpadVisibleForTest())
    }

    @Test
    fun `results are laid out inside the band, in the pushed order`() {
        val (view, _) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.setSearchResults(listOf("😀", "😃", "😄"))

        val rects = view.searchResultRectsPxForTest()
        val band = view.searchResultsBandPxForTest()
        assertEquals(3, rects.size)
        for (r in rects) {
            assertTrue("cell must sit inside the results band", r.top >= band.top - 1f && r.bottom <= band.bottom + 1f)
        }
        assertTrue(rects[0].right <= rects[1].left)
        assertTrue(rects[1].right <= rects[2].left)
    }

    @Test
    fun `tapping a result reports it to the host and nothing else`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.setSearchResults(listOf("😀", "😃", "😄"))

        tapRect(view, view.searchResultRectsPxForTest()[1])

        assertEquals(listOf(KeyboardSearchKind.EMOJI to "😃"), listener.resultTaps)
        assertTrue(listener.chars.isEmpty())
        assertTrue("an emoji pick keeps the search open for the next one", view.searchActive)
    }

    @Test
    fun `dragging the results row scrolls instead of picking`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.setSearchResults((1..60).map { "😀" })

        val first = view.searchResultRectsPxForTest()[0]
        val startX = first.centerX()
        val y = first.centerY()
        val t = clock; clock += 200
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, startX, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, startX - 300f, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, startX - 300f, y, 0))

        assertTrue("a drag is a scroll, not a pick", listener.resultTaps.isEmpty())
        assertTrue(
            "the row must actually have moved",
            view.searchResultRectsPxForTest()[0].left < first.left,
        )
    }

    @Test
    fun `the close X leaves search mode`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        typeQuery(view, "cat")

        val closeR = view.searchCloseRectPxForTest()
        assertNotNull("query mode must offer an explicit way out", closeR)
        tapRect(view, closeR!!)

        assertFalse(view.searchActive)
        assertEquals("", view.searchQuery())
        assertEquals(listOf(KeyboardSearchKind.EMOJI), listener.closes)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Lifecycle / rendering
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `results pushed after the search closed are ignored`() {
        val (view, _) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        view.closeSearch()

        view.setSearchResults(listOf("😀", "😃"))

        assertTrue(view.searchResults().isEmpty())
        assertTrue(view.searchResultRectsPxForTest().isEmpty())
    }

    @Test
    fun `ordinary typing resumes untouched after a search`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.EMOJI)
        typeQuery(view, "cat")
        view.closeSearch()

        tapLetter(view, 'h')
        tapLetter(view, 'i')

        assertEquals(listOf("h", "i"), listener.chars)
    }

    @Test
    fun `opening a search seeds the host with an empty query`() {
        val (view, listener) = buildView()
        view.openSearch(KeyboardSearchKind.DICT)
        assertEquals(listOf(KeyboardSearchKind.DICT to ""), listener.queries)
        assertEquals(KeyboardSearchKind.DICT, view.searchKind())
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
