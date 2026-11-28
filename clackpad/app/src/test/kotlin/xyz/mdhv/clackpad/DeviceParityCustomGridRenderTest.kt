package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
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
 * Round 20 / item D — renders for the eye (skipped unless `-Dskinparity` is set; output goes to
 * `app/build/device-parity/`): the Settings > Keys & Layout > Custom Grid editor with every key
 * visible, and the portrait board for the default arrangement, a rearranged grid and the grid SHIFT key
 * in its three states. Same Robolectric display configs as [DeviceParityRenderTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityCustomGridRenderTest {

    private val legacy = """["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]"""

    /** A plausible hand-made arrangement: backspace top-right, enter on the home row's end, shift
     *  bottom-left and a 3-wide spacebar under the middle. 3 rows x 11 columns, 26 letters. */
    private val rearranged = listOf(
        "Q|W|E|R|T|Y|U|I|O|P|bksp",
        "A|S|D|F|G|H|J|K|L||enter",
        "shift|Z|X|C|V|space|space|space|B|N|M",
    )

    // ── the Settings editor ────────────────────────────────────────────────────────────────

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun top(v: View, root: View): Int {
        var y = 0; var cur = v
        while (cur !== root) { y += cur.top; cur = cur.parent as View }
        return y
    }

    private fun renderSettings(name: String, savedGrid: String?, act: (View) -> Unit = {}) {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_gridrender_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also { if (savedGrid != null) it.putString("custom_grid", savedGrid) }
            .putString("layout_geometry", "custom").commit()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(activity, prefs)
        val holder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, holder)
        val d = activity.resources.displayMetrics.density
        SettingsActivity::class.java.getDeclaredMethod("buildKeys", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, d)

        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((18 * d).toInt(), (8 * d).toInt(), (18 * d).toInt(), (24 * d).toInt())
            addView(holder)
        }
        val w = activity.resources.displayMetrics.widthPixels
        fun layoutPage() {
            page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            page.layout(0, 0, w, page.measuredHeight)
        }
        layoutPage()
        act(page)
        layoutPage()

        // crop from the Grid Geometry picker down to the end of the editor (like the screenshots)
        val geo = all(page).filterIsInstance<TextView>().first { it.text.toString().equals("Grid Geometry", ignoreCase = true) }
        val end = all(page).filterIsInstance<TextView>().first { it.text.toString().endsWith("Advanced: raw JSON") }
        val y0 = (top(geo, page) - 12 * d).toInt().coerceAtLeast(0)
        val y1 = (top(end, page) + end.height + 28 * d).toInt().coerceAtMost(page.height)
        val bmp = Bitmap.createBitmap(w, page.height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        val crop = Bitmap.createBitmap(bmp, 0, y0, w, y1 - y0)
        File(DeviceParityHarness.outDir, name).outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun byDesc(root: View, prefix: String): View =
        all(root).first { it.visibility == View.VISIBLE && it.contentDescription?.toString()?.startsWith(prefix) == true }

    private fun text(root: View, label: String): TextView =
        all(root).filterIsInstance<TextView>().first { it.visibility == View.VISIBLE && it.text.toString() == label }

    private fun renderEditorStates(prefix: String) {
        // 1. nothing saved: the real default board, every key visible
        renderSettings("${prefix}_settings_grid_1_starter.png", null)
        // 2. an existing legacy grid: letters only; the three fixed keys read as unplaced
        renderSettings("${prefix}_settings_grid_2_legacy.png", legacy)
        // 3. the spacebar selected (resize / copy / clear), keys swapped
        renderSettings("${prefix}_settings_grid_3_space_selected.png", null) { page ->
            byDesc(page, "Row 1, column 1").performClick()
            byDesc(page, "Row 1, column 2").performClick()          // Q <-> W
            byDesc(page, "Row 3, column 5").performClick()          // select the space bar
        }
        // 3b. the spacebar moved by "a cell, then the Space chip": one bar, still two cells wide
        renderSettings("${prefix}_settings_grid_3b_space_moved.png", null) { page ->
            byDesc(page, "Add a column").performClick()
            byDesc(page, "Row 1, column 11").performClick()         // select the blank cell ...
            byDesc(page, "Space, ").performClick()                  // ... then the Space chip
        }
        // 4. Shift placed in the grid, a letter cleared -> the unplaced tray, an armed key
        renderSettings("${prefix}_settings_grid_4_shift_unplaced.png", null) { page ->
            byDesc(page, "Add a column").performClick()
            byDesc(page, "Shift, ").performClick(); byDesc(page, "Row 3, column 11").performClick()
            byDesc(page, "Row 1, column 3").performClick(); text(page, "Clear").performClick()   // clear E
            byDesc(page, "Unplaced letter E").performClick()                                  // armed: targets light up
        }
    }

    /** The small-phone / big-font cases the review found clipped: the spacebar's five-button bar. */
    private fun renderSmallPhoneStates(prefix: String) {
        renderSettings("${prefix}_settings_grid_5_space_selected.png", null) { page ->
            byDesc(page, "Row 3, column 5").performClick()          // select the space bar
        }
        renderSettings("${prefix}_settings_grid_6_legacy_armed.png", legacy) { page ->
            byDesc(page, "Backspace, ").performClick()              // an unplaced key armed: Cancel
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `render the custom grid editor on a 360dp phone`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSmallPhoneStates("phone360")
    }

    @Test
    fun `render the custom grid editor at 405dp with the Large font`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        RuntimeEnvironment.setFontScale(1.15f)
        renderSmallPhoneStates("phone405_large")
    }

    @Test
    fun `render the custom grid editor at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderEditorStates("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the custom grid editor at 288dpi with a large system font`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        RuntimeEnvironment.setFontScale(1.6f)
        renderEditorStates("lowdpi")
    }

    // ── the portrait board ─────────────────────────────────────────────────────────────────

    private fun tapShiftKey(f: DeviceParityHarness.Fixture) {
        val r = f.view.keyRectPxOfKindForTest(PortraitKeyPlan.Kind.SHIFT)!!
        val t = android.os.SystemClock.uptimeMillis()
        f.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
        f.view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
    }

    private fun seedGrid(rows: List<String>, style: String? = null): (android.content.SharedPreferences.Editor) -> Unit = { e ->
        e.putString("layout_geometry", "custom")
        e.putString("custom_grid", org.json.JSONArray(rows as List<Any>).toString())
        if (style != null) e.putString("key_style", style)
    }

    private fun renderBoards(prefix: String) {
        // reference: the ordinary staggered board
        DeviceParityHarness.snap(DeviceParityHarness.build { }, "${prefix}_board_0_staggered_reference.png")
        // the starter as saved (what switching to Custom shows) - should read like the reference
        val starter = CustomGridModel.starter().serialize()
        DeviceParityHarness.snap(DeviceParityHarness.build(seedGrid(starter)), "${prefix}_board_1_custom_default.png")
        // a rearranged grid
        DeviceParityHarness.snap(DeviceParityHarness.build(seedGrid(rearranged)), "${prefix}_board_2_custom_rearranged.png")
        // the grid shift key in its states
        val on = DeviceParityHarness.build(seedGrid(rearranged))
        tapShiftKey(on)
        DeviceParityHarness.snap(on, "${prefix}_board_3_shift_on.png")
        val locked = DeviceParityHarness.build(seedGrid(rearranged))
        tapShiftKey(locked); tapShiftKey(locked)
        DeviceParityHarness.snap(locked, "${prefix}_board_4_shift_locked.png")
        // another key style, to be sure the new cap kinds hold up outside the default look
        for (style in listOf("candy", "holo")) {
            val f = DeviceParityHarness.build(seedGrid(rearranged, style))
            tapShiftKey(f); tapShiftKey(f)
            DeviceParityHarness.snap(f, "${prefix}_board_5_${style}_shift_locked.png")
        }
    }

    @Test
    fun `render the portrait board for the default and a rearranged custom grid`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderBoards("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the portrait board for custom grids at 288dpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        RuntimeEnvironment.setFontScale(1.6f)
        renderBoards("lowdpi")
    }
}
