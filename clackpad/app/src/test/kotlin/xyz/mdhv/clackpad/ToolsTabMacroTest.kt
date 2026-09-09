package xyz.mdhv.clackpad

import android.view.MotionEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Interaction coverage for [MacroTabView] — [ToolsTabMacroRenderTest] covers
 * pixel/screenshot parity (gated, `-Dskinparity=1`); this class drives real
 * touch events through [MacroTabView.onTouchEvent] and asserts on the
 * resulting [MacroRecorder]/[MacroStore]/[ToolsHost] side effects, using the
 * `internal` seams [MacroTabView] exposes for exactly this purpose (see that
 * class's own doc on why — same-module associated compilation, no
 * reflection needed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabMacroTest {

    private class FakeHost(private val acceptSearch: Boolean = true) : ToolsHost {
        val calls = mutableListOf<String>()
        /** round-7/item4 — the callback the naming field last handed to
         *  [openKeyboardSearch], so a test can drive it exactly like the
         *  real keyboard would (`onQueryChanged`/`onDone`). */
        var searchCallback: ToolsHost.KeyboardSearchCallback? = null
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind,
            tabId: String,
            placeholder: String,
            initialQuery: String,
            callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean {
            calls += "openKeyboardSearch($kind,$tabId,$placeholder,$initialQuery)"
            searchCallback = callback
            return acceptSearch
        }
        override fun commitText(text: String) { calls += "commitText($text)" }
        override fun commitPastedText(text: String) { calls += "commitPastedText($text)" }
        override fun vibrate(type: String) { calls += "vibrate($type)" }
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false, aiAvailable = true, onlineGifAllowed = true,
        )
        override fun typeKey(ch: String) { calls += "typeKey($ch)" }
        override fun deleteBack() { calls += "deleteBack()" }
        override fun deleteForward() { calls += "deleteForward()" }
        override fun moveCursor(steps: Int) { calls += "moveCursor($steps)" }
        override fun moveCursorVert(steps: Int) { calls += "moveCursorVert($steps)" }
        override fun selectExtend(steps: Int) { calls += "selectExtend($steps)" }
        override val proUnlocked: Boolean = true
        override fun translateTargetLabel(): String = "Spanish"
    }

    private class FakeEnv(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        var closed = false
        var switchedTo: String? = null
        override fun closePanel() { closed = true }
        override fun switchTab(id: String) { switchedTo = id }
    }

    private lateinit var host: FakeHost
    private lateinit var env: FakeEnv

    @Before
    fun setUp() {
        MacroRecorder.discard()
        MacroRecorder.listener = null
        resetMacroNamingStateForTest()
        host = FakeHost()
        env = FakeEnv(host)
    }

    @After
    fun tearDown() {
        MacroRecorder.discard()
        MacroRecorder.listener = null
        resetMacroNamingStateForTest()
    }

    private fun newView(): MacroTabView {
        val view = MacroTabView(RuntimeEnvironment.getApplication(), host, env)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1637, 900)
        return view
    }

    private fun tap(view: MacroTabView, x: Float, y: Float) {
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun tapRect(view: MacroTabView, id: String) {
        val r = view.computeLayout().recRects.first { it.id == id }.rect
        tap(view, r.centerX() + 30f, r.centerY()) // + WRAP_PAD_SIDE (30) — recRects are in wrap-local coords
    }

    @Test
    fun `tapping Record new macro starts MacroRecorder and closes the panel`() {
        val view = newView()
        assertEquals(MacroTabView.UiState.IDLE, view.uiState)
        tapRect(view, "record")
        assertTrue(MacroRecorder.recording)
        assertEquals(MacroTabView.UiState.RECORDING, view.uiState)
        assertTrue(env.closed)
    }

    @Test
    fun `tapping Stop halts recording and moves to the naming state`() {
        val view = newView()
        tapRect(view, "record")
        MacroRecorder.record("commitText", "typed while panel was closed")
        tapRect(view, "stop")
        assertFalse(MacroRecorder.recording)
        assertEquals(MacroTabView.UiState.NAMING, view.uiState)
        // The captured step is still sitting in MacroRecorder.steps — Save/Discard decide its fate.
        assertEquals(1, MacroRecorder.steps.size)
    }

    @Test
    fun `Save with a blank name discards silently — nothing is persisted`() {
        val view = newView()
        tapRect(view, "record")
        MacroRecorder.record("deleteBack")
        tapRect(view, "stop")
        view.nameText = "" // default — user typed nothing
        tapRect(view, "save")
        assertEquals(MacroTabView.UiState.IDLE, view.uiState)
        assertTrue(view.store.list().isEmpty())
    }

    @Test
    fun `Save with a name persists the recorded steps under that name`() {
        val view = newView()
        tapRect(view, "record")
        MacroRecorder.record("commitText", "Best,\nAlex")
        tapRect(view, "stop")
        view.nameText = "Sign-off"
        tapRect(view, "save")
        assertEquals(MacroTabView.UiState.IDLE, view.uiState)
        val saved = view.store.get("Sign-off")
        assertEquals(listOf(MacroMath.MacroStep("commitText", listOf("Best,\nAlex"))), saved?.steps)
    }

    @Test
    fun `Discard drops the recording without saving, even with a name typed`() {
        val view = newView()
        tapRect(view, "record")
        MacroRecorder.record("deleteBack")
        tapRect(view, "stop")
        view.nameText = "Should not be saved"
        tapRect(view, "discard")
        assertEquals(MacroTabView.UiState.IDLE, view.uiState)
        assertNull(view.store.get("Should not be saved"))
    }

    /** round-7/item4 — the naming mini-keyboard is gone; "Stop" now hands the
     *  query to the REAL keyboard ([ToolsHost.openKeyboardSearch] with
     *  [KeyboardSearchKind.TEXT]), and [MacroTabView] receives its
     *  keystrokes/Done back through [ToolsHost.KeyboardSearchCallback] —
     *  exactly the interface [FakeHost.searchCallback] captures here. */
    @Test
    fun `tapping Stop hands the name to the real keyboard, which fills nameText live`() {
        val view = newView()
        tapRect(view, "record")
        MacroRecorder.record("deleteBack")
        tapRect(view, "stop")
        assertEquals("", view.nameText)
        assertTrue(
            "Stop must hand the naming query to the keyboard",
            host.calls.any { it.startsWith("openKeyboardSearch(TEXT,${ToolsTabMacro.ID},") },
        )

        val cb = requireNotNull(host.searchCallback) { "openKeyboardSearch must pass a callback" }
        cb.onQueryChanged("a")
        assertEquals("a", view.nameText)
        cb.onQueryChanged("ab")
        assertEquals("ab", view.nameText)
        cb.onQueryChanged("")
        assertEquals("", view.nameText)
    }

    /** Enter (or the results row's "Done" chip) is the AUTHORITATIVE final
     *  write — see [MacroTabView.onDone]'s own doc for why it doesn't just
     *  rely on the last [onQueryChanged]. It fills the field; it does not
     *  save by itself — the tab, visible again, still needs its own "Save"
     *  tapped. */
    @Test
    fun `Done fills nameText but does not save by itself`() {
        val view = newView()
        tapRect(view, "record")
        MacroRecorder.record("commitText", "Best,\nAlex")
        tapRect(view, "stop")
        val cb = requireNotNull(host.searchCallback)

        cb.onDone("Sign-off")

        assertEquals("Sign-off", view.nameText)
        assertEquals("nothing is saved until Save is tapped", MacroTabView.UiState.NAMING, view.uiState)
        assertTrue(view.store.list().isEmpty())

        tapRect(view, "save")
        assertEquals(listOf(MacroMath.MacroStep("commitText", listOf("Best,\nAlex"))), view.store.get("Sign-off")?.steps)
    }

    @Test
    fun `tapping play on a saved macro replays it through ToolsHost and vibrates`() {
        // Seeded BEFORE construction: MacroTabView.refresh() only reads the
        // store once, at init — a save() through a view's own `store`
        // AFTER construction (as opposed to a real Save-button tap, which
        // calls refresh() itself) would never appear in that view's
        // already-cached `macros` list. See MacroTabView.refresh()'s doc.
        MacroStore(RuntimeEnvironment.getApplication())
            .save("Greeting", listOf(MacroMath.MacroStep("commitText", listOf("hi")), MacroMath.MacroStep("deleteBack")))
        val view = newView()
        val row = view.computeLayout().rows.first { it.macro.name == "Greeting" }
        tap(view, row.playRect.centerX() + 30f, row.playRect.centerY())
        assertEquals(listOf("commitText(hi)", "deleteBack()", "vibrate(action)"), host.calls)
    }

    @Test
    fun `tapping delete on a saved macro removes it from the store`() {
        val seedStore = MacroStore(RuntimeEnvironment.getApplication())
        seedStore.save("Keep", listOf(MacroMath.MacroStep("deleteBack")))
        seedStore.save("Gone", listOf(MacroMath.MacroStep("deleteBack")))
        val view = newView()
        val row = view.computeLayout().rows.first { it.macro.name == "Gone" }
        tap(view, row.delRect.centerX() + 30f, row.delRect.centerY())
        assertEquals(listOf("Keep"), view.store.list().map { it.name })
    }

    @Test
    fun `a saved macro's row label shows its name and step count`() {
        MacroStore(RuntimeEnvironment.getApplication())
            .save("Three steps", listOf(MacroMath.MacroStep("deleteBack"), MacroMath.MacroStep("deleteBack"), MacroMath.MacroStep("deleteBack")))
        val view = newView()
        val row = view.computeLayout().rows.first()
        assertEquals("Three steps", row.macro.name)
        assertEquals(3, row.macro.steps.size)
    }

    @Test
    fun `reopening while MacroRecorder is still recording lands on the RECORDING row`() {
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        val view = newView() // constructed fresh, as if the panel were just reopened
        assertEquals(MacroTabView.UiState.RECORDING, view.uiState)
    }
}
