package xyz.mdhv.clackpad

import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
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
import java.util.concurrent.TimeUnit

/** [NativeNumpadKeypad]: layout, key events, hold-to-repeat, options, TalkBack, and that both styles draw. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeNumpadKeypadTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val density get() = ctx.resources.displayMetrics.density

    private fun view(json: String = "{}"): NativeNumpadKeypad {
        val v = NativeNumpadKeypad(ctx)
        v.hapticsOn = false
        v.applyOptions(json)
        val w = (405 * density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private class Log : NumpadKeyListener {
        val events = ArrayList<String>()
        override fun onKey(key: String, phase: String, repeat: Boolean) { events.add("$key:$phase${if (repeat) ":repeat" else ""}") }
    }

    private fun touch(v: View, action: Int, x: Float, y: Float, t: Long = 1000L) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))

    @Test fun `classic and holo both have twelve keys in dial-pad order`() {
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "Backspace"), view().keyRectsForTest().keys.toList())
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "Backspace"), view("""{"style":"holo"}""").keyRectsForTest().keys.toList())
    }

    @Test fun `every key is at least 48dp in both styles`() {
        for (style in listOf("classic", "holo")) for ((k, r) in view("""{"style":"$style"}""").keyRectsForTest()) {
            assertTrue("$style $k ${r.width() / density}dp wide", r.width() >= 48 * density)
            assertTrue("$style $k ${r.height() / density}dp tall", r.height() >= 48 * density)
        }
    }

    @Test fun `a tap sends down then up for the key under the finger`() {
        for (style in listOf("classic", "holo")) {
            val v = view("""{"style":"$style"}"""); val log = Log(); v.keyListener = log
            val r = v.keyRectsForTest().getValue("5")
            touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY()); touch(v, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
            assertEquals(style, listOf("5:down", "5:up"), log.events)
        }
    }

    @Test fun `a touch between keys does nothing`() {
        val v = view(); val log = Log(); v.keyListener = log
        touch(v, MotionEvent.ACTION_DOWN, 2f, 2f); touch(v, MotionEvent.ACTION_UP, 2f, 2f)
        assertTrue(log.events.isEmpty())
    }

    @Test fun `holding backspace repeats every 70ms after 420ms and stops on release`() {
        val v = view(); val log = Log(); v.keyListener = log
        val r = v.keyRectsForTest().getValue("Backspace")
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        assertEquals(listOf("Backspace:down"), log.events)
        shadowOf(Looper.getMainLooper()).idleFor(30 + 70 * 2, TimeUnit.MILLISECONDS)
        assertEquals(3, log.events.count { it == "Backspace:down:repeat" })
        touch(v, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
        val before = log.events.size
        assertEquals("Backspace:up", log.events.last())
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertEquals(before, log.events.size)
    }

    @Test fun `a digit key never repeats`() {
        val v = view(); val log = Log(); v.keyListener = log
        val r = v.keyRectsForTest().getValue("7")
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals(listOf("7:down"), log.events)
    }

    @Test fun `two fingers press two keys and release independently`() {
        val v = view(); val log = Log(); v.keyListener = log
        v.pressForTest("1"); v.pressForTest("2")
        v.releaseForTest("1"); v.releaseForTest("2")
        assertEquals(listOf("1:down", "2:down", "1:up", "2:up"), log.events)
    }

    @Test fun `cancel lets go of a held key`() {
        val v = view(); val log = Log(); v.keyListener = log
        val r = v.keyRectsForTest().getValue("3")
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY()); touch(v, MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY())
        assertEquals(listOf("3:down", "3:up"), log.events)
    }

    @Test fun `both styles draw with every typeface, period and delete glyph without throwing`() {
        Containment.resetForTest()
        for (style in NumpadOptions.SCHEMA.getValue("style")) for (d in NumpadOptions.SCHEMA.getValue("digits"))
            for (p in NumpadOptions.SCHEMA.getValue("period")) for (del in NumpadOptions.SCHEMA.getValue("del")) {
                val v = view("""{"style":"$style","digits":"$d","period":"$p","del":"$del"}""")
                v.pressForTest("5"); v.pressForTest("Backspace")
                val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
                v.draw(android.graphics.Canvas(bmp))
                assertTrue("$style/$d/$p/$del drew something", bmp.getPixel(v.width / 2, v.height / 2) != 0)
            }
        assertEquals(0, Containment.failureCount(Containment.Feature.NUMPAD))
    }

    private fun render(v: NativeNumpadKeypad): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        return bmp
    }

    /** Pixels inside [key]'s cell where channel [hot] beats [cold] by a clear margin (a glow of that hue). */
    private fun tinted(v: NativeNumpadKeypad, bmp: android.graphics.Bitmap, key: String, hot: (Int) -> Int, cold: (Int) -> Int): Int {
        val r = v.keyRectsForTest().getValue(key); var n = 0
        for (y in r.top.toInt() until r.bottom.toInt() step 2) for (x in r.left.toInt() until r.right.toInt() step 2) {
            val c = bmp.getPixel(x, y)
            if (hot(c) - cold(c) > 60) n++
        }
        return n
    }

    @Test fun `holo is pitch black and its legends glow in the chosen colour, brighter when pressed`() {
        Containment.resetForTest()
        val green = view("""{"style":"holo","glow":"green"}""")
        assertEquals(NumpadOptions.glowColor("green", null), green.glowColor)
        val g = render(green)
        assertEquals("pitch-black ground", 0xFF000000.toInt(), g.getPixel(1, 1))
        val greenGlow = tinted(green, g, "5", { android.graphics.Color.green(it) }, { android.graphics.Color.red(it) })
        assertTrue("green glow around the 5: $greenGlow", greenGlow > 20)
        val magenta = view("""{"style":"holo","glow":"#FF00FF"}""")
        val m = render(magenta)
        assertTrue("custom magenta glow", tinted(magenta, m, "5", { android.graphics.Color.red(it) }, { android.graphics.Color.green(it) }) > 20)
        assertEquals("no green in a magenta glow", 0, tinted(magenta, m, "5", { android.graphics.Color.green(it) }, { android.graphics.Color.red(it) }))
        // the delete glyph glows too
        assertTrue(tinted(magenta, m, "Backspace", { android.graphics.Color.red(it) }, { android.graphics.Color.green(it) }) > 20)
        green.pressForTest("5")
        val pressed = tinted(green, render(green), "5", { android.graphics.Color.green(it) }, { android.graphics.Color.red(it) })
        assertTrue("pressed glows brighter: $pressed > $greenGlow", pressed > greenGlow)
        green.releaseForTest("5")
        // a glow change alone redraws in the new colour without a relayout
        green.applyOptions("""{"style":"holo","glow":"amber"}""")
        assertEquals(NumpadOptions.glowColor("amber", null), green.glowColor)
        assertEquals(0, Containment.failureCount(Containment.Feature.NUMPAD))
    }

    /** How far (px, mean of four sides) [key]'s magenta glow reaches past its near-white core. */
    private fun glowReach(v: NativeNumpadKeypad, bmp: android.graphics.Bitmap, key: String): Float {
        val r = v.keyRectsForTest().getValue(key)
        val core = android.graphics.RectF(Float.MAX_VALUE, Float.MAX_VALUE, -1f, -1f)
        val glow = android.graphics.RectF(Float.MAX_VALUE, Float.MAX_VALUE, -1f, -1f)
        fun grow(b: android.graphics.RectF, x: Float, y: Float) {
            b.left = minOf(b.left, x); b.top = minOf(b.top, y); b.right = maxOf(b.right, x); b.bottom = maxOf(b.bottom, y)
        }
        for (y in r.top.toInt() until r.bottom.toInt()) for (x in r.left.toInt() until r.right.toInt()) {
            val c = bmp.getPixel(x, y)
            val red = android.graphics.Color.red(c); val green = android.graphics.Color.green(c)
            if (green > 150) grow(core, x.toFloat(), y.toFloat())
            if (red > 40 && red - green > 25) grow(glow, x.toFloat(), y.toFloat())
        }
        assertTrue("$key has a core", core.right >= 0f)
        assertTrue("$key has a glow", glow.right >= 0f)
        return ((core.left - glow.left) + (glow.right - core.right) + (core.top - glow.top) + (glow.bottom - core.bottom)) / 4f
    }

    @Test fun `the delete glyph's glow reaches as far as a numeral's`() {
        for (q in listOf("w405dp-h900dp-xxhdpi", "w800dp-h1280dp-xhdpi")) {
            org.robolectric.RuntimeEnvironment.setQualifiers(q)
            val v = view("""{"style":"holo","glow":"#FF00FF"}""")
            val bmp = render(v)
            val five = glowReach(v, bmp, "5"); val del = glowReach(v, bmp, "Backspace")
            val ratio = del / five
            assertTrue("$q: delete glow $del px vs 5 glow $five px (ratio $ratio)", ratio in 0.6f..1.6f)
        }
    }

    @Test fun `switching style changes the height and tells the host`() {
        val v = view(); var told = 0
        v.onHeightChanged = { told++ }
        val classicH = v.measuredHeight
        v.applyOptions("""{"style":"holo"}""")
        v.measure(View.MeasureSpec.makeMeasureSpec(v.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals(1, told)
        assertTrue(v.measuredHeight < classicH)
        v.applyOptions("""{"style":"holo"}""")
        assertEquals("no change, no notification", 1, told)
    }

    @Test fun `unknown options fall back to the defaults instead of throwing`() {
        val v = view("""{"style":"neon","digits":"comic","evil":1}""")
        assertEquals("classic", v.style)
    }

    @Test fun `TalkBack gets one labelled node per key and a click types it`() {
        val v = view(); val log = Log(); v.keyListener = log
        val p = v.accessibilityNodeProvider
        val root = p.createAccessibilityNodeInfo(View.NO_ID)!!
        assertEquals(12, root.childCount)
        val labels = (0 until 12).map { p.createAccessibilityNodeInfo(it)!!.contentDescription.toString() }
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "Decimal point", "0", "Delete"), labels)
        assertTrue(p.performAction(4, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("5:down", "5:up"), log.events)
    }

    @Test fun `grain is deterministic`() {
        val a = NativeNumpadKeypad.makeGrain(); val b = NativeNumpadKeypad.makeGrain()
        assertTrue(a.sameAs(b))
        assertFalse(a.getPixel(0, 0) == 0)
    }
}
