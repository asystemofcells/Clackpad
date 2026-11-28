package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression coverage for item10 (see the investigation report): the
 * "Classic" quick theme's own SettingsActivity preset used to bundle its
 * trackpad row with `ROW_PAD_ONLY`, a row_items string that silently dropped
 * "clip" — so Classic never built a clip tile at all. It was NOT a per-token
 * icon-tint/rendering bug (CasePainter.stripIconColor/stripSeparatorColor
 * apply uniformly to every token; there is no per-token branch anywhere).
 *
 * These two tests guard both layers so either regression direction — the
 * preset omitting the token again, or a future tint change making it
 * genuinely invisible — gets caught:
 *
 *  1. Drives SettingsActivity's REAL "classic" QuickTheme preset (via
 *     reflection into its private `quickThemePresets()`/`QuickTheme.apply`
 *     — there is no public seam, and this is a plain Activity method with
 *     no view side effects) and asserts the row_items it writes still
 *     contains "clip".
 *  2. Renders the actual [NativeFunctionRow] view, skinned exactly like
 *     Classic (colorway=black, key_style=soft — the `else` branch of
 *     [CasePainter.stripIconColor]/[CasePainter.stripSeparatorColor], the
 *     same path every other quick theme's tokens use), and asserts the
 *     "clip" tile paints a non-transparent pixel region that is visually
 *     distinct from both an empty part of the strip and the pad slot next
 *     to it — not merged into "an empty circle with nothing beside it".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeFunctionRowRenderTest {

    @Test
    fun `classic quick theme preset still includes clip in its row`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()

        // No .create()/.setup() — SettingsActivity.onCreate() builds the full
        // settings UI (billing, WebView preview, ...), which this test has no
        // need to pay for. quickThemePresets()'s apply()/matches() lambdas
        // only ever touch the `prefs` field, so injecting it directly is
        // enough to run the real preset logic standalone.
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)

        val presetsMethod = SettingsActivity::class.java.getDeclaredMethod("quickThemePresets")
        presetsMethod.isAccessible = true
        val presets = presetsMethod.invoke(activity) as List<*>

        val classic = presets.first { preset ->
            val idField = preset!!.javaClass.getDeclaredField("id")
            idField.isAccessible = true
            idField.get(preset) == "classic"
        }!!

        val applyField = classic.javaClass.getDeclaredField("apply")
        applyField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val applyFn = applyField.get(classic) as () -> Unit
        applyFn()

        val row = KbConfig.rowItems(prefs).split(",").map { it.trim() }
        assertTrue("Classic's row_items ($row) must include \"clip\"", row.contains("clip"))
    }

    @Test
    fun `clip icon renders a distinct non-transparent pixel region under the Classic skin`() {
        val context = RuntimeEnvironment.getApplication()

        // The exact prefs SettingsActivity's "classic" QuickTheme preset
        // bundles (colorway=black, key_style=soft, fret_colorway=silver,
        // port_cursor=pad, row=ROW_DEFAULT after the item10 fix).
        val theme = SkinTheme(colorway = "black", keyStyle = "soft")
        val painter = CasePainter(context, theme)

        val geo = PortraitLayout.compute(PortraitGeometryInput())
        val prefs = context.getSharedPreferences("clackpad_prefs_classic_row_render", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("row_items", NativeFunctionRow.ROW_DEFAULT)
            .putString("port_cursor", "pad")
            .apply()

        val row = NativeFunctionRow(context)
        row.applyPrefs(prefs)
        row.setSkin(painter.stripIconColor(), painter.stripSeparatorColor(), theme.glowColor, theme.iconGlow)
        row.setGeometry(geo.colX, geo.keyW, geo.funcH, 1f)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(geo.kbw, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(widthSpec, heightSpec)
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)

        val bmp = Bitmap.createBitmap(row.measuredWidth, row.measuredHeight, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(bmp))

        // Pull the real, laid-out rects straight out of the view instead of
        // re-deriving placeZone's column math a second time in the test.
        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val clipTile = tiles.first { tile ->
            val tokenField = tile!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(tile) == "clip"
        }!!
        val rectField = clipTile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        val clipRect = rectField.get(clipTile) as RectF

        val padRectField = NativeFunctionRow::class.java.getDeclaredField("padRect")
        padRectField.isAccessible = true
        val padRect = padRectField.get(row) as RectF?
        assertTrue("pad slot must exist next to clip under ROW_DEFAULT", padRect != null)

        // Scan the WHOLE tile rect rather than trusting one centre pixel — a
        // vector glyph (a paperclip outline) can easily have a transparent
        // hole at its exact bounding-box centre, which would fail this test
        // for the wrong reason (a sampling artifact, not a missing icon).
        fun regionContainsColor(rect: RectF, color: Int): Boolean {
            val left = rect.left.toInt().coerceIn(0, bmp.width - 1)
            val top = rect.top.toInt().coerceIn(0, bmp.height - 1)
            val right = rect.right.toInt().coerceIn(0, bmp.width - 1)
            val bottom = rect.bottom.toInt().coerceIn(0, bmp.height - 1)
            for (yy in top..bottom) for (xx in left..right) if (bmp.getPixel(xx, yy) == color) return true
            return false
        }

        // drawIcon tints the drawable with EXACTLY [CasePainter.stripIconColor]
        // (visualState("clip")==0, so colorFor(0)==iconColor, undimmed) — an
        // opaque colour, so any fully-covered glyph pixel must equal it exactly.
        val iconColor = painter.stripIconColor()
        assertTrue(
            "clip icon must paint at least one pixel in its own tint colour " +
                "somewhere in its tile — got none, i.e. the tile is still blank",
            regionContainsColor(clipRect, iconColor)
        )

        // The reported symptom was "an empty [pad] circle with nothing
        // distinct beside it" — the pad slot's own placeholder chrome (translucent
        // whites, drawPadPlaceholder) must never itself contain clip's opaque
        // icon-tint colour, i.e. the two tiles are visually two different things.
        assertFalse(
            "the pad slot's own placeholder chrome must not contain clip's icon colour",
            regionContainsColor(padRect!!, iconColor)
        )
    }
}
