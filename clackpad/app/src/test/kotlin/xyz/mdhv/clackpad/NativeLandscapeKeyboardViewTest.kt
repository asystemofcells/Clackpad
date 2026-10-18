package xyz.mdhv.clackpad

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item9-x2 — holding the landport mode-toggle icon must open the tools
 * panel; releasing before the hold threshold (with no drag off the icon in
 * between) must still do the old prev/next cycling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKeyboardViewTest {

    private class RecordingListener : NativeKeyboardListener {
        val tokens = mutableListOf<String>()
        val finalisedWords = mutableListOf<Pair<String, String>>()
        val chars = mutableListOf<String>()
        val plainSpaceCommitted = mutableListOf<String>()
        var enters = 0
        var enterKeyCalls = 0
        var calcTriggerCalls = 0
        var spaceKeyCalls = mutableListOf<Pair<String, String>>()
        var onSpaceKeyReturns = false
        var onEnterKeyReturns = false
        var onCalcTriggerReturns = false
        val glides = mutableListOf<List<String>>()
        var fixLoneICalls = 0
        val suggestionsPicked = mutableListOf<Pair<String, String>>()
        val cursorClicks = mutableListOf<Boolean>()
        val cursorClickShortcuts = mutableListOf<Boolean>()
        override fun onWordFinalised(word: String, breaker: String) { finalisedWords.add(word to breaker) }
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        // item2/item15 — see NativeKeyboardViewTest's own RecordingListener
        // doc: overridden so a test can tell the correction went through
        // this ONE atomic call, never through onChar/onBackspace.
        override fun onFixLoneI() { fixLoneICalls++ }
        override fun onEnter() { enters++ }
        override fun onSuggestionPicked(word: String, replacing: String) { suggestionsPicked.add(word to replacing) }
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) { cursorClicks.add(secondary) }
        override fun onCursorClickShortcut(secondary: Boolean) { cursorClickShortcuts.add(secondary) }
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
        override fun onToken(token: String) { tokens.add(token) }
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onSpaceKey(prefix: String, tail: String): Boolean {
            spaceKeyCalls.add(prefix to tail)
            return onSpaceKeyReturns
        }
        override fun onPlainSpaceCommitted(tail: String) { plainSpaceCommitted.add(tail) }
        override fun onEnterKey(): Boolean {
            enterKeyCalls++
            return onEnterKeyReturns
        }
        override fun onCalcTrigger(): Boolean {
            calcTriggerCalls++
            return onCalcTriggerReturns
        }
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            glides.add(visited)
        }
    }

    private fun buildView(): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console")
            .putInt("longpress_ms", 400).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to listener
    }

    private fun modeTogCenterPx(view: NativeLandscapeKeyboardView): Pair<Float, Float> {
        val r = view.modeTogRectPxForTest()
        return r.centerX() to r.centerY()
    }

    private fun down(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }

    private fun up(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun move(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    }

    /** autospacecomma-not-ported — landscape twin of
     *  NativeKeyboardViewTest's "a comma auto-inserts a trailing space":
     *  keyboard.html's autoSpaceComma (:9088-9092) auto-inserts a trailing
     *  space right after a literal comma commits, on THIS board too (RISK 9
     *  — landscape must not silently miss a portrait-side fix). */
    @Test
    fun `landscape comma auto-inserts a trailing space`() {
        val (view, listener) = buildView()
        "one".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.commitForTest(",", breaksWord = true)
        "two".forEach { view.commitForTest(it.toString(), breaksWord = false) }

        assertEquals(listOf("o", "n", "e", ",", " ", "t", "w", "o"), listener.chars)
    }

    @Test
    fun `holding the mode-toggle past longPressMs opens tools, and the following UP does not also cycle`() {
        val (view, listener) = buildView()
        val (x, y) = modeTogCenterPx(view)
        val t0 = SystemClock.uptimeMillis()
        down(view, x, y, t0)
        // Advance real + Robolectric time past the hold threshold.
        SystemClock.setCurrentTimeMillis(t0 + 500)
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        up(view, x, y, t0 + 500)

        assertEquals(listOf("tools"), listener.tokens)
    }

    @Test
    fun `a quick tap (UP before longPressMs) still cycles prev-next, not tools`() {
        val (view, listener) = buildView()
        val (x, y) = modeTogCenterPx(view)
        val t0 = SystemClock.uptimeMillis()
        down(view, x, y, t0)
        up(view, x, y, t0 + 50)
        ShadowLooper.idleMainLooper()

        assertTrue("expected a landport_mode_* token, got ${listener.tokens}",
            listener.tokens.size == 1 && listener.tokens[0].startsWith("landport_mode_"))
    }

    /** item8-e: [NativeKeyboardListener.onWordFinalised] must fire from
     *  THIS board's own duplicate commit path too, not just
     *  [NativeKeyboardView]'s — otherwise any future autocorrect-on-word-
     *  boundary feature would be silently portrait-only. */
    @Test
    fun `commit fires onWordFinalised at a word boundary`() {
        val (view, listener) = buildView()
        "teh".forEach { view.commitForTest(it.toString(), false) }
        view.commitForTest(" ", true)

        assertEquals(listOf("teh" to " "), listener.finalisedWords)
    }

    /** landport-enter-no-boundary: a word closed by ENTER must hit the same
     *  onWordFinalised boundary a space/punctuation breaker does — portrait's
     *  own ENTER branch already does this (NativeKeyboardView.kt:2590); this
     *  pins landport's twin, which previously dropped the call entirely. */
    @Test
    fun `ENTER fires onWordFinalised for the word it closes`() {
        val (view, listener) = buildView()
        "teh".forEach { view.commitForTest(it.toString(), false) }
        view.fireEnterForTest()

        assertEquals(listOf("teh" to "\n"), listener.finalisedWords)
    }

    /** ENTER with no word mid-flight (prefix already empty) must not fire a
     *  spurious empty-word boundary. */
    @Test
    fun `ENTER with nothing typed does not fire onWordFinalised`() {
        val (view, listener) = buildView()
        view.fireEnterForTest()

        assertTrue(listener.finalisedWords.isEmpty())
    }

    // ─────────────────────────────────────────────────────────────────────
    // Landscape typing parity — TAIL_MAX, onSpaceKey/onEnterKey/onCalcTrigger,
    // glide capture. Each test below mirrors the behaviour
    // NativeKeyboardViewTest/NativeTypingEngineTest already pin for portrait's
    // own fireKey/commit wiring, driven at the landport board instead.
    // ─────────────────────────────────────────────────────────────────────

    /** landscape-tail-widened — [NativeLandscapeKeyboardView.tail] used to be
     *  bounded to 3 chars, far short of the double-space watermark
     *  (NativeTypingEngine.DBLSP_TAIL=12) or a longer snippet key. It must
     *  now carry the SAME 16-char bound portrait's own TAIL_MAX does. */
    @Test
    fun `tail mirror is bounded to 16 chars, not 3`() {
        val (view, listener) = buildView()
        "abcdefghijklmnopqrst".forEach { view.commitForTest(it.toString(), false) }
        view.fireSpaceForTest()

        assertEquals(1, listener.spaceKeyCalls.size)
        val tail = listener.spaceKeyCalls.single().second
        assertEquals(16, tail.length)
        assertEquals("efghijklmnopqrst", tail)
    }

    /** stage3/item E — ENTER must ask [NativeKeyboardListener.onEnterKey]
     *  FIRST; when it claims the press, this view's own ENTER handling
     *  (fixLoneI/onEnter/onWordFinalised/reset) must not run at all, exactly
     *  like NativeKeyboardView.fireKey's own ENTER branch. */
    @Test
    fun `onEnterKey handling short-circuits this view's own ENTER path`() {
        val (view, listener) = buildView()
        listener.onEnterKeyReturns = true
        "teh".forEach { view.commitForTest(it.toString(), false) }
        view.fireEnterForTest()

        assertEquals(1, listener.enterKeyCalls)
        assertEquals(0, listener.enters)
        assertTrue(listener.finalisedWords.isEmpty())
    }

    /** The fall-through case: onEnterKey declining still runs the ordinary
     *  ENTER path (already exercised end-to-end by the boundary tests above;
     *  this pins that [onEnterKey] itself was actually asked). */
    @Test
    fun `onEnterKey declining falls through to the ordinary ENTER path`() {
        val (view, listener) = buildView()
        "teh".forEach { view.commitForTest(it.toString(), false) }
        view.fireEnterForTest()

        assertEquals(1, listener.enterKeyCalls)
        assertEquals(1, listener.enters)
        assertEquals(listOf("teh" to "\n"), listener.finalisedWords)
    }

    /** stage3/item B/E — SPACE must ask [NativeKeyboardListener.onSpaceKey]
     *  (snippet expansion / double-space→period) BEFORE this view's own
     *  ordinary space commit, exactly like NativeKeyboardView.fireKey's own
     *  SPACE branch; when it claims the press, no plain space is typed. */
    @Test
    fun `onSpaceKey handling short-circuits the ordinary space commit`() {
        val (view, listener) = buildView()
        listener.onSpaceKeyReturns = true
        view.fireSpaceForTest()

        assertEquals(1, listener.spaceKeyCalls.size)
        assertTrue(listener.chars.isEmpty())
        assertTrue(listener.plainSpaceCommitted.isEmpty())
    }

    /** The fall-through case: onSpaceKey declining still commits an ordinary
     *  space and arms the double-space watermark via onPlainSpaceCommitted,
     *  same as portrait's own SPACE branch. */
    @Test
    fun `onSpaceKey declining still commits a plain space and arms the watermark`() {
        val (view, listener) = buildView()
        view.fireSpaceForTest()

        assertEquals(1, listener.spaceKeyCalls.size)
        assertEquals(listOf(" "), listener.chars)
        assertEquals(listOf(" "), listener.plainSpaceCommitted)
    }

    /** stage3/item F — a "=" committed via ANY path (here [commitForTest],
     *  which drives the same [commit] every fired key uses) must call
     *  [NativeKeyboardListener.onCalcTrigger], matching
     *  NativeKeyboardView.commit's own call site. */
    @Test
    fun `committing an equals sign calls onCalcTrigger`() {
        val (view, listener) = buildView()
        view.commitForTest("=", true)

        assertEquals(1, listener.calcTriggerCalls)
    }

    /** stage3/item C — a stroke visiting 3+ distinct letter keys fires
     *  [NativeKeyboardListener.onGlide] with the visited letters in stroke
     *  order, matching NativeKeyboardView's own deliberateness gate
     *  (`glideVisited.length>=3`, no minimum distance needed at that count). */
    @Test
    fun `a deliberate glide stroke fires onGlide with the visited letters in order`() {
        val (view, listener) = buildView()
        val q = view.letterKeyCenterPxForTest('Q')!!
        val w = view.letterKeyCenterPxForTest('W')!!
        val e = view.letterKeyCenterPxForTest('E')!!
        val t0 = SystemClock.uptimeMillis()
        down(view, q.x, q.y, t0)
        move(view, w.x, w.y, t0 + 20)
        move(view, e.x, e.y, t0 + 40)
        up(view, e.x, e.y, t0 + 60)

        assertEquals(listOf(listOf("q", "w", "e")), listener.glides)
        // A glide-consumed release must not ALSO type the last key it landed on.
        assertTrue("expected no plain chars from a fired glide, got ${listener.chars}", listener.chars.isEmpty())
    }

    /** landport-glide-dies-on-first-off-key-sample — [keyAt] is an exact-rect
     *  hit-test with no tolerance and LandportGeometry's own kgap/row gaps
     *  (plus the ~1560-unit centre console between the two halves) mean an
     *  ordinary glide stroke crosses key-less territory constantly. The old
     *  code deleted the pointer from [pointerKeys] the instant a sample
     *  landed off a key, and every LATER move's `cur < 0` guard then skipped
     *  glide accumulation entirely — even for samples back on a real letter
     *  key — so a stroke crossing so much as one inter-key gap died after
     *  its first letter and never fired. Reproduced here with an explicit
     *  move sample at the exact midpoint of the Q/W gap (see this test's own
     *  math: the midpoint of two adjacent same-row key CENTERS lands exactly
     *  at the midpoint of the gap between them under LandportGeometry's
     *  lx(col)=LP+col*(kw+KGAP) spacing) and a second sample over the centre
     *  suggestion strip (no key there at all) before continuing on to W/E.
     *
     *  glide-capture-robust — this used to assert the visited list was
     *  EXACTLY [q,w,e]. It no longer can, and the reason is the point of the
     *  newer fix: [NativeLandscapeKeyboardView.glideSample] now walks the
     *  segment BETWEEN two consecutive samples in sub-key steps, so a finger
     *  route really is followed rather than only sampled. This test teleports
     *  the pointer to the middle of the board and back, which as a physical
     *  finger movement genuinely crosses E/R/T on the way out and again on the
     *  way home — so those keys are now (correctly) recorded. What the
     *  regression is actually about is unchanged and still asserted: the
     *  stroke must survive the gap and the console, fire, and carry Q, W and E
     *  in that order. */
    @Test
    fun `a glide crossing the inter-key gap and the centre console still fires`() {
        val (view, listener) = buildView()
        val q = view.letterKeyCenterPxForTest('Q')!!
        val w = view.letterKeyCenterPxForTest('W')!!
        val e = view.letterKeyCenterPxForTest('E')!!
        val gapMidX = (q.x + w.x) / 2f
        val gapMidY = (q.y + w.y) / 2f
        val strip = view.stripRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, q.x, q.y, t0)
        move(view, gapMidX, gapMidY, t0 + 10)               // inside the ~10-unit inter-key gap — no key here
        move(view, strip.centerX(), strip.centerY(), t0 + 20) // over the centre console — no key here either
        move(view, w.x, w.y, t0 + 30)
        move(view, e.x, e.y, t0 + 40)
        up(view, e.x, e.y, t0 + 60)

        assertEquals("exactly one glide should have fired", 1, listener.glides.size)
        val visited = listener.glides.single()
        assertEquals("the stroke must start on the key it started on", "q", visited.first())
        var i = 0
        for (s in visited) if (i < 3 && s == listOf("q", "w", "e")[i]) i++
        assertEquals("expected q,w,e in order somewhere in $visited", 3, i)
    }

    /** A tap-and-release on a single key (never crosses a second key) never
     *  satisfies the deliberateness gate — it must fall through to an
     *  ordinary key press instead of firing a spurious glide. */
    @Test
    fun `a plain tap on one letter key does not fire onGlide`() {
        val (view, listener) = buildView()
        val q = view.letterKeyCenterPxForTest('Q')!!
        val t0 = SystemClock.uptimeMillis()
        down(view, q.x, q.y, t0)
        up(view, q.x, q.y, t0 + 20)

        assertTrue(listener.glides.isEmpty())
        // Shift now starts OFF (it used to start ON and stay there — the "landscape is
        // caps-only" bug), and buildView() never runs onFieldStart: so a plain tap is "q".
        assertEquals(listOf("q"), listener.chars)
    }

    /** glide_across!="glide" must disable capture entirely — the landport
     *  twin of NativeKeyboardView's own `swipe_across` gate
     *  (KbConfig.kt:399). */
    @Test
    fun `glide disabled via swipe_across pref never fires onGlide`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console")
            .putInt("longpress_ms", 400).putString("swipe_across", "off").apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        val q = view.letterKeyCenterPxForTest('Q')!!
        val w = view.letterKeyCenterPxForTest('W')!!
        val e = view.letterKeyCenterPxForTest('E')!!
        val t0 = SystemClock.uptimeMillis()
        down(view, q.x, q.y, t0)
        move(view, w.x, w.y, t0 + 20)
        move(view, e.x, e.y, t0 + 40)
        up(view, e.x, e.y, t0 + 60)

        assertTrue(listener.glides.isEmpty())
    }

    // ─────────────────────────────────────────────────────────────────────
    // item2/item15 — landport's own copy of fixLoneI, same atomic-call fix
    // as portrait's (NativeKeyboardViewTest). commit() now runs it for every
    // word-closing character like portrait's does (space, punctuation, digit —
    // see the "lone i" tests below); the ENTER branch calls it directly, and
    // this first test closes the lone "i" with ENTER.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `a lone i closed by ENTER is fixed via one atomic onFixLoneI call`() {
        val (view, listener) = buildView()
        view.commitForTest("i", breaksWord = false)
        view.fireEnterForTest()

        assertEquals(1, listener.fixLoneICalls)
        assertEquals(listOf("i"), listener.chars)
        assertEquals(listOf("I" to "\n"), listener.finalisedWords)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item5 — field-focus auto-cap resync + suggestion-accept tail/shift
    // rebuild, landport twins of NativeKeyboardViewTest's own coverage.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `field start with real content mid-sentence leaves shift off`() {
        val (view, _) = buildView()
        view.onFieldStart("Hello wor")

        assertFalse(view.shiftOnForTest)
    }

    @Test
    fun `field start with real content ending a sentence arms shift on`() {
        val (view, _) = buildView()
        view.onFieldStart("Hello there. ")

        assertTrue(view.shiftOnForTest)
    }

    @Test
    fun `accepting a suggestion mid-sentence reports the real word, not a bare space`() {
        val (view, listener) = buildView()
        "wor".forEach { view.commitForTest(it.toString(), false) }
        view.acceptSuggestionForTest("world")

        assertEquals(listOf("world" to "wor"), listener.suggestionsPicked)
        assertFalse(view.shiftOnForTest)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item85 — "Key Height" must resize the landport board, not just
    // portrait's. LandportGeometryTest covers the formula itself; these
    // confirm the wiring end-to-end: applyPrefs reads `key_h` and onMeasure
    // reports a height derived from it (was a fixed `LandportLayout.LKH`
    // regardless of the pref before this fix).
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `key_h pref scales the measured board height`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console")
            .putInt("longpress_ms", 400).putFloat("key_h", 1.8f).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)

        // scale = contentWidth/LW = 1600/3200 = 0.5.
        val expectedKbh = LandportLayout.compute(LandportInput(landLayout = "console", keyH = 1.8f)).kbh
        assertEquals(Math.round(expectedKbh * 0.5f), view.measuredHeight)
        // Before item85 this always measured round(LandportLayout.LKH*0.5)=195
        // no matter what key_h was — assert the fixed board is now taller.
        assertTrue(
            "key_h=1.8 must measure taller than the pre-fix fixed 390-design-unit canvas",
            view.measuredHeight > Math.round(LandportLayout.LKH * 0.5f)
        )
    }

    @Test
    fun `key_h pref defaults to 1_2 (same default as portrait), not the neutral 1_0 baseline`() {
        val (view, _) = buildView()   // buildView() never sets key_h — exercises applyPrefs' own fallback
        val expectedKbh = LandportLayout.compute(LandportInput(landLayout = "console", keyH = 1.2f)).kbh
        assertEquals(Math.round(expectedKbh * 0.5f), view.measuredHeight)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Migration-completeness gap 3/8 — before this fix, this view had ZERO
    // references to layoutGeometry/custom_grid at all, so selecting "Custom
    // Grid" in Settings was a silent no-op in landscape too. These pin the
    // real applyPrefs()->rebuildKeys() wiring, not just KbConfig's/
    // LandportLayout's own pure helpers (already covered in KbConfigTest/
    // LandportGeometryTest).
    // ─────────────────────────────────────────────────────────────────────

    private fun buildLandscapeView(configurePrefs: (android.content.SharedPreferences.Editor) -> Unit = {}): NativeLandscapeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console")
            .putInt("longpress_ms", 400)
        configurePrefs(editor)
        editor.apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    @Test
    fun `layout_geometry=custom actually replaces landport's letters too, not a silent no-op`() {
        val staggered = buildLandscapeView()
        val staggeredQ = staggered.letterKeyCenterPxForTest('Q')!!

        // 2 rows x 13 cols, all 26 letters -- flat reading order is A..Z, so
        // 'A' (the grid's own first letter) now occupies the exact physical
        // slot QWERTY's 'Q' used to (row1, leftmost column), while 'Q' itself
        // (flat index 16) moves down into row2's cluster.
        val custom = buildLandscapeView {
            it.putString("layout_geometry", "custom")
                .putString("custom_grid", """["ABCDEFGHIJKLM","NOPQRSTUVWXYZ"]""")
        }
        val customA = custom.letterKeyCenterPxForTest('A')!!
        val customQ = custom.letterKeyCenterPxForTest('Q')!!

        assertEquals(staggeredQ.x, customA.x, 0.5f)
        assertEquals(staggeredQ.y, customA.y, 0.5f)
        assertTrue(
            "'Q' must have moved off its staggered row once a custom grid is active",
            kotlin.math.abs(staggeredQ.y - customQ.y) > 1f,
        )
    }

    @Test
    fun `layout_geometry=ortho leaves landport's letters exactly where staggered puts them`() {
        // Landport's split-canvas clusters are a fixed 10/9/7 hardware shape
        // that 'ortho' never flexes (only 'custom' does, via
        // KbConfig.flattenCustomGridForLandscape) -- see that class's own doc
        // and keyboard.html's landscapeLetterRows(), which returns the exact
        // same activeLayout() rows for 'staggered' and 'ortho' alike.
        val staggered = buildLandscapeView()
        val ortho = buildLandscapeView { it.putString("layout_geometry", "ortho") }

        val staggeredQ = staggered.letterKeyCenterPxForTest('Q')!!
        val orthoQ = ortho.letterKeyCenterPxForTest('Q')!!
        assertEquals(staggeredQ.x, orthoQ.x, 0.5f)
        assertEquals(staggeredQ.y, orthoQ.y, 0.5f)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Migration-completeness gap 7/8 — tp_click_mode was read nowhere on
    // native: the landscape trackpad's Left/Right Click buttons always fired
    // a plain [NativeKeyboardListener.onCursorClick], never the copy/paste
    // shortcut keyboard.html's own fireTp (keyboard.html:14936) sends when
    // the user picked "Copy / Paste" in Settings' "Click Buttons" section.
    // These pin the actual tap→listener-call wiring (RecordingListener
    // records WHICH method fired), not just that [tpClickMode] got read.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `default click-buttons behaviour is unchanged - a plain onCursorClick, not the shortcut`() {
        val view = buildLandscapeView()
        val listener = RecordingListener()
        view.listener = listener
        val left = view.clickLeftRectPxForTest()
        val right = view.clickRightRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, left.centerX(), left.centerY(), t0)
        up(view, left.centerX(), left.centerY(), t0)
        down(view, right.centerX(), right.centerY(), t0 + 10)
        up(view, right.centerX(), right.centerY(), t0 + 10)

        assertEquals(listOf(false, true), listener.cursorClicks)
        assertTrue(listener.cursorClickShortcuts.isEmpty())
    }

    @Test
    fun `tp_click_mode=shortcuts sends copy on Left Click and paste on Right Click, never a plain click`() {
        val view = buildLandscapeView { it.putString("tp_click_mode", "shortcuts") }
        val listener = RecordingListener()
        view.listener = listener
        val left = view.clickLeftRectPxForTest()
        val right = view.clickRightRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, left.centerX(), left.centerY(), t0)
        up(view, left.centerX(), left.centerY(), t0)
        down(view, right.centerX(), right.centerY(), t0 + 10)
        up(view, right.centerX(), right.centerY(), t0 + 10)

        // false (Left Click) -> copy, true (Right Click) -> paste, matching
        // keyboard.html's fireTp(secondary) => keyCombo(secondary?'v':'c').
        assertEquals(listOf(false, true), listener.cursorClickShortcuts)
        assertTrue(listener.cursorClicks.isEmpty())
    }

    @Test
    fun `tp_click_mode=mouse behaves exactly like the unset default`() {
        val view = buildLandscapeView { it.putString("tp_click_mode", "mouse") }
        val listener = RecordingListener()
        view.listener = listener
        val left = view.clickLeftRectPxForTest()
        val t0 = SystemClock.uptimeMillis()
        down(view, left.centerX(), left.centerY(), t0)
        up(view, left.centerX(), left.centerY(), t0)

        assertEquals(listOf(false), listener.cursorClicks)
        assertTrue(listener.cursorClickShortcuts.isEmpty())
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-8/item4 twin — landport never wired an
    // [NativeLandscapeKeyboardView.onCursorMovedExternally] equivalent at
    // all, so an external caret move (or ENTER) left the old prefix belief
    // absorbing keystrokes and stale candidates on the strip. See
    // NativeKeyboardViewTest's own `onCursorMovedExternally` coverage for
    // the portrait twin of both tests below.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `onCursorMovedExternally clears the stale prefix and strip`() {
        val (view, _) = buildView()
        "del".forEach { view.commitForTest(it.toString(), false) }
        view.setSuggestions(listOf("delay", "delete"))
        assertEquals("sanity: real taps produced a 'del' prefix", "del", view.currentPrefix())
        assertTrue("sanity: the mid-typed word produced candidates", view.suggestionsForTest.isNotEmpty())

        view.onCursorMovedExternally("new text before caret ")

        assertEquals("", view.currentPrefix())
        assertTrue(
            "the stale 'del' candidates must not still be on screen after an external caret move",
            view.suggestionsForTest.isEmpty(),
        )
    }

    @Test
    fun `ENTER clears stale candidates left on the strip`() {
        val (view, _) = buildView()
        "del".forEach { view.commitForTest(it.toString(), false) }
        view.setSuggestions(listOf("delay", "delete"))

        view.fireEnterForTest()

        assertEquals("", view.currentPrefix())
        assertTrue(
            "ENTER must drop stale candidates the same way setWordState/" +
                "onCursorMovedExternally do",
            view.suggestionsForTest.isEmpty(),
        )
    }
}
