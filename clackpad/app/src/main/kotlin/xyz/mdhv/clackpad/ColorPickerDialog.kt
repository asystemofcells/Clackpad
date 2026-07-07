package xyz.mdhv.clackpad

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/** The three colour spaces the slice can be expressed in (matches Hyle's picker). */
private enum class Space(val label: String) { HSV("HSV"), HSL("HSL"), OKLCH("OKLCH") }

// OKLCH's usable sRGB chroma tops out near 0.32; cap the slice's C axis there so
// picks stay in gamut and the crosshair tracks the pointer (matches Hyle).
private const val OKLCH_CMAX = 0.33f

/**
 * Hyle 3D colour-solid picker (a native port of the `hy-color-picker` web
 * component): a hue ring around a 2D saturation/value slice, with a small
 * rotatable RGB cube tucked in the corner for spatial context, plus a swatch +
 * hex readout and Cancel/Set actions. Drags on the ring set hue, drags on the
 * slice set saturation/value, drags on the cube spin it. Fully custom-drawn on a
 * SOLID card so nothing shows through on the hardware canvas.
 */
object ColorPickerDialog {

    // Hyle tokens (kit/tactile-kit.html + tokens/color.json)
    private const val HOLE   = 0xFF0E0E12.toInt()   // --hole (card base)
    private const val GROOVE = 0xFF050506.toInt()   // --control-groove (recessed)
    private const val SURF2  = 0x11FFFFFF           // --surface-2 rgba(255,255,255,.065)
    private const val BORDER = 0x1AFFFFFF           // --border rgba(255,255,255,.10)
    private const val TXT    = 0xFFECECF1.toInt()   // --txt
    private const val VIOLET = 0xFF8E7BFF.toInt()   // --violet accent

