package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 20 / A — the landscape ("landport") console strip at phone density: ordinary suggestions with and without
 * the "Fix typos" chip, the autocorrect pending choice, glide alternatives. The brief's portrait chip rule is
 * portrait-board geometry; the landscape strip is a small centred flex-wrap block inside the console, so what is
 * checked here is that the same labelled, contextual chip is there and that nothing in it overlaps. Output:
 * `app/build/device-parity/`. Skipped unless `-Dskinparity` is set. Landscape qualifiers must be ordered
 * `w896dp-h405dp-land-xxhdpi`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripPolishLandscapeRenderTest {

    private fun build(): NativeLandscapeKeyboardView {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val view = NativeLandscapeKeyboardView(app)
        view.applyPrefs(prefs)
        val w = app.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun snap(view: View, name: String) {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(24, 24, 28))
        view.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `render the landscape strip states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val v = build()
        v.setSuggestions(listOf("the", "that", "this", "there", "then", "these"))
        snap(v, "landscape_a_ordinary.png")
        v.setProofreadAvailable(true)
        snap(v, "landscape_b_fix_typos_chip.png")
        v.setProofreadAvailable(false)
        v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        snap(v, "landscape_c_pending_choice.png")
        v.setPendingChoice(null)
        v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        snap(v, "landscape_d_glide_alternatives.png")
        v.setGlideAlternatives(null)
        v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        snap(v, "landscape_e_smart_chip_phone.png")
    }
}
