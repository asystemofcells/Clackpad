package xyz.mdhv.clackpad

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/** The List | Canvas | Graph switcher, its persistence, the canvas inside Notes, and the board settings sheet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesViewsTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private fun store() = NoteStore.forContext(app)
    private fun prefs() = app.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)

    @Before fun clean() {
        NoteStore.resetShared()
        File(app.filesDir, "notes").deleteRecursively()
        prefs().edit().clear().commit()
    }
    @After fun after() { NoteStore.resetShared() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
        return out
    }
    private fun root(a: Activity): View = a.findViewById<ViewGroup>(android.R.id.content)
    private fun seg(a: Activity, v: NotesView) = views(root(a)).first { it.tag == NotesActivity.SWITCH_TAG_PREFIX + v.key } as TextView
    private fun canvas(a: Activity) = views(root(a)).first { it.tag == NotesActivity.CANVAS_TAG } as NoteCanvasView
    private fun open() = Robolectric.buildActivity(NotesActivity::class.java).setup()

    private fun seed(n: Int = 3): List<Note> =
        (0 until n).map { store().create("# Note $it\nbody $it " + if (it > 0) "[[Note ${it - 1}]]" else "")!! }

    @Test fun `the switcher has three segments of at least 48 dp with translated labels`() {
        val a = open().get()
        val dp = app.resources.displayMetrics.density
        assertEquals(listOf("List", "Canvas", "Graph"), NotesView.values().map { seg(a, it).text.toString() })
        for (v in NotesView.values()) assertTrue(seg(a, v).minHeight >= 48 * dp)
        assertTrue(seg(a, NotesView.LIST).contentDescription.toString().endsWith("selected"))
    }

    @Test fun `list is the default and shows no canvas`() {
        seed()
        val a = open().get()
        assertEquals(View.VISIBLE, views(root(a)).first { it is android.widget.ScrollView }.visibility)
        assertEquals(View.GONE, canvas(a).visibility)
    }

    @Test fun `choosing canvas shows the board, remembers it, and a fresh Notes opens on it`() {
        seed()
        val a = open().get()
        seg(a, NotesView.CANVAS).performClick()
        assertEquals(View.VISIBLE, canvas(a).visibility)
        assertEquals("canvas", prefs().getString("notes_view", null))
        assertTrue(seg(a, NotesView.CANVAS).contentDescription.toString().endsWith("selected"))
        val b = open().get()
        assertEquals(View.VISIBLE, canvas(b).visibility)
        assertEquals(NotesView.CANVAS, NotesActivity.savedView(app))
    }

    @Test fun `choosing graph starts the graph screen and keeps the base view`() {
        seed()
        val a = open().get()
        seg(a, NotesView.CANVAS).performClick()
        seg(a, NotesView.GRAPH).performClick()
        assertEquals(NotesGraphActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        assertEquals("graph", prefs().getString("notes_view", null))
        assertEquals(NotesView.CANVAS, NotesActivity.savedBase(app))
        assertEquals(View.VISIBLE, canvas(a).visibility)    // back from the graph lands on the canvas
    }

    @Test fun `a remembered graph opens the graph on a fresh launch over the base view`() {
        seed()
        NotesActivity.saveView(app, NotesView.LIST)
        NotesActivity.saveView(app, NotesView.GRAPH)
        val a = open().get()
        assertEquals(NotesGraphActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        assertEquals(View.GONE, canvas(a).visibility)
    }

    @Test fun `the graph screens switcher goes back and remembers canvas`() {
        seed()
        val g = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        val canvasSeg = views(root(g)).first { it.tag == NotesActivity.SWITCH_TAG_PREFIX + "canvas" }
        canvasSeg.performClick()
        assertTrue(g.isFinishing)
        assertEquals(NotesView.CANVAS, NotesActivity.savedView(app))
    }

    @Test fun `opening the canvas places every note, saves the sidecar and keeps positions on reopen`() {
        val notes = seed(5)
        NotesActivity.saveView(app, NotesView.CANVAS)
        val a = open().get()
        val st = store().loadCanvas()
        assertEquals(notes.map { it.id }.toSet(), st.cards.keys)
        assertEquals(5, canvas(a).cardCount())
        // move one, reopen: it stays
        val id = notes[0].id
        canvas(a).updateCard(canvas(a).card(id)!!.copy(x = 777f, y = 555f))
        val b = open().get()
        assertEquals(777f, canvas(b).card(id)!!.x, 0f)
        assertEquals(555f, canvas(b).card(id)!!.y, 0f)
    }

    @Test fun `a note added later is auto-placed in a free cell and delete from canvas keeps the note`() {
        val notes = seed(2)
        NotesActivity.saveView(app, NotesView.CANVAS)
        val a = open().get()
        val c = canvas(a)
        c.updateCard(c.card(notes[0].id)!!.copy(hidden = true))
        assertEquals(1, c.cardCount())
        assertEquals(2, store().list().size)
        store().create("# Third")
        val b = open().get()
        assertEquals(2, canvas(b).cardCount())      // the hidden card is not re-placed, the new one is
        assertTrue(store().loadCanvas().cards.getValue(notes[0].id).hidden)
    }

    @Test fun `the search box dims cards that do not match`() {
        val notes = seed(3)
        NotesActivity.saveView(app, NotesView.CANVAS)
        val a = open().get()
        views(root(a)).filterIsInstance<EditText>().first().setText("1")
        // highlight is private to the view's draw, so check it through a render that must not throw
        val bmp = android.graphics.Bitmap.createBitmap(400, 800, android.graphics.Bitmap.Config.ARGB_8888)
        canvas(a).measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        canvas(a).layout(0, 0, 400, 800)
        canvas(a).draw(android.graphics.Canvas(bmp))
        assertNotNull(canvas(a).highlight)
        assertEquals(setOf(notes[1].id, notes[2].id), canvas(a).highlight)
    }

    @Test fun `board settings sheet changes the config, persists it, and fit all dismisses`() {
        seed()
        NotesActivity.saveView(app, NotesView.CANVAS)
        val a = open().get() as NotesActivity
        a.showBoardSettings()
        val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        val content = dlg.window!!.decorView
        val grid = views(content).first { it.contentDescription?.toString()?.startsWith("Grid") == true }
        grid.performClick()
        assertEquals(BoardBg.GRID, canvas(a).state.config.bg)
        assertEquals(BoardBg.GRID, store().loadCanvas().config.bg)
        val dp = app.resources.displayMetrics.density
        for (v in views(content).filter { it.isClickable && it.isShown })
            assertTrue("${v.contentDescription} is ${v.height / dp}dp", v.height >= 44 * dp || v.height == 0)
        val hex = views(content).filterIsInstance<EditText>().first()
        hex.setText("#112233"); hex.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        assertEquals(0xFF112233.toInt(), canvas(a).state.config.pageColor)
        views(content).first { it.contentDescription?.toString() == "Fit all" }.performClick()
        assertFalse(dlg.isShowing)
    }
}