    fun show(act: Activity, initial: Int, onPick: (Int) -> Unit) {
        val d = act.resources.displayMetrics.density

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(HOLE); cornerRadius = 16 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), BORDER)
            }
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
        }

        val solid = ColorSolidView(act, d, initial)

        // Colour-space switch (HSV / HSL / OKLCH): a recessed segmented control
        // that sits above the solid, matching Hyle's refreshed picker.
        val spaceRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { setColor(GROOVE); cornerRadius = 10 * d }
            setPadding((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
        }
        val spaceSegs = LinkedHashMap<Space, TextView>()
        fun paintSpaceSegs() {
            for ((sp, tv) in spaceSegs) {
                val on = sp == solid.currentSpace
                tv.setTextColor(if (on) TXT else 0x6BECECF1)
                tv.background = if (on) GradientDrawable().apply {
                    setColor(0x338E7BFF); cornerRadius = 7 * d
                    setStroke((1 * d).toInt().coerceAtLeast(1), 0x808E7BFF.toInt())
                } else null
            }
        }
        for (sp in Space.values()) {
            val seg = TextView(act).apply {
                text = sp.label; textSize = 12f; gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, (7 * d).toInt(), 0, (7 * d).toInt())
                setOnClickListener { solid.setSpace(sp); paintSpaceSegs() }
            }
            spaceSegs[sp] = seg
            spaceRow.addView(seg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { if (sp != Space.HSV) leftMargin = (3 * d).toInt() })
        }
        paintSpaceSegs()
        card.addView(spaceRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = (12 * d).toInt() })

        // The stage is square; give it the full card width.
        card.addView(solid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // readout: swatch + hex field
        val readout = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val swatch = View(act)
        readout.addView(swatch, LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt())
            .apply { rightMargin = (10 * d).toInt() })
        val hexBg = { focus: Boolean ->
            GradientDrawable().apply {
                setColor(GROOVE); cornerRadius = 11 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), if (focus) VIOLET else BORDER)
            }
        }
        val hexField = EditText(act).apply {
            setTextColor(TXT); textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.04f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            background = hexBg(false)
            setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
            setOnFocusChangeListener { _, f -> background = hexBg(f) }
        }
        readout.addView(hexField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Copy the current hex to the clipboard (one-tap, with a brief "Copied" flash).
        val copyBtn = TextView(act).apply {
            text = "Copy"; textSize = 12f; setTextColor(TXT); gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 11 * d; setColor(SURF2)
                setStroke((1 * d).toInt().coerceAtLeast(1), BORDER)
            }
            setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
            setOnClickListener {
                val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val hex = String.format("#%06X", 0xFFFFFF and solid.color)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("colour", hex))
                text = "Copied"
                postDelayed({ text = "Copy" }, 1200)
            }
        }
        readout.addView(copyBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { leftMargin = (10 * d).toInt() })
        card.addView(readout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (16 * d).toInt() })

        // actions: Cancel / Set (raised Hyle buttons; Set carries the accent)
        lateinit var dialog: Dialog
        fun actionBtn(label: String, accent: Boolean, onTap: () -> Unit) = TextView(act).apply {
            text = label; textSize = 13f; setTextColor(if (accent) Color.WHITE else TXT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 11 * d
                if (accent) { setColor(0x338E7BFF); setStroke((1 * d).toInt().coerceAtLeast(1), 0x808E7BFF.toInt()) }
                else { setColor(SURF2); setStroke((1 * d).toInt().coerceAtLeast(1), BORDER) }
            }
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            setOnClickListener { onTap() }
        }
        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
        }
        actions.addView(actionBtn("Cancel", false) { dialog.dismiss() })
        actions.addView(actionBtn("Set", true) {
            onPick(solid.color); dialog.dismiss()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = (10 * d).toInt() })
        card.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (16 * d).toInt() })

        // Wire the readout to the picker and back.
        var editingHex = false
        fun refreshReadout() {
            val c = solid.color
            swatch.background = GradientDrawable().apply {
                setColor(c); cornerRadius = 11 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), 0x2EFFFFFF)
            }
            if (!editingHex) hexField.setText(String.format("#%06X", 0xFFFFFF and c))
        }
        solid.onChange = { refreshReadout() }
        hexField.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val m = Regex("^#?([0-9a-fA-F]{6})$").find((s?.toString() ?: "").trim()) ?: return
                editingHex = true
                solid.setColorExternally(Color.parseColor("#" + m.groupValues[1]))
                editingHex = false
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        refreshReadout()

        dialog = Dialog(act).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(card, ViewGroup.LayoutParams(
                (act.resources.displayMetrics.widthPixels * 0.9f).toInt().coerceAtMost((380 * d).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT))
            // The card carries its own solid rounded background; the window itself
            // stays transparent so only the card's rounded silhouette shows.
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        dialog.show()
    }

    /**
     * The colour solid: a hue ring, a 2D slice for the current hue, and a small
     * auto-rotating RGB cube. State is space-independent: a hue (0..360) plus two
     * slice channels (chx, chy in 0..1) whose meaning follows the active [space]
     * (HSV: S,V; HSL: S,L; OKLCH: C,L). [color] is the packed sRGB int.
     */
    private class ColorSolidView(ctx: Context, private val d: Float, initial: Int) : View(ctx) {

        var onChange: (() -> Unit)? = null

        private var space = Space.HSV
        private var hue = 0f
        private var chx = 0f
        private var chy = 0f

        init {
            val ch = rgbToChannels(space, initial)
            hue = ch[0]; chx = ch[1]; chy = ch[2]
        }

        val currentSpace: Space get() = space
        val color: Int get() = spaceToRgb(space, hue, chx, chy)

        /** Switch space, keeping the same colour (re-derives the channels for it). */
        fun setSpace(sp: Space) {
            if (sp == space) return
            val rgb = color
            space = sp
            val ch = rgbToChannels(space, rgb)
            hue = ch[0]; chx = ch[1]; chy = ch[2]
            sliceHueKey = Int.MIN_VALUE   // meaning of the slice changed, force repaint
            onChange?.invoke(); invalidate()
        }

        // --- colour-space conversions (native port of the chroma-js SpaceDef map) ---
        private fun spaceToRgb(sp: Space, h: Float, x: Float, y: Float): Int = when (sp) {
            Space.HSV   -> Color.HSVToColor(floatArrayOf(h, x, y))
            Space.HSL   -> ColorUtils.HSLToColor(floatArrayOf(h, x, y))
            Space.OKLCH -> oklchToRgb(y, x * OKLCH_CMAX, h)
        }

        /** rgb → [hue, chx, chy] for the given space. */
        private fun rgbToChannels(sp: Space, rgb: Int): FloatArray = when (sp) {
            Space.HSV -> FloatArray(3).also { Color.colorToHSV(rgb, it) }        // [h, s, v]
            Space.HSL -> FloatArray(3).also { ColorUtils.colorToHSL(rgb, it) }   // [h, s, l]
            Space.OKLCH -> {
                val o = rgbToOklch(rgb)                                          // [l, c, h]
                floatArrayOf(o[2], Math.min(1f, o[1] / OKLCH_CMAX), o[0])
            }
        }

        private fun srgbToLin(c: Float): Float =
            if (c <= 0.04045f) c / 12.92f
            else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()

        private fun linToSrgb(c: Float): Float {
            val v = if (c <= 0.0031308f) c * 12.92f
                    else 1.055f * Math.pow(c.toDouble(), 1.0 / 2.4).toFloat() - 0.055f
            return v.coerceIn(0f, 1f)
        }

        private fun oklchToRgb(l: Float, chroma: Float, hDeg: Float): Int {
            val hr = Math.toRadians(hDeg.toDouble())
            val a = (chroma * Math.cos(hr)).toFloat()
            val b = (chroma * Math.sin(hr)).toFloat()
            val ls = l + 0.3963377774f * a + 0.2158037573f * b
            val ms = l - 0.1055613458f * a - 0.0638541728f * b
            val ss = l - 0.0894841775f * a - 1.2914855480f * b
            val l3 = ls * ls * ls; val m3 = ms * ms * ms; val s3 = ss * ss * ss
            val r  =  4.0767416621f * l3 - 3.3077115913f * m3 + 0.2309699292f * s3
            val g  = -1.2684380046f * l3 + 2.6097574011f * m3 - 0.3413193965f * s3
            val bl = -0.0041960863f * l3 - 0.7034186147f * m3 + 1.7076147010f * s3
            return Color.rgb(
                Math.round(linToSrgb(r) * 255f),
                Math.round(linToSrgb(g) * 255f),
                Math.round(linToSrgb(bl) * 255f))
        }

        /** rgb → [L, C, hueDeg] in OKLCH. */
        private fun rgbToOklch(rgb: Int): FloatArray {
            val r = srgbToLin(Color.red(rgb) / 255f)
            val g = srgbToLin(Color.green(rgb) / 255f)
            val b = srgbToLin(Color.blue(rgb) / 255f)
            val lc = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
            val mc = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
            val sc = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b
            val ls = Math.cbrt(lc.toDouble()).toFloat()
            val ms = Math.cbrt(mc.toDouble()).toFloat()
            val ss = Math.cbrt(sc.toDouble()).toFloat()
            val ll = 0.2104542553f * ls + 0.7936177850f * ms - 0.0040720468f * ss
            val aa = 1.9779984951f * ls - 2.4285922050f * ms + 0.4505937099f * ss
            val bb = 0.0259040371f * ls + 0.7827717662f * ms - 0.8086757660f * ss
            var hDeg = Math.toDegrees(Math.atan2(bb.toDouble(), aa.toDouble())).toFloat()
            if (hDeg < 0f) hDeg += 360f
            return floatArrayOf(ll, Math.hypot(aa.toDouble(), bb.toDouble()).toFloat(), hDeg)
        }

        // --- geometry (fractions of the square stage, mirroring the web layout) ---
        private var stage = 0f
        private var cx = 0f
        private var cy = 0f
        private val ringOuterF = 0.42f
        private val ringInnerF = 0.244f
        private val sliceF = 0.46f     // slice side
        private val sliceOriginF = 0.27f
        private val cubeF = 0.22f
        private val cubeOriginF = 0.76f

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private var sliceBmp: Bitmap? = null
        private var sliceHueKey = -1

        // --- RGB cube point cloud (built once) ---
        private val cubePts: Array<FloatArray>   // each: [x,y,z, r,g,b]
        private var yaw = 0.6f
        private var pitch = -0.5f

        init {
            val N = 6
            val out = ArrayList<FloatArray>(N * N * N)
            for (r in 0 until N) for (g in 0 until N) for (b in 0 until N) {
                val rr = Math.round(r / (N - 1f) * 255)
                val gg = Math.round(g / (N - 1f) * 255)
                val bb = Math.round(b / (N - 1f) * 255)
                out.add(floatArrayOf(rr / 255f - 0.5f, gg / 255f - 0.5f, bb / 255f - 0.5f,
                    rr.toFloat(), gg.toFloat(), bb.toFloat()))
            }
            cubePts = out.toTypedArray()
        }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = MeasureSpec.getSize(wSpec)
            setMeasuredDimension(w, w)   // square stage
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            stage = Math.min(w, h).toFloat()
            cx = w / 2f; cy = h / 2f
        }

        // --- hue ring ---
        private fun drawRing(c: Canvas) {
            val outer = stage * ringOuterF
            val inner = stage * ringInnerF
            val mid = (outer + inner) / 2f
            val band = outer - inner
            val hues = IntArray(13) { Color.HSVToColor(floatArrayOf(it / 12f * 360f, 0.9f, 0.62f)) }
            val sweep = SweepGradient(cx, cy, hues, null)
            // Rotate so hue 0 sits at the top (12 o'clock) and increases clockwise,
            // matching the pointer math below.
            sweep.setLocalMatrix(Matrix().apply { postRotate(-90f, cx, cy) })
            stroke.shader = sweep
            stroke.strokeWidth = band
            c.drawCircle(cx, cy, mid, stroke)
            stroke.shader = null
            // thumb on the band centre-line
            val a = Math.toRadians((hue - 90).toDouble())
            val tx = cx + (mid * Math.cos(a)).toFloat()
            val ty = cy + (mid * Math.sin(a)).toFloat()
            paint.color = color
            c.drawCircle(tx, ty, 13 * d, paint)
            stroke.strokeWidth = 3 * d; stroke.color = Color.WHITE
            c.drawCircle(tx, ty, 13 * d, stroke)
            stroke.strokeWidth = 1.5f * d; stroke.color = 0xD9000000.toInt()
            c.drawCircle(tx, ty, 14.5f * d, stroke)
        }

        // --- 2D S/V slice ---
        private fun sliceRect(): RectF {
            val o = stage * sliceOriginF; val s = stage * sliceF
            return RectF(o, o, o + s, o + s)
        }

        private fun ensureSlice() {
            val key = Math.round(hue) + space.ordinal * 1000   // hue and space both drive the fill
            if (key == sliceHueKey && sliceBmp != null) return
            sliceHueKey = key
            val size = 96
            val px = IntArray(size * size)
            for (yy in 0 until size) for (xx in 0 until size) {
                val x = xx / (size - 1f)
                val y = 1f - yy / (size - 1f)
                px[yy * size + xx] = spaceToRgb(space, hue, x, y)
            }
            sliceBmp = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        }

        private fun drawSlice(c: Canvas) {
            ensureSlice()
            val r = sliceRect()
            val save = c.save()
            val clip = Path().apply { addRoundRect(r, 10 * d, 10 * d, Path.Direction.CW) }
            c.clipPath(clip)
            sliceBmp?.let { c.drawBitmap(it, null, r, paint) }
            c.restoreToCount(save)
            stroke.shader = null; stroke.strokeWidth = 1 * d; stroke.color = 0x1FFFFFFF
            c.drawRoundRect(r, 10 * d, 10 * d, stroke)
            // crosshair
            val hx = r.left + chx * r.width()
            val hy = r.top + (1f - chy) * r.height()
            stroke.strokeWidth = 2 * d; stroke.color = Color.WHITE
            c.drawCircle(hx, hy, 9 * d, stroke)
            stroke.strokeWidth = 1.5f * d; stroke.color = 0xBF000000.toInt()
            c.drawCircle(hx, hy, 10.5f * d, stroke)
        }

        // --- RGB cube ---
        private fun cubeRect(): RectF {
            val o = stage * cubeOriginF; val s = stage * cubeF
            return RectF(o, o, o + s, o + s)
        }

        private fun drawCube(c: Canvas) {
            val rect = cubeRect()
            paint.color = 0xFF0E0C10.toInt()
            c.drawRoundRect(rect, 8 * d, 8 * d, paint)
            stroke.shader = null; stroke.strokeWidth = 1 * d; stroke.color = 0x14FFFFFF
            c.drawRoundRect(rect, 8 * d, 8 * d, stroke)
            val mcx = rect.centerX(); val mcy = rect.centerY()
            val R = rect.width() * 0.42f
            val cyw = Math.cos(yaw.toDouble()); val syw = Math.sin(yaw.toDouble())
            val cpi = Math.cos(pitch.toDouble()); val spi = Math.sin(pitch.toDouble())
            // project & depth-sort
            val proj = cubePts.map { p ->
                val x1 = p[0] * cyw - p[2] * syw
                val z1 = p[0] * syw + p[2] * cyw
                val y2 = p[1] * cpi - z1 * spi
                val z2 = p[1] * spi + z1 * cpi
                floatArrayOf(x1.toFloat(), y2.toFloat(), z2.toFloat(), p[3], p[4], p[5])
            }.sortedBy { it[2] }
            val save = c.save()
            c.clipRect(rect)
            for (pr in proj) {
                val depth = pr[2] + 0.7f
                val size = Math.max(1.2f * d, 3.0f * d * depth)
                // set colour FIRST: assigning Paint.color resets alpha to opaque
                paint.color = Color.rgb(pr[3].toInt(), pr[4].toInt(), pr[5].toInt())
                paint.alpha = (255 * (0.35f + 0.6f * depth.coerceIn(0f, 1f))).toInt().coerceIn(0, 255)
                val px = mcx + pr[0] * R; val py = mcy - pr[1] * R
                c.drawRect(px - size / 2, py - size / 2, px + size / 2, py + size / 2, paint)
            }
            paint.alpha = 255
            // current-colour marker
            val cc = color
            val mx0 = Color.red(cc) / 255f - 0.5f
            val my0 = Color.green(cc) / 255f - 0.5f
            val mz0 = Color.blue(cc) / 255f - 0.5f
            val x1 = mx0 * cyw - mz0 * syw
            val y2 = my0 * cpi - (mx0 * syw + mz0 * cyw) * spi
            val mx = mcx + (x1 * R).toFloat(); val my = mcy - (y2 * R).toFloat()
            stroke.shader = null; stroke.strokeWidth = 1.6f * d; stroke.color = Color.WHITE
            c.drawCircle(mx, my, 4 * d, stroke)
            c.restoreToCount(save)
        }

        override fun onDraw(c: Canvas) {
            if (stage <= 0f) return
            drawRing(c)
            drawSlice(c)
            drawCube(c)
        }

        // --- interaction ---
        private enum class Mode { NONE, RING, SLICE, CUBE }
        private var mode = Mode.NONE
        private var lastX = 0f; private var lastY = 0f

        private fun hitTest(x: Float, y: Float): Mode {
            if (sliceRect().contains(x, y)) return Mode.SLICE
            if (cubeRect().contains(x, y)) return Mode.CUBE
            val dist = Math.hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
            if (dist in stage * ringInnerF..stage * ringOuterF) return Mode.RING
            return Mode.NONE
        }

        private fun applyRing(x: Float, y: Float) {
            var deg = Math.toDegrees(Math.atan2((y - cy).toDouble(), (x - cx).toDouble())).toFloat() + 90f
            deg = ((deg % 360f) + 360f) % 360f
            hue = deg
            onChange?.invoke(); invalidate()
        }

        private fun applySlice(x: Float, y: Float) {
            val r = sliceRect()
            chx = ((x - r.left) / r.width()).coerceIn(0f, 1f)
            chy = (1f - (y - r.top) / r.height()).coerceIn(0f, 1f)
            onChange?.invoke(); invalidate()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mode = hitTest(e.x, e.y)
                    if (mode == Mode.NONE) return false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    lastX = e.x; lastY = e.y
                    when (mode) {
                        Mode.RING -> applyRing(e.x, e.y)
                        Mode.SLICE -> applySlice(e.x, e.y)
                        else -> {}
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    when (mode) {
                        Mode.RING -> applyRing(e.x, e.y)
                        Mode.SLICE -> applySlice(e.x, e.y)
                        Mode.CUBE -> {
                            yaw += (e.x - lastX) * 0.01f
                            pitch = (pitch + (e.y - lastY) * 0.01f).coerceIn(-1.3f, 1.3f)
                            lastX = e.x; lastY = e.y; invalidate()
                        }
                        else -> {}
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mode = Mode.NONE; return true
                }
            }
            return super.onTouchEvent(e)
        }

        fun setColorExternally(c: Int) {
            val ch = rgbToChannels(space, c)
            hue = ch[0]; chx = ch[1]; chy = ch[2]
            sliceHueKey = Int.MIN_VALUE
            onChange?.invoke(); invalidate()
        }

        // Honour the system "remove animations" setting (Settings > Accessibility, or
        // Developer options animator scale = off). Drag-to-rotate still works.
        private val animationsOn: Boolean
            get() = try {
                Settings.Global.getFloat(
                    context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
            } catch (e: Exception) { true }

        // --- gentle auto-rotation of the cube while idle ---
        private val ticker = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) {
                if (mode != Mode.CUBE && animationsOn) { yaw += 0.006f; invalidate() }
                if (isAttachedToWindow) Choreographer.getInstance().postFrameCallback(this)
            }
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow(); Choreographer.getInstance().postFrameCallback(ticker)
        }
        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow(); Choreographer.getInstance().removeFrameCallback(ticker)
        }
    }
}
