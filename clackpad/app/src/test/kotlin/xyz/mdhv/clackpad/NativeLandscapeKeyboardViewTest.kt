package xyz.mdhv.clackpad

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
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
        override fun onWordFinalised(word: String, breaker: String) { finalisedWords.add(word to breaker) }
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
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
     *  suggestion strip (no key there at all) before continuing on to W/E. */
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

        assertEquals(listOf(listOf("q", "w", "e")), listener.glides)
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
        assertEquals(listOf("Q"), listener.chars)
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
}
