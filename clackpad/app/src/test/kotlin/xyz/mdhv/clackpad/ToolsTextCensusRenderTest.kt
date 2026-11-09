package xyz.mdhv.clackpad

import android.view.MotionEvent
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab

/**
 * The type scale of every Tools Panel tab as it is DRAWN: for each tab and state, every string, its
 * size in px, its cap height in px, weight and alpha ([TextCensus]), written to
 * `build/device-parity/census/<prefix>_<state>.txt` (body text only — the nav bar's own labels are a
 * separate, tab-independent component). Gated like every device-parity render (`-Dskinparity=1`).
 * Run before and after a type-scale change to get the glyph-height table.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTextCensusRenderTest {

    @Before fun setUp() { MacroRecorder.discard(); resetMacroNamingStateForTest() }
    @After fun tearDown() { MacroRecorder.discard(); MacroRecorder.listener = null; resetMacroNamingStateForTest() }

    private val outDir: File get() = File(DeviceParityHarness.outDir, "census").apply { mkdirs() }

    /** Draws the fixture and writes its body-text census to `<name>.txt`. */
    private fun census(f: DeviceParityHarness.Fixture, name: String) {
        DeviceParityHarness.settle(f)
        val c = TextCensus.of(f.panel) // the panel only: the board's own keys sit under it and would be recorded too
        val scale = f.panel.width / PortraitLayout.KBW.toFloat()
        val b = f.panel.bodyBoundsForTest()
        val body = c.runs.filter {
            it.x >= b.x * scale - 1 && it.x <= (b.x + b.w) * scale + 1 && it.y >= b.y * scale - 1 && it.y <= (b.y + b.h) * scale + 1
        }
        File(outDir, "$name.txt").writeText("size_px cap_px wt alpha (x,y) text   [panel ${f.panel.width}px, body ${(b.w * scale).toInt()}x${(b.h * scale).toInt()}px]\n" +
            TextCensus.table(body) + "\n")
    }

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

    private fun tap(v: android.view.View, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun run(prefix: String) {
        // Transform: the three categories
        run {
            val f = DeviceParityHarness.build()
            openTab(f, ToolsTabTransform.ID)
            val tab = (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<TransformTabView>().single()
            for ((i, n) in listOf("case", "lines", "encode").withIndex()) { tab.selectGroup(i); census(f, "${prefix}_xform_$n") }
        }
        // Transform beside the side column (the narrowest body its rows must fit)
        run {
            val f = DeviceParityHarness.build { it.putString("nav_bar_layout", "vscroll") }
            openTab(f, ToolsTabTransform.ID)
            census(f, "${prefix}_xform_case_vscroll")
        }
        for ((tab, name) in listOf(
            ToolsTabSymbols.ID to "sym", ToolsTabEmoji.ID to "emoji", ToolsTabGif.ID to "gif", ToolsTabStickers.ID to "sticker",
            ToolsTabVoice.ID to "voice", ToolsTabSign.ID to "sign", ToolsTabPwGen.ID to "pwgen", ToolsTabDefine.ID to "define",
            ToolsTabAi.ID to "ai_free", ToolsTabRecovery.ID to "recovery_off",
        )) {
            val f = DeviceParityHarness.build { it.putBoolean("pro_unlocked", false) }
            openTab(f, tab)
            census(f, "${prefix}_$name")
        }
        run {
            val f = DeviceParityHarness.build {
                it.putBoolean("pro_unlocked", true).putBoolean("byo_enabled", true)
                    .putString("byo_endpoint", "https://example.com/v1").putString("byo_key", "sk-test")
            }
            openTab(f, ToolsTabAi.ID); census(f, "${prefix}_ai_pro")
        }
        run {
            val f = DeviceParityHarness.build(macroSeed(0)); openTab(f, ToolsTabMacro.ID); census(f, "${prefix}_macro_idle")
            val g = DeviceParityHarness.build(macroSeed(3)); openTab(g, ToolsTabMacro.ID); census(g, "${prefix}_macro_saved")
        }
        run {
            val f = DeviceParityHarness.build { it.putString("recovery_window", "5m") }
            seedRecovery(f, listOf("Hi Sam, thanks for sending the draft over.", "meet at the north entrance", "Thanks so much for the help!"))
            openTab(f, ToolsTabRecovery.ID)
            census(f, "${prefix}_recovery_on_masked")
            val v = (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<RecoveryTabView>().single()
            tap(v, v.width / 2f, v.height * 0.4f)
            census(f, "${prefix}_recovery_on_revealed")
            v.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)?.let { tap(v, it.centerX(), it.centerY()) }
            census(f, "${prefix}_recovery_on_controls")
        }
        run {
            val f = DeviceParityHarness.build { it.putString("recovery_window", "60s") }
            openTab(f, ToolsTabRecovery.ID); census(f, "${prefix}_recovery_on_empty")
        }
        for (on in listOf(true, false)) {
            val f = DeviceParityHarness.build { it.putBoolean("float_mode", on).putString("float_preset", "2") }
            openTab(f, ToolsTabFloat.ID); census(f, "${prefix}_float_${if (on) "on" else "off"}")
        }
        run {
            val pkg = "com.example.chat"
            val f = DeviceParityHarness.build {
                it.putString("learned_words", """{"en@$pkg": {"trackpad": 4, "quic": 2, "buttom": 2, "sothing": 2, "emty": 1}}""")
            }
            val field = android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            field.isAccessible = true
            field.set(f.service, android.view.inputmethod.EditorInfo().apply { packageName = pkg })
            openTab(f, ToolsTabVernacular.ID); census(f, "${prefix}_vernacular_active")
        }
        run {
            val f = DeviceParityHarness.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }
            DeviceParityHarness.token(f, "clip"); census(f, "${prefix}_clip_row")
        }
        run {
            val f = DeviceParityHarness.build()
            DeviceParityHarness.token(f, "hand"); census(f, "${prefix}_hand") // One-handed: only its row button opens it
        }
    }

    @Test
    fun `census every tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        run("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `census every tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        run("lowdpi")
    }
}
