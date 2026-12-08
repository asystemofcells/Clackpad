package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [LinkChips] (the editor strip's data), [ChangeGate] and [NoteStore.changeStamp]. Plain JVM. */
class NoteLinkChipsTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_792_000_000_000L
    private fun store() = NoteStore(File(tmp.root, "notes")) { now++ }

    @Test fun `an equal chip list compares equal so the strip can skip the rebuild`() {
        val s = store()
        val a = s.create("# A\n[[B]]")!!
        s.create("# B\nbody")
        val one = LinkChips.build(NoteIndex(s.list()), s.get(a.id)!!)
        val two = LinkChips.build(NoteIndex(s.list()), s.get(a.id)!!)
        assertEquals(one, two)
        assertEquals(1, one.size)
        assertFalse(one[0].stub)
    }

    @Test fun `a stub chip resolves to a real note once the note is written`() {
        val s = store()
        val a = s.create("# A\n[[B]]")!!
        val before = LinkChips.build(NoteIndex(s.list()), s.get(a.id)!!)
        assertTrue(before[0].stub)
        assertNull(before[0].noteId)
        assertEquals("B", before[0].stubTitle)

        val b = s.create("# B\nwritten later")!!
        val after = LinkChips.build(NoteIndex(s.list()), s.get(a.id)!!)
        assertFalse(after[0].stub)
        assertEquals(b.id, after[0].noteId)
        assertNotNull(NoteIndex(s.list()).resolve("B"))
        assertTrue(before != after)
    }

    @Test fun `incoming links become back chips`() {
        val s = store()
        val a = s.create("# A\n[[B]]")!!
        val b = s.create("# B")!!
        val chips = LinkChips.build(NoteIndex(s.list()), s.get(b.id)!!)
        assertEquals(1, chips.size)
        assertEquals(a.id, chips[0].noteId)
        assertTrue(chips[0].label.startsWith("←"))
    }

    @Test fun `change gate reports a change only when the stamp moves`() {
        val g = ChangeGate()
        assertTrue(g.changed(0))
        assertFalse(g.changed(0))
        assertTrue(g.changed(1))
        assertFalse(g.changed(1))
    }

    @Test fun `store change stamp moves on every mutation and not on reads`() {
        val s = store()
        val s0 = s.changeStamp
        s.list(); s.get("nope")
        assertEquals(s0, s.changeStamp)
        val n = s.create("# A")!!
        val s1 = s.changeStamp
        assertTrue(s1 > s0)
        s.update(n.id, "# A2")
        val s2 = s.changeStamp
        assertTrue(s2 > s1)
        s.delete(n.id)
        val s3 = s.changeStamp
        assertTrue(s3 > s2)
        s.restoreFromTrash(n.id)
        assertTrue(s.changeStamp > s3)
    }
}
