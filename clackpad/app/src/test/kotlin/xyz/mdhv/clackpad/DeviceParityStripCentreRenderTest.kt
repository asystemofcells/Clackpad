package xyz.mdhv.clackpad

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 21 / A — the suggestion strip's typed-word / suggestion divider, rendered at real phone density next to the
 * owner's screenshot (the divider at 61% of the board, the orb at 50%), and the two swapped pinned icons.
 *
 * For every frame this test MEASURES, on the rendered pixels, where the divider is (the one column band, about 90% of
 * the band's height, brighter than both neighbours) and where the laid-out trackpad orb is (the real child view's
 * bounds), writes both into `<prefix>_centre_report.txt`, and saves a COPY of the frame with a magenta guide line drawn
 * at the orb's centre so the alignment can be looked at as well as read.
 *
 * Output: `app/build/device-parity/`. Skipped unless `-Dskinparity` is set. Robolectric draws with a software canvas:
 * this shows geometry and drawing, not GPU compositing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripCentreRenderTest {

    private val backdrop = Color.rgb(24, 24, 28)
    private val report = StringBuilder()

    private fun snap(f: DeviceParityHarness.Fixture, name: String, bg: Int = backdrop): Bitmap {
        DeviceParityHarness.settle(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(bg)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    private fun lum(c: Int) = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    /** The divider's x in pixels, measured from the bitmap: columns where >=90% of the band's inner rows are brighter
     *  than the pixels 4 px to either side, grouped into runs; the run with the strongest contrast wins. Null when no
     *  such column exists (no divider drawn). Returns the contrast-weighted centre of that run plus the run count. */
    private fun dividerPx(bmp: Bitmap, view: NativeKeyboardView): Pair<Float, Int>? {
        val scale = view.scaleForTest()
        val y0 = (14f * scale).toInt()
        val y1 = ((view.stripBandHForTest() - 14f) * scale).toInt()
        val n = (y1 - y0).coerceAtLeast(1)
        class Col(val x: Int, val frac: Float, val contrast: Float)
        val cols = ArrayList<Col>()
        for (x in 4 until bmp.width - 4) {
            var hit = 0
            var sum = 0f
            for (y in y0 until y1) {
                val d = lum(bmp.getPixel(x, y)) - (lum(bmp.getPixel(x - 4, y)) + lum(bmp.getPixel(x + 4, y))) / 2f
                // the divider is white at alpha 64 (a contrast of ~55 over this backdrop); the hairlines between candidates
                // are alpha 18 (~16), which must not be mistaken for it
                if (d > 30f) { hit++; sum += d }
            }
            if (hit.toFloat() / n >= 0.9f) cols.add(Col(x, hit.toFloat() / n, sum / hit))
        }
        if (cols.isEmpty()) return null
        val runs = ArrayList<MutableList<Col>>()
        for (c in cols) { if (runs.isEmpty() || c.x != runs.last().last().x + 1) runs.add(mutableListOf(c)) else runs.last().add(c) }
        val best = runs.maxByOrNull { r -> r.sumOf { it.contrast.toDouble() } }!!
        val w = best.sumOf { it.contrast.toDouble() }
        val cx = (best.sumOf { (it.x + 0.5) * it.contrast } / w).toFloat()
        return cx to runs.size
    }

    private fun guideCopy(bmp: Bitmap, orbPx: Float, dividerPx: Float?, name: String) {
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(copy)
        val p = Paint().apply { color = Color.argb(230, 255, 0, 255); strokeWidth = 1f }
        c.drawLine(orbPx, 0f, orbPx, copy.height.toFloat(), p)
        if (dividerPx != null) {
            val q = Paint().apply { color = Color.argb(230, 0, 255, 255); strokeWidth = 1f }
            c.drawLine(dividerPx, 0f, dividerPx, 10f, q)
        }
        File(DeviceParityHarness.outDir, name).outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
        copy.recycle()
    }

    /** Snap [f], measure divider and orb, write the guide copy and one report line. */
    private fun shot(prefix: String, tag: String, f: DeviceParityHarness.Fixture, note: String = "") {
        val bmp = snap(f, "${prefix}_$tag.png")
        val v = f.view
        val orbDesign = v.trackpadOrbCenterXForTest()
        val orbPx = orbDesign?.let { v.designToViewXForTest(it) }
        val div = dividerPx(bmp, v)
        val expectedDividerDesign = v.stripDividerXForTest
        guideCopy(bmp, orbPx ?: -10f, div?.first, "${prefix}_${tag}_guide.png")
        val width = bmp.width
        val diff = if (div != null && orbPx != null) div.first - orbPx else null
        report.append(
            "%-34s width=%d  orb=%s px (%s)  divider(measured)=%s px  diff=%s px  divider(layout)=%s du  runs=%s %s\n".format(
                tag, width,
                orbPx?.let { "%.2f".format(it) } ?: "-", orbPx?.let { "%.1f%% of width".format(100f * it / width) } ?: "-",
                div?.first?.let { "%.2f".format(it) } ?: "none",
                diff?.let { "%+.2f".format(it) } ?: "-",
                expectedDividerDesign?.let { "%.1f".format(it) } ?: "-",
                div?.second ?: 0, note,
            )
        )
        bmp.recycle()
    }

    private fun fixture(seed: (SharedPreferences.Editor) -> Unit = {}) = DeviceParityHarness.build(seed)

    private fun typed(f: DeviceParityHarness.Fixture, word: String, cands: List<String>) {
        f.view.setWordForTest(word, "")
        f.view.setSuggestions(cands)
    }

    private fun render(prefix: String) {
        // The owner's own case, and the states the brief lists.
        run {
            val f = fixture()
            typed(f, "Dg", emptyList());                                        shot(prefix, "a_dg_typed_alone", f, "(the owner's screenshot: 'Dg', nothing to suggest)")
            typed(f, "the", listOf("there", "then", "these"));                  shot(prefix, "b_typed_plus_3", f)
            typed(f, "xyzzy", emptyList());                                     shot(prefix, "c_typed_word_only", f)
            f.view.setWordForTest("", "okay")
            f.view.setSuggestions(listOf("I", "the", "and", "you", "that", "have", "for"));  shot(prefix, "d_next_word_no_typed", f, "(no typed word: no divider; first suggestion centred on the orb)")
            f.view.setSuggestions(listOf("I"));                                 shot(prefix, "d_next_word_single", f)
            typed(f, "internationalization", listOf("internationalization's", "international")); shot(prefix, "e_long_typed_word", f)
            typed(f, "th", listOf("the", "there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though"))
            shot(prefix, "e2_many_suggestions", f)
            // 'Fix typos' chip up
            typed(f, "teh", listOf("the", "tech", "ten", "tea"))
            f.view.setProofreadAvailable(true);                                 shot(prefix, "h_fix_typos_chip", f)
            f.view.setProofreadAvailable(false)
            // whole-band modes: no divider by design, shown so they can be compared with the owner's frames
            f.view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"));        shot(prefix, "i_pending_choice", f, "(whole-band mode: no divider)")
            f.view.setPendingChoice(null)
            f.view.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false)); shot(prefix, "j_glide_alternatives", f, "(whole-band mode: no divider)")
            f.view.setGlideAlternatives(null)
        }
        // sugg_size: the product clamps the pref to [1.0, 1.7] (NativeKeyboardView.applyPrefs / PortraitLayout), so 0.8 renders as 1.0
        for ((tag, size) in listOf("f_sugg_0p8" to 0.8f, "f_sugg_1p0" to 1.0f, "f_sugg_1p4" to 1.4f, "f_sugg_1p7" to 1.7f)) {
            val f = fixture { it.putFloat("sugg_size", size) }
            typed(f, "the", listOf("there", "then", "these"));                  shot(prefix, tag, f, "(pref sugg_size=$size)")
            typed(f, "Dg", emptyList());                                        shot(prefix, "${tag}_dg", f, "(pref sugg_size=$size)")
            typed(f, "internationalization", listOf("internationalization's")); shot(prefix, "${tag}_long", f, "(pref sugg_size=$size)")
            typed(f, "the", listOf("there", "then", "these"))
            f.view.setProofreadAvailable(true);                                 shot(prefix, "${tag}_chip", f, "(pref sugg_size=$size, Fix typos up)")
        }
        // one-hand modes: the orb moves with the key area, so the divider must too
        for ((tag, mult, side) in listOf(Triple("k_onehand_right2", 2, "right"), Triple("l_onehand_left2", 2, "left"), Triple("m_onehand_right3", 3, "right"))) {
            val f = fixture { it.putInt("one_hand_mult", mult); it.putString("one_hand_side", side) }
            typed(f, "the", listOf("there", "then", "these"));                  shot(prefix, tag, f, "(one-hand $side x$mult)")
            typed(f, "Dg", emptyList());                                        shot(prefix, "${tag}_dg", f, "(one-hand $side x$mult)")
            f.view.setProofreadAvailable(true)
            typed(f, "the", listOf("there", "then", "these"));                  shot(prefix, "${tag}_chip", f, "(one-hand $side x$mult, Fix typos up)")
        }
        File(DeviceParityHarness.outDir, "${prefix}_centre_report.txt").writeText(report.toString())
    }

    /** Pixel bounding box of the near-white ink inside the box (px), as "left,top,right,bottom WxH". */
    private fun inkBox(bmp: Bitmap, left: Int, top: Int, right: Int, bottom: Int): String {
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var b = -1
        for (y in top until bottom.coerceAtMost(bmp.height)) for (x in left until right.coerceAtMost(bmp.width)) {
            if (lum(bmp.getPixel(x, y)) > 128) { l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x); b = maxOf(b, y) }
        }
        return if (r < 0) "none" else "$l,$t,${r + 1},${b + 1} ${r + 1 - l}x${b + 1 - t}"
    }

    private fun renderIcons(prefix: String) {
        val f = fixture()
        val v = f.view
        typed(f, "happy", listOf("happier", "happiness"))
        snap(f, "${prefix}_n_icons_rest.png")
        // the same on black, to measure the ink
        val black = snap(f, "${prefix}_n_icons_on_black.png", bg = Color.BLACK)
        val scale = v.scaleForTest()
        val sb = StringBuilder()
        v.stripActionsForTest().forEachIndexed { i, (name, box) ->
            val l = (box.left * scale).toInt(); val r = (box.right * scale).toInt(); val b = (box.bottom * scale).toInt()
            val ink = inkBox(black, l, 0, r, b)
            sb.append("icon $i ($name): hit box %d,0,%d,%d (centre %.1f px)  ink=%s\n".format(l, r, b, box.centerX() * scale, ink))
        }
        File(DeviceParityHarness.outDir, "${prefix}_n_icon_ink_boxes.txt").writeText(sb.toString())
        // pressed (dimmed) — a CANCEL afterwards so nothing opens the Define sheet
        for (i in 0..1) {
            val box = v.stripActionsForTest()[i].second
            val x = v.designToViewXForTest(box.centerX()); val y = v.designToViewYForTest(box.centerY())
            v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_DOWN, x, y, 0))
            snap(f, "${prefix}_o_icon${i}_pressed.png")
            v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_100L, MotionEvent.ACTION_CANCEL, x, y, 0))
        }
        // sugg_size 1.7 icons
        val big = fixture { it.putFloat("sugg_size", 1.7f) }
        typed(big, "happy", listOf("happier", "happiness"))
        snap(big, "${prefix}_p_icons_sugg1p7.png")
    }

    @Test
    fun `render the strip divider and the swapped icons the way a phone shows them`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("centre_xxhdpi")
        renderIcons("centre_xxhdpi")
    }

    /** Same 1215 px width at a lower density: sizes are design units plus a dp floor on chip padding. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the strip divider and the swapped icons at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("centre_288dpi")
        renderIcons("centre_288dpi")
    }
}
