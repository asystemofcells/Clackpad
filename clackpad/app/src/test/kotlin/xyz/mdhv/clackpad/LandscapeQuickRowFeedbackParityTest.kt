package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The landscape quick-access strip answers a tap or a hold of a Trackpad Row token with EXACTLY the
 * listener calls portrait's function row makes — every call the host can see (`onToken`,
 * `onTokenLongPress`, `onGesture`, and the key click / haptic `onFeedback`) — because the same real
 * [MotionEvent] is driven into each board's own button for the same token and the two recordings are
 * compared. Portrait is the reference; if its row ever gains a click, this fails until the strip
 * gains it too (and the other way round): the boards cannot quietly disagree about how a tap feels.
 *
 * The recorder is a [Proxy], so it sees every method of [NativeKeyboardListener] without a
 * hand-written fake that could forget one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandscapeQuickRowFeedbackParityTest {

    private val row = "emoji,tools,clip,gif,ai,xform,collapse"
    private val tapped = listOf("emoji", "clip", "gif", "ai", "xform", "collapse", "tools")

    private fun recorder(log: MutableList<String>): NativeKeyboardListener =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(NativeKeyboardListener::class.java)) { _, m, args ->
            if (m.name in setOf("onToken", "onTokenLongPress", "onGesture", "onFeedback")) log += "${m.name}(${args[0]})"
            when (m.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                List::class.java -> emptyList<Any>()
                else -> null
            }
        } as NativeKeyboardListener

    private fun prefs(): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().putString("row_items", row).putString("land_layout", "console").putInt("longpress_ms", 400).commit()
        return p
    }

    private var clock = 5_000L

    private fun touch(view: View, x: Float, y: Float, holdMs: Long) {
        val t = clock
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        clock += holdMs
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(holdMs))
        view.dispatchTouchEvent(MotionEvent.obtain(t, clock, MotionEvent.ACTION_UP, x, y, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
    }

    /** What the host hears when [token] is tapped / held on portrait's function row. */
    private fun portrait(holdMs: Long): Map<String, List<String>> {
        RuntimeEnvironment.setQualifiers("w1637dp-h3000dp-port-mdpi")
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val p = prefs()
        val out = LinkedHashMap<String, List<String>>()
        for (token in tapped) {
            val log = mutableListOf<String>()
            val view = NativeKeyboardView(RuntimeEnvironment.getApplication())
            view.applyPrefs(p)
            view.listener = recorder(log)
            view.measure(View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val r = view.functionRowTileRectPxForTest(token)!!
            touch(view, r.centerX(), r.centerY(), if (token == "tools") holdMs else 40L)
            out[token] = log.toList()
        }
        return out
    }

    /** The same for the landscape board's strip. */
    private fun landscape(holdMs: Long): Map<String, List<String>> {
        RuntimeEnvironment.setQualifiers("w3200dp-h1500dp-land-mdpi")
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val p = prefs()
        val out = LinkedHashMap<String, List<String>>()
        for (token in tapped) {
            val log = mutableListOf<String>()
            val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
            view.applyPrefs(p)
            view.listener = recorder(log)
            view.measure(View.MeasureSpec.makeMeasureSpec(3200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.setQuickScrollForTest(view.quickTokensForTest.indexOf(token) * LandportQuickRow.MIN_TILE_W)
            val r = view.quickTileRectPxForTest(token)!!
            touch(view, r.centerX(), r.centerY(), if (token == "tools") holdMs else 40L)
            out[token] = log.toList()
        }
        return out
    }

    @Test
    fun `a tap on each token makes the same listener calls on the strip as on portrait's row`() {
        val ref = portrait(holdMs = 40L)
        val land = landscape(holdMs = 40L)
        assertEquals(ref, land)
        // not vacuous: every token reached the host, "collapse" as the hide-keyboard gesture
        for (t in tapped) assertTrue("$t: ${ref[t]}", ref[t]!!.isNotEmpty())
        assertEquals(listOf("onGesture(hidekb)"), ref["collapse"])
        assertEquals(listOf("onToken(clip)"), ref["clip"])
        // portrait fires no click for any of them: neither may the strip
        for ((t, calls) in land) assertFalse("$t: $calls", calls.any { it.startsWith("onFeedback") })
    }

    @Test
    fun `holding tools makes the same listener calls on the strip as on portrait's row`() {
        val ref = portrait(holdMs = 700L)["tools"]
        val land = landscape(holdMs = 700L)["tools"]
        assertEquals(ref, land)
        assertTrue("the hold reached the host: $ref", ref!!.contains("onTokenLongPress(tools)"))
        assertFalse(ref.any { it.startsWith("onFeedback") })
    }
}
