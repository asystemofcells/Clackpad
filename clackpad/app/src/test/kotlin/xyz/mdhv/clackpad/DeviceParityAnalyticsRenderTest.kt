package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Analytics & Trends at phone density (1215 px wide, xxhdpi), at 288 dpi, and in landscape: the first-visit explanation, the off and empty
 * states, the populated dashboard (the top of the screen, each block on its own, the whole page), the insight banner, and the
 * home's three sections. Gated like every device-parity render (`-Dskinparity=1`); writes `build/device-parity/analytics_*.png`.
 * The word graph's WebView is not drawable here: see scripts/analytics_graph_check.mjs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityAnalyticsRenderTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val today get() = AnalyticsStore.dayOf(now)

    @Before fun clean() {
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared()
        app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear()
            .putString("learned_words", """{"en":{"yaar":6,"lol":9,"brb":4,"bangalore":3}}""").putString("user_words", "chai,kubectl")
            .putBoolean("tutorial_seen", true).commit()
    }
    @After fun after() { AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME) }

    private fun populate() {
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, true).commit()
        AnalyticsTestData.populate(AnalyticsStore.forContext(app), today, true, now)
    }

    private fun layoutDecor(a: Activity): View {
        val dm = app.resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
        return decor
    }

    private fun save(b: Bitmap, name: String) { File(DeviceParityHarness.outDir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    private fun draw(a: Activity, name: String) {
        val decor = layoutDecor(a)
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp)); save(bmp, name)
    }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out }

    /** The scroll content at full length, plus one crop per card. */
    private fun drawPage(a: Activity, prefix: String, cards: Boolean) {
        layoutDecor(a)
        val scroll = views(a.window.decorView).first { it is ScrollView } as ScrollView
        val content = scroll.getChildAt(0) as ViewGroup
        val w = content.width; val h = content.height
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.BLACK); content.draw(c)
        save(bmp, "${prefix}_page.png")
        if (!cards) return
        var n = 0
        for (i in 0 until content.childCount) {
            val card = content.getChildAt(i)
            if (card.height < 40) continue
            val title = views(card).filterIsInstance<TextView>().firstOrNull { it.text.isNotBlank() }?.text?.toString().orEmpty()
                .lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24)
            val top = (card.top - 8).coerceAtLeast(0); val bottom = (card.bottom + 8).coerceAtMost(h)
            val crop = Bitmap.createBitmap(bmp, 0, top, w, bottom - top)
            save(crop, "${prefix}_card_%02d_%s.png".format(++n, title))
        }
    }

    private fun renderAll(prefix: String) {
        // the first-visit explanation (nothing recorded yet)
        val consent = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get()
        draw(consent, "${prefix}_consent_top.png"); drawPage(consent, "${prefix}_consent", cards = false)

        // declined: the off state; turned on with nothing counted yet: the empty dashboard
        AnalyticsSettings.setConsentSeen(app)
        draw(Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get(), "${prefix}_off.png")
        AnalyticsSettings.setOn(app, true)
        val empty = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get()
        draw(empty, "${prefix}_empty_top.png"); drawPage(empty, "${prefix}_empty", cards = false)
        AnalyticsSettings.setOn(app, false)

        // the populated dashboard
        populate()
        val dash = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get()
        draw(dash, "${prefix}_dashboard_top.png")
        drawPage(dash, "${prefix}_dashboard", cards = true)

        // counts-only: the word cards ask for word-level instead of showing nothing
        AnalyticsSettings.setWordLevel(app, false)
        app.deleteDatabase(AnalyticsStore.DB_NAME); AnalyticsStore.resetShared()
        AnalyticsTestData.populate(AnalyticsStore.forContext(app), today, false, now)
        draw(Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get(), "${prefix}_counts_only_top.png")
    }

    @Test fun `render Analytics at phone density`() { Assume.assumeTrue(System.getProperty("skinparity") != null); renderAll("analytics_phone") }

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render Analytics at 288 dpi`() { Assume.assumeTrue(System.getProperty("skinparity") != null); renderAll("analytics_288") }

    @Test @Config(qualifiers = "w900dp-h405dp-land-xxhdpi")
    fun `render Analytics in landscape`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        AnalyticsSettings.setConsentSeen(app); AnalyticsSettings.setOn(app, true)
        val empty = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get()
        draw(empty, "analytics_landscape_empty_top.png"); drawPage(empty, "analytics_landscape_empty", cards = false)
        populate()
        val a = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().visible().get()
        draw(a, "analytics_landscape_top.png"); drawPage(a, "analytics_landscape", cards = false)
    }

    @Test fun `render the home with its three sections`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        draw(Robolectric.buildActivity(SettingsActivity::class.java).setup().visible().get(), "analytics_home_three_sections.png")
    }

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the home with its three sections at 288 dpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        draw(Robolectric.buildActivity(SettingsActivity::class.java).setup().visible().get(), "analytics_288_home_three_sections.png")
    }

    @Test fun `render the settings privacy switches`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible().get()
        var v: View = views(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == "Privacy" }
        while (!v.isClickable) v = v.parent as View
        v.performClick()
        val scroll = views(a.window.decorView).first { it is ScrollView } as ScrollView
        val header = views(scroll).filterIsInstance<TextView>().first { it.text.toString() == "ANALYTICS & TRENDS" }
        layoutDecor(a)
        scroll.scrollTo(0, (header.parent as View).top + header.top - 40)
        draw(a, "analytics_settings_privacy.png")
    }
}
