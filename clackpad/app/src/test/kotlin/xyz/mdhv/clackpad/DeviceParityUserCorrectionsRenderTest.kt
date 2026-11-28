package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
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
 * My corrections at phone density (405x900 dp xxhdpi) and at 288 dpi (675x1400 dp): the populated list (own rules, Clackpad's
 * identified fixes with counts, words left alone), the inline editor with an error, the Undo strip after a delete, and the empty state.
 * Gated like every device-parity render (`-Dskinparity=1`); writes `build/device-parity/corrections_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityUserCorrectionsRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun clean() {
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun after() { AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME) }

    private fun populate() {
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, true).commit()
        val day = AnalyticsStore.dayOf(System.currentTimeMillis())
        val b = AnalyticsBatch()
        for ((t, f, ar) in listOf(
            Triple("recieve", "receive", 23 to 1), Triple("definately", "definitely", 17 to 5), Triple("adn", "and", 12 to 0),
            Triple("wierd", "weird", 9 to 3), Triple("seperate", "separate", 7 to 0), Triple("teh", "tha", 4 to 1),
        )) {
            b.add(day, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair(t, f), ar.first.toLong())
            b.add(day, AnalyticsKeys.FIX_REV, AnalyticsKeys.pair(t, f), ar.second.toLong())
        }
        AnalyticsStore.forContext(app).write(b)
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit()
            .putString("user_corrections", """{"teh":"tha","frend":"friend","omw":"on my way"}""")
            .putString("no_correct", "ok,gonna,kinda").commit()
    }

    private fun draw(a: Activity, name: String) {
        val dm = app.resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out }
    private fun byTag(a: Activity, tag: String) = views(a.window.decorView).first { it.tag == tag }

    private fun scenes(prefix: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        // empty
        var a = Robolectric.buildActivity(UserCorrectionsActivity::class.java).setup().get()
        draw(a, "corrections_${prefix}_empty.png")
        populate()
        a = Robolectric.buildActivity(UserCorrectionsActivity::class.java).setup().get()
        draw(a, "corrections_${prefix}_list.png")
        // inline editor with an error
        byTag(a, UserCorrectionsActivity.TAG_EDIT + "frend").performClick()
        (byTag(a, UserCorrectionsActivity.TAG_FIX_FIELD) as EditText).setText("two words")
        byTag(a, UserCorrectionsActivity.TAG_SAVE).performClick()
        draw(a, "corrections_${prefix}_edit_error.png")
        byTag(a, UserCorrectionsActivity.TAG_CANCEL).performClick()
        // add card
        byTag(a, UserCorrectionsActivity.TAG_ADD).performClick()
        (byTag(a, UserCorrectionsActivity.TAG_TYPO_FIELD) as EditText).setText("teh")
        draw(a, "corrections_${prefix}_add.png")
        byTag(a, UserCorrectionsActivity.TAG_CANCEL).performClick()
        // delete -> undo strip
        byTag(a, UserCorrectionsActivity.TAG_DELETE + "recieve").performClick()
        draw(a, "corrections_${prefix}_undo.png")
    }

    @Test fun `render at phone density`() = scenes("w405")

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render at 288 dpi`() = scenes("w675")

    @Test @Config(qualifiers = "w405dp-h900dp-xxhdpi")
    fun `render with analytics off`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit()
            .putString("user_corrections", """{"teh":"tha","frend":"friend"}""").putString("no_correct", "ok,gonna").commit()
        draw(Robolectric.buildActivity(UserCorrectionsActivity::class.java).setup().get(), "corrections_w405_analytics_off.png")
    }
}
