package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LandportLayers]: the Android-free half of the landscape layers (docs/KEYMAP.md). Plain JVM. */
class LandportLayersTest {

    private val g = LandportLayout.compute(LandportInput())

    private fun km(layers: String): KeymapModel.Keymap {
        val r = KeymapModel.parse("""{"schema":"clackpad-keymap/1","layers":$layers}""")
        assertTrue("keymap should validate: ${r.error}", r.ok)
        return r.keymap!!
    }

    private val simple = """[{"id":"base","name":"Base"},{"id":"fn","name":"Fn","rows":[["1","to:base","tg:fn"]]}]"""

    private fun key(kind: LandportKey.Kind, action: String = "", label: String = "x") =
        LandportKey(0f, 0f, 10f, 10f, kind, label, null, -1, 0, false, action)

    @Test fun `plan follows the active layer and keeps the live board on a live home layer`() {
        val l = LandportLayers(km(simple))
        assertNull("home is the live board", l.plan(g))
        l.fire("to:fn")
        assertNotNull(l.plan(g))
        assertEquals(1, l.activeLayer())
    }

    @Test fun `a layer that cannot be laid out in landscape returns to home instead of stranding the person`() {
        val l = LandportLayers(km("""[{"id":"base"},{"id":"big","rows":[["1"],["2"],["3"],["4"],["to:base"]]}]"""))
        assertTrue(l.fire("to:big"))
        assertEquals(1, l.activeLayer())
        assertNull(l.plan(g))                       // too big: the live board is shown ...
        assertEquals("... and the layer is left", 0, l.activeLayer())
    }

    @Test fun `a too-big layer falls back to the home layer's own rows when home has them`() {
        val home = """[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L","bksp"],["Z","X","C","V","B","N","M","space","enter","to:big"]]"""
        val l = LandportLayers(km("""[{"id":"base","rows":$home},{"id":"big","rows":[["1"],["2"],["3"],["4"],["to:base"]]}]"""))
        l.fire("to:big")
        val p = l.plan(g)
        assertNotNull(p)
        assertEquals(0, l.activeLayer())
        assertTrue(p!!.any { it.label == "Q" })
    }

    @Test fun `lit keys follow the layer state`() {
        val l = LandportLayers(km(simple))
        val tg = key(LandportKey.Kind.ACTION, "tg:fn")
        assertFalse(l.isLit(tg))
        l.fire("tg:fn"); assertTrue(l.isLit(tg))
        l.fire("tg:fn"); assertFalse(l.isLit(tg))
        val osl = key(LandportKey.Kind.ACTION, "osl:fn")
        l.fire("osl:fn"); assertTrue(l.isLit(osl))
        assertTrue("a typing key spends it", l.afterKey(key(LandportKey.Kind.LETTER)))
        assertFalse(l.isLit(osl))
        assertFalse("a letter is never lit", l.isLit(key(LandportKey.Kind.LETTER, "tg:fn")))
        assertFalse("an unknown layer is never lit", l.isLit(key(LandportKey.Kind.ACTION, "tg:nope")))
    }

    @Test fun `a layer key does not spend a one-shot`() {
        val l = LandportLayers(km(simple))
        l.fire("osl:fn")
        assertFalse(l.afterKey(key(LandportKey.Kind.ACTION, "tg:fn")))
        assertEquals(1, l.activeLayer())
    }

    @Test fun `each layer change is announced once by name, and again after a reset`() {
        val l = LandportLayers(km(simple))
        assertEquals("Base", l.announcementIfChanged())
        assertNull(l.announcementIfChanged())
        l.fire("to:fn")
        assertEquals("Fn", l.announcementIfChanged())
        assertNull(l.announcementIfChanged())
        l.reset()
        assertEquals("Base", l.announcementIfChanged())
    }

    @Test fun `a layer with no name is announced by its id`() {
        val l = LandportLayers(km("""[{"id":"base"},{"id":"nav","rows":[["to:base"]]}]"""))
        assertEquals("base", l.announcementIfChanged())
        l.fire("to:nav")
        assertEquals("nav", l.announcementIfChanged())
    }

    @Test fun `mo begins one hold at a time and only for a real layer`() {
        val l = LandportLayers(km(simple))
        assertEquals(-1, l.beginHold("tg:fn", 0))
        assertEquals(-1, l.beginHold("mo:nope", 0))
        assertEquals(1, l.beginHold("mo:fn", 0))
        assertEquals("a second finger cannot start another hold", -1, l.beginHold("mo:fn", 1))
    }

    @Test fun `a carried press is handed back once and a reset forgets it`() {
        val l = LandportLayers(km(simple))
        val a = key(LandportKey.Kind.LETTER, label = "A")
        l.carry(3, a)
        assertTrue(l.hasCarried())
        assertEquals(a, l.take(3))
        assertNull("never fired twice", l.take(3))
        l.carry(4, a)
        l.reset()
        assertNull(l.take(4))
    }

    @Test fun `shift, a spent long press and a repeated backspace are not carried`() {
        val l = LandportLayers(km(simple))
        assertFalse(l.carryable(key(LandportKey.Kind.ACTION, "shift"), consumed = false, repeated = false))
        assertFalse(l.carryable(key(LandportKey.Kind.LETTER), consumed = true, repeated = false))
        assertFalse(l.carryable(key(LandportKey.Kind.BKSP), consumed = false, repeated = true))
        assertTrue(l.carryable(key(LandportKey.Kind.BKSP), consumed = false, repeated = false))
        assertTrue(l.carryable(key(LandportKey.Kind.LETTER), consumed = false, repeated = true))
        assertTrue(l.carryable(key(LandportKey.Kind.ACTION, "mo:fn"), consumed = false, repeated = false))
    }
}
