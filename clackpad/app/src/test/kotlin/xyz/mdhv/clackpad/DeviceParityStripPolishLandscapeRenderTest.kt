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
 * Round 20 / A — the landscape ("landport") console strip at phone density, every state the chip rule touches:
 * ordinary suggestions with and without the "Fix typos" chip, the autocorrect pending choice (as typed and kept),
 * glide alternatives, the phone and e-mail smart chips, the Complete chip, a flash line, and a bigger sugg_size.
 * The landscape strip is a small centred block inside the console, so the chips stack or wrap inside it
 * ([StripChipMath.stacked], [StripChipMath.flow]); the review's complaint was that they were still text-hugging
 * pills here. Each state is written as a full-board frame and as a 2x crop of the strip, so the padding can
 * actually be seen. Output: `app/build/device-parity/`. Skipped unless `-Dskinparity` is set. Landscape qualifiers
 * must be ordered `w896dp-h405dp-land-xxhdpi`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripPolishLandscapeRenderTest {

    private fun build(configure: (android.content.SharedPreferences.Editor) -> Unit = {}): NativeLandscapeKeyboardView {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val ed = prefs.edit().clear()
        configure(ed)
        ed.commit()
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

    private fun snap(view: NativeLandscapeKeyboardView, name: String) {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(24, 24, 28))
        view.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // 2x crop of the console strip (plus a margin) so the chip padding can be judged by eye.
        val r = view.stripRectPxForTest()
        val m = 16
        val l = (r.left.toInt() - m).coerceAtLeast(0); val t = (r.top.toInt() - m).coerceAtLeast(0)
        val rt = (r.right.toInt() + m).coerceAtMost(bmp.width); val b = (r.bottom.toInt() + m).coerceAtMost(bmp.height)
        val crop = Bitmap.createBitmap(bmp, l, t, rt - l, b - t)
        val big = Bitmap.createScaledBitmap(crop, crop.width * 2, crop.height * 2, true)
        File(DeviceParityHarness.outDir, name.removeSuffix(".png") + "_crop2x.png").outputStream().use { big.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderStates(prefix: String) {
        val v = build()
        v.setSuggestions(listOf("the", "that", "this", "there", "then", "these"))
        snap(v, "${prefix}_a_ordinary.png")
        v.setProofreadAvailable(true)
        snap(v, "${prefix}_b_fix_typos_chip.png")
        v.setProofreadAvailable(false)
        v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        snap(v, "${prefix}_c_pending_choice.png")
        v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't", picked = true))
        snap(v, "${prefix}_c_pending_choice_kept.png")
        v.setPendingChoice(null)
        v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        snap(v, "${prefix}_d_glide_alternatives.png")
        v.setGlideAlternatives(null)
        v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        snap(v, "${prefix}_e_smart_chip_phone.png")
        v.setSmartChip(SmartActionDetector.Match("email", "Email", "jane.doe@example.com"))
        snap(v, "${prefix}_e_smart_chip_email.png")
        v.setSmartChip(null)
        v.setPrimaryChip("Complete")
        snap(v, "${prefix}_f_complete_chip.png")
        v.setPrimaryChip(null)
        v.flash("Typed word kept")
        snap(v, "${prefix}_g_flash_line.png")
    }

    /** The same states at the biggest Suggestion size, where the chips are widest and the strip shortest. */
    private fun renderBig(prefix: String) {
        val v = build { it.putFloat("sugg_size", 1.7f) }
        v.setSuggestions(listOf("the", "that", "this", "there", "then", "these"))
        v.setProofreadAvailable(true)
        snap(v, "${prefix}_h_big_fix_typos_chip.png")
        v.setProofreadAvailable(false)
        v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        snap(v, "${prefix}_h_big_pending_choice.png")
        v.setPendingChoice(null)
        v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        snap(v, "${prefix}_h_big_glide_alternatives.png")
        v.setGlideAlternatives(null)
        v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        snap(v, "${prefix}_h_big_smart_chip_phone.png")
    }

    @Test
    fun `render the landscape strip states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("landscape_xxhdpi")
        renderBig("landscape_xxhdpi")
    }

    /** 2688 px wide at 288 dpi: a different design-units-per-dp, so a different dp floor on the padding. */
    @Test
    @Config(qualifiers = "w1493dp-h675dp-land-288dpi")
    fun `render the landscape strip states at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("landscape_288dpi")
        renderBig("landscape_288dpi")
    }
}
