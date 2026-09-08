package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ctrl-caps-feedback — regression coverage for the three key-feedback fixes:
 *
 *  A. ctrl's own "armed" highlight now previews the instant the tile is
 *     pressed (matching keyboard.html's pointerdown-triggered `setCtrl(true)`,
 *     keyboard.html ~10556-10558 — the highlight used to only appear AFTER
 *     release, when [NativeKeyboardView]'s own toggle actually flips), never
 *     dims on press (`.cpfstrip .fkey` carries no `:active` CSS rule, unlike
 *     `.fi:active{filter:brightness(.6)}`), and renders the CORRECT colour
 *     per key style (candy/jelly's own `.fkey.active{color:var(--v);
 *     text-shadow:none}` override, 827-828/919-920, stays plain accent even
 *     under icon-glow) — see [NativeFunctionRow.visualState]/[colorFor].
 *  B. a "CTRL" pill (`.ctrlpop`, keyboard.html ~1362-1371/9496-9516) shows
 *     near the top of the board while ctrl stays armed, and disappears once
 *     disarmed — see [NativeKeyboardView.drawCtrlPopup].
 *  C. the caps-lock LED's own glow (`.cpcaps.on`) renders at the CORRECT
 *     alpha for its mode — 0.85 for plain "caps" (keyboard.html ~9652),
 *     0.4 for "battery" (~4275) — instead of always the fainter
 *     battery-only value regardless of mode or [SkinTheme.keyStyle] — see
 *     [KeycapPainter.drawCapsTab].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CtrlCapsFeedbackTest {

    // ── shared helpers — same idiom as NativeKeyboardViewQuickPullTest ──────

    private fun buildView(keyStyle: String): Pair<NativeKeyboardView, NativeFunctionRow> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences(
            "clackpad_prefs_ctrl_caps_${keyStyle}_${System.nanoTime()}", Context.MODE_PRIVATE
        )
        prefs.edit().clear()
            .putString("row_items", "ctrl")
            .putString("port_cursor", "off")
            .putString("key_style", keyStyle)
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

    /** Reflected straight out of the laid-out row, same convention
     *  [NativeKeyboardViewQuickPullTest.tileCenter] uses. */
    private fun ctrlTileRect(row: NativeFunctionRow): RectF {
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
        return rectField.get(tile) as RectF
    }

    private fun down(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    private fun up(v: View, x: Float, y: Float, downT: Long, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(downT, t, MotionEvent.ACTION_UP, x, y, 0))

    private fun renderRow(row: NativeFunctionRow): Bitmap {
        val bmp = Bitmap.createBitmap(row.measuredWidth, row.measuredHeight, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(bmp))
        return bmp
    }

    private fun renderView(view: NativeKeyboardView): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    /** Scans the WHOLE rect rather than one centre pixel — a glyph's exact
     *  centre can easily land on an anti-aliased gap, same reasoning
     *  [NativeFunctionRowRenderTest.regionContainsColor] documents. */
    private fun regionContainsColor(bmp: Bitmap, rect: RectF, color: Int): Boolean {
        val left = rect.left.toInt().coerceIn(0, bmp.width - 1)
        val top = rect.top.toInt().coerceIn(0, bmp.height - 1)
        val right = rect.right.toInt().coerceIn(0, bmp.width - 1)
        val bottom = rect.bottom.toInt().coerceIn(0, bmp.height - 1)
        for (yy in top..bottom) for (xx in left..right) if (bmp.getPixel(xx, yy) == color) return true
        return false
    }

    // ── A: ctrl's own press highlight ───────────────────────────────────

    @Test
    fun `ctrl shows its armed white highlight the instant it is pressed, before release`() {
        val (view, row) = buildView(keyStyle = "soft") // "soft" = KbConfig's own default, the else branch of CANDY_JELLY
        val rect = ctrlTileRect(row)

        val before = renderRow(row)
        assertFalse(
            "ctrl must NOT already read as armed before any touch",
            regionContainsColor(before, rect, Color.WHITE)
        )

        val absX = row.left + rect.centerX()
        val absY = row.top + rect.centerY()
        down(view, absX, absY, t = 0L)

        val duringPress = renderRow(row)
        assertTrue(
            "ctrl must show its armed (white, icon-glow default) colour the moment " +
                "it is pressed -- matching keyboard.html's pointerdown-triggered " +
                "setCtrl(true) -- not only after release",
            regionContainsColor(duringPress, rect, Color.WHITE)
        )
    }

    @Test
    fun `ctrl press never dims -- fkey tokens carry no press-brightness rule`() {
        val (view, row) = buildView(keyStyle = "soft")
        val rect = ctrlTileRect(row)
        val absX = row.left + rect.centerX()
        val absY = row.top + rect.centerY()
        down(view, absX, absY, t = 0L)

        // `dim(WHITE, 0.6)` would be rgb(153,153,153) -- never exactly WHITE.
        // If the old `.fi`-style press dim still applied to ctrl (or the
        // armed-preview from the previous test didn't apply), this fails.
        val bmp = renderRow(row)
        assertTrue(
            "ctrl's pressed colour must be full-brightness WHITE, not dimmed",
            regionContainsColor(bmp, rect, Color.WHITE)
        )
    }

    @Test
    fun `candy key style keeps ctrl's armed colour plain accent, never white`() {
        val (view, row) = buildView(keyStyle = "candy")
        val rect = ctrlTileRect(row)
        val absX = row.left + rect.centerX()
        val absY = row.top + rect.centerY()
        down(view, absX, absY, t = 0L)

        val bmp = renderRow(row)
        val accent = view.glowColorForTest or (0xFF shl 24)
        assertTrue(
            "candy's own `.cpkb.candy .cpfstrip .fkey.active{color:var(--v);" +
                "text-shadow:none}` override (827-828) must still render plain " +
                "accent while ctrl is pressed",
            regionContainsColor(bmp, rect, accent)
        )
        assertFalse(
            "candy must NOT show the default (non-candy/jelly) white/glow " +
                "treatment for ctrl's armed state",
            regionContainsColor(bmp, rect, Color.WHITE)
        )
    }

    // ── B: ctrl held-state popup ─────────────────────────────────────────

    @Test
    fun `ctrl pill appears once armed and disappears once disarmed`() {
        val (view, row) = buildView(keyStyle = "soft")
        val rect = ctrlTileRect(row)
        val absX = row.left + rect.centerX()
        val absY = row.top + rect.centerY()
        val accent = view.glowColorForTest or (0xFF shl 24)
        // `drawCtrlPopup` pins the pill within the first 10 design units from
        // the top of the board, centred on its width -- a generous band
        // around that (never reaching down into the function row itself,
        // funcY is always >=140) so this can't accidentally sample the ctrl
        // tile's own glyph instead of the pill.
        val pillRegion = RectF(0f, 0f, view.measuredWidth.toFloat(), 100f)

        val before = renderView(view)
        assertFalse(
            "the ctrl pill must not show before ctrl is armed",
            regionContainsColor(before, pillRegion, accent)
        )

        down(view, absX, absY, t = 0L)
        up(view, absX, absY, downT = 0L, t = 50L) // a quick tap arms ctrl (handleFunctionToken's toggle)

        val armed = renderView(view)
        assertTrue(
            "the ctrl pill must show near the top of the board while ctrl stays armed",
            regionContainsColor(armed, pillRegion, accent)
        )

        down(view, absX, absY, t = 100L)
        up(view, absX, absY, downT = 100L, t = 150L) // tap again disarms

        val disarmed = renderView(view)
        assertFalse(
            "the ctrl pill must disappear once ctrl is disarmed again",
            regionContainsColor(disarmed, pillRegion, accent)
        )
    }

    // ── C: caps-lock glow clarity ────────────────────────────────────────

    @Test
    fun `caps-lock glow renders brighter in plain caps mode than in battery mode, every key style`() {
        val context = RuntimeEnvironment.getApplication()
        val capsColor = Color.RED

        fun renderGlow(keyStyle: String, battery: Boolean): Bitmap {
            val theme = SkinTheme(colorway = "black", keyStyle = keyStyle)
            val painter = KeycapPainter(context, theme).apply { setScale(1f) }
            val margin = 30f
            val w = 70f
            val h = 40f
            val rect = RectF(margin, margin, margin + w, margin + h)
            val bmp = Bitmap.createBitmap((w + margin * 2).toInt(), (h + margin * 2).toInt(), Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLACK) // a known, fully-opaque backdrop the glow blends over
            painter.drawCapsTab(Canvas(bmp), rect, on = true, capsColor = capsColor, battery = battery)
            return bmp
        }

        // Sampled just OUTSIDE the tab's own rect (margin=30, so x=26 sits
        // 4px left of it, at the rect's vertical midpoint) -- fully inside
        // the halo's blur bleed, but never covered by the opaque tab body
        // that's drawn afterward INSIDE the rect, so this pixel isolates the
        // glow layer's own alpha.
        val sampleX = 26
        val sampleY = 50

        for (keyStyle in listOf("soft", "candy", "jelly", "stone")) {
            val plainCapsRed = Color.red(renderGlow(keyStyle, battery = false).getPixel(sampleX, sampleY))
            val batteryRed = Color.red(renderGlow(keyStyle, battery = true).getPixel(sampleX, sampleY))
            assertTrue(
                "[$keyStyle] the plain \"caps\" glow (root --caps-glow: rgba(crgb,.85)) " +
                    "must render noticeably brighter than the battery-lamp glow " +
                    "(col+'66', ~.4 alpha) at the same point -- got plainCaps=$plainCapsRed " +
                    "battery=$batteryRed",
                plainCapsRed > batteryRed
            )
        }
    }
}
