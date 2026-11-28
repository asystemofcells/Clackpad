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
 * R5-14 (item 14: "Ctrl should highlight combo keys; I want non combo keys to
 * not have backlight to make combo keys more apparent") — regression coverage
 * for [NativeKeyboardView.drawKey]'s new ctrl-armed per-letter treatment:
 *
 *  - combo letters (the keys [KbConfig.ctrlCombosJson] maps to an action —
 *    a/c/v/x/z/y by default) get `brightnessFilterForCtrl(1.22f)`, porting
 *    keyboard.html's `.cpk.letterkey.ctrlhi{filter:brightness(1.22)}` +
 *    `span{color:var(--v)!important;text-shadow:...}` (assets/keyboard.html
 *    1344-1346) plus [KeycapPainter]'s new "ctrlhi" glyph effect.
 *  - every OTHER letter dims to [NativeKeyboardView.CTRL_DIM_FACTOR] (0.45) —
 *    the user's OWN explicit ask BEYOND keyboard.html (keyboard.html never
 *    dims non-combo keys; see [NativeKeyboardView.drawKey]'s own doc).
 *  - with ctrl OFF, every letter renders identically again.
 *
 * Same buildView/layoutView/down/up idiom as NativeKeyboardViewTest; the ctrl
 * tile is armed exactly like [CtrlCapsFeedbackTest] arms it (tap via the
 * function row).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CtrlComboHighlightTest {

    private fun buildView(ctrlCombosJson: String? = null): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences(
            "clackpad_prefs_ctrl_combo_${ctrlCombosJson}_${System.nanoTime()}", Context.MODE_PRIVATE
        )
        val editor = prefs.edit().clear()
            .putString("row_items", "ctrl")
            .putString("port_cursor", "off")
            .putString("key_style", "soft") // KbConfig's own default -- the reported skin
        if (ctrlCombosJson != null) editor.putString("ctrl_combos", ctrlCombosJson)
        editor.apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    /** Taps the function row's "ctrl" tile -- same toggle
     *  [CtrlCapsFeedbackTest.ctrlTileRect] drives, reflected out the same way. */
    private fun armCtrl(view: NativeKeyboardView) {
        val rowField = NativeKeyboardView::class.java.getDeclaredField("functionRow")
        rowField.isAccessible = true
        val row = rowField.get(view) as NativeFunctionRow
        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val tile = tiles.first { t ->
            val tokenField = t!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(t) == "ctrl"
        }!!
        val rectField = tile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        val rect = rectField.get(tile) as RectF
        val absX = row.left + rect.centerX()
        val absY = row.top + rect.centerY()
        view.dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, absX, absY, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(0L, 50L, MotionEvent.ACTION_UP, absX, absY, 0))
    }

    private fun renderView(view: NativeKeyboardView): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    private fun meanLuminance(bmp: Bitmap, rect: RectF): Double {
        val left = rect.left.toInt().coerceIn(0, bmp.width - 1)
        val top = rect.top.toInt().coerceIn(0, bmp.height - 1)
        val right = rect.right.toInt().coerceIn(0, bmp.width - 1)
        val bottom = rect.bottom.toInt().coerceIn(0, bmp.height - 1)
        var sum = 0.0
        var n = 0
        for (yy in top..bottom) for (xx in left..right) {
            val p = bmp.getPixel(xx, yy)
            val a = Color.alpha(p) / 255.0
            sum += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3.0 * a
            n++
        }
        return if (n > 0) sum / n else 0.0
    }

    @Test
    fun `ctrl armed -- default combo letter 'a' renders over 25% brighter than non-combo 'b'`() {
        val view = buildView()
        val rectA = view.letterKeyRectForTest('a')!!
        val rectB = view.letterKeyRectForTest('b')!!
        armCtrl(view)

        val bmp = renderView(view)
        val lumA = meanLuminance(bmp, rectA)
        val lumB = meanLuminance(bmp, rectB)
        assertTrue(
            "'a' (a default ctrl combo letter, brightness 1.22) must render " +
                "over 25% brighter than 'b' (non-combo, dimmed to CTRL_DIM_FACTOR " +
                "0.45) while ctrl is armed -- got a=$lumA b=$lumB",
            lumA > lumB * 1.25
        )
    }

    @Test
    fun `ctrl not armed -- 'a' and 'b' render within a small tolerance of each other`() {
        val view = buildView()
        val rectA = view.letterKeyRectForTest('a')!!
        val rectB = view.letterKeyRectForTest('b')!!
        // deliberately NOT arming ctrl here.

        val bmp = renderView(view)
        val lumA = meanLuminance(bmp, rectA)
        val lumB = meanLuminance(bmp, rectB)
        val ratio = lumA / lumB
        assertTrue(
            "with ctrl off, 'a' and 'b' must render at essentially the same " +
                "brightness (no combo/non-combo distinction at all) -- got " +
                "a=$lumA b=$lumB ratio=$ratio",
            ratio in 0.8..1.2
        )
    }

    @Test
    fun `a user-remapped ctrl_combos makes 'q' the bright combo key and 'a' the dim non-combo key`() {
        val view = buildView(ctrlCombosJson = """{"q":"copy"}""")
        val rectA = view.letterKeyRectForTest('a')!!
        val rectQ = view.letterKeyRectForTest('q')!!
        armCtrl(view)

        val bmp = renderView(view)
        val lumA = meanLuminance(bmp, rectA)
        val lumQ = meanLuminance(bmp, rectQ)
        assertTrue(
            "with ctrl_combos remapped to only 'q', 'q' must be the bright " +
                "combo key and 'a' must now be the dim non-combo key -- " +
                "exercises KbConfig.ctrlCombosJson parsing, not just the " +
                "built-in a/c/v/x/z/y default -- got a=$lumA q=$lumQ",
            lumQ > lumA * 1.25
        )
    }
}
