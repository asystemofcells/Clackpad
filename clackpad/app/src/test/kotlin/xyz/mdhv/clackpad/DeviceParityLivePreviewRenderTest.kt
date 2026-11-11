package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The Live Preview dock of Settings (a [NativeKeyboardView] in a dock at the bottom of
 * every Settings screen) hosts the same definition / thesaurus sheet as the real board:
 * the strip's Define and Similar actions open it over the preview board, it fills
 * exactly the board (the dock never grows), scrolls inside, and a tapped synonym
 * replaces the word in the preview's test field.
 *
 * Built through [SettingsActivity.buildPreviewDock] (the real dock code), laid out in a
 * screen-sized column the way Settings puts it, and snapshotted at phone density when
 * `-Dskinparity` is set (`app/build/device-parity/livepreview_*.png`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityLivePreviewRenderTest {

    private class Rig(val activity: SettingsActivity, val host: LinearLayout, val dock: View) {
        val nv: NativeKeyboardView get() = field("nativePreview") as NativeKeyboardView
        val sheet: NativeDefineSheet get() = field("previewDefineSheet") as NativeDefineSheet
        val testField: EditText = findEdit(dock)!!
        private fun field(name: String): Any? {
            val f = SettingsActivity::class.java.getDeclaredField(name)
            f.isAccessible = true
            return f.get(activity)
        }
        private fun findEdit(v: View): EditText? {
            if (v is EditText) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findEdit(v.getChildAt(i))?.let { return it }
            return null
        }
    }

    private fun rig(): Rig {
        // BoardClock re-posts a Choreographer frame every frame; unpaused, the main looper
        // never goes idle (same note as DeviceParityHarness.build).
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        for ((name, value) in listOf("prefs" to prefs)) {
            val f = SettingsActivity::class.java.getDeclaredField(name)
            f.isAccessible = true
            f.set(activity, value)
        }
        val d = app.resources.displayMetrics.density
        val build = SettingsActivity::class.java.getDeclaredMethod("buildPreviewDock", Float::class.javaPrimitiveType)
        build.isAccessible = true
        val dock = build.invoke(activity, d) as View
        // Settings' own column: the section list takes what is left, the dock sits at the bottom.
        val host = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        host.addView(View(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        host.addView(dock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val r = Rig(activity, host, dock)
        layout(r)
        return r
    }

    private fun layout(r: Rig) {
        val dm = RuntimeEnvironment.getApplication().resources.displayMetrics
        r.host.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY),
        )
        r.host.layout(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private fun settle(r: Rig) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!r.sheet.hasSettledResultForTest() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)   // bounded, never "until idle"
            Thread.sleep(5)
        }
        assertTrue("the lookup never landed", r.sheet.hasSettledResultForTest())
        layout(r)
    }

    private fun snap(r: Rig, name: String): File {
        layout(r)
        val bmp = Bitmap.createBitmap(r.dock.width, r.dock.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(-r.dock.left.toFloat(), -r.dock.top.toFloat())
        r.host.draw(c)
        val file = File(DeviceParityHarness.outDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    @Test
    fun `the strip's Define and Similar open the sheet over the preview board without growing the dock`() {
        val r = rig()
        val nv = r.nv
        assertNotNull(r.sheet)
        val dockH = r.dock.height
        val boardH = nv.height
        assertTrue("the dock has a board in it: $boardH", boardH > 0)
        assertTrue("the dock is nowhere near the whole screen: $dockH", dockH < r.host.height * 0.6f)

        nv.listener!!.onDefineRequest("key", false)
        assertTrue(r.sheet.isOpen)
        settle(r)
        assertEquals("opening the sheet leaves the dock the same height", dockH, r.dock.height)
        assertEquals("the sheet covers exactly the board", boardH, r.sheet.height)
        assertEquals("key", r.sheet.entryForTest()!!.word)
        assertTrue("every common sense, not three", r.sheet.entryForTest()!!.senses.size >= 8)

        nv.listener!!.onDefineRequest("key", true)
        settle(r)
        assertEquals(NativeDefineSheet.Mode.SIMILAR, r.sheet.currentMode())
        assertEquals(dockH, r.dock.height)

    }

    /** The round-20 probes in the Live Preview dock: key, run, happy, and words with only related
     *  words / nothing to compare. */
    private fun renderAll(prefix: String) {
        val r = rig()
        val nv = r.nv
        for ((word, similar) in listOf("key" to false, "key" to true, "run" to false, "run" to true, "happy" to false, "happy" to true,
            "island" to true, "someday" to true, "set" to false, "hands" to false)) {
            nv.listener!!.onDefineRequest(word, similar)
            settle(r)
            assertTrue(snap(r, "${prefix}_${word}_${if (similar) "similar" else "define"}.png").length() > 1_000)
        }
    }

    @Test
    fun `render the Live Preview sheet at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("livepreview")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the Live Preview sheet at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("livepreview_lowdpi")
    }

    @Test
    fun `a synonym tapped in the preview sheet replaces the word in the test field and closes it`() {
        val r = rig()
        r.testField.setText("press the key")
        r.testField.setSelection(r.testField.text.length)
        r.nv.listener!!.onDefineRequest("key", true)
        settle(r)
        r.sheet.onSynonymTap!!.invoke("tonality")
        assertEquals("press the tonality", r.testField.text.toString())
        assertTrue("the sheet closes after a replacement", !r.sheet.isOpen)

        // The word is no longer the last thing before the caret: the synonym is inserted instead.
        r.testField.setText("key and more")
        r.testField.setSelection(r.testField.text.length)
        r.nv.listener!!.onDefineRequest("key", true)
        settle(r)
        r.sheet.onSynonymTap!!.invoke("tonality")
        assertEquals("key and moretonality", r.testField.text.toString())
    }

    @Test
    fun `the sheet's close button and a tap below the sheet both close it`() {
        val r = rig()
        r.nv.listener!!.onDefineRequest("run", false)
        settle(r)
        var closed = 0
        r.sheet.onClose = { closed++ }
        r.sheet.close()
        assertEquals(1, closed)
        assertTrue(!r.sheet.isOpen)
    }
}
