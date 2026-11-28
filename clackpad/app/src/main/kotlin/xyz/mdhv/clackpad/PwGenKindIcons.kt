package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.PathParser

/**
 * The two glyphs of the Generator tab's Password / Username toggle: a KEY for Password and a USER
 * (head and shoulders) for Username.
 *
 * Drawn straight from vector paths rather than shipped as drawables so the stroke is crisp at any
 * size and the pair lives in one place. Both sit in the same 24-unit box, with no fill, round caps and
 * joins and a [STROKE] of 1.7 units — the weight family of the Tools Panel's nav icons (`ic_fn_*`:
 * 1.5, `ic_pwgen_*`: 1.6, the Voice mic's stand: 1.7), so they read as members of that set.
 *
 * The key lies on the diagonal, bow (a ring) at the lower left and the blade running up to the right
 * with two teeth hanging off it; the user is a ring head over an open arch of shoulders.
 */
internal object PwGenKindIcons {

    /** The box the paths are drawn in, units. */
    const val BOX = 24f

    /** Stroke weight in box units. */
    const val STROKE = 1.7f

    /** Password: the key. Bow ring (centre 7.5,16.5, r 4.5), blade to the upper right, two teeth. */
    const val KEY = "M12 16.5a4.5 4.5 0 1 1-9 0a4.5 4.5 0 0 1 9 0zM10.7 13.3L21 3M17 7l2.6 2.6M19.5 4.5l2.2 2.2"

    /** Username: the user. Head (centre 12,8, r 3.6) over an open arch of shoulders. */
    const val USER = "M15.6 8a3.6 3.6 0 1 1-7.2 0a3.6 3.6 0 0 1 7.2 0zM4.5 20.5c0-4.1 3.4-6.6 7.5-6.6s7.5 2.5 7.5 6.6"

    private val keyPath: Path by lazy(LazyThreadSafetyMode.NONE) { PathParser.createPathFromPathData(KEY) }
    private val userPath: Path by lazy(LazyThreadSafetyMode.NONE) { PathParser.createPathFromPathData(USER) }

    /** The glyph for toggle segment [kind] (`"password"` or `"username"`). */
    fun path(kind: String): Path = if (kind == "username") userPath else keyPath

    private val scratch = Path()
    private val matrix = Matrix()

    /**
     * Strokes [kind]'s glyph centred on ([cx], [cy]) in a [sizePx]-px square, in [color]. [paint] is
     * only borrowed for the call (its style, stroke, colour, caps and joins are set here).
     */
    fun draw(canvas: Canvas, paint: Paint, kind: String, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val k = sizePx / BOX
        matrix.setScale(k, k)
        matrix.postTranslate(cx - sizePx / 2f, cy - sizePx / 2f)
        scratch.reset()
        path(kind).transform(matrix, scratch)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = STROKE * k
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = color
        canvas.drawPath(scratch, paint)
    }
}
