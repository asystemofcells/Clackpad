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
 * Round 22 / D fix-up — the PRESSED state of the suggestion strip's chips, which nobody had rendered. A contact sheet per
 * board tone (a row per accent preset, a column per state): the pending pair with each chip under a finger, the "noted"
 * chip (the as-typed word the user kept) at rest and under a finger, the Complete chip pressed, and the glide pick pressed.
 * The noted chip's press cannot be a stronger tint (its label would stop reading), so it is an outline
 * ([StripChipMath.pressRing]); the others darken. Each cell is the middle of the strip, where the chips are.
 *
 * The press is set the way a finger sets it (the board's own `pressed*` fields, which `onStripDown` writes), then the real
 * `draw` runs. Output: `app/build/device-parity/r22d_strip_pressed_<density>_<dark|light>.png`. Skipped unless
 * `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripPressedRenderTest {

    private val presets = listOf(
        "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
    )
    private val boards = listOf("dark" to "", "light" to "chalk")

    /** The states of the sheet, in column order. */
    private val states = listOf("fix pressed", "as typed pressed", "noted", "noted pressed", "Complete pressed", "glide pick pressed")

    private fun setField(target: Any, name: String, value: Any) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        if (value is Int) f.setInt(target, value) else f.setBoolean(target, value as Boolean)
    }

    private fun frame(accentHex: String, keyStyle: String, state: String): Bitmap {
        val f = DeviceParityHarness.build {
            it.putString("glow_color", accentHex)
            if (keyStyle.isNotEmpty()) it.putString("key_style", keyStyle)
        }
        val v = f.view
        when (state) {
            "fix pressed" -> { v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't")); setField(v, "pressedPendingChoice", 1) }
            "as typed pressed" -> { v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't")); setField(v, "pressedPendingChoice", 0) }
            "noted" -> v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't", picked = true))
            "noted pressed" -> { v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't", picked = true)); setField(v, "pressedPendingChoice", 0) }
            "Complete pressed" -> { v.setPrimaryChip("Complete"); setField(v, "pressedPrimaryChip", true) }
            "glide pick pressed" -> { v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false)); setField(v, "pressedGlideAlt", 1) }
        }
        DeviceParityHarness.settle(f)
        // settle() idles the looper, which can end a touch-less press: set it again for the draw
        when (state) {
            "fix pressed" -> setField(v, "pressedPendingChoice", 1)
            "as typed pressed", "noted pressed" -> setField(v, "pressedPendingChoice", 0)
            "Complete pressed" -> setField(v, "pressedPrimaryChip", true)
            "glide pick pressed" -> setField(v, "pressedGlideAlt", 1)
        }
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(if (keyStyle.isEmpty()) Color.rgb(24, 24, 28) else Color.rgb(236, 236, 240))
        f.container.draw(Canvas(bmp))
        val strip = v.ribbonHeightPx().coerceAtMost(bmp.height)
        // the middle of the strip: where the pair, the Complete chip and the glide row sit
        val w = (bmp.width * 0.62f).toInt()
        val x = (bmp.width - w) / 2
        return Bitmap.createBitmap(bmp, x, 0, w, strip)
    }

    private fun sheet(density: String) {
        for ((boardName, keyStyle) in boards) {
            val dark = keyStyle.isEmpty()
            val crops = presets.map { (_, hex) -> states.map { frame(hex, keyStyle, it) } }
            val cw = crops[0][0].width
            val ch = crops[0][0].height
            val labelW = 150
            val headH = 44
            val gap = 8
            val out = Bitmap.createBitmap(labelW + states.size * (cw + gap), headH + presets.size * (ch + gap), Bitmap.Config.ARGB_8888)
            out.eraseColor(if (dark) Color.rgb(24, 24, 28) else Color.rgb(236, 236, 240))
            val c = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 36f; typeface = Typeface.DEFAULT_BOLD
                color = if (dark) Color.WHITE else Color.BLACK
            }
            states.forEachIndexed { s, name -> c.drawText(name, labelW + s * (cw + gap) + 8f, 34f, p) }
            presets.forEachIndexed { r, (name, hex) ->
                val top = headH + r * (ch + gap)
                c.drawText(name, 8f, top + ch / 2f - 6f, p)
                p.textSize = 26f; c.drawText(hex, 8f, top + ch / 2f + 28f, p); p.textSize = 36f
                states.indices.forEach { s -> c.drawBitmap(crops[r][s], (labelW + s * (cw + gap)).toFloat(), top.toFloat(), null) }
            }
            File(DeviceParityHarness.outDir, "r22d_strip_pressed_${density}_$boardName.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun `render the pressed chips under every preset`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        sheet("xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the pressed chips under every preset at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        sheet("288dpi")
    }
}
