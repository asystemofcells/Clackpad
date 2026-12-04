package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** [NoteEditorActivity]: autosave, title, graph recognition, links strip, split, share, delete, save back, export. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private fun store() = NoteStore.forContext(app)

    @Before fun clean() { NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively() }
    @After fun after() { NoteStore.resetShared() }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    /** The links strip is built off the main thread: let it finish and deliver. */
    private fun settle(a: NoteEditorActivity) { a.awaitLinksForTest(); shadowOf(Looper.getMainLooper()).idle() }
    private fun root(a: Activity): View = a.findViewById<ViewGroup>(android.R.id.content)
    private fun open(id: String? = null, seed: String? = null) =
        Robolectric.buildActivity(NoteEditorActivity::class.java, NoteEditorActivity.intent(app, id, seed)).setup()

    @Test fun `a new editor writes nothing until there is text`() {
        val c = open(); c.pause().stop().destroy()
        assertTrue(store().list().isEmpty())
    }

    @Test fun `typing autosaves after the debounce and not before`() {
        val c = open(); val a = c.get()
        a.editTextForTest().setText("# First thought\nbody")
        idle(NoteEditorActivity.SAVE_DEBOUNCE_MS - 200)
        assertTrue("not yet", store().list().isEmpty())
        idle(400)
        val n = store().list().single()
        assertEquals("# First thought\nbody", n.body); assertEquals(n.id, a.currentNoteId())
    }

    @Test fun `further typing updates the same note instead of creating another`() {
        val c = open(); val a = c.get()
        a.editTextForTest().setText("one"); idle(1000)
        a.editTextForTest().setText("one two"); idle(1000)
        assertEquals("one two", store().list().single().body)
    }

    @Test fun `leaving the screen flushes text that the debounce had not saved yet`() {
        val c = open()
        c.get().editTextForTest().setText("typed then left immediately")
        c.pause()
        assertEquals("typed then left immediately", store().list().single().body)
    }

    @Test fun `destroying the screen flushes too`() {
        val c = open()
        c.get().editTextForTest().setText("last second")
        c.destroy()
        assertEquals("last second", store().list().single().body)
    }

    @Test fun `opening an existing note shows its text and edits it in place`() {
        val n = store().create("# Existing\nold text")!!
        val c = open(n.id); val a = c.get()
        assertEquals("# Existing\nold text", a.editTextForTest().text.toString())
        a.editTextForTest().setText("# Existing\nnew text"); c.pause()
        assertEquals(1, store().list().size); assertEquals("# Existing\nnew text", store().get(n.id)!!.body)
    }

    @Test fun `seeded text starts a new note`() {
        val c = open(seed = "# Seeded"); val a = c.get()
        assertEquals("# Seeded", a.editTextForTest().text.toString())
        c.pause(); assertEquals("# Seeded", store().list().single().body)
    }

    @Test fun `the title in the bar follows the first line`() {
        val c = open(); val a = c.get()
        a.editTextForTest().setText("## My title\nrest")
        assertTrue(views(root(a)).filterIsInstance<TextView>().any { it.text.toString() == "My title" })
    }

    @Test fun `an imported file keeps its name as the title however the text changes`() {
        val n = store().create("body line", mapOf("title" to "ideas.md", "source" to "content://x/ideas.md"))!!
        val a = open(n.id).get()
        assertTrue(views(root(a)).filterIsInstance<TextView>().any { it.text.toString() == "ideas.md" })
        a.editTextForTest().setText("different first line"); a.flushSave()
        assertEquals("ideas.md", store().get(n.id)!!.title)
        assertEquals("content://x/ideas.md", store().get(n.id)!!.source)
    }

    @Test fun `hashtags and wiki links are tinted lightly`() {
        val a = open().get()
        a.editTextForTest().setText("see [[Other]] and #tag plain")
        val spans = a.editTextForTest().text.getSpans(0, 100, ForegroundColorSpan::class.java)
        assertEquals(2, spans.size)
    }

    @Test fun `the links strip shows what this note links to and is linked from and opens them`() {
        val target = store().create("# Target\nhi")!!
        val linker = store().create("# Linker\n[[Target]] and [[Missing One]]")!!
        val a = open(linker.id).get(); settle(a)
        val chips = views(root(a)).filterIsInstance<TextView>().filter { it.contentDescription?.toString()?.let { d -> d.startsWith("Links to") || d.startsWith("Linked from") } == true }
        assertEquals(listOf("→ Target", "→ Missing One"), chips.map { it.text.toString() })
        chips[0].performClick()
        assertEquals(target.id, shadowOf(a).nextStartedActivity.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID))
        // the stub creates the note when tapped
        chips[1].performClick()
        val made = store().list().first { it.title == "Missing One" }
        assertEquals(made.id, shadowOf(a).nextStartedActivity.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID))

        val b = open(target.id).get(); settle(b)
        val inbound = views(root(b)).filterIsInstance<TextView>().filter { it.contentDescription?.toString()?.startsWith("Linked from") == true }
        assertEquals(listOf("← Linker"), inbound.map { it.text.toString() })
    }

    @Test fun `the strip is hidden when a note has no links`() {
        val n = store().create("# Alone\nnothing")!!
        val a = open(n.id).get()
        assertTrue(views(root(a)).none { it is TextView && it.contentDescription?.toString()?.startsWith("Links to") == true })
    }

    @Test fun `split moves the selection into a new note, links to it, and records where it came from`() {
        val n = store().create("# Parent\nkeep this\nsplit me out please\nand this")!!
        val c = open(n.id); val a = c.get()
        val et = a.editTextForTest()
        val start = et.text.indexOf("split me out please")
        et.setSelection(start, start + "split me out please".length)
        a.javaClass.getDeclaredMethod("splitSelection").also { it.isAccessible = true }.invoke(a)
        val child = store().list().first { it.id != n.id }
        assertEquals("split me out please", child.body); assertEquals(n.id, child.from)
        assertEquals("# Parent\nkeep this\n[[split me out please]]\nand this", store().get(n.id)!!.body)
        // and the graph sees both the link and the split
        val g = NoteGraph.build(store().list())
        assertTrue(g.edges.any { it.rel == NoteRel.FROM })
        assertTrue(g.edges.any { it.rel == NoteRel.LINK })
    }

    @Test fun `share sends the text as plain text`() {
        val n = store().create("# Shared\nbody")!!
        val a = open(n.id).get()
        a.javaClass.getDeclaredMethod("share").also { it.isAccessible = true }.invoke(a)
        val chooser = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action); assertEquals("text/plain", send.type)
        assertEquals("# Shared\nbody", send.getStringExtra(Intent.EXTRA_TEXT)); assertEquals("Shared", send.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    @Test fun `delete moves the note to the trash, reports it to the list, and finishes`() {
        val n = store().create("# Doomed")!!
        val c = open(n.id); val a = c.get()
        a.javaClass.getDeclaredMethod("delete").also { it.isAccessible = true }.invoke(a)
        assertNull(store().get(n.id)); assertNotNull(store().peekTrash(n.id))
        assertTrue(a.isFinishing)
        assertEquals(n.id, shadowOf(a).resultIntent.getStringExtra(NoteEditorActivity.RESULT_DELETED_ID))
        c.destroy()
        assertNull("the deleted note is not recreated on destroy", store().get(n.id))
        assertTrue(store().list().isEmpty())
    }

    @Test fun `save back writes the edited text to the original document`() {
        val uri = Uri.parse("content://docs/original.md")
        val sink = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)
        val n = store().create("# Original\nold", mapOf("title" to "original.md", "source" to uri.toString()))!!
        val a = open(n.id).get()
        a.editTextForTest().setText("# Original\nedited in jotpad")
        a.flushSave()
        a.javaClass.getDeclaredMethod("saveBack", Note::class.java).also { it.isAccessible = true }.invoke(a, store().get(n.id)!!)
        assertEquals("# Original\nedited in jotpad", sink.toString("UTF-8"))
        assertEquals("the note body is just the text, no front matter, in the original file", false, sink.toString("UTF-8").startsWith("---"))
    }

    @Test fun `save back to a document that cannot be written reports it and offers export`() {
        val n = store().create("x", mapOf("title" to "locked.md", "source" to "content://nowhere/locked.md"))!!
        val a = open(n.id).get()
        a.javaClass.getDeclaredMethod("saveBack", Note::class.java).also { it.isAccessible = true }.invoke(a, store().get(n.id)!!)
        val toast = org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
        assertTrue(toast, toast.contains("Could not") && toast.contains("Export"))
    }

    @Test fun `export asks for a create-document with an md name and writes the text`() {
        val n = store().create("# My Export\ntext")!!
        val a = open(n.id).get()
        a.javaClass.getDeclaredMethod("export").also { it.isAccessible = true }.invoke(a)
        val req = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, req.intent.action)
        assertEquals("my-export.md", req.intent.getStringExtra(Intent.EXTRA_TITLE))
        val uri = Uri.parse("content://docs/out.md"); val sink = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)
        shadowOf(a).receiveResult(req.intent, Activity.RESULT_OK, Intent().setData(uri))
        assertEquals("# My Export\ntext", sink.toString("UTF-8"))
    }

    @Test fun `the monospace toggle swaps the font and remembers it`() {
        val a = open().get()
        val toggle = views(root(a)).first { it.contentDescription == "Monospace font" }
        toggle.performClick()
        assertEquals(android.graphics.Typeface.MONOSPACE, a.editTextForTest().typeface)
        assertTrue(app.getSharedPreferences("clackpad_prefs", 0).getBoolean(NoteEditorActivity.PREF_MONO, false))
        assertEquals(android.graphics.Typeface.MONOSPACE, open().get().editTextForTest().typeface)
        toggle.performClick()
        assertEquals(android.graphics.Typeface.DEFAULT, a.editTextForTest().typeface)
    }

    @Test fun `controls are labelled and at least 48 dp`() {
        val a = open().get()
        val dp = app.resources.displayMetrics.density
        for (label in listOf("Back", "Monospace font", "Share note", "More actions")) {
            val v = views(root(a)).first { it.contentDescription == label } as TextView
            assertTrue("$label min size", v.minWidth >= 47 * dp && v.minHeight >= 47 * dp)
        }
        assertEquals("Note text", a.editTextForTest().contentDescription)
    }

    @Test fun `a note that vanished underneath the editor keeps the typed text as a new note`() {
        val n = store().create("# Gone soon")!!
        val a = open(n.id).get()
        store().delete(n.id)
        a.editTextForTest().setText("# Gone soon\nbut I kept typing"); a.flushSave()
        assertEquals("# Gone soon\nbut I kept typing", store().list().single().body)
    }
}
