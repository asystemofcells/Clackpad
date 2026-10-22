package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / D (5) — the suggestion strip's accent-filled (primary) chip under every accent preset, on a dark and on a
 * light board, at phone density: the as-typed / fixed pair, the Complete chip, the glide alternatives and the phone
 * smart chip, plus an ordinary strip with a typed word (whose slot carries the accent as text). One contact sheet per
 * board (a row per preset, a column per state) so the ink can be judged against the fill by eye, and the full-board
 * frames behind it. The numbers behind the pictures are in [StripChipContrastTest]. Output: `app/build/device-parity/`
 * (`r22d_strip_accent_<TAG>_...png`; [TAG] is bumped to keep a "before" and an "after" set side by side).
 * Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripAccentRenderTest {

    private val presets = listOf(
        "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
    )
    private val boards = listOf("dark" to "", "light" to "chalk")
    private val tag: String get() = TAG

    private fun frame(accentHex: String, keyStyle: String, state: String): Bitmap {
        val f = DeviceParityHarness.build {
            it.putString("glow_color", accentHex)
            if (keyStyle.isNotEmpty()) it.putString("key_style", keyStyle)
        }
        val v = f.view
        when (state) {
            "pending" -> v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
            "complete" -> v.setPrimaryChip("Complete")
            "glide" -> v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
            "phone" -> v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
            "typed" -> { v.setWordForTest("the", ""); v.setSuggestions(listOf("the", "then", "they", "them", "that", "this")) }
        }
        DeviceParityHarness.settle(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        // a dark app behind a dark board, a light one behind a light board: the strip's translucent fills read as they do on a phone
        bmp.eraseColor(if (keyStyle.isEmpty()) Color.rgb(24, 24, 28) else Color.rgb(236, 236, 240))
        f.container.draw(Canvas(bmp))
        val strip = v.ribbonHeightPx()
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, strip.coerceAtMost(bmp.height))
    }

    private fun sheet(density: String) {
        val states = listOf("pending", "complete", "glide", "phone", "typed")
        for ((boardName, keyStyle) in boards) {
            val crops = presets.map { (_, hex) -> states.map { frame(hex, keyStyle, it) } }
            val cw = crops[0][0].width
            val ch = crops[0][0].height
            val labelW = 150
            val gap = 8
            val sheet = Bitmap.createBitmap(labelW + states.size * (cw + gap), presets.size * (ch + gap), Bitmap.Config.ARGB_8888)
            sheet.eraseColor(if (keyStyle.isEmpty()) Color.rgb(24, 24, 28) else Color.rgb(236, 236, 240))
            val c = Canvas(sheet)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 36f; typeface = Typeface.DEFAULT_BOLD
                color = if (keyStyle.isEmpty()) Color.WHITE else Color.BLACK
            }
            presets.forEachIndexed { r, (name, hex) ->
                c.drawText(name, 8f, r * (ch + gap) + ch / 2f - 6f, p)
                p.textSize = 26f; c.drawText(hex, 8f, r * (ch + gap) + ch / 2f + 28f, p); p.textSize = 36f
                states.indices.forEach { s -> c.drawBitmap(crops[r][s], (labelW + s * (cw + gap)).toFloat(), (r * (ch + gap)).toFloat(), null) }
            }
            File(DeviceParityHarness.outDir, "r22d_strip_accent_${tag}_${density}_$boardName.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
            // one full-size strip per preset and state is the sheet itself: no separate files, so the folder stays small
        }
    }

    @Test
    fun `render the accent chips under every preset`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        sheet("xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the accent chips under every preset at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        sheet("288dpi")
    }

    companion object {
        /** Bump to keep a "before" and an "after" set side by side. */
        const val TAG = "after"
    }
}
