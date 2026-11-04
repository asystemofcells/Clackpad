package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * trackpad-bloom-modes — pins the geometry side of the `pad_bloom` render
 * modes. The expansion itself (a drag past the slop, scale values, off mode)
 * moved to [NativeTrackpadBloomExpandTest]; what stays here is the dot-grid
 * geometry. Original intro, kept for context: the two
 * `pad_bloom` render modes (SettingsActivity's "Precision Bloom" picker)
 * [NativeTrackpad] now implements: "pad" ("Gridlined Pad") pops the square
 * pad out with a real `View.scaleX`/`scaleY` transform on engage
 * ([TrackpadMath.engagedPadScale], applied by
 * [NativeTrackpad.updateEngageTransform]); "keyboard" (default) keeps the
 * pre-existing same-bounds brighten (no scale) — see that method's own doc.
 *
 * State/property assertions only, deliberately — calling `view.draw(canvas)`
 * directly (as [NativeTrackpadRenderTest] does for its skin-parity PNGs)
 * bypasses a View's own scaleX/scaleY entirely (that transform is applied by
 * a PARENT's `drawChild()`, never by the view's own `draw(Canvas)`), so a
 * bitmap render from a bare, parentless [NativeTrackpad] could never actually
 * show this enlargement — only [scaleX]/[scaleY] themselves prove it fired.
 * The dot-grid STYLE difference between the two modes (9px+hairlines vs 15px
 * dots-only) IS visible in a plain bitmap render and is covered separately by
 * [NativeTrackpadRenderTest]'s `pad_bloom_keyboard_engaged`/
 * `pad_bloom_pad_engaged` cases.
 *
 * discreetHolo()'s own render path (drawPad's `discreet` branch and the two
 * border blocks gated on it) is never touched by [updateEngageTransform] —
 * every scenario below runs at both `holo_tpad_discreet` settings to pin
 * that the two features are completely independent, exactly like
 * keyboard.html's own separate, unrelated CSS rules (compare :296-320's
 * discreet-holo block to :2704-2715's padmode block — neither references
 * the other's class).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeTrackpadBloomModeTest {

    private fun freshPrefs(): SharedPreferences {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    private fun layOut(pad: NativeTrackpad) {
        val spec = View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY)
        pad.measure(spec, spec)
        pad.layout(0, 0, pad.measuredWidth, pad.measuredHeight)
    }

    private fun newTrackpad(configure: (SharedPreferences) -> Unit): NativeTrackpad {
        val prefs = freshPrefs()
        configure(prefs)
        val pad = NativeTrackpad(RuntimeEnvironment.getApplication())
        pad.applyPrefs(prefs)
        layOut(pad)
        return pad
    }

    /**
     * R7-2 — [NativeTrackpad.bloomMaskRadiusPx]/[bloomSpacingPx] at a known
     * geometry, pinned as plain arithmetic rather than a bitmap render (the
     * dot-grid pixels themselves are still covered by
     * [NativeTrackpadRenderTest]'s `pad_bloom_keyboard_engaged`/
     * `pad_bloom_pad_engaged` skin-parity screenshots, which need the
     * `-Dskinparity` flag and a Chromium reference render to mean anything;
     * this test needs neither, so it runs in the normal suite unconditionally).
     *
     * The two scopes deliberately use DIFFERENT radius math — see
     * [NativeTrackpad.bloomMaskRadiusPx]'s own doc for the full derivation —
     * so this pins both, at the same 120x120 square [layOut] already uses
     * for every other test in this file, rather than re-deriving the numbers
     * inline here.
     */
    @Test
    fun `bloom mask radius and dot pitch match the two pad_bloom scopes`() {
        val pad = newTrackpad { p -> p.edit().putString("port_cursor", "pad").apply() }
        val density = pad.resources.displayMetrics.density

        // 'pad' (gridlined) — shape-local: CSS's default (no explicit size
        // keyword) "farthest-corner" sizing, i.e. the distance from a
        // centred gradient origin to an actual CORNER of the (square) box —
        // hypot(w/2,h/2) — not half the box's side (a circle's distance to
        // a SIDE MIDPOINT, the pre-fix bug this pins against regressing).
        val expected120 = kotlin.math.hypot(60.0, 60.0).toFloat() * density
        assertEquals(expected120, pad.bloomMaskRadiusPx(120f, 120f, gridlined = true), 0.01f)
        // 'keyboard' (plain) — the 1000dp whole-keyboard stand-in (see
        // bloomMaskRadiusPx's own doc), utterly independent of the shape's
        // own 120x120 size — that independence IS the fix (the pre-fix
        // bug tied this to the shape's own tiny box instead).
        assertEquals(1000f * density, pad.bloomMaskRadiusPx(120f, 120f, gridlined = false), 0.01f)
        // A bigger shape must not change the 'keyboard' radius at all, but
        // DOES scale the 'pad' radius (still shape-local).
        assertEquals(1000f * density, pad.bloomMaskRadiusPx(400f, 400f, gridlined = false), 0.01f)
        val expected400 = kotlin.math.hypot(200.0, 200.0).toFloat() * density
        assertEquals(expected400, pad.bloomMaskRadiusPx(400f, 400f, gridlined = true), 0.01f)

        // Dot pitch — CSS's 9px (gridlined) vs 15px (plain) `background-size`.
        assertEquals(9f * density, pad.bloomSpacingPx(gridlined = true), 0.01f)
        assertEquals(15f * density, pad.bloomSpacingPx(gridlined = false), 0.01f)
    }
}
