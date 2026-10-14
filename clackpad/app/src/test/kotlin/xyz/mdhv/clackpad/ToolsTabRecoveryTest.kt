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
        override fun recoveryHistory(): String {
            val win = prefs.getString("recovery_window", "off")
            windowAtRead += win
            if (!RecoveryHelpers.recoveryEnabled(win)) return "[]"
            return entries.joinToString(",", "[", "]") { (id, text) ->
                """{"id":"$id","text":"$text","at":1,"kind":"delete"}"""
            }
        }
        override fun recoveryDelete(id: String) { deleted += id; entries.removeAll { it.first == id } }
        override fun recoveryClear() {}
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

    private fun fixture(window: String, entries: List<Pair<String, String>> = emptyList()): Fixture {
        prefs.edit().clear().putString("recovery_window", window).commit()
        val host = FakeHost(entries.toMutableList())
        val env = FakeEnv(host, scale)
        val view = RecoveryTabView(RuntimeEnvironment.getApplication(), host, env)
        val w = (1637 * scale).roundToInt()
        val h = (bodyDuH * scale).roundToInt()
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
        check(on, listOf(RecoveryTabView.TARGET_INFO, "off", "60s", "5m", RecoveryTabView.TARGET_DONE))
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
        // tall, × inset 38 du from its bottom-right corner, 84 du square.
        val cardLeft = 1637f / 2f - ClipFlowMath.CARD_W / 2f
        val cardBottom = bodyDuH / 2f + bodyDuH * ClipFlowMath.CARD_HEIGHT_FRAC / 2f
        tapDu(f.view, cardLeft + ClipFlowMath.CARD_W - 38f - 42f, cardBottom - 38f - 42f)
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
}
