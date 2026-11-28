package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The canvas view's gestures, drawing economy and TalkBack actions, at 405dp xxhdpi (density 3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteCanvasViewTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val opened = ArrayList<String>()
    private val menus = ArrayList<String>()
    private val adds = ArrayList<Pair<Float, Float>>()
    private var saved: CanvasState? = null
    private var saves = 0

    private lateinit var view: NoteCanvasView

    private fun note(i: Int) = Note("2026100${1 + i / 100}-${"%06d".format(i)}-n$i", "# Note $i\nbody of note $i with some words to wrap around the card", 1_790_000_000_000L + i, 1_790_000_000_000L + i)

    private fun setup(count: Int = 2, spread: Float = 400f): List<Note> {
        val notes = (0 until count).map { note(it) }
        val cards = notes.mapIndexed { i, n -> n.id to CanvasCard(n.id, 100f + (i % 20) * spread, 100f + (i / 20) * spread, 150f, 150f, CardStyle.POSTIT, 0, i) }.toMap()
        view = NoteCanvasView(app)
        view.host = object : NoteCanvasView.Host {
            override fun onOpenNote(id: String) { opened += id }
            override fun onCardMenu(id: String) { menus += id }
            override fun onAddNoteAt(wx: Float, wy: Float) { adds += wx to wy }
            override fun onStateChanged(state: CanvasState) { saved = state; saves++ }
        }
        // Attached to a real window so postDelayed (the long press) and the fling scroller behave as on a device.
        val act = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        act.setContentView(view, ViewGroup.LayoutParams(1215, 2700))
        view.measure(View.MeasureSpec.makeMeasureSpec(1215, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2700, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1215, 2700)
        view.setData(notes, CanvasState(cards), CanvasLinks.compute(notes))
        return notes
    }

    private var t = 1000L
    private fun ev(action: Int, x: Float, y: Float, dt: Long = 16): MotionEvent { t += dt; return MotionEvent.obtain(t, t, action, x, y, 0) }
    private fun send(action: Int, x: Float, y: Float, dt: Long = 16) { val e = ev(action, x, y, dt); view.dispatchTouchEvent(e); e.recycle() }

    private fun twoFinger(action: Int, x0: Float, y0: Float, x1: Float, y1: Float): MotionEvent {
        t += 16
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
            MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = x0; y = y0; pressure = 1f; size = 1f },
            MotionEvent.PointerCoords().apply { x = x1; y = y1; pressure = 1f; size = 1f })
        return MotionEvent.obtain(t, t, action, 2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }

    @Test fun `dragging a card moves it by the finger distance in world units, brings it to front and saves once`() {
        val notes = setup()
        val before = view.card(notes[0].id)!!
        val r = view.screenRectOf(notes[0].id)!!       // (300,300)-(750,750)
        val cx = r.centerX().toFloat(); val cy = r.centerY().toFloat()
        send(MotionEvent.ACTION_DOWN, cx, cy)
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, cx + i * 10f, cy + i * 5f)
        assertEquals(0, saves)                          // nothing is saved mid-drag
        send(MotionEvent.ACTION_UP, cx + 60f, cy + 30f)
        val after = view.card(notes[0].id)!!
        assertEquals(before.x + 60f / 3f, after.x, 0.5f)
        assertEquals(before.y + 30f / 3f, after.y, 0.5f)
        assertTrue(after.z > view.card(notes[1].id)!!.z)
        assertEquals(1, saves)
        assertEquals(after, saved!!.cards[notes[0].id])
        assertTrue(opened.isEmpty())
    }

    @Test fun `dragging empty board pans the camera`() {
        setup()
        val c0 = view.camera
        send(MotionEvent.ACTION_DOWN, 100f, 2000f)
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, 100f + i * 12f, 2000f - i * 7f)
        send(MotionEvent.ACTION_UP, 172f, 1958f)
        assertEquals(c0.tx + 72f, view.camera.tx, 0.5f)
        assertEquals(c0.ty - 42f, view.camera.ty, 0.5f)
        assertEquals(c0.zoom, view.camera.zoom, 0f)
    }

    @Test fun `pinch zooms about the midpoint and stays inside 0_25x - 3x`() {
        setup()
        val midX = 600f; val midY = 1200f
        val wx = CanvasMath.toWorldX(view.camera, 3f, midX); val wy = CanvasMath.toWorldY(view.camera, 3f, midY)
        send(MotionEvent.ACTION_DOWN, midX - 100f, midY)
        view.dispatchTouchEvent(twoFinger(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), midX - 100f, midY, midX + 100f, midY))
        for (i in 1..5) view.dispatchTouchEvent(twoFinger(MotionEvent.ACTION_MOVE, midX - 100f - i * 30f, midY, midX + 100f + i * 30f, midY))
        assertEquals(2.5f, view.camera.zoom, 0.01f)     // spread 200 -> 500
        assertEquals(midX, CanvasMath.toScreenX(view.camera, 3f, wx), 0.5f)
        assertEquals(midY, CanvasMath.toScreenY(view.camera, 3f, wy), 0.5f)
        for (i in 6..40) view.dispatchTouchEvent(twoFinger(MotionEvent.ACTION_MOVE, midX - 100f - i * 30f, midY, midX + 100f + i * 30f, midY))
        assertEquals(3f, view.camera.zoom, 0f)
        for (i in 40 downTo -400 step 5) view.dispatchTouchEvent(twoFinger(MotionEvent.ACTION_MOVE, midX - 100f - i * 0.5f, midY, midX + 100f + i * 0.5f, midY))
        assertTrue(view.camera.zoom >= 0.25f)
    }

    @Test fun `two taps on empty board add a note there, one tap or taps far apart do not`() {
        setup()
        send(MotionEvent.ACTION_DOWN, 900f, 2200f); send(MotionEvent.ACTION_UP, 900f, 2200f, 30)
        assertTrue(adds.isEmpty())
        send(MotionEvent.ACTION_DOWN, 905f, 2205f, 80); send(MotionEvent.ACTION_UP, 905f, 2205f, 30)
        assertEquals(1, adds.size)
        assertEquals(CanvasMath.toWorldX(view.camera, 3f, 905f), adds[0].first, 0.01f)
        assertEquals(CanvasMath.toWorldY(view.camera, 3f, 2205f), adds[0].second, 0.01f)
        // far apart: not a double tap
        send(MotionEvent.ACTION_DOWN, 100f, 2300f, 600); send(MotionEvent.ACTION_UP, 100f, 2300f, 30)
        send(MotionEvent.ACTION_DOWN, 1000f, 1800f, 80); send(MotionEvent.ACTION_UP, 1000f, 1800f, 30)
        assertEquals(1, adds.size)
    }

    @Test fun `a tap opens the card and a long press asks for its menu`() {
        val notes = setup()
        val r = view.screenRectOf(notes[1].id)!!
        send(MotionEvent.ACTION_DOWN, r.centerX().toFloat(), r.centerY().toFloat())
        send(MotionEvent.ACTION_UP, r.centerX().toFloat(), r.centerY().toFloat(), 40)
        assertEquals(listOf(notes[1].id), opened)
        send(MotionEvent.ACTION_DOWN, r.centerX().toFloat(), r.centerY().toFloat(), 500)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
        assertEquals(listOf(notes[1].id), menus)
        send(MotionEvent.ACTION_UP, r.centerX().toFloat(), r.centerY().toFloat())
        assertEquals(1, opened.size)         // releasing after the menu opened is not also a tap
    }

    @Test fun `only cards in the viewport are drawn and text layouts are cached across frames`() {
        setup(count = 600, spread = 300f)
        val bmp = Bitmap.createBitmap(1215, 2700, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        assertTrue("drew ${view.lastDrawn}", view.lastDrawn in 1..40)
        val built = view.layoutsBuilt
        assertTrue(built in 1..40)
        view.draw(Canvas(bmp))
        assertEquals(built, view.layoutsBuilt)
        // after a pan new cards come into view and only those get layouts
        view.cameraForTest(view.camera.copy(tx = view.camera.tx - 3000f))
        view.draw(Canvas(bmp))
        assertTrue(view.layoutsBuilt > built)
    }

    @Test fun `zoomed far out the cards still draw as blocks without text layouts`() {
        setup(count = 30, spread = 200f)
        view.cameraForTest(CanvasCamera(0f, 0f, 0.25f))
        val bmp = Bitmap.createBitmap(1215, 2700, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        assertEquals(0, view.layoutsBuilt)
        assertTrue(view.lastDrawn > 0)
    }

    @Test fun `talkback gets a node per visible card with the description and move actions`() {
        val notes = setup(spread = 200f)
        val provider = view.accessibilityNodeProvider
        assertNotNull(provider)
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        assertEquals(2, root.childCount)
        val a11yId = (0 until 2).map { i -> view.card(notes[i].id)!! }.let { 1 }   // virtual ids are handed out from 1 in reading order
        val node = provider.createAccessibilityNodeInfo(a11yId)!!
        assertEquals("Note: Note 0, post-it, at x 100, y 100", node.contentDescription.toString())
        val labels = node.actionList.mapNotNull { it.label?.toString() }
        assertTrue(labels.toString(), labels.containsAll(listOf("Move left", "Move right", "Move up", "Move down")))
        assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK })
    }

    @Test fun `move actions nudge a card without dragging and save`() {
        val notes = setup()
        val id = notes[0].id
        assertTrue(view.performCardAction(id, R.id.action_card_left))
        assertEquals(100f - CanvasMath.NUDGE, view.card(id)!!.x, 0f)
        assertTrue(view.performCardAction(id, R.id.action_card_down))
        assertEquals(100f + CanvasMath.NUDGE, view.card(id)!!.y, 0f)
        assertTrue(view.performCardAction(id, R.id.action_card_right)); assertTrue(view.performCardAction(id, R.id.action_card_up))
        assertEquals(100f, view.card(id)!!.x, 0f); assertEquals(100f, view.card(id)!!.y, 0f)
        assertEquals(4, saves)
        assertTrue(view.performCardAction(id, AccessibilityNodeInfo.ACTION_CLICK)); assertEquals(listOf(id), opened)
        assertTrue(view.performCardAction(id, AccessibilityNodeInfo.ACTION_LONG_CLICK)); assertEquals(listOf(id), menus)
        assertFalse(view.performCardAction("nope", R.id.action_card_left))
    }

    @Test fun `fit all frames every card and style change keeps the card centred`() {
        val notes = setup(count = 4, spread = 400f)
        view.fitAll()
        for (n in notes) {
            val r = view.screenRectOf(n.id)!!
            assertTrue("$r", r.left >= 0 && r.right <= 1215 && r.top >= 0 && r.bottom <= 2700)
        }
        val c = view.card(notes[0].id)!!
        val page = c.copy(style = CardStyle.PAGE, w = CardStyle.PAGE.w, h = CardStyle.PAGE.h, x = c.centerX - CardStyle.PAGE.w / 2, y = c.centerY - CardStyle.PAGE.h / 2)
        view.updateCard(page)
        assertEquals(c.centerX, view.card(notes[0].id)!!.centerX, 0.01f)
    }
}
