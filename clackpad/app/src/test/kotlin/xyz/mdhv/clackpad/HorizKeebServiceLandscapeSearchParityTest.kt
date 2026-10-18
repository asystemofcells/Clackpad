package xyz.mdhv.clackpad

import android.text.InputType
import android.view.KeyEvent
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The in-keyboard query mode (KeyboardSearchKind) and the other host-side reads of "the live board",
 * on the LANDSCAPE board, through the real [HorizKeebService] and real touches ([TypingRig]):
 *
 *  - a query typed on the landscape board must read "weff" in a field that asked for no capitals and
 *    "Weff" in one that asked for sentence capitals, never the "WEFF" the stuck-caps board produced
 *    (the user's screen recording: a search field showing "WEFF" and "E");
 *  - hardware Back must leave a landscape query exactly like it leaves a portrait one — the host
 *    only ever looked at portrait's `nativeView`, so on the landscape board Back did nothing;
 *  - the ✓ proofread chip must not be offered on top of the Complete chip on the landscape board
 *    (the host asked `nativeView` only, which a landscape-first session never builds).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
class HorizKeebServiceLandscapeSearchParityTest {

    private fun TypingRig.hostCall(name: String, vararg args: Pair<Class<*>, Any?>): Any? {
        val m = HorizKeebService::class.java.getDeclaredMethod(name, *args.map { it.first }.toTypedArray())
        m.isAccessible = true
        return m.invoke(service, *args.map { it.second }.toTypedArray())
    }

    private fun TypingRig.openSearch(kind: KeyboardSearchKind) {
        val f = HorizKeebService::class.java.getDeclaredField("rootContainer")
        f.isAccessible = true
        f.set(service, FrameLayout(service))
        val opened = hostCall(
            "doOpenKeyboardSearch",
            KeyboardSearchKind::class.java to kind, String::class.java to "", String::class.java to "",
            String::class.java to "", ToolsHost.KeyboardSearchCallback::class.java to null,
        ) as Boolean
        assertTrue("the landscape board must accept the handoff", opened)
    }

    private fun TypingRig.board(): NativeLandscapeKeyboardView = view as NativeLandscapeKeyboardView

    private fun TypingRig.back(): Boolean {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        return service.onKeyDown(KeyEvent.KEYCODE_BACK, down)
    }

    @Test
    fun `a query typed in an empty field that asked for sentence capitals is capitalised once, not stuck in caps`() {
        val r = TypingRig.landscape(field = TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        r.openSearch(KeyboardSearchKind.SMART_ACTION_APPS)
        r.typeKeys("weff")
        assertEquals("Weff", r.board().searchQuery())
        assertEquals("a query never reaches the field", "", r.text)
    }

    @Test
    fun `a query typed over a search box that asked for no capitals is lower-case`() {
        // the user's recording: the launcher's "Search apps" field has no cap flag
        val r = TypingRig.landscape(field = TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        r.openSearch(KeyboardSearchKind.SMART_ACTION_APPS)
        r.typeKeys("weff")
        assertEquals("weff", r.board().searchQuery())
        assertEquals("a query never reaches the field", "", r.text)
    }

    @Test
    fun `a query typed mid-sentence is all lower-case, and a space is literal`() {
        val r = TypingRig.landscape()
        r.fieldStart("see you")
        r.openSearch(KeyboardSearchKind.SMART_ACTION_APPS)
        r.typeKeys("e")
        assertEquals("e", r.board().searchQuery())
        r.typeKeys("ma il")
        assertEquals("ema il", r.board().searchQuery())
        r.backspace()
        r.backspace()
        assertEquals("ema ", r.board().searchQuery())
        assertEquals("see you", r.text)
    }

    @Test
    fun `hardware Back leaves a landscape query`() {
        val r = TypingRig.landscape()
        r.fieldStart("see you")
        r.openSearch(KeyboardSearchKind.SMART_ACTION_APPS)
        assertTrue(r.board().searchActive)
        assertTrue("Back must be consumed while a query is open", r.back())
        assertFalse(r.board().searchActive)
    }

    @Test
    fun `hardware Back still leaves a portrait query`() {
        val r = TypingRig.portrait()
        r.fieldStart("see you")
        val f = HorizKeebService::class.java.getDeclaredField("rootContainer")
        f.isAccessible = true
        f.set(r.service, FrameLayout(r.service))
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doOpenKeyboardSearch", KeyboardSearchKind::class.java, String::class.java, String::class.java,
            String::class.java, ToolsHost.KeyboardSearchCallback::class.java,
        )
        m.isAccessible = true
        assertTrue(m.invoke(r.service, KeyboardSearchKind.SMART_ACTION_APPS, "", "", "", null) as Boolean)
        val board = r.view as NativeKeyboardView
        assertTrue(board.searchActive)
        assertTrue(r.back())
        assertFalse(board.searchActive)
    }

    @Test
    fun `backspace on an empty landscape query leaves it, like portrait`() {
        val r = TypingRig.landscape()
        r.fieldStart("see you")
        r.openSearch(KeyboardSearchKind.SMART_ACTION_APPS)
        r.typeKeys("a")
        r.backspace()
        assertTrue(r.board().searchActive)
        r.backspace()
        assertFalse(r.board().searchActive)
    }

    @Test
    fun `the proofread chip is not offered over the Complete chip on the landscape board`() {
        val r = TypingRig.landscape()
        r.fieldStart("some text")
        val board = r.board()
        board.setPrimaryChip("Complete")
        assertTrue(board.hasPrimaryChip())
        r.hostCall("refreshProofreadChip")
        assertFalse("the two trailing chips would overlap", showProofread(board))
        board.setPrimaryChip(null)
        r.hostCall("refreshProofreadChip")
        assertTrue("with no Complete chip the ✓ chip is offered", showProofread(board))
    }

    private fun showProofread(board: NativeLandscapeKeyboardView): Boolean {
        val f = NativeLandscapeKeyboardView::class.java.getDeclaredField("showProofreadChip")
        f.isAccessible = true
        return f.getBoolean(board)
    }
}
