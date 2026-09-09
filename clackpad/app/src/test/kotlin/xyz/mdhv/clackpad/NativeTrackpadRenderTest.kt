package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * SKIN PARITY — [NativeTrackpad]. Rasterises the real View (not just a
 * painter) at a fixed 124px square for every visual state the owner asked to
 * be checked against `keyboard.html`'s `.cporbpad`/`.cporb`: the default pad,
 * the discreet-holo pad (`key_style=holo` + `holo_tpad_discreet`, both plain
 * and engaged), an engaged default pad, the two engaged `pad_bloom` scopes
 * ("keyboard"'s plain dot grid vs "pad"'s gridlined one — trackpad-bloom-modes),
 * the default orb, and the two Marble trackball finishes
 * (`cursor_color="marble:onyx"|"marble:pearl"`).
 *
 * "Engaged" is reproduced by actually dispatching an ACTION_DOWN at the
 * shape's centre and leaving it down (no ACTION_UP) rather than poking a
 * private field — [NativeTrackpad.handleDown] is what flips `engaged`/
 * kicks off the bloom fade-in in the real gesture path, so this exercises
 * the same code a real touch would. [NativeTrackpad.bloomFadeMs] is forced to
 * 0 below so that fade settles to its endpoint synchronously — see that
 * field's own doc for why a real (frame-driven) fade can't be captured by
 * this harness's single, immediate `view.draw(canvas)` call.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, exactly like
 * [SkinParityRenderTest] and [NativeKeyboardViewRenderTest] — see
 * [SkinParityRenderTest]'s own doc for why.
 *
 * OUTPUT PATH: mirrors [SkinParityRenderTest.OUTPUT_DIR]'s own reasoning —
 * top-level `build/` is not git-ignored, so this writes under the scratchpad.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeTrackpadRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/trackpad"
        private const val SIDE_PX = 124
    }

    private fun freshPrefs(): SharedPreferences {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    /** [fx]/[fy] — the touch point as a fraction (0..1) of the view's own
     *  box, default dead-centre. Matches [scripts/trackpad_ref.mjs]'s own
     *  `bloom:{fx,fy}` pad-local fraction on its off-centre bloom stems —
     *  both sides feed the SAME fraction through their own
     *  fraction-to-touch-point math ([NativeTrackpad.updateBloom] here,
     *  `bloom(cx,cy)` re-expressed against `.padbloom`'s own rect there),
     *  so an off-centre finger lands on the same relative spot in both
     *  renders even though the JS side's bloom target is a full-keyboard
     *  overlay with different absolute geometry. */
    private fun render(
        stem: String,
        engage: Boolean,
        outDir: File,
        fx: Float = 0.5f,
        fy: Float = 0.5f,
        configure: (SharedPreferences) -> Unit
    ) {
        val prefs = freshPrefs()
        configure(prefs)
        val context = RuntimeEnvironment.getApplication()
        val view = NativeTrackpad(context)
        // See NativeTrackpad.bloomFadeMs's own doc — settles the bloom fade
        // synchronously so the single view.draw(canvas) below captures the
        // fully-bloomed state rather than frame zero of a 140ms fade.
        view.bloomFadeMs = 0L
        view.applyPrefs(prefs)

        val spec = View.MeasureSpec.makeMeasureSpec(SIDE_PX, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        if (engage) {
            // A real ACTION_DOWN at the given fraction of the view (default
            // centre), left down (no ACTION_UP) — drives handleDown's own
            // engaged=true + the (synchronously-settled) bloom fade-in,
            // exactly like a finger actually resting on the pad/orb.
            val now = SystemClock.uptimeMillis()
            val cx = view.measuredWidth * fx
            val cy = view.measuredHeight * fy
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0)
            try {
                view.dispatchTouchEvent(down)
            } finally {
                down.recycle()
            }
        }

        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    /** item9 — [NativeJoystick] has no gesture/prefs plumbing of its own to
     *  drive through [NativeTrackpad.applyPrefs]; it's a bare View configured
     *  directly via [NativeJoystick.setStyle]. Idle/centred state only (no
     *  deflection) — matches [trackpad_ref.mjs]'s own joystick states, which
     *  are likewise captured with no simulated drag. */
    private fun renderJoystick(stem: String, joyStyle: String, outDir: File) {
        val context = RuntimeEnvironment.getApplication()
        val view = NativeJoystick(context)
        view.setStyle(joyStyle)

        val spec = View.MeasureSpec.makeMeasureSpec(SIDE_PX, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render trackpad states for skin parity`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        render("pad_default", engage = false, outDir) { p ->
            p.edit().putString("port_cursor", "pad").apply()
        }
        render("pad_engaged", engage = true, outDir) { p ->
            p.edit().putString("port_cursor", "pad").apply()
        }
        render("pad_holo_discreet", engage = false, outDir) { p ->
            p.edit().putString("port_cursor", "pad")
                .putString("key_style", "holo")
                .putBoolean("holo_tpad_discreet", true)
                .apply()
        }
        render("pad_holo_discreet_engaged", engage = true, outDir) { p ->
            p.edit().putString("port_cursor", "pad")
                .putString("key_style", "holo")
                .putBoolean("holo_tpad_discreet", true)
                .apply()
        }
        // trackpad-bloom-modes — the two `pad_bloom` scopes, both engaged so
        // the finger-following dot-grid actually paints. "keyboard" (the
        // default) must show the plain 15px dot-only `.padbloom` look (NOT
        // the gridlined one `pad_engaged` above happened to always render
        // before this fix); "pad" ("Gridlined Pad") keeps the denser 9px
        // dot+hairline grid. Neither case can show the real `.cporbpad.
        // padmode.engaged{transform:scale(3.2)}` pop-out itself — this
        // harness calls `view.draw(canvas)` directly on a parentless view,
        // which bypasses a View's own scaleX/scaleY (only a PARENT's
        // drawChild() applies that matrix) — see
        // [NativeTrackpadBloomModeTest] for the property-level assertions
        // that DO cover the scale-up.
        render("pad_bloom_keyboard_engaged", engage = true, outDir) { p ->
            p.edit().putString("port_cursor", "pad").putString("pad_bloom", "keyboard").apply()
        }
        // Off-centre finger point, same 'keyboard' scope — scripts/trackpad_ref.mjs's
        // own `pad_bloom_keyboard_engaged_offcenter` uses the same {fx:0.22,fy:0.28}.
        render("pad_bloom_keyboard_engaged_offcenter", engage = true, outDir, fx = 0.22f, fy = 0.28f) { p ->
            p.edit().putString("port_cursor", "pad").putString("pad_bloom", "keyboard").apply()
        }
        // Discreet-holo pad, 'keyboard' scope, centre + off-centre — the holo
        // chrome only changes the pad's own surface paint ([discreetHolo] in
        // NativeTrackpad), not the bloom draw itself, but the harness checks
        // it explicitly since it's a distinct combination a user can pick.
        render("pad_holo_bloom_keyboard_engaged", engage = true, outDir) { p ->
            p.edit().putString("port_cursor", "pad").putString("pad_bloom", "keyboard")
                .putString("key_style", "holo").putBoolean("holo_tpad_discreet", true).apply()
        }
        render("pad_holo_bloom_keyboard_engaged_offcenter", engage = true, outDir, fx = 0.22f, fy = 0.28f) { p ->
            p.edit().putString("port_cursor", "pad").putString("pad_bloom", "keyboard")
                .putString("key_style", "holo").putBoolean("holo_tpad_discreet", true).apply()
        }
        render("pad_bloom_pad_engaged", engage = true, outDir) { p ->
            p.edit().putString("port_cursor", "pad").putString("pad_bloom", "pad").apply()
        }
        render("orb_default", engage = false, outDir) { p ->
            p.edit().putString("port_cursor", "orb").apply()
        }
        render("orb_onyx", engage = false, outDir) { p ->
            p.edit().putString("port_cursor", "orb").putString("cursor_color", "marble:onyx").apply()
        }
        render("orb_pearl", engage = false, outDir) { p ->
            p.edit().putString("port_cursor", "orb").putString("cursor_color", "marble:pearl").apply()
        }

        // item9 — the six selectable joy_style skins (SettingsActivity's
        // joyStyleScroller / JoystickSkins), idle/centred.
        renderJoystick("joystick_analog", "analog", outDir)
        renderJoystick("joystick_metal_amber", "metal_amber", outDir)
        renderJoystick("joystick_metal_green", "metal_green", outDir)
        renderJoystick("joystick_reactor", "reactor", outDir)
        renderJoystick("joystick_halo", "halo", outDir)
        renderJoystick("joystick_chrome", "chrome", outDir)
    }

    // ── R8-9 — pad_shape corner radius ──────────────────────────────────
    // Not gated behind -Dskinparity: an always-on regression check that
    // "boxy" actually reads square-ish and "rounded" doesn't, without a
    // human eyeballing a dumped PNG. At this class's own
    // w1637dp-h3000dp-mdpi qualifiers (density 1.0, so dp()==px()), a
    // corner pixel 2px in from each edge sits outside dp(14f)'s (rounded)
    // quarter-circle arc (distance from the corner's own centre ≈16.97 >
    // 14, so [NativeTrackpad.drawPad]'s clipPath never paints it — the
    // pixel stays the bitmap's initial transparent) but inside dp(4f)'s
    // (boxy, distance ≈2.83 < 4, so it's inside the clip and gets the pad's
    // fill colour).

    private fun cornerPixelAlpha(shape: String): Int {
        val prefs = freshPrefs()
        prefs.edit().putString("port_cursor", "pad").putString("pad_shape", shape).apply()
        val context = RuntimeEnvironment.getApplication()
        val view = NativeTrackpad(context)
        view.applyPrefs(prefs)
        val spec = View.MeasureSpec.makeMeasureSpec(SIDE_PX, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val r = view.padRectForTest
        return Color.alpha(bmp.getPixel((r.left + 2).toInt(), (r.top + 2).toInt()))
    }

    @Test
    fun `pad_shape rounded leaves the corner pixel unpainted`() {
        assertEquals(0, cornerPixelAlpha("rounded"))
    }

    @Test
    fun `pad_shape boxy paints the corner pixel with the pad fill`() {
        assertTrue(cornerPixelAlpha("boxy") > 0)
    }
}
