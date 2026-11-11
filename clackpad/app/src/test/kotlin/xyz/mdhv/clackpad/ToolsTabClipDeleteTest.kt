package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Clipboard tab's delete gesture, replayed with real [MotionEvent]
 * sequences at real phone density (1215 px wide at xxhdpi, the way
 * [DeviceParityHarness] lays the panel out).
 *
 * Reported: "the clipboard delete gesture doesn't work" — the user swipes
 * DOWN on the centre card over and over (the finger ends in the nav bar),
 * a red bin flickers half-hidden above the card, the card shifts a little
 * and nothing is ever deleted. Cause: a first swipe down only ARMED the
 * card; deleting then needed a TAP on a 24 dp badge, and every repeat swipe
 * on the armed card disarmed it at touch-DOWN and re-armed it on release.
 * See [ClipTabView]'s "DELETING" doc for the rules these tests pin.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabClipDeleteTest {

    /** Keeps a real, mutable history so a delete really shrinks the list. */
    private class FakeHost(ids: List<String> = listOf("c1", "c2", "c3", "c4", "c5", "c6")) : ToolsHost {
        private data class Clip(val id: String, val text: String, val sensitive: Boolean, val pinned: Boolean)

        private val clips = listOf(
            Clip("c1", "pinned link https://example.com/one", false, true),
            Clip("c2", "4111 1111 1111 1111", true, false),
            Clip("c3", "third clip", false, false),
            Clip("c4", "fourth clip", false, false),
            Clip("c5", "fifth clip", false, false),
            Clip("c6", "sixth clip", false, false),
        ).filter { it.id in ids }.toMutableList()
        val pasted = ArrayList<String>()
        val deleted = ArrayList<String>()
        val vibes = ArrayList<String>()
        override fun commitText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun commitPastedText(text: String) { pasted += text }
        override fun vibrate(type: String) { vibes += type }
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String {
            val a = JSONArray()
            clips.forEachIndexed { i, c ->
                a.put(
                    org.json.JSONObject().put("id", c.id).put("text", c.text).put("at", 10_000 - i)
                        .put("sensitive", c.sensitive).put("pinned", c.pinned),
                )
            }
            return a.toString()
        }
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) { deleted += id; clips.removeAll { it.id == id } }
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

    private class FakeEnv(override val host: ToolsHost, override val scale: Float) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    /** px per design unit on the phone: the 1637-du board fills 1215 px. */
    private val scale = 1215f / 1637f
    private val bodyHeightPx = (736f * scale).roundToInt()

    private lateinit var host: FakeHost
    private lateinit var view: ClipTabView

    @Before
    fun setUp() = rebuild()

    private fun rebuild(ids: List<String> = listOf("c1", "c2", "c3", "c4", "c5", "c6"), context: Context = RuntimeEnvironment.getApplication()) {
        host = FakeHost(ids)
        view = ClipTabView(context, host, FakeEnv(host, scale))
        layoutView()
    }

    private fun layoutView() {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1215, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(bodyHeightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1215, bodyHeightPx)
    }

    /** The same tab, but in a real window, so settles animate for real
     *  instead of finishing synchronously the way a detached view's do. */
    private fun rebuildAttached(ids: List<String> = listOf("c1", "c2", "c3", "c4", "c5", "c6")) {
        ShadowChoreographer.setPaused(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        rebuild(ids, activity)
        activity.setContentView(view, ViewGroup.LayoutParams(1215, bodyHeightPx))
        layoutView()
        assertTrue("the view is in a window", view.isAttachedToWindow)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    // ── real touch sequences ──────────────────────────────────────────

    private var clock = 1_000L

    private fun ev(downTime: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(downTime, clock, action, x, y, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
        clock += 8
    }

    /** One finger from ([x0],[y0]) to ([x1],[y1]) in small steps, then up. */
    private fun gesture(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 12) {
        val t0 = clock
        ev(t0, MotionEvent.ACTION_DOWN, x0, y0)
        for (i in 1..steps) ev(t0, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps)
        ev(t0, MotionEvent.ACTION_UP, x1, y1)
        clock += 400
    }

    private fun tap(x: Float, y: Float) {
        val t0 = clock
        ev(t0, MotionEvent.ACTION_DOWN, x, y)
        ev(t0, MotionEvent.ACTION_UP, x, y)
        clock += 400
    }

    /** Centre of the centred card, in px. */
    private fun cardCentre(): Pair<Float, Float> =
        view.centeredCardCenterXForTest() * scale to view.flowRectForTest().centerY() * scale

    /** The recording: straight down from the card, finger ending in the nav bar. */
    private fun swipeDownFromCard() {
        val (x, y) = cardCentre()
        gesture(x, y, x, bodyHeightPx + 200f)
    }

    private fun swipeUpFromCard() {
        val (x, y) = cardCentre()
        gesture(x, y, x, y - 250f)
    }

    private fun scrollFlow(pitches: Float) = gesture(900f, 300f, 900f - pitches * ClipFlowMath.PITCH * scale, 300f, steps = 60)

    private fun badgeCentre(): Pair<Float, Float> {
        val b = view.deleteBadgeRectPxForTest()
        assertNotNull("the armed card shows a delete badge", b)
        return b!!.centerX() to b.centerY()
    }

    // ── the recording ─────────────────────────────────────────────────

    @Test
    fun `swipe down on the centre card arms it and deletes nothing`() {
        assertEquals("c1", view.centeredClipIdForTest())
        swipeDownFromCard()
        assertEquals("c1", view.armedIdForTest())
        assertTrue(host.deleted.isEmpty())
        assertTrue(host.pasted.isEmpty())
    }

    @Test
    fun `swiping down again on the armed card deletes exactly that clip and the next card centres`() {
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(listOf("c1"), host.deleted)
        assertEquals(5, view.clipCountForTest())
        assertEquals("c2", view.centeredClipIdForTest())
        assertNull(view.armedIdForTest())
        assertTrue("the delete buzzes", "del" in host.vibes)
        assertTrue(host.pasted.isEmpty())
    }

    @Test
    fun `repeating the recording keeps deleting, one clip per second swipe`() {
        repeat(2) { swipeDownFromCard() }
        assertEquals(listOf("c1"), host.deleted)
        swipeDownFromCard()
        assertEquals("one more swipe only arms the next card", listOf("c1"), host.deleted)
        assertEquals("c2", view.armedIdForTest())
        swipeDownFromCard()
        assertEquals(listOf("c1", "c2"), host.deleted)
        assertEquals(4, view.clipCountForTest())
    }

    @Test
    fun `a touch-down on the armed card does not disarm it`() {
        swipeDownFromCard()
        val (x, y) = cardCentre()
        ev(clock, MotionEvent.ACTION_DOWN, x, y)
        assertEquals("c1", view.armedIdForTest())
        ev(clock, MotionEvent.ACTION_CANCEL, x, y)
    }

    @Test
    fun `a clip in the middle of the list deletes and its successor centres`() {
        scrollFlow(2f)
        assertEquals("c3", view.centeredClipIdForTest())
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(listOf("c3"), host.deleted)
        assertEquals("c4", view.centeredClipIdForTest())
    }

    @Test
    fun `a masked card deletes without being revealed`() {
        scrollFlow(1f)
        assertEquals("c2", view.centeredClipIdForTest())
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(listOf("c2"), host.deleted)
        assertTrue(host.pasted.isEmpty())
    }

    @Test
    fun `a pinned card deletes the same way`() {
        // c1 is pinned and centred: pinned clips are only spared by the
        // expiry purge, never by an explicit delete.
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(listOf("c1"), host.deleted)
    }

    @Test
    fun `deleting the last clip falls back to the samples`() {
        repeat(5) { swipeDownFromCard(); swipeDownFromCard() }
        assertEquals(1, view.clipCountForTest())
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(6, host.deleted.size)
        assertEquals(0, view.clipCountForTest())
        assertEquals(view.flowRectForTest().centerX(), view.centeredCardCenterXForTest(), 0.5f)
    }

    // ── tapping the badge ─────────────────────────────────────────────

    @Test
    fun `tapping the badge deletes`() {
        swipeDownFromCard()
        val (x, y) = badgeCentre()
        tap(x, y)
        assertEquals(listOf("c1"), host.deleted)
        assertEquals("c2", view.centeredClipIdForTest())
    }

    @Test
    fun `a tap 40 px off the badge centre still deletes - the finger lands a little off`() {
        for ((dx, dy) in listOf(40f to 0f, -40f to 0f, 0f to 40f, 0f to -40f, 40f to 40f)) {
            setUp()
            swipeDownFromCard()
            val (x, y) = badgeCentre()
            tap(x + dx, y + dy)
            assertEquals("tap at ($dx,$dy) off the badge", listOf("c1"), host.deleted)
        }
    }

    @Test
    fun `the badge target is a square of at least 48 dp`() {
        swipeDownFromCard()
        assertTargetAtLeast48dp()
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `the badge target is at least 48 dp at a low density too`() {
        swipeDownFromCard()
        assertTargetAtLeast48dp()
    }

    private fun assertTargetAtLeast48dp() {
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val t = view.deleteTargetRectPxForTest()!!
        assertTrue("target ${t.width()} px wide, wants ${48 * density}", t.width() >= 48 * density - 0.5f)
        assertTrue("target ${t.height()} px tall, wants ${48 * density}", t.height() >= 48 * density - 0.5f)
        // The badge sits inside it, and a tap at each edge really lands on it.
        assertTrue("badge ${view.deleteBadgeRectPxForTest()} inside target $t", t.contains(view.deleteBadgeRectPxForTest()!!))
        for ((x, y) in listOf(t.left + 2f to t.centerY(), t.right - 2f to t.centerY(), t.centerX() to t.top + 2f, t.centerX() to t.bottom - 2f)) {
            setUp()
            swipeDownFromCard()
            tap(x, y)
            assertEquals("tap at the target's edge ($x,$y)", listOf("c1"), host.deleted)
        }
    }

    // ── tapping the words beside the badge ────────────────────────────

    @Test
    fun `tapping the words beside the bin deletes - the caption promises it`() = assertCaptionDeletes()

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `tapping the words beside the bin deletes at a low density too`() = assertCaptionDeletes()

    private fun assertCaptionDeletes() {
        for (fx in listOf(0.02f, 0.25f, 0.5f, 0.75f, 0.98f)) {
            setUp()
            swipeDownFromCard()
            val c = view.deleteCaptionRectPxForTest()!!
            tap(c.left + c.width() * fx, c.centerY())
            assertEquals("tap ${(fx * 100).roundToInt()}% along the caption", listOf("c1"), host.deleted)
            assertTrue(host.pasted.isEmpty())
        }
        // Every px from the badge's right edge across the gap and along the
        // caption — the stretch where the first fix disarmed instead.
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        for (off in listOf(0f, 20f, 40f, 60f, 100f, 150f, 200f)) {
            setUp()
            swipeDownFromCard()
            val b = view.deleteBadgeRectPxForTest()!!
            val c = view.deleteCaptionRectPxForTest()!!
            val x = b.right + 24f * scale + off
            if (x > c.right) continue
            tap(x, b.centerY())
            assertEquals("tap $off px past the gap (density $density)", listOf("c1"), host.deleted)
        }
    }

    @Test
    fun `the bar is wholly inside the card and the caption inside the bar`() {
        swipeDownFromCard()
        val plate = view.deletePlateRectPxForTest()!!
        val cx = view.centeredCardCenterXForTest() * scale
        val cardH = view.flowRectForTest().height() * ClipFlowMath.CARD_HEIGHT_FRAC * scale
        val cardTop = view.flowRectForTest().centerY() * scale - cardH / 2f
        assertTrue("bar $plate beside the card centre $cx", plate.left < cx && plate.right > cx)
        assertTrue("bar $plate within the card's height", plate.top >= cardTop && plate.bottom <= cardTop + cardH)
        assertTrue("caption inside the bar", plate.contains(view.deleteCaptionRectPxForTest()!!.apply { inset(0f, 1f) }))
        assertTrue("caption text is at least 30 du", view.armedCaptionFontDuForTest() >= 30f)
    }
    @Test
    fun `a tap clearly beside the target does not delete`() {
        swipeDownFromCard()
        val t = view.deleteTargetRectPxForTest()!!
        // Above the target and still on the card: that is "tap the card".
        tap(t.centerX(), t.top - 10f)
        assertTrue(host.deleted.isEmpty())
        assertNull(view.armedIdForTest())
        // Likewise to its right: the bar ends before the card does.
        setUp()
        swipeDownFromCard()
        val t2 = view.deleteTargetRectPxForTest()!!
        tap(t2.right + 25f, t2.centerY())
        assertTrue(host.deleted.isEmpty())
        assertNull(view.armedIdForTest())
    }

    @Test
    fun `pulling down from the badge deletes, a flick up from it pastes`() {
        swipeDownFromCard()
        var (x, y) = badgeCentre()
        gesture(x, y, x + 10f, y + 220f)
        assertEquals(listOf("c1"), host.deleted)

        setUp()
        swipeDownFromCard()
        badgeCentre().let { x = it.first; y = it.second }
        gesture(x, y, x, y - 220f)
        assertTrue(host.deleted.isEmpty())
        assertEquals(1, host.pasted.size)
    }

    // ── calling it off ────────────────────────────────────────────────

    @Test
    fun `a tap on the armed card disarms it, deletes nothing and pastes nothing`() {
        // On the card, but off the bar (which sits at the card's vertical
        // centre): above it, then below it.
        for (dy in listOf(-150f, 150f)) {
            setUp()
            swipeDownFromCard()
            val (x, y) = cardCentre()
            tap(x + 120f, y + dy)
            assertNull(view.armedIdForTest())
            assertTrue(host.deleted.isEmpty())
            assertTrue(host.pasted.isEmpty())
            // ...and a swipe down now arms again instead of deleting.
            swipeDownFromCard()
            assertEquals("c1", view.armedIdForTest())
            assertTrue(host.deleted.isEmpty())
        }
    }

    @Test
    fun `a horizontal scroll while armed disarms and deletes nothing`() {
        swipeDownFromCard()
        scrollFlow(1f)
        assertNull(view.armedIdForTest())
        assertEquals("c2", view.centeredClipIdForTest())
        assertTrue(host.deleted.isEmpty())
        // The next swipe down on whichever card is now centred only arms it.
        swipeDownFromCard()
        assertEquals("c2", view.armedIdForTest())
        assertTrue(host.deleted.isEmpty())
    }

    @Test
    fun `scrolling away and back does not leave a live delete behind`() {
        swipeDownFromCard()
        scrollFlow(1f)
        scrollFlow(-1f)
        assertEquals("c1", view.centeredClipIdForTest())
        swipeDownFromCard()
        assertTrue(host.deleted.isEmpty())
    }

    @Test
    fun `a swipe down on a different card arms that one instead and centres it`() {
        swipeDownFromCard()
        val (x, y) = cardCentre()
        val right = x + ClipFlowMath.PITCH * scale + 40f
        gesture(right, y, right, bodyHeightPx + 200f)
        assertTrue(host.deleted.isEmpty())
        assertEquals("c2", view.armedIdForTest())
        assertEquals("c2", view.centeredClipIdForTest())
    }

    @Test
    fun `a swipe down on a side card arms it with its whole badge in view`() {
        val (x, y) = cardCentre()
        val right = x + ClipFlowMath.PITCH * scale + 40f
        gesture(right, y, right, bodyHeightPx + 200f)
        assertEquals("c2", view.armedIdForTest())
        val b = view.deleteBadgeRectPxForTest()!!
        assertTrue("badge $b inside the view", b.left >= 0f && b.top >= 0f && b.right <= 1215f && b.bottom <= bodyHeightPx)
    }

    @Test
    fun `swiping up still pastes, armed or not`() {
        swipeUpFromCard()
        assertEquals(listOf("pinned link https://example.com/one"), host.pasted)
        assertTrue(host.deleted.isEmpty())

        setUp()
        swipeDownFromCard()
        swipeUpFromCard()
        assertEquals(listOf("pinned link https://example.com/one"), host.pasted)
        assertTrue(host.deleted.isEmpty())
    }

    @Test
    fun `an ordinary tap on an unarmed card still pastes`() {
        val (x, y) = cardCentre()
        tap(x, y)
        assertEquals(listOf("pinned link https://example.com/one"), host.pasted)
    }

    @Test
    fun `a tap on another card while armed calls it off and pastes that card`() {
        swipeDownFromCard()
        val (x, y) = cardCentre()
        // The left neighbour in the looping list is the last clip, c6.
        tap(x - ClipFlowMath.PITCH * scale - 40f, y)
        assertNull(view.armedIdForTest())
        assertTrue(host.deleted.isEmpty())
        assertEquals(listOf("sixth clip"), host.pasted)
    }

    @Test
    fun `changing the filter calls it off`() {
        swipeDownFromCard()
        val chip = view.chipRectsForTest()[2]
        tap(chip.centerX() * scale, chip.centerY() * scale)
        assertNull(view.armedIdForTest())
    }

    // ── two clips: the list repeats itself ────────────────────────────

    @Test
    fun `with two clips a tap on the neighbour is not a tap on the armed clip's hidden copy`() {
        // A 2-clip list draws a second copy of the armed clip two slots out,
        // half hidden under the neighbour; its bar must not take touches
        // meant for the neighbour that is on top of it.
        for (dx in listOf(250f, 300f, 350f)) for (dy in listOf(0f, -60f, 60f)) {
            rebuild(listOf("c1", "c3"))
            swipeDownFromCard()
            assertEquals("c1", view.armedIdForTest())
            val (x, y) = cardCentre()
            tap(x + dx * 1f, y + dy)
            assertTrue("tap at +$dx,$dy deleted ${host.deleted}", host.deleted.isEmpty())
            assertNull(view.armedIdForTest())
            assertEquals("tap at +$dx,$dy pastes the neighbour", listOf("third clip"), host.pasted)
        }
    }

    @Test
    fun `with two clips a swipe down on the neighbour arms it instead of deleting the armed clip`() {
        rebuild(listOf("c1", "c3"))
        swipeDownFromCard()
        val (x, y) = cardCentre()
        val nx = x + 300f
        gesture(nx, y, nx, bodyHeightPx + 200f)
        assertTrue(host.deleted.isEmpty())
        assertEquals("c3", view.armedIdForTest())
    }

    @Test
    fun `with two clips the armed clip still deletes from its own bar and from a second swipe`() {
        rebuild(listOf("c1", "c3"))
        swipeDownFromCard()
        val (bx, by) = badgeCentre()
        tap(bx, by)
        assertEquals(listOf("c1"), host.deleted)

        rebuild(listOf("c1", "c3"))
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(listOf("c1"), host.deleted)
        assertEquals("c3", view.centeredClipIdForTest())
    }

    // ── a side card, and the animations ───────────────────────────────

    @Test
    fun `a side card slides to the centre when armed, and the next swipe there deletes it`() {
        val (x, y) = cardCentre()
        val right = x + ClipFlowMath.PITCH * scale + 40f
        gesture(right, y, right, bodyHeightPx + 200f)
        assertEquals("c2", view.armedIdForTest())
        assertEquals("c2", view.centeredClipIdForTest())
        // The same spot now holds the NEXT card (so repeating the swipe
        // there arms that one — see the class doc); the armed card is at the centre.
        swipeDownFromCard()
        assertEquals(listOf("c2"), host.deleted)
        assertEquals("c3", view.centeredClipIdForTest())
    }

    @Test
    fun `after a delete the successor is at the centre at once - nothing slides in`() {
        rebuildAttached()
        swipeDownFromCard()
        swipeDownFromCard()
        assertEquals(listOf("c1"), host.deleted)
        assertEquals("c2", view.centeredClipIdForTest())
        // Frame zero: no offset left to animate, so the old left neighbour
        // (c6) never shows up at the centre.
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertEquals(view.flowRectForTest().centerX(), view.centeredCardCenterXForTest(), 0.5f)
        idle(400)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertEquals("c2", view.centeredClipIdForTest())
    }

    @Test
    fun `arming a side card slides it in, and a touch that lands as it starts does not freeze the flow`() {
        rebuildAttached()
        val (x, y) = cardCentre()
        val right = x + ClipFlowMath.PITCH * scale + 40f
        gesture(right, y, right, bodyHeightPx + 200f)
        assertEquals("c2", view.armedIdForTest())
        assertTrue("sliding: offset ${view.flowOffsetForTest()}", abs(view.flowOffsetForTest()) > 1f)
        // A finger comes down on the armed card before the slide has moved
        // and lifts without scrolling: touch-down cancels the slide, and
        // nothing may leave the flow stranded off-centre. (Robolectric's
        // Choreographer clock runs a whole settle in one frame, so frame zero
        // is the one mid-slide state a test can land a touch in.)
        tap(right, y - 150f) // on the armed card, above its bar
        assertNull("the tap calls the delete off", view.armedIdForTest())
        assertTrue("slide still owed: ${view.flowOffsetForTest()}", abs(view.flowOffsetForTest()) > 1f)
        idle(600)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertEquals(view.flowRectForTest().centerX(), view.centeredCardCenterXForTest(), 0.5f)
        assertEquals("c2", view.centeredClipIdForTest())
    }

    // ── what is drawn ─────────────────────────────────────────────────

    private fun draw(): Bitmap {
        val bmp = Bitmap.createBitmap(1215, bodyHeightPx, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    /** Bounding box and count of the delete badge's red (#FF5C5C) pixels. */
    private fun redBadge(bmp: Bitmap): Pair<android.graphics.Rect, Int> {
        val box = android.graphics.Rect(Int.MAX_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MIN_VALUE)
        var n = 0
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val c = px[y * bmp.width + x]
            if (abs(Color.red(c) - 0xFF) < 12 && abs(Color.green(c) - 0x5C) < 12 && abs(Color.blue(c) - 0x5C) < 12) {
                n++
                box.left = minOf(box.left, x); box.top = minOf(box.top, y)
                box.right = maxOf(box.right, x); box.bottom = maxOf(box.bottom, y)
            }
        }
        return box to n
    }

    @Test
    fun `the armed card draws its whole red badge, not a sliver of it`() {
        assertEquals("no badge while idle", 0, redBadge(draw()).second)
        swipeDownFromCard()
        val (box, n) = redBadge(draw())
        val side = 112f * scale
        assertTrue("badge is ~${side.roundToInt()} px wide, found ${box.width()}", abs(box.width() - side) <= 4f)
        assertTrue("badge is ~${side.roundToInt()} px tall, found ${box.height()}", abs(box.height() - side) <= 4f)
        assertTrue("circle mostly filled: $n px", n >= 0.6f * Math.PI.toFloat() * (side / 2f) * (side / 2f))
        assertTrue("not clipped by the body's top edge", box.top > 0)
        assertTrue("not clipped by the body's bottom edge", box.bottom < bodyHeightPx - 1)
    }

    @Test
    fun `arming does not push the card off the bottom of the body`() {
        // The armed card used to drop 60 du, so its bottom edge and its
        // "paste / remove" hints ran out of the body and were clipped.
        val (x, _) = cardCentre()
        fun belowCardIsEmpty(bmp: Bitmap) = Color.alpha(bmp.getPixel(x.roundToInt(), bodyHeightPx - 1)) == 0
        assertTrue("idle: the body's last row is empty under the card", belowCardIsEmpty(draw()))
        swipeDownFromCard()
        assertEquals("c1", view.armedIdForTest())
        assertTrue("armed: the body's last row is still empty under the card", belowCardIsEmpty(draw()))
    }

    @Test
    fun `in a short landscape body the armed row still fits inside the card`() {
        // Landscape is 3200 x 390 du with a 214 du bottom bar: the body is
        // 176 du tall and the centred card ~150 du, barely taller than the badge.
        val ls = 0.75f
        val w = (3200f * ls).roundToInt()
        val h = (176f * ls).roundToInt()
        val v = ClipTabView(RuntimeEnvironment.getApplication(), host, FakeEnv(host, ls))
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val x = v.centeredCardCenterXForTest() * ls
        val y = v.flowRectForTest().centerY() * ls
        fun swipe() {
            val t0 = clock
            for ((i, yy) in (listOf(y) + (1..10).map { y + 25f * it } + listOf(y + 300f)).withIndex()) {
                val e = MotionEvent.obtain(t0, clock, if (i == 0) MotionEvent.ACTION_DOWN else if (i == 11) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE, x, yy, 0)
                v.dispatchTouchEvent(e); e.recycle(); clock += 8
            }
            clock += 400
        }
        swipe()
        assertEquals("c1", v.armedIdForTest())
        if (System.getProperty("skinparity") != null) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLACK)
            v.draw(Canvas(bmp))
            DeviceParityHarness.outDir.resolve("clipdel_after_landscape_armed.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val b = v.deleteBadgeRectPxForTest()!!
        val flow = v.flowRectForTest()
        val cardH = flow.height() * ClipFlowMath.CARD_HEIGHT_FRAC * ls
        val cardTop = flow.centerY() * ls - cardH / 2f
        assertTrue("badge $b inside the card ($cardTop..${cardTop + cardH})", b.top >= cardTop && b.bottom <= cardTop + cardH && b.top >= 0f && b.bottom <= h)
        swipe()
        assertEquals(listOf("c1"), host.deleted)
    }

    private fun luminance(c: Int): Double {
        fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    /** WCAG contrast between the lightest and darkest pixel of a region: text against its background. */
    private fun contrastIn(bmp: Bitmap, r: RectF): Double {
        var lo = 2.0
        var hi = -1.0
        for (y in r.top.roundToInt()..r.bottom.roundToInt()) for (x in r.left.roundToInt()..r.right.roundToInt()) {
            val l = luminance(bmp.getPixel(x, y))
            lo = minOf(lo, l); hi = maxOf(hi, l)
        }
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun `an armed card's own text stays readable and the caption reads on its bar`() {
        val idleBmp = draw()
        swipeDownFromCard()
        val armedBmp = draw()
        val plate = view.deletePlateRectPxForTest()!!
        val cx = view.centeredCardCenterXForTest() * scale
        val cardH = view.flowRectForTest().height() * ClipFlowMath.CARD_HEIGHT_FRAC * scale
        val cardTop = view.flowRectForTest().centerY() * scale - cardH / 2f
        // The strip above the bar where the clip's first lines are (clear of the pin badge).
        val text = RectF(cx - 200f, cardTop + 8f, cx + 150f, plate.top - 6f)
        val before = contrastIn(idleBmp, text)
        val after = contrastIn(armedBmp, text)
        assertTrue("idle text contrast $before", before > 5.0)
        assertTrue("armed text contrast $after is below 3:1 — you can't tell which clip is armed", after >= 3.0)
        val caption = view.deleteCaptionRectPxForTest()!!
        val capContrast = contrastIn(armedBmp, caption)
        assertTrue("caption contrast $capContrast", capContrast >= 7.0)
    }

    // ── the whole thing through the real service ──────────────────────

    @Test
    fun `end to end through the real service - two swipes delete the pinned clip from the store`() {
        val f = DeviceParityHarness.build { prefs ->
            prefs.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis()))
        }
        DeviceParityHarness.openTab(f, "clip")
        DeviceParityHarness.settle(f)
        val tab = f.panel.getChildAt(0) as ClipTabView
        val s = tab.width / 1637f
        val x = tab.centeredCardCenterXForTest() * s
        val y = tab.flowRectForTest().centerY() * s
        fun swipe() {
            val t0 = 5_000L
            tab.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0))
            for (i in 1..10) tab.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 10L * i, MotionEvent.ACTION_MOVE, x, y + 40f * i, 0))
            tab.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 120, MotionEvent.ACTION_UP, x, y + 400f, 0))
        }
        fun ids(): List<String> {
            val a = JSONArray(DeviceParityHarness.call(f.service, "doClipHistory") as String)
            return (0 until a.length()).map { a.getJSONObject(it).getString("id") }
        }
        assertEquals(listOf("c1", "c2", "c3", "c4", "c5"), ids())
        swipe()
        assertEquals("one swipe only arms", 5, ids().size)
        assertEquals("c1", tab.armedIdForTest())
        swipe()
        assertNull("armed state after second swipe", tab.armedIdForTest())
        assertEquals(listOf("c2", "c3", "c4", "c5"), ids())
    }
}
