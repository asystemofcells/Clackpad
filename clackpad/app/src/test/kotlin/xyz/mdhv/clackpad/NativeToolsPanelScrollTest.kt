package xyz.mdhv.clackpad

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Reported: "the scroll still isn't working. Neither horizontal nor
 * vertical." Root cause: [ToolsNavLayout.tabRects] always laid every tab out
 * at its UNSCROLLED position — a deliberate, documented simplification for
 * the parity-render harness ("a renderer that can't scroll simply clips,
 * which is an acceptable static render of a scrollable strip") that was
 * never promoted to a real implementation: [NativeToolsPanel.onTouchEvent]
 * had no drag handling at all beyond the existing tap/slop-cancel logic, so
 * a tab past the visible edge in `hscroll`/`vscroll` was simply unreachable.
 *
 * Fixed with a live [NativeToolsPanel]-owned scroll offset, fed into the
 * SAME [ToolsNavLayout.tabRects] call both [NativeToolsPanel.drawNav] (what's
 * drawn) and [NativeToolsPanel.hitTest] (what's tappable) already shared, so
 * the two can never drift apart. These tests drive real touch events through
 * `panel.dispatchTouchEvent` — the same technique [ToolsTabClipSamplesDragTest]
 * uses for the Clipboard tab's own coverflow drag — with `scale = 1f` so
 * design units and pixels are the same number throughout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeToolsPanelScrollTest {

    /** Full capabilities, same shape as [NativeToolsPanelOffListActiveTabTest]'s
     *  own fake — 16 eligible tabs (every real tab registered), enough to
     *  genuinely overflow both `hscroll` and `vscroll`'s viewport. */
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
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private val kbw = PortraitLayout.KBW
    private val kbh = 2000
    private lateinit var panel: NativeToolsPanel

    private fun buildPanel(layout: String): NativeToolsPanel {
        val p = NativeToolsPanel(RuntimeEnvironment.getApplication(), fakeHost())
        p.setGeometry(kbw = kbw, kbh = kbh, scale = 1f) // scale 1 => design units == px
        p.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        p.open("clip")
        p.measure(
            View.MeasureSpec.makeMeasureSpec(kbw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(kbh, View.MeasureSpec.EXACTLY),
        )
        p.layout(0, 0, kbw, kbh)
        return p
    }

    // ── gesture helpers ───────────────────────────────────────────────────

    private var clock = 0L
    private var downTime = 0L

    private fun send(action: Int, x: Float, y: Float) {
        val ev = MotionEvent.obtain(downTime, clock, action, x, y, 0)
        panel.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun touchDown(x: Float, y: Float) { downTime = clock; send(MotionEvent.ACTION_DOWN, x, y) }
    private fun touchMove(x: Float, y: Float) { clock += 16; send(MotionEvent.ACTION_MOVE, x, y) }
    private fun touchUp(x: Float, y: Float) { clock += 16; send(MotionEvent.ACTION_UP, x, y) }

    // ── hscroll: the bottom bar, dragging left/right along X ────────────

    private val barY = kbh - 107f // vertical middle of the 214-tall bottom bar

    @Test
    fun `hscroll — dragging left reveals tabs further along the strip (scroll offset increases)`() {
        panel = buildPanel("hscroll")
        assertEquals(0f, panel.navScrollOffsetForTest(), 0.001f)

        touchDown(900f, barY)
        touchMove(500f, barY) // finger moved LEFT by 400px
        touchUp(500f, barY)

        assertEquals(400f, panel.navScrollOffsetForTest(), 0.5f)
    }

    @Test
    fun `hscroll — dragging right from a scrolled position reduces the offset, clamped at 0`() {
        panel = buildPanel("hscroll")
        touchDown(900f, barY); touchMove(400f, barY); touchUp(400f, barY) // scroll to +500
        assertEquals(500f, panel.navScrollOffsetForTest(), 0.5f)

        touchDown(400f, barY)
        touchMove(1200f, barY) // finger moved RIGHT by 800 — more than the current offset
        touchUp(1200f, barY)

        assertEquals("scrolling back past the start must clamp at 0, not go negative",
            0f, panel.navScrollOffsetForTest(), 0.001f)
    }

    @Test
    fun `hscroll — dragging past the end clamps at maxScroll, not an arbitrarily large offset`() {
        panel = buildPanel("hscroll")
        val max = ToolsNavLayout.maxScroll(kbw, kbh, "hscroll", 15)
        assertTrue("fixture sanity: this suite's 15-tab catalogue (One-handed is not in the nav) must actually overflow hscroll", max > 0f)

        touchDown(2000f, barY)
        touchMove(-5000f, barY) // a drag far bigger than any real screen width
        touchUp(-5000f, barY)

        assertEquals(max, panel.navScrollOffsetForTest(), 0.01f)
    }

    @Test
    fun `hscroll — a scroll drag past slop cancels the tap, even if it ends over a different tab`() {
        panel = buildPanel("hscroll")
        var opened: String? = null
        panel.onTabChanged = { opened = it }

        touchDown(250f, barY) // over "clip", the first tab
        touchMove(700f, barY) // a real scroll, well past the 16dp slop
        touchUp(700f, barY)

        assertNull("a drag this large must not be read as a tap on whatever tab the finger ends over", opened)
    }

    @Test
    fun `hscroll — scrolling a tab into view, then tapping it, opens that tab (hit-test tracks the live offset)`() {
        panel = buildPanel("hscroll")
        // Scroll by exactly one tab width (208) so the SECOND tab ("emoji")
        // now sits where the first tab ("clip") used to.
        touchDown(900f, barY); touchMove(692f, barY); touchUp(692f, barY)
        assertEquals(208f, panel.navScrollOffsetForTest(), 0.5f)

        // A plain tap (no move) at the first tab's ON-SCREEN position must
        // now hit "emoji", not "clip" — hit-testing has to use the SAME
        // scrolled geometry drawNav just rendered.
        touchDown(250f, barY)
        touchUp(250f, barY)

        assertEquals("emoji", panel.currentTab)
    }

    // ── vscroll: the left column, dragging up/down along Y ──────────────

    private val colX = 118f // horizontal middle of the 236-wide column

    @Test
    fun `vscroll — dragging up reveals tabs further down the column (scroll offset increases)`() {
        panel = buildPanel("vscroll")
        assertEquals(0f, panel.navScrollOffsetForTest(), 0.001f)

        touchDown(colX, 900f)
        touchMove(colX, 600f) // finger moved UP by 300px
        touchUp(colX, 600f)

        assertEquals(300f, panel.navScrollOffsetForTest(), 0.5f)
    }

    @Test
    fun `vscroll — dragging down from a scrolled position reduces the offset, clamped at 0`() {
        panel = buildPanel("vscroll")
        touchDown(colX, 900f); touchMove(colX, 500f); touchUp(colX, 500f) // scroll to +400
        assertEquals(400f, panel.navScrollOffsetForTest(), 0.5f)

        touchDown(colX, 500f)
        touchMove(colX, 1300f) // finger moved DOWN by 800 — more than the current offset
        touchUp(colX, 1300f)

        assertEquals(0f, panel.navScrollOffsetForTest(), 0.001f)
    }

    @Test
    fun `vscroll — dragging past the end clamps at maxScroll`() {
        panel = buildPanel("vscroll")
        val max = ToolsNavLayout.maxScroll(kbw, kbh, "vscroll", 15)
        assertTrue("fixture sanity: this suite's 15-tab catalogue (One-handed is not in the nav) must actually overflow vscroll", max > 0f)

        touchDown(colX, 1800f)
        touchMove(colX, -5000f)
        touchUp(colX, -5000f)

        assertEquals(max, panel.navScrollOffsetForTest(), 0.01f)
    }

    // ── hfixed never scrolls ──────────────────────────────────────────────

    @Test
    fun `hfixed — a large drag across the bar never changes the scroll offset (it has none to change)`() {
        panel = buildPanel("hfixed")
        touchDown(900f, barY)
        touchMove(100f, barY)
        touchUp(100f, barY)

        assertEquals(0f, panel.navScrollOffsetForTest(), 0.001f)
    }

    // ── a tap that never exceeds slop still taps normally on a scrollable layout ──

    @Test
    fun `hscroll — a small move within slop still taps the pressed tab and leaves the offset at 0`() {
        panel = buildPanel("hscroll")
        touchDown(250f, barY)
        touchMove(254f, barY) // 4px — comfortably under the 16dp slop
        touchUp(254f, barY)

        assertEquals(0f, panel.navScrollOffsetForTest(), 0.001f)
        assertEquals("clip", panel.currentTab) // already open; a genuine tap on it is a no-op, not a crash
    }

    // ── accessibility bounds must track the live scroll too ─────────────
    //
    // Code review on this fix (adversarial pass, `/code-review`) caught a
    // real divergence the tests above couldn't: ToolsPanelNodeProvider.
    // rectFor() originally called tabRects() with NO scroll offset at all,
    // so a TalkBack/explore-by-touch user (or any AccessibilityService)
    // would be told every tab's UNSCROLLED bounds even while the strip sat
    // visibly scrolled — a real on-screen/accessibility-tree desync, not
    // just a missed feature.

    private fun boundsFor(description: String): Rect {
        val provider = panel.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        for (id in 0 until root.childCount) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            if (info.contentDescription == description) {
                val bounds = Rect()
                info.getBoundsInParent(bounds)
                return bounds
            }
        }
        throw AssertionError("no virtual node found with description \"$description\"")
    }

    @Test
    fun `hscroll — a scrolled tab's accessibility bounds match where it's actually drawn, not its unscrolled position`() {
        panel = buildPanel("hscroll")
        val unscrolledEmojiLeft = boundsFor("Emoji").left

        // Scroll by exactly one tab width (208) — "emoji" (the 2nd tab) now
        // visually sits where "clip" (the 1st) used to.
        touchDown(900f, barY); touchMove(692f, barY); touchUp(692f, barY)
        assertEquals(208f, panel.navScrollOffsetForTest(), 0.5f)

        val scrolledEmojiLeft = boundsFor("Emoji").left
        assertEquals(
            "the accessibility bounds for 'Emoji' must shift left by the scroll amount, " +
                "matching exactly what drawNav/hitTest now agree the on-screen position is",
            unscrolledEmojiLeft - 208, scrolledEmojiLeft
        )
    }

    @Test
    fun `vscroll — a scrolled tab's accessibility bounds track the live offset too`() {
        panel = buildPanel("vscroll")
        val unscrolledEmojiTop = boundsFor("Emoji").top

        touchDown(colX, 900f); touchMove(colX, 750f); touchUp(colX, 750f) // scroll up by 150
        assertEquals(150f, panel.navScrollOffsetForTest(), 0.5f)

        val scrolledEmojiTop = boundsFor("Emoji").top
        assertEquals(unscrolledEmojiTop - 150, scrolledEmojiTop)
    }
}
