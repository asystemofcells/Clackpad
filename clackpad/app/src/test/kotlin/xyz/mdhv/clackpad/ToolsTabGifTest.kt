package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R5-9/10 ("GIFs section messed up; empty-state illustration not visible")
 * regression coverage for [GifTabView]'s empty state (`.cpempty`, keyboard.html
 * ~1760-1763 / `renderMediaEmpty`, ~12150-12161): the tab used to draw a flat,
 * near-invisible `rgba(255,255,255,.12)` disc in place of the bundled
 * `img/empty_bowl.jpg` illustration (see [GifTabView]'s own
 * `ensureEmptyBowlLoading` doc for the full history) — this pins (a) the real
 * asset actually decodes at its real size, (b) drawing it produces visibly
 * more on-screen content than the old placeholder-only fallback, and (c) the
 * resulting [image, message] column is vertically centred in the tab body
 * using the REAL measured heights (not a single-line-height guess that threw
 * a 2-line wrapped message off-centre).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabGifTest {

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = false, // no local GIFs + online off -> empty state
        )
    }

    private class FakeEnv(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun buildEmptyStateView(): GifTabView {
        val host = fakeHost()
        val context = RuntimeEnvironment.getApplication()
        return GifTabView(context, host, FakeEnv(host))
    }

    private fun renderTo(view: View, w: Int, h: Int): Bitmap {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // GifTabView itself never paints a background (NativeToolsPanel does
        // that once for the whole panel — `.cpclip{background:#000}`, see
        // NativeToolsPanel.onDraw's own "pure black" comment) — a bare
        // ARGB_8888 bitmap defaults every pixel to fully TRANSPARENT
        // (0x00000000), not opaque black, so painting it here first matches
        // what this view actually draws onto on a real device and keeps
        // "untouched" pixels from masquerading as "lit content" below.
        canvas.drawColor(Color.BLACK)
        view.draw(canvas)
        return bmp
    }

    @Test
    fun `the bundled empty_bowl asset decodes at its real 640x714 size`() {
        val view = buildEmptyStateView()
        val bmp = view.loadEmptyBowlSyncForTest()

        requireNotNull(bmp) { "expected assets/img/empty_bowl.jpg to decode" }
        assertEquals(640, bmp.width)
        assertEquals(714, bmp.height)
        assertTrue(view.emptyBowlBitmapForTest() === bmp)
    }

    @Test
    fun `drawing the empty state with the real illustration loaded is visibly brighter than the placeholder-only fallback`() {
        // Same tab, same fake data, same geometry — the ONLY difference is
        // whether the illustration decode has landed yet (frozen at "not
        // yet" here rather than letting the real background Thread race a
        // unit test — see freezeEmptyBowlAsNotYetLoadedForTest's own doc).
        // Sampled strictly within the illustration's OWN rect
        // ([emptyStateImageRectForTest]) rather than the whole canvas — the
        // message text below it is identical (and much brighter than either
        // the photo or the disc) in both renders, so counting/"brightest
        // pixel"-ing the whole frame would mostly measure that unchanged
        // text, not this fix.
        //
        // "Visible" is measured as PEAK BRIGHTNESS, not lit-pixel COUNT: the
        // pre-fix placeholder disc uniformly fills its whole circular area
        // (a dim rgba(255,255,255,.12) blend over black, peaking at RGB
        // ~30), while the real bowl illustration is mostly a near-black
        // background around a bright grey bowl silhouette (see
        // assets/img/empty_bowl.jpg) — sparser in raw pixel coverage, but
        // its brightest pixels are much closer to white. A pixel COUNT
        // metric can therefore go the WRONG way (a uniformly-dim disc
        // "covering" more area than a photo's bright-but-sparse subject);
        // peak brightness directly captures "is anything here actually
        // visible", which is what the user report is about.
        val g = PortraitLayout.compute(PortraitGeometryInput())

        val placeholderView = buildEmptyStateView()
        placeholderView.freezeEmptyBowlAsNotYetLoadedForTest()
        val placeholderBmp = renderTo(placeholderView, g.kbw, g.kbh)
        val placeholderRect = placeholderView.emptyStateImageRectForTest()

        val realView = buildEmptyStateView()
        realView.loadEmptyBowlSyncForTest()
        val realBmp = renderTo(realView, g.kbw, g.kbh)
        val realRect = realView.emptyStateImageRectForTest()

        fun peakBrightness(bmp: Bitmap, rect: android.graphics.RectF): Int {
            var peak = 0
            val left = rect.left.toInt().coerceIn(0, bmp.width - 1)
            val right = rect.right.toInt().coerceIn(0, bmp.width - 1)
            val top = rect.top.toInt().coerceIn(0, bmp.height - 1)
            val bottom = rect.bottom.toInt().coerceIn(0, bmp.height - 1)
            for (y in top..bottom) {
                for (x in left..right) {
                    val p = bmp.getPixel(x, y)
                    val brightness = maxOf(Color.red(p), Color.green(p), Color.blue(p))
                    if (brightness > peak) peak = brightness
                }
            }
            return peak
        }

        val placeholderPeak = peakBrightness(placeholderBmp, placeholderRect)
        val realPeak = peakBrightness(realBmp, realRect)
        assertTrue(
            "expected the real illustration (peak brightness $realPeak) to be far more visible than " +
                "the near-invisible placeholder disc (peak brightness $placeholderPeak)",
            realPeak > placeholderPeak * 2,
        )
    }

    @Test
    fun `the illustration+message column is vertically centred in the tab body using real measured heights`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val view = buildEmptyStateView()
        view.loadEmptyBowlSyncForTest()
        val bmp = renderTo(view, g.kbw, g.kbh)

        var minY = -1
        var maxY = -1
        for (y in 0 until bmp.height) {
            var rowLit = false
            var x = 0
            while (x < bmp.width && !rowLit) {
                if (bmp.getPixel(x, y) != Color.BLACK) rowLit = true
                x += 3
            }
            if (rowLit) {
                if (minY < 0) minY = y
                maxY = y
            }
        }

        assertTrue("expected the empty state to draw SOME content", minY >= 0)
        val contentMidY = (minY + maxY) / 2f
        val bodyMidY = bmp.height / 2f
        // Generous tolerance — StaticLayout/font-metrics line heights aren't
        // pixel-exact, and this is a regression guard against gross
        // off-centring (the pre-fix single-line-height approximation), not a
        // pixel-perfect layout assertion.
        val tolerance = bmp.height * 0.12f
        assertTrue(
            "expected the empty-state content (rows $minY..$maxY, mid=$contentMidY) to be " +
                "roughly vertically centred in the tab body (mid=$bodyMidY, tolerance=$tolerance)",
            abs(contentMidY - bodyMidY) <= tolerance,
        )
    }
}
