package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Interaction coverage for [AiTabView] — [ToolsTabAiRenderTest] covers
 * pixel/screenshot parity (gated, `-Dskinparity=1`, so it does not run in a
 * normal `testDebugUnitTest` pass); this class drives real touch events
 * through [AiTabView.onTouchEvent]/[AiTabView.onAiRewrite] and asserts on
 * the resulting [ToolsHost] side effects, using the `internal` seams
 * [AiTabView] exposes for exactly this purpose (see that class's doc on
 * [ToolsTabMacro]'s identical convention for why).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolsTabAiTest {

    private class FakeHost(
        var privateMode: Boolean = false,
        override var proUnlocked: Boolean = true,
        var aiAvailable: Boolean = true,
        var contextText: String = "The quick brown fox jumps over the lazy dog.",
        var learnedWordsJson: String = "{}",
    ) : ToolsHost {
        val calls = mutableListOf<String>()
        override fun commitText(text: String) { calls += "commitText($text)" }
        override fun commitPastedText(text: String) { calls += "commitPastedText($text)" }
        override fun vibrate(type: String) { calls += "vibrate($type)" }
        override fun openSettings() {}
        override fun openSettingsSection(section: String) { calls += "openSettingsSection($section)" }
        override fun openProSettings(feature: String) { calls += "openProSettings($feature)" }
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String { calls += "textBeforeCursor($n)"; return contextText }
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
        override fun aiSupported(): Boolean = aiAvailable
        override fun aiRewrite(text: String, tone: String) { calls += "aiRewrite($text,$tone)" }
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) { calls += "translateText($text)" }
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = learnedWordsJson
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
        override fun deleteBack() { calls += "deleteBack()" }
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = "Spanish"
        override val capabilities: ToolsCapabilities
            get() = ToolsCapabilities(
                canRecover = true, canFloat = true, privateMode = privateMode,
                aiAvailable = aiAvailable, onlineGifAllowed = true,
            )
    }

    private class FakeEnv(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private val W = 1637
    private val H = 900

    private fun newView(host: FakeHost): AiTabView {
        val view = AiTabView(RuntimeEnvironment.getApplication(), host, FakeEnv(host))
        view.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, W, H)
        return view
    }

    private fun tap(view: AiTabView, x: Float, y: Float) {
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle(); up.recycle()
    }

    @Test
    fun `Private Mode shows no cards and every tap is a no-op`() {
        val host = FakeHost(privateMode = true)
        val view = newView(host)
        assertTrue(view.resolveContent(H.toFloat()) is AiTabView.Content.Private)
        tap(view, 200f, 200f)
        assertTrue(host.calls.isEmpty())
    }

    @Test
    fun `non-Pro users get the five tone cards, locked, with a Pro hint under them`() {
        val host = FakeHost(proUnlocked = false)
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        assertTrue(content.locked)
        assertTrue("hint strip should fit at this height", content.hintH > 0f)
        assertEquals(H.toFloat(), content.translateRowH + content.toneRowH, 0.01f)
        assertEqualCardHeights(content)
    }

    /** Pro's even split, applied to the cards: the Translate card and the
     *  tone cards come out equally tall, the hint strip on top of the tone
     *  row's share. */
    private fun assertEqualCardHeights(c: AiTabView.Content.Cards) {
        val pads = AiCardMath.ROW_PAD_TOP + AiCardMath.ROW_PAD_BOTTOM
        assertEquals(c.translateRowH - pads, c.toneRowH - c.hintH - pads, 0.01f)
    }

    @Test
    fun `a tall body (vertical nav) keeps the free cards level with Translate, not tall portrait tiles`() {
        val view = newView(FakeHost(proUnlocked = false))
        val content = view.resolveContent(864f) as AiTabView.Content.Cards
        assertTrue(content.hintH > 0f)
        assertEqualCardHeights(content)
        // Tone cards scroll at their 340-unit basis; they stay roughly square.
        val cardH = content.toneRowH - content.hintH - AiCardMath.ROW_PAD_TOP - AiCardMath.ROW_PAD_BOTTOM
        assertTrue("cardH=$cardH", cardH < AiCardMath.CARD_BASIS * 1.1f)
    }

    @Test
    fun `the Compact key size keeps the Pro hint, and Translate still holds its label`() {
        // key_h 0.9's tab body at phone width.
        val view = newView(FakeHost(proUnlocked = false))
        val content = view.resolveContent(551f) as AiTabView.Content.Cards
        assertTrue("hint dropped at Compact: $content", content.hintH > 0f)
        assertEqualCardHeights(content)
        // icon + the narrowest icon/label gap + Roboto's ~62-unit label line.
        val cardH = content.translateRowH - AiCardMath.ROW_PAD_TOP - AiCardMath.ROW_PAD_BOTTOM
        assertTrue("cardH=$cardH", cardH >= 98f + 16f + 62f + 2 * 10f)
    }

    @Test
    fun `a short body drops the Pro hint rather than squeezing the locked cards`() {
        val view = newView(FakeHost(proUnlocked = false))
        val content = view.resolveContent(500f) as AiTabView.Content.Cards
        assertTrue(content.locked)
        assertEquals(0f, content.hintH, 0f)
        assertEquals(250f, content.translateRowH, 0.01f)
    }

    @Test
    fun `non-Pro tone cards show even with no AI model available`() {
        val host = FakeHost(proUnlocked = false, aiAvailable = false)
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        assertTrue(content.locked)
    }

    @Test
    fun `tapping any locked tone card opens the Pro settings and never fires the tone`() {
        for (tone in listOf("rephrase", "shorten", "formal", "casual", "grammar")) {
            val host = FakeHost(proUnlocked = false)
            val view = newView(host)
            val (cx, cy) = toneCardCenterFor(view, host, tone)
            tap(view, cx, cy)
            assertEquals("tone=$tone", listOf("openProSettings(AI rewriting)"), host.calls)
        }
    }

    @Test
    fun `tapping the Pro hint under the locked cards opens the Pro settings`() {
        val host = FakeHost(proUnlocked = false)
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        assertTrue(content.hintH > 0f)
        // Blank strip beside the centred hint is inert.
        tap(view, 40f, H - AiCardMath.ROW_PAD_BOTTOM / 2f)
        assertTrue(host.calls.isEmpty())
        tap(view, W / 2f, H - AiCardMath.ROW_PAD_BOTTOM / 2f)
        assertEquals(listOf("openProSettings(AI rewriting)"), host.calls)
    }

    @Test
    fun `Pro layout is unchanged — even split, unlocked, no hint`() {
        val host = FakeHost(proUnlocked = true)
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        assertFalse(content.locked)
        assertEquals(0f, content.hintH, 0f)
        assertEquals(H / 2f, content.translateRowH, 0.01f)
        assertEquals(H / 2f, content.toneRowH, 0.01f)
    }

    @Test
    fun `scrolling the tone row to its end keeps every card at basis width`() {
        val host = FakeHost()
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val y = content.translateRowH + content.toneRowH / 2f
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 800f, y, 0)
        val move1 = MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE, 790f, y, 0)
        val move2 = MotionEvent.obtain(0, 20, MotionEvent.ACTION_MOVE, -200f, y, 0)
        val up = MotionEvent.obtain(0, 30, MotionEvent.ACTION_UP, -200f, y, 0)
        listOf(down, move1, move2, up).forEach { view.onTouchEvent(it); it.recycle() }
        assertTrue("a drag is not a tap", host.calls.isEmpty())

        // Fully scrolled, the last card sits flush with the row's right
        // edge at its basis width, so 40 units past its left edge is "Fix
        // grammar" — not a widened "Casual" (the row used to re-run the flex
        // math on a scroll-inflated width, growing every card mid-scroll).
        val availW = W - 2 * AiCardMath.ROW_PAD_SIDE
        val maxScroll = AiCardMath.maxScroll(5, availW)
        val last = AiCardMath.cardRects(5, availW)[4]
        val screenX = AiCardMath.ROW_PAD_SIDE + last.x - maxScroll + 40f
        tap(view, screenX, y)
        assertEquals(listOf("textBeforeCursor(500)", "vibrate(action)", "aiRewrite(The quick brown fox jumps over the lazy dog.,grammar)"), host.calls)
    }

    @Test
    fun `tapping Translate reads context and calls translateText, showing the thinking sheet`() {
        val host = FakeHost()
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val availW = W - 2 * AiCardMath.ROW_PAD_SIDE
        val r = AiCardMath.cardRects(1, availW)[0]
        val cx = AiCardMath.ROW_PAD_SIDE + r.x + r.width / 2f
        val cy = content.translateRowH / 2f
        tap(view, cx, cy)
        // item6-x4 — a "action" vibrate now fires right before the request,
        // matching keyboard.html's own Translate-card listener.
        assertEquals(listOf("textBeforeCursor(500)", "vibrate(action)", "translateText(The quick brown fox jumps over the lazy dog.)"), host.calls)
    }

    @Test
    fun `item6-x5 tapping the Translate card's change affordance opens Settings, not a translation`() {
        val host = FakeHost()
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val availW = W - 2 * AiCardMath.ROW_PAD_SIDE
        val r = AiCardMath.cardRects(1, availW)[0]
        val box = android.graphics.RectF(
            AiCardMath.ROW_PAD_SIDE + r.x, AiCardMath.ROW_PAD_TOP,
            AiCardMath.ROW_PAD_SIDE + r.x + r.width, content.translateRowH - AiCardMath.ROW_PAD_BOTTOM,
        )
        tap(view, box.right - 50f, box.top + 40f)
        assertEquals(listOf("openSettingsSection(ai)"), host.calls)
    }

    @Test
    fun `item6-x5 tapping the Translate card body (away from the affordance) still translates`() {
        val host = FakeHost()
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val availW = W - 2 * AiCardMath.ROW_PAD_SIDE
        val r = AiCardMath.cardRects(1, availW)[0]
        val cx = AiCardMath.ROW_PAD_SIDE + r.x + r.width / 2f
        val cy = content.translateRowH / 2f
        tap(view, cx, cy)
        assertTrue(host.calls.contains("translateText(The quick brown fox jumps over the lazy dog.)"))
        assertFalse(host.calls.contains("openSettingsSection(ai)"))
    }

    @Test
    fun `tapping a tone card calls aiRewrite with that tone`() {
        val host = FakeHost()
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "grammar")
        tap(view, cx, cy)
        // item6-x4 — a "action" vibrate now fires right before the request,
        // matching keyboard.html's own AI_TONES loop.
        assertEquals(listOf("textBeforeCursor(500)", "vibrate(action)", "aiRewrite(The quick brown fox jumps over the lazy dog.,grammar)"), host.calls)
    }

    /** Finds a tone card's centre by tone key, independent of [ToolsTabAi]'s
     *  own private `TONES` ordering constant — walks index 0..4 (5 AI_TONES)
     *  and asks the host which one was requested, since the tone key itself
     *  isn't exposed as a geometry label. Rephrase/Shorten/Formal/Casual/
     *  Fix grammar is the documented `AI_TONES` order (keyboard.html ~7302);
     *  "grammar" is index 4. */
    private fun toneCardCenterFor(view: AiTabView, host: FakeHost, tone: String): Pair<Float, Float> {
        val order = listOf("rephrase", "shorten", "formal", "casual", "grammar")
        val index = order.indexOf(tone)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val availW = W - 2 * AiCardMath.ROW_PAD_SIDE
        val r = AiCardMath.cardRects(5, availW)[index]
        val cy = content.translateRowH + (content.toneRowH - content.hintH) / 2f
        // A card past the row's right edge is only reachable by scrolling
        // the row to its end first, as a finger would.
        var scroll = 0f
        if (AiCardMath.ROW_PAD_SIDE + r.x + r.width > W - AiCardMath.ROW_PAD_SIDE) {
            dragTonesToEnd(view, cy)
            scroll = AiCardMath.maxScroll(5, availW)
        }
        val cx = AiCardMath.ROW_PAD_SIDE + r.x - scroll + r.width / 2f
        assertTrue("card centre x=$cx is off-screen", cx in 0f..W.toFloat())
        return cx to cy
    }

    private fun dragTonesToEnd(view: AiTabView, y: Float) {
        val events = listOf(
            MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 800f, y, 0),
            MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE, 790f, y, 0),
            MotionEvent.obtain(0, 20, MotionEvent.ACTION_MOVE, -1200f, y, 0),
            MotionEvent.obtain(0, 30, MotionEvent.ACTION_UP, -1200f, y, 0),
        )
        events.forEach { view.onTouchEvent(it); it.recycle() }
    }

    private fun drawn(view: AiTabView): Bitmap =
        Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    /** The brightest channel value inside [r] of [bmp]. */
    private fun maxChannel(bmp: Bitmap, r: android.graphics.Rect): Int {
        var m = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            val c = bmp.getPixel(x, y)
            m = maxOf(m, Color.red(c), Color.green(c), Color.blue(c))
        }
        return m
    }

    /** The first tone card's box at [W]×[H] (scale 1, unscrolled). */
    private fun firstToneBox(c: AiTabView.Content.Cards): android.graphics.Rect {
        val r = AiCardMath.cardRects(5, W - 2 * AiCardMath.ROW_PAD_SIDE)[0]
        val left = (AiCardMath.ROW_PAD_SIDE + r.x).toInt()
        val top = (c.translateRowH + AiCardMath.ROW_PAD_TOP).toInt()
        val bottom = (c.translateRowH + c.toneRowH - c.hintH - AiCardMath.ROW_PAD_BOTTOM).toInt()
        return android.graphics.Rect(left, top, left + r.width.toInt(), bottom)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `free tone cards are drawn padlocked and dimmed, with the hint under them`() {
        val view = newView(FakeHost(proUnlocked = false))
        val c = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val bmp = drawn(view)
        val box = firstToneBox(c)
        // Padlock body: 44-unit badge inset 24 from the top-right corner;
        // its solid body sits a little below the badge's centre.
        val lock = bmp.getPixel(box.right - 24 - 22, box.top + 24 + 22 + 8)
        assertEquals(0x8A.toFloat(), Color.red(lock).toFloat(), 6f)
        assertEquals(0x8A.toFloat(), Color.blue(lock).toFloat(), 6f)
        // Icon and label at 70% white over the card: nothing reaches full white.
        val bright = maxChannel(bmp, android.graphics.Rect(box.left, box.top + 80, box.right, box.bottom))
        assertTrue("locked content max=$bright", bright in 150..210)
        val hint = maxChannel(bmp, android.graphics.Rect(0, box.bottom + 4, W, H))
        assertTrue("hint strip max=$hint", hint > 0x60)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `Pro tone cards are drawn with no padlock, full-white, and no hint`() {
        val view = newView(FakeHost(proUnlocked = true))
        val c = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val bmp = drawn(view)
        val box = firstToneBox(c)
        val lockSpot = bmp.getPixel(box.right - 24 - 22, box.top + 24 + 22 + 8)
        assertTrue("no padlock on a Pro card", Color.red(lockSpot) < 0x50)
        val bright = maxChannel(bmp, android.graphics.Rect(box.left, box.top + 80, box.right, box.bottom))
        assertTrue("Pro content max=$bright", bright > 240)
        assertEquals(0, maxChannel(bmp, android.graphics.Rect(0, box.bottom + 2, W, H)))
    }

    @Test
    fun `TalkBack hears that the tone cards are Pro-locked`() {
        val free = newView(FakeHost(proUnlocked = false)).createAccessibilityNodeInfo().contentDescription.toString()
        assertTrue(free, free.contains("part of Clackpad Pro"))
        val pro = newView(FakeHost(proUnlocked = true)).createAccessibilityNodeInfo().contentDescription.toString()
        assertEquals("AI", pro)
    }

    @Test
    fun `Insert deletes back the context length and commits the AI result via commitText`() {
        val host = FakeHost(contextText = "hello")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "rephrase")
        tap(view, cx, cy)
        host.calls.clear()

        view.onAiRewrite("hi there")

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.insBox.centerX(), sheet.insBox.centerY())
        // "hello" is 5 chars -> 5 deleteBack() calls, then commitText (NOT
        // commitPastedText — see AiTabView's own doc on this exact point).
        assertEquals(listOf("deleteBack()", "deleteBack()", "deleteBack()", "deleteBack()", "deleteBack()", "commitText(hi there)", "vibrate(action)"), host.calls)
    }

    @Test
    fun `Cancel discards the result without committing anything`() {
        val host = FakeHost(contextText = "hello")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "rephrase")
        tap(view, cx, cy)
        view.onAiRewrite("hi there")
        host.calls.clear()

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.cxlBox.centerX(), sheet.cxlBox.centerY())
        assertTrue(host.calls.isEmpty())
    }

    @Test
    fun `item6-i Redo re-fires the same tone request after a successful rewrite`() {
        val host = FakeHost(contextText = "hello")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "rephrase")
        tap(view, cx, cy)
        view.onAiRewrite("hi there")
        host.calls.clear()

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.redoBox.centerX(), sheet.redoBox.centerY())
        // Same tone as the original tap ("rephrase"), NOT a translate — even
        // though onAiRewrite already nulled pendingTone for the (unrelated)
        // vernacular-guard check by this point.
        assertEquals(listOf("vibrate(action)", "aiRewrite(hello,rephrase)"), host.calls)
    }

    @Test
    fun `item6-i Redo after an error re-fires the same request (Try again)`() {
        val host = FakeHost(contextText = "hello")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "casual")
        tap(view, cx, cy)
        view.onAiError("unavailable")
        host.calls.clear()

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.redoBox.centerX(), sheet.redoBox.centerY())
        assertEquals(listOf("vibrate(action)", "aiRewrite(hello,casual)"), host.calls)
    }

    @Test
    fun `item6-i Redo after Translate re-fires translateText, not aiRewrite`() {
        val host = FakeHost()
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Cards
        val availW = W - 2 * AiCardMath.ROW_PAD_SIDE
        val r = AiCardMath.cardRects(1, availW)[0]
        val cx = AiCardMath.ROW_PAD_SIDE + r.x + r.width / 2f
        val cy = content.translateRowH / 2f
        tap(view, cx, cy)
        view.onAiRewrite("El zorro...")
        host.calls.clear()

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.redoBox.centerX(), sheet.redoBox.centerY())
        assertEquals(listOf("vibrate(action)", "translateText(The quick brown fox jumps over the lazy dog.)"), host.calls)
    }

    @Test
    fun `onAiError leaves nothing to insert — tapping Insert afterward is a no-op`() {
        val host = FakeHost(contextText = "hello")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "rephrase")
        tap(view, cx, cy)
        view.onAiError("unavailable")
        host.calls.clear()

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.insBox.centerX(), sheet.insBox.centerY())
        assertTrue(host.calls.isEmpty())
    }

    @Test
    fun `grammar tone reverts an attested vernacular word the model changed`() {
        // "ain't" attested (count 5 >= VERN_PROMOTE=3) under language "en".
        val host = FakeHost(contextText = "ain't", learnedWordsJson = """{"en":{"ain't":5}}""")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "grammar")
        tap(view, cx, cy)
        host.calls.clear()

        view.onAiRewrite("isn't") // the model "fixed" the user's own attested vernacular

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.insBox.centerX(), sheet.insBox.centerY())
        // Reverted back to "ain't" (5 chars deleted, "ain't" re-committed) —
        // NOT "isn't", which is what a naive pass-through would have inserted.
        assertEquals(listOf("deleteBack()", "deleteBack()", "deleteBack()", "deleteBack()", "deleteBack()", "commitText(ain't)", "vibrate(action)"), host.calls)
    }

    @Test
    fun `a non-grammar tone does NOT apply the vernacular guard`() {
        val host = FakeHost(contextText = "ain't", learnedWordsJson = """{"en":{"ain't":5}}""")
        val view = newView(host)
        val (cx, cy) = toneCardCenterFor(view, host, "casual")
        tap(view, cx, cy)
        host.calls.clear()

        view.onAiRewrite("isn't") // unrelated to grammar tone -> passes through unchanged

        val sheet = view.computeSheetLayout(W.toFloat(), H.toFloat())
        tap(view, sheet.insBox.centerX(), sheet.insBox.centerY())
        assertEquals(listOf("deleteBack()", "deleteBack()", "deleteBack()", "deleteBack()", "deleteBack()", "commitText(isn't)", "vibrate(action)"), host.calls)
    }

    @Test
    fun `empty AI availability shows the empty-state row, not the tone cards`() {
        val host = FakeHost(aiAvailable = false)
        val view = newView(host)
        val content = view.resolveContent(H.toFloat())
        assertTrue(content is AiTabView.Content.Empty)
    }

    @Test
    fun `tapping Get models for your phone opens Settings' ai section`() {
        val host = FakeHost(aiAvailable = false)
        val view = newView(host)
        val content = view.resolveContent(H.toFloat()) as AiTabView.Content.Empty
        // The CTA sits somewhere in the lower portion of the vertically-
        // centred empty-state block (heading/sub/carousel/button stacked,
        // justify-content:center) — its exact Y depends on StaticLayout's
        // wrapped line count for the two text blocks above it, which this
        // test deliberately does not re-derive (that's [AiTabView]'s own
        // layout code, not something worth duplicating here). Sweep a
        // handful of Y fractions of the empty row instead of pinning one.
        val emptyRowTop = content.rowH
        val emptyRowH = H - content.rowH
        var fired = false
        for (frac in listOf(0.7f, 0.75f, 0.8f, 0.85f, 0.9f, 0.95f)) {
            if (fired) break
            tap(view, W / 2f, emptyRowTop + emptyRowH * frac)
            fired = host.calls.contains("openSettingsSection(ai)")
        }
        assertTrue("expected a tap in the empty row's lower half to hit the CTA button", fired)
    }
}
