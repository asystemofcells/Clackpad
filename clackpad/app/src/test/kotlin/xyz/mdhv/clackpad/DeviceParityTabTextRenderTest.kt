package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap

/**
 * Round 22 / item B: every Tools Panel tab, at 1215 px xxhdpi and at 288 dpi, in the states the type-scale
 * audit looks at - one PNG each, `build/device-parity/<prefix>_tt_<state>.png`. Gated by `-Dskinparity=1`.
 * (The landscape set is [DeviceParityTabTextLandscapeRenderTest].)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityTabTextRenderTest {

    @Before fun setUp() { MacroRecorder.discard(); resetMacroNamingStateForTest() }
    @After fun tearDown() { MacroRecorder.discard(); MacroRecorder.listener = null; resetMacroNamingStateForTest() }

    private fun macroSeed(n: Int): (android.content.SharedPreferences.Editor) -> Unit = { prefs ->
        val names = listOf("Sign-off", "Delete word", "Address block", "Meeting reply")
        prefs.putString(MacroStore.KEY_MACROS, MacroMath.encodeMacros(names.take(n).mapIndexed { i, nm ->
            MacroMath.Macro(nm, List(i % 3 + 1) { MacroMath.MacroStep("commitText", listOf("step $it")) })
        }))
    }

    private fun seedRecovery(f: DeviceParityHarness.Fixture, texts: List<String>) {
        @Suppress("UNCHECKED_CAST")
        val deque = DeviceParityHarness.field(f.service, "recoveryItems") as ArrayDeque<Any>
        val cls = Class.forName("xyz.mdhv.clackpad.HorizKeebService\$RecoveryItem")
        val ctor = cls.declaredConstructors.first { it.parameterCount == 5 }
        ctor.isAccessible = true
        val now = System.currentTimeMillis()
        texts.forEachIndexed { i, t -> deque.addLast(ctor.newInstance("r$i", t, now - i, "delete", "")) }
    }

    private fun attachField(f: DeviceParityHarness.Fixture, text: String) {
        val editText = EditText(f.service)
        editText.setText(text)
        editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.dict" }))
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(f.service, ic)
    }

    private fun render(prefix: String) {
        fun s(f: DeviceParityHarness.Fixture, name: String) = snap(f, "${prefix}_tt_$name.png")
        // Transform
        run {
            val f = DeviceParityHarness.build(); openTab(f, ToolsTabTransform.ID); s(f, "xform")
        }
        // Macros
        run {
            val f = DeviceParityHarness.build(macroSeed(0)); openTab(f, ToolsTabMacro.ID); s(f, "macro_idle")
            val g = DeviceParityHarness.build(macroSeed(4)); openTab(g, ToolsTabMacro.ID); s(g, "macro_saved")
        }
        // Recovery
        run {
            val f = DeviceParityHarness.build { it.putString("recovery_window", "5m") }
            seedRecovery(f, listOf("Hi Sam, thanks for sending the draft over.", "meet at the north entrance", "Thanks so much for the help!"))
            openTab(f, ToolsTabRecovery.ID); s(f, "recover_on")
            val o = DeviceParityHarness.build(); openTab(o, ToolsTabRecovery.ID); s(o, "recover_off")
        }
        // Vernacular
        run {
            val pkg = "com.example.chat"
            val f = DeviceParityHarness.build {
                it.putString("learned_words", """{"en@$pkg": {"trackpad": 4, "quic": 2, "buttom": 2, "sothing": 2, "emty": 1}}""")
            }
            val field = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            field.isAccessible = true
            field.set(f.service, EditorInfo().apply { packageName = pkg })
            openTab(f, ToolsTabVernacular.ID); s(f, "vernacular")
            val e = DeviceParityHarness.build(); openTab(e, ToolsTabVernacular.ID); s(e, "vernacular_empty")
        }
        // Float on / off
        for (on in listOf(true, false)) {
            val f = DeviceParityHarness.build { it.putBoolean("float_mode", on).putString("float_preset", "2") }
            openTab(f, ToolsTabFloat.ID); s(f, "float_${if (on) "on" else "off"}")
        }
        // One-handed, Sign, Voice, Symbols, Emoji, Stickers, GIFs, Clipboard, Generator
        run { val f = DeviceParityHarness.build(); DeviceParityHarness.token(f, "hand"); s(f, "hand") }
        for ((tab, name) in listOf(
            ToolsTabSign.ID to "sign", ToolsTabVoice.ID to "voice", ToolsTabSymbols.ID to "sym", ToolsTabEmoji.ID to "emoji",
            ToolsTabStickers.ID to "sticker", ToolsTabGif.ID to "gif", ToolsTabPwGen.ID to "pwgen",
        )) {
            val f = DeviceParityHarness.build(); openTab(f, tab); s(f, name)
        }
        run {
            val f = DeviceParityHarness.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }
            DeviceParityHarness.token(f, "clip"); s(f, "clip")
        }
        // AI (read only: another agent owns the tab)
        run {
            val f = DeviceParityHarness.build { it.putBoolean("pro_unlocked", false) }; openTab(f, ToolsTabAi.ID); s(f, "ai_free")
            val p = DeviceParityHarness.build {
                it.putBoolean("pro_unlocked", true).putBoolean("byo_enabled", true)
                    .putString("byo_endpoint", "https://example.com/v1").putString("byo_key", "sk-test")
            }
            openTab(p, ToolsTabAi.ID); s(p, "ai_pro")
        }
        // Dictionary: the landing and an open entry
        run {
            val landing = DeviceParityHarness.build(); openTab(landing, ToolsTabDefine.ID); s(landing, "define_landing")
            for (word in listOf("key", "happy", "the")) {
                val t = DeviceParityHarness.build()
                attachField(t, "I am $word")
                openTab(t, ToolsTabDefine.ID)
                s(t, "define_$word")
            }
        }
    }

    @Test
    fun `render every tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render every tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
