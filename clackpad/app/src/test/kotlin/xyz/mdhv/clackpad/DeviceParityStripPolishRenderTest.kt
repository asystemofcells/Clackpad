package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.token

/**
 * Round 20 / A — the suggestion strip at real phone density, every state the polish touched: the dictionary and
 * thesaurus icons (measured, not just looked at), the autocorrect pending choice, the glide alternatives, the
 * smart-chip rows, the Complete chip, a flash line, the "Fix typos" chip and Trackpad-Row mode with suggestions
 * pending. See [DeviceParityHarness]. Output: `app/build/device-parity/`. Skipped unless `-Dskinparity` is set.
 *
 * Every frame is drawn over a dark app-like backdrop (the harness's own snap leaves the canvas transparent, which
 * the PNG encoder shows as white and makes the strip's translucent chips unreadable) so a render can be put next
 * to the owner's screenshots, which are all taken over a dark app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripPolishRenderTest {

    private val backdrop = Color.rgb(24, 24, 28)

    private fun snap(f: DeviceParityHarness.Fixture, name: String, bg: Int = backdrop): Bitmap {
        DeviceParityHarness.settle(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(bg)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    /** Pixel bounding box of the near-white ink inside [r] (px), as "left,top,right,bottom w x h". */
    private fun inkBox(bmp: Bitmap, left: Int, top: Int, right: Int, bottom: Int): String {
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var b = -1
        for (y in top until bottom.coerceAtMost(bmp.height)) for (x in left until right.coerceAtMost(bmp.width)) {
            val c = bmp.getPixel(x, y)
            val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            if (luma > 128) { l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x); b = maxOf(b, y) }
        }
        return if (r < 0) "none" else "$l,$t,${r + 1},${b + 1} ${r + 1 - l}x${b + 1 - t}"
    }

    private fun render(prefix: String) {
        val f = DeviceParityHarness.build()
        val v = f.view

        // 1. Ordinary strip with the pinned dictionary / thesaurus icons — measured on black so the
        //    near-white book ink is the only thing above the threshold.
        v.setWordForTest("", "okay")
        v.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        snap(f, "${prefix}_a_ordinary_icons.png")
        v.setSuggestions(emptyList())
        val black = snap(f, "${prefix}_a_icons_on_black.png", bg = Color.BLACK)
        val actions = v.stripActionsForTest()
        val scale = v.scaleForTest()
        val report = StringBuilder()
        actions.forEachIndexed { i, (name, box) ->
            val l = (box.left * scale).toInt(); val rgt = (box.right * scale).toInt()
            report.append("$name box=${l},0,${rgt},${(box.bottom * scale).toInt()}  ink=${inkBox(black, l, 0, rgt, (box.bottom * scale).toInt())}\n")
        }
        File(DeviceParityHarness.outDir, "${prefix}_icon_ink_boxes.txt").writeText(report.toString())
        v.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))

        // 2. The "Fix typos" chip beside the suggestions.
        v.setProofreadAvailable(true)
        snap(f, "${prefix}_b_fix_typos_chip.png")
        v.setProofreadAvailable(false)

        // 3. The autocorrect pending choice: "doesnt" as typed, "doesn't" the fix.
        v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        snap(f, "${prefix}_c_pending_choice.png")
        v.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't", picked = true))
        snap(f, "${prefix}_c_pending_choice_kept.png")
        v.setPendingChoice(null)

        // 4. Glide alternatives.
        v.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        snap(f, "${prefix}_d_glide_alternatives.png")
        v.setGlideAlternatives(null)

        // 5. Smart chips.
        v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        snap(f, "${prefix}_e_smart_chip_phone.png")
        v.setSmartChip(SmartActionDetector.Match("email", "Email", "jane.doe@example.com"))
        snap(f, "${prefix}_e_smart_chip_email.png")
        v.setSmartChip(null)

        // 6. The Complete chip and a flash line.
        v.setPrimaryChip("Complete")
        snap(f, "${prefix}_f_complete_chip.png")
        v.setPrimaryChip(null)
        v.flash("Typed word kept")
        snap(f, "${prefix}_g_flash_line.png")
    }

    private fun renderRowMode(prefix: String) {
        val f = DeviceParityHarness.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }
        val v = f.view
        v.setWordForTest("plac", "")
        v.setSuggestions(listOf("laces", "placed", "placement", "places"))
        v.setProofreadAvailable(true)
        snap(f, "${prefix}_h_before_row_mode.png")
        token(f, "clip")
        snap(f, "${prefix}_h_row_mode_suggestions_pending.png")
    }

    /** The review's re-anchoring cases: the chip off and on must leave every candidate and the divider where they
     *  were (default board at rest, with a typed word, one-hand right, and the biggest suggestion size where the
     *  chip's room used to cut a word in half). Each pair is two frames to lay side by side. */
    private fun renderChipStability(prefix: String) {
        val eight = listOf("the", "and", "you", "that", "have", "for", "with", "this")
        fun pair(tag: String, seed: (android.content.SharedPreferences.Editor) -> Unit, word: Pair<String, String>) {
            val f = DeviceParityHarness.build(seed)
            f.view.setWordForTest(word.first, word.second)
            f.view.setSuggestions(eight)
            snap(f, "${prefix}_i_${tag}_chip_off.png")
            f.view.setProofreadAvailable(true)
            snap(f, "${prefix}_i_${tag}_chip_on.png")
        }
        pair("rest", {}, "" to "okay")
        pair("typed", {}, "the" to "")
        pair("onehand_right", { it.putInt("one_hand_mult", 2); it.putString("one_hand_side", "right") }, "" to "okay")
        pair("big_sugg", { it.putFloat("sugg_size", 1.7f) }, "the" to "")
    }

    @Test
    fun `render the strip states the way a phone shows them`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("polish_xxhdpi")
        renderRowMode("polish_xxhdpi")
        renderChipStability("polish_xxhdpi")
    }

    /** Same 1215px width at a lower density: sizes are design units plus a dp floor on the chip padding, so
     *  this must look the same as the xxhdpi frames, never cramped. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the strip states at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("polish_288dpi")
        renderRowMode("polish_288dpi")
        renderChipStability("polish_288dpi")
    }
}
