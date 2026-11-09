package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R5-13 (item 13: "Shift key glow still not visible/apparent") — regression
 * coverage for [NativeFunctionRow.drawIconHalo]/[NativeFunctionRow.haloBitmap]:
 * the armed shift icon must actually bloom (a blurred halo bleeding OUTSIDE
 * the icon's own square, matching keyboard.html's `html.icon-glow .cpfstrip
 * .fi.active{filter:drop-shadow(...)}`, assets/keyboard.html 340-341), not
 * just the flat ~9%-RGB white recolour [NativeFunctionRow.colorFor] alone
 * produced before this fix (essentially imperceptible on a real screen —
 * see the investigation this fix implements). Same buildView/tap idiom as
 * CtrlCapsFeedbackTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShiftGlowTest {

    private fun buildView(iconGlow: Boolean = true): Pair<NativeKeyboardView, NativeFunctionRow> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences(
            "clackpad_prefs_shift_glow_${iconGlow}_${System.nanoTime()}", Context.MODE_PRIVATE
        )
        prefs.edit().clear()
            .putString("row_items", "shift")
            .putString("port_cursor", "off")
            .putString("key_style", "soft") // KbConfig's own default -- the reported skin
            .putBoolean("icon_glow", iconGlow)
            .apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        val rowField = NativeKeyboardView::class.java.getDeclaredField("functionRow")
        rowField.isAccessible = true
        val row = rowField.get(view) as NativeFunctionRow
        return view to row
    }

    /** [NativeFunctionRow]'s own private `ICON_SIZE` (70f design units) --
     *  the icon's own small square sits centred in the middle of its much
     *  bigger tile rect (a whole 1/10th-board column), so the ring sampled
     *  around the icon must be anchored to THIS box, not the tile's own
     *  (far larger) rect -- otherwise the halo's real ~33px (at scale=1)
     *  bleed never reaches outside the sampled "inner" region at all. */
    private val ICON_SIZE = 70f

    private fun iconBox(tileRect: RectF, scale: Float): RectF {
        val half = ICON_SIZE * scale / 2f
        val cx = tileRect.centerX()
        val cy = tileRect.centerY()
        return RectF(cx - half, cy - half, cx + half, cy + half)
    }

    private fun shiftTileRect(row: NativeFunctionRow): RectF {
        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val tile = tiles.first { t ->
            val tokenField = t!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(t) == "shift"
        }!!
        val rectField = tile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        return rectField.get(tile) as RectF
    }

    private fun rowScale(row: NativeFunctionRow): Float {
        val scaleField = NativeFunctionRow::class.java.getDeclaredField("scale")
        scaleField.isAccessible = true
        return scaleField.get(row) as Float
    }

    private fun renderRow(row: NativeFunctionRow): Bitmap {
        val bmp = Bitmap.createBitmap(row.measuredWidth, row.measuredHeight, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(bmp))
        return bmp
    }

    /** Mean alpha-weighted luminance over [outer] EXCLUDING [inner] -- the
     *  ring around the icon's own box a drop-shadow halo bleeds into, but a
     *  flat (non-halo) recolour never touches at all ([inner]'s own square is
     *  the only place a plain [android.graphics.drawable.Drawable.draw] ever
     *  paints a pixel). */
    private fun meanRingLuminance(bmp: Bitmap, inner: RectF, outer: RectF): Double {
        val left = outer.left.toInt().coerceIn(0, bmp.width - 1)
        val top = outer.top.toInt().coerceIn(0, bmp.height - 1)
        val right = outer.right.toInt().coerceIn(0, bmp.width - 1)
        val bottom = outer.bottom.toInt().coerceIn(0, bmp.height - 1)
        var sum = 0.0
        var n = 0
        for (yy in top..bottom) for (xx in left..right) {
            if (xx >= inner.left && xx <= inner.right && yy >= inner.top && yy <= inner.bottom) continue
            val p = bmp.getPixel(xx, yy)
            val a = Color.alpha(p) / 255.0
            sum += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3.0 * a
            n++
        }
        return if (n > 0) sum / n else 0.0
    }

    private fun down(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))

    @Test
    fun `shift armed halo bleeds outside the icon box, over 25% brighter than off`() {
        val (view, row) = buildView(iconGlow = true)
        val tileRect = shiftTileRect(row)
        val scale = rowScale(row)
        val inner = iconBox(tileRect, scale)
        // haloBitmap's wider pass (BlurMaskFilter radius 20*scale) pads its
        // own extractAlpha result by roughly 1.6x the radius (~33px measured
        // at scale=1) -- comfortably inside this margin.
        val margin = 40f * scale + 8f
        val outer = RectF(inner.left - margin, inner.top - margin, inner.right + margin, inner.bottom + margin)

        val offBmp = renderRow(row)
        val offLum = meanRingLuminance(offBmp, inner, outer)

        // "shift" only ever fires onTokenDown -> shiftDown() (never a plain
        // onToken tap -- see NativeFunctionRow's own "shift" exclusion), so a
        // single ACTION_DOWN on the tile is enough to arm it (SHIFT_ON).
        val absX = row.left + tileRect.centerX()
        val absY = row.top + tileRect.centerY()
        down(view, absX, absY, t = 0L)

        val armedBmp = renderRow(row)
        val armedLum = meanRingLuminance(armedBmp, inner, outer)

        assertTrue(
            "off-state ring luminance should be ~0 -- a flat Drawable.draw() " +
                "recolour never paints outside the icon's own box -- got $offLum",
            offLum < 3.0
        )
        // off is structurally guaranteed exactly 0.0 here: drawIconHalo is
        // never even CALLED when vs!=1, and drawIcon() only ever paints
        // within its own setBounds square, so nothing else touches this ring
        // -- so armed>off*1.25 alone would pass for any positive value. 1.0
        // is a concrete floor comfortably above float/AA noise (measured
        // ~1.8 with this margin) that still demonstrates a REAL, non-trivial
        // bleed, not just a stray rounding artifact.
        assertTrue(
            "armed shift's bloom halo must bleed into the ring around the icon " +
                "and be at least 25% brighter there than the off state " +
                "(off=$offLum, armed=$armedLum)",
            armedLum > offLum * 1.25 && armedLum > 1.0
        )
    }

    @Test
    fun `icon-glow disabled draws no bleed halo -- matches colorFor's own accent-only fallback`() {
        val (view, row) = buildView(iconGlow = false)
        val tileRect = shiftTileRect(row)
        val scale = rowScale(row)
        val inner = iconBox(tileRect, scale)
        val margin = 40f * scale + 8f
        val outer = RectF(inner.left - margin, inner.top - margin, inner.right + margin, inner.bottom + margin)

        val absX = row.left + tileRect.centerX()
        val absY = row.top + tileRect.centerY()
        down(view, absX, absY, t = 0L)

        val armedLum = meanRingLuminance(renderRow(row), inner, outer)
        assertTrue(
            "with icon_glow off, keyboard.html's armed state is a flat " +
                "`.fi.active{color:var(--v)}` with no filter at all -- no halo " +
                "should bleed outside the icon box either -- got ring luminance $armedLum",
            armedLum < 3.0
        )
    }
}
