package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every transition of [LayerState] on a plain JVM (docs/KEYMAP.md, "In the app"). */
class LayerStateTest {
    private val n = 4

    @Test fun `starts on home`() {
        val s = LayerState()
        assertEquals(0, s.active(n)); assertEquals(-1, s.held); assertEquals(-1, s.oneShot); assertEquals(-1, s.holdPointer)
        assertFalse(s.reset())
    }

    @Test fun `to switches and stays, tg toggles, each rebuilds`() {
        val s = LayerState()
        assertTrue(s.fire("to", 2)); assertEquals(2, s.active(n))
        assertTrue(s.fire("tg", 1)); assertEquals(1, s.active(n))
        assertTrue(s.fire("tg", 1)); assertEquals(0, s.active(n))
    }

    @Test fun `unknown op does nothing`() {
        val s = LayerState()
        assertFalse(s.fire("zz", 1)); assertEquals(0, s.active(n))
    }

    @Test fun `mo holds the layer only while the finger is down`() {
        val s = LayerState()
        assertTrue(s.beginHold(7)); assertEquals("not on until committed", 0, s.active(n))
        assertTrue(s.commitHold(7, 3)); assertEquals(3, s.active(n))
        assertTrue(s.endHold()); assertEquals(0, s.active(n)); assertEquals(-1, s.holdPointer)
    }

    @Test fun `a hold released before it is committed never turns the layer on`() {
        val s = LayerState()
        s.beginHold(7)
        assertFalse("nothing was shown, nothing to rebuild", s.endHold())
        assertFalse("the posted half finds no holder", s.commitHold(7, 3)); assertEquals(0, s.active(n))
    }

    @Test fun `a second finger cannot take over a hold`() {
        val s = LayerState()
        assertTrue(s.beginHold(1)); assertFalse(s.beginHold(2)); assertEquals(1, s.holdPointer)
        assertFalse("commit for the wrong pointer is ignored", s.commitHold(2, 3))
    }

    @Test fun `commit twice is a no-op`() {
        val s = LayerState()
        s.beginHold(1); assertTrue(s.commitHold(1, 2)); assertFalse(s.commitHold(1, 2))
    }

    @Test fun `priority is held then one-shot then toggled`() {
        val s = LayerState()
        s.fire("to", 1); assertEquals(1, s.active(n))
        s.fire("osl", 2); assertEquals(2, s.active(n))
        s.beginHold(9); s.commitHold(9, 3); assertEquals(3, s.active(n))
        s.endHold(); assertEquals(2, s.active(n))
        assertTrue(s.afterKey(false)); assertEquals(1, s.active(n))
    }

    @Test fun `one-shot covers exactly one typing key and layer keys do not spend it`() {
        val s = LayerState()
        s.fire("osl", 2)
        assertFalse(s.afterKey(true)); assertEquals(2, s.active(n))
        assertTrue(s.afterKey(false)); assertEquals(0, s.active(n))
        assertFalse(s.afterKey(false))
    }

    @Test fun `to and tg cancel a pending one-shot`() {
        val s = LayerState()
        s.fire("osl", 2); s.fire("to", 1); assertEquals(-1, s.oneShot)
        s.fire("osl", 3); s.fire("tg", 2); assertEquals(-1, s.oneShot)
    }

    @Test fun `reset clears everything and reports whether anything was on`() {
        val s = LayerState()
        s.fire("to", 2); s.fire("osl", 1); s.beginHold(4); s.commitHold(4, 3)
        assertTrue(s.reset())
        assertEquals(0, s.active(n)); assertEquals(-1, s.holdPointer)
        assertFalse(s.reset())
    }

    @Test fun `reset with only a pending hold still counts`() {
        val s = LayerState(); s.beginHold(1)
        assertTrue(s.reset()); assertEquals(-1, s.holdPointer)
    }

    @Test fun `a layer key is lit exactly while its layer is latched, armed or held`() {
        val s = LayerState()
        assertFalse(s.isLit("tg", 1)); assertFalse(s.isLit("osl", 1)); assertFalse(s.isLit("mo", 1))
        s.fire("tg", 1); assertTrue(s.isLit("tg", 1)); assertTrue(s.isLit("to", 1)); assertFalse(s.isLit("tg", 2))
        s.fire("osl", 2); assertTrue(s.isLit("osl", 2)); assertFalse(s.isLit("osl", 1))
        s.beginHold(3); s.commitHold(3, 2); assertTrue(s.isLit("mo", 2))
        s.endHold(); assertFalse(s.isLit("mo", 2))
        assertFalse(s.isLit("zz", 1))
    }

    @Test fun `an index past the end after a keymap change falls back to home`() {
        val s = LayerState()
        s.fire("to", 3); assertEquals(3, s.active(4))
        assertEquals("keymap shrank to 2 layers", 0, s.active(2))
        s.fire("osl", 5); assertEquals(0, s.active(2))
    }
}
