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
 * Round 22 / D (5), landscape: the console strip's accent-filled chips (as typed / fixed pair, Complete chip, glide
 * alternatives, phone chip) under every accent preset, as one contact sheet of 2x strip crops (a row per preset, a
 * column per state). The landscape console is dark whatever the key style, so there is one board. Output:
 * `app/build/device-parity/r22d_strip_accent_<tag>_landscape.png`. Skipped unless `-Dskinparity` is set. Landscape
 * qualifiers must be ordered `w896dp-h405dp-land-xxhdpi`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripAccentLandscapeRenderTest {

    private val presets = listOf(
        "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
    )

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
            "pending" -> v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
            "complete" -> v.setPrimaryChip("Complete")
            "glide" -> v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
            "phone" -> v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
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
    fun `render the landscape accent chips under every preset`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val states = listOf("pending", "complete", "glide", "phone")
        val crops = presets.map { (_, hex) -> states.map { frame(hex, it) } }
        val cw = crops[0][0].width; val ch = crops[0][0].height
        val labelW = 150; val gap = 8
        val sheet = Bitmap.createBitmap(labelW + states.size * (cw + gap), presets.size * (ch + gap), Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.rgb(24, 24, 28))
        val c = Canvas(sheet)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }
        presets.forEachIndexed { r, (name, hex) ->
            c.drawText(name, 8f, r * (ch + gap) + ch / 2f - 6f, p)
            p.textSize = 26f; c.drawText(hex, 8f, r * (ch + gap) + ch / 2f + 28f, p); p.textSize = 36f
            states.indices.forEach { s -> c.drawBitmap(crops[r][s], (labelW + s * (cw + gap)).toFloat(), (r * (ch + gap)).toFloat(), null) }
        }
        File(DeviceParityHarness.outDir, "r22d_strip_accent_${DeviceParityStripAccentRenderTest.TAG}_landscape.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
