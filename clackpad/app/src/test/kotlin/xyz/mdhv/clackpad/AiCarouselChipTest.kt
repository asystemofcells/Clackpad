package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The no-model state's model chips, as PIXELS (round 22 fix-up). The compact Translate chip of this
 * round gave the carousel enough height to reach [ToolsTabAi]'s size-adaptive chip branch, where the
 * name used to be drawn with its CENTRE on the tile's bottom edge: half of every name ("Gemini Nano",
 * "Qwen", "Mistral") hung out under its tile and was clipped by the carousel. These tests draw the
 * state at the real phone geometries (1215 px xxhdpi bottom nav, vertical nav rail, Compact keys, and
 * 288 dpi) and check, for every chip tile that is fully visible:
 *  - nothing is drawn between the tile's bottom and the carousel's clip (where the overhang used to be),
 *  - the ink below the badge (name, and tag when it fits) is inside the tile with a margin,
 *  - and it sits where [AiCardMath.chipLayout] says (the name's ink rows within its slot).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiCarouselChipTest {

    private fun lum(c: Int): Int = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3

    /** Draws the Pro-without-a-model AI tab alone, on black, and checks every whole chip tile. */
    private fun check(label: String, seed: (android.content.SharedPreferences.Editor) -> Unit = {}) {
        val f = DeviceParityHarness.build { it.putBoolean("pro_unlocked", true); seed(it) }
        DeviceParityHarness.openTab(f, "ai")
        DeviceParityHarness.settle(f)
        val tab = f.panel.getChildAt(0) as AiTabView
        val bmp = Bitmap.createBitmap(tab.width, tab.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        tab.draw(c)
        val probe = tab.carouselProbeForTest()
        val s = probe.scale
        val whole = probe.tiles.filter { it.left >= probe.clip.left && it.right <= probe.clip.right }
        assertTrue("$label: no whole chip tile was drawn (tiles=${probe.tiles.size})", whole.size >= 3)

        val ink = 30 // lum of "something drawn" on the black tab (tile fill, border and badge are all darker)
        for ((i, t) in whole.withIndex()) {
            val lay = AiCardMath.chipLayout(t.width(), t.height())
            val x0 = Math.ceil(((t.left + t.width() * 0.08f) * s).toDouble()).toInt()
            val x1 = Math.floor(((t.right - t.width() * 0.08f) * s).toDouble()).toInt()
            val bottom = Math.floor((t.bottom * s).toDouble()).toInt()
            val clipBottom = Math.floor((probe.clip.bottom * s).toDouble()).toInt().coerceAtMost(bmp.height)

            // (1) the band between the tile and the carousel's clip is empty (a 2-px strip under the tile
            //     is left out: the tile's own 1-px border and its antialiasing live there)
            var stray = 0
            for (y in bottom + 2 until clipBottom) for (x in x0..x1) if (lum(bmp.getPixel(x, y)) > ink) stray++
            assertTrue("$label: chip $i has $stray inked pixels between its tile (bottom $bottom) and the clip ($clipBottom)", stray == 0)

            // (2) the ink under the badge: where it is, and that it is inside the tile
            val from = Math.ceil(((t.top + lay.badge.bottom) * s).toDouble()).toInt() + 1
            var minY = Int.MAX_VALUE; var maxY = -1; var count = 0
            for (y in from..bottom) for (x in x0..x1) if (lum(bmp.getPixel(x, y)) > ink) { count++; if (y < minY) minY = y; if (y > maxY) maxY = y }
            assertTrue("$label: chip $i has no name ink under its badge", count >= 40)
            assertTrue("$label: chip $i's ink ends at $maxY, the tile at $bottom - it must end inside with a margin", maxY <= bottom - 3)

            // (3) and it is where the layout puts it: the name's rows inside the name slot (the tag's, if there is one)
            val topAllowed = (t.top + lay.nameInkTop) * s - 2f
            val lastInk = lay.tagInkBottom ?: lay.nameInkBottom
            val bottomAllowed = (t.top + lastInk) * s + 2f
            assertTrue("$label: chip $i's ink starts at $minY above its name slot ($topAllowed)", minY >= topAllowed)
            assertTrue("$label: chip $i's ink ends at $maxY below its last line ($bottomAllowed)", maxY <= bottomAllowed)
            // the name is centred on its slot's middle: its ink starts above that middle line (a name hung below it would not)
            assertTrue("$label: chip $i's ink starts at $minY, below its name slot's centre ${(t.top + lay.nameCy) * s}", minY <= (t.top + lay.nameCy) * s)
        }
    }

    @Test
    fun `phone, bottom nav - the model names sit inside their tiles`() = check("phone")

    @Test
    fun `phone, vertical nav rail - the model names sit inside their tiles`() = check("vscroll") { it.putString("nav_bar_layout", "vscroll") }

    @Test
    fun `phone, Compact keys - the model names sit inside their tiles`() = check("compact") { it.putFloat("key_h", 0.9f) }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `288 dpi - the model names sit inside their tiles`() = check("288dpi")
}
