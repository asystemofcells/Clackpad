package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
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
import org.robolectric.annotation.GraphicsMode

/**
 * Portrait caps lock must be reversible: "if I double tap the caps key, it
 * engages but can't be disengaged".
 *
 * [NativeKeyboardView.shiftDown]'s double-tap branch was guarded by
 * `shiftState != SHIFT_LOCKED` and [NativeKeyboardView.shiftUp] returned at
 * once under SHIFT_LOCKED, so a finger on the shift tile could lock caps but
 * never release it (only the plain-token [NativeKeyboardView.tapShift]
 * fallback could). These tests drive REAL [MotionEvent]s through the board to
 * the function row's shift tile and also the plain-token path, and check the
 * only thing the user can actually see in the field: the case of what typed.
 *
 * Time: [NativeKeyboardView] times double-taps with `System.currentTimeMillis()`,
 * which is real time even under Robolectric, so the rig injects its own clock
 * through [NativeKeyboardView.shiftClockForTest]; [Rig.advance] moves it and the
 * events' own timestamps together and a "quick" or "slow" tap is deterministic.
 * The clock starts far from 0 because `lastShiftTapMs` starts at 0 (a first tap
 * at t<dblTapMs would look like the second half of a double-tap).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewShiftLockTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val glideCaps = mutableListOf<Boolean>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() {}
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

    /** One keyboard, one listener, one deterministic clock. */
    private class Rig(prefsName: String) {
        val view: NativeKeyboardView
        val listener = RecordingListener()
        var now = 1_000_000L
            private set

        init {
            val context = RuntimeEnvironment.getApplication()
            val prefs: SharedPreferences = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
            view = NativeKeyboardView(context)
            view.listener = listener
            view.applyPrefs(prefs)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.shiftClockForTest = { now }
        }

        fun advance(ms: Long) { now += ms }

        val dblTapMs: Long get() = 300L

        private val shiftRect: RectF = view.functionRowTileRectPxForTest("shift")!!

        // Single-finger helpers, each stamped with the current clock.
        private fun send(action: Int, x: Float, y: Float, downTime: Long) =
            view.dispatchTouchEvent(MotionEvent.obtain(downTime, now, action, x, y, 0))

        private var pressStart = 0L
        fun shiftDown() { pressStart = now; send(MotionEvent.ACTION_DOWN, shiftRect.centerX(), shiftRect.centerY(), pressStart) }
        fun shiftUp() { send(MotionEvent.ACTION_UP, shiftRect.centerX(), shiftRect.centerY(), pressStart) }

        /** A finger that goes down on the shift tile, travels to ([dx], [dy]) from its centre in [steps]
         *  real ACTION_MOVEs and lifts there: a drag (or, if mostly horizontal and long, a row swipe). */
        fun dragFromShift(dx: Float, dy: Float, steps: Int = 4) {
            pressStart = now
            val x0 = shiftRect.centerX()
            val y0 = shiftRect.centerY()
            send(MotionEvent.ACTION_DOWN, x0, y0, pressStart)
            for (i in 1..steps) { advance(15L); send(MotionEvent.ACTION_MOVE, x0 + dx * i / steps, y0 + dy * i / steps, pressStart) }
            advance(15L)
            send(MotionEvent.ACTION_UP, x0 + dx, y0 + dy, pressStart)
        }

        /** A finger tap on the shift tile held for [holdMs]. */
        fun tapShift(holdMs: Long = 50L) { shiftDown(); advance(holdMs); shiftUp() }

        /** One tap on a letter key with a (second) finger, then a short rest. */
        fun type(c: Char) {
            val r = view.letterKeyRectForTest(c)!!
            val t = now
            send(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), t)
            advance(30L)
            send(MotionEvent.ACTION_UP, r.centerX(), r.centerY(), t)
            advance(30L)
        }

        fun typeAll(s: String) = s.forEach { type(it) }

        /** Two-finger chord: shift is ALREADY down (via [shiftDown]); this taps
         *  a letter with a second pointer while it stays held. */
        fun chordType(c: Char, shiftId: Int = 0) {
            val sr = shiftRect
            val r = view.letterKeyRectForTest(c)!!
            val t = pressStart
            val props = arrayOf(
                MotionEvent.PointerProperties().apply { id = shiftId; toolType = MotionEvent.TOOL_TYPE_FINGER },
                MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
            )
            fun coords(second: Boolean) = arrayOf(
                MotionEvent.PointerCoords().apply { x = sr.centerX(); y = sr.centerY(); pressure = 1f; size = 1f },
                MotionEvent.PointerCoords().apply { x = r.centerX(); y = r.centerY(); pressure = 1f; size = 1f },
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

        /** The plain-token path: what a resolved tap on the shift token runs. */
        fun tokenShift() {
            val m = NativeKeyboardView::class.java.getDeclaredMethod("handleFunctionToken", String::class.java)
            m.isAccessible = true
            m.invoke(view, "shift")
        }

        val typed: String get() = listener.chars.joinToString("")

        val shiftState: Int get() {
            val f = NativeKeyboardView::class.java.getDeclaredField("shiftState")
            f.isAccessible = true
            return f.getInt(view)
        }
        // NativeKeyboardView.SHIFT_OFF/ON/LOCKED (the companion is private).
        val off: Boolean get() = shiftState == 0
        val oneShot: Boolean get() = shiftState == 1
        val locked: Boolean get() = shiftState == 2

        /** Pause long enough that the next shift tap cannot be a double-tap. */
        fun settle() = advance(dblTapMs + 200L)
    }

    private fun rig(name: String) = Rig("clackpad_prefs_shiftlock_$name")

    /** Lock caps the way the user does: two quick taps. */
    private fun Rig.lockLive() {
        tapShift(); advance(80L); tapShift()
        assertTrue("two quick taps must lock caps", locked)
        advance(60L)
    }

    private fun Rig.lockViaToken() {
        tokenShift(); advance(80L); tokenShift()
        assertTrue("two quick token taps must lock caps", locked)
        advance(60L)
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
        r.typeAll("AB".lowercase())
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
        // The screen recording: "tap the shift key over and over and nothing changes".
        val r = rig("live_mash")
        r.lockLive()
        repeat(3) {
            r.settle(); r.tapShift()
            assertTrue("a slow tap on a locked shift releases it", r.off)
            r.settle(); r.tapShift()
            assertTrue("a slow tap on an unlocked shift arms one-shot", r.oneShot)
            r.advance(100L); r.tapShift(); // quick second tap locks again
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
        val s = r.view.functionRowTileRectPxForTest("shift")!!
        val t = r.now
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, s.centerX(), s.centerY(), 0))
        r.advance(40L)
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, r.now, MotionEvent.ACTION_CANCEL, s.centerX(), s.centerY(), 0))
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
        // A sentence end would arm a one-shot (autoCapFromTail) — it must not touch a lock.
        r.view.commitForTest(".", breaksWord = true)
        r.view.commitForTest(" ", breaksWord = true)
        assertTrue(r.locked)
        r.type('a')
        assertEquals("A", r.typed.takeLast(1))
        assertTrue(r.locked)
        r.settle()
        r.tapShift()
        assertTrue(r.off)
    }

    @Test
    fun `a glide commit while locked reports capsOn and leaves the lock alone`() {
        val r = rig("glide")
        r.lockLive()
        val q = r.view.letterKeyRectForTest('q')!!
        val w = r.view.letterKeyRectForTest('w')!!
        val e = r.view.letterKeyRectForTest('e')!!
        val t = r.now
        fun ev(a: Int, x: Float, y: Float) = MotionEvent.obtain(t, r.now, a, x, y, 0)
        r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, q.centerX(), q.centerY()))
        r.advance(20L)
        r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, w.centerX(), w.centerY()))
        r.advance(20L)
        r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, e.centerX(), e.centerY()))
        r.advance(20L)
        r.view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, e.centerX(), e.centerY()))
        assertEquals(listOf(true), r.listener.glideCaps)
        assertTrue(r.locked)
    }

    // ── the plain-token path (a11y click, callers that only see a tap) ────

    @Test
    fun `token - one tap is one-shot, a quick second tap locks`() {
        val r = rig("token_lock")
        r.tokenShift()
        assertTrue(r.oneShot)
        r.advance(100L)
        r.type('h')
        assertEquals("H", r.typed)
        r.settle()
        r.lockViaToken()
        r.typeAll("ij")
        assertEquals("HIJ", r.typed)
        assertTrue(r.locked)
    }

    @Test
    fun `token - a tap while locked releases the lock`() {
        val r = rig("token_unlock")
        r.lockViaToken()
        r.settle()
        r.tokenShift()
        assertTrue(r.off)
        r.advance(100L)
        r.type('k')
        assertEquals("k", r.typed)
    }

    @Test
    fun `token - a quick double tap while locked ends off and does not re-lock`() {
        val r = rig("token_dbl_unlock")
        r.lockViaToken()
        r.settle()
        r.tokenShift(); r.advance(80L); r.tokenShift()
        assertTrue("the second tap must not re-lock", r.off)
        r.advance(100L)
        r.type('l')
        assertEquals("l", r.typed)
    }

    @Test
    fun `token - a one-shot cancels on a slower second tap`() {
        val r = rig("token_cancel")
        r.tokenShift()
        r.settle()
        r.tokenShift()
        assertTrue(r.off)
    }

    @Test
    fun `the two paths agree - lock live, release by token and the reverse`() {
        val r = rig("mixed")
        r.lockLive()
        r.settle()
        r.tokenShift()
        assertTrue(r.off)
        r.settle()
        r.lockViaToken()
        r.settle()
        r.tapShift()
        assertTrue(r.off)
    }

    // ── 7. the locked state is reported to the function row and to a11y ───

    @Test
    fun `a locked shift is reported to the function row as caps lock, a one-shot as plain on`() {
        val r = rig("rowstate")
        val rowField = NativeKeyboardView::class.java.getDeclaredField("functionRow").apply { isAccessible = true }
        val row = rowField.get(r.view) as NativeFunctionRow
        val stateField = NativeFunctionRow::class.java.getDeclaredField("state").apply { isAccessible = true }
        fun state() = stateField.get(row) as FunctionRowState

        r.tapShift()
        assertTrue(state().shiftOn); assertFalse(state().capsLock)
        r.advance(80L); r.tapShift()
        assertTrue(state().capsLock)
        r.settle(); r.tapShift()
        assertFalse(state().capsLock); assertFalse(state().shiftOn)
    }

    /** The shift tile's own virtual node: (id, info), re-read fresh each call. */
    private fun shiftNode(r: Rig): Pair<Int, android.view.accessibility.AccessibilityNodeInfo> {
        val provider = r.view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        for (id in 0 until root.childCount) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            if (info.contentDescription?.startsWith("shift") == true) return id to info
        }
        throw AssertionError("no shift node among ${root.childCount} virtual children")
    }

    @Test
    fun `the shift node's label and checked state follow off, on and locked - live finger`() {
        val r = rig("a11y_live")
        assertEquals("shift, off", shiftNode(r).second.contentDescription)
        assertFalse(shiftNode(r).second.isChecked)

        r.tapShift()
        assertEquals("shift, on", shiftNode(r).second.contentDescription)
        assertTrue(shiftNode(r).second.isChecked)

        r.advance(80L); r.tapShift()
        val locked = shiftNode(r).second
        assertEquals("shift, locked", locked.contentDescription)
        assertTrue(locked.isCheckable)
        assertTrue(locked.isChecked)

        r.settle(); r.tapShift()
        assertEquals("shift, off", shiftNode(r).second.contentDescription)
    }

    @Test
    fun `the shift node is clickable and drives the plain-token path`() {
        val r = rig("a11y_click")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, node) = shiftNode(r)
        assertTrue(node.isClickable)

        // Bounds are the real shift tile's.
        val tile = r.view.functionRowTileRectPxForTest("shift")!!
        val bounds = android.graphics.Rect()
        node.getBoundsInParent(bounds)
        assertEquals(Math.round(tile.left), bounds.left)
        assertEquals(Math.round(tile.top), bounds.top)
        assertEquals(Math.round(tile.right), bounds.right)
        assertEquals(Math.round(tile.bottom), bounds.bottom)

        assertTrue(provider.performAction(id, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals("shift, on", shiftNode(r).second.contentDescription)
        r.advance(80L)
        provider.performAction(id, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals("shift, locked", shiftNode(r).second.contentDescription)
        r.settle()
        provider.performAction(id, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals("a click on a locked shift releases it", "shift, off", shiftNode(r).second.contentDescription)
        r.advance(100L)
        r.type('z')
        assertEquals("z", r.typed)
    }

    // ── 8. only a CLEAN tap releases a lock: a slide-off or a swipe is treated like a cancel ──
    //
    // [NativeFunctionRow] reported onTokenUp for every ACTION_UP before its slop / swipe checks, so a
    // press that started on a LOCKED shift and then dragged away still released the lock on lift-off.

    @Test
    fun `live - a press that starts on a locked shift and slides along the row does not release the lock`() {
        val r = rig("slide_row")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 300f, dy = 0f)
        assertTrue("a slide-off is not a tap", r.locked)
        r.advance(100L)
        r.typeAll("ab")
        assertEquals("AB", r.typed)
    }

    @Test
    fun `live - a press that starts on a locked shift and drags down onto the keys does not release the lock`() {
        val r = rig("slide_down")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 4f, dy = 160f)
        assertTrue(r.locked)
    }

    @Test
    fun `live - a swipe that starts on the locked shift tile does not release the lock`() {
        val r = rig("swipe")
        r.lockLive()
        r.settle()
        // well past the row's 40 dp swipe threshold and mostly horizontal: the one-hand row swipe
        r.dragFromShift(dx = 240f, dy = 6f)
        assertTrue(r.locked)
        r.settle()
        r.dragFromShift(dx = -240f, dy = -6f)
        assertTrue(r.locked)
    }

    @Test
    fun `live - a wobble inside the tap slop is still a clean tap and releases the lock`() {
        val r = rig("wobble")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 5f, dy = 4f, steps = 2)
        assertTrue("a few pixels of finger jitter is a tap", r.off)
    }

    @Test
    fun `live - a press that slides off a locked shift and is lifted on another tile does not release it`() {
        val r = rig("lift_elsewhere")
        r.lockLive()
        r.settle()
        // an ACTION_DOWN on shift, then straight to ACTION_UP somewhere else, with no MOVE in between
        val s = r.view.functionRowTileRectPxForTest("shift")!!
        val t = r.now
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, s.centerX(), s.centerY(), 0))
        r.advance(40L)
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, r.now, MotionEvent.ACTION_UP, s.centerX() + 90f, s.centerY(), 0))
        assertTrue(r.locked)
    }

    @Test
    fun `live - a slid-off press leaves a one-shot and a plain tap exactly as they were`() {
        val r = rig("slide_unlocked")
        // a tap still arms the one-shot, a second slow tap still cancels it
        r.tapShift()
        assertTrue(r.oneShot)
        r.settle()
        r.tapShift()
        assertTrue(r.off)
        // and the tap that follows a slid-off press on a locked shift is an ordinary release
        r.settle()
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 300f, dy = 0f)
        r.settle()
        r.tapShift()
        assertTrue("the next clean tap still releases", r.off)
    }

    // ── 9. accessibility: TalkBack reaches LOCKED through explicit, labelled actions ──
    //
    // ACTION_CLICK is the plain-token path, which locks only when two clicks land within dblTapMs —
    // not something a screen-reader user can time.

    private fun actionOf(node: android.view.accessibility.AccessibilityNodeInfo, id: Int) =
        node.actionList.firstOrNull { it.id == id }

    @Test
    fun `the shift node offers Lock caps while it is not locked and Unlock caps while it is`() {
        val r = rig("a11y_actions_labels")
        var node = shiftNode(r).second
        assertEquals("Lock caps", actionOf(node, R.id.action_lock_caps)?.label?.toString())
        assertEquals(null, actionOf(node, R.id.action_unlock_caps))
        assertTrue("the click action is kept", node.actionList.any { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK })

        r.tapShift()   // one-shot ON: still "Lock caps"
        node = shiftNode(r).second
        assertEquals("Lock caps", actionOf(node, R.id.action_lock_caps)?.label?.toString())

        r.advance(80L); r.tapShift()
        assertTrue(r.locked)
        node = shiftNode(r).second
        assertEquals("Unlock caps", actionOf(node, R.id.action_unlock_caps)?.label?.toString())
        assertEquals(null, actionOf(node, R.id.action_lock_caps))
    }

    @Test
    fun `Lock caps and Unlock caps put shift straight into and out of the lock, and announce it`() {
        val r = rig("a11y_actions_perform")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, _) = shiftNode(r)

        assertTrue(provider.performAction(id, R.id.action_lock_caps, null))
        assertTrue("one action locks - no double-tap timing", r.locked)
        assertEquals("shift, locked", shiftNode(r).second.contentDescription)
        assertEquals("Caps lock on", r.view.lastA11yAnnouncementForTest)
        r.advance(100L)
        r.typeAll("ab")
        assertEquals("AB", r.typed)

        assertTrue(provider.performAction(id, R.id.action_unlock_caps, null))
        assertTrue(r.off)
        assertEquals("shift, off", shiftNode(r).second.contentDescription)
        assertEquals("Caps lock off", r.view.lastA11yAnnouncementForTest)
        r.advance(100L)
        r.type('c')
        assertEquals("ABc", r.typed)
    }

    @Test
    fun `Lock caps works from a one-shot and from off, and is idempotent`() {
        val r = rig("a11y_actions_idempotent")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, _) = shiftNode(r)
        r.tapShift()
        assertTrue(r.oneShot)
        provider.performAction(id, R.id.action_lock_caps, null)
        assertTrue(r.locked)
        provider.performAction(id, R.id.action_lock_caps, null)
        assertTrue("a second Lock caps stays locked", r.locked)
        provider.performAction(id, R.id.action_unlock_caps, null)
        provider.performAction(id, R.id.action_unlock_caps, null)
        assertTrue("a second Unlock caps stays off", r.off)
    }

    @Test
    fun `the click action keeps its plain-tap behaviour after the custom actions`() {
        val r = rig("a11y_actions_click")
        val provider = r.view.accessibilityNodeProvider!!
        val (id, _) = shiftNode(r)
        provider.performAction(id, R.id.action_lock_caps, null)
        assertTrue(r.locked)
        // the very next click is a fresh tap that releases - never the second half of a double-tap
        assertTrue(provider.performAction(id, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue("a click on a locked shift releases it", r.off)
        // and Unlock caps followed at once by a click is a fresh one-shot, not a swallowed follow-up
        provider.performAction(id, R.id.action_lock_caps, null)
        provider.performAction(id, R.id.action_unlock_caps, null)
        provider.performAction(id, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
        assertTrue(r.oneShot)
    }
}
