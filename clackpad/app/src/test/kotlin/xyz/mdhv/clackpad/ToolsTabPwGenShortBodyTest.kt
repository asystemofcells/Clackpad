package xyz.mdhv.clackpad

import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Generator tab on a SHORT body — the landscape board's, 455 du tall against the ~650 du its
 * stack of fixed-height pieces (four 144 du side buttons, the dial, the preview, the strength label
 * and slider) was laid out for. It used to push the right column's Use button and the left column's
 * Symbols toggle below the tab's bottom edge and print the strength label over the generated text;
 * the tab now draws everything at the scale that fits ([PwGenTabView]'s own `scale` doc).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabPwGenShortBodyTest {

    private val pasted = mutableListOf<String>()

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) { pasted.add(text) }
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
        override fun typeKey(ch: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override val proUnlocked: Boolean = true
        override fun translateTargetLabel(): String = "Spanish"
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private fun env(scale: Float): ToolsTabEnv = object : ToolsTabEnv {
        override val host: ToolsHost get() = fakeHost()
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = scale
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun tabAt(widthPx: Int, heightPx: Int, scale: Float): PwGenTabView {
        val v = PwGenTabView(RuntimeEnvironment.getApplication(), fakeHost(), env(scale))
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, widthPx, heightPx)
        return v
    }

    private fun tap(v: View, x: Float, y: Float) {
        v.dispatchTouchEvent(MotionEvent.obtain(1, 1, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(1, 60, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `on the landscape body the Use button is on the tab and inserts the password`() {
        pasted.clear()
        // 2688 px wide (scale 0.84), a body 455 du tall = 382 px: the landscape board beside its side column
        val w = 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f)
        val h = Math.round(455 * 0.84f)
        val v = tabAt(w, h, 0.84f)
        val fit = minOf(0.84f, h / 650f)
        assertTrue("the fit scale is below the panel's", fit < 0.84f)
        // Use = the right column's 4th button: x centre = width - 26 - 80 du, y centre = 16 + 3 x 158 + 72 du
        tap(v, w - (26f + 80f) * fit, (16f + 3 * 158f + 72f) * fit)
        assertEquals("Use inserted the generated password once", 1, pasted.size)
        assertTrue(pasted[0].isNotEmpty())
        assertTrue("and the whole button was on the tab", (16f + 3 * 158f + 144f) * fit <= h + 0.5f)
    }

    @Test
    fun `a body as tall as the layout is drawn at the panel's own scale`() {
        pasted.clear()
        // 1637 du wide x 900 du tall at scale 1 (a portrait body): nothing shrinks, Use sits where it always did
        val v = tabAt(1637, 900, 1f)
        tap(v, 1637 - (26f + 80f), 16f + 3 * 158f + 72f)
        assertEquals(1, pasted.size)
    }

    // ── legible type on the shrunk layout ────────────────────────────────

    /** The review: the shrunk Generator printed its side-button labels at 5.3 dp and the Password /
     *  Username chips at 2.9 dp. The labels are held up to 6.5 dp while the boxes keep their shrunk size;
     *  the chips are now a symbol toggle ([ToolsTabPwGenKindToggleTest]) with no title. */
    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `the shrunk layout holds its labels to a legible size`() {
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val w = 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f)
        val h = Math.round(455 * 0.84f)
        val (stack, strength) = tabAt(w, h, 0.84f).typeSizesForTest()
        val fit = minOf(0.84f, h / 650f)
        assertTrue("shrunk below the panel's scale", fit < 0.84f)
        // what they were: 27 / 28 du at the fit scale -> 5.3 / 5.5 dp
        assertTrue("side labels ${stack / density} dp", stack / density >= 6.5f - 0.01f)
        assertTrue("generated text ${strength / density} dp", strength / density >= 6.5f - 0.01f)
        assertTrue("held UP from the plain fit size", stack > 27f * fit)
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `the longest side label is narrowed to fit its button, never below the plain size`() {
        val w = 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f)
        val h = Math.round(455 * 0.84f)
        val v = tabAt(w, h, 0.84f)
        val fit = minOf(0.84f, h / 650f)
        val (px, textW) = v.sideLabelForTest("Recapture text")
        val maxW = v.sideButtonWidthForTest() - 2 * 8f * fit
        assertTrue("fits: ${textW}px of $maxW", textW <= maxW + 0.5f || px <= 27f * fit + 0.01f)
        assertTrue("never under the plain size: $px", px >= 27f * fit - 0.01f)
        // a short label keeps the full held-up size
        assertEquals(11f * RuntimeEnvironment.getApplication().resources.displayMetrics.density, v.sideLabelForTest("ABC").first, 0.01f)
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `a body as tall as the layout keeps the design's own type sizes`() {
        val v = tabAt(1637, 900, 1f)
        val (stack, strength) = v.typeSizesForTest()
        assertEquals(ToolsType.LABEL, stack, 0.001f)
        assertEquals(ToolsType.BODY, strength, 0.001f)
    }

    // ── a long generated text stays in its box ────────────────────────────

    /** Round 23: the toggle alone heads the tab. No drawn run says "Generator" (the heading is spoken, not drawn). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `no heading text is drawn on any board, only spoken`() {
        for ((name, w, h, scale) in listOf(
            Quad("portrait 1215", 1215, 480, 1215f / 1637f, 2),
            Quad("landscape", 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f), Math.round(455 * 0.84f), 0.84f, 1),
        )) {
            val v = tabAt(w, h, scale)
            val drawn = TextCensus.of(v).runs.map { it.text }
            assertTrue("$name: drawn text $drawn", drawn.none { it.contains("Generator", ignoreCase = true) })
            assertEquals("$name: spoken", "Password Generator", v.headingForTest())
        }
    }

    /** What the Generator drew in the preview box: the runs whose middle is in the box's band and which touch it. */
    private fun previewRuns(v: PwGenTabView): List<TextCensus.Run> {
        val box = v.previewRectForTest()
        return TextCensus.of(v).runs.filter { r ->
            val mid = (r.top + r.y) / 2f
            mid >= box.top && mid <= box.bottom && r.right >= box.left && r.left <= box.right
        }
    }

    /** The review: the two-line preview fed a CENTER-aligned paint to a centred layout, which centres twice: every
     *  password past ~37 characters drew half its width to the left, off the box and over the "123" button. */
    private fun assertPreviewInsideBox(label: String, v: PwGenTabView) {
        val box = v.previewRectForTest()
        val text = v.currentTextForTest()
        val runs = previewRuns(v)
        assertTrue("$label: nothing drawn in the preview box", runs.isNotEmpty())
        for (r in runs) {
            assertTrue("$label: \"${r.text}\" x ${r.left}..${r.right} leaves the box ${box.left}..${box.right}", r.left >= box.left - 1.5f && r.right <= box.right + 1.5f)
            assertTrue("$label: \"${r.text}\" y ${r.top}..${r.y} leaves the box ${box.top}..${box.bottom}", r.top >= box.top - 1.5f && r.y <= box.bottom + 1.5f)
        }
        // nothing lost to a wrap or a cut: the lines are the text (a wrap may swallow a space)
        assertEquals("$label: the lines drawn are not the whole text", text.filterNot { it.isWhitespace() }, runs.sortedWith(compareBy({ it.y }, { it.x })).joinToString("") { it.text }.filterNot { it.isWhitespace() })
        assertTrue("$label: ${runs.size} lines", runs.size <= 2)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a 64 character password wraps to two lines inside the preview box, on every board`() {
        for ((name, w, h, scale, lines) in listOf(
            Quad("portrait 1215", 1215, 480, 1215f / 1637f, 2),
            Quad("scale 1", 1637, 900, 1f, 2),
            // the landscape board is wide enough for one line (the preview sits in the middle of 2688 px): it only has to stay inside
            Quad("landscape", 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f), Math.round(455 * 0.84f), 0.84f, 1),
        )) {
            val v = tabAt(w, h, scale)
            v.sliderToForTest(1f)
            assertEquals("$name: the slider's far end is 64 characters", 64, v.currentTextForTest().length)
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            assertPreviewInsideBox("$name, 64 chars", v)
            assertEquals("$name: lines", lines, previewRuns(v).size)
            // 12 sp (49 du) is the least the generated text is set at while it is up to 64 characters: two balanced lines hold it
            if (lines == 2) for (r in previewRuns(v)) assertTrue("$name: \"${r.text}\" is ${r.sizePx} px, under 49 du = ${49f * scale} px", r.sizePx >= 49f * scale - 0.6f)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `an eight word passphrase and a 12 digit PIN stay inside the preview box`() {
        val v = tabAt(1215, 480, 1215f / 1637f)
        v.setModeForTest(PwMode.PASSPHRASE)
        v.sliderToForTest(1f)
        assertPreviewInsideBox("8 words: ${v.currentTextForTest()}", v)
        for (r in previewRuns(v)) assertTrue("8 words: \"${r.text}\" is ${r.sizePx} px", r.sizePx >= 49f * (1215f / 1637f) - 0.6f)
        // a passphrase breaks after a separator, never mid-word
        val lines = v.previewLinesForTest()
        assertTrue("8 words on two lines: $lines", lines != null && lines.size == 2 && (lines[0].endsWith("-") || lines[0].endsWith(" ")))
        v.setModeForTest(PwMode.PIN)
        v.sliderToForTest(1f)
        assertPreviewInsideBox("PIN", v)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the preview fit is computed once per text, not on every draw`() {
        val v = tabAt(1215, 480, 1215f / 1637f)
        v.sliderToForTest(1f)
        val bmp = android.graphics.Bitmap.createBitmap(1215, 480, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        val first = v.previewFitIdentityForTest()
        repeat(5) { v.draw(android.graphics.Canvas(bmp)) }
        assertTrue("the same fit object is reused while the text, box and size do not change", first != null && first === v.previewFitIdentityForTest())
        v.sliderToForTest(0.2f)
        v.draw(android.graphics.Canvas(bmp))
        assertTrue("a new text refits", first !== v.previewFitIdentityForTest())
    }

    private data class Quad(val name: String, val w: Int, val h: Int, val scale: Float, val lines: Int)
}
