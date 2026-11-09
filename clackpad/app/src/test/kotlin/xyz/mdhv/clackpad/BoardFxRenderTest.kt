package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * FX PARITY — the same 15 states [scripts/fx_ref.mjs] captures from the real
 * `keyboard.html` (chin dot-matrix modes, key-light effects, space-bar
 * animations), rendered through the ACTUAL [NativeKeyboardView] (not
 * [ChinDotMatrix]/[KeyLightFx]/[SpaceBarFx] in isolation) so the integration —
 * prefs → `applyPrefs` → the fx classes' `configure()` → [onDraw]'s draw order —
 * is what gets checked, exactly like [NativeKeyboardViewRenderTest] does for
 * the base skin. See `scripts/fx_ref.mjs`'s own header for the reference side.
 *
 * DETERMINISTIC TIME: the fx classes' one-shot presses stamp
 * [SystemClock.uptimeMillis] internally ([KeyLightFx.onKeyDown],
 * [SpaceBarFx.onPress]) and [NativeKeyboardView.onDraw] reads [BoardClock.nowMs] —
 * Robolectric's shadow clock does not auto-advance between plain statements in
 * one test method (no Looper is idled here), so reading
 * [SystemClock.uptimeMillis] right after a simulated press and adding a fixed
 * delta reliably reproduces "N ms after the press" without a real Choreographer
 * frame ever firing. [NativeKeyboardView.setNowMsForTest] feeds that value
 * straight to `onDraw`.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same convention as
 * [NativeKeyboardViewRenderTest] (see its own doc for why).
 *
 * OUTPUT: `scratchpad/skin-parity/fx/native/<name>.png`, matching
 * `scratchpad/skin-parity/fx/ref/<name>.png`'s filenames 1:1 so the two
 * directories can be paired up side by side.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardFxRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/fx/native"
        private const val BOARD_WIDTH_PX = 1637
    }

    private fun baseView(extra: (android.content.SharedPreferences.Editor) -> Unit = {}): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", "soft")
            .putString("glow_color", "#8E7BFF")
        extra(editor)
        editor.apply()

        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        return view
    }

    /** Populates [NativeKeyboardView.geometry]/`keys`/`scale` (all only computed
     *  once real width/height are known — see `relayout()`'s `width > 0` guard) —
     *  MUST run before any `*ForTest` geometry accessor or [drawBitmap]. */
    private fun measureAndLayout(view: NativeKeyboardView) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(BOARD_WIDTH_PX, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun drawBitmap(view: NativeKeyboardView): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    private fun save(bmp: Bitmap, fileName: String) {
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    private fun crop(bmp: Bitmap, r: RectF): Bitmap {
        val left = r.left.toInt().coerceIn(0, bmp.width)
        val top = r.top.toInt().coerceIn(0, bmp.height)
        val right = r.right.toInt().coerceIn(left, bmp.width)
        val bottom = r.bottom.toInt().coerceIn(top, bmp.height)
        val w = (right - left).coerceAtLeast(1)
        val h = (bottom - top).coerceAtLeast(1)
        return Bitmap.createBitmap(bmp, left, top, w, h)
    }

    // ── chin dot-matrix (chin_on, chin_h 64) ────────────────────────────────

    private fun renderChin(mode: String, fileName: String, setup: (NativeKeyboardView) -> Unit = {}) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val view = baseView { e ->
            e.putBoolean("chin_on", true).putInt("chin_h", 64).putString("chin_mode", mode).putString("chin_text", "")
        }
        measureAndLayout(view)
        // Throwaway render: sizes ChinDotMatrix's internal per-mode state (the
        // meter's column array in particular) BEFORE any pings/typing below, the
        // same way the reference's first requestAnimationFrame does before the
        // dispatched touch presses land — see fx_ref.mjs's own `chin_meter` note.
        drawBitmap(view)
        setup(view)
        view.setNowMsForTest(600L)
        save(crop(drawBitmap(view), view.chinRectPxForTest()!!), fileName)
    }

    @Test
    fun `chin text mode`() = renderChin("text", "chin_text.png")

    @Test
    fun `chin marquee mode`() = renderChin("marquee", "chin_marquee.png")

    @Test
    fun `chin clock mode`() = renderChin("clock", "chin_clock.png")

    @Test
    fun `chin word mode`() = renderChin("word", "chin_word.png") { view -> view.setWordForTest("hi", "") }

    @Test
    fun `chin meter mode`() = renderChin("meter", "chin_meter.png") { view ->
        repeat(6) { view.simulateKeyPressForTest(RectF(0f, 0f, 10f, 10f)) }
    }

    @Test
    fun `chin eq mode`() = renderChin("eq", "chin_eq.png")

    // ── key-light effects ───────────────────────────────────────────────────

    private fun renderKeyLight(effect: String, fileName: String, nowMs: Long, press: Boolean = false) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val view = baseView { e -> e.putString("key_light_effect", effect) }
        measureAndLayout(view)
        if (press) {
            val rect = view.letterKeyRectForTest('F')!!
            view.simulateKeyPressForTest(rect)
            val t0 = SystemClock.uptimeMillis()
            view.setNowMsForTest(t0 + nowMs)
        } else {
            view.setNowMsForTest(nowMs)
        }
        save(drawBitmap(view), fileName)
    }

    @Test
    fun `key light gradient`() = renderKeyLight("gradient", "keylight_gradient.png", 0L)

    // NOWMS==0: the reference's own capture landed at an effectively uncontrolled
    // (large, arbitrary) elapsed animation time — 14 sequential captures each with
    // real async waits precede it in fx_ref.mjs, so its hue is essentially a random
    // sample of the 360° cycle, not a deliberate phase. Comparing at t=0 (no hue
    // rotation yet) checks the thing that IS meaningful to compare: the gradient's
    // band SHAPE/geometry and the base colour, not a phase this harness can't pin
    // to the reference's own. [KeyLightFxMathTest] separately pins the rotation
    // math itself (`swirlHueDeg(2500)==180`) deterministically.
    @Test
    fun `key light swirl at t=0 (base colour, no hue rotation yet)`() = renderKeyLight("swirl", "keylight_swirl.png", 0L)

    @Test
    fun `key light breathing at half period (peak brightness)`() = renderKeyLight("breathing", "keylight_breathing.png", 1700L)

    @Test
    fun `key light splash 200ms after press`() = renderKeyLight("splash", "keylight_splash_200ms.png", 200L, press = true)

    // ── space-bar animations ────────────────────────────────────────────────

    private fun renderSpace(anim: String, fileName: String, nowMs: Long, press: Boolean = false) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val view = baseView { e -> e.putString("space_anim", anim) }
        measureAndLayout(view)
        if (press) {
            val rect = view.spaceKeyRectForTest()!!
            view.simulateSpacePressForTest(rect)
            val t0 = SystemClock.uptimeMillis()
            view.setNowMsForTest(t0 + nowMs)
        } else {
            view.setNowMsForTest(nowMs)
        }
        save(crop(drawBitmap(view), view.spaceKeyRectPxForTest()!!), fileName)
    }

    @Test
    fun `space glow at half period (peak halo)`() = renderSpace("glow", "space_glow.png", 1700L)

    @Test
    fun `space pulse at the 33 percent keyframe (pink)`() = renderSpace("pulse", "space_pulse.png", 660L)

    @Test
    fun `space fire mid-cycle`() = renderSpace("fire", "space_fire.png", 500L)

    @Test
    fun `space burst 200ms after press`() = renderSpace("burst", "space_burst_200ms.png", 200L, press = true)

    @Test
    fun `space scene 200ms after press`() = renderSpace("scene", "space_scene_200ms.png", 200L, press = true)
}
