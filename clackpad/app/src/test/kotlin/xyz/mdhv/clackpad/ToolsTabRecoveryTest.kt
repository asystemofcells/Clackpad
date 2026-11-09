package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Interaction coverage for [RecoveryTabView]'s in-tab on/off + retention
 * control (it writes Settings' own `recovery_window` pref and applies it
 * live through [ToolsHost.recoveryHistory]) and for the coverflow's
 * unchanged reveal / restore / forget verbs. xxhdpi, at the phone's own
 * px-per-du, so the 48dp checks are against a realistic density.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "xxhdpi")
class ToolsTabRecoveryTest {

    private val prefs by lazy {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    }

    /** Hands out [entries] while the pref reads on — the service's own rule —
     *  and records the window the pref held at every read, which is when
     *  the real service re-reads it. */
    private inner class FakeHost(var entries: MutableList<Pair<String, String>> = mutableListOf()) : ToolsHost {
        val windowAtRead = mutableListOf<String?>()
        val deleted = mutableListOf<String>()
        val pasted = mutableListOf<String>()
        var cleared = 0
        override fun recoveryHistory(): String {
            val win = prefs.getString("recovery_window", "off")
            windowAtRead += win
            if (!RecoveryHelpers.recoveryEnabled(win)) return "[]"
            return entries.joinToString(",", "[", "]") { (id, text) ->
                """{"id":"$id","text":"$text","at":1,"kind":"delete"}"""
            }
        }
        override fun recoveryDelete(id: String) { deleted += id; entries.removeAll { it.first == id } }
        override fun recoveryClear() { cleared++; entries.clear() }
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) { pasted += text }
        override fun typeKey(ch: String) {}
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
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = ""
        override val proUnlocked: Boolean = true
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false, aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private class FakeEnv(override val host: ToolsHost, override val scale: Float) : ToolsTabEnv {
        var closed = 0
        override val theme: SkinTheme = SkinTheme()
        override fun closePanel() { closed++ }
        override fun switchTab(id: String) {}
    }

    /** The phone's px-per-du (1215 px over the 1637 du board) and its
     *  Tools Panel body height. */
    private val scale = 1215f / 1637f
    private val bodyDuH = 650f

    private class Fixture(val view: RecoveryTabView, val host: FakeHost, val env: FakeEnv)

    /** The body's width beside a `vscroll` nav column. */
    private val vscrollDuW = 1637f - ToolsNavLayout.VSCROLL_W

    private fun fixture(window: String, entries: List<Pair<String, String>> = emptyList(), duW: Float = 1637f, duH: Float = bodyDuH): Fixture {
        prefs.edit().clear().putString("recovery_window", window).commit()
        val host = FakeHost(entries.toMutableList())
        val env = FakeEnv(host, scale)
        val view = RecoveryTabView(RuntimeEnvironment.getApplication(), host, env)
        val w = (duW * scale).roundToInt()
        val h = (duH * scale).roundToInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        view.draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
        return Fixture(view, host, env)
    }

    private fun tapPx(v: View, x: Float, y: Float) {
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(0, 40, MotionEvent.ACTION_UP, x, y, 0)
        v.onTouchEvent(down)
        v.onTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun tapDu(v: View, xDu: Float, yDu: Float) = tapPx(v, xDu * scale, yDu * scale)

    private fun tapTarget(f: Fixture, id: String) {
        val r = f.view.targetHitRectPxForTest(id) ?: throw AssertionError("no on-screen target $id")
        tapPx(f.view, r.centerX(), r.centerY())
    }

    private fun window(): String? = prefs.getString("recovery_window", null)

    @Before
    fun clearPrefs() {
        prefs.edit().clear().commit()
    }

    // ── off → on, right here ─────────────────────────────────────────────

    @Test
    fun `off shows the control, and a time turns recovery on with the same pref Settings writes`() {
        val f = fixture("off")
        assertTrue(f.view.showingControlsForTest())
        assertEquals(emptyList<String?>(), f.host.windowAtRead) // off never asks the service for entries

        tapTarget(f, "60s")

        assertEquals("60s", window())
        // Applied live: the service re-reads the pref on this call, and it
        // already held the new value when it did.
        assertEquals(listOf<String?>("60s"), f.host.windowAtRead)
        assertTrue("nothing captured yet, so the control stays up", f.view.showingControlsForTest())
    }

    @Test
    fun `five minutes is the other choice`() {
        val f = fixture("off")
        tapTarget(f, "5m")
        assertEquals("5m", window())
        assertEquals(listOf<String?>("5m"), f.host.windowAtRead)
    }

    @Test
    fun `tapping the already-chosen option changes nothing`() {
        val f = fixture("off")
        tapTarget(f, "off")
        assertEquals("off", window())
        assertEquals(emptyList<String?>(), f.host.windowAtRead)
    }

    @Test
    fun `turning on with entries already held switches straight to the coverflow`() {
        val f = fixture("off", listOf("r1" to "kept text"))
        tapTarget(f, "5m")
        assertFalse(f.view.showingControlsForTest())
        assertEquals(1, f.view.itemCountForTest())
    }

    // ── on → off, from the tab ───────────────────────────────────────────

    @Test
    fun `with entries the chip opens the control, and Off turns recovery off`() {
        val f = fixture("5m", listOf("r1" to "first", "r2" to "second"))
        assertFalse(f.view.showingControlsForTest())
        assertEquals(2, f.view.itemCountForTest())
        assertNull("the time choices hide behind the chip", f.view.targetHitRectPxForTest("off"))

        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        assertTrue(f.view.showingControlsForTest())

        tapTarget(f, "off")
        assertEquals("off", window())
        assertEquals("off", f.host.windowAtRead.last())
        assertEquals(0, f.view.itemCountForTest())
        assertTrue(f.view.showingControlsForTest())
        assertNull("no chip while off", f.view.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP))
    }

