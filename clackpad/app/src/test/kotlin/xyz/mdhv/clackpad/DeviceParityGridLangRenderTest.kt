package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / item C -- the Custom Grid editor and the language tile rows at the four phone widths
 * the review asked for (1215 px xxhdpi = 405 dp, 288 dpi = 675 dp, 360 dp, 320 dp) plus the Dictionary
 * tab on the landscape board, with the Dictionary tab in portrait. Gated like every device-parity
 * render (`-Dskinparity=1`); writes `build/device-parity/gl_<width>_*.png`.
 *
 * The common states (`_grid_1..3`, `_tiles_settings`, `_dict_tab_*`) only use APIs that exist before and after the
 * round-22 change, so the same test produced the "before" and the "after" pictures; `_grid_4..6` are states only the
 * round-22 editor has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityGridLangRenderTest {

    // ── Settings: the grid editor ──────────────────────────────────────────────────────────

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun top(v: View, root: View): Int {
        var y = 0; var cur = v
        while (cur !== root) { y += cur.top; cur = cur.parent as View }
        return y
    }

    private fun byDesc(root: View, prefix: String): View =
        all(root).first { it.visibility == View.VISIBLE && it.contentDescription?.toString()?.startsWith(prefix) == true }

    private fun settingsWith(prefs: SharedPreferences): SettingsActivity {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(activity, prefs)
        return activity
    }

    private fun renderGrid(name: String, geometry: String = "custom", savedGrid: String? = null, act: (View) -> Unit = {}) {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_gl_render_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also { if (savedGrid != null) it.putString("custom_grid", savedGrid) }
            .putString("layout_geometry", geometry).commit()
        val activity = settingsWith(prefs)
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
        layoutPage(); act(page); layoutPage()
        val geo = all(page).filterIsInstance<TextView>().first { it.text.toString().equals("Custom Grid", ignoreCase = true) }
        val end = all(page).filterIsInstance<TextView>().first { it.text.toString().endsWith("Advanced: raw JSON") }
        val y0 = (top(geo, page) - 12 * d).toInt().coerceAtLeast(0)
        val y1 = (top(end, page) + end.height + 28 * d).toInt().coerceAtMost(page.height)
        val bmp = Bitmap.createBitmap(w, page.height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        val crop = Bitmap.createBitmap(bmp, 0, y0, w, y1 - y0)
        File(DeviceParityHarness.outDir, name).outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun gridStates(prefix: String) {
        renderGrid("gl_${prefix}_grid_1_starter.png")
        renderGrid("gl_${prefix}_grid_2_space_selected.png") { page -> byDesc(page, "Row 3, column 5").performClick() }
        // the editor of someone who was on Ortho before choosing Custom: nothing saved, the pref already says custom
        renderGrid("gl_${prefix}_grid_3_ex_ortho.png", geometry = "ortho")
    }

    /** States only the round-22 editor has: a far key selected (the grid scrolled to it), punctuation placed, a legacy grid. */
    private fun gridNewStates(prefix: String) {
        fun still(page: View) { all(page).filterIsInstance<CustomGridScrollView>().single().animateReveal = false }
        renderGrid("gl_${prefix}_grid_4_far_key_selected.png") { page ->
            still(page); byDesc(page, "Row 1, column 10").performClick()
        }
        renderGrid("gl_${prefix}_grid_5_punctuation_placed.png") { page ->
            still(page)
            byDesc(page, "Add a column").performClick()
            byDesc(page, "Comma, ").performClick(); byDesc(page, "Row 1, column 11").performClick()
            byDesc(page, "Question mark, ").performClick(); byDesc(page, "Row 2, column 11").performClick()
            byDesc(page, "Row 1, column 11").performClick()
        }
        renderGrid("gl_${prefix}_grid_6_legacy_default_spots.png", savedGrid = legacy)
        // Cols + at the far end of the row: the new column is scrolled into view
        renderGrid("gl_${prefix}_grid_7_cols_plus_revealed.png") { page ->
            still(page)
            byDesc(page, "Add a column").performClick()
        }
        // the scroller at the far end: the fade, chevron and outline on the LEFT, the overview window at the right
        renderGrid("gl_${prefix}_grid_8_scrolled_to_end.png") { page ->
            val sc = all(page).filterIsInstance<CustomGridScrollView>().single()
            still(page)
            sc.scrollTo(CustomGridScrollMath.maxScroll(sc.contentWidthPx(), sc.viewportWidthPx()), 0)
        }
    }

    private val legacy = """["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]"""

    // ── Settings: the tile rows ────────────────────────────────────────────────────────────

    private fun build(activity: SettingsActivity, name: String): View {
        val m = SettingsActivity::class.java.getDeclaredMethod(name, Float::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(activity, activity.resources.displayMetrics.density) as View
    }

    private fun tileRows(prefix: String) {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_gl_render_prefs", Context.MODE_PRIVATE)
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(app)
        prefs.edit().clear().putString("lang2", "ja").putString("translate_lang", "de").commit()
        val activity = settingsWith(prefs)
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, LinearLayout(activity))
        val w = app.resources.displayMetrics.widthPixels
        val d = activity.resources.displayMetrics.density
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (12 * d).toInt())
        }
        for (n in listOf("langChips", "translateLangChips")) page.addView(build(activity, n), LinearLayout.LayoutParams(-1, -2))
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, w, page.measuredHeight)
        val bmp = Bitmap.createBitmap(w, page.measuredHeight, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, "gl_${prefix}_tiles_settings.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ── the Dictionary tab, portrait ───────────────────────────────────────────────────────

    private fun dictTab(prefix: String) {
        for (lang in listOf("en", "zh", "ar")) {
            val f = DeviceParityHarness.build { it.putString("dict_lang", lang) }
            DeviceParityHarness.openTab(f, ToolsTabDefine.ID)
            DeviceParityHarness.snap(f, "gl_${prefix}_dict_tab_$lang.png")
        }
    }

    /** Puts [text] before the caret of a real EditText-backed connection, so the Dictionary tab seeds its query from it. */
    private fun attachField(service: HorizKeebService, text: String) {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.dict" }))
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, ic)
    }

    private fun defineContent(service: HorizKeebService): DefineContentView {
        val panel = DeviceParityHarness.field(service, "toolsPanel") as NativeToolsPanel
        val tab = (0 until panel.childCount).map { panel.getChildAt(it) }.filterIsInstance<DefineTabView>().single()
        return tab.contentViewForTest()
    }

    /**
     * Round 22 (merge of the grid/lang and tab-text branches): "key" looked up, the language row folded into the chip
     * (what an entry shows) and then unfolded by a tap on the chip (the 44dp-plus tiles, scrolling where nine do not fit).
     */
    private fun dictKeyTab(prefix: String) {
        val f = DeviceParityHarness.build()
        attachField(f.service, "I am key")
        DeviceParityHarness.openTab(f, ToolsTabDefine.ID)
        DeviceParityHarness.snap(f, "gl_${prefix}_dict_tab_key_1_folded.png")
        defineContent(f.service).toggleLangRowForTest()
        DeviceParityHarness.snap(f, "gl_${prefix}_dict_tab_key_2_unfolded.png")
        // an unfolded row opens on the chosen language (Arabic: the far end of a row that scrolls)
        val ar = DeviceParityHarness.build { it.putString("dict_lang", "ar") }
        attachField(ar.service, "I am key")
        DeviceParityHarness.openTab(ar, ToolsTabDefine.ID)
        defineContent(ar.service).toggleLangRowForTest()
        DeviceParityHarness.snap(ar, "gl_${prefix}_dict_tab_key_3_unfolded_on_ar.png")
    }

    private fun portrait(prefix: String) {
        gridStates(prefix)
        gridNewStates(prefix)
        tileRows(prefix)
        dictTab(prefix)
        dictKeyTab(prefix)
    }

    @Test
    fun `render at 1215px xxhdpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        portrait("w405")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render at 288dpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        portrait("w675")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `render at 360dp`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        portrait("w360")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `render at 320dp`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        portrait("w320")
    }

    // ── the Dictionary tab, landscape ──────────────────────────────────────────────────────

    private class Land(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
    }

    private fun buildLand(seed: (SharedPreferences.Editor) -> Unit = {}): Land {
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
        val f = Land(service, container, view)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    private fun snapLand(f: Land, name: String) {
        val looper = shadowOf(android.os.Looper.getMainLooper())
        repeat(3) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(150) }
        f.relayout()
        looper.idleFor(java.time.Duration.ofMillis(400))
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun landscape(prefix: String) {
        for (lang in listOf("en", "ja")) {
            val f = buildLand { it.putString("dict_lang", lang) }
            DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to ToolsTabDefine.ID, Boolean::class.javaPrimitiveType!! to false)
            snapLand(f, "gl_${prefix}_dict_tab_$lang.png")
        }
        // "key" looked up: the row folded into the chip (the entry gets the body), then unfolded by a tap on the chip
        val k = buildLand()
        attachField(k.service, "I am key")
        DeviceParityHarness.call(k.service, "openToolsTab", String::class.java to ToolsTabDefine.ID, Boolean::class.javaPrimitiveType!! to false)
        snapLand(k, "gl_${prefix}_dict_tab_key_1_folded.png")
        defineContent(k.service).toggleLangRowForTest()
        snapLand(k, "gl_${prefix}_dict_tab_key_2_unfolded.png")
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `render the Dictionary tab on a 896dp landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        landscape("land896")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun `render the Dictionary tab on a 640dp landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        landscape("land640")
    }
}
