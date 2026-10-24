package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Jotpad at phone density (and a lower one): the Jot tab (nav and row mode), the keyboard's quick-jot band in
 * its four states, the Notes list, the editor. Gated like every device-parity render (`-Dskinparity=1`); writes
 * `build/device-parity/jot_*.png`. The graph screen's WebView is not drawable here: see scripts/notes_graph_check.mjs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityJotRenderTest {

    private fun attachField(f: DeviceParityHarness.Fixture, text: String, selection: Pair<Int, Int>? = null) {
        val editText = EditText(f.service)
        editText.setText(text)
        if (selection != null) editText.setSelection(selection.first, selection.second) else editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.whatsapp" }))
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }.set(f.service, ic)
    }

    private fun typeIntoBand(f: DeviceParityHarness.Fixture, text: String) {
        val m = NativeKeyboardView::class.java.getDeclaredMethod("searchAppend", String::class.java).also { it.isAccessible = true }
        for (c in text) m.invoke(f.view, c.toString())
    }

    private fun tapChip(f: DeviceParityHarness.Fixture, label: String) {
        val i = f.view.searchResults().indexOf(label)
        val r = f.view.searchResultRectsForTest()[i]
        val scale = NativeKeyboardView::class.java.getDeclaredField("scale").also { it.isAccessible = true }.get(f.view) as Float
        val xo = NativeKeyboardView::class.java.getDeclaredField("xOffset").also { it.isAccessible = true }.get(f.view) as Float
        val x = r.centerX() * scale + xo; val y = r.centerY() * scale
        val t = android.os.SystemClock.uptimeMillis()
        f.view.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0))
        f.view.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 20, android.view.MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun host(f: DeviceParityHarness.Fixture, name: String, vararg a: Pair<Class<*>, Any?>) = DeviceParityHarness.call(f.service, name, *a)

    private fun render(prefix: String) {
        NoteStore.resetShared(); File(RuntimeEnvironment.getApplication().filesDir, "notes").deleteRecursively()

        // The Jot tab: on the nav, and opened from a Trackpad Row "jot" icon (row mode, no nav).
        val tab = DeviceParityHarness.build()
        attachField(tab, "Pick up the parcel from the post office before 6, and ask about the missing letter.")
        DeviceParityHarness.openTab(tab, "jot")
        DeviceParityHarness.snap(tab, "${prefix}_jot_tab.png")
        val tabSaved = DeviceParityHarness.build { it.putString("row_items", "clip,jot,emoji,pad") }
        attachField(tabSaved, "Pick up the parcel from the post office before 6, and ask about the missing letter.")
        DeviceParityHarness.token(tabSaved, "jot")
        run {
            val v = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(tabSaved.panel) as View
            findByDesc(v, "Save the selection")!!.performClick()
        }
        DeviceParityHarness.snap(tabSaved, "${prefix}_jot_tab_row_saved.png")

        // The quick-jot band: typing, ask-before-discard, saved.
        val band = DeviceParityHarness.build()
        attachField(band, "host text stays put")
        host(band, "doStartQuickJot")
        DeviceParityHarness.snap(band, "${prefix}_jot_band_empty.png")
        typeIntoBand(band, "Idea: let the keyboard save a thought as a note #idea")
        DeviceParityHarness.snap(band, "${prefix}_jot_band_typing.png")
        val closeR = band.view.searchCloseRectForTest()!!
        val scale = NativeKeyboardView::class.java.getDeclaredField("scale").also { it.isAccessible = true }.get(band.view) as Float
        val xo = NativeKeyboardView::class.java.getDeclaredField("xOffset").also { it.isAccessible = true }.get(band.view) as Float
        val t = android.os.SystemClock.uptimeMillis()
        band.view.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, closeR.centerX() * scale + xo, closeR.centerY() * scale, 0))
        band.view.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 20, android.view.MotionEvent.ACTION_UP, closeR.centerX() * scale + xo, closeR.centerY() * scale, 0))
        DeviceParityHarness.snap(band, "${prefix}_jot_band_discard.png")
        tapChip(band, "Keep typing")
        tapChip(band, "Save ✓")
        DeviceParityHarness.snap(band, "${prefix}_jot_band_saved.png")

        // Saved from a held "jot" row icon / the edit overlay: the same saved band, with the field untouched.
        val held = DeviceParityHarness.build { it.putString("row_items", "clip,jot,emoji,pad") }
        attachField(held, "a selection", 2 to 11)
        host(held, "handleNativeToolsTokenLongPress", String::class.java to "jot")
        DeviceParityHarness.snap(held, "${prefix}_jot_held_saved.png")

        // The Notes screen and the editor.
        val s = NoteStore.forContext(RuntimeEnvironment.getApplication())
        s.create("# Lisbon trip\nFlights booked, hotel near the tram. See [[Packing list]]. #travel #2026")
        s.create("# Packing list\nPassport, charger, adapter, a good book. #travel")
        s.create("# App idea: jot from anywhere\nA keyboard that saves a thought as a note, from any app. #idea #clackpad [[Graph of notes]]")
        s.create("# Graph of notes\nLinks and tags draw the graph by themselves. #idea")
        s.create("# ideas.md\nImported from a file; the name is the title.", mapOf("title" to "ideas.md", "source" to "content://docs/ideas.md"))
        s.create("# Untitled thoughts\nno tags here, just a long line of text that goes on and on so the snippet is clipped at two lines when it is long enough to wrap around the row")
        draw(Robolectric.buildActivity(NotesActivity::class.java).setup().visible().get(), "${prefix}_notes_list.png")
        val editor = Robolectric.buildActivity(NoteEditorActivity::class.java, NoteEditorActivity.intent(RuntimeEnvironment.getApplication(), s.list().first { it.title == "App idea: jot from anywhere" }.id)).setup().visible().get()
        draw(editor, "${prefix}_note_editor.png")
        NoteStore.resetShared(); File(RuntimeEnvironment.getApplication().filesDir, "notes").deleteRecursively()
    }

    private fun findByDesc(v: View, d: String): View? {
        if (v.contentDescription?.toString()?.startsWith(d) == true) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findByDesc(v.getChildAt(i), d)?.let { return it }
        return null
    }

    private fun draw(a: Activity, name: String) {
        val dm = RuntimeEnvironment.getApplication().resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `render Jotpad at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render Jotpad at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