    @Test
    fun `picking a new time over the list returns to the list`() {
        val f = fixture("5m", listOf("r1" to "first"))
        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        tapTarget(f, "60s")
        assertEquals("60s", window())
        assertFalse(f.view.showingControlsForTest())
    }

    @Test
    fun `Done closes the control without touching the pref`() {
        val f = fixture("5m", listOf("r1" to "first"))
        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        tapTarget(f, RecoveryTabView.TARGET_DONE)
        assertEquals("5m", window())
        assertFalse(f.view.showingControlsForTest())
    }

    @Test
    fun `there is no Done when the control is the whole tab`() {
        assertNull(fixture("off").view.targetHitRectPxForTest(RecoveryTabView.TARGET_DONE))
        assertNull(fixture("60s").view.targetHitRectPxForTest(RecoveryTabView.TARGET_DONE))
    }

    // ── privacy note ─────────────────────────────────────────────────────

    @Test
    fun `the info button toggles the privacy note`() {
        val f = fixture("off")
        assertFalse(f.view.infoOpenForTest())
        tapTarget(f, RecoveryTabView.TARGET_INFO)
        assertTrue(f.view.infoOpenForTest())
        assertEquals("off", window())
        tapTarget(f, RecoveryTabView.TARGET_INFO)
        assertFalse(f.view.infoOpenForTest())
    }

