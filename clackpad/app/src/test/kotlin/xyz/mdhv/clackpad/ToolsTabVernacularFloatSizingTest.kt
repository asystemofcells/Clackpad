package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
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
 * The Vernacular and Float tabs at a real phone's density (xxhdpi, 1215px
 * wide — the user's screenshots): every control clears Android's 48dp
 * minimum and every label is sized in design units, while the tabs still
 * do exactly what they did before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text metrics, so widths and line counts are true
class ToolsTabVernacularFloatSizingTest {

    private val pkg = "com.example.chat"
    private val widthPx = 1215
    private val scale = widthPx / PortraitLayout.KBW.toFloat()
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val minTargetPx get() = 48f * context.resources.displayMetrics.density

    private class Calls {
        var saved: String? = null
        val toggled = mutableListOf<String>()
        var preset: Int? = null
        var floatMode: Boolean? = null
        var section: String? = null
    }

    private fun host(store: String, calls: Calls): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) { calls.section = section }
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
        override fun learnedWords(): String = calls.saved ?: store
        override fun saveLearnedWords(json: String) { calls.saved = json }
        override fun currentAppPackage(): String = pkg
        override fun toggleVernPause(pkg: String): Boolean { calls.toggled += pkg; return true }
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String { calls.floatMode = on; return "ok" }
        override fun setFloatPreset(i: Int) { calls.preset = i }
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun translateTargetLabel(): String = ""
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private fun env(host: ToolsHost) = object : ToolsTabEnv {
        override val host: ToolsHost = host
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = this@ToolsTabVernacularFloatSizingTest.scale
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun laidOut(view: View): View {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((PortraitLayout.KBW * 0.4f * scale).toInt(), View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun textViews(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { textViews(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun List<TextView>.withText(s: String) = single { it.text.toString() == s }

    private fun du(v: TextView) = v.textSize / scale

    private val store = """{
        "en@$pkg": {"trackpad": 9, "quic": 7, "buttom": 5, "sothing": 3, "emty": 1},
        "en@com.other.app": {"invoice": 30}
    }"""

    private fun vernacular(calls: Calls = Calls()): View {
        val h = host(store, calls)
        return laidOut(VernacularTabView(context, h, env(h)))
    }

    @Test
    fun `vernacular controls clear 48dp and its text is legible`() {
        val tvs = textViews(vernacular())
        val removes = tvs.filter { it.text.toString() == "✕" }
        assertEquals(5, removes.size)
        for (x in removes) {
            assertTrue("✕ is ${x.width}x${x.height}px", x.width >= minTargetPx && x.height >= minTargetPx)
        }
        val pause = tvs.withText("Pause")
        assertTrue("Pause is ${pause.width}x${pause.height}px", pause.width >= minTargetPx && pause.height >= minTargetPx)

        assertEquals(40f, du(tvs.withText("trackpad")), 0.01f)
        assertEquals(30f, du(tvs.withText("9")), 0.01f)
        assertTrue(du(tvs.withText("Vernacular ON in this app")) >= 32f)
        assertTrue(du(pause) >= 32f)
        assertTrue(du(tvs.withText("Full list & every app →")) >= 32f)
    }

    @Test
    fun `vernacular words still read strongest first, this app only`() {
        val words = textViews(vernacular()).map { it.text.toString() }
            .filter { it in setOf("trackpad", "quic", "buttom", "sothing", "emty", "invoice") }
        assertEquals(listOf("trackpad", "quic", "buttom", "sothing", "emty"), words)
    }

    @Test
    fun `vernacular remove, pause and footer still do what they did`() {
        val calls = Calls()
        val view = vernacular(calls)
        textViews(view).single { it.contentDescription == "Forget quic" }.performClick()
        val saved = JSONObject(calls.saved!!)
        assertFalse(saved.getJSONObject("en@$pkg").has("quic"))
        assertTrue(saved.getJSONObject("en@$pkg").has("trackpad"))
        assertFalse(textViews(view).any { it.text.toString() == "quic" })

        textViews(view).withText("Pause").performClick()
        assertEquals(listOf(pkg), calls.toggled)

        textViews(view).withText("Full list & every app →").performClick()
        assertEquals("typing", calls.section)
    }

    @Test
    fun `float toggle and size chips clear 48dp and their text is legible`() {
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val calls = Calls()
        val h = host("{}", calls)
        val tvs = textViews(laidOut(FloatTabView(context, h, env(h))))
        val toggle = tvs.withText("Floating keyboard: off")
        assertTrue("toggle is ${toggle.width}x${toggle.height}px", toggle.width >= minTargetPx && toggle.height >= minTargetPx)
        assertTrue(du(toggle) >= 36f)
        for (letter in listOf("S", "M", "L")) {
            val chip = tvs.withText(letter)
            assertTrue("$letter is ${chip.width}x${chip.height}px", chip.width >= minTargetPx && chip.height >= minTargetPx)
            assertTrue(du(chip) >= 32f)
        }
        val hint = tvs.single { it.text.startsWith("Shows the vertical keyboard") }
        assertTrue(du(hint) >= 30f)
        assertTrue("hint wraps to ${hint.lineCount} lines", hint.lineCount in 1..2)
    }

    @Test
    fun `float chips and toggle still drive the host`() {
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val calls = Calls()
        val h = host("{}", calls)
        val view = laidOut(FloatTabView(context, h, env(h)))
        textViews(view).withText("M").performClick()
        assertEquals(1, calls.preset)
        textViews(view).withText("Floating keyboard: off").performClick()
        assertEquals(true, calls.floatMode)
        val on = textViews(laidOut(view)).withText("Floating keyboard: on")
        val hint = textViews(view).single { it.text.startsWith("Drag the top bar") }
        assertTrue(on.isClickable)
        assertTrue("hint wraps to ${hint.lineCount} lines", hint.lineCount in 1..2)
    }
}
