package xyz.mdhv.clackpad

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
 * Coverage for [MacroMath] (pure JSON/step shaping + playback dispatch),
 * [MacroStore] (the `SharedPreferences`-backed persistence layer), and
 * [MacroRecorder] (the process-wide recording singleton). One
 * `@RunWith(RobolectricTestRunner)` class covers all three — [MacroMath]'s
 * own functions need no Android runtime at all, but [MacroStore] needs a
 * real (Robolectric-shadowed) `Context`/`SharedPreferences`, and putting
 * them in one file matches this file's own naming (`MacroStore*`, per this
 * wave's house rules on test file names).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MacroStoreTest {

    @Before
    fun resetRecorder() {
        MacroRecorder.discard()
        MacroRecorder.listener = null
    }

    @After
    fun tearDown() {
        MacroRecorder.discard()
        MacroRecorder.listener = null
    }

    // ── MacroMath — step/macro JSON round trip ─────────────────────────

    @Test
    fun `HOOK_METHODS names all six ToolsHost playback primitives, commitText included`() {
        assertEquals(
            listOf("commitText", "typeKey", "deleteBack", "deleteForward", "moveCursor", "moveCursorVert", "selectExtend"),
            MacroMath.HOOK_METHODS,
        )
    }

    @Test
    fun `encodeSteps then decodeSteps round-trips string and int args`() {
        val steps = listOf(
            MacroMath.MacroStep("commitText", listOf("hi")),
            MacroMath.MacroStep("moveCursor", listOf(-3)),
            MacroMath.MacroStep("deleteBack", emptyList()),
        )
        val json = MacroMath.encodeSteps(steps).toString()
        val decoded = MacroMath.decodeSteps(json)
        assertEquals(steps, decoded)
    }

    @Test
    fun `decodeSteps tolerates malformed entries by skipping them`() {
        val json = """[{"m":"commitText","a":["ok"]}, "not an object", {"a":["missing m"]}, {"m":"deleteBack","a":[]}]"""
        val decoded = MacroMath.decodeSteps(json)
        assertEquals(listOf(MacroMath.MacroStep("commitText", listOf("ok")), MacroMath.MacroStep("deleteBack", emptyList())), decoded)
    }

    @Test
    fun `decodeSteps on unparsable JSON returns an empty list`() {
        assertTrue(MacroMath.decodeSteps("not json").isEmpty())
    }

    @Test
    fun `encodeMacros then decodeMacros round-trips name and steps in save order`() {
        val macros = listOf(
            MacroMath.Macro("Sign-off", listOf(MacroMath.MacroStep("commitText", listOf("Best,\nA")))),
            MacroMath.Macro("Delete word", listOf(MacroMath.MacroStep("deleteBack"), MacroMath.MacroStep("deleteBack"))),
        )
        val json = MacroMath.encodeMacros(macros)
        assertEquals(macros, MacroMath.decodeMacros(json))
    }

    @Test
    fun `decodeMacros skips entries missing a name`() {
        val json = """[{"steps":[]}, {"name":"ok","steps":[]}]"""
        val decoded = MacroMath.decodeMacros(json)
        assertEquals(1, decoded.size)
        assertEquals("ok", decoded[0].name)
    }

    // ── MacroMath.play — playback dispatch against a fake ToolsHost ────

    private class RecordingHost : ToolsHost {
        val calls = mutableListOf<String>()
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
        override fun dictLang(): String = "en"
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

    @Test
    fun `play replays each step against the matching ToolsHost method, in order`() {
        val host = RecordingHost()
        val steps = listOf(
            MacroMath.MacroStep("commitText", listOf("Hello")),
            MacroMath.MacroStep("typeKey", listOf("!")),
            MacroMath.MacroStep("deleteBack"),
            MacroMath.MacroStep("deleteForward"),
            MacroMath.MacroStep("moveCursor", listOf(-2)),
            MacroMath.MacroStep("moveCursorVert", listOf(1)),
            MacroMath.MacroStep("selectExtend", listOf(3)),
        )
        MacroMath.play(host, steps)
        assertEquals(
            listOf(
                "commitText(Hello)", "typeKey(!)", "deleteBack()", "deleteForward()",
                "moveCursor(-2)", "moveCursorVert(1)", "selectExtend(3)",
            ),
            host.calls,
        )
    }

    @Test
    fun `play silently skips an unrecognised step method`() {
        val host = RecordingHost()
        MacroMath.play(host, listOf(MacroMath.MacroStep("someFutureHook", listOf("x")), MacroMath.MacroStep("deleteBack")))
        assertEquals(listOf("deleteBack()"), host.calls)
    }

    @Test
    fun `play does not itself vibrate — callers do that afterward`() {
        val host = RecordingHost()
        MacroMath.play(host, listOf(MacroMath.MacroStep("deleteBack")))
        assertFalse(host.calls.any { it.startsWith("vibrate") })
    }

    // ── MacroStore — SharedPreferences persistence ─────────────────────

    private fun newStore() = MacroStore(RuntimeEnvironment.getApplication())

    @Test
    fun `a fresh store has no macros`() {
        assertTrue(newStore().list().isEmpty())
    }

    @Test
    fun `save then list round-trips a macro, and persists across a new MacroStore instance`() {
        val store = newStore()
        store.save("Greeting", listOf(MacroMath.MacroStep("commitText", listOf("hi"))))
        assertEquals(1, store.list().size)
        assertEquals("Greeting", store.list()[0].name)

        // A second instance over the same SharedPreferences file sees the same data.
        val reopened = newStore()
        assertEquals(1, reopened.list().size)
        assertEquals("Greeting", reopened.get("Greeting")?.name)
    }

    @Test
    fun `saving under an existing name replaces it in place rather than appending`() {
        val store = newStore()
        store.save("A", listOf(MacroMath.MacroStep("deleteBack")))
        store.save("B", listOf(MacroMath.MacroStep("deleteForward")))
        store.save("A", listOf(MacroMath.MacroStep("commitText", listOf("replaced"))))
        val names = store.list().map { it.name }
        assertEquals(listOf("A", "B"), names) // save-order position of "A" preserved
        assertEquals(listOf(MacroMath.MacroStep("commitText", listOf("replaced"))), store.get("A")?.steps)
    }

    @Test
    fun `delete removes exactly the named macro`() {
        val store = newStore()
        store.save("Keep", listOf(MacroMath.MacroStep("deleteBack")))
        store.save("Gone", listOf(MacroMath.MacroStep("deleteBack")))
        store.delete("Gone")
        assertEquals(listOf("Keep"), store.list().map { it.name })
        assertNull(store.get("Gone"))
    }

    @Test
    fun `deleting a name that does not exist is a no-op`() {
        val store = newStore()
        store.save("Keep", listOf(MacroMath.MacroStep("deleteBack")))
        store.delete("NoSuchName")
        assertEquals(1, store.list().size)
    }

    // ── MacroRecorder ────────────────────────────────────────────────────

    @Test
    fun `start clears any leftover steps and flips recording on`() {
        MacroRecorder.record("commitText", "leftover") // no-op: not recording yet
        assertTrue(MacroRecorder.steps.isEmpty())
        MacroRecorder.start()
        assertTrue(MacroRecorder.recording)
        assertTrue(MacroRecorder.steps.isEmpty())
    }

    @Test
    fun `record only appends while recording`() {
        MacroRecorder.record("commitText", "ignored")
        assertTrue(MacroRecorder.steps.isEmpty())
        MacroRecorder.start()
        MacroRecorder.record("commitText", "a")
        MacroRecorder.record("moveCursor", -1)
        assertEquals(
            listOf(MacroMath.MacroStep("commitText", listOf("a")), MacroMath.MacroStep("moveCursor", listOf(-1))),
            MacroRecorder.steps,
        )
    }

    @Test
    fun `stop halts recording but keeps the steps until discard or a fresh start`() {
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        val stopped = MacroRecorder.stop()
        assertFalse(MacroRecorder.recording)
        assertEquals(listOf(MacroMath.MacroStep("deleteBack")), stopped)
        assertEquals(stopped, MacroRecorder.steps) // still there — caller decides save vs. discard
    }

    @Test
    fun `discard clears recording and steps`() {
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        MacroRecorder.discard()
        assertFalse(MacroRecorder.recording)
        assertTrue(MacroRecorder.steps.isEmpty())
    }

    @Test
    fun `listener fires with the new recording state on start, stop, and discard — never on record`() {
        val events = mutableListOf<Boolean>()
        MacroRecorder.listener = { events += it }
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        MacroRecorder.record("deleteBack")
        MacroRecorder.stop()
        MacroRecorder.start()
        MacroRecorder.discard()
        assertEquals(listOf(true, false, true, false), events)
    }
}
