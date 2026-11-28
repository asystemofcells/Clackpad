package xyz.mdhv.clackpad

import android.os.Looper
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** R30 lane C: ENOSPC while saving a note leaves no partial file, no crash, no lost text, and one calm toast. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteStoreDiskFullTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()

    @Volatile private var full = false
    private val diskFull: (File) -> OutputStream = { f ->
        val real = f.outputStream()
        object : OutputStream() {
            override fun write(b: Int) { if (full) throw IOException("No space left on device"); real.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { if (full) { real.write(b, off, len / 2); throw IOException("No space left on device") }; real.write(b, off, len) }
            override fun close() = real.close()
        }
    }

    @Before fun clean() { NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively(); full = false }
    @After fun after() { NoteStore.resetShared() }

    @Test fun `a failed create leaves no scratch file and recover finds nothing to promote`() {
        val s = NoteStore(File(tmp.root, "notes")).also { it.openOutput = diskFull }
        full = true
        try { s.create("some words"); org.junit.Assert.fail("the IOException must reach the caller") } catch (_: IOException) {}
        assertEquals(emptyList<String>(), s.dir.list()!!.filter { it.endsWith(".tmp") })
        assertEquals(0, s.recover())
        assertTrue(s.list().isEmpty())
    }

    @Test fun `a failed update keeps the previous whole note`() {
        val s = NoteStore(File(tmp.root, "notes")).also { it.openOutput = diskFull }
        val n = s.create("first version")!!
        full = true
        try { s.update(n.id, "second version, much longer than the first"); org.junit.Assert.fail() } catch (_: IOException) {}
        assertEquals("first version", s.get(n.id)!!.body)
        assertEquals(emptyList<String>(), s.dir.list()!!.filter { it.endsWith(".tmp") })
    }

    @Test fun `a failed canvas save is swallowed and leaves no scratch file`() {
        val s = NoteStore(File(tmp.root, "notes")).also { it.openOutput = diskFull }
        full = true
        s.saveCanvas(CanvasState())
        assertEquals(emptyList<String>(), s.dir.list()!!.filter { it.endsWith(".tmp") })
    }

    @Test fun `the editor survives a full disk, shows one toast, keeps the text, and saves when space returns`() {
        val dir = File(app.filesDir, "notes")
        NoteStore.installShared(NoteStore(dir).also { it.dir.mkdirs(); it.openOutput = diskFull })
        val a = Robolectric.buildActivity(NoteEditorActivity::class.java, NoteEditorActivity.intent(app, null, null)).setup()
        val act = a.get()
        full = true
        act.editTextForTest().setText("words I do not want to lose")
        act.flushSave()                                    // must not throw
        act.flushSave()                                    // and must not stack a second toast
        assertEquals("words I do not want to lose", act.editTextForTest().text.toString())
        assertNull(act.currentNoteId())
        assertEquals(app.getString(R.string.note_save_failed), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        assertEquals(1, shadowOf(Looper.getMainLooper()).let { org.robolectric.shadows.ShadowToast.shownToastCount() })
        a.pause().stop().destroy()                         // the lifecycle flushes also stay quiet
        full = false
        val b = Robolectric.buildActivity(NoteEditorActivity::class.java, NoteEditorActivity.intent(app, null, null)).setup().get()
        b.editTextForTest().setText("second try")
        b.flushSave()
        assertNotNull(b.currentNoteId())
        assertEquals("second try", NoteStore.forContext(app).get(b.currentNoteId()!!)!!.body)
        assertFalse(dir.list()!!.any { it.endsWith(".tmp") })
    }

    @Test fun `sharing text into a full disk is a calm refusal, not a crash`() {
        val s = NoteStore(File(tmp.root, "notes")).also { it.openOutput = diskFull }
        full = true
        val out = NoteImporter.importText(app, "shared words", s)
        assertTrue(out is NoteImporter.Outcome.Refused)
    }
}
