package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PortraitKeyPlan.planKeymap]: how a keymap layer becomes key slots (docs/KEYMAP.md). Plain JVM, like [PortraitKeyPlanTest]. */
class PortraitKeyPlanKeymapTest {

    private val g = PortraitLayout.compute(PortraitGeometryInput())

    private fun km(layers: String): KeymapModel.Keymap {
        val r = KeymapModel.parse("""{"schema":"clackpad-keymap/1","layers":$layers}""")
        assertTrue("keymap should validate: ${r.error}", r.ok)
        return r.keymap!!
    }

    private val rowsQwerty = """[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L","bksp"],["Z","X","C","V","B","N","M","shift","space","enter"]]"""

    @Test
    fun `a non-home layer is exactly what the file says, with no fixed keys added`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","!","A"],["to:base","none","sym"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 1)
        assertEquals(6, s.size)
        assertEquals(0, s.count { it.kind == PortraitKeyPlan.Kind.BKSP || it.kind == PortraitKeyPlan.Kind.SPACE || it.kind == PortraitKeyPlan.Kind.ENTER })
        val one = s.single { it.label == "1" }
        assertEquals(PortraitKeyPlan.Kind.PUNC, one.kind); assertTrue(one.gridCell)
        assertEquals(PortraitKeyPlan.Kind.LETTER, s.single { it.label == "A" }.kind)
        val back = s.single { it.action == "to:base" }
        assertEquals(PortraitKeyPlan.Kind.ACTION, back.kind)
        assertEquals("base", back.label)                       // no layer name -> its id
        assertEquals(PortraitKeyPlan.Kind.ACTION, s.single { it.action == "sym" }.kind)
        assertEquals("", s.single { it.kind == PortraitKeyPlan.Kind.ACTION && it.action == "" }.label)   // none
    }

    @Test
    fun `the grid fills the same area the letter rows use`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","2"],["3","to:base"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 1)
        val x0 = g.colX[0].toFloat(); val x1 = (g.colX[9] + g.keyW).toFloat()
        val y0 = g.r1Y.toFloat(); val y1 = (g.r3Y + g.r3H).toFloat()
        val a = s.single { it.label == "1" }; val d = s.single { it.action == "to:base" }
        assertEquals(x0, a.x); assertEquals(y0, a.y)
        assertEquals((x1 - x0) / 2, a.w); assertEquals((y1 - y0) / 2, a.h)
        assertEquals(x1, d.x + d.w); assertEquals(y1, d.y + d.h)
        assertTrue(!a.right && d.right)
    }

    @Test
    fun `trans shows the home layer's key at the same position`() {
        val k = km("""[{"id":"base","rows":$rowsQwerty},{"id":"fn","rows":[["trans","1","trans"],["to:base"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 1)
        val top = s.filter { it.row == 0 }.sortedBy { it.col }
        assertEquals(listOf("Q", "1", "E"), top.map { it.label })
    }

    @Test
    fun `adjacent space cells make one wide bar`() {
        val k = km("""[{"id":"base"},{"id":"x","rows":[["space","space","space","to:base"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 1)
        val bar = s.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        val unit = s.single { it.action == "to:base" }.w
        assertEquals(unit * 3, bar.w, 0.01f)
    }

    @Test
    fun `punctuation words and tools take their existing kinds`() {
        val k = km("""[{"id":"base"},{"id":"x","rows":[["comma","tools","shift","to:base"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 1)
        val c = s.single { it.label == "," }
        assertEquals(PortraitKeyPlan.Kind.PUNC, c.kind); assertTrue(c.gridCell)
        assertEquals(PortraitKeyPlan.Kind.TOOLS, s.single { it.kind == PortraitKeyPlan.Kind.TOOLS }.kind)
        assertEquals(PortraitKeyPlan.Kind.SHIFT, s.single { it.kind == PortraitKeyPlan.Kind.SHIFT }.kind)
    }

    @Test
    fun `a layer switch is labelled with the target layer's name`() {
        val k = km("""[{"id":"base"},{"id":"fn","name":"Fn","rows":[["to:base"]]},{"id":"nav","rows":[["mo:fn"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 2)
        val sw = s.single { it.action == "mo:fn" }
        assertEquals("Fn", sw.label)
    }

    @Test
    fun `the home layer with explicit rows always has backspace, space and enter`() {
        val k = km("""[{"id":"base","rows":[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L"],["Z","X","C","V","B","N","M"]]}]""")
        val s = PortraitKeyPlan.planKeymap(g, k, 0)
        assertEquals(1, s.count { it.kind == PortraitKeyPlan.Kind.BKSP })
        assertEquals(1, s.count { it.kind == PortraitKeyPlan.Kind.SPACE })
        assertEquals(1, s.count { it.kind == PortraitKeyPlan.Kind.ENTER })
        assertEquals(26, s.count { it.kind == PortraitKeyPlan.Kind.LETTER })
        // placed by the grid, not appended a second time
        val k2 = km("""[{"id":"base","rows":$rowsQwerty}]""")
        val s2 = PortraitKeyPlan.planKeymap(g, k2, 0)
        assertEquals(1, s2.count { it.kind == PortraitKeyPlan.Kind.BKSP })
        assertEquals(1, s2.count { it.kind == PortraitKeyPlan.Kind.SPACE })
        assertEquals(1, s2.count { it.kind == PortraitKeyPlan.Kind.ENTER })
    }

    @Test
    fun `an out of range layer index gives only what the user's own rows add`() {
        val k = km("""[{"id":"base"}]""")
        assertEquals(0, PortraitKeyPlan.planKeymap(g, k, 5).size)
    }
}
