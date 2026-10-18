package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A caps LOCK must look nothing like a one-shot shift. Keycaps print uppercase
 * whatever the shift state (`caps_on_keys`), so the function-row shift icon is
 * the one cue the user has — and with `icon_glow` off both ON and LOCKED used
 * to be the same flat accent-coloured arrow. LOCKED now wears a filled accent
 * chip behind a white arrow ([NativeFunctionRow.drawTile]'s `lockChip`).
 *
 * Same buildView/row idiom as [ShiftGlowTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShiftLockedVisualTest {

    /** [NativeKeyboardView.shiftClockForTest]'s clock: taps are only as quick as this says. */
    private var clockNow = 1_000_000L

    private fun build(iconGlow: Boolean): Pair<NativeKeyboardView, NativeFunctionRow> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences(
            "clackpad_prefs_shift_locked_visual_${iconGlow}_${System.nanoTime()}", Context.MODE_PRIVATE
        )
        prefs.edit().clear()
            .putString("row_items", "shift")
            .putString("port_cursor", "off")
            .putBoolean("icon_glow", iconGlow)
            .apply()
        val view = NativeKeyboardView(context)
        view.shiftClockForTest = { clockNow }
        view.applyPrefs(prefs)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val rowField = NativeKeyboardView::class.java.getDeclaredField("functionRow").apply { isAccessible = true }
        return view to (rowField.get(view) as NativeFunctionRow)
    }

    private fun tapToken(view: NativeKeyboardView) {
        val m = NativeKeyboardView::class.java.getDeclaredMethod("handleFunctionToken", String::class.java)
        m.isAccessible = true
        m.invoke(view, "shift")
    }

    private fun render(row: NativeFunctionRow): Bitmap {
        val bmp = Bitmap.createBitmap(row.measuredWidth, row.measuredHeight, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(bmp))
        return bmp
    }

    private fun accentOf(row: NativeFunctionRow): Int {
        val f = NativeFunctionRow::class.java.getDeclaredField("accent").apply { isAccessible = true }
        return f.getInt(row)
    }

    /** Fraction of [rect]'s pixels within [tol] (per channel) of [target]. */
    private fun fractionNear(bmp: Bitmap, rect: RectF, target: Int, tol: Int): Double {
        var n = 0; var hit = 0
        for (y in rect.top.toInt() until rect.bottom.toInt()) for (x in rect.left.toInt() until rect.right.toInt()) {
            val p = bmp.getPixel(x, y)
            n++
            if (Math.abs(Color.red(p) - Color.red(target)) <= tol &&
                Math.abs(Color.green(p) - Color.green(target)) <= tol &&
                Math.abs(Color.blue(p) - Color.blue(target)) <= tol) hit++
        }
        return if (n == 0) 0.0 else hit.toDouble() / n
    }

    private fun tile(row: NativeFunctionRow): RectF = row.tileRect("shift")!!

    private fun assertLockedIsDistinct(iconGlow: Boolean) {
        val (view, row) = build(iconGlow)
        val accent = accentOf(row)
        val box = tile(row)
        val off = render(row)
        tapToken(view)
        val on = render(row)
        clockNow += 80L
        tapToken(view) // a quick second tap: caps lock
        val locked = render(row)

        val onAccent = fractionNear(on, box, accent, 6)
        val lockedAccent = fractionNear(locked, box, accent, 6)
        val offAccent = fractionNear(off, box, accent, 6)
        assertTrue("OFF must not paint the accent (iconGlow=$iconGlow): $offAccent", offAccent < 0.01)
        // The ON arrow is thin strokes; the LOCKED chip fills a big square behind it.
        assertTrue("LOCKED must paint a large accent chip, got $lockedAccent (iconGlow=$iconGlow)", lockedAccent > 0.15)
        assertTrue(
            "LOCKED's accent area must dwarf ON's (on=$onAccent, locked=$lockedAccent, iconGlow=$iconGlow)",
            lockedAccent > onAccent * 4 + 0.05
        )
        // …and the arrow on the chip is white, not accent-on-accent.
        val white = fractionNear(locked, box, Color.WHITE, 12)
        assertTrue("the arrow on the LOCKED chip must be white, got $white (iconGlow=$iconGlow)", white > 0.005)
    }

    @Test
    fun `locked is a filled chip, clearly unlike a one-shot on - icon glow off`() = assertLockedIsDistinct(iconGlow = false)

    @Test
    fun `locked is a filled chip, clearly unlike a one-shot on - icon glow on`() = assertLockedIsDistinct(iconGlow = true)

    @Test
    fun `releasing the lock removes the chip again`() {
        val (view, row) = build(iconGlow = false)
        val accent = accentOf(row)
        val box = tile(row)
        tapToken(view); clockNow += 80L; tapToken(view)
        assertTrue(fractionNear(render(row), box, accent, 6) > 0.15)
        // Wait out the double-tap window so this is a plain release, not a swallowed follow-up.
        clockNow += 500L
        tapToken(view)
        assertTrue("after release the chip must be gone", fractionNear(render(row), box, accent, 6) < 0.01)
    }
}
