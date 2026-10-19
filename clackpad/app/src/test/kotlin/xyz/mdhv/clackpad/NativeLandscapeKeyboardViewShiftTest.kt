package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * "The landscape view has bugs — only caps": the landscape board had no shift key at all and its
 * `shiftOn` started TRUE and was only ever changed by auto-capitalise on a word-closing character,
 * so a field that armed capitals (or any search box) typed "WEFF" until the first space.
 *
 * These tests drive REAL [MotionEvent]s at the board's shift chip and keys and check the only
 * thing the user can see in the field — the case of what typed — through the same state machine
 * portrait's `NativeKeyboardViewShiftLockTest` pins (tap = one-shot, second tap within dblTapMs =
 * LOCK, a clean tap releases it, a quick double tap while locked ends OFF, a chord keeps a lock,
 * auto-cap never overrides a lock, glide capsOn follows the live state).
 *
 * Time: the view times double taps with `System.currentTimeMillis()`, which is real time even
 * under Robolectric, so the rig injects a clock through [NativeLandscapeKeyboardView.shiftClockForTest].
 * It starts far from 0 because `lastShiftTapMs` starts at 0 (a first tap at t<dblTapMs would look
 * like the second half of a double tap).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKeyboardViewShiftTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val glideCaps = mutableListOf<Boolean>()
        var fixLoneICalls = 0
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() { fixLoneICalls++ }
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onWordFinalised(word: String, breaker: String) {}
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
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            glideCaps.add(capsOn)
        }
    }

    /** One landscape board, one listener, one deterministic clock. */
    private class Rig(prefsName: String, fieldBefore: String = "x. y", layout: String = "console", seed: (SharedPreferences.Editor) -> Unit = {}) {
        val view: NativeLandscapeKeyboardView
        val listener = RecordingListener()
        var now = 1_000_000L
            private set

        init {
            val context = RuntimeEnvironment.getApplication()
            val prefs: SharedPreferences = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            prefs.edit().clear().putString("land_layout", layout).also(seed).apply()
            view = NativeLandscapeKeyboardView(context)
            view.applyPrefs(prefs)
            view.listener = listener
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.shiftClockForTest = { now }
            // Mid-sentence, so shift starts OFF and auto-cap stays out of the way of what is under test.
            view.onFieldStart(fieldBefore)
        }

        fun advance(ms: Long) { now += ms }
        val dblTapMs: Long get() = 300L

        private val shiftRect: RectF get() = view.shiftRectPxForTest()

        private fun send(action: Int, x: Float, y: Float, downTime: Long) =
            view.dispatchTouchEvent(MotionEvent.obtain(downTime, now, action, x, y, 0))

        private var pressStart = 0L
        fun shiftDown() { pressStart = now; send(MotionEvent.ACTION_DOWN, shiftRect.centerX(), shiftRect.centerY(), pressStart) }
        fun shiftUp() { send(MotionEvent.ACTION_UP, shiftRect.centerX(), shiftRect.centerY(), pressStart) }
        fun shiftCancel() { send(MotionEvent.ACTION_CANCEL, shiftRect.centerX(), shiftRect.centerY(), pressStart) }

        /** A finger that goes down on the shift chip, travels to ([dx], [dy]) from its centre in [steps]
         *  real ACTION_MOVEs and lifts there. [moves] = false jumps straight to the lift point (an UP
         *  somewhere else with no MOVE in between). */
        fun dragFromShift(dx: Float, dy: Float, steps: Int = 4, moves: Boolean = true) {
            pressStart = now
            val x0 = shiftRect.centerX()
            val y0 = shiftRect.centerY()
            send(MotionEvent.ACTION_DOWN, x0, y0, pressStart)
            if (moves) for (i in 1..steps) { advance(15L); send(MotionEvent.ACTION_MOVE, x0 + dx * i / steps, y0 + dy * i / steps, pressStart) }
            advance(15L)
            send(MotionEvent.ACTION_UP, x0 + dx, y0 + dy, pressStart)
        }

        /** A finger tap on the shift chip held for [holdMs]. */
        fun tapShift(holdMs: Long = 50L) { shiftDown(); advance(holdMs); shiftUp() }

        /** One tap on a letter key, then a short rest. */
        fun type(c: Char) {
            val p = view.letterKeyCenterPxForTest(c)!!
            val t = now
            send(MotionEvent.ACTION_DOWN, p.x, p.y, t)
            advance(30L)
            send(MotionEvent.ACTION_UP, p.x, p.y, t)
            advance(30L)
        }

        fun typeAll(s: String) = s.forEach { type(it) }

        /** Two-finger chord: shift is ALREADY down (via [shiftDown]); this taps a letter with a
         *  second pointer while it stays held. */
        fun chordType(c: Char, shiftId: Int = 0) {
            val sr = shiftRect
            val p = view.letterKeyCenterPxForTest(c)!!
            val t = pressStart
            val props = arrayOf(
                MotionEvent.PointerProperties().apply { id = shiftId; toolType = MotionEvent.TOOL_TYPE_FINGER },
                MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
            )
            fun coords(second: Boolean) = arrayOf(
                MotionEvent.PointerCoords().apply { x = sr.centerX(); y = sr.centerY(); pressure = 1f; size = 1f },
                MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 1f; size = 1f },
            ).let { if (second) it else arrayOf(it[0]) }
            fun ev(action: Int, index: Int, n: Int) = MotionEvent.obtain(
                t, now, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), n,
                if (n == 2) props else arrayOf(props[0]), coords(n == 2),
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            view.dispatchTouchEvent(ev(MotionEvent.ACTION_POINTER_DOWN, 1, 2))
            advance(30L)
            view.dispatchTouchEvent(ev(MotionEvent.ACTION_POINTER_UP, 1, 2))
            advance(30L)
        }

        /** The plain-token path: what a resolved tap (an accessibility click) runs. */
        fun clickNode() {
            val provider = view.accessibilityNodeProvider!!
            val (id, _) = shiftNode()
            provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)
        }

        fun shiftNode(): Pair<Int, AccessibilityNodeInfo> {
            val provider = view.accessibilityNodeProvider!!
            val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
            for (id in 0 until root.childCount) {
                val info = provider.createAccessibilityNodeInfo(id) ?: continue
                if (info.contentDescription?.startsWith("shift") == true) return id to info
            }
            throw AssertionError("no shift node among ${root.childCount} virtual children")
        }

        val typed: String get() = listener.chars.joinToString("")
        val off: Boolean get() = !view.shiftOnForTest
        val locked: Boolean get() = view.shiftLockedForTest
        val oneShot: Boolean get() = view.shiftOnForTest && !view.shiftLockedForTest

        /** Pause long enough that the next shift tap cannot be a double tap. */
        fun settle() = advance(dblTapMs + 200L)
    }

    private fun rig(name: String, fieldBefore: String = "x. y", layout: String = "console", seed: (SharedPreferences.Editor) -> Unit = {}) =
        Rig("clackpad_prefs_landshift_$name", fieldBefore, layout, seed)

    /** Lock caps the way the user does: two quick taps. */
    private fun Rig.lockLive() {
        tapShift(); advance(80L); tapShift()
        assertTrue("two quick taps must lock caps", locked)
        advance(60L)
    }

    private fun Rig.lockViaClick() {
        clickNode(); advance(80L); clickNode()
        assertTrue("two quick clicks must lock caps", locked)
        advance(60L)
    }

    // ── 0. THE REPORTED BUG: a one-shot capital must be spent by the letter it capitalised ──

    @Test
    fun `an empty field arms one capital that the first letter spends - not WEFF`() {
        val r = rig("weff", fieldBefore = "")
        assertTrue("an empty field with auto-cap on starts armed", r.oneShot)
        r.typeAll("weff")
        assertEquals("Weff", r.typed)
        assertTrue(r.off)
    }

    @Test
    fun `with auto-capitalise off the board starts lowercase and shift is the only way to a capital`() {
        val r = rig("autocap_off", fieldBefore = "") { it.putBoolean("autocap_on", false) }
        assertTrue("autocap off: nothing arms shift at field start", r.off)
        r.typeAll("ab")
        r.tapShift(); r.advance(100L)
        r.type('c')
        r.typeAll("d")
        assertEquals("abCd", r.typed)
        // a sentence end does not arm anything either
        r.view.commitForTest(".", breaksWord = true)
        r.view.commitForTest(" ", breaksWord = true)
        assertTrue(r.off)
    }

    @Test
    fun `the field-start seed is portrait's - armed only at a sentence start`() {
        val r = rig("seed")
        for ((before, armed) in listOf(
            "" to true, "Hello there. " to true, "Really? " to true, "Wow!\n" to true, "He said \"stop.\" " to true,
            "Hello wor" to false, "Hello " to false, "Hello." to false, "Hello,  " to false,
        )) {
            r.view.onFieldStart(before)
            assertEquals("field before \"$before\"", armed, r.view.shiftOnForTest)
        }
        // and with auto-cap off none of them arms
        val off = rig("seed_off") { it.putBoolean("autocap_on", false) }
        for (before in listOf("", "Hello there. ")) { off.view.onFieldStart(before); assertFalse(off.view.shiftOnForTest) }
    }

    @Test
    fun `a caps lock does not survive into a new field`() {
        val r = rig("field_lock")
        r.lockLive()
        r.view.onFieldStart("mid sentence")
        assertTrue(r.off)
        r.type('a')
        assertEquals("a", r.typed)
    }

    @Test
    fun `auto-cap re-arms after backspacing over the capital it produced`() {
        val r = rig("bksp_rearm", fieldBefore = "")
        r.type('h')
        assertEquals("H", r.typed)
        assertTrue(r.off)
        r.view.backspaceForTest()
        assertTrue("deleting back to an empty field re-arms the capital", r.oneShot)
        r.type('x')
        assertEquals("HX", r.typed)
    }

    @Test
    fun `sentence ends arm the next capital - quotes, brackets and runs of spaces included`() {
        val r = rig("sentence_end")
        for (tail in listOf(". ", "! ", "? ", ".\" ", ".) ", ".   ", ".\n")) {
            r.view.onFieldStart("word")
            assertTrue(r.off)
            r.view.setWordState("", "word$tail")
            assertTrue("tail \"word$tail\" must arm", r.view.shiftOnForTest)
        }
        r.view.setWordState("", "word, ")
        assertTrue(r.off)
    }

    @Test
    fun `a lone i is capitalised when the word closes`() {
        val r = rig("lone_i", fieldBefore = "so")
        r.view.commitForTest("i", breaksWord = false)
        r.view.commitForTest(" ", breaksWord = true)
        assertEquals(1, r.listener.fixLoneICalls)
        // punctuation and digits close a word too
        r.view.onFieldStart("so")
        r.view.commitForTest("i", breaksWord = false)
        r.view.commitForTest("'", breaksWord = true)
        assertEquals(2, r.listener.fixLoneICalls)
        r.view.onFieldStart("so")
        r.view.commitForTest("i", breaksWord = false)
        r.view.commitForTest("5", breaksWord = false, digit = true)
        assertEquals(3, r.listener.fixLoneICalls)
        // a longer word is left alone
        r.view.onFieldStart("so")
        r.view.commitForTest("i", breaksWord = false)
        r.view.commitForTest("n", breaksWord = false)
        r.view.commitForTest(" ", breaksWord = true)
        assertEquals(3, r.listener.fixLoneICalls)
    }

    // ── 1. tap = one-shot, second quick tap = lock ─────────────────────────

    @Test
    fun `live - one tap is a one-shot capital`() {
        val r = rig("live_oneshot")
        r.tapShift()
        assertTrue(r.oneShot)
        r.advance(100L)
        r.typeAll("hi")
        assertEquals("Hi", r.typed)
        assertTrue(r.off)
    }

    @Test
    fun `live - a second quick tap locks caps and every letter is a capital`() {
        val r = rig("live_lock")
        r.lockLive()
        r.typeAll("abc")
        assertEquals("ABC", r.typed)
        assertTrue("typing must not spend a lock", r.locked)
    }

    // ── 2. a clean tap on a locked shift releases it ──────────────────────

    @Test
    fun `live - a clean tap while locked releases the lock`() {
        val r = rig("live_unlock")
        r.lockLive()
        r.typeAll("ab")
        r.settle()
        r.tapShift()
        assertTrue("one clean tap must release the lock", r.off)
        r.advance(100L)
        r.typeAll("cd")
        assertEquals("ABcd", r.typed)
    }

    @Test
    fun `live - a locked shift can be released straight after locking, without typing`() {
        val r = rig("live_unlock_immediate")
        r.lockLive()
        r.settle()
        r.tapShift()
        assertTrue(r.off)
        r.typeAll("a")
        assertEquals("a", r.typed)
    }

    @Test
    fun `live - tapping shift over and over after the lock keeps toggling instead of getting stuck`() {
        val r = rig("live_mash")
        r.lockLive()
        repeat(3) {
            r.settle(); r.tapShift()
            assertTrue("a slow tap on a locked shift releases it", r.off)
            r.settle(); r.tapShift()
            assertTrue("a slow tap on an unlocked shift arms one-shot", r.oneShot)
            r.advance(100L); r.tapShift() // quick second tap locks again
            assertTrue(r.locked)
        }
    }

    // ── 3. a quick double tap on a locked shift ends OFF, never re-locks ──

    @Test
    fun `live - a quick double tap while locked ends off and does not re-lock`() {
        val r = rig("live_dbl_unlock")
        r.lockLive()
        r.settle()
        r.tapShift(); r.advance(80L); r.tapShift()
        assertTrue("the second tap must not re-lock", r.off)
        r.advance(100L)
        r.typeAll("ab")
        assertEquals("ab", r.typed)
        // and the chain is consumed: the next ordinary tap is a fresh one-shot
        r.settle()
        r.tapShift()
        assertTrue(r.oneShot)
        r.advance(100L)
        r.type('c')
        assertEquals("abC", r.typed)
    }

    // ── 4. a chord on a locked shift keeps the lock ───────────────────────

    @Test
    fun `live - holding a locked shift while typing keeps the lock after release`() {
        val r = rig("live_chord_locked")
        r.lockLive()
        r.settle()
        r.shiftDown()
        r.chordType('x')
        assertTrue("still locked mid-chord", r.locked)
        r.advance(40L)
        r.shiftUp()
        assertTrue("a chord must not release the lock", r.locked)
        r.advance(100L)
        r.typeAll("yz")
        assertEquals("XYZ", r.typed)
    }

    @Test
    fun `live - a cancelled press on a locked shift never counts as a tap`() {
        val r = rig("live_cancel_locked")
        r.lockLive()
        r.settle()
        r.shiftDown()
        r.advance(40L)
        r.shiftCancel()
        assertTrue(r.locked)
    }

    // ── 5. unchanged behaviour ────────────────────────────────────────────

    @Test
    fun `live - a one-shot shift still cancels on a quick second tap`() {
        val r = rig("live_cancel_oneshot")
        r.tapShift()
        assertTrue(r.oneShot)
        r.settle()
        r.tapShift()
        assertTrue("second (slow) quick-release tap cancels the one-shot", r.off)
        r.advance(100L)
        r.type('q')
        assertEquals("q", r.typed)
    }

    @Test
    fun `live - hold shift and type keeps every letter capital, release ends it`() {
        val r = rig("live_hold")
        r.shiftDown()
        r.advance(30L)
        r.chordType('a')
        r.chordType('b')
        r.advance(20L)
        r.shiftUp()
        assertTrue(r.off)
        r.advance(100L)
        r.type('c')
        assertEquals("ABc", r.typed)
    }

    @Test
    fun `live - a long hold with nothing typed ends the one-shot on release`() {
        val r = rig("live_long_hold")
        r.shiftDown()
        r.advance(600L)
        r.shiftUp()
        assertTrue(r.off)
    }

    @Test
    fun `auto-cap never overrides a caps lock`() {
        val r = rig("autocap")
        r.lockLive()
        r.view.commitForTest(".", breaksWord = true)
        r.view.commitForTest(" ", breaksWord = true)
        assertTrue(r.locked)
        r.type('a')
        assertEquals("A", r.typed.takeLast(1))
        assertTrue(r.locked)
        // nor does a backspace, a suggestion pick or an external caret move
        r.view.backspaceForTest()
        r.view.acceptSuggestionForTest("word")
        r.view.onCursorMovedExternally("one. two")
        r.view.setWordState("", "end. ")
        assertTrue(r.locked)
        r.settle()
        r.tapShift()
        assertTrue(r.off)
    }

    @Test
    fun `a glide commit reports capsOn from the live state and spends a one-shot`() {
        val r = rig("glide")
        fun glide() {
            val q = r.view.letterKeyCenterPxForTest('q')!!
            val w = r.view.letterKeyCenterPxForTest('w')!!
            val e = r.view.letterKeyCenterPxForTest('e')!!
            val t = r.now
            fun ev(a: Int, x: Float, y: Float) = MotionEvent.obtain(t, r.now, a, x, y, 0)
            r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, q.x, q.y))
            r.advance(20L)
            r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, w.x, w.y))
            r.advance(20L)
            r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, e.x, e.y))
            r.advance(20L)
            r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, e.x, e.y))
            r.advance(100L)
        }
        glide()                                       // shift off
        r.tapShift(); r.advance(100L); glide()        // one-shot: capital, then spent
        assertTrue("a glide commit spends a one-shot like any character", r.off)
        r.lockLive(); glide()                          // locked: capital, lock survives
        assertTrue(r.locked)
        assertEquals(listOf(false, true, true), r.listener.glideCaps)
    }

    // ── the plain-click path (accessibility) ──────────────────────────────

    @Test
    fun `click - one click is one-shot, a quick second click locks`() {
        val r = rig("click_lock")
        r.clickNode()
        assertTrue(r.oneShot)
        r.advance(100L)
        r.type('h')
        assertEquals("H", r.typed)
        r.settle()
        r.lockViaClick()
        r.typeAll("ij")
        assertEquals("HIJ", r.typed)
        assertTrue(r.locked)
    }

    @Test
    fun `click - a click while locked releases the lock, and a quick double click ends off`() {
        val r = rig("click_unlock")
        r.lockViaClick()
        r.settle()
        r.clickNode()
        assertTrue(r.off)
        r.settle()
        r.lockViaClick()
        r.settle()
        r.clickNode(); r.advance(80L); r.clickNode()
        assertTrue("the second click must not re-lock", r.off)
    }

    @Test
    fun `the two paths agree - lock live, release by click and the reverse`() {
        val r = rig("mixed")
        r.lockLive()
        r.settle()
        r.clickNode()
        assertTrue(r.off)
        r.settle()
        r.lockViaClick()
        r.settle()
        r.tapShift()
        assertTrue(r.off)
    }

    @Test
    fun `the shift node's label and checked state follow off, on and locked`() {
        val r = rig("a11y")
        assertEquals("shift, off", r.shiftNode().second.contentDescription)
        assertFalse(r.shiftNode().second.isChecked)
        r.tapShift()
        assertEquals("shift, on", r.shiftNode().second.contentDescription)
        assertTrue(r.shiftNode().second.isChecked)
        r.advance(80L); r.tapShift()
        val locked = r.shiftNode().second
        assertEquals("shift, locked", locked.contentDescription)
        assertTrue(locked.isCheckable)
        assertTrue(locked.isChecked)
        assertTrue(locked.isClickable)
        r.settle(); r.tapShift()
        assertEquals("shift, off", r.shiftNode().second.contentDescription)

        // bounds are the chip's own
        val tile = r.view.shiftRectPxForTest()
        val bounds = android.graphics.Rect()
        r.shiftNode().second.getBoundsInParent(bounds)
        assertEquals(Math.round(tile.left), bounds.left)
        assertEquals(Math.round(tile.top), bounds.top)
        assertEquals(Math.round(tile.right), bounds.right)
        assertEquals(Math.round(tile.bottom), bounds.bottom)
    }

    // ── keycap labels follow caps_on_keys exactly like portrait's displayChar ──

    @Test
    fun `keycaps print capitals whatever the shift state while caps_on_keys is on`() {
        val r = rig("legend_on")
        assertEquals("Q", r.view.legendForTest('q'))
        r.tapShift()
        assertEquals("Q", r.view.legendForTest('q'))
        r.advance(80L); r.tapShift()
        assertEquals("Q", r.view.legendForTest('q'))
    }

    @Test
    fun `with caps_on_keys off the keycaps follow the live shift and lock case`() {
        val r = rig("legend_off") { it.putBoolean("caps_on_keys", false) }
        assertEquals("q", r.view.legendForTest('q'))
        r.tapShift()
        assertEquals("Q", r.view.legendForTest('q'))
        r.advance(80L); r.tapShift()
        assertTrue(r.locked)
        assertEquals("Q", r.view.legendForTest('q'))
        r.settle(); r.tapShift()
        assertTrue(r.off)
        assertEquals("q", r.view.legendForTest('q'))
        // and caps_on_keys never changes what a key TYPES
        r.type('q')
        assertEquals("q", r.typed)
    }

    // ── both layouts ──────────────────────────────────────────────────────

    @Test
    fun `the linear layout has the same working shift chip`() {
        val r = rig("linear", layout = "linear")
        r.tapShift()
        assertTrue(r.oneShot)
        r.advance(100L)
        r.type('a')
        assertEquals("A", r.typed)
        r.settle()
        r.lockLive()
        r.typeAll("bc")
        assertEquals("ABC", r.typed)
        r.settle(); r.tapShift()
        assertTrue(r.off)
    }

    @Test
    fun `a touch on the shift chip is swallowed by the results band while a query is open`() {
        for (layout in listOf("console", "linear")) {
            val r = rig("band_$layout", layout = layout)   // mid-sentence: shift starts OFF
            r.view.openSearch(KeyboardSearchKind.EMOJI)
            val chip = r.view.shiftRectPxForTest()
            assertTrue(
                "$layout: the shift chip lies inside the results band",
                r.view.searchResultsBandPxForTest().contains(chip.centerX(), chip.centerY()),
            )
            // two quick taps would LOCK caps if the chip were live under the band
            r.tapShift(); r.advance(80L); r.tapShift()
            assertTrue("$layout: shift is untouched", r.off)
            assertFalse("$layout: no lock", r.locked)
            assertTrue("$layout: the query is still open and empty", r.view.searchActive && r.view.searchQuery().isEmpty())
            assertEquals(layout, emptyList<String>(), r.listener.chars)
        }
    }

    @Test
    fun `a touch on the shift chip never types anything and never reaches a key or the trackpad`() {
        for (layout in listOf("console", "linear")) {
            val r = rig("inert_$layout", layout = layout)
            r.tapShift(); r.settle(); r.tapShift()
            assertEquals(layout, emptyList<String>(), r.listener.chars)
        }
    }

    // ── 6. only a CLEAN tap releases a lock: a press that slides off the chip is treated like a cancel ──
    //
    // The chip released the lock on lift-off wherever the finger lifted (portrait's NativeFunctionRow
    // had the same hole, reporting onTokenUp for every ACTION_UP before its slop / swipe checks).

    @Test
    fun `live - a press that starts on a locked chip and slides away does not release the lock`() {
        for (layout in listOf("console", "linear")) {
            val r = rig("slide_$layout", layout = layout)
            r.lockLive()
            r.settle()
            r.dragFromShift(dx = 400f, dy = 0f)
            assertTrue("$layout: a slide along the console is not a tap", r.locked)
            r.settle()
            r.dragFromShift(dx = 6f, dy = 220f)
            assertTrue("$layout: a slide down onto the keys is not a tap", r.locked)
            r.advance(100L)
            r.typeAll("ab")
            assertEquals(layout, "AB", r.typed)
        }
    }

    @Test
    fun `live - a press lifted somewhere other than on the locked chip does not release it`() {
        val r = rig("lift_elsewhere")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 300f, dy = 0f, moves = false)
        assertTrue(r.locked)
    }

    @Test
    fun `live - a wobble inside the tap slop is still a clean tap and releases the lock`() {
        val r = rig("wobble")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 3f, dy = 2f, steps = 2)
        assertTrue("a few pixels of finger jitter is a tap", r.off)
    }

    @Test
    fun `live - the tap after a slid-off press releases the lock as usual`() {
        val r = rig("slide_then_tap")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 400f, dy = 0f)
        assertTrue(r.locked)
        r.settle()
        r.tapShift()
        assertTrue(r.off)
    }

    // ── 7. accessibility: TalkBack reaches LOCKED through explicit, labelled actions ──

    private fun actionOf(node: AccessibilityNodeInfo, id: Int) = node.actionList.firstOrNull { it.id == id }

    @Test
    fun `the shift chip's node offers Lock caps while it is not locked and Unlock caps while it is`() {
        val r = rig("a11y_actions_labels")
        var node = r.shiftNode().second
        assertEquals("Lock caps", actionOf(node, R.id.action_lock_caps)?.label?.toString())
        assertEquals(null, actionOf(node, R.id.action_unlock_caps))
        assertTrue("the click action is kept", node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })

        r.tapShift()
        node = r.shiftNode().second
        assertEquals("Lock caps", actionOf(node, R.id.action_lock_caps)?.label?.toString())

        r.advance(80L); r.tapShift()
        assertTrue(r.locked)
        node = r.shiftNode().second
        assertEquals("Unlock caps", actionOf(node, R.id.action_unlock_caps)?.label?.toString())
        assertEquals(null, actionOf(node, R.id.action_lock_caps))
    }

    @Test
    fun `Lock caps and Unlock caps put the chip straight into and out of the lock, and announce it`() {
        val r = rig("a11y_actions_perform")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, _) = r.shiftNode()

        assertTrue(provider.performAction(id, R.id.action_lock_caps, null))
        assertTrue("one action locks - no double-tap timing", r.locked)
        assertEquals("shift, locked", r.shiftNode().second.contentDescription)
        assertEquals("Caps lock on", r.view.lastA11yAnnouncementForTest)
        r.advance(100L)
        r.typeAll("ab")
        assertEquals("AB", r.typed)

        assertTrue(provider.performAction(id, R.id.action_unlock_caps, null))
        assertTrue(r.off)
        assertEquals("shift, off", r.shiftNode().second.contentDescription)
        assertEquals("Caps lock off", r.view.lastA11yAnnouncementForTest)
        r.advance(100L)
        r.type('c')
        assertEquals("ABc", r.typed)
    }

    @Test
    fun `the click action keeps its plain-tap behaviour after the custom actions`() {
        val r = rig("a11y_actions_click")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, _) = r.shiftNode()
        provider.performAction(id, R.id.action_lock_caps, null)
        assertTrue(r.locked)
        assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue("a click on a locked shift releases it - a fresh tap, not a double-tap", r.off)
        provider.performAction(id, R.id.action_lock_caps, null)
        provider.performAction(id, R.id.action_unlock_caps, null)
        provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertTrue("Unlock caps then a click is a fresh one-shot, not a swallowed follow-up", r.oneShot)
    }

    @Test
    fun `the custom actions are inert while a query hides the chip`() {
        val r = rig("a11y_actions_search")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, _) = r.shiftNode()
        r.view.openSearch(KeyboardSearchKind.EMOJI)
        assertFalse(provider.performAction(id, R.id.action_lock_caps, null))
        assertTrue(r.off)
    }
}
