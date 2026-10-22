package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.abs

/**
 * Pixel footprint of the space key, for the "its silhouette never changes while it
 * slides" checks ([SpaceSlideSilhouetteTest], [LandscapeSpaceSilhouetteTest]).
 *
 * The footprint is "what the key touches": every pixel of a frame that differs from the
 * SAME board drawn without the space key (the background), with the exterior flood-filled
 * from the region's border so the key's interior counts whatever its colour happens to be.
 * A slid key must have the footprint of the key at rest to within one pixel of
 * anti-aliasing at its outline, and must not have changed a single pixel outside it.
 */
internal object SpaceSilhouette {

    class Footprint(val roi: Rect, val inside: BooleanArray) {
        val w get() = roi.width()
        val h get() = roi.height()
        fun at(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && inside[y * w + x]
        val area: Int get() = inside.count { it }
    }

    private fun pixels(bmp: Bitmap, roi: Rect): IntArray {
        val out = IntArray(roi.width() * roi.height())
        bmp.getPixels(out, 0, roi.width(), roi.left, roi.top, roi.width(), roi.height())
        return out
    }

    private fun differs(a: Int, b: Int, tol: Int): Boolean {
        for (shift in intArrayOf(0, 8, 16)) {
            if (abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)) > tol) return true
        }
        return false
    }

    /** The footprint of [img] against [bg] inside [roi]; [tol] is the per-channel difference
     *  still counted as background. */
    fun footprint(img: Bitmap, bg: Bitmap, roi: Rect, tol: Int = 0): Footprint {
        val w = roi.width()
        val h = roi.height()
        val a = pixels(img, roi)
        val b = pixels(bg, roi)
        val touched = BooleanArray(w * h) { differs(a[it], b[it], tol) }
        // Exterior: untouched pixels reachable from the region's border over untouched pixels.
        val exterior = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var sp = 0
        fun seed(x: Int, y: Int) {
            val i = y * w + x
            if (!touched[i] && !exterior[i]) { exterior[i] = true; stack[sp++] = i }
        }
        for (x in 0 until w) { seed(x, 0); seed(x, h - 1) }
        for (y in 0 until h) { seed(0, y); seed(w - 1, y) }
        while (sp > 0) {
            val i = stack[--sp]
            val x = i % w
            val y = i / w
            if (x > 0) seed(x - 1, y)
            if (x < w - 1) seed(x + 1, y)
            if (y > 0) seed(x, y - 1)
            if (y < h - 1) seed(x, y + 1)
        }
        return Footprint(roi, BooleanArray(w * h) { !exterior[it] })
    }

    /** Pixels where [got]'s footprint differs from [ref]'s by MORE than one pixel of
     *  anti-aliasing: a mismatching pixel is forgiven only when [ref]'s own footprint
     *  changes within one pixel of it (i.e. it sits on the outline). Returns the offenders
     *  as ROI-local (x, y). */
    fun silhouetteViolations(ref: Footprint, got: Footprint): List<Pair<Int, Int>> {
        require(ref.roi == got.roi)
        val bad = ArrayList<Pair<Int, Int>>()
        for (y in 0 until ref.h) for (x in 0 until ref.w) {
            if (ref.at(x, y) == got.at(x, y)) continue
            var onOutline = false
            for (dy in -1..1) for (dx in -1..1) if (ref.at(x + dx, y + dy) != ref.at(x, y)) onOutline = true
            if (!onOutline) bad.add(x to y)
        }
        return bad
    }

    /** Pixels farther than [radius] from [ref]'s footprint (so well outside the key's
     *  outline, including its shadow/ring) where [got] is not byte-identical to [refImg]:
     *  nothing may be painted, or removed, out there. ROI-local (x, y). */
    fun spill(refImg: Bitmap, gotImg: Bitmap, ref: Footprint, radius: Int = 2): List<Pair<Int, Int>> {
        val a = pixels(refImg, ref.roi)
        val b = pixels(gotImg, ref.roi)
        val bad = ArrayList<Pair<Int, Int>>()
        for (y in 0 until ref.h) for (x in 0 until ref.w) {
            var near = false
            loop@ for (dy in -radius..radius) for (dx in -radius..radius) if (ref.at(x + dx, y + dy)) { near = true; break@loop }
            if (!near && a[y * ref.w + x] != b[y * ref.w + x]) bad.add(x to y)
        }
        return bad
    }

    /** The mask of pixels within [radius] px of [outline] (the key's resting outline, view px,
     *  like [roi]'s own coordinates) — the outline filled and stroked [radius] px out on every
     *  side, anti-aliased, so a pixel counts as near it however faintly the dilated path touches
     *  it. ROI-local, row by row. */
    fun nearOutline(outline: Path, roi: Rect, radius: Float): BooleanArray {
        val bmp = Bitmap.createBitmap(roi.width(), roi.height(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(-roi.left.toFloat(), -roi.top.toFloat())
        c.drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 2f * radius
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        })
        val px = IntArray(roi.width() * roi.height())
        bmp.getPixels(px, 0, roi.width(), 0, 0, roi.width(), roi.height())
        return BooleanArray(px.size) { (px[it] ushr 24) != 0 }
    }

    /** The pixels of [got] farther than [radius] px from the key's resting [outline] that differ by more
     *  than [tol] levels (in any channel) from [refImg]: nothing of the key's own shadow or ring, let alone
     *  a cap, may move out there. Unlike [spill], which measures from the key's pixel footprint (shadow
     *  and ring included, so a cap overflowing by a few px inside that halo went unseen), this measures
     *  from the outline itself: [radius] is one pixel of anti-aliasing and a bit. [tol] is the rounding of
     *  a layer composited over a soft shadow (a level or two), nothing a cap could hide in. ROI-local (x, y). */
    fun outsideOutline(
        refImg: Bitmap, gotImg: Bitmap, outline: Path, roi: Rect, radius: Float = 1.5f, tol: Int = 2,
    ): List<Pair<Int, Int>> {
        val near = nearOutline(outline, roi, radius)
        val a = pixels(refImg, roi)
        val b = pixels(gotImg, roi)
        val bad = ArrayList<Pair<Int, Int>>()
        for (i in a.indices) {
            if (near[i] || a[i] == b[i] || !differs(a[i], b[i], tol)) continue
            bad.add(i % roi.width() to i / roi.width())
        }
        return bad
    }

    /** How different two frames are inside [roi]: the pixels whose largest channel difference is more
     *  than [tol] levels, and the largest difference anywhere. */
    class Diff(val over: Int, val max: Int)

    fun diff(a: Bitmap, b: Bitmap, roi: Rect, tol: Int = 8): Diff {
        val pa = pixels(a, roi)
        val pb = pixels(b, roi)
        var over = 0
        var max = 0
        for (i in pa.indices) {
            var d = 0
            for (shift in intArrayOf(0, 8, 16)) d = maxOf(d, abs(((pa[i] shr shift) and 0xFF) - ((pb[i] shr shift) and 0xFF)))
            if (d > tol) over++
            if (d > max) max = d
        }
        return Diff(over, max)
    }

    /** Pixels of [bmp] inside [fp] that are the well's accent: clearly more blue than green. */
    fun violet(bmp: Bitmap, fp: Footprint): Int {
        var n = 0
        for (y in 0 until fp.h) for (x in 0 until fp.w) {
            if (!fp.at(x, y)) continue
            val p = bmp.getPixel(fp.roi.left + x, fp.roi.top + y)
            if ((p and 0xFF) - ((p shr 8) and 0xFF) > 60) n++
        }
        return n
    }

    /** Saves a failing frame under `build/device-parity/silhouette-failures` for a look. */
    fun saveFailure(label: String, got: Bitmap) {
        val dir = java.io.File("build/device-parity/silhouette-failures").apply { mkdirs() }
        java.io.File(dir, label.replace(Regex("[^A-Za-z0-9]+"), "_") + ".png").outputStream().use { got.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The silhouette check both boards' tests make of one [got] frame against the reference
     *  [refImg] / [refFp] (see the class doc); on failure the frame is saved under
     *  `build/device-parity/silhouette-failures` for a look. [shapeToo] false skips the
     *  footprint-equality half and checks only that nothing changed outside the outline.
     *  [outline] (the key's resting outline in view px, when the test has it) adds the stricter
     *  half: not one pixel farther than 1.5px from that outline may differ from [refImg] by more than a
     *  level or two ([outsideOutline]). */
    fun assertSame(
        label: String, roi: Rect, bg: Bitmap, refImg: Bitmap, refFp: Footprint, got: Bitmap, shapeToo: Boolean = true,
        outline: Path? = null,
    ) {
        val gotFp = footprint(got, bg, roi)
        val shape = if (shapeToo) silhouetteViolations(refFp, gotFp) else emptyList()
        val spill = spill(refImg, got, refFp)
        val beyond = if (outline != null) outsideOutline(refImg, got, outline, roi) else emptyList()
        if (shape.isNotEmpty() || spill.isNotEmpty() || beyond.isNotEmpty()) saveFailure(label, got)
        org.junit.Assert.assertTrue(
            "$label: the key's footprint changed beyond 1px of anti-aliasing at its outline in ${shape.size} px " +
                "(rest area ${refFp.area}, now ${gotFp.area}; first ${shape.take(6)})",
            shape.isEmpty(),
        )
        org.junit.Assert.assertTrue(
            "$label: ${spill.size} px outside the key's resting outline changed " +
                "(first ${spill.take(6).map { (x, y) -> "${roi.left + x},${roi.top + y}" }})",
            spill.isEmpty(),
        )
        org.junit.Assert.assertTrue(
            "$label: ${beyond.size} px more than 1.5px outside the key's resting outline changed by more than 2 levels " +
                "(first ${beyond.take(6).map { (x, y) -> "${roi.left + x},${roi.top + y}" }})",
            beyond.isEmpty(),
        )
    }

    /** A rounded rectangle [rect] (view px) as a footprint over [roi], corner radius [radius] px. */
    fun roundRect(roi: Rect, rect: RectF, radius: Float): Footprint {
        val bmp = Bitmap.createBitmap(roi.width(), roi.height(), Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawRoundRect(
            RectF(rect).apply { offset(-roi.left.toFloat(), -roi.top.toFloat()) }, radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE },
        )
        val px = IntArray(roi.width() * roi.height())
        bmp.getPixels(px, 0, roi.width(), 0, 0, roi.width(), roi.height())
        return Footprint(roi, BooleanArray(px.size) { (px[it] ushr 24) >= 128 })
    }

    /** The pixels of [got] inside [roi] that differ at all from [ref] (landscape: none). */
    fun differingPixels(ref: Bitmap, got: Bitmap, roi: Rect): Int {
        val a = pixels(ref, roi)
        val b = pixels(got, roi)
        var n = 0
        for (i in a.indices) if (a[i] != b[i]) n++
        return n
    }
}
