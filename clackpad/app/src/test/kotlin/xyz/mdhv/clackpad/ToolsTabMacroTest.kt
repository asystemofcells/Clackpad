package xyz.mdhv.clackpad

import android.graphics.Typeface
import android.os.Looper
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.time.Duration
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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

    private fun newView(widthPx: Int = 1637, heightPx: Int = 900): MacroTabView {
        val view = MacroTabView(RuntimeEnvironment.getApplication(), host, env)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
        return view
    }

    private fun touch(view: MacroTabView, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(0, 0, action, x, y, 0)
        view.onTouchEvent(e)
        e.recycle()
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
        tap(view, r.centerX() + MacroTabView.WRAP_PAD_SIDE, r.centerY()) // recRects are in wrap-local coords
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
    fun `tapping delete twice on a saved macro removes it from the store`() {
        val seedStore = MacroStore(RuntimeEnvironment.getApplication())
        seedStore.save("Keep", listOf(MacroMath.MacroStep("deleteBack")))
        seedStore.save("Gone", listOf(MacroMath.MacroStep("deleteBack")))
        val view = newView()
        val row = view.computeLayout().rows.first { it.macro.name == "Gone" }
        tap(view, row.delRect.centerX() + 30f, row.delRect.centerY())
        assertEquals("one tap only arms it", setOf("Keep", "Gone"), view.store.list().map { it.name }.toSet())
        assertEquals("Gone", view.armedDelete)
        tap(view, row.delRect.centerX() + 30f, row.delRect.centerY())
        assertEquals(listOf("Keep"), view.store.list().map { it.name })
        assertNull(view.armedDelete)
    }

    @Test
    fun `an armed delete lapses after its window, and any other tap disarms it`() {
        MacroStore(RuntimeEnvironment.getApplication()).save("Gone", listOf(MacroMath.MacroStep("deleteBack")))
        val view = newView()
        val row = view.computeLayout().rows.single()
        val x = row.delRect.centerX() + MacroTabView.WRAP_PAD_SIDE

        tap(view, x, row.delRect.centerY())
        assertEquals("Gone", view.armedDelete)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MacroTabView.DELETE_CONFIRM_MS + 100))
        assertNull(view.armedDelete)
        tap(view, x, row.delRect.centerY())
        assertEquals("a tap after the window arms again rather than deleting", 1, view.store.list().size)

        tap(view, row.playRect.centerX() + MacroTabView.WRAP_PAD_SIDE, row.playRect.centerY())
        assertNull("tapping play disarms", view.armedDelete)
        tap(view, x, row.delRect.centerY())
        assertEquals(1, view.store.list().size)
    }

    @Test
    fun `play and delete are full-row-height targets with a clear gap between their circles`() {
        MacroStore(RuntimeEnvironment.getApplication()).save("Greeting", listOf(MacroMath.MacroStep("deleteBack")))
        val row = newView().computeLayout().rows.single()
        for (r in listOf(row.playRect, row.delRect)) {
            // the whole row tall — and, with its share of the gap to the next row, 44 dp tall (round 22)
            assertTrue("${r.height()} du tall for a ${row.nameRect.height()} du row", r.height() >= row.nameRect.height() - 0.01f)
            assertTrue(r.width() >= 110f)
        }
        assertEquals("the targets abut, so no tap between them is lost", row.playRect.right, row.delRect.left, 0.01f)
        val circleGap = (row.delRect.centerX() - row.playRect.centerX()) - MacroTabView.ACT_SIZE
        assertTrue("circles at least 24du apart, was $circleGap", circleGap >= 24f)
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

    // ── The record key (Hyle's crater) ──────────────────────────────────

    @Test
    fun `the record key's hit area covers the whole crater cell and its label`() {
        val l = newView().computeLayout()
        val hit = l.recRects.single().also { assertEquals("record", it.id) }.rect
        val cell = requireNotNull(l.craterCell)
        assertTrue("hit area must contain the crater cell", hit.contains(cell))
        // the label is wrapped (round 22: BODY size, "Record new / macro" over two lines on a real font; this runner's
        // legacy text metrics make a line ~0.6 em), so: the hit area covers the label's first line at least
        assertTrue("hit area must reach below the cell to cover the label", hit.bottom >= l.heroLabelY + MacroTabView.HERO_LABEL_FONT * 0.5f)
        assertEquals(HyleRecordCrater.CELL_ASPECT, cell.height() / cell.width(), 0.001f)
        assertTrue("the key is the tab's hero, not a pill", cell.width() >= 220f)
    }

    @Test
    fun `tapping the crater's corner or its label starts recording`() {
        val corner = newView()
        val cell = requireNotNull(corner.computeLayout().craterCell)
        tap(corner, cell.left + 6f + MacroTabView.WRAP_PAD_SIDE, cell.top + 6f)
        assertTrue(MacroRecorder.recording)
        MacroRecorder.discard()
        resetMacroNamingStateForTest()

        val label = newView()
        val l = label.computeLayout()
        tap(label, l.heroW / 2f + MacroTabView.WRAP_PAD_SIDE, l.heroLabelY + MacroTabView.HERO_LABEL_FONT / 2f)
        assertTrue(MacroRecorder.recording)
        assertEquals(MacroTabView.UiState.RECORDING, label.uiState)
    }

    @Test
    fun `a tap beside the record key, in the gap before the how-to, does nothing`() {
        val view = newView()
        val l = view.computeLayout()
        val cell = requireNotNull(l.craterCell)
        tap(view, l.heroW + MacroTabView.COL_GAP / 2f + MacroTabView.WRAP_PAD_SIDE, cell.centerY())
        assertFalse(MacroRecorder.recording)
        assertEquals(MacroTabView.UiState.IDLE, view.uiState)
        assertFalse(env.closed)
    }

    @Test
    fun `pressing the crater shows its pressed look until the finger lifts`() {
        val view = newView()
        val cell = requireNotNull(view.computeLayout().craterCell)
        val x = cell.centerX() + MacroTabView.WRAP_PAD_SIDE
        touch(view, MotionEvent.ACTION_DOWN, x, cell.centerY())
        assertTrue(view.craterPressed)
        assertFalse("nothing happens until the finger lifts", MacroRecorder.recording)
        touch(view, MotionEvent.ACTION_UP, x, cell.centerY())
        assertFalse(view.craterPressed)
        assertTrue(MacroRecorder.recording)
    }

    @Test
    fun `dragging off the crater releases it without recording`() {
        val view = newView()
        val cell = requireNotNull(view.computeLayout().craterCell)
        val x = cell.centerX() + MacroTabView.WRAP_PAD_SIDE
        touch(view, MotionEvent.ACTION_DOWN, x, cell.centerY())
        touch(view, MotionEvent.ACTION_MOVE, x, cell.centerY() + 120f)
        assertFalse(view.craterPressed)
        touch(view, MotionEvent.ACTION_UP, x, cell.centerY() + 120f)
        assertFalse(MacroRecorder.recording)
    }

    @Test
    fun `pressing a how-to step does not press the crater`() {
        val view = newView()
        val l = view.computeLayout()
        touch(view, MotionEvent.ACTION_DOWN, l.colX + 200f + MacroTabView.WRAP_PAD_SIDE, l.howtoStartY + 10f)
        assertFalse(view.craterPressed)
        assertFalse("only the key ticks", host.calls.contains("vibrate(key)"))
    }

    @Test
    fun `the crater ticks under the finger, and starting a recording buzzes`() {
        val view = newView()
        val cell = requireNotNull(view.computeLayout().craterCell)
        val x = cell.centerX() + MacroTabView.WRAP_PAD_SIDE
        touch(view, MotionEvent.ACTION_DOWN, x, cell.centerY())
        assertEquals("the press itself is felt, before the lift", listOf("vibrate(key)"), host.calls)
        touch(view, MotionEvent.ACTION_UP, x, cell.centerY())
        assertEquals(listOf("vibrate(key)", "vibrate(action)"), host.calls)
    }

    @Test
    fun `Stop ticks once on the press, not again when naming opens`() {
        MacroRecorder.start()
        val view = newView()
        val cell = requireNotNull(view.computeLayout().craterCell)
        tap(view, cell.centerX() + MacroTabView.WRAP_PAD_SIDE, cell.centerY())
        assertEquals(1, host.calls.count { it.startsWith("vibrate(") })
        assertEquals(MacroTabView.UiState.NAMING, view.uiState)
    }

    @Test
    fun `the crater's accent ring is on only while recording, and Stop reuses the same key`() {
        val view = newView()
        val idleRect = view.computeLayout().recRects.single().rect
        assertFalse(view.craterOn)

        tapRect(view, "record")
        assertTrue(view.craterOn)
        val l = view.computeLayout()
        assertEquals(listOf("stop"), l.recRects.map { it.id })
        assertEquals("Stop is the same key, so its hit area starts where Record's did", idleRect.top, l.recRects.single().rect.top, 0.01f)
        assertTrue(l.recRects.single().rect.contains(requireNotNull(l.craterCell)))

        tapRect(view, "stop")
        assertFalse(view.craterOn)
        assertNull("naming replaces the key with the name field", view.computeLayout().craterCell)
    }

    @Test
    fun `the recording dot blinks at the kit's 450ms REC cadence`() {
        MacroRecorder.start()
        val view = newView()
        val period = HyleRecordCrater.BLINK_MS
        view.blinkClock = { 0L }
        assertTrue(view.recDotLit())
        view.blinkClock = { period - 1 }
        assertTrue(view.recDotLit())
        view.blinkClock = { period }
        assertFalse(view.recDotLit())
        view.blinkClock = { 2 * period }
        assertTrue(view.recDotLit())
    }

    @Test
    fun `the how-to sits beside the key on a wide body and under it on a narrow one`() {
        val wide = newView().computeLayout()
        assertTrue(wide.showHowto)
        assertTrue(wide.colX >= wide.heroW)
        assertEquals(wide.recRects.single().rect.top, wide.howtoHdrY, 0.01f)

        val narrow = newView(widthPx = 800).computeLayout()
        assertEquals(0f, narrow.colX, 0.01f)
        assertTrue(narrow.howtoHdrY > narrow.recRects.single().rect.bottom)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real font metrics: the label must fit under the key
    fun `the crater sits flush with the content's left edge`() {
        val l = newView().computeLayout()
        val cell = requireNotNull(l.craterCell)
        assertEquals(0f, cell.left, 0.01f)
        assertEquals("the hero is no wider than the key", cell.width(), l.heroW, 0.01f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `on the short landscape body the key gives way so its wrapped label is not cut off`() {
        // round 22: "Record new / macro" at the scale's BODY size is two lines; on the ~455 du landscape body the 320 du key
        // plus both lines ran past the bottom edge, so the second line was cut. The key takes the height that is left.
        val tall = newView().computeLayout()
        val short = newView(heightPx = 455).computeLayout()
        val cell = requireNotNull(short.craterCell)
        val hit = short.recRects.single().rect
        assertTrue("the key and its label end at ${hit.bottom} du of 455", hit.bottom <= 455f - MacroTabView.WRAP_PAD_BOTTOM + 0.5f)
        assertTrue("the key stays the hero: ${cell.width()} du", cell.width() >= MacroTabView.CRATER_MIN_W - 0.01f)
        assertTrue("and is smaller than on a tall body (${tall.craterCell!!.width()})", cell.width() < tall.craterCell!!.width())
        assertEquals("centred over its label", short.heroW / 2f, cell.centerX(), 0.01f)
        assertTrue("the label hangs under the key", short.heroLabelY >= cell.bottom)
    }

    private fun seedMacros(n: Int) {
        val store = MacroStore(RuntimeEnvironment.getApplication())
        for (i in 1..n) store.save("Macro $i", listOf(MacroMath.MacroStep("deleteBack")))
    }

    @Test
    fun `once something is saved the list takes the column beside the key and the how-to steps aside`() {
        seedMacros(3)
        val l = newView().computeLayout()
        assertFalse(l.showHowto)
        assertEquals(l.recRects.single().rect.top, l.hdr2Y, 0.01f)
        assertTrue(l.rows.all { it.nameRect.left >= l.heroW })
        assertFalse("a one-line hint replaces the how-to", l.hintY.isNaN())
    }

    /** A phone's tools body is about 650du tall (482px at 1215px wide). */
    @Test
    fun `three saved rows fit in a phone-sized body while idle and while recording`() {
        seedMacros(3)
        val bodyH = 650f
        val idle = newView().computeLayout()
        assertEquals(3, idle.rows.size)
        assertTrue("idle rows end at ${idle.rows.last().nameRect.bottom}", idle.rows.all { it.nameRect.bottom <= bodyH })

        MacroRecorder.start()
        val rec = newView().computeLayout()
        assertTrue("recording rows end at ${rec.rows.last().nameRect.bottom}", rec.rows.all { it.nameRect.bottom <= bodyH })
        assertTrue(rec.recRects.single().rect.bottom <= bodyH)
    }

    @Test
    fun `naming lays the field, Save and Discard across the full width`() {
        seedMacros(1)
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        val view = newView()
        tapRect(view, "stop")
        val l = view.computeLayout()
        val field = requireNotNull(l.nameInputRect)
        val discard = l.recRects.first { it.id == "discard" }.rect
        assertEquals(0f, field.left, 0.01f)
        assertEquals(1637f - 2 * MacroTabView.WRAP_PAD_SIDE, discard.right, 0.01f)
        assertTrue(field.width() > 1000f)
        assertTrue("the list follows below the naming band", l.hdr2Y > field.bottom)
        assertTrue("the stop-recording hint is moot once stopped", l.hintY.isNaN())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a name of the maximum length fits the naming field without ellipsis`() {
        MacroRecorder.start()
        val view = newView()
        tapRect(view, "stop")
        val field = requireNotNull(view.computeLayout().nameInputRect)
        val paint = TextPaint().apply { typeface = Typeface.SANS_SERIF; textSize = MacroTabView.FIELD_FONT }
        // 24 capital W's (the pathological case) no longer fit the field at the scale's BODY size (the field ellipsizes
        // them); a 24-character name with real letters does
        val name = "Quarterly report summary"
        assertEquals(MacroTabView.NAME_MAX_LEN, name.length)
        val widest = paint.measureText(name)
        assertTrue("$widest du of text in a ${field.width()} du field", widest <= field.width() - 2 * MacroTabView.FIELD_PAD_H)
    }

    @Test
    fun `text is sized for a phone`() {
        assertTrue(MacroTabView.STEP_FONT >= 36f)
        assertTrue(MacroTabView.HDR_FONT >= 30f)
        assertTrue(MacroTabView.EMPTY_FONT >= 32f)
        assertTrue(MacroTabView.NAME_FONT >= 36f)
        assertTrue(MacroTabView.FIELD_FONT >= 36f)
    }

    @Test
    fun `TalkBack can reach and press the record key and each row's play and delete`() {
        MacroStore(RuntimeEnvironment.getApplication()).save("Greeting", listOf(MacroMath.MacroStep("commitText", listOf("hi"))))
        val view = newView()
        val p = view.accessibilityNodeProvider
        val root = p.createAccessibilityNodeInfo(View.NO_ID)!!
        val labels = (0 until root.childCount).map { p.createAccessibilityNodeInfo(it)!!.contentDescription.toString() }
        assertEquals(listOf("Record new macro", "Play Greeting", "Delete Greeting"), labels)

        assertTrue(p.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(host.calls.contains("commitText(hi)"))
        assertTrue("TalkBack's own focus-then-activate is the confirmation", p.performAction(2, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(view.store.list().isEmpty())

        assertTrue(p.performAction(0, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(MacroRecorder.recording)
        val stop = p.createAccessibilityNodeInfo(0)!!.contentDescription.toString()
        assertEquals("Stop recording, 0 steps recorded", stop)
    }

    @Test
    fun `reopening while MacroRecorder is still recording lands on the RECORDING row`() {
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        val view = newView() // constructed fresh, as if the panel were just reopened
        assertEquals(MacroTabView.UiState.RECORDING, view.uiState)
    }
}
