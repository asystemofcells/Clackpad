package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 26 — "the trackpad is too rounded": the pad in the function row (portrait) and the console
 * (landscape) is a near-square slab, so its corner radius is at most 12% of its short side for every
 * skin. The tests MEASURE the radius off the real laid-out [NativeTrackpad] child's own pixels (the
 * first painted pixel on the 45-degree diagonal from the pad's corner, which for an arc of radius r
 * sits at r(1 - 1/sqrt2) from each edge), at the phone density the user sees. With
 * `-Dskinparity=1` they also write the whole-board renders to `build/device-parity/`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityTrackpadCornerRenderTest {

    private val skins = listOf("", "stone", "candy", "jelly", "chalk", "slate", "holo")

    private fun pads(v: View): List<NativeTrackpad> =
        if (v is NativeTrackpad) listOf(v)
        else if (v is ViewGroup) (0 until v.childCount).flatMap { pads(v.getChildAt(it)) } else emptyList()

    private fun prefs(seed: (SharedPreferences.Editor) -> Unit): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().also(seed).commit()
        return p
    }

    /** Builds the board for [skin] and returns its container and the real pad child. */
    private fun board(landscape: Boolean, skin: String, radiusPct: Int = -1): Pair<FrameLayout, NativeTrackpad> {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val p = prefs {
            it.putString("port_cursor", "pad")
            if (skin.isNotEmpty()) it.putString("key_style", skin)
            if (landscape) it.putString("land_layout", "console")
            if (radiusPct >= 0) it.putInt("pad_corner_radius", radiusPct)
        }
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view: View = if (landscape) NativeLandscapeKeyboardView(service).also { it.applyPrefs(p) }
        else NativeKeyboardView(service).also { it.applyPrefs(p) }
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(view.measuredHeight, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, w, view.measuredHeight)
        return container to pads(view).first()
    }

    /** Corner radius, px, measured off [pad]'s own drawn pixels (outer edge of the ring, so the
     *  ring's half-width [halfStroke] is taken back off). */
    private fun measuredRadius(pad: NativeTrackpad, halfStroke: Float): Float {
        val bmp = Bitmap.createBitmap(pad.width, pad.height, Bitmap.Config.ARGB_8888)
        pad.draw(Canvas(bmp))
        val rect = pad.padRectForTest
        var d = -1
        for (i in 0 until minOf(pad.width, pad.height)) if ((bmp.getPixel(i, i) ushr 24) > 8) { d = i; break }
        check(d >= 0) { "no painted pixel on the diagonal" }
        // outer arc: centre (left+r, top+r), radius r+h -> diagonal hit at left + r - (r+h)/sqrt2.
        val k = 1f - 1f / sqrt(2f)
        return (d - rect.left + halfStroke / sqrt(2f)) / k
    }

    private fun measureAll(landscape: Boolean, tag: String) {
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val rows = StringBuilder()
        val bad = StringBuilder()
        for (skin in skins) {
            val (container, pad) = board(landscape, skin)
            val side = minOf(pad.padRectForTest.width(), pad.padRectForTest.height())
            val declared = pad.padCornerRadiusPx()
            val halfStroke = (if (landscape) 1.5f else 2f) * density / 2f
            val measured = measuredRadius(pad, halfStroke)
            rows.append("$tag ${skin.ifEmpty { "default" }}: side=${"%.1f".format(side)}px declared=${"%.2f".format(declared)}px (${"%.3f".format(declared / side)}) measured=${"%.2f".format(measured)}px (${"%.3f".format(measured / side)})\n")
            if (System.getProperty("skinparity") != null) {
                val bmp = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
                container.draw(Canvas(bmp))
                File(DeviceParityHarness.outDir, "trackpad_${tag}_${skin.ifEmpty { "default" }}.png")
                    .outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            File(DeviceParityHarness.outDir, "trackpad_corner_$tag.txt").writeText(rows.toString())
            if (declared / side > 0.12f) bad.append("$tag $skin declared ${declared / side}\n")
            // 1.5px of antialiasing / diagonal quantisation slack
            if ((measured - 1.5f) / side > 0.12f) bad.append("$tag $skin measured ${measured / side}\n")
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun `portrait pad corner radius is at most 12 percent of its side on every skin`() = measureAll(false, "portrait")

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `landscape pad corner radius is at most 12 percent of its side on every skin`() = measureAll(true, "landscape")

    /** Sharp / auto / fully round, whole-board renders per skin, with the measured radius checked. */
    private fun customRadius(landscape: Boolean, tag: String) {
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val bad = StringBuilder()
        for (skin in listOf("", "stone", "slate", "candy")) {
            for ((name, pct) in listOf("sharp" to 0, "auto" to -1, "round" to 100)) {
                val (container, pad) = board(landscape, skin, pct)
                val side = minOf(pad.padRectForTest.width(), pad.padRectForTest.height())
                val declared = pad.padCornerRadiusPx()
                when (pct) {
                    0 -> if (declared != 0f) bad.append("$skin sharp declared $declared\n")
                    100 -> if (kotlin.math.abs(declared - side / 2f) > 0.5f) bad.append("$skin round declared $declared vs ${side / 2f}\n")
                    else -> if (declared / side > 0.12f) bad.append("$skin auto declared ${declared / side}\n")
                }
                val halfStroke = (if (landscape) 1.5f else 2f) * density / 2f
                val measured = measuredRadius(pad, halfStroke)
                if (pct == 0 && measured > 2f) bad.append("$skin sharp measured $measured\n")
                // the diagonal probe is only valid for a corner arc; a full circle reaches r = side/2
                if (pct == 100 && measured < side * 0.4f) bad.append("$skin round measured $measured of side $side\n")
                if (System.getProperty("skinparity") != null) {
                    val bmp = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
                    container.draw(Canvas(bmp))
                    File(DeviceParityHarness.outDir, "trackpad_radius_${tag}_${skin.ifEmpty { "default" }}_$name.png")
                        .outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun `portrait custom corner radius gives square, auto and round pads`() = customRadius(false, "portrait")

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `landscape custom corner radius gives square, auto and round pads`() = customRadius(true, "landscape")
}
