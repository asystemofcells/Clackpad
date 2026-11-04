package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.PathParser

/**
 * The Tools panel's own stroke icons, in the style of [PwGenKindIcons]: path data in a 24-unit box, one
 * [STROKE]-unit round-capped line, drawn tinted on a canvas. A "dot" is a zero-length segment (`h.01`), which a
 * round cap draws as a circle. Used by the Notes tab's cards and the Generator's mode control.
 */
internal object ToolsIcons {
    const val BOX = 24f
    const val STROKE = 1.7f

    /** Generator, password modes. */
    const val DICE = "M6 3h12a3 3 0 0 1 3 3v12a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3zM8.5 8.5h.01M15.5 8.5h.01M12 12h.01M8.5 15.5h.01M15.5 15.5h.01"
    const val WORDS = "M4 7h9M4 12h16M4 17h11"
    const val HASH = "M9.5 3L7.5 21M16.5 3l-2 18M4 9h17M3 15h17"
    /** Generator, username modes. */
    const val MASK = "M5 21V11a7 7 0 0 1 14 0v10l-2.5-2-2 2-2.5-2-2.5 2-2-2zM9.5 11h.01M14.5 11h.01"
    const val CURSOR = "M8 4h8M12 4v16M8 20h8"
    /** Notes tab. */
    const val NOTE_PLUS = "M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8zM14 3v5h5M12 11.5v6M9 14.5h6"
    const val PENCIL = "M4 20l1-4L16.5 4.5a2.1 2.1 0 0 1 3 3L8 19zM14.5 6.5l3 3"
    const val NOTES_LIST = "M5 6h.01M9 6h11M5 12h.01M9 12h11M5 18h.01M9 18h11"
    const val CLEAR = "M9 6h11a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H9L3 12zM12 10l5 5M17 10l-5 5"
    /** Generator, left column. */
    const val REFRESH = "M20 11A8 8 0 1 0 18.5 16M20 5v6h-6"

    private val cache = HashMap<String, Path>()
    private val matrix = Matrix()
    private val scratch = Path()

    fun path(data: String): Path = cache.getOrPut(data) { PathParser.createPathFromPathData(data) }

    /** Strokes [data] centred on ([cx], [cy]) in a [sizePx]-px square, in [color]; [paint] is only borrowed. */
    fun draw(canvas: Canvas, paint: Paint, data: String, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val k = sizePx / BOX
        matrix.setScale(k, k)
        matrix.postTranslate(cx - sizePx / 2f, cy - sizePx / 2f)
        scratch.reset()
        path(data).transform(matrix, scratch)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = STROKE * k
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = color
        canvas.drawPath(scratch, paint)
    }
}
