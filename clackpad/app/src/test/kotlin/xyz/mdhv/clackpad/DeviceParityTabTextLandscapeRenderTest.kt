package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / item B: all 15 Tools Panel tabs on the LANDSCAPE board, at the 896 x 405 dp phone
 * (2688 x 1215 px) and at a smaller landscape phone (640 x 360 dp xhdpi = 1280 x 720 px) -
 * `build/device-parity/<prefix>_ttl_<tab>.png`. Gated by `-Dskinparity=1`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityTabTextLandscapeRenderTest {

    @Before fun setUp() { MacroRecorder.discard(); resetMacroNamingStateForTest() }
    @After fun tearDown() { MacroRecorder.discard(); MacroRecorder.listener = null; resetMacroNamingStateForTest() }

    private class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
        val panel: NativeToolsPanel get() = DeviceParityHarness.field(service, "toolsPanel") as NativeToolsPanel
    }

    private fun build(seed: (SharedPreferences.Editor) -> Unit = {}): Fixture {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").also(seed).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        view.onFieldStart("see you")
        ToolsTabs.registerAll()
        DeviceParityHarness.call(service, "ensureToolsPanel", FrameLayout::class.java to container)
        val f = Fixture(service, container, view)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    private fun open(f: Fixture, tab: String) {
        DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
    }

    private fun snap(f: Fixture, name: String) {
        val looper = shadowOf(android.os.Looper.getMainLooper())
        repeat(3) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(150) }
        f.relayout()
        looper.idleFor(java.time.Duration.ofMillis(400))
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun attachField(f: Fixture, text: String) {
        val editText = EditText(f.service)
        editText.setText(text)
        editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.dict" }))
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(f.service, ic)
    }

    private fun seedRecovery(f: Fixture, texts: List<String>) {
        @Suppress("UNCHECKED_CAST")
        val deque = DeviceParityHarness.field(f.service, "recoveryItems") as ArrayDeque<Any>
        val cls = Class.forName("xyz.mdhv.clackpad.HorizKeebService\$RecoveryItem")
        val ctor = cls.declaredConstructors.first { it.parameterCount == 5 }
        ctor.isAccessible = true
        val now = System.currentTimeMillis()
        texts.forEachIndexed { i, t -> deque.addLast(ctor.newInstance("r$i", t, now - i, "delete", "")) }
    }

    private inline fun <reified T : View> tabView(f: Fixture): T =
        (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<T>().single()

    private fun tapAt(v: View, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 40, android.view.MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun render(prefix: String) {
        fun s(f: Fixture, name: String) = snap(f, "${prefix}_ttl_$name.png")
        val macros = { prefs: SharedPreferences.Editor ->
            val names = listOf("Sign-off", "Delete word", "Address block", "Meeting reply")
            prefs.putString(MacroStore.KEY_MACROS, MacroMath.encodeMacros(names.mapIndexed { i, nm ->
                MacroMath.Macro(nm, List(i % 3 + 1) { MacroMath.MacroStep("commitText", listOf("step $it")) })
            }))
            Unit
        }
        run { val f = build(); open(f, ToolsTabClip.ID); s(f, "clip") }
        run { val f = build(); open(f, ToolsTabSymbols.ID); s(f, "sym") }
        run { val f = build(); open(f, ToolsTabEmoji.ID); s(f, "emoji") }
        run { val f = build(); open(f, ToolsTabTransform.ID); s(f, "xform") }
        run { val f = build(); open(f, ToolsTabPwGen.ID); s(f, "pwgen") }
        run { val f = build(); open(f, ToolsTabStickers.ID); s(f, "sticker") }
        run { val f = build(); open(f, ToolsTabGif.ID); s(f, "gif") }
        run {
            val f = build(); open(f, ToolsTabPwGen.ID)
            f.relayout()
            val v = tabView<PwGenTabView>(f)
            v.sliderToForTest(1f); s(f, "pwgen_long")
        }
        run { val f = build(); open(f, ToolsTabVoice.ID); s(f, "voice") }
        run {
            val f = build(); open(f, ToolsTabVoice.ID)
            val v = tabView<VoiceTabView>(f)
            v.onVoiceState("on")
            v.onVoicePartial("please remind me to call the dentist tomorrow morning and then pick up the dry cleaning before lunch")
            s(f, "voice_listening_long")
        }
        run { val f = build(); open(f, ToolsTabSign.ID); s(f, "sign") }
        // One-handed has no entry in the landscape column, so the service will not open it: the panel opens it directly
        run { val f = build(); f.panel.open(ToolsTabHand.ID); s(f, "hand") }
        run { val f = build(macros); open(f, ToolsTabMacro.ID); s(f, "macro") }
        run {
            val f = build { it.putString("recovery_window", "5m") }
            seedRecovery(f, listOf("Hi Sam, thanks for sending the draft over.", "meet at the north entrance", "Thanks so much for the help!"))
            open(f, ToolsTabRecovery.ID); s(f, "recover_on")
            val o = build(); open(o, ToolsTabRecovery.ID); s(o, "recover_off")
            val i = build { it.putString("recovery_window", "5m") }
            seedRecovery(i, listOf("Hi Sam, thanks for sending the draft over."))
            open(i, ToolsTabRecovery.ID); i.relayout()
            val rv = tabView<RecoveryTabView>(i)
            rv.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)?.let { tapAt(rv, it.centerX(), it.centerY()) }
            rv.infoHitRectPxForTest()?.let { tapAt(rv, it.centerX(), it.centerY()) }
            s(i, "recover_info")
        }
        run {
            val pkg = "com.example.chat"
            val f = build { it.putString("learned_words", """{"en@$pkg": {"trackpad": 4, "quic": 2, "buttom": 2, "sothing": 2, "emty": 1}}""") }
            val field = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            field.isAccessible = true
            field.set(f.service, EditorInfo().apply { packageName = pkg })
            open(f, ToolsTabVernacular.ID); s(f, "vernacular")
            val e = build(); open(e, ToolsTabVernacular.ID); s(e, "vernacular_empty")
        }
        for (on in listOf(true, false)) {
            val f = build { it.putBoolean("float_mode", on).putString("float_preset", "2") }
            open(f, ToolsTabFloat.ID); s(f, "float_${if (on) "on" else "off"}")
        }
        run { val f = build(); open(f, ToolsTabDefine.ID); s(f, "define_landing") }
        run { val f = build(); attachField(f, "I am key"); open(f, ToolsTabDefine.ID); s(f, "define_key") }
        run { val f = build { it.putBoolean("pro_unlocked", false) }; open(f, ToolsTabAi.ID); s(f, "ai_free") }
        run {
            val f = build {
                it.putBoolean("pro_unlocked", true).putBoolean("byo_enabled", true)
                    .putString("byo_endpoint", "https://example.com/v1").putString("byo_key", "sk-test")
            }
            open(f, ToolsTabAi.ID); s(f, "ai_pro")
        }
    }

    @Test
    fun `render every tab on the 896 by 405 landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("land896")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun `render every tab on a small landscape phone`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("land640")
    }
}
