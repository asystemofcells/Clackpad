package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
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
 * Round 22 / D fix-up, landscape: the console strip's chips under a finger (see [DeviceParityStripPressedRenderTest]), as one
 * contact sheet of 2x strip crops (a row per accent preset, a column per state). The console is dark whatever the key style.
 * Output: `app/build/device-parity/r22d_strip_pressed_landscape.png`. Skipped unless `-Dskinparity` is set. Landscape
 * qualifiers must be ordered `w896dp-h405dp-land-xxhdpi`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripPressedLandscapeRenderTest {

    private val presets = listOf(
        "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
    )
    private val states = listOf("fix pressed", "as typed pressed", "noted", "noted pressed", "Complete pressed", "glide pick pressed")

    private fun setField(target: Any, name: String, value: Any) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        if (value is Int) f.setInt(target, value) else f.setBoolean(target, value as Boolean)
    }

    private fun frame(accentHex: String, state: String): Bitmap {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("glow_color", accentHex).commit()
        val v = NativeLandscapeKeyboardView(app)
        v.applyPrefs(prefs)
        val w = app.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        when (state) {
            "fix pressed" -> { v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't")); setField(v, "pressedPendingChoice", 1) }
            "as typed pressed" -> { v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't")); setField(v, "pressedPendingChoice", 0) }
            "noted" -> v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't", picked = true))
            "noted pressed" -> { v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't", picked = true)); setField(v, "pressedPendingChoice", 0) }
            "Complete pressed" -> { v.setPrimaryChip("Complete"); setField(v, "pressedPrimaryChip", true) }
            "glide pick pressed" -> { v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false)); setField(v, "pressedGlideAlt", 1) }
        }
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(24, 24, 28))
        v.draw(Canvas(bmp))
        val r = v.stripRectPxForTest()
        val m = 16
        val l = (r.left.toInt() - m).coerceAtLeast(0); val t = (r.top.toInt() - m).coerceAtLeast(0)
        val rt = (r.right.toInt() + m).coerceAtMost(bmp.width); val b = (r.bottom.toInt() + m).coerceAtMost(bmp.height)
        val crop = Bitmap.createBitmap(bmp, l, t, rt - l, b - t)
        return Bitmap.createScaledBitmap(crop, crop.width * 2, crop.height * 2, true)
    }

    @Test
    fun `render the landscape pressed chips under every preset`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val crops = presets.map { (_, hex) -> states.map { frame(hex, it) } }
        val cw = crops[0][0].width; val ch = crops[0][0].height
        val labelW = 150; val headH = 44; val gap = 8
        val sheet = Bitmap.createBitmap(labelW + states.size * (cw + gap), headH + presets.size * (ch + gap), Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.rgb(24, 24, 28))
        val c = Canvas(sheet)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }
        states.forEachIndexed { s, name -> c.drawText(name, labelW + s * (cw + gap) + 8f, 34f, p) }
        presets.forEachIndexed { r, (name, hex) ->
            val top = headH + r * (ch + gap)
            c.drawText(name, 8f, top + ch / 2f - 6f, p)
            p.textSize = 26f; c.drawText(hex, 8f, top + ch / 2f + 28f, p); p.textSize = 36f
            states.indices.forEach { s -> c.drawBitmap(crops[r][s], (labelW + s * (cw + gap)).toFloat(), top.toFloat(), null) }
        }
        File(DeviceParityHarness.outDir, "r22d_strip_pressed_landscape.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