    @Test
    fun `the privacy note fits in three lines`() {
        assertEquals(3, RecoveryTabView.PRIVACY_NOTE.lines().size)
        // As laid out, not just as written: no line wraps, and the block
        // ends inside the body — at full width and beside a vscroll column,
        // in both the off control and the taller chip-opened one.
        for (duW in listOf(1637f, vscrollDuW)) {
            val off = fixture("off", duW = duW)
            val on = fixture("5m", listOf("r1" to "first"), duW = duW)
            tapTarget(on, RecoveryTabView.TARGET_CHIP)
            for (f in listOf(off, on)) {
                tapTarget(f, RecoveryTabView.TARGET_INFO)
                val (lines, rect) = f.view.noteForTest()!!
                assertEquals("at $duW du", 3, lines)
                assertTrue("note ends at ${rect.bottom} of ${f.view.height} px", rect.bottom <= f.view.height)
                assertTrue(rect.left >= 0f && rect.right <= f.view.width)
            }
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `a privacy note taller than the tab scrolls above a strip that holds the scroll chevron`() {
        // the landscape body is 455 du tall: at the body size the open note cannot fit under the controls
        val f = fixture("5m", listOf("r1" to "first"), duH = 455f)
        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        tapTarget(f, RecoveryTabView.TARGET_INFO)
        val (gutter, maxScroll, contentH) = f.view.controlsScrollForTest()
        assertTrue("the block is $contentH du tall in a 455 du body", contentH > 455f)
        assertEquals(ScrollHint.GUTTER, gutter, 0.01f)
        assertTrue("it scrolls $maxScroll du", maxScroll > 0f)
        // dragged to the end, the note's last line is above the strip the chevron sits in
        f.view.scrollControlsForTest(maxScroll)
        f.view.draw(Canvas(Bitmap.createBitmap(f.view.width, f.view.height, Bitmap.Config.ARGB_8888)))
        val (_, drawn) = f.view.noteForTest()!!
        val chevron = f.view.scrollHintChevronBoxPxForTest()!!
        assertTrue("the note ends at ${drawn.bottom} px, the chevron starts at ${chevron.top}", drawn.bottom <= chevron.top)
        // and a tab the note fits has no strip: the strip exists exactly while the block scrolls
        val roomy = fixture("off", duH = 1200f)
        tapTarget(roomy, RecoveryTabView.TARGET_INFO)
        assertEquals(0f, roomy.view.controlsScrollForTest().first, 0f)
        assertEquals(0f, roomy.view.controlsScrollForTest().second, 0f)
    }

    @Test
    fun `the note says that a long unsent draft is kept too`() {
        assertTrue(RecoveryTabView.PRIVACY_NOTE.contains("draft you leave unsent"))
    }

    @Test
    fun `TalkBack reads the privacy note once it is open`() {
        val f = fixture("off")
        val provider = f.view.accessibilityNodeProvider
        fun noteNodes() = (0..1100).mapNotNull { provider.createAccessibilityNodeInfo(it) }
            .filter { it.text?.toString() == RecoveryTabView.PRIVACY_NOTE }
        fun rootChildren() = provider.createAccessibilityNodeInfo(View.NO_ID)!!.childCount
        val shutChildren = rootChildren()
        assertTrue(noteNodes().isEmpty())

        tapTarget(f, RecoveryTabView.TARGET_INFO)

        val note = noteNodes().single()
        assertFalse("text to read, not a button", note.isClickable)
        val b = android.graphics.Rect().also { note.getBoundsInParent(it) }
        val (_, drawn) = f.view.noteForTest()!!
        assertEquals(drawn.top, b.top.toFloat(), 1f)
        assertEquals(drawn.bottom, b.bottom.toFloat(), 1f)
        assertEquals("the root lists it", shutChildren + 1, rootChildren())

        tapTarget(f, RecoveryTabView.TARGET_INFO)
        assertTrue(noteNodes().isEmpty())
        assertEquals(shutChildren, rootChildren())
    }

    @Test
    fun `the tab describes itself with the headline on screen`() {
        assertEquals(RecoveryTabView.HEAD_OFF, fixture("off").view.contentDescription)
        assertEquals(RecoveryTabView.HEAD_EMPTY, fixture("60s").view.contentDescription)
        val on = fixture("5m", listOf("r1" to "first"))
        assertEquals("Text recovery", on.view.contentDescription)
        tapTarget(on, RecoveryTabView.TARGET_CHIP)
        assertEquals(RecoveryTabView.HEAD_ON, on.view.contentDescription)
    }

    @Test
    fun `the note starts shut each time the chip opens the control`() {
        val f = fixture("5m", listOf("r1" to "first"))
        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        tapTarget(f, RecoveryTabView.TARGET_INFO)
        assertTrue(f.view.infoOpenForTest())
        tapTarget(f, "60s") // back to the list
        assertFalse(f.view.showingControlsForTest())
        assertFalse(f.view.infoOpenForTest())
        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        assertFalse(f.view.infoOpenForTest())
    }

    @Test
    fun `TalkBack reaches the time choices and can turn recovery on`() {
        val f = fixture("off")
        val provider = f.view.accessibilityNodeProvider
        val nodes = (1000..1010).mapNotNull { id -> provider.createAccessibilityNodeInfo(id)?.let { id to it } }
        val oneMin = nodes.first { it.second.text == "1 min" }
        assertFalse(oneMin.second.isChecked)
        assertTrue(nodes.first { it.second.text == "Off" }.second.isChecked)
        assertTrue(provider.performAction(oneMin.first, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals("60s", window())
        assertTrue(provider.createAccessibilityNodeInfo(oneMin.first)!!.isChecked)
    }

    // ── legibility / reach ───────────────────────────────────────────────

    @Test
    fun `every control's touch target is at least 48dp`() {
        val minPx = 48f * RuntimeEnvironment.getApplication().resources.displayMetrics.density - 0.5f
        fun check(f: Fixture, ids: List<String>) {
            for (id in ids) {
                val r = f.view.targetHitRectPxForTest(id)!!
                assertTrue("$id is ${r.width()} px wide", r.width() >= minPx)
                assertTrue("$id is ${r.height()} px tall", r.height() >= minPx)
            }
        }
        check(fixture("off"), listOf(RecoveryTabView.TARGET_INFO, "off", "60s", "5m"))
        val on = fixture("5m", listOf("r1" to "first"))
        check(on, listOf(RecoveryTabView.TARGET_CHIP))
        tapTarget(on, RecoveryTabView.TARGET_CHIP)
        check(on, listOf(RecoveryTabView.TARGET_INFO, "off", "60s", "5m", RecoveryTabView.TARGET_CLEAR, RecoveryTabView.TARGET_DONE))
    }

    @Test
    fun `the three time choices do not share any touch area`() {
        val f = fixture("off")
        val rects = RecoveryTabView.WINDOWS.map { f.view.targetHitRectPxForTest(it.first)!! }
        for (i in 0 until rects.size - 1) assertTrue(rects[i].right <= rects[i + 1].left + 0.5f)
    }

    // ── the coverflow (unchanged verbs) ──────────────────────────────────

    @Test
    fun `tap reveals a masked card, a second tap restores it as pasted text`() {
        val f = fixture("5m", listOf("r1" to "first"))
        val cx = 1637f / 2f; val cy = bodyDuH / 2f - 100f
        tapDu(f.view, cx, cy)
        assertEquals(emptyList<String>(), f.host.pasted)
        tapDu(f.view, cx, cy)
        assertEquals(listOf("first"), f.host.pasted)
        assertEquals(1, f.env.closed)
    }

    @Test
    fun `the cross forgets the card and the last one gone shows the control`() {
        val f = fixture("5m", listOf("r1" to "first"))
        // The centred card at rest: CARD_W wide, CARD_HEIGHT_FRAC of the body
        // tall, × inset 38 du from its bottom-right corner, 84 du square —
        // wherever the flow's centre sits (it drops to clear the chip), the
        // × sits where TalkBack says it is.
        val cardLeft = 1637f / 2f - ClipFlowMath.CARD_W / 2f
        val del = android.graphics.Rect().also { f.view.accessibilityNodeProvider.createAccessibilityNodeInfo(1)!!.getBoundsInParent(it) }
        val crossX = (cardLeft + ClipFlowMath.CARD_W - 38f - 42f) * scale
        assertTrue("× node at ${del.exactCenterX()} vs drawn $crossX", abs(del.exactCenterX() - crossX) < 30f)
        tapPx(f.view, crossX, del.exactCenterY())
        assertEquals(listOf("r1"), f.host.deleted)
        assertTrue(f.view.showingControlsForTest())
        assertEquals("5m", window())
    }

    @Test
    fun `a faded-out card is never hit`() {
        val f = fixture("5m", (1..5).map { "r$it" to "entry $it" })
        val midY = bodyDuH / 2f
        // At rest on the first card, slots 3 and 4 sit right of slot 2 but
        // at zero opacity (see ClipFlowMath.VISIBLE_SLOTS): past slot 2's
        // right edge, nothing visible is there to tap.
        val frames = ClipFlowMath.computeCardFrames(5, 1637f, bodyDuH, 0f)
        val slot2Right = frames[2].centerX + frames[2].width / 2f
        assertTrue(frames[3].opacity == 0f && frames[3].centerX + frames[3].width / 2f > slot2Right + 20f)
        assertNull(f.view.cardAtPxForTest((slot2Right + 20f) * scale, midY * scale))
        assertEquals(2, f.view.cardAtPxForTest((slot2Right - 20f) * scale, midY * scale))
        assertEquals(0, f.view.cardAtPxForTest(1637f / 2f * scale, midY * scale))
    }

    @Test
    fun `TalkBack finds only the cards on screen`() {
        val f = fixture("5m", (1..5).map { "r$it" to "entry $it" })
        val provider = f.view.accessibilityNodeProvider
        // At rest on the first card, cards 0-2 show and 3-4 are faded out.
        for (i in 0..2) assertTrue("card $i", provider.createAccessibilityNodeInfo(2 * i) != null)
        for (i in 3..4) {
            assertNull("card $i", provider.createAccessibilityNodeInfo(2 * i))
            assertNull("card $i ×", provider.createAccessibilityNodeInfo(2 * i + 1))
            assertFalse(provider.performAction(2 * i + 1, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        assertEquals(emptyList<String>(), f.host.deleted)
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        assertEquals(3 * 2 + 1, root.childCount) // three cards, their ×, the chip
    }

    @Test
    fun `a masked card's TalkBack label gives its length and age but none of its text`() {
        val f = fixture("5m", listOf("r1" to "zqxjv"))
        val label = f.view.accessibilityNodeProvider.createAccessibilityNodeInfo(0)!!.contentDescription.toString()
        assertTrue(label, label.startsWith("hidden recovered text, tap to reveal"))
        assertTrue(label, label.contains("5 characters"))
        assertFalse(label, label.contains("zqxjv"))
    }

    // ── the corner chip vs the cards ─────────────────────────────────────

    @Test
    fun `in a scrolled flow a tap on the leftmost card's text reaches the card, not the chip`() {
        val f = fixture("60s", (1..5).map { "r$it" to "entry $it" })
        f.view.centerCardForTest(2)
        val chipHit = f.view.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)!!
        val (x, y) = f.view.cardTextPointPxForTest(0)!!
        assertTrue("the point is inside the chip's 48dp area", chipHit.contains(x, y))
        assertEquals(0, f.view.cardAtPxForTest(x, y))

        tapPx(f.view, x, y)

        assertFalse("the chip did not open the control", f.view.showingControlsForTest())
        assertEquals("the card was revealed", 1, f.view.revealedCountForTest())
    }

    @Test
    fun `the chip still takes its whole 48dp area where no card is`() {
        val f = fixture("60s", listOf("r1" to "first", "r2" to "second"))
        // At rest on the first card the left of the flow is empty.
        val chipHit = f.view.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)!!
        val drawn = f.view.targetDrawnRectDuForTest(RecoveryTabView.TARGET_CHIP)!!
        val belowDrawnPx = (drawn.bottom + 30f) * scale
        assertTrue(chipHit.contains(chipHit.centerX(), belowDrawnPx))
        assertNull(f.view.cardAtPxForTest(chipHit.centerX(), belowDrawnPx))
        tapPx(f.view, chipHit.centerX(), belowDrawnPx)
        assertTrue(f.view.showingControlsForTest())
    }

    @Test
    fun `a resting side card's top clears the chip`() {
        for (duW in listOf(1637f, vscrollDuW)) {
            val f = fixture("5m", (1..5).map { "r$it" to "entry $it" }, duW = duW)
            f.view.centerCardForTest(2)
            val chip = f.view.targetDrawnRectDuForTest(RecoveryTabView.TARGET_CHIP)!!
            val provider = f.view.accessibilityNodeProvider
            for (i in 0..4) {
                val node = provider.createAccessibilityNodeInfo(2 * i) ?: continue // faded out
                val b = android.graphics.Rect().also { node.getBoundsInParent(it) }
                val overlaps = b.left < chip.right * scale && b.top < chip.bottom * scale
                assertFalse("card $i at $b under the chip at ${chip.right * scale},${chip.bottom * scale} ($duW du)", overlaps)
            }
        }
    }

    // ── Clear all ────────────────────────────────────────────────────────

    @Test
    fun `Clear all in the chip-opened control wipes every entry and keeps recovery on`() {
        val f = fixture("5m", listOf("r1" to "first", "r2" to "second"))
        assertNull("no Clear all until the chip opens the control", f.view.targetHitRectPxForTest(RecoveryTabView.TARGET_CLEAR))
        tapTarget(f, RecoveryTabView.TARGET_CHIP)
        tapTarget(f, RecoveryTabView.TARGET_CLEAR)
        assertEquals(1, f.host.cleared)
        assertEquals(0, f.view.itemCountForTest())
        assertEquals("5m", window())
        assertTrue(f.view.showingControlsForTest())
        assertEquals(RecoveryTabView.HEAD_EMPTY, f.view.contentDescription)
        assertNull(f.view.targetHitRectPxForTest(RecoveryTabView.TARGET_CLEAR))
    }

    // ── what a masked card says ──────────────────────────────────────────

    @Test
    fun `masked meta gives how it was captured, how long ago and how long it is`() {
        val now = 10_000_000L
        val del = RecoveryHelpers.RecoveryItem("a", "secret words", now - 5_000L, "delete")
        assertEquals(listOf("Deleted just now", "12 characters"), RecoveryTabView.maskedMeta(del, now))
        val leave = RecoveryHelpers.RecoveryItem("b", "x", now - 3 * 60_000L - 1L, "leave")
        assertEquals(listOf("Draft you left 3 min ago", "1 character"), RecoveryTabView.maskedMeta(leave, now))
        val noTime = RecoveryHelpers.RecoveryItem("c", "\uD83D\uDE00ok", 0L, "delete")
        assertEquals(listOf("Deleted", "3 characters"), RecoveryTabView.maskedMeta(noTime, now))
    }
}
