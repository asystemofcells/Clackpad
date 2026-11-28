package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Behavioural (non-render) coverage for [NativeKeyboardView]'s [commit]-path
 * bookkeeping, driven through [NativeKeyboardView.commitForTest] — the same
 * seam-by-convention [NativeLandscapeKeyboardViewTest] already uses for its
 * landport twin. This file is currently just the autospacecomma-not-ported
 * regression; portrait's own commit() otherwise has no behavioural JVM
 * coverage (only the gated skin-parity render tests exercise it visually).
 *
 * item3/item6/item14 — `qualifiers = "w1637dp-h3000dp-mdpi"` matches
 * [NativeKeyboardViewRenderTest]'s own device profile: a real touch-dispatch
 * test needs [NativeKeyboardView.relayout]'s `scale` to come out to exactly 1
 * (a tall-enough screen that the ~58%-of-height board-shrink clamp in
 * `updateGeometry` never kicks in — Robolectric's own default test device is
 * short enough that it otherwise does, silently breaking the "screen-px ==
 * DESIGN units" assumption every touch-driven test below relies on).
 * `@GraphicsMode(NATIVE)` is the same fix [NativeEditOverlayTest] already
 * needed for the same reason (see that class's own doc): Robolectric's
 * LEGACY paint shadow doesn't implement real text measurement, which would
 * make [NativeKeyboardView.suggestionCenterXForTest]'s centring assertions
 * below pass or fail for the wrong reason.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        var backspaces = 0
        var fixLoneICalls = 0
        val finalisedWords = mutableListOf<Pair<String, String>>()
        val suggestionsPicked = mutableListOf<Pair<String, String>>()
        // item3/item3b/item3c — records every real glide commit, so a test
        // can tell a stray alt-char timer fire apart from a genuine decode.
        val glides = mutableListOf<List<String>>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() { backspaces++ }
        // item2/item15 — overridden (rather than left on the interface's
        // default onBackspace()+onChar("I") composition) so a test can tell
        // the correction went through this ONE atomic call, never through
        // [onChar] or [onBackspace] individually — see this class's own
        // regression test below.
        override fun onFixLoneI() { fixLoneICalls++ }
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { suggestionsPicked.add(word to replacing) }
        override fun onWordFinalised(word: String, breaker: String) { finalisedWords.add(word to breaker) }
        // round-8/item4 — recorded (not just a no-op) so a test can confirm
        // a caret-move/Enter reset actually asked the host for fresh
        // next-word predictions, not merely that [prefix] went blank.
        val prefixChanges = mutableListOf<String>()
        override fun onPrefixChanged(prefix: String) { prefixChanges.add(prefix) }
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
    }

    /** [configurePrefs] lets a test override a default pref (e.g. disabling
     *  glide) before the view reads it — most callers don't need it. */
    private fun buildView(configurePrefs: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit().clear()
        configurePrefs(editor)
        editor.apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        return view to listener
    }

    /** item3/item3b/item3c — a real [MotionEvent] sequence needs the view's
     *  own key rects ([NativeKeyboardView.rebuildKeys], gated on `width > 0`
     *  — see [NativeKeyboardView.relayout]'s own doc), which [buildView]
     *  alone never triggers. 1637px matches the fixed KBW design canvas
     *  ([PortraitLayout.KBW]), so `scale` comes out to exactly 1 and
     *  `xOffset` to 0 (same setup [NativeKeyboardViewRenderTest]'s own
     *  scrolled-drag capture relies on) — real screen-px MotionEvent
     *  coordinates then equal this view's DESIGN units directly, so a test
     *  can target [NativeKeyboardView.letterKeyRectForTest]'s rects with no
     *  extra conversion. */
    private fun layoutView(view: View, widthPx: Int = 1637) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun down(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }
    private fun move(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    }
    private fun up(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    /** autospacecomma-not-ported: keyboard.html's autoSpaceComma (:9088-9092)
     *  auto-inserts a trailing space right after a comma commits (the
     *  isPunc branch, :9964) — "one,two" becomes "one, two" without
     *  reaching for the spacebar. This board's port had no equivalent. */
    @Test
    fun `a comma auto-inserts a trailing space`() {
        val (view, listener) = buildView()
        "one".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.commitForTest(",", breaksWord = true)
        "two".forEach { view.commitForTest(it.toString(), breaksWord = false) }

        assertEquals(listOf("o", "n", "e", ",", " ", "t", "w", "o"), listener.chars)
    }

    /** keyboard.html adds the auto-space after EVERY literal comma commit,
     *  including back-to-back commas — its own `typedBuffer.endsWith(', ')`
     *  guard can never actually match right after appending a single ','
     *  (the just-appended char is always ',' itself, never the trailing
     *  space the guard checks for), so two commas in a row get two spaces,
     *  not one. Pinning that (odd but faithful) parity rather than a
     *  plausible-sounding dedupe this port must NOT invent. */
    @Test
    fun `back-to-back commas each get their own trailing space`() {
        val (view, listener) = buildView()
        view.commitForTest(",", breaksWord = true)
        view.commitForTest(",", breaksWord = true)

        assertEquals(listOf(",", " ", ",", " "), listener.chars)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item2/item15 — fixLoneI as ONE atomic host call, never a separate
    // onBackspace()+onChar("I") pair (the old shape that let the very next
    // keystroke's own edit interleave with it on the real host).
    // ─────────────────────────────────────────────────────────────────────

    /** A lone "i" closed by a space must go through [NativeKeyboardListener.
     *  onFixLoneI] exactly once — never through [NativeKeyboardListener.onChar]
     *  (which would mean the "I" itself, on the real host, could still race
     *  the very next character's own commit) and never through a bare
     *  [NativeKeyboardListener.onBackspace] call either. The word mirror
     *  ([onWordFinalised]'s own [word] argument) must also report the
     *  corrected "I", not the stale lowercase "i". */
    @Test
    fun `a lone i closed by space is fixed via one atomic onFixLoneI call`() {
        val (view, listener) = buildView()
        view.commitForTest("i", breaksWord = false)
        view.commitForTest(" ", breaksWord = true)

        assertEquals(1, listener.fixLoneICalls)
        assertEquals(0, listener.backspaces)
        // Only the literal keystrokes go through onChar — "I" is never one of
        // them, since the correction is [onFixLoneI]'s job now, not onChar's.
        assertEquals(listOf("i", " "), listener.chars)
        assertEquals(listOf("I" to " "), listener.finalisedWords)
    }

    /** Same fix, closed by punctuation instead of a space — every breaksWord
     *  call site must route through the same atomic path. */
    @Test
    fun `a lone i closed by punctuation is also fixed atomically`() {
        val (view, listener) = buildView()
        view.commitForTest("i", breaksWord = false)
        view.commitForTest(".", breaksWord = true)

        assertEquals(1, listener.fixLoneICalls)
        assertEquals(listOf("I" to "."), listener.finalisedWords)
    }

    /** A word that merely CONTAINS "i" (not a lone "i" word) must never
     *  trigger the correction — the existing `prefix != "i"` guard, pinned
     *  so a future change to the new atomic call site can't accidentally
     *  widen it. */
    @Test
    fun `a word longer than a lone i is never corrected`() {
        val (view, listener) = buildView()
        "hi".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.commitForTest(" ", breaksWord = true)

        assertEquals(0, listener.fixLoneICalls)
        assertEquals(listOf("hi" to " "), listener.finalisedWords)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item5 — field-focus auto-cap must resync from the REAL field content,
    // not always assume a blank/sentence-start field.
    // ─────────────────────────────────────────────────────────────────────

    // These three used to pin the pref-only seeding (the autocap pref + sentenceStartArmed(tail), nothing
    // about the FIELD). The seed now also reads the field's own capitalisation request ([FieldCaps]), so
    // each names the request it runs under - a field that asked for sentence capitals. The no-argument
    // call keeps the sentence default (a board never told its field's request: the Settings preview),
    // which the fourth pins.
    private val sentences = android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    private val words = android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
    private val characters = android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS

    /** A genuinely blank field (or one whose content can't be read — a
     *  password box) that asked for sentence capitals must keep today's
     *  arm-on-blank default. */
    @Test
    fun `field start with no real content arms shift on, same as before`() {
        val (view, _) = buildView()
        view.onFieldStart("", sentences)

        assertTrue(view.shiftArmedForTest)
    }

    /** A board never told its field's request (the no-arg call: the Settings preview, older callers)
     *  assumes sentence capitals, exactly the behaviour before the field's request was read. */
    @Test
    fun `field start with no request given assumes sentence capitals`() {
        val (view, _) = buildView()
        view.onFieldStart()
        assertTrue(view.shiftArmedForTest)
        view.onFieldStart("Hello wor")
        assertFalse(view.shiftArmedForTest)
        view.onFieldStart("Hello there. ")
        assertTrue(view.shiftArmedForTest)
    }

    /** A field reused with existing text ending a sentence must still arm
     *  shift ON — mirrors keyboard.html's own `resetForNewField()` resync. */
    @Test
    fun `field start with real content ending a sentence arms shift on`() {
        val (view, _) = buildView()
        view.onFieldStart("Hello there. ", sentences)

        assertTrue(view.shiftArmedForTest)
    }

    /** item5's actual regression: a field reused with the cursor mid-sentence
     *  (resuming a draft, tapping back into an existing comment) must NOT be
     *  treated as blank and auto-capitalised. */
    @Test
    fun `field start with real content mid-sentence leaves shift off`() {
        val (view, _) = buildView()
        view.onFieldStart("Hello wor", sentences)

        assertFalse(view.shiftArmedForTest)
    }

    // The FIELD's own request decides (the "Weff" bug): a search box / URL / e-mail / password field, or
    // any field whose app set no CAP_* flag, types lower-case from its first letter.

    @Test
    fun `a field that asked for no capitals starts with shift off, blank or not`() {
        val (view, listener) = buildView()
        for (before in listOf("", "Hello there. ", "Hello wor", "x\n")) {
            view.onFieldStart(before, 0)
            assertFalse("\"$before\"", view.shiftArmedForTest)
        }
        view.onFieldStart("", 0)
        "weff".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        assertEquals("weff", listener.chars.joinToString(""))
    }

    @Test
    fun `a field that asked for no capitals is not re-armed by a full stop, a newline or a backspace`() {
        val (view, _) = buildView()
        view.onFieldStart("", 0)
        "hi. ".forEach { view.commitForTest(it.toString(), breaksWord = it == ' ' || it == '.') }
        assertFalse(view.shiftArmedForTest)
        view.commitForTest("\n", breaksWord = true)
        assertFalse(view.shiftArmedForTest)
        view.backspaceForTest(); view.backspaceForTest()
        assertFalse(view.shiftArmedForTest)
    }

    @Test
    fun `cap words arms at every word start and cap characters before every letter`() {
        val (view, _) = buildView()
        view.onFieldStart("", words)
        assertTrue(view.shiftArmedForTest)
        view.commitForTest("a", breaksWord = false)
        assertFalse(view.shiftArmedForTest)
        view.commitForTest(" ", breaksWord = true)
        assertTrue("a word start", view.shiftArmedForTest)

        view.onFieldStart("big", words)
        assertFalse("mid-word", view.shiftArmedForTest)
        view.onFieldStart("big ", words)
        assertTrue(view.shiftArmedForTest)

        view.onFieldStart("ab", characters)
        assertTrue("cap characters arms even mid-word", view.shiftArmedForTest)
        view.commitForTest("c", breaksWord = false)
        assertTrue("and is re-armed by the letter it just spent", view.shiftArmedForTest)
    }

    @Test
    fun `a request of none skips the lone-i fix, a request for capitals keeps it`() {
        val (none, noneListener) = buildView()
        none.onFieldStart("", 0)
        none.commitForTest("i", breaksWord = false)
        none.commitForTest(" ", breaksWord = true)
        assertEquals(0, noneListener.fixLoneICalls)

        val (asked, askedListener) = buildView()
        asked.onFieldStart("", sentences)
        asked.commitForTest("i", breaksWord = false)
        asked.commitForTest(" ", breaksWord = true)
        assertEquals(1, askedListener.fixLoneICalls)
    }

    @Test
    fun `a caps lock does not survive into a new field`() {
        val (view, _) = buildView()
        view.onFieldStart("", 0)
        val m = NativeKeyboardView::class.java.getDeclaredMethod("handleFunctionToken", String::class.java)
        m.isAccessible = true
        m.invoke(view, "shift"); m.invoke(view, "shift")   // two quick taps: caps lock
        assertTrue(view.shiftArmedForTest)
        view.onFieldStart("see you", 0)
        assertFalse(view.shiftArmedForTest)
    }

    // ─────────────────────────────────────────────────────────────────────
    // bug(5) — an ordinary backspace must re-arm auto-cap from the
    // shrunken tail, exactly like keyboard.html's own doDeleteBack
    // (assets/keyboard.html:9308-9314) does after every delete, not just
    // after a field-focus resync.
    // ─────────────────────────────────────────────────────────────────────

    /** The user's own repro: type "Hey" (arms shift on first, so "H" lands
     *  capitalised), delete all the way back to an empty field, then type
     *  again — the next letter must capitalise, not commit lowercase. */
    @Test
    fun `deleting back to an empty field re-arms auto-cap for the next letter`() {
        val (view, listener) = buildView()
        view.onFieldStart()
        "Hey".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        assertFalse("mid-word must leave shift off", view.shiftArmedForTest)

        repeat(3) { view.backspaceForTest() }

        assertEquals(3, listener.backspaces)
        assertTrue("an empty field must re-arm shift", view.shiftArmedForTest)
    }

    /** Deleting back to a live sentence-end ("Hi. |" -> "Hi.|") must also
     *  re-arm shift, not just the empty-field case. */
    @Test
    fun `deleting back to right after sentence punctuation also re-arms auto-cap`() {
        val (view, _) = buildView()
        view.onFieldStart()
        "Hi. ".forEach { view.commitForTest(it.toString(), breaksWord = it == ' ') }
        assertTrue(view.shiftArmedForTest)
        view.commitForTest("a", breaksWord = false)
        assertFalse("typing the next letter must spend the armed shift", view.shiftArmedForTest)

        view.backspaceForTest()

        assertTrue("back to right after \"Hi. \" must re-arm shift", view.shiftArmedForTest)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item5 — suggestion-accept must rebuild the tail/shift mirrors from the
    // REAL accepted word, not a hardcoded " "/SHIFT_OFF that discarded it.
    // ─────────────────────────────────────────────────────────────────────

    /** Accepting a suggestion that does NOT end a sentence must leave shift
     *  off and must commit "$word " (the actual accepted word), matching
     *  what [NativeKeyboardListener.onSuggestionPicked] tells the host to
     *  commit verbatim. */
    @Test
    fun `accepting a suggestion mid-sentence leaves shift off and reports the real word`() {
        val (view, listener) = buildView()
        "wor".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.acceptSuggestionForTest("world")

        assertEquals(listOf("world" to "wor"), listener.suggestionsPicked)
        assertFalse(view.shiftArmedForTest)
    }

    /** Accepting a suggestion that itself completes a sentence-ending word
     *  must arm shift ON for the NEXT word, exactly like typing it out by
     *  hand followed by ". " would (autoCapFromTail derives this from the
     *  rebuilt tail, not a hardcoded false). */
    @Test
    fun `accepting a suggestion then typing a period arms shift for the next sentence`() {
        val (view, _) = buildView()
        "et".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.acceptSuggestionForTest("etc")
        view.commitForTest(".", breaksWord = true)
        view.commitForTest(" ", breaksWord = true)

        assertTrue(view.shiftArmedForTest)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item3/item3b/item3c — glide typing: a stray alt-char timer firing
    // mid-glide, glide capture leaking into the symbol layer, and a failed
    // glide attempt typing whatever key the finger happened to release over.
    // ─────────────────────────────────────────────────────────────────────

    /** item3 — the realistic shape of the bug: the alt-hold timer, re-armed
     *  on the SECOND key of a glide after the finger slides off the first,
     *  must not fire once the stroke has visibly become a real glide (2+
     *  distinct letter keys visited — this class's own equivalent of
     *  keyboard.html's `glideActive`, keyboard.html:14797). Before this
     *  guard, a glide whose finger crossed into 'w' within [longPressMs] of
     *  landing on 'q' would still see the re-armed timer fire on 'w' and
     *  inject its alt digit "2" into the field mid-swipe, on top of
     *  whatever the glide itself later committed at release.
     *
     *  NOTE on coverage: this guard reads [glideVisited] AT FIRE TIME, so it
     *  only helps once a second key has actually been crossed before the
     *  pending timer runs — exactly the case exercised here. A stroke that
     *  holds dead still on the FIRST key for the entire [longPressMs] window
     *  (zero movement at all until after the timer already fired) is a
     *  narrower race this one-line, targeted fix does not close — doing so
     *  would mean restructuring every hold-timer in this class to defer its
     *  effect to release time like keyboard.html's held/altArm-then-fire()
     *  does, which is out of scope here (see the investigation's own
     *  openQuestions). */
    @Test
    fun `a glide that has visited 2+ keys suppresses the alt-hold timer instead of typing a stray character`() {
        val (view, listener) = buildView()
        layoutView(view)
        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val e = view.letterKeyRectForTest('e')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        // Cross into 'w' almost immediately — well before longPressMs — so
        // the hold timer re-arms on 'w' with glideVisited already ["q","w"].
        move(view, w.left + 2f, w.centerY(), t0 + 20)
        // Advance real + Robolectric time past the (re-armed) hold threshold.
        SystemClock.setCurrentTimeMillis(t0 + 20 + 500)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        // Finish the stroke as a real, deliberate glide (3 keys) and release.
        move(view, e.centerX(), e.centerY(), t0 + 540)
        up(view, e.centerX(), e.centerY(), t0 + 560)

        assertTrue("expected a real glide commit, got none", listener.glides.isNotEmpty())
        assertFalse("'w's alt digit must never be typed mid-glide", listener.chars.contains("2"))
        assertFalse("'q's alt digit must never be typed mid-glide", listener.chars.contains("1"))
    }

    /** item3's own regression guard: a plain long press that never leaves
     *  the starting key's bounds (a real tap-and-hold, not a glide) must
     *  keep working exactly as before this fix — [glideVisited] never
     *  reaches 2, so the guard never trips and the alt digit still types at
     *  [longPressMs]. Pins [NativeKeyboardView.armHolds]/[NativeKeyboardView.
     *  altFor] untouched, per the fix's own "do not touch" scope. */
    @Test
    fun `a stationary long press on one key still types its alt character`() {
        val (view, listener) = buildView()
        layoutView(view)
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        SystemClock.setCurrentTimeMillis(t0 + 500)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        up(view, q.centerX(), q.centerY(), t0 + 500)

        assertTrue("expected 'q's alt digit \"1\" to type on a stationary hold", listener.chars.contains("1"))
    }

    /** The fixSpec's own second regression case: with glide disabled
     *  outright, [NativeKeyboardView] never arms `glidePointerId` at all (it
     *  stays -1 for the whole gesture), so the guard's `id == glidePointerId`
     *  check is always false regardless of how many keys are crossed — the
     *  alt digit must still type exactly as it did before this fix existed. */
    @Test
    fun `with glide disabled a long press still types its alt character even after crossing keys`() {
        val (view, listener) = buildView { it.putString("swipe_across", "off") }
        layoutView(view)
        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        move(view, w.centerX(), w.centerY(), t0 + 20)
        SystemClock.setCurrentTimeMillis(t0 + 20 + 500)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        up(view, w.centerX(), w.centerY(), t0 + 20 + 500)

        assertTrue("expected 'w's alt digit \"2\" to type", listener.chars.contains("2"))
        assertTrue(listener.glides.isEmpty())
    }

    /** item3b — the symbol/number layer reuses the SAME [PortraitKeyPlan.
     *  Kind.LETTER] slots (only the glyph repaints — [PortraitKeyPlan.plan]
     *  never conditions `Kind` on which `rows` it was given), so a drag
     *  across it must never arm the glide: doing so would let it try to
     *  spell an English word out of digit/symbol taps instead of doing
     *  nothing, exactly like keyboard.html's own `keyMode==='letters'` gate
     *  on glide capture (keyboard.html:14784). */
    @Test
    fun `gliding across the symbol layer never arms a glide`() {
        val (view, listener) = buildView()
        layoutView(view)
        // Grab row1's first two slot rects while still in letters mode — the
        // physical grid position is identical in both modes; only the glyph
        // painted on top (and [NativeKeyboardView] baseChar's label) changes.
        val slot0 = view.letterKeyRectForTest('q')!!
        val slot1 = view.letterKeyRectForTest('w')!!
        view.setSymLayerForTest(true)
        val t0 = 1_000L
        down(view, slot0.centerX(), slot0.centerY(), t0)
        move(view, slot1.centerX(), slot1.centerY(), t0 + 20)
        up(view, slot1.centerX(), slot1.centerY(), t0 + 40)

        assertTrue("a symbol-layer drag must never decode a glide", listener.glides.isEmpty())
    }

    /** item3c — a short 2-key glide that fails [NativeKeyboardView]'s OWN
     *  release-time deliberateness gate (too little travel, exactly 2 keys
     *  visited — below both `len>=keyW*0.9` and `visited.size>=3`) must type
     *  NOTHING on release, matching keyboard.html's touchend (the ordinary
     *  tap path is only ever reached once `glideActive` reads false,
     *  :10237) — not whatever key the finger happens to be released over. */
    @Test
    fun `a short two-key glide that fails the deliberateness gate types nothing`() {
        val (view, listener) = buildView()
        layoutView(view)
        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        // Barely cross into 'w' — just past its left edge, nowhere near a
        // full key-width of travel, and only 2 keys visited total.
        move(view, w.left + 2f, q.centerY(), t0 + 20)
        up(view, w.left + 2f, q.centerY(), t0 + 40)

        assertTrue("no glide should have been decoded", listener.glides.isEmpty())
        assertTrue("no ordinary key tap should have fired either", listener.chars.isEmpty())
    }

    // ─────────────────────────────────────────────────────────────────────
    // item6/item14 — the suggestion strip: centring the primary candidate
    // (and giving it real room to drag both ways) once content overflows,
    // plus the new [typed-word-verbatim, best-suggestion, ...] arrangement.
    // ─────────────────────────────────────────────────────────────────────

    /** item14 — the user's own as-typed word is prepended ahead of the real
     *  best suggestion, and [NativeKeyboardView.primarySuggIndexForTest]
     *  tracks the REAL best suggestion (index 1), not the verbatim word at
     *  index 0.
     *
     *  round-5/item5 UPDATE — what is anchored at the centre CHANGED: it is
     *  now the DIVIDER between the two ("typed word left of the divider,
     *  most-suggested word right of it"). round-8/item3 UPDATE: it lands on
     *  the BOARD's own true centre ([PortraitLayout.KBW]/2), not the
     *  candidate viewport's — an earlier round anchored on the viewport
     *  (narrowed from the left by the pinned Define/Similar block), which
     *  visibly dragged the divider right of the board's real middle. This
     *  pins that corrected contract: the divider lands on the board centre,
     *  "the" sits entirely left of it and "there" entirely right of it. */
    @Test
    fun `the typed word is prepended verbatim and the divider lands on the board's true centre`() {
        val (view, _) = buildView()
        "the".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("there", "then", "these"))

        assertEquals(listOf("the", "there", "then", "these"), view.suggestionsForTest)
        assertEquals(1, view.primarySuggIndexForTest)
        val divider = view.stripDividerXForTest!!
        assertTrue(
            "expected the divider at the board's true centre ~${PortraitLayout.KBW / 2f}, got $divider",
            kotlin.math.abs(divider - PortraitLayout.KBW / 2f) < 1f
        )
        val typed = view.suggestionCenterXForTest(0)!!
        val best = view.suggestionCenterXForTest(1)!!
        assertTrue("the typed word must sit LEFT of the divider (got $typed vs $divider)", typed < divider)
        assertTrue("the best suggestion must sit RIGHT of the divider (got $best vs $divider)", best > divider)
    }

    /**
     * R10-1 — round-8/item3 moved [NativeKeyboardView]'s dock-magnify FOCUS
     * onto the divider itself (see [stripMagFocusX]'s own doc), which made
     * index 0 (the typed word) and index 1 (the best suggestion) — the two
     * items the divider always sits directly between — the ones nearest
     * that focus. keyboard.html's own magnify scale pivots each item on its
     * OWN centre, correct for a divider-less strip but not this one: a long
     * best suggestion ("trackpad") scaled up around its own centre grows
     * across the divider into the typed word's half, which is the exact
     * on-device report this pins ("trackpad" rendered visibly LEFT of the
     * divider). [magnifyPivotXForTest] must instead land on each item's
     * divider-FACING edge — never past the divider itself — rather than its
     * geometric centre, so scaling can only ever grow it deeper into its
     * OWN half.
     */
    @Test
    fun `the magnify pivot for the typed word and best suggestion never crosses the divider`() {
        val (view, _) = buildView()
        "tr".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("trackpad", "trained", "tracked"))

        val divider = view.stripDividerXForTest!!
        val typedCenter = view.suggestionCenterXForTest(0)!!
        val bestCenter = view.suggestionCenterXForTest(1)!!
        val typedPivot = view.magnifyPivotXForTest(0)!!
        val bestPivot = view.magnifyPivotXForTest(1)!!

        assertTrue(
            "the typed word's pivot must sit AT OR LEFT of the divider (got $typedPivot vs $divider)",
            typedPivot <= divider,
        )
        assertTrue(
            "the best suggestion's pivot must sit AT OR RIGHT of the divider (got $bestPivot vs $divider)",
            bestPivot >= divider,
        )
        assertTrue(
            "the typed word's pivot must have moved off its own centre onto its divider-facing edge",
            typedPivot != typedCenter,
        )
        assertTrue(
            "the best suggestion's pivot must have moved off its own centre onto its divider-facing edge",
            bestPivot != bestCenter,
        )
    }

    /** R10-1 twin of the above — the REST state (nothing typed, no divider
     *  at all — see [stripDividerXForTest]) has no boundary any item could
     *  cross, so [magnifyPivotXForTest] must fall back to the plain
     *  geometric-centre pivot keyboard.html itself uses, unchanged. */
    @Test
    fun `the magnify pivot falls back to the item's own centre when there is no divider to respect`() {
        val (view, _) = buildView()
        view.setSuggestions(listOf("i", "the", "a"))

        assertNull("sanity: the REST state has no divider", view.stripDividerXForTest)
        val center = view.suggestionCenterXForTest(0)!!
        val pivot = view.magnifyPivotXForTest(0)!!
        assertEquals(center, pivot, 0.01f)
    }

    /** Showing the identical word twice, adjacent, would be redundant — the
     *  fixSpec's own resolved openQuestion: when the top suggestion already
     *  IS the typed word (case-insensitively), skip the prepend and treat
     *  index 0 as the primary, same as before item14. */
    @Test
    fun `a top suggestion matching the typed word is not duplicated`() {
        val (view, _) = buildView()
        "the".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("the", "then"))

        assertEquals(listOf("the", "then"), view.suggestionsForTest)
        assertEquals(0, view.primarySuggIndexForTest)
    }

    /** An unmatched word (no completions at all) still shows the user's own
     *  typed word, alone, as the primary — never an empty strip. */
    @Test
    fun `a typed word with no completions shows the verbatim word alone`() {
        val (view, _) = buildView()
        "xyz".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(emptyList())

        assertEquals(listOf("xyz"), view.suggestionsForTest)
        assertEquals(0, view.primarySuggIndexForTest)
    }

    /** The REST state (nothing typed yet) has no typed word to show — the
     *  starter list must pass through unchanged, primary at index 0 exactly
     *  like before item14. */
    @Test
    fun `the REST state never prepends a verbatim entry`() {
        val (view, _) = buildView()
        view.setSuggestions(listOf("i", "the", "a"))

        assertEquals(listOf("i", "the", "a"), view.suggestionsForTest)
        assertEquals(0, view.primarySuggIndexForTest)
    }

    /** item6's own regression: before the [updateSuggestionLayout] padding
     *  fix, the primary candidate was ALWAYS pinned at [stripDragRangeForTest]'s
     *  own upper bound (0f) — `primaryCenter` (near the very start of the
     *  unpadded content) demanded a large POSITIVE shift to reach true
     *  centre, which the clamp always capped at 0 — instead of landing at
     *  true physical centre. This is the exact repro from the
     *  investigation's own render capture (12 candidates, "the" first). */
    @Test
    fun `the primary suggestion centers instead of pinning at the strip's edge with many candidates`() {
        val (view, _) = buildView()
        view.setSuggestions(
            listOf("the", "there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though")
        )

        assertTrue("expected content to overflow the board (the actual bug only shows once it does)",
            view.stripDragRangeForTest.start < view.stripDragRangeForTest.endInclusive)
        // round-5/item5 — nothing was TYPED here, so there is no typed word to
        // put left of a divider and the strip must not draw one; the anchor
        // falls back to the best candidate's own centre, exactly as before.
        assertNull("the REST state must not claim a typed-vs-suggested split", view.stripDividerXForTest)
        val center = view.suggestionCenterXForTest(view.primarySuggIndexForTest)!!
        assertTrue(
            "expected the primary candidate centred at ~${PortraitLayout.KBW / 2f}, got $center " +
                "(rest was pinned at the drag range's own upper bound ${view.stripDragRangeForTest.endInclusive} before the fix)",
            kotlin.math.abs(center - PortraitLayout.KBW / 2f) < 1f
        )
    }

    /** Before item6's fix, rest was already pinned at the drag range's upper
     *  bound (0f), so dragging RIGHT from rest was a complete no-op (already
     *  clamped there) — only leftward drags ever moved anything. */
    @Test
    fun `the suggestion strip can now be dragged rightward from rest, not just leftward`() {
        val (view, _) = buildView()
        layoutView(view)
        view.setSuggestions(
            listOf("the", "there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though")
        )
        val restScroll = view.stripScrollXForTest

        val t0 = 1_000L
        down(view, 800f, 20f, t0)
        move(view, 1000f, 20f, t0 + 50)
        up(view, 1000f, 20f, t0 + 60)

        assertTrue("a rightward drag from rest must move the strip", view.stripScrollXForTest > restScroll)
    }

    /** The already-working direction, pinned as a regression guard now that
     *  the layout math changed underneath it. */
    @Test
    fun `the suggestion strip can still be dragged leftward to reveal later candidates`() {
        val (view, _) = buildView()
        layoutView(view)
        view.setSuggestions(
            listOf("the", "there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though")
        )
        val restScroll = view.stripScrollXForTest

        val t0 = 1_000L
        down(view, 800f, 20f, t0)
        move(view, 400f, 20f, t0 + 50)
        up(view, 400f, 20f, t0 + 60)

        assertTrue("a leftward drag must move the strip further left", view.stripScrollXForTest < restScroll)
    }

    /** item14's own hit-testing requirement: tapping the position the strip
     *  now visually centres (the reordered primary — the real best
     *  suggestion after the verbatim typed word, not whatever used to sit at
     *  index 0) must select THAT candidate. [suggAt]/[onStripUp] are
     *  index-based against the SAME (reordered) [suggestions] array
     *  [setSuggestions] actually built, so there is no separate display-order
     *  mapping to fall out of sync with. */
    @Test
    fun `tapping the visually-centered primary suggestion selects the actual best candidate`() {
        val (view, listener) = buildView()
        layoutView(view)
        "the".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("there", "then", "these"))

        assertEquals(listOf("the", "there", "then", "these"), view.suggestionsForTest)
        assertEquals(1, view.primarySuggIndexForTest)

        val cx = view.suggestionCenterXForTest(view.primarySuggIndexForTest)!!
        val t0 = 1_000L
        down(view, cx, 20f, t0)
        up(view, cx, 20f, t0 + 20)

        assertEquals(listOf("there" to "the"), listener.suggestionsPicked)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Migration-completeness gap 3/8 — "Custom Grid Geometry" was a complete
    // no-op on the real keyboard: NativeKeyboardView never distinguished a
    // third geometry at all, so selecting Custom Grid in Settings silently
    // fell back to plain staggered QWERTY. [PortraitKeyPlanTest] already
    // pins the pure layout math this exercises; this pins the actual
    // applyPrefs() -> rebuildKeys() wiring on the real view.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `layout_geometry=custom actually replaces the letters layer, not a silent no-op`() {
        val (staggeredView, _) = buildView()
        layoutView(staggeredView)
        val staggeredQ = staggeredView.letterKeyRectForTest('Q')!!

        val (customView, _) = buildView {
            it.putString("layout_geometry", "custom")
                .putString("custom_grid", """["ABCDEFGHIJKLM","NOPQRSTUVWXYZ"]""")
        }
        layoutView(customView)
        val customA = customView.letterKeyRectForTest('A')!!
        val customN = customView.letterKeyRectForTest('N')!!
        val customQ = customView.letterKeyRectForTest('Q')!!

        // 'A' (the grid's own row0/col0 letter) lands exactly where the
        // custom cell layout's top-left cell sits -- the SAME cell staggered
        // QWERTY's 'Q' occupies (both are row1's leftmost physical slot on
        // the shared col0/row1Y anchor), while 'Q' itself (grid row1, col3)
        // has moved down into row 1's cell band -- proof the whole letters
        // layer actually came from the grid, not from KeyLayouts.qwerty.
        assertEquals(staggeredQ.left, customA.left, 0.5f)
        assertEquals(staggeredQ.top, customA.top, 0.5f)
        assertTrue(
            "'Q' must have moved off its staggered position once a custom grid is active",
            customQ.left != customA.left || customQ.top != customA.top,
        )
        // 'N' is the grid's row1/col0 letter -- directly below 'A' (same
        // left edge, next row down), exactly the row-major cell grid the
        // custom geometry specifies.
        assertEquals(customA.left, customN.left, 0.5f)
        assertTrue(customN.top >= customA.bottom - 0.5f)
    }

    @Test
    fun `an invalid custom_grid pref falls back to plain staggered QWERTY, exactly like keyboard's activeGeometry()`() {
        val (view, _) = buildView {
            it.putString("layout_geometry", "custom").putString("custom_grid", "not valid json")
        }
        layoutView(view)
        val q = view.letterKeyRectForTest('Q')!!

        val (staggeredView, _) = buildView()
        layoutView(staggeredView)
        val staggeredQ = staggeredView.letterKeyRectForTest('Q')!!

        assertEquals(staggeredQ.left, q.left, 0.5f)
        assertEquals(staggeredQ.top, q.top, 0.5f)
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-8/item4 — the strip must never keep showing a half-typed word
    // once the caret has moved somewhere this view didn't cause.
    // ─────────────────────────────────────────────────────────────────────

    /** The report's own repro: mid-word edit, then the caret moves away (a
     *  tap elsewhere in the field, a hardware arrow key, the host app's own
     *  `setSelection` — all surfaced here as [NativeKeyboardView.
     *  onCursorMovedExternally], the native counterpart of
     *  [HorizKeebService.onUpdateSelection]'s WebView-only sync this round
     *  wires up for native mode too). The strip must drop "del" and its
     *  stale completions immediately, and ask for fresh next-word
     *  predictions for the new spot — never keep showing the old prefix. */
    @Test
    fun `onCursorMovedExternally clears the half-typed prefix and asks for fresh predictions`() {
        val (view, listener) = buildView()
        "del".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("delay", "delete", "delta"))
        assertEquals("del", view.prefixForTest)
        assertTrue("sanity: the mid-typed word actually produced candidates", view.suggestionsForTest.isNotEmpty())

        view.onCursorMovedExternally("Second paragraph. ")

        assertEquals("the caret moved away; nothing is being typed any more", "", view.prefixForTest)
        assertNull("no half-typed word left to draw a divider against", view.stripDividerXForTest)
        assertTrue(
            "the stale 'del' candidates must not still be on screen, not merely the prefix that named them",
            view.suggestionsForTest.isEmpty(),
        )
        assertEquals(
            "must have asked the host for fresh (empty-prefix ⇒ next-word) predictions",
            "", listener.prefixChanges.last(),
        )
        // Simulate the host's async predict reply landing — exactly what
        // HorizKeebService.onPrefixChanged's engine().candidates(...)
        // callback does — and confirm the strip is ready to show it rather
        // than staying stuck on the old word.
        view.setSuggestions(listOf("the", "a", "I"))
        assertEquals(listOf("the", "a", "I"), view.suggestionsForTest)
    }

    /** Even with NOTHING typed, an external caret move must still refresh
     *  predictions for the new spot — the context (what precedes the caret)
     *  may have changed completely even though [prefix] was already empty. */
    @Test
    fun `onCursorMovedExternally still refreshes predictions when nothing was typed`() {
        val (view, listener) = buildView()
        view.setSuggestions(listOf("i", "the", "a"))
        listener.prefixChanges.clear()

        view.onCursorMovedExternally("Somewhere else entirely. ")

        assertEquals("", view.prefixForTest)
        assertEquals(listOf(""), listener.prefixChanges)
    }

    /** R8-6/7/8 — regression guard for the number row having no key plan at
     *  all ([PortraitKeyPlan] built no [PortraitKeyPlan.Kind.SYM] slots, so
     *  the reserved band above QWERTY rendered as an unresponsive empty
     *  strip). A plain tap on the "5" key must commit "5", exactly like
     *  keyboard.html's isSym branch with `forceUpper` false. */
    @Test
    fun `tapping 5 in the number row commits 5`() {
        val (view, listener) = buildView { it.putBoolean("sym_row", true) }
        layoutView(view)
        val five = view.keySlotRectForTest(PortraitKeyPlan.Kind.SYM, "5")
        assertNotNull("expected a SYM slot for \"5\" when sym_row is on", five)
        val t0 = 1_000L
        down(view, five!!.centerX(), five.centerY(), t0)
        up(view, five.centerX(), five.centerY(), t0 + 40)

        assertEquals(listOf("5"), listener.chars)
    }

    /** adaptive-row-punctuation-preset — [NativeKeyboardView.setInputMode]
     *  must rebuild the key set when the adaptive row is on, and the row
     *  must show the "numeric" preset's own characters (ADP_NUM's first
     *  entry, "1"), not the punctuation fallback — same commit path
     *  [tapping 5 in the number row commits 5] already exercises for SYM. */
    @Test
    fun `setInputMode numeric rebuilds the adaptive row and tapping its first key commits 1`() {
        val (view, listener) = buildView { it.putBoolean("adaptive_row", true) }
        layoutView(view)
        // Before setInputMode: default mode ("letters") shows the punctuation
        // fallback, whose first entry is "," not "1".
        val before = view.keySlotRectForTest(PortraitKeyPlan.Kind.ADAPTIVE, "1")
        assertNull("\"1\" should not be on the adaptive row before setInputMode(\"numeric\")", before)

        view.setInputMode("numeric")
        val one = view.keySlotRectForTest(PortraitKeyPlan.Kind.ADAPTIVE, "1")
        assertNotNull("expected an ADAPTIVE slot for \"1\" after setInputMode(\"numeric\")", one)
        val t0 = 1_000L
        down(view, one!!.centerX(), one.centerY(), t0)
        up(view, one.centerX(), one.centerY(), t0 + 40)

        assertEquals(listOf("1"), listener.chars)
    }

    // ── R8-10 (katli/diamond lattice) — hit-testing ────────────────────────

    private fun buildKatliView(): Pair<NativeKeyboardView, RecordingListener> {
        val (view, listener) = buildView { it.putString("key_style", "katli") }
        layoutView(view)
        return view to listener
    }

    @Test
    fun `tapping the centre of 5 on the diamond lattice commits 5`() {
        val (view, listener) = buildKatliView()
        val five = view.keySlotRectForTest(PortraitKeyPlan.Kind.PUNC, "5")
        assertNotNull("expected a PUNC diamond slot for \"5\"", five)
        val t0 = 1_000L
        down(view, five!!.centerX(), five.centerY(), t0)
        up(view, five.centerX(), five.centerY(), t0 + 40)

        assertEquals(listOf("5"), listener.chars)
    }

    @Test
    fun `tapping the centre of G on the diamond lattice commits lowercase g`() {
        val (view, listener) = buildKatliView()
        val g = view.letterKeyRectForTest('g')!!
        val t0 = 1_000L
        down(view, g.centerX(), g.centerY(), t0)
        up(view, g.centerX(), g.centerY(), t0 + 40)

        assertEquals(listOf("g"), listener.chars)
    }

    @Test
    fun `tapping a corner of G's bounding box outside its diamond does not hit G`() {
        val (view, listener) = buildKatliView()
        val g = view.letterKeyRectForTest('g')!!
        // A point just inside the SQUARE bounding box's own corner is well
        // outside the rotated diamond itself (|dx|+|dy| = ~2*half > half) —
        // see NativeKeyboardView.keyAt's own doc for why a rect test alone
        // isn't enough on this lattice.
        val cornerX = g.left + 2f
        val cornerY = g.top + 2f
        val t0 = 1_000L
        down(view, cornerX, cornerY, t0)
        up(view, cornerX, cornerY, t0 + 40)

        assertFalse("a bounding-box corner must never hit G's own diamond", listener.chars.contains("g"))
    }
}
