package xyz.mdhv.clackpad

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.io.ByteArrayInputStream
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

/**
 * The Notes screen (list, day grouping, search, delete/undo, open-file), the editor (autosave, links strip, split,
 * delete, save-back), the invisible open/share door, and the manifest's intent filters. Robolectric, 288 dpi.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesScreensTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private fun store() = NoteStore.forContext(app)

    @Before fun clean() {
        NoteStore.resetShared()
        File(app.filesDir, "notes").deleteRecursively()
    }
    @After fun after() { NoteStore.resetShared() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
        return out
    }
    private fun root(a: Activity): View = a.findViewById<ViewGroup>(android.R.id.content)
    private fun texts(a: Activity) = views(root(a)).filterIsInstance<TextView>().map { it.text.toString() }
    private fun rows(a: Activity) = views(root(a)).filter { (it.tag as? String)?.startsWith(NotesActivity.ROW_TAG_PREFIX) == true }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun seed(): List<Note> {
        val s = store()
        return listOf(
            s.create("# Groceries\nmilk and eggs #home")!!,
            s.create("# Work plan\nship the build #work [[Groceries]]")!!,
            s.create("# Idea\nnotes from the keyboard #work")!!,
        )
    }

    // ───────────────────────── Notes list ─────────────────────────

    @Test fun `an empty notebook says how to start and where notes live`() {
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        assertTrue(texts(a).any { it.startsWith("No notes yet") })
        assertTrue(texts(a).any { it.contains("only on this device") && it.contains("never uploaded") })
    }

    @Test fun `the list shows title snippet and tags, newest day first under a Today heading`() {
        seed()
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        assertEquals(3, rows(a).size)
        val t = texts(a)
        assertTrue(t.contains("TODAY"))
        assertTrue(t.contains("Groceries")); assertTrue(t.contains("milk and eggs #home"))
        assertTrue(t.contains("#home")); assertTrue(t.contains("#work"))
    }

    @Test fun `a row opens its note in the editor`() {
        val n = seed()[0]
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        rows(a).first { it.tag == NotesActivity.ROW_TAG_PREFIX + n.id }.performClick()
        val next = shadowOf(a).nextStartedActivityForResult.intent
        assertEquals(NoteEditorActivity::class.java.name, next.component!!.className)
        assertEquals(n.id, next.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID))
    }

    @Test fun `search filters by words and by tags`() {
        seed()
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        val search = views(root(a)).filterIsInstance<EditText>().first()
        search.setText("milk"); assertEquals(1, rows(a).size)
        search.setText("#work"); assertEquals(2, rows(a).size)
        search.setText("zzz"); assertEquals(0, rows(a).size); assertTrue(texts(a).any { it.startsWith("No notes match") })
        search.setText(""); assertEquals(3, rows(a).size)
    }

    @Test fun `long-press deletes with an undo bar and undo brings it back`() {
        val n = seed()[0]
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        rows(a).first { it.tag == NotesActivity.ROW_TAG_PREFIX + n.id }.performLongClick()
        assertEquals(2, rows(a).size); assertNull(store().get(n.id))
        val undo = views(root(a)).first { it.contentDescription == "Undo delete" }
        assertTrue(undo.isShown)
        assertTrue(texts(a).any { it.startsWith("Deleted “Groceries”") })
        undo.performClick()
        assertEquals(3, rows(a).size); assertEquals("# Groceries\nmilk and eggs #home", store().get(n.id)!!.body)
        assertFalse(undo.isShown)
    }

    @Test fun `the undo bar goes away on its own`() {
        val n = seed()[0]
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        rows(a).first { it.tag == NotesActivity.ROW_TAG_PREFIX + n.id }.performLongClick()
        idle(8000)
        assertFalse(views(root(a)).first { it.contentDescription == "Undo delete" }.isShown)
    }

    @Test fun `a note deleted in the editor offers the same undo back in the list`() {
        val n = seed()[1]
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        store().delete(n.id)
        val data = Intent().putExtra(NoteEditorActivity.RESULT_DELETED_ID, n.id)
        // deliver the editor's result straight to the list's handler (the editor was started for result with 7002)
        a.javaClass.getDeclaredMethod("onActivityResult", Int::class.java, Int::class.java, Intent::class.java)
            .also { it.isAccessible = true }.invoke(a, 7002, Activity.RESULT_OK, data)
        assertTrue(views(root(a)).first { it.contentDescription == "Undo delete" }.isShown)
        views(root(a)).first { it.contentDescription == "Undo delete" }.performClick()
        assertNotNull(store().get(n.id))
    }

    @Test fun `controls have spoken labels and rows are at least 48 dp`() {
        seed()
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        val dp = app.resources.displayMetrics.density
        val toggles = views(root(a)).filter { it.contentDescription?.toString()?.let { d -> d.startsWith("Chronological list") || d.startsWith("Notes graph") } == true }
        assertEquals(2, toggles.size)
        assertTrue(toggles.any { it.contentDescription.toString().endsWith("selected") })
        for (d in listOf("Open a text or Markdown file as a note", "Write a new note", "Search notes"))
            assertTrue("missing label: $d", views(root(a)).any { it.contentDescription == d })
        for (r in rows(a)) {
            assertTrue(r.contentDescription.toString().endsWith("Long press to delete."))
            assertTrue(r.isClickable && r.isFocusable)
        }
        for (v in views(root(a)).filter { it.isClickable && it.isShown && it.contentDescription != null && it.tag == null })
            assertTrue("${v.contentDescription} is only ${v.height / dp} dp", v.minimumHeight >= 47 * dp || (v as? TextView)?.minHeight ?: 0 >= 47 * dp || v.height >= 47 * dp)
    }

    @Test fun `the graph toggle starts the graph screen`() {
        seed()
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        views(root(a)).first { it.contentDescription?.toString()?.startsWith("Notes graph") == true }.performClick()
        assertEquals(NotesGraphActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `new note starts the editor with no note id`() {
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        views(root(a)).first { it.contentDescription == "Write a new note" }.performClick()
        val i = shadowOf(a).nextStartedActivityForResult.intent
        assertEquals(NoteEditorActivity::class.java.name, i.component!!.className); assertNull(i.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID))
    }

    @Test fun `open file asks the document picker for text and octet-stream and persistable read-write access`() {
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        views(root(a)).first { it.contentDescription?.toString()?.startsWith("Open a text") == true }.performClick()
        val i = shadowOf(a).nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, i.action)
        assertEquals(listOf(*NoteImport.PICKER_MIME_TYPES), i.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList())
        assertTrue(i.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
        assertTrue(i.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertTrue(i.categories.contains(Intent.CATEGORY_OPENABLE))
    }

    // ───────────────────────── file import ─────────────────────────

    private fun serve(uri: Uri, bytes: ByteArray) = shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))

    @Test fun `a txt file imports as a note titled with its file name and a source pointer`() {
        val uri = Uri.parse("content://docs/ideas.txt")
        serve(uri, "first line\nsecond".toByteArray())
        val o = NoteImporter.importUri(app, uri, persist = true) as NoteImporter.Outcome.Imported
        assertFalse(o.existing)
        assertEquals("ideas.txt", o.note.title); assertEquals(uri.toString(), o.note.source)
        assertEquals("first line\nsecond", o.note.body)
        // the file on disk keeps the markdown readable: a small front-matter block, then the body
        val raw = File(store().dir, o.note.id + ".md").readText()
        assertTrue(raw, raw.startsWith("---\ntitle: ideas.txt\nsource: content://docs/ideas.txt\n---\n\nfirst line"))
    }

    @Test fun `an md that arrives as octet-stream is imported by its extension and a BOM is dropped`() {
        val uri = Uri.parse("content://docs/notes.md")
        serve(uri, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "# Heading\nbody".toByteArray())
        val o = NoteImporter.importUri(app, uri, persist = false) as NoteImporter.Outcome.Imported
        assertEquals("# Heading\nbody", o.note.body); assertEquals("notes.md", o.note.title)
    }

    @Test fun `opening the same file again opens the existing note instead of duplicating it`() {
        val uri = Uri.parse("content://docs/same.md")
        serve(uri, "v1".toByteArray())
        val first = NoteImporter.importUri(app, uri, false) as NoteImporter.Outcome.Imported
        store().update(first.note.id, "edited locally")
        serve(uri, "v2".toByteArray())
        val again = NoteImporter.importUri(app, uri, false) as NoteImporter.Outcome.Imported
        assertTrue(again.existing); assertEquals(first.note.id, again.note.id)
        assertEquals("edited locally", store().get(first.note.id)!!.body)
        assertEquals(1, store().list().size)
    }

    @Test fun `an oversized file is refused with a message and nothing is written`() {
        val uri = Uri.parse("content://docs/huge.txt")
        serve(uri, ByteArray(NoteImport.MAX_BYTES + 10) { 'a'.code.toByte() })
        val o = NoteImporter.importUri(app, uri, false) as NoteImporter.Outcome.Refused
        assertTrue(o.reason.contains("2 MB")); assertTrue(store().list().isEmpty())
    }

    @Test fun `a binary file is refused without a crash`() {
        val uri = Uri.parse("content://docs/photo.txt")                       // text name, binary content
        serve(uri, byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0x1A, 0x0A))
        assertTrue(NoteImporter.importUri(app, uri, false) is NoteImporter.Outcome.Refused)
        assertTrue(store().list().isEmpty())
    }

    @Test fun `a pdf is refused by type`() {
        val uri = Uri.parse("content://docs/paper.pdf"); serve(uri, "%PDF-1.4".toByteArray())
        assertTrue(NoteImporter.importUri(app, uri, false) is NoteImporter.Outcome.Refused)
    }

    @Test fun `an unreadable uri is refused not thrown`() {
        assertTrue(NoteImporter.importUri(app, Uri.parse("content://nothing/there.md"), false) is NoteImporter.Outcome.Refused)
    }

    @Test fun `picking a file in the notes screen opens it in the editor`() {
        val uri = Uri.parse("content://docs/picked.md"); serve(uri, "# Picked".toByteArray())
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().get()
        views(root(a)).first { it.contentDescription?.toString()?.startsWith("Open a text") == true }.performClick()
        val req = shadowOf(a).nextStartedActivityForResult
        shadowOf(a).receiveResult(req.intent, Activity.RESULT_OK, Intent().setData(uri))
        val editor = shadowOf(a).nextStartedActivityForResult.intent
        assertEquals(NoteEditorActivity::class.java.name, editor.component!!.className)
        assertEquals("picked.md", store().get(editor.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID)!!)!!.title)
    }

    @Test fun `shared text becomes a note`() {
        val o = NoteImporter.importText(app, "  a thought from WhatsApp \r\n") as NoteImporter.Outcome.Imported
        assertEquals("a thought from WhatsApp", o.note.body)
        assertTrue(NoteImporter.importText(app, "   ") is NoteImporter.Outcome.Refused)
    }

    // ───────────────────────── the open/share door ─────────────────────────

    @Test fun `viewing a markdown file imports it and opens the editor`() {
        val uri = Uri.parse("content://docs/view.md"); serve(uri, "# Via view".toByteArray())
        val a = Robolectric.buildActivity(NoteOpenActivity::class.java, Intent(Intent.ACTION_VIEW, uri).setType("text/markdown").setData(uri)).create().get()
        val next = shadowOf(a).nextStartedActivity
        assertEquals(NoteEditorActivity::class.java.name, next.component!!.className)
        assertTrue(a.isFinishing)
        assertEquals("view.md", store().list().single().title)
    }

    @Test fun `sharing text to Clackpad saves it as a note`() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "shared idea")
        val a = Robolectric.buildActivity(NoteOpenActivity::class.java, send).create().get()
        assertEquals("shared idea", store().list().single().body)
        assertEquals(NoteEditorActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `sharing a file stream imports it`() {
        val uri = Uri.parse("content://docs/shared.txt"); serve(uri, "file text".toByteArray())
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
        Robolectric.buildActivity(NoteOpenActivity::class.java, send).create().get()
        assertEquals("shared.txt", store().list().single().title)
    }

    @Test fun `a refused file toasts the reason and starts nothing`() {
        val uri = Uri.parse("content://docs/bin.txt"); serve(uri, byteArrayOf(0, 1, 2, 3))
        val a = Robolectric.buildActivity(NoteOpenActivity::class.java, Intent(Intent.ACTION_VIEW, uri).setType("text/plain").setData(uri)).create().get()
        assertNull(shadowOf(a).nextStartedActivity)
        assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("text"))
        assertTrue(store().list().isEmpty())
    }

    // ───────────────────────── manifest ─────────────────────────

    private fun handlers(intent: Intent) = app.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.name }

    @Test fun `text and markdown VIEW intents resolve to the note door`() {
        val door = NoteOpenActivity::class.java.name
        for ((mime, path) in listOf("text/plain" to "a.txt", "text/markdown" to "a.md", "text/x-markdown" to "a.md")) {
            for (scheme in listOf("content://docs/", "file:///sdcard/")) {
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(scheme + path), mime)
                assertTrue("$scheme$path as $mime", door in handlers(i))
            }
        }
    }

    @Test fun `an md handed over as octet-stream resolves by its extension only`() {
        val door = NoteOpenActivity::class.java.name
        assertTrue(door in handlers(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://docs.host/files/notes.md"), "application/octet-stream")))
        assertFalse(door in handlers(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://docs.host/files/video.mp4"), "application/octet-stream")))
        assertFalse(door in handlers(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://docs.host/files/pic.png"), "image/png")))
    }

    @Test fun `SEND of text and markdown resolves to the note door and other types do not`() {
        val door = NoteOpenActivity::class.java.name
        assertTrue(door in handlers(Intent(Intent.ACTION_SEND).setType("text/plain")))
        assertTrue(door in handlers(Intent(Intent.ACTION_SEND).setType("text/markdown")))
        assertFalse(door in handlers(Intent(Intent.ACTION_SEND).setType("image/png")))
    }

    @Test fun `only the door is exported and the screens are internal`() {
        fun exported(c: Class<*>) = app.packageManager.getActivityInfo(ComponentName(app, c), 0).exported
        assertTrue(exported(NoteOpenActivity::class.java))
        assertFalse(exported(NotesActivity::class.java)); assertFalse(exported(NoteEditorActivity::class.java))
        assertFalse(exported(NotesGraphActivity::class.java))
    }

    @Test fun `the launcher icon carries the Notes and New note shortcuts`() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, SettingsActivity::class.java), android.content.pm.PackageManager.GET_META_DATA)
        assertEquals(R.xml.shortcuts, info.metaData.getInt("android.app.shortcuts"))
        val xml = app.resources.getXml(R.xml.shortcuts)
        val targets = ArrayList<String>()
        while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name == "intent")
                targets += xml.getAttributeValue("http://schemas.android.com/apk/res/android", "targetClass")
        }
        assertEquals(listOf(NoteEditorActivity::class.java.name, NotesActivity::class.java.name), targets)
    }
}
