package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Renders the About screen's house sections, The House and the Licences list (plus one
 * full-text sheet) at phone density to build/device-parity/, for a human to look at.
 * Skipped unless `-Dskinparity` is set, like the other DeviceParity renders.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutSuiteRenderTest {

    private val out: File get() = File("build/device-parity").apply { mkdirs() }

    private fun draw(root: View, widthPx: Int, name: String, heightPx: Int? = null) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            if (heightPx != null) View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
            else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val bmp = Bitmap.createBitmap(root.measuredWidth, root.measuredHeight, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        root.draw(c)
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun contentOf(a: android.app.Activity): ViewGroup {
        val content = a.findViewById<ViewGroup>(android.R.id.content)
        // houseScaffold's root, wrapped in the activity's content frame.
        return content
    }

    @Test fun `render about`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        val d = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_about_render", Context.MODE_PRIVATE)
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(activity, prefs)
        val holder = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (8 * d).toInt(), (18 * d).toInt(), (24 * d).toInt())
        }
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, holder)
        SettingsActivity::class.java.getDeclaredMethod("buildAbout", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, d)
        draw(holder, w, "about_house.png")
    }

    @Test fun `render the house`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val a = Robolectric.buildActivity(SuiteActivity::class.java).setup().get()
        val w = a.resources.displayMetrics.widthPixels
        draw(contentOf(a), w, "suite_house.png")
    }

    @Test fun `render licences and a sheet`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val a = Robolectric.buildActivity(LicencesActivity::class.java).setup().get()
        val w = a.resources.displayMetrics.widthPixels
        draw(contentOf(a), w, "licences_list.png")
        a.showText(LicenceCatalog.all.first { it.id == "wordnet" })
        val sheet = ShadowDialog.getLatestDialog().window!!.decorView
        draw(sheet, w, "licences_sheet_wordnet.png")
        a.showText(LicenceCatalog.all.first { it.id == "jmdict" })
        draw(ShadowDialog.getLatestDialog().window!!.decorView, w, "licences_sheet_jmdict.png")
    }
}
