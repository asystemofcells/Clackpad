package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import android.view.View
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ROUND 5 / item 1 — the HOST half of the in-keyboard query mode: what a
 * results-row tap actually DOES.
 *
 * [NativeKeyboardViewSearchModeTest] pins that the board captures the query
 * and merely REPORTS a tapped hit; this pins the other side of that contract
 * — an emoji really lands in the field (through a real [InputConnection], as
 * authored text) and really joins the recents tray, and a headword really
 * opens [NativeDefineSheet] rather than being typed anywhere.
 *
 * Same fixture technique as [HorizKeebServiceDefineSheetTest]: a real
 * EditText-backed connection wrapped in a recorder and installed via
 * `mStartedInputConnection`, with the private glue reached by reflection
 * because the alternative is standing up a whole input view to test a
 * two-line method.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceSearchModeTest {

    private class RecordingInputConnection(target: InputConnection) : InputConnectionWrapper(target, true) {
        val calls = mutableListOf<String>()
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            calls.add("commitText($text)")
            return super.commitText(text, newCursorPosition)
        }
    }

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun attachField(service: HorizKeebService, text: String): Pair<EditText, RecordingInputConnection> {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val real = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.searchtest" }))
        val recording = RecordingInputConnection(real)
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        f.set(service, recording)
        return editText to recording
    }

    private fun resultTap(service: HorizKeebService, kind: KeyboardSearchKind, value: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doSearchResultTap", KeyboardSearchKind::class.java, String::class.java,
        )
        m.isAccessible = true
        m.invoke(service, kind, value)
    }

    private fun openKeyboardSearch(
        service: HorizKeebService,
        kind: KeyboardSearchKind,
        tabId: String = "test",
        placeholder: String = "",
        initialQuery: String = "",
        callback: ToolsHost.KeyboardSearchCallback? = null,
    ): Boolean {
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doOpenKeyboardSearch",
            KeyboardSearchKind::class.java, String::class.java, String::class.java, String::class.java,
            ToolsHost.KeyboardSearchCallback::class.java,
        )
        m.isAccessible = true
        return m.invoke(service, kind, tabId, placeholder, initialQuery, callback) as Boolean
    }

    private fun defineSheet(service: HorizKeebService): NativeDefineSheet? {
        val f = HorizKeebService::class.java.getDeclaredField("defineSheet")
        f.isAccessible = true
        return f.get(service) as? NativeDefineSheet
    }

    /** `doOpenDefineSheet` mounts the sheet into the service's own root
     *  container, which only exists once a real input view has been built.
     *  This fixture never builds one (that would be testing the mounting, not
     *  the routing), so it installs a bare container for the sheet to land
     *  in — the same "reach the glue, not the plumbing" shortcut
     *  [HorizKeebServiceDefineSheetTest] takes for the sheet itself. */
    private fun installRootContainer(service: HorizKeebService) {
        val f = HorizKeebService::class.java.getDeclaredField("rootContainer")
        f.isAccessible = true
        f.set(service, android.widget.FrameLayout(service))
    }

    /** round-7/item4 — a real, laid-out [NativeKeyboardView], installed as
     *  the service's own `nativeView` field, for the tests below that need
     *  [HorizKeebService.doSearchResultTap]'s real index-resolution against
     *  `nativeView.searchResults()` (there is otherwise no board at all in
     *  this fixture — see this class's own doc). */
    private fun installNativeView(service: HorizKeebService): NativeKeyboardView {
        val view = NativeKeyboardView(service)
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1637, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val f = HorizKeebService::class.java.getDeclaredField("nativeView")
        f.isAccessible = true
        f.set(service, view)
        return view
    }

    /** round-7/item4 — sets the private `activeSearchCallback` directly,
     *  same "reach the glue, not the plumbing" shortcut as
     *  [installRootContainer]: [doSearchQuery]/[doSearchResultTap] read this
     *  field regardless of whether [doOpenKeyboardSearch] itself succeeded
     *  (which needs a mounted [NativeKeyboardView] this fixture doesn't
     *  always build), so tests that only care about the RELAY don't need one. */
    private fun setActiveSearchCallback(service: HorizKeebService, callback: ToolsHost.KeyboardSearchCallback) {
        val f = HorizKeebService::class.java.getDeclaredField("activeSearchCallback")
        f.isAccessible = true
        f.set(service, callback)
    }

    private fun searchQuery(service: HorizKeebService, kind: KeyboardSearchKind, query: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod("doSearchQuery", KeyboardSearchKind::class.java, String::class.java)
        m.isAccessible = true
        m.invoke(service, kind, query)
    }

    private fun setPrivateField(service: HorizKeebService, name: String, value: Any?) {
        val f = HorizKeebService::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(service, value)
    }

    /** round-9/item1 — a real, laid-out [NativeLandscapeKeyboardView],
     *  installed as the service's own `nativeLandscapeView` field, the same
     *  "reach the glue, not the plumbing" shortcut [installNativeView] takes
     *  for portrait — driving [HorizKeebService]'s ROUTING (which board a
     *  search's reads/writes land on), not the mounting. */
    private fun installLandscapeView(service: HorizKeebService): NativeLandscapeKeyboardView {
        val view = NativeLandscapeKeyboardView(service)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        setPrivateField(service, "nativeLandscapeView", view)
        return view
    }

    // ── emoji ────────────────────────────────────────────────────────────

    @Test
    fun `tapping an emoji result commits it into the field`() {
        val service = newService()
        val (editText, ic) = attachField(service, "hey ")

        resultTap(service, KeyboardSearchKind.EMOJI, "😀")

        assertEquals("hey 😀", editText.text.toString())
        assertEquals(listOf("commitText(😀)"), ic.calls)
    }

    /** A search hit and a browsed one are the same choice as far as "what did
     *  I use recently" goes — the Emoji tab's own grid records the same way. */
    @Test
    fun `a picked emoji joins the recents tray`() {
        val service = newService()
        attachField(service, "")
        // A distinctive glyph, so this can't pass on a pre-seeded tray.
        resultTap(service, KeyboardSearchKind.EMOJI, "🦑")

        assertEquals("🦑", EmojiCatalog.recentEmoji(service).firstOrNull())
    }

    // ── dictionary ───────────────────────────────────────────────────────

    /** A headword is a thing to READ, not to type: it opens the definition
     *  sheet and leaves the field alone. */
    @Test
    fun `tapping a headword opens the definition sheet and types nothing`() {
        val service = newService()
        val (editText, ic) = attachField(service, "I am ")
        installRootContainer(service)

        resultTap(service, KeyboardSearchKind.DICT, "happy")

        assertEquals("I am ", editText.text.toString())
        assertTrue("a headword must never be committed into the field", ic.calls.isEmpty())
        val sheet = defineSheet(service)
        assertTrue("the definition sheet should be up", sheet?.isOpen == true)
        assertEquals("happy", sheet?.currentWord())
    }

    // ── round-7/item4 — CLIP/STICKERS/GIF/TEXT relay to the tab's own callback ──

    private class RecordingCallback : ToolsHost.KeyboardSearchCallback {
        val queries = mutableListOf<String>()
        val resultTaps = mutableListOf<Int>()
        val dones = mutableListOf<String>()
        override fun onQueryChanged(query: String) { queries += query }
        override fun onResultTap(index: Int) { resultTaps += index }
        override fun onDone(query: String) { dones += query }
    }

    /** The four new kinds run NO search of their own on the host — every
     *  keystroke relays straight to the tab's own callback, EMPTY query
     *  included (unlike EMOJI/DICT, which blank the row on an empty query —
     *  see [HorizKeebService.doSearchQuery]'s own doc: "browse everything" is
     *  a real query for these four). */
    @Test
    fun `a query for the four tab-owned kinds relays straight to the callback, empty included`() {
        val service = newService()
        val cb = RecordingCallback()
        setActiveSearchCallback(service, cb)

        searchQuery(service, KeyboardSearchKind.CLIP, "cat")
        searchQuery(service, KeyboardSearchKind.STICKERS, "")

        assertEquals(listOf("cat", ""), cb.queries)
    }

    /** A tapped result is resolved to its INDEX in the board's own
     *  last-pushed list and handed to the callback, not the raw label — the
     *  tab never has to reverse-parse what it just showed — and the search
     *  exits right after, same as a tap on the tab's own grid always did. */
    @Test
    fun `tapping a tab-owned result reports its index to the callback, then exits`() {
        val service = newService()
        installRootContainer(service)
        val view = installNativeView(service)
        val cb = RecordingCallback()
        setActiveSearchCallback(service, cb)
        view.openSearch(KeyboardSearchKind.STICKERS)
        view.setSearchResults(listOf("cat.png", "dog.png", "fox.png"))

        resultTap(service, KeyboardSearchKind.STICKERS, "dog.png")

        assertEquals(listOf(1), cb.resultTaps)
        assertFalse("a one-shot pick must leave query mode", view.searchActive)
    }

    /** TEXT's one result IS "done" — tapping it hands back the live buffer,
     *  not the chip's own label. */
    @Test
    fun `tapping TEXT's Done chip hands back the live query, not the chip label`() {
        val service = newService()
        installRootContainer(service)
        val view = installNativeView(service)
        val cb = RecordingCallback()
        setActiveSearchCallback(service, cb)
        view.openSearch(KeyboardSearchKind.TEXT, seed = "my macro")
        view.setSearchResults(listOf("Done ✓"))

        resultTap(service, KeyboardSearchKind.TEXT, "Done ✓")

        assertEquals(listOf("my macro"), cb.dones)
    }

    // ── round-9/item1 — the LANDSCAPE board can host the search too ───────

    /** The landscape twin of `tapping a tab-owned result reports its index
     *  to the callback, then exits`: the same routing, but through
     *  [HorizKeebService.activeBoardView]'s landscape branch — pins that
     *  [HorizKeebService] reads/writes the LIVE board's own search state
     *  ([NativeLandscapeKeyboardView.searchResults]/`searchQuery`), not
     *  always portrait's `nativeView`, once the refusal is gone. */
    @Test
    @Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
    fun `a landscape board hosts the search and routes a tapped result to the callback`() {
        val service = newService()
        installRootContainer(service)
        val view = installLandscapeView(service)
        val cb = RecordingCallback()

        val opened = openKeyboardSearch(service, KeyboardSearchKind.STICKERS, tabId = "sticker", callback = cb)
        assertTrue("the landscape board must accept the handoff", opened)
        assertTrue(view.searchActive)

        setActiveSearchCallback(service, cb)
        view.setSearchResults(listOf("cat.png", "dog.png", "fox.png"))

        resultTap(service, KeyboardSearchKind.STICKERS, "dog.png")

        assertEquals(listOf(1), cb.resultTaps)
        assertFalse("a one-shot pick must leave query mode", view.searchActive)
    }

    // ── the handoff itself ───────────────────────────────────────────────

    /** No native board mounted (this fixture never calls `onCreateInputView`)
     *  means nothing to hand the query to — the honest answer is "no", not a
     *  closed panel over a keyboard that isn't searching — for every kind,
     *  tab-owned ones included. */
    @Test
    fun `a handoff with no board to hand it to is refused`() {
        val service = newService()
        assertFalse(openKeyboardSearch(service, KeyboardSearchKind.EMOJI))
        assertFalse(openKeyboardSearch(service, KeyboardSearchKind.DICT))
        assertFalse(openKeyboardSearch(service, KeyboardSearchKind.CLIP, tabId = "clip"))
        assertFalse(openKeyboardSearch(service, KeyboardSearchKind.STICKERS, tabId = "sticker"))
        assertFalse(openKeyboardSearch(service, KeyboardSearchKind.GIF, tabId = "gif"))
        assertFalse(openKeyboardSearch(service, KeyboardSearchKind.TEXT, tabId = "macro"))
    }
}
