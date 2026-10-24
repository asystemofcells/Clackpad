package xyz.mdhv.clackpad

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [NoteStore]: round trips, atomic writes, crash cleanup, order, trash/undo, threads, limits. Plain JVM. */
class NoteStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_792_000_000_000L
    private fun store(clock: () -> Long = { now }) = NoteStore(File(tmp.root, "notes"), clock)
    private fun NoteStore.mdFiles() = dir.listFiles()!!.filter { it.isFile && it.name.endsWith(".md") }

    @Test fun `create then get round-trips the exact text`() {
        val s = store()
        val body = "# Idea\n\nline two with unicode: café 日本語 🙂\n#tag [[Other]]"
        val n = s.create(body)!!
        assertEquals(body, s.get(n.id)!!.body)
        assertEquals("Idea", n.title)
        assertEquals(listOf("tag"), n.tags)
        assertEquals(listOf("Other"), n.links)
    }

    @Test fun `the file on disk is plain markdown named by id`() {
        val s = store()
        val n = s.create("# Hello\nbody")!!
        val f = File(s.dir, n.id + ".md")
        assertTrue(f.exists())
        assertEquals("# Hello\nbody", f.readText())          // no front matter on a bare jot
        assertTrue(n.id, Regex("\\d{8}-\\d{6}-hello").matches(n.id))
    }

    @Test fun `update replaces the body and keeps meta`() {
        val s = store()
        val n = s.create("a", mapOf("title" to "keep.md", "source" to "content://x"))!!
        val u = s.update(n.id, "b")!!
        assertEquals("b", u.body); assertEquals("keep.md", u.title); assertEquals("content://x", u.source)
        assertEquals("keep.md", s.get(n.id)!!.title)
    }

    @Test fun `update of a missing note is null`() {
        assertNull(store().update("nope", "x"))
    }

    @Test fun `no temp file is left behind by a normal save`() {
        val s = store()
        val n = s.create("x")!!
        s.update(n.id, "y")
        assertTrue(s.dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun `a half-written temp next to a real note is discarded and the old text survives`() {
        val s = store()
        val n = s.create("original")!!
        File(s.dir, n.id + ".md.tmp").writeText("orig")           // crash mid-save
        val again = NoteStore(s.dir) { now }
        assertEquals(1, again.recover())
        assertEquals("original", again.get(n.id)!!.body)
        assertTrue(again.dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun `an orphan temp of a brand-new note is promoted rather than lost`() {
        val dir = File(tmp.root, "notes").apply { mkdirs() }
        File(dir, "20260101-000000-new.md.tmp").writeText("typed before the crash")
        val s = NoteStore(dir) { now }
        assertEquals(1, s.recover())
        assertEquals("typed before the crash", s.get("20260101-000000-new")!!.body)
    }

    @Test fun `list is newest first by creation time`() {
        var t = now
        val s = store { t }
        t = now;            val a = s.create("first")!!
        t = now + 61_000;   val b = s.create("second")!!
        t = now + 122_000;  val c = s.create("third")!!
        assertEquals(listOf(c.id, b.id, a.id), s.list().map { it.id })
    }

    @Test fun `same-second notes get distinct ids`() {
        val s = store()
        val a = s.create("same")!!; val b = s.create("same")!!; val c = s.create("same")!!
        assertEquals(3, setOf(a.id, b.id, c.id).size)
        assertEquals(3, s.list().size)
    }

    @Test fun `delete moves to trash and restore brings it back unchanged`() {
        val s = store()
        val n = s.create("keep me\n#t")!!
        val gone = s.delete(n.id)!!
        assertNull(s.get(n.id)); assertTrue(s.list().isEmpty())
        assertTrue(File(s.dir, ".trash/${n.id}.md").exists())
        val back = s.restore(gone)!!
        assertEquals("keep me\n#t", back.body); assertEquals(n.id, back.id)
        assertEquals(1, s.list().size)
    }

    @Test fun `restore falls back to rewriting when the trash entry is gone`() {
        val s = store()
        val n = s.create("text")!!
        val gone = s.delete(n.id)!!
        File(s.dir, ".trash/${n.id}.md").delete()
        assertEquals("text", s.restore(gone)!!.body)
    }

    @Test fun `restoreFromTrash and peekTrash work by id`() {
        val s = store()
        val n = s.create("x")!!
        s.delete(n.id)
        assertEquals("x", s.peekTrash(n.id)!!.body)
        assertNull(s.get(n.id))
        assertEquals("x", s.restoreFromTrash(n.id)!!.body)
        assertNotNull(s.get(n.id))
        assertNull(s.restoreFromTrash("missing"))
    }

    @Test fun `trash older than the keep window is purged on open`() {
        var t = now
        val s = store { t }
        val n = s.create("old")!!
        s.delete(n.id)
        t += NoteStore.TRASH_KEEP_MS + 1000
        assertEquals(1, s.purgeTrash())
        assertNull(s.peekTrash(n.id))
    }

    @Test fun `deleting a missing or hostile id is a safe no-op`() {
        val s = store()
        assertNull(s.delete("nope"))
        assertNull(s.delete("../etc/passwd"))
        assertNull(s.get("../x")); assertNull(s.update("a/b", "x")); assertNull(s.get(".trash"))
    }

    @Test fun `duplicate titles are allowed and both listed`() {
        val s = store()
        s.create("# Same\none"); s.create("# Same\ntwo")
        assertEquals(listOf("Same", "Same"), s.list().map { it.title })
    }

    @Test fun `a note over the size limit is refused`() {
        val s = store()
        assertNull(s.create("x".repeat(NoteStore.MAX_BYTES + 1)))
        val n = s.create("small")!!
        assertNull(s.update(n.id, "y".repeat(NoteStore.MAX_BYTES + 1)))
        assertEquals("small", s.get(n.id)!!.body)                  // untouched
    }

    @Test fun `non-note files in the folder are ignored`() {
        val s = store()
        s.create("real")
        File(s.dir, "readme.txt").writeText("x"); File(s.dir, ".hidden.md").writeText("x")
        assertEquals(1, s.list().size)
    }

    @Test fun `a hand-dropped md file is listed with its modified time`() {
        val s = store()
        File(s.dir, "dropped.md").writeText("# Dropped in\nfrom a file manager")
        val n = s.list().single()
        assertEquals("Dropped in", n.title); assertEquals("dropped", n.id)
    }

    // ── search ──
    @Test fun `search matches title body and tags case-insensitively with all terms required`() {
        val s = store()
        s.create("# Groceries\nmilk and EGGS #home")
        s.create("# Work\nship the build #work")
        assertEquals(1, s.search("eggs").size)
        assertEquals(1, s.search("milk groceries").size)
        assertEquals(0, s.search("milk work").size)
        assertEquals(1, s.search("#hom").size)                     // tag prefix
        assertEquals(0, s.search("#milk").size)                    // '#' means tags only
        assertEquals(2, s.search("   ").size)                      // blank = everything
    }

    // ── threads ──
    @Test fun `concurrent creates and updates never lose or corrupt a note`() {
        val s = store()
        val pool = Executors.newFixedThreadPool(8)
        val done = CountDownLatch(40)
        val ids = java.util.concurrent.ConcurrentLinkedQueue<String>()
        repeat(40) { i ->
            pool.execute {
                try {
                    val n = s.create("note $i")!!
                    ids += n.id
                    s.update(n.id, "note $i updated")
                } finally { done.countDown() }
            }
        }
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(40, ids.toSet().size)
        val all = s.list()
        assertEquals(40, all.size)
        assertTrue(all.all { it.body.endsWith("updated") })
        assertFalse(s.dir.listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test fun `forContext-style reuse the same folder sees the same notes`() {
        val dir = File(tmp.root, "notes")
        val a = NoteStore(dir) { now }; val b = NoteStore(dir) { now }
        val n = a.create("shared")!!
        assertEquals("shared", b.get(n.id)!!.body)
        assertNotEquals(0, b.list().size)
    }
}
