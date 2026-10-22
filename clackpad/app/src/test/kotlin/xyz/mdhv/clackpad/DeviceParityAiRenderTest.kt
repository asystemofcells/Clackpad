package xyz.mdhv.clackpad

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI tab at phone density, free (locked tone cards) and Pro — see [DeviceParityHarness]. Round 22 /
 * item A: the tone cards are the user's Figma design (gradient card, 5 % ghost, path icon, Inter Light
 * label) under a compact Translate chip; the renders cover the free / Pro / Pro-without-a-model
 * states, the vertical nav rail and the Compact key size, two phone densities, and an emulated phone
 * whose vector drawables share one alpha (see [AiCardGhostTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityAiRenderTest {

    private fun proPrefs(it: SharedPreferences.Editor) {
        // A saved BYO endpoint makes aiAvailable true without a real on-device model.
        it.putBoolean("pro_unlocked", true)
        it.putBoolean("byo_enabled", true)
        it.putString("byo_endpoint", "https://example.com/v1")
        it.putString("byo_key", "sk-test")
    }

    private fun snapBoth(name: String, extra: (SharedPreferences.Editor) -> Unit = {}) {
        val free = DeviceParityHarness.build { it.putBoolean("pro_unlocked", false); extra(it) }
        DeviceParityHarness.openTab(free, "ai")
        DeviceParityHarness.snap(free, "${name}_free.png")

        val pro = DeviceParityHarness.build { proPrefs(it); extra(it) }
        DeviceParityHarness.openTab(pro, "ai")
        DeviceParityHarness.snap(pro, "${name}_pro.png")
    }

    @Test
    fun `render the AI tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        snapBoth("phone_ai")
        // Vertical nav rail (taller body) and the Compact key size (shorter).
        snapBoth("phone_ai_vscroll") { it.putString("nav_bar_layout", "vscroll") }
        snapBoth("phone_ai_compact") { it.putFloat("key_h", 0.9f) }
        // Pro with no model: Translate over the get-models block.
        val noModel = DeviceParityHarness.build { it.putBoolean("pro_unlocked", true) }
        DeviceParityHarness.openTab(noModel, "ai")
        DeviceParityHarness.snap(noModel, "phone_ai_pro_nomodel.png")
        // ... and in the other two bodies (a taller one with room for full-size chips, a shorter one): AiCarouselChipTest checks their pixels
        for ((name, seed) in listOf<Pair<String, (SharedPreferences.Editor) -> Unit>>(
            "vscroll" to { it.putString("nav_bar_layout", "vscroll") }, "compact" to { it.putFloat("key_h", 0.9f) },
        )) {
            val f = DeviceParityHarness.build { it.putBoolean("pro_unlocked", true); seed(it) }
            DeviceParityHarness.openTab(f, "ai")
            DeviceParityHarness.snap(f, "phone_ai_${name}_pro_nomodel.png")
        }
    }

    @Test
    fun `render the AI tab scrolled to its last card`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val pro = DeviceParityHarness.build { proPrefs(it) }
        DeviceParityHarness.openTab(pro, "ai")
        val tab = pro.panel.getChildAt(0) as AiTabView
        DeviceParityHarness.snap(pro, "phone_ai_pro_unscrolled.png")
        // a finger drags the row to its end
        val y = tab.height * 0.6f
        val events = listOf(
            android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, tab.width * 0.8f, y, 0),
            android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_MOVE, tab.width * 0.78f, y, 0),
            android.view.MotionEvent.obtain(0, 20, android.view.MotionEvent.ACTION_MOVE, -tab.width * 0.5f, y, 0),
            android.view.MotionEvent.obtain(0, 30, android.view.MotionEvent.ACTION_UP, -tab.width * 0.5f, y, 0),
        )
        events.forEach { tab.onTouchEvent(it); it.recycle() }
        DeviceParityHarness.snap(pro, "phone_ai_pro_scrolled.png")
    }

    @Test
    fun `render the AI tab on an emulated phone whose vector drawables share one alpha`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for ((name, pro) in listOf("free" to false, "pro" to true)) {
            val f = DeviceParityHarness.build { if (pro) proPrefs(it) else it.putBoolean("pro_unlocked", false) }
            DeviceParityHarness.openTab(f, "ai")
            val dev = AiCardGhostTest.StickyAlphaDevice()
            val tab = f.panel.getChildAt(0) as AiTabView
            val app = RuntimeEnvironment.getApplication()
            tab.drawableLoader = { id -> dev.load(app, id) }
            // record the frame, then render it with every shared vector alpha resolved to the last one set
            dev.rendering = false
            DeviceParityHarness.settle(f)
            f.container.draw(Canvas(Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)))
            dev.rendering = true
            val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
            f.container.draw(Canvas(bmp))
            File(DeviceParityHarness.outDir, "phone_ai_${name}_emulated_device.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the AI tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        snapBoth("lowdpi_ai")
        val noModel = DeviceParityHarness.build { it.putBoolean("pro_unlocked", true) }
        DeviceParityHarness.openTab(noModel, "ai")
        DeviceParityHarness.snap(noModel, "lowdpi_ai_pro_nomodel.png")
        snapBoth("lowdpi_ai_vscroll") { it.putString("nav_bar_layout", "vscroll") }
        snapBoth("lowdpi_ai_compact") { it.putFloat("key_h", 0.9f) }
    }
}
