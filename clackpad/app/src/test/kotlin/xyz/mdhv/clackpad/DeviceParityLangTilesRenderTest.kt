package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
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
 * Round 21 / C -- the language tiles at phone density (see [DeviceParityHarness]): the Dictionary
 * tab with every language selected, and the Settings pickers (Second Language, Inline Translation
 * target) with a spread of selections and pack states. Three widths: 1215px xxhdpi (405dp), 288dpi
 * (675dp-wide tablet-ish), a 360dp and a 320dp-wide phone.
 *
 * Run with -Dskinparity=1; PNGs go to build/device-parity/langtiles_*.png.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityLangTilesRenderTest {

    private fun renderTab(prefix: String) {
        for (lang in MultiLangDict.LANGS.map { it.code }) {
            val f = DeviceParityHarness.build { it.putString("dict_lang", lang) }
            DeviceParityHarness.openTab(f, ToolsTabDefine.ID)
            DeviceParityHarness.snap(f, "langtiles_${prefix}_tab_$lang.png")
        }
    }

    private fun settingsActivity(prefs: android.content.SharedPreferences): SettingsActivity {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        contentField.set(activity, LinearLayout(activity))
        return activity
    }

    private fun build(activity: SettingsActivity, name: String): View {
        val m = SettingsActivity::class.java.getDeclaredMethod(name, Float::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(activity, activity.resources.displayMetrics.density) as View
    }

    /** The row as the Settings ScrollView hosts it: black page, 18dp side padding, the section above it. */
    private fun snapRow(activity: SettingsActivity, rows: List<View>, name: String) {
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        val d = activity.resources.displayMetrics.density
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (12 * d).toInt())
        }
        rows.forEach { page.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, w, page.measuredHeight)
        val bmp = Bitmap.createBitmap(w, page.measuredHeight, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderSettings(prefix: String) {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_langtiles_render_prefs", Context.MODE_PRIVATE)
        // translateLangChips asks ML Kit which packs are on disk; its context is normally set up by
        // a content provider that a unit test never starts.
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(app)
        for (sel in listOf("off", "es", "hi", "ja", "ko", "zh", "ml")) {
            prefs.edit().clear().putString("lang2", sel).putString("translate_lang", if (sel == "off") "en" else if (sel in listOf("ja", "ko", "zh", "ml")) "de" else sel).commit()
            val activity = settingsActivity(prefs)
            snapRow(activity, listOf(build(activity, "langChips"), build(activity, "translateLangChips")), "langtiles_${prefix}_settings_$sel.png")
        }
        // the translate row with every pack state on show (what TranslateEngine's batched query fills in):
        // all twelve tiles, the three states cycling, once with French chosen and once with Indonesian
        // (the widest glyph, "Ny") and Hindi chosen
        val colors = LangTilePainter.Colors(accent = Color.parseColor("#8E7BFF"), tileFill = Color.parseColor("#15131D"), tileStroke = Color.parseColor("#2A2738"))
        val states = listOf(LangTileView.Badge.READY, LangTileView.Badge.DOWNLOADABLE, LangTileView.Badge.BUSY)
        for ((suffix, chosen) in listOf("badges" to "fr", "badges_id" to "id")) {
            prefs.edit().clear().putString("translate_lang", chosen).commit()
            val activity = settingsActivity(prefs)
            val grid = LangTileGrid(activity)
            for ((i, code) in listOf("en", "hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro").withIndex()) {
                grid.addView(LangTileView(activity, LangTiles.of(code), colors).apply { badge = states[(i + (if (chosen == "id") 1 else 0)) % 3]; isSelected = code == chosen })
            }
            snapRow(activity, listOf(grid), "langtiles_${prefix}_settings_$suffix.png")
        }
    }

    @Test
    fun `render the language tiles at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderTab("phone")
        renderSettings("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the language tiles at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderTab("lowdpi")
        renderSettings("lowdpi")
    }

    @Test
    @Config(qualifiers = "w360dp-h760dp-xxhdpi")
    fun `render the language tiles on a 360dp phone`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderTab("w360")
        renderSettings("w360")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `render the language tiles on a 320dp phone`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderTab("narrow")
        renderSettings("narrow")
    }
}
