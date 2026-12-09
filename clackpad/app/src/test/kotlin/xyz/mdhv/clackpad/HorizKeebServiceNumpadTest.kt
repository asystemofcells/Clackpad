package xyz.mdhv.clackpad

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The service side of the payment keypad: when it docks, that it is reused, the fallback, and that keys reach the InputConnection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceNumpadTest {
    @Before fun reset() {
        Containment.resetForTest()
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun after() = Containment.resetForTest()

    private fun newService(): HorizKeebService = Robolectric.buildService(HorizKeebService::class.java).create().get()

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(s: HorizKeebService, name: String): T =
        HorizKeebService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(s) as T

    private fun numberField(pkg: String, hint: CharSequence? = null, type: Int = InputType.TYPE_CLASS_NUMBER) = EditorInfo().apply {
        inputType = type; packageName = pkg; hintText = hint
    }

    private fun start(s: HorizKeebService, info: EditorInfo, restarting: Boolean = false) {
        if (field<Any?>(s, "rootContainer") == null) s.onCreateInputView()
        InputMethodService::class.java.getDeclaredField("mInputEditorInfo").apply { isAccessible = true }.set(s, info)
        s.onStartInputView(info, restarting)
    }

    private fun setScope(scope: String) =
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString(NumpadOptions.KEY_SCOPE, scope).commit()

    private fun docked(s: HorizKeebService): List<View> =
        field<ViewGroup>(s, "rootContainer").let { c -> (0 until c.childCount).map { c.getChildAt(it) } }

    private val gpay = "com.google.android.apps.nbu.paisa.user"

    @Test fun `a payment app's number field docks the payment keypad, created lazily`() {
        val s = newService()
        assertNull(field<Any?>(s, "nativeNumpadView"))
        start(s, numberField(gpay))
        assertNotNull(field<Any?>(s, "nativeNumpadView"))
        assertTrue(field<Boolean>(s, "usingPaymentKeypad"))
        assertTrue(docked(s).any { it is NativeNumpadKeypad })
        assertTrue(docked(s).none { it is NativeNumericKeypad || it is NativeKeyboardView })
    }

    @Test fun `an ordinary app's number field keeps the native numeric keypad`() {
        val s = newService()
        start(s, numberField("com.example.otpless"))
        assertNull(field<Any?>(s, "nativeNumpadView"))
        assertTrue(docked(s).any { it is NativeNumericKeypad })
    }

    @Test fun `a hint that says amount qualifies, scope all takes every number field, off takes none`() {
        val a = newService(); start(a, numberField("com.example.shop", hint = "Amount"))
        assertTrue(docked(a).any { it is NativeNumpadKeypad })
        setScope(NumpadOptions.SCOPE_ALL)
        val b = newService(); start(b, numberField("com.example.plain"))
        assertTrue(docked(b).any { it is NativeNumpadKeypad })
        setScope(NumpadOptions.SCOPE_OFF)
        val c = newService(); start(c, numberField(gpay))
        assertTrue(docked(c).any { it is NativeNumericKeypad }); assertNull(field<Any?>(c, "nativeNumpadView"))
    }

    @Test fun `a same-field restart reuses the keypad, a text field tears it down and it comes back as the same instance`() {
        val s = newService()
        start(s, numberField(gpay))
        val first = field<NativeNumpadKeypad>(s, "nativeNumpadView")
        start(s, numberField(gpay), restarting = true)
        assertSame(first, field<Any?>(s, "nativeNumpadView")); assertTrue(docked(s).contains(first))
        start(s, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "com.example.notes" })
        assertFalse(field<Boolean>(s, "usingPaymentKeypad")); assertTrue(docked(s).any { it is NativeKeyboardView })
        start(s, numberField(gpay))
        assertSame(first, field<Any?>(s, "nativeNumpadView")); assertTrue(docked(s).contains(first))
    }

    @Test fun `moving from a payment field to a plain number field swaps keypads`() {
        val s = newService()
        start(s, numberField(gpay))
        start(s, numberField("com.example.plain"))
        assertTrue(docked(s).any { it is NativeNumericKeypad }); assertFalse(field<Boolean>(s, "usingPaymentKeypad"))
        start(s, numberField(gpay))
        assertTrue(docked(s).any { it is NativeNumpadKeypad })
    }

    @Test fun `a tripped kill switch falls back to the native numeric keypad`() {
        repeat(Containment.LIMIT) { Containment.record(Containment.Feature.NUMPAD, RuntimeException("boom")) }
        val s = newService()
        start(s, numberField(gpay))
        assertNull(field<Any?>(s, "nativeNumpadView"))
        assertTrue(docked(s).any { it is NativeNumericKeypad })
    }

    @Test fun `the accent glow follows the focused app's App Profiles colour, on first dock and on reuse`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().putString(NumpadOptions.KEY_OPTIONS, """{"style":"holo","glow":"accent"}""")
            .putString("glow_color", "#FF0000").putString("app_profiles", "paisa=#11AA22").commit()
        val s = newService()
        start(s, numberField(gpay))
        val nv = field<NativeNumpadKeypad>(s, "nativeNumpadView")
        assertEquals(0xFF11AA22.toInt(), nv.glowColor)
        // the same keypad reused for a payment app with no profile: back to the keyboard accent
        start(s, numberField("com.phonepe.app"), restarting = false)
        assertSame(nv, field<Any?>(s, "nativeNumpadView")); assertTrue(docked(s).contains(nv))
        assertEquals(0xFFFF0000.toInt(), nv.glowColor)
        // and the reuse path (same-field restart) for the profiled app picks the profile up again
        start(s, numberField(gpay))
        start(s, numberField(gpay), restarting = true)
        assertSame(nv, field<Any?>(s, "nativeNumpadView"))
        assertEquals(0xFF11AA22.toInt(), nv.glowColor)
        // a theme pack switch while it is up keeps the profile colour (and repaints nothing: the colour is unchanged)
        p.edit().putString(ThemeStore.ACTIVE_KEY, "").commit()
        assertEquals(0xFF11AA22.toInt(), nv.glowColor)
        assertFalse(nv.refreshAccent(0x11AA22))
        // a new profile colour repaints it live
        p.edit().putString("app_profiles", "paisa=#2233CC").commit()
        assertEquals(0xFF2233CC.toInt(), nv.glowColor)
    }

    @Test fun `a theme pack or accent change repaints an accent glow only when its colour changes`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().putString(NumpadOptions.KEY_OPTIONS, """{"style":"holo","glow":"accent"}""").putString("glow_color", "#FF0000").commit()
        val s = newService()
        start(s, numberField(gpay))
        val nv = field<NativeNumpadKeypad>(s, "nativeNumpadView")
        assertEquals(0xFFFF0000.toInt(), nv.glowColor)
        assertFalse("same colour, no repaint", nv.refreshAccent(null))
        p.edit().putString("glow_color", "#00FF00").commit()
        assertEquals(0xFF00FF00.toInt(), nv.glowColor)
        // a non-accent glow ignores the accent entirely
        p.edit().putString(NumpadOptions.KEY_OPTIONS, """{"style":"holo","glow":"cyan"}""").commit()
        assertEquals(NumpadOptions.glowColor("cyan", null), nv.glowColor)
        assertFalse(nv.refreshAccent(0x123456))
        assertEquals(NumpadOptions.glowColor("cyan", null), nv.glowColor)
    }

    @Test fun `landscape never gets it`() {
        assertFalse(NumpadPolicy.wantsPaymentKeypad(NumpadOptions.SCOPE_ALL, InputType.TYPE_CLASS_NUMBER, gpay, null, null, landscape = true))
    }

    // ── keys reach the real InputConnection ──
    private class Recording(target: InputConnection) : InputConnectionWrapper(target, true) {
        val calls = mutableListOf<String>()
        override fun commitText(text: CharSequence?, p: Int): Boolean { calls.add("commit($text)"); return super.commitText(text, p) }
        override fun deleteSurroundingText(b: Int, a: Int): Boolean { calls.add("delete"); return super.deleteSurroundingText(b, a) }
        override fun deleteSurroundingTextInCodePoints(b: Int, a: Int): Boolean { calls.add("delete"); return super.deleteSurroundingTextInCodePoints(b, a) }
    }

    private fun attach(s: HorizKeebService, pkg: String): Pair<EditText, Recording> {
        val et = EditText(s); et.setText(""); et.setSelection(0)
        val rec = Recording(requireNotNull(et.onCreateInputConnection(EditorInfo().apply { packageName = pkg })))
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").apply { isAccessible = true }.set(s, rec)
        return et to rec
    }

    @Test fun `digits and the point commit, backspace deletes, through the same path as the native keypad`() {
        val s = newService()
        val info = numberField(gpay)
        start(s, info)
        val (et, rec) = attach(s, gpay)
        val pad = field<NativeNumpadKeypad>(s, "nativeNumpadView")
        pad.hapticsOn = false
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        pad.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        pad.layout(0, 0, pad.measuredWidth, pad.measuredHeight)
        val r = pad.keyRectsForTest()
        fun tap(k: String) {
            pad.dispatchTouchEvent(MotionEvent.obtain(1L, 1L, MotionEvent.ACTION_DOWN, r.getValue(k).centerX(), r.getValue(k).centerY(), 0))
            pad.dispatchTouchEvent(MotionEvent.obtain(2L, 2L, MotionEvent.ACTION_UP, r.getValue(k).centerX(), r.getValue(k).centerY(), 0))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        tap("1"); tap("2"); tap("."); tap("5")
        assertEquals("12.5", et.text.toString())
        assertEquals(listOf("commit(1)", "commit(2)", "commit(.)", "commit(5)"), rec.calls)
        tap("Backspace")
        assertEquals("12.", et.text.toString())
        assertTrue(rec.calls.last() == "delete")
    }
}
