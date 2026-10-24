package xyz.mdhv.clackpad

import android.graphics.PointF
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JOTPAD capture, at the [HorizKeebService] level, through the real board and a real EditText-backed
 * InputConnection (the [TypingRig]: real service start path, real touches at real key rects).
 *
 *  (a) "save field as note": selection else field, never altering the field unless the explicit option is on,
 *      with Undo; never in password / incognito / never-learn fields (and then nothing is even READ).
 *  (b) quick jot ([KeyboardSearchKind.JOT]): typing goes to the strip-band buffer, not the field; Save files it;
 *      ✕ / Back on a non-empty buffer ask before discarding; a forced close never eats the idea.
 *  Plus the entry points: the `jot` Trackpad Row token, the Jot tab and its nav-dedupe, the edit overlay's Note button.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceJotTest {

    private val plainField = TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, packageName = "com.whatsapp")
    private var rig: TypingRig? = null

    @Before fun clean() {
        NoteStore.resetShared()
        java.io.File(RuntimeEnvironment.getApplication().filesDir, "notes").deleteRecursively()
    }

    @After fun tearDown() { rig?.close(); rig = null; NoteStore.resetShared() }

    private fun rig(field: TypingRig.Field = plainField, seed: (android.content.SharedPreferences.Editor) -> Unit = {}): TypingRig =
        TypingRig.portrait(seed = seed, field = field).also { rig = it }

    private fun notes(r: TypingRig) = NoteStore.forContext(r.service).list()

    private fun <T> host(r: TypingRig, name: String, vararg args: Pair<Class<*>, Any?>): T {
        val m = HorizKeebService::class.java.getDeclaredMethod(name, *args.map { it.first }.toTypedArray())
        m.isAccessible = true
        @Suppress("UNCHECKED_CAST") return m.invoke(r.service, *args.map { it.second }.toTypedArray()) as T
    }

    private fun saveField(r: TypingRig, clear: Boolean = false, band: Boolean = false): JotOutcome =
        host(r, "doJotSaveField", Boolean::class.java to clear, Boolean::class.java to band)

    private fun startJot(r: TypingRig): Boolean = host(r, "doStartQuickJot")
    private fun board(r: TypingRig) = r.view as NativeKeyboardView
    private fun center(rc: RectF) = PointF(rc.centerX(), rc.centerY())
    private fun chips(r: TypingRig) = board(r).searchResults()
    private fun tapChip(r: TypingRig, label: String) {
        val i = chips(r).indexOf(label)
        assertTrue("no chip '$label' in ${chips(r)}", i >= 0)
        r.tapAt(center(board(r).searchResultRectsForTest()[i]))
    }
    private fun tapClose(r: TypingRig) = r.tapAt(center(board(r).searchCloseRectForTest()!!))
    private fun type(r: TypingRig, s: String) { for (c in s) if (c == ' ') r.space(false) else r.letter(c, false) }

    // ───────────────────────── (a) save the field ─────────────────────────

    @Test fun `saving the field makes a note of its whole text and leaves the field alone`() {
        val r = rig(); r.fieldStart("pick up the parcel #errand")
        val out = saveField(r) as JotOutcome.Saved
        assertFalse(out.cleared)
        assertEquals("pick up the parcel #errand", r.text)                 // the host field is untouched
        val n = notes(r).single()
        assertEquals("pick up the parcel #errand", n.body)
        assertEquals(listOf("errand"), n.tags)
    }

    @Test fun `a selection is saved instead of the whole field`() {
        val r = rig(); r.fieldStart("keep this and also this")
        r.edit.setSelection(10, 23)                                          // "and also this"
        saveField(r)
        assertEquals("and also this", notes(r).single().body)
        assertEquals("keep this and also this", r.text)
    }

    @Test fun `text after the caret is saved too`() {
        val r = rig(); r.fieldStart("before cursor after cursor")
        r.edit.setSelection(7)
        saveField(r)
        assertEquals("before cursor after cursor", notes(r).single().body)
    }

    @Test fun `an empty field saves nothing`() {
        val r = rig(); r.fieldStart("   ")
        assertEquals(JotOutcome.Empty, saveField(r))
        assertTrue(notes(r).isEmpty())
    }

    @Test fun `also clearing the field empties it and undo gives the text back and deletes the note`() {
        val r = rig(); r.fieldStart("an idea worth keeping")
        val out = saveField(r, clear = true) as JotOutcome.Saved
        assertTrue(out.cleared); assertEquals("", r.text); assertEquals(1, notes(r).size)
        assertTrue(host<Boolean>(r, "doJotUndo"))
        assertEquals("an idea worth keeping", r.text)
        assertTrue(notes(r).isEmpty())
    }

    @Test fun `undo of a capture that did not clear leaves the field exactly as it was`() {
        val r = rig(); r.fieldStart("hello there")
        saveField(r)
        assertTrue(host<Boolean>(r, "doJotUndo"))
        assertEquals("hello there", r.text); assertTrue(notes(r).isEmpty())
        assertFalse("nothing left to undo", host<Boolean>(r, "doJotUndo"))
    }

    @Test fun `clearing a selection only removes the selection`() {
        val r = rig(); r.fieldStart("keep this and also this")
        r.edit.setSelection(10, 23)
        saveField(r, clear = true)
        assertEquals("keep this ", r.text)
    }

    @Test fun `the clear option is off by default and is a persisted explicit toggle`() {
        val r = rig()
        val host = r.service.javaClass.getDeclaredField("toolsHost").also { it.isAccessible = true }.get(r.service) as ToolsHost
        assertFalse(host.jotClearFieldOption())
        host.setJotClearFieldOption(true)
        assertTrue(host.jotClearFieldOption())
        assertTrue(r.prefs.getBoolean(JotCapture.PREF_CLEAR_FIELD, false))
        host.setJotClearFieldOption(false)
        assertFalse(host.jotClearFieldOption())
    }

    // ───────────────────────── privacy ─────────────────────────

    /** An InputConnection that records every attempt to READ the field. */
    private class SpyConnection(target: InputConnection) : InputConnectionWrapper(target, true) {
        val reads = mutableListOf<String>()
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? { reads += "before"; return super.getTextBeforeCursor(n, flags) }
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? { reads += "after"; return super.getTextAfterCursor(n, flags) }
        override fun getSelectedText(flags: Int): CharSequence? { reads += "selected"; return super.getSelectedText(flags) }
    }

    private fun spy(r: TypingRig): SpyConnection {
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }
        val s = SpyConnection(f.get(r.service) as InputConnection)
        f.set(r.service, s)
        return s
    }

    private fun assertRefused(r: TypingRig, what: String) {
        val s = spy(r)
        assertEquals("$what: save refused", JotOutcome.Blocked, saveField(r))
        assertTrue("$what: nothing read from the field: ${s.reads}", s.reads.isEmpty())
        assertTrue("$what: no note written", notes(r).isEmpty())
        assertFalse("$what: quick jot refused", startJot(r))
        assertNull("$what: board not in jot mode", board(r).searchKind())
    }

    @Test fun `password fields are refused and nothing is read`() {
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        r.fieldStart("hunter2"); assertRefused(r, "text password")
    }

    @Test fun `visible web and numeric passwords are refused`() {
        val r = rig()
        for ((name, type) in listOf(
            "visible password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            "web password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
            "number password" to (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
        )) { r.startField(TypingRig.Field(type), "secret"); assertRefused(r, name) }
    }

    @Test fun `incognito (no personalised learning) fields are refused`() {
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        r.fieldStart("private browsing text"); assertRefused(r, "incognito")
    }

    @Test fun `no-suggestions fields are refused too`() {
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        r.fieldStart("username"); assertRefused(r, "no-suggestions")
    }

    @Test fun `an app on the force-incognito list is refused`() {
        val r = rig()
        AppPrivacyRules.addOrUpdateRule(RuntimeEnvironment.getApplication(), AppPrivacyRule("com.whatsapp", neverLearn = false, forceIncognito = true))
        r.fieldStart("secret chat"); assertRefused(r, "force-incognito app")
    }

    @Test fun `an app the user marked never-learn is refused`() {
        val r = rig()
        AppPrivacyRules.addOrUpdateRule(RuntimeEnvironment.getApplication(), AppPrivacyRule("com.whatsapp", neverLearn = true, forceIncognito = false))
        r.fieldStart("text"); assertRefused(r, "never-learn app")
    }

    @Test fun `an ordinary field is not refused`() {
        val r = rig(); r.fieldStart("fine")
        assertTrue(saveField(r) is JotOutcome.Saved)
    }

    // ───────────────────────── (b) quick jot ─────────────────────────

    @Test fun `quick jot routes typing into the buffer and never into the field`() {
        val r = rig(); r.fieldStart("host text")
        assertTrue(startJot(r))
        val b = board(r)
        assertEquals(KeyboardSearchKind.JOT, b.searchKind())
        assertEquals(listOf("Save ✓"), chips(r))
        type(r, "idea one"); r.settle()
        assertEquals("idea one", b.searchQuery())
        assertEquals("host text", r.text)                                    // the host field never moved
    }

    @Test fun `save files the buffer as a note and shows saved with undo and done`() {
        val r = rig(); r.fieldStart("host text")
        startJot(r); type(r, "buy milk"); tapChip(r, "Save ✓")
        val n = notes(r).single()
        assertEquals("buy milk", n.body)
        assertEquals(listOf("Undo", "Done"), chips(r))
        assertEquals("host text", r.text)
        tapChip(r, "Done")
        assertNull(board(r).searchKind())
        assertEquals(1, notes(r).size)
    }

    @Test fun `undo on the saved band deletes the note`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "oops"); tapChip(r, "Save ✓"); tapChip(r, "Undo")
        assertTrue(notes(r).isEmpty()); assertNull(board(r).searchKind())
    }

    @Test fun `enter in quick jot saves`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "via enter"); r.enter(false)
        assertEquals("via enter", notes(r).single().body)
        assertEquals("x", r.text)                                            // enter did not reach the field either
    }

    @Test fun `a jot much longer than a search term is accepted`() {
        val r = rig(); r.fieldStart("x")
        startJot(r)
        repeat(30) { type(r, "word ") }
        assertTrue(board(r).searchQuery().length > SearchModeMath.MAX_QUERY)
        tapChip(r, "Save ✓")
        assertTrue(notes(r).single().body.startsWith("word word"))
    }

    @Test fun `saving an empty jot does nothing`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); tapChip(r, "Save ✓")
        assertTrue(notes(r).isEmpty()); assertEquals(KeyboardSearchKind.JOT, board(r).searchKind())
    }

    @Test fun `close on an empty jot leaves at once`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); tapClose(r)
        assertNull(board(r).searchKind()); assertTrue(notes(r).isEmpty())
    }

    @Test fun `close on a typed jot asks first, keep typing resumes, a second close discards`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "half an idea")
        tapClose(r)
        assertEquals(KeyboardSearchKind.JOT, board(r).searchKind())          // still open
        assertEquals(listOf("Discard ✕", "Keep typing"), chips(r))
        assertEquals("half an idea", board(r).searchQuery())
        tapChip(r, "Keep typing")
        assertEquals(listOf("Save ✓"), chips(r))
        tapClose(r); tapClose(r)                                             // ask, then confirm
        assertNull(board(r).searchKind()); assertTrue("discarded means no note", notes(r).isEmpty())
    }

    @Test fun `discard chip throws the jot away`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "nope"); tapClose(r); tapChip(r, "Discard ✕")
        assertNull(board(r).searchKind()); assertTrue(notes(r).isEmpty())
    }

    @Test fun `typing during the discard question goes back to typing`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "ab"); tapClose(r)
        r.letter('c', false)
        assertEquals(listOf("Save ✓"), chips(r)); assertEquals("abc", board(r).searchQuery())
    }

    @Test fun `hardware back asks before discarding and a second back keeps typing`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "keep me")
        assertTrue(r.service.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertEquals(listOf("Discard ✕", "Keep typing"), chips(r))
        assertTrue(r.service.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertEquals(listOf("Save ✓"), chips(r)); assertEquals("keep me", board(r).searchQuery())
        assertTrue(notes(r).isEmpty())
    }

    @Test fun `hardware back on an empty jot closes it`() {
        val r = rig(); r.fieldStart("x")
        startJot(r)
        r.service.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        assertNull(board(r).searchKind())
    }

    @Test fun `backspace on an empty jot leaves, and edits the buffer otherwise`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "ab"); r.backspace(false)
        assertEquals("a", board(r).searchQuery())
        r.backspace(false); r.backspace(false)
        assertNull(board(r).searchKind())
    }

    @Test fun `a forced close never eats a typed idea`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "do not lose me")
        host<Unit>(r, "closeKeyboardSearch")                                // field change / panel / keyboard hide
        assertEquals("do not lose me", notes(r).single().body)
    }

    @Test fun `a forced close after a deliberate discard saves nothing`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "gone"); tapClose(r); tapChip(r, "Discard ✕")
        host<Unit>(r, "closeKeyboardSearch")
        assertTrue(notes(r).isEmpty())
    }

    @Test fun `a key pressed on the saved band is ordinary typing into the field`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "saved"); tapChip(r, "Save ✓")
        r.letter('q', false)
        assertNull(board(r).searchKind())
        assertEquals("xq", r.text)
        assertEquals(1, notes(r).size)
    }

    @Test fun `quick jot works on the landscape board too`() {
        val land = TypingRig.landscape(field = plainField).also { rig = it }
        land.fieldStart("x")
        assertTrue(startJot(land))
        assertEquals(KeyboardSearchKind.JOT, (land.view as NativeLandscapeKeyboardView).searchKind())
    }

    // ───────────────────────── entry points ─────────────────────────

    @Test fun `holding the jot token saves the field and shows the saved band`() {
        val r = rig(); r.fieldStart("from the token")
        host<Unit>(r, "handleNativeToolsTokenLongPress", String::class.java to "jot")
        assertEquals("from the token", notes(r).single().body)
        assertEquals(listOf("Undo", "Done"), chips(r))
        assertEquals("from the token", r.text)
    }

    @Test fun `the edit overlay's Note button saves the selection`() {
        val r = rig(); r.fieldStart("alpha beta gamma")
        r.edit.setSelection(6, 10)
        val listener = HorizKeebService::class.java.getDeclaredField("nativeListener").also { it.isAccessible = true }.get(r.service) as NativeKeyboardListener
        listener.onEditClipboardAction("note")
        assertEquals("beta", notes(r).single().body)
        assertEquals("alpha beta gamma", r.text)
    }

    @Test fun `copy from the edit overlay still copies`() {
        val r = rig(); r.fieldStart("alpha")
        val listener = HorizKeebService::class.java.getDeclaredField("nativeListener").also { it.isAccessible = true }.get(r.service) as NativeKeyboardListener
        listener.onEditClipboardAction("c")
        assertTrue(notes(r).isEmpty())
    }

    @Test fun `the jot token opens the Jot tab`() {
        val r = rig()
        host<Unit>(r, "handleNativeToolsToken", String::class.java to "jot")
        val panel = HorizKeebService::class.java.getDeclaredField("toolsPanel").also { it.isAccessible = true }.get(r.service) as NativeToolsPanel
        assertTrue(panel.isOpen); assertEquals(ToolsTabJot.ID, panel.currentTab)
    }

    @Test fun `a note is saved even when the jot buffer is closed by leaving the field`() {
        val r = rig(); r.fieldStart("x")
        startJot(r); type(r, "left midthought")
        r.service.onFinishInputView(true)
        assertEquals("left midthought", notes(r).single().body)
    }

    @Test fun `the Notes screen is reachable from the keyboard host`() {
        val r = rig()
        host<Unit>(r, "doOpenNotes")
        val started = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull(started)
        assertEquals(NotesActivity::class.java.name, started.component!!.className)
    }
}
